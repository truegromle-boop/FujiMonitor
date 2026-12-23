package com.fujimonitor.app;

/** Limited diagnostics: point test outside REC, separate bounded movie test. */
final class Native {
    static { System.loadLibrary("fujimonitor"); }
    private Native() {}
    static native int connect(String client, long networkHandle);
    static native int getRemoteVersion();
    static native int getCameraState();
    static native String getCameraName();
    static native int afReadPoint();
    static native int afMovePoint(int expected, int target);
    static native int testMovieStart();
    static native int testMovieFrame(byte[] jpeg);
    static native int testMovieRead(int[] out);
    static native int testMovieMove();
    static native int testMovieStop();
    static native int restoreAfterMovie();
    static native void cancelMovieTest();
    static native int prepareMovieTest();
    static native int repeatSuite();
    static native int startLiveview();
    static native byte[] cachedSettingsPayload(int code);
    static native byte[] readFrame(int timeoutMs);
    static native int getLastReadError();
    static native int[] galleryHandles();
    static native String[] galleryInfo(int handle);
    static native byte[] galleryThumb(int handle);
    static native void nativeAbort();
    static native void disconnect();
    /** Read-only diagnostic: PTP 0x9028 ReadMemory. No WriteMemory/ExecCode. */
    static native int readMemory(int address, int length, byte[] out);
    /** Read-only 0x902B GetPropertyDescriptors. */
    static native byte[] readCapabilities();
    /** Read-only 0x1015 / D212 snapshot. */
    static native byte[] readAllSettings();
}
