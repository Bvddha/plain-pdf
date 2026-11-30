package app.plainpdf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission;
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException;
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;

/** Password-protected PDFs on Android versions before 15 (opened via an unlocked private copy). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class PasswordTest {

    @Test
    public void unlocksForViewingAndKeepsProtectionWhenSaving() throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        PDFBoxResourceLoader.init(ctx);
        File dir = new File("build/test-out");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File locked = new File(dir, "locked.pdf");
        try (PDDocument d = new PDDocument()) {
            d.addPage(new PDPage());
            StandardProtectionPolicy p = new StandardProtectionPolicy("owner-pw", "secret", new AccessPermission());
            p.setEncryptionKeyLength(128);
            d.protect(p);
            d.save(locked);
        }

        File view = new File(dir, "unlocked-view.pdf");
        try {
            RenderWorker.unlockCopy(ctx, locked, "wrong", view);
            fail("wrong password accepted");
        } catch (InvalidPasswordException expected) {
            // ok
        }
        RenderWorker.unlockCopy(ctx, locked, "secret", view);
        try (PDDocument v = PDDocument.load(view)) {
            assertFalse(v.isEncrypted());
            assertEquals(1, v.getNumberOfPages());
        }

        Doc doc = new Doc(1);
        doc.apply(Doc.add(0, new Ink(Ink.PEN, 0xFF000000, 2f, new float[]{10, 10, 100, 100})));
        File saved = new File(dir, "locked-edited.pdf");
        boolean removed = PdfExporter.export(ctx, locked, "secret", doc.snapshot(), saved);
        assertFalse("password protection should be kept", removed);
        try {
            PDDocument.load(saved).close();
            fail("saved copy opened without its password");
        } catch (InvalidPasswordException expected) {
            // ok
        }
        try (PDDocument d = PDDocument.load(saved, "secret")) {
            assertEquals(1, d.getNumberOfPages());
            assertTrue(d.isEncrypted());
        }
    }

    /** Files that open without a password but restrict e.g. printing keep those restrictions. */
    @Test
    public void ownerOnlyProtectionIsKept() throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        PDFBoxResourceLoader.init(ctx);
        File dir = new File("build/test-out");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File restricted = new File(dir, "restricted.pdf");
        try (PDDocument d = new PDDocument()) {
            d.addPage(new PDPage());
            AccessPermission ap = new AccessPermission();
            ap.setCanPrint(false);
            StandardProtectionPolicy p = new StandardProtectionPolicy("owner-pw", "", ap);
            p.setEncryptionKeyLength(128);
            d.protect(p);
            d.save(restricted);
        }
        Doc doc = new Doc(1);
        doc.apply(Doc.add(0, new TextNote("Hello", 40, 40, 12, 0xFF000000)));
        File saved = new File(dir, "restricted-edited.pdf");
        assertFalse(PdfExporter.export(ctx, restricted, null, doc.snapshot(), saved));
        try (PDDocument d = PDDocument.load(saved)) {
            assertTrue(d.isEncrypted());
            assertFalse(d.getCurrentAccessPermission().canPrint());
        }
    }
}
