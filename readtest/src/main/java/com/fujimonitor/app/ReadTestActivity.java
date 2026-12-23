package com.fujimonitor.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read-only diagnostic: connects to X-A5 and sends no PTP write/exec commands. */
public final class ReadTestActivity extends Activity {
    private static final int DARK = 0xff12161b, TEXT = 0xffe7edf3;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final StringBuilder report = new StringBuilder();
    private TextView status, log;
    private EditText address, length;
    private Button connect, service, read, full, disconnect, share;
    private boolean connected, busy;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setFitsSystemWindows(true);
        body.setBackgroundColor(DARK);
        int pad = Math.round(12 * getResources().getDisplayMetrics().density);
        body.setPadding(pad, pad, pad, pad);

        status = text(body, "Подключитесь к Wi-Fi камеры FUJIFILM-X-A5-XXXX, затем нажмите «Подключиться».\n"
                + "Тест только читает: 0x902B, D212, 0x9028 ReadMemory. Запись и запуск кода не реализованы.\n"
                + "Не запускайте при записи видео на камере.", 14);
        status.setTypeface(Typeface.DEFAULT_BOLD);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(row);
        address = field(row, "Адрес (hex)", "C0000000");
        length = field(row, "Длина (1..4096)", "64");

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(row1);
        connect = button(row1, "Подключиться", v -> doConnect());
        disconnect = button(row1, "Отключиться", v -> doDisconnect());

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(row2);
        service = button(row2, "Служебные", v -> doService());
        read = button(row2, "Чтение 0x9028", v -> doRead());

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(row3);
        full = button(row3, "Собрать всё", v -> doFull());
        share = button(row3, "Поделиться", v -> shareReport());

        service.setEnabled(false);
        read.setEnabled(false);
        full.setEnabled(false);
        disconnect.setEnabled(false);

        ScrollView scroll = new ScrollView(this);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        log = text(scroll, "", 13);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        setContentView(body);
    }

    private TextView text(ViewGroup parent, String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(TEXT);
        int gap = Math.round(5 * getResources().getDisplayMetrics().density);
        view.setPadding(0, gap, 0, gap);
        parent.addView(view);
        return view;
    }

    private EditText field(LinearLayout row, String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setTextColor(TEXT);
        e.setHintTextColor(0xff8c9aa8);
        e.setTextSize(14);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(4, 4, 4, 4);
        row.addView(e, lp);
        return e;
    }

    private Button button(LinearLayout parent, String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setTextColor(TEXT);
        b.setBackgroundColor(0xff27323d);
        b.setStateListAnimator(null);
        b.setElevation(0);
        b.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(3, 4, 3, 4);
        parent.addView(b, lp);
        return b;
    }

    private void append(String line) {
        report.append(line).append('\n');
        main.post(() -> log.setText(report.toString()));
    }

    private void setBusy(boolean value) {
        busy = value;
        main.post(() -> {
            connect.setEnabled(!value);
            disconnect.setEnabled(!value && connected);
            service.setEnabled(!value && connected);
            read.setEnabled(!value && connected);
            full.setEnabled(!value && connected);
        });
    }

    private void doConnect() {
        if (busy) return;
        setBusy(true);
        final android.content.Context app = getApplicationContext();
        io.execute(() -> {
            try {
                CameraWifi wifi = CameraWifi.find(app);
                main.post(() -> status.setText(wifi.status));
                if (wifi.handle == 0) return;
                report.setLength(0);
                append("=== Fuji ReadTest 0.1.1 ===");
                append("Android=" + Build.MANUFACTURER + " " + Build.MODEL + " API=" + Build.VERSION.SDK_INT);
                append("Wi-Fi: " + wifi.status);
                append("Подключение... При запросе нажмите OK на камере.");
                int rc = Native.connect("FujiMonitor", wifi.handle);
                append("connect rc=" + rc);
                if (rc != 0) return;
                connected = true;
                append("camera=" + Native.getCameraName() + " state=" + Native.getCameraState()
                        + " remote=" + String.format(Locale.US, "0x%X", Native.getRemoteVersion()));
                int lv = Native.startLiveview();
                append("startLiveview rc=" + lv + " state=" + Native.getCameraState());
                main.post(() -> status.setText(lv == 0
                        ? "Подключено, Live View открыт. Можно собирать отчёт и читать 0x9028."
                        : "Подключено, но Live View не открыт: rc=" + lv + ". Чтение не запускайте."));
                if (lv != 0) connected = false;
            } catch (Throwable t) {
                append("Ошибка подключения: " + t.getClass().getSimpleName());
            } finally {
                setBusy(false);
            }
        });
    }

    private void collectServiceData() {
        append("--- 0x902B capabilities ---");
        byte[] caps = Native.readCapabilities();
        if (caps == null) append("0x902B: null/error");
        else {
            append("0x902B len=" + caps.length);
            append(hexDump(0, caps));
        }
        append("--- D212 settings snapshot ---");
        byte[] settings = Native.readAllSettings();
        if (settings == null) append("D212: null/error");
        else {
            append("D212 len=" + settings.length);
            append(hexDump(0, settings));
        }
    }

    private int readOne(long addressLong, int len) {
        byte[] out = new byte[len];
        append(String.format(Locale.US, "READ 0x%08X len=%d", addressLong, len));
        int rc = Native.readMemory((int) addressLong, len, out);
        append("readMemory rc=" + rc);
        if (rc == 0) append(hexDump(addressLong, out));
        else append("Камера не вернула данные; 0x9028 отклонена или недоступна.");
        return rc;
    }

    private void collectMemoryPackage() {
        append("--- memory package ---");
        long[] addrs = {0xC0000000L, 0xC0831000L, 0xDFE90000L};
        for (long a : addrs) {
            if (readOne(a, 64) != 0) break;
        }
    }

    private void doService() {
        if (busy || !connected) return;
        setBusy(true);
        io.execute(() -> {
            try {
                collectServiceData();
            } catch (Throwable t) {
                append("Ошибка служебных данных: " + t.getClass().getSimpleName());
            } finally {
                setBusy(false);
            }
        });
    }

    private void doRead() {
        if (busy || !connected) return;
        final long addressLong;
        final int len;
        try {
            String a = address.getText().toString().trim().replace("0x", "").replace("0X", "");
            addressLong = Long.parseLong(a, 16);
            if (addressLong < 0 || addressLong > 0xffffffffL) throw new NumberFormatException();
            len = Integer.parseInt(length.getText().toString().trim());
            if (len < 1 || len > 4096) throw new NumberFormatException();
        } catch (RuntimeException e) {
            main.post(() -> status.setText("Адрес: hex 0..FFFFFFFF, длина: 1..4096"));
            return;
        }
        setBusy(true);
        io.execute(() -> {
            try {
                readOne(addressLong, len);
            } catch (Throwable t) {
                append("Ошибка чтения: " + t.getClass().getSimpleName());
            } finally {
                setBusy(false);
            }
        });
    }

    private void doFull() {
        if (busy || !connected) return;
        setBusy(true);
        io.execute(() -> {
            try {
                append("=== Full read-only report ===");
                collectServiceData();
                collectMemoryPackage();
            } catch (Throwable t) {
                append("Ошибка полного отчёта: " + t.getClass().getSimpleName());
            } finally {
                setBusy(false);
            }
        });
    }

    private void doDisconnect() {
        if (busy) return;
        setBusy(true);
        io.execute(() -> {
            try {
                Native.disconnect();
                append("Отключено.");
            } catch (Throwable t) {
                append("Ошибка отключения: " + t.getClass().getSimpleName());
            } finally {
                connected = false;
                setBusy(false);
            }
        });
    }

    private void shareReport() {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "Fuji ReadTest report");
        send.putExtra(Intent.EXTRA_TEXT, report.toString());
        startActivity(Intent.createChooser(send, "Поделиться отчётом"));
    }

    private static String hexDump(long base, byte[] data) {
        StringBuilder s = new StringBuilder();
        for (int off = 0; off < data.length; off += 16) {
            s.append(String.format(Locale.US, "%08X:", (base + off) & 0xffffffffL));
            int n = Math.min(16, data.length - off);
            for (int i = 0; i < 16; i++) {
                if (i == 8) s.append(' ');
                s.append(i < n ? String.format(Locale.US, " %02X", data[off + i] & 0xff) : "   ");
            }
            s.append("  ");
            for (int i = 0; i < n; i++) {
                int c = data[off + i] & 0xff;
                s.append(c >= 32 && c < 127 ? (char) c : '.');
            }
            s.append('\n');
        }
        return s.toString();
    }

    @Override protected void onDestroy() {
        if (connected) {
            io.execute(() -> {
                try { Native.disconnect(); } catch (Throwable ignored) {}
            });
            connected = false;
        }
        io.shutdown();
        super.onDestroy();
    }
}
