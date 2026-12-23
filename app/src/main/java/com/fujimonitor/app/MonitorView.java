package com.fujimonitor.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.util.Arrays;

/**
 * Live View viewport (v0.2.1): draws only the frame and the overlays allowed over it:
 * grid, framing guide, AF mark, countdown ring, focus peaking, zebra and the shutter flash.
 * Histogram computation stays here (analyze), drawing lives in HudView.
 * Pinch zoom / pan / double tap work in all modes; the view is clipped by its own bounds.
 */
public class MonitorView extends View {

    public interface OnZoomListener {
        void onZoomChanged(float zoom);
    }

    /**
     * Called on a single tap inside the image. nx, ny are 0..1 in image coordinates.
     * Return true if the tap is accepted (the white focus mark is shown), false to ignore it.
     */
    public interface OnTapFocusListener {
        boolean onTapFocus(float nx, float ny);
    }

    /** Called on a single tap while the clean (HUD-less) mode is active. */
    public interface OnRevealHudListener {
        void onRevealHud();
    }

    /** Called on a single tap in the image while tap-to-focus is blocked by camera recording. */
    public interface OnTapFocusBlockedListener {
        void onTapFocusBlocked();
    }

    private static final int FOCUS_STATE_PENDING = 0;
    private static final int FOCUS_STATE_OK = 1;
    private static final int FOCUS_STATE_FAIL = 2;
    private static final long FOCUS_MARK_HIDE_MS = 1800L;

    private Bitmap frame;
    private Bitmap overlay;
    private int overlayW, overlayH;
    private int[] srcPixels;
    private int[] luma;
    private int[] overlayPixels;

    // Histogram data (computed in analyze(), rendered by HudView)
    private final int[] histogram = new int[256];
    private int histMax = 0;
    private boolean hasHistogram = false;
    private float histClipHighPercent = 0f;
    private float histClipLowPercent = 0f;

    private int gridMode = 0; // 0 = off, 1 = 3x3, 2 = golden ratio, 3 = center
    private float guideAspect = 0f; // 0 = off, otherwise width / height
    private boolean peaking = false;
    private boolean zebra = false;
    private boolean showHistogram = false;
    private boolean fillMode = true; // v0.2.2: 1x default is "Заполнить" (crop, edge-to-edge)
    private boolean hudHidden = false;
    private boolean tapFocusEnabled = true;
    private boolean tapFocusBlocked = false;
    private boolean localLoupe, tapCancelled;

    private float zoom = 1f;
    private float panX = 0f;
    private float panY = 0f;

    private OnZoomListener zoomListener;
    private OnTapFocusListener tapFocusListener;
    private OnRevealHudListener revealHudListener;
    private OnTapFocusBlockedListener tapBlockedListener;

    // AF mark
    private boolean focusMarkVisible = false;
    private boolean focusMarkHasPosition = false; // cleared on explicit hide, kept on auto-hide
    private float focusMarkX = 0f;
    private float focusMarkY = 0f;
    private int focusMarkState = FOCUS_STATE_PENDING;

    // Countdown overlay (photo self-timer), drawn over the viewport only
    private boolean countdownVisible = false;
    private int countdownRemaining = 0;
    private int countdownTotal = 0;

    private final float density;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint gridShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guideDimPaint = new Paint();
    private final Paint guideShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guideCornerShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guideCornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textSubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flashPaint = new Paint();
    private final Paint focusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint countdownDimPaint = new Paint();
    private final Paint countdownTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint countdownArcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint countdownDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint countdownNumberPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint countdownNumberShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint countdownCaptionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint countdownCaptionShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix drawMatrix = new Matrix();
    private final RectF imageRect = new RectF();
    private final RectF guideRect = new RectF();
    private final RectF countdownRect = new RectF();

    private float flashAlpha = 0f;

    private final Runnable focusMarkHideRunnable = new Runnable() {
        @Override
        public void run() {
            focusMarkVisible = false;
            invalidate();
        }
    };

    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;

    public MonitorView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;

        // Grid: dark under-stroke 2.4 dp rgba(0,0,0,0.41) + light 1.0 dp rgba(255,255,255,0.675)
        gridShadowPaint.setStyle(Paint.Style.STROKE);
        gridShadowPaint.setStrokeWidth(dp(2.4f));
        gridShadowPaint.setColor(0x69000000);

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(dp(1.0f));
        gridPaint.setColor(0xACFFFFFF);

        // Framing guide: dim 0.5, line dark 2.8 dp + warn 1.25 dp, corner brackets dark 4.6 + warn 2.6
        guideDimPaint.setStyle(Paint.Style.FILL);
        guideDimPaint.setColor(0x80000000);

        guideShadowPaint.setStyle(Paint.Style.STROKE);
        guideShadowPaint.setStrokeWidth(dp(2.8f));
        guideShadowPaint.setColor(0x99000000);

        guideCornerShadowPaint.setStyle(Paint.Style.STROKE);
        guideCornerShadowPaint.setStrokeWidth(dp(4.6f));
        guideCornerShadowPaint.setColor(0x99000000);
        guideCornerShadowPaint.setStrokeCap(Paint.Cap.ROUND);

        guidePaint.setStyle(Paint.Style.STROKE);
        guidePaint.setStrokeWidth(dp(1.25f));
        guidePaint.setColor(0xFFFFB224);

        guideCornerPaint.setStyle(Paint.Style.STROKE);
        guideCornerPaint.setStrokeWidth(dp(2.6f));
        guideCornerPaint.setColor(0xFFFFB224);
        guideCornerPaint.setStrokeCap(Paint.Cap.ROUND);

        textPaint.setColor(0xCCFFFFFF); // white 80% (v0.2.2 placeholder over the frame)
        textPaint.setTypeface(Ui.medium());
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(dp(18f));

        textSubPaint.setColor(0x8CFFFFFF); // white 55%
        textSubPaint.setTypeface(Ui.regular());
        textSubPaint.setTextAlign(Paint.Align.CENTER);
        textSubPaint.setTextSize(dp(13f));

        flashPaint.setColor(Color.WHITE);

        focusShadowPaint.setStyle(Paint.Style.STROKE);
        focusShadowPaint.setColor(0xAA000000);
        focusShadowPaint.setStrokeWidth(dp(4.6f));
        focusShadowPaint.setStrokeCap(Paint.Cap.ROUND);

        focusPaint.setStyle(Paint.Style.STROKE);
        focusPaint.setColor(Color.WHITE);
        focusPaint.setStrokeWidth(dp(2.6f));
        focusPaint.setStrokeCap(Paint.Cap.ROUND);

        countdownDimPaint.setColor(0x5C040609); // rgba(4,6,9,0.36)

        countdownTrackPaint.setStyle(Paint.Style.STROKE);
        countdownTrackPaint.setStrokeWidth(dp(4.5f));
        countdownTrackPaint.setColor(0x33FFFFFF);

        countdownArcPaint.setStyle(Paint.Style.STROKE);
        countdownArcPaint.setStrokeWidth(dp(4.5f));
        countdownArcPaint.setStrokeCap(Paint.Cap.ROUND);
        countdownArcPaint.setColor(0xFFFF6A3D);

        countdownDotPaint.setColor(0xFFFF6A3D);

        countdownNumberPaint.setTypeface(Ui.black());
        countdownNumberPaint.setColor(Color.WHITE);
        countdownNumberPaint.setTextAlign(Paint.Align.CENTER);
        countdownNumberShadowPaint.setTypeface(Ui.black());
        countdownNumberShadowPaint.setColor(0x66000000);
        countdownNumberShadowPaint.setTextAlign(Paint.Align.CENTER);

        countdownCaptionPaint.setTypeface(Ui.medium());
        countdownCaptionPaint.setColor(0xF0FFFFFF);
        countdownCaptionPaint.setTextAlign(Paint.Align.CENTER);
        countdownCaptionShadowPaint.setTypeface(Ui.medium());
        countdownCaptionShadowPaint.setColor(0x66000000);
        countdownCaptionShadowPaint.setTextAlign(Paint.Align.CENTER);

        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                if (frame == null) return false;
                float factor = detector.getScaleFactor();
                float newZoom = clamp(zoom * factor, 1f, 8f);
                if (Math.abs(newZoom - zoom) > 0.0005f) {
                    zoom = newZoom;
                    if (zoom <= 1.001f) {
                        zoom = 1f;
                        panX = 0f;
                        panY = 0f;
                    }
                    clampPan();
                    notifyZoom();
                    invalidate();
                }
                return true;
            }
        });

        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                if (frame == null || zoom <= 1.001f) return false;
                float previousX = panX, previousY = panY;
                panX -= distanceX;
                panY -= distanceY;
                clampPan();
                if (panX != previousX || panY != previousY) invalidate();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (frame == null) return false;
                if (zoom > 1.05f) {
                    zoom = 1f;
                } else {
                    zoom = 2.5f;
                }
                panX = 0f;
                panY = 0f;
                clampPan();
                notifyZoom();
                invalidate();
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (tapCancelled) return true;
                if (hudHidden) {
                    if (revealHudListener != null) revealHudListener.onRevealHud();
                    return true;
                }
                if (frame == null) return false;
                if (imageRect.width() <= 0f || imageRect.height() <= 0f) return false;
                float x = e.getX();
                float y = e.getY();
                if (x < imageRect.left || x > imageRect.right || y < imageRect.top || y > imageRect.bottom) {
                    return false;
                }
                if (localLoupe) {
                    // Only transform the preview. Never touch the camera or recorded JPEGs.
                    float nx = (x - imageRect.left) / imageRect.width();
                    float ny = (y - imageRect.top) / imageRect.height();
                    zoom = Math.max(zoom, 2.5f);
                    float scale = baseScale() * zoom;
                    panX = (0.5f - nx) * frame.getWidth() * scale;
                    panY = (0.5f - ny) * frame.getHeight() * scale;
                    clampPan();
                    notifyZoom();
                    invalidate();
                    return true;
                }
                if (tapFocusBlocked) {
                    // Camera is recording: no AF mark, no command; Activity shows a throttled toast.
                    if (tapBlockedListener != null) tapBlockedListener.onTapFocusBlocked();
                    return true;
                }
                if (!tapFocusEnabled) return false;
                // A focus command is already pending: ignore extra taps without moving the mark.
                if (focusMarkVisible && focusMarkState == FOCUS_STATE_PENDING) return true;
                // Image-space coordinates account for fit/fill, zoom and pan because
                // imageRect is the exact on-screen rectangle of the frame.
                float nx = clamp((x - imageRect.left) / imageRect.width(), 0f, 1f);
                float ny = clamp((y - imageRect.top) / imageRect.height(), 0f, 1f);
                boolean accepted = tapFocusListener != null && tapFocusListener.onTapFocus(nx, ny);
                if (!accepted) return true;
                showFocusMark(x, y);
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                return true;
            }
        });
    }

    public void setOnZoomListener(OnZoomListener listener) {
        this.zoomListener = listener;
        notifyZoom();
    }

    public void setOnTapFocusListener(OnTapFocusListener listener) {
        this.tapFocusListener = listener;
    }

    public void setOnRevealHudListener(OnRevealHudListener listener) {
        this.revealHudListener = listener;
    }

    public void setOnTapFocusBlockedListener(OnTapFocusBlockedListener listener) {
        this.tapBlockedListener = listener;
    }

    private void notifyZoom() {
        if (zoomListener != null) zoomListener.onZoomChanged(zoom);
    }

    private float dp(float v) {
        return v * density;
    }

    private static float clamp(float v, float min, float max) {
        return v < min ? min : (v > max ? max : v);
    }

    // ------------------------------------------------------------------
    // Public monitor state
    // ------------------------------------------------------------------

    public void setFrame(Bitmap bitmap) {
        Bitmap old = frame;
        frame = bitmap;
        if (old != null && old != bitmap) old.recycle();
        if (frame == null) {
            zoom = 1f;
            panX = 0f;
            panY = 0f;
            hideFocusMark();
            notifyZoom();
        }
        analyze();
        clampPan();
        invalidate();
    }

    public void clearFrame() {
        Bitmap old = frame;
        frame = null;
        if (old != null) old.recycle();
        if (overlay != null) {
            overlay.recycle();
            overlay = null;
            overlayW = overlayH = 0;
        }
        hasHistogram = false;
        histMax = 0;
        histClipHighPercent = 0f;
        histClipLowPercent = 0f;
        Arrays.fill(histogram, 0);
        zoom = 1f;
        panX = 0f;
        panY = 0f;
        flashAlpha = 0f;
        hideFocusMark();
        notifyZoom();
        invalidate();
    }

    /**
     * Returns a private ARGB_8888 copy of the frame currently on screen (for saving a
     * photo) or null when no frame is available. Call from the main thread.
     */
    public Bitmap getFrameCopy() {
        Bitmap f = frame;
        if (f == null || f.isRecycled()) return null;
        try {
            return f.copy(Bitmap.Config.ARGB_8888, false);
        } catch (Throwable t) {
            return null;
        }
    }

    public float getZoom() {
        return zoom;
    }

    public void resetZoom() {
        zoom = 1f;
        panX = 0f;
        panY = 0f;
        notifyZoom();
        invalidate();
    }

    /** 0 = off, 1 = 3x3, 2 = golden ratio, 3 = center. */
    public void setGridMode(int mode) {
        gridMode = ((mode % 4) + 4) % 4;
        invalidate();
    }

    public int getGridMode() {
        return gridMode;
    }

    /** 0 or negative = off; otherwise frame width / height (e.g. 3/2, 16/9, 1, 4/5). */
    public void setGuideAspect(float aspect) {
        float v = (aspect > 0.01f && aspect < 20f) ? aspect : 0f;
        if (Math.abs(v - guideAspect) < 0.0001f) return;
        guideAspect = v;
        invalidate();
    }

    public float getGuideAspect() {
        return guideAspect;
    }

    public void setPeaking(boolean enabled) {
        peaking = enabled;
        analyze();
        invalidate();
    }

    public boolean isPeaking() {
        return peaking;
    }

    public void setZebra(boolean enabled) {
        zebra = enabled;
        analyze();
        invalidate();
    }

    public boolean isZebra() {
        return zebra;
    }

    public void setShowHistogram(boolean enabled) {
        showHistogram = enabled;
        analyze();
        invalidate();
    }

    public boolean isShowHistogram() {
        return showHistogram;
    }

    public void setFillMode(boolean enabled) {
        fillMode = enabled;
        panX = 0f;
        panY = 0f;
        clampPan();
        invalidate();
    }

    public boolean isFillMode() {
        return fillMode;
    }

    /** Clean mode: keep only the camera picture, hide every overlay. */
    public void setHudHidden(boolean hidden) {
        if (hudHidden == hidden) return;
        hudHidden = hidden;
        if (hidden) {
            hideFocusMark();
            flashAlpha = 0f;
        }
        invalidate();
    }

    public boolean isHudHidden() {
        return hudHidden;
    }

    public void setTapFocusEnabled(boolean enabled) {
        if (tapFocusEnabled != enabled) tapCancelled = true;
        tapFocusEnabled = enabled;
        if (!enabled) hideFocusMark();
    }

    public boolean isTapFocusEnabled() {
        return tapFocusEnabled;
    }

    void setLocalLoupe(boolean enabled) {
        if (enabled != localLoupe) tapCancelled = true;
        localLoupe = enabled;
    }

    void cancelPendingTap() { tapCancelled = true; }

    /** Blocked while recording, in MF or during a camera adjustment. */
    public void setTapFocusBlocked(boolean blocked) {
        if (tapFocusBlocked == blocked) return;
        tapCancelled = true;
        tapFocusBlocked = blocked;
        if (blocked) hideFocusMark();
        invalidate();
    }

    public boolean isTapFocusBlocked() {
        return tapFocusBlocked;
    }

    /** Explicitly hides the AF mark (also prevents a late result from bringing it back). */
    public void clearFocusMark() {
        hideFocusMark();
    }

    /** Countdown overlay: remaining/total seconds; total <= 0 hides it. */
    public void setCountdown(int remaining, int total) {
        int rem = Math.max(0, remaining);
        if (countdownVisible && rem == countdownRemaining && total == countdownTotal) return;
        countdownVisible = total > 0;
        countdownRemaining = rem;
        countdownTotal = Math.max(0, total);
        invalidate();
    }

    public void clearCountdown() {
        if (!countdownVisible && countdownRemaining == 0 && countdownTotal == 0) return;
        countdownVisible = false;
        countdownRemaining = 0;
        countdownTotal = 0;
        invalidate();
    }

    // ------------------------------------------------------------------
    // Histogram snapshot (data for HudView; drawing was moved out of MonitorView)
    // ------------------------------------------------------------------

    /** Fills out[0..63] with sums of 4 original bins each. Returns true if data is valid. */
    public boolean copyHistogram(int[] out) {
        if (out == null || out.length < 64) return false;
        if (!hasHistogram) {
            Arrays.fill(out, 0, 64, 0);
            return false;
        }
        for (int i = 0; i < 64; i++) {
            int b = i * 4;
            out[i] = histogram[b] + histogram[b + 1] + histogram[b + 2] + histogram[b + 3];
        }
        return true;
    }

    public float getClipHighPercent() {
        return histClipHighPercent;
    }

    public float getClipLowPercent() {
        return histClipLowPercent;
    }

    /**
     * AF result feedback: colors the mark green (ok) or red (fail).
     * The pending mark auto-hides after 1.8 s; if the camera reply arrives later, the mark
     * is shown again at the same spot with the final color (unless it was cleared
     * explicitly by clearFrame()/setHudHidden()/setTapFocusEnabled(false)/setTapFocusBlocked(true)).
     */
    public void setFocusMarkResult(boolean ok) {
        if (!focusMarkVisible) {
            if (!focusMarkHasPosition || hudHidden || frame == null) return;
            focusMarkVisible = true;
        }
        focusMarkState = ok ? FOCUS_STATE_OK : FOCUS_STATE_FAIL;
        removeCallbacks(focusMarkHideRunnable);
        postDelayed(focusMarkHideRunnable, FOCUS_MARK_HIDE_MS);
        postInvalidateOnAnimation();
    }

    /** White flash feedback when a photo is taken (suppressed in clean mode). */
    public void flash() {
        if (hudHidden) return;
        flashAlpha = 0.55f;
        invalidate();
    }

    private void showFocusMark(float x, float y) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            focusMarkVisible = false;
            focusMarkHasPosition = false;
            return;
        }
        float half = dp(28f); // 56dp square
        float cx;
        float cy;
        if (imageRect.width() >= half * 2f) {
            cx = clamp(x, imageRect.left + half, imageRect.right - half);
        } else {
            cx = imageRect.centerX();
        }
        if (imageRect.height() >= half * 2f) {
            cy = clamp(y, imageRect.top + half, imageRect.bottom - half);
        } else {
            cy = imageRect.centerY();
        }
        cx = clamp(cx, dp(36f), w - dp(36f));
        cy = clamp(cy, dp(36f), h - dp(36f));
        focusMarkX = cx;
        focusMarkY = cy;
        focusMarkState = FOCUS_STATE_PENDING;
        focusMarkVisible = true;
        focusMarkHasPosition = true;
        removeCallbacks(focusMarkHideRunnable);
        postDelayed(focusMarkHideRunnable, FOCUS_MARK_HIDE_MS);
        postInvalidateOnAnimation();
    }

    private void hideFocusMark() {
        removeCallbacks(focusMarkHideRunnable);
        focusMarkHasPosition = false;
        if (focusMarkVisible) {
            focusMarkVisible = false;
            invalidate();
        }
    }

    // ------------------------------------------------------------------
    // Geometry
    // ------------------------------------------------------------------

    private float baseScale() {
        if (frame == null) return 1f;
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) return 1f;
        float sx = (float) vw / frame.getWidth();
        float sy = (float) vh / frame.getHeight();
        return fillMode ? Math.max(sx, sy) : Math.min(sx, sy);
    }

    private void clampPan() {
        if (frame == null || getWidth() <= 0 || getHeight() <= 0) {
            panX = 0f;
            panY = 0f;
            return;
        }
        float s = baseScale() * zoom;
        float iw = frame.getWidth() * s;
        float ih = frame.getHeight() * s;
        float excessX = Math.max(0f, (iw - getWidth()) / 2f);
        float excessY = Math.max(0f, (ih - getHeight()) / 2f);
        panX = clamp(panX, -excessX, excessX);
        panY = clamp(panY, -excessY, excessY);
        if (zoom <= 1.001f) {
            panY = 0f;
            if (iw <= getWidth() + 0.5f) panX = 0f;
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        clampPan();
        hideFocusMark();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) tapCancelled = false;
        boolean handled = scaleDetector.onTouchEvent(event);
        handled |= gestureDetector.onTouchEvent(event);
        return handled || super.onTouchEvent(event);
    }

    // ------------------------------------------------------------------
    // Analysis: histogram, zebra, focus peaking
    // ------------------------------------------------------------------

    private void analyze() {
        boolean needOverlay = peaking || zebra;
        if (frame == null) {
            recycleOverlay();
            hasHistogram = false;
            return;
        }
        if (!needOverlay && !showHistogram) {
            recycleOverlay();
            hasHistogram = false;
            return;
        }

        int bw = frame.getWidth();
        int bh = frame.getHeight();
        int aw, ah;
        if (bw > 720) {
            aw = 720;
            ah = Math.max(1, Math.round(bh * 720f / bw));
        } else {
            aw = bw;
            ah = bh;
        }

        Bitmap work = frame;
        boolean scaled = false;
        if (aw != bw || ah != bh) {
            try {
                work = Bitmap.createScaledBitmap(frame, aw, ah, true);
                scaled = true;
            } catch (Throwable t) {
                work = frame;
                aw = bw;
                ah = bh;
            }
        }

        int n = aw * ah;
        if (srcPixels == null || srcPixels.length < n) {
            srcPixels = new int[n];
            luma = new int[n];
        }
        work.getPixels(srcPixels, 0, aw, 0, 0, aw, ah);
        if (scaled && work != frame) work.recycle();

        int[] src = srcPixels;
        int[] lum = luma;
        Arrays.fill(histogram, 0);
        for (int i = 0; i < n; i++) {
            int c = src[i];
            int r = (c >> 16) & 0xFF;
            int g = (c >> 8) & 0xFF;
            int b = c & 0xFF;
            int y = (77 * r + 150 * g + 29 * b) >> 8;
            lum[i] = y;
            histogram[y]++;
        }

        int clipLow = histogram[0] + histogram[1] + histogram[2];
        int clipHigh = histogram[253] + histogram[254] + histogram[255];
        histClipLowPercent = 100f * clipLow / n;
        histClipHighPercent = 100f * clipHigh / n;

        histMax = 0;
        for (int v : histogram) if (v > histMax) histMax = v;
        hasHistogram = histMax > 0;

        if (!needOverlay) {
            recycleOverlay();
            return;
        }

        if (overlay == null || overlayW != aw || overlayH != ah) {
            if (overlay != null) overlay.recycle();
            overlay = Bitmap.createBitmap(aw, ah, Bitmap.Config.ARGB_8888);
            overlayW = aw;
            overlayH = ah;
            overlayPixels = new int[n];
        } else if (overlayPixels == null || overlayPixels.length < n) {
            overlayPixels = new int[n];
        }

        int[] ov = overlayPixels;
        Arrays.fill(ov, 0);
        final int peakThreshold = 110; // |Gx| + |Gy| on 8-bit luma
        final int zebraThreshold = 235;

        for (int y = 1; y < ah - 1; y++) {
            int row = y * aw;
            int rowUp = row - aw;
            int rowDown = row + aw;
            for (int x = 1; x < aw - 1; x++) {
                int idx = row + x;
                int pixel = 0;

                if (zebra && lum[idx] >= zebraThreshold) {
                    // Dark diagonal stripes over blown-out highlights.
                    if (((x + y) & 7) < 3) pixel = 0xB8000000;
                }

                if (peaking) {
                    int tl = lum[rowUp + x - 1];
                    int tc = lum[rowUp + x];
                    int tr = lum[rowUp + x + 1];
                    int ml = lum[row + x - 1];
                    int mr = lum[row + x + 1];
                    int bl = lum[rowDown + x - 1];
                    int bc = lum[rowDown + x];
                    int br = lum[rowDown + x + 1];
                    int gx = (tr + 2 * mr + br) - (tl + 2 * ml + bl);
                    int gy = (bl + 2 * bc + br) - (tl + 2 * tc + tr);
                    int mag = Math.abs(gx) + Math.abs(gy);
                    if (mag > peakThreshold) {
                        // Stronger edges get brighter/more opaque red.
                        int alpha = mag > peakThreshold * 2 ? 0xFF : 0xCC;
                        pixel = (alpha << 24) | 0x00FF3B30;
                    }
                }

                ov[idx] = pixel;
            }
        }

        overlay.setPixels(ov, 0, aw, 0, 0, aw, ah);
    }

    private void recycleOverlay() {
        if (overlay != null) {
            overlay.recycle();
            overlay = null;
            overlayW = overlayH = 0;
        }
    }

    // ------------------------------------------------------------------
    // Drawing
    // ------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xFF000000);

        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) return;

        boolean hasFrame = frame != null;
        if (hasFrame) {
            float s = baseScale() * zoom;
            float dx = (w - frame.getWidth() * s) / 2f + panX;
            float dy = (h - frame.getHeight() * s) / 2f + panY;
            drawMatrix.setScale(s, s);
            drawMatrix.postTranslate(dx, dy);
            imageRect.set(dx, dy, dx + frame.getWidth() * s, dy + frame.getHeight() * s);
            canvas.drawBitmap(frame, drawMatrix, bitmapPaint);
        }

        if (hudHidden) return;

        if (!hasFrame) {
            drawPlaceholder(canvas, w, h);
            if (countdownVisible) drawCountdown(canvas, w, h);
            return;
        }

        if (overlay != null) {
            canvas.drawBitmap(overlay, drawMatrix, bitmapPaint);
        }

        drawGuide(canvas, w, h);
        drawGrid(canvas, w, h);
        if (focusMarkVisible) drawFocusMark(canvas);
        if (countdownVisible) drawCountdown(canvas, w, h);

        if (flashAlpha > 0.01f) {
            flashPaint.setAlpha((int) (flashAlpha * 255f));
            canvas.drawRect(0, 0, w, h, flashPaint);
            flashAlpha *= 0.78f;
            if (flashAlpha > 0.02f) postInvalidateOnAnimation();
            else flashAlpha = 0f;
        }
    }

    private void drawPlaceholder(Canvas canvas, int w, int h) {
        float cx = w * 0.5f;
        float titleY = h * 0.5f - dp(8f);
        canvas.drawText("Ожидание кадров…", cx, titleY, textPaint);

        String hint = "Картинка появится, когда камера начнёт передачу. Если её нет дольше 8 с, откройте «ЖУРНАЛ» в шапке.";
        float maxW = Math.min(dp(280f), w - dp(32f));
        float lineH = dp(18f);
        float y = titleY + dp(26f);
        String[] words = hint.split(" ");
        StringBuilder line = new StringBuilder();
        for (String wd : words) {
            String candidate = line.length() == 0 ? wd : line + " " + wd;
            if (line.length() > 0 && textSubPaint.measureText(candidate) > maxW) {
                canvas.drawText(line.toString(), cx, y, textSubPaint);
                y += lineH;
                line.setLength(0);
                line.append(wd);
            } else {
                line.setLength(0);
                line.append(candidate);
            }
            if (y > h - dp(12f)) break;
        }
        if (line.length() > 0 && y <= h - dp(12f)) {
            canvas.drawText(line.toString(), cx, y, textSubPaint);
        }
    }

    private void drawGuide(Canvas canvas, int w, int h) {
        if (guideAspect <= 0.01f) return;
        float l = imageRect.left;
        float t = imageRect.top;
        float r = imageRect.right;
        float b = imageRect.bottom;
        float iw = r - l;
        float ih = b - t;
        if (iw <= 1f || ih <= 1f) return;

        // Largest rectangle with the requested aspect ratio centered in the image.
        float gw = iw;
        float gh = gw / guideAspect;
        if (gh > ih) {
            gh = ih;
            gw = gh * guideAspect;
        }
        float cx = l + iw / 2f;
        float cy = t + ih / 2f;
        guideRect.set(cx - gw / 2f, cy - gh / 2f, cx + gw / 2f, cy + gh / 2f);

        float clipL = Math.max(0f, l);
        float clipT = Math.max(0f, t);
        float clipR = Math.min(w, r);
        float clipB = Math.min(h, b);
        if (clipR <= clipL || clipB <= clipT) return;

        canvas.save();
        canvas.clipRect(clipL, clipT, clipR, clipB);
        // Dim the part of the picture that falls outside the guide frame.
        canvas.drawRect(clipL, clipT, clipR, guideRect.top, guideDimPaint);
        canvas.drawRect(clipL, guideRect.bottom, clipR, clipB, guideDimPaint);
        float midTop = Math.max(clipT, guideRect.top);
        float midBottom = Math.min(clipB, guideRect.bottom);
        if (midBottom > midTop) {
            canvas.drawRect(clipL, midTop, guideRect.left, midBottom, guideDimPaint);
            canvas.drawRect(guideRect.right, midTop, clipR, midBottom, guideDimPaint);
        }
        canvas.drawRect(guideRect, guideShadowPaint);
        canvas.drawRect(guideRect, guidePaint);

        // Corner brackets
        float arm = Math.min(dp(22f), Math.min(0.09f * gw, 0.14f * gh));
        if (arm > dp(2f)) {
            float x1 = guideRect.left, x2 = guideRect.right;
            float y1 = guideRect.top, y2 = guideRect.bottom;
            drawGuideCorners(canvas, x1, y1, x2, y2, arm, guideCornerShadowPaint);
            drawGuideCorners(canvas, x1, y1, x2, y2, arm, guideCornerPaint);
        }
        canvas.restore();
    }

    private void drawGuideCorners(Canvas canvas, float x1, float y1, float x2, float y2,
                                  float arm, Paint p) {
        // top-left
        canvas.drawLine(x1, y1, x1 + arm, y1, p);
        canvas.drawLine(x1, y1, x1, y1 + arm, p);
        // top-right
        canvas.drawLine(x2, y1, x2 - arm, y1, p);
        canvas.drawLine(x2, y1, x2, y1 + arm, p);
        // bottom-left
        canvas.drawLine(x1, y2, x1 + arm, y2, p);
        canvas.drawLine(x1, y2, x1, y2 - arm, p);
        // bottom-right
        canvas.drawLine(x2, y2, x2 - arm, y2, p);
        canvas.drawLine(x2, y2, x2, y2 - arm, p);
    }

    private void drawGrid(Canvas canvas, int w, int h) {
        if (gridMode == 0) return;
        float l = imageRect.left;
        float t = imageRect.top;
        float r = imageRect.right;
        float b = imageRect.bottom;

        float clipL = Math.max(0f, l);
        float clipT = Math.max(0f, t);
        float clipR = Math.min(w, r);
        float clipB = Math.min(h, b);
        if (clipR <= clipL || clipB <= clipT) return;

        canvas.save();
        canvas.clipRect(clipL, clipT, clipR, clipB);

        if (gridMode == 1) {
            // Rule of thirds.
            for (int i = 1; i <= 2; i++) {
                float x = l + (r - l) * i / 3f;
                float y = t + (b - t) * i / 3f;
                canvas.drawLine(x, t, x, b, gridShadowPaint);
                canvas.drawLine(x, t, x, b, gridPaint);
                canvas.drawLine(l, y, r, y, gridShadowPaint);
                canvas.drawLine(l, y, r, y, gridPaint);
            }
        } else if (gridMode == 2) {
            // Golden ratio.
            float fx1 = l + (r - l) * 0.382f;
            float fx2 = l + (r - l) * 0.618f;
            float fy1 = t + (b - t) * 0.382f;
            float fy2 = t + (b - t) * 0.618f;
            canvas.drawLine(fx1, t, fx1, b, gridShadowPaint);
            canvas.drawLine(fx1, t, fx1, b, gridPaint);
            canvas.drawLine(fx2, t, fx2, b, gridShadowPaint);
            canvas.drawLine(fx2, t, fx2, b, gridPaint);
            canvas.drawLine(l, fy1, r, fy1, gridShadowPaint);
            canvas.drawLine(l, fy1, r, fy1, gridPaint);
            canvas.drawLine(l, fy2, r, fy2, gridShadowPaint);
            canvas.drawLine(l, fy2, r, fy2, gridPaint);
        }

        // Center reticle for every non-off grid mode.
        float cx = l + (r - l) / 2f;
        float cy = t + (b - t) / 2f;
        float arm = Math.min(w, h) * 0.038f;
        float gap = arm * 0.30f;

        drawReticleLine(canvas, cx - arm, cy, cx - gap, cy);
        drawReticleLine(canvas, cx + gap, cy, cx + arm, cy);
        drawReticleLine(canvas, cx, cy - arm, cx, cy - gap);
        drawReticleLine(canvas, cx, cy + gap, cx, cy + arm);

        if (gridMode == 3) {
            float radius = Math.min(r - l, b - t) * 0.16f;
            float axis = radius * 1.35f;
            canvas.drawLine(cx - axis, cy, cx + axis, cy, gridShadowPaint);
            canvas.drawLine(cx, cy - axis, cx, cy + axis, gridShadowPaint);
            canvas.drawLine(cx - axis, cy, cx + axis, cy, gridPaint);
            canvas.drawLine(cx, cy - axis, cx, cy + axis, gridPaint);
            canvas.drawCircle(cx, cy, radius, gridShadowPaint);
            canvas.drawCircle(cx, cy, radius, gridPaint);
        }
        canvas.restore();
    }

    private void drawReticleLine(Canvas canvas, float x1, float y1, float x2, float y2) {
        canvas.drawLine(x1, y1, x2, y2, gridShadowPaint);
        canvas.drawLine(x1, y1, x2, y2, gridPaint);
    }

    private void drawFocusMark(Canvas canvas) {
        float half = dp(28f); // 56dp square
        float arm = dp(14f);
        float left = focusMarkX - half;
        float right = focusMarkX + half;
        float top = focusMarkY - half;
        float bottom = focusMarkY + half;
        int color;
        if (focusMarkState == FOCUS_STATE_OK) color = 0xFF4ADE80;
        else if (focusMarkState == FOCUS_STATE_FAIL) color = 0xFF6B6B;
        else color = 0xFFFFFFFF;
        focusPaint.setColor(color);
        focusDotPaint.setColor(color);
        drawFocusCorner(canvas, left, top, 1, 1, arm);
        drawFocusCorner(canvas, right, top, -1, 1, arm);
        drawFocusCorner(canvas, left, bottom, 1, -1, arm);
        drawFocusCorner(canvas, right, bottom, -1, -1, arm);
        canvas.drawCircle(focusMarkX, focusMarkY, dp(2.0f), focusDotPaint);
    }

    private void drawFocusCorner(Canvas canvas, float x, float y, int sx, int sy, float arm) {
        float x2 = x + sx * arm;
        float y2 = y + sy * arm;
        canvas.drawLine(x, y, x2, y, focusShadowPaint);
        canvas.drawLine(x, y, x, y2, focusShadowPaint);
        canvas.drawLine(x, y, x2, y, focusPaint);
        canvas.drawLine(x, y, x, y2, focusPaint);
    }

    private void drawCountdown(Canvas canvas, int w, int h) {
        canvas.drawRect(0f, 0f, w, h, countdownDimPaint);
        float cx = w * 0.5f;
        float cy = h * 0.5f - dp(6f); // DESIGN-v0.2.2 10.4: ring slightly above the exact centre
        float r = dp(86f);
        canvas.drawCircle(cx, cy, r, countdownTrackPaint);
        float total = countdownTotal > 0 ? countdownTotal : 1;
        float frac = clamp((float) countdownRemaining / (float) total, 0f, 1f);
        if (frac > 0f) {
            countdownRect.set(cx - r, cy - r, cx + r, cy + r);
            canvas.drawArc(countdownRect, -90f, 360f * frac, false, countdownArcPaint);
            double endRad = Math.toRadians(-90.0 + 360.0 * frac);
            float ex = cx + (float) Math.cos(endRad) * r;
            float ey = cy + (float) Math.sin(endRad) * r;
            canvas.drawCircle(ex, ey, dp(2.6f), countdownDotPaint);
        }

        String num = String.valueOf(Math.max(0, countdownRemaining));
        float numSize = dp(92f);
        countdownNumberPaint.setTextSize(numSize);
        countdownNumberShadowPaint.setTextSize(numSize);
        float baseline = cy - (countdownNumberPaint.ascent() + countdownNumberPaint.descent()) * 0.5f;
        float shadowOff = dp(3f);
        canvas.drawText(num, cx, baseline + shadowOff, countdownNumberShadowPaint);
        canvas.drawText(num, cx, baseline, countdownNumberPaint);

        String cap = "Спуск через " + Math.max(0, countdownRemaining) + " с";
        float capSize = dp(15f);
        countdownCaptionPaint.setTextSize(capSize);
        countdownCaptionShadowPaint.setTextSize(capSize);
        float capCy = cy + r + dp(28f); // caption centre 28 dp under the ring
        float capBase = capCy - (countdownCaptionPaint.ascent() + countdownCaptionPaint.descent()) * 0.5f;
        canvas.drawText(cap, cx, capBase + dp(2f), countdownCaptionShadowPaint);
        canvas.drawText(cap, cx, capBase, countdownCaptionPaint);
    }
}
