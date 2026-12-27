package cn.duncan.quarktv;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * Liquid Glass 工具集（API 23 兼容，纯 Canvas 实现，无系统模糊 API 依赖）。
 *
 * 设计语言：
 * - Real-time refraction：实时抓取下层 UI → 降采样 → 分离式盒模糊，
 *   聚焦模块作为透明透镜对下层做轻微放大折射，而不是盖一块蓝色实底。
 * - High transparency & Vibrant colors：材质高透，只用克制的虹彩边缘与活力色点缀。
 * - 左上角光源：所有高光从左上打向右下，阴影落在右下，形成分层空间距离。
 * - Layered architecture：背景内容层 / 渐变毛玻璃层 / 折射透镜层三层分离。
 */
public final class GlassKit {

    private GlassKit() { }

    /** 背景模糊半径：1/6 缩放 × 3px × 两趟 ≈ 36px 实际模糊，远高于 8px 下限 */
    private static final int BLUR_RADIUS = 3;
    /** 胶囊形：等价于 CSS border-radius: 999px */
    public static final float CAPSULE = 0f;

    public static int dp(View v, int value) {
        return (int) (value * v.getResources().getDisplayMetrics().density);
    }

    /**
     * 焦点滑动：只用 translation（不缩放，避免圆角栅格化成直角），
     * 从上次焦点的方向滑入，模拟 Apple 焦点引擎的弹簧位移交接。
     */
    public static void glide(View v, float dx, float dy) {
        if (v == null) return;
        v.animate().cancel();
        v.setTranslationX(dx);
        v.setTranslationY(dy);
        v.animate().translationX(0f).translationY(0f)
                .setDuration(260)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f))
                .start();
    }

    /** 实时背景采集与模糊场：每帧从下层 View 抓图并模糊，供所有玻璃透镜共用 */
    public static class Field {
        private View root;
        private Bitmap sharp;
        private Bitmap blurred;
        private int rootW = 1, rootH = 1;
        private int bw = 1, bh = 1;
        private boolean capturing = false;

        /** 抓图期间让所有透镜停止绘制，避免自我折射产生方形残影 */
        public boolean isCapturing() { return capturing; }

        public void bind(View rootView) {
            root = rootView;
        }

        public View root() { return root; }

        /** 抓取 root 上指定下层控件的实时画面并模糊（scale 1/6，两次 3px 盒模糊 ≈ 36px 实模糊） */
        public void refresh(View... behind) {
            if (root == null) return;
            int rw = root.getWidth(), rh = root.getHeight();
            if (rw <= 0 || rh <= 0) return;
            rootW = rw;
            rootH = rh;
            bw = Math.max(48, rw / 6);
            bh = Math.max(48, rh / 6);
            if (sharp == null || sharp.getWidth() != bw || sharp.getHeight() != bh) {
                sharp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                blurred = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            }
            sharp.eraseColor(0);
            Canvas c = new Canvas(sharp);
            c.scale((float) bw / rw, (float) bh / rh);
            capturing = true;
            for (View v : behind) {
                if (v == null || v.getVisibility() != View.VISIBLE) continue;
                c.save();
                c.translate(v.getLeft(), v.getTop());
                try { v.draw(c); } catch (Exception ignored) { }
                c.restore();
            }
            capturing = false;
            boxBlur(sharp, blurred, bw, bh, BLUR_RADIUS);
            boxBlur(blurred, sharp, bw, bh, BLUR_RADIUS);
            Bitmap t = sharp; sharp = blurred; blurred = t;
        }

        public Bitmap backdrop() { return blurred; }
        public float scaleX() { return (float) bw / rootW; }
        public float scaleY() { return (float) bh / rootH; }
    }

    /** 分离式盒模糊：两趟（横 + 纵），每通道独立求和，避免溢出 */
    private static void boxBlur(Bitmap src, Bitmap dst, int w, int h, int r) {
        int[] a = new int[w * h];
        int[] out = new int[w * h];
        src.getPixels(a, 0, w, 0, 0, w, h);
        int n = r * 2 + 1;
        // 横向
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int sa = 0, sr = 0, sg = 0, sb = 0;
            for (int x = -r; x <= r; x++) {
                int p = a[row + clamp(x, w - 1)];
                sa += (p >>> 24) & 0xFF; sr += (p >>> 16) & 0xFF;
                sg += (p >>> 8) & 0xFF; sb += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                out[row + x] = pack(sa / n, sr / n, sg / n, sb / n);
                int add = a[row + clamp(x + r + 1, w - 1)];
                int sub = a[row + clamp(x - r, w - 1)];
                sa += ((add >>> 24) & 0xFF) - ((sub >>> 24) & 0xFF);
                sr += ((add >>> 16) & 0xFF) - ((sub >>> 16) & 0xFF);
                sg += ((add >>> 8) & 0xFF) - ((sub >>> 8) & 0xFF);
                sb += (add & 0xFF) - (sub & 0xFF);
            }
        }
        // 纵向
        for (int x = 0; x < w; x++) {
            int sa = 0, sr = 0, sg = 0, sb = 0;
            for (int y = -r; y <= r; y++) {
                int p = out[clamp(y, h - 1) * w + x];
                sa += (p >>> 24) & 0xFF; sr += (p >>> 16) & 0xFF;
                sg += (p >>> 8) & 0xFF; sb += p & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                a[y * w + x] = pack(sa / n, sr / n, sg / n, sb / n);
                int add = out[clamp(y + r + 1, h - 1) * w + x];
                int sub = out[clamp(y - r, h - 1) * w + x];
                sa += ((add >>> 24) & 0xFF) - ((sub >>> 24) & 0xFF);
                sr += ((add >>> 16) & 0xFF) - ((sub >>> 16) & 0xFF);
                sg += ((add >>> 8) & 0xFF) - ((sub >>> 8) & 0xFF);
                sb += (add & 0xFF) - (sub & 0xFF);
            }
        }
        dst.setPixels(a, 0, w, 0, 0, w, h);
    }

    private static int clamp(int v, int max) { return v < 0 ? 0 : (v > max ? max : v); }
    private static int pack(int a, int r, int g, int b) {
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * 透明折射透镜：不做蓝色填充，而是把下层模糊画面轻微放大后透过自身显示，
     * 叠加左上角光源高光 + 极细虹彩折射边，形成「选中即折射」的效果。
     */
    public static class RefractionLens extends android.graphics.drawable.Drawable {
        private final Field field;
        private final View host;
        private final float radiusDp;
        private final boolean dark;
        private final Paint refract = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint light = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint spec = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Bitmap lensBitmap = null;
        private Canvas lensCanvas = null;
        private final int[] hostLoc = new int[2];
        private final int[] rootLoc = new int[2];

        /** dark=true 用于视频播放器，false 用于亮色文件浏览器；radiusDp=CAPSULE 时胶囊形 */
        public RefractionLens(Field field, View host, float radiusDp, boolean dark) {
            this.field = field;
            this.host = host;
            this.radiusDp = radiusDp;
            this.dark = dark;
            // 等价 translateZ(0)：用 elevation + ViewPropertyAnimator 走 GPU 渲染路径；
            // 不要 setLayerType(HARDWARE)，API 23 上它把 outline 退化成矩形，胶囊圆角会变方。
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1, dp(host, 1)));
            spec.setStyle(Paint.Style.STROKE);
            spec.setStrokeWidth(Math.max(1, dp(host, 1)));
            spec.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override public void draw(Canvas c) {
            if (field != null && field.isCapturing()) return; // 抓背景时不做自我折射
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            RectF f = new RectF(b);
            // border-radius: 999px → 胶囊半径取短边一半
            float radius = radiusDp == CAPSULE
                    ? Math.min(b.width(), b.height()) / 2f
                    : dp(host, (int) radiusDp);

            // 抗锯齿策略：离屏软件 Bitmap + AA 圆角 DST_IN 遮罩。
            //   clipPath 在 API 23 硬件加速下不抗锯齿（圆角全锯齿）；
            //   BitmapShader + drawRoundRect 会命中 libskia S32A_D32_Clamp_filter_DX 的
            //   SIGBUS(BUS_ADRALN) 原生崩溃。只有 drawBitmap + 离屏遮罩两条路都安全。
            if (lensBitmap == null || lensBitmap.getWidth() != b.width()
                    || lensBitmap.getHeight() != b.height()) {
                lensBitmap = Bitmap.createBitmap(b.width(), b.height(), Bitmap.Config.ARGB_8888);
                lensCanvas = new Canvas(lensBitmap);
            }
            lensBitmap.eraseColor(0);
            Canvas lc = lensCanvas;
            RectF local = new RectF(0, 0, b.width(), b.height());
            Rect localRect = new Rect(0, 0, b.width(), b.height());

            // 1) 透明透镜：把下层模糊画面轻微放大后透过自身显示
            Bitmap bg = field == null ? null : field.backdrop();
            if (bg != null && field.root() != null) {
                host.getLocationOnScreen(hostLoc);
                field.root().getLocationOnScreen(rootLoc);
                float ox = (hostLoc[0] - rootLoc[0]) * field.scaleX();
                float oy = (hostLoc[1] - rootLoc[1]) * field.scaleY();
                float sw = b.width() * field.scaleX() / 1.12f;
                float sh = b.height() * field.scaleY() / 1.12f;
                float cx = ox + b.width() * field.scaleX() / 2f;
                float cy = oy + b.height() * field.scaleY() / 2f;
                float left = clampF(cx - sw / 2f, 0, Math.max(0, bg.getWidth() - sw));
                float top = clampF(cy - sh / 2f, 0, Math.max(0, bg.getHeight() - sh));
                Rect src = new Rect((int) left, (int) top,
                        (int) Math.min(bg.getWidth(), left + sw),
                        (int) Math.min(bg.getHeight(), top + sh));
                refract.setAlpha(150); // 高透：下层画面清晰可辨
                lc.drawBitmap(bg, src, localRect, refract);
            }

            // 2) 高透玻璃本体：左上角光源打亮，右下轻微收暗
            light.setShader(new LinearGradient(0, 0, b.width(), b.height(),
                    new int[]{dark ? 0x18FFFFFF : 0x4DFFFFFF,
                            dark ? 0x04FFFFFF : 0x14FFFFFF,
                            dark ? 0x08FFFFFF : 0x08FFFFFF},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            lc.drawRoundRect(local, radius, radius, light);

            // 3) 同尺寸 BitmapShader + AA drawRoundRect：Shader 不做缩放，
            //    既得到平滑胶囊边缘，又避开 libskia 放大采样导致的 SIGBUS。
            BitmapShader bs = new BitmapShader(lensBitmap,
                    Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix lm = new Matrix();
            lm.setTranslate(b.left, b.top);
            bs.setLocalMatrix(lm);
            refract.setShader(bs);
            refract.setAlpha(255);
            c.drawRoundRect(f, radius, radius, refract);
            refract.setShader(null);

            // 5) 1px 半透明白色描边：左上亮、右下淡，渐变过渡避免硬边
            rim.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                    new int[]{dark ? 0x99FFFFFF : 0xB3FFFFFF,
                            dark ? 0x4DFFFFFF : 0x66FFFFFF,
                            dark ? 0x33FFFFFF : 0x40FFFFFF},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawRoundRect(f, radius, radius, rim);

            // 6) 左上角镜面高光：只亮上边与左边，明确光源方向，半透明白避免硬边
            spec.setColor(dark ? 0x99FFFFFF : 0xA6FFFFFF);
            c.drawLine(f.left + radius * 0.8f, f.top + dp(host, 1) / 2f,
                    f.right - radius * 0.8f, f.top + dp(host, 1) / 2f, spec);
            c.drawLine(f.left + dp(host, 1) / 2f, f.top + radius * 0.8f,
                    f.left + dp(host, 1) / 2f, f.bottom - radius * 0.8f, spec);
        }

        private static float clampF(float v, float lo, float hi) {
            return v < lo ? lo : (v > hi ? hi : v);
        }

        @Override public void setAlpha(int alpha) { refract.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { refract.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** 连续渐变毛玻璃：只模糊子菜单所在区域并柔和淡出，没有独立矩形玻璃块 */
    public static class GradientFrostView extends View {
        private final Field field;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Bitmap mask = Bitmap.createBitmap(64, 64, Bitmap.Config.ALPHA_8);
        private Bitmap cached = null;
        private boolean enabled = false;
        private boolean dark = true;

        public GradientFrostView(android.content.Context ctx, Field field, boolean dark) {
            super(ctx);
            this.field = field;
            this.dark = dark;
            buildMask();
        }

        public void setFrostEnabled(boolean on) {
            enabled = on;
            setVisibility(on ? View.VISIBLE : View.GONE);
            invalidate();
        }

        /** alpha = 横向渐变（左 28% 透明 → 右侧 70% 起全浓度）× 纵向羽化 */
        private void buildMask() {
            int[] px = new int[64 * 64];
            for (int y = 0; y < 64; y++) {
                float fy = y / 63f;
                float vy;
                if (fy < 0.08f) vy = fy / 0.08f;
                else if (fy > 0.92f) vy = (1f - fy) / 0.08f;
                else vy = 1f;
                for (int x = 0; x < 64; x++) {
                    float fx = x / 63f;
                    float vx = fx < 0.30f ? 0f : (fx > 0.68f ? 0.94f : (fx - 0.30f) / 0.38f * 0.94f);
                    px[y * 64 + x] = (int) (255 * vx * vy);
                }
            }
            mask.setPixels(px, 0, 64, 0, 0, 64, 64);
        }

        @Override protected void onDraw(Canvas c) {
            if (!enabled) return;
            Bitmap bg = field == null ? null : field.backdrop();
            if (bg != null) {
                int w = getWidth(), h = getHeight();
                if (w <= 0 || h <= 0) return;
                if (cached == null || cached.getWidth() != bg.getWidth()
                        || cached.getHeight() != bg.getHeight()) {
                    cached = Bitmap.createBitmap(bg.getWidth(), bg.getHeight(), Bitmap.Config.ARGB_8888);
                }
                Bitmap s = cached;
                s.eraseColor(0);
                Canvas sc = new Canvas(s);
                sc.drawBitmap(bg, 0, 0, null);
                p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
                sc.drawBitmap(mask, new Rect(0, 0, mask.getWidth(), mask.getHeight()),
                        new Rect(0, 0, bg.getWidth(), bg.getHeight()), p);
                p.setXfermode(null);
                p.setAlpha(255);
                c.drawBitmap(s, new Rect(0, 0, s.getWidth(), s.getHeight()),
                        new Rect(0, 0, w, h), p);
            }
            // 轻微暗化 + 左上角打亮的霜感渐变（连续过渡，不出现矩形边界）
            Shader sh = new LinearGradient(getWidth() * 0.30f, 0, getWidth(), 0,
                    0x00000000, dark ? 0x59000000 : 0x14000000, Shader.TileMode.CLAMP);
            p.setShader(sh);
            c.drawRect(getWidth() * 0.30f, 0, getWidth(), getHeight(), p);
            // 纯水平连续渐变，起点与遮罩一致，避免出现竖向硬边
            Shader sheen = new LinearGradient(getWidth() * 0.30f, 0, getWidth(), 0,
                    0x00000000, 0x14FFFFFF, Shader.TileMode.CLAMP);
            p.setShader(sheen);
            c.drawRect(getWidth() * 0.30f, 0, getWidth(), getHeight(), p);
            p.setShader(null);
        }
    }

    /** 亮色主界面环境底：左上光源 + 柔和活力色光斑，为折射透镜提供可折射的色彩层 */
    public static class AmbientBackdropView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        public AmbientBackdropView(android.content.Context ctx) {
            super(ctx);
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            // 主背景：左上亮白 → 右下淡蓝灰（左上角光源）
            p.setShader(new LinearGradient(0, 0, w, h,
                    new int[]{0xFFFFFFFF, 0xFFF2F6FC, 0xFFE9F0FA},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            // 柔和活力色光斑：蓝 / 青 / 橙 / 粉，低饱和高透明
            orb(c, w * 0.14f, h * 0.12f, w * 0.42f, 0x2E64D2FF);
            orb(c, w * 0.86f, h * 0.20f, w * 0.36f, 0x2230B0C7);
            orb(c, w * 0.78f, h * 0.86f, w * 0.40f, 0x26FF9F0A);
            orb(c, w * 0.24f, h * 0.92f, w * 0.34f, 0x20FF375F);
            p.setShader(null);
        }

        private void orb(Canvas c, float cx, float cy, float r, int core) {
            p.setShader(new android.graphics.RadialGradient(cx, cy, r,
                    core, 0x00000000, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r, p);
        }
    }
}
