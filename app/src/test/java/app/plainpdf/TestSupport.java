package app.plainpdf;

import static org.robolectric.Shadows.shadowOf;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Looper;

import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;

import java.io.File;
import java.lang.reflect.Field;

/** Opens the viewer with stand-in pages (Android's PDF engine isn't available off-device). */
final class TestSupport {
    private TestSupport() {}

    static ViewerActivity openViewer() throws Exception {
        // A file that doesn't exist: the engine reports failure, then we feed the
        // session pages ourselves, exactly as the engine would.
        Intent i = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.fromFile(new File("/nonexistent/Lease agreement.pdf")), "application/pdf")
                .setClassName("app.plainpdf", "app.plainpdf.ViewerActivity");
        ActivityController<ViewerActivity> c = Robolectric.buildActivity(ViewerActivity.class, i).setup();
        ViewerActivity a = c.get();
        Session s = session(a);
        long deadline = System.currentTimeMillis() + 5000;
        while (s.failReason == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            shadowOf(Looper.getMainLooper()).idle();
        }
        s.onName("Lease agreement.pdf");
        int n = 3;
        int[] w = new int[n], h = new int[n];
        for (int k = 0; k < n; k++) {
            w[k] = 612;
            h[k] = 792;
        }
        s.onOpened(n, w, h);
        for (int k = 0; k < n; k++) {
            s.onRendered(new RenderWorker.Job(RenderWorker.Job.BASE, k, 1224, 1584, null, "x" + k, 0, null, 1f),
                    fakePage(k));
        }
        // Some edits so they show in the screenshots.
        s.doc.apply(Doc.add(0, new Ink(Ink.HIGHLIGHT, 0xFFFFE53B, 14f, new float[]{60, 156, 300, 156, 420, 157})));
        s.doc.apply(Doc.add(0, new TextNote("Signed and approved", 330, 640, 12, 0xFF1E5EFF)));
        s.doc.apply(Doc.add(0, new Ink(Ink.PEN, 0xFF1E5EFF, 2.4f,
                new float[]{340, 700, 350, 690, 360, 705, 372, 688, 385, 704, 400, 692, 420, 700})));
        s.doc.markSaved(s.doc.marker());
        a.onEditsChanged();
        shadowOf(Looper.getMainLooper()).idle();
        return a;
    }

    /** A stand-in for a rendered page: a heading and lines of "text". */
    static Bitmap fakePage(int k) {
        Bitmap b = Bitmap.createBitmap(1224, 1584, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF222222);
        p.setTextSize(44);
        p.setFakeBoldText(true);
        c.drawText(k == 0 ? "Residential Lease Agreement" : "Section " + (k + 1), 120, 180, p);
        p.setColor(0xFF9AA0A6);
        for (int line = 0; line < 30; line++) {
            float y = 280 + line * 40;
            float end = (line % 6 == 5) ? 700 : 1104;
            c.drawRect(120, y, end, y + 14, p);
        }
        return b;
    }

    static Session session(ViewerActivity a) throws Exception {
        Field f = ViewerActivity.class.getDeclaredField("s");
        f.setAccessible(true);
        return (Session) f.get(a);
    }

    static float zoom(PdfView v) throws Exception {
        Field f = PdfView.class.getDeclaredField("zoom");
        f.setAccessible(true);
        return (float) f.get(v);
    }

    /** Runs a draw pass so the view lays out its pages. */
    static void draw(android.view.View v) {
        Bitmap b = Bitmap.createBitmap(Math.max(1, v.getWidth()), Math.max(1, v.getHeight()), Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(b));
    }
}
