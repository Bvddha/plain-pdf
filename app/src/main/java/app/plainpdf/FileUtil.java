package app.plainpdf;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

final class FileUtil {
    private FileUtil() {}

    static String displayName(ContentResolver cr, Uri uri) {
        if (uri == null) return "";
        if (ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            try (Cursor c = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && !c.isNull(0)) {
                    String n = c.getString(0);
                    if (n != null && !n.isEmpty()) return n;
                }
            } catch (RuntimeException ignored) {
                // Some providers don't support queries; fall through.
            }
        }
        String last = uri.getLastPathSegment();
        if (last != null) {
            int slash = last.lastIndexOf('/');
            if (slash >= 0) last = last.substring(slash + 1);
            if (!last.isEmpty()) return last;
        }
        return "Document.pdf";
    }

    static String baseName(String name) {
        if (name == null || name.isEmpty()) return "Document";
        String n = name;
        if (n.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) n = n.substring(0, n.length() - 4);
        return n.isEmpty() ? "Document" : n;
    }

    static void copy(ContentResolver cr, Uri from, File to) throws IOException {
        try (InputStream in = cr.openInputStream(from)) {
            if (in == null) throw new FileNotFoundException(String.valueOf(from));
            copy(in, to);
        }
    }

    static void copy(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from)) {
            copy(in, to);
        }
    }

    private static void copy(InputStream in, File to) throws IOException {
        File parent = to.getParentFile();
        if (parent != null) parent.mkdirs();
        try (OutputStream out = new FileOutputStream(to)) {
            pump(in, out);
        }
    }

    private static long pump(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[256 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            total += n;
        }
        return total;
    }

    /**
     * Overwrites the document at {@code uri} with {@code src}. Makes sure the old
     * contents are fully replaced (a longer old file must not leave a tail).
     *
     * @throws SecurityException     if we're not allowed to write there
     * @throws FileNotFoundException if it can't be opened for writing
     */
    static void writeToUri(ContentResolver cr, Uri uri, File src) throws IOException {
        ParcelFileDescriptor pfd = null;
        RuntimeException lastRuntime = null;
        for (String mode : new String[]{"rwt", "wt", "rw", "w"}) {
            try {
                pfd = cr.openFileDescriptor(uri, mode);
                if (pfd != null) break;
            } catch (FileNotFoundException | IllegalArgumentException | UnsupportedOperationException e) {
                if (e instanceof RuntimeException) lastRuntime = (RuntimeException) e;
            }
        }
        if (pfd == null) {
            if (lastRuntime != null) throw new FileNotFoundException("Not writable: " + lastRuntime.getMessage());
            throw new FileNotFoundException("Not writable");
        }
        try {
            long size;
            try (FileInputStream in = new FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(pfd.getFileDescriptor())) {
                try {
                    Os.lseek(pfd.getFileDescriptor(), 0, android.system.OsConstants.SEEK_SET);
                } catch (ErrnoException ignored) {
                    // pipes can't seek; they start empty anyway
                }
                size = pump(in, out);
                out.flush();
                try {
                    Os.ftruncate(pfd.getFileDescriptor(), size);
                } catch (ErrnoException ignored) {
                    // not a regular file (pipe/socket): nothing to truncate
                }
                try {
                    out.getFD().sync();
                } catch (IOException ignored) {
                }
            }
        } finally {
            pfd.close();
        }
    }

    static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
