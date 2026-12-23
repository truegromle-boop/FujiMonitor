package com.fujimonitor.app;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** Private UTF-8 journal. All disk access is serialized on the history executor. */
final class ReportHistory {
    static final String TITLE = "Fuji AutoTest 0.5.2";
    static final String WARNING = "СТОП НЕ ПОДТВЕРЖДЁН";
    static final String ACK = "Владелец проверил камеру: запись остановлена.";
    static final String ARM = "REC: перед отправкой START";
    static final String SKIP = "REC: отменено до отправки START";
    private static final String HEADER = "Fuji AutoTest ";
    private static final int TAIL = 24 * 1024;
    // Even ASCII expanded to UTF-16 stays far below the shared Binder limit.
    private static final int PART = 64 * 1024;
    private final File file;
    private long length;
    private final StringBuilder pending = new StringBuilder();

    ReportHistory(File file) { this.file = file; }

    String load() throws IOException {
        // The previous version used AtomicFile at this same path.
        File backup = new File(file.getPath() + ".bak");
        if (backup.exists() && !backup.renameTo(file)) throw new IOException();
        if (!file.exists()) return "";
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            length = in.length();
            return tail(read(in, Math.max(0, length - 4L * TAIL), length));
        }
    }

    void clear() throws IOException {
        if (file.exists() && !file.delete()) throw new IOException();
        length = 0;
        pending.setLength(0);
    }

    static boolean checkpoint(String line) {
        return line.equals(ARM);
    }

    static String entry(String line) {
        return (line.startsWith(HEADER) ? "\n==============================\n" : "") + line + "\n";
    }

    static String tail(String value) {
        if (value.length() <= TAIL) return value;
        int start = value.length() - TAIL;
        if (Character.isLowSurrogate(value.charAt(start))) start++;
        return value.substring(start);
    }

    static String lastRun(String text) {
        return text.substring(Math.max(0, text.lastIndexOf(HEADER)));
    }

    static boolean danger(String run, boolean live) {
        if (run.endsWith(ACK + "\n")) return false;
        int stop = run.lastIndexOf("\nSTOP rc=");
        if (run.contains(WARNING) || (stop >= 0 && !run.startsWith("\nSTOP rc=0", stop))) return true;
        if (live && !run.contains("Итог:")) return false;
        int rec = Math.max(run.lastIndexOf(ARM), run.lastIndexOf("START rc="));
        return rec > Math.max(stop, run.lastIndexOf(SKIP))
                || (run.contains("Видеотест X-A5") && !run.contains("Итог:"));
    }

    // Keep failed writes in memory for export/retry. A partial write never becomes
    // the starting offset of the next append in this process.
    void append(String entry, boolean sync) throws IOException {
        pending.append(entry);
        byte[] bytes = pending.toString().getBytes(StandardCharsets.UTF_8);
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            if (out.length() < length) throw new IOException();
            out.seek(length);
            out.write(bytes);
            if (sync) out.getFD().sync();
        }
        length += bytes.length;
        pending.setLength(0);
    }

    int parts() {
        long total = length + pending.toString().getBytes(StandardCharsets.UTF_8).length;
        return (int) ((total + PART - 1) / PART);
    }

    String part(int index) throws IOException {
        long start = (long) index * PART, end = start + PART;
        String result = "";
        if (start < length) {
            try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
                result = read(in, start, Math.min(end, length));
            }
        }
        if (end > length && pending.length() > 0) {
            byte[] bytes = pending.toString().getBytes(StandardCharsets.UTF_8);
            int from = (int) Math.max(0, start - length), to = (int) Math.min(bytes.length, end - length);
            while (from < bytes.length && (bytes[from] & 0xc0) == 0x80) from++;
            while (to < bytes.length && (bytes[to] & 0xc0) == 0x80) to++;
            result += new String(bytes, from, to - from, StandardCharsets.UTF_8);
        }
        return result;
    }

    // Adjacent chunks share exactly the same boundary, including for 4-byte UTF-8.
    private String read(RandomAccessFile in, long start, long end) throws IOException {
        long from = boundary(in, start), to = boundary(in, end);
        byte[] bytes = new byte[(int) (to - from)];
        in.seek(from);
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private long boundary(RandomAccessFile in, long pos) throws IOException {
        in.seek(pos);
        while (pos < length && (in.readByte() & 0xc0) == 0x80) pos++;
        return pos;
    }
}
