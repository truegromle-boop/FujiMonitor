package com.fujimonitor.app;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Full-screen "ЖУРНАЛ" camera-menu (DESIGN-v0.2.2 section 11.1):
 * flat dark background, hairline dividers, bare icons, monospace log field, footer actions.
 * Landscape: header 56 / meta 34 / log field / footer 64. Portrait: flexible log height + action row.
 */
final class LogDialog extends Dialog {

    interface Listener {
        void onClear();
        void onShare();
    }

    private final TextView logView;
    private final ScrollView scroll;
    private final Listener listener;

    LogDialog(Context ctx, final boolean landscape, CharSequence logText, Listener l) {
        super(ctx);
        listener = l;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setCancelable(true);
        setCanceledOnTouchOutside(true);

        final Context c = ctx;
        final int hpad = Ui.dp(c, landscape ? 24 : 16);
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        final int cutBottomBase = landscape ? 0 : Ui.dp(c, 8);

        final LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.MENU_BG);
        root.setClickable(true);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int[] ci = MainActivity.cutoutInsets(insets);
                root.setPadding(ci[0], landscape ? 0 : ci[1] + Ui.dp(c, 8), ci[2], cutBottomBase + ci[3]);
                return insets;
            }
        });

        // ---- Header 56 dp: [‹ НАЗАД]  [ЖУРНАЛ]  [v0.2.2] ----
        FrameLayout header = new FrameLayout(c);
        LinearLayout back = new LinearLayout(c);
        back.setOrientation(LinearLayout.HORIZONTAL);
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setClickable(true);
        back.setFocusable(true);
        back.setPadding(Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8));
        ImageView backIc = Ui.imageViewPlain(c, R.drawable.ic_back, 18f, Ui.WHITE90);
        back.addView(backIc, new LinearLayout.LayoutParams(Ui.dp(c, 18f), Ui.dp(c, 18f)));
        TextView backTxt = makeText(c, "НАЗАД", 12.5f, Ui.WHITE90, true, 0.08f);
        LinearLayout.LayoutParams btlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btlp.leftMargin = Ui.dp(c, 8f);
        back.addView(backTxt, btlp);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL);
        blp.leftMargin = Math.max(0, hpad - Ui.dp(c, 8f));
        header.addView(back, blp);

        TextView title = makeText(c, "ЖУРНАЛ", 15f, Ui.WHITE, true, 0.16f);
        title.setGravity(Gravity.CENTER);
        header.addView(title, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        TextView ver = makeText(c, "v" + MainActivity.APP_VERSION, 11.5f, Ui.WHITE70, false, 0f);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        vlp.rightMargin = hpad;
        header.addView(ver, vlp);
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 56f)));
        addDivider(root, c, Ui.HAIR);

        // ---- Meta row 34 dp ----
        TextView meta = makeText(c, "Fuji Monitor v" + MainActivity.APP_VERSION
                + " · журнал сеанса · новые строки внизу", 12f, Ui.WHITE80, false, 0f);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        meta.setPadding(hpad, 0, hpad, 0);
        meta.setSingleLine(!landscape ? false : true);
        root.addView(meta, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 34f)));
        addDivider(root, c, Ui.HAIR);

        // ---- Log field (#07090C, full width) ----
        scroll = new ScrollView(c);
        scroll.setBackgroundColor(Ui.LOG_BG);
        scroll.setFillViewport(true);
        logView = new TextView(c);
        logView.setText(logText == null ? "" : logText);
        logView.setTextColor(Ui.LOG_TEXT);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setLineSpacing(Ui.dpf(c, 3.5f), 1f);
        logView.setPadding(hpad, Ui.dp(c, 13f), hpad, Ui.dp(c, 10f));
        logView.setTextIsSelectable(true);
        scroll.addView(logView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        addDivider(root, c, Ui.HAIR);

        // ---- Footer ----
        if (landscape) {
            LinearLayout footer = new LinearLayout(c);
            footer.setOrientation(LinearLayout.HORIZONTAL);
            footer.setGravity(Gravity.CENTER_VERTICAL);
            footer.setPadding(hpad, 0, hpad, 0);

            LinearLayout noteCol = new LinearLayout(c);
            noteCol.setOrientation(LinearLayout.VERTICAL);
            TextView note1 = makeText(c, "Журнал остаётся на телефоне и отправляется только по кнопке «Поделиться».",
                    12f, Ui.WHITE80, false, 0f);
            TextView note2 = makeText(c, "Моноширинный текст можно выделять и копировать.",
                    11.5f, Ui.WHITE70, false, 0f);
            noteCol.addView(note1, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams n2lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            n2lp.topMargin = Ui.dp(c, 2f);
            noteCol.addView(note2, n2lp);
            footer.addView(noteCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout clear = actionItem(c, R.drawable.ic_trash, 18f, Ui.DANGER_TEXT, "Очистить", Ui.DANGER_TEXT);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = Ui.dp(c, 12f);
            footer.addView(clear, clp);
            LinearLayout share = actionItem(c, R.drawable.ic_share, 18f, Ui.ACCENT_TEXT, "Поделиться", Ui.ACCENT_TEXT);
            LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            shlp.leftMargin = Ui.dp(c, 14f);
            footer.addView(share, shlp);
            LinearLayout close = actionItem(c, R.drawable.ic_close, 18f, Ui.WHITE90, "Закрыть", Ui.WHITE90);
            LinearLayout.LayoutParams cl2p = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cl2p.leftMargin = Ui.dp(c, 14f);
            footer.addView(close, cl2p);

            clear.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (listener != null) listener.onClear();
                }
            });
            share.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (listener != null) listener.onShare();
                }
            });
            close.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismiss();
                }
            });
            root.addView(footer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 64f)));
        } else {
            LinearLayout footer = new LinearLayout(c);
            footer.setOrientation(LinearLayout.VERTICAL);
            footer.setPadding(hpad, Ui.dp(c, 10f), hpad, Ui.dp(c, 6f));

            TextView note = makeText(c, "Журнал остаётся на телефоне и отправляется только по кнопке «Поделиться». Моноширинный текст можно выделять и копировать.",
                    11.5f, Ui.WHITE80, false, 0f);
            note.setLineSpacing(Ui.dpf(c, 2.5f), 1f);
            footer.addView(note, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout actions = new LinearLayout(c);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout clear = actionItem(c, R.drawable.ic_trash, 18f, Ui.DANGER_TEXT, "Очистить", Ui.DANGER_TEXT);
            clear.setGravity(Gravity.CENTER);
            LinearLayout share = actionItem(c, R.drawable.ic_share, 18f, Ui.ACCENT_TEXT, "Поделиться", Ui.ACCENT_TEXT);
            share.setGravity(Gravity.CENTER);
            LinearLayout close = actionItem(c, R.drawable.ic_close, 18f, Ui.WHITE90, "Закрыть", Ui.WHITE90);
            close.setGravity(Gravity.CENTER);
            actions.addView(clear, new LinearLayout.LayoutParams(0, Ui.dp(c, 56f), 1f));
            actions.addView(share, new LinearLayout.LayoutParams(0, Ui.dp(c, 56f), 1f));
            actions.addView(close, new LinearLayout.LayoutParams(0, Ui.dp(c, 56f), 1f));
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.topMargin = Ui.dp(c, 2f);
            footer.addView(actions, alp);

            clear.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (listener != null) listener.onClear();
                }
            });
            share.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (listener != null) listener.onShare();
                }
            });
            close.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismiss();
                }
            });
            root.addView(footer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        setContentView(root);
        scrollBottom();
    }

    private static TextView makeText(Context c, String text, float sp, int color, boolean medium, float tracking) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setIncludeFontPadding(false);
        if (medium) tv.setTypeface(Ui.medium());
        if (tracking != 0f) tv.setLetterSpacing(tracking);
        return tv;
    }

    private static void addDivider(LinearLayout parent, Context c, int color) {
        View d = new View(c);
        d.setBackgroundColor(color);
        parent.addView(d, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(c, 1f))));
    }

    private static LinearLayout actionItem(Context c, int iconRes, float iconDp, int tint, String text, int textColor) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        row.setPadding(Ui.dp(c, 8f), Ui.dp(c, 10f), Ui.dp(c, 8f), Ui.dp(c, 10f));
        ImageView iv = Ui.imageViewPlain(c, iconRes, iconDp, tint);
        row.addView(iv, new LinearLayout.LayoutParams(Ui.dp(c, iconDp), Ui.dp(c, iconDp)));
        TextView tv = makeText(c, text, 13.5f, textColor, true, 0f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = Ui.dp(c, 7f);
        row.addView(tv, tlp);
        return row;
    }

    private void scrollBottom() {
        if (scroll == null) return;
        scroll.post(new Runnable() {
            @Override
            public void run() {
                scroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    void setLogText(CharSequence text) {
        logView.setText(text == null ? "" : text);
        scrollBottom();
    }

    @Override
    protected void onStart() {
        super.onStart();
        Window w = getWindow();
        if (w != null) {
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            Ui.dialogImmersive(w);
        }
    }
}
