package app.plainpdf;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Continuous vertical page view with pinch zoom, fling, a fast-scroll handle,
 * and the editing tools (pen, highlighter, text, eraser).
 *
 * Coordinates:
 *  - page points: PDF points of one page as displayed (top-left origin);
 *  - document space: all pages stacked at "fit width" (1 unit = 1 px at zoom 1);
 *  - screen: view pixels.
 */
public final class PdfView extends View {

    public interface Host {
        void onToggleChrome();

        void onTextTap(int page, float x, float y, TextNote existing);

        void onEditsChanged();

        void onPageIndicatorTap();
    }

    static final int TOOL_NONE = 0;
    static final int TOOL_PEN = 1;
    static final int TOOL_HIGHLIGHT = 2;
    static final int TOOL_TEXT = 3;
    static final int TOOL_ERASER = 4;

    private static final float MAX_ZOOM = 8f;

    private static final int OWNER_NAV = 0;
    private static final int OWNER_DRAW = 1;
    private static final int OWNER_TEXT = 2;
    private static final int OWNER_FAST = 3;

    private Session s;
    private Host host;
    private final float dp;
    private final float margin;
    private final float gap;
    private final int touchSlop;

    // layout (document space)
    private float[] top = new float[0];
    private float[] hgt = new float[0];
    private float availW;
    private float docH;
    private boolean layoutDirty = true;
    private int laidOutW = -1;
    private int pendingAnchorPage = -1;
    private float pendingAnchorFrac;

    // viewport. zoom 1 = page width fills the view; "fit" = whole page visible.
    private float zoom = 1f;
    private boolean fitMode = true;
    private int maxBitmapSide = 4096;
    private float sx, sy;
    private float padTop, padBottom;

    // input
    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaler;
    private boolean touching;
    private boolean scaling;
    private boolean flinging;
    private ValueAnimator zoomAnim;
    private int owner = OWNER_NAV;

    // tools
    private int tool = TOOL_NONE;
    private int toolColor = Color.BLACK;
    private float toolWidth = 2f;

    // stroke in progress
    private int strokePage = -1;
    private float[] strokePts = new float[512];
    private int strokeN;
    private float strokeScale = 1f;
    private final Matrix strokeInv = new Matrix();
    private final Path livePath = new Path();
    private float liveLastX, liveLastY;
    private boolean multi;
    private float lastFx, lastFy, lastSpan;

    // eraser
    private ArrayList<Doc.Removal> erased;
    private float eraseX = -1, eraseY;
    private boolean eraseHasLast;

    // text drag
    private TextNote dragNote;
    private int dragPage = -1;
    private float dragStartX, dragStartY, dragDx, dragDy;
    private boolean dragMoved;
    private final Matrix dragInv = new Matrix();

    // sharp re-renders of the visible area while zoomed in
    private final ArrayList<Patch> patches = new ArrayList<>();
    private int patchGen;
    private String lastJobsKey = "";

    // overlays
    private long indicatorUntil;
    private long fastUntil;
    private boolean fastDragging;
    private float fastGrab;
    private final RectF indicatorRect = new RectF();

    // paints & scratch
    private final Paint pagePaint = new Paint();
    private final Paint shadowPaint = new Paint();
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint inkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix tmpM = new Matrix();
    private final Matrix tmpInv = new Matrix();
    private final RectF tmpR = new RectF();
    private final RectF tmpR2 = new RectF();
    private final float[] tmpPts = new float[2];

    private static final class Patch {
        final int page;
        final RectF doc;
        final Bitmap bmp;
        final float zoom;

        Patch(int page, RectF doc, Bitmap bmp, float zoom) {
            this.page = page;
            this.doc = doc;
            this.bmp = bmp;
            this.zoom = zoom;
        }
    }

    public PdfView(Context context) {
        this(context, null);
    }

    public PdfView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        margin = 6 * dp;
        gap = 8 * dp;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        scroller = new OverScroller(context);
        gestures = new GestureDetector(context, new NavListener());
        scaler = new ScaleGestureDetector(context, new ScaleListener());
        scaler.setQuickScaleEnabled(false);

        pagePaint.setColor(Color.WHITE);
        shadowPaint.setColor(0x22000000);
        inkPaint.setStyle(Paint.Style.STROKE);
        inkPaint.setStrokeCap(Paint.Cap.ROUND);
        inkPaint.setStrokeJoin(Paint.Join.ROUND);
        boxPaint.setStyle(Paint.Style.STROKE);
        boxPaint.setColor(0xCC2563EB);
        pillPaint.setColor(0xD9202227);
        pillText.setColor(Color.WHITE);
        pillText.setTextSize(13 * dp);
        pillText.setTextAlign(Paint.Align.CENTER);
        thumbPaint.setColor(0x99505560);
        cursorPaint.setStyle(Paint.Style.STROKE);
        cursorPaint.setStrokeWidth(1.5f * dp);
        cursorPaint.setColor(0xCC505560);
        setFocusable(true);
    }

    // ---- setup ----------------------------------------------------------------

    void setSession(Session session, Host host) {
        this.s = session;
        this.host = host;
        if (session.viewValid) {
            zoom = session.viewZoom;
            fitMode = session.viewFit;
            pendingAnchorPage = session.viewPage;
            pendingAnchorFrac = session.viewFrac;
        } else {
            pendingAnchorPage = session.startPage;
            pendingAnchorFrac = session.startFrac;
        }
        layoutDirty = true;
        indicatorUntil = SystemClock.uptimeMillis() + 1500;
        invalidate();
    }

    /** Remembers where we are, for screen changes and reopening the file. */
    void saveState() {
        if (s == null || top.length == 0) return;
        float dy = sy / zoom + margin;
        int k = pageAtDocY(dy);
        s.viewValid = true;
        s.viewPage = k;
        s.viewFrac = (dy - top[k]) / (hgt[k] + gap);
        s.viewZoom = zoom;
        s.viewFit = fitMode;
    }

    void setContentPadding(float topPx, float bottomPx) {
        if (topPx == padTop && bottomPx == padBottom) return;
        padTop = topPx;
        padBottom = bottomPx;
        clampScroll();
        invalidate();
    }

    void setTool(int tool, int color, float width) {
        if (this.tool != tool) {
            strokePage = -1;
            strokeN = 0;
            dragNote = null;
        }
        this.tool = tool;
        this.toolColor = color;
        this.toolWidth = width;
        invalidate();
    }

    /** Page sizes, rotations or deletions changed. */
    void invalidateLayout() {
        layoutDirty = true;
        invalidate();
    }

    /** Re-lays out and puts page {@code k} at the top. */
    void invalidateLayout(int k) {
        pendingAnchorPage = k;
        pendingAnchorFrac = 0;
        invalidateLayout();
    }

    int pageCountVisible() {
        return s == null || s.doc == null ? 0 : s.doc.order.size();
    }

    int currentPage() {
        if (top.length == 0) return 0;
        float mid = padTop + (getHeight() - padTop - padBottom) / 2f;
        return pageAtDocY(toDocY(mid));
    }

    void scrollToPage(int k) {
        ensureLayout();
        if (top.length == 0) return;
        k = Math.max(0, Math.min(top.length - 1, k));
        scroller.forceFinished(true);
        sy = (top[k] - margin) * zoom;
        clampScroll();
        onScrolled();
        invalidate();
    }

    void onPageRendered(RenderWorker.Job job, Bitmap bmp) {
        if (job.type == RenderWorker.Job.PATCH) {
            if (job.generation != patchGen) return;
            for (int i = patches.size() - 1; i >= 0; i--) {
                if (patches.get(i).page == job.page) patches.remove(i);
            }
            if (patches.size() > 4) patches.remove(0);
            patches.add(new Patch(job.page, job.docRect, bmp, job.zoom));
        }
        invalidate();
    }

    // ---- layout -----------------------------------------------------------------

    private boolean ready() {
        return s != null && s.opened && s.doc != null && getWidth() > 0 && getHeight() > 0;
    }

    private float rotW(int o) {
        return s.doc.extraRot[o] % 180 == 0 ? s.pw[o] : s.ph[o];
    }

    private float rotH(int o) {
        return s.doc.extraRot[o] % 180 == 0 ? s.ph[o] : s.pw[o];
    }

    private void ensureLayout() {
        if (!ready()) return;
        if (!layoutDirty && laidOutW == getWidth()) return;

        int anchorK = -1;
        float anchorFrac = 0;
        float xFrac = maxScrollX() > 0 ? sx / maxScrollX() : 0;
        if (pendingAnchorPage >= 0) {
            anchorK = pendingAnchorPage;
            anchorFrac = pendingAnchorFrac;
            pendingAnchorPage = -1;
        } else if (top.length > 0) {
            // What's at the top of the screen (just under the page margin) stays put.
            float dy = sy / zoom + margin;
            anchorK = pageAtDocY(dy);
            anchorFrac = (dy - top[anchorK]) / (hgt[anchorK] + gap);
        }

        int n = s.doc.order.size();
        if (top.length != n) {
            top = new float[n];
            hgt = new float[n];
        }
        availW = Math.max(1, getWidth() - 2 * margin);
        float y = margin;
        for (int k = 0; k < n; k++) {
            int o = s.doc.order.get(k);
            top[k] = y;
            hgt[k] = availW * rotH(o) / Math.max(1f, rotW(o));
            y += hgt[k] + gap;
        }
        docH = n == 0 ? 0 : y - gap + margin;
        laidOutW = getWidth();
        layoutDirty = false;
        patches.clear();
        patchGen++;

        if (anchorK >= 0 && n > 0) {
            anchorK = Math.min(anchorK, n - 1);
            // Show the whole page; re-fit after folding/unfolding or rotating.
            if (fitMode) zoom = fitZoomFor(anchorK);
            sy = (top[anchorK] + anchorFrac * (hgt[anchorK] + gap) - margin) * zoom;
        }
        sx = xFrac * maxScrollX();
        clampScroll();
    }

    private int pageAtDocY(float dy) {
        int lo = 0, hi = top.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (top[mid] <= dy) lo = mid;
            else hi = mid - 1;
        }
        return Math.max(0, lo);
    }

    // ---- coordinates --------------------------------------------------------------

    private float offX() {
        float cw = getWidth() * zoom;
        return cw < getWidth() ? (getWidth() - cw) / 2f : 0f;
    }

    private float toScreenX(float dx) {
        return offX() + dx * zoom - sx;
    }

    private float toScreenY(float dy) {
        return padTop + dy * zoom - sy;
    }

    private float toDocX(float x) {
        return (x - offX() + sx) / zoom;
    }

    private float toDocY(float y) {
        return (y - padTop + sy) / zoom;
    }

    private float maxScrollX() {
        return Math.max(0, getWidth() * zoom - getWidth());
    }

    private float maxScrollY() {
        return Math.max(0, padTop + docH * zoom + padBottom - getHeight());
    }

    private void clampScroll() {
        sx = Math.max(0, Math.min(sx, maxScrollX()));
        sy = Math.max(0, Math.min(sy, maxScrollY()));
    }

    private void pageScreenRect(int k, RectF out) {
        float l = toScreenX(margin), t = toScreenY(top[k]);
        out.set(l, t, l + availW * zoom, t + hgt[k] * zoom);
    }

    /** Page points (original orientation) to screen pixels for visible page k. */
    private void pageMatrix(int k, Matrix out) {
        int o = s.doc.order.get(k);
        float w = s.pw[o], h = s.ph[o];
        int e = s.doc.extraRot[o];
        out.reset();
        switch (e) {
            case 90:
                out.setRotate(90);
                out.postTranslate(h, 0);
                break;
            case 180:
                out.setRotate(180);
                out.postTranslate(w, h);
                break;
            case 270:
                out.setRotate(270);
                out.postTranslate(0, w);
                break;
            default:
                break;
        }
        float scale = availW / Math.max(1f, rotW(o)) * zoom;
        out.postScale(scale, scale);
        out.postTranslate(toScreenX(margin), toScreenY(top[k]));
    }

    private float screenPerPoint(int k) {
        return availW / Math.max(1f, rotW(s.doc.order.get(k))) * zoom;
    }

    /** Visible page index under a screen point, or -1 if between pages. */
    private int pageAt(float x, float y) {
        if (top.length == 0) return -1;
        float dx = toDocX(x), dy = toDocY(y);
        int k = pageAtDocY(dy);
        if (dx < margin || dx > margin + availW || dy < top[k] || dy > top[k] + hgt[k]) return -1;
        return k;
    }

    private void toPagePoint(int k, float x, float y, float[] out) {
        pageMatrix(k, tmpM);
        tmpM.invert(tmpInv);
        out[0] = x;
        out[1] = y;
        tmpInv.mapPoints(out);
    }

    // ---- drawing ------------------------------------------------------------------

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        layoutDirty = true;
    }

    @Override
    protected void onDraw(Canvas c) {
        if (!ready()) return;
        if (c.isHardwareAccelerated()) {
            maxBitmapSide = Math.min(4096, Math.min(c.getMaximumBitmapWidth(), c.getMaximumBitmapHeight()));
        }
        ensureLayout();
        if (top.length == 0) return;
        int first = pageAtDocY(toDocY(0));
        int last = pageAtDocY(toDocY(getHeight()));
        for (int k = first; k <= last; k++) drawPage(c, k);

        if (eraseX >= 0) c.drawCircle(eraseX, eraseY, 12 * dp, cursorPaint);
        long now = SystemClock.uptimeMillis();
        drawFastScroll(c, now);
        drawIndicator(c, now);
        requestRenders(first, last);
    }

    private void drawPage(Canvas c, int k) {
        int o = s.doc.order.get(k);
        pageScreenRect(k, tmpR);
        if (tmpR.bottom < 0 || tmpR.top > getHeight()) return;
        c.drawRect(tmpR.left, tmpR.top + dp, tmpR.right, tmpR.bottom + 1.5f * dp, shadowPaint);
        c.drawRect(tmpR, pagePaint);

        int save = c.save();
        c.clipRect(tmpR);
        pageMatrix(k, tmpM);
        Bitmap base = s.cache.get(o);
        if (base != null) {
            c.save();
            c.concat(tmpM);
            tmpR2.set(0, 0, s.pw[o], s.ph[o]);
            c.drawBitmap(base, null, tmpR2, bitmapPaint);
            c.restore();
        }
        for (int i = 0; i < patches.size(); i++) {
            Patch p = patches.get(i);
            if (p.page != o) continue;
            tmpR2.set(toScreenX(p.doc.left), toScreenY(p.doc.top), toScreenX(p.doc.right), toScreenY(p.doc.bottom));
            c.drawBitmap(p.bmp, null, tmpR2, bitmapPaint);
        }

        c.concat(tmpM);
        float perPoint = screenPerPoint(k);
        List<Annot> list = s.doc.annots(o);
        for (int i = 0; i < list.size(); i++) {
            Annot a = list.get(i);
            if (a == dragNote) continue;
            drawAnnot(c, a);
            if (tool == TOOL_TEXT && a instanceof TextNote) drawTextBox(c, (TextNote) a, perPoint);
        }
        if (dragNote != null && dragPage == o) {
            c.save();
            c.translate(dragDx, dragDy);
            drawAnnot(c, dragNote);
            drawTextBox(c, dragNote, perPoint);
            c.restore();
        }
        if (strokePage == o && strokeN > 0) {
            setInkPaint(tool == TOOL_HIGHLIGHT ? Ink.HIGHLIGHT : Ink.PEN, toolColor, toolWidth);
            if (strokeN < 4) {
                inkPaint.setStyle(Paint.Style.FILL);
                c.drawCircle(strokePts[0], strokePts[1], toolWidth / 2f, inkPaint);
                inkPaint.setStyle(Paint.Style.STROKE);
            } else {
                c.drawPath(livePathWithTail(), inkPaint);
            }
        }
        c.restoreToCount(save);
    }

    private final Path tailPath = new Path();

    private Path livePathWithTail() {
        // livePath ends at the midpoint of the last segment; extend it to the finger.
        tailPath.set(livePath);
        tailPath.lineTo(strokePts[strokeN - 2], strokePts[strokeN - 1]);
        return tailPath;
    }

    private void setInkPaint(int kind, int color, float width) {
        inkPaint.setColor(color);
        inkPaint.setStrokeWidth(width);
        if (kind == Ink.HIGHLIGHT) inkPaint.setAlpha(Math.round(255 * PdfExporter.HIGHLIGHT_ALPHA));
        Compat.setHighlighterBlend(inkPaint, kind == Ink.HIGHLIGHT);
    }

    private void drawAnnot(Canvas c, Annot a) {
        if (a instanceof Ink) {
            Ink ink = (Ink) a;
            setInkPaint(ink.kind, ink.color, ink.width);
            c.drawPath(ink.path(), inkPaint);
        } else if (a instanceof TextNote) {
            TextNote t = (TextNote) a;
            textPaint.setTypeface(Fonts.typeface());
            textPaint.setColor(t.color);
            textPaint.setTextSize(t.size);
            String[] lines = t.lines();
            for (int i = 0; i < lines.length; i++) c.drawText(lines[i], t.x, t.baseline(i), textPaint);
        }
    }

    private void drawTextBox(Canvas c, TextNote t, float perPoint) {
        RectF b = t.bounds();
        float pad = 3 * dp / perPoint;
        boxPaint.setStrokeWidth(1.2f * dp / perPoint);
        boxPaint.setPathEffect(new DashPathEffect(new float[]{4 * dp / perPoint, 3 * dp / perPoint}, 0));
        c.drawRect(b.left - pad, b.top - pad, b.right + pad, b.bottom + pad, boxPaint);
    }

    private boolean fastScrollEnabled() {
        return docH * zoom > getHeight() * 4f;
    }

    private float trackTop() {
        return padTop + 12 * dp;
    }

    private float trackRange() {
        return Math.max(1, getHeight() - padBottom - 12 * dp - trackTop() - thumbH());
    }

    private float thumbH() {
        return 52 * dp;
    }

    private float thumbY() {
        float max = maxScrollY();
        return trackTop() + (max > 0 ? sy / max : 0) * trackRange();
    }

    private float overlayAlpha(long now, long until) {
        if (now < until) return 1f;
        float a = 1f - (now - until) / 250f;
        return Math.max(0, a);
    }

    private void drawFastScroll(Canvas c, long now) {
        if (!fastScrollEnabled()) return;
        float a = fastDragging ? 1f : overlayAlpha(now, fastUntil);
        if (a <= 0) return;
        float y = thumbY();
        float right = getWidth() - 4 * dp;
        thumbPaint.setColor(fastDragging ? 0xFF2563EB : 0x99505560);
        thumbPaint.setAlpha(Math.round(Color.alpha(thumbPaint.getColor()) * a));
        float w = fastDragging ? 8 * dp : 6 * dp;
        tmpR.set(right - w, y, right, y + thumbH());
        c.drawRoundRect(tmpR, w / 2, w / 2, thumbPaint);
        if (fastDragging) {
            String label = String.valueOf(currentPage() + 1);
            float tw = Math.max(44 * dp, pillText.measureText(label) + 24 * dp);
            tmpR.set(right - w - 12 * dp - tw, y + thumbH() / 2 - 18 * dp, right - w - 12 * dp, y + thumbH() / 2 + 18 * dp);
            pillPaint.setAlpha(230);
            c.drawRoundRect(tmpR, 18 * dp, 18 * dp, pillPaint);
            pillText.setTextSize(16 * dp);
            c.drawText(label, tmpR.centerX(), tmpR.centerY() + 6 * dp, pillText);
            pillText.setTextSize(13 * dp);
        }
        if (a < 1f || now < fastUntil) postInvalidateDelayed(a < 1f ? 16 : Math.max(16, fastUntil - now));
    }

    private void drawIndicator(Canvas c, long now) {
        float a = overlayAlpha(now, indicatorUntil);
        if (a <= 0 || top.length == 0) {
            indicatorRect.setEmpty();
            return;
        }
        String label = (currentPage() + 1) + " / " + top.length;
        float tw = pillText.measureText(label) + 28 * dp;
        float h = 30 * dp;
        float bottom = getHeight() - padBottom - 14 * dp;
        indicatorRect.set(getWidth() / 2f - tw / 2, bottom - h, getWidth() / 2f + tw / 2, bottom);
        pillPaint.setAlpha(Math.round(217 * a));
        pillText.setAlpha(Math.round(255 * a));
        c.drawRoundRect(indicatorRect, h / 2, h / 2, pillPaint);
        c.drawText(label, indicatorRect.centerX(), indicatorRect.centerY() + 4.5f * dp, pillText);
        pillText.setAlpha(255);
        if (a < 1f) postInvalidateOnAnimation();
        else postInvalidateDelayed(Math.max(16, indicatorUntil - now));
    }

    // ---- rendering requests ------------------------------------------------------

    private void requestRenders(int first, int last) {
        int n = top.length;
        ArrayList<RenderWorker.Job> jobs = new ArrayList<>();
        int center = Math.max(first, Math.min(last, currentPage()));
        boolean idle = !touching && !scaling && scroller.isFinished()
                && (zoomAnim == null || !zoomAnim.isRunning());
        for (int d = 0; d <= Math.max(center - first, last - center); d++) {
            if (center - d >= first) addBase(jobs, center - d, idle);
            if (d > 0 && center + d <= last) addBase(jobs, center + d, idle);
        }
        if (zoom <= 1.05f) {
            patches.clear();
        } else if (idle) {
            for (int k = first; k <= last; k++) addPatch(jobs, k);
        }
        // Prefetch neighbours if there's memory room.
        float rz = renderZoom();
        long pageBytes = (long) (availW * rz) * 4L * (long) (hgt[center] * rz);
        int room = (int) (s.cacheBudget / Math.max(1, pageBytes)) - (last - first + 1) - 1;
        if (room > 0 && last + 1 < n) { addBase(jobs, last + 1, idle); room--; }
        if (room > 0 && first - 1 >= 0) { addBase(jobs, first - 1, idle); room--; }
        if (room > 0 && last + 2 < n) addBase(jobs, last + 2, idle);

        StringBuilder key = new StringBuilder();
        for (RenderWorker.Job j : jobs) key.append(j.key).append('|');
        String k = key.toString();
        if (!k.equals(lastJobsKey)) {
            lastJobsKey = k;
            s.worker.submit(jobs);
        }
    }

    /** Pages are rendered at the size they're shown (up to page-width); closer zoom uses patches. */
    private float renderZoom() {
        return Math.min(1f, zoom);
    }

    private void addBase(List<RenderWorker.Job> jobs, int k, boolean idle) {
        if (k < 0 || k >= top.length) return;
        int o = s.doc.order.get(k);
        float w = s.pw[o], h = s.ph[o];
        float scale = availW / Math.max(1f, rotW(o)) * renderZoom();
        if (w * scale > maxBitmapSide || h * scale > maxBitmapSide) {
            scale = Math.min(maxBitmapSide / w, maxBitmapSide / h);
        }
        int bw = Math.max(1, Math.round(w * scale));
        int bh = Math.max(1, Math.round(h * scale));
        Bitmap b = s.cache.get(o);
        if (b != null && Math.abs(b.getHeight() / (float) b.getWidth() - h / w) < 0.02f) {
            // Keep what we have while the user is still moving, unless it's far off.
            if (!idle && b.getWidth() >= bw * 0.5f) return;
            if (b.getWidth() >= bw * 0.9f && b.getWidth() <= bw * 2f + 1) return;
        }
        Matrix m = new Matrix();
        m.setScale(bw / w, bh / h);
        jobs.add(new RenderWorker.Job(RenderWorker.Job.BASE, o, bw, bh, m,
                "b" + o + ":" + bw + "x" + bh, 0, null, 1f));
    }

    private void addPatch(List<RenderWorker.Job> jobs, int k) {
        int o = s.doc.order.get(k);
        pageScreenRect(k, tmpR);
        float l = Math.max(0, tmpR.left), t = Math.max(0, tmpR.top);
        float r = Math.min(getWidth(), tmpR.right), b = Math.min(getHeight(), tmpR.bottom);
        if (r - l < 8 || b - t < 8) return;
        Rect px = new Rect((int) Math.floor(l), (int) Math.floor(t), (int) Math.ceil(r), (int) Math.ceil(b));
        for (int i = 0; i < patches.size(); i++) {
            Patch p = patches.get(i);
            if (p.page != o || p.zoom != zoom) continue;
            float pl = toScreenX(p.doc.left), pt = toScreenY(p.doc.top);
            float pr = toScreenX(p.doc.right), pb = toScreenY(p.doc.bottom);
            if (pl <= px.left + 1 && pt <= px.top + 1 && pr >= px.right - 1 && pb >= px.bottom - 1) return;
        }
        Matrix m = new Matrix();
        pageMatrix(k, m);
        m.postTranslate(-px.left, -px.top);
        RectF doc = new RectF(toDocX(px.left), toDocY(px.top), toDocX(px.right), toDocY(px.bottom));
        jobs.add(new RenderWorker.Job(RenderWorker.Job.PATCH, o, px.width(), px.height(), m,
                "p" + o + ":" + px.toShortString() + ":" + zoom, patchGen, doc, zoom));
    }

    // ---- scrolling & zoom -----------------------------------------------------------

    private void scrollByPx(float dx, float dy) {
        sx += dx;
        sy += dy;
        clampScroll();
        onScrolled();
        invalidate();
    }

    private void onScrolled() {
        long now = SystemClock.uptimeMillis();
        indicatorUntil = now + 1200;
        fastUntil = now + 1500;
    }

    /** Zoom that shows all of page k (never wider than the view). */
    private float fitZoomFor(int k) {
        if (k < 0 || k >= hgt.length || getHeight() <= 0) return 1f;
        float contentH = getHeight() - padTop - padBottom;
        float z = contentH / (hgt[k] + 2 * margin);
        return Math.max(0.1f, Math.min(1f, z));
    }

    private float minZoom() {
        return Math.max(0.1f, Math.min(0.5f, fitZoomFor(currentPage()) * 0.75f));
    }

    /** Zoom so the current page fits the screen. */
    void fitPage() {
        if (top.length > 0) animateToFit(currentPage());
    }

    private void animateToFit(int k) {
        k = Math.max(0, Math.min(top.length - 1, k));
        final float z0 = zoom, sx0 = sx, sy0 = sy;
        final float z1 = fitZoomFor(k);
        final float sy1 = (top[k] - margin) * z1;
        fitMode = true;
        if (zoomAnim != null) zoomAnim.cancel();
        scroller.forceFinished(true);
        zoomAnim = ValueAnimator.ofFloat(0f, 1f);
        zoomAnim.setDuration(240);
        zoomAnim.setInterpolator(new DecelerateInterpolator());
        zoomAnim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            zoom = z0 + (z1 - z0) * f;
            sx = sx0 * (1 - f);
            sy = sy0 + (sy1 - sy0) * f;
            clampScroll();
            patchGen++;
            invalidate();
        });
        zoomAnim.start();
    }

    /** After a pinch: if it ended close to "whole page", settle exactly there. */
    private void snapToFitIfClose() {
        if (top.length == 0) return;
        int k = currentPage();
        float fit = fitZoomFor(k);
        if (Math.abs(zoom / fit - 1f) < 0.08f) animateToFit(k);
    }

    private void zoomAround(float fx, float fy, float z) {
        z = Math.max(minZoom(), Math.min(MAX_ZOOM, z));
        if (z == zoom) return;
        float dx = toDocX(fx), dy = toDocY(fy);
        zoom = z;
        sx = offX() + dx * zoom - fx;
        sy = padTop + dy * zoom - fy;
        clampScroll();
        patchGen++;
        invalidate();
    }

    private void animateZoom(float target, float fx, float fy) {
        if (zoomAnim != null) zoomAnim.cancel();
        final float start = zoom;
        zoomAnim = ValueAnimator.ofFloat(0f, 1f);
        zoomAnim.setDuration(220);
        zoomAnim.setInterpolator(new DecelerateInterpolator());
        zoomAnim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            zoomAround(fx, fy, start + (target - start) * f);
            if (f >= 1f) invalidate();
        });
        zoomAnim.start();
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            sx = scroller.getCurrX();
            sy = scroller.getCurrY();
            clampScroll();
            onScrolled();
            postInvalidateOnAnimation();
        } else if (flinging) {
            flinging = false;
            invalidate();
        }
    }

    private final class NavListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onDown(MotionEvent e) {
            return true;
        }

        @Override
        public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
            scrollByPx(dx, dy);
            return true;
        }

        @Override
        public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
            if (scaling) return false;
            scroller.fling(Math.round(sx), Math.round(sy), -Math.round(vx), -Math.round(vy),
                    0, Math.round(maxScrollX()), 0, Math.round(maxScrollY()));
            flinging = true;
            postInvalidateOnAnimation();
            return true;
        }

        @Override
        public boolean onSingleTapUp(MotionEvent e) {
            if (tool == TOOL_TEXT) {
                int k = pageAt(e.getX(), e.getY());
                if (k >= 0 && host != null) {
                    toPagePoint(k, e.getX(), e.getY(), tmpPts);
                    host.onTextTap(s.doc.order.get(k), tmpPts[0], tmpPts[1], null);
                }
                return true;
            }
            return false;
        }

        @Override
        public boolean onSingleTapConfirmed(MotionEvent e) {
            if (tool != TOOL_NONE || host == null) return false;
            if (!indicatorRect.isEmpty() && indicatorRect.contains(e.getX(), e.getY())) {
                host.onPageIndicatorTap();
            } else {
                performClick();
            }
            return true;
        }

        @Override
        public boolean onDoubleTap(MotionEvent e) {
            if (tool != TOOL_NONE) return false;
            int k = pageAt(e.getX(), e.getY());
            if (k < 0) k = currentPage();
            float fit = fitZoomFor(k);
            if (zoom > fit * 1.05f) {
                animateToFit(k);
            } else {
                // Zoom in: to page width if the page is shown much smaller, else 2.2x.
                fitMode = false;
                animateZoom(Math.max(1f, fit * 2.2f), e.getX(), e.getY());
            }
            return true;
        }
    }

    private final class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override
        public boolean onScaleBegin(ScaleGestureDetector d) {
            scaling = true;
            return true;
        }

        @Override
        public boolean onScale(ScaleGestureDetector d) {
            fitMode = false;
            zoomAround(d.getFocusX(), d.getFocusY(), zoom * d.getScaleFactor());
            return true;
        }

        @Override
        public void onScaleEnd(ScaleGestureDetector d) {
            scaling = false;
            snapToFitIfClose();
            invalidate();
        }
    }

    // ---- mouse & keyboard (tablets, Chromebooks, Samsung DeX) ----------------------

    @Override
    public boolean onGenericMotionEvent(MotionEvent e) {
        if (ready() && top.length > 0 && e.getActionMasked() == MotionEvent.ACTION_SCROLL
                && (e.getSource() & InputDevice.SOURCE_CLASS_POINTER) != 0) {
            float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            float h = e.getAxisValue(MotionEvent.AXIS_HSCROLL);
            if ((e.getMetaState() & KeyEvent.META_CTRL_ON) != 0) {
                if (v != 0) {
                    fitMode = false;
                    zoomAround(e.getX(), e.getY(), zoom * (v > 0 ? 1.15f : 1f / 1.15f));
                }
            } else {
                scrollByPx(-h * 64 * dp, -v * 64 * dp);
            }
            return true;
        }
        return super.onGenericMotionEvent(e);
    }

    boolean handleKey(int keyCode, KeyEvent e) {
        if (!ready() || top.length == 0) return false;
        float screen = Math.max(48 * dp, getHeight() - padTop - padBottom - 48 * dp);
        float line = 64 * dp;
        boolean ctrl = e.isCtrlPressed();
        switch (keyCode) {
            case KeyEvent.KEYCODE_PAGE_DOWN:
                smoothScroll(0, screen);
                return true;
            case KeyEvent.KEYCODE_PAGE_UP:
                smoothScroll(0, -screen);
                return true;
            case KeyEvent.KEYCODE_SPACE:
                smoothScroll(0, e.isShiftPressed() ? -screen : screen);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                smoothScroll(0, line);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                smoothScroll(0, -line);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                smoothScroll(line, 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                smoothScroll(-line, 0);
                return true;
            case KeyEvent.KEYCODE_MOVE_HOME:
                smoothScroll(0, -sy);
                return true;
            case KeyEvent.KEYCODE_MOVE_END:
                smoothScroll(0, maxScrollY() - sy);
                return true;
            case KeyEvent.KEYCODE_PLUS:
            case KeyEvent.KEYCODE_EQUALS:
            case KeyEvent.KEYCODE_NUMPAD_ADD:
            case KeyEvent.KEYCODE_ZOOM_IN:
                if (!ctrl && keyCode != KeyEvent.KEYCODE_ZOOM_IN) return false;
                fitMode = false;
                animateZoom(Math.min(MAX_ZOOM, zoom * 1.25f), getWidth() / 2f, getHeight() / 2f);
                return true;
            case KeyEvent.KEYCODE_MINUS:
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT:
            case KeyEvent.KEYCODE_ZOOM_OUT:
                if (!ctrl && keyCode != KeyEvent.KEYCODE_ZOOM_OUT) return false;
                fitMode = false;
                animateZoom(Math.max(minZoom(), zoom / 1.25f), getWidth() / 2f, getHeight() / 2f);
                return true;
            case KeyEvent.KEYCODE_0:
                if (!ctrl) return false;
                fitPage();
                return true;
            default:
                return false;
        }
    }

    private void smoothScroll(float dx, float dy) {
        if (zoomAnim != null) zoomAnim.cancel();
        int fromX = Math.round(sx), fromY = Math.round(sy);
        int toX = Math.round(Math.max(0, Math.min(maxScrollX(), sx + dx)));
        int toY = Math.round(Math.max(0, Math.min(maxScrollY(), sy + dy)));
        scroller.forceFinished(true);
        scroller.startScroll(fromX, fromY, toX - fromX, toY - fromY, 220);
        flinging = true;
        postInvalidateOnAnimation();
    }

    // ---- touch ----------------------------------------------------------------------

    /** A plain tap on the page shows/hides the toolbar (also reachable by accessibility services). */
    @Override
    public boolean performClick() {
        super.performClick();
        if (host != null && tool == TOOL_NONE) host.onToggleChrome();
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!ready() || top.length == 0) return false;
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            touching = true;
            if (!scroller.isFinished()) scroller.forceFinished(true);
            flinging = false;
            if (zoomAnim != null) zoomAnim.cancel();
            getParent().requestDisallowInterceptTouchEvent(true);
            if (fastScrollHit(e.getX(), e.getY())) owner = OWNER_FAST;
            else if (tool == TOOL_PEN || tool == TOOL_HIGHLIGHT || tool == TOOL_ERASER) owner = OWNER_DRAW;
            else if (tool == TOOL_TEXT && beginTextDrag(e)) owner = OWNER_TEXT;
            else owner = OWNER_NAV;
        }
        switch (owner) {
            case OWNER_FAST:
                handleFast(e);
                break;
            case OWNER_DRAW:
                handleDraw(e);
                break;
            case OWNER_TEXT:
                handleTextDrag(e);
                break;
            default:
                scaler.onTouchEvent(e);
                gestures.onTouchEvent(e);
                break;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touching = false;
            fastDragging = false;
            invalidate();
        }
        return true;
    }

    private boolean fastScrollHit(float x, float y) {
        if (!fastScrollEnabled() || SystemClock.uptimeMillis() > fastUntil) return false;
        float ty = thumbY();
        return x > getWidth() - 44 * dp && y >= ty - 16 * dp && y <= ty + thumbH() + 16 * dp;
    }

    private void handleFast(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                fastDragging = true;
                fastGrab = e.getY() - thumbY();
                invalidate();
                break;
            case MotionEvent.ACTION_MOVE:
                float f = (e.getY() - fastGrab - trackTop()) / trackRange();
                sy = Math.max(0, Math.min(1, f)) * maxScrollY();
                clampScroll();
                onScrolled();
                invalidate();
                break;
            default:
                break;
        }
    }

    // pen / highlighter / eraser: one finger uses the tool, two fingers move & zoom
    private void handleDraw(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                multi = false;
                strokePage = -1;
                strokeN = 0;
                eraseHasLast = false;
                if (tool == TOOL_ERASER) {
                    erased = new ArrayList<>();
                    eraseTo(e.getX(), e.getY());
                    break;
                }
                int k = pageAt(e.getX(), e.getY());
                if (k < 0) break;
                pageMatrix(k, tmpM);
                tmpM.invert(strokeInv);
                strokeScale = screenPerPoint(k);
                strokePage = s.doc.order.get(k);
                addStrokePoint(e.getX(), e.getY(), true);
                invalidate();
                break;
            }
            case MotionEvent.ACTION_POINTER_DOWN:
                // A second finger means "navigate": drop the stroke just started.
                strokePage = -1;
                strokeN = 0;
                eraseX = -1;
                multi = true;
                startTwoFinger(e, -1);
                invalidate();
                break;
            case MotionEvent.ACTION_MOVE:
                if (multi) {
                    twoFingerMove(e);
                } else if (tool == TOOL_ERASER) {
                    for (int h = 0; h < e.getHistorySize(); h++) eraseTo(e.getHistoricalX(h), e.getHistoricalY(h));
                    eraseTo(e.getX(), e.getY());
                } else if (strokePage >= 0) {
                    for (int h = 0; h < e.getHistorySize(); h++) {
                        addStrokePoint(e.getHistoricalX(h), e.getHistoricalY(h), false);
                    }
                    addStrokePoint(e.getX(), e.getY(), false);
                    invalidate();
                }
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (multi) startTwoFinger(e, e.getActionIndex());
                break;
            case MotionEvent.ACTION_UP:
                if (!multi) commitStroke();
                else snapToFitIfClose();
                commitErase();
                strokePage = -1;
                strokeN = 0;
                eraseX = -1;
                multi = false;
                break;
            case MotionEvent.ACTION_CANCEL:
                strokePage = -1;
                strokeN = 0;
                commitErase();
                eraseX = -1;
                multi = false;
                break;
            default:
                break;
        }
    }

    private void addStrokePoint(float x, float y, boolean first) {
        tmpPts[0] = x;
        tmpPts[1] = y;
        strokeInv.mapPoints(tmpPts);
        float px = tmpPts[0], py = tmpPts[1];
        if (!first) {
            float lx = strokePts[strokeN - 2], ly = strokePts[strokeN - 1];
            float d = (float) Math.hypot(px - lx, py - ly) * strokeScale;
            if (d < 1.5f * dp) return;
        }
        if (strokeN + 2 > strokePts.length) strokePts = Arrays.copyOf(strokePts, strokePts.length * 2);
        if (first) {
            livePath.reset();
            livePath.moveTo(px, py);
        } else {
            livePath.quadTo(liveLastX, liveLastY, (liveLastX + px) / 2f, (liveLastY + py) / 2f);
        }
        liveLastX = px;
        liveLastY = py;
        strokePts[strokeN++] = px;
        strokePts[strokeN++] = py;
    }

    private void commitStroke() {
        if (strokePage < 0 || strokeN < 2) return;
        float[] pts = Arrays.copyOf(strokePts, strokeN);
        Ink ink = new Ink(tool == TOOL_HIGHLIGHT ? Ink.HIGHLIGHT : Ink.PEN, toolColor, toolWidth, pts);
        s.doc.apply(Doc.add(strokePage, ink));
        strokePage = -1;
        strokeN = 0;
        if (host != null) host.onEditsChanged();
        invalidate();
    }

    private void eraseTo(float x, float y) {
        if (eraseHasLast) {
            float dx = x - eraseX, dy = y - eraseY;
            int steps = (int) Math.ceil(Math.hypot(dx, dy) / (6 * dp));
            for (int i = 1; i < steps; i++) eraseAt(eraseX + dx * i / steps, eraseY + dy * i / steps);
        }
        eraseAt(x, y);
        eraseX = x;
        eraseY = y;
        eraseHasLast = true;
        invalidate();
    }

    private void eraseAt(float x, float y) {
        int k = pageAt(x, y);
        if (k < 0) return;
        int o = s.doc.order.get(k);
        List<Annot> list = s.doc.annots(o);
        if (list.isEmpty()) return;
        toPagePoint(k, x, y, tmpPts);
        float tol = 12 * dp / screenPerPoint(k);
        ArrayList<Annot> mutable = s.doc.mutableAnnots(o);
        boolean changed = false;
        for (int i = mutable.size() - 1; i >= 0; i--) {
            Annot a = mutable.get(i);
            if (a.hit(tmpPts[0], tmpPts[1], tol)) {
                mutable.remove(i);
                erased.add(new Doc.Removal(o, a, i));
                changed = true;
            }
        }
        if (changed && host != null) host.onEditsChanged();
    }

    private void commitErase() {
        if (erased != null && !erased.isEmpty()) {
            s.doc.pushDone(Doc.removed(erased));
            if (host != null) host.onEditsChanged();
        }
        erased = null;
    }

    private void startTwoFinger(MotionEvent e, int skip) {
        float fx = 0, fy = 0;
        int n = 0;
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (i == skip) continue;
            fx += e.getX(i);
            fy += e.getY(i);
            n++;
        }
        if (n == 0) return;
        fx /= n;
        fy /= n;
        float span = 0;
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (i == skip) continue;
            span += (float) Math.hypot(e.getX(i) - fx, e.getY(i) - fy);
        }
        lastFx = fx;
        lastFy = fy;
        lastSpan = n > 1 ? span / n : 0;
    }

    private void twoFingerMove(MotionEvent e) {
        int n = e.getPointerCount();
        float fx = 0, fy = 0;
        for (int i = 0; i < n; i++) {
            fx += e.getX(i);
            fy += e.getY(i);
        }
        fx /= n;
        fy /= n;
        float span = 0;
        for (int i = 0; i < n; i++) span += (float) Math.hypot(e.getX(i) - fx, e.getY(i) - fy);
        span = n > 1 ? span / n : 0;
        scrollByPx(lastFx - fx, lastFy - fy);
        if (lastSpan > 0 && span > 0 && Math.abs(span / lastSpan - 1f) > 0.001f) {
            fitMode = false;
            zoomAround(fx, fy, zoom * span / lastSpan);
        }
        lastFx = fx;
        lastFy = fy;
        lastSpan = span;
    }

    // text tool: drag a text box to move it, tap it to edit, tap elsewhere to add
    private boolean beginTextDrag(MotionEvent e) {
        int k = pageAt(e.getX(), e.getY());
        if (k < 0) return false;
        int o = s.doc.order.get(k);
        List<Annot> list = s.doc.annots(o);
        if (list.isEmpty()) return false;
        toPagePoint(k, e.getX(), e.getY(), tmpPts);
        float tol = 10 * dp / screenPerPoint(k);
        for (int i = list.size() - 1; i >= 0; i--) {
            Annot a = list.get(i);
            if (a instanceof TextNote && a.hit(tmpPts[0], tmpPts[1], tol)) {
                dragNote = (TextNote) a;
                dragPage = o;
                dragStartX = e.getX();
                dragStartY = e.getY();
                dragDx = dragDy = 0;
                dragMoved = false;
                pageMatrix(k, tmpM);
                tmpM.invert(dragInv);
                return true;
            }
        }
        return false;
    }

    private void handleTextDrag(MotionEvent e) {
        if (dragNote == null) return;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - dragStartX, dy = e.getY() - dragStartY;
                if (!dragMoved && Math.hypot(dx, dy) > touchSlop) dragMoved = true;
                if (dragMoved) {
                    tmpPts[0] = dx;
                    tmpPts[1] = dy;
                    dragInv.mapVectors(tmpPts);
                    dragDx = tmpPts[0];
                    dragDy = tmpPts[1];
                    invalidate();
                }
                break;
            }
            case MotionEvent.ACTION_UP: {
                TextNote note = dragNote;
                int page = dragPage;
                dragNote = null;
                if (dragMoved) {
                    s.doc.apply(Doc.replace(page, note, note.movedBy(dragDx, dragDy)));
                    if (host != null) host.onEditsChanged();
                } else if (host != null) {
                    host.onTextTap(page, note.x, note.y, note);
                }
                invalidate();
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                dragNote = null;
                invalidate();
                break;
            default:
                break;
        }
    }
}
