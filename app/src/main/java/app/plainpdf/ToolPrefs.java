package app.plainpdf;

import android.content.Context;
import android.content.SharedPreferences;

/** Remembers each tool's color and size between uses. */
final class ToolPrefs {
    static final int[] PEN_COLORS = {0xFF111111, 0xFF1E5EFF, 0xFFE53935, 0xFF2E9E44, 0xFFF57C00, 0xFF8E24AA};
    static final int[] HIGHLIGHT_COLORS = {0xFFFFE53B, 0xFF8BF06B, 0xFFFF7EB6, 0xFF6FD3FF, 0xFFFFB74D};
    static final float[] PEN_WIDTHS = {1.2f, 2.4f, 4.5f};
    static final float[] HIGHLIGHT_WIDTHS = {8f, 14f, 22f};
    static final float[] TEXT_SIZES = {9f, 12f, 18f};

    private final SharedPreferences prefs;

    ToolPrefs(Context c) {
        prefs = c.getSharedPreferences("tools", Context.MODE_PRIVATE);
    }

    int[] palette(int tool) {
        return tool == PdfView.TOOL_HIGHLIGHT ? HIGHLIGHT_COLORS : PEN_COLORS;
    }

    int color(int tool) {
        int[] pal = palette(tool);
        return prefs.getInt("color" + tool, pal[0]);
    }

    int sizeIndex(int tool) {
        return Math.max(0, Math.min(2, prefs.getInt("size" + tool, 1)));
    }

    /** Stroke width (pen/highlighter) or text size, in PDF points. */
    float size(int tool) {
        int i = sizeIndex(tool);
        if (tool == PdfView.TOOL_HIGHLIGHT) return HIGHLIGHT_WIDTHS[i];
        if (tool == PdfView.TOOL_TEXT) return TEXT_SIZES[i];
        return PEN_WIDTHS[i];
    }

    void setColor(int tool, int color) {
        prefs.edit().putInt("color" + tool, color).apply();
    }

    void setSizeIndex(int tool, int index) {
        prefs.edit().putInt("size" + tool, index).apply();
    }

    int tool() {
        int t = prefs.getInt("tool", PdfView.TOOL_PEN);
        return t >= PdfView.TOOL_PEN && t <= PdfView.TOOL_ERASER ? t : PdfView.TOOL_PEN;
    }

    void setTool(int tool) {
        prefs.edit().putInt("tool", tool).apply();
    }

    /** Shows the "how to edit" hint the first few times. */
    boolean takeHint() {
        int n = prefs.getInt("hints", 0);
        if (n >= 3) return false;
        prefs.edit().putInt("hints", n + 1).apply();
        return true;
    }
}
