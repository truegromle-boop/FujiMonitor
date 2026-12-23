package com.fujimonitor.app;

/** JNI bridge to the vendored libfuji/libpict code. */
final class Native {
    static {
        System.loadLibrary("fujimonitor");
    }

    private Native() {}

    /**
     * Opens TCP 192.168.0.1:55740 and runs the Fuji handshake + setup. 0 = ok.
     * networkHandle is android.net.Network.getNetworkHandle(); all sockets are
     * explicitly bound to that Wi-Fi network via android_setsocknetwork().
     */
    static native int connect(String clientName, long networkHandle);

    static native String getCameraName();

    static native int getCameraState();

    static native int getRemoteVersion();

    /** Sends OpenCapture and connects event/video sockets. 0 = ok. */
    static native int startLiveview();

    /** Local copy from startLiveview only. No PTP I/O. Null if unavailable. */
    static native byte[] cachedSettingsPayload(int code);

    /** Invalidate deferred AF/adjustments without blocking STOP or a transaction already on the wire. */
    static native int newPreviewToken();
    /** 902B and zero read descriptors and D212 respectively; writes include a D212 readback. */
    static native int adjustPreview(int code, int value, int size, byte[] events, int token);

    // Exclusive gallery session after connect(), instead of startLiveview().
    // Use one background worker; null = failure, empty handles = empty card.
    static native int[] galleryHandles();

    // Name, bytes, PTP format, capture date, protection, storage ID (decimal numbers).
    static native String[] galleryInfo(int handle);
    static native byte[] galleryThumb(int handle);

    // Caller owns fd. Zero means success, otherwise local error or PTP response.
    static native int galleryDownload(int handle, int fd, long expectedBytes, String[] expectedInfo);

    // Only after explicit confirmation and verification of the local copy.
    static native int galleryDelete(int handle, String[] expectedInfo);

    /**
     * Waits up to timeoutMs for the first data. Once started, a frame has
     * a separate assembly deadline. On a partial frame error end the session.
     * Returns null on timeout (last read error stays 0) or on failure (check
     * getLastReadError()). Must only be called from the dedicated reader thread.
     */
    static native byte[] readFrame(int timeoutMs);

    /** Final reader cancellation for this session; leaves the command socket alive for STOP. */
    static native void stopFrameReader();

    static native int getLastReadError();

    /** Takes a photo (PTP InitiateCapture). 0 = ok. */
    static native int capture();

    /** Experimental vendor movie opcodes 0x9020 / 0x9021. 0 = ok. */
    static native int movie(boolean start);

    /**
     * Experimental touch focus: Fuji SetFocusPoint 0x9026, grid x 1..13, y 1..7.
     * 0 = camera accepted the command; positive value is a PTP return code.
     */
    static native int focusPoint(int x, int y, int token);

    /** Reads pending Fuji event/property changes from the command channel. */
    static native int pollEvents();

    // ------------------------------------------------------------------
    // v0.3.0 manual settings protocol layer. Not called from the UI yet.
    // All functions must run on the background executor (never on the UI
    // thread), one command at a time. While the camera is recording video
    // they refuse locally (-4004 / null) because only movie STOP (0x9021)
    // is allowed in REC until phase 7 of docs/MANUAL-CONTROLS-RESEARCH.md
    // is verified on the X-A5.
    // ------------------------------------------------------------------

    /**
     * GetPropertyDescriptors 0x902B. Returns the raw payload bytes for
     * CameraSettings.parseCapabilities(), or null on error (error details are
     * written to the native log). In REC returns null (refused).
     */
    static native byte[] readCapabilities();

    /**
     * GetDevicePropValue 0x1015 for property 0xD212 (current settings
     * snapshot). Returns the raw payload bytes for
     * CameraSettings.parseSnapshot(), or null on error. In REC returns null.
     */
    static native byte[] readAllSettings();

    /**
     * Single GetDevicePropValue 0x1015. On success returns 0 and writes
     * out[0] = raw value bits, out[1] = payload length (1, 2 or 4); out is
     * zeroed on failure. Positive return is a PTP error code, negative is a
     * local code: -1 no session/abort, -4004 movie recording is active,
     * -4005 invalid argument/payload, -4006 session poisoned.
     */
    static native int getSetting(int code, int[] out);

    /**
     * SetDevicePropValue 0x1016. size must be 2 (ptp_set_prop_value16) or 4
     * (ptp_set_prop_value). Returns 0, a positive PTP error code, or a
     * negative local code (-4004 in REC, -4005 bad args, -4006 poisoned,
     * -1 no session). Caller must read the value back afterwards.
     */
    static native int setSetting(int code, int value, int size);

    /**
     * Vendor relative step opcodes 0x902C (shutter), 0x902D (aperture),
     * 0x902E (exposure bias). dir must be +1 (param 1) or -1 (param 0).
     * Same return codes as setSetting(); refused in REC (-4004).
     */
    static native int stepSetting(int opcode, int dir);

    /**
     * Shuts down all sockets without waiting for the PTP command lock. Wakes up a
     * thread blocked in readFrame()/capture()/movie(); the following disconnect()
     * then skips protocol goodbye and just closes everything.
     */
    static native void nativeAbort();

    /** True while a PTP command (capture/movie/focus) is actually inside ptp_send. */
    static native boolean isCommandInFlight();

    /** Stops liveview (best effort), closes session and sockets. */
    static native void disconnect();

    static native String nativeGetLog();

    static native void nativeClearLog();

    static native void nativeLog(String msg);
}
