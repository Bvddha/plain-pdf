package app.plainpdf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class DocTest {
    @Test
    public void dirtyTracksSavePoint() {
        Doc d = new Doc(3);
        assertFalse(d.isDirty());
        Ink a = new Ink(Ink.PEN, 0, 2, new float[]{0, 0, 10, 10});
        d.apply(Doc.add(0, a));
        assertTrue(d.isDirty());
        d.markSaved(d.marker());
        assertFalse(d.isDirty());
        d.undo();
        assertTrue(d.isDirty());
        d.redo();
        assertFalse(d.isDirty());
    }

    @Test
    public void eraseUndoRestoresOrder() {
        Doc d = new Doc(1);
        Ink a = new Ink(Ink.PEN, 0, 2, new float[]{0, 0, 10, 10});
        Ink b = new Ink(Ink.PEN, 0, 2, new float[]{20, 20, 30, 30});
        Ink c = new Ink(Ink.PEN, 0, 2, new float[]{40, 40, 50, 50});
        d.apply(Doc.add(0, a));
        d.apply(Doc.add(0, b));
        d.apply(Doc.add(0, c));
        // Eraser removes from the end backwards, as PdfView does.
        d.mutableAnnots(0).remove(2);
        d.mutableAnnots(0).remove(0);
        d.pushDone(Doc.removed(Arrays.asList(new Doc.Removal(0, c, 2), new Doc.Removal(0, a, 0))));
        assertEquals(Arrays.asList(b), d.annots(0));
        d.undo();
        assertEquals(Arrays.asList(a, b, c), d.annots(0));
        d.redo();
        assertEquals(Arrays.asList(b), d.annots(0));
    }

    @Test
    public void inkHitTesting() {
        Ink line = new Ink(Ink.PEN, 0, 2, new float[]{0, 0, 100, 0});
        assertTrue(line.hit(50, 2, 1));
        assertFalse(line.hit(50, 10, 1));
        Ink dot = new Ink(Ink.PEN, 0, 4, new float[]{5, 5});
        assertTrue(dot.hit(6, 6, 1));
    }

    @Test
    public void deleteAndRestorePage() {
        Doc d = new Doc(4);
        d.apply(Doc.deletePage(2));
        assertEquals(Arrays.asList(0, 1, 3), d.order);
        d.undo();
        assertEquals(Arrays.asList(0, 1, 2, 3), d.order);
    }
}
