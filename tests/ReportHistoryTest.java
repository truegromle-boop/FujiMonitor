package com.fujimonitor.app;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Host-only: run in a fresh temporary folder, never against a user's report. */
public class ReportHistoryTest {
    private static String all(ReportHistory history) throws IOException {
        StringBuilder content = new StringBuilder();
        for (int i = 0; i < history.parts(); ++i) content.append(history.part(i));
        return content.toString();
    }

    public static void main(String[] args) throws Exception {
        File f = new File(args[0], "history.txt");
        String old = "Fuji AutoTest 0.3.0 / Видеотест X-A5\nИтог: OK\n";
        Files.writeString(f.toPath(), old);
        ReportHistory h = new ReportHistory(f);
        String migrated = h.load();
        assert migrated.equals(old);
        String marker = ReportHistory.entry(ReportHistory.TITLE + " / Прогон 1");
        String legacy = "Fuji AutoTest 0.4.0 / Прогон 1\n4/5. Контроль REC\nSTART rc=0\n";
        assert ReportHistory.danger(ReportHistory.lastRun(legacy), false);
        assert !ReportHistory.danger(ReportHistory.lastRun(legacy + ReportHistory.entry(ReportHistory.ACK) + marker), false);
        String rec = ReportHistory.entry(ReportHistory.ARM);
        assert ReportHistory.checkpoint(ReportHistory.ARM);
        assert !ReportHistory.danger(rec + ReportHistory.SKIP, false);
        assert !ReportHistory.danger("4/5. Контроль REC", false);
        h.append(marker + rec, true);
        h = new ReportHistory(f);
        String last = ReportHistory.lastRun(h.load());
        assert ReportHistory.danger(last, false);
        assert !ReportHistory.danger(last, true);
        String failure = "START rc=0\nSTOP rc=-4301\nИтог: СТОП НЕ ПОДТВЕРЖДЁН\n";
        assert ReportHistory.danger(last + failure, true);
        assert !ReportHistory.danger(last + failure + ReportHistory.entry(ReportHistory.ACK), false);
        h.append(failure, true);
        String prefix = old + marker + rec + failure;
        String longText = "X".repeat(65535 - prefix.getBytes(StandardCharsets.UTF_8).length)
                + "📷Журнал".repeat(9000);
        String success = marker + rec + "START rc=0\nSTOP rc=0\nИтог: OK\n";
        assert !ReportHistory.danger(success + "Восстановление после STOP rc=1\n", false);
        assert ReportHistory.danger(marker + rec + "START rc=0\nВосстановление после STOP rc=0\n", false);
        h.append(longText, false);
        h.append(success, true);
        h = new ReportHistory(f);
        String tail = h.load();
        assert !ReportHistory.danger(ReportHistory.lastRun(tail), false);
        assert h.parts() > 2;
        assert all(h).equals(prefix + longText + success);
        assert tail.endsWith(success);
        h.clear();
        assert h.parts() == 0 && !f.exists();
        Files.createDirectory(f.toPath());
        try { h.append(longText, true); throw new AssertionError("Missing IO error"); }
        catch (IOException expected) { assert all(h).equals(longText); }
        Files.delete(f.toPath());
        h.append(success, true);
        assert all(h).equals(longText + success);
        h.clear();
        System.out.println("ReportHistory: migration, restart, incomplete REC, UTF-8 export, clear, IO recovery OK");
    }
}
