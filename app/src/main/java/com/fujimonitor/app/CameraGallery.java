package com.fujimonitor.app;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;

/** A single-use screen and its camera session. All state except closed is main-thread owned.
 * The activity holds the process-wide session guard until its cleanup thread returns. */
final class CameraGallery extends LinearLayout {
    interface OnClose { void close(String message, boolean error); }

    private static final int PAGE = 10;
    private static final int FULL = LayoutParams.MATCH_PARENT, WRAP = LayoutParams.WRAP_CONTENT;
    private final Activity activity;
    private final Executor bg;
    private final OnClose onClose;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Main-thread only. Evidence survives pagination, refresh and index changes.
    private final Set<String> suspectPairs = new HashSet<>();
    private boolean uncertain;
    private final LinearLayout items;
    private final ScrollView list;
    private final TextView status, newer, older, refresh, range;
    private final ProgressBar progress;
    private Dialog confirmation;
    private int confirmationEpoch;
    private volatile boolean closed;
    private boolean working, deleting;
    private int[] handles;
    private int offset;
    private int generation;
    private final Runnable timeout = () -> close(deleting
            ? "Нет ответа. Проверьте результат удаления на камере."
            : "Камера не отвечает. Проверьте Wi-Fi и подключитесь снова.", true);

    CameraGallery(Activity activity, Executor bg, OnClose onClose) {
        super(activity);
        this.activity = activity;
        this.bg = bg;
        this.onClose = onClose;
        setOrientation(VERTICAL);
        setBackgroundColor(Ui.MENU_BG);
        setKeepScreenOn(true);
        LinearLayout header = line();
        header.addView(action("Назад", Ui.ACCENT_TEXT, v -> exit()));
        TextView title = text("ГАЛЕРЕЯ", 15, Ui.TXT);
        title.setLetterSpacing(0.1f);
        title.setGravity(Gravity.CENTER);
        header.addView(title, new LayoutParams(0, WRAP, 1));
        refresh = action("Обновить", Ui.ACCENT_TEXT, v -> loadHandles());
        header.addView(refresh);
        addView(header, FULL, WRAP);
        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        addView(progress, FULL, dp(4));
        status = text("", 13, Ui.MUTED);
        status.setPadding(0, dp(6), 0, dp(6));
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(status, FULL, WRAP);
        list = new ScrollView(activity);
        items = new LinearLayout(activity);
        items.setOrientation(VERTICAL);
        list.addView(items, FULL, WRAP);
        addView(list, new LayoutParams(FULL, 0, 1));
        rule(this);
        LinearLayout pager = line();
        newer = action("Новее", Ui.ACCENT_TEXT, v -> page(offset - PAGE));
        older = action("Старее", Ui.ACCENT_TEXT, v -> page(offset + PAGE));
        range = text("", 13, Ui.MUTED);
        range.setGravity(Gravity.CENTER);
        pager.addView(newer);
        pager.addView(range, new LayoutParams(0, WRAP, 1));
        pager.addView(older);
        addView(pager, FULL, WRAP);
    }

    void open(String client, long networkHandle) {
        start("Подключение… Если камера запросит подтверждение, нажмите OK.", 60000);
        Native.nativeLog("gallery: connecting (no Live View)");
        bg.execute(() -> {
            if (closed) return;
            int rc = Native.connect(client, networkHandle);
            postActive(() -> {
                if (rc != 0) close("Не удалось открыть галерею (код " + rc + "). Проверьте Wi-Fi камеры.", true);
                else {
                    working = false;
                    loadHandles();
                }
            });
        });
    }

    void exit() {
        close(deleting ? "Проверьте результат удаления на камере." : "Галерея закрыта.", deleting);
    }

    private void close(String message, boolean error) {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        dismissConfirmation();
        resetPage();
        handles = null;
        Native.nativeLog("gallery: " + message);
        onClose.close(message, error);
    }

    private void postActive(Runnable update) {
        if (!closed) main.post(() -> {
            if (!closed && !activity.isFinishing() && !activity.isDestroyed()) update.run();
        });
    }

    private void start(String message, long timeoutMs) {
        working = true;
        status.setTextColor(Ui.INFO_SOFT);
        status.setText(message);
        progress.setVisibility(VISIBLE);
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, timeoutMs);
        updateControls();
    }

    private void finish(String message, boolean error) {
        main.removeCallbacks(timeout);
        working = false;
        deleting = false;
        progress.setVisibility(INVISIBLE);
        status.setText(message);
        status.setTextColor(error ? Ui.ERROR_TEXT : Ui.MUTED);
        updateControls();
    }

    private void updateControls() {
        int count = handles == null ? 0 : handles.length;
        enable(refresh, !working);
        enable(newer, !working && offset >= PAGE);
        enable(older, !working && offset + PAGE < count);
        range.setText(count == 0 ? "" : (offset + 1) + "–" + Math.min(count, offset + PAGE) + " из " + count);
        for (int i = 0; i < items.getChildCount(); i++) {
            View child = items.getChildAt(i);
            if (child instanceof LinearLayout) {
                LinearLayout row = (LinearLayout) child;
                enable(row.getChildAt(row.getChildCount() - 1), !working && row.getTag() != null);
            }
        }
    }

    private void resetPage() {
        generation++;
        items.removeAllViews();
        list.scrollTo(0, 0);
    }

    private void loadHandles() {
        if (closed || working || confirmation != null) return;
        resetPage();
        handles = null;
        offset = 0;
        start("Читаем список с карты…", 45000);
        bg.execute(() -> {
            if (closed) return;
            int[] found = Native.galleryHandles();
            postActive(() -> {
                if (found == null) {
                    close("Камера не отдала список. Проверьте карту и режим Wi-Fi.", true);
                    return;
                }
                handles = found;
                Native.nativeLog("gallery: objects=" + found.length);
                if (found.length == 0) finish("Камера не показала ни одного файла.", false);
                else {
                    working = false;
                    page(0);
                }
            });
        });
    }

    private void page(int first) {
        if (closed || working || confirmation != null || handles == null || first < 0 || first >= handles.length) return;
        resetPage();
        offset = first;
        final int[] snapshot = handles;
        int count = Math.min(PAGE, snapshot.length - first);
        start("Загружаем миниатюры…", 45000);
        bg.execute(() -> {
            int failures = 0;
            for (int i = 0; i < count && !closed; i++) {
                int handle = snapshot[snapshot.length - 1 - first - i];
                String[] info = Native.galleryInfo(handle);
                if (closed) return;
                long bytes = GalleryCopy.jpegBytes(info);
                Bitmap thumb = bytes == 0 ? null : thumbnail(Native.galleryThumb(handle));
                int done = i + 1;
                if (info == null || (bytes > 0 && thumb == null)) failures++;
                postActive(() -> {
                    addItem(handle, info, bytes, thumb);
                    start("Миниатюры: " + done + " из " + count, 45000);
                });
            }
            final int failed = failures;
            Native.nativeLog("gallery: page offset=" + first + " count=" + count + " unavailable=" + failed);
            postActive(() -> finish(failed > 0 ? "Не загружено миниатюр: " + failed + ". Можно обновить список."
                    : "Сохранение JPEG без уменьшения. При смене страницы право удаления сбрасывается.", failed > 0));
        });
    }

    private static Bitmap thumbnail(byte[] data) {
        if (data == null || data.length == 0 || data.length > 2 * 1024 * 1024) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        int edge = Math.max(opts.outWidth, opts.outHeight);
        if (!"image/jpeg".equals(opts.outMimeType) || edge <= 0 || edge > 8192) return null;
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = 1;
        while (edge / opts.inSampleSize > 320) opts.inSampleSize *= 2;
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    private void addItem(int handle, String[] info, long bytes, Bitmap thumb) {
        rememberPossiblePair(info);
        rule(items);
        LinearLayout row = line();
        row.setPadding(0, dp(6), 0, dp(6));
        ImageView photo = new ImageView(activity);
        photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (thumb != null) photo.setImageBitmap(thumb);
        else photo.setImageResource(R.drawable.ic_photo);
        row.addView(photo, dp(78), dp(62));
        String name = info != null && info.length == 6 && info[0] != null && info[0].matches("[A-Za-z0-9_.-]{1,72}")
                ? info[0] : "Нет данных";
        TextView detail = text(name + "\n" + (bytes > 0 ? bytes + " Б" : "Недоступно"), 13, Ui.TXT);
        detail.setPadding(dp(10), 0, 0, 0);
        row.addView(detail, new LayoutParams(0, WRAP, 1));
        int token = generation;
        TextView button = action(bytes > 0 ? "Сохранить" : "Только JPEG", Ui.ACCENT_TEXT, null);
        if (bytes > 0) {
            row.setTag(handle);
            button.setOnClickListener(v -> {
                if (idle(token)) save(token, handle, info, row, button);
            });
        }
        row.addView(button);
        items.addView(row, FULL, WRAP);
    }

    private boolean idle(int token) {
        return !closed && generation == token && !working && confirmation == null
                && !activity.isFinishing() && !activity.isDestroyed();
    }

    private void save(int token, int handle, String[] info, LinearLayout row, TextView button) {
        start("Загружаем и проверяем " + info[0] + " · " + info[1] + " Б…", 240000);
        Native.nativeLog("gallery: saving handle=" + handle + " bytes=" + info[1]);
        bg.execute(() -> {
            if (closed) return;
            try {
                GalleryCopy copy = GalleryCopy.save(activity, handle, info, () -> closed);
                Native.nativeLog("gallery: verified copy handle=" + handle);
                postActive(() -> {
                    if (generation != token) return;
                    String message = "Сохранено: " + copy.location();
                    if (Build.VERSION.SDK_INT >= 29 && "0".equals(info[4]) && !unsafePair(info)) {
                        button.setText("Удалить…");
                        button.setTextColor(Ui.DANGER_TEXT);
                        button.setOnClickListener(v -> {
                            if (idle(token)) checkNeighbors(token, handle, info, copy);
                        });
                    } else {
                        button.setText("Сохранено");
                        button.setTextColor(Ui.GREEN);
                        row.setTag(null);
                        message += Build.VERSION.SDK_INT < 29 ? ". При удалении приложения копия исчезнет."
                                : !"0".equals(info[4]) ? ". Файл на камере защищён."
                                : ". Возможен связанный RAW или не хватает данных. Удаление недоступно.";
                    }
                    finish(message, false);
                });
            } catch (IOException | RuntimeException e) {
                String reason = e instanceof GalleryCopy.Failure ? e.getMessage()
                        : "Не удалось сохранить JPEG. Проверьте место на телефоне и связь.";
                Native.nativeLog("gallery: save failed " + e.getClass().getSimpleName() + ": " + reason);
                postActive(() -> finish(reason, true));
            }
        });
    }

    void dismissConfirmation() {
        confirmationEpoch++;
        Dialog dialog = confirmation;
        confirmation = null;
        if (dialog != null) dialog.dismiss();
    }

    private static String stem(String name) {
        int dot = name.lastIndexOf('.');
        return (dot > 0 ? name.substring(0, dot) : name).toUpperCase(Locale.ROOT);
    }

    // Wireless Communication may hide RAW altogether. A negative match is NOT
    // proof: the owner must separately attest JPEG-only for this specific photo.
    private void rememberPossiblePair(String[] info) {
        if (uncertain) return;
        if (info == null || info.length != 6 || info[0] == null || info[0].isEmpty()) {
            uncertain = true;
            return;
        }
        if (GalleryCopy.jpegBytes(info) > 0) return;
        if (suspectPairs.size() >= 4096) {
            uncertain = true;
            return;
        }
        suspectPairs.add("name:" + stem(info[0]));
        if (info[3] != null && info[3].length() >= 15) suspectPairs.add("time:" + info[3].substring(0, 15));
    }

    private boolean unsafePair(String[] info) {
        return uncertain || info[3] == null || !info[3].matches("[0-9]{8}T[0-9]{6}([.][0-9]+)?Z?")
                || suspectPairs.contains("name:" + stem(info[0]))
                || suspectPairs.contains("time:" + info[3].substring(0, 15));
    }

    // A pair can straddle the page boundary. Re-read the neighboring objects
    // before offering the checkbox; no scan of the entire card or RAW download.
    private void checkNeighbors(int token, int handle, String[] info, GalleryCopy copy) {
        int[] snapshot = handles;
        if (snapshot == null || unsafePair(info)) {
            finish("Возможен связанный RAW или не хватает данных. Удаление запрещено.", true);
            return;
        }
        int index = snapshot.length - 1 - offset;
        int end = Math.max(0, index - PAGE + 1);
        while (index >= end && snapshot[index] != handle) index--;
        if (index < end) return;
        final int position = index;
        final int request = confirmationEpoch;
        start("Проверяем соседние файлы на карте…", 45000);
        bg.execute(() -> {
            for (int n : new int[] {position - 1, position + 1}) {
                if (closed) return;
                if (n < 0 || n >= snapshot.length) continue;
                String[] neighbor = Native.galleryInfo(snapshot[n]);
                postActive(() -> rememberPossiblePair(neighbor));
            }
            postActive(() -> {
                if (generation != token) return;
                if (unsafePair(info)) {
                    finish("Возможен связанный RAW или не хватает данных. Удаление запрещено.", true);
                    return;
                }
                finish("Сохранено: " + copy.location(), false);
                if (request == confirmationEpoch && idle(token) && activity.hasWindowFocus()) {
                    confirm(token, handle, info, copy);
                }
            });
        });
    }

    private void confirm(int token, int handle, String[] info, GalleryCopy copy) {
        if (unsafePair(info)) return;
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView scroll = new ScrollView(activity);
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(VERTICAL);
        panel.setPadding(dp(18), dp(14), dp(18), dp(6));
        panel.setBackgroundColor(Ui.PANEL_BG);
        panel.addView(text("УДАЛИТЬ С КАМЕРЫ?", 15, Ui.TXT));
        TextView warning = text(info[0] + " · " + info[1] + " байт\n\nСохранён только JPEG. Камера может удалить и связанный RAW. Если снимали RAW+JPEG или не уверены, отмените удаление. Отменить его потом нельзя.", 14, Ui.AMBER_TEXT);
        warning.setPadding(0, dp(14), 0, dp(14));
        panel.addView(warning);
        CheckBox jpegOnly = new CheckBox(activity);
        jpegOnly.setSaveEnabled(false);
        jpegOnly.setChecked(false);
        jpegOnly.setText("Я подтверждаю: " + info[0] + " снят только в JPEG. На карте нет связанного RAW.");
        jpegOnly.setTextSize(14);
        jpegOnly.setTextColor(Ui.TXT);
        jpegOnly.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT_TEXT));
        jpegOnly.setMinHeight(dp(48));
        panel.addView(jpegOnly, FULL, WRAP);
        rule(panel);
        panel.addView(action("Отмена", Ui.TXT, v -> dialog.dismiss()), FULL, WRAP);
        rule(panel);
        TextView remove = action("Удалить с камеры", Ui.DANGER_TEXT, v -> {
            if (confirmation != dialog || !dialog.isShowing() || !jpegOnly.isChecked() || unsafePair(info)) return;
            dismissConfirmation();
            if (idle(token)) delete(handle, info, copy);
        });
        enable(remove, false);
        jpegOnly.setOnCheckedChangeListener((box, checked) -> enable(remove, checked && !unsafePair(info)));
        panel.addView(remove, FULL, WRAP);
        scroll.addView(panel);
        dialog.setContentView(scroll);
        dialog.setOnDismissListener(d -> { if (confirmation == dialog) confirmation = null; });
        confirmation = dialog;
        dialog.show();
        dialog.getWindow().setLayout(Math.min(dp(420), getWidth() - dp(28)), WRAP);
    }

    private void delete(int handle, String[] info, GalleryCopy copy) {
        // Consume every receipt BEFORE dispatch, including failures and timeouts.
        resetPage();
        handles = null;
        offset = 0;
        deleting = true;
        start("Проверяем копию и файл на камере…", 60000);
        bg.execute(() -> {
            if (closed) return;
            try {
                copy.verify(activity.getContentResolver());
            } catch (IOException | RuntimeException e) {
                Native.nativeLog("gallery: delete blocked, local copy not verified");
                postActive(() -> finish("Копия недоступна или изменена. Удаление отменено. Обновите список.", true));
                return;
            }
            if (closed) return;
            int rc = Native.galleryDelete(handle, info);
            Native.nativeLog("gallery: delete handle=" + handle + " rc=" + rc);
            postActive(() -> finish(rc == 0 ? "Камера подтвердила удаление " + info[0] + ". Обновите список."
                    : "Удаление не подтверждено (код " + rc + "). Проверьте карту и обновите список.", rc != 0));
        });
    }

    private int dp(int value) { return Ui.dp(activity, value); }

    private LinearLayout line() {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private void rule(LinearLayout parent) {
        View divider = new View(activity);
        divider.setBackgroundColor(Ui.HAIR);
        parent.addView(divider, FULL, Math.max(1, dp(1)));
    }

    private TextView text(String label, int sp, int color) {
        TextView t = new TextView(activity);
        t.setText(label);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView action(String label, int color, OnClickListener listener) {
        TextView t = text(label, 14, color);
        t.setTypeface(Ui.medium());
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(6), 0, dp(6), 0);
        t.setMinHeight(dp(48));
        t.setFocusable(true);
        t.setOnClickListener(listener);
        return t;
    }

    private static void enable(View v, boolean enabled) {
        v.setEnabled(enabled);
        v.setAlpha(enabled ? 1f : 0.5f);
    }
}
