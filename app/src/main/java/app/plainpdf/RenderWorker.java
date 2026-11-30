package app.plainpdf;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.pdf.LoadParams;
import android.graphics.pdf.PdfRenderer;
import android.graphics.pdf.RenderParams;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Owns Android's built-in PDF engine (PdfRenderer) on one background thread.
 * PdfRenderer is fast but single-threaded, so every call goes through here.
 *
 * Work order: commands (open / switch file) first, then the page renders the
 * screen currently needs (replaced wholesale as you scroll), then measuring the
 * remaining page sizes in the background.
 */
final class RenderWorker implements Runnable {
    private static final String TAG = "RenderWorker";

    static final int FAIL_IO = 1;
    static final int FAIL_PASSWORD = 2;
    static final int FAIL_WRONG_PASSWORD = 3;
    static final int FAIL_PASSWORD_UNSUPPORTED = 4;

    /** Results, always delivered on the main thread. */
    interface Callback {
        void onOpened(int pageCount, int[] widths, int[] heights);

        void onOpenFailed(int reason);

        void onMeasured(int[] widths, int[] heights);

        void onRendered(Job job, Bitmap bitmap);
    }

    static final class Job {
        static final int BASE = 0;
        static final int PATCH = 1;

        final int type;
        final int page;
        final int width;
        final int height;
        /** Page points (displayed orientation, top-left origin) to bitmap pixels. */
        final Matrix matrix;
        final String key;
        final int generation;
        /** For patches: the area covered, in the view's document coordinates. */
        final RectF docRect;
        final float zoom;

        Job(int type, int page, int width, int height, Matrix matrix, String key,
            int generation, RectF docRect, float zoom) {
            this.type = type;
            this.page = page;
            this.width = width;
            this.height = height;
            this.matrix = matrix;
            this.key = key;
            this.generation = generation;
            this.docRect = docRect;
            this.zoom = zoom;
        }
    }

    private final ContentResolver resolver;
    private final File workDir;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final ArrayDeque<Runnable> commands = new ArrayDeque<>();
    private final ArrayList<Job> pending = new ArrayList<>();
    private Job inFlight;
    private volatile boolean closed;

    // ---- state below is only touched on the worker thread ----
    private PdfRenderer renderer;
    private PdfRenderer.Page openPage;
    private int count;
    private int[] widths = new int[0];
    private int[] heights = new int[0];
    private boolean[] measured = new boolean[0];
    private int measureNext;
    private boolean measuredChanged;
    private String password;
    private Object renderParams;
    private volatile File localCopy;

    RenderWorker(ContentResolver resolver, File workDir, Callback callback) {
        this.resolver = resolver;
        this.workDir = workDir;
        this.callback = callback;
        Thread t = new Thread(this, "pdf-render");
        t.start();
    }

    // ---- API (main thread) -------------------------------------------------

    void open(Uri uri, String pw, int firstPage) {
        command(() -> doOpen(uri, pw, firstPage));
    }

    /**
     * Re-opens the engine on an identical local copy of the file, so the
     * original can be safely overwritten while we keep reading.
     */
    void switchTo(File file, Runnable done) {
        command(() -> {
            try {
                localCopy = file;
                closeRenderer();
                renderer = create(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), password);
            } catch (Throwable t) {
                Log.w(TAG, "switch failed", t);
            } finally {
                done.run();
            }
        });
    }

    /** Non-null once the document is being read from a private copy. */
    File localCopy() {
        return localCopy;
    }

    /** Replaces the queue of renders with what the screen needs right now. */
    void submit(List<Job> jobs) {
        synchronized (lock) {
            pending.clear();
            for (Job j : jobs) {
                if (inFlight != null && inFlight.key.equals(j.key)) continue;
                pending.add(j);
            }
            lock.notifyAll();
        }
    }

    void close() {
        synchronized (lock) {
            closed = true;
            pending.clear();
            commands.clear();
            lock.notifyAll();
        }
    }

    private void command(Runnable r) {
        synchronized (lock) {
            commands.add(r);
            lock.notifyAll();
        }
    }

    // ---- worker thread -----------------------------------------------------

    @Override
    public void run() {
        while (true) {
            Runnable cmd = null;
            Job job = null;
            synchronized (lock) {
                while (!closed && commands.isEmpty() && pending.isEmpty() && !needsMeasure()) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        closed = true;
                    }
                }
                if (closed) break;
                if (!commands.isEmpty()) {
                    cmd = commands.poll();
                } else if (!pending.isEmpty()) {
                    job = pending.remove(0);
                    inFlight = job;
                }
            }
            try {
                if (cmd != null) cmd.run();
                else if (job != null) render(job);
                else measureSome();
            } catch (Throwable t) {
                Log.w(TAG, "render work failed", t);
            } finally {
                synchronized (lock) {
                    inFlight = null;
                }
            }
        }
        closeRenderer();
    }

    private boolean needsMeasure() {
        return renderer != null && measureNext < count;
    }

    private void doOpen(Uri uri, String pw, int firstPage) {
        closeRenderer();
        ParcelFileDescriptor pfd = null;
        try {
            if (localCopy != null) {
                pfd = ParcelFileDescriptor.open(localCopy, ParcelFileDescriptor.MODE_READ_ONLY);
            } else {
                pfd = resolver.openFileDescriptor(uri, "r");
                if (pfd == null) throw new FileNotFoundException(String.valueOf(uri));
                if (!isSeekable(pfd)) {
                    // Some apps (email, cloud) hand over a stream; keep a private copy.
                    closeQuietly(pfd);
                    pfd = null;
                    File copy = new File(workDir, "source.pdf");
                    FileUtil.copy(resolver, uri, copy);
                    localCopy = copy;
                    pfd = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY);
                }
            }
            PdfRenderer r = create(pfd, pw);
            pfd = null; // owned by the renderer now
            renderer = r;
            password = pw;
            count = r.getPageCount();
            if (count <= 0) throw new IOException("No pages");
            widths = new int[count];
            heights = new int[count];
            measured = new boolean[count];
            measure(0);
            if (firstPage > 0 && firstPage < count) measure(firstPage);
            // Until measured, assume pages look like their neighbours; most PDFs do.
            for (int i = 1; i < count; i++) {
                if (!measured[i]) {
                    widths[i] = widths[0];
                    heights[i] = heights[0];
                }
            }
            measureNext = 0;
            measuredChanged = false;
            final int n = count;
            final int[] w = widths.clone(), h = heights.clone();
            post(() -> callback.onOpened(n, w, h));
        } catch (SecurityException e) {
            closeQuietly(pfd);
            closeRenderer();
            final int reason = Build.VERSION.SDK_INT < 35 ? FAIL_PASSWORD_UNSUPPORTED
                    : pw == null ? FAIL_PASSWORD : FAIL_WRONG_PASSWORD;
            post(() -> callback.onOpenFailed(reason));
        } catch (Throwable e) {
            Log.w(TAG, "open failed", e);
            closeQuietly(pfd);
            closeRenderer();
            post(() -> callback.onOpenFailed(FAIL_IO));
        }
    }

    private PdfRenderer create(ParcelFileDescriptor pfd, String pw) throws IOException {
        try {
            if (pw != null && Build.VERSION.SDK_INT >= 35) {
                return new PdfRenderer(pfd, new LoadParams.Builder().setPassword(pw).build());
            }
            return new PdfRenderer(pfd);
        } catch (IOException | RuntimeException e) {
            closeQuietly(pfd);
            throw e;
        }
    }

    private void measure(int i) {
        PdfRenderer.Page p = page(i);
        int w = p.getWidth(), h = p.getHeight();
        if (w <= 0 || h <= 0) {
            w = 612;
            h = 792;
        }
        if (widths[i] != w || heights[i] != h) measuredChanged = true;
        widths[i] = w;
        heights[i] = h;
        measured[i] = true;
    }

    private void measureSome() {
        int done = 0;
        while (measureNext < count && done < 8) {
            if (!measured[measureNext]) {
                measure(measureNext);
                done++;
            }
            measureNext++;
        }
        if (measuredChanged && (measureNext >= count || done > 0)) {
            measuredChanged = false;
            final int[] w = widths.clone(), h = heights.clone();
            post(() -> callback.onMeasured(w, h));
        }
    }

    private void render(Job job) {
        if (renderer == null || job.page >= count) return;
        PdfRenderer.Page p = page(job.page);
        if (!measured[job.page]) {
            measure(job.page);
            if (measuredChanged) {
                measuredChanged = false;
                final int[] w = widths.clone(), h = heights.clone();
                post(() -> callback.onMeasured(w, h));
            }
        }
        Bitmap bmp;
        try {
            bmp = Bitmap.createBitmap(job.width, job.height, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) {
            Log.w(TAG, "out of memory for page bitmap");
            return;
        }
        bmp.eraseColor(Color.WHITE);
        renderInto(p, bmp, job.matrix);
        post(() -> callback.onRendered(job, bmp));
    }

    private void renderInto(PdfRenderer.Page p, Bitmap bmp, Matrix m) {
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                if (renderParams == null) {
                    // Also show highlights and notes that other apps added.
                    renderParams = new RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
                            .setRenderFlags(RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS
                                    | RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS)
                            .build();
                }
                p.render(bmp, null, m, (RenderParams) renderParams);
                return;
            } catch (RuntimeException | LinkageError e) {
                Log.w(TAG, "render with params failed, falling back", e);
            }
        }
        p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
    }

    private PdfRenderer.Page page(int i) {
        if (openPage != null) {
            if (openPage.getIndex() == i) return openPage;
            openPage.close();
            openPage = null;
        }
        openPage = renderer.openPage(i);
        return openPage;
    }

    private void closeRenderer() {
        if (openPage != null) {
            try {
                openPage.close();
            } catch (RuntimeException ignored) {
            }
            openPage = null;
        }
        if (renderer != null) {
            try {
                renderer.close();
            } catch (RuntimeException ignored) {
            }
            renderer = null;
        }
    }

    private void post(Runnable r) {
        main.post(() -> {
            if (!closed) r.run();
        });
    }

    static boolean isSeekable(ParcelFileDescriptor pfd) {
        try {
            if (pfd.getStatSize() <= 0) return false;
            Os.lseek(pfd.getFileDescriptor(), 0, OsConstants.SEEK_SET);
            return true;
        } catch (ErrnoException | RuntimeException e) {
            return false;
        }
    }

    private static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd == null) return;
        try {
            pfd.close();
        } catch (IOException | RuntimeException ignored) {
        }
    }
}
