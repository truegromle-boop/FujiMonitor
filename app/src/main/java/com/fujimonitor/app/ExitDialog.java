package com.fujimonitor.app;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Camera-menu style exit confirmation (DESIGN-v0.2.2 section 11.2):
 * dimmed frame behind, dark almost-rectangular panel (radius 2 dp), header with alert
 * glyph, message body, two full-width action rows ("Остаться" / "Завершить").
 */
final class ExitDialog extends Dialog {

    private final String message;
    private final Runnable onConfirm;

    ExitDialog(Context ctx, String message, Runnable onConfirm) {
        super(ctx);
        this.message = message == null ? "" : message;
        this.onConfirm = onConfirm;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setCancelable(true);
        setCanceledOnTouchOutside(true);

        final Context c = ctx;
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int panelW = Math.min(Ui.dp(c, 452f), dm.widthPixels - Ui.dp(c, 32f));

        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(0xA6030406); // rgba(3,4,6,0.65)
        root.setClickable(true);
        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });

        LinearLayout panel = new LinearLayout(c);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClickable(true);
        panel.setBackground(Ui.rectBg(Ui.PANEL_BG, Ui.dpf(c, 2f), Ui.dpf(c, 1f), 0x29FFFFFF));
        panel.setElevation(Ui.dpf(c, 10f));

        // Header 56 dp: alert glyph + uppercase title
        FrameLayout header = new FrameLayout(c);
        ImageView alert = Ui.imageViewPlain(c, R.drawable.ic_alert, 18f, Ui.AMBER);
        FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(
                Ui.dp(c, 18f), Ui.dp(c, 18f), Gravity.START | Gravity.CENTER_VERTICAL);
        alp.leftMargin = Ui.dp(c, 19f); // centre x = 28
        header.addView(alert, alp);
        TextView title = new TextView(c);
        title.setText("ЗАВЕРШИТЬ СЕАНС?");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        title.setTypeface(Ui.medium());
        title.setLetterSpacing(0.10f);
        title.setTextColor(Ui.WHITE);
        title.setIncludeFontPadding(false);
        title.setSingleLine(true);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL);
        tlp.leftMargin = Ui.dp(c, 46f);
        header.addView(title, tlp);
        panel.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 56f)));
        addDivider(panel, c, Ui.HAIR);

        // Body
        TextView body = new TextView(c);
        body.setText(this.message);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        body.setTypeface(Ui.regular());
        body.setTextColor(Ui.TXT_BODY);
        body.setIncludeFontPadding(false);
        body.setLineSpacing(Ui.dpf(c, 6.5f), 1f);
        body.setPadding(Ui.dp(c, 24f), Ui.dp(c, 14f), Ui.dp(c, 24f), Ui.dp(c, 14f));
        panel.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addDivider(panel, c, Ui.HAIR);

        // Action 1: Остаться
        LinearLayout stay = new LinearLayout(c);
        stay.setOrientation(LinearLayout.HORIZONTAL);
        stay.setGravity(Gravity.CENTER_VERTICAL);
        stay.setClickable(true);
        stay.setFocusable(true);
        stay.setPadding(Ui.dp(c, 24f), 0, Ui.dp(c, 24f), 0);
        ImageView stayIc = Ui.imageViewPlain(c, R.drawable.ic_back, 18f, Ui.WHITE90);
        stay.addView(stayIc, new LinearLayout.LayoutParams(Ui.dp(c, 18f), Ui.dp(c, 18f)));
        TextView stayTxt = new TextView(c);
        stayTxt.setText("Остаться");
        stayTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        stayTxt.setTypeface(Ui.medium());
        stayTxt.setTextColor(Ui.WHITE);
        stayTxt.setIncludeFontPadding(false);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.leftMargin = Ui.dp(c, 10f);
        stay.addView(stayTxt, stlp);
        stay.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
        TextView defTxt = new TextView(c);
        defTxt.setText("по умолчанию");
        defTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        defTxt.setTextColor(Ui.WHITE70);
        defTxt.setIncludeFontPadding(false);
        stay.addView(defTxt, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        stay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        panel.addView(stay, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 56f)));
        addDivider(panel, c, Ui.HAIR_SOFT);

        // Action 2: Завершить
        LinearLayout finish = new LinearLayout(c);
        finish.setOrientation(LinearLayout.HORIZONTAL);
        finish.setGravity(Gravity.CENTER_VERTICAL);
        finish.setClickable(true);
        finish.setFocusable(true);
        finish.setPadding(Ui.dp(c, 24f), 0, Ui.dp(c, 24f), 0);
        ImageView finishIc = Ui.imageViewPlain(c, R.drawable.ic_exit, 18f, Ui.DANGER_TEXT);
        finish.addView(finishIc, new LinearLayout.LayoutParams(Ui.dp(c, 18f), Ui.dp(c, 18f)));
        TextView finishTxt = new TextView(c);
        finishTxt.setText("Завершить");
        finishTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        finishTxt.setTypeface(Ui.medium());
        finishTxt.setTextColor(Ui.DANGER_TEXT);
        finishTxt.setIncludeFontPadding(false);
        LinearLayout.LayoutParams ftlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ftlp.leftMargin = Ui.dp(c, 10f);
        finish.addView(finishTxt, ftlp);
        finish.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
                if (onConfirm != null) onConfirm.run();
            }
        });
        panel.addView(finish, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 56f)));

        panel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
            }
        });
        root.addView(panel, new FrameLayout.LayoutParams(
                panelW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        setContentView(root);
    }

    private static void addDivider(LinearLayout parent, Context c, int color) {
        View d = new View(c);
        d.setBackgroundColor(color);
        parent.addView(d, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(c, 1f))));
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
