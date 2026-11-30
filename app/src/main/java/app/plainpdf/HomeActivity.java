package app.plainpdf;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Html;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** Shown when you open the app from its icon: open a file, recent files, default-app help. */
public final class HomeActivity extends Activity {
    private static final int REQ_OPEN = 1;
    /** File manager apps to suggest, in order: Samsung My Files, Google Files, the system one. */
    private static final String[] FILE_APPS = {
            "com.sec.android.app.myfiles",
            "com.google.android.apps.nbu.files",
            "com.google.android.documentsui",
            "com.android.documentsui",
    };

    private LinearLayout recents;
    private View recentsEmpty;
    private float dp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Compat.edgeToEdge(getWindow());
        setContentView(R.layout.activity_home);
        dp = getResources().getDisplayMetrics().density;
        recents = findViewById(R.id.recents);
        recentsEmpty = findViewById(R.id.recents_empty);
        findViewById(R.id.open).setOnClickListener(v -> pickFile());

        ScrollView scroll = findViewById(R.id.scroll);
        MaxWidthLayout column = findViewById(R.id.column);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            Compat.Bars bars = Compat.visibleInsets(insets);
            v.setPadding(0, bars.top, 0, bars.bottom);
            column.setSideInsets(bars.left, bars.right);
            return Compat.consumed(insets);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        showDefaultStatus();
        showRecents();
    }

    private void pickFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/pdf");
        try {
            startActivityForResult(i, REQ_OPEN);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.cant_open_files, Toast.LENGTH_LONG).show();
        }
    }

    @android.annotation.SuppressLint("WrongConstant")
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_OPEN || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        int rw = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            getContentResolver().takePersistableUriPermission(uri, data.getFlags() & rw);
        } catch (SecurityException e) {
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException ignored) {
            }
        }
        Recents.add(this, uri, FileUtil.displayName(getContentResolver(), uri));
        open(uri);
    }

    private void open(Uri uri) {
        Intent i = new Intent(this, ViewerActivity.class)
                .setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/pdf")
                .putExtra(ViewerActivity.EXTRA_FROM_HOME, true);
        startActivity(i);
    }

    // ---- default app help -----------------------------------------------------

    private void showDefaultStatus() {
        View card = findViewById(R.id.default_card);
        TextView text = findViewById(R.id.default_text);
        TextView button = findViewById(R.id.default_button);
        View ok = findViewById(R.id.default_ok);

        PackageManager pm = getPackageManager();
        Intent probe = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("content://app.plainpdf.probe/sample.pdf"), "application/pdf");
        ResolveInfo def = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY);
        List<ResolveInfo> all = pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY);

        String defPkg = null;
        if (def != null && def.activityInfo != null) {
            for (ResolveInfo r : all) {
                if (r.activityInfo != null && r.activityInfo.packageName.equals(def.activityInfo.packageName)
                        && r.activityInfo.name.equals(def.activityInfo.name)) {
                    defPkg = def.activityInfo.packageName;
                    break;
                }
            }
        }

        if (getPackageName().equals(defPkg)) {
            card.setVisibility(View.GONE);
            ok.setVisibility(View.VISIBLE);
            return;
        }
        ok.setVisibility(View.GONE);
        card.setVisibility(View.VISIBLE);

        if (defPkg == null) {
            // Nothing is the default: Android will ask which app to use.
            String files = fileManagerName();
            String where = files != null ? "<b>" + TextUtils.htmlEncode(files) + "</b>"
                    : getString(R.string.your_file_manager);
            text.setText(Html.fromHtml(getString(R.string.default_none, where), Html.FROM_HTML_MODE_COMPACT));
            button.setText(files != null ? getString(R.string.default_open_named, files)
                    : getString(R.string.default_open_files));
            button.setOnClickListener(v -> openFileManager());
        } else {
            final String pkg = defPkg;
            CharSequence label = def.loadLabel(pm);
            String name = label == null ? pkg : label.toString();
            // Samsung calls the setting "Set as default"; most other phones "Open by default".
            String steps = getString("samsung".equalsIgnoreCase(Build.MANUFACTURER)
                    ? R.string.clear_steps_samsung : R.string.clear_steps_other);
            text.setText(Html.fromHtml(getString(R.string.default_other, TextUtils.htmlEncode(name), steps),
                    Html.FROM_HTML_MODE_COMPACT));
            button.setText(getString(R.string.default_open_settings, name));
            button.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.fromParts("package", pkg, null)));
                } catch (ActivityNotFoundException ignored) {
                }
            });
        }
    }

    private String fileManagerPackage() {
        PackageManager pm = getPackageManager();
        for (String p : FILE_APPS) {
            if (pm.getLaunchIntentForPackage(p) != null) return p;
        }
        return null;
    }

    /** The name of the phone's file manager as shown on the home screen, if we know it. */
    private String fileManagerName() {
        String p = fileManagerPackage();
        if (p == null) return null;
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private void openFileManager() {
        String p = fileManagerPackage();
        Intent launch = p != null ? getPackageManager().getLaunchIntentForPackage(p) : null;
        try {
            if (launch != null) {
                startActivity(launch);
                return;
            }
            startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.cant_open_files, Toast.LENGTH_LONG).show();
        }
    }

    // ---- recents ----------------------------------------------------------------------

    private void showRecents() {
        recents.removeAllViews();
        List<Recents.Item> items = Recents.load(this);
        recents.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        recentsEmpty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        for (Recents.Item it : items) recents.addView(row(it));
    }

    private View row(Recents.Item it) {
        int p = Math.round(12 * dp);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(p, p, p, p);
        row.setBackgroundResource(R.drawable.row_bg);
        row.setMinimumHeight(Math.round(60 * dp));

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_pdf);
        icon.setImageTintList(getColorStateList(R.color.danger));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(icon, new LinearLayout.LayoutParams(Math.round(28 * dp), Math.round(28 * dp)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginStart(p);
        row.addView(texts, tlp);

        TextView name = new TextView(this);
        name.setText(it.name.isEmpty() ? it.uri.getLastPathSegment() : it.name);
        name.setTextSize(16);
        name.setTextColor(getColor(R.color.on_surface));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        texts.addView(name);

        TextView when = new TextView(this);
        when.setText(describeTime(it.time));
        when.setTextSize(13);
        when.setTextColor(getColor(R.color.on_surface_dim));
        texts.addView(when);

        row.setOnClickListener(v -> {
            Recents.add(this, it.uri, it.name);
            open(it.uri);
        });
        row.setOnLongClickListener(v -> {
            PopupMenu m = new PopupMenu(this, v);
            m.getMenu().add(R.string.remove_from_list);
            m.setOnMenuItemClickListener(item -> {
                Recents.remove(this, it.uri);
                showRecents();
                return true;
            });
            m.show();
            return true;
        });
        return row;
    }

    private String describeTime(long t) {
        if (DateUtils.isToday(t)) return getString(R.string.today);
        if (DateUtils.isToday(t + DateUtils.DAY_IN_MILLIS)) return getString(R.string.yesterday);
        return DateUtils.formatDateTime(this, t, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH);
    }
}
