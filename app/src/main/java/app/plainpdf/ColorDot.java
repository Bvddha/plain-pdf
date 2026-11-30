package app.plainpdf;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** A color swatch; its size can show stroke width. Used in the edit bar and the style popup. */
public final class ColorDot extends View {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private int color = Color.BLACK;
    private float sizeFrac = 0.6f;
    private boolean ringed;

    public ColorDot(Context c) {
        this(c, null);
    }

    public ColorDot(Context c, AttributeSet a) {
        super(c, a);
        dp = getResources().getDisplayMetrics().density;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.5f * dp);
    }

    /** @param sizeFrac 0..1, how big the dot is drawn */
    void set(int color, float sizeFrac, boolean ringed) {
        this.color = color;
        this.sizeFrac = sizeFrac;
        this.ringed = ringed;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float max = 11 * dp;
        float r = (4 * dp) + (max - 4 * dp) * sizeFrac;
        int alpha = isEnabled() ? 255 : 90;
        fill.setColor(color);
        fill.setAlpha(alpha);
        c.drawCircle(cx, cy, r, fill);
        // Thin outline so white/yellow stay visible.
        ring.setColor(0x40000000);
        ring.setAlpha(Math.min(alpha, 0x40));
        ring.setStrokeWidth(1f * dp);
        c.drawCircle(cx, cy, r, ring);
        if (ringed) {
            ring.setColor(getResources().getColor(R.color.accent, null));
            ring.setAlpha(alpha);
            ring.setStrokeWidth(2.5f * dp);
            c.drawCircle(cx, cy, max + 4 * dp, ring);
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        invalidate();
    }
}
