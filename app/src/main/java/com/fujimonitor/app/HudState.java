package com.fujimonitor.app;

/**
 * Mutable snapshot of everything the v0.2.2 HUD draws (DESIGN-v0.2.2 section 2.2).
 * One instance lives in MainActivity; syncHudState() fills it and HudView.setState()
 * copies the fields (with change detection) so onDraw needs no allocations.
 * Display strings are prepared by MainActivity in syncHudState(), never in onDraw.
 */
final class HudState {
    // Primary ring button states
    static final int PRIM_PHOTO_IDLE = 0;
    static final int PRIM_PHOTO_SHUTTER = 1;
    static final int PRIM_VIDEO_IDLE = 2;
    static final int PRIM_VIDEO_REC = 3;
    static final int PRIM_VIDEO_WARN = 4;
    static final int PRIM_VIDEO_STARTING = 5;
    static final int PRIM_VIDEO_STOPPING = 6;
    static final int PRIM_VIDEO_DISABLED = 7;

    // Phone recording indicator mode (top-centre timer / clean-screen timer)
    static final int PHONE_NONE = 0;
    static final int PHONE_BACKUP = 1;   // auto-backup while camera records
    static final int PHONE_PHONE = 2;    // manual "REC ТЕЛ." (also keeps running after camera stop)
    static final int PHONE_SAVING = 3;   // finalizing ("СОХРАНЕНИЕ…")

    // Tap-to-focus icon state
    static final int AF_OFF = 0;
    static final int AF_ON = 1;
    static final int AF_BLOCKED = 2;
    static final int AF_LOUPE = 3;
    static final int AF_LOUPE_OFF = 4;

    // Auto-backup icon state
    static final int AB_OFF = 0;
    static final int AB_ON = 1;       // armed: accent + dot
    static final int AB_ACTIVE = 2;   // writing now: teal + dot
    static final int AB_BLOCKED = 3;  // recording/saving: dim + lock

    // Manual REC ТЕЛ. icon state
    static final int RT_IDLE = 0;
    static final int RT_REC = 1;
    static final int RT_BLOCKED = 2;

    // Tabs / flags
    int tab;                 // 0 photo, 1 video
    boolean locked;
    boolean frozen;
    boolean countdownActive;
    boolean clean;
    MonitorControls controls;
    int changing = -1;

    // Assistants
    int gridMode;
    boolean guideOn;
    boolean fill;
    boolean peaking;
    boolean zebra;
    boolean histogram;
    int afState;
    boolean zoomActive;
    String zoomText;         // "2.5x" or null
    int autoBackupState;
    int timerSec;
    String timerValue;       // "5с" or null
    int recTelState;

    // Primary ring
    int primaryState;

    // Recording timers
    boolean camActive;
    boolean camWarn;
    String camText;          // "КАМЕРА 00:42" / "! КАМЕРА 00:42" or null
    String cleanCamText;     // "00:42" or null
    int phoneMode;
    String phoneText;        // "БЭКАП 00:42" / "ТЕЛЕФОН 00:42" / "СОХРАНЕНИЕ…" or null
    String cleanPhoneText;   // "БЭКАП 00:42" / "ТЕЛ 00:42" / "СОХРАНЕНИЕ…" or null

    // Status row
    boolean live;
    String fpsText;          // "59.4" or null
    String resText;          // "640×480" or null
    int batteryPct = -1;     // 0..100 or -1 unknown
    String pctText;          // "82%" or null
    boolean showFree;
    String freeText;         // "54.3 ГБ" or null
}
