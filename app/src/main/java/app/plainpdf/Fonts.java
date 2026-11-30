package app.plainpdf;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Paint;
import android.graphics.Typeface;

/**
 * Text added to pages uses Liberation Sans (bundled with PdfBox) both on screen
 * and in the saved file, so what you see is what gets saved.
 */
final class Fonts {
    static final String ASSET = "com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf";
    // Liberation Sans vertical metrics, as fractions of the font size.
    static final float ASCENT = 0.905f;
    static final float LINE = 1.15f;

    private static AssetManager assets;
    private static Typeface typeface;
    private static Paint measure;

    private Fonts() {}

    static void init(Context c) {
        if (assets == null) assets = c.getApplicationContext().getAssets();
    }

    static Typeface typeface() {
        if (typeface == null) {
            try {
                typeface = assets != null ? Typeface.createFromAsset(assets, ASSET) : Typeface.SANS_SERIF;
            } catch (RuntimeException e) {
                typeface = Typeface.SANS_SERIF;
            }
        }
        return typeface;
    }

    /** Width of one line of text at the given size, measured without hinting. */
    static float width(String s, float size) {
        if (measure == null) {
            measure = new Paint(Paint.ANTI_ALIAS_FLAG);
            measure.setTypeface(typeface());
            measure.setTextSize(100f);
        }
        return measure.measureText(s) * size / 100f;
    }
}
