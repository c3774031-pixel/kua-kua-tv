package cn.duncan.quarktv;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** 自绘拟物图标：文件夹 / 影片胶片。不依赖任何图片资源。 */
public class SkeuoDrawable extends Drawable {

    private final boolean folder;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint light = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    public SkeuoDrawable(boolean folder) {
        this.folder = folder;
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(1.2f);
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        float w = b.width(), h = b.height();
        if (w <= 0 || h <= 0) return;
        c.save();
        c.translate(b.left, b.top);
        if (folder) drawFolder(c, w, h); else drawFilm(c, w, h);
        c.restore();
    }

    private void drawFolder(Canvas c, float w, float h) {
        float tabTop = h * 0.10f;
        float bodyTop = h * 0.30f;
        float r = Math.max(3f, w * 0.09f);

        // 投影
        fill.setShader(null);
        fill.setColor(0x22000000); // 亮色白卡片上用淡投影，避免发脏
        c.drawRoundRect(new RectF(2, bodyTop + 4, w - 1, h + 1), r, r, fill);

        // 标签页
        path.reset();
        path.moveTo(2, bodyTop + 1);
        path.lineTo(2, tabTop + r);
        path.quadTo(2, tabTop, 2 + r, tabTop);
        path.lineTo(w * 0.44f, tabTop);
        path.lineTo(w * 0.55f, bodyTop + 1);
        path.close();
        fill.setShader(new LinearGradient(0, tabTop, 0, bodyTop, 0xFFFFE3AC, 0xFFF2B34A, Shader.TileMode.CLAMP));
        c.drawPath(path, fill);
        edge.setColor(0xFFB8751C);
        c.drawPath(path, edge);

        // 主体，暖黄渐变
        RectF body = new RectF(1, bodyTop, w - 1, h - 3);
        fill.setShader(new LinearGradient(0, bodyTop, w * 0.25f, h, 0xFFFFF1CE, 0xFFEDAA36, Shader.TileMode.CLAMP));
        c.drawRoundRect(body, r, r, fill);
        edge.setColor(0xFFA96C14);
        c.drawRoundRect(body, r, r, edge);

        // 顶部高光与底部暗边
        light.setColor(0x66FFFFFF);
        c.drawRoundRect(new RectF(3, bodyTop + 2, w - 3, bodyTop + 5), r, r, light);
        dark.setColor(0x3396510C);
        c.drawRoundRect(new RectF(2, h - 9, w - 2, h - 3), r, r, dark);

        // 折痕
        light.setColor(0x33FFFFFF);
        c.drawLine(3, bodyTop + (h - bodyTop) * 0.62f, w - 3, bodyTop + (h - bodyTop) * 0.62f, light);
    }

    private void drawFilm(Canvas c, float w, float h) {
        float r = Math.max(3f, w * 0.08f);
        RectF outer = new RectF(1, 1, w - 1, h - 1);

        fill.setShader(null);
        fill.setColor(0x22000000);
        c.drawRoundRect(new RectF(2, 4, w, h + 2), r, r, fill);

        fill.setShader(new LinearGradient(0, 0, 0, h, 0xFF4B5568, 0xFF232B38, Shader.TileMode.CLAMP));
        c.drawRoundRect(outer, r, r, fill);
        edge.setColor(0xFF151A24);
        c.drawRoundRect(outer, r, r, edge);

        // 上下齿孔
        light.setColor(0xFF9AA7BC);
        float hole = w * 0.075f;
        for (int i = 0; i < 5; i++) {
            float x = w * 0.13f + i * (w * 0.185f);
            c.drawRoundRect(new RectF(x, h * 0.10f, x + hole, h * 0.20f), 1.5f, 1.5f, light);
            c.drawRoundRect(new RectF(x, h * 0.80f, x + hole, h * 0.90f), 1.5f, 1.5f, light);
        }

        // 屏幕
        RectF screen = new RectF(w * 0.10f, h * 0.26f, w * 0.90f, h * 0.74f);
        fill.setShader(new LinearGradient(0, h * 0.26f, 0, h * 0.74f, 0xFF3D7FC4, 0xFF1C3F6E, Shader.TileMode.CLAMP));
        c.drawRoundRect(screen, 2.5f, 2.5f, fill);

        // 播放三角
        light.setColor(0xFFF2F7FF);
        path.reset();
        path.moveTo(w * 0.43f, h * 0.37f);
        path.lineTo(w * 0.43f, h * 0.63f);
        path.lineTo(w * 0.63f, h * 0.50f);
        path.close();
        c.drawPath(path, light);
    }

    @Override public void setAlpha(int alpha) { fill.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter cf) { fill.setColorFilter(cf); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
