package com.fujimonitor.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.Paint;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Records the 640x480 liveview stream into a silent H.264 MP4 on the phone.
 *
 * API contract:
 *  - start(): non-blocking, starts worker thread, callbacks are posted to main thread
 *  - offerFrame(source, timestampUs): called from reader thread; non-blocking, samples <=30 fps,
 *    copies the bitmap; source stays owned by the caller
 *  - stop(): request finalize; onSaved or onError is delivered later
 *  - discard(): best-effort cancel without callbacks
 *  - waitFinished(timeoutMs): block calling thread until worker exits, true if finished
 *  - onSaved/onError are posted before the worker marks itself finished
 *
 * onSaved location:
 *  - API 29+: MediaStore content URI string (Movies/FujiMonitor/...) on success; if publishing
 *    fails, the absolute path of the kept temp file;
 *  - API < 29: absolute path of the MP4 file in getExternalFilesDir(DIRECTORY_MOVIES).
 */
public final class PhoneRecorder {

    public interface Callback {
        void onStarted(int width, int height);
        void onSaved(String location, long sizeBytes, long durationMs, int frames);
        void onError(String message);
    }

    private static final String TAG = "FujiMonitorRec";
    private static final String MIME_TYPE = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int BIT_RATE = 2_500_000;
    private static final int FRAME_RATE = 30;
    private static final int I_FRAME_INTERVAL_SEC = 1;
    private static final long MIN_FRAME_INTERVAL_US = 30_000L; // <= ~33 fps sampling
    private static final int QUEUE_CAPACITY = 3;
    private static final long DEQUEUE_TIMEOUT_US = 10_000L;
    private static final long POLL_WAIT_MS = 40L;
    private static final long INPUT_BUFFER_TIMEOUT_MS = 2_000L;
    private static final long EOS_INPUT_TIMEOUT_MS = 2_000L;
    private static final long EOS_DRAIN_TIMEOUT_MS = 3_000L;
    private static final String ALBUM_DIR = "FujiMonitor";
    private static final String ZERO_FRAMES_MESSAGE = "Не записано ни одного кадра";

    private static final class Frame {
        final Bitmap bitmap;
        final long timestampUs;

        Frame(Bitmap bitmap, long timestampUs) {
            this.bitmap = bitmap;
            this.timestampUs = timestampUs;
        }
    }

    /** Internal control-flow exception: abort silently without callbacks. */
    private static final class CancelledException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        CancelledException() {
            super("cancelled");
        }
    }

    private static final class PublishResult {
        final String location;
        final Uri uri; // MediaStore URI, or null when the temp file path is returned

        PublishResult(String location, Uri uri) {
            this.location = location;
            this.uri = uri;
        }
    }

    // ------------------------------------------------------------------
    // Shared state (touched from caller threads and the worker)
    // ------------------------------------------------------------------
    private final Context appContext;
    private final Callback callback;
    private final Handler mainHandler;

    private final ArrayBlockingQueue<Frame> frameQueue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final Object stateLock = new Object();
    private final Object queueLock = new Object();
    private final Object sampleLock = new Object();
    private final Object fileLock = new Object();

    private final AtomicBoolean startedPosted = new AtomicBoolean(false);
    private final AtomicBoolean terminalPosted = new AtomicBoolean(false);
    private final AtomicInteger droppedFrames = new AtomicInteger(0);

    private volatile boolean started = false;
    private volatile boolean accepting = false;
    private volatile boolean stopRequested = false;
    private volatile boolean cancelled = false;
    private volatile boolean savedDone = false;
    private volatile Thread worker;

    private long lastSampledTsUs = Long.MIN_VALUE; // guarded by sampleLock
    private File tempFile = null;                  // guarded by fileLock

    // ------------------------------------------------------------------
    // Worker-thread-only state
    // ------------------------------------------------------------------
    private MediaCodec encoder;
    private MediaMuxer muxer;
    private int trackIndex = -1;
    private boolean muxerStarted = false;
    private int outWidth;
    private int outHeight;
    private int[] pixels;
    private byte[] yRow;
    private byte[] uRow;
    private byte[] vRow;
    private Bitmap scaledBitmap;
    private Canvas scaledCanvas;
    private Paint scalePaint;
    private Rect srcRect;
    private Rect dstRect;
    private MediaCodec.BufferInfo bufferInfo;
    private long firstTimestampUs = 0L;
    private long lastPtsUs = 0L;
    private int framesFed = 0;
    private int samplesWritten = 0;
    private boolean firstFrameSeen = false;

    public PhoneRecorder(Context context, Callback callback) {
        Context ctx = context;
        if (ctx != null) {
            try {
                Context app = ctx.getApplicationContext();
                if (app != null) ctx = app;
            } catch (Throwable ignored) {
                // fall back to the context we were given
            }
        }
        this.appContext = ctx;
        this.callback = callback;
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /** Non-blocking: launches the encoder worker thread. Repeated calls are ignored. */
    public void start() {
        synchronized (stateLock) {
            if (started || cancelled) return;
            started = true;
            stopRequested = false;
            accepting = true;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    runWorker();
                }
            }, "fuji-phone-recorder");
            t.setDaemon(true);
            worker = t;
            t.start();
        }
    }

    /**
     * Called from the reader thread for every decoded liveview frame. Non-blocking:
     * enforces >=30 ms spacing by timestampUs, copies the bitmap as ARGB_8888 and
     * offers it to a 3-slot queue (dropping and recycling the oldest frame when full).
     * The source bitmap is never modified or recycled.
     */
    public void offerFrame(Bitmap source, long timestampUs) {
        if (source == null || !accepting || stopRequested || cancelled) return;
        final int sw;
        final int sh;
        try {
            if (source.isRecycled()) return;
            sw = source.getWidth();
            sh = source.getHeight();
        } catch (Throwable t) {
            return;
        }
        if (sw <= 0 || sh <= 0) return;

        synchronized (sampleLock) {
            if (!accepting || stopRequested || cancelled) return;
            if (lastSampledTsUs != Long.MIN_VALUE) {
                long dt = timestampUs - lastSampledTsUs;
                if (dt < MIN_FRAME_INTERVAL_US) return;
            }
            Bitmap copy;
            try {
                copy = source.copy(Bitmap.Config.ARGB_8888, false);
            } catch (Throwable t) {
                log("offerFrame: bitmap copy failed: " + shortError(t));
                return;
            }
            if (copy == null) return;
            lastSampledTsUs = timestampUs;

            Frame frame = new Frame(copy, timestampUs);
            synchronized (queueLock) {
                if (!accepting || cancelled) {
                    recycleQuietly(copy);
                    return;
                }
                boolean added = frameQueue.offer(frame);
                if (!added) {
                    // Queue is full: drop the oldest frame and recycle it.
                    Frame dropped = frameQueue.poll();
                    if (dropped != null) {
                        recycleQuietly(dropped.bitmap);
                        droppedFrames.incrementAndGet();
                    }
                    added = frameQueue.offer(frame);
                }
                if (!added) recycleQuietly(copy);
            }
        }
    }

    /** Idempotent, non-blocking: asks the worker to drain queued frames and finalize the MP4. */
    public void stop() {
        stopRequested = true;
        accepting = false;
    }

    /** Cancels the recording without delivering onSaved/onError. Best effort, non-blocking. */
    public void discard() {
        cancelled = true;
        stopRequested = true;
        accepting = false;
        clearQueue();
        Thread w = worker;
        if (w != null) {
            w.interrupt();
        }
        if (w == null || !w.isAlive()) {
            deleteTempIfNotSaved();
        }
    }

    /** Waits up to timeoutMs for the worker to terminate; true if it is no longer alive. */
    public boolean waitFinished(long timeoutMs) {
        Thread w = worker;
        if (w == null) return true;
        if (w == Thread.currentThread()) return false;
        try {
            if (timeoutMs > 0L) w.join(timeoutMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return !w.isAlive();
    }

    /** True while the worker thread is alive (including finalization/publishing). */
    public boolean isRunning() {
        Thread w = worker;
        return w != null && w.isAlive();
    }

    /** Available bytes on the app's external files storage (0 if unknown). */
    public static long freeBytes(Context context) {
        try {
            File dir = null;
            if (context != null) {
                dir = context.getExternalFilesDir(null);
            }
            if (dir == null) dir = Environment.getExternalStorageDirectory();
            if (dir == null) return 0L;
            StatFs stat = new StatFs(dir.getAbsolutePath());
            long avail = stat.getAvailableBytes();
            return avail > 0L ? avail : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    // ------------------------------------------------------------------
    // Worker
    // ------------------------------------------------------------------

    private void runWorker() {
        boolean success = false;
        String errorMessage = null;
        String savedLocation = null;
        long savedSizeBytes = 0L;
        long savedDurationMs = 0L;
        int savedFrames = 0;
        Uri publishedUri = null;

        try {
            while (!cancelled) {
                Frame frame = null;
                try {
                    frame = frameQueue.poll(POLL_WAIT_MS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    // Only discard() interrupts; flags are re-checked below.
                }
                if (frame == null) {
                    if (stopRequested || cancelled) break;
                    continue;
                }
                try {
                    if (cancelled) break;
                    if (encoder == null) {
                        setupEncoder(frame.bitmap);
                    }
                    if (!firstFrameSeen) {
                        firstFrameSeen = true;
                        firstTimestampUs = frame.timestampUs;
                    }
                    long ptsUs = frame.timestampUs - firstTimestampUs;
                    if (ptsUs < 0L) ptsUs = 0L;
                    if (framesFed > 0 && ptsUs <= lastPtsUs) ptsUs = lastPtsUs + 1L;
                    encodeFrame(frame.bitmap, ptsUs);
                    lastPtsUs = ptsUs;
                    framesFed++;
                } finally {
                    recycleQuietly(frame.bitmap);
                }
            }
            if (cancelled) return;
            if (framesFed == 0) {
                errorMessage = ZERO_FRAMES_MESSAGE;
                return;
            }

            finishEncoder();
            checkCancelled();
            stopCodecAndMuxer();
            checkCancelled();

            File tmp = getTempFile();
            if (tmp == null || !tmp.exists()) {
                throw new IOException("Временный файл записи не найден");
            }
            long sizeBytes = tmp.length();
            PublishResult pr = publishFile(tmp);
            publishedUri = pr.uri;
            checkCancelled();
            if (pr.uri != null) {
                // Published to MediaStore: the temp copy is no longer needed.
                deleteFileQuietly(tmp);
                synchronized (fileLock) {
                    if (tempFile == tmp) tempFile = null;
                }
            }
            savedLocation = pr.location;
            savedSizeBytes = sizeBytes;
            savedDurationMs = framesFed > 1 ? Math.round(lastPtsUs / 1000.0) : 0L;
            savedFrames = framesFed;
            success = true;
            log(String.format(Locale.US,
                    "saved: %s, %d bytes, %.1f s, %d frames, dropped=%d, samples=%d",
                    savedLocation, sizeBytes, savedDurationMs / 1000.0, framesFed,
                    droppedFrames.get(), samplesWritten));
        } catch (CancelledException ce) {
            // discard(): silent cleanup, no callbacks.
        } catch (Throwable t) {
            if (!cancelled) {
                if (t instanceof IOException && t.getMessage() != null && !t.getMessage().trim().isEmpty()) {
                    errorMessage = t.getMessage();
                } else {
                    errorMessage = shortError(t);
                }
                log("error: " + errorMessage + " (" + t.getClass().getSimpleName() + ")");
            }
        } finally {
            accepting = false;
            releaseAllQuietly();
            clearQueue();

            File toDelete = null;
            synchronized (fileLock) {
                if (success && !cancelled) {
                    savedDone = true;
                } else if (!savedDone && tempFile != null) {
                    toDelete = tempFile;
                    tempFile = null;
                }
            }
            if (toDelete != null) deleteFileQuietly(toDelete);

            if (publishedUri != null && (cancelled || !success)) {
                deleteMediaStoreUri(publishedUri);
            }

            // Terminal callback is posted before run() returns, i.e. before the thread
            // becomes "not alive", so callers of waitFinished() see it already queued.
            if (success && !cancelled) {
                postSaved(savedLocation, savedSizeBytes, savedDurationMs, savedFrames);
            } else if (errorMessage != null && !cancelled) {
                postError(errorMessage);
            }
        }
    }

    // ------------------------------------------------------------------
    // Encoder setup / feeding / draining
    // ------------------------------------------------------------------

    private void setupEncoder(Bitmap first) throws IOException {
        int w = first.getWidth() & ~1;
        int h = first.getHeight() & ~1;
        if (w < 2) w = 2;
        if (h < 2) h = 2;
        outWidth = w;
        outHeight = h;

        MediaFormat format = MediaFormat.createVideoFormat(MIME_TYPE, w, h);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SEC);

        MediaCodec codec = null;
        try {
            codec = MediaCodec.createEncoderByType(MIME_TYPE);
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
        } catch (Throwable t) {
            if (codec != null) {
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
            }
            throw new IOException("Кодек H.264 не принял формат " + w + "x" + h + ": " + shortError(t));
        }
        encoder = codec;

        File tmp;
        try {
            tmp = createTempFile();
            synchronized (fileLock) {
                tempFile = tmp;
            }
            muxer = new MediaMuxer(tmp.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        } catch (Throwable t) {
            throw new IOException("Не удалось создать MP4-файл: " + shortError(t));
        }

        pixels = new int[w * h];
        yRow = new byte[w];
        int cw = (w + 1) / 2;
        uRow = new byte[cw];
        vRow = new byte[cw];
        bufferInfo = new MediaCodec.BufferInfo();
        scalePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        srcRect = new Rect();
        dstRect = new Rect(0, 0, w, h);

        log("encoder started: " + w + "x" + h + ", temp=" + tmp.getAbsolutePath());
        if (startedPosted.compareAndSet(false, true)) {
            postStarted(w, h);
        }
    }

    private void encodeFrame(Bitmap frameBitmap, long ptsUs) throws IOException {
        checkCancelled();
        Bitmap bmp = prepareBitmap(frameBitmap);
        drainEncoder(false);
        checkCancelled();

        long deadline = SystemClock.elapsedRealtime() + INPUT_BUFFER_TIMEOUT_MS;
        int inIndex = -1;
        while (inIndex < 0) {
            checkCancelled();
            inIndex = encoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US);
            if (inIndex < 0) {
                drainEncoder(false);
                if (SystemClock.elapsedRealtime() > deadline) {
                    throw new IOException("Энкодер не выдал входной буфер за "
                            + INPUT_BUFFER_TIMEOUT_MS + " мс");
                }
            }
        }

        // The raw ByteBuffer's capacity covers all YUV planes (including stride padding);
        // queueInputBuffer's size argument sets the valid range of the input buffer, so
        // pass the full capacity rather than width*height*3/2 (which can truncate when
        // the codec uses padded row/slice strides).
        int inputSize = 0;
        try {
            ByteBuffer raw = encoder.getInputBuffer(inIndex);
            if (raw != null) inputSize = raw.capacity();
        } catch (Throwable t) {
            log("getInputBuffer: " + shortError(t));
        }

        Image image = encoder.getInputImage(inIndex);
        if (image == null) {
            throw new IOException("MediaCodec не предоставил входной Image (getInputImage == null)");
        }
        if (image.getFormat() != ImageFormat.YUV_420_888) {
            throw new IOException("Неожиданный формат входа кодека: " + image.getFormat());
        }
        if (inputSize <= 0) {
            inputSize = outWidth * outHeight * 3 / 2;
        }
        fillYuvImage(image, bmp);
        encoder.queueInputBuffer(inIndex, 0, inputSize, ptsUs, 0);
    }

    private Bitmap prepareBitmap(Bitmap src) {
        if (src.getWidth() == outWidth && src.getHeight() == outHeight) return src;
        if (scaledBitmap == null) {
            scaledBitmap = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888);
            scaledCanvas = new Canvas(scaledBitmap);
        }
        srcRect.set(0, 0, src.getWidth(), src.getHeight());
        scaledCanvas.drawBitmap(src, srcRect, dstRect, scalePaint);
        return scaledBitmap;
    }

    /**
     * Converts the ARGB_8888 bitmap to YUV420 (BT.601 limited range) and writes it straight
     * into the codec's input Image, honoring each plane's rowStride and pixelStride. Works
     * for both planar (pixelStride 1) and semi-planar (pixelStride 2, NV12/NV21) layouts.
     */
    private void fillYuvImage(Image image, Bitmap bmp) throws IOException {
        final int w = outWidth;
        final int h = outHeight;
        final int cw = w / 2;
        final int ch = h / 2;
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length < 3
                || planes[0] == null || planes[1] == null || planes[2] == null) {
            throw new IOException("Кодек вернул неполный набор YUV-плоскостей");
        }
        ByteBuffer yBuf = planes[0].getBuffer();
        ByteBuffer uBuf = planes[1].getBuffer();
        ByteBuffer vBuf = planes[2].getBuffer();
        if (yBuf == null || uBuf == null || vBuf == null) {
            throw new IOException("Кодек вернул пустые YUV-буферы");
        }
        final int yRowStride = planes[0].getRowStride();
        final int yPixStride = planes[0].getPixelStride();
        final int uRowStride = planes[1].getRowStride();
        final int uPixStride = planes[1].getPixelStride();
        final int vRowStride = planes[2].getRowStride();
        final int vPixStride = planes[2].getPixelStride();

        validatePlane("Y", yBuf, yRowStride, yPixStride, h, w);
        validatePlane("U", uBuf, uRowStride, uPixStride, ch, cw);
        validatePlane("V", vBuf, vRowStride, vPixStride, ch, cw);

        final int[] px = pixels;
        final byte[] yr = yRow;

        // Luma
        if (yPixStride == 1) {
            for (int row = 0; row < h; row++) {
                int base = row * w;
                for (int x = 0; x < w; x++) {
                    int p = px[base + x];
                    int r = (p >> 16) & 0xFF;
                    int g = (p >> 8) & 0xFF;
                    int b = p & 0xFF;
                    yr[x] = (byte) (((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
                }
                yBuf.position(row * yRowStride);
                yBuf.put(yr, 0, w);
            }
        } else {
            for (int row = 0; row < h; row++) {
                int base = row * w;
                int rowOff = row * yRowStride;
                for (int x = 0; x < w; x++) {
                    int p = px[base + x];
                    int r = (p >> 16) & 0xFF;
                    int g = (p >> 8) & 0xFF;
                    int b = p & 0xFF;
                    yBuf.put(rowOff + x * yPixStride,
                            (byte) (((66 * r + 129 * g + 25 * b + 128) >> 8) + 16));
                }
            }
        }

        // Chroma: average each 2x2 block of RGB, then convert.
        final byte[] ur = uRow;
        final byte[] vr = vRow;
        final boolean planarU = (uPixStride == 1);
        final boolean planarV = (vPixStride == 1);
        for (int ry = 0; ry < ch; ry++) {
            int r0 = (ry * 2) * w;
            int r1 = r0 + w;
            for (int cx = 0; cx < cw; cx++) {
                int c0 = cx * 2;
                int c1 = c0 + 1;
                int p00 = px[r0 + c0];
                int p01 = px[r0 + c1];
                int p10 = px[r1 + c0];
                int p11 = px[r1 + c1];
                int r = (((p00 >> 16) & 0xFF) + ((p01 >> 16) & 0xFF)
                        + ((p10 >> 16) & 0xFF) + ((p11 >> 16) & 0xFF) + 2) >> 2;
                int g = (((p00 >> 8) & 0xFF) + ((p01 >> 8) & 0xFF)
                        + ((p10 >> 8) & 0xFF) + ((p11 >> 8) & 0xFF) + 2) >> 2;
                int b = ((p00 & 0xFF) + (p01 & 0xFF) + (p10 & 0xFF) + (p11 & 0xFF) + 2) >> 2;
                ur[cx] = (byte) (((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128);
                vr[cx] = (byte) (((112 * r - 94 * g - 18 * b + 128) >> 8) + 128);
            }
            if (planarU) {
                uBuf.position(ry * uRowStride);
                uBuf.put(ur, 0, cw);
            } else {
                int off = ry * uRowStride;
                for (int x = 0; x < cw; x++) {
                    uBuf.put(off + x * uPixStride, ur[x]);
                }
            }
            if (planarV) {
                vBuf.position(ry * vRowStride);
                vBuf.put(vr, 0, cw);
            } else {
                int off = ry * vRowStride;
                for (int x = 0; x < cw; x++) {
                    vBuf.put(off + x * vPixStride, vr[x]);
                }
            }
        }
    }

    private static void validatePlane(String name, ByteBuffer buf, int rowStride, int pixStride,
                                      int rows, int cols) throws IOException {
        if (rowStride <= 0 || pixStride <= 0) {
            throw new IOException("Некорректные strides плоскости " + name
                    + ": row=" + rowStride + ", pixel=" + pixStride);
        }
        long minRow = (long) (cols - 1) * pixStride + 1;
        if (rowStride < minRow) {
            throw new IOException("Мало места в строке плоскости " + name
                    + ": rowStride=" + rowStride + ", нужно " + minRow);
        }
        long last = (long) (rows - 1) * rowStride + (long) (cols - 1) * pixStride;
        if (last < 0 || last >= buf.limit()) {
            throw new IOException("Плоскость " + name + " не помещается в буфер ("
                    + last + " >= " + buf.limit() + ")");
        }
    }

    @SuppressWarnings("deprecation")
    private void drainEncoder(boolean waitForEos) throws IOException {
        if (encoder == null) return;
        final long deadline = waitForEos
                ? SystemClock.elapsedRealtime() + EOS_DRAIN_TIMEOUT_MS : 0L;
        while (true) {
            if (cancelled) throw new CancelledException();
            int outIndex;
            try {
                outIndex = encoder.dequeueOutputBuffer(bufferInfo, waitForEos ? DEQUEUE_TIMEOUT_US : 0L);
            } catch (Throwable t) {
                throw new IOException("Ошибка энкодера: " + shortError(t));
            }
            if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!waitForEos) return;
                if (SystemClock.elapsedRealtime() >= deadline) {
                    throw new IOException("Энкодер не завершил поток за "
                            + EOS_DRAIN_TIMEOUT_MS + " мс");
                }
                continue;
            }
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxerStarted) {
                    throw new IOException("Формат выхода энкодера изменился повторно");
                }
                MediaFormat outFormat;
                try {
                    outFormat = encoder.getOutputFormat();
                    trackIndex = muxer.addTrack(outFormat);
                    muxer.start();
                } catch (Throwable t) {
                    throw new IOException("Не удалось запустить MediaMuxer: " + shortError(t));
                }
                muxerStarted = true;
                log("muxer started: " + outFormat);
                continue;
            }
            if (outIndex == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                continue;
            }
            if (outIndex < 0) {
                if (!waitForEos) return;
                continue;
            }

            boolean eos = false;
            try {
                if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    // Codec config (SPS/PPS) is already in the output format for MediaMuxer.
                    bufferInfo.size = 0;
                }
                if (bufferInfo.size > 0) {
                    if (!muxerStarted) {
                        throw new IOException("Видеоданные пришли до готовности формата muxer");
                    }
                    ByteBuffer outBuf = encoder.getOutputBuffer(outIndex);
                    if (outBuf == null) {
                        throw new IOException("Энкодер вернул пустой выходной буфер");
                    }
                    outBuf.position(bufferInfo.offset);
                    outBuf.limit(bufferInfo.offset + bufferInfo.size);
                    muxer.writeSampleData(trackIndex, outBuf, bufferInfo);
                    samplesWritten++;
                }
                eos = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            } catch (IOException ioe) {
                try {
                    encoder.releaseOutputBuffer(outIndex, false);
                } catch (Throwable ignored) {
                }
                throw ioe;
            } catch (Throwable t) {
                try {
                    encoder.releaseOutputBuffer(outIndex, false);
                } catch (Throwable ignored) {
                }
                throw new IOException("Ошибка записи видео: " + shortError(t));
            }
            encoder.releaseOutputBuffer(outIndex, false);
            if (eos) return;
        }
    }

    private void finishEncoder() throws IOException {
        if (encoder == null) return;
        checkCancelled();
        long deadline = SystemClock.elapsedRealtime() + EOS_INPUT_TIMEOUT_MS;
        int inIndex = -1;
        while (inIndex < 0) {
            checkCancelled();
            drainEncoder(false);
            inIndex = encoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US);
            if (inIndex < 0 && SystemClock.elapsedRealtime() > deadline) {
                throw new IOException("Энкодер не принял сигнал конца потока (EOS)");
            }
        }
        encoder.queueInputBuffer(inIndex, 0, 0, lastPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        drainEncoder(true);
        if (!muxerStarted || samplesWritten <= 0) {
            throw new IOException("Энкодер H.264 не выдал видеоданных");
        }
    }

    private void stopCodecAndMuxer() throws IOException {
        MediaCodec c = encoder;
        encoder = null;
        if (c != null) {
            try {
                c.stop();
            } catch (Throwable t) {
                log("codec.stop: " + shortError(t));
            }
            try {
                c.release();
            } catch (Throwable t) {
                log("codec.release: " + shortError(t));
            }
        }
        MediaMuxer m = muxer;
        muxer = null;
        if (m != null) {
            Throwable stopErr = null;
            try {
                if (muxerStarted) m.stop();
            } catch (Throwable t) {
                stopErr = t;
            }
            try {
                m.release();
            } catch (Throwable t) {
                if (stopErr == null) stopErr = t;
            }
            if (stopErr != null) {
                throw new IOException("Не удалось завершить MP4: " + shortError(stopErr));
            }
        }
        muxerStarted = false;
        trackIndex = -1;
    }

    /** Best-effort release of everything still open (worker thread). */
    private void releaseAllQuietly() {
        MediaCodec c = encoder;
        encoder = null;
        if (c != null) {
            try {
                c.stop();
            } catch (Throwable ignored) {
            }
            try {
                c.release();
            } catch (Throwable ignored) {
            }
        }
        MediaMuxer m = muxer;
        muxer = null;
        if (m != null) {
            try {
                m.release();
            } catch (Throwable ignored) {
            }
        }
        muxerStarted = false;
        trackIndex = -1;
        if (scaledBitmap != null) {
            recycleQuietly(scaledBitmap);
            scaledBitmap = null;
        }
        scaledCanvas = null;
        pixels = null;
        yRow = null;
        uRow = null;
        vRow = null;
        bufferInfo = null;
        scalePaint = null;
        srcRect = null;
        dstRect = null;
    }

    // ------------------------------------------------------------------
    // File creation and publishing
    // ------------------------------------------------------------------

    private File createTempFile() throws IOException {
        if (appContext == null) throw new IOException("Нет контекста приложения");
        File dir = appContext.getExternalFilesDir(Environment.DIRECTORY_MOVIES);
        if (dir == null) dir = new File(appContext.getFilesDir(), ALBUM_DIR);
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw new IOException("Не удалось создать папку " + dir.getAbsolutePath());
        }
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String base = "FujiMonitor_" + stamp;
        File f = new File(dir, base + ".mp4");
        int attempt = 1;
        while (f.exists()) {
            f = new File(dir, base + "_" + attempt + ".mp4");
            attempt++;
            if (attempt > 1000) {
                throw new IOException("Не удалось подобрать имя файла записи");
            }
        }
        return f;
    }

    /**
     * Publishes the temp MP4. On API 29+ inserts into MediaStore (Movies/FujiMonitor);
     * if any step fails the inserted row is removed and the temp file path is returned
     * so the recording is not lost. On API < 29 the temp path is returned as-is.
     */
    private PublishResult publishFile(File tmp) throws IOException {
        if (tmp == null || !tmp.exists()) {
            throw new IOException("Временный файл записи не найден");
        }
        if (appContext == null || Build.VERSION.SDK_INT < 29) {
            return new PublishResult(tmp.getAbsolutePath(), null);
        }
        Uri uri = null;
        try {
            ContentResolver resolver = appContext.getContentResolver();
            if (resolver == null) throw new IOException("ContentResolver недоступен");
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, tmp.getName());
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + "/" + ALBUM_DIR);
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
            uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("MediaStore не создал запись");

            try (InputStream in = new FileInputStream(tmp);
                 OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IOException("MediaStore не открыл поток для записи");
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelled) throw new CancelledException();
                    out.write(buf, 0, n);
                }
                out.flush();
            }

            ContentValues done = new ContentValues();
            done.put(MediaStore.Video.Media.IS_PENDING, 0);
            int updated = resolver.update(uri, done, null, null);
            if (updated <= 0) {
                throw new IOException("MediaStore не подтвердил сохранение файла");
            }
            if (cancelled) throw new CancelledException();
            return new PublishResult(uri.toString(), uri);
        } catch (CancelledException ce) {
            deleteMediaStoreUri(uri);
            throw ce;
        } catch (Throwable t) {
            deleteMediaStoreUri(uri);
            log("publish failed, keeping temp file: " + shortError(t));
            return new PublishResult(tmp.getAbsolutePath(), null);
        }
    }

    private void deleteMediaStoreUri(Uri uri) {
        if (uri == null || appContext == null) return;
        try {
            ContentResolver r = appContext.getContentResolver();
            if (r != null) r.delete(uri, null, null);
        } catch (Throwable t) {
            log("MediaStore delete failed: " + shortError(t));
        }
    }

    private File getTempFile() {
        synchronized (fileLock) {
            return tempFile;
        }
    }

    private void deleteTempIfNotSaved() {
        File f = null;
        synchronized (fileLock) {
            if (!savedDone && tempFile != null) {
                f = tempFile;
                tempFile = null;
            }
        }
        if (f != null) deleteFileQuietly(f);
    }

    private void clearQueue() {
        List<Frame> drained = new ArrayList<>();
        synchronized (queueLock) {
            frameQueue.drainTo(drained);
        }
        for (int i = 0; i < drained.size(); i++) {
            Frame f = drained.get(i);
            if (f != null) recycleQuietly(f.bitmap);
        }
    }

    private static void deleteFileQuietly(File f) {
        if (f == null) return;
        try {
            if (f.exists() && !f.delete()) {
                log("could not delete temp file: " + f.getAbsolutePath());
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // Callbacks (always posted to the main looper)
    // ------------------------------------------------------------------

    private void postStarted(final int w, final int h) {
        final Callback cb = callback;
        if (cb == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (cancelled) return;
                try {
                    cb.onStarted(w, h);
                } catch (Throwable t) {
                    log("onStarted callback threw: " + shortError(t));
                }
            }
        });
    }

    private void postSaved(final String location, final long sizeBytes,
                           final long durationMs, final int frames) {
        if (cancelled) return;
        if (!terminalPosted.compareAndSet(false, true)) return;
        final Callback cb = callback;
        if (cb == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (cancelled) return;
                try {
                    cb.onSaved(location, sizeBytes, durationMs, frames);
                } catch (Throwable t) {
                    log("onSaved callback threw: " + shortError(t));
                }
            }
        });
    }

    private void postError(final String message) {
        if (cancelled) return;
        if (!terminalPosted.compareAndSet(false, true)) return;
        final Callback cb = callback;
        if (cb == null) return;
        final String msg = (message == null || message.trim().isEmpty())
                ? "Ошибка записи видео" : message;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (cancelled) return;
                try {
                    cb.onError(msg);
                } catch (Throwable t) {
                    log("onError callback threw: " + shortError(t));
                }
            }
        });
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private void checkCancelled() {
        if (cancelled) throw new CancelledException();
    }

    private static void recycleQuietly(Bitmap b) {
        if (b == null) return;
        try {
            if (!b.isRecycled()) b.recycle();
        } catch (Throwable ignored) {
        }
    }

    private static String shortError(Throwable t) {
        if (t == null) return "неизвестная ошибка";
        String m = t.getMessage();
        if (m != null && !m.trim().isEmpty()) return m;
        return t.getClass().getSimpleName();
    }

    private static void log(String msg) {
        try {
            Log.d(TAG, msg);
        } catch (Throwable ignored) {
        }
        try {
            Native.nativeLog("rec: " + msg);
        } catch (Throwable ignored) {
        }
    }
}
