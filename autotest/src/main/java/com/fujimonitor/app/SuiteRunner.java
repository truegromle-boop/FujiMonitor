package com.fujimonitor.app;

import android.os.SystemClock;
import java.util.Arrays;
import java.util.Locale;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** The worker owns all camera I/O. One confirmation authorizes one complete pass. */
final class SuiteRunner implements Runnable {
    private static final int[] CODES = {0x500A, 0xD17C, 0xD245, 0xD209, 0xD246, 0xD20C};
    private final long handle;
    private final Consumer<String> log;
    private final Runnable update;
    private volatile boolean cancelled, expired;
    private volatile boolean ready;
    private boolean pending;
    private long deadline, lastWarmFrame;
    private boolean recordingPossible, stopping, finished, uncertain, stopped;

    SuiteRunner(long handle, Consumer<String> log, Runnable update) {
        this.handle = handle;
        this.log = log;
        this.update = update;
    }

    boolean ready() { return ready; }

    synchronized boolean repeat() {
        if (finished || cancelled || expired || !ready || pending || now() >= deadline) return false;
        pending = true;
        ready = false;
        return true;
    }

    synchronized void cancel() {
        // Never kill the command socket on a normal cancel while STOP is still possible.
        cancelled = true;
        ready = pending = false;
        if (!finished && deadline != 0) {
            if (recordingPossible) Native.cancelMovieTest();
            else Native.nativeAbort();
        }
    }

    private static long now() { return SystemClock.elapsedRealtime(); }

    private synchronized void watch() {
        if (finished || deadline == 0) return;
        boolean overdue = now() >= deadline;
        if (overdue) expired = true;
        if (overdue && recordingPossible && !stopping) {
            // First stop admitting work. Leave time for the worker's STOP finally.
            Native.cancelMovieTest();
            if (now() - deadline >= 3000) Native.nativeAbort();
        } else if (overdue || (cancelled && !recordingPossible)) Native.nativeAbort();
    }

    private static final class Fail extends RuntimeException {}

    private void check() {
        if (deadline != 0 && now() >= deadline) expired = true;
        if (expired || cancelled) throw new Fail();
    }

    private synchronized void budget(int ms) {
        check();
        deadline = now() + ms;
    }

    private void require(boolean ok, String reason) {
        if (!ok) { log.accept(reason); throw new Fail(); }
    }

    private void fields(String label, int[] data) {
        StringBuilder s = new StringBuilder(label);
        for (int i = 0; i < CODES.length; i++) {
            int value = data[i + 1];
            s.append(String.format(Locale.US, " %04X=", CODES[i]));
            s.append(value == -1 ? "нет" : String.format(Locale.US, "0x%08X", value));
        }
        log.accept(s.toString());
    }

    @Override public void run() {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        boolean connected = false, completed = false;
        int pass = 0;
        try {
            timer.scheduleWithFixedDelay(this::watch, 100, 100, TimeUnit.MILLISECONDS);
            while (true) {
                completed = false;
                stopped = false;
                long started = now();
                log.accept(ReportHistory.TITLE + " / " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        .format(new Date()) + " / Прогон " + (++pass));
                CameraChecks checks = new CameraChecks(log, this::check, this::budget);
                if (!connected) {
                    require(handle != 0, "Нет сети камеры");
                    budget(62000);
                    log.accept("Подключение. При запросе нажмите OK на камере.");
                    check();
                    connected = true;
                    int rc = Native.connect("FujiMonitor", handle);
                    require(rc == 0, "Подключение rc=" + rc);
                    check();
                    require("X-A5".equals(Native.getCameraName()) && Native.getCameraState() == 11
                            && Native.getRemoteVersion() == 0x20003, "Неожиданная модель или режим связи");
                    log.accept("Подключено за " + (now() - started) + " мс, state=11 remote=0x20003");
                    checks.inspectGallery();
                    budget(18000);
                    long t = now();
                    rc = Native.startLiveview();
                    require(rc == 0 && Native.getCameraState() == 6, "Не удалось открыть Live View, rc=" + rc);
                    log.accept("Live View запущен за " + (now() - t) + " мс");
                } else {
                    budget(5000);
                    require(Native.repeatSuite() == 0, "Повтор недоступен, переподключитесь");
                    log.accept("1/5. Галерея проверяется только при новом подключении");
                }
                checks.inspectMonitor();
                budget(5000);
                int arm = Native.prepareMovieTest();
                require(arm == 0, "Переход к видео запрещён, rc=" + arm);
                warmup();
                movieExperiment(checks.originalPoint);
                check();
                log.accept("Итог: координаты при REC, STOP и возврат точки подтверждены. Оптическая фокусировка требует проверки. Замечаний: "
                        + checks.warnings + ". Время: " + (now() - started) + " мс");
                completed = true;
                awaitRepeat();
            }
        } catch (Fail | CameraChecks.Stop ignored) {
            // Stage failure already logged or a cancellation/watchdog timeout.
        } catch (RuntimeException | LinkageError e) {
            log.accept("Ошибка: " + e.getClass().getSimpleName());
        } finally {
            synchronized (this) {
                ready = pending = false;
                deadline = now() + 7000;
            }
            try {
                if (connected) Native.disconnect();
            } catch (RuntimeException | LinkageError e) {
                log.accept("Ошибка отключения");
            } finally {
                synchronized (this) { finished = true; }
                timer.shutdownNow();
            }
            String cause = expired ? "Таймаут" : cancelled ? "Отключено пользователем" : "Ошибка";
            String stop = uncertain ? "СТОП НЕ ПОДТВЕРЖДЁН. Проверьте REC на камере!"
                    : stopped ? "Остановка подтверждена" : "Запись не запускалась";
            log.accept(completed ? "Сеанс закрыт: " + cause : "Итог: " + stop + ". Прогон прерван. " + cause);
        }
    }

    private boolean frame() {
        check();
        byte[] b = Native.readFrame(150);
        check();
        if (b == null) {
            int err = Native.getLastReadError();
            require(err == 0, "Ошибка Live View rc=" + err);
            return false;
        }
        return b.length >= 4 && b[0] == -1 && b[1] == (byte)0xd8;
    }

    private void warmup() {
        budget(9000);
        long start = now();
        int count = 0, steady = 0;
        long last = start, since = start;
        while (now() - start < 6000) {
            if (!frame()) continue;
            long received = now();
            count++;
            // Discard the initial backlog. Require a sustained stream, not one burst.
            if (received - start < 1000) continue;
            if (steady == 0 || received - last > 500) {
                steady = 0;
                since = received;
            }
            steady++;
            last = received;
            if (received - since >= 1200 && steady >= 5) break;
        }
        require(steady >= 5 && last - since >= 1200 && now() - last <= 500,
                "Нет устойчивого потока, запись не будет запущена");
        lastWarmFrame = last;
        log.accept("Live View: " + count + " JPEG за " + (now() - start) + " мс");
    }

    private void awaitRepeat() {
        budget(5000);
        synchronized (this) {
            check();
            ready = true;
        }
        update.run();
        long last = now();
        while (true) {
            check();
            if (frame()) {
                require(now() - last <= 1500, "Пауза Live View перед записью");
                last = now();
                budget(5000);
                synchronized (this) {
                    check();
                    if (pending) { pending = false; return; }
                }
            }
            require(now() - last < 4000, "Остановился Live View");
        }
    }

    // The video socket can still contain preview JPEGs when START returns.
    // A single early gap may be a mode switch, not a lost stream. Discard
    // the entire early burst; never count it toward admission of D212.
    private static final class RecWindow {
        final long began;
        long first = -1, last, seriesStart = -1, maxGap, maxCall;
        int frames, series, empty, resets, lastResult, beforeGap;

        RecWindow(long began) { this.began = last = began; }

        boolean stable(long t) {
            return t - began >= 2600 && t - began <= 4800 && series >= 5
                    && last - seriesStart >= 1500 && t - last <= 400;
        }

        String summary(long t) {
            return "REC Live View: JPEG=" + frames + ", окно=" + (t - began)
                    + " мс, первый=" + (first < 0 ? "нет" : (first - began) + " мс")
                    + ", пауза max=" + maxGap + " мс, чтение max=" + maxCall
                    + " мс, пустых=" + empty + ", последнее чтение=" + lastResult
                    + ", сбросов=" + resets + ", до паузы=" + beforeGap + ", серия=" + series
                    + " за " + (series == 0 ? 0 : last - seriesStart) + " мс, возраст="
                    + (first < 0 ? "нет" : (t - last) + " мс");
        }
    }

    private void observeRecording(RecWindow w, Experiment e) {
        while (now() - w.began < 4800) {
            check();
            long before = now();
            int f = Native.testMovieFrame(e.jpeg);
            long t = now();
            long gap = t - w.last;
            w.lastResult = f;
            w.maxCall = Math.max(w.maxCall, t - before);
            w.maxGap = Math.max(w.maxGap, gap);
            if (f == 0) w.empty++;
            check();
            if (f < 0) { log.accept("Видео: ошибка кадра rc=" + f); throw new Fail(); }
            if (w.series > 0 && gap > 750) {
                w.beforeGap = w.frames;
                require(w.last - w.began <= 1000 && w.resets == 0,
                        "Поток при REC замер после старта, переходим к STOP");
                w.series = 0;
                w.resets++;
                e.baseline.clear();
            }
            if (w.series == 0) {
                require(t - w.began <= 3000, "Поток при REC замер на переходе, переходим к STOP");
            }
            if (f > 0) {
                require(f >= 4 && f <= e.jpeg.length, "Некорректная длина JPEG");
                if (w.first < 0) w.first = t;
                if (w.series == 0) w.seriesStart = t;
                w.last = t;
                w.frames++;
                w.series++;
                e.baseline.add(e.jpeg, f, t - w.began);
                if (w.stable(now()) && e.baseline.count() >= 3) return;
            }
        }
        require(false, "Нет устойчивого потока при REC, переходим к STOP");
    }

    private static final class Experiment {
        final byte[] jpeg = new byte[1024 * 1024];
        final MovieSamples baseline = new MovieSamples(), after = new MovieSamples();
        final int[] before = new int[7], result = new int[7];
        boolean attempted, accepted, confirmed, frameBroken;
        int frames;
        long last, movedAt, maxGap;

        Experiment() {
            Arrays.fill(before, -1);
            Arrays.fill(result, -1);
        }
    }

    private void movieExperiment(int original) {
        int x = (original >>> 8) & 255, y = original & 255;
        require((original >>> 16) == 0x1009 && x >= 1 && x <= 13 && y >= 1 && y <= 7,
                "Нет исходной точки 16:9");
        int target = x <= 7 ? 0x10090A04 : 0x10090404;
        Experiment e = new Experiment();
        boolean restored = false;
        try {
            Fail failure = null;
            try {
                record(e, original, target);
            } catch (Fail interrupted) {
                if (!stopped || uncertain || !e.accepted || e.frameBroken || cancelled || expired) throw interrupted;
                // Only a synchronized, healthy transport can authorize a restore.
                // An incomplete frame or command poisons the relevant channel.
                failure = interrupted;
            }
            check();
            log.accept("5/5. Контроль после STOP и возврат точки");
            warmup();
            budget(5000);
            int back = Native.restoreAfterMovie();
            log.accept("RESTORE rc=" + back + " (0: уже на месте, 1: команда принята)");
            require(back == 0 || back == 1, "Возврат не разрешён или камера не ответила");
            warmup();
            budget(5000);
            int actual = Native.afReadPoint();
            restored = actual == original;
            log.accept(actual < 0 ? "AF_READ rc=" + actual : String.format(Locale.US,
                    "D17C после STOP=0x%08X, исходная=0x%08X", actual, original));
            require(restored, "Координаты не совпали");
            if (failure != null) throw failure;
            require(e.confirmed, "Перенос в REC не подтверждён. Повтора не будет.");
        } finally {
            if (e.attempted && !restored) log.accept(String.format(Locale.US,
                    "Проверьте точку AF вручную после отключения. Исходная (%d,%d).", x, y));
        }
    }

    private void observeMove(Experiment e) {
        e.last = e.movedAt;
        long first = -1;
        while (now() - e.movedAt < 3500) {
            check();
            int size = Native.testMovieFrame(e.jpeg);
            check();
            long t = now();
            e.maxGap = Math.max(e.maxGap, t - e.last);
            e.frameBroken = size < 0 || size > e.jpeg.length || (size > 0 && size < 4);
            require(!e.frameBroken,
                    "Ошибка кадра после переноса, переходим к STOP");
            require(t - e.last <= 750, "Поток замер после переноса, переходим к STOP");
            if (size == 0) continue;
            if (first < 0) first = t;
            e.last = t;
            e.frames++;
            e.after.add(e.jpeg, size, t - e.movedAt);
        }
        require(e.frames >= 5 && e.last - first >= 1500 && now() - e.last <= 400
                && now() - e.movedAt <= 4000, "Нет свежего потока для контрольного чтения");
    }

    private void record(Experiment e, int original, int target) {
        log.accept(String.format(Locale.US, "4/5. Один REC, только AF-S: D17C 0x%08X -> 0x%08X", original, target));
        check();
        log.accept(ReportHistory.ARM);
        try {
            synchronized (this) {
                check();
                require(now() - lastWarmFrame <= 500, "После сохранения журнала кадр устарел, START отменён");
                recordingPossible = true;
                uncertain = true;
                deadline = now() + 4500;
            }
        } catch (Fail cancelledBeforeStart) {
            log.accept(ReportHistory.SKIP);
            throw cancelledBeforeStart;
        }
        RecWindow window = null;
        long observedUntil = 0;
        try {
            long sent = now();
            int rc = Native.testMovieStart();
            if (rc != 0) {
                log.accept("START rc=" + rc + ", повторов не будет");
                throw new Fail();
            }
            long began = now();
            log.accept("START rc=0, " + (began - sent) + " мс. Камера записывает на карту.");
            budget(6200);
            window = new RecWindow(began);
            observeRecording(window, e);
            check();
            observedUntil = now();
            require(window.stable(observedUntil), "Кадр при REC устарел, переходим к STOP");
            budget(4000);
            long readStart = now();
            require(window.stable(readStart), "Кадр перед D212 устарел, переходим к STOP");
            int read = Native.testMovieRead(e.before);
            long readEnd = now();
            log.accept("REC D212 до rc=" + read + ", " + (readEnd - readStart) + " мс");
            require(read == 0, "Чтение не подтверждено");
            require(e.before[0] > 0 && e.before[1] == 0x8001,
                    "В записи не подтверждён AF-S (500A=8001). Без переноса, переходим к STOP.");
            require(e.before[2] == original && e.before[3] == 2 && e.before[4] == 0,
                    "Нет подтверждения исходной точки, D245=2 или свободного AF. Без переноса.");
            budget(4000);
            long moveStart = now();
            require(moveStart - readStart <= 400 && moveStart - window.last <= 400,
                    "Ответ или кадр устарел. Без переноса.");
            check();
            e.attempted = true;
            int move = Native.testMovieMove();
            e.movedAt = now();
            e.accepted = move == 0;
            log.accept("REC SET D17C rc=" + move + ", " + (e.movedAt - moveStart) + " мс");
            require(e.accepted, "Команда не подтверждена, повтора не будет");
            budget(5000);
            observeMove(e);
            budget(4000);
            long verifyAt = now();
            require(verifyAt - e.last <= 400, "Кадр перед проверкой устарел");
            int readBack = Native.testMovieRead(e.result);
            log.accept("REC D212 после rc=" + readBack + ", " + (now() - verifyAt) + " мс");
            e.confirmed = readBack == 0 && e.result[0] > 0 && e.result[2] == target;
            if (readBack != 0) throw new Fail();
        } finally {
            // No check() here: cancellation, read rejection and lost frames still need STOP.
            synchronized (this) { stopping = true; deadline = now() + 4500; }
            long stop = now();
            int result = Native.testMovieStop();
            uncertain = result != 0;
            stopped = !uncertain;
            synchronized (this) { recordingPossible = stopping = false; }
            log.accept("STOP rc=" + result + ", " + (now() - stop) + " мс");
            if (result == -4301) log.accept("STOP не отправлен. Проверьте запись на камере!");
            if (window != null) log.accept(window.summary(observedUntil == 0 ? stop : observedUntil));
            if (e.before[0] >= 0) fields("При REC до:", e.before);
            if (e.result[0] >= 0) fields("При REC после:", e.result);
            if (e.accepted) {
                log.accept("Цель при REC подтверждена: " + (e.confirmed ? "да" : "нет")
                        + "; JPEG после SET=" + e.frames + ", пауза max=" + e.maxGap + " мс");
                log.accept(e.baseline.summary("До SET от START:"));
                log.accept(e.after.summary("После SET от ответа:"));
                if (e.after.count() < 3) log.accept("Недостаточно замеров контраста после SET");
            }
            if (uncertain) throw new Fail();
        }
    }
}
