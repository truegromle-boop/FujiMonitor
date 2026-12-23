package com.fujimonitor.app;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Fuji Monitor v0.2.2 - experimental Wi-Fi liveview monitor for Fujifilm X-A5.
 * Android 8+ (tested target: Xiaomi 13 Pro, Android 13 / MIUI 14).
 *
 * v0.2.2 "camera HUD": edge-to-edge Live View fills the whole screen (immersive, under the
 * cutout) and is cropped to fill by default at 1x. All controls are bare glyphs drawn by
 * HudView directly over the frame (dark halo, no plates/tiles/rails) and all are reachable
 * with a single tap; feedback is short OSD text. Start screen and dialogs use the flat
 * dark camera-menu language. All v0.2.0/v0.2.1 protocol, cleanup, process-guard and
 * PhoneRecorder safety logic is unchanged.
 */
public class MainActivity extends Activity {

    private static final String CLIENT_NAME = "FujiMonitor";
    static final String APP_VERSION = "0.3.3";
    private static final String CAMERA_IP = "192.168.0.1";
    private static final int REQ_LOCATION_FOR_SSID = 1001;

    // Process-wide session guards shared by every MainActivity instance in this process.
    // processSessionBusy: true while a session lifecycle is unfinished, from the start of
    // startConnect() (set on main before runBg) until teardown has safely closed the native
    // session (or a failed connect finished). A new Activity instance must not call
    // Native.connect() while it is true.
    // processPoisoned: true after cleanup found the reader thread still alive (disconnect was
    // skipped to avoid freeing the native runtime under readFrame()). Stays true until the
    // process is restarted; no further Native.connect() is allowed.
    private static volatile boolean processSessionBusy = false;
    private static volatile boolean processPoisoned = false;

    private static final int TAB_PHOTO = 0;
    private static final int TAB_VIDEO = 1;

    private static final int[] TIMER_OPTIONS = {0, 2, 5, 10};

    private static final String[] GRID_OSD = {
            "СЕТКА ВЫКЛ", "СЕТКА 3×3", "СЕТКА ЗОЛОТОЕ СЕЧЕНИЕ", "СЕТКА ЦЕНТР"
    };

    // Index 0 = guide off; the rest are aspect ratios per tab.
    private static final String[] PHOTO_GUIDE_LABELS = {"Выкл", "3:2", "16:9", "1:1", "4:5"};
    private static final float[] PHOTO_GUIDE_RATIOS = {0f, 3f / 2f, 16f / 9f, 1f, 4f / 5f};
    private static final String[] VIDEO_GUIDE_LABELS = {"Выкл", "16:9", "2.39:1", "1:1", "9:16"};
    private static final float[] VIDEO_GUIDE_RATIOS = {0f, 16f / 9f, 2.39f, 1f, 9f / 16f};

    private static final long PHONE_MIN_FREE_BYTES = 300L * 1024L * 1024L;
    private static final int RC_MOVIE_BUSY_1 = 0xA00;
    private static final int RC_MOVIE_BUSY_2 = 0x2019;
    private static final long MOVIE_START_RETRY_DELAY_MS = 700L;

    // Connection status kinds (setConnectStatus)
    private static final int CONNECT_MUTED = 0;
    private static final int CONNECT_INFO = 1;
    private static final int CONNECT_OK = 2;
    private static final int CONNECT_ERR = 3;

    // OSD colours (DESIGN-v0.2.2 section 6)
    private static final int OSD_WHITE = 0xFFFFFFFF;
    private static final int OSD_AMBER = 0xFFFFD27A;
    private static final int OSD_ERROR = 0xFFFF6B6B;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private FrameLayout root;

    // Connection / session state (mutated on the main thread unless noted)
    private volatile boolean destroyed = false; // set first thing in onDestroy
    private boolean busy = false;           // connecting, cleaning up or finishing
    private volatile boolean monitorActive = false;  // also checked by queued commands
    private volatile boolean readerRunning = false;
    private Thread readerThread = null;
    private volatile int sessionId = 0;     // guards late bg callbacks after session end
    private boolean connecting = false;

    // Camera / capture state (main thread only)
    private boolean recording = false;              // camera movie recording (confirmed)
    private boolean cameraStopUnconfirmed = false;  // stop failed; camera likely still records
    private boolean shutterInFlight = false;
    private boolean movieInFlight = false;
    private boolean focusInFlight = false;
    private MonitorControls controls;
    private int changing = -1;
    private boolean loupeEnabled = true;
    private volatile long lastPreviewAt;
    private volatile boolean resumed;
    private volatile int previewToken;
    private boolean manualGuard;
    private int verifyIndex = -1;
    private long camRecStartMs = 0L;

    // Monitor UI state (main thread only)
    private int activeTab = TAB_PHOTO;
    private boolean hudHidden = false;
    private boolean autoBackup = false; // v0.2.1/v0.2.2: OFF by default
    private boolean tapFocusEnabled = true;
    private int photoTimerSec = 0;
    private int photoGuideIdx = 0;
    private int videoGuideIdx = 0;
    private boolean countdownActive = false;
    private int countdownRemaining = 0;
    private boolean isLandscape = false;

    // Phone backup recorder state
    private volatile PhoneRecorder phoneRecorder = null;
    private volatile boolean phoneRecording = false;
    private volatile boolean phoneAcceptingFrames = false;
    private volatile boolean phoneFinishing = false;
    // True when the current phone recording was started automatically with camera movie start;
    // false when the user pressed "REC ТЕЛ." manually (camera stop must not stop a manual one).
    private volatile boolean phoneAutoStarted = false;
    private long phoneRecStartMs = 0L;
    private int phoneGen = 0; // invalidates stale PhoneRecorder callbacks

    // Battery / free space cache for the status row
    private int batteryPct = -1;
    private long lastFreeBytes = -1L;
    private long lastFreeBytesAt = 0L; // StatFs refresh throttle (~2.5 s)

    // Histogram update throttle (<= 4 Hz) and shared 64-bin buffer
    private final int[] histBins = new int[64];
    private long lastHistUpdateAt = 0L;
    private long lastFocusBlockedToastAt = 0L;

    // Frame delivery from the reader thread to the UI thread
    private static final class FrameMsg {
        final Bitmap bmp;
        final double fps;

        FrameMsg(Bitmap bmp, double fps) {
            this.bmp = bmp;
            this.fps = fps;
        }
    }

    private final AtomicReference<FrameMsg> pendingFrame = new AtomicReference<>();
    private final AtomicBoolean framePostScheduled = new AtomicBoolean(false);
    private int lastFrameW = 0;
    private int lastFrameH = 0;
    private double lastFps = 0;
    private volatile int uiFramesShown = 0;
    private long lastStatusUpdateAt = 0;

    private final Runnable flushPendingFrame = new Runnable() {
        @Override
        public void run() {
            framePostScheduled.set(false);
            FrameMsg msg = pendingFrame.getAndSet(null);
            if (msg == null) return;
            if (destroyed || isFinishing() || isDestroyed() || !monitorActive) {
                msg.bmp.recycle();
                return;
            }
            lastFrameW = msg.bmp.getWidth();
            lastPreviewAt = SystemClock.elapsedRealtime();
            lastFrameH = msg.bmp.getHeight();
            lastFps = msg.fps;
            monitorView.setFrame(msg.bmp);
            uiFramesShown++;
            // Only throttled side updates here (status <= ~3.3 Hz, histogram <= 4 Hz);
            // no layout passes, everything else is updated on state changes / ticker.
            long now = SystemClock.elapsedRealtime();
            if (now - lastStatusUpdateAt >= 300) {
                lastStatusUpdateAt = now;
                syncHudState();
            }
            if (now - lastHistUpdateAt >= 240) {
                updateHistogramSnapshot(false);
            }
        }
    };

    // Wi-Fi diagnostics shown on the start screen
    private static final class WifiDiag {
        boolean found = false;
        String ssid = null;          // null when the system hides it (no location permission / GPS off)
        String localIps = "";
        String primaryIp = "";
        String primaryIpWithPrefix = "";
        int primaryPrefix = -1;
        String gateway = "";
        // True when 192.168.0.1 belongs to the same IPv4 subnet as the phone's address.
        // The X-A5 hands out addresses like 192.168.28.2/16 with gateway 192.168.0.1,
        // so the prefix can be /16 rather than the usual /24.
        boolean cameraSubnet = false;
        boolean ssidLooksLikeFuji = false;
        // If the SSID is readable, trust it (FUJIFILM-X-A5-xxxx). Otherwise fall back to the subnet check.
        boolean looksLikeCamera = false;
        boolean hasInternet = false;
    }

    private WifiDiag lastWifiDiag = new WifiDiag();
    private String lastWifiUiSig = null;

    // Views: start screen (flat camera-menu style)
    private ScrollView startScroll;
    private LinearLayout startContent;
    private LinearLayout connectRow;
    private LinearLayout galleryRow;
    private CameraGallery gallery;
    private View connectBar;
    private ImageView connectIconView;
    private ProgressBar connectSpinner;
    private TextView connectTitleView;
    private TextView connectCaptionView;
    private LinearLayout connectStatusRow;
    private ImageView connectStatusIcon;
    private TextView connectStatusTextView;
    private String connectStatusTextStr = "";
    private int connectStatusKind = CONNECT_MUTED;
    private boolean connectStatusVisible = false;
    private ImageView wifiIconView;
    private TextView wifiTitleView;
    private View wifiStatusDot;
    private TextView wifiStatusText;
    private TextView wifiIpValue;
    private TextView wifiGwLabel;
    private TextView wifiGwValue;
    private ImageView wifiCheckIcon;
    private TextView wifiCheckText;
    private LinearLayout wifiVpnRow;
    private LinearLayout wifiSsidRow;
    private TextView wifiSsidText;
    private TextView logView;
    private String lastLogTail = null;
    private int startLogLines = 4;

    // Views: monitor screen (edge-to-edge MonitorView + transparent HudView on top)
    private FrameLayout monitorContainer;
    private MonitorView monitorView;
    private HudView hudView;
    private final HudState hudState = new HudState();

    private Dialog exitConfirmDialog;
    private Dialog logDialog;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || isFinishing() || isDestroyed()) return;
            if (processPoisoned && galleryRow != null && galleryRow.isEnabled()) {
                setConnectStatus("Не удалось завершить сеанс. Полностью закройте и перезапустите приложение.", CONNECT_ERR, true);
                updateConnectButtonUi();
            }
            updateWifiState();
            if (startScroll != null && startScroll.getVisibility() == View.VISIBLE) {
                refreshLogTail();
            }
            main.postDelayed(this, 1200);
        }
    };

    private final Runnable tickerRunnable = new Runnable() {
        @Override
        public void run() {
            if (!monitorActive || destroyed || isFinishing() || isDestroyed()) return;
            long now = SystemClock.elapsedRealtime();
            updateBatteryPct();
            if (phoneRecording || phoneFinishing) {
                // StatFs on the main thread is cheap enough but not every 500 ms tick.
                if (lastFreeBytesAt == 0L || now - lastFreeBytesAt >= 2500L) {
                    lastFreeBytesAt = now;
                    try {
                        lastFreeBytes = PhoneRecorder.freeBytes(MainActivity.this);
                    } catch (Throwable ignored) {
                    }
                }
            } else {
                lastFreeBytesAt = 0L;
            }
            syncHudState();
            updateHistogramSnapshot(false);
            main.postDelayed(this, 500);
        }
    };

    private final Runnable countdownTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || isFinishing() || isDestroyed()) return;
            if (!countdownActive || !monitorActive) return;
            countdownRemaining--;
            if (countdownRemaining <= 0) {
                countdownActive = false;
                countdownRemaining = 0;
                Native.nativeLog("app: photo timer countdown finished");
                // Restore tap-to-focus that startCountdown() disabled; otherwise the AF
                // mark would stay hidden forever after a timer-triggered capture.
                if (monitorView != null) {
                    monitorView.clearCountdown();
                    monitorView.setTapFocusEnabled(tapFocusEnabled);
                }
                syncHudState();
                triggerCapture();
            } else {
                if (monitorView != null) monitorView.setCountdown(countdownRemaining, photoTimerSec);
                main.postDelayed(this, 1000);
            }
        }
    };

    // ------------------------------------------------------------------
    // Activity lifecycle
    // ------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        installCrashHandler();
        super.onCreate(savedInstanceState);
        isLandscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);

        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG_START);
        setContentView(root);

        buildMonitorLayer();
        rebuildStartPanel(isLandscape);

        reportPreviousCrash();
        Native.nativeLog("app: Fuji Monitor v" + APP_VERSION + " started on " + Build.MANUFACTURER + " "
                + Build.MODEL + ", Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");

        resetMonitorTogglesUi();
        connectStatusKind = CONNECT_MUTED;
        connectStatusTextStr = "Готово к подключению. Включите Wi‑Fi камеры и подключите телефон к её сети.";
        connectStatusVisible = false;
        applyConnectStatusUi();
        if (processPoisoned) {
            // A previous instance in this process could not stop its reader; keep the
            // connect row disabled until the app process is restarted.
            setConnectStatus("Не удалось корректно завершить сеанс. Перезапустите приложение.", CONNECT_ERR, true);
        }
        updateConnectButtonUi();
        updateBatteryPct();
        enterImmersive();
    }

    @Override
    protected void onResume() {
        super.onResume();
        previewToken = Native.newPreviewToken();
        resumed = true;
        enterImmersive();
        updateBatteryPct();
        main.removeCallbacks(refreshRunnable);
        main.post(refreshRunnable);
        if (monitorActive) {
            requestCutoutInsets();
            startTicker();
            if (hudView != null) hudView.kickAnimation();
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        previewToken = Native.newPreviewToken();
        if (hudView != null) hudView.cancelGesture();
        if (monitorView != null) monitorView.cancelPendingTap();
        if (gallery != null) gallery.dismissConfirmation();
        super.onPause();
        main.removeCallbacks(refreshRunnable);
        stopTicker();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersive();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (gallery != null) {
            gallery.dismissConfirmation();
            gallery.requestApplyInsets();
        }
        boolean land = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (land != isLandscape) {
            isLandscape = land;
            // Dialogs are closed on rotation (they are rebuilt for the new orientation on reopen).
            dismissExitConfirmDialog();
            dismissLogDialog();
            rebuildStartPanel(land);
        }
        // HudView/MonitorView rebuild their geometry from onSizeChanged; same view instances stay
        // in the monitorContainer FrameLayout and keep zoom/frame/countdown/focus state.
        updateWifiState();
        requestCutoutInsets();
        enterImmersive();
        if (monitorActive) syncHudState();
    }

    @Override
    public void onBackPressed() {
        if (gallery != null) {
            gallery.exit();
            return;
        }
        if (countdownActive) {
            cancelCountdown();
            return;
        }
        if (monitorActive) {
            boolean phoneOnlyRecording = !recording && phoneRecording && !phoneFinishing;
            if (recording || phoneOnlyRecording) {
                showExitConfirmDialog();
                return;
            }
            stopMonitor("Сеанс завершён.");
            return;
        }
        if (busy) {
            if (connecting) toast("Идёт подключение. Дождитесь результата или выключите камеру.");
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        // Mark destroyed first: every late main.post/bg callback checks this flag.
        destroyed = true;
        Native.newPreviewToken();
        if (gallery != null) gallery.exit();
        main.removeCallbacks(refreshRunnable);
        stopTicker();
        stopCountdownQuietly();
        dismissExitConfirmDialog();
        dismissLogDialog();
        if (hudView != null) hudView.stopAnimations();
        sessionId++;
        phoneGen++;
        readerRunning = false;

        final boolean wasMonitorActive = monitorActive;
        if (wasMonitorActive) Native.stopFrameReader();
        final boolean wasRecording = recording || movieInFlight;
        final boolean hadPhone = phoneRecording || phoneFinishing || phoneRecorder != null;

        monitorActive = false;
        phoneAcceptingFrames = false;
        recording = false;

        if (monitorView != null) monitorView.clearFrame();
        FrameMsg old = pendingFrame.getAndSet(null);
        if (old != null) old.bmp.recycle();

        // Single cleanup owner: if finishMonitor() is already cleaning up (busy == true), its
        // cleanup thread owns the reader/native session/phone recorder; if a connect is running
        // on bg, that task sees destroyed and disconnects right after Native.connect()/startLiveview().
        // Here we only dropped callbacks and UI state; do NOT abort/disconnect/stop the recorder.
        if (busy) {
            bg.shutdown();
            super.onDestroy();
            return;
        }

        // No cleanup in flight: if a session is still active, run exactly one cleanup thread
        // (same code as finishMonitor, without UI posts).
        if (wasMonitorActive || hadPhone) {
            busy = true;
            connecting = false;
            final Thread rt = readerThread;
            readerThread = null;
            Native.nativeLog("app: activity destroyed during session; starting cleanup");
            startCleanupThread(rt, wasRecording, false);
        } else {
            readerThread = null;
        }
        bg.shutdown();
        super.onDestroy();
    }

    private void enterImmersive() {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    // ------------------------------------------------------------------
    // Crash capture (last_crash.txt in app-specific external files)
    // ------------------------------------------------------------------

    private static boolean crashHandlerInstalled = false;

    private void installCrashHandler() {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        final Context appCtx = getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    StringWriter sw = new StringWriter();
                    PrintWriter pw = new PrintWriter(sw);
                    pw.println("Fuji Monitor v" + APP_VERSION + " crash");
                    pw.println("Time: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
                    pw.println("Device: " + Build.MANUFACTURER + " " + Build.MODEL
                            + ", Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");
                    pw.println("Thread: " + t.getName());
                    e.printStackTrace(pw);
                    pw.flush();
                    File dir = appCtx.getExternalFilesDir(null);
                    if (dir == null) dir = appCtx.getFilesDir();
                    File f = new File(dir, "last_crash.txt");
                    FileOutputStream fos = new FileOutputStream(f);
                    try {
                        fos.write(sw.toString().getBytes(StandardCharsets.UTF_8));
                        fos.flush();
                    } finally {
                        try {
                            fos.close();
                        } catch (IOException ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (previous != null) {
                    previous.uncaughtException(t, e);
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid());
                    System.exit(10);
                }
            }
        });
    }

    private void reportPreviousCrash() {
        File f = null;
        try {
            File dir = getExternalFilesDir(null);
            if (dir == null) dir = getFilesDir();
            f = new File(dir, "last_crash.txt");
            if (!f.exists() || !f.isFile()) return;
            long len = f.length();
            if (len <= 0) {
                if (!f.delete()) {
                    Native.nativeLog("app: WARN could not delete empty last_crash.txt");
                }
                return;
            }
            int toRead = (int) Math.min(len, 8192L);
            byte[] buf = new byte[toRead];
            int off = 0;
            FileInputStream fis = new FileInputStream(f);
            try {
                while (off < toRead) {
                    int n = fis.read(buf, off, toRead - off);
                    if (n < 0) break;
                    off += n;
                }
            } finally {
                try {
                    fis.close();
                } catch (IOException ignored) {
                }
            }
            String text = new String(buf, 0, off, StandardCharsets.UTF_8).trim();
            if (!text.isEmpty()) {
                // native_log() truncates at 1024 bytes per call, so a whole stack trace in
                // one call would be cut off. Log it in small UTF-8-safe chunks instead.
                String full = text.replace("\n", "\napp:   ");
                List<String> chunks = splitUtf8Chunks(full, 450);
                int total = chunks.size();
                for (int i = 0; i < total; i++) {
                    Native.nativeLog("app: PREVIOUS CRASH[" + (i + 1) + "/" + total + "]: " + chunks.get(i));
                }
                if (len > 8192L) {
                    Native.nativeLog("app: PREVIOUS CRASH truncated (" + len + " bytes total)");
                }
            }
            // Delete only after every chunk was handed to nativeLog without an exception.
            if (f.delete()) {
                Native.nativeLog("app: previous crash report added to log and removed");
            } else {
                Native.nativeLog("app: WARN could not delete last_crash.txt");
            }
        } catch (Throwable t) {
            // Read or logging failed: keep last_crash.txt for the next launch.
            try {
                Native.nativeLog("app: previous crash report error (file kept): " + t);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Splits text into chunks of at most maxBytes UTF-8 bytes (and at most maxBytes chars)
     * without splitting a surrogate pair. Used to feed long crash traces to nativeLog().
     */
    private static List<String> splitUtf8Chunks(String text, int maxBytes) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        int limit = Math.max(8, maxBytes);
        int n = text.length();
        int start = 0;
        while (start < n) {
            int end = start;
            int bytes = 0;
            while (end < n) {
                char c = text.charAt(end);
                int cpBytes;
                int step = 1;
                if (Character.isHighSurrogate(c) && end + 1 < n
                        && Character.isLowSurrogate(text.charAt(end + 1))) {
                    cpBytes = 4;
                    step = 2;
                } else if (c < 0x80) {
                    cpBytes = 1;
                } else if (c < 0x800) {
                    cpBytes = 2;
                } else {
                    cpBytes = 3;
                }
                if (end > start && (bytes + cpBytes > limit || (end - start) + step > limit)) break;
                bytes += cpBytes;
                end += step;
                if (end - start >= limit) break;
            }
            if (end == start) end = n; // safety: never loop forever
            out.add(text.substring(start, end));
            start = end;
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private float dpf(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private TextView makeSpText(String text, float sizeSp, int color, boolean medium, float lineExtraDp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        tv.setTextColor(color);
        tv.setIncludeFontPadding(false);
        if (lineExtraDp > 0f) tv.setLineSpacing(dpf(lineExtraDp), 1f);
        if (medium) tv.setTypeface(Ui.medium());
        return tv;
    }

    private void toast(String msg) {
        try {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private boolean currentMonitor(int session) {
        return !destroyed && monitorActive && readerRunning && sessionId == session && !processPoisoned;
    }

    private boolean runBg(Runnable r) {
        try {
            bg.execute(r);
            return true;
        } catch (RejectedExecutionException e) {
            Native.nativeLog("app: bg task rejected (activity destroyed)");
            return false;
        }
    }

    private static String formatRc(int rc) {
        return rc > 0 ? String.format(Locale.US, "0x%X", rc) : String.valueOf(rc);
    }

    private static String fmtElapsed(long elapsedMs) {
        long sec = Math.max(0L, elapsedMs / 1000L);
        return String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L);
    }

    static int[] cutoutInsets(WindowInsets insets) {
        int[] r = {0, 0, 0, 0};
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets cut = insets.getInsets(WindowInsets.Type.displayCutout());
            r[0] = cut.left;
            r[1] = cut.top;
            r[2] = cut.right;
            r[3] = cut.bottom;
        } else if (Build.VERSION.SDK_INT >= 28) {
            DisplayCutout dc = insets.getDisplayCutout();
            if (dc != null) {
                r[0] = dc.getSafeInsetLeft();
                r[1] = dc.getSafeInsetTop();
                r[2] = dc.getSafeInsetRight();
                r[3] = dc.getSafeInsetBottom();
            }
        }
        return r;
    }

    private void applyCutoutPadding(final View v, final int baseL, final int baseT,
                                    final int baseR, final int baseB) {
        v.setPadding(baseL, baseT, baseR, baseB);
        v.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                int[] c = cutoutInsets(insets);
                view.setPadding(baseL + c[0], baseT + c[1], baseR + c[2], baseB + c[3]);
                return insets;
            }
        });
    }

    private void requestCutoutInsets() {
        View[] views = {startContent, hudView};
        for (final View v : views) {
            if (v == null) continue;
            v.requestApplyInsets();
            v.post(new Runnable() {
                @Override
                public void run() {
                    v.requestApplyInsets();
                }
            });
        }
    }

    private boolean isUiFrozen() {
        return countdownActive || shutterInFlight || movieInFlight || phoneFinishing || changing >= 0;
    }

    private boolean loupeMode() {
        return recording || manualGuard;
    }

    private boolean isTapFocusBlocked() {
        return loupeMode() || movieInFlight || changing >= 0 || shutterInFlight;
    }

    private boolean isAutoBackupLocked() {
        return recording || movieInFlight || phoneRecording || phoneFinishing;
    }

    /** Throttled OSD hint for blocked tap-to-focus (shared by canvas taps and the AF icon). */
    private void focusBlockedNotice() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastFocusBlockedToastAt < 3000L) return;
        lastFocusBlockedToastAt = now;
        showOsd(loupeMode() ? "ВКЛЮЧИТЕ ЛУПУ ДЛЯ ПРОВЕРКИ" : "КАМЕРА ЗАНЯТА", OSD_AMBER);
    }

    private void showOsd(String text, int color) {
        if (hudView != null && monitorActive) hudView.showOsd(text, color);
    }

    private static CharSequence colorizeLog(String text) {
        if (text == null) return "";
        SpannableStringBuilder sb = new SpannableStringBuilder(text);
        int n = text.length();
        int start = 0;
        while (start <= n) {
            int nl = text.indexOf('\n', start);
            int end = nl < 0 ? n : nl;
            int color;
            if (text.startsWith("Fuji Monitor v", start)) {
                color = Ui.LOG_HEADER;
            } else {
                int idx = text.indexOf("lv stats", start);
                if (idx >= 0 && idx < end) color = Ui.LOG_STATS;
                else color = Ui.LOG_TEXT;
            }
            if (end > start) sb.setSpan(new ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (nl < 0) break;
            start = nl + 1;
        }
        return sb;
    }

    // ------------------------------------------------------------------
    // Start screen: flat camera-menu style (DESIGN-v0.2.2 section 12)
    // ------------------------------------------------------------------

    private void rebuildStartPanel(boolean landscape) {
        if (startScroll != null && root != null) root.removeView(startScroll);
        startScroll = new ScrollView(this);
        startScroll.setFillViewport(false);
        startScroll.setBackgroundColor(Ui.BG_START);
        startScroll.setVerticalScrollBarEnabled(false);

        final LinearLayout content = new LinearLayout(this);
        startContent = content;
        content.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        applyCutoutPadding(content, dp(landscape ? 16 : 0), dp(landscape ? 14 : 4),
                dp(landscape ? 16 : 0), dp(28));

        if (landscape) {
            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            LinearLayout right = new LinearLayout(this);
            right.setOrientation(LinearLayout.VERTICAL);

            addStartBlock(left, buildStartHeader(), 0, false);
            addStartBlock(left, hairlineView(Ui.HAIR), 8, false);
            addStartBlock(left, buildStartHero(true), 8, false);
            addStartBlock(left, hairlineView(Ui.HAIR), 11, false);
            addStartBlock(left, buildWifiBlock(), 0, false);
            addStartBlock(left, hairlineView(Ui.HAIR), 10, false);
            addStartBlock(left, buildConnectSection(true), 0, false);
            addStartBlock(left, hairlineView(Ui.HAIR), 0, false);
            addStartBlock(left, buildSecondaryRow(), 0, false);
            addStartBlock(left, hairlineView(Ui.HAIR), 0, false);
            addStartBlock(left, buildFooter(), 12, false);

            addStartBlock(right, buildStepsBlock(true), 0, false);
            addStartBlock(right, buildWarningBlock(), 12, false);
            addStartBlock(right, hairlineView(Ui.HAIR), 10, false);
            addStartBlock(right, buildJournalBlock(true), 12, false);

            // width 0 + weights so the columns split the available width 0.94 : 1
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.94f);
            content.addView(left, llp);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            rlp.leftMargin = dp(24);
            content.addView(right, rlp);
        } else {
            addStartBlock(content, buildStartHeader(), 0, true);
            addStartBlock(content, hairlineView(Ui.HAIR), 8, true);
            addStartBlock(content, buildStartHero(false), 8, true);
            addStartBlock(content, hairlineView(Ui.HAIR), 11, true);
            addStartBlock(content, buildWifiBlock(), 0, true);
            addStartBlock(content, hairlineView(Ui.HAIR), 10, true);
            addStartBlock(content, buildConnectSection(false), 0, false);
            addStartBlock(content, hairlineView(Ui.HAIR), 0, true);
            addStartBlock(content, buildSecondaryRow(), 0, true);
            addStartBlock(content, hairlineView(Ui.HAIR), 0, true);
            addStartBlock(content, buildStepsBlock(false), 12, true);
            addStartBlock(content, buildWarningBlock(), 12, true);
            addStartBlock(content, hairlineView(Ui.HAIR), 10, true);
            addStartBlock(content, buildJournalBlock(false), 12, false);
            addStartBlock(content, buildFooter(), 12, true);
        }

        startScroll.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        startScroll.setVisibility(monitorActive || gallery != null ? View.GONE : View.VISIBLE);
        root.addView(startScroll, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        startLogLines = landscape ? 3 : 4;
        lastLogTail = null;
        lastWifiUiSig = null;
        updateConnectButtonUi();
        applyConnectStatusUi();
        updateWifiState();
        refreshLogTail();
        startScroll.post(new Runnable() {
            @Override
            public void run() {
                if (startContent != null) startContent.requestApplyInsets();
            }
        });
    }

    private void addStartBlock(LinearLayout parent, View v, int topDp, boolean wrapPad) {
        View target = v;
        if (wrapPad) {
            LinearLayout wrap = new LinearLayout(this);
            wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.setPadding(dp(16), 0, dp(16), 0);
            wrap.addView(v, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            target = wrap;
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        parent.addView(target, lp);
    }

    private View hairlineView(int color) {
        View d = new View(this);
        d.setBackgroundColor(color);
        d.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1f))));
        return d;
    }

    private LinearLayout buildStartHeader() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = Ui.imageViewPlain(this, R.drawable.ic_logo, 26f, Ui.ACCENT);
        row.addView(logo, new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView title = makeSpText("FUJI MONITOR", 15.5f, Ui.TXT, true, 0f);
        title.setLetterSpacing(0.14f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(10);
        row.addView(title, tlp);
        row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        TextView tag = makeSpText("v" + APP_VERSION + " · ЭКСПЕРИМЕНТ", 10.5f, Ui.DIMTXT, true, 0f);
        tag.setLetterSpacing(0.08f);
        tag.setSingleLine(true);
        row.addView(tag, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private LinearLayout buildStartHero(boolean landscape) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        TextView hero = makeSpText("Live View с Fujifilm X‑A5\nна телефоне", landscape ? 26f : 28f, Ui.TXT, false, 0f);
        hero.setTypeface(Ui.black());
        hero.setLineSpacing(dpf(landscape ? 2.5f : 1.5f), 1f);
        block.addView(hero, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView sub = makeSpText("Накамерный монитор по Wi‑Fi: кадр, помощники экспозиции, спуск и запись. Без HDMI‑карты и перепрошивки.",
                14f, Ui.MUTED, false, 4.5f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(6);
        block.addView(sub, slp);
        return block;
    }

    private LinearLayout buildWifiBlock() {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);

        // Row 1 (56 dp): wifi icon + overline/title + status dot & text
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        row1.setMinimumHeight(dp(56));
        wifiIconView = Ui.imageViewPlain(this, R.drawable.ic_wifi, 22f, Ui.GREEN);
        row1.addView(wifiIconView, new LinearLayout.LayoutParams(dp(22), dp(22)));
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView over = makeSpText("СЕТЬ КАМЕРЫ", 10f, Ui.DIMTXT, true, 0f);
        over.setLetterSpacing(0.10f);
        titleCol.addView(over, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wifiTitleView = makeSpText("Проверка Wi‑Fi…", 17f, Ui.TXT, true, 0f);
        wifiTitleView.setSingleLine(true);
        wifiTitleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams wtlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wtlp.topMargin = dp(2);
        titleCol.addView(wifiTitleView, wtlp);
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tclp.leftMargin = dp(12);
        row1.addView(titleCol, tclp);
        LinearLayout statusWrap = new LinearLayout(this);
        statusWrap.setOrientation(LinearLayout.HORIZONTAL);
        statusWrap.setGravity(Gravity.CENTER_VERTICAL);
        wifiStatusDot = new View(this);
        statusWrap.addView(wifiStatusDot, new LinearLayout.LayoutParams(dp(8), dp(8)));
        wifiStatusText = makeSpText("", 12.5f, Ui.GREEN, true, 0f);
        wifiStatusText.setSingleLine(true);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.leftMargin = dp(7);
        statusWrap.addView(wifiStatusText, stlp);
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.leftMargin = dp(8);
        row1.addView(statusWrap, swlp);
        block.addView(row1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Row 2: IP / gateway
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        TextView ipLabel = makeSpText("IP", 10f, Ui.DIMTXT, true, 0f);
        ipLabel.setLetterSpacing(0.08f);
        row2.addView(ipLabel);
        wifiIpValue = makeSpText("не получен", 13f, Ui.TXT, true, 0f);
        LinearLayout.LayoutParams iplp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        iplp.leftMargin = dp(7);
        row2.addView(wifiIpValue, iplp);
        View sep = new View(this);
        sep.setBackground(Ui.rectBg(0x46FFFFFF, dpf(1.5f), 0f, 0));
        LinearLayout.LayoutParams seplp = new LinearLayout.LayoutParams(dp(3), dp(3));
        seplp.leftMargin = dp(12);
        seplp.rightMargin = dp(12);
        row2.addView(sep, seplp);
        wifiGwLabel = makeSpText("ШЛЮЗ", 10f, Ui.DIMTXT, true, 0f);
        wifiGwLabel.setLetterSpacing(0.08f);
        row2.addView(wifiGwLabel);
        wifiGwValue = makeSpText("", 13f, Ui.TXT, true, 0f);
        LinearLayout.LayoutParams gwvlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gwvlp.leftMargin = dp(7);
        row2.addView(wifiGwValue, gwvlp);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = dp(2);
        block.addView(row2, r2lp);

        // Row 3: subnet check
        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setGravity(Gravity.TOP);
        wifiCheckIcon = Ui.imageViewPlain(this, R.drawable.ic_check_circle, 15f, Ui.GREEN);
        row3.addView(wifiCheckIcon, new LinearLayout.LayoutParams(dp(15), dp(15)));
        wifiCheckText = makeSpText("", 12.5f, Ui.MUTED, false, 3f);
        LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ctlp.leftMargin = dp(7);
        row3.addView(wifiCheckText, ctlp);
        LinearLayout.LayoutParams r3lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r3lp.topMargin = dp(6);
        block.addView(row3, r3lp);

        // Hint
        TextView hint = makeSpText("Нужна именно сеть камеры FUJIFILM‑X‑A5‑…, а не домашний Wi‑Fi. Мобильный интернет можно оставить включённым.",
                12f, Ui.DIMTXT, false, 4.2f);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(4);
        block.addView(hint, hlp);

        // VPN row (hidden unless VPN active and Wi-Fi found)
        wifiVpnRow = new LinearLayout(this);
        wifiVpnRow.setOrientation(LinearLayout.HORIZONTAL);
        wifiVpnRow.setGravity(Gravity.TOP);
        ImageView vpnIcon = Ui.imageViewPlain(this, R.drawable.ic_info, 15f, Ui.AMBER_TEXT);
        wifiVpnRow.addView(vpnIcon, new LinearLayout.LayoutParams(dp(15), dp(15)));
        TextView vpnText = makeSpText("VPN активен: соединение с камерой идёт напрямую через Wi‑Fi, минуя VPN. Если не подключается, временно отключите VPN.",
                12f, Ui.AMBER_TEXT, false, 3f);
        LinearLayout.LayoutParams vtlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vtlp.leftMargin = dp(7);
        wifiVpnRow.addView(vpnText, vtlp);
        wifiVpnRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams vrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vrlp.topMargin = dp(8);
        block.addView(wifiVpnRow, vrlp);

        // Hidden SSID action row (48 dp, hidden when SSID is known)
        wifiSsidRow = new LinearLayout(this);
        wifiSsidRow.setOrientation(LinearLayout.HORIZONTAL);
        wifiSsidRow.setGravity(Gravity.CENTER_VERTICAL);
        wifiSsidRow.setClickable(true);
        wifiSsidRow.setFocusable(true);
        wifiSsidRow.setMinimumHeight(dp(48));
        ImageView eye = Ui.imageViewPlain(this, R.drawable.ic_hide, 18f, Ui.ACCENT_TEXT);
        wifiSsidRow.addView(eye, new LinearLayout.LayoutParams(dp(18), dp(18)));
        wifiSsidText = makeSpText("Показать имя Wi‑Fi сети (нужна геолокация)", 13f, Ui.ACCENT_TEXT, true, 0f);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stp.leftMargin = dp(8);
        wifiSsidRow.addView(wifiSsidText, stp);
        wifiSsidRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onSsidButtonClick();
            }
        });
        wifiSsidRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = dp(4);
        block.addView(wifiSsidRow, srlp);
        return block;
    }

    /** Accent-bar connect row + connection status line (full-bleed row: bar at the column edge). */
    private LinearLayout buildConnectSection(boolean landscape) {
        LinearLayout sec = new LinearLayout(this);
        sec.setOrientation(LinearLayout.VERTICAL);

        connectRow = new LinearLayout(this);
        connectRow.setOrientation(LinearLayout.HORIZONTAL);
        connectRow.setGravity(Gravity.CENTER_VERTICAL);
        connectRow.setClickable(true);
        connectRow.setFocusable(true);
        connectRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (processPoisoned || busy) return;
                startConnect(false);
            }
        });
        connectBar = new View(this);
        connectBar.setBackgroundColor(Ui.ACCENT);
        connectRow.addView(connectBar, new LinearLayout.LayoutParams(dp(3), ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        inner.setPadding(dp(13), 0, dp(16), 0);

        FrameLayout iconBox = new FrameLayout(this);
        connectIconView = Ui.imageViewPlain(this, R.drawable.ic_arrow_right, 22f, Ui.ACCENT);
        iconBox.addView(connectIconView, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        connectSpinner = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        connectSpinner.setIndeterminate(true);
        try {
            connectSpinner.setIndeterminateTintList(ColorStateList.valueOf(Ui.ACCENT));
        } catch (Throwable ignored) {
        }
        connectSpinner.setVisibility(View.GONE);
        iconBox.addView(connectSpinner, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
        inner.addView(iconBox, new LinearLayout.LayoutParams(dp(22), dp(22)));

        connectTitleView = makeSpText("Подключиться к камере", 17f, Ui.TXT, true, 0f);
        connectTitleView.setSingleLine(true);
        connectTitleView.setEllipsize(TextUtils.TruncateAt.END);
        try {
            connectTitleView.setAutoSizeTextTypeUniformWithConfiguration(12, 17, 1, TypedValue.COMPLEX_UNIT_SP);
        } catch (Throwable ignored) {
        }
        LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ctlp.leftMargin = dp(12);
        inner.addView(connectTitleView, ctlp);

        connectCaptionView = makeSpText("Wi‑Fi → камера", 11.5f, Ui.DIMTXT, false, 0f);
        connectCaptionView.setSingleLine(true);
        LinearLayout.LayoutParams cclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cclp.leftMargin = dp(8);
        inner.addView(connectCaptionView, cclp);
        connectRow.addView(inner, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        sec.addView(connectRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(landscape ? 60 : 64)));

        sec.addView(hairlineView(Ui.HAIR));
        galleryRow = secondaryItem(R.drawable.ic_photo, "Галерея камеры", v -> startConnect(true));
        galleryRow.setPadding(dp(18), 0, dp(16), 0);
        galleryRow.addView(Ui.imageViewPlain(this, R.drawable.ic_chevron, 16f, Ui.MUTED),
                new LinearLayout.LayoutParams(dp(16), dp(16)));
        sec.addView(galleryRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        connectStatusRow = new LinearLayout(this);
        connectStatusRow.setOrientation(LinearLayout.HORIZONTAL);
        connectStatusRow.setGravity(Gravity.TOP);
        if (!landscape) connectStatusRow.setPadding(dp(16), dp(8), dp(16), 0);
        connectStatusIcon = Ui.imageViewPlain(this, R.drawable.ic_info, 16f, Ui.INFO_SOFT);
        connectStatusRow.addView(connectStatusIcon, new LinearLayout.LayoutParams(dp(16), dp(16)));
        connectStatusTextView = makeSpText("", 13f, Ui.INFO_SOFT, false, 3f);
        LinearLayout.LayoutParams cstLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cstLp.leftMargin = dp(8);
        connectStatusRow.addView(connectStatusTextView, cstLp);
        connectStatusRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams csrp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        csrp.topMargin = landscape ? dp(6) : 0;
        sec.addView(connectStatusRow, csrp);
        return sec;
    }

    private LinearLayout secondaryItem(int iconRes, String text, View.OnClickListener l) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setClickable(true);
        item.setFocusable(true);
        item.setPadding(0, dp(8), dp(8), dp(8));
        ImageView iv = Ui.imageViewPlain(this, iconRes, 18f, Ui.WHITE80);
        item.addView(iv, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView tv = makeSpText(text, 14f, 0xFFE8EDF4, true, 0f);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        try {
            tv.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP);
        } catch (Throwable ignored) {
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(10);
        item.addView(tv, tlp);
        item.setOnClickListener(l);
        return item;
    }

    private LinearLayout buildSecondaryRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout wifiItem = secondaryItem(R.drawable.ic_wifi, "Настройки Wi‑Fi", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                } catch (Throwable t) {
                    toast("Не удалось открыть настройки Wi‑Fi: " + t.getMessage());
                }
            }
        });
        row.addView(wifiItem, new LinearLayout.LayoutParams(0, dp(54), 1f));
        LinearLayout shareItem = secondaryItem(R.drawable.ic_share, "Поделиться журналом", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareLog();
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(54), 1f);
        slp.leftMargin = dp(12);
        row.addView(shareItem, slp);
        return row;
    }

    private LinearLayout buildStepsBlock(boolean landscape) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        TextView over = makeSpText("ПОДКЛЮЧЕНИЕ ЗА 3 ШАГА", 10.5f, Ui.DIMTXT, true, 0f);
        over.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.topMargin = dp(4);
        olp.bottomMargin = dp(6);
        block.addView(over, olp);
        block.addView(hairlineView(Ui.HAIR), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1f))));

        String[] titles = {"Включите Wi‑Fi на камере", "Подключите телефон к сети камеры", "Нажмите «Подключиться»"};
        String[] bodies = landscape
                ? new String[]{
                "MENU → WIRELESS COMMUNICATION. Камера создаст сеть вида FUJIFILM‑X‑A5‑XXXX.",
                "Выберите сеть камеры в настройках Wi‑Fi. На «Wi‑Fi без доступа в интернет» оставьте подключение; при обрывах отключите мобильные данные.",
                "Если камера спросит подтверждение, нажмите OK. В remote‑режиме кнопки камеры блокируются; выход: кнопка «Выход» или выключение камеры."}
                : new String[]{
                "MENU → WIRELESS COMMUNICATION. Камера создаст сеть вида FUJIFILM‑X‑A5‑XXXX.",
                "В настройках Wi‑Fi выберите сеть камеры. На запрос Xiaomi «Wi‑Fi без доступа в интернет» оставьте подключение; при обрывах отключите мобильные данные.",
                "Если камера запросит подтверждение, нажмите OK на камере. В remote‑режиме кнопки камеры блокируются; выход из монитора: кнопка «Выход» или выключение камеры."};
        int rowPad = landscape ? 8 : 8;
        for (int i = 0; i < 3; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            row.setPadding(0, dp(rowPad), 0, dp(rowPad));
            TextView num = makeSpText(String.valueOf(i + 1), 14f, Ui.ACCENT_TEXT, true, 0f);
            row.addView(num, new LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(makeSpText(titles[i], 14.5f, Ui.TXT, true, 0f), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView b = makeSpText(bodies[i], 12.5f, Ui.MUTED, false, 4.3f);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(3);
            col.addView(b, blp);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            block.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (i < 2) block.addView(hairlineView(Ui.HAIR_SOFT), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1f))));
        }
        return block;
    }

    private LinearLayout buildWarningBlock() {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView ic = Ui.imageViewPlain(this, R.drawable.ic_alert, 18f, Ui.AMBER);
        top.addView(ic, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView title = makeSpText("Это не HDMI‑монитор", 13.5f, Ui.TXT, true, 0f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(9);
        top.addView(title, tlp);
        block.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView body = makeSpText("Поток идёт по Wi‑Fi камеры (PTP/IP). На X‑A5 он официально не проверялся: возможны задержки или отсутствие картинки. Если Wi‑Fi‑режим не заработает, понадобится HDMI‑карта захвата.",
                12.5f, Ui.MUTED, false, 4.3f);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(4);
        blp.leftMargin = dp(27);
        block.addView(body, blp);
        return block;
    }

    private LinearLayout buildJournalBlock(boolean landscape) {
        int hp = landscape ? 0 : dp(16);
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setClickable(true);
        head.setFocusable(true);
        head.setPadding(hp, 0, hp, 0);
        ImageView ic = Ui.imageViewPlain(this, R.drawable.ic_log, 18f, Ui.WHITE80);
        head.addView(ic, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView t = makeSpText("ЖУРНАЛ", 12.5f, Ui.TXT, true, 0f);
        t.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(9);
        head.addView(t, tlp);
        TextView cap = makeSpText("последние строки", 11.5f, Ui.DIMTXT, false, 0f);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(9);
        head.addView(cap, clp);
        head.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        TextView openTxt = makeSpText("ОТКРЫТЬ", 12.5f, Ui.ACCENT_TEXT, true, 0f);
        openTxt.setLetterSpacing(0.06f);
        head.addView(openTxt);
        ImageView chev = Ui.imageViewPlain(this, R.drawable.ic_chevron, 13f, Ui.ACCENT_TEXT);
        LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(dp(13), dp(13));
        chlp.leftMargin = dp(3);
        head.addView(chev, chlp);
        head.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLogDialog();
            }
        });
        block.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(26)));

        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.VERTICAL);
        strip.setBackgroundColor(Ui.LOG_STRIP_BG);
        strip.addView(hairlineView(Ui.HAIR_SOFT), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1f))));
        logView = new TextView(this);
        logView.setTextColor(Ui.LOG_TEXT);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setLineSpacing(dpf(2.8f), 1f);
        logView.setPadding(dp(16), dp(7), dp(16), dp(2));
        logView.setGravity(Gravity.TOP);
        logView.setSingleLine(false);
        logView.setMaxLines(landscape ? 3 : 4);
        logView.setEllipsize(TextUtils.TruncateAt.END);
        logView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLogDialog();
            }
        });
        strip.addView(logView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(landscape ? 61 : 68)));
        strip.addView(hairlineView(Ui.HAIR_SOFT), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1f))));
        block.addView(strip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return block;
    }

    private TextView buildFooter() {
        return makeSpText("Протокол: открытые библиотеки libfuji и libpict. Приложение не изменяет прошивку камеры, не содержит рекламы и не заменяет HDMI‑монитор. Тестовая сборка для проверки на Xiaomi 13 Pro (Android 13).",
                11.5f, Ui.DIMTXT, false, 3.9f);
    }

    // ------------------------------------------------------------------
    // Start screen: Wi-Fi block, connect row and connection status updates
    // ------------------------------------------------------------------

    private void setConnectStatus(String text, int kind, boolean visible) {
        connectStatusTextStr = text == null ? "" : text;
        connectStatusKind = kind;
        connectStatusVisible = visible;
        applyConnectStatusUi();
    }

    private void applyConnectStatusUi() {
        if (connectStatusRow == null) return;
        boolean vis = connectStatusVisible && connectStatusTextStr != null && !connectStatusTextStr.isEmpty();
        Ui.hideShow(connectStatusRow, vis);
        if (!vis) return;
        int iconRes;
        int tint;
        int textColor;
        switch (connectStatusKind) {
            case CONNECT_OK:
                iconRes = R.drawable.ic_check_circle; tint = Ui.GREEN; textColor = Ui.GREEN;
                break;
            case CONNECT_ERR:
                iconRes = R.drawable.ic_error; tint = Ui.ERROR; textColor = Ui.ERROR;
                break;
            case CONNECT_INFO:
                iconRes = R.drawable.ic_info; tint = Ui.INFO_SOFT; textColor = Ui.INFO_SOFT;
                break;
            case CONNECT_MUTED:
            default:
                iconRes = R.drawable.ic_info; tint = Ui.MUTED; textColor = Ui.MUTED;
                break;
        }
        connectStatusIcon.setImageResource(iconRes);
        connectStatusIcon.setImageTintList(ColorStateList.valueOf(tint));
        Ui.setTextIfChanged(connectStatusTextView, connectStatusTextStr);
        connectStatusTextView.setTextColor(textColor);
    }

    /** Connect row states: idle / connecting / finishing / poisoned (section 12.1). */
    private void updateConnectButtonUi() {
        if (connectRow == null) return;
        boolean poisoned = processPoisoned;
        boolean work = busy && !poisoned;
        boolean idle = !poisoned && !busy;
        connectBar.setBackgroundColor(poisoned ? Ui.ERROR : Ui.ACCENT);
        Ui.hideShow(connectSpinner, work);
        Ui.hideShow(connectIconView, !work);
        if (poisoned) {
            connectIconView.setImageResource(R.drawable.ic_alert);
            connectIconView.setImageTintList(ColorStateList.valueOf(Ui.ERROR));
            Ui.setTextIfChanged(connectTitleView, "Перезапустите приложение");
            connectTitleView.setTextColor(Ui.ERROR_TEXT);
        } else if (work) {
            connectIconView.setImageResource(R.drawable.ic_arrow_right);
            connectIconView.setImageTintList(ColorStateList.valueOf(Ui.ACCENT));
            Ui.setTextIfChanged(connectTitleView, connecting ? "Подключение…" : "Завершение…");
            connectTitleView.setTextColor(0xD9FFFFFF);
        } else {
            connectIconView.setImageResource(R.drawable.ic_arrow_right);
            connectIconView.setImageTintList(ColorStateList.valueOf(Ui.ACCENT));
            Ui.setTextIfChanged(connectTitleView, "Подключиться к камере");
            connectTitleView.setTextColor(Ui.TXT);
        }
        Ui.hideShow(connectCaptionView, idle);
        connectRow.setClickable(idle);
        galleryRow.setEnabled(idle);
        galleryRow.setAlpha(idle ? 1f : 0.45f);
    }

    private void updateWifiState() {
        if (wifiTitleView == null) return;
        Network wifi = findWifiNetwork();
        WifiDiag d = collectWifiDiag(wifi);
        lastWifiDiag = d;

        int kind; // 0 green, 1 red, 2 amber
        String title;
        String statusText;
        String ipText = d.found && !d.localIps.isEmpty() ? d.localIps : "не получен";
        String gwText = d.found ? d.gateway : "";
        int checkIconRes;
        int checkTint;
        String checkText;
        boolean showSsidRow = false;
        String ssidRowText = null;
        boolean showVpn = false;

        if (!d.found) {
            kind = 2;
            title = "Wi‑Fi не подключён";
            statusText = "Нет Wi‑Fi";
            checkIconRes = R.drawable.ic_alert;
            checkTint = Ui.AMBER;
            checkText = "Подключите телефон к сети камеры FUJIFILM‑X‑A5‑… (кнопка «Настройки Wi‑Fi» ниже).";
        } else {
            if (d.looksLikeCamera) {
                kind = 0;
                title = d.ssid != null ? d.ssid : "Похоже на сеть камеры";
                statusText = "Сеть камеры";
                if (d.cameraSubnet) {
                    checkIconRes = R.drawable.ic_check_circle;
                    checkTint = Ui.GREEN;
                    checkText = "Адрес камеры 192.168.0.1 в той же подсети (маска /" + d.primaryPrefix + ").";
                } else {
                    checkIconRes = R.drawable.ic_alert;
                    checkTint = Ui.AMBER;
                    checkText = "Внимание: 192.168.0.1 не в одной подсети с IP телефона — проверьте адрес/маску.";
                }
            } else if (d.ssid != null) {
                kind = 1;
                title = d.ssid;
                statusText = "Другая сеть";
                checkIconRes = R.drawable.ic_error;
                checkTint = Ui.ERROR;
                checkText = "Это не сеть камеры. Нужна сеть FUJIFILM‑X‑A5‑… с адресом 192.168.0.1 в подсети телефона.";
            } else {
                kind = 1;
                title = "Wi‑Fi без адреса камеры";
                statusText = "Другая сеть";
                checkIconRes = R.drawable.ic_error;
                checkTint = Ui.ERROR;
                checkText = "Это не сеть камеры. Нужна сеть FUJIFILM‑X‑A5‑… с адресом 192.168.0.1 в подсети телефона.";
            }
            if (d.ssid == null) {
                showSsidRow = true;
                ssidRowText = hasLocationPermissionForSsid()
                        ? "Имя сети скрыто - включите геолокацию"
                        : "Показать имя Wi‑Fi сети (нужна геолокация)";
            }
            if (isVpnActive()) showVpn = true;
        }

        String sig = kind + "|" + title + "|" + statusText + "|" + ipText + "|" + gwText + "|"
                + checkIconRes + "|" + checkTint + "|" + checkText + "|" + showSsidRow + "|"
                + ssidRowText + "|" + showVpn;
        if (sig.equals(lastWifiUiSig)) return;
        lastWifiUiSig = sig;

        int stateColor;
        int stateTextColor;
        if (kind == 0) {
            stateColor = Ui.GREEN;
            stateTextColor = Ui.GREEN;
        } else if (kind == 1) {
            stateColor = Ui.ERROR;
            stateTextColor = Ui.ERROR;
        } else {
            stateColor = Ui.AMBER;
            stateTextColor = Ui.AMBER_TEXT;
        }
        wifiIconView.setImageTintList(ColorStateList.valueOf(stateColor));
        Ui.setTextIfChanged(wifiTitleView, title);
        wifiStatusDot.setBackground(Ui.rectBg(stateColor, dpf(4f), 0f, 0));
        Ui.setTextIfChanged(wifiStatusText, statusText);
        wifiStatusText.setTextColor(stateTextColor);
        Ui.setTextIfChanged(wifiIpValue, ipText);
        boolean hasGw = gwText != null && !gwText.isEmpty();
        Ui.hideShow(wifiGwLabel, hasGw);
        Ui.hideShow(wifiGwValue, hasGw);
        Ui.setTextIfChanged(wifiGwValue, gwText == null ? "" : gwText);
        wifiCheckIcon.setImageResource(checkIconRes);
        wifiCheckIcon.setImageTintList(ColorStateList.valueOf(checkTint));
        Ui.setTextIfChanged(wifiCheckText, checkText);
        Ui.hideShow(wifiVpnRow, showVpn);
        Ui.hideShow(wifiSsidRow, showSsidRow);
        if (showSsidRow && ssidRowText != null) Ui.setTextIfChanged(wifiSsidText, ssidRowText);
    }

    // ------------------------------------------------------------------
    // Monitor layer: edge-to-edge MonitorView + transparent HudView
    // ------------------------------------------------------------------

    private void buildMonitorLayer() {
        monitorContainer = new FrameLayout(this);
        monitorContainer.setMotionEventSplittingEnabled(false);
        monitorContainer.setBackgroundColor(Color.BLACK);
        monitorContainer.setVisibility(View.GONE);

        monitorView = new MonitorView(this);
        monitorContainer.addView(monitorView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        hudView = new HudView(this);
        hudView.setCallback(new HudView.Callback() {
            @Override
            public void onHudAction(int actionId) {
                MainActivity.this.onHudAction(actionId);
            }

            @Override public void onAdjust(int index, int direction) {
                adjustPreview(index, direction);
            }
        });
        hudView.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                int[] c = cutoutInsets(insets);
                hudView.setCutoutInsets(c[0], c[1], c[2], c[3]);
                return insets;
            }
        });
        monitorContainer.addView(hudView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(monitorContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        wireMonitorControls();
    }

    private void wireMonitorControls() {
        monitorView.setOnZoomListener(new MonitorView.OnZoomListener() {
            @Override
            public void onZoomChanged(float zoom) {
                if (!monitorActive) return;
                syncHudState();
            }
        });
        monitorView.setOnTapFocusListener(new MonitorView.OnTapFocusListener() {
            @Override
            public boolean onTapFocus(float nx, float ny) {
                return handleTapFocus(nx, ny);
            }
        });
        monitorView.setOnTapFocusBlockedListener(new MonitorView.OnTapFocusBlockedListener() {
            @Override
            public void onTapFocusBlocked() {
                focusBlockedNotice();
            }
        });
        monitorView.setOnRevealHudListener(new MonitorView.OnRevealHudListener() {
            @Override
            public void onRevealHud() {
                revealHud();
            }
        });
    }

    // ------------------------------------------------------------------
    // Monitor screen: state sync (HudState -> HudView) and HUD actions
    // ------------------------------------------------------------------

    /** Resets every monitor toggle and the HUD to v0.2.2 defaults (fill ON, auto-backup OFF). */
    private void resetMonitorTogglesUi() {
        if (monitorView == null) return;
        activeTab = TAB_PHOTO;
        hudHidden = false;
        tapFocusEnabled = true;
        loupeEnabled = true;
        lastPreviewAt = 0;
        changing = -1;
        controls = null;
        verifyIndex = -1;
        manualGuard = false;
        monitorView.setLocalLoupe(false);
        autoBackup = false; // default OFF (v0.2.1/v0.2.2)
        photoTimerSec = 0;
        photoGuideIdx = 0;
        videoGuideIdx = 0;
        recording = false;
        cameraStopUnconfirmed = false;
        movieInFlight = false;
        shutterInFlight = false;
        focusInFlight = false;
        camRecStartMs = 0L;
        phoneRecording = false;
        phoneFinishing = false;
        phoneAcceptingFrames = false;
        phoneAutoStarted = false;
        phoneRecStartMs = 0L;
        phoneRecorder = null;
        lastFreeBytes = -1L;
        lastFreeBytesAt = 0L;
        stopCountdownQuietly();
        lastFrameW = 0;
        lastFrameH = 0;
        lastFps = 0;
        lastHistUpdateAt = 0L;
        monitorView.setGridMode(0);
        monitorView.setPeaking(false);
        monitorView.setZebra(false);
        monitorView.setShowHistogram(false);
        monitorView.setFillMode(true); // v0.2.2: 1x default is "Заполнить" (crop, edge-to-edge)
        monitorView.setTapFocusBlocked(false);
        monitorView.setTapFocusEnabled(true);
        monitorView.setHudHidden(false);
        monitorView.setGuideAspect(0f);
        monitorView.clearCountdown();
        monitorView.clearFocusMark();
        monitorView.resetZoom();
        if (hudView != null) hudView.clearOsd();
        syncHudState();
    }

    /** Fills the HudState snapshot (strings prepared here) and pushes it to HudView. */
    private void syncHudState() {
        if (hudView == null || monitorView == null) return;
        monitorView.setTapFocusBlocked(isTapFocusBlocked());
        boolean loupe = loupeMode() && !movieInFlight && !countdownActive && changing < 0 && !shutterInFlight;
        monitorView.setLocalLoupe(loupe && loupeEnabled);
        long now = SystemClock.elapsedRealtime();
        HudState s = hudState;
        s.tab = activeTab;
        s.locked = isTabLocked();
        s.frozen = isUiFrozen();
        s.countdownActive = countdownActive;
        s.clean = hudHidden;
        s.controls = !recording && !movieInFlight && !phoneRecording && !phoneFinishing && controls != null
                && controls.available() ? controls : null;
        s.changing = changing;
        s.gridMode = monitorView.getGridMode();
        s.guideOn = activeGuideRatio() > 0.01f;
        s.fill = monitorView.isFillMode();
        s.peaking = monitorView.isPeaking();
        s.zebra = monitorView.isZebra();
        s.histogram = monitorView.isShowHistogram();
        if (loupe) s.afState = loupeEnabled ? HudState.AF_LOUPE : HudState.AF_LOUPE_OFF;
        else if (isTapFocusBlocked()) s.afState = HudState.AF_BLOCKED;
        else s.afState = tapFocusEnabled ? HudState.AF_ON : HudState.AF_OFF;
        float zoom = monitorView.getZoom();
        s.zoomActive = zoom > 1.05f;
        s.zoomText = s.zoomActive ? String.format(Locale.US, "%.1fx", zoom) : null;
        if (phoneAutoStarted && phoneRecording && !phoneFinishing) s.autoBackupState = HudState.AB_ACTIVE;
        else if (isAutoBackupLocked()) s.autoBackupState = HudState.AB_BLOCKED;
        else s.autoBackupState = autoBackup ? HudState.AB_ON : HudState.AB_OFF;
        s.timerSec = photoTimerSec;
        s.timerValue = photoTimerSec > 0 ? (photoTimerSec + "с") : null;
        if (countdownActive || movieInFlight) s.recTelState = HudState.RT_BLOCKED;
        else if (phoneRecording && !phoneAutoStarted) s.recTelState = HudState.RT_REC;
        else s.recTelState = HudState.RT_IDLE;
        if (activeTab == TAB_PHOTO) {
            if (!countdownActive && shutterInFlight) s.primaryState = HudState.PRIM_PHOTO_SHUTTER;
            else s.primaryState = HudState.PRIM_PHOTO_IDLE;
        } else {
            if (movieInFlight) {
                s.primaryState = recording ? HudState.PRIM_VIDEO_STOPPING : HudState.PRIM_VIDEO_STARTING;
            } else if (recording) {
                s.primaryState = cameraStopUnconfirmed ? HudState.PRIM_VIDEO_WARN : HudState.PRIM_VIDEO_REC;
            } else if (phoneFinishing) {
                s.primaryState = HudState.PRIM_VIDEO_DISABLED;
            } else {
                s.primaryState = HudState.PRIM_VIDEO_IDLE;
            }
        }
        // Recording timers
        s.camActive = recording;
        s.camWarn = cameraStopUnconfirmed;
        if (recording) {
            String ct = fmtElapsed(camRecStartMs > 0L ? now - camRecStartMs : 0L);
            s.cleanCamText = ct;
            s.camText = (cameraStopUnconfirmed ? "! КАМЕРА " : "КАМЕРА ") + ct;
        } else {
            s.camText = null;
            s.cleanCamText = null;
        }
        if (phoneFinishing) {
            s.phoneMode = HudState.PHONE_SAVING;
            s.phoneText = "СОХРАНЕНИЕ…";
            s.cleanPhoneText = "СОХРАНЕНИЕ…";
        } else if (phoneRecording) {
            String pt = fmtElapsed(phoneRecStartMs > 0L ? now - phoneRecStartMs : 0L);
            if (phoneAutoStarted) {
                s.phoneMode = HudState.PHONE_BACKUP;
                s.phoneText = "БЭКАП " + pt;
                s.cleanPhoneText = "БЭКАП " + pt;
            } else {
                s.phoneMode = HudState.PHONE_PHONE;
                s.phoneText = "ТЕЛЕФОН " + pt;
                s.cleanPhoneText = "ТЕЛ " + pt;
            }
        } else {
            s.phoneMode = HudState.PHONE_NONE;
            s.phoneText = null;
            s.cleanPhoneText = null;
        }
        // Status row
        boolean live = lastFrameW > 0 && lastFrameH > 0;
        s.live = live;
        s.fpsText = (live && lastFps > 0) ? String.format(Locale.US, "%.1f", lastFps) : null;
        s.resText = live ? (lastFrameW + "×" + lastFrameH) : null;
        s.batteryPct = batteryPct;
        s.pctText = (batteryPct >= 0 && batteryPct <= 100) ? (batteryPct + "%") : null;
        boolean showFree = phoneRecording || phoneFinishing;
        s.showFree = showFree;
        s.freeText = (showFree && lastFreeBytes > 0L)
                ? String.format(Locale.US, "%.1f ГБ", lastFreeBytes / 1073741824.0) : null;
        hudView.setState(s);
    }

    /** Histogram snapshot for HudView at most 4 times per second (250 ms throttle). */
    private void updateHistogramSnapshot(boolean force) {
        if (hudView == null || monitorView == null) return;
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastHistUpdateAt < 240L) return;
        lastHistUpdateAt = now;
        boolean enabled = monitorView.isShowHistogram();
        boolean valid = enabled && monitorView.copyHistogram(histBins);
        float clip = valid ? monitorView.getClipHighPercent() : 0f;
        hudView.setHistogram(valid, histBins, clip);
    }

    private boolean isTabLocked() {
        return recording || phoneRecording || phoneFinishing || movieInFlight
                || shutterInFlight || countdownActive || focusInFlight || changing >= 0;
    }

    private float activeGuideRatio() {
        return activeTab == TAB_PHOTO ? PHOTO_GUIDE_RATIOS[photoGuideIdx] : VIDEO_GUIDE_RATIOS[videoGuideIdx];
    }

    private String activeGuideLabel() {
        return activeTab == TAB_PHOTO ? PHOTO_GUIDE_LABELS[photoGuideIdx] : VIDEO_GUIDE_LABELS[videoGuideIdx];
    }

    private void applyActiveGuide() {
        if (monitorView != null) monitorView.setGuideAspect(activeGuideRatio());
    }

    private void selectTab(int tab) {
        if (!monitorActive || tab == activeTab) return;
        if (isTabLocked()) {
            if (recording || phoneRecording || phoneFinishing) {
                showOsd("ИДЁТ ЗАПИСЬ. СНАЧАЛА ОСТАНОВИТЕ", OSD_AMBER);
            } else {
                showOsd("ИДЁТ ОПЕРАЦИЯ…", OSD_AMBER);
            }
            return;
        }
        activeTab = tab;
        applyActiveGuide();
        Native.nativeLog("app: tab=" + (tab == TAB_PHOTO ? "photo" : "video"));
        syncHudState();
    }

    // The UI owns admission. A fresh D212 is required even for a single step:
    // cached startup values may have changed across capture or movie transitions.
    private void adjustPreview(int index, int dir) {
        if (index < 0 || index >= MonitorControls.COUNT || Math.abs(dir) > 1 || !resumed
                || !monitorActive || !readerRunning || busy || destroyed || hudHidden || isTabLocked()
                || cameraStopUnconfirmed || controls == null || !controls.available()) return;
        if (lastPreviewAt == 0) {
            showOsd("ЖДЁМ ПЕРВЫЙ КАДР", OSD_AMBER);
            return;
        }
        final MonitorControls shown = controls;
        if (verifyIndex >= 0 && dir != 0) {
            showOsd("ДЛЯ СВЕРКИ НАЖМИТЕ " + MonitorControls.label(verifyIndex), OSD_AMBER);
            return;
        }
        final int token = previewToken;
        final int session = sessionId;
        final boolean wasManual = manualGuard;
        final String label = MonitorControls.label(index);
        changing = index;
        syncHudState();
        // Also bound time spent waiting for a stalled frame to release the mutex.
        final Runnable timeout = () -> {
            if (currentMonitor(session) && changing == index && !busy) {
                Native.nativeAbort();
                finishMonitor("Нет ответа при настройке " + label + ". Проверьте камеру.", CONNECT_ERR);
            }
        };
        main.postDelayed(timeout, 14000);
        boolean queued = runBg(() -> {
            MonitorControls actual = shown;
            boolean confirmed = false;
            boolean attempted = false;
            boolean protectMf = wasManual;
            int rc = -4005;
            String message = "НАСТРОЙКА ОТМЕНЕНА";
            try {
                if (!currentMonitor(session) || !resumed) return;
                byte[] data = new byte[65536];
                rc = Native.adjustPreview(0x902B, 0, 0, data, token);
                if (rc < 4 || rc > data.length || !currentMonitor(session) || !resumed) {
                    message = rc == -4008 ? "КАНАЛ ЗАНЯТ · БЕЗ ИЗМЕНЕНИЙ" : "НЕТ СПИСКА НАСТРОЕК";
                    return;
                }
                byte[] descriptor = java.util.Arrays.copyOf(data, rc);
                rc = Native.adjustPreview(0, 0, 0, data, token);
                message = "НЕТ ДАННЫХ " + label;
                if (rc > 0 && rc <= data.length) {
                    MonitorControls live = new MonitorControls(descriptor, java.util.Arrays.copyOf(data, rc), true);
                    if (live.manualFocus()) protectMf = true;
                    else if (live.autofocusKnown()) protectMf = false;
                    if (live.available() && live.has(index)) {
                        actual = live;
                        MonitorControls.Change request = live.plan(index, dir);
                        if (dir == 0) {
                            message = label + " " + live.value(index) + (live.editable(index) ? "  − / +" : " · ПРОСМОТР");
                            confirmed = true;
                        } else if (!live.sameValue(index, shown)) {
                            message = label + " ОБНОВЛЕНО · БЕЗ ЗАПИСИ";
                        } else if (request == null) {
                            message = label + (live.editable(index) ? " · ПРЕДЕЛ" : " · ТОЛЬКО ЧТЕНИЕ");
                        } else if (!currentMonitor(session) || !resumed) {
                            message = "НАСТРОЙКА ОТМЕНЕНА";
                        } else {
                            attempted = true;
                            rc = Native.adjustPreview(request.code, request.value, request.size, data, token);
                            if (rc == -4008) attempted = false; // rejected before SET/STEP, not a failed readback
                            message = label + " · ПРОВЕРЬТЕ ЗНАЧЕНИЕ";
                            if (rc > 0 && rc <= data.length) {
                                MonitorControls result = live.refreshed(java.util.Arrays.copyOf(data, rc));
                                if (result.manualFocus()) protectMf = true;
                                else if (result.autofocusKnown()) protectMf = false;
                                // X-A5 can ACK while the first D212 still echoes the old value.
                                // One delayed read only, never a second SET or step.
                                if (result.sameValue(index, live) && currentMonitor(session) && resumed) {
                                    actual = result;
                                    try { Thread.sleep(300); }
                                    catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); return; }
                                    if (!currentMonitor(session) || !resumed || token != previewToken) return;
                                    rc = Native.adjustPreview(0, 0, 0, data, token);
                                    Native.nativeLog("preview " + label + " delayed read bytes/rc=" + rc);
                                    if (rc <= 0 || rc > data.length) return;
                                    result = live.refreshed(java.util.Arrays.copyOf(data, rc));
                                    if (result.manualFocus()) protectMf = true;
                                    else if (result.autofocusKnown()) protectMf = false;
                                }
                                if (result.available() && result.has(index)) {
                                    actual = result;
                                    confirmed = result.matches(request, live);
                                    message = label + " " + result.value(index) + (confirmed ? "" : " · НЕ ПОДТВЕРЖДЕНО");
                                }
                            }
                        }
                    }
                }
                if (rc == -4007 || (attempted && rc == 0)) message = label + " · НЕТ ПРОВЕРКИ, НАЖМИТЕ ДЛЯ СВЕРКИ";
                else if (rc == -4008) message = "КАНАЛ ЗАНЯТ · БЕЗ ИЗМЕНЕНИЙ";
                else if (rc < 0) message = label + " · ОШИБКА " + (rc <= -8192 ? formatRc(-rc) : rc);
            } catch (RuntimeException ex) {
                Native.nativeLog("preview adjustment failed: " + ex.getClass().getSimpleName());
                message = "ОШИБКА ЧТЕНИЯ " + label;
            } finally {
                final MonitorControls updated = actual;
                final boolean success = confirmed;
                final boolean sent = attempted;
                final boolean keepOpen = dir != 0 && !sent && rc == -4008;
                final boolean keepMf = protectMf;
                final String status = message;
                Native.nativeLog("preview " + label + " dir=" + dir + " attempted=" + attempted
                        + " rc/bytes=" + rc + " confirmed=" + confirmed + " value=" + actual.value(index));
                main.post(() -> {
                    main.removeCallbacks(timeout);
                    if (!currentMonitor(session) || changing != index) return;
                    changing = -1;
                    controls = updated;
                    manualGuard = keepMf;
                    if (sent && !success) verifyIndex = index;
                    if (dir == 0 && success && index == verifyIndex) verifyIndex = -1;
                    syncHudState();
                    if (resumed && token == previewToken) hudView.selectAdjustment(success || keepOpen ? index : -1);
                    showOsd(status, success ? OSD_WHITE : OSD_AMBER);
                });
            }
        });
        if (!queued) {
            main.removeCallbacks(timeout);
            changing = -1;
            syncHudState();
        }
    }

    /** All HUD glyph taps arrive here from HudView (DESIGN-v0.2.2 section 16.3). */
    private void onHudAction(int action) {
        if (!monitorActive || busy || destroyed || isFinishing() || isDestroyed()) return;
        if (changing >= 0 && action != HudView.ACT_EXIT) return;
        switch (action) {
            case HudView.ACT_TAB_PHOTO:
                selectTab(TAB_PHOTO);
                break;
            case HudView.ACT_TAB_VIDEO:
                selectTab(TAB_VIDEO);
                break;
            case HudView.ACT_GRID: {
                if (isUiFrozen()) return;
                int gm = (monitorView.getGridMode() + 1) % 4;
                monitorView.setGridMode(gm);
                Native.nativeLog("app: grid mode=" + gm);
                showOsd(GRID_OSD[gm], OSD_WHITE);
                syncHudState();
                break;
            }
            case HudView.ACT_FRAME: {
                if (isUiFrozen()) return;
                if (activeTab == TAB_PHOTO) {
                    photoGuideIdx = (photoGuideIdx + 1) % PHOTO_GUIDE_LABELS.length;
                } else {
                    videoGuideIdx = (videoGuideIdx + 1) % VIDEO_GUIDE_LABELS.length;
                }
                applyActiveGuide();
                String lab = activeGuideLabel();
                Native.nativeLog("app: guide " + (activeTab == TAB_PHOTO ? "photo" : "video") + " = " + lab);
                showOsd("КАДР " + lab.toUpperCase(Locale.US), OSD_WHITE);
                syncHudState();
                break;
            }
            case HudView.ACT_SCALE: {
                if (isUiFrozen()) return;
                boolean fillNow = !monitorView.isFillMode();
                monitorView.setFillMode(fillNow);
                Native.nativeLog("app: fillMode=" + fillNow);
                showOsd(fillNow ? "МАСШТАБ ЗАПОЛНИТЬ" : "МАСШТАБ ВПИСАТЬ", OSD_WHITE);
                syncHudState();
                break;
            }
            case HudView.ACT_PEAKING: {
                if (isUiFrozen()) return;
                boolean v = !monitorView.isPeaking();
                monitorView.setPeaking(v);
                Native.nativeLog("app: peaking=" + v);
                showOsd(v ? "ПИКИНГ ВКЛ" : "ПИКИНГ ВЫКЛ", OSD_WHITE);
                syncHudState();
                break;
            }
            case HudView.ACT_ZEBRA: {
                if (isUiFrozen()) return;
                boolean v = !monitorView.isZebra();
                monitorView.setZebra(v);
                Native.nativeLog("app: zebra=" + v);
                showOsd(v ? "ЗЕБРА ВКЛ" : "ЗЕБРА ВЫКЛ", OSD_WHITE);
                syncHudState();
                break;
            }
            case HudView.ACT_HISTOGRAM: {
                if (isUiFrozen()) return;
                boolean v = !monitorView.isShowHistogram();
                monitorView.setShowHistogram(v);
                Native.nativeLog("app: histogram=" + v);
                showOsd(v ? "ГИСТОГРАММА ВКЛ" : "ГИСТОГРАММА ВЫКЛ", OSD_WHITE);
                updateHistogramSnapshot(true);
                syncHudState();
                break;
            }
            case HudView.ACT_AF: {
                if (isUiFrozen()) return;
                if (loupeMode()) {
                    loupeEnabled = !loupeEnabled;
                    showOsd(loupeEnabled ? "ЛУПА ПО ТАПУ" : "ЛУПА ВЫКЛ", OSD_WHITE);
                    syncHudState();
                    return;
                }
                if (isTapFocusBlocked()) {
                    focusBlockedNotice();
                    return;
                }
                tapFocusEnabled = !tapFocusEnabled;
                monitorView.setTapFocusEnabled(tapFocusEnabled);
                Native.nativeLog("app: tapFocus=" + tapFocusEnabled);
                showOsd(tapFocusEnabled ? "ТАЧ-ФОКУС ВКЛ" : "ТАЧ-ФОКУС ВЫКЛ", OSD_WHITE);
                syncHudState();
                break;
            }
            case HudView.ACT_RESET_ZOOM: {
                if (isUiFrozen()) return;
                if (monitorView.getZoom() <= 1.05f) return;
                monitorView.resetZoom();
                showOsd("ЗУМ 1.0×", OSD_WHITE);
                syncHudState();
                break;
            }
            case HudView.ACT_AUTO_BACKUP: {
                if (isUiFrozen()) return;
                if (isAutoBackupLocked()) {
                    showOsd("АВТО-БЭКАП НЕДОСТУПЕН В ЗАПИСИ", OSD_AMBER);
                    return;
                }
                autoBackup = !autoBackup;
                Native.nativeLog("app: autoBackup=" + autoBackup);
                showOsd(autoBackup ? "АВТО-БЭКАП ВКЛ" : "АВТО-БЭКАП ВЫКЛ", OSD_WHITE);
                syncHudState();
                break;
            }
            case HudView.ACT_SAVE: {
                if (isUiFrozen()) return;
                saveCurrentFrame();
                break;
            }
            case HudView.ACT_TIMER: {
                if (isUiFrozen()) return;
                int idx = 0;
                for (int i = 0; i < TIMER_OPTIONS.length; i++) {
                    if (TIMER_OPTIONS[i] == photoTimerSec) {
                        idx = i;
                        break;
                    }
                }
                photoTimerSec = TIMER_OPTIONS[(idx + 1) % TIMER_OPTIONS.length];
                Native.nativeLog("app: photo timer=" + photoTimerSec);
                showOsd(photoTimerSec <= 0 ? "ТАЙМЕР ВЫКЛ" : ("ТАЙМЕР " + photoTimerSec + " с"), OSD_WHITE);
                syncHudState();
                break;
            }
            case HudView.ACT_REC_TEL: {
                if (countdownActive || movieInFlight) return;
                onPhoneRecClick();
                break;
            }
            case HudView.ACT_PRIMARY: {
                if (activeTab == TAB_PHOTO) {
                    if (countdownActive) return;
                    onShutterClick();
                } else {
                    onCamRecClick();
                }
                break;
            }
            case HudView.ACT_CANCEL_COUNTDOWN:
                cancelCountdown();
                break;
            case HudView.ACT_LOG:
                if (isUiFrozen()) return;
                showLogDialog();
                break;
            case HudView.ACT_HIDE:
                if (countdownActive) return;
                hideHud();
                break;
            case HudView.ACT_EXIT:
                onExitClick();
                break;
            default:
                break;
        }
    }

    private void updateBatteryPct() {
        try {
            BatteryManager bm = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int p = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (p >= 0 && p <= 100) batteryPct = p;
            }
        } catch (Throwable ignored) {
        }
    }

    private void startTicker() {
        main.removeCallbacks(tickerRunnable);
        main.post(tickerRunnable);
    }

    private void stopTicker() {
        main.removeCallbacks(tickerRunnable);
    }

    // ------------------------------------------------------------------
    // Clean (HUD-less) mode: only frame + tiny timers, tap reveals HUD
    // ------------------------------------------------------------------

    private void hideHud() {
        if (!monitorActive || hudHidden || countdownActive) return;
        hudHidden = true;
        monitorView.setHudHidden(true);
        if (hudView != null) hudView.clearOsd();
        Native.nativeLog("app: HUD hidden");
        syncHudState();
    }

    private void revealHud() {
        if (!monitorActive || !hudHidden) return;
        hudHidden = false;
        monitorView.setHudHidden(false);
        Native.nativeLog("app: HUD revealed");
        syncHudState();
    }

    private void onExitClick() {
        if (busy) return;
        if (countdownActive) {
            cancelCountdown();
            return;
        }
        if (!monitorActive) return;
        boolean phoneOnlyRecording = !recording && phoneRecording && !phoneFinishing;
        if (recording || phoneOnlyRecording) {
            showExitConfirmDialog();
            return;
        }
        stopMonitor("Сеанс завершён.");
    }

    // ------------------------------------------------------------------
    // Tap-to-focus (experimental; blocked while the camera records a movie)
    // ------------------------------------------------------------------

    /** Returns true if the tap was accepted and the focus command was sent. */
    private boolean handleTapFocus(final float nx, final float ny) {
        if (!monitorActive || busy || hudHidden || !resumed) return false;
        if (destroyed || isFinishing() || isDestroyed()) return false;
        // Guard BEFORE any call into native focusPoint(): no 0x9026 while recording or
        // while a movie start/stop command is in flight.
        if (isTapFocusBlocked()) {
            focusBlockedNotice();
            return false;
        }
        if (!tapFocusEnabled || countdownActive) return false;
        if (focusInFlight) return false;
        final int gx = Math.max(1, Math.min(13, 1 + Math.round(nx * 12f)));
        final int gy = Math.max(1, Math.min(7, 1 + Math.round(ny * 6f)));
        focusInFlight = true;
        final int token = previewToken;
        final int sess = sessionId;
        Native.nativeLog(String.format(Locale.US, "app: focus tap nx=%.3f ny=%.3f -> gx=%d gy=%d", nx, ny, gx, gy));
        runBg(new Runnable() {
            @Override
            public void run() {
                if (!currentMonitor(sess)) return;
                final int rc = resumed ? Native.focusPoint(gx, gy, token) : -9;
                Native.nativeLog("app: focus point gx=" + gx + " gy=" + gy + " rc=" + formatRc(rc));
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed || isFinishing() || isDestroyed()) return;
                        if (sess != sessionId || !monitorActive) return;
                        focusInFlight = false;
                        if (rc == 0) {
                            monitorView.setFocusMarkResult(true);
                        } else if (rc == -4003) {
                            // Native refused because movie recording is active (safety net).
                            Native.nativeLog("app: focus refused by native (movie recording active)");
                            monitorView.clearFocusMark();
                            focusBlockedNotice();
                        } else {
                            monitorView.setFocusMarkResult(false);
                            showOsd("ТАЧ-ФОКУС НЕ ВЫПОЛНЕН", OSD_ERROR);
                            toast("Тач-фокус не сработал (код " + formatRc(rc) + ")");
                        }
                        syncHudState();
                    }
                });
            }
        });
        return true;
    }

    // ------------------------------------------------------------------
    // Save current frame as JPEG
    // ------------------------------------------------------------------

    private void saveCurrentFrame() {
        if (monitorView == null) return;
        final Bitmap copy = monitorView.getFrameCopy();
        if (copy == null) {
            toast("Нет кадра");
            showOsd("НЕТ КАДРА", OSD_AMBER);
            return;
        }
        final String fileName = "FujiMonitor_"
                + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date())
                + ".jpg";
        Native.nativeLog("app: save frame requested: " + fileName + " (" + copy.getWidth() + "x" + copy.getHeight() + ")");
        runBg(new Runnable() {
            @Override
            public void run() {
                String location = null;
                String error = null;
                int bytes = 0;
                try {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream(256 * 1024);
                    boolean ok = copy.compress(Bitmap.CompressFormat.JPEG, 95, baos);
                    if (!ok) throw new IOException("JPEG compress failed");
                    byte[] data = baos.toByteArray();
                    bytes = data.length;
                    location = writeFrameJpeg(fileName, data);
                } catch (Throwable t) {
                    error = t.getClass().getSimpleName() + ": " + t.getMessage();
                } finally {
                    try {
                        copy.recycle();
                    } catch (Throwable ignored) {
                    }
                }
                final String loc = location;
                final String err = error;
                final int written = bytes;
                if (loc != null) {
                    Native.nativeLog("app: frame saved: " + loc + " (" + written + " bytes)");
                } else {
                    Native.nativeLog("app: frame save failed: " + err);
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed || isFinishing() || isDestroyed()) return;
                        if (loc != null) {
                            toast("Кадр сохранён: " + loc);
                            showOsd("КАДР СОХРАНЁН", OSD_WHITE);
                        } else {
                            toast("Не удалось сохранить кадр: " + err);
                            showOsd("КАДР НЕ СОХРАНЁН", OSD_ERROR);
                        }
                    }
                });
            }
        });
    }

    private String writeFrameJpeg(String fileName, byte[] data) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/FujiMonitor");
            cv.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IOException("MediaStore insert returned null");
            boolean success = false;
            try {
                OutputStream os = getContentResolver().openOutputStream(uri);
                if (os == null) throw new IOException("openOutputStream returned null");
                try {
                    os.write(data);
                    os.flush();
                } finally {
                    try {
                        os.close();
                    } catch (IOException ignored) {
                    }
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                int updated = getContentResolver().update(uri, done, null, null);
                if (updated <= 0) {
                    // Do not leave a pending MediaStore row behind; the finally block deletes it.
                    throw new IOException("MediaStore update(IS_PENDING=0) returned " + updated);
                }
                success = true;
            } finally {
                if (!success) {
                    try {
                        getContentResolver().delete(uri, null, null);
                    } catch (Throwable ignored) {
                    }
                }
            }
            return "Pictures/FujiMonitor/" + fileName;
        }
        // API 26-28: app-specific external Pictures directory (no storage permission needed).
        File base = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        if (base == null) base = new File(getFilesDir(), "Pictures");
        File dir = new File(base, "FujiMonitor");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("mkdirs failed: " + dir);
        File out = new File(dir, fileName);
        FileOutputStream fos = new FileOutputStream(out);
        try {
            fos.write(data);
            fos.flush();
        } finally {
            try {
                fos.close();
            } catch (IOException ignored) {
            }
        }
        return out.getAbsolutePath();
    }

    // ------------------------------------------------------------------
    // Photo self-timer and capture
    // ------------------------------------------------------------------

    private void startCountdown(int sec) {
        countdownActive = true;
        countdownRemaining = sec;
        if (monitorView != null) {
            monitorView.setTapFocusEnabled(false);
            monitorView.setCountdown(sec, sec);
        }
        if (hudView != null) hudView.clearOsd();
        syncHudState();
        main.removeCallbacks(countdownTickRunnable);
        main.postDelayed(countdownTickRunnable, 1000);
        Native.nativeLog("app: photo timer countdown started: " + sec + "s");
    }

    private void stopCountdownQuietly() {
        main.removeCallbacks(countdownTickRunnable);
        countdownActive = false;
        countdownRemaining = 0;
        if (monitorView != null) {
            monitorView.clearCountdown();
            monitorView.setTapFocusEnabled(tapFocusEnabled);
        }
    }

    private void cancelCountdown() {
        if (!countdownActive) return;
        stopCountdownQuietly();
        Native.nativeLog("app: photo timer countdown cancelled");
        syncHudState();
    }

    private void onShutterClick() {
        if (!monitorActive || busy) return;
        if (countdownActive) {
            cancelCountdown();
            return;
        }
        if (shutterInFlight) return;
        if (focusInFlight) {
            toast("Идёт фокус, подождите…");
            return;
        }
        if (recording) {
            // X-A5 ignores InitiateCapture while recording video; sending it would
            // block the command socket until timeout. Stop movie first.
            toast("Сначала остановите запись видео (кнопка «СТОП»).");
            return;
        }
        if (movieInFlight) {
            toast("Идёт операция…");
            return;
        }
        if (photoTimerSec > 0) {
            startCountdown(photoTimerSec);
            return;
        }
        triggerCapture();
    }

    private void triggerCapture() {
        if (!monitorActive || busy || shutterInFlight || changing >= 0) return;
        if (focusInFlight) {
            // Never queue a capture behind a focus PTP command: just tell the user to wait.
            toast("Идёт фокус, подождите…");
            return;
        }
        if (recording) {
            toast("Сначала остановите запись видео (кнопка «СТОП»).");
            return;
        }
        if (movieInFlight) {
            toast("Идёт операция…");
            return;
        }
        shutterInFlight = true;
        syncHudState();
        final int sess = sessionId;
        Native.nativeLog("app: shutter pressed");
        runBg(new Runnable() {
            @Override
            public void run() {
                if (!currentMonitor(sess)) return;
                final int rc = Native.capture();
                Native.nativeLog("app: capture rc=" + formatRc(rc));
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed || isFinishing() || isDestroyed()) return;
                        if (sess != sessionId || !monitorActive) return;
                        shutterInFlight = false;
                        if (rc == 0) {
                            monitorView.flash();
                            showOsd("СПУСК ВЫПОЛНЕН", OSD_WHITE);
                        } else {
                            showOsd("СПУСК НЕ ВЫПОЛНЕН", OSD_ERROR);
                            toast("Спуск не выполнен (код " + formatRc(rc) + "). Подробности в журнале.");
                        }
                        syncHudState();
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------
    // Camera movie recording
    // ------------------------------------------------------------------

    private void onCamRecClick() {
        if (!monitorActive || busy || countdownActive) return;
        if (movieInFlight) return;
        if (recording) { requestMovie(false); return; }
        if (focusInFlight) {
            toast("Идёт фокус, подождите…");
            return;
        }
        if (phoneFinishing) {
            toast("Идёт сохранение бэкапа, подождите…");
            return;
        }
        requestMovie(true);
    }

    private void requestMovie(final boolean start) {
        if (!monitorActive || busy || movieInFlight || changing >= 0) return;
        movieInFlight = true;
        if (start) cameraStopUnconfirmed = false;
        final int sess = sessionId;
        Native.nativeLog("app: movie " + (start ? "start" : "stop") + " requested");
        syncHudState();
        runBg(new Runnable() {
            @Override
            public void run() {
                if (!currentMonitor(sess)) return;
                int rc = Native.movie(start);
                if (start && (rc == RC_MOVIE_BUSY_1 || rc == RC_MOVIE_BUSY_2)) {
                    // Camera is often still busy for a moment after a photo.
                    Native.nativeLog("app: movie start busy (code " + formatRc(rc) + "), retrying in "
                            + MOVIE_START_RETRY_DELAY_MS + " ms");
                    try {
                        Thread.sleep(MOVIE_START_RETRY_DELAY_MS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    if (!currentMonitor(sess) || Thread.currentThread().isInterrupted()) {
                        Native.nativeLog("app: movie start retry skipped (session ended)");
                        return;
                    }
                    rc = Native.movie(true);
                    Native.nativeLog("app: movie start retry rc=" + formatRc(rc));
                } else if (!start) {
                    Native.nativeLog("app: movie stop rc=" + formatRc(rc));
                }
                final int frc = rc;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed || isFinishing() || isDestroyed()) return;
                        onMovieResult(start, frc, sess);
                    }
                });
            }
        });
    }

    private void onMovieResult(boolean start, int rc, int sess) {
        if (destroyed || isFinishing() || isDestroyed()) return;
        if (sess != sessionId || !monitorActive) return;
        movieInFlight = false;
        if (start) {
            if (rc == 0) {
                recording = true;
                cameraStopUnconfirmed = false;
                camRecStartMs = SystemClock.elapsedRealtime();
                Native.nativeLog("app: movie started ok");
                toast("Запись видео начата");
                if (autoBackup && !phoneRecording && !phoneFinishing) {
                    startPhoneRecording(true);
                }
            } else {
                Native.nativeLog("app: movie start failed rc=" + formatRc(rc));
                toast("Не удалось начать запись (камера занята?). Код " + formatRc(rc) + ". Подробности в журнале.");
            }
        } else {
            if (rc == 0) {
                recording = false;
                cameraStopUnconfirmed = false;
                camRecStartMs = 0L;
                Native.nativeLog("app: movie stopped ok");
                toast("Запись остановлена");
                // Auto-backup stops with the camera; a manual "REC ТЕЛ." recording keeps running.
                if (autoBackup && phoneRecording && !phoneFinishing && phoneAutoStarted) {
                    stopPhoneRecording();
                }
            } else {
                // Do not clear recording: the camera most likely is still recording.
                recording = true;
                cameraStopUnconfirmed = true;
                Native.nativeLog("app: movie stop failed rc=" + formatRc(rc) + " (recording unconfirmed)");
                showOsd("СТОП НЕ ПОДТВЕРЖДЁН", OSD_AMBER);
                toast("Не удалось остановить запись (код " + formatRc(rc) + "). Камера, скорее всего, ещё пишет: нажмите «СТОП» ещё раз или завершите сеанс.");
            }
        }
        syncHudState();
    }

    // ------------------------------------------------------------------
    // Phone backup recording
    // ------------------------------------------------------------------

    private void onPhoneRecClick() {
        if (!monitorActive || busy || countdownActive) return;
        if (movieInFlight) return;
        if (phoneRecording && phoneAutoStarted) {
            // The automatic backup belongs to the camera recording: a tap on the manual
            // REC ТЕЛ. glyph must never stop it silently. Only camera stop ends it.
            showOsd(phoneFinishing ? "ИДЁТ СОХРАНЕНИЕ БЭКАПА" : "АВТО-БЭКАП УЖЕ ИДЁТ", OSD_AMBER);
            return;
        }
        if (phoneFinishing) return;
        if (phoneRecording) stopPhoneRecording();
        else startPhoneRecording(false);
    }

    /**
     * @param auto true when started automatically together with camera movie recording
     *             (auto-backup), false when the user pressed "REC ТЕЛ." manually.
     */
    private void startPhoneRecording(final boolean auto) {
        if (!monitorActive || busy || phoneRecording || phoneFinishing) return;
        long free = 0L;
        try {
            free = PhoneRecorder.freeBytes(this);
        } catch (Throwable t) {
            Native.nativeLog("app: phone rec freeBytes error: " + t);
        }
        lastFreeBytes = free;
        lastFreeBytesAt = SystemClock.elapsedRealtime();
        if (free < PHONE_MIN_FREE_BYTES) {
            Native.nativeLog("app: phone rec blocked: low space (" + (free / (1024 * 1024)) + " MB)");
            toast("Мало места для записи на телефон");
            showOsd("МАЛО МЕСТА ДЛЯ ЗАПИСИ НА ТЕЛЕФОН", OSD_AMBER);
            syncHudState();
            return;
        }

        final int gen = ++phoneGen;
        PhoneRecorder.Callback cb = new PhoneRecorder.Callback() {
            @Override
            public void onStarted(int width, int height) {
                if (gen != phoneGen) return;
                if (destroyed || isFinishing() || isDestroyed()) return;
                Native.nativeLog("app: phone rec started " + width + "x" + height);
            }

            @Override
            public void onSaved(String location, long sizeBytes, long durationMs, int frames) {
                if (gen != phoneGen) {
                    Native.nativeLog("app: phone rec onSaved ignored (stale)");
                    return;
                }
                if (destroyed || isFinishing() || isDestroyed()) return;
                phoneGen++;
                phoneRecording = false;
                phoneFinishing = false;
                phoneAcceptingFrames = false;
                phoneAutoStarted = false;
                phoneRecorder = null;
                phoneRecStartMs = 0L;
                Native.nativeLog(String.format(Locale.US,
                        "app: phone rec saved: %s, %.1f MB, %.1f s, %d frames",
                        location, sizeBytes / 1048576.0, durationMs / 1000.0, frames));
                toast("Бэкап сохранён: Movies/FujiMonitor");
                syncHudState();
            }

            @Override
            public void onError(String message) {
                if (gen != phoneGen) {
                    Native.nativeLog("app: phone rec onError ignored (stale): " + message);
                    return;
                }
                if (destroyed || isFinishing() || isDestroyed()) return;
                final boolean wasAuto = phoneAutoStarted;
                phoneGen++;
                phoneRecording = false;
                phoneFinishing = false;
                phoneAcceptingFrames = false;
                phoneAutoStarted = false;
                phoneRecorder = null;
                phoneRecStartMs = 0L;
                // Only an auto-started backup disables autoBackup; a manual "REC ТЕЛ."
                // failure must not change the user's auto-backup setting.
                if (wasAuto) autoBackup = false;
                Native.nativeLog("app: phone rec error: " + message
                        + (wasAuto ? " (auto-backup; autoBackup disabled)"
                                   : " (manual recording; autoBackup=" + autoBackup + ")"));
                toast("Бэкап: " + message);
                syncHudState();
            }
        };

        PhoneRecorder rec;
        try {
            rec = new PhoneRecorder(this, cb);
        } catch (Throwable t) {
            phoneGen++;
            if (auto) autoBackup = false;
            Native.nativeLog("app: phone rec create error: " + t
                    + (auto ? " (auto-backup; autoBackup disabled)" : " (manual)"));
            toast("Бэкап: " + t.getMessage());
            syncHudState();
            return;
        }

        Native.nativeLog("app: phone rec starting (free " + (free / (1024 * 1024)) + " MB, autoBackup="
                + autoBackup + ", auto=" + auto + ")");
        phoneRecorder = rec;
        phoneRecording = true;
        phoneFinishing = false;
        phoneAcceptingFrames = false;
        phoneAutoStarted = auto;
        phoneRecStartMs = SystemClock.elapsedRealtime();
        try {
            rec.start();
            // Start offering frames only after start() returned (it is non-blocking).
            if (gen == phoneGen && phoneRecording && !phoneFinishing) {
                phoneAcceptingFrames = true;
            }
        } catch (Throwable t) {
            Native.nativeLog("app: phone rec start error: " + t);
            phoneGen++;
            phoneRecording = false;
            phoneFinishing = false;
            phoneAcceptingFrames = false;
            phoneAutoStarted = false;
            phoneRecStartMs = 0L;
            phoneRecorder = null;
            if (auto) autoBackup = false;
            toast("Бэкап: " + t.getMessage());
        }
        syncHudState();
    }

    private void stopPhoneRecording() {
        if (!phoneRecording || phoneFinishing) return;
        PhoneRecorder rec = phoneRecorder;
        final boolean wasAuto = phoneAutoStarted;
        phoneAcceptingFrames = false;
        phoneFinishing = true;
        Native.nativeLog("app: phone rec stop requested");
        if (rec != null) {
            try {
                rec.stop();
            } catch (Throwable t) {
                Native.nativeLog("app: phone rec stop error: " + t);
                phoneGen++;
                phoneRecording = false;
                phoneFinishing = false;
                phoneAcceptingFrames = false;
                phoneAutoStarted = false;
                phoneRecStartMs = 0L;
                if (wasAuto) autoBackup = false;
                toast("Бэкап: " + t.getMessage());
            }
        } else {
            phoneFinishing = false;
            phoneRecording = false;
            phoneAutoStarted = false;
        }
        syncHudState();
    }

    // ------------------------------------------------------------------
    // Wi-Fi / network helpers
    // ------------------------------------------------------------------

    private static boolean isTunnelInterface(String iface) {
        if (iface == null) return false;
        String n = iface.toLowerCase(Locale.US);
        return n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("wg")
                || n.startsWith("ipsec") || n.startsWith("dummy");
    }

    /**
     * Returns the real Wi-Fi STA network, never a VPN/tunnel network. Android VPN
     * networks (V2Ray/Happ/Shadowsocks etc.) also report the underlying Wi-Fi
     * transport in their NetworkCapabilities, but their LinkProperties belong to
     * tun0 (e.g. 26.26.26.1/30). Picking such a network was the cause of the
     * "26.26.26.1/30, gateway none" false "not camera" message.
     */
    private Network findWifiNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return null;
            Network[] networks = cm.getAllNetworks();
            if (networks == null) return null;
            Network best = null;
            int bestScore = -1;
            for (Network n : networks) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps == null) continue;
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
                int score = 0;
                LinkProperties lp = cm.getLinkProperties(n);
                if (lp != null) {
                    String iface = lp.getInterfaceName();
                    if (isTunnelInterface(iface)) continue;
                    if (iface != null) {
                        String l = iface.toLowerCase(Locale.US);
                        if (l.startsWith("wlan") || l.startsWith("wifi")) score += 2;
                    }
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        InetAddress a = la.getAddress();
                        if (a instanceof Inet4Address && !a.isLinkLocalAddress() && !a.isLoopbackAddress()) {
                            score += 1;
                            String ip = a.getHostAddress();
                            if (ip != null && isInSameSubnet(ip, la.getPrefixLength(), CAMERA_IP)) score += 10;
                            break;
                        }
                    }
                }
                if (score > bestScore) {
                    bestScore = score;
                    best = n;
                }
            }
            return best;
        } catch (Throwable t) {
            Native.nativeLog("app: findWifiNetwork error: " + t);
        }
        return null;
    }

    private boolean isVpnActive() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network[] networks = cm.getAllNetworks();
            if (networks == null) return false;
            for (Network n : networks) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static long parseIpv4(String s) {
        if (s == null) return -1;
        String[] parts = s.split("\\.");
        if (parts.length != 4) return -1;
        long v = 0;
        try {
            for (String p : parts) {
                int n = Integer.parseInt(p);
                if (n < 0 || n > 255) return -1;
                v = (v << 8) | n;
            }
        } catch (NumberFormatException e) {
            return -1;
        }
        return v & 0xFFFFFFFFL;
    }

    /** True if target is in the same IPv4 subnet as ip/prefixLen (prefixLen 0..32). */
    private static boolean isInSameSubnet(String ip, int prefixLen, String target) {
        long a = parseIpv4(ip);
        long b = parseIpv4(target);
        if (a < 0 || b < 0 || prefixLen < 0 || prefixLen > 32) return false;
        long mask = prefixLen == 0 ? 0L : (0xFFFFFFFFL << (32 - prefixLen)) & 0xFFFFFFFFL;
        return (a & mask) == (b & mask);
    }

    private boolean hasLocationPermissionForSsid() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private static String joinStrings(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    private WifiDiag collectWifiDiag(Network wifi) {
        WifiDiag d = new WifiDiag();
        if (wifi == null) return d;
        d.found = true;
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(wifi);
                if (caps != null) {
                    d.hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                }
                LinkProperties lp = cm.getLinkProperties(wifi);
                if (lp != null) {
                    List<String> ips = new ArrayList<>();
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        InetAddress addr = la.getAddress();
                        if (addr instanceof Inet4Address && !addr.isLinkLocalAddress() && !addr.isLoopbackAddress()) {
                            String ip = addr.getHostAddress();
                            int prefix = la.getPrefixLength();
                            if (ip != null) {
                                ips.add(ip + "/" + prefix);
                                if (d.primaryIp.isEmpty()) {
                                    d.primaryIp = ip;
                                    d.primaryIpWithPrefix = ip + "/" + prefix;
                                    d.primaryPrefix = prefix;
                                }
                                if (isInSameSubnet(ip, prefix, CAMERA_IP)) d.cameraSubnet = true;
                            }
                        }
                    }
                    d.localIps = joinStrings(ips, ", ");
                    for (RouteInfo r : lp.getRoutes()) {
                        if (r.isDefaultRoute() && r.getGateway() != null) {
                            InetAddress gw = r.getGateway();
                            if (gw instanceof Inet4Address && !gw.isAnyLocalAddress()) {
                                String g = gw.getHostAddress();
                                if (g != null && !g.isEmpty()) {
                                    d.gateway = g;
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Native.nativeLog("app: collectWifiDiag error: " + t);
        }

        if (hasLocationPermissionForSsid()) {
            try {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                WifiInfo wi = wm != null ? wm.getConnectionInfo() : null;
                if (wi != null) {
                    String s = wi.getSSID();
                    if (s != null) {
                        s = s.trim();
                        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
                            s = s.substring(1, s.length() - 1);
                        }
                        if (!s.isEmpty() && !s.contains("<unknown") && !s.equalsIgnoreCase("0x")) {
                            d.ssid = s;
                        }
                    }
                }
            } catch (Throwable t) {
                Native.nativeLog("app: read SSID error: " + t);
            }
        }

        d.ssidLooksLikeFuji = d.ssid != null && d.ssid.toUpperCase(Locale.US).contains("FUJI");
        // A readable FUJIFILM-X-A5-xxxx SSID is the strongest signal. If the system hides
        // the SSID, fall back to checking whether 192.168.0.1 is inside the phone's subnet.
        // The X-A5 example: IP 192.168.28.2/16, gateway 192.168.0.1 -> 192.168.0.1 is on-link.
        d.looksLikeCamera = d.ssidLooksLikeFuji || (d.ssid == null && d.cameraSubnet);
        return d;
    }

    private void onSsidButtonClick() {
        if (!hasLocationPermissionForSsid()) {
            toast("Android показывает имя Wi‑Fi сети только при доступе к геолокации. Приложение использует его лишь для проверки сети камеры.");
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_LOCATION_FOR_SSID);
        } else {
            try {
                startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            } catch (Throwable t) {
                toast("Включите геолокацию в настройках телефона, чтобы увидеть имя Wi‑Fi сети.");
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LOCATION_FOR_SSID) {
            boolean granted = grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            Native.nativeLog("app: SSID location permission " + (granted ? "granted" : "denied"));
            if (granted) {
                lastWifiUiSig = null;
                updateWifiState();
            } else {
                toast("Без разрешения имя сети скрыто — ориентируйтесь на адрес 192.168.0.x");
            }
        }
    }

    // ------------------------------------------------------------------
    // Connect / liveview lifecycle
    // ------------------------------------------------------------------

    private void startConnect(boolean browse) {
        if (busy || monitorActive || destroyed || isFinishing() || isDestroyed()) return;
        if (processPoisoned) {
            updateConnectButtonUi();
            setConnectStatus("Предыдущий сеанс не завершился корректно. Перезапустите приложение.", CONNECT_ERR, true);
            Native.nativeLog("app: connect blocked - process poisoned by previous session");
            refreshLogTail();
            toast("Предыдущий сеанс не завершился корректно. Перезапустите приложение.");
            return;
        }
        if (processSessionBusy) {
            // Another instance (or a previous lifecycle) is still connecting or cleaning up.
            // Do not call Native.connect() until that session is safely closed.
            setConnectStatus("Завершается предыдущий сеанс, подождите…", CONNECT_INFO, true);
            Native.nativeLog("app: connect blocked - previous session cleanup still in progress");
            refreshLogTail();
            toast("Завершается предыдущий сеанс, подождите…");
            return;
        }
        Network wifi = findWifiNetwork();
        if (wifi == null) {
            setConnectStatus("Wi‑Fi не подключён. Подключите телефон к сети камеры (FUJIFILM‑X‑A5‑…), затем нажмите «Подключиться» ещё раз.", CONNECT_ERR, true);
            Native.nativeLog("app: connect blocked - no Wi-Fi network");
            refreshLogTail();
            toast("Сначала подключите телефон к Wi‑Fi камеры");
            return;
        }

        final WifiDiag diag = collectWifiDiag(wifi);
        lastWifiDiag = diag;
        if (!diag.looksLikeCamera) {
            String ssidShown = diag.ssid != null ? "«" + diag.ssid + "»" : "с неизвестным именем";
            String ipShown = diag.primaryIpWithPrefix.isEmpty() ? "без IP" : diag.primaryIpWithPrefix;
            String gwShown = diag.gateway.isEmpty() ? "" : (", шлюз " + diag.gateway);
            String msg = "Телефон сейчас в сети " + ssidShown + " (IP " + ipShown + gwShown + "). Это не сеть камеры. Подключитесь к Wi‑Fi камеры FUJIFILM‑X‑A5‑… и нажмите «Подключиться» снова.";
            setConnectStatus(msg, CONNECT_ERR, true);
            Native.nativeLog("app: connect blocked - current Wi-Fi is not camera: ssid="
                    + (diag.ssid != null ? diag.ssid : "<hidden>")
                    + " localIp=" + (diag.localIps.isEmpty() ? "<none>" : diag.localIps)
                    + " gateway=" + (diag.gateway.isEmpty() ? "<none>" : diag.gateway)
                    + " cameraSubnet=" + diag.cameraSubnet
                    + " hasInternet=" + diag.hasInternet);
            refreshLogTail();
            updateWifiState();
            toast("Нужна сеть Wi‑Fi камеры FUJIFILM‑X‑A5‑…");
            return;
        }

        final long netHandle = wifi.getNetworkHandle();
        busy = true;
        connecting = true;
        // Mark the process-wide session busy synchronously on main before handing work to bg,
        // so a new Activity instance cannot start Native.connect() while this lifecycle runs.
        processSessionBusy = true;
        updateConnectButtonUi();
        if (browse) {
            openGallery(netHandle);
            return;
        }
        setConnectStatus("Подключение к 192.168.0.1:55740… Если на экране камеры появился запрос — нажмите OK на камере.", CONNECT_INFO, true);
        Native.nativeLog("app: connect requested; Wi-Fi diag: ssid="
                + (diag.ssid != null ? diag.ssid : "<hidden>")
                + " localIp=" + (diag.localIps.isEmpty() ? "<none>" : diag.localIps)
                + " gateway=" + (diag.gateway.isEmpty() ? "<none>" : diag.gateway)
                + " cameraSubnet=" + diag.cameraSubnet
                + " hasInternet=" + diag.hasInternet
                + " vpnActive=" + isVpnActive()
                + " netHandle=0x" + Long.toHexString(netHandle));
        refreshLogTail();

        boolean queued = runBg(new Runnable() {
            @Override
            public void run() {
                // If the Activity was already destroyed before this task ran, Native.connect()
                // was never called: nothing is open, so the process-wide session guard can be
                // released and no posts are made.
                if (destroyed) {
                    processSessionBusy = false;
                    return;
                }
                // Every socket created by native connect() is explicitly bound to this Wi-Fi
                // network via android_setsocknetwork(netHandle, fd), so the mobile data default
                // network (or a buggy process-wide binding on MIUI) cannot steal the traffic.
                final int connectRc = Native.connect(CLIENT_NAME, netHandle);
                if (connectRc != 0) {
                    Native.disconnect();
                    processSessionBusy = false; // session closed safely before any UI post
                    if (destroyed) return; // activity is gone: no posts, session already closed
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed || isFinishing() || isDestroyed()) return;
                            busy = false;
                            connecting = false;
                            updateConnectButtonUi();
                            if (connectRc == -1000) {
                                setConnectStatus("Не удалось открыть TCP 192.168.0.1:55740. Телефон в сети камеры, но камера не приняла соединение. Проверьте, что на X‑A5 включён режим WIRELESS COMMUNICATION и она ждёт подключения; если включён VPN, временно отключите его; если не помогает, пришлите журнал.", CONNECT_ERR, true);
                            } else {
                                setConnectStatus("Камера не завершила рукопожатие (код " + connectRc + "). Пришлите журнал — по нему будет видно, на каком шаге остановился X‑A5.", CONNECT_ERR, true);
                            }
                            refreshLogTail();
                        }
                    });
                    return;
                }
                if (destroyed) {
                    // onDestroy() skipped its own cleanup because busy was true (connect in flight):
                    // this bg task owns the freshly opened session and closes it here.
                    Native.nativeLog("app: connect finished after destroy; disconnecting");
                    Native.disconnect();
                    processSessionBusy = false;
                    return;
                }

                final int lvRc = Native.startLiveview();
                if (lvRc != 0) {
                    Native.disconnect();
                    processSessionBusy = false; // session closed safely before any UI post
                    if (destroyed) return;
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed || isFinishing() || isDestroyed()) return;
                            busy = false;
                            connecting = false;
                            updateConnectButtonUi();
                            if (lvRc == -3000) {
                                setConnectStatus("Камера не открыла Live View (libfuji не получил видеопоток). Похоже, X‑A5 использует другой вариант протокола. Пришлите журнал — это главный результат теста.", CONNECT_ERR, true);
                            } else {
                                setConnectStatus("Ошибка запуска Live View (код " + lvRc + "). Пришлите журнал.", CONNECT_ERR, true);
                            }
                            refreshLogTail();
                        }
                    });
                    return;
                }
                // Passive startup: do not add PTP commands before the first frame.
                MonitorControls parsed = null;
                if (!destroyed) {
                    try {
                        byte[] caps = Native.cachedSettingsPayload(0x902B);
                        byte[] snapshot = Native.cachedSettingsPayload(0xD212);
                        CameraSettings.logDiagnostics(caps, snapshot, Native::nativeLog);
                        parsed = new MonitorControls(caps, snapshot, "X-A5".equals(Native.getCameraName())
                                && Native.getRemoteVersion() == 0x20003);
                        Native.nativeLog("preview controls=" + parsed.available() + " still MF=" + parsed.manualFocus());
                    } catch (RuntimeException ex) {
                        Native.nativeLog("app: settings diagnostics skipped: " + ex.getClass().getSimpleName());
                    }
                }
                if (destroyed) {
                    Native.nativeLog("app: liveview started after destroy; disconnecting");
                    Native.disconnect();
                    processSessionBusy = false;
                    return;
                }

                final MonitorControls startup = parsed;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed || isFinishing() || isDestroyed()) {
                            // Activity went away after the bg checks and onDestroy() saw busy == true,
                            // so this post is the last owner of the open native session: close it
                            // off the main thread and do not touch any UI.
                            busy = false;
                            connecting = false;
                            Native.nativeLog("app: monitor start skipped (activity gone); disconnecting");
                            new Thread(new Runnable() {
                                @Override
                                public void run() {
                                    if (Native.isCommandInFlight()) Native.nativeAbort();
                                    Native.disconnect();
                                    processSessionBusy = false;
                                }
                            }, "fuji-start-cleanup").start();
                            return;
                        }
                        busy = false;
                        connecting = false;
                        updateConnectButtonUi();
                        onMonitorStarted(startup);
                    }
                });
            }
        });
        if (!queued) {
            // bg executor already shut down: the bg task will never run, so undo the session
            // guard and UI busy state here (Native.connect() was never called).
            busy = false;
            connecting = false;
            processSessionBusy = false;
            updateConnectButtonUi();
            setConnectStatus("Не удалось запустить подключение. Повторите попытку.", CONNECT_ERR, true);
            refreshLogTail();
        }
    }

    // busy remains true throughout the exclusive session. A fresh controller owns all
    // page state and copy receipts; it never starts Live View or a reader thread.
    private void openGallery(long networkHandle) {
        final int session = ++sessionId;
        gallery = new CameraGallery(this, bg, (message, error) -> {
            if (session != sessionId || gallery == null) return;
            CameraGallery closing = gallery;
            gallery = null;
            sessionId++;
            connecting = false;
            root.removeView(closing);
            if (!destroyed) {
                startScroll.setVisibility(View.VISIBLE);
                setConnectStatus(message, error ? CONNECT_ERR : CONNECT_INFO, true);
                updateConnectButtonUi();
                refreshLogTail();
            }
            startCleanupThread(null, false, !destroyed, true);
        });
        startScroll.setVisibility(View.GONE);
        applyCutoutPadding(gallery, dp(16), dp(4), dp(16), dp(12));
        root.addView(gallery, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        gallery.open(CLIENT_NAME, networkHandle);
    }

    private void onMonitorStarted(MonitorControls startup) {
        if (destroyed || isFinishing() || isDestroyed()) {
            // Never start the monitor/reader on a dying activity; close the session in background.
            Native.nativeLog("app: monitor start skipped (activity finishing/destroyed); disconnecting");
            busy = false;
            connecting = false;
            sessionId++;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    if (Native.isCommandInFlight()) Native.nativeAbort();
                    Native.disconnect();
                    processSessionBusy = false;
                }
            }, "fuji-start-cleanup").start();
            return;
        }
        monitorActive = true;
        sessionId++;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        dismissLogDialog();
        dismissExitConfirmDialog();
        resetMonitorTogglesUi();
        controls = startup;
        manualGuard = controls != null && controls.manualFocus();
        if (manualGuard) monitorView.setPeaking(true);
        monitorView.clearFrame();
        monitorView.clearCountdown();
        monitorView.setHudHidden(false);
        if (hudView != null) {
            hudView.clearOsd();
            hudView.stopAnimations();
        }
        pendingFrame.set(null);
        uiFramesShown = 0;
        lastStatusUpdateAt = 0;
        lastHistUpdateAt = 0;
        startScroll.setVisibility(View.GONE);
        monitorContainer.setVisibility(View.VISIBLE);
        updateBatteryPct();
        syncHudState();
        updateHistogramSnapshot(true);
        setConnectStatus("Подключено.", CONNECT_OK, false);
        refreshLogTail();
        enterImmersive();
        requestCutoutInsets();
        startTicker();
        if (hudView != null) hudView.kickAnimation();

        Native.nativeLog("app: monitor started; session=" + sessionId);
        if (controls != null && controls.manualFocus()) showOsd("MF · ТАП ДЛЯ УВЕЛИЧЕНИЯ", OSD_WHITE);
        else if (controls != null && controls.available()) showOsd("ТАП ПО ЗНАЧЕНИЮ: − / +", OSD_WHITE);
        readerRunning = true;
        readerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                readerLoop();
            }
        }, "fuji-liveview");
        readerThread.start();
    }

    private void readerLoop() {
        final int readerSession = sessionId;
        long winStart = SystemClock.elapsedRealtime();
        long sessionStart = winStart;
        int winFrames = 0;
        double fps = 0;
        long totalFrames = 0;
        boolean loggedNoFrames = false;
        boolean loggedBadJpeg = false;
        boolean loggedOfferError = false;

        // Frame-pipeline statistics, logged every 3 seconds. They show whether the limit
        // is the camera stream itself, JPEG decoding on the phone, or the UI queue.
        long statStart = winStart;
        int statFrames = 0;
        long statBytes = 0;
        long statDecodeNs = 0;
        long statReadMs = 0, maxReadMs = 0, maxGapMs = 0, lastJpegAt = winStart;
        int statCalls = 0, statEmpty = 0, statSlow = 0;
        int statPendingDrops = 0;
        int lastUiFrames = 0;
        int lastW = 0;
        int lastH = 0;

        Native.nativeLog("app: liveview reader started");

        while (readerRunning) {
            if (!readerRunning) break;
            long readAt = SystemClock.elapsedRealtime();
            byte[] jpeg;
            try {
                jpeg = Native.readFrame(250);
            } catch (OutOfMemoryError allocationFailure) {
                // Native has already consumed the header. Do not attempt to resync.
                main.post(() -> {
                    if (currentMonitor(readerSession)) finishMonitor("Недостаточно памяти для Live View. Проверьте REC.", CONNECT_ERR);
                });
                break;
            }
            if (!readerRunning) break;
            long returned = SystemClock.elapsedRealtime();
            long readMs = returned - readAt;
            statReadMs += readMs;
            statCalls++;
            maxReadMs = Math.max(maxReadMs, readMs);

            if (jpeg == null) {
                int err = Native.getLastReadError();
                if (err != 0) {
                    final int code = err;
                    Native.nativeLog("app: liveview stream error " + code);
                    if (readerRunning) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (destroyed || isFinishing() || isDestroyed()) return;
                                if (monitorActive && sessionId == readerSession) {
                                    finishMonitor("Поток Live View прерван (код " + code + "). "
                                            + (recording || movieInFlight ? "Проверьте REC на камере!" : "Сеанс завершён."), CONNECT_ERR);
                                }
                            }
                        });
                    }
                    break;
                }
                // Timeout with no error: if the monitor session is no longer active, stop
                // spinning on readFrame() instead of busy-looping until the socket dies.
                if (!monitorActive) break;
                statEmpty++;
                if (statEmpty % 12 == 0) Native.nativeLog("app: lv wait: empty=" + statEmpty
                        + " sinceJpegMs=" + (returned - lastJpegAt));
                if (totalFrames == 0 && !loggedNoFrames && SystemClock.elapsedRealtime() - sessionStart > 8000) {
                    loggedNoFrames = true;
                    Native.nativeLog("app: no liveview frames received after 8s (camera may not stream in this mode)");
                }
                continue;
            }

            maxGapMs = Math.max(maxGapMs, returned - lastJpegAt);
            lastJpegAt = returned;
            if (readMs > 250) statSlow++;
            Bitmap bmp;
            long decodeStartNs = System.nanoTime();
            try {
                bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            } catch (Throwable t) {
                bmp = null;
            }
            long decodeNs = System.nanoTime() - decodeStartNs;
            if (bmp == null) {
                if (!loggedBadJpeg) {
                    loggedBadJpeg = true;
                    Native.nativeLog("app: JPEG decode failed (frame bytes=" + jpeg.length + ", first="
                            + (jpeg.length > 0 ? (jpeg[0] & 0xFF) : -1) + ")");
                }
                continue;
            }

            totalFrames++;
            final int frameW = bmp.getWidth();
            final int frameH = bmp.getHeight();
            long now = SystemClock.elapsedRealtime();
            winFrames++;
            long elapsed = now - winStart;
            if (elapsed >= 1000) {
                fps = winFrames * 1000.0 / elapsed;
                winStart = now;
                winFrames = 0;
            }

            if (!readerRunning) {
                bmp.recycle();
                break;
            }

            // Offer the decoded frame to the phone backup recorder. offerFrame copies the
            // bitmap itself and does not take ownership, so the UI still gets this bmp.
            if (phoneAcceptingFrames) {
                PhoneRecorder pr = phoneRecorder;
                if (pr != null) {
                    try {
                        pr.offerFrame(bmp, SystemClock.elapsedRealtimeNanos() / 1000L);
                    } catch (Throwable t) {
                        if (!loggedOfferError) {
                            loggedOfferError = true;
                            Native.nativeLog("app: phone offerFrame error: " + t);
                        }
                    }
                }
            }

            FrameMsg msg = new FrameMsg(bmp, fps);
            FrameMsg old = pendingFrame.getAndSet(msg);
            if (old != null) {
                old.bmp.recycle();
                statPendingDrops++;
            }
            if (framePostScheduled.compareAndSet(false, true)) {
                main.post(flushPendingFrame);
            }

            statFrames++;
            statBytes += jpeg.length;
            statDecodeNs += decodeNs;
            lastW = frameW;
            lastH = frameH;

            long statElapsed = now - statStart;
            if (statElapsed >= 3000) {
                int uiNow = uiFramesShown;
                int drawnFrames = uiNow - lastUiFrames;
                lastUiFrames = uiNow;
                double recvFps = statFrames * 1000.0 / statElapsed;
                double drawnFps = drawnFrames * 1000.0 / statElapsed;
                double avgKb = statBytes / 1024.0 / statFrames;
                double avgDecodeMs = statDecodeNs / 1e6 / statFrames;
                Native.nativeLog(String.format(Locale.US,
                        "app: lv stats: received=%.1f fps, drawn=%.1f fps, jpeg=%.1f KB, decode=%.1f ms, pendingDrops=%d, %dx%d readAvgMs=%.1f maxReadMs=%d maxGapMs=%d slow=%d empty=%d",
                        recvFps, drawnFps, avgKb, avgDecodeMs, statPendingDrops, lastW, lastH,
                        (double)statReadMs / statCalls, maxReadMs, maxGapMs, statSlow, statEmpty));
                statReadMs = maxReadMs = maxGapMs = 0;
                statCalls = statSlow = statEmpty = 0;
                statStart = now;
                statFrames = 0;
                statBytes = 0;
                statDecodeNs = 0;
                statPendingDrops = 0;
            }
        }

        Native.nativeLog("app: liveview reader stopped");
    }

    private void stopMonitor(String message) {
        if (busy || !monitorActive) return;
        finishMonitor(message, CONNECT_MUTED);
    }

    // ------------------------------------------------------------------
    // Dialogs (camera-menu style, no system AlertDialog)
    // ------------------------------------------------------------------

    private void showExitConfirmDialog() {
        if (exitConfirmDialog != null && exitConfirmDialog.isShowing()) return;
        if (destroyed || isFinishing() || isDestroyed()) return;
        if (hudView != null) hudView.clearOsd();
        boolean phoneActive = phoneRecording || phoneFinishing;
        String msg;
        if (recording) {
            msg = "Идёт запись видео на камере. Приложение попытается остановить запись и завершит сеанс.";
            if (phoneActive) {
                msg += "\nБэкап на телефоне сохранится в Movies/FujiMonitor.";
            }
        } else {
            msg = "Идёт запись видео на телефон. Файл сохранится в Movies/FujiMonitor, сеанс завершится.";
        }
        ExitDialog dlg = new ExitDialog(this, msg, new Runnable() {
            @Override
            public void run() {
                stopMonitor("Сеанс завершён.");
            }
        });
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                if (exitConfirmDialog == dialog) exitConfirmDialog = null;
            }
        });
        exitConfirmDialog = dlg;
        try {
            dlg.show();
        } catch (Throwable t) {
            exitConfirmDialog = null;
            Native.nativeLog("app: exit dialog show error: " + t);
        }
    }

    private void dismissExitConfirmDialog() {
        Dialog d = exitConfirmDialog;
        exitConfirmDialog = null;
        if (d != null) {
            try {
                d.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    private void showLogDialog() {
        if (destroyed || isFinishing() || isDestroyed()) return;
        if (logDialog != null && logDialog.isShowing()) return;
        if (hudView != null) hudView.clearOsd();
        final boolean land = isLandscape;
        LogDialog dlg = new LogDialog(this, land, colorizeLog(buildLogText()), new LogDialog.Listener() {
            @Override
            public void onClear() {
                Native.nativeClearLog();
                Native.nativeLog("app: log cleared");
                refreshLogTail();
                if (logDialog instanceof LogDialog) {
                    ((LogDialog) logDialog).setLogText(colorizeLog(buildLogText()));
                }
            }

            @Override
            public void onShare() {
                shareLog();
            }
        });
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                if (logDialog == dialog) logDialog = null;
            }
        });
        logDialog = dlg;
        try {
            dlg.show();
        } catch (Throwable t) {
            logDialog = null;
            Native.nativeLog("app: log dialog show error: " + t);
        }
    }

    private void dismissLogDialog() {
        Dialog d = logDialog;
        logDialog = null;
        if (d != null) {
            try {
                d.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Tears down the monitor view, stops the reader thread and phone recorder, then disconnects on a worker. */
    private void finishMonitor(String message, int messageColor) {
        if (busy) return;
        previewToken = Native.newPreviewToken();
        final boolean wasRecording = recording || movieInFlight;
        final boolean wasPhoneActive = phoneRecording || phoneFinishing || phoneRecorder != null;
        busy = true;
        monitorActive = false;
        readerRunning = false;
        Native.stopFrameReader();
        sessionId++;
        phoneGen++; // late PhoneRecorder callbacks are ignored from now on
        controls = null;
        changing = -1;
        phoneAcceptingFrames = false;
        stopCountdownQuietly();
        stopTicker();
        dismissExitConfirmDialog();
        dismissLogDialog();

        recording = false;
        cameraStopUnconfirmed = false;
        shutterInFlight = false;
        movieInFlight = false;
        focusInFlight = false;
        camRecStartMs = 0L;
        hudHidden = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        monitorContainer.setVisibility(View.GONE);
        startScroll.setVisibility(View.VISIBLE);
        monitorView.setHudHidden(false);
        monitorView.clearCountdown();
        monitorView.clearFocusMark();
        monitorView.clearFrame();
        // Reset HUD timers / clean state and stop its animation loop so nothing lingers over
        // the start screen after exiting clean-screen recording (Back / ВЫХОД / stream error).
        if (hudView != null) {
            hudView.clearOsd();
            hudView.stopAnimations();
        }
        syncHudState();
        FrameMsg old = pendingFrame.getAndSet(null);
        if (old != null) old.bmp.recycle();

        final Thread rt = readerThread;
        readerThread = null;

        setConnectStatus(message, messageColor, true);
        updateConnectButtonUi();
        Native.nativeLog("app: monitor stopping: " + message
                + (wasRecording ? " (recording active or START/STOP pending)" : "")
                + (wasPhoneActive ? " (phone recording was active)" : ""));
        refreshLogTail();

        // Run cleanup on its own thread, NOT on the bg executor: that executor may be
        // blocked inside a PTP command (e.g. InitiateCapture sent while recording).
        startCleanupThread(rt, wasRecording, true);
    }

    /**
     * Single owner of native teardown + phone recorder finalization for one session.
     * Caller must have set busy = true and stopped handing new frames to the recorder.
     *
     * @param rt          liveview reader thread (may be null)
     * @param wasRecording recording was active or a START/STOP could still be on the wire
     * @param postUi      true = finishMonitor (post UI reset to main); false = onDestroy
     */
    private void startCleanupThread(final Thread rt, final boolean wasRecording, final boolean postUi) {
        startCleanupThread(rt, wasRecording, postUi, false);
    }

    // Constructed on main before onDestroy calls shutdown(). The marker runs even
    // after shutdown, behind all previously submitted commands and file operations.
    private final class CleanupFence {
        final CountDownLatch drained = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
        final AtomicBoolean terminal = new AtomicBoolean();
        final Object abortLock = new Object();
        final int generation = sessionId;

        CleanupFence(boolean gallerySession) {
            if (!runBg(drained::countDown)) {
                poison();
                return;
            }
            // Independent of both the serial executor and native locks: an abort
            // itself can block, as can provider I/O and the final disconnect.
            new Thread(() -> {
                try {
                    if (!finished.await(gallerySession ? 12 : 20, TimeUnit.SECONDS)) poison();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    poison();
                }
            }, "fuji-cleanup-deadline").start();
            if (gallerySession) {
                new Thread(() -> {
                    try {
                        while (!finished.await(750, TimeUnit.MILLISECONDS)) {
                            synchronized (abortLock) {
                                if (terminal.get()) return;
                                Native.nativeAbort();
                            }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }, "fuji-gallery-abort").start();
            }
        }

        void poison() {
            if (!terminal.compareAndSet(false, true)) return;
            processPoisoned = true;
            finished.countDown();
            main.post(() -> {
                if (destroyed || isFinishing() || isDestroyed() || sessionId != generation) return;
                setConnectStatus("Не удалось завершить сеанс. Полностью закройте и перезапустите приложение.", CONNECT_ERR, true);
                updateConnectButtonUi();
            });
            Native.nativeLog("app: cleanup incomplete, retaining process guard");
        }

        boolean awaitQueue(boolean gallerySession, boolean possibleMovie) {
            long commandGrace = SystemClock.elapsedRealtime() + (possibleMovie ? 1500L : 0L);
            try {
                while (!drained.await(500, TimeUnit.MILLISECONDS)) {
                    if (!gallerySession && !terminal.get() && SystemClock.elapsedRealtime() >= commandGrace
                            && Native.isCommandInFlight()) Native.nativeAbort();
                }
                return true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                poison();
                return false;
            }
        }

        boolean release() {
            // No abort may still be executing when another Activity can connect.
            synchronized (abortLock) {
                if (!terminal.compareAndSet(false, true)) return false;
                finished.countDown();
                processSessionBusy = false;
                return true;
            }
        }
    }

    private void startCleanupThread(final Thread rt, final boolean wasRecording, final boolean postUi,
                                    final boolean gallerySession) {
        final CleanupFence fence = new CleanupFence(gallerySession);
        if (fence.terminal.get()) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                // a. Ask the phone recorder to finish right away so it drains its queue and
                //    muxes the MP4 in parallel with the reader join / PTP teardown.
                PhoneRecorder rec = phoneRecorder;
                if (rec != null && !phoneFinishing) {
                    phoneAcceptingFrames = false;
                    phoneFinishing = true;
                    try {
                        rec.stop();
                        Native.nativeLog("app: cleanup: phone rec stop initiated");
                    } catch (Throwable t) {
                        Native.nativeLog("app: cleanup: phone rec stop error: " + t);
                    }
                }
                phoneAcceptingFrames = false;

                // b. stopFrameReader already requested cancellation of video only. A slow
                // decoder is not a reason to lose the command socket (including STOP).
                //    Never call disconnect() while it is still alive (runtime would be freed
                //    under a running readFrame() -> use-after-free).
                boolean readerAlive = rt != null;
                for (int i = 0; i < 5 && readerAlive; i++) {
                    joinQuietly(rt, 400);
                    if (!rt.isAlive()) {
                        readerAlive = false;
                        break;
                    }
                }
                if (rt != null && rt.isAlive()) {
                    // A truly stuck reader still pins the runtime. Last resort only.
                    Native.nativeAbort();
                    joinQuietly(rt, 300);
                }
                readerAlive = rt != null && rt.isAlive();
                if (readerAlive) {
                    // Never disconnect while the reader is alive: Native.disconnect() frees the
                    // runtime that readFrame() is still using (use-after-free). Poison the whole
                    // process instead; processSessionBusy stays true so no new Native.connect()
                    // can run until the app process is restarted.
                    Native.nativeLog("app: cleanup: reader still alive, skip disconnect");
                    fence.poison();
                } else {
                    // c. Decide whether a PTP command is still in flight. The native counter
                    //    (isCommandInFlight) is authoritative, not the stale Java UI flags.
                    if (wasRecording) {
                        long deadline = SystemClock.elapsedRealtime() + 1500L;
                        while (Native.isCommandInFlight() && SystemClock.elapsedRealtime() < deadline) {
                            try {
                                Thread.sleep(50L);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                        if (Native.isCommandInFlight()) {
                            Native.nativeLog("app: cleanup: command still in flight after 1500 ms while recording, aborting (camera may stay in movie recording)");
                            Native.nativeAbort();
                        }
                    } else if (!gallerySession && Native.isCommandInFlight()) {
                        Native.nativeAbort();
                    }
                    if (!fence.awaitQueue(gallerySession, wasRecording)) return;
                    Native.disconnect();
                }

                // d. Finalize the phone recorder: it had the whole reader join + disconnect
                //    window to finish; poll/file publish needs more than the old 2.5 s.
                if (rec != null) {
                    boolean finished = false;
                    try {
                        finished = rec.waitFinished(6000);
                    } catch (Throwable t) {
                        Native.nativeLog("app: cleanup: phone rec waitFinished error: " + t);
                    }
                    if (!finished) {
                        Native.nativeLog("app: cleanup: phone rec did not finish in 6000 ms, discarding");
                        try {
                            rec.discard();
                        } catch (Throwable t) {
                            Native.nativeLog("app: cleanup: phone rec discard error: " + t);
                        }
                        try {
                            rec.waitFinished(500);
                        } catch (Throwable ignored) {
                        }
                    }
                    Native.nativeLog("app: cleanup: phone rec finished=" + finished);
                }
                phoneRecording = false;
                phoneFinishing = false;
                phoneAcceptingFrames = false;
                phoneAutoStarted = false;
                phoneRecStartMs = 0L;
                phoneRecorder = null;

                // e. UI reset only for finishMonitor; onDestroy (postUi=false) is gone for good.
                if (readerAlive) {
                    // The session was NOT closed safely: do not reset busy, do not enable the
                    // connect button and keep processSessionBusy == true. Tell the UI to restart.
                    if (postUi) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (destroyed || isFinishing() || isDestroyed()) return;
                                setConnectStatus("Не удалось корректно завершить сеанс. Перезапустите приложение.", CONNECT_ERR, true);
                                updateConnectButtonUi();
                                syncHudState();
                                refreshLogTail();
                            }
                        });
                    }
                    return;
                }

                // Normal path: reader is gone, Native.disconnect() ran, the phone recorder was
                // waited/discarded and its flags were reset, so the process session is closed.
                if (!fence.release()) return;

                if (postUi) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed || isFinishing() || isDestroyed() || sessionId != fence.generation) return;
                            busy = false;
                            connecting = false;
                            phoneRecording = false;
                            phoneFinishing = false;
                            phoneAcceptingFrames = false;
                            phoneAutoStarted = false;
                            phoneRecStartMs = 0L;
                            phoneRecorder = null;
                            updateConnectButtonUi();
                            syncHudState();
                            refreshLogTail();
                            enterImmersive();
                        }
                    });
                }
            }
        }, "fuji-cleanup").start();
    }

    private static void joinQuietly(Thread t, long timeoutMs) {
        if (t == null) return;
        try {
            t.join(timeoutMs);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------
    // Logs
    // ------------------------------------------------------------------

    private String buildLogText() {
        String nativeLog = Native.nativeGetLog();
        return "Fuji Monitor v" + APP_VERSION + "\n"
                + "Device: " + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "Android: " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")\n"
                + "Client name: " + CLIENT_NAME + "\n\n"
                + nativeLog;
    }

    private static String lastLines(String text, int maxLines) {
        if (text == null || text.isEmpty()) return "(журнал пуст)";
        String[] lines = text.split("\n");
        int start = Math.max(0, lines.length - maxLines);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < lines.length; i++) {
            sb.append(lines[i]);
            if (i != lines.length - 1) sb.append('\n');
        }
        // Keep the newest part if a verbose line is unusually long.
        if (sb.length() > 2400) return sb.substring(sb.length() - 2400);
        return sb.toString();
    }

    private void refreshLogTail() {
        if (logView == null) return;
        String tail = lastLines(Native.nativeGetLog(), startLogLines);
        if (tail.equals(lastLogTail)) return;
        lastLogTail = tail;
        logView.setText(colorizeLog(tail));
    }

    private void shareLog() {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "Fuji Monitor log");
            send.putExtra(Intent.EXTRA_TEXT, buildLogText());
            startActivity(Intent.createChooser(send, "Отправить журнал"));
        } catch (Throwable t) {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Fuji Monitor log", buildLogText()));
                    toast("Журнал скопирован в буфер обмена");
                }
            } catch (Throwable ignored) {
                toast("Не удалось поделиться журналом: " + t.getMessage());
            }
        }
    }
}
