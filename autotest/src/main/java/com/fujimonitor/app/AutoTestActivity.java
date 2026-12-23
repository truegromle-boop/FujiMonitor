package com.fujimonitor.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class AutoTestActivity extends Activity {
    private static final String CHECK = "Телефон подключён к Wi-Fi именно вашей X-A5? Запись не идёт, REC погас?"
            + " Проверьте заряд и место на карте. Выберите M, формат 16:9, в меню видео ОДИНОЧНЫЙ AF (AF-S) и AREA."
            + "\n\nВне REC тест временно переместит точку AF и попытается вернуть её. Нужен AF-S в фото. Без подтверждения возврата точки тест не запустит запись. Проверьте точку после отключения."
            + "\n\nОдин реальный ролик на карту, возможно со звуком. Только при AF-S тест один раз попробует перенести точку D17C в записи. В AF-C эта команда уже приводила к потере связи."
            + " После подтверждённого стопа тест попробует вернуть точку. При сбое верните её вручную."
            + "\n\nУдалённый стоп может не сработать. Следите за REC! Если запись продолжается, остановите её на камере,"
            + " когда вернётся управление. Не вынимайте батарею и карту. Не сворачивайте приложение.";
    private static final int DARK = 0xff101419, TEXT = 0xffeef3f7, ACCENT = 0xff74e2bf, ALERT = 0xffff846e;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService TEST = Executors.newSingleThreadExecutor();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    // Main thread owns the process gate, even while the old screen is going away.
    private static WeakReference<AutoTestActivity> screen = new WeakReference<>(null);
    private static Session active;
    private static ReportHistory history;
    private static String report;
    private static boolean saved = true, clearing, loadFailed, writingHistory;
    private static int parts;
    private Session owned;
    private boolean resumed, checkingRepeat, exporting;
    private int generation;
    private CameraWifi wifi;
    private AlertDialog dialog;
    private boolean confirmingRun;
    private Session confirmedSession;
    private long confirmedNetwork;
    private ScrollView scroll;
    private TextView network, state, journal, intro, note;
    private Button start, cancel, copy, share, clear, acknowledge, retry;
    private boolean wasWaiting;

    @Override protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setFitsSystemWindows(true);
        body.setBackgroundColor(DARK);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(12 * getResources().getDisplayMetrics().density);
        panel.setPadding(pad, 0, pad, 0);
        body.addView(panel, new LinearLayout.LayoutParams(-1, -1));
        // Neither the disconnect action nor the REC warning scrolls with the log.
        state = text(panel, "", 16);
        state.setTypeface(Typeface.DEFAULT_BOLD);
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        LinearLayout controls = new LinearLayout(this);
        panel.addView(controls);
        start = button(controls, "Проверить всё", v -> confirmRun());
        acknowledge = button(panel, "Проверить остановку записи", v -> confirmStopped());
        retry = button(panel, "Повторить сохранение журнала", v -> saveHistory(false));
        cancel = button(controls, "Отключиться", v -> {
            if (current() && active != null) active.cancel();
        });
        scroll = new ScrollView(this);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout details = new LinearLayout(this);
        details.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(details);
        network = text(details, "", 14);
        intro = text(details, "Закройте Fuji Monitor. Включите беспроводную связь X-A5 и подключитесь к ней вручную,"
                + " даже если нет интернета. Если камера запросит подтверждение, нажмите OK."
                + "\nГалерея проверяется только при первом прогоне в сеансе. Для отправки журнала отключитесь.", 14);
        LinearLayout actions = new LinearLayout(this);
        details.addView(actions);
        copy = button(actions, "Скопировать всё", v -> export(false));
        share = button(actions, "Поделиться", v -> export(true));
        clear = button(details, "Очистить журнал", v -> confirmClear());
        note = text(details, "", 14);
        journal = text(details, "", 13);
        journal.setTypeface(Typeface.MONOSPACE);
        setContentView(body);
        if (history == null) {
            history = new ReportHistory(new File(getNoBackupFilesDir(), "last-report.txt"));
            IO.execute(AutoTestActivity::load);
        }
        render();
    }

    private static void load() {
        try {
            String previous = history.load();
            int count = history.parts();
            MAIN.post(() -> { report = previous; parts = count; update(); });
        } catch (IOException | RuntimeException e) {
            MAIN.post(() -> { loadFailed = true; update(); });
        }
    }

    private TextView text(LinearLayout parent, String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(TEXT);
        int gap = Math.round(5 * getResources().getDisplayMetrics().density);
        view.setPadding(0, gap, 0, gap);
        parent.addView(view);
        return view;
    }

    private Button button(LinearLayout parent, String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setTextColor(TEXT);
        b.setBackgroundColor(0xff27323d);
        b.setStateListAnimator(null);
        b.setElevation(0);
        b.setOnClickListener(listener);
        boolean row = parent.getOrientation() == LinearLayout.HORIZONTAL;
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(row ? 0 : -1, -2, row ? 1 : 0);
        params.topMargin = Math.round(4 * getResources().getDisplayMetrics().density);
        parent.addView(b, params);
        return b;
    }

    @Override protected void onResume() {
        super.onResume();
        screen = new WeakReference<>(this);
        resumed = true;
        wifi = null;
        network.setText("Проверяем Wi-Fi…");
        render();
        refresh();
    }

    @Override protected void onPause() {
        resumed = false;
        generation++;
        checkingRepeat = exporting = false;
        MAIN.removeCallbacks(refreshTask);
        dismissDialog();
        if (screen.get() == this) screen.clear();
        if (owned != null && owned == active) owned.cancel();
        super.onPause();
    }

    private boolean current() {
        return resumed && screen.get() == this && !isFinishing() && !isDestroyed();
    }

    private final Runnable refreshTask = this::refresh;

    private void refresh() {
        int token = generation;
        Context app = getApplicationContext();
        IO.execute(() -> {
            CameraWifi result = CameraWifi.find(app);
            MAIN.post(() -> {
                if (!current() || token != generation) return;
                wifi = result;
                network.setText(result.status);
                network.setTextColor(result.handle == 0 ? 0xffffc679 : ACCENT);
                render();
                MAIN.postDelayed(refreshTask, 3000);
            });
        });
    }

    private void dismissDialog() {
        AlertDialog old = dialog;
        dialog = null;
        confirmingRun = false;
        confirmedSession = null;
        if (old != null) old.dismiss();
    }

    private void show(AlertDialog.Builder builder) {
        dialog = builder.setNegativeButton("Отмена", null).setOnDismissListener(d -> {
            if (d == dialog) dismissDialog();
        }).show();
    }

    private boolean accept(Object source) {
        if (!current() || dialog == null || dialog != source || !dialog.isShowing()) return false;
        dismissDialog();
        return true;
    }

    private boolean ready() {
        return active != null && active == owned && active.ready();
    }

    private boolean canStart() {
        return current() && !clearing && !writingHistory && !checkingRepeat && !exporting && report != null && saved
                && !ReportHistory.danger(ReportHistory.lastRun(report), active != null)
                && wifi != null && wifi.handle != 0
                && (active == null || (ready() && wifi.handle == active.handle));
    }

    private void confirmRun() {
        if (!canStart() || dialog != null) return;
        Session session = active;
        long handle = wifi.handle;
        confirmingRun = true;
        confirmedSession = session;
        confirmedNetwork = handle;
        show(new AlertDialog.Builder(this).setTitle(session == null ? "Проверить всё?" : "Повторить проверку?")
                .setMessage(CHECK + (session == null ? "\n\nС карты читаются список файлов, данные одного объекта и миниатюра JPEG без сохранения." : "\n\nПри повторе галерея пропускается."))
                .setPositiveButton("Записать и проверить AF-S", (d, which) -> {
                    if (!accept(d) || !canStart() || active != session || wifi.handle != handle) return;
                    if (session == null) {
                        owned = active = new Session(getApplicationContext(), handle);
                        TEST.execute(active);
                    } else recheckRepeat(session);
                    render();
                }));
    }

    private void recheckRepeat(Session session) {
        checkingRepeat = true;
        int token = generation;
        IO.execute(() -> {
            CameraWifi result = CameraWifi.find(session.app);
            MAIN.post(() -> {
                if (token != generation || !current()) return;
                checkingRepeat = false;
                if (session != active || !canStart() || result.handle != session.handle || !session.repeat()) {
                    toast("Повтор недоступен. Проверьте подключение и REC.");
                }
                render();
            });
        });
    }

    private static void update() {
        AutoTestActivity a = screen.get();
        if (a != null) a.render();
    }

    private void render() {
        boolean busy = active != null, waiting = ready();
        if (confirmingRun && (confirmedSession != active || !canStart() || wifi.handle != confirmedNetwork)) {
            dismissDialog();
        }
        if (busy) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean enabled = canStart();
        start.setEnabled(enabled);
        start.setBackgroundColor(enabled ? ACCENT : 0xff35434b);
        start.setTextColor(enabled ? DARK : 0xffb3bec6);
        cancel.setVisibility(busy ? View.VISIBLE : View.GONE);
        cancel.setEnabled(busy && !active.cancelled);
        cancel.setBackgroundColor(ALERT);
        cancel.setTextColor(DARK);
        intro.setVisibility(busy ? View.GONE : View.VISIBLE);
        boolean available = report != null && !report.isEmpty();
        copy.setVisibility(available && (!busy || waiting) ? View.VISIBLE : View.GONE);
        share.setVisibility(available && !busy ? View.VISIBLE : View.GONE);
        clear.setVisibility(available && !busy ? View.VISIBLE : View.GONE);
        copy.setEnabled(canExport(false));
        share.setEnabled(canExport(true));
        String run = available ? ReportHistory.lastRun(report) : "";
        boolean danger = ReportHistory.danger(run, busy);
        clear.setEnabled(canExport(true) && !danger);
        acknowledge.setVisibility(!busy && danger && saved ? View.VISIBLE : View.GONE);
        acknowledge.setEnabled(canExport(true));
        retry.setVisibility(!busy && !saved ? View.VISIBLE : View.GONE);
        retry.setEnabled(!writingHistory && !clearing && !exporting);
        String status = ReportHistory.TITLE;
        if (loadFailed) status = "Журнал недоступен. Проверьте REC на камере!";
        else if (clearing) status = "Очистка журнала…";
        else if (busy) {
            if (active.cancelled) status = "Отключение… Проверьте REC!";
            else if (checkingRepeat) status = "Проверяем сеть перед повтором…";
            else if (waiting) status = "Готово. Связь сохранена. Проверьте REC.";
            else status = "Идёт проверка. Следите за REC!";
        } else if (available && !run.contains("Итог:")) status = "Прогон прерван. Проверьте камеру.";
        if (danger) status = ReportHistory.WARNING + "! Проверьте REC на камере!";
        if (!saved) status += "\nЖурнал не сохранён. Скопируйте его.";
        state.setTextColor(danger || loadFailed || !saved ? ALERT : TEXT);
        if (!status.contentEquals(state.getText())) state.setText(status);
        note.setText(!available ? "" : "Журнал: последние записи" + (parts > 1 ? ". Экспорт по частям: " + parts : ""));
        if (report != null && !report.contentEquals(journal.getText())) {
            journal.setText(report);
            scroll.post(() -> scroll.fullScroll(active != null && !ready() ? View.FOCUS_DOWN : View.FOCUS_UP));
        }
        if (waiting && !wasWaiting) scroll.scrollTo(0, 0);
        wasWaiting = waiting;
    }

    private boolean canExport(boolean disconnectedOnly) {
        return current() && !writingHistory && !exporting && !checkingRepeat && !clearing && parts > 0
                && (active == null || (!disconnectedOnly && ready()));
    }

    private void confirmStopped() {
        if (dialog != null || !canExport(true) || !saved) return;
        show(new AlertDialog.Builder(this).setTitle("Запись точно остановлена?")
                .setMessage("Проверьте на самой X-A5, что видеозапись завершена. Эта кнопка не отправляет команду камере.")
                .setPositiveButton("Да, проверил на камере", (d, which) -> {
                    if (accept(d) && canExport(true)) saveHistory(true);
                }));
    }

    private void saveHistory(boolean ack) {
        if (!current() || active != null || writingHistory || clearing || exporting) return;
        writingHistory = true;
        render();
        String entry = ack ? ReportHistory.entry(ReportHistory.ACK) : "";
        IO.execute(() -> {
            boolean ok;
            try { history.append(entry, true); ok = true; }
            catch (IOException | RuntimeException e) { ok = false; }
            boolean success = ok;
            int count = history.parts();
            MAIN.post(() -> {
                report = ReportHistory.tail(report + entry);
                saved = success;
                parts = count;
                writingHistory = false;
                update();
            });
        });
    }

    private void confirmClear() {
        if (dialog != null || !canExport(true)) return;
        show(new AlertDialog.Builder(this).setTitle("Очистить весь журнал?")
                .setMessage("Все сохранённые прогоны будут удалены с телефона без возможности восстановления.")
                .setPositiveButton("Удалить всё", (d, which) -> {
                    if (!accept(d) || !canExport(true)) return;
                    clearing = true;
                    render();
                    IO.execute(AutoTestActivity::clearHistory);
                }));
    }

    private static void clearHistory() {
        try {
            history.clear();
            MAIN.post(() -> { report = ""; parts = 0; saved = true; clearing = false; update(); });
        } catch (IOException | RuntimeException e) {
            MAIN.post(() -> {
                clearing = false;
                AutoTestActivity a = screen.get();
                if (a != null) a.toast("Не удалось очистить журнал");
                update();
            });
        }
    }

    private void export(boolean send) {
        if (dialog != null || !canExport(send)) return;
        if (parts == 1) { exportPart(send, 0); return; }
        String[] choices = new String[parts];
        for (int i = 0; i < parts; i++) choices[i] = "Часть " + (i + 1) + " из " + parts;
        show(new AlertDialog.Builder(this).setTitle(send ? "Отправьте все части по очереди" : "Скопируйте части по очереди")
                .setItems(choices, (d, index) -> { if (accept(d)) exportPart(send, index); }));
    }

    private void exportPart(boolean send, int index) {
        if (!canExport(send)) return;
        int token = generation;
        exporting = true;
        render();
        IO.execute(() -> {
            String result;
            try { result = history.part(index); }
            catch (IOException | RuntimeException e) { result = null; }
            String value = result;
            MAIN.post(() -> {
                if (token != generation || !current()) return;
                exporting = false;
                render();
                if (!canExport(send) || value == null || value.isEmpty()) { toast("Журнал недоступен"); return; }
                try {
                    if (send) {
                        Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, value);
                        startActivity(Intent.createChooser(intent, "Поделиться журналом"));
                    } else {
                        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(ReportHistory.TITLE, value));
                        toast(parts == 1 ? "Журнал скопирован" : "Скопирована часть " + (index + 1) + " из " + parts);
                    }
                } catch (RuntimeException e) { toast("Действие недоступно"); }
            });
        });
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    private static final class Session implements Runnable {
        final Context app;
        final long handle;
        volatile boolean cancelled;
        volatile SuiteRunner runner;
        private boolean closed;

        Session(Context app, long handle) { this.app = app; this.handle = handle; }

        boolean ready() {
            SuiteRunner r = runner;
            return !cancelled && r != null && r.ready();
        }

        boolean repeat() {
            SuiteRunner r = runner;
            return !cancelled && r != null && r.repeat();
        }

        void cancel() {
            if (cancelled) return;
            cancelled = true;
            SuiteRunner r = runner;
            if (r != null) r.cancel();
            changed();
        }

        private void changed() { MAIN.post(() -> { if (active == this) update(); }); }

        @Override public void run() {
            try {
                CameraWifi current = CameraWifi.find(app);
                if (cancelled) return;
                if (current.handle != handle) {
                    MAIN.post(() -> {
                        AutoTestActivity a = screen.get();
                        if (active == this && a != null) a.toast("Wi-Fi изменился. Проверьте сеть X-A5.");
                    });
                    return;
                }
                SuiteRunner task = new SuiteRunner(handle, this::log, this::changed);
                runner = task;
                if (!cancelled) task.run();
            } catch (RuntimeException | LinkageError failure) {
                log("Проверка прервана из-за внутренней ошибки. Проверьте REC.");
            } finally {
                runner = null;
                synchronized (this) { closed = true; }
                changed();
                // Release the process gate only when all log writes/callbacks have drained.
                IO.execute(() -> MAIN.post(() -> {
                    if (active != this) return;
                    active = null;
                    update();
                }));
            }
        }

        private synchronized void log(String line) {
            if (closed || line == null || line.isEmpty()) return;
            String entry = ReportHistory.entry(line);
            boolean checkpoint = ReportHistory.checkpoint(line);
            MAIN.post(() -> {
                if (active != this) return;
                report = ReportHistory.tail(report + entry);
                update();
            });
            Future<Boolean> write = IO.submit(() -> {
                boolean success;
                try { history.append(entry, checkpoint || line.startsWith("Итог:")); success = true; }
                catch (IOException | RuntimeException e) { success = false; }
                boolean ok = success;
                int count = history.parts();
                MAIN.post(() -> {
                    if (active != this) return;
                    boolean refresh = saved != ok || parts != count;
                    saved = ok;
                    parts = count;
                    if (refresh) update();
                });
                return ok;
            });
            // Never enter START without a durable marker. No disk waits during REC/STOP.
            if (checkpoint) {
                try { if (!write.get(3, java.util.concurrent.TimeUnit.SECONDS)) cancel(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); cancel(); }
                catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) { cancel(); }
            }
        }
    }
}
