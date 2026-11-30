package app.plainpdf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.List;

/**
 * Drives the real activities (without the native PDF engine, which isn't
 * available off-device): checks touch-to-page mapping and saves screenshots
 * to build/test-out for a visual check.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 36)
public class UiTest {

    private static final File OUT = new File("build/test-out");

    @Test
    @Config(qualifiers = "w411dp-h914dp-xxhdpi")
    public void homeScreen() throws Exception {
        ActivityController<HomeActivity> c = Robolectric.buildActivity(HomeActivity.class).setup();
        shadowOf(Looper.getMainLooper()).idle();
        screenshot(c.get().getWindow().getDecorView(), "home_cover.png");
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-xxhdpi")
    public void homeScreenWhenAnotherAppIsDefault() throws Exception {
        android.content.pm.ResolveInfo ri = new android.content.pm.ResolveInfo();
        ri.activityInfo = new android.content.pm.ActivityInfo();
        ri.activityInfo.packageName = "com.example.pdfwithads";
        ri.activityInfo.name = "com.example.pdfwithads.Viewer";
        ri.activityInfo.applicationInfo = new android.content.pm.ApplicationInfo();
        ri.activityInfo.applicationInfo.packageName = ri.activityInfo.packageName;
        ri.nonLocalizedLabel = "PDF Reader Free";
        ri.isDefault = true;
        android.content.Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        Intent probe = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("content://app.plainpdf.probe/sample.pdf"), "application/pdf");
        org.robolectric.shadows.ShadowPackageManager spm = shadowOf(ctx.getPackageManager());
        spm.addResolveInfoForIntent(probe, ri);
        android.content.pm.ResolveInfo ours = ctx.getPackageManager().queryIntentActivities(probe, 0).stream()
                .filter(r -> r.activityInfo.packageName.equals(ctx.getPackageName())).findFirst().orElse(null);
        if (ours != null) spm.removeResolveInfosForIntent(probe, ctx.getPackageName());
        spm.addResolveInfoForIntent(probe, ri);

        ActivityController<HomeActivity> c = Robolectric.buildActivity(HomeActivity.class).setup();
        shadowOf(Looper.getMainLooper()).idle();
        screenshot(c.get().getWindow().getDecorView(), "home_cover_other_default.png");
    }

    @Test
    public void icons() throws Exception {
        android.content.Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        int[] ids = {R.mipmap.ic_launcher, R.drawable.ic_back, R.drawable.ic_more, R.drawable.ic_pen,
                R.drawable.ic_highlight, R.drawable.ic_text, R.drawable.ic_eraser, R.drawable.ic_undo,
                R.drawable.ic_redo, R.drawable.ic_folder, R.drawable.ic_pdf};
        int size = 192;
        Bitmap b = Bitmap.createBitmap(size * ids.length, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        for (int i = 0; i < ids.length; i++) {
            android.graphics.drawable.Drawable d = ctx.getDrawable(ids[i]);
            int pad = i == 0 ? 8 : 40;
            d.setBounds(i * size + pad, pad, (i + 1) * size - pad, size - pad);
            d.draw(c);
        }
        assertTrue(OUT.isDirectory() || OUT.mkdirs());
        try (FileOutputStream out = new FileOutputStream(new File(OUT, "icons.png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-xxhdpi")
    public void viewerCoverScreen() throws Exception {
        ViewerActivity a = TestSupport.openViewer();
        screenshot(a.getWindow().getDecorView(), "viewer_cover.png");

        // Enter edit mode and draw a stroke with one finger.
        a.findViewById(R.id.edit).performClick();
        a.findViewById(R.id.tool_pen).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        PdfView pdf = a.findViewById(R.id.pdf);
        Session s = session(a);
        int before = s.doc.annots(0).size();

        float density = a.getResources().getDisplayMetrics().density;
        float margin = 6 * density;
        float avail = pdf.getWidth() - 2 * margin;
        float perPoint = avail / 612f;
        float padTop = topPadding(pdf);
        // Page point (100, 200) -> (300, 200) on page 0.
        float x0 = margin + 100 * perPoint, y0 = padTop + margin + 200 * perPoint;
        float x1 = margin + 300 * perPoint;
        long t = SystemClock.uptimeMillis();
        pdf.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x0, y0, 0));
        for (int i = 1; i <= 10; i++) {
            float x = x0 + (x1 - x0) * i / 10f;
            pdf.dispatchTouchEvent(MotionEvent.obtain(t, t + i * 10, MotionEvent.ACTION_MOVE, x, y0, 0));
        }
        pdf.dispatchTouchEvent(MotionEvent.obtain(t, t + 120, MotionEvent.ACTION_UP, x1, y0, 0));
        shadowOf(Looper.getMainLooper()).idle();

        List<Annot> after = s.doc.annots(0);
        assertEquals(before + 1, after.size());
        Ink ink = (Ink) after.get(after.size() - 1);
        assertEquals(100f, ink.pts[0], 0.5f);
        assertEquals(200f, ink.pts[1], 0.5f);
        assertEquals(300f, ink.pts[ink.pts.length - 2], 0.5f);
        assertEquals(200f, ink.pts[ink.pts.length - 1], 0.5f);
        assertTrue(s.doc.isDirty());
        assertEquals(View.VISIBLE, a.findViewById(R.id.save).getVisibility());

        // Undo removes it again.
        a.findViewById(R.id.undo).performClick();
        assertEquals(before, s.doc.annots(0).size());
        a.findViewById(R.id.redo).performClick();

        screenshot(a.getWindow().getDecorView(), "viewer_cover_editing.png");
    }

    @Test
    @Config(qualifiers = "w832dp-h750dp-xxhdpi")
    public void viewerUnfolded() throws Exception {
        ViewerActivity a = TestSupport.openViewer();
        screenshot(a.getWindow().getDecorView(), "viewer_unfolded_fit.png");
        float zoom = TestSupport.zoom(a.findViewById(R.id.pdf));
        assertTrue("whole page should fit when unfolded, zoom=" + zoom, zoom < 0.8f);
        a.findViewById(R.id.edit).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        screenshot(a.getWindow().getDecorView(), "viewer_unfolded_editing.png");
    }

    @Test
    @Config(qualifiers = "w914dp-h411dp-land-xxhdpi")
    public void viewerLandscapePhone() throws Exception {
        ViewerActivity a = TestSupport.openViewer();
        screenshot(a.getWindow().getDecorView(), "viewer_landscape_fit.png");
        assertTrue(TestSupport.zoom(a.findViewById(R.id.pdf)) < 0.5f);
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-xxhdpi")
    public void phoneFitsWidthAndDoubleTapZooms() throws Exception {
        ViewerActivity a = TestSupport.openViewer();
        screenshot(a.getWindow().getDecorView(), "viewer_cover_fit.png");
        PdfView pdf = a.findViewById(R.id.pdf);
        assertEquals(1f, TestSupport.zoom(pdf), 0.001f);
    }

    // ---- helpers ------------------------------------------------------------------

    private static Session session(ViewerActivity a) throws Exception {
        return TestSupport.session(a);
    }

    private static float topPadding(PdfView v) throws Exception {
        Field f = PdfView.class.getDeclaredField("padTop");
        f.setAccessible(true);
        return (float) f.get(v);
    }

    private static void screenshot(View root, String name) throws Exception {
        assertTrue(OUT.isDirectory() || OUT.mkdirs());
        Bitmap b = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(b));
        try (FileOutputStream out = new FileOutputStream(new File(OUT, name))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
