package app.plainpdf;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * One open document: the renderer, page sizes, rendered pages and the user's
 * edits. Survives screen changes (folding, rotating, dark mode) so nothing is
 * reloaded.
 */
final class Session implements RenderWorker.Callback {
    private static final String TAG = "Session";
    static final ExecutorService IO = Executors.newSingleThreadExecutor();

    interface Ui {
        void onSessionName();

        void onSessionOpened();

        void onSessionFailed(int reason);

        void onSessionMeasured();

        void onPageRendered(RenderWorker.Job job, Bitmap bmp);

        void onSaveDone(SaveResult result);

        void onShareReady(File file);
    }

    static final class SaveResult {
        final boolean ok;
        final boolean readOnly;
        final boolean removedPassword;
        final String error;
        final Uri target;
        final boolean asCopy;
        final Doc.Edit marker;

        SaveResult(boolean ok, boolean readOnly, boolean removedPassword, String error,
                   Uri target, boolean asCopy, Doc.Edit marker) {
            this.ok = ok;
            this.readOnly = readOnly;
            this.removedPassword = removedPassword;
            this.error = error;
            this.target = target;
            this.asCopy = asCopy;
            this.marker = marker;
        }
    }

    final Context app;
    final ContentResolver resolver;
    final File workDir;
    final RenderWorker worker;
    final LruCache<Integer, Bitmap> cache;
    final long cacheBudget;
    private final Handler main = new Handler(Looper.getMainLooper());

    Uri uri;
    String name = "";
    String password;
    boolean opened;
    int failReason;
    int pageCount;
    int[] pw = new int[0];
    int[] ph = new int[0];
    Doc doc;

    /** Where to start reading. */
    final int startPage;
    final float startFrac;

    /** View position, kept across screen changes. */
    boolean viewValid;
    int viewPage;
    float viewFrac;
    float viewZoom = 1f;
    boolean viewFit = true;

    boolean saving;
    boolean finishAfterSave;
    private boolean closeRequested;
    private Ui ui;

    Session(Context context, Uri uri, int startPage, float startFrac) {
        this.app = context.getApplicationContext();
        this.resolver = app.getContentResolver();
        this.uri = uri;
        this.startPage = startPage;
        this.startFrac = startFrac;
        workDir = new File(app.getCacheDir(), "doc-" + System.currentTimeMillis() + "-" + (int) (Math.random() * 1e6));
        //noinspection ResultOfMethodCallIgnored
        workDir.mkdirs();

        ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        long mb = 1024L * 1024L;
        long budget = (am != null ? am.getMemoryClass() : 128) * mb / 2;
        cacheBudget = Math.max(48 * mb, Math.min(192 * mb, budget));
        cache = new LruCache<Integer, Bitmap>((int) (cacheBudget / 1024)) {
            @Override
            protected int sizeOf(Integer key, Bitmap value) {
                return Math.max(1, value.getAllocationByteCount() / 1024);
            }
        };

        worker = new RenderWorker(app, workDir, this);
        worker.open(uri, null, startPage);
        // Looked up in parallel so it never delays the first page.
        IO.execute(() -> {
            String n = FileUtil.displayName(resolver, uri);
            main.post(() -> {
                if (name.isEmpty()) onName(n);
            });
        });
        if (!cleaned) {
            cleaned = true;
            IO.execute(() -> cleanOldWorkDirs(app));
        }
    }

    void attach(Ui ui) {
        this.ui = ui;
    }

    void detach(Ui ui) {
        if (this.ui == ui) this.ui = null;
    }

    void retryWithPassword(String pw) {
        failReason = 0;
        password = pw;
        worker.open(uri, pw, startPage);
    }

    void close() {
        closeRequested = true;
        ui = null;
        if (!saving) release();
    }

    private void release() {
        worker.close();
        cache.evictAll();
        final File dir = workDir;
        IO.execute(() -> FileUtil.deleteRecursive(dir));
    }

    // ---- RenderWorker.Callback (main thread) --------------------------------

    void onName(String n) {
        name = n;
        if (ui != null) ui.onSessionName();
    }

    @Override
    public void onOpened(int count, int[] w, int[] h) {
        pageCount = count;
        pw = w;
        ph = h;
        if (doc == null || doc.pageCount != count) doc = new Doc(count);
        opened = true;
        failReason = 0;
        if (ui != null) ui.onSessionOpened();
    }

    @Override
    public void onOpenFailed(int reason) {
        failReason = reason;
        if (ui != null) ui.onSessionFailed(reason);
    }

    @Override
    public void onMeasured(int[] w, int[] h) {
        if (w.length != pageCount) return;
        pw = w;
        ph = h;
        if (ui != null) ui.onSessionMeasured();
    }

    @Override
    public void onRendered(RenderWorker.Job job, Bitmap bmp) {
        if (job.type == RenderWorker.Job.BASE) cache.put(job.page, bmp);
        if (ui != null) ui.onPageRendered(job, bmp);
    }

    // ---- saving --------------------------------------------------------------

    /** Saves all edits into {@code target} (the original file, or a new copy). */
    void save(Uri target, boolean asCopy) {
        if (saving || doc == null) return;
        saving = true;
        final Doc.Snapshot snap = doc.snapshot();
        final Doc.Edit marker = doc.marker();
        final String pw = password;
        IO.execute(() -> {
            SaveResult r;
            File out = new File(workDir, "out.pdf");
            try {
                boolean removedPw = build(snap, pw, out);
                try {
                    FileUtil.writeToUri(resolver, target, out);
                    r = new SaveResult(true, false, removedPw, null, target, asCopy, marker);
                } catch (SecurityException | IOException e) {
                    Log.w(TAG, "write failed", e);
                    boolean ro = e instanceof SecurityException || e instanceof java.io.FileNotFoundException;
                    r = new SaveResult(false, ro, false, e.getMessage(), target, asCopy, marker);
                }
            } catch (Throwable t) {
                Log.w(TAG, "save failed", t);
                r = new SaveResult(false, false, false, String.valueOf(t.getMessage()), target, asCopy, marker);
            } finally {
                //noinspection ResultOfMethodCallIgnored
                out.delete();
            }
            final SaveResult result = r;
            main.post(() -> {
                saving = false;
                if (result.ok && result.asCopy) {
                    uri = result.target;
                    name = FileUtil.displayName(resolver, result.target);
                }
                if (ui != null) ui.onSaveDone(result);
                if (closeRequested) release();
            });
        });
    }

    /** Makes a shareable file with the current edits. */
    void exportForShare() {
        if (doc == null) return;
        final Doc.Snapshot snap = doc.snapshot();
        final String pw = password;
        final String fileName = FileUtil.baseName(name).replaceAll("[\\\\/:*?\"<>|]", "_") + ".pdf";
        IO.execute(() -> {
            File dir = new File(app.getCacheDir(), ShareProvider.DIR);
            FileUtil.deleteRecursive(dir);
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File out = new File(dir, fileName);
            File result = null;
            try {
                build(snap, pw, out);
                result = out;
            } catch (Throwable t) {
                Log.w(TAG, "share export failed", t);
            }
            final File f = result;
            main.post(() -> {
                if (ui != null) ui.onShareReady(f);
            });
        });
    }

    /** @return true if password protection had to be removed. */
    private boolean build(Doc.Snapshot snap, String pw, File out) throws IOException {
        File src = ensureLocalCopy();
        if (snap.hasChanges()) return PdfExporter.export(app, src, pw, snap, out);
        FileUtil.copy(src, out);
        return false;
    }

    /**
     * Saving may overwrite the file we are reading, so first switch the renderer
     * to a private copy (identical bytes, so nothing visibly changes).
     */
    private File ensureLocalCopy() throws IOException {
        File existing = worker.localCopy();
        if (existing != null) return existing;
        File copy = new File(workDir, "source.pdf");
        FileUtil.copy(resolver, uri, copy);
        CountDownLatch latch = new CountDownLatch(1);
        worker.switchTo(copy, latch::countDown);
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) throw new IOException("Timed out preparing file");
        } catch (InterruptedException e) {
            throw new IOException(e);
        }
        return copy;
    }

    private static boolean cleaned;

    /** Removes leftovers from sessions that ended abruptly (older than a day). */
    static void cleanOldWorkDirs(Context c) {
        File[] dirs = c.getCacheDir().listFiles();
        if (dirs == null) return;
        long cutoff = System.currentTimeMillis() - 24L * 3600 * 1000;
        for (File d : dirs) {
            if (d.isDirectory() && d.getName().startsWith("doc-") && d.lastModified() < cutoff) {
                FileUtil.deleteRecursive(d);
            }
        }
    }
}
