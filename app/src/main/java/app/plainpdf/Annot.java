package app.plainpdf;

import android.graphics.Path;
import android.graphics.RectF;

/**
 * Something the user added to a page. Coordinates are PDF points in the page's
 * own displayed orientation (origin top-left, y down), before any rotation the
 * user applied in this app. Annotations are immutable.
 */
abstract class Annot {
    abstract RectF bounds();

    abstract boolean hit(float x, float y, float tolerance);
}

/** A freehand pen or highlighter stroke. */
final class Ink extends Annot {
    static final int PEN = 0;
    static final int HIGHLIGHT = 1;

    final int kind;
    final int color;
    final float width;
    /** x0, y0, x1, y1, ... */
    final float[] pts;

    private final RectF bounds = new RectF();
    private Path path;

    Ink(int kind, int color, float width, float[] pts) {
        this.kind = kind;
        this.color = color;
        this.width = width;
        this.pts = pts;
        bounds.set(pts[0], pts[1], pts[0], pts[1]);
        for (int i = 2; i + 1 < pts.length; i += 2) bounds.union(pts[i], pts[i + 1]);
    }

    @Override
    RectF bounds() {
        return bounds;
    }

    Path path() {
        if (path == null) path = buildPath(pts, pts.length);
        return path;
    }

    /**
     * Smooths the stroke with quadratic curves through segment midpoints. The PDF
     * writer mirrors this exactly so the saved file matches the screen.
     */
    static Path buildPath(float[] p, int n) {
        Path path = new Path();
        if (n < 2) return path;
        path.moveTo(p[0], p[1]);
        if (n < 4) {
            path.lineTo(p[0] + 0.01f, p[1]);
            return path;
        }
        float px = p[0], py = p[1];
        for (int i = 2; i + 1 < n; i += 2) {
            float x = p[i], y = p[i + 1];
            path.quadTo(px, py, (px + x) / 2f, (py + y) / 2f);
            px = x;
            py = y;
        }
        path.lineTo(px, py);
        return path;
    }

    @Override
    boolean hit(float x, float y, float tolerance) {
        float r = tolerance + width / 2f;
        if (x < bounds.left - r || x > bounds.right + r || y < bounds.top - r || y > bounds.bottom + r) {
            return false;
        }
        float r2 = r * r;
        if (pts.length < 4) return dist2(x, y, pts[0], pts[1]) <= r2;
        for (int i = 0; i + 3 < pts.length; i += 2) {
            if (segDist2(x, y, pts[i], pts[i + 1], pts[i + 2], pts[i + 3]) <= r2) return true;
        }
        return false;
    }

    private static float dist2(float x, float y, float ax, float ay) {
        float dx = x - ax, dy = y - ay;
        return dx * dx + dy * dy;
    }

    static float segDist2(float x, float y, float ax, float ay, float bx, float by) {
        float vx = bx - ax, vy = by - ay;
        float len2 = vx * vx + vy * vy;
        float t = len2 == 0 ? 0 : ((x - ax) * vx + (y - ay) * vy) / len2;
        if (t < 0) t = 0;
        else if (t > 1) t = 1;
        return dist2(x, y, ax + t * vx, ay + t * vy);
    }
}

/** Typed text placed on the page. (x, y) is the top-left of the first line. */
final class TextNote extends Annot {
    final String text;
    final float x, y, size;
    final int color;

    private RectF bounds;
    private String[] lines;

    TextNote(String text, float x, float y, float size, int color) {
        this.text = text;
        this.x = x;
        this.y = y;
        this.size = size;
        this.color = color;
    }

    String[] lines() {
        if (lines == null) lines = text.split("\n", -1);
        return lines;
    }

    float baseline(int line) {
        return y + size * Fonts.ASCENT + line * size * Fonts.LINE;
    }

    @Override
    RectF bounds() {
        if (bounds == null) {
            float w = 0;
            for (String l : lines()) w = Math.max(w, Fonts.width(l, size));
            float h = size * Fonts.LINE * lines().length;
            bounds = new RectF(x, y, x + Math.max(w, size * 0.5f), y + h);
        }
        return bounds;
    }

    @Override
    boolean hit(float px, float py, float tolerance) {
        RectF b = bounds();
        return px >= b.left - tolerance && px <= b.right + tolerance
                && py >= b.top - tolerance && py <= b.bottom + tolerance;
    }

    TextNote movedBy(float dx, float dy) {
        return new TextNote(text, x + dx, y + dy, size, color);
    }

    TextNote withText(String t) {
        return new TextNote(t, x, y, size, color);
    }
}
