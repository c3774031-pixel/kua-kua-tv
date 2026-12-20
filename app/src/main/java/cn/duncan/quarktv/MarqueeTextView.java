package cn.duncan.quarktv;

import android.content.Context;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.widget.TextView;

/**
 * 文件名放不下时，在焦点行左右缓慢往复飘动把文字完整显示出来。
 * 单向 MARQUEE 会一直往一个方向滚，这里用往复（到尾再回头），
 * 失焦即回到起点，避免整屏文字都在晃。
 */
public class MarqueeTextView extends TextView {

    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean active = false;
    private boolean forward = true;
    private int scrollOffset = 0;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!active || !isAttachedToWindow()) return;
            int limit = maxScroll();
            if (limit <= 0) { h.postDelayed(this, 250); return; }
            int x = scrollOffset;
            int step = 2; // 每 45ms 走 2px，约 44px/s，慢慢飘
            if (forward) {
                x += step;
                if (x >= limit) { x = limit; forward = false; }
            } else {
                x -= step;
                if (x <= 0) { x = 0; forward = true; }
            }
            scrollOffset = x;
            invalidate();
            h.postDelayed(this, 45);
        }
    };

    public MarqueeTextView(Context c) {
        super(c);
        setSingleLine(true);
        setHorizontallyScrolling(true);
        setEllipsize(null);
        setHorizontalFadingEdgeEnabled(true);
        setFadingEdgeLength((int) (18 * getResources().getDisplayMetrics().density));
    }

    private int maxScroll() {
        Layout l = getLayout();
        if (l == null || l.getLineCount() == 0 || getWidth() <= 0) return 0;
        return Math.max(0, (int) (l.getLineWidth(0) - getWidth()) + 8);
    }

    /** 由所在行的焦点变化驱动：只有选中的那一行才飘动。 */
    public void setMarqueeActive(boolean on) {
        if (on == active) return;
        active = on;
        h.removeCallbacks(tick);
        forward = true;
        if (on) h.postDelayed(tick, 500);
        else { scrollOffset = 0; invalidate(); }
    }

    /** 自己平移 Canvas，比依赖 TextView 内部 scrollTo 更稳（不会被 bringTextIntoView 重置） */
    @Override protected void onDraw(Canvas c) {
        if (scrollOffset > 0) {
            c.save();
            c.translate(-scrollOffset, 0);
            super.onDraw(c);
            c.restore();
        } else {
            super.onDraw(c);
        }
    }

    @Override protected void onDetachedFromWindow() {
        h.removeCallbacks(tick);
        active = false;
        super.onDetachedFromWindow();
    }
}
