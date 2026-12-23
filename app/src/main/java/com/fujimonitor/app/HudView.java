package com.fujimonitor.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * Single transparent Canvas layer over MonitorView (DESIGN-v0.2.2).
 * Draws the whole HUD with bare glyphs (dark halo, no plates/backgrounds):
 * status, recording timers, tabs, header icons, assistant columns, ring buttons,
 * histogram, countdown cancel and OSD. Touch zones are 48x48 dp (primary 88x88,
 * cancel 120x56) and never overlap the cutout. When clean or outside a zone it
 * returns false so gestures fall through to MonitorView.
 */
final class HudView extends View {

    interface Callback {
        void onHudAction(int actionId);
        void onAdjust(int index, int direction);
    }

    // Action ids (also used as slot indices for geometry)
    static final int ACT_TAB_PHOTO = 1;
    static final int ACT_TAB_VIDEO = 2;
    static final int ACT_GRID = 3;
    static final int ACT_FRAME = 4;
    static final int ACT_SCALE = 5;
    static final int ACT_PEAKING = 6;
    static final int ACT_ZEBRA = 7;
    static final int ACT_HISTOGRAM = 8;
    static final int ACT_AF = 9;
    static final int ACT_RESET_ZOOM = 10;
    static final int ACT_AUTO_BACKUP = 11;
    static final int ACT_SAVE = 12;
    static final int ACT_TIMER = 13;
    static final int ACT_REC_TEL = 14;
    static final int ACT_PRIMARY = 15;
    static final int ACT_CANCEL_COUNTDOWN = 16;
    static final int ACT_LOG = 17;
    static final int ACT_HIDE = 18;
    static final int ACT_EXIT = 19;

    private static final int MAX_HITS = 32;
    private static final int ADJUST = 20;
    private static final int MINUS = 26, PLUS = 27, DISMISS = 28;
    private int selected = -1;
    private float stepGap;
    private MonitorControls controls;
    private int changing = -1;
    private float controlWidth;

    // HUD palette (section 4.1)
    private static final int WHITE = 0xFFFFFFFF;
    private static final int W90 = 0xE6FFFFFF;
    private static final int W80 = 0xCCFFFFFF;
    private static final int W_BLOCKED = 0x87FFFFFF; // 135/255
    private static final int W_DIM35 = 0x59FFFFFF;   // 0.35
    private static final int W_DIM41 = 0x69FFFFFF;   // 105/255
    private static final int ACCENT = 0xFFFF6A3D;
    private static final int REC = 0xFFFF453A;
    private static final int TEAL = 0xFF3FD6E8;
    private static final int AMBER = 0xFFFFB224;
    private static final int AMBER_TEXT = 0xFFFFD27A;
    private static final int GREEN = 0xFF4ADE80;
    private static final int ERROR = 0xFFFF6B6B;

    private static final String TXT_OSD_START = "ЗАПУСК…";
    private static final String TXT_OSD_STOP = "ОСТАНОВКА…";
    private static final String TXT_CANCEL = "ОТМЕНА";
    private static final String TXT_HALO_WAIT = "ожидание кадров…";
    private static final String TXT_UNIT_FPS = " к/с";
    private static final String TXT_FREE_PREFIX = "своб. ";

    // Static slot orders (no allocations while drawing)
    private static final int[] LEFT_LAND = {ACT_GRID, ACT_FRAME, ACT_SCALE, ACT_PEAKING,
            ACT_ZEBRA, ACT_HISTOGRAM, ACT_AF};
    private static final int[] LEFT_PORT = {ACT_GRID, ACT_FRAME, ACT_SCALE, ACT_PEAKING,
            ACT_ZEBRA, ACT_HISTOGRAM, ACT_AF, ACT_RESET_ZOOM};
    private static final int[] RIGHT_PHOTO_LAND = {ACT_TIMER, ACT_RESET_ZOOM, ACT_SAVE, ACT_AUTO_BACKUP};
    private static final int[] RIGHT_VIDEO_LAND = {ACT_REC_TEL, ACT_SAVE, ACT_AUTO_BACKUP, ACT_RESET_ZOOM};
    private static final int[] RIGHT_PORT = {ACT_AUTO_BACKUP, ACT_SAVE};

    private static final float[] HALO_DX = {0f, 0.86f, -0.86f, 0.86f, -0.86f, 0f};
    private static final float[] HALO_DY = {1.2f, 0.86f, 0.86f, 0f, 0f, -0.72f};
    private static final float[] RING_DX = {0f, 0.86f, -0.86f, 0.86f, -0.86f, 0f};
    private static final float[] RING_DY = {1.2f, 0.86f, 0.86f, 0f, 0f, -0.72f};
    private static final float[] CIRC_DX = {0f, 1.1f, -1.1f, 1.1f, -1.1f, 0f};
    private static final float[] CIRC_DY = {1.6f, 1.1f, 1.1f, 0f, 0f, -1.0f};
    private static final float[] SQ_DX = {0f, 1.2f, -1.2f, 1.2f, -1.2f, 0f};
    private static final float[] SQ_DY = {1.8f, 1.2f, 1.2f, 0f, 0f, -1.1f};
    private static final float[] SPIN_DX = {0f, 0.8f, -0.8f, 0.8f, -0.8f};
    private static final float[] SPIN_DY = {1.2f, 0.8f, 0.8f, 0f, 0f};
    private static final float[] BATT_DX = {0f, 0.8f, -0.8f, 0.8f, -0.8f};
    private static final float[] BATT_DY = {1.1f, 0.8f, 0.8f, 0f, 0f};

    private Callback callback;
    private final float density;
    private final Handler animHandler = new Handler(Looper.getMainLooper());

    // ---- copied state ----
    private int tab = 0;
    private boolean locked = false;
    private boolean frozen = false;
    private boolean countdownActive = false;
    private boolean clean = false;
    private int gridMode = 0;
    private boolean guideOn = false;
    private boolean fill = true;
    private boolean peaking = false;
    private boolean zebra = false;
    private boolean histogram = false;
    private int afState = HudState.AF_ON;
    private boolean zoomActive = false;
    private String zoomText = null;
    private int autoBackupState = HudState.AB_OFF;
    private int timerSec = 0;
    private String timerValue = null;
    private int recTelState = HudState.RT_IDLE;
    private int primaryState = HudState.PRIM_PHOTO_IDLE;
    private boolean camActive = false;
    private boolean camWarn = false;
    private String camText = null;
    private String cleanCamText = null;
    private int phoneMode = HudState.PHONE_NONE;
    private String phoneText = null;
    private String cleanPhoneText = null;
    private boolean live = false;
    private String fpsText = null;
    private String resText = null;
    private int batteryPct = -1;
    private String pctText = null;
    private boolean showFree = false;
    private String freeText = null;

    // ---- histogram data ----
    private boolean histValid = false;
    private int histMax = 0;
    private float histClipHigh = 0f;
    private String histClipText = "света: 0.0%";
    private final int[] histBins = new int[64];

    // ---- OSD ----
    private String osdText = null;
    private int osdColor = WHITE;
    private long osdUntil = 0L;
    private static final long OSD_DURATION_MS = 1600L;
    private static final long OSD_FADE_MS = 150L;

    // ---- geometry (px) ----
    private float w = 0f, h = 0f, cx = 0f, cyMid = 0f;
    private float cutL = 0f, cutT = 0f, cutR = 0f, cutB = 0f;
    private boolean land = true;
    private float statusLeftX, statusRightX, statusCy;
    private float tabPhotoX, tabVideoX, tabCy;
    private float headLogX, headHideX, headExitX, headCy;
    private float primaryX, primaryY;
    private float histX, histY;
    private float cancelX, cancelY;
    private float osdX, osdY, osdSize;
    private final float[] slotX = new float[32];
    private final float[] slotY = new float[32];

    // Hit zones
    private final int[] hitId = new int[MAX_HITS];
    private final float[] hitL = new float[MAX_HITS];
    private final float[] hitT = new float[MAX_HITS];
    private final float[] hitR = new float[MAX_HITS];
    private final float[] hitB = new float[MAX_HITS];
    private int hitCount = 0;

    // Touch tracking
    private int activeId = 0;
    private float downX = 0f, downY = 0f;
    private boolean ignoreGesture = false;
    private boolean consumeOnly = false; // touch landed on a dimmed/blocked glyph: swallow, no action
    private int touchSlop = 0;

    // ---- paints / paths / caches ----
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shapeFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shapeStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint haloFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint haloBitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF spinRect = new RectF();
    private final Path fillPath = new Path();
    private final Path linePath = new Path();
    private final RadialGradient redGlow;
    private final RadialGradient amberGlow;

    private final SparseArray<Drawable> iconDrawables = new SparseArray<>();
    private final SparseArray<SparseArray<SparseArray<Bitmap>>> iconBitmaps = new SparseArray<>();

    // Animation
    private boolean animScheduled = false;
    private final Runnable animTick = new Runnable() {
        @Override
        public void run() {
            animScheduled = false;
            if (!isShown()) return;
            long now = SystemClock.elapsedRealtime();
            boolean osdActive = osdText != null && now < osdUntil;
            if (osdText != null && !osdActive) osdText = null;
            boolean spinner = isSpinnerState();
            boolean pulse = camActive && !clean;
            if (osdActive || spinner || pulse) {
                invalidate();
                scheduleAnim(osdActive || spinner ? 50L : 100L);
            } else {
                invalidate();
            }
        }
    };

    HudView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        setContentDescription("Панель управления монитором");
        setFocusable(false);
        shapeFill.setStyle(Paint.Style.FILL);
        shapeStroke.setStyle(Paint.Style.STROKE);
        ringPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStyle(Paint.Style.STROKE);
        haloFill.setStyle(Paint.Style.FILL);
        haloBitmapPaint.setAlpha(150);
        float gr = dp(40f);
        redGlow = new RadialGradient(0f, 0f, gr, 0x42FF453A, 0x00FF453A, Shader.TileMode.CLAMP);
        amberGlow = new RadialGradient(0f, 0f, gr, 0x42FFB224, 0x00FFB224, Shader.TileMode.CLAMP);
    }

    void setCallback(Callback cb) {
        callback = cb;
    }

    private float dp(float v) {
        return v * density;
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static int withA(int color, float factor) {
        return Ui.withAlpha(color, factor);
    }

    // ------------------------------------------------------------------
    // Public state / data / OSD API
    // ------------------------------------------------------------------

    void setCutoutInsets(int l, int t, int r, int b) {
        if (l == cutL && t == cutT && r == cutR && b == cutB) return;
        cutL = l;
        cutT = t;
        cutR = r;
        cutB = b;
        rebuildGeometry();
        invalidate();
    }

    void cancelGesture() {
        activeId = 0;
        ignoreGesture = true;
        selected = -1;
        invalidate();
    }

    void selectAdjustment(int index) {
        selected = controls != null && index >= 0 && index < MonitorControls.COUNT
                && controls.editable(index) && !clean && !locked && !frozen ? index : -1;
        invalidate();
    }

    /** Copies the snapshot, rebuilding geometry on tab change; invalidates only on change. */
    void setState(HudState s) {
        boolean dirty = false;
        if (selected >= 0 && (s.controls == null || s.clean || s.countdownActive || s.tab != tab
                || (s.locked && s.changing < 0) || !s.controls.editable(selected))) {
            selected = -1;
            dirty = true;
        }
        boolean tabChanged = (s.tab != tab);
        if (controls != s.controls || changing != s.changing) {
            controls = s.controls;
            changing = s.changing;
            dirty = true;
        }
        if (tabChanged) { tab = s.tab; dirty = true; }
        if (locked != s.locked) { locked = s.locked; dirty = true; }
        if (frozen != s.frozen) { frozen = s.frozen; dirty = true; }
        if (countdownActive != s.countdownActive) { countdownActive = s.countdownActive; dirty = true; }
        if (clean != s.clean) { clean = s.clean; dirty = true; }
        if (gridMode != s.gridMode) { gridMode = s.gridMode; dirty = true; }
        if (guideOn != s.guideOn) { guideOn = s.guideOn; dirty = true; }
        if (fill != s.fill) { fill = s.fill; dirty = true; }
        if (peaking != s.peaking) { peaking = s.peaking; dirty = true; }
        if (zebra != s.zebra) { zebra = s.zebra; dirty = true; }
        if (histogram != s.histogram) { histogram = s.histogram; dirty = true; }
        if (afState != s.afState) { afState = s.afState; dirty = true; }
        if (zoomActive != s.zoomActive) { zoomActive = s.zoomActive; dirty = true; }
        if (!eq(zoomText, s.zoomText)) { zoomText = s.zoomText; dirty = true; }
        if (autoBackupState != s.autoBackupState) { autoBackupState = s.autoBackupState; dirty = true; }
        if (timerSec != s.timerSec) { timerSec = s.timerSec; dirty = true; }
        if (!eq(timerValue, s.timerValue)) { timerValue = s.timerValue; dirty = true; }
        if (recTelState != s.recTelState) { recTelState = s.recTelState; dirty = true; }
        if (primaryState != s.primaryState) { primaryState = s.primaryState; dirty = true; }
        if (camActive != s.camActive) { camActive = s.camActive; dirty = true; }
        if (camWarn != s.camWarn) { camWarn = s.camWarn; dirty = true; }
        if (!eq(camText, s.camText)) { camText = s.camText; dirty = true; }
        if (!eq(cleanCamText, s.cleanCamText)) { cleanCamText = s.cleanCamText; dirty = true; }
        if (phoneMode != s.phoneMode) { phoneMode = s.phoneMode; dirty = true; }
        if (!eq(phoneText, s.phoneText)) { phoneText = s.phoneText; dirty = true; }
        if (!eq(cleanPhoneText, s.cleanPhoneText)) { cleanPhoneText = s.cleanPhoneText; dirty = true; }
        if (live != s.live) { live = s.live; dirty = true; }
        if (!eq(fpsText, s.fpsText)) { fpsText = s.fpsText; dirty = true; }
        if (!eq(resText, s.resText)) { resText = s.resText; dirty = true; }
        if (batteryPct != s.batteryPct) { batteryPct = s.batteryPct; dirty = true; }
        if (!eq(pctText, s.pctText)) { pctText = s.pctText; dirty = true; }
        if (showFree != s.showFree) { showFree = s.showFree; dirty = true; }
        if (!eq(freeText, s.freeText)) { freeText = s.freeText; dirty = true; }
        if (tabChanged) rebuildGeometry();
        if (dirty) invalidate();
        kickAnimation();
    }

    /** Histogram snapshot pushed at most 4 times per second (null/!valid = no frame data yet). */
    void setHistogram(boolean valid, int[] bins64, float clipHighPercent) {
        String ct = formatClip(clipHighPercent);
        boolean same = valid == histValid && eq(ct, histClipText);
        if (same && valid) {
            if (bins64 != null && bins64.length >= 64) {
                for (int i = 0; i < 64; i++) {
                    if (bins64[i] != histBins[i]) { same = false; break; }
                }
            }
        }
        if (same) return;
        histValid = valid;
        histClipHigh = clipHighPercent;
        histClipText = ct;
        if (valid && bins64 != null && bins64.length >= 64) {
            int m = 0;
            for (int i = 0; i < 64; i++) {
                int v = Math.max(0, bins64[i]);
                histBins[i] = v;
                if (v > m) m = v;
            }
            histMax = m;
        } else {
            histMax = 0;
        }
        if (histogram && !clean) invalidate();
    }

    private static String formatClip(float pct) {
        return String.format(java.util.Locale.US, "света: %.1f%%", Math.max(0f, pct));
    }

    void showOsd(String text, int color) {
        if (text == null || text.isEmpty()) return;
        osdText = text;
        osdColor = color;
        osdUntil = SystemClock.elapsedRealtime() + OSD_DURATION_MS;
        if (!clean) invalidate();
        kickAnimation();
    }

    void clearOsd() {
        if (osdText == null) return;
        osdText = null;
        invalidate();
    }

    boolean isOsdShowing() {
        return osdText != null && SystemClock.elapsedRealtime() < osdUntil;
    }

    void stopAnimations() {
        animScheduled = false;
        animHandler.removeCallbacks(animTick);
    }

    private boolean isSpinnerState() {
        return primaryState == HudState.PRIM_PHOTO_SHUTTER
                || primaryState == HudState.PRIM_VIDEO_STARTING
                || primaryState == HudState.PRIM_VIDEO_STOPPING;
    }

    private boolean needsAnim() {
        long now = SystemClock.elapsedRealtime();
        boolean osdActive = osdText != null && now < osdUntil;
        return osdActive || isSpinnerState() || (camActive && !clean);
    }

    private void scheduleAnim(long delay) {
        if (animScheduled) return;
        animScheduled = true;
        animHandler.postDelayed(animTick, delay);
    }

    void kickAnimation() {
        if (needsAnim() && isShown()) scheduleAnim(50L);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        kickAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        stopAnimations();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldw, int oldh) {
        super.onSizeChanged(width, height, oldw, oldh);
        w = width;
        h = height;
        rebuildGeometry();
    }

    // ------------------------------------------------------------------
    // Geometry and hit zones
    // ------------------------------------------------------------------

    private void rebuildGeometry() {
        if (w <= 0f || h <= 0f) return;
        activeId = 0;
        cx = w * 0.5f;
        cyMid = h * 0.5f;
        land = w > h;
        hitCount = 0;
        if (land) {
            float xL = Math.max(dp(60f), cutL + dp(30f));
            float xR = w - Math.max(dp(60f), cutR + dp(30f));
            statusLeftX = dp(36f);
            statusRightX = w - dp(12f);
            statusCy = dp(18f);
            tabPhotoX = xL;
            tabVideoX = xL + dp(48f);
            tabCy = dp(56f);
            headLogX = xR - dp(80f);
            headHideX = xR - dp(28f);
            headExitX = xR + dp(24f);
            headCy = dp(56f);
            primaryX = xR;
            primaryY = h - dp(68f);
            hidx(LEFT_LAND, xL, dp(108f), Math.min(dp(52f), (h - dp(134f)) / (LEFT_LAND.length - 1)));
            int[] right = tab == 0 ? RIGHT_PHOTO_LAND : RIGHT_VIDEO_LAND;
            for (int i = 0; i < right.length; i++) {
                int id = right[i];
                slotX[id] = xR;
                float pitch = Math.min(dp(52f), (primaryY - dp(174f)) / (right.length - 1));
                slotY[id] = primaryY - dp(72f) - pitch * i;
            }
            histX = dp(96f);
            histY = h - dp(72f);
            cancelX = cx;
            cancelY = cyMid + dp(143f);
            osdX = cx;
            osdY = Math.min(dp(384f), h - dp(97f));
            osdSize = 15f;

            addHit(ACT_TAB_PHOTO, tabPhotoX, tabCy, dp(24f));
            addHit(ACT_TAB_VIDEO, tabVideoX, tabCy, dp(24f));
            addHit(ACT_LOG, headLogX, headCy, dp(24f));
            addHit(ACT_HIDE, headHideX, headCy, dp(24f));
            addHit(ACT_EXIT, headExitX, headCy, dp(24f));
            for (int i = 0; i < LEFT_LAND.length; i++) {
                int id = LEFT_LAND[i];
                addHit(id, slotX[id], slotY[id], dp(24f));
            }
            for (int i = 0; i < right.length; i++) {
                int id = right[i];
                addHit(id, slotX[id], slotY[id], dp(24f));
            }
            addHit(ACT_PRIMARY, primaryX, primaryY, dp(44f));
        } else {
            float xColL = dp(48f);
            float xColR = w - dp(48f);
            statusLeftX = dp(20f);
            statusRightX = w - dp(20f);
            statusCy = cutT + dp(10f);
            tabPhotoX = xColL;
            tabVideoX = xColL + dp(52f);
            tabCy = dp(82f);
            headLogX = xColR - dp(100f);
            headHideX = xColR - dp(50f);
            headExitX = xColR;
            headCy = dp(82f);
            primaryX = xColR;
            primaryY = h - dp(64f);
            hidx(LEFT_PORT, xColL, dp(174f), dp(52f));
            slotX[ACT_AUTO_BACKUP] = xColR;
            slotY[ACT_AUTO_BACKUP] = dp(138f);
            slotX[ACT_SAVE] = xColR;
            slotY[ACT_SAVE] = dp(190f);
            float nearX = xColR - dp(72f);
            slotX[ACT_TIMER] = nearX;
            slotY[ACT_TIMER] = primaryY;
            slotX[ACT_REC_TEL] = nearX;
            slotY[ACT_REC_TEL] = primaryY;
            histX = dp(22f);
            histY = h - dp(72f);
            cancelX = cx;
            cancelY = cyMid + dp(148f);
            osdX = cx;
            osdY = Math.min(dp(800f), h - dp(134f));
            osdSize = 14.5f;

            addHit(ACT_TAB_PHOTO, tabPhotoX, tabCy, dp(24f));
            addHit(ACT_TAB_VIDEO, tabVideoX, tabCy, dp(24f));
            addHit(ACT_LOG, headLogX, headCy, dp(24f));
            addHit(ACT_HIDE, headHideX, headCy, dp(24f));
            addHit(ACT_EXIT, headExitX, headCy, dp(24f));
            for (int i = 0; i < LEFT_PORT.length; i++) {
                int id = LEFT_PORT[i];
                addHit(id, slotX[id], slotY[id], dp(24f));
            }
            for (int i = 0; i < RIGHT_PORT.length; i++) {
                int id = RIGHT_PORT[i];
                addHit(id, slotX[id], slotY[id], dp(24f));
            }
            addHit(tab == 0 ? ACT_TIMER : ACT_REC_TEL, nearX, primaryY, dp(24f));
            addHit(ACT_PRIMARY, primaryX, primaryY, dp(44f));
        }
        slotX[ACT_PRIMARY] = primaryX;
        slotY[ACT_PRIMARY] = primaryY;
        // Bare values on the existing overlay. Leave header and side actions clear.
        float left = land ? tabVideoX + dp(30f) : dp(76f);
        float right = land ? headLogX - dp(30f) : w - dp(76f);
        float y = land ? tabCy : dp(137f);
        if (land && right - left < dp(288f)) {
            left = tabPhotoX + dp(30f);
            right = primaryX - dp(30f);
            y = dp(109f);
        }
        int columns = right - left >= dp(288f) ? 6 : 3;
        controlWidth = Math.min(dp(74f), (right - left) / columns);
        if (controlWidth < dp(42f)) { controlWidth = 0; return; }
        for (int i = 0; i < MonitorControls.COUNT; i++) {
            int id = ADJUST + i;
            slotX[id] = (left + right) / 2f + (i % columns - (columns - 1) / 2f) * controlWidth;
            slotY[id] = y + (i / columns) * dp(49f);
            addHit(id, slotX[id], slotY[id], dp(24f));
            hitL[hitCount - 1] = slotX[id] - controlWidth / 2f;
            hitR[hitCount - 1] = slotX[id] + controlWidth / 2f;
        }
        // On demand only. Keep the middle of the image clear and draw no panel.
        float stepY = slotY[ADJUST + MonitorControls.COUNT - 1] + dp(51f);
        stepGap = Math.min(dp(88f), (right - left) / 2f - dp(24f));
        for (int id = MINUS; id <= DISMISS; id++) {
            slotX[id] = (left + right) / 2f + (id == MINUS ? -stepGap : id == PLUS ? stepGap : 0);
            slotY[id] = stepY;
            addHit(id, slotX[id], stepY, dp(24f));
        }
    }

    private void hidx(int[] ids, float x, float y0, float pitch) {
        for (int i = 0; i < ids.length; i++) {
            int id = ids[i];
            slotX[id] = x;
            slotY[id] = y0 + pitch * i;
        }
    }

    private void addHit(int id, float x, float y, float half) {
        if (hitCount >= MAX_HITS) return;
        hitId[hitCount] = id;
        hitL[hitCount] = x - half;
        hitT[hitCount] = y - half;
        hitR[hitCount] = x + half;
        hitB[hitCount] = y + half;
        hitCount++;
    }

    private int findHit(float x, float y) {
        for (int i = 0; i < hitCount; i++) {
            if (hitId[i] >= ADJUST && controls == null) continue;
            if (hitId[i] >= MINUS && selected < 0) continue;
            if (x >= hitL[i] && x <= hitR[i] && y >= hitT[i] && y <= hitB[i]) return hitId[i];
        }
        return 0;
    }

    private static boolean insideZone(float x, float y, float zx, float zy, float hw, float hh) {
        return x >= zx - hw && x <= zx + hw && y >= zy - hh && y <= zy + hh;
    }

    private boolean isActionAllowed(int id) {
        if (clean) return false;
        if (countdownActive) return id == ACT_CANCEL_COUNTDOWN;
        // While frozen the primary ring stays tappable: its own guard checks (shutterInFlight,
        // movieInFlight, phoneFinishing in onShutterClick/onCamRecClick) give the correct
        // refusal (no second operation, toast hint for phoneFinishing).
        if (frozen) return id == ACT_EXIT || id == ACT_PRIMARY;
        return true;
    }

    // ------------------------------------------------------------------
    // Touch
    // ------------------------------------------------------------------

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        final int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            ignoreGesture = false;
            consumeOnly = false;
            activeId = 0;
            if (clean || w <= 0f) return false;
            downX = e.getX();
            downY = e.getY();
            if (countdownActive) {
                if (insideZone(downX, downY, cancelX, cancelY, dp(60f), dp(28f))) {
                    activeId = ACT_CANCEL_COUNTDOWN;
                    return true;
                }
                // During countdown only the cancel group is interactive; every other touch
                // falls through to MonitorView (tap-to-focus is disabled, so a tap does
                // nothing and pinch/gestures on the dimmed glyphs never get stuck).
                return false;
            }
            int id = findHit(downX, downY);
            if (id == 0 && selected >= 0) {
                // Dismiss without sending an accidental focus command beneath the controls.
                selected = -1;
                consumeOnly = true;
                invalidate();
                return true;
            }
            if (id == 0) return false;
            if (!isActionAllowed(id)) {
                consumeOnly = true;
                return true;
            }
            activeId = id;
            return true;
        }
        if (activeId == 0 && !consumeOnly && !ignoreGesture) return false;
        switch (action) {
            case MotionEvent.ACTION_POINTER_DOWN:
                // A second finger landed (pinch): cancel the tap and ignore this gesture.
                activeId = 0;
                consumeOnly = false;
                ignoreGesture = true;
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (activeId >= ADJUST && activeId < MINUS) {
                    if (Math.abs(e.getX() - downX) > controlWidth * 0.75f) activeId = 0;
                } else if (activeId != 0) {
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    if (dx * dx + dy * dy > (float) touchSlop * (float) touchSlop) activeId = 0;
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                int id = activeId;
                boolean ign = ignoreGesture;
                activeId = 0;
                consumeOnly = false;
                ignoreGesture = false;
                if (id != 0 && !ign && e.getPointerCount() <= 1) {
                    boolean ok;
                    float ux = e.getX();
                    float uy = e.getY();
                    if (id >= MINUS) {
                        if (selected >= 0 && controls != null && changing < 0 && isActionAllowed(id)
                                && findHit(ux, uy) == id && callback != null) {
                            if (id == DISMISS) selectAdjustment(-1);
                            else {
                                int dir = id == PLUS ? 1 : -1;
                                if (controls.plan(selected, dir) != null) callback.onAdjust(selected, dir);
                            }
                        }
                        return true;
                    }
                    if (id >= ADJUST) {
                        float dy = downY - uy;
                        if (controls != null && changing < 0 && isActionAllowed(id) && callback != null
                                && Math.abs(ux - downX) <= controlWidth * 0.75f) {
                            if (Math.abs(dy) >= Math.max(dp(22f), touchSlop * 2f))
                                callback.onAdjust(id - ADJUST, dy > 0 ? 1 : -1);
                            else if (Math.abs(dy) <= touchSlop && findHit(ux, uy) == id)
                                callback.onAdjust(id - ADJUST, 0);
                        }
                        return true;
                    }
                    if (id == ACT_CANCEL_COUNTDOWN) {
                        ok = countdownActive && insideZone(ux, uy, cancelX, cancelY, dp(60f), dp(28f));
                    } else {
                        ok = findHit(ux, uy) == id && isActionAllowed(id);
                    }
                    if (ok) {
                        performClick();
                        if (callback != null) callback.onHudAction(id);
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                activeId = 0;
                consumeOnly = false;
                ignoreGesture = false;
                return true;
            default:
                return true;
        }
    }

    // ------------------------------------------------------------------
    // Bitmap / drawable caches (allocations only on first use of icon+size+color)
    // ------------------------------------------------------------------

    private Drawable iconDrawable(int resId) {
        Drawable d = iconDrawables.get(resId);
        if (d == null) {
            d = getContext().getDrawable(resId);
            if (d != null) d = d.mutate();
            iconDrawables.put(resId, d);
        }
        return d;
    }

    private Bitmap iconBitmap(int resId, int sizePx, int color) {
        // resId -> sizePx -> color -> Bitmap (tinted vector cached as a small bitmap)
        SparseArray<SparseArray<Bitmap>> bySize = iconBitmaps.get(resId);
        if (bySize == null) {
            bySize = new SparseArray<>();
            iconBitmaps.put(resId, bySize);
        }
        SparseArray<Bitmap> byColor = bySize.get(sizePx);
        if (byColor == null) {
            byColor = new SparseArray<>();
            bySize.put(sizePx, byColor);
        }
        Bitmap bmp = byColor.get(color);
        if (bmp == null) {
            bmp = Bitmap.createBitmap(Math.max(1, sizePx), Math.max(1, sizePx), Bitmap.Config.ARGB_8888);
            Canvas cc = new Canvas(bmp);
            Drawable d = iconDrawable(resId);
            if (d != null) {
                d.setTint(color);
                d.setBounds(0, 0, bmp.getWidth(), bmp.getHeight());
                d.draw(cc);
            }
            byColor.put(color, bmp);
        }
        return bmp;
    }

    private void drawGlyph(Canvas c, int resId, float x, float y, float sizeDp, int color, boolean halo) {
        float size = dp(sizeDp);
        int s = Math.max(1, Math.round(size));
        float left = x - size * 0.5f;
        float top = y - size * 0.5f;
        if (halo) {
            Bitmap dark = iconBitmap(resId, s, 0xFF000000);
            haloBitmapPaint.setAlpha(150);
            float h = dp(1.2f);
            float h2 = h * 0.72f;
            c.drawBitmap(dark, left, top + h, haloBitmapPaint);
            c.drawBitmap(dark, left + h2, top + h2, haloBitmapPaint);
            c.drawBitmap(dark, left - h2, top + h2, haloBitmapPaint);
            c.drawBitmap(dark, left + h2, top, haloBitmapPaint);
            c.drawBitmap(dark, left - h2, top, haloBitmapPaint);
            c.drawBitmap(dark, left, top - h * 0.6f, haloBitmapPaint);
        }
        c.drawBitmap(iconBitmap(resId, s, color), left, top, bitmapPaint);
    }

    // ------------------------------------------------------------------
    // Primitive drawing helpers (text with halo, dots, badges, rings)
    // ------------------------------------------------------------------

    private float measure(String s, float sizeDp, boolean medium, float tracking, boolean tnum) {
        if (s == null || s.isEmpty()) return 0f;
        textPaint.setTextSize(dp(sizeDp));
        textPaint.setTypeface(medium ? Ui.medium() : Ui.regular());
        textPaint.setLetterSpacing(tracking);
        textPaint.setFontFeatureSettings(tnum ? "tnum" : null);
        return textPaint.measureText(s);
    }

    private void drawText(Canvas c, String s, float x, float cy, Paint.Align align, float sizeDp,
                          boolean medium, float tracking, boolean tnum, int color, int haloAlpha,
                          float hoffDp) {
        if (s == null || s.isEmpty()) return;
        textPaint.setTextAlign(align);
        textPaint.setTextSize(dp(sizeDp));
        textPaint.setTypeface(medium ? Ui.medium() : Ui.regular());
        textPaint.setLetterSpacing(tracking);
        textPaint.setFontFeatureSettings(tnum ? "tnum" : null);
        float base = cy - (textPaint.ascent() + textPaint.descent()) * 0.5f;
        if (haloAlpha > 0) {
            textPaint.setColor(haloAlpha << 24);
            float o = dp(hoffDp);
            float o2 = o * 0.72f;
            c.drawText(s, x, base + o, textPaint);
            c.drawText(s, x + o2, base + o2, textPaint);
            c.drawText(s, x - o2, base + o2, textPaint);
            c.drawText(s, x + o2, base, textPaint);
            c.drawText(s, x - o2, base, textPaint);
            c.drawText(s, x, base - o * 0.6f, textPaint);
        }
        textPaint.setColor(color);
        c.drawText(s, x, base, textPaint);
    }

    private void drawDot(Canvas c, float x, float y, float rDp, int color) {
        haloFill.setColor(0x82000000);
        c.drawCircle(x + dp(0.5f), y + dp(0.9f), dp(rDp + 1.3f), haloFill);
        shapeFill.setColor(color);
        c.drawCircle(x, y, dp(rDp), shapeFill);
    }

    private void drawLockBadge(Canvas c, float x, float y, float sizeDp) {
        drawGlyph(c, R.drawable.ic_lock, x, y, sizeDp + 2.6f, 0xA5000000, false);
        drawGlyph(c, R.drawable.ic_lock, x, y, sizeDp, AMBER, false);
    }

    private void drawRing(Canvas c, float x, float y, float rDp, float strokeDp, int color, boolean halo) {
        float r = dp(rDp);
        if (halo) {
            ringPaint.setColor(0x9B000000);
            ringPaint.setStrokeWidth(dp(strokeDp + 2.6f));
            for (int i = 0; i < 6; i++) {
                c.drawCircle(x + dp(RING_DX[i] * 0.9f), y + dp(RING_DY[i] * 0.9f), r, ringPaint);
            }
        }
        ringPaint.setColor(color);
        ringPaint.setStrokeWidth(dp(strokeDp));
        c.drawCircle(x, y, r, ringPaint);
    }

    private void drawFilledCircle(Canvas c, float x, float y, float rDp, int color, boolean halo) {
        float r = dp(rDp);
        if (halo) {
            shapeFill.setColor(0x96000000);
            for (int i = 0; i < 6; i++) {
                c.drawCircle(x + dp(CIRC_DX[i]), y + dp(CIRC_DY[i]), r + dp(1.2f), shapeFill);
            }
        }
        shapeFill.setColor(color);
        c.drawCircle(x, y, r, shapeFill);
    }

    private void drawSquare(Canvas c, float x, float y, float sizeDp, float radiusDp, int color, boolean halo) {
        float half = dp(sizeDp) * 0.5f;
        float rad = dp(radiusDp);
        if (halo) {
            shapeFill.setColor(0xA0000000); // 160
            for (int i = 0; i < 6; i++) {
                float dx = dp(SQ_DX[i]);
                float dy = dp(SQ_DY[i]);
                c.drawRoundRect(x - half + dx, y - half + dy, x + half + dx, y + half + dy, rad, rad, shapeFill);
            }
        }
        shapeFill.setColor(color);
        c.drawRoundRect(x - half, y - half, x + half, y + half, rad, rad, shapeFill);
    }

    private void drawGlow(Canvas c, float x, float y, boolean amber) {
        glowPaint.setShader(amber ? amberGlow : redGlow);
        c.save();
        c.translate(x, y);
        c.drawCircle(0f, 0f, dp(40f), glowPaint);
        c.restore();
        glowPaint.setShader(null);
    }

    private void drawSpinner(Canvas c, float x, float y, int color) {
        float r = dp(15f);
        spinRect.set(x - r, y - r, x + r, y + r);
        float angle = (SystemClock.elapsedRealtime() % 1000L) * 360f / 1000f;
        arcPaint.setStrokeWidth(dp(3.4f));
        arcPaint.setColor(0x8C000000); // 140
        for (int i = 0; i < 5; i++) {
            c.save();
            c.translate(dp(SPIN_DX[i]), dp(SPIN_DY[i]));
            c.drawArc(spinRect, angle, 265f, false, arcPaint);
            c.restore();
        }
        arcPaint.setColor(color);
        c.drawArc(spinRect, angle, 265f, false, arcPaint);
    }

    private void drawBatteryRaw(Canvas c, float x, float cy, int pct, int color) {
        shapeStroke.setStyle(Paint.Style.STROKE);
        shapeStroke.setStrokeWidth(dp(1.5f));
        shapeStroke.setColor(color);
        c.drawRoundRect(x, cy - dp(5f), x + dp(19f), cy + dp(5f), dp(2.6f), dp(2.6f), shapeStroke);
        shapeFill.setColor(color);
        c.drawRoundRect(x + dp(20.3f), cy - dp(2f), x + dp(22.5f), cy + dp(2f), dp(1f), dp(1f), shapeFill);
        int p = Math.max(0, Math.min(100, pct));
        float lvl = Math.max(dp(1.6f), dp(14.4f) * p / 100f);
        c.drawRoundRect(x + dp(2.3f), cy - dp(2.6f), x + dp(2.3f) + lvl, cy + dp(2.6f), dp(1f), dp(1f), shapeFill);
    }

    // ------------------------------------------------------------------
    // onDraw
    // ------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        if (w <= 0f || h <= 0f) return;
        if (clean) {
            drawCleanTimers(canvas);
            return;
        }
        // 1. histogram (bottom-left corner, no plate)
        if (histogram) drawHistogram(canvas, frozen ? 0.42f : 1f);
        // 2. status
        drawStatus(canvas);
        // 3. recording timers (top centre)
        drawTimers(canvas);
        // 4. tabs
        drawTabs(canvas);
        // 5. header icons
        drawHeader(canvas);
        drawControls(canvas);
        // 6. left column
        int[] left = land ? LEFT_LAND : LEFT_PORT;
        for (int i = 0; i < left.length; i++) drawAssistant(canvas, left[i]);
        // 7. right column + near secondary
        if (land) {
            int[] right = tab == 0 ? RIGHT_PHOTO_LAND : RIGHT_VIDEO_LAND;
            for (int i = 0; i < right.length; i++) drawAssistant(canvas, right[i]);
        } else {
            for (int i = 0; i < RIGHT_PORT.length; i++) drawAssistant(canvas, RIGHT_PORT[i]);
            drawAssistant(canvas, tab == 0 ? ACT_TIMER : ACT_REC_TEL);
        }
        // 8. primary ring button
        drawPrimary(canvas);
        // 9. countdown cancel group
        if (countdownActive) drawCancel(canvas);
        // 10. OSD
        drawOsd(canvas);
    }

    private void drawControls(Canvas c) {
        if (controls == null || controlWidth <= 0) return;
        for (int i = 0; i < MonitorControls.COUNT; i++) {
            float x = slotX[ADJUST+i], y = slotY[ADJUST+i];
            boolean active = i == changing;
            int ink = active || selected == i ? ACCENT : frozen || !controls.editable(i) ? W_BLOCKED : WHITE;
            drawText(c, MonitorControls.label(i), x, y - dp(8), Paint.Align.CENTER, 10f, true, 0.06f,
                    false, active || selected == i ? ACCENT : ink == WHITE ? TEAL : W_BLOCKED, 190, 1.1f);
            String v = active ? "…" : controls.value(i);
            float size = 13f;
            float width = measure(v, size, true, 0f, true);
            if (width > controlWidth - dp(4)) size *= (controlWidth - dp(4)) / width;
            drawText(c, v, x, y + dp(8), Paint.Align.CENTER, size, true, 0f, true, ink, 210, 1.3f);
        }
        if (selected < 0) return;
        float y = slotY[DISMISS];
        for (int id = MINUS; id <= PLUS; id++) {
            boolean enabled = changing < 0 && controls.plan(selected, id == PLUS ? 1 : -1) != null;
            drawText(c, id == PLUS ? "+" : "−", slotX[id], y, Paint.Align.CENTER, 31f, true, 0f,
                    false, enabled ? WHITE : W_DIM35, 225, 1.5f);
        }
        float x = slotX[DISMISS];
        drawText(c, MonitorControls.label(selected), x, y - dp(10), Paint.Align.CENTER, 11f, true,
                0.05f, false, ACCENT, 210, 1.3f);
        String value = changing >= 0 ? "…" : controls.value(selected);
        float size = 18f * Math.min(1f, (2 * stepGap - dp(46f)) / Math.max(1f, measure(value, 18f, true, 0f, true)));
        drawText(c, value, x, y + dp(8), Paint.Align.CENTER, size, true, 0f, true, WHITE, 220, 1.3f);
    }

    private void drawHistogram(Canvas c, float op) {
        float x = histX;
        float y = histY;
        float gw = dp(176f);
        float ghTotal = dp(56f);
        float head = dp(14f);
        float labelCy = y + head * 0.5f - dp(1f);
        int labelColor = histClipHigh > 1.0f ? ERROR : W80;
        drawText(c, histClipText, x + gw, labelCy, Paint.Align.RIGHT, 10.5f, true, 0f, true,
                withA(labelColor, op), (int) (165f * op), 1.0f);
        float gy0 = y + head + dp(1f);
        float gy1 = y + ghTotal;
        float gh = gy1 - gy0;

        linePaint.setStrokeCap(Paint.Cap.BUTT);
        // vertical guides 25/50/75%: dark 2.0 dp a0.27 + light 0.9 dp a0.18
        for (int i = 1; i <= 3; i++) {
            float gx = x + gw * i / 4f;
            linePaint.setStrokeWidth(dp(2.0f));
            linePaint.setColor(withA(0xFF000000, 70f / 255f * op));
            c.drawLine(gx, gy0, gx, gy1, linePaint);
            linePaint.setStrokeWidth(dp(0.9f));
            linePaint.setColor(withA(WHITE, 46f / 255f * op));
            c.drawLine(gx, gy0, gx, gy1, linePaint);
        }
        // baseline: dark 2.8 dp a0.43 + light 1.1 dp a0.53
        linePaint.setStrokeWidth(dp(2.8f));
        linePaint.setColor(withA(0xFF000000, 110f / 255f * op));
        c.drawLine(x, gy1, x + gw, gy1, linePaint);
        linePaint.setStrokeWidth(dp(1.1f));
        linePaint.setColor(withA(WHITE, 135f / 255f * op));
        c.drawLine(x, gy1, x + gw, gy1, linePaint);

        if (!histValid || histMax <= 0) return;
        float maxSqrt = (float) Math.sqrt(histMax);
        fillPath.reset();
        linePath.reset();
        fillPath.moveTo(x, gy1);
        for (int i = 0; i < 64; i++) {
            float norm = (float) Math.sqrt(histBins[i]) / maxSqrt;
            float px = x + gw * i / 63f;
            float py = gy1 - gh * norm;
            fillPath.lineTo(px, py);
            if (i == 0) linePath.moveTo(px, py);
            else linePath.lineTo(px, py);
        }
        fillPath.lineTo(x + gw, gy1);
        fillPath.close();
        shapeFill.setColor(withA(ACCENT, 0.26f * op));
        c.drawPath(fillPath, shapeFill);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setStrokeWidth(dp(3.0f));
        linePaint.setColor(withA(0xFF000000, 120f / 255f * op));
        c.drawPath(linePath, linePaint);
        linePaint.setStrokeWidth(dp(1.5f));
        linePaint.setColor(withA(ACCENT, op));
        c.drawPath(linePath, linePaint);
        linePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    private void drawStatus(Canvas c) {
        float a = frozen ? 0.36f : 1f;
        int haloA = (int) (175f * a);
        int white = withA(WHITE, a);
        int white80 = withA(W80, a);

        // ---- left block: dot + fps + resolution (or waiting) ----
        float x = statusLeftX;
        float cy = statusCy;
        if (!live) {
            drawDot(c, x + dp(3.5f), cy, 3.6f, withA(AMBER, a));
            drawText(c, TXT_HALO_WAIT, x + dp(14f), cy, Paint.Align.LEFT, 12.5f, true, 0f, false,
                    white, haloA, 1.15f);
        } else {
            drawDot(c, x + dp(3.5f), cy, 3.6f, withA(GREEN, a));
            x += dp(14f);
            String fps = fpsText != null ? fpsText : "LIVE";
            drawText(c, fps, x, cy, Paint.Align.LEFT, 12.5f, true, 0f, true, white, haloA, 1.15f);
            x += measure(fps, 12.5f, true, 0f, true);
            if (fpsText != null) {
                drawText(c, TXT_UNIT_FPS, x, cy, Paint.Align.LEFT, 12f, false, 0f, true, white80, haloA, 1.15f);
                x += measure(TXT_UNIT_FPS, 12f, false, 0f, true);
            }
            x += dp(7f);
            drawDot(c, x + dp(1.5f), cy, 1.5f, withA(WHITE, 150f / 255f * a));
            x += dp(10f);
            if (resText != null) {
                drawText(c, resText, x, cy, Paint.Align.LEFT, 12.5f, true, 0f, true, white, haloA, 1.15f);
            }
        }

        // ---- right block: [free space ·] [battery] pct ----
        float rx = statusRightX;
        float battW = 0f;
        if (pctText != null) {
            float pctW = measure(pctText, 12.5f, true, 0f, true);
            battW = dp(22f) + dp(5f) + pctW;
            rx = statusRightX - battW;
        }
        if (showFree && freeText != null) {
            float sfvW = measure(freeText, 12.5f, true, 0f, true);
            float sfreeW = measure(TXT_FREE_PREFIX, 12f, false, 0f, true);
            float blockW = sfreeW + sfvW;
            float fx = rx - dp(16f) - blockW;
            drawText(c, TXT_FREE_PREFIX, fx, cy, Paint.Align.LEFT, 12f, false, 0f, true, white80, haloA, 1.15f);
            drawText(c, freeText, fx + sfreeW, cy, Paint.Align.LEFT, 12.5f, true, 0f, true, white, haloA, 1.15f);
            drawDot(c, fx - dp(8f), cy, 1.5f, withA(WHITE, 150f / 255f * a));
        }
        if (pctText != null) {
            int haloCol = ((int) (150f * a)) << 24;
            for (int i = 0; i < 5; i++) {
                drawBatteryRaw(c, rx + dp(BATT_DX[i]), cy + dp(BATT_DY[i]), batteryPct, haloCol);
            }
            drawBatteryRaw(c, rx, cy, batteryPct, white);
            drawText(c, pctText, rx + dp(27f), cy, Paint.Align.LEFT, 12.5f, true, 0f, true, white, haloA, 1.15f);
        }
    }

    private void drawTimers(Canvas c) {
        if (!camActive && phoneMode == HudState.PHONE_NONE) return;
        float fs = land ? 15f : 14.5f;
        float cy = land ? dp(18f) : dp(132f);
        float gap = dp(20f);
        float iconSlot = dp(15f) + dp(7f);
        boolean hasCam = camActive && camText != null;
        boolean hasPhone = phoneMode != HudState.PHONE_NONE && phoneText != null;
        float wCam = hasCam ? iconSlot + measure(camText, fs, true, 0.055f, true) : 0f;
        float wPhone = hasPhone ? iconSlot + measure(phoneText, fs, true, 0.055f, true) : 0f;
        float total = wCam + wPhone + (hasCam && hasPhone ? gap : 0f);
        float x = cx - total * 0.5f;
        if (hasCam) {
            int col = camWarn ? AMBER : REC;
            if (camWarn) {
                drawGlyph(c, R.drawable.ic_alert, x + dp(7.5f), cy, 15f, AMBER, true);
            } else {
                long ph = SystemClock.elapsedRealtime() % 1000L;
                float pulse = 0.7f + 0.3f * (float) Math.cos(2.0 * Math.PI * (ph / 1000.0));
                drawDot(c, x + dp(7f), cy, 4.6f, withA(REC, pulse));
            }
            drawText(c, camText, x + dp(22f), cy, Paint.Align.LEFT, fs, true, 0.055f, true, col, 175, 1.15f);
            x += wCam + gap;
        }
        if (hasPhone) {
            if (phoneMode == HudState.PHONE_SAVING) {
                drawGlyph(c, R.drawable.ic_autobackup, x + dp(7f), cy, 16f, TEAL, true);
            } else {
                drawDot(c, x + dp(7f), cy, 4.6f, TEAL);
            }
            drawText(c, phoneText, x + dp(22f), cy, Paint.Align.LEFT, fs, true, 0.055f, true, TEAL, 175, 1.15f);
        }
    }

    private void drawTabs(Canvas c) {
        boolean photoActive = tab == 0;
        if (countdownActive) {
            // Section 10.4: during countdown all remaining glyphs are dimmed to alpha 0.36.
            drawGlyph(c, R.drawable.ic_photo, tabPhotoX, tabCy, photoActive ? 27f : 26f,
                    withA(photoActive ? ACCENT : W90, 0.36f), true);
            drawGlyph(c, R.drawable.ic_video, tabVideoX, tabCy, photoActive ? 26f : 27f,
                    withA(photoActive ? W90 : ACCENT, 0.36f), true);
            return;
        }
        drawTab(c, R.drawable.ic_photo, tabPhotoX, tabCy, photoActive, 27f, 26f);
        drawTab(c, R.drawable.ic_video, tabVideoX, tabCy, !photoActive, 27f, 26f);
    }

    private void drawTab(Canvas c, int iconRes, float x, float y, boolean active, float activeSize, float idleSize) {
        if (active) {
            int col = locked ? withA(ACCENT, 0.62f) : ACCENT;
            drawGlyph(c, iconRes, x, y, activeSize, col, true);
            if (locked) drawLockBadge(c, x + dp(12.5f), y + dp(13f), 11.5f);
        } else {
            int col = locked ? withA(WHITE, 100f / 255f) : W80;
            drawGlyph(c, iconRes, x, y, idleSize, col, true);
        }
    }

    private void drawHeader(Canvas c) {
        int colLog = frozen ? withA(W90, 0.36f) : W90;
        int colHide = frozen ? W_DIM35 : W90;
        int colExit = countdownActive ? withA(W90, 0.36f) : W90;
        drawGlyph(c, R.drawable.ic_log, headLogX, headCy, 25f, colLog, true);
        drawGlyph(c, R.drawable.ic_hide, headHideX, headCy, 25f, colHide, true);
        drawGlyph(c, R.drawable.ic_exit, headExitX, headCy, 25f, colExit, true);
    }

    private void drawAssistant(Canvas c, int id) {
        int color = W90;
        boolean dot = false;
        boolean lock = false;
        int iconRes;
        String value = null;
        float f = frozen ? 0.36f : 1f;
        switch (id) {
            case ACT_GRID:
                iconRes = R.drawable.ic_grid;
                dot = gridMode != 0;
                color = dot ? ACCENT : W90;
                break;
            case ACT_FRAME:
                iconRes = R.drawable.ic_frame;
                dot = guideOn;
                color = dot ? ACCENT : W90;
                break;
            case ACT_SCALE:
                if (fill) {
                    iconRes = R.drawable.ic_fill;
                    color = W90;
                } else {
                    iconRes = R.drawable.ic_fit;
                    color = ACCENT;
                    dot = true;
                }
                break;
            case ACT_PEAKING:
                iconRes = R.drawable.ic_peaking;
                dot = peaking;
                color = dot ? ACCENT : W90;
                break;
            case ACT_ZEBRA:
                iconRes = R.drawable.ic_zebra;
                dot = zebra;
                color = dot ? ACCENT : W90;
                break;
            case ACT_HISTOGRAM:
                iconRes = R.drawable.ic_histogram;
                dot = histogram;
                color = dot ? ACCENT : W90;
                break;
            case ACT_AF:
                if (afState == HudState.AF_LOUPE || afState == HudState.AF_LOUPE_OFF) {
                    drawText(c, "ЛУПА", slotX[id], slotY[id], Paint.Align.CENTER, 11f, true, 0f, false,
                            afState == HudState.AF_LOUPE ? TEAL : W80, 205, 1.2f);
                    return;
                }
                iconRes = R.drawable.ic_af;
                if (afState == HudState.AF_BLOCKED) {
                    color = W_BLOCKED;
                    lock = true;
                } else if (afState == HudState.AF_ON) {
                    color = ACCENT;
                    dot = true;
                } else {
                    color = W90;
                }
                break;
            case ACT_RESET_ZOOM:
                iconRes = R.drawable.ic_reset;
                if (zoomActive) {
                    color = ACCENT;
                    dot = true;
                    value = zoomText;
                } else {
                    color = W_DIM35;
                }
                break;
            case ACT_TIMER:
                iconRes = R.drawable.ic_timer;
                if (timerSec > 0) {
                    color = ACCENT;
                    dot = true;
                    value = timerValue;
                } else {
                    color = W90;
                }
                break;
            case ACT_AUTO_BACKUP:
                iconRes = R.drawable.ic_autobackup;
                switch (autoBackupState) {
                    case HudState.AB_ON:
                        color = ACCENT;
                        dot = true;
                        break;
                    case HudState.AB_ACTIVE:
                        color = TEAL;
                        dot = true;
                        break;
                    case HudState.AB_BLOCKED:
                        color = W_BLOCKED;
                        lock = true;
                        break;
                    default:
                        color = W90;
                        break;
                }
                break;
            case ACT_SAVE:
                iconRes = R.drawable.ic_save;
                color = W90;
                break;
            case ACT_REC_TEL:
                iconRes = R.drawable.ic_rec_tel;
                if (recTelState == HudState.RT_REC) {
                    color = TEAL;
                    dot = true;
                } else if (recTelState == HudState.RT_BLOCKED) {
                    color = W_DIM41;
                } else {
                    color = W90;
                }
                break;
            default:
                return;
        }
        if (frozen) {
            color = withA(color, f);
            dot = false;
            lock = false;
        }
        float x = slotX[id];
        float y = slotY[id];
        if (value != null) {
            drawGlyph(c, iconRes, x, y - dp(6.5f), 26f, color, true);
            drawText(c, value, x, y + dp(16.6f), Paint.Align.CENTER, 9.6f, true, 0f, false, color, 150, 0.9f);
        } else {
            drawGlyph(c, iconRes, x, y, 26f, color, true);
        }
        if (dot) drawDot(c, x + dp(11.5f), y - dp(11.5f), 3.3f, ACCENT);
        if (lock) drawLockBadge(c, x + dp(12.5f), y + dp(13f), 12f);
    }

    private void drawPrimary(Canvas c) {
        float x = primaryX;
        float y = primaryY;
        switch (primaryState) {
            case HudState.PRIM_PHOTO_IDLE: {
                float a = frozen ? 0.35f : 1f;
                int col = withA(WHITE, a);
                drawRing(c, x, y, 29f, 3.0f, col, true);
                drawFilledCircle(c, x, y, 11.5f, col, true);
                break;
            }
            case HudState.PRIM_PHOTO_SHUTTER: {
                drawRing(c, x, y, 29f, 3.0f, withA(WHITE, 0.66f), true);
                drawSpinner(c, x, y, withA(WHITE, 0.90f));
                break;
            }
            case HudState.PRIM_VIDEO_IDLE: {
                float a = frozen ? 0.35f : 1f;
                drawRing(c, x, y, 29f, 2.8f, withA(WHITE, a), true);
                drawFilledCircle(c, x, y, 17f, withA(REC, a), true);
                break;
            }
            case HudState.PRIM_VIDEO_REC: {
                drawRing(c, x, y, 29f, 2.8f, WHITE, true);
                drawGlow(c, x, y, false);
                drawSquare(c, x, y, 26f, 3.2f, REC, true);
                break;
            }
            case HudState.PRIM_VIDEO_WARN: {
                drawRing(c, x, y, 29f, 2.8f, WHITE, true);
                drawGlow(c, x, y, true);
                drawSquare(c, x, y, 26f, 3.2f, AMBER, true);
                break;
            }
            case HudState.PRIM_VIDEO_STARTING:
            case HudState.PRIM_VIDEO_STOPPING: {
                drawRing(c, x, y, 29f, 2.8f, withA(WHITE, 0.66f), true);
                drawSpinner(c, x, y, withA(WHITE, 0.90f));
                break;
            }
            case HudState.PRIM_VIDEO_DISABLED:
            default: {
                drawRing(c, x, y, 29f, 2.8f, withA(WHITE, 0.40f), true);
                drawFilledCircle(c, x, y, 17f, withA(WHITE, 0.60f), true);
                break;
            }
        }
    }

    private void drawCancel(Canvas c) {
        float wgrp = dp(28f) + dp(8f) + measure(TXT_CANCEL, 12.5f, true, 0.08f, false);
        float sx = cancelX - wgrp * 0.5f;
        drawGlyph(c, R.drawable.ic_close, sx + dp(14f), cancelY, 28f, WHITE, true);
        drawText(c, TXT_CANCEL, sx + dp(36f), cancelY + dp(1f), Paint.Align.LEFT, 12.5f, true, 0.08f, false,
                W90, 175, 1.15f);
    }

    private void drawOsd(Canvas c) {
        long now = SystemClock.elapsedRealtime();
        String text;
        int color;
        int haloA;
        if (primaryState == HudState.PRIM_VIDEO_STARTING) {
            if (clean || countdownActive) return;
            text = TXT_OSD_START;
            color = WHITE;
            haloA = 185;
        } else if (primaryState == HudState.PRIM_VIDEO_STOPPING) {
            if (clean || countdownActive) return;
            text = TXT_OSD_STOP;
            color = WHITE;
            haloA = 185;
        } else {
            if (clean || countdownActive || frozen || osdText == null || now >= osdUntil) return;
            long rem = osdUntil - now;
            float mul = 1f;
            if (rem < OSD_FADE_MS) mul = Math.max(0f, rem / (float) OSD_FADE_MS);
            text = osdText;
            color = withA(osdColor, mul);
            haloA = (int) (185f * mul);
        }
        drawText(c, text, osdX, osdY, Paint.Align.CENTER, osdSize, true, 0.10f, false, color, haloA, 1.3f);
    }

    private void drawCleanTimers(Canvas c) {
        float x = land ? dp(26f) : dp(24f);
        float cy = land ? dp(22f) : (cutT + dp(14f));
        if (camActive && cleanCamText != null) {
            drawDot(c, x + dp(5f), cy, 4.5f, camWarn ? AMBER : REC);
            int col = camWarn ? AMBER : REC;
            drawText(c, cleanCamText, x + dp(16f), cy, Paint.Align.LEFT, 14.5f, true, 0.05f, true, col, 175, 1.15f);
            x += dp(16f) + measure(cleanCamText, 14.5f, true, 0.05f, true) + dp(18f);
        }
        if (phoneMode != HudState.PHONE_NONE && cleanPhoneText != null) {
            float tx = x + dp(16f);
            if (phoneMode == HudState.PHONE_SAVING) {
                drawGlyph(c, R.drawable.ic_autobackup, x + dp(7.5f), cy, 15f, TEAL, true);
                tx = x + dp(19f);
            } else {
                drawDot(c, x + dp(5f), cy, 4.5f, TEAL);
            }
            drawText(c, cleanPhoneText, tx, cy, Paint.Align.LEFT, 13.5f, true, 0.05f, true, TEAL, 175, 1.15f);
        }
    }
}
