package app.plainpdf;

import android.annotation.TargetApi;
import android.app.Activity;
import android.graphics.BlendMode;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/**
 * Small wrappers so the same code runs well from Android 7 to the newest
 * versions: newer phones get the modern APIs, older ones the classic equivalents.
 */
final class Compat {
    private Compat() {}

    private static final int LAYOUT_FLAGS = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
    private static final int HIDE_FLAGS = View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;

    /** Insets in pixels. */
    static final class Bars {
        int left, top, right, bottom;
    }

    /** Draw behind the status and navigation bars; we pad our own bars instead. */
    @SuppressWarnings("deprecation")
    static void edgeToEdge(Window w) {
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        } else {
            View d = w.getDecorView();
            d.setSystemUiVisibility(d.getSystemUiVisibility() | LAYOUT_FLAGS);
        }
    }

    /** System bar + display cutout insets, the same whether or not the bars are hidden. */
    @SuppressWarnings("deprecation")
    static Bars stableInsets(WindowInsets in) {
        Bars b = new Bars();
        if (Build.VERSION.SDK_INT >= 30) {
            Insets i = in.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            b.left = i.left;
            b.top = i.top;
            b.right = i.right;
            b.bottom = i.bottom;
        } else {
            b.left = in.getStableInsetLeft();
            b.top = in.getStableInsetTop();
            b.right = in.getStableInsetRight();
            b.bottom = in.getStableInsetBottom();
            addCutout(in, b);
        }
        return b;
    }

    /** Insets currently covering the window. */
    @SuppressWarnings("deprecation")
    static Bars visibleInsets(WindowInsets in) {
        Bars b = new Bars();
        if (Build.VERSION.SDK_INT >= 30) {
            Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            b.left = i.left;
            b.top = i.top;
            b.right = i.right;
            b.bottom = i.bottom;
        } else {
            b.left = in.getSystemWindowInsetLeft();
            b.top = in.getSystemWindowInsetTop();
            b.right = in.getSystemWindowInsetRight();
            b.bottom = in.getSystemWindowInsetBottom();
            addCutout(in, b);
        }
        return b;
    }

    private static void addCutout(WindowInsets in, Bars b) {
        if (Build.VERSION.SDK_INT < 28) return;
        DisplayCutout c = in.getDisplayCutout();
        if (c == null) return;
        b.left = Math.max(b.left, c.getSafeInsetLeft());
        b.top = Math.max(b.top, c.getSafeInsetTop());
        b.right = Math.max(b.right, c.getSafeInsetRight());
        b.bottom = Math.max(b.bottom, c.getSafeInsetBottom());
    }

    @SuppressWarnings("deprecation")
    static WindowInsets consumed(WindowInsets in) {
        return Build.VERSION.SDK_INT >= 30 ? WindowInsets.CONSUMED : in.consumeSystemWindowInsets();
    }

    /** Full-screen reading: hide or show the status and navigation bars. */
    @SuppressWarnings("deprecation")
    static void setSystemBarsHidden(Window w, boolean hidden) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c == null) return;
            if (hidden) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.systemBars());
            } else {
                c.show(WindowInsets.Type.systemBars());
            }
        } else {
            View d = w.getDecorView();
            int f = d.getSystemUiVisibility() | LAYOUT_FLAGS;
            d.setSystemUiVisibility(hidden ? f | HIDE_FLAGS : f & ~HIDE_FLAGS);
        }
    }

    static void setTooltip(View v, CharSequence text) {
        if (Build.VERSION.SDK_INT >= 26) v.setTooltipText(text);
    }

    /** Highlighter ink: multiply on newer Android, "darken" (same look on white paper) before 10. */
    static void setHighlighterBlend(Paint p, boolean highlighter) {
        if (Build.VERSION.SDK_INT >= 29) {
            p.setBlendMode(highlighter ? BlendMode.MULTIPLY : null);
        } else {
            p.setXfermode(highlighter ? new PorterDuffXfermode(PorterDuff.Mode.DARKEN) : null);
        }
    }

    /**
     * Back handling for Android 13+ (predictive back). Only created on those
     * versions so older ones never load the newer classes.
     */
    @TargetApi(33)
    static final class BackHandler {
        private final OnBackInvokedCallback callback;
        private boolean registered;

        BackHandler(Runnable onBack) {
            callback = onBack::run;
        }

        void setEnabled(Activity a, boolean enabled) {
            OnBackInvokedDispatcher d = a.getOnBackInvokedDispatcher();
            if (enabled && !registered) {
                d.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
                registered = true;
            } else if (!enabled && registered) {
                d.unregisterOnBackInvokedCallback(callback);
                registered = false;
            }
        }
    }
}
