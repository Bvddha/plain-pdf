package app.plainpdf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/**
 * Runs the main screens and editing flow on a range of Android versions, from
 * 7.0 to 16, to catch anything that only exists on newer versions.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = {24, 26, 28, 30, 33, 36})
public class CompatTest {

    @Test
    public void homeScreenOpens() {
        Robolectric.buildActivity(HomeActivity.class).setup().pause().resume();
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test
    public void viewAndEditFlow() throws Exception {
        ViewerActivity a = TestSupport.openViewer();
        PdfView pdf = a.findViewById(R.id.pdf);
        TestSupport.draw(pdf);
        Session s = TestSupport.session(a);

        // Full-screen reading on/off.
        a.onToggleChrome();
        a.onToggleChrome();

        // Highlighter stroke across the middle of the screen.
        a.findViewById(R.id.edit).performClick();
        a.findViewById(R.id.tool_highlight).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        int before = count(s);
        swipe(pdf, pdf.getWidth() * 0.2f, pdf.getHeight() * 0.5f, pdf.getWidth() * 0.8f);
        assertEquals(before + 1, count(s));

        // Eraser over the same line removes it.
        a.findViewById(R.id.tool_eraser).performClick();
        swipe(pdf, pdf.getWidth() * 0.2f, pdf.getHeight() * 0.5f, pdf.getWidth() * 0.8f);
        assertEquals(before, count(s));

        // Color/size popup, undo, leave edit mode.
        a.findViewById(R.id.tool_pen).performClick();
        a.findViewById(R.id.tool_pen).performClick();
        a.findViewById(R.id.undo).performClick();
        a.findViewById(R.id.edit).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(s.doc.isDirty());

        // Keyboard and mouse wheel.
        assertTrue(a.onKeyDown(KeyEvent.KEYCODE_PAGE_DOWN, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)));
        pdf.dispatchGenericMotionEvent(wheel(pdf.getWidth() / 2f, pdf.getHeight() / 2f, -1f));
        pdf.fitPage();
        TestSupport.draw(pdf);
    }

    private static int count(Session s) {
        int n = 0;
        for (int i = 0; i < s.pageCount; i++) n += s.doc.annots(i).size();
        return n;
    }

    private static void swipe(PdfView v, float x0, float y, float x1) {
        long t = SystemClock.uptimeMillis();
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x0, y, 0));
        for (int i = 1; i <= 8; i++) {
            v.dispatchTouchEvent(MotionEvent.obtain(t, t + i * 10, MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / 8f, y, 0));
        }
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 100, MotionEvent.ACTION_UP, x1, y, 0));
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static MotionEvent wheel(float x, float y, float amount) {
        MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
        coords[0].x = x;
        coords[0].y = y;
        coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, amount);
        long t = SystemClock.uptimeMillis();
        return MotionEvent.obtain(t, t, MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_MOUSE, 0);
    }
}
