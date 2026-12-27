package cn.duncan.quarktv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

public class Prefs {
    private static final String NAME = "quarktv";
    private static final int RECENT_MAX = 3;
    private static final SimpleDateFormat WATCHED_DATE =
            new SimpleDateFormat("yyyy.MM.dd", Locale.CHINA);
    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public String cookie() { return sp.getString("cookie", ""); }
    public void setCookie(String v) { sp.edit().putString("cookie", v == null ? "" : v).apply(); }

    public String nickname() { return sp.getString("nickname", ""); }
    public void setNickname(String v) { sp.edit().putString("nickname", v == null ? "" : v).apply(); }

    public long lastPosition(String fid) { return sp.getLong("pos_" + fid, 0L); }
    public void setLastPosition(String fid, long pos) {
        sp.edit().putLong("pos_" + fid, pos < 0 ? 0 : pos).apply();
    }

    // ---------- 亮度档位（应用内遮罩，跨视频保留） ----------

    /** 默认 100%（档位索引 5，见 PlayerActivity.BRIGHTNESS_LEVELS） */
    public int brightnessIndex() { return sp.getInt("brightness_idx", 5); }
    public void setBrightnessIndex(int idx) { sp.edit().putInt("brightness_idx", idx).apply(); }

    // ---------- 100% 播完标记（真正播到片尾，用于自动下一集筛选） ----------

    public boolean played100(String fid) {
        if (fid == null || fid.length() == 0) return false;
        return sp.getBoolean("full_" + fid, false);
    }

    public void markPlayed100(String fid) {
        if (fid == null || fid.length() == 0) return;
        sp.edit().putBoolean("full_" + fid, true).apply();
    }

    // ---------- 看完标记（播放到 95% 自动标记） ----------

    /** 返回看完日期「yyyy.MM.dd」；没看过返回空串。 */
    public String watchedDate(String fid) {
        if (fid == null || fid.length() == 0) return "";
        return sp.getString("watched_" + fid, "");
    }

    public boolean isWatched(String fid) { return watchedDate(fid).length() > 0; }

    /** 只写一次：第一次看到 95% 的日期就是完成日期，重看不覆盖。 */
    public boolean markWatched(String fid) {
        if (fid == null || fid.length() == 0 || isWatched(fid)) return false;
        String date = WATCHED_DATE.format(new Date());
        sp.edit().putString("watched_" + fid, date).apply();
        return true;
    }

    // ---------- 最近观看 ----------

    public static class Recent {
        public String fid = "";
        public String name = "";
        public String pdir = "";
        public ArrayList<String> epFids = new ArrayList<String>();
        public ArrayList<String> epNames = new ArrayList<String>();
    }

    /** 最近播放过的视频，最新在前，最多 3 条。 */
    public ArrayList<Recent> recent() {
        ArrayList<Recent> out = new ArrayList<Recent>();
        String s = sp.getString("recent", "");
        if (s.length() == 0) return out;
        try {
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length() && out.size() < RECENT_MAX; i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                Recent r = new Recent();
                r.fid = o.optString("fid", "");
                r.name = o.optString("name", "");
                r.pdir = o.optString("pdir", "");
                JSONArray f = o.optJSONArray("f");
                JSONArray n = o.optJSONArray("n");
                if (f != null && n != null) {
                    for (int j = 0; j < f.length() && j < n.length(); j++) {
                        r.epFids.add(f.optString(j, ""));
                        r.epNames.add(n.optString(j, ""));
                    }
                }
                if (r.fid.length() > 0) out.add(r);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** 打开视频时记一条，同 fid 去重并置顶；剧集列表一并保存，保证快捷入口也能选集。 */
    public void pushRecent(String fid, String name, String pdir,
                           ArrayList<String> epFids, ArrayList<String> epNames) {
        if (fid == null || fid.length() == 0) return;
        ArrayList<Recent> list = recent();
        ArrayList<Recent> out = new ArrayList<Recent>();
        Recent top = new Recent();
        top.fid = fid;
        top.name = name == null ? "" : name;
        top.pdir = pdir == null ? "" : pdir;
        if (epFids != null) top.epFids = new ArrayList<String>(epFids);
        if (epNames != null) top.epNames = new ArrayList<String>(epNames);
        out.add(top);
        for (Recent r : list) {
            if (!r.fid.equals(fid) && out.size() < RECENT_MAX) out.add(r);
        }
        try {
            JSONArray a = new JSONArray();
            for (Recent r : out) {
                JSONObject o = new JSONObject();
                o.put("fid", r.fid);
                o.put("name", r.name);
                o.put("pdir", r.pdir);
                JSONArray f = new JSONArray();
                JSONArray n = new JSONArray();
                for (int j = 0; j < r.epFids.size() && j < r.epNames.size(); j++) {
                    f.put(r.epFids.get(j));
                    n.put(r.epNames.get(j));
                }
                o.put("f", f);
                o.put("n", n);
                a.put(o);
            }
            sp.edit().putString("recent", a.toString()).apply();
        } catch (Exception ignored) { }
    }

    public void clear() { sp.edit().clear().apply(); }
}
