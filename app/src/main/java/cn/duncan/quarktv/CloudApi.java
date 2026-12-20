package cn.duncan.quarktv;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 夸/克网盘非官方 Web 接口封装。
 * 登录走 uop.quark.cn 的扫码链路，网盘读写走 drive.quark.cn / drive-pc.quark.cn。
 * 所有响应都可能轮换 __pus / __puus，统一在这里合并并持久化。
 */
public class CloudApi {

    public static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 "
            + "Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch";
    public static final String REFERER = "https://pan.quark.cn";

    private static final String API = "https://drive.quark.cn/1/clouddrive";
    private static final String PLAY_API = "https://drive-pc.quark.cn/1/clouddrive";
    private static final String UOP = "https://uop.quark.cn/cas/ajax";

    private final Prefs prefs;
    private String cookie;

    public CloudApi(Context c) {
        prefs = new Prefs(c);
        cookie = prefs.cookie();
    }

    public synchronized String cookie() { return cookie == null ? "" : cookie; }
    public synchronized void setCookie(String v) { cookie = v == null ? "" : v.trim(); prefs.setCookie(cookie); }
    public void logout() { setCookie(""); prefs.setNickname(""); }
    public boolean hasLogin() { String c = cookie(); return c.contains("__pus") || c.contains("__puus"); }

    // ---------- 登录 ----------
    public static class Login {
        public String token;
        public String qrUrl;
    }

    public static class PollResult {
        public int status;
        public String st;
    }

    public Login newQrCode() throws Exception {
        setCookie(""); // 每次扫码用全新的 Cookie Jar
        String url = UOP + "/getTokenForQrcodeLogin?client_id=532&v=1.2&request_id=" + UUID.randomUUID();
        Resp r = http(url, "GET", null);
        JSONObject o = new JSONObject(r.body);
        if (o.optInt("status") != 2000000) {
            throw new IOException("获取二维码失败: " + o.optString("message", r.body));
        }
        String token = o.getJSONObject("data").getJSONObject("members").getString("token");
        Login l = new Login();
        l.token = token;
        l.qrUrl = "https://su.quark.cn/4_eMHBJ?token=" + token
                + "&client_id=532&ssb=weblogin&uc_param_str="
                + "&uc_biz_str=S:custom|OPT:SAREA@0|OPT:IMMERSIVE@1|OPT:BACK_BTN_STYLE@0";
        return l;
    }

    public PollResult poll(String token) throws Exception {
        String url = UOP + "/getServiceTicketByQrcodeToken?client_id=532&v=1.2&token="
                + URLEncoder.encode(token, "UTF-8") + "&request_id=" + UUID.randomUUID();
        Resp r = http(url, "GET", null);
        JSONObject o = new JSONObject(r.body);
        PollResult p = new PollResult();
        p.status = o.optInt("status", -1);
        if (p.status == 2000000 && o.has("data")) {
            JSONObject members = o.getJSONObject("data").optJSONObject("members");
            if (members != null) p.st = members.optString("service_ticket", "");
        }
        return p;
    }

    /** 用 service ticket 换 Cookie，返回昵称（拿不到就返回空串）。 */
    public String exchangeTicket(String st) throws Exception {
        String url = "https://pan.quark.cn/account/info?st="
                + URLEncoder.encode(st, "UTF-8") + "&lw=scan";
        Resp r = http(url, "GET", null);
        String nick = "";
        try {
            JSONObject o = new JSONObject(r.body);
            JSONObject d = o.optJSONObject("data");
            if (d != null) {
                for (String k : new String[]{"nickname", "nick_name", "user_name", "name", "account"}) {
                    String v = d.optString(k, "");
                    if (!v.isEmpty()) { nick = v; break; }
                }
            }
        } catch (Exception ignored) { }
        if (!hasLogin()) {
            // 少数情况下 ticket 换 cookie 走 302，Cookie 在中间响应里；此时用 config 校验
            drive(API, "/config", "GET", null);
        }
        return nick;
    }

    public static String pollStatusText(int status) {
        switch (status) {
            case 50004001: return "等待扫码 / 等待手机确认...";
            case 50004002: return "二维码已过期";
            case 50004003: return "登录失败";
            case 50004004: return "已取消登录";
            default: return "等待扫码中... (状态 " + status + ")";
        }
    }

    // ---------- 文件列表 ----------
    public static class QFile {
        public String fid = "";
        public String name = "";
        public long size = 0;
        public boolean dir = false;
    }

    public List<QFile> list(String pdirFid) throws Exception {
        List<QFile> out = new ArrayList<>();
        int page = 1;
        while (true) {
            String sort = URLEncoder.encode("file_type:asc,updated_at:desc", "UTF-8");
            String path = "/file/sort?pdir_fid=" + URLEncoder.encode(pdirFid, "UTF-8")
                    + "&_size=100&_page=" + page + "&_fetch_total=1"
                    + "&fetch_all_file=1&fetch_risk_file_name=1&_sort=" + sort;
            JSONObject o = drive(API, path, "GET", null);
            JSONObject data = o.optJSONObject("data");
            JSONArray arr = data == null ? null : data.optJSONArray("list");
            if (arr == null) break;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject f = arr.optJSONObject(i);
                if (f == null) continue;
                QFile q = new QFile();
                q.fid = f.optString("fid", "");
                q.name = htmlUnescape(f.optString("file_name", "未命名"));
                q.size = f.optLong("size", 0);
                q.dir = !f.optBoolean("file", true);
                if (!q.fid.isEmpty()) out.add(q);
            }
            JSONObject meta = o.optJSONObject("metadata");
            int total = meta == null ? arr.length() : meta.optInt("_total", arr.length());
            if (arr.length() < 100 || page * 100 >= total) break;
            page++;
        }
        return out;
    }

    // ---------- 播放地址 ----------
    public static class PlaySource {
        public String url = "";
        public String label = "";
        public boolean hls = false;
        public PlaySource(String u, String l, boolean h) { url = u; label = l; hls = h; }
    }

    /** 返回按优先级排序的候选地址：原画 -> 已转码 HLS(高到低) -> 下载直链。 */
    public List<PlaySource> sources(String fid) throws Exception {
        List<PlaySource> out = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        try {
            JSONObject body = new JSONObject()
                    .put("fid", fid)
                    .put("resolutions", "normal,low,high,super,2k,4k")
                    .put("supports", "fmp4,m3u8");
            JSONObject o = drive(PLAY_API, "/file/v2/play", "POST", body);
            JSONObject data = o.optJSONObject("data");
            JSONArray videos = data == null ? null : data.optJSONArray("video_list");
            if (videos != null) {
                List<PlaySource> hls = new ArrayList<>();
                for (int i = 0; i < videos.length(); i++) {
                    JSONObject v = videos.optJSONObject(i);
                    if (v == null) continue;
                    String status = v.optString("trans_status", "");
                    JSONObject info = v.optJSONObject("video_info");
                    String url = info == null ? "" : info.optString("url", "");
                    String format = info == null ? "" : info.optString("file_format", "");
                    if (url.isEmpty()) continue;
                    if ("raw".equals(status)) {
                        out.add(new PlaySource(url, "原画", isHls(url, format)));
                    } else if ("success".equals(status) && "m3u8".equalsIgnoreCase(format)) {
                        hls.add(new PlaySource(url, labelOf(v.optString("resolution", "")), true));
                    }
                }
                // 清晰度从高到低（API 23 不能用 List.sort / Comparator.comparingInt）
                for (int a = 1; a < hls.size(); a++) {
                    PlaySource key = hls.get(a);
                    int b = a - 1;
                    while (b >= 0 && rank(hls.get(b).label) < rank(key.label)) {
                        hls.set(b + 1, hls.get(b));
                        b--;
                    }
                    hls.set(b + 1, key);
                }
                out.addAll(hls);
            }
        } catch (Exception e) {
            errors.add("play: " + e.getMessage());
        }
        try {
            JSONObject body = new JSONObject().put("fids", new JSONArray().put(fid));
            JSONObject o = drive(API, "/file/download", "POST", body);
            JSONArray d = o.optJSONArray("data");
            if (d != null && d.length() > 0) {
                String url = d.optJSONObject(0).optString("download_url", "");
                if (!url.isEmpty()) out.add(new PlaySource(url, "下载直链", isHls(url, "")));
            }
        } catch (Exception e) {
            errors.add("download: " + e.getMessage());
        }
        if (out.isEmpty()) throw new IOException("取播放地址失败: " + errors.toString());
        return out;
    }

    private static boolean isHls(String url, String format) {
        return "m3u8".equalsIgnoreCase(format) || url.toLowerCase().contains(".m3u8");
    }

    private static int rank(String label) {
        if (label.contains("4K")) return 6;
        if (label.contains("2K")) return 5;
        if (label.contains("超清")) return 4;
        if (label.contains("高清")) return 3;
        if (label.contains("标清")) return 2;
        if (label.contains("流畅")) return 1;
        return 0;
    }

    private static String labelOf(String res) {
        switch (res) {
            case "low": return "流畅";
            case "normal": return "标清";
            case "high": return "高清";
            case "super": return "超清";
            case "2k": return "2K";
            case "4k": return "4K";
            default: return res.isEmpty() ? "转码" : res;
        }
    }

    // ---------- HTTP 底层 ----------
    private static class Resp {
        int code;
        String body = "";
        List<String> setCookies = new ArrayList<>();
    }

    private Resp http(String url, String method, String jsonBody) throws IOException {
        // 手动跟随重定向：夸/克会在 302 的中间响应里下 Cookie，自动跟随会丢掉
        String current = url;
        String m = method;
        String body = jsonBody;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod(m);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("Accept", "application/json, text/plain, */*");
                conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
                conn.setRequestProperty("User-Agent", UA);
                conn.setRequestProperty("Referer", REFERER);
                String ck = cookie();
                if (!ck.isEmpty()) conn.setRequestProperty("Cookie", ck);
                if (body != null) {
                    conn.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
                    conn.setDoOutput(true);
                    OutputStream os = conn.getOutputStream();
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                    os.close();
                }
                Resp r = new Resp();
                r.code = conn.getResponseCode();
                InputStream is = r.code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                r.body = is == null ? "" : new String(readAll(is), StandardCharsets.UTF_8);
                Map<String, List<String>> headers = conn.getHeaderFields();
                for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getKey().equalsIgnoreCase("Set-Cookie") && e.getValue() != null) {
                        r.setCookies.addAll(e.getValue());
                    }
                }
                applyCookies(r.setCookies);
                if (r.code == 301 || r.code == 302 || r.code == 303 || r.code == 307 || r.code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) return r;
                    current = new URL(new URL(current), loc).toString();
                    if (r.code == 303 || ((r.code == 301 || r.code == 302) && "POST".equals(m))) {
                        m = "GET";
                        body = null;
                    }
                    continue;
                }
                return r;
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("重定向次数过多");
    }

    private JSONObject drive(String base, String path, String method, JSONObject body) throws Exception {
        String sep = path.contains("?") ? "&" : "?";
        String url = base + path + sep + "pr=ucpro&fr=pc";
        Resp r = http(url, method, body == null ? null : body.toString());
        if (r.code < 200 || r.code >= 300) {
            throw new IOException("HTTP " + r.code + ": " + brief(r.body));
        }
        JSONObject o = new JSONObject(r.body);
        int code = o.optInt("code", 0);
        int status = o.optInt("status", 0);
        if (code != 0 || status >= 400) {
            throw new IOException("(" + status + "/" + code + ") "
                    + o.optString("message", o.optString("msg", brief(r.body))));
        }
        return o;
    }

    private static String brief(String s) { return s.length() > 200 ? s.substring(0, 200) : s; }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        return bos.toByteArray();
    }

    private synchronized void applyCookies(List<String> setCookies) {
        boolean changed = false;
        for (String sc : setCookies) {
            String pair = sc.split(";", 2)[0].trim();
            int eq = pair.indexOf('=');
            if (eq < 1) continue;
            String k = pair.substring(0, eq).trim();
            String v = pair.substring(eq + 1).trim();
            if (k.isEmpty() || v.isEmpty()) continue;
            String next = setCookieValue(cookie, k, v);
            if (!next.equals(cookie)) { cookie = next; changed = true; }
        }
        if (changed) prefs.setCookie(cookie);
    }

    private static String setCookieValue(String src, String key, String value) {
        List<String> parts = new ArrayList<>();
        boolean found = false;
        if (src == null) src = "";
        for (String p : src.split(";")) {
            String kv = p.trim();
            if (kv.isEmpty()) continue;
            int eq = kv.indexOf('=');
            if (eq > 0 && kv.substring(0, eq).equals(key)) {
                parts.add(key + "=" + value);
                found = true;
            } else {
                parts.add(kv);
            }
        }
        if (!found) parts.add(key + "=" + value);
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(p);
        }
        return sb.toString();
    }

    private static String htmlUnescape(String s) {
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ");
    }
}
