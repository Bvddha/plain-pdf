package app.plainpdf;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.File;
import java.util.Collections;

/** Shows one PDF, with editing and saving. Opens straight from "Open with". */
public final class ViewerActivity extends Activity implements PdfView.Host, Session.Ui {
    static final String EXTRA_FROM_HOME = "app.plainpdf.FROM_HOME";
    private static final int REQ_SAVE_COPY = 11;

    private static final int MENU_SAVE_COPY = 1;
    private static final int MENU_SHARE = 2;
    private static final int MENU_GOTO = 3;
    private static final int MENU_ROTATE = 4;
    private static final int MENU_DELETE = 5;
    private static final int MENU_UNDO = 6;

    private Session s;
    private PdfView pdf;
    private View root, topBar, editBar, messageBox, spinner, more;
    private TextView title, save, edit, message, messageButton, hint;
    private ImageButton toolPen, toolHighlight, toolText, toolEraser, undo, redo;
    private ColorDot styleButton;
    private PopupWindow stylePopup;

    private ToolPrefs prefs;
    private boolean editing;
    private int tool;
    private boolean chromeHidden;
    private int insetTop, insetBottom, insetLeft, insetRight;
    private float dp;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable showSpinner = () -> {
        if (s != null && !s.opened && s.failReason == 0) spinner.setVisibility(View.VISIBLE);
    };
    private final Runnable hideHint = () -> hint.animate().alpha(0f).setDuration(200)
            .withEndAction(() -> hint.setVisibility(View.GONE)).start();

    private OnBackInvokedCallback backCallback;
    private boolean backRegistered;

    /** Kept across screen changes instead of reloading. */
    private static final class Retained {
        final Session session;
        final boolean editing;
        final boolean chromeHidden;

        Retained(Session session, boolean editing, boolean chromeHidden) {
            this.session = session;
            this.editing = editing;
            this.chromeHidden = chromeHidden;
        }
    }

    // ---- lifecycle --------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.activity_viewer);
        dp = getResources().getDisplayMetrics().density;
        Fonts.init(this);
        prefs = new ToolPrefs(this);
        tool = prefs.tool();
        bindViews();

        Object last = getLastNonConfigurationInstance();
        if (last instanceof Retained) {
            Retained r = (Retained) last;
            s = r.session;
            editing = r.editing;
            chromeHidden = r.chromeHidden;
        }
        if (s == null) {
            Uri uri = uriFrom(getIntent());
            if (uri == null) {
                showMessage(getString(R.string.err_no_file));
                return;
            }
            rememberIfPossible(getIntent(), uri);
            float[] pos = Recents.position(this, uri);
            s = new Session(this, uri, pos != null ? (int) pos[0] : 0, pos != null ? pos[1] : 0f);
            handler.postDelayed(showSpinner, 350);
        }
        s.attach(this);
        pdf.setSession(s, this);
        title.setText(s.name);
        if (chromeHidden) applyChrome(false);
        if (s.opened) onSessionOpened();
        else if (s.failReason != 0) onSessionFailed(s.failReason);
        setEditMode(editing);
    }

    private static Uri uriFrom(Intent i) {
        if (i == null) return null;
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            if (Build.VERSION.SDK_INT >= 33) return i.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            //noinspection deprecation
            return i.getParcelableExtra(Intent.EXTRA_STREAM);
        }
        return i.getData();
    }

    /** Files opened from a document picker can be reopened later from Recent. */
    @android.annotation.SuppressLint("WrongConstant")
    private void rememberIfPossible(Intent i, Uri uri) {
        if (i.getBooleanExtra(EXTRA_FROM_HOME, false)) return;
        if ((i.getFlags() & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) == 0) return;
        try {
            int flags = i.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            getContentResolver().takePersistableUriPermission(uri, flags);
            Recents.add(this, uri, null);
        } catch (SecurityException ignored) {
        }
    }

    private void bindViews() {
        root = findViewById(R.id.root);
        pdf = findViewById(R.id.pdf);
        topBar = findViewById(R.id.top_bar);
        editBar = findViewById(R.id.edit_bar);
        messageBox = findViewById(R.id.message_box);
        message = findViewById(R.id.message);
        messageButton = findViewById(R.id.message_button);
        spinner = findViewById(R.id.spinner);
        title = findViewById(R.id.title);
        save = findViewById(R.id.save);
        edit = findViewById(R.id.edit);
        more = findViewById(R.id.more);
        hint = findViewById(R.id.hint);
        toolPen = findViewById(R.id.tool_pen);
        toolHighlight = findViewById(R.id.tool_highlight);
        toolText = findViewById(R.id.tool_text);
        toolEraser = findViewById(R.id.tool_eraser);
        styleButton = findViewById(R.id.tool_style);
        undo = findViewById(R.id.undo);
        redo = findViewById(R.id.redo);

        findViewById(R.id.back).setOnClickListener(v -> leave());
        messageButton.setOnClickListener(v -> finish());
        save.setOnClickListener(v -> save(false));
        edit.setOnClickListener(v -> setEditMode(!editing));
        more.setOnClickListener(v -> showMoreMenu());
        toolPen.setOnClickListener(v -> selectTool(PdfView.TOOL_PEN));
        toolHighlight.setOnClickListener(v -> selectTool(PdfView.TOOL_HIGHLIGHT));
        toolText.setOnClickListener(v -> selectTool(PdfView.TOOL_TEXT));
        toolEraser.setOnClickListener(v -> selectTool(PdfView.TOOL_ERASER));
        styleButton.setOnClickListener(v -> showStylePopup());
        undo.setOnClickListener(v -> undoRedo(true));
        redo.setOnClickListener(v -> undoRedo(false));
        // Long-press tooltips for the icon buttons.
        for (View v : new View[]{toolPen, toolHighlight, toolText, toolEraser, styleButton, undo, redo, more}) {
            v.setTooltipText(v.getContentDescription());
        }

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            insetTop = bars.top;
            insetBottom = bars.bottom;
            insetLeft = bars.left;
            insetRight = bars.right;
            int p4 = Math.round(4 * dp);
            topBar.setPadding(p4 + insetLeft, insetTop, p4 + insetRight, 0);
            editBar.setPadding(insetLeft, 0, insetRight, insetBottom);
            messageBox.setPadding(insetLeft + Math.round(32 * dp), 0, insetRight + Math.round(32 * dp), 0);
            if (chromeHidden) topBar.setTranslationY(-(insetTop + 56 * dp));
            updatePadding();
            return WindowInsets.CONSUMED;
        });

        backCallback = this::onBack;
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        if (s == null) return null;
        pdf.saveState();
        s.detach(this);
        Retained r = new Retained(s, editing, chromeHidden);
        s = null; // don't close it in onDestroy
        return r;
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (s != null && s.opened) {
            pdf.saveState();
            Recents.savePosition(this, s.uri, s.viewPage, s.viewFrac);
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (stylePopup != null) stylePopup.dismiss();
        if (s != null) {
            s.detach(this);
            if (isFinishing()) s.close();
        }
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (s != null && level >= TRIM_MEMORY_UI_HIDDEN) s.cache.trimToSize(s.cache.maxSize() / 3);
    }

    // ---- session callbacks -----------------------------------------------------------

    @Override
    public void onSessionName() {
        title.setText(s.name);
    }

    @Override
    public void onSessionOpened() {
        handler.removeCallbacks(showSpinner);
        spinner.setVisibility(View.GONE);
        messageBox.setVisibility(View.GONE);
        pdf.setVisibility(View.VISIBLE);
        pdf.invalidateLayout();
        updateUi();
    }

    @Override
    public void onSessionFailed(int reason) {
        handler.removeCallbacks(showSpinner);
        spinner.setVisibility(View.GONE);
        switch (reason) {
            case RenderWorker.FAIL_PASSWORD:
                askPassword(false);
                break;
            case RenderWorker.FAIL_WRONG_PASSWORD:
                askPassword(true);
                break;
            case RenderWorker.FAIL_PASSWORD_UNSUPPORTED:
                showMessage(getString(R.string.err_password_unsupported));
                break;
            default:
                showMessage(getString(R.string.err_open));
                break;
        }
    }

    @Override
    public void onSessionMeasured() {
        pdf.invalidateLayout();
    }

    @Override
    public void onPageRendered(RenderWorker.Job job, Bitmap bmp) {
        pdf.onPageRendered(job, bmp);
    }

    // ---- UI state ------------------------------------------------------------------------

    private void showMessage(String text) {
        message.setText(text);
        messageBox.setVisibility(View.VISIBLE);
        spinner.setVisibility(View.GONE);
        pdf.setVisibility(View.GONE);
        updateUi();
    }

    private boolean isOpen() {
        return s != null && s.opened && s.doc != null;
    }

    private void updateUi() {
        boolean open = isOpen();
        boolean saving = s != null && s.saving;
        boolean dirty = open && s.doc.isDirty();
        save.setVisibility(open && (dirty || saving) ? View.VISIBLE : View.GONE);
        save.setText(saving ? R.string.saving : R.string.save);
        save.setEnabled(!saving);
        edit.setVisibility(open ? View.VISIBLE : View.GONE);
        more.setVisibility(open ? View.VISIBLE : View.GONE);
        undo.setEnabled(open && s.doc.canUndo());
        redo.setEnabled(open && s.doc.canRedo());
        updateBackCallback();
    }

    private void updatePadding() {
        float topPad = insetTop + 56 * dp;
        float bottomPad = editing ? insetBottom + 64 * dp : insetBottom;
        pdf.setContentPadding(topPad, bottomPad);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) hint.getLayoutParams();
        lp.bottomMargin = Math.round(bottomPad + 56 * dp);
        hint.setLayoutParams(lp);
    }

    @Override
    public void onToggleChrome() {
        if (editing) return;
        chromeHidden = !chromeHidden;
        applyChrome(true);
    }

    private void applyChrome(boolean animate) {
        float ty = chromeHidden ? -(insetTop + 56 * dp) : 0;
        if (animate) topBar.animate().translationY(ty).setDuration(180).start();
        else topBar.setTranslationY(ty);
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            if (chromeHidden) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.systemBars());
            } else {
                c.show(WindowInsets.Type.systemBars());
            }
        }
    }

    // ---- editing ----------------------------------------------------------------------------

    private void setEditMode(boolean on) {
        if (on && !isOpen()) on = false;
        editing = on;
        if (on && chromeHidden) {
            chromeHidden = false;
            applyChrome(true);
        }
        editBar.setVisibility(on ? View.VISIBLE : View.GONE);
        edit.setText(on ? R.string.done : R.string.edit);
        if (!on && stylePopup != null) stylePopup.dismiss();
        applyTool();
        updatePadding();
        updateUi();
        if (on && prefs.takeHint()) showHint(R.string.edit_hint);
    }

    private void selectTool(int t) {
        if (t == tool && t != PdfView.TOOL_ERASER) {
            showStylePopup();
            return;
        }
        tool = t;
        prefs.setTool(t);
        applyTool();
        if (t == PdfView.TOOL_TEXT) showHint(R.string.text_hint_tap);
    }

    private void applyTool() {
        pdf.setTool(editing ? tool : PdfView.TOOL_NONE, prefs.color(tool), prefs.size(tool));
        toolPen.setSelected(tool == PdfView.TOOL_PEN);
        toolHighlight.setSelected(tool == PdfView.TOOL_HIGHLIGHT);
        toolText.setSelected(tool == PdfView.TOOL_TEXT);
        toolEraser.setSelected(tool == PdfView.TOOL_ERASER);
        boolean styled = tool != PdfView.TOOL_ERASER;
        styleButton.setEnabled(styled);
        styleButton.set(styled ? prefs.color(tool) : 0xFF9AA0A6, 0.25f + 0.35f * prefs.sizeIndex(tool), false);
    }

    private void showStylePopup() {
        if (tool == PdfView.TOOL_ERASER || !editing) return;
        if (stylePopup != null) stylePopup.dismiss();
        int pad = Math.round(14 * dp);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.popup_bg);
        box.setPadding(pad, pad / 2, pad, pad / 2);

        int[] palette = prefs.palette(tool);
        int current = prefs.color(tool);
        LinearLayout colors = new LinearLayout(this);
        for (int c : palette) {
            ColorDot d = new ColorDot(this);
            d.set(c, 1f, c == current);
            d.setContentDescription(String.format("#%06X", c & 0xFFFFFF));
            d.setOnClickListener(v -> {
                prefs.setColor(tool, c);
                applyTool();
                showStylePopup();
            });
            colors.addView(d, new LinearLayout.LayoutParams(Math.round(46 * dp), Math.round(46 * dp)));
        }
        box.addView(colors);

        LinearLayout sizes = new LinearLayout(this);
        int si = prefs.sizeIndex(tool);
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            ColorDot d = new ColorDot(this);
            d.set(current, 0.15f + 0.4f * i, i == si);
            d.setContentDescription(new String[]{"Small", "Medium", "Large"}[i]);
            d.setOnClickListener(v -> {
                prefs.setSizeIndex(tool, idx);
                applyTool();
                showStylePopup();
            });
            sizes.addView(d, new LinearLayout.LayoutParams(Math.round(46 * dp), Math.round(46 * dp)));
        }
        box.addView(sizes);

        PopupWindow pw = new PopupWindow(box, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pw.setBackgroundDrawable(new ColorDrawable(0));
        pw.setOutsideTouchable(true);
        pw.setElevation(8 * dp);
        pw.setOnDismissListener(() -> {
            if (stylePopup == pw) stylePopup = null;
        });
        stylePopup = pw;
        pw.showAtLocation(root, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0,
                Math.round(insetBottom + 64 * dp + 8 * dp));
    }

    private void undoRedo(boolean isUndo) {
        if (!isOpen()) return;
        boolean did = isUndo ? s.doc.undo() : s.doc.redo();
        if (did) {
            pdf.invalidateLayout();
            updateUi();
        }
    }

    @Override
    public void onEditsChanged() {
        updateUi();
    }

    @Override
    public void onTextTap(int page, float x, float y, TextNote existing) {
        if (!isOpen()) return;
        EditText et = new EditText(this);
        et.setHint(R.string.type_here);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        et.setMaxLines(8);
        if (existing != null) {
            et.setText(existing.text);
            et.setSelection(et.length());
        }
        FrameLayout wrap = new FrameLayout(this);
        int p = Math.round(20 * dp);
        wrap.setPadding(p, Math.round(8 * dp), p, 0);
        wrap.addView(et);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(existing == null ? R.string.add_text : R.string.edit_text)
                .setView(wrap)
                .setPositiveButton(R.string.done, (d, w) -> {
                    String txt = et.getText().toString().replace("\r", "");
                    txt = txt.replaceAll("\\s+$", "");
                    if (txt.trim().isEmpty()) {
                        if (existing != null) removeNote(page, existing);
                    } else if (existing != null) {
                        if (!txt.equals(existing.text)) {
                            s.doc.apply(Doc.replace(page, existing, existing.withText(txt)));
                        }
                    } else {
                        float size = prefs.size(PdfView.TOOL_TEXT);
                        int color = prefs.color(PdfView.TOOL_TEXT);
                        s.doc.apply(Doc.add(page, new TextNote(txt, x, y - size * Fonts.LINE / 2f, size, color)));
                    }
                    pdf.invalidate();
                    updateUi();
                })
                .setNegativeButton(R.string.cancel, null);
        if (existing != null) b.setNeutralButton(R.string.delete, (d, w) -> removeNote(page, existing));
        AlertDialog dlg = b.create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        }
        dlg.show();
        et.requestFocus();
    }

    private void removeNote(int page, TextNote note) {
        int idx = s.doc.annots(page).indexOf(note);
        if (idx < 0) return;
        s.doc.apply(Doc.removed(Collections.singletonList(new Doc.Removal(page, note, idx))));
        pdf.invalidate();
        updateUi();
    }

    private void showHint(int text) {
        hint.setText(text);
        hint.setVisibility(View.VISIBLE);
        hint.setAlpha(0f);
        hint.animate().alpha(1f).setDuration(150).start();
        handler.removeCallbacks(hideHint);
        handler.postDelayed(hideHint, 2800);
    }

    // ---- menu -------------------------------------------------------------------------------

    private void showMoreMenu() {
        if (!isOpen()) return;
        PopupMenu m = new PopupMenu(this, more);
        Menu menu = m.getMenu();
        if (!editing && s.doc.canUndo()) menu.add(0, MENU_UNDO, 0, R.string.undo);
        menu.add(0, MENU_SAVE_COPY, 1, R.string.save_copy);
        menu.add(0, MENU_SHARE, 2, R.string.share);
        menu.add(0, MENU_GOTO, 3, R.string.go_to_page);
        menu.add(0, MENU_ROTATE, 4, R.string.rotate_page);
        menu.add(0, MENU_DELETE, 5, R.string.delete_page);
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case MENU_UNDO:
                    undoRedo(true);
                    return true;
                case MENU_SAVE_COPY:
                    save(true);
                    return true;
                case MENU_SHARE:
                    s.exportForShare();
                    return true;
                case MENU_GOTO:
                    askPage();
                    return true;
                case MENU_ROTATE:
                    rotateCurrent();
                    return true;
                case MENU_DELETE:
                    deleteCurrent();
                    return true;
                default:
                    return false;
            }
        });
        m.show();
    }

    @Override
    public void onPageIndicatorTap() {
        askPage();
    }

    private void askPage() {
        if (!isOpen()) return;
        int n = s.doc.order.size();
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setHint(getString(R.string.page_x_of_y, n));
        et.setImeOptions(EditorInfo.IME_ACTION_GO);
        et.setSingleLine(true);
        FrameLayout wrap = new FrameLayout(this);
        int p = Math.round(20 * dp);
        wrap.setPadding(p, Math.round(8 * dp), p, 0);
        wrap.addView(et);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.go_to_page)
                .setView(wrap)
                .setPositiveButton(R.string.go, (d, w) -> goToTyped(et))
                .setNegativeButton(R.string.cancel, null)
                .create();
        et.setOnEditorActionListener((v, actionId, ev) -> {
            goToTyped(et);
            dlg.dismiss();
            return true;
        });
        if (dlg.getWindow() != null) {
            dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        }
        dlg.show();
        et.requestFocus();
    }

    private void goToTyped(EditText et) {
        try {
            int page = Integer.parseInt(et.getText().toString().trim());
            pdf.scrollToPage(page - 1);
        } catch (NumberFormatException ignored) {
        }
    }

    private void rotateCurrent() {
        int k = pdf.currentPage();
        int page = s.doc.order.get(k);
        s.doc.apply(Doc.rotate(page, 90));
        pdf.invalidateLayout(k);
        updateUi();
    }

    private void deleteCurrent() {
        int n = s.doc.order.size();
        if (n <= 1) {
            Toast.makeText(this, R.string.cant_delete_last, Toast.LENGTH_SHORT).show();
            return;
        }
        int k = pdf.currentPage();
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.delete_page_q, k + 1))
                .setMessage(R.string.delete_page_msg)
                .setPositiveButton(R.string.delete, (d, w) -> {
                    if (!isOpen() || k >= s.doc.order.size()) return;
                    s.doc.apply(Doc.deletePage(s.doc.order.get(k)));
                    pdf.invalidateLayout(Math.min(k, s.doc.order.size() - 1));
                    updateUi();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ---- saving & sharing --------------------------------------------------------------------

    private void save(boolean asCopy) {
        if (!isOpen() || s.saving) return;
        if (asCopy) {
            pickCopyLocation();
            return;
        }
        s.save(s.uri, false);
        updateUi();
    }

    private void pickCopyLocation() {
        String base = FileUtil.baseName(s.name);
        String suffix = " " + getString(R.string.edited_suffix);
        String suggested = (base.endsWith(suffix) ? base : base + suffix) + ".pdf";
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/pdf")
                .putExtra(Intent.EXTRA_TITLE, suggested);
        try {
            startActivityForResult(i, REQ_SAVE_COPY);
        } catch (ActivityNotFoundException e) {
            if (s != null) s.finishAfterSave = false;
            Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_SAVE_COPY || s == null) return;
        Uri target = resultCode == RESULT_OK && data != null ? data.getData() : null;
        if (target == null) {
            s.finishAfterSave = false;
            updateUi();
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(target,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException ignored) {
        }
        s.save(target, true);
        updateUi();
    }

    @Override
    public void onSaveDone(Session.SaveResult r) {
        updateUi();
        if (r.ok) {
            s.doc.markSaved(r.marker);
            if (r.asCopy) {
                title.setText(s.name);
                Recents.add(this, r.target, s.name);
            }
            int msg = r.removedPassword ? R.string.removed_password
                    : r.asCopy ? R.string.saved_copy : R.string.saved;
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
            updateUi();
            if (s.finishAfterSave) finish();
        } else if (r.readOnly && !r.asCopy) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.readonly_title)
                    .setMessage(R.string.readonly_msg)
                    .setPositiveButton(R.string.save_copy, (d, w) -> pickCopyLocation())
                    .setNegativeButton(R.string.cancel, (d, w) -> s.finishAfterSave = false)
                    .setOnCancelListener(d -> s.finishAfterSave = false)
                    .show();
        } else {
            s.finishAfterSave = false;
            new AlertDialog.Builder(this)
                    .setTitle(R.string.save_failed)
                    .setMessage(r.error == null ? "" : r.error)
                    .setPositiveButton(R.string.save_copy, (d, w) -> pickCopyLocation())
                    .setNegativeButton(R.string.ok, null)
                    .show();
        }
    }

    @Override
    public void onShareReady(File file) {
        if (file == null) {
            Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        Uri u = ShareProvider.uriFor(file);
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("application/pdf")
                .putExtra(Intent.EXTRA_STREAM, u)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri(file.getName(), u));
        try {
            startActivity(Intent.createChooser(send, null));
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private void askPassword(boolean wrong) {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        et.setHint(R.string.password);
        et.setSingleLine(true);
        FrameLayout wrap = new FrameLayout(this);
        int p = Math.round(20 * dp);
        wrap.setPadding(p, Math.round(8 * dp), p, 0);
        wrap.addView(et);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.password_title)
                .setMessage(wrong ? R.string.password_wrong : R.string.password_msg)
                .setView(wrap)
                .setCancelable(false)
                .setPositiveButton(R.string.open, (d, w) -> {
                    handler.postDelayed(showSpinner, 350);
                    s.retryWithPassword(et.getText().toString());
                })
                .setNegativeButton(R.string.cancel, (d, w) -> finish())
                .create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        }
        dlg.show();
        et.requestFocus();
    }

    // ---- back ---------------------------------------------------------------------------------

    private boolean needsBackHandling() {
        return editing || (s != null && (s.saving || (s.opened && s.doc != null && s.doc.isDirty())));
    }

    private void updateBackCallback() {
        if (Build.VERSION.SDK_INT < 33) return;
        boolean need = needsBackHandling();
        OnBackInvokedDispatcher d = getOnBackInvokedDispatcher();
        if (need && !backRegistered) {
            d.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
            backRegistered = true;
        } else if (!need && backRegistered) {
            d.unregisterOnBackInvokedCallback(backCallback);
            backRegistered = false;
        }
    }

    private void onBack() {
        if (stylePopup != null) {
            stylePopup.dismiss();
            return;
        }
        if (editing) {
            setEditMode(false);
            return;
        }
        leave();
    }

    /** Only used on Android 12L and older; newer versions use the callback above. */
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override
    public void onBackPressed() {
        if (needsBackHandling() || stylePopup != null) onBack();
        else super.onBackPressed();
    }

    /** Close the file, asking about unsaved edits first. */
    private void leave() {
        if (s != null && s.saving) {
            s.finishAfterSave = true;
            return;
        }
        if (!isOpen() || !s.doc.isDirty()) {
            finish();
            return;
        }
        if (editing) setEditMode(false);
        new AlertDialog.Builder(this)
                .setTitle(R.string.unsaved_title)
                .setMessage(getString(R.string.unsaved_msg, s.name))
                .setPositiveButton(R.string.save, (d, w) -> {
                    s.finishAfterSave = true;
                    save(false);
                })
                .setNegativeButton(R.string.dont_save, (d, w) -> finish())
                .setNeutralButton(R.string.cancel, null)
                .show();
    }
}
