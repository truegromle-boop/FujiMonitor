package com.fujimonitor.app;

import android.graphics.Bitmap;
import java.util.Arrays;
import java.util.Locale;

/** Fixed regions, 500 ms buckets. Never keep JPEG data or log on the REC path. */
final class MovieSamples {
    private final int[] pixels = new int[64 * 64];
    private final double[] left = new double[10], right = new double[10];
    private final int[] samples = new int[10];
    private long last = -100;
    private int total, invalid;

    void clear() {
        Arrays.fill(left, 0);
        Arrays.fill(right, 0);
        Arrays.fill(samples, 0);
        last = -100;
        invalid = total = 0;
    }

    int count() { return total; }

    void add(byte[] jpeg, int length, long elapsed) {
        if (elapsed < 0 || elapsed >= 5000 || elapsed - last < 100) return;
        last = elapsed;
        Bitmap b = CameraChecks.decodeBounded(jpeg, length);
        if (b == null) { invalid++; return; }
        try {
            if (b.getWidth() != 640 || b.getHeight() != 480) { invalid++; return; }
            int bin = (int)(elapsed / 500);
            left[bin] += CameraChecks.contrast(b, 160, pixels);
            right[bin] += CameraChecks.contrast(b, 480, pixels);
            samples[bin]++;
            total++;
        } finally { b.recycle(); }
    }

    String summary(String prefix) {
        StringBuilder text = new StringBuilder(prefix).append(" контраст L/R, кадров=").append(total)
                .append(", ошибок=").append(invalid).append("; интервалы по 500 мс:");
        for (int i = 0; i < samples.length; i++) {
            int n = samples[i];
            if (n != 0) text.append(String.format(Locale.US, " %d:%.2f/%.2f(%d)",
                    i * 500, left[i] / n, right[i] / n, n));
        }
        return text.toString();
    }
}
