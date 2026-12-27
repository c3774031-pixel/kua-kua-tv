package cn.duncan.quarktv;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 夸夸 TV 播放器。
 *
 * 遥控器 2pro 三层焦点（Apple HIG 渐进式披露）：
 *   L0 画面层   左右快进快退，中间播放/暂停，上加音量
 *   L1 进度条层 左右「回看 / 看后面内容」滑动时间轨迹，下进入按钮层
 *   L2 按钮层   左右选按钮，中间执行；只有点击「亮度 / 选集」才右弹玻璃菜单
 *   PANEL 右侧玻璃菜单  上下选模块化卡片，中间键才真正切换
 *
 * 所有操作（播放/暂停、快进快退、滑动进度、音量、按钮选中）都在视频上方
 * 淡出 Apple 玻璃图标提示：显示 0.5s，再慢慢淡出 0.5s。
 */
public class PlayerActivity extends Activity {

    private static final int LAYER_SCREEN = 0;
    private static final int LAYER_SEEK = 1;
    private static final int LAYER_BUTTONS = 2;

    private static final int PANEL_NONE = 0;
    private static final int PANEL_BRIGHTNESS = 1;
    private static final int PANEL_EPISODE = 2;

    private static final int ICON_PLAY = 0;
    private static final int ICON_PAUSE = 1;
    private static final int ICON_REWIND = 2;
    private static final int ICON_FORWARD = 3;
    private static final int ICON_VOLUME = 4;
    private static final int ICON_SEEK = 5;
    private static final int ICON_LIST = 6;
    private static final int ICON_BRIGHTNESS = 7;
    private static final int ICON_MUTE = 10;

    /** 焦点切换反馈用的功能名，不显示在控制条上 */
    private static final String[] CHIP_NAMES =
            {"后退", "暂停", "快进", "选集", "亮度"};
    private static final int[] CHIP_ICONS = {
            ICON_REWIND, ICON_PLAY, ICON_FORWARD, ICON_LIST, ICON_BRIGHTNESS};

    /** 亮度档位：只改本应用窗口亮度，不动系统亮度设置 */
    private static final float[] BRIGHTNESS_LEVELS = {
            0.25f, 0.40f, 0.55f, 0.70f, 0.85f, 1.00f};

    private CloudApi api;
    private Prefs prefs;
    private String fid;
    private String title;
    private List<CloudApi.PlaySource> sources;
    private int sourceIndex = 0;
    /** 音量 0~1.5（0% 静音，100% 原声，150% 软件放大） */
    private float volume = 1.0f;
    private final GainAudioProcessor gainProcessor = new GainAudioProcessor();

    private ArrayList<String> epFids = new ArrayList<String>();
    private ArrayList<String> epNames = new ArrayList<String>();
    private int epIndex = -1;

    private ExoPlayer player;
    private SurfaceView surface;
    private FrameLayout root;
    /** 亮度遮罩：盖在视频上、控件下。小米电视忽略窗口 screenBrightness，只能靠它调暗画面 */
    private View dimView;
    private int brightnessIdx = 5;
    private View scrim;
    /** 右侧菜单背后的连续渐变毛玻璃：模糊下层时间轴而不是盖一块矩形玻璃 */
    private GlassKit.GradientFrostView panelScrim;
    /** 实时背景折射场：所有玻璃透镜共用同一份模糊背景 */
    private final GlassKit.Field glassField = new GlassKit.Field();
    private LinearLayout controls;
    private LinearLayout seekLayer;
    private LinearLayout btnRow;
    private MarqueeTextView titleText;
    private TextView timeText;
    private TextView durationText;
    private TextView muteBadge;
    /** 屏幕最上方的小号系统时间（24 小时制），操作控制条时显示 */
    private TextView clockText;
    private final SimpleDateFormat clockFmt = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            if (clockText != null && clockText.getVisibility() == View.VISIBLE) {
                clockText.setText(clockFmt.format(new Date()));
            }
            ui.postDelayed(this, 1000);
        }
    };
    private SeekView seek;
    /** 纯图标按钮（参考横屏视频 App 控制条） */
    private final ArrayList<View> chips = new ArrayList<View>();
    private final ArrayList<IconView> chipIcons = new ArrayList<IconView>();

    private IconView playIcon;

    /** 视频上方的 Apple 玻璃操作反馈（图标 + 文字） */
    private LinearLayout actionToast;
    private IconView toastIcon;
    private TextView toastText;

    /** 右侧玻璃菜单 */
    private LinearLayout sidePanel;
    private TextView panelTitle;
    private ScrollView panelScroll;
    private LinearLayout panelItems;
    private final ArrayList<View> panelRows = new ArrayList<View>();
    private final ArrayList<TextView> panelBadges = new ArrayList<TextView>();
    private int panelType = PANEL_NONE;
    private int panelIndex = 0;

    private int focusLayer = LAYER_SCREEN;
    /** 菜单栏由 3 横线键呼出后置位，期间不做 2 秒自动隐藏，只有再按该键才隐藏 */
    private boolean menuPinned = false;
    private int chipIndex = 0;
    /** 记录上一次焦点位置，用于给出方向性的滑入动画 */
    private int lastFocusChip = -1;
    private int lastPanelIndex = -1;
    private int lastFocusLayer = -1;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newCachedThreadPool();

    private long lastAction = 0;
    private long lastSave = 0;
    private long pendingSeek = 0;
    private long resumePos = 0;
    private boolean resumeApplied = false;
    private String status = "正在解析播放地址...";

    /** 续播确认：READY 后弹提示，2 秒内点中间键才续播，否则从头播 */
    private boolean resumeConfirmPending = false;
    private LinearLayout resumePrompt;
    private TextView resumePromptText;
    /** 播完后的自动下一集确认：5 秒倒计时，可选「取消」或「播放」 */
    private boolean nextConfirmPending = false;
    private int nextEpIndex = -1;
    private int nextCountdown = 5;
    /** 绝对截止时间戳：倒计时按真实时间走，startTicker 兜底，避免任何 tick 丢失导致必须按遥控器 */
    private long nextConfirmDeadline = 0;
    /** 0 = 取消（默认焦点，按中间键即取消退出），1 = 立即播放下一集 */
    private int nextChoice = 0;
    private LinearLayout nextPrompt;
    private MarqueeTextView nextPromptText;
    private TextView nextPromptCountdown;
    private TextView nextCancelBtn;
    private TextView nextPlayBtn;
    private final Runnable nextTick = new Runnable() {
        @Override public void run() {
            if (!nextConfirmPending || activityStopped || isFinishing()) return;
            long left = nextConfirmDeadline - System.currentTimeMillis();
            int sec = (int) Math.ceil(left / 1000.0);
            if (sec <= 0) {
                CrashLogger.log("nextTick timeout -> confirmNextEpisode");
                confirmNextEpisode();
                return;
            }
            nextCountdown = sec;
            nextPromptCountdown.setText(sec + " 秒后自动播放");
            ui.postDelayed(this, 250);
        }
    };
    private final Runnable resumeTimeout = new Runnable() {
        @Override public void run() {
            if (!resumeConfirmPending || activityStopped || isFinishing()) return;
            resumeConfirmPending = false;
            if (resumePrompt != null) resumePrompt.setVisibility(View.GONE);
            showAction(ICON_PLAY, "从头播放");
        }
    };

    private void cancelResumeConfirm() {
        if (!resumeConfirmPending) return;
        resumeConfirmPending = false;
        ui.removeCallbacks(resumeTimeout);
        if (resumePrompt != null) resumePrompt.setVisibility(View.GONE);
    }

    /** 长按快进/快退：画面层左右键 3 秒、按钮层中间键 2 秒后执行 ±60 秒 */
    private static final int LONG_CHIP_CENTER = 1;
    private static final int LONG_SCREEN_DIR = 2;
    private Runnable longPressRunnable = null;
    private boolean longPressFired = false;
    /** 一次长按会话是否进行中：锁定方向，松手时即使焦点层已变也只做本次快进/快退 */
    private boolean longPressActive = false;
    private int longPressDir = 0;
    private int longPressSource = 0;

    /** 播放器世代 + 连续错误计数，防止旧 player 回调切源递归导致崩溃 */
    private int playerGeneration = 0;
    private int errorStreak = 0;
    private boolean activityStopped = false;
    /** 当前 player 属于哪一集：只有同一集切换播放源时才续接进度，切集绝不能带旧进度 */
    private String playSourceFid = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLogger.log("PlayerActivity.onCreate");
        api = new CloudApi(this);
        prefs = new Prefs(this);
        fid = getIntent().getStringExtra("fid");
        title = getIntent().getStringExtra("name");
        if (title == null) title = "视频";
        if (fid == null) { finish(); return; }
        ArrayList<String> f = getIntent().getStringArrayListExtra("ep_fids");
        ArrayList<String> n = getIntent().getStringArrayListExtra("ep_names");
        if (f != null && n != null && f.size() == n.size()) {
            epFids = f; epNames = n;
            sortEpisodes(); // 按文件名先后排序，自动下一集和选集顺序都以文件名为准
        } else {
            epIndex = -1;
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        surface = new SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 亮度遮罩：先铺在视频上，控件/面板在它之上，所以只压暗画面不影响菜单可读性
        dimView = new View(this);
        dimView.setBackgroundColor(0xFF000000);
        root.addView(dimView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        brightnessIdx = prefs.brightnessIndex();
        if (brightnessIdx < 0 || brightnessIdx >= BRIGHTNESS_LEVELS.length) brightnessIdx = 5;
        applyBrightness();

        // 底部柔和暗化渐变：取代原来包住整条控制栏的玻璃框，Apple 播放器式无边框悬浮控件
        scrim = new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0x80000000, 0x00000000}));
        scrim.setVisibility(View.GONE);
        root.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 右侧连续渐变毛玻璃：只模糊与子菜单重叠的下层控制区，柔和淡出、没有矩形玻璃边界
        panelScrim = new GlassKit.GradientFrostView(this, glassField, true);
        panelScrim.setFrostEnabled(false);
        root.addView(panelScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildControls();
        buildSidePanel();
        buildActionToast();
        buildResumePrompt();
        buildNextPrompt();
        buildMuteBadge();
        buildClock();
        setContentView(root);
        glassField.bind(root);

        resumePos = prefs.lastPosition(fid);
        resumeApplied = false;
        resolveAndPlay();
        lastAction = System.currentTimeMillis();
        startTicker();
        ui.post(clockTick);
    }

    /** 同文件夹剧集按文件名升序排（API 23 不能用 List.sort / Comparator） */
    private void sortEpisodes() {
        for (int a = 1; a < epFids.size() && a < epNames.size(); a++) {
            String kf = epFids.get(a), kn = epNames.get(a);
            int b = a - 1;
            while (b >= 0 && epNames.get(b).compareToIgnoreCase(kn) > 0) {
                epFids.set(b + 1, epFids.get(b));
                epNames.set(b + 1, epNames.get(b));
                b--;
            }
            epFids.set(b + 1, kf);
            epNames.set(b + 1, kn);
        }
        epIndex = epFids.indexOf(fid);
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    /** 高透无边框玻璃底（未选中态） */
    private GradientDrawable clearGlass(float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x14FFFFFF);
        g.setCornerRadius(dp((int) radiusDp));
        return g;
    }

    private TextView text(String s, float sp, int c) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(c);
        t.setSingleLine(true);
        // 玻璃上的文字用高对比处理：微阴影保证透出明亮视频时仍可读
        t.setShadowLayer(dp(1), 0, dp(1), 0x99000000);
        return t;
    }

    // ---------------------------------------------------------------- 控件层

    /** 参考横屏视频 App 的极简控制条：标题行 / 时间-进度条-时长 / 纯图标按钮行 */
    private void buildControls() {
        controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        // 无外框：Apple 视频播放器式悬浮控件，只靠底部渐变保证可读性
        controls.setBackground(null);
        controls.setPadding(dp(24), dp(12), dp(24), dp(14));
        FrameLayout.LayoutParams cpar = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cpar.gravity = Gravity.BOTTOM;
        cpar.setMargins(dp(20), 0, dp(20), dp(20));

        // 标题行：只放文件名，放不下时左右慢慢飘动；不再叠加状态 / 亮度 / 音量说明文字
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleText = new MarqueeTextView(this);
        titleText.setText(title);
        titleText.setTextSize(18);
        titleText.setTypeface(Typeface.DEFAULT_BOLD);
        titleText.setTextColor(0xFFFFFFFF);
        titleText.setShadowLayer(dp(1), 0, dp(1), 0x99000000);
        titleRow.addView(titleText, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        controls.addView(titleRow);

        // L1：进度条层 —— 时间 / 蓝色时间轴与滑块 / 总时长，一行排开；不要任何外框
        seekLayer = new LinearLayout(this);
        seekLayer.setOrientation(LinearLayout.HORIZONTAL);
        seekLayer.setGravity(Gravity.CENTER_VERTICAL);
        seekLayer.setPadding(0, dp(6), 0, dp(6));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, dp(10), 0, 0);
        seekLayer.setLayoutParams(slp);

        timeText = text("00:00:00", 13, 0xE6FFFFFF);
        seekLayer.addView(timeText);
        seek = new SeekView(this);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, dp(26), 1f);
        sp.setMargins(dp(14), 0, dp(14), 0);
        seekLayer.addView(seek, sp);
        durationText = text("--:--:--", 13, 0xE6FFFFFF);
        seekLayer.addView(durationText);
        controls.addView(seekLayer);

        // L2：按钮层 —— 纯图标，等宽疏朗排布，与进度条行拉开间距
        btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        btnRow.setPadding(0, dp(10), 0, 0);
        actionButton(btnRow, CHIP_ICONS[0], new View.OnClickListener() {
            @Override public void onClick(View v) { scrubBy(-10000); }
        });
        actionButton(btnRow, CHIP_ICONS[1], new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });
        actionButton(btnRow, CHIP_ICONS[2], new View.OnClickListener() {
            @Override public void onClick(View v) { scrubBy(10000); }
        });
        actionButton(btnRow, CHIP_ICONS[3], new View.OnClickListener() {
            @Override public void onClick(View v) { openEpisodePanel(); }
        });
        actionButton(btnRow, CHIP_ICONS[4], new View.OnClickListener() {
            @Override public void onClick(View v) { openBrightnessPanel(); }
        });
        controls.addView(btnRow);
        root.addView(controls, cpar);
    }

    /** 纯图标按钮：无边框，默认透明，聚焦时浮出一块无描边的蓝色液态玻璃 */
    private View actionButton(LinearLayout parent, int icon, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        b.setBackground(null);
        b.setFocusable(false);
        b.setPadding(0, dp(6), 0, dp(6));

        IconView iv = new IconView(this);
        iv.setType(icon);
        b.addView(iv, new LinearLayout.LayoutParams(dp(34), dp(34)));
        if (icon == ICON_PLAY) playIcon = iv;

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(50), 1f);
        lp.setMargins(0, 0, dp(12), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        parent.addView(b);
        chips.add(b);
        chipIcons.add(iv);
        return b;
    }

    /** 右侧无边框子菜单：默认 GONE，只有点击「亮度 / 选集」才弹出 */
    private void buildSidePanel() {
        sidePanel = new LinearLayout(this);
        sidePanel.setOrientation(LinearLayout.VERTICAL);
        // 去掉最外面框框：靠 panelScrim 暗角衬托，菜单本身透明悬浮
        sidePanel.setBackground(null);
        sidePanel.setPadding(dp(18), dp(16), dp(18), dp(16));
        sidePanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(dp(320), dp(380));
        pp.gravity = Gravity.RIGHT | Gravity.TOP;
        pp.setMargins(0, dp(50), dp(34), 0);
        sidePanel.setLayoutParams(pp);

        panelTitle = text("菜单", 18, 0xFFFFFFFF);
        panelTitle.setTypeface(Typeface.DEFAULT_BOLD);
        sidePanel.addView(panelTitle);

        panelScroll = new ScrollView(this);
        panelScroll.setVerticalScrollBarEnabled(false);
        // 不让 ScrollView 抢遥控器方向键，滚动完全由 movePanel() 驱动
        panelScroll.setFocusable(false);
        panelScroll.setFocusableInTouchMode(false);
        panelItems = new LinearLayout(this);
        panelItems.setOrientation(LinearLayout.VERTICAL);
        panelScroll.addView(panelItems, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sidePanel.addView(panelScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(sidePanel);
    }

    /** 视频上方的 Apple 玻璃操作反馈：玻璃胶囊 + 自绘玻璃图标 + 文字 */
    private void buildActionToast() {
        actionToast = new LinearLayout(this);
        actionToast.setOrientation(LinearLayout.HORIZONTAL);
        // 胶囊形：圆角接近高度一半（约 64dp 高 → 30dp 圆角），符合 Liquid Glass 默认 capsule
        actionToast.setBackground(new GlassKit.RefractionLens(glassField, actionToast, GlassKit.CAPSULE, true));
        actionToast.setGravity(Gravity.CENTER_VERTICAL);
        actionToast.setPadding(dp(20), dp(12), dp(26), dp(12));
        actionToast.setVisibility(View.GONE);
        actionToast.setClipToPadding(false);

        toastIcon = new IconView(this);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(40), dp(40));
        ip.setMargins(0, 0, dp(14), 0);
        actionToast.addView(toastIcon, ip);

        toastText = text("", 17, 0xFFFFFFFF);
        toastText.setTypeface(Typeface.DEFAULT_BOLD);
        toastText.setMaxWidth(dp(560));
        toastText.setEllipsize(TextUtils.TruncateAt.END);
        actionToast.addView(toastText);

        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
        tp.setMargins(0, dp(72), 0, 0);
        root.addView(actionToast, tp);
    }

    /** 屏幕最上方居中的小号白色时间，24 小时制；随操作栏显示/隐藏 */
    private void buildClock() {
        clockText = text("00:00", 15, 0xFFFFFFFF);
        clockText.setTypeface(Typeface.DEFAULT_BOLD);
        clockText.setShadowLayer(dp(2), 0, dp(1), 0x99000000);
        clockText.setVisibility(View.GONE);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        p.setMargins(0, dp(12), 0, 0);
        root.addView(clockText, p);
    }

    /** 0% 时常驻左上角的静音提示，音量调回非 0 立即消失 */
    private void buildMuteBadge() {
        muteBadge = text("已静音", 14, 0xFFFFFFFF);
        muteBadge.setTypeface(Typeface.DEFAULT_BOLD);
        muteBadge.setBackground(new GlassKit.RefractionLens(glassField, muteBadge, GlassKit.CAPSULE, true));
        muteBadge.setPadding(dp(18), dp(8), dp(18), dp(8));
        muteBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.setMargins(dp(28), dp(24), 0, 0);
        root.addView(muteBadge, p);
    }

    /** 自动下一集确认大对话框：宽幅文件名左右飘动显示 + 5 秒倒计时 */
    private void buildNextPrompt() {
        nextPrompt = new LinearLayout(this);
        nextPrompt.setOrientation(LinearLayout.VERTICAL);
        nextPrompt.setBackground(new GlassKit.RefractionLens(glassField, nextPrompt, 28, true));
        nextPrompt.setPadding(dp(40), dp(30), dp(40), dp(26));
        nextPrompt.setClipToPadding(false);
        nextPrompt.setVisibility(View.GONE);

        TextView main = text("即将播放下一集", 24, 0xFFFFFFFF);
        main.setTypeface(Typeface.DEFAULT_BOLD);
        nextPrompt.addView(main);

        // 长文件名放不下时左右往复飘动，完整展示
        nextPromptText = new MarqueeTextView(this);
        nextPromptText.setTextSize(20);
        nextPromptText.setTypeface(Typeface.DEFAULT_BOLD);
        nextPromptText.setTextColor(0xFFFFFFFF);
        nextPromptText.setShadowLayer(dp(1), 0, dp(1), 0x99000000);
        nextPromptText.setBackground(new GlassKit.RefractionLens(glassField, nextPromptText, GlassKit.CAPSULE, true));
        nextPromptText.setPadding(dp(18), dp(10), dp(18), dp(10));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        tl.setMargins(0, dp(16), 0, 0);
        nextPrompt.addView(nextPromptText, tl);

        nextPromptCountdown = text("5 秒后自动播放", 17, 0xFFB3D9FF);
        nextPromptCountdown.setPadding(0, dp(14), 0, 0);
        nextPrompt.addView(nextPromptCountdown);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        btns.setPadding(0, dp(20), 0, 0);

        nextCancelBtn = text("取消", 18, 0xFFFFFFFF);
        nextCancelBtn.setGravity(Gravity.CENTER);
        nextCancelBtn.setTypeface(Typeface.DEFAULT_BOLD);
        nextCancelBtn.setPadding(dp(30), dp(12), dp(30), dp(12));
        nextCancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cancelNextAndExit(); }
        });
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(54));
        cl.setMargins(0, 0, dp(16), 0);
        btns.addView(nextCancelBtn, cl);

        nextPlayBtn = text("播放下一集", 18, 0xFFFFFFFF);
        nextPlayBtn.setGravity(Gravity.CENTER);
        nextPlayBtn.setTypeface(Typeface.DEFAULT_BOLD);
        nextPlayBtn.setPadding(dp(30), dp(12), dp(30), dp(12));
        nextPlayBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmNextEpisode(); }
        });
        btns.addView(nextPlayBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(54)));
        nextPrompt.addView(btns);

        TextView sub = text("左右键选择  ·  中间键确认  ·  返回键取消", 14, 0xFFB3D9FF);
        sub.setPadding(0, dp(12), 0, 0);
        nextPrompt.addView(sub);

        // 宽幅固定对话框，避免文字/按钮被压窄裁切（1280px 屏约 960dp 宽）
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(
                dp(760), ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.gravity = Gravity.CENTER;
        root.addView(nextPrompt, rp);
    }

    /** 刷新「取消 / 播放下一集」焦点，默认落在取消上，不缩放以保持圆角 */
    private void refreshNextChoice() {
        boolean cancelFocus = nextChoice == 0;
        // 透明折射透镜表达焦点，未选中项高透无边框，不再有蓝色实底
        nextCancelBtn.setBackground(cancelFocus
                ? new GlassKit.RefractionLens(glassField, nextCancelBtn, GlassKit.CAPSULE, true) : clearGlass(999));
        nextPlayBtn.setBackground(!cancelFocus
                ? new GlassKit.RefractionLens(glassField, nextPlayBtn, GlassKit.CAPSULE, true) : clearGlass(999));
        nextCancelBtn.setElevation(cancelFocus ? dp(6) : 0f);
        nextPlayBtn.setElevation(!cancelFocus ? dp(6) : 0f);
        GlassKit.glide(cancelFocus ? nextCancelBtn : nextPlayBtn,
                cancelFocus ? -dp(8) : dp(8), 0f);
        nextCancelBtn.setTextColor(cancelFocus ? 0xFFFFFFFF : 0xB3FFFFFF);
        nextPlayBtn.setTextColor(!cancelFocus ? 0xFFFFFFFF : 0xB3FFFFFF);
    }

    /** 取消自动下一集，退出播放 */
    private void cancelNextAndExit() {
        cancelNextConfirm();
        exitPlayer();
    }

    /** 同文件夹按文件名顺序找第一个未播完 100% 的视频；没有返回 -1 */
    private int findNextUnplayed() {
        for (int i = 0; i < epFids.size() && i < epNames.size(); i++) {
            if (!prefs.played100(epFids.get(i))) return i;
        }
        return -1;
    }

    /**
     * 播完一集：
     * 1) 把本集标为 100% 播完；
     * 2) 在当前文件夹里按文件名先后找第一个未播完 100% 的视频；
     * 3) 没有可播的（只有 1 个视频或其余都播完了）→ 自动退出播放；
     * 4) 有则弹 5 秒确认，给明确的「取消」按钮，5 秒不操作自动播放。
     */
    private void showNextConfirm() {
        if (activityStopped || isFinishing() || nextConfirmPending) return;
        prefs.markPlayed100(fid);
        int next = findNextUnplayed();
        if (next < 0) {
            CrashLogger.log("no unplayed next in folder, auto exit, epCount=" + epFids.size());
            Toast.makeText(this, "本文件夹已全部播完", Toast.LENGTH_SHORT).show();
            exitPlayer();
            return;
        }
        nextEpIndex = next;
        nextCountdown = 5;
        nextConfirmDeadline = System.currentTimeMillis() + 5000;
        nextChoice = 0;
        refreshNextChoice();
        nextPromptText.setText(epNames.get(next));
        nextPromptText.setMarqueeActive(true);
        nextPromptCountdown.setText("5 秒后自动播放");
        nextConfirmPending = true;
        nextPrompt.setVisibility(View.VISIBLE);
        nextPrompt.bringToFront();
        ui.removeCallbacks(nextTick);
        ui.postDelayed(nextTick, 250);
        CrashLogger.log("showNextConfirm next=" + next + " name=" + epNames.get(next)
                + " deadline=" + nextConfirmDeadline);
    }

    private void cancelNextConfirm() {
        if (!nextConfirmPending) return;
        nextConfirmPending = false;
        ui.removeCallbacks(nextTick);
        if (nextPromptText != null) nextPromptText.setMarqueeActive(false);
        if (nextPrompt != null) nextPrompt.setVisibility(View.GONE);
        nextEpIndex = -1;
    }

    /** 确认/超时：切到下一集并开始播放 */
    private void confirmNextEpisode() {
        if (!nextConfirmPending || nextEpIndex < 0) return;
        int idx = nextEpIndex;
        CrashLogger.log("confirmNextEpisode idx=" + idx + " fid=" + epFids.get(idx));
        cancelNextConfirm();
        switchEpisode(idx);
        showAction(ICON_PLAY, "下一集  ·  " + epNames.get(idx));
    }

    /** 续播确认玻璃提示：常驻到用户按中间键或 3 秒超时 */
    private void buildResumePrompt() {
        resumePrompt = new LinearLayout(this);
        resumePrompt.setOrientation(LinearLayout.VERTICAL);
        resumePrompt.setBackground(new GlassKit.RefractionLens(glassField, resumePrompt, 26, true));
        resumePrompt.setPadding(dp(30), dp(24), dp(30), dp(22));
        resumePrompt.setVisibility(View.GONE);

        TextView main = text("从上次播放点继续？", 20, 0xFFFFFFFF);
        main.setTypeface(Typeface.DEFAULT_BOLD);
        resumePrompt.addView(main);

        // 时间点做成蓝色玻璃 chip，比纯文本更有层次
        resumePromptText = text("", 17, 0xFFFFFFFF);
        resumePromptText.setTypeface(Typeface.DEFAULT_BOLD);
        resumePromptText.setBackground(new GlassKit.RefractionLens(glassField, resumePromptText, GlassKit.CAPSULE, true));
        resumePromptText.setPadding(dp(16), dp(8), dp(16), dp(8));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.setMargins(0, dp(14), 0, 0);
        resumePrompt.addView(resumePromptText, tl);

        TextView sub = text("按中间键确认  ·  3 秒后从头播放", 14, 0xFFB3D9FF);
        sub.setPadding(0, dp(14), 0, 0);
        resumePrompt.addView(sub);

        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.gravity = Gravity.CENTER;
        root.addView(resumePrompt, rp);
    }

    private void showResumeConfirm() {
        if (activityStopped || isFinishing()) return;
        CrashLogger.log("showResumeConfirm pos=" + resumePos + " fid=" + fid);
        resumeConfirmPending = true;
        resumePromptText.setText("上次播放到 " + time(resumePos));
        resumePrompt.setVisibility(View.VISIBLE);
        resumePrompt.bringToFront();
        ui.removeCallbacks(resumeTimeout);
        ui.postDelayed(resumeTimeout, 3000);
    }

    private void confirmResume() {
        if (!resumeConfirmPending || activityStopped || isFinishing()) return;
        resumeConfirmPending = false;
        ui.removeCallbacks(resumeTimeout);
        resumePrompt.setVisibility(View.GONE);
        if (player != null && player.getPlaybackState() == Player.STATE_READY) {
            player.seekTo(resumePos);
        }
        showAction(ICON_SEEK, "从 " + time(resumePos) + " 继续播放");
    }

    /** 显示 0.5s，再慢慢淡出 0.5s；只动画 transform / opacity */
    private void showAction(int icon, String s) {
        // 任何操作反馈都同步显示屏幕最上方的小号 24 小时制时间
        if (clockText != null) {
            clockText.setText(clockFmt.format(new Date()));
            clockText.setVisibility(View.VISIBLE);
        }
        toastIcon.setFocused(false);
        toastIcon.setType(icon);
        toastText.setText(s);
        actionToast.bringToFront();
        actionToast.animate().cancel();
        actionToast.setVisibility(View.VISIBLE);
        actionToast.setAlpha(1f);
        actionToast.setScaleX(1f);
        actionToast.setScaleY(1f);
        ui.removeCallbacks(toastFade);
        ui.postDelayed(toastFade, 500);
    }

    private final Runnable toastFade = new Runnable() {
        @Override public void run() {
            actionToast.animate().alpha(0f).setDuration(500)
                    .withEndAction(new Runnable() {
                        @Override public void run() {
                            actionToast.setVisibility(View.GONE);
                            if (clockText != null && controls.getVisibility() != View.VISIBLE) {
                                clockText.setVisibility(View.GONE);
                            }
                        }
                    }).start();
        }
    };

    private void showChipSelected() {
        if (chipIndex < 0 || chipIndex >= CHIP_NAMES.length) return;
        showAction(CHIP_ICONS[chipIndex], CHIP_NAMES[chipIndex]);
    }

    // ---------------------------------------------------------------- 菜单

    /** 当前亮度档位（从 Prefs 读，跨视频保留） */
    private int brightnessIndex() { return brightnessIdx; }

    /**
     * 应用亮度档位。小米电视忽略窗口 screenBrightness，直接盖一层黑色遮罩：
     * 25% → 黑 75%，100% → 全透明。控件在遮罩之上，不受影响。
     */
    private void applyBrightness() {
        if (dimView == null) return;
        float level = BRIGHTNESS_LEVELS[brightnessIdx];
        dimView.setAlpha(Math.max(0f, Math.min(1f, 1f - level)));
        CrashLogger.log("brightness idx=" + brightnessIdx + " dimAlpha=" + (1f - level));
    }

    /** 右侧朴素亮度菜单：档位列表，上下键可逐档选择 */
    private void openBrightnessPanel() {
        panelType = PANEL_BRIGHTNESS;
        panelTitle.setText("亮度");
        resetPanelItems();
        int cur = brightnessIndex();
        for (int i = 0; i < BRIGHTNESS_LEVELS.length; i++) {
            final int idx = i;
            int pct = Math.round(BRIGHTNESS_LEVELS[i] * 100);
            View row = panelTextRow((i == cur ? "当前  " : "") + "亮度 " + pct + "%", i == cur);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { switchBrightness(idx); }
            });
            addPanelCard(row);
        }
        panelIndex = cur;
        showPanel();
    }

    /** 设置亮度档位并持久化，下次进播放器保持 */
    private void switchBrightness(int idx) {
        if (idx < 0 || idx >= BRIGHTNESS_LEVELS.length) return;
        brightnessIdx = idx;
        prefs.setBrightnessIndex(idx);
        applyBrightness();
        closePanel();
        showAction(ICON_BRIGHTNESS, "亮度  ·  " + Math.round(BRIGHTNESS_LEVELS[idx] * 100) + "%");
    }

    private void openEpisodePanel() {
        if (epFids.isEmpty()) { showAction(ICON_LIST, "当前目录没有其它视频"); return; }
        panelType = PANEL_EPISODE;
        panelTitle.setText("选集");
        resetPanelItems();
        for (int i = 0; i < epNames.size(); i++) {
            final int idx = i;
            String[] label = episodeLabel(epNames.get(i));
            View row = panelTextRow((i == epIndex ? "当前  " : "") + label[0], i == epIndex);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { switchEpisode(idx); }
            });
            addPanelCard(row);
        }
        panelIndex = epIndex < 0 ? 0 : epIndex;
        showPanel();
    }

    private void resetPanelItems() {
        panelRows.clear();
        panelBadges.clear();
        panelItems.removeAllViews();
    }

    private void addPanelCard(View card) {
        panelRows.add(card);
        panelItems.addView(card);
    }

    /** 模块化卡片（备用）：无边框，左侧序号徽章 + 主标题/精简副标题 */
    private View panelCard(int index, String main, String sub, boolean current) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setFocusable(false);
        card.setBackground(null);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(12), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(62));
        lp.setMargins(0, 0, 0, dp(8));
        card.setLayoutParams(lp);

        TextView badge = text(String.format("%02d", index + 1), 16, 0xE6FFFFFF);
        badge.setGravity(Gravity.CENTER);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setBackground(current ? new GlassKit.RefractionLens(glassField, badge, GlassKit.CAPSULE, true) : null);
        card.addView(badge, new LinearLayout.LayoutParams(dp(40), dp(40)));
        panelBadges.add(badge);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), 0, 0, 0);
        TextView m = text(main, 16, current ? 0xFF66B2FF : 0xFFFFFFFF);
        m.setEllipsize(TextUtils.TruncateAt.END);
        m.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(m);
        if (sub != null && sub.length() > 0) {
            TextView s = text(sub, 13, 0x99FFFFFF);
            s.setEllipsize(TextUtils.TruncateAt.END);
            s.setPadding(0, dp(2), 0, 0);
            col.addView(s);
        }
        card.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return card;
    }

    /** 无边框菜单行：平时纯文字，聚焦时浮出无描边的液态玻璃高亮 */
    private View panelTextRow(String main, boolean current) {
        TextView t = text(main, 18, current ? 0xFF66B2FF : 0xE6FFFFFF);
        t.setBackground(null);
        t.setPadding(dp(18), dp(10), dp(18), dp(10));
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setFocusable(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        lp.setMargins(0, 0, 0, dp(4));
        t.setLayoutParams(lp);
        panelBadges.add(null); // 占位，保持与 panelRows 索引对齐
        return t;
    }

    /** 把长文件名拆成「第 N 集」+ 去技术后缀的短副标题 */
    private String[] episodeLabel(String name) {
        String n = name == null ? "" : name;
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);

        String tag = null;
        Matcher m = Pattern.compile("(?i)S(\\d{1,2})E(\\d{1,3})").matcher(n);
        if (m.find()) {
            String ep = m.group(2);
            int num = Integer.parseInt(ep);
            tag = "S" + m.group(1) + "E" + ep;
            n = n.replace(m.group(0), " ");
        }
        String[] parts = n.split("[.\\-_ ]+");
        StringBuilder clean = new StringBuilder();
        for (String p : parts) {
            if (p.length() == 0) continue;
            String low = p.toLowerCase();
            if (low.matches("(?i).*(720p|1080p|2160p|4k|x264|x265|h264|h265|10bit|8bit|ac3|ddp|aac|flac|chs|eng|chi|gb|bluray|web|hdtv|hdr|mp4|mkv|avi|remux|repack|internal).*")) continue;
            if (p.matches("(?i)S\\d{1,2}E\\d{1,3}")) continue;
            if (clean.length() > 0) clean.append(' ');
            clean.append(p);
        }
        String shortName = clean.toString().trim();
        if (shortName.length() > 46) shortName = shortName.substring(0, 44) + "…";
        if (shortName.length() == 0) shortName = "视频文件";
        if (tag != null) {
            int e = tag.indexOf('E');
            String num = tag.substring(e + 1);
            return new String[]{"第 " + num + " 集", shortName + "  ·  " + tag};
        }
        return new String[]{shortName, ""};
    }

    private void showPanel() {
        touch();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) sidePanel.getLayoutParams();
        int maxH = root.getHeight() > dp(120) ? root.getHeight() - dp(50) - dp(60) : dp(440);
        lp.height = Math.min(Math.min(dp(380), maxH),
                dp(80) + dp(58) * Math.max(1, panelRows.size()));
        sidePanel.setLayoutParams(lp);
        refreshGlass();
        panelScrim.setFrostEnabled(true);
        lastPanelIndex = -1;
        sidePanel.setVisibility(View.VISIBLE);
        sidePanel.setAlpha(0f);
        sidePanel.setTranslationX(dp(60));
        sidePanel.animate().alpha(1f).translationX(0f).setDuration(280).start();
        refreshPanelFocus();
    }

    private void closePanel() {
        if (panelType == PANEL_NONE) return;
        panelType = PANEL_NONE;
        panelScrim.setFrostEnabled(false);
        sidePanel.animate().alpha(0f).translationX(dp(60)).setDuration(200)
                .withEndAction(new Runnable() {
                    @Override public void run() { sidePanel.setVisibility(View.GONE); }
                }).start();
        refreshLayers();
    }

    private void refreshPanelFocus() {
        for (int i = 0; i < panelRows.size(); i++) {
            View r = panelRows.get(i);
            boolean focus = i == panelIndex;
            // 透明折射透镜：透出并轻微放大下层画面，不用蓝色填充，不缩放
            r.setBackground(focus ? new GlassKit.RefractionLens(glassField, r, GlassKit.CAPSULE, true) : null);
            r.setElevation(focus ? dp(8) : 0f);
            if (focus && panelIndex != lastPanelIndex) {
                GlassKit.glide(r, 0f, panelIndex > lastPanelIndex ? dp(10) : -dp(10));
            } // 左上角光源 → 右下阴影，拉开层级距离
            if (r instanceof TextView) {
                TextView tv = (TextView) r;
                boolean current = tv.getText().toString().startsWith("当前");
                tv.setTextColor(focus ? 0xFFFFFFFF : (current ? 0xFF66B2FF : 0xD9FFFFFF));
            }
            if (i < panelBadges.size() && panelBadges.get(i) != null) {
                View bd = panelBadges.get(i);
                bd.setBackground(focus ? new GlassKit.RefractionLens(glassField, bd, GlassKit.CAPSULE, true) : null);
            }
            if (focus) {
                final int y = r.getTop();
                final int itemH = r.getHeight();
                panelScroll.post(new Runnable() {
                    @Override public void run() {
                        int scroll = panelScroll.getScrollY();
                        int viewH = panelScroll.getHeight();
                        // 只在选中项滚出可视区时滚动，保证上下键选到的卡片始终看得见
                        if (y < scroll || y + itemH > scroll + viewH) {
                            int target = y < scroll
                                    ? Math.max(0, y - dp(8))
                                    : Math.max(0, y + itemH - viewH + dp(8));
                            panelScroll.smoothScrollTo(0, target);
                        }
                    }
                });
            }
        }
        lastPanelIndex = panelIndex;
    }

    private void movePanel(int delta) {
        if (panelRows.isEmpty()) return;
        panelIndex = Math.max(0, Math.min(panelRows.size() - 1, panelIndex + delta));
        touch();
        refreshPanelFocus();
        // 和按钮层一致的选中反馈：上下键选到哪一项，图标提示就显示哪一项
        if (panelType == PANEL_EPISODE && panelIndex < epNames.size()) {
            String[] label = episodeLabel(epNames.get(panelIndex));
            showAction(ICON_LIST, "已选中  ·  " + label[0]);
        } else if (panelType == PANEL_BRIGHTNESS && panelIndex < BRIGHTNESS_LEVELS.length) {
            showAction(ICON_BRIGHTNESS,
                    "已选中  ·  亮度 " + Math.round(BRIGHTNESS_LEVELS[panelIndex] * 100) + "%");
        }
    }

    private void switchEpisode(int idx) {
        if (idx < 0 || idx >= epFids.size()) return;
        cancelNextConfirm();
        cancelResumeConfirm();
        savePosition();
        fid = epFids.get(idx);
        title = epNames.get(idx);
        titleText.setText(title);
        epIndex = idx;
        resumePos = prefs.lastPosition(fid);
        resumeApplied = false;
        pendingSeek = 0;
        sources = null;
        sourceIndex = 0;
        errorStreak = 0;
        closePanel();
        String[] label = episodeLabel(title);
        showAction(ICON_LIST, "选集  ·  " + label[0]);
        resolveAndPlay();
    }

    // ---------------------------------------------------------------- 三层焦点

    private void refreshLayers() {
        boolean onSeek = focusLayer == LAYER_SEEK;
        // 时间轴层不要任何外框：焦点只落在蓝色时间轴和白色滑块上
        seekLayer.setBackground(null);
        seek.setActive(onSeek);
        timeText.setTextColor(onSeek ? 0xFF66B2FF : 0xE6FFFFFF);
        durationText.setTextColor(onSeek ? 0xFF66B2FF : 0xE6FFFFFF);

        boolean onButtons = focusLayer == LAYER_BUTTONS && panelType == PANEL_NONE;
        for (int i = 0; i < chips.size(); i++) {
            View c = chips.get(i);
            boolean focus = onButtons && i == chipIndex;
            c.setBackground(focus ? new GlassKit.RefractionLens(glassField, c, GlassKit.CAPSULE, true) : null);
            c.setElevation(focus ? dp(8) : 0f);
            if (focus && (chipIndex != lastFocusChip || focusLayer != lastFocusLayer)) {
                GlassKit.glide(c, chipIndex > lastFocusChip ? dp(12) : -dp(12), 0f);
            }
            if (i < chipIcons.size()) chipIcons.get(i).setFocused(focus);
            // 焦点反馈只用透明折射透镜（无蓝色填充），不缩放：避免圆角被栅格化成直角
        }
        lastFocusChip = chipIndex;
        lastFocusLayer = focusLayer;
    }

    private void showControls() {
        touch();
        if (titleText != null) titleText.setMarqueeActive(true);
        if (clockText != null) {
            clockText.setText(clockFmt.format(new Date()));
            clockText.setVisibility(View.VISIBLE);
        }
        if (controls.getVisibility() != View.VISIBLE) {
            controls.setVisibility(View.VISIBLE);
            scrim.setVisibility(View.VISIBLE);
            controls.setAlpha(0f);
            controls.setTranslationY(dp(20));
            controls.animate().alpha(1f).translationY(0f).setDuration(280).start();
        }
        ui.post(new Runnable() {
            @Override public void run() { refreshGlass(); }
        });
    }

    private void hideControls() {
        menuPinned = false;
        cancelLongPress();
        closePanelImmediate();
        if (titleText != null) titleText.setMarqueeActive(false);
        controls.setVisibility(View.GONE);
        scrim.setVisibility(View.GONE);
        panelScrim.setFrostEnabled(false);
        if (clockText != null) clockText.setVisibility(View.GONE);
        focusLayer = LAYER_SCREEN;
        chipIndex = 0;
        refreshLayers();
    }

    private void closePanelImmediate() {
        panelType = PANEL_NONE;
        panelScrim.setFrostEnabled(false);
        sidePanel.animate().cancel();
        sidePanel.setVisibility(View.GONE);
    }

    private void gotoLayer(int layer) {
        focusLayer = layer;
        if (layer == LAYER_BUTTONS) chipIndex = Math.max(0, Math.min(chips.size() - 1, chipIndex));
        touch();
        refreshLayers();
    }

    // ---------------------------------------------------------------- 播放

    private void resolveAndPlay() {
        setStatus("正在解析播放地址...");
        exec.execute(new Runnable() {
            @Override public void run() {
                try {
                    final List<CloudApi.PlaySource> s = api.sources(fid);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (activityStopped || isFinishing()) return;
                            sources = s;
                            sourceIndex = 0;
                            errorStreak = 0;
                            playSource();
                        }
                    });
                } catch (final Exception e) {
                    CrashLogger.logThrowable("resolveAndPlay failed fid=" + fid, e);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (activityStopped || isFinishing()) return;
                            setStatus("解析失败：" + e.getMessage() + "  按返回键退出");
                            showControls();
                        }
                    });
                }
            }
        });
    }

    private void playSource() {
        if (sources == null || sourceIndex >= sources.size()) {
            CrashLogger.log("playSource: no source, fid=" + fid);
            setStatus("所有播放源均失败，按返回键退出");
            return;
        }
        CrashLogger.log("playSource gen=" + playerGeneration + " idx=" + sourceIndex
                + "/" + sources.size() + " label=" + sources.get(sourceIndex).label
                + " fid=" + fid);
        // 只有「同一集切换播放源」才续接进度；自动下一集时旧 player 停在片尾，
        // 若把旧进度带过去会把新一集直接 seek 到片尾，造成不自动播下一集的假象。
        long carry = (player != null && fid != null && fid.equals(playSourceFid))
                ? Math.max(0, player.getCurrentPosition()) : 0;
        releasePlayer();
        pendingSeek = carry > 1000 ? carry : 0;
        playSourceFid = fid;
        CloudApi.PlaySource s = sources.get(sourceIndex);

        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Cookie", api.cookie());
        headers.put("User-Agent", CloudApi.UA);
        headers.put("Referer", CloudApi.REFERER);
        headers.put("Origin", "https://pan.quark.cn");

        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(CloudApi.UA)
                .setDefaultRequestProperties(headers)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(30000);
        DataSource.Factory ds = new DefaultDataSource.Factory(this, http);

        final int myGen = ++playerGeneration;
        // 用带软件增益的 AudioSink 替换默认实现，才能把音量推到 150%
        DefaultRenderersFactory rf = new DefaultRenderersFactory(this) {
            @Override
            protected AudioSink buildAudioSink(Context context, boolean enableFloatOutput,
                                               boolean enableAudioTrackPlaybackParams) {
                return new DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(new AudioProcessor[]{gainProcessor})
                        .build();
            }
        };
        player = new ExoPlayer.Builder(this, rf)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(ds))
                .build();
        player.setVideoSurfaceView(surface);
        // 保持原始宽高比，绝不拉伸/裁剪变形
        player.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT);
        // 交给系统管理音频焦点：来电话/其他应用出声时自动让出，退出时不会残留声音
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .setUsage(C.USAGE_MEDIA)
                .build(), true);
        // 播放器保持 unity gain，音量（含放大）全部由 gainProcessor 处理
        player.setVolume(1.0f);
        gainProcessor.setGain(volume);
        player.addListener(new Player.Listener() {
            @Override public void onVideoSizeChanged(final VideoSize videoSize) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (myGen != playerGeneration || activityStopped || isFinishing()) return;
                        applyVideoAspect(videoSize);
                    }
                });
            }

            @Override public void onPlayerError(final PlaybackException error) {
                final String msg = error.getMessage() == null ? error.getErrorCodeName() : error.getMessage();
                ui.post(new Runnable() {
                    @Override public void run() {
                        // 旧 player 或已退出的回调一律丢弃，避免切源递归把应用搞崩
                        if (myGen != playerGeneration || activityStopped || isFinishing()) return;
                        errorStreak++;
                        CrashLogger.logThrowable("onPlayerError gen=" + myGen
                                + " streak=" + errorStreak + " msg=" + msg, error);
                        if (errorStreak > 4 || sourceIndex + 1 >= sources.size()) {
                            setStatus("播放失败：" + msg + "  按返回键退出");
                            showControls();
                            return;
                        }
                        int next = sourceIndex + 1;
                        setStatus("播放失败(" + msg + ")，切换到「" + sources.get(next).label + "」");
                        sourceIndex = next;
                        playSource();
                    }
                });
            }

            @Override public void onPlaybackStateChanged(int state) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (myGen != playerGeneration || activityStopped || isFinishing()) return;
                        if (state == Player.STATE_READY) {
                            CrashLogger.log("STATE_READY gen=" + myGen + " pos=" + (player == null ? -1 : player.getCurrentPosition()));
                            if (player == null) return;
                            errorStreak = 0;
                            if (!resumeApplied) {
                                resumeApplied = true;
                                // 有续播点：不自动跳，弹确认提示，2 秒内点中间键才续播
                                if (resumePos > 1000) showResumeConfirm();
                            }
                            if (pendingSeek > 0) { player.seekTo(pendingSeek); pendingSeek = 0; }
                        } else if (state == Player.STATE_ENDED) {
                            showNextConfirm();
                        }
                    }
                });
            }
        });

        MediaItem.Builder b = new MediaItem.Builder()
                .setUri(s.url)
                .setMediaMetadata(new MediaMetadata.Builder().setTitle(title).build());
        if (s.hls) b.setMimeType(MimeTypes.APPLICATION_M3U8);
        player.setMediaItem(b.build());
        player.prepare();
        player.play();
        setStatus("正在缓冲...");
        updateLabels();
    }

    /** 按视频实际宽高比给 SurfaceView 定尺寸并居中，非 16:9 视频留黑边而不是拉伸变形 */
    private void applyVideoAspect(VideoSize vs) {
        int vw = vs.width, vh = vs.height;
        if (vw <= 0 || vh <= 0) return;
        if (vs.unappliedRotationDegrees == 90 || vs.unappliedRotationDegrees == 270) {
            int t = vw; vw = vh; vh = t;
        }
        float ratio = ((float) vw * vs.pixelWidthHeightRatio) / (float) vh;
        if (ratio <= 0f) return;
        int sw = root.getWidth(), sh = root.getHeight();
        if (sw <= 0 || sh <= 0) {
            root.post(new Runnable() {
                @Override public void run() { applyVideoAspect(vs); }
            });
            return;
        }
        int w, h;
        if ((float) sw / (float) sh > ratio) { h = sh; w = Math.round(h * ratio); }
        else { w = sw; h = Math.round(w / ratio); }
        if (w <= 0 || h <= 0) return;
        surface.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
    }

    /** 实时采集下层控件并模糊，供渐变毛玻璃与透明折射透镜共用 */
    private void refreshGlass() {
        if (glassField.root() == null || controls == null) return;
        glassField.refresh(scrim, controls);
        if (panelScrim != null && panelScrim.getVisibility() == View.VISIBLE) panelScrim.invalidate();
        for (int i = 0; i < chips.size(); i++) {
            if (chips.get(i).getBackground() instanceof GlassKit.RefractionLens) chips.get(i).invalidate();
        }
        for (int i = 0; i < panelRows.size(); i++) {
            if (panelRows.get(i).getBackground() instanceof GlassKit.RefractionLens) panelRows.get(i).invalidate();
        }
    }

    private void startTicker() {
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (isFinishing() || activityStopped) return;
                updateLabels();
                if (panelType != PANEL_NONE || controls.getVisibility() == View.VISIBLE) refreshGlass();
                long now = System.currentTimeMillis();
                // 兜底看门狗：即使 nextTick 因任何原因没跑，到 5 秒也必须自动播下一集
                if (nextConfirmPending && now >= nextConfirmDeadline) {
                    CrashLogger.log("nextTick watchdog -> confirmNextEpisode");
                    confirmNextEpisode();
                }
                if (!menuPinned && !longPressActive && now - lastAction > 2000
                        && panelType == PANEL_NONE && controls.getVisibility() == View.VISIBLE) {
                    hideControls();
                }
                if (now - lastSave > 2000) { savePosition(); lastSave = now; }
                ui.postDelayed(this, 400);
            }
        }, 400);
    }

    private void updateLabels() {
        if (player == null) return;
        if (player.getPlaybackState() == Player.STATE_READY
                && (status.equals("正在缓冲...") || status.equals("播放中") || status.equals("已暂停"))) {
            setStatus(player.isPlaying() ? "播放中" : "已暂停");
        }
        long pos = Math.max(0, player.getCurrentPosition());
        long dur = player.getDuration();
        if (dur > 0) {
            seek.setProgress(Math.min(1f, (float) pos / (float) dur));
            durationText.setText(time(dur));
            // 看到 95% 就算看完，只记第一次完成的日期
            if (pos >= dur * 0.95 && prefs.markWatched(fid)) {
                String date = prefs.watchedDate(fid);
                CrashLogger.log("watched fid=" + fid + " date=" + date);
                showAction(ICON_LIST, "已看完  ·  " + date);
            }
        } else {
            seek.setProgress(0f);
            durationText.setText("--:--:--");
        }
        timeText.setText(time(pos));
        boolean playing = player.isPlaying();
        if (playIcon != null) playIcon.setType(playing ? ICON_PAUSE : ICON_PLAY);
        boolean muted = volume <= 0.001f;
        if (muteBadge != null) muteBadge.setVisibility(muted ? View.VISIBLE : View.GONE);
    }

    private static String time(long ms) {
        long s = ms / 1000;
        return String.format("%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    private void setStatus(String s) { status = s; }

    private void touch() { lastAction = System.currentTimeMillis(); }

    /** 10% 一档，范围 0%~150%；0% 给静音提示，>100% 走 PCM 软件增益放大 */
    private void changeVolume(float delta) {
        float next = Math.round((volume + delta) * 10f) / 10f; // 避免浮点累积误差
        next = Math.max(0f, Math.min(1.5f, next));
        if (Math.abs(next - volume) < 0.001f) {
            touch();
            showAction(next >= 1.5f ? ICON_VOLUME : ICON_MUTE,
                    next >= 1.5f ? "音量已达上限 150%" : "已静音  ·  0%");
            return;
        }
        volume = next;
        gainProcessor.setGain(volume);
        touch();
        updateLabels();
        if (volume <= 0.001f) showAction(ICON_MUTE, "已静音  ·  0%");
        else if (volume > 1.0f) showAction(ICON_VOLUME, "音量  ·  " + volumePct() + "%  ·  放大");
        else showAction(ICON_VOLUME, "音量  ·  " + volumePct() + "%");
    }

    private int volumePct() { return Math.round(volume * 100); }

    /** 快进/快退/滑动时间轨迹，统一给玻璃图标反馈 */
    private void scrubBy(long ms) { scrubBy(ms, true); }

    private void scrubBy(long ms, boolean showLabel) {
        if (player == null) return;
        long target = Math.max(0, player.getCurrentPosition() + ms);
        long dur = player.getDuration();
        if (dur > 0) target = Math.min(target, dur);
        player.seekTo(target);
        touch();
        updateLabels();
        if (!showLabel) return;
        int icon;
        String label;
        if (focusLayer == LAYER_SEEK) {
            icon = ICON_SEEK;
            label = (ms < 0 ? "回看进度" : "调整进度") + "  ·  " + time(target);
        } else {
            icon = ms < 0 ? ICON_REWIND : ICON_FORWARD;
            label = (ms < 0 ? "回看 10s" : "快进 10s") + "  ·  " + time(target);
        }
        showAction(icon, label);
    }

    private void togglePlay() {
        if (player != null) player.setPlayWhenReady(!player.getPlayWhenReady());
        touch();
        updateLabels();
        boolean playing = player != null && player.getPlayWhenReady();
        showAction(playing ? ICON_PAUSE : ICON_PLAY, playing ? "暂停" : "继续播放");
    }

    /** 退出播放器，回到上一级文件菜单（MainActivity），不退出 app */
    private void exitPlayer() {
        cancelResumeConfirm();
        cancelNextConfirm();
        savePosition();
        finish();
    }

    private void savePosition() {
        if (player == null || fid == null) return;
        long p = player.getCurrentPosition();
        long d = player.getDuration();
        if (d > 0 && p >= d - 5000) { prefs.setLastPosition(fid, 0); return; }
        if (p > 0) prefs.setLastPosition(fid, p);
    }

    private void releasePlayer() {
        playerGeneration++; // 让所有在途的旧 player 回调失效
        if (player != null) {
            try { player.setPlayWhenReady(false); } catch (Exception ignored) { }
            try { player.stop(); } catch (Exception ignored) { }
            try { player.release(); } catch (Exception ignored) { }
            player = null;
        }
    }

    // ---------------------------------------------------------------- 按键

    /**
     * 在 Activity 分发层统一拦截遥控器按键。
     * 之前用 onKeyDown，菜单里的 ScrollView 会先消费 DPAD_UP/DOWN 做自身滚动，
     * 导致选集列表的上下键根本到不了 Activity。
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int action = event.getAction();
        int keyCode = event.getKeyCode();
        boolean center = keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || keyCode == KeyEvent.KEYCODE_SPACE;

        if (action == KeyEvent.ACTION_DOWN) {
            CrashLogger.log("key=" + keyCode + " layer=" + focusLayer);
        }

        // TV 键：结束整个 app 并直接跳到小米电视桌面的视频页
        if (keyCode == KeyEvent.KEYCODE_GUIDE || keyCode == KeyEvent.KEYCODE_TV
                || keyCode == KeyEvent.KEYCODE_DVR || keyCode == KeyEvent.KEYCODE_TV_INPUT) {
            if (action == KeyEvent.ACTION_DOWN) MainActivity.exitToTvHome(this);
            return true;
        }

        // 返回键分层：续播确认 → 下一集确认 → 右侧面板 → 控制条 → 退出播放器
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (resumeConfirmPending) {
                    cancelResumeConfirm(); // 只取消续播确认，继续播放
                } else if (nextConfirmPending) {
                    exitPlayer(); // 下一集确认里，返回 = 否，退出播放
                } else if (panelType != PANEL_NONE) {
                    closePanel(); // 先关右侧菜单，不退出播放器
                } else if (controls.getVisibility() == View.VISIBLE) {
                    hideControls(); // 再收起控制条，回到纯播放画面
                } else {
                    exitPlayer(); // 最上层才退出观看
                }
            }
            return true;
        }

        // 自动下一集确认：左右键选「取消 / 播放下一集」，中间键确认，上下键仍只调音量；
        // 返回键上面已按取消处理，5 秒无操作自动播放下一集。
        if (nextConfirmPending) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (center) {
                    if (nextChoice == 0) cancelNextAndExit();
                    else confirmNextEpisode();
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                        || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    nextChoice = nextChoice == 0 ? 1 : 0;
                    refreshNextChoice();
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                    changeVolume(0.1f);
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                        || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                    changeVolume(-0.1f);
                }
            }
            return true;
        }

        // 续播确认窗口：中间键 = 确认从上次位置续播；返回 = 只取消确认，不退出；其它键 = 放弃确认、从头播
        if (resumeConfirmPending) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (center) {
                    confirmResume();
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_UP
                        || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                    cancelResumeConfirm(); changeVolume(0.1f);
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                        || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                    cancelResumeConfirm(); changeVolume(-0.1f);
                } else {
                    cancelResumeConfirm();
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP && center) return true;
        }

        // 长按快进/快退会话：
        //   播放画面层按住左右键 3 秒 → 每 1 秒 ±60 秒；短按仍 ±10 秒
        //   控制条按钮层按住「后退/快进」中间键 2 秒 → 每 1 秒 ±60 秒；短按仍 ±10 秒
        // 会话一旦开始就锁定方向，期间任何 DOWN 都 touch 防止控制条自动隐藏，
        // 松手时无论当前焦点层变成什么，都只消费为本次快进/快退，绝不落到画面层的播放/暂停
        boolean canStartChipLongPress = center && focusLayer == LAYER_BUTTONS && panelType == PANEL_NONE
                && (chipIndex == 0 || chipIndex == 2);
        boolean dirKey = keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND
                || keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD;
        boolean canStartScreenDirLongPress = dirKey && focusLayer == LAYER_SCREEN
                && panelType == PANEL_NONE;
        if (longPressActive || canStartChipLongPress || canStartScreenDirLongPress) {
            if (action == KeyEvent.ACTION_DOWN) {
                touch(); // 关键：按住期间持续刷新，避免自动隐藏把层退回画面层
                if (!longPressActive && event.getRepeatCount() == 0) {
                    cancelLongPress(); // 先清旧会话，再开新会话（顺序反了会立刻把 active 清掉）
                    longPressSource = canStartChipLongPress ? LONG_CHIP_CENTER : LONG_SCREEN_DIR;
                    longPressDir = canStartChipLongPress
                            ? (chipIndex == 0 ? -1 : 1)
                            : ((keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) ? -1 : 1);
                    longPressActive = true;
                    longPressFired = false;
                    final int dir = longPressDir;
                    final int delay = longPressSource == LONG_SCREEN_DIR ? 3000 : 2000;
                    longPressRunnable = new Runnable() {
                        @Override public void run() {
                            if (activityStopped || isFinishing() || !longPressActive) return;
                            longPressFired = true;
                            touch();
                            scrubBy(dir * 60000L, false);
                            showAction(dir < 0 ? ICON_REWIND : ICON_FORWARD,
                                    dir < 0 ? "长按后退 1 分钟" : "长按快进 1 分钟");
                            CrashLogger.log("longPress seek dir=" + dir + " source=" + longPressSource);
                            ui.postDelayed(this, 1000); // 持续按住则持续跳
                        }
                    };
                    ui.postDelayed(longPressRunnable, delay);
                }
                return true;
            } else if (action == KeyEvent.ACTION_UP && longPressActive) {
                boolean wasChip = longPressSource == LONG_CHIP_CENTER;
                int dir = longPressDir;
                boolean fired = longPressFired;
                cancelLongPress();
                if (!fired) scrubBy(dir * 10000L, wasChip);
                touch();
                return true;
            }
        }

        if (action == KeyEvent.ACTION_DOWN && handleKey(keyCode)) return true;
        return super.dispatchKeyEvent(event);
    }

    private void cancelLongPress() {
        if (longPressRunnable != null) {
            ui.removeCallbacks(longPressRunnable);
            longPressRunnable = null;
        }
        longPressActive = false;
        longPressFired = false;
        longPressSource = 0;
    }

    private boolean handleKey(int keyCode) {
        touch();

        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            exitPlayer(); return true; // 兜底，dispatch 已优先处理
        }

        // 3 横线菜单键专用：按一下调出菜单栏，再按一下隐藏
        if (keyCode == KeyEvent.KEYCODE_MENU) { toggleMenuBar(); return true; }

        // 右侧面板是列表菜单：上下键优先服务于菜单选择，左右键同样可移动；
        // 物理音量键（24/25）不受面板拦截，仍始终调音量。
        if (panelType != PANEL_NONE) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_UP:
                    movePanel(-1); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    movePanel(1); return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    movePanel(-1); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    movePanel(1); return true;
                case KeyEvent.KEYCODE_VOLUME_UP:
                    changeVolume(0.1f); return true;
                case KeyEvent.KEYCODE_VOLUME_DOWN:
                    changeVolume(-0.1f); return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    if (panelIndex >= 0 && panelIndex < panelRows.size()) {
                        panelRows.get(panelIndex).performClick();
                    }
                    return true;
                default:
                    return true;
            }
        }

        // 物理音量键（24/25）始终调音量，不受界面状态拦截
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) { changeVolume(0.1f); return true; }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) { changeVolume(-0.1f); return true; }

        // 控制条打开时，上下键只在「蓝色时间轴层」与「下方功能按钮层」之间切换，绝不调音量
        if (controls.getVisibility() == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                gotoLayer(LAYER_BUTTONS);
                showChipSelected();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                gotoLayer(LAYER_SEEK);
                showAction(ICON_SEEK, "调整时间轴");
                return true;
            }
        } else {
            // 纯播放画面：上下键仍用于音量
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { changeVolume(0.1f); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) { changeVolume(-0.1f); return true; }
        }

        if (focusLayer == LAYER_BUTTONS) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    chipIndex = Math.max(0, chipIndex - 1);
                    gotoLayer(LAYER_BUTTONS); showChipSelected(); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    chipIndex = Math.min(chips.size() - 1, chipIndex + 1);
                    gotoLayer(LAYER_BUTTONS); showChipSelected(); return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    if (chipIndex >= 0 && chipIndex < chips.size()) chips.get(chipIndex).performClick();
                    return true;
                default:
                    return true;
            }
        }

        if (focusLayer == LAYER_SEEK) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    scrubBy(-10000); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    scrubBy(10000); return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                case KeyEvent.KEYCODE_SPACE:
                    togglePlay(); return true;
                default:
                    return true;
            }
        }

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                scrubBy(-10000); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                scrubBy(10000); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_SPACE:
                togglePlay(); return true;
        }
        return false;
    }

    /** 3 横线菜单键：按一下调出菜单栏，再按一下隐藏菜单栏 */
    private void toggleMenuBar() {
        if (panelType != PANEL_NONE) closePanelImmediate();
        if (controls.getVisibility() == View.VISIBLE) {
            hideControls();
        } else {
            showControls();
            menuPinned = true;
            gotoLayer(LAYER_SEEK);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        CrashLogger.log("PlayerActivity.onStart");
        // 回到前台必须清掉停止标志，否则播放器回调全被跳过导致黑屏
        activityStopped = false;
        // onStop 里已释放播放器，回来后若还没在播放则重新取址播放
        if (player == null && sources != null && !isFinishing()) {
            resumePos = prefs.lastPosition(fid);
            resumeApplied = false;
            pendingSeek = 0;
            resolveAndPlay();
        }
    }

    @Override
    protected void onPause() {
        savePosition();
        super.onPause();
    }

    @Override
    protected void onStop() {
        CrashLogger.log("PlayerActivity.onStop");
        cancelNextConfirm();
        activityStopped = true;
        savePosition();
        // 彻底停掉播放器：只 setPlayWhenReady(false) 会留下解码/音频线程，
        // 界面退出后仍可能有声音。这里必须 stop + release。
        releasePlayer();
        ui.removeCallbacks(resumeTimeout);
        ui.removeCallbacks(toastFade);
        cancelLongPress();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        CrashLogger.log("PlayerActivity.onDestroy");
        activityStopped = true;
        savePosition();
        ui.removeCallbacksAndMessages(null);
        exec.shutdownNow();
        releasePlayer();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- 自绘

    /** 极简白色细线/实心图标：参考横屏视频 App 控制条，纯图标不带任何说明文字 */
    private class IconView extends View {
        private int type = ICON_PLAY;
        private boolean focused = false;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        IconView(Context c) {
            super(c);
            glow.setStyle(Paint.Style.FILL);
        }

        void setType(int t) { type = t; invalidate(); }
        void setFocused(boolean f) { if (focused != f) { focused = f; invalidate(); } }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float s = Math.min(w, h) * 0.60f;
            float cx = w / 2f, cy = h / 2f;
            int ink = focused ? 0xFFFFFFFF : 0xCCFFFFFF;
            int ink2 = focused ? 0xD9FFFFFF : 0x8CFFFFFF;
            p.setAntiAlias(true);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStyle(Paint.Style.FILL);
            p.setColor(ink);
            p.setStrokeWidth(dp(3));
            if (focused) {
                // 聚焦不靠蓝色实底，只用高透白色柔光体现左上角打光
                glow.setColor(0x26FFFFFF);
                c.drawCircle(cx, cy, s * 0.78f, glow);
            }

            switch (type) {
                case ICON_PLAY:
                    triangle(c, cx + s * 0.06f, cy, s, false);
                    break;
                case ICON_PAUSE: {
                    float bw = dp(5), bh = s * 0.9f, gap = s * 0.09f;
                    c.drawRoundRect(new RectF(cx - gap - bw, cy - bh / 2f,
                            cx - gap, cy + bh / 2f), bw / 2f, bw / 2f, p);
                    c.drawRoundRect(new RectF(cx + gap, cy - bh / 2f,
                            cx + gap + bw, cy + bh / 2f), bw / 2f, bw / 2f, p);
                    break;
                }
                case ICON_REWIND:
                case ICON_FORWARD: {
                    boolean fwd = type == ICON_FORWARD;
                    float t = s * 0.56f;
                    if (fwd) {
                        triangle(c, cx - s * 0.26f, cy, t, false);
                        triangle(c, cx + s * 0.16f, cy, t, false);
                        c.drawRoundRect(new RectF(cx + s * 0.46f, cy - s * 0.44f,
                                cx + s * 0.46f + dp(3), cy + s * 0.44f), dp(2), dp(2), p);
                    } else {
                        triangle(c, cx + s * 0.26f, cy, t, true);
                        triangle(c, cx - s * 0.16f, cy, t, true);
                        c.drawRoundRect(new RectF(cx - s * 0.46f - dp(3), cy - s * 0.44f,
                                cx - s * 0.46f, cy + s * 0.44f), dp(2), dp(2), p);
                    }
                    break;
                }
                case ICON_VOLUME:
                    speaker(c, cx, cy, s);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(dp(3));
                    p.setColor(ink2);
                    c.drawArc(new RectF(cx + s * 0.06f, cy - s * 0.28f,
                            cx + s * 0.62f, cy + s * 0.28f), -60, 120, false, p);
                    c.drawArc(new RectF(cx + s * 0.02f, cy - s * 0.48f,
                            cx + s * 0.86f, cy + s * 0.48f), -55, 110, false, p);
                    break;
                case ICON_SEEK:
                    p.setColor(ink2);
                    c.drawRoundRect(new RectF(cx - s * 0.5f, cy - dp(2),
                            cx + s * 0.5f, cy + dp(2)), dp(2), dp(2), p);
                    p.setColor(0xFF0A84FF);
                    c.drawRoundRect(new RectF(cx - s * 0.5f, cy - dp(3),
                            cx + s * 0.08f, cy + dp(3)), dp(3), dp(3), p);
                    p.setColor(0xFFFFFFFF);
                    c.drawCircle(cx + s * 0.08f, cy, dp(6), p);
                    break;
                case ICON_LIST: {
                    // 2x3 剧集网格，对应参考图右侧的选集方块
                    float cell = s * 0.24f, gap = s * 0.10f;
                    float tw = cell * 3f + gap * 2f, th = cell * 2f + gap;
                    for (int r = 0; r < 2; r++) {
                        for (int col = 0; col < 3; col++) {
                            float x = cx - tw / 2f + col * (cell + gap);
                            float y = cy - th / 2f + r * (cell + gap);
                            c.drawRoundRect(new RectF(x, y, x + cell, y + cell),
                                    dp(3), dp(3), p);
                        }
                    }
                    break;
                }
                case ICON_BRIGHTNESS: {
                    // 太阳：中间实心圆 + 八条放射光线
                    float r = s * 0.24f;
                    c.drawCircle(cx, cy, r, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(dp(3));
                    for (int i = 0; i < 8; i++) {
                        double a = Math.PI * 2 * i / 8.0;
                        float dx = (float) Math.cos(a), dy = (float) Math.sin(a);
                        c.drawLine(cx + dx * r * 1.55f, cy + dy * r * 1.55f,
                                cx + dx * r * 2.15f, cy + dy * r * 2.15f, p);
                    }
                    p.setStyle(Paint.Style.FILL);
                    break;
                }
                case ICON_MUTE:
                    // 标准静音：喇叭 + 一条贯穿整个图标的斜杠
                    speaker(c, cx, cy, s);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(dp(4));
                    p.setColor(0xFFFF6B6B);
                    c.drawLine(cx - s * 0.52f, cy - s * 0.52f,
                            cx + s * 0.52f, cy + s * 0.52f, p);
                    break;
            }
        }

        private void speaker(Canvas c, float cx, float cy, float s) {
            path.reset();
            path.moveTo(cx - s * 0.48f, cy - s * 0.16f);
            path.lineTo(cx - s * 0.22f, cy - s * 0.16f);
            path.lineTo(cx + s * 0.04f, cy - s * 0.46f);
            path.lineTo(cx + s * 0.04f, cy + s * 0.46f);
            path.lineTo(cx - s * 0.22f, cy + s * 0.16f);
            path.lineTo(cx - s * 0.48f, cy + s * 0.16f);
            path.close();
            c.drawPath(path, p);
        }

        private void triangle(Canvas c, float cx, float cy, float s, boolean left) {
            path.reset();
            if (left) {
                path.moveTo(cx - s * 0.42f, cy);
                path.lineTo(cx + s * 0.36f, cy - s * 0.48f);
                path.lineTo(cx + s * 0.36f, cy + s * 0.48f);
            } else {
                path.moveTo(cx + s * 0.42f, cy);
                path.lineTo(cx - s * 0.36f, cy - s * 0.48f);
                path.lineTo(cx - s * 0.36f, cy + s * 0.48f);
            }
            path.close();
            c.drawPath(path, p);
        }
    }

    private class SeekView extends View {
        private float progress = 0f;
        private boolean active = false;
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobRing = new Paint(Paint.ANTI_ALIAS_FLAG);

        SeekView(Context c) { super(c); }

        void setProgress(float p) { progress = Math.max(0f, Math.min(1f, p)); invalidate(); }
        void setActive(boolean a) { active = a; invalidate(); }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            // 焦点全部集中在蓝色时间轴与白色滑块上：聚焦时加粗蓝条、放大滑块并给蓝色光晕
            float barH = active ? dp(8) : dp(4);
            float y = (h - barH) / 2f;
            bg.setColor(active ? 0x66FFFFFF : 0x40FFFFFF);
            canvas.drawRoundRect(new RectF(0, y, w, y + barH), barH / 2, barH / 2, bg);
            fg.setColor(0xFF0A84FF);
            float pw = w * progress;
            if (pw > 0) canvas.drawRoundRect(new RectF(0, y, pw, y + barH), barH / 2, barH / 2, fg);
            float kr = active ? dp(9) : dp(5);
            knobRing.setColor(active ? 0x990A84FF : 0x44FFFFFF);
            canvas.drawCircle(pw, h / 2f, kr + (active ? dp(4) : dp(2)), knobRing);
            knob.setColor(0xFFFFFFFF);
            canvas.drawCircle(pw, h / 2f, kr, knob);
        }
    }
}
