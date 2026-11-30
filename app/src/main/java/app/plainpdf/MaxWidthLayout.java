package app.plainpdf;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import android.widget.LinearLayout;

/** Keeps content a comfortable width on the big unfolded screen. */
public final class MaxWidthLayout extends LinearLayout {
    private final int maxWidth;
    private final int basePad;
    private int insetLeft, insetRight;

    public MaxWidthLayout(Context c, AttributeSet a) {
        super(c, a);
        TypedArray t = c.obtainStyledAttributes(a, R.styleable.MaxWidthLayout);
        maxWidth = t.getDimensionPixelSize(R.styleable.MaxWidthLayout_maxContentWidth,
                Math.round(620 * getResources().getDisplayMetrics().density));
        t.recycle();
        basePad = getPaddingLeft();
    }

    void setSideInsets(int left, int right) {
        insetLeft = left;
        insetRight = right;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int size = MeasureSpec.getSize(widthSpec);
        int avail = size - insetLeft - insetRight - 2 * basePad;
        int extra = Math.max(0, (avail - maxWidth) / 2);
        int l = insetLeft + basePad + extra, r = insetRight + basePad + extra;
        if (l != getPaddingLeft() || r != getPaddingRight()) {
            setPadding(l, getPaddingTop(), r, getPaddingBottom());
        }
        super.onMeasure(widthSpec, heightSpec);
    }
}
