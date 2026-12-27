package cn.duncan.quarktv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private CloudApi api;
    private Prefs prefs;
    private final ExecutorService exec = Executors.newCachedThreadPool();
    private volatile boolean qrAlive = false;

    private FrameLayout root;
    /** 环境色彩底层：为整app的液态玻璃折射提供可折射的高透活力色 */
    private GlassKit.AmbientBackdropView ambient;
    private final GlassKit.Field glassField = new GlassKit.Field();
    private LinearLayout browserHeader;
    private ScrollView listScroll;
    private int lastFocusTop = -1;
    private boolean glassTickerRunning = false;
    private ImageView qrImage;
    private TextView statusText;
    private TextView pathText;
    private TextView accountText;
    private TextView countText;
    /** 层级可视化：大字「第 N 层」徽章 + 一排深度圆点，远看能数出走到第几层 */
    private TextView depthText;
    private LinearLayout depthDots;
    private LinearLayout listBox;

    /** 目录栈：{fid, name} */
    private final ArrayList<String[]> stack = new ArrayList<>();
    private boolean inBrowser = false;
    /** 根目录返回确认：2 秒内再按一次才退出 */
    private long lastBackPress = 0;
    /** 当前目录下的剧集（视频）列表 */
    private final ArrayList<String> epFids = new ArrayList<>();
    private final ArrayList<String> epNames = new ArrayList<>();
    /** 从播放器返回时刷新根目录的「最近观看」 */
    private boolean refreshOnResume = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLogger.init(this);
        CrashLogger.log("MainActivity.onCreate");
        api = new CloudApi(this);
        prefs = new Prefs(this);
        root = new FrameLayout(this);
        root.setBackgroundColor(color(R.color.bg));
        ambient = new GlassKit.AmbientBackdropView(this);
        setContentView(root);
        glassField.bind(root);
        if (api.hasLogin()) showBrowser(); else showLogin();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (refreshOnResume) {
            refreshOnResume = false;
            if (inBrowser && stack.size() == 1) loadDir();
        }
    }

    @Override
    protected void onDestroy() {
        CrashLogger.log("MainActivity.onDestroy");
        qrAlive = false;
        exec.shutdownNow();
        super.onDestroy();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
    private int color(int id) { return getResources().getColor(id); }

    // ==================== 通用组件 ====================
    private GradientDrawable shape(int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp((int) radiusDp));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    /** 选中与未选中都用同一个圆角半径，避免 StateListDrawable 焦点态变成直角 */
    private static final float ROW_RADIUS = 999f; // 胶囊形，等价 border-radius: 999px

    /** 高透标准玻璃底：不放实色、不放边框，靠环境色与焦点折射体现层级 */
    private GradientDrawable rowBg() {
        return shape(0x33FFFFFF, 0, ROW_RADIUS); // 高透：环境色与下层内容清晰可见
    }

    /**
     * 焦点 = 透明折射透镜：透出并轻微放大下层内容，不做蓝色填充；
     * 配合 setElevation 的右下阴影（左上角光源）拉开空间距离。
     */
    private void applyRowFocus(View v, boolean has) {
        v.setBackground(has
                ? new GlassKit.RefractionLens(glassField, v, GlassKit.CAPSULE, false)
                : rowBg());
        v.setElevation(has ? dp(6) : 0f);
        if (has) {
            int top = v.getTop();
            GlassKit.glide(v, 0f, top >= lastFocusTop ? dp(10) : -dp(10));
            lastFocusTop = top;
            scrollFocusIntoView(v);
        }
    }

    /** 上下切换文件/按钮时列表跟着平滑滑动，形成焦点位移交接 */
    private void scrollFocusIntoView(View v) {
        if (listScroll == null) return;
        final int y = v.getTop();
        final int h = v.getHeight();
        listScroll.post(new Runnable() {
            @Override public void run() {
                int sy = listScroll.getScrollY();
                int vh = listScroll.getHeight();
                if (y < sy + dp(8)) listScroll.smoothScrollTo(0, Math.max(0, y - dp(12)));
                else if (y + h > sy + vh - dp(8)) {
                    listScroll.smoothScrollTo(0, y + h - vh + dp(12));
                }
            }
        });
    }

    /** 图标块用 High transparency & Vibrant colors：文件夹橙、视频蓝，左上角打光 */
    private void applyIconFocus(ImageView iv, boolean has, boolean dir) {
        if (iv == null) return;
        if (has) {
            GradientDrawable g = new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    dir ? new int[]{0xFFFFB93B, 0xFFFF9500}
                        : new int[]{0xFF5AC8FA, 0xFF007AFF});
            g.setCornerRadius(dp(10));
            iv.setBackground(g);
        } else {
            iv.setBackground(shape(0x55E8F1FF, 0, 10));
        }
    }

    /** 焦点切换时提高文字对比（玻璃无蓝色实底，文字保持深色高可读） */
    private void setRowTextColor(View v, boolean focused) {
        if (!(v instanceof ViewGroup)) return;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c instanceof TextView) {
                ((TextView) c).setTextColor(focused ? 0xFF0A2540 : color(R.color.text));
            } else if (c instanceof ViewGroup) {
                setRowTextColor(c, focused);
            }
        }
    }

    private TextView label(String s, float sp, int c) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(c);
        return t;
    }

    private TextView button(String s, View.OnClickListener l) {
        TextView t = label(s, 18, color(R.color.text));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(18), 0, dp(18), 0);
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        t.setBackground(shape(0x33FFFFFF, 0, 999));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        lp.setMargins(0, 0, 0, dp(10));
        t.setLayoutParams(lp);
        t.setOnClickListener(l);
        t.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean has) {
                // 聚焦 = 透明折射透镜，不用蓝色实底、不用缩放动画
                t.setTextColor(has ? 0xFF0066CC : color(R.color.text));
                v.setBackground(has
                        ? new GlassKit.RefractionLens(glassField, v, GlassKit.CAPSULE, false)
                        : shape(0x33FFFFFF, 0, 999));
                v.setElevation(has ? dp(6) : 0f);
                if (has) {
                    int top = v.getTop();
                    GlassKit.glide(v, 0f, top >= lastFocusTop ? dp(8) : -dp(8));
                    lastFocusTop = top;
                }
            }
        });
        return t;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(0x2664748B);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        lp.setMargins(0, dp(12), 0, dp(12));
        v.setLayoutParams(lp);
        return v;
    }

    // ==================== 登录 ====================
    private void showLogin() {
        inBrowser = false;
        qrAlive = false;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setBackgroundColor(color(R.color.bg));
        box.setPadding(dp(30), dp(18), dp(30), dp(18));
        box.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout card = new FrameLayout(this);
        card.setBackground(shape(0x4DFFFFFF, 0, 20));
        card.setElevation(dp(10));
        card.setPadding(dp(8), dp(8), dp(8), dp(8));
        qrImage = new ImageView(this);
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        card.addView(qrImage, new FrameLayout.LayoutParams(dp(214), dp(214), Gravity.CENTER));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(230), dp(230));
        cp.setMargins(0, 0, dp(34), 0);
        box.addView(card, cp);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        right.addView(label("夸/克网盘 · 扫码登录", 26, color(R.color.text)));

        TextView hint = label("手机夸/克 App 打开「扫一扫」，扫描左侧二维码，\n"
                + "在手机上点「确认登录」。二维码 5 分钟有效。\n"
                + "登录凭据只保存在这台电视本机。", 16, color(R.color.sub));
        hint.setLineSpacing(dp(3), 1f);
        hint.setPadding(0, dp(12), 0, dp(14));
        right.addView(hint);

        statusText = label("正在获取二维码...", 18, color(R.color.accent));
        statusText.setPadding(0, 0, 0, dp(14));
        right.addView(statusText);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        TextView b1 = button("刷新二维码", new View.OnClickListener() {
            @Override public void onClick(View v) { startQr(); }
        });
        TextView b2 = button("手动填入 Cookie", new View.OnClickListener() {
            @Override public void onClick(View v) { showCookieDialog(); }
        });
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        bp.setMargins(0, 0, dp(10), 0);
        b1.setLayoutParams(bp);
        b2.setLayoutParams(new LinearLayout.LayoutParams(0, dp(44), 1f));
        btns.addView(b1);
        btns.addView(b2);
        right.addView(btns);

        box.addView(right);

        root.removeAllViews();
        root.addView(ambient, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(box);
        startGlassTicker();
        startQr();
    }

    private void startQr() {
        qrAlive = false;
        setStatus("正在获取登录二维码...");
        exec.execute(new Runnable() {
            @Override public void run() {
                try {
                    final CloudApi.Login l = api.newQrCode();
                    final Bitmap bmp = QrEncoder.encode(l.qrUrl, 480);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (isFinishing()) return;
                            qrImage.setImageBitmap(bmp);
                            setStatus("请用夸/克 App 扫码，并在手机上确认登录");
                            startPolling(l.token);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() { setStatus("获取二维码失败：" + e.getMessage()); }
                    });
                }
            }
        });
    }

    private void startPolling(final String token) {
        qrAlive = true;
        exec.execute(new Runnable() {
            @Override public void run() {
                long deadline = System.currentTimeMillis() + 5 * 60 * 1000L;
                while (qrAlive && System.currentTimeMillis() < deadline) {
                    try {
                        final CloudApi.PollResult p = api.poll(token);
                        if (p.status == 2000000 && p.st != null && !p.st.isEmpty()) {
                            final String nick = api.exchangeTicket(p.st);
                            prefs.setNickname(nick);
                            runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    qrAlive = false;
                                    if (api.hasLogin()) {
                                        toast("登录成功");
                                        showBrowser();
                                    } else {
                                        setStatus("换票成功但未拿到 Cookie，请用「手动填入 Cookie」");
                                    }
                                }
                            });
                            return;
                        }
                        final String msg = CloudApi.pollStatusText(p.status);
                        runOnUiThread(new Runnable() {
                            @Override public void run() { setStatus(msg); }
                        });
                        if (p.status == 50004002 || p.status == 50004003 || p.status == 50004004) {
                            runOnUiThread(new Runnable() {
                                @Override public void run() { setStatus(msg + "，点「刷新二维码」重试"); }
                            });
                            return;
                        }
                    } catch (final Exception e) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() { setStatus("轮询异常：" + e.getMessage()); }
                        });
                    }
                    try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
                }
                if (qrAlive) runOnUiThread(new Runnable() {
                    @Override public void run() { setStatus("二维码已超时，点「刷新二维码」重试"); }
                });
            }
        });
    }

    private void showCookieDialog() {
        final android.app.Dialog d = new android.app.Dialog(this);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(0x00000000));
        }

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(32), dp(26), dp(32), dp(24));
        box.setBackground(new GlassKit.RefractionLens(glassField, box, 26, false));
        box.setElevation(dp(12));

        TextView title = label("手动填入 Cookie", 22, color(R.color.text));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        TextView msg = label("非官方接口失效时的备用登录方式。Cookie 仅存本机。", 15, color(R.color.sub));
        msg.setPadding(0, dp(8), 0, dp(14));
        box.addView(msg);

        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setHint("粘贴浏览器 F12 里网盘网页请求的完整 Cookie");
        et.setText(api.cookie());
        et.setTextSize(14);
        et.setTextColor(color(R.color.text));
        et.setBackground(shape(0x55FFFFFF, 0, 14));
        et.setPadding(dp(14), dp(10), dp(14), dp(10));
        box.addView(et, new LinearLayout.LayoutParams(dp(560), dp(56)));

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(18), 0, 0);
        TextView ok = button("保存并登录", new View.OnClickListener() {
            @Override public void onClick(View v) {
                api.setCookie(et.getText().toString());
                prefs.setNickname("");
                d.dismiss();
                if (api.hasLogin()) showBrowser(); else toast("Cookie 里没有 __pus / __puus");
            }
        });
        TextView cancel = button("取消", new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(0, dp(48), 1f);
        bl.setMargins(0, 0, dp(12), 0);
        ok.setLayoutParams(bl);
        cancel.setLayoutParams(new LinearLayout.LayoutParams(0, dp(48), 1f));
        btns.addView(ok);
        btns.addView(cancel);
        box.addView(btns);

        d.setContentView(box);
        d.show();
    }

    private void setStatus(String s) { if (statusText != null) statusText.setText(s); }

    // ==================== 文件浏览 ====================
    private void showBrowser() {
        inBrowser = true;
        qrAlive = false;
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0x00000000); // 透出环境色彩底层

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        browserHeader = header;
        header.setBackgroundColor(0x00000000);
        header.setElevation(dp(10)); // 分层架构：顶栏浮在内容层上方
        header.setPadding(dp(26), dp(10), dp(26), dp(12));

        // 左列：第一行（品牌 + 第 N 层徽章 + 深度圆点），第二行（面包屑路径）
        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        TextView brand = label("夸夸 TV", 24, color(R.color.text));
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        row1.addView(brand);

        depthText = label("第 1 层", 18, 0xFF007AFF);
        depthText.setTypeface(Typeface.DEFAULT_BOLD);
        depthText.setBackground(new GlassKit.RefractionLens(glassField, depthText, GlassKit.CAPSULE, false));
        depthText.setPadding(dp(14), dp(4), dp(14), dp(4));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.setMargins(dp(16), 0, 0, 0);
        row1.addView(depthText, dlp);

        depthDots = new LinearLayout(this);
        depthDots.setOrientation(LinearLayout.HORIZONTAL);
        depthDots.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams dotsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dotsLp.setMargins(dp(14), 0, 0, 0);
        row1.addView(depthDots, dotsLp);
        leftCol.addView(row1);

        pathText = label("我的网盘", 18, color(R.color.accent));
        pathText.setSingleLine(true);
        pathText.setEllipsize(TextUtils.TruncateAt.START); // 路径过长时优先保留当前层目录名
        pathText.setPadding(0, dp(8), 0, 0);
        leftCol.addView(pathText);
        header.addView(leftCol);

        countText = label("", 15, color(R.color.sub));
        header.addView(countText);
        accountText = label("", 15, color(R.color.sub));
        accountText.setPadding(dp(18), 0, 0, 0);
        header.addView(accountText);
        header.setMinimumHeight(dp(88));
        page.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        View sep = new View(this);
        sep.setBackgroundColor(0x3364748B);
        page.addView(sep, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setPadding(dp(26), dp(18), dp(22), dp(12));

        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setPadding(0, 0, dp(22), 0);
        side.setLayoutParams(new LinearLayout.LayoutParams(dp(210), LinearLayout.LayoutParams.MATCH_PARENT));
        side.addView(button("返回上级", new View.OnClickListener() {
            @Override public void onClick(View v) { goUp(); }
        }));
        side.addView(button("刷新目录", new View.OnClickListener() {
            @Override public void onClick(View v) { loadDir(); }
        }));
        side.addView(button("重新扫码", new View.OnClickListener() {
            @Override public void onClick(View v) { api.logout(); stack.clear(); showLogin(); }
        }));
        body.addView(side);

        ScrollView scroll = new ScrollView(this);
        listScroll = scroll;
        scroll.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        scroll.setClipToPadding(false);
        scroll.setPadding(0, 0, dp(10), 0);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        body.addView(scroll);
        page.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        root.removeAllViews();
        root.addView(ambient, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(page);
        root.post(new Runnable() {
            @Override public void run() {
                if (browserHeader != null) {
                    // 顶栏也是一层高透折射玻璃，与内容层拉开空间距离
                    browserHeader.setBackground(new GlassKit.RefractionLens(
                            glassField, browserHeader, 20, false));
                }
            }
        });
        startGlassTicker();
        String nick = prefs.nickname();
        accountText.setText(nick.isEmpty() ? "已登录" : nick);
        if (stack.isEmpty()) stack.add(new String[]{"0", "我的网盘"});
        loadDir();
    }

    /** 实时刷新玻璃背景场，使聚焦折射透镜反映下方真实画面（频率 400ms，1/6 分辨率） */
    private void startGlassTicker() {
        if (glassTickerRunning) return;
        glassTickerRunning = true;
        root.post(new Runnable() {
            @Override public void run() {
                if (isFinishing()) { glassTickerRunning = false; return; }
                if (inBrowser) glassField.refresh(ambient, listBox);
                else glassField.refresh(ambient);
                root.invalidate();
                root.postDelayed(this, 400);
            }
        });
    }

    private void loadDir() {
        final String fid = stack.get(stack.size() - 1)[0];
        updatePathHeader();
        countText.setText("");
        listBox.removeAllViews();
        listBox.addView(fileRow("加载中...", false, null));
        exec.execute(new Runnable() {
            @Override public void run() {
                try {
                    final List<CloudApi.QFile> files = api.list(fid);
                    CrashLogger.log("loadDir ok fid=" + fid + " count=" + files.size());
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!inBrowser || !stack.get(stack.size() - 1)[0].equals(fid)) return;
                            listBox.removeAllViews();
                            int focusIdx = 0;
                            if (stack.size() == 1) {
                                View recent = buildRecentSection();
                                if (recent != null) {
                                    listBox.addView(recent);
                                    focusIdx = 1; // 焦点落在第一个普通文件行
                                }
                            }
                            if (files.isEmpty()) {
                                listBox.addView(fileRow("（这个目录是空的）", false, null));
                                countText.setText("0 项");
                                return;
                            }
                            epFids.clear();
                            epNames.clear();
                            int videos = 0;
                            for (CloudApi.QFile f : files) {
                                boolean v = !f.dir && isVideo(f.name);
                                listBox.addView(fileRow(label(f), v, f));
                                if (v) { epFids.add(f.fid); epNames.add(f.name); videos++; }
                            }
                            countText.setText(files.size() + " 项 · " + videos + " 个视频");
                            listBox.getChildAt(Math.min(focusIdx, listBox.getChildCount() - 1)).requestFocus();
                        }
                    });
                } catch (final Exception e) {
                    CrashLogger.logThrowable("loadDir failed fid=" + fid, e);
                    final String msg = e.getMessage() == null ? "未知错误" : e.getMessage();
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!inBrowser) return;
                            listBox.removeAllViews();
                            listBox.addView(fileRow("加载失败：" + msg, false, null));
                            if (msg.contains("require login") || msg.contains("31001") || msg.contains("401")) {
                                listBox.addView(fileRow("[登录已失效] 点这里重新扫码", false,
                                        specialFile("__relogin__")));
                            }
                            listBox.addView(fileRow("[重试]", false, specialFile("__retry__")));
                            listBox.getChildAt(0).requestFocus();
                        }
                    });
                }
            }
        });
    }

    private static CloudApi.QFile specialFile(String fid) {
        CloudApi.QFile f = new CloudApi.QFile();
        f.fid = fid;
        f.name = "";
        f.dir = true;
        return f;
    }

    /** 顶栏层级可视化：大字「第 N 层」+ 深度圆点 + 面包屑路径，远看能直接数出层级 */
    private void updatePathHeader() {
        int depth = stack.size();
        if (depth == 0) depth = 1;
        depthText.setText("第 " + depth + " 层");
        pathText.setText(breadcrumb());

        depthDots.removeAllViews();
        int shown = Math.min(depth, 8);
        for (int i = 0; i < shown; i++) {
            boolean cur = i == depth - 1;
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(cur ? 0xFF007AFF : 0x66A8B8CC);
            int sz = cur ? dp(12) : dp(9);
            View d = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sz, sz);
            lp.setMargins(0, 0, dp(6), 0);
            d.setLayoutParams(lp);
            d.setBackground(g);
            depthDots.addView(d);
        }
        if (depth > 8) depthDots.addView(label("+" + (depth - 8), 14, color(R.color.sub)));
        CrashLogger.log("path depth=" + depth + " path=" + pathOf());
    }

    /** 面包屑：分隔符浅灰，当前层蓝色加粗，上级深灰 */
    private CharSequence breadcrumb() {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (int i = 0; i < stack.size(); i++) {
            if (i > 0) {
                int s = sb.length();
                sb.append("  ›  ");
                sb.setSpan(new ForegroundColorSpan(0xFF9AA9BF), s, sb.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            int s = sb.length();
            sb.append(stack.get(i)[1]);
            boolean cur = i == stack.size() - 1;
            sb.setSpan(new ForegroundColorSpan(cur ? 0xFF0060D0 : 0xFF5A6B82), s, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (cur) sb.setSpan(new StyleSpan(Typeface.BOLD), s, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb.length() == 0 ? "我的网盘" : sb;
    }

    private String pathOf() {
        StringBuilder sb = new StringBuilder();
        for (String[] s : stack) sb.append(" / ").append(s[1]);
        return sb.length() == 0 ? "/" : sb.substring(3);
    }

    /** 根目录顶部的「最近观看」：最多 3 个卡片，点一下直接播放 */
    private View buildRecentSection() {
        ArrayList<Prefs.Recent> items = prefs.recent();
        if (items.isEmpty()) return null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        boxLp.setMargins(0, 0, 0, dp(14));
        box.setLayoutParams(boxLp);

        TextView h = label("最近观看", 18, color(R.color.text));
        h.setTypeface(Typeface.DEFAULT_BOLD);
        h.setPadding(0, 0, 0, dp(8));
        box.addView(h);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < items.size(); i++) {
            View card = recentCard(items.get(i));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(92), 1f);
            lp.setMargins(0, 0, dp(12), 0);
            row.addView(card, lp);
        }
        box.addView(row);
        return box;
    }

    private View recentCard(final Prefs.Recent item) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(rowBg());
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setPadding(dp(14), dp(10), dp(14), dp(10));

        final ImageView icon = new ImageView(this);
        icon.setImageDrawable(new SkeuoDrawable(false));
        icon.setScaleType(ImageView.ScaleType.FIT_XY);
        icon.setBackground(shape(0x55E8F1FF, 0, 10));
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(52), dp(46)));
        card.addView(icon);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), 0, 0, 0);
        TextView t = label(item.name, 17, color(R.color.text));
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        String watched = prefs.watchedDate(item.fid);
        if (watched.length() > 0) {
            TextView w = label("已看完 " + watched, 12, color(R.color.accent));
            w.setSingleLine(true);
            col.addView(w, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        card.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openRecent(item); }
        });
        card.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean has) {
                setRowTextColor(v, has);
                applyRowFocus(v, has);
                applyIconFocus(icon, has, false);
            }
        });
        return card;
    }

    private void openRecent(Prefs.Recent item) {
        CrashLogger.log("openRecent fid=" + item.fid + " name=" + item.name);
        refreshOnResume = true;
        Intent i = new Intent(this, PlayerActivity.class);
        i.putExtra("fid", item.fid);
        i.putExtra("name", item.name);
        i.putStringArrayListExtra("ep_fids", new ArrayList<String>(item.epFids));
        i.putStringArrayListExtra("ep_names", new ArrayList<String>(item.epNames));
        i.putExtra("ep_index", item.epFids.indexOf(item.fid));
        startActivity(i);
    }

    private String label(CloudApi.QFile f) {
        String size = (!f.dir && f.size > 0) ? "   " + humanSize(f.size) : "";
        return f.name + size;
    }

    private static String humanSize(long n) {
        if (n < 1024) return n + "B";
        if (n < 1024 * 1024) return String.format("%.1fK", n / 1024.0);
        if (n < 1024L * 1024 * 1024) return String.format("%.1fM", n / 1048576.0);
        return String.format("%.2fG", n / 1073741824.0);
    }

    private static boolean isVideo(String name) {
        String n = name.toLowerCase();
        String[] exts = {".mp4", ".mkv", ".avi", ".mov", ".m4v", ".ts", ".webm",
                ".flv", ".rmvb", ".wmv", ".mpg", ".mpeg", ".3gp", ".m3u8"};
        for (String ext : exts) if (n.endsWith(ext)) return true;
        return false;
    }

    private View fileRow(String text, boolean video, final CloudApi.QFile f) {
        boolean special = f != null && f.fid.startsWith("__");
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // 行高 / 图标 / 字号按同一比例放大（约 1.26×），图标保持原有宽高比不变形
        row.setPadding(dp(16), dp(8), dp(18), dp(8));
        row.setFocusable(f != null);
        row.setFocusableInTouchMode(f != null);
        if (f != null) row.setBackground(rowBg());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(58));
        lp.setMargins(0, 0, 0, dp(7));
        row.setLayoutParams(lp);

        final ImageView[] iconHolder = new ImageView[1];
        if (f != null && !special) {
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(new SkeuoDrawable(f.dir));
            icon.setScaleType(ImageView.ScaleType.FIT_XY);
            icon.setBackground(shape(0x55E8F1FF, 0, 10));
            icon.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(43)));
            iconHolder[0] = icon;
            row.addView(icon);
        } else {
            View spacer = new View(this);
            spacer.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(43)));
            row.addView(spacer);
        }

        MarqueeTextView t = new MarqueeTextView(this);
        t.setText(text);
        t.setTextSize(21);
        t.setTextColor(color(R.color.text));
        t.setPadding(dp(16), 0, 0, 0);
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (f != null && !f.dir && !special) {
            String watched = video ? prefs.watchedDate(f.fid) : "";
            if (watched.length() > 0) {
                TextView w = label("已看完 " + watched, 13, color(R.color.accent));
                w.setPadding(dp(8), 0, 0, 0);
                row.addView(w);
            } else {
                row.addView(label(video ? "视频" : "文件", 15, color(R.color.sub)));
            }
        }
        if (f != null) {
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { open(f); }
            });
            row.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override public void onFocusChange(View v, boolean has) {
                    setRowTextColor(v, has);
                    applyRowFocus(v, has);
                    applyIconFocus(iconHolder[0], has, f.dir);
                    t.setMarqueeActive(has); // 放不下的文件名在选中行左右慢慢飘动
                }
            });
            // 焦点反馈只用背景色/文字色，不缩放：Android 6 硬件加速下缩放会把圆角栅格化成直角
        }
        return row;
    }

    private void open(CloudApi.QFile f) {
        if ("__relogin__".equals(f.fid)) {
            api.logout(); stack.clear(); showLogin(); return;
        }
        if ("__retry__".equals(f.fid)) { loadDir(); return; }
        if (f.dir) {
            stack.add(new String[]{f.fid, f.name});
            loadDir();
        } else if (isVideo(f.name)) {
            CrashLogger.log("openVideo fid=" + f.fid + " name=" + f.name);
            Intent i = new Intent(this, PlayerActivity.class);
            i.putExtra("fid", f.fid);
            i.putExtra("name", f.name);
            i.putStringArrayListExtra("ep_fids", new ArrayList<String>(epFids));
            i.putStringArrayListExtra("ep_names", new ArrayList<String>(epNames));
            i.putExtra("ep_index", epFids.indexOf(f.fid));
            prefs.pushRecent(f.fid, f.name, stack.get(stack.size() - 1)[0], epFids, epNames);
            refreshOnResume = true;
            startActivity(i);
        } else {
            toast("只支持播放视频文件");
        }
    }

    private void goUp() {
        if (stack.size() > 1) { stack.remove(stack.size() - 1); loadDir(); }
        else toast("已经在根目录");
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    /** TV 键：结束整个 app，电视回到桌面视频首页 */
    public static void exitToTvHome(Activity a) {
        CrashLogger.log("exitToTvHome by TV key");
        // 显式把小米桌面主页 task 带到前台（标准 HOME intent 会被 HOME_STATE 权限拒绝）
        try {
            Intent h = new Intent();
            h.setClassName("com.mitv.tvhome", "com.mitv.tvhome.MainActivity");
            h.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            a.startActivity(h);
        } catch (Exception e) {
            CrashLogger.logThrowable("mitv home failed", e);
            try {
                Intent home = new Intent(Intent.ACTION_MAIN);
                home.addCategory(Intent.CATEGORY_HOME);
                home.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                a.startActivity(home);
            } catch (Exception ignored) { }
        }
        a.finishAffinity();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int k = event.getKeyCode();
            if (k == KeyEvent.KEYCODE_GUIDE || k == KeyEvent.KEYCODE_TV
                    || k == KeyEvent.KEYCODE_DVR || k == KeyEvent.KEYCODE_TV_INPUT) {
                exitToTvHome(this);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode != KeyEvent.KEYCODE_BACK && keyCode != KeyEvent.KEYCODE_ESCAPE) {
            return super.onKeyDown(keyCode, event);
        }
        long now = System.currentTimeMillis();
        boolean doubleBack = now - lastBackPress < 2000;
        lastBackPress = now;

        // 子目录：默认一级一级返回；2 秒内连按两次直接回到最上层
        if (inBrowser && stack.size() > 1) {
            if (doubleBack) {
                CrashLogger.log("double back -> root from depth=" + stack.size());
                while (stack.size() > 1) stack.remove(stack.size() - 1);
                loadDir();
                lastBackPress = 0; // 到顶后重新计数，下一次返回才退出
                toast("已回到最上层");
            } else {
                goUp();
            }
            return true;
        }
        // 最上层：连按回到顶部的那一次只提示，不再退出；停一下再按一次才退出软件
        if (doubleBack) {
            lastBackPress = 0;
            toast("已是最上层，再按一次退出");
            return true;
        }
        CrashLogger.log("MainActivity exit by back at root");
        finish();
        return true;
    }
}
