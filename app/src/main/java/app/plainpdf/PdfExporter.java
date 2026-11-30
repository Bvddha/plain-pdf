package app.plainpdf;

import android.content.Context;
import android.graphics.Color;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission;
import com.tom_roush.pdfbox.pdmodel.encryption.PDEncryption;
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font;
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode;
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import com.tom_roush.pdfbox.util.Matrix;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.List;

/**
 * Writes the user's edits into a real PDF using PdfBox. Ink and text are drawn
 * straight into each page's content (so every PDF app shows them), on top of
 * the original content, which is left untouched. Only loaded when saving.
 */
final class PdfExporter {
    static final float HIGHLIGHT_ALPHA = 0.38f;

    private PdfExporter() {}

    /** @return true if the file had to be saved without its password. */
    static boolean export(Context context, File source, String password, Doc.Snapshot edits, File out)
            throws IOException {
        PDFBoxResourceLoader.init(context.getApplicationContext());
        try (PDDocument pd = password == null ? PDDocument.load(source) : PDDocument.load(source, password)) {
            Fonts.init(context);
            Writer w = new Writer(context, pd);
            int n = Math.min(pd.getNumberOfPages(), edits.pageCount);
            for (int i = 0; i < n; i++) {
                List<Annot> list = edits.annots.get(i);
                if (!list.isEmpty()) w.drawOnPage(pd.getPage(i), list);
            }
            for (int i = 0; i < n; i++) {
                int extra = edits.extraRot[i];
                if (extra != 0) {
                    PDPage page = pd.getPage(i);
                    page.setRotation((normalizedRotation(page) + extra) % 360);
                }
            }
            for (int i = n - 1; i >= 0; i--) {
                if (!edits.isKept(i)) pd.removePage(i);
            }
            try {
                if (pd.isEncrypted()) keepProtection(pd, password);
                pd.save(out);
                return false;
            } catch (IOException | RuntimeException e) {
                if (!pd.isEncrypted()) throw e;
                // Couldn't re-encrypt (e.g. opened with a user password only).
                pd.setAllSecurityToBeRemoved(true);
                pd.save(out);
                return true;
            }
        }
    }

    /**
     * Re-applies the file's password protection so the saved file needs the same
     * password to open, with the same restrictions. We only know the password that
     * was typed: if it was the "open" password it stays that; if it was the owner
     * password, it's used for both.
     */
    private static void keepProtection(PDDocument pd, String password) throws IOException {
        PDEncryption enc = pd.getEncryption();
        String typed = password == null ? "" : password;
        boolean wasOwner = pd.getCurrentAccessPermission().isOwnerPermission() && !typed.isEmpty();
        String owner = wasOwner ? typed : randomPassword();
        AccessPermission perms = new AccessPermission(enc != null ? enc.getPermissions() : -4);
        StandardProtectionPolicy policy = new StandardProtectionPolicy(owner, typed, perms);
        int bits = enc != null ? enc.getLength() : 128;
        policy.setEncryptionKeyLength(bits >= 256 ? 256 : 128);
        policy.setPreferAES(true);
        pd.protect(policy);
    }

    private static String randomPassword() {
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /** Rotation the way PDF viewers (and Android's renderer) interpret it. */
    static int normalizedRotation(PDPage page) {
        int r = (page.getRotation() / 90) % 4;
        if (r < 0) r += 4;
        return r * 90;
    }

    /**
     * Maps the page as displayed (points, origin top-left, y down, rotation
     * applied) to PDF user space.
     */
    static Matrix displayToUser(PDRectangle crop, int rotation) {
        float llx = crop.getLowerLeftX(), lly = crop.getLowerLeftY();
        float urx = crop.getUpperRightX(), ury = crop.getUpperRightY();
        switch (rotation) {
            case 90:
                return new Matrix(0, 1, 1, 0, llx, lly);
            case 180:
                return new Matrix(-1, 0, 0, 1, urx, lly);
            case 270:
                return new Matrix(0, -1, -1, 0, urx, ury);
            default:
                return new Matrix(1, 0, 0, -1, llx, ury);
        }
    }

    private static final class Writer {
        private final Context context;
        private final PDDocument pd;
        private PDType0Font font;

        Writer(Context context, PDDocument pd) {
            this.context = context;
            this.pd = pd;
        }

        void drawOnPage(PDPage page, List<Annot> list) throws IOException {
            Matrix m = displayToUser(page.getCropBox(), normalizedRotation(page));
            try (PDPageContentStream cs = new PDPageContentStream(pd, page,
                    PDPageContentStream.AppendMode.APPEND, true, true)) {
                cs.transform(m);
                for (Annot a : list) {
                    if (a instanceof Ink) drawInk(cs, (Ink) a);
                    else if (a instanceof TextNote) drawText(cs, (TextNote) a);
                }
            }
        }

        private void drawInk(PDPageContentStream cs, Ink ink) throws IOException {
            cs.saveGraphicsState();
            if (ink.kind == Ink.HIGHLIGHT) {
                PDExtendedGraphicsState gs = new PDExtendedGraphicsState();
                gs.setStrokingAlphaConstant(HIGHLIGHT_ALPHA);
                gs.setBlendMode(BlendMode.MULTIPLY);
                cs.setGraphicsStateParameters(gs);
            }
            cs.setStrokingColor(r(ink.color), g(ink.color), b(ink.color));
            cs.setLineWidth(ink.width);
            cs.setLineCapStyle(1);
            cs.setLineJoinStyle(1);
            float[] p = ink.pts;
            cs.moveTo(p[0], p[1]);
            if (p.length < 4) {
                cs.lineTo(p[0] + 0.01f, p[1]);
            } else {
                // Same smoothing as Ink.buildPath: quadratic curves through midpoints,
                // written as the equivalent cubic curves.
                float sx = p[0], sy = p[1];
                float px = p[0], py = p[1];
                for (int i = 2; i + 1 < p.length; i += 2) {
                    float x = p[i], y = p[i + 1];
                    float ex = (px + x) / 2f, ey = (py + y) / 2f;
                    cs.curveTo(sx + 2f / 3f * (px - sx), sy + 2f / 3f * (py - sy),
                            ex + 2f / 3f * (px - ex), ey + 2f / 3f * (py - ey),
                            ex, ey);
                    sx = ex;
                    sy = ey;
                    px = x;
                    py = y;
                }
                cs.lineTo(px, py);
            }
            cs.stroke();
            cs.restoreGraphicsState();
        }

        private void drawText(PDPageContentStream cs, TextNote t) throws IOException {
            PDType0Font f = font();
            cs.setNonStrokingColor(r(t.color), g(t.color), b(t.color));
            String[] lines = t.lines();
            for (int i = 0; i < lines.length; i++) {
                String line = printable(f, lines[i]);
                if (line.isEmpty()) continue;
                cs.beginText();
                cs.setFont(f, t.size);
                // Flip y back so glyphs are upright in our y-down page space.
                cs.setTextMatrix(new Matrix(1, 0, 0, -1, t.x, t.baseline(i)));
                cs.showText(line);
                cs.endText();
            }
        }

        private PDType0Font font() throws IOException {
            if (font == null) {
                try (InputStream in = context.getAssets().open(Fonts.ASSET)) {
                    font = PDType0Font.load(pd, in);
                }
            }
            return font;
        }

        /** Drops characters the font can't draw (e.g. emoji) instead of failing. */
        private static String printable(PDType0Font f, String s) {
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                i += Character.charCount(cp);
                if (cp == '\t') {
                    sb.append("    ");
                    continue;
                }
                if (Character.isISOControl(cp)) continue;
                String ch = new String(Character.toChars(cp));
                try {
                    f.encode(ch);
                    sb.append(ch);
                } catch (IllegalArgumentException | IOException e) {
                    sb.append('?');
                }
            }
            return sb.toString();
        }
    }

    private static float r(int c) {
        return Color.red(c) / 255f;
    }

    private static float g(int c) {
        return Color.green(c) / 255f;
    }

    private static float b(int c) {
        return Color.blue(c) / 255f;
    }
}
