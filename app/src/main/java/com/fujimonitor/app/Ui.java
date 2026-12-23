package com.fujimonitor.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * v0.2.2 design tokens (DESIGN-v0.2.2.md sections 4.1/12) and a few shared helpers.
 * The monitor HUD itself draws on HudView with bare glyphs and no backgrounds; the
 * helpers here are used by the flat start screen and the camera-menu dialogs.
 */
final class Ui {
    private Ui() {}

    // Backgrounds
    static final int BG_START = 0xFF0A0C0F;
    static final int MENU_BG = 0xFF0B0D10;
    static final int LOG_BG = 0xFF07090C;
    static final int LOG_STRIP_BG = 0xFF06080A;
    static final int PANEL_BG = 0xFF0C0F13;

    // Semantic colours
    static final int ACCENT = 0xFFFF6A3D;
    static final int ACCENT_TEXT = 0xFFFF8F66;
    static final int REC = 0xFFFF453A;
    static final int TEAL = 0xFF3FD6E8;
    static final int AMBER = 0xFFFFB224;
    static final int AMBER_TEXT = 0xFFFFD27A;
    static final int GREEN = 0xFF4ADE80;
    static final int ERROR = 0xFFFF6B6B;
    static final int ERROR_TEXT = 0xFFFF9A93;
    static final int DANGER_TEXT = 0xFFFF6E68;
    static final int INFO_SOFT = 0xFFFFC0AC;

    // Text
    static final int TXT = 0xFFF4F6F9;
    static final int TXT_BODY = 0xFFE9EEF5;
    static final int MUTED = 0xFFA6B1C0;
    static final int DIMTXT = 0xFF7A8595;

    // Hairlines / whites
    static final int WHITE = 0xFFFFFFFF;
    static final int HAIR = 0x1EFFFFFF;       // white 12%
    static final int HAIR_SOFT = 0x16FFFFFF;  // white 8.6%
    static final int WHITE90 = 0xE6FFFFFF;
    static final int WHITE80 = 0xCCFFFFFF;
    static final int WHITE70 = 0xB3FFFFFF;
    static final int WHITE35 = 0x59FFFFFF;

    // Log text
    static final int LOG_TEXT = 0xEBBCC7D5;
    static final int LOG_STATS = 0xEB8CCDD7;
    static final int LOG_HEADER = 0xEBD6DEE8;

    static Typeface regular;
    static Typeface medium;
    static Typeface black;

    static synchronized Typeface regular() {
        if (regular == null) regular = Typeface.create("sans-serif", Typeface.NORMAL);
        return regular;
    }

    static synchronized Typeface medium() {
        if (medium == null) medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        return medium;
    }

    static synchronized Typeface black() {
        if (black == null) black = Typeface.create("sans-serif-black", Typeface.NORMAL);
        return black;
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static float dpf(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    static GradientDrawable rectBg(int fill, float radiusPx, float strokePx, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radiusPx);
        if (strokePx > 0f) g.setStroke(Math.max(1, Math.round(strokePx)), strokeColor);
        return g;
    }

    /** ImageView with a fitted vector icon tinted to color (LayoutParams are set by the caller). */
    static android.widget.ImageView imageViewPlain(Context c, int iconRes, float sizeDp, int tint) {
        android.widget.ImageView iv = new android.widget.ImageView(c);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        iv.setImageResource(iconRes);
        iv.setImageTintList(android.content.res.ColorStateList.valueOf(tint));
        return iv;
    }

    static Drawable icon(Context c, int resId, int tint) {
        Drawable d = c.getDrawable(resId);
        if (d != null) {
            d = d.mutate();
            d.setTint(tint);
        }
        return d;
    }

    /** Makes a dialog window full-screen, immersive and transparent (we draw our own menu/dim). */
    static void dialogImmersive(Window w) {
        if (w == null) return;
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
        w.setDimAmount(0f);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.hide(WindowInsets.Type.systemBars());
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                w.getDecorView().setSystemUiVisibility(
                        android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                                | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            }
        } catch (Throwable ignored) {
        }
    }

    static void setTextIfChanged(TextView tv, CharSequence text) {
        if (tv == null) return;
        CharSequence cur = tv.getText();
        String want = text == null ? "" : text.toString();
        if (cur != null && cur.toString().equals(want)) return;
        tv.setText(want);
    }

    static void hideShow(android.view.View v, boolean show) {
        if (v == null) return;
        int want = show ? android.view.View.VISIBLE : android.view.View.GONE;
        if (v.getVisibility() != want) v.setVisibility(want);
    }

    /** Multiplies the alpha channel of an ARGB color by factor (0..1). */
    static int withAlpha(int color, float factor) {
        int a = Math.round(Color.alpha(color) * factor);
        if (a < 0) a = 0;
        if (a > 255) a = 255;
        return (a << 24) | (color & 0x00FFFFFF);
    }
}
