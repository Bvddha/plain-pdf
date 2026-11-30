package app.plainpdf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;

/**
 * Writes annotated PDFs for pages with every rotation and odd crop boxes. The
 * outputs are checked by rendering them with pdfium (the engine Android uses):
 * see tools/check_export.py.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class PdfExporterTest {

    static final File OUT = new File("build/test-out");

    // {rotation, mediaLLx, mediaLLy, mediaURx, mediaURy, cropLLx, cropLLy, cropURx, cropURy}
    static final float[][] PAGES = {
            {0, 0, 0, 612, 792, 0, 0, 612, 792},
            {90, 0, 0, 612, 792, 0, 0, 612, 792},
            {180, 0, 0, 612, 792, 0, 0, 612, 792},
            {270, 0, 0, 612, 792, 0, 0, 612, 792},
            {90, 0, 0, 612, 792, 100, 150, 500, 650},
            {0, -50, -50, 562, 742, -50, -50, 562, 742},
    };

    static float dispW(float[] p) {
        float w = p[7] - p[5], h = p[8] - p[6];
        return p[0] % 180 == 0 ? w : h;
    }

    static float dispH(float[] p) {
        float w = p[7] - p[5], h = p[8] - p[6];
        return p[0] % 180 == 0 ? h : w;
    }

    @Test
    public void exportsEditsAtDisplayedPositions() throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        PDFBoxResourceLoader.init(ctx);
        Fonts.init(ctx);
        assertTrue(OUT.isDirectory() || OUT.mkdirs());
        File src = new File(OUT, "source.pdf");

        try (PDDocument d = new PDDocument()) {
            for (float[] p : PAGES) {
                PDPage page = new PDPage(new PDRectangle(p[1], p[2], p[3] - p[1], p[4] - p[2]));
                page.setCropBox(new PDRectangle(p[5], p[6], p[7] - p[5], p[8] - p[6]));
                page.setRotation((int) p[0]);
                d.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(d, page)) {
                    // Original content: a grey box around the crop area and a caption.
                    cs.setStrokingColor(0.6f, 0.6f, 0.6f);
                    cs.addRect(p[5] + 5, p[6] + 5, p[7] - p[5] - 10, p[8] - p[6] - 10);
                    cs.stroke();
                    cs.beginText();
                    cs.setFont(PDType1Font.HELVETICA, 14);
                    cs.newLineAtOffset(p[5] + 60, (p[6] + p[8]) / 2);
                    cs.showText("Original text, rotation " + (int) p[0]);
                    cs.endText();
                }
            }
            d.save(src);
        }

        Doc doc = new Doc(PAGES.length);
        for (int i = 0; i < PAGES.length; i++) {
            float w = dispW(PAGES[i]), h = dispH(PAGES[i]);
            // An "L" in the displayed top-left corner, 20pt from the edges.
            doc.apply(Doc.add(i, new Ink(Ink.PEN, 0xFF000000, 3f, new float[]{20, 120, 20, 20, 120, 20})));
            // A red dot near the displayed bottom-right corner.
            doc.apply(Doc.add(i, new Ink(Ink.PEN, 0xFFFF0000, 10f, new float[]{w - 30, h - 30})));
            // A yellow highlight band.
            doc.apply(Doc.add(i, new Ink(Ink.HIGHLIGHT, 0xFFFFE53B, 14f,
                    new float[]{30, 90, 100, 91, 180, 90})));
            doc.apply(Doc.add(i, new TextNote("Top left " + i + "\nsecond line", 30, 30, 12, 0xFF1E5EFF)));
        }
        File annotated = new File(OUT, "annotated.pdf");
        PdfExporter.export(ctx, src, null, doc.snapshot(), annotated);
        assertTrue(annotated.length() > 0);

        // Page operations: rotate the first page, delete the last one.
        doc.apply(Doc.rotate(0, 90));
        doc.apply(Doc.deletePage(PAGES.length - 1));
        File ops = new File(OUT, "ops.pdf");
        PdfExporter.export(ctx, src, null, doc.snapshot(), ops);
        try (PDDocument d = PDDocument.load(ops)) {
            assertEquals(PAGES.length - 1, d.getNumberOfPages());
            assertEquals(90, d.getPage(0).getRotation());
            assertEquals(180, d.getPage(1).getRotation() + 90);
        }

        // Undo brings back what was there.
        assertTrue(doc.undo());
        assertTrue(doc.undo());
        assertEquals(PAGES.length, doc.order.size());
        assertEquals(0, doc.extraRot[0]);
    }

    @Test
    public void unsupportedCharactersDoNotBreakSaving() throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        PDFBoxResourceLoader.init(ctx);
        assertTrue(OUT.isDirectory() || OUT.mkdirs());
        File src = new File(OUT, "plain.pdf");
        try (PDDocument d = new PDDocument()) {
            d.addPage(new PDPage(PDRectangle.A4));
            d.save(src);
        }
        Doc doc = new Doc(1);
        doc.apply(Doc.add(0, new TextNote("Smile 😀 café 中\tTab", 40, 40, 12, 0xFF000000)));
        File out = new File(OUT, "emoji.pdf");
        PdfExporter.export(ctx, src, null, doc.snapshot(), out);
        assertTrue(out.length() > 0);
    }
}
