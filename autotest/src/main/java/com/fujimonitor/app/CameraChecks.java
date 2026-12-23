package com.fujimonitor.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/** Individual checks never open or close the shared connection. */
final class CameraChecks {
    private final Consumer<String> log;
    private final Runnable guard;
    private final java.util.function.IntConsumer setBudget;
    private String stage = "инициализация";
    int warnings;
    int originalPoint;

    CameraChecks(Consumer<String> log, Runnable guard, java.util.function.IntConsumer setBudget) {
        this.log = log;
        this.guard = guard;
        this.setBudget = setBudget;
    }

    private void check() { guard.run(); }

    private void begin(String label, int seconds) {
        setBudget.accept(seconds * 1000);
        stage = label;
        log.accept(label);
        check();
    }

    static final class Stop extends RuntimeException {}

    private void verify(int rc) {
        check();
        if (rc != 0) {
            log.accept("Ошибка: " + stage + ", rc=" + rc);
            throw new Stop();
        }
    }

    private void warn(String text) { warnings++; log.accept("Внимание: " + text); }

    // readFrame's timeout only covers the initial poll. Measure the whole call
    // separately from decoding and Java scheduling. No per-frame log writes.
    private static final class ReadStats {
        long sum, maxRead, maxOutside, returned = SystemClock.elapsedRealtime();
        int calls, slow, stalls, waits;
        private final int[] bins = new int[1502]; // milliseconds, last bucket is overflow

        byte[] next() {
            long before = SystemClock.elapsedRealtime();
            maxOutside = Math.max(maxOutside, before - returned);
            byte[] data = Native.readFrame(250);
            returned = SystemClock.elapsedRealtime();
            long ms = returned - before;
            calls++;
            bins[(int)Math.min(ms, bins.length - 1)]++;
            sum += ms;
            maxRead = Math.max(maxRead, ms);
            if (data == null) waits++;
            else if (ms > 250) {
                slow++;
                if (ms > 500) stalls++;
            }
            return data;
        }

        private String percentile(int percent) {
            int rank = (int)Math.ceil(calls * (percent / 100.0));
            for (int i = 0; i < bins.length - 1; ++i) {
                rank -= bins[i];
                if (rank <= 0) return Integer.toString(i);
            }
            return ">1500";
        }

        String summary() {
            return String.format(Locale.US, "readFrame: вызовов=%d, среднее=%.1f мс, p50=%s p95=%s max=%d мс, JPEG >250мс=%d >500мс=%d, пустых=%d, между вызовами до %d мс",
                    calls, sum / (double)Math.max(1, calls), percentile(50), percentile(95), maxRead, slow, stalls, waits, maxOutside);
        }
    }

    void inspectMonitor() {
        begin("2/5. Настройки на момент подключения", 5);
        byte[] caps = Native.cachedSettingsPayload(0x902B);
        byte[] events = Native.cachedSettingsPayload(0xD212);
        log.accept("Байт: 902B=" + (caps == null ? 0 : caps.length) + " D212=" + (events == null ? 0 : events.length));
        CameraSettings.logDiagnostics(caps, events, log);
        List<CameraSettings.Capability> list = CameraSettings.parseCapabilities(caps);
        Map<Integer,Integer> snapshot = CameraSettings.parseSnapshot(events);
        if (list.isEmpty()) warn("Нет распознанных дескрипторов 902B");
        if (snapshot.isEmpty()) warn("Нет распознанных значений D212");
        for (int code : new int[]{0xD171, 0xD17C, 0xD245, 0xD209, 0x500A, 0xD240, 0x5007, 0xD02A}) {
            CameraSettings.Capability cap = CameraSettings.findCapability(list, code);
            log.accept(String.format(Locale.US, "%04X: %s; D212: %s", code,
                    cap == null ? "нет дескриптора" : cap.isWritable() ? "заявлена запись" : "только чтение",
                    snapshot.containsKey(code) ? "есть" : "нет"));
        }
        if (snapshot.isEmpty() || snapshot.getOrDefault(0xD20C, 0) != 0) {
            log.accept("Нет исходных данных или камера занята. Запись запрещена.");
            throw new Stop();
        }
        if (!snapshot.containsKey(0xD20C)) log.accept("Нет D20C: отсутствие записи подтверждает оператор.");
        stream();
        log.accept("3/5. Точка AF вне записи");
        testPoint(list, snapshot);
    }

    void stream() {
        begin("Проверка JPEG и частоты потока, 10 с", 15);
        ReadStats reads = new ReadStats();
        long from = SystemClock.elapsedRealtime(), last = from, maxGap = 0, bytes = 0, decode = 0;
        int frames = 0, invalid = 0, timeouts = 0, w = 0, h = 0;
        while (SystemClock.elapsedRealtime() - from < 10000) {
            check();
            byte[] jpg = reads.next();
            check();
            if (jpg == null) { verify(Native.getLastReadError()); timeouts++; continue; }
            long now = SystemClock.elapsedRealtime();
            maxGap = Math.max(maxGap, now - last);
            last = now;
            long ns = System.nanoTime();
            Bitmap bitmap = decodeBounded(jpg);
            if (bitmap == null) { invalid++; continue; }
            decode += System.nanoTime() - ns;
            w = bitmap.getWidth(); h = bitmap.getHeight();
            bitmap.recycle();
            bytes += jpg.length;
            frames++;
            if (frames == 1) log.accept("Первый JPEG: " + w + "×" + h + " через " + (now - from) + " мс");
        }
        long end = SystemClock.elapsedRealtime();
        log.accept(String.format(Locale.US, "JPEG=%d, ошибок=%d, ожиданий 250 мс=%d, макс. пауза=%d мс",
                frames, invalid, timeouts, Math.max(maxGap, end - last)));
        log.accept(reads.summary());
        if (frames == 0) { log.accept("Нет декодированных кадров"); throw new Stop(); }
        log.accept(String.format(Locale.US, "Поток %.1f к/с, средний JPEG %.1f КиБ, декодирование %.2f мс",
                frames * 1000.0 / (end - from), bytes / 1024.0 / frames, decode / 1e6 / frames));
        if (invalid != 0 || timeouts != 0 || reads.slow != 0 || maxGap > 500)
            warn("Есть задержки или ошибки в потоке. Перед AF проверим свежую серию кадров.");
    }

    private static boolean validPoint(int raw) {
        int x = (raw >>> 8) & 255, y = raw & 255;
        return (raw >>> 16) == 0x1009 && x >= 1 && x <= 13 && y >= 1 && y <= 7;
    }

    private int readPoint(String label) {
        begin(label, 8);
        check();
        int raw = Native.afReadPoint();
        log.accept(raw < 0 ? "D17C rc=" + raw : String.format(Locale.US, "D17C=0x%08X", raw));
        check();
        if (!validPoint(raw)) { log.accept("Нет достоверной точки 16:9"); throw new Stop(); }
        return raw;
    }

    void testPoint(List<CameraSettings.Capability> list, Map<Integer,Integer> snapshot) {
        originalPoint = 0;
        CameraSettings.Capability cap = CameraSettings.findCapability(list, 0xD17C);
        if (!"X-A5".equals(Native.getCameraName()) || Native.getRemoteVersion() != 0x20003
                || cap == null || !cap.isWritable() || cap.dataType != 6 || cap.formFlag != 1
                || cap.minValue != 0 || cap.maxValue != 0x10090D07 || cap.stepSize != 1
                || !validPoint(cap.currentValue) || snapshot.getOrDefault(0xD17C, -1) != cap.currentValue
                || snapshot.getOrDefault(0x500A, -1) != 0x8001 || snapshot.getOrDefault(0x500E, -1) != 1
                || snapshot.getOrDefault(0xD209, -1) != 0 || snapshot.getOrDefault(0xD245, -1) != 2) {
            warn("Тест пропущен: нужны X-A5, M, AF-S, 16:9, свободный AF, ожидаемые параметры D17C и D245=2.");
            throw new Stop();
        }
        int original = readPoint("Проверка исходной точки");
        if (original != cap.currentValue) { warn("Точка изменилась до теста. Записи не было."); throw new Stop(); }
        int target = ((original >>> 8) & 255) <= 7 ? 0x10090A04 : 0x10090404;
        log.accept(String.format(Locale.US, "Исходная точка (%d,%d), цель (%d,4)",
                original >>> 8 & 255, original & 255, target >>> 8 & 255));
        if (!sample("До переноса")) { warn("Нет стабильного Live View. Записи не было."); throw new Stop(); }
        begin("Перенос точки AF через D17C", 8);
        check();
        boolean restored = false;
        try {
            int rc = Native.afMovePoint(original, target);
            log.accept("Установка D17C rc=" + rc);
            verify(rc);
            if (!sample("После переноса")) warn("Недостаточно кадров для оценки резкости");
            // Only attempt restoration after a normal sample, never after transport failure.
            {
                check();
                int actual = readPoint("Проверка положения после переноса");
                if (actual == original) {
                    restored = true;
                    warn("Смена точки не подтверждена. Камера сообщает исходную точку.");
                    throw new Stop();
                } else if (actual == target) {
                    log.accept("Координаты изменились. Это не подтверждение оптической фокусировки.");
                    begin("Возврат исходной точки", 8);
                    check();
                    int back = Native.afMovePoint(target, original);
                    log.accept("Возврат D17C rc=" + back);
                    verify(back);
                    if (!sample("После возврата")) warn("Недостаточно кадров после возврата");
                    restored = readPoint("Контроль возврата") == original;
                    if (restored) log.accept("Исходные координаты подтверждены");
                } else warn("Получена другая точка, не перезаписываем её");
            }
        } finally {
            if (!restored) warn("Возврат точки не подтверждён. Проверьте исходные координаты на камере после отключения.");
        }
        if (!restored) throw new Stop();
        originalPoint = original;
    }

    // Discard the first 900 ms. Never combine a burst before a stall with
    // frames received after it. No new AF command is issued while waiting.
    private boolean sample(String label) {
        begin(label + ": оценка деталей слева и справа", 9);
        long t = SystemClock.elapsedRealtime();
        ReadStats reads = new ReadStats();
        int[] pixels = new int[64 * 64];
        int n = 0, resets = 0, invalid = 0;
        long first = 0, last = 0;
        double left = 0, right = 0;
        while (SystemClock.elapsedRealtime() - t < 6000) {
            check();
            byte[] jpeg = reads.next();
            check();
            if (jpeg == null) { verify(Native.getLastReadError()); continue; }
            long received = reads.returned;
            if (received - t >= 6000) break;
            if (received - t < 900) continue;
            Bitmap b = decodeBounded(jpeg);
            if (b == null) { invalid++; continue; }
            try {
                if (b.getWidth() != 640 || b.getHeight() != 480) { invalid++; continue; }
                if (n > 0 && received - last > 500) {
                    resets++;
                    n = 0;
                    left = right = 0;
                }
                if (n == 0) first = received;
                last = received;
                left += contrast(b, 160, pixels);
                right += contrast(b, 480, pixels);
                n++;
            } finally { b.recycle(); }
            if (n >= 3 && last - first >= 150) break;
        }
        log.accept(reads.summary());
        log.accept(label + ": окно=" + (SystemClock.elapsedRealtime() - t) + " мс, сбросов серии=" + resets
                + ", непригодных JPEG=" + invalid + ", длина серии=" + (last - first) + " мс");
        if (n > 0) log.accept(String.format(Locale.US, "%s: детали L=%.2f R=%.2f, кадров=%d", label, left/n, right/n, n));
        check();
        return n >= 3 && last - first >= 150 && SystemClock.elapsedRealtime() - last <= 500;
    }

    static double contrast(Bitmap b, int cx, int[] p) {
        b.getPixels(p, 0, 64, cx - 32, 208, 64, 64);
        int sum = 0;
        for (int i = 0; i < p.length; i++) {
            int v = p[i];
            p[i] = (77 * (v >>> 16 & 255) + 150 * (v >>> 8 & 255) + 29 * (v & 255)) >>> 8;
            if (i >= 64 && i % 64 != 0) sum += Math.abs(p[i] - p[i-1]) + Math.abs(p[i] - p[i-64]);
        }
        return sum / (2.0 * 63 * 63);
    }

    void inspectGallery() {
        begin("1/5. Галерея: чтение списка объектов", 20);
        int[] ids = Native.galleryHandles();
        check();
        if (ids == null) { log.accept("Не получен список объектов"); throw new Stop(); }
        log.accept("Объектов: " + ids.length);
        if (ids.length == 0) { warn("Карта пуста, миниатюра не проверена"); return; }
        int id = ids[ids.length - 1];
        begin("Чтение сведений об одном объекте", 20);
        String[] info = Native.galleryInfo(id);
        check();
        if (info == null || info.length != 6) { log.accept("Нет сведений об объекте"); throw new Stop(); }
        int format = Integer.parseInt(info[2]);
        log.accept(String.format(Locale.US, "Формат 0x%04X; %d байт", format, Long.parseLong(info[1])));
        if (format != 0x3801) { warn("Последний объект не JPEG, миниатюра пропущена"); return; }
        begin("Проверка миниатюры без сохранения", 25);
        byte[] thumb = Native.galleryThumb(id);
        check();
        Bitmap bitmap = decodeBounded(thumb);
        if (bitmap == null) { warn("Миниатюра недоступна или не распознана"); return; }
        log.accept("Миниатюра: " + bitmap.getWidth() + "×" + bitmap.getHeight() + ", " + thumb.length + " байт");
        bitmap.recycle();
    }

    private static Bitmap decodeBounded(byte[] data) {
        return decodeBounded(data, data == null ? 0 : data.length);
    }

    static Bitmap decodeBounded(byte[] data, int length) {
        if (data == null || length < 4 || length > data.length || data[0] != -1 || data[1] != (byte)0xd8) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || (long)bounds.outWidth * bounds.outHeight > 4096L * 2160) return null;
        if (length != data.length && (bounds.outWidth != 640 || bounds.outHeight != 480)) return null;
        return BitmapFactory.decodeByteArray(data, 0, length);
    }
}
