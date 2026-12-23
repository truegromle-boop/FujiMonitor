package com.fujimonitor.app;

import java.util.List;
import java.util.Map;
import static com.fujimonitor.app.CameraSettings.*;

/** Immutable preview snapshot. Movie settings are not inferred from stills. */
final class MonitorControls {
    private static final int[] CODES = {PROP_ISO, PROP_SHUTTER, PROP_FNUMBER, PROP_EV, PROP_WB, PROP_FILM_SIM};
    private static final String[] LABELS = {"ISO", "S", "F", "EV", "WB", "FILM"};
    static final int COUNT = CODES.length;
    static final class Change {
        final int code, value, size;
        Change(int code, int value, int size) {
            this.code = code;
            this.value = value;
            this.size = size;
        }
    }

    private final List<Capability> caps;
    private final Map<Integer,Integer> current;
    private final boolean supported;
    private final String[] text = new String[COUNT];
    private final Change[] up = new Change[COUNT], down = new Change[COUNT];

    MonitorControls(byte[] descriptors, byte[] snapshot, boolean supportedCamera) {
        this(parseCapabilities(descriptors), parseSnapshot(snapshot), supportedCamera);
    }

    private MonitorControls(List<Capability> caps, Map<Integer,Integer> current, boolean supported) {
        this.caps = caps;
        this.current = current;
        this.supported = supported;
        for (int i = 0; i < COUNT; i++) {
            Integer raw = current.get(CODES[i]);
            text[i] = raw == null ? "?" : format(i, raw);
            up[i] = next(i, 1);
            down[i] = next(i, -1);
        }
    }

    MonitorControls refreshed(byte[] events) {
        return new MonitorControls(caps, parseSnapshot(events), supported);
    }

    static String label(int i) { return LABELS[i]; }
    String value(int i) { return text[i]; }
    boolean editable(int i) { return plan(i, 1) != null || plan(i, -1) != null; }
    boolean manualFocus() { return current.getOrDefault(PROP_FOCUS_MODE, -1) == 1; }
    boolean autofocusKnown() {
        int mode = current.getOrDefault(PROP_FOCUS_MODE, -1);
        return mode == 0x8001 || mode == 0x8002;
    }
    boolean available() { return supported && !caps.isEmpty() && !current.isEmpty(); }
    boolean has(int i) { return current.containsKey(CODES[i]); }
    boolean sameValue(int i, MonitorControls old) {
        return has(i) && current.get(CODES[i]).equals(old.current.get(CODES[i]));
    }
    boolean matches(Change cmd, MonitorControls previous) {
        Integer raw = current.get(cmd.code);
        if (raw == null) return false;
        if (cmd.size != 0) return raw == cmd.value;
        Integer old = previous.current.get(cmd.code);
        if (old == null) return false;
        if (cmd.code == PROP_FNUMBER) return raw > 0 && raw < 65535 && Integer.compare(raw, old) == cmd.value;
        if (cmd.code == PROP_EV) return Short.compare(raw.shortValue(), old.shortValue()) * cmd.value > 0;
        if (cmd.code != PROP_SHUTTER || raw == -1 || raw == 0 || old == -1 || old == 0) return false;
        double a = exposureTime(old), b = exposureTime(raw);
        return Double.isFinite(a) && Double.isFinite(b) && Double.compare(a,b) == cmd.value;
    }
    private static double exposureTime(int raw) { return raw < 0 ? 1000.0 / (raw & 0x0fffffff) : raw / 1000.0; }
    Change plan(int i, int direction) {
        if (i < 0 || i >= COUNT) return null;
        return direction == 1 ? up[i] : direction == -1 ? down[i] : null;
    }

    private Change next(int i, int dir) {
        if (!available() || current.getOrDefault(0xD20C, 0) != 0 || current.getOrDefault(0xDF00, 6) != 6) return null;
        int code = CODES[i];
        Capability c = findCapability(caps, code);
        Integer raw = current.get(code);
        if (c == null || !c.isWritable() || raw == null) return null;
        int program = current.getOrDefault(PROP_PROGRAM, 0);
        // X-A5 lists for shutter/aperture are incomplete. Use a single relative
        // step, never synthesize direct values from those lists.
        switch (code) {
            case PROP_SHUTTER:
                return c.dataType == 6 && (program == 1 || program == 4) && raw != -1
                        ? new Change(code, dir, 0) : null;
            case PROP_FNUMBER:
                return c.dataType == 4 && (program == 1 || program == 3) && raw > 0 && raw < 65535
                        ? new Change(code, dir, 0) : null;
            case PROP_EV:
                return c.dataType == 3 && program >= 2 && program <= 4
                        ? new Change(code, dir, 0) : null;
            default: break;
        }
        if (c.formFlag != 2 || c.values == null || c.values.length < 2 ||
                c.dataType != (code == PROP_ISO ? 6 : 4)) return null;
        int pos = -1;
        for (int j = 0; j < c.values.length; j++) {
            if (c.values[j] == raw) {
                if (pos != -1) return null;
                pos = j;
            }
        }
        if (pos < 0) return null;
        if (code == PROP_ISO) {
            // Keep ISO families (plain, emulated, auto limits) separate. The
            // descriptor is often descending, and mixes high-bit flag sets.
            int nearest = raw, distance = Integer.MAX_VALUE;
            for (int v : c.values) {
                if (((raw ^ v) & 0xff000000) != 0 || (v & 0xffffff) == 0 || v == -1) continue;
                int delta = (v - raw) * dir;
                if (delta > 0 && delta < distance) { nearest = v; distance = delta; }
            }
            return nearest != raw ? new Change(code, nearest, 4) : null;
        }
        int at = pos + dir;
        if (at < 0 || at >= c.values.length || c.values[at] <= 0 || c.values[at] >= 65535) return null;
        return new Change(code, c.values[at], 2);
    }

    private static String format(int i, int raw) {
        switch (CODES[i]) {
            case PROP_ISO: return decodeIso(raw).replace("ISO ", "").replace(" AUTO", "A").replace(" EMU", "E");
            case PROP_SHUTTER: return decodeShutter(raw);
            case PROP_FNUMBER: return decodeAperture(raw);
            case PROP_EV: return decodeEv(raw);
            case PROP_WB: return whiteBalanceName(raw).replace("Incandescent", "Лампа")
                    .replace("Fluorescent ", "FL").replace("Daylight", "День").replace("Shade", "Тень")
                    .replace("Color Temp", "K").replace("Underwater", "Вода").replace("WB #", "#");
            case PROP_FILM_SIM: return filmSimulationName(raw).split("/")[0].replace("Classic Chrome", "Chrome")
                    .replace("FilmSim #", "#").replace("ACROS ", "AC ");
            default: return "?";
        }
    }
}
