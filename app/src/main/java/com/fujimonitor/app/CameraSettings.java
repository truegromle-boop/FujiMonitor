package com.fujimonitor.app;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Parser and value formatters for the v0.3.0 manual-settings protocol layer.
 *
 * Pure Java (no Android imports) so the parsing logic can be checked on a host.
 * Only consumes supplied payloads; no camera commands or Android dependencies.
 */
final class CameraSettings {
    private CameraSettings() {}

    // Property codes used by the manual-settings panel (see docs/MANUAL-CONTROLS-RESEARCH.md).
    static final int PROP_FNUMBER = 0x5007;
    static final int PROP_WB = 0x5005;
    static final int PROP_FOCUS_MODE = 0x500A;
    static final int PROP_EV = 0x5010;
    static final int PROP_FILM_SIM = 0xD001;
    static final int PROP_ISO = 0xD02A;
    static final int PROP_SHUTTER = 0xD240;
    static final int PROP_AF_STATUS = 0xD209;
    static final int PROP_AF_POINT = 0xD17C;
    static final int PROP_AF_SELECT = 0xD245;
    static final int PROP_FOCUS_POSITION = 0xD171;
    static final int PROP_CAPTURE_DELAY = 0x5012;
    static final int PROP_FLASH = 0x500C;
    static final int PROP_RELEASE_MODE = 0xD201;
    static final int PROP_PROGRAM = 0x500E;
    static final int PROP_QUALITY = 0xD018;
    static final int PROP_ASPECT = 0xD241;
    static final int PROP_BATTERY = 0x5001;

    // Vendor opcodes for Native.stepSetting().
    static final int OP_STEP_SHUTTER = 0x902C;
    static final int OP_STEP_APERTURE = 0x902D;
    static final int OP_STEP_EV = 0x902E;

    /** One entry parsed from a 0x902B GetPropertyDescriptors reply. */
    static final class Capability {
        final int code;
        final int dataType;
        final int valueSize;
        final int getSet;
        final int defaultValue;
        final int currentValue;
        final int formFlag;
        final int minValue;
        final int maxValue;
        final int stepSize;
        final int[] values;

        Capability(int code, int dataType, int valueSize, int getSet,
                   int defaultValue, int currentValue, int formFlag,
                   int minValue, int maxValue, int stepSize, int[] values) {
            this.code = code;
            this.dataType = dataType;
            this.valueSize = valueSize;
            this.getSet = getSet;
            this.defaultValue = defaultValue;
            this.currentValue = currentValue;
            this.formFlag = formFlag;
            this.minValue = minValue;
            this.maxValue = maxValue;
            this.stepSize = stepSize;
            this.values = values;
        }

        boolean isWritable() {
            return getSet == 1;
        }
    }

    /**
     * Parses a 0x902B payload. Supports both the layout used by hkr (a sequence
     * of u32-length-prefixed records, each length includes the 4 length bytes)
     * and a variant with a leading u32 record count. Bounds are checked on
     * every read; malformed payloads return an empty list.
     */
    static List<Capability> parseCapabilities(byte[] payload) {
        Descriptors result = descriptors(payload);
        return result == null ? new ArrayList<>() : result.items;
    }

    private static final class Descriptors {
        final List<Capability> items = new ArrayList<>();
        int skipped;
    }

    private static Descriptors descriptors(byte[] data) {
        if (data == null || data.length < 4) return null;
        long first = readU32(data, 0);
        // At offset 4 libfuji has a length, hkr has a property code + type.
        // Do not retry a broken counted packet as a sequence of opaque records.
        boolean direct = data.length >= 8 && isProperty(readU16(data, 4))
                && readU16(data, 6) != 0 && (first > 512 || readU32(data, 4) > data.length - 4);
        if (!direct && first > 512) return null;
        int off = direct ? 0 : 4;
        HashSet<Integer> seen = new HashSet<>();
        Descriptors result = new Descriptors();
        while (off < data.length) {
            if (seen.size() >= 512 || (!direct && seen.size() >= first)
                    || data.length - off < 9) return null;
            long subLen = readU32(data, off);
            if (subLen < 9 || subLen > data.length - off) return null;
            int code = readU16(data, off + 4);
            int type = readU16(data, off + 6);
            if (!isProperty(code) || !seen.add(code) || type == 0 || readU8(data, off + 8) > 1)
                return null;
            if (valueSizeForType(type) < 0) {
                result.skipped++;
            } else {
                Capability cap = parseCapability(data, off + 4, (int) subLen - 4);
                if (cap == null) return null;
                result.items.add(cap);
            }
            off += (int) subLen;
        }
        return direct || seen.size() == first ? result : null;
    }

    private static boolean isProperty(int code) {
        int group = code >>> 12;
        return group == 0x5 || group == 0xD; // standard PTP or vendor device property
    }

    private static Capability parseCapability(byte[] data, int off, int len) {
        int end = off + len;
        if (off < 0 || len < 8 || end > data.length) return null;
        int p = off;
        int code = readU16(data, p);
        int type = readU16(data, p + 2);
        int getSet = readU8(data, p + 4);
        p += 5;
        int valueSize = valueSizeForType(type);
        if (valueSize < 0) return null;
        if (end - p < 2 * valueSize + 1) return null;

        int defaultValue = readValue(data, p, type);
        p += valueSize;
        int currentValue = readValue(data, p, type);
        p += valueSize;
        int formFlag = readU8(data, p);
        p++;

        int minValue = 0;
        int maxValue = 0;
        int stepSize = 0;
        int[] values = null;

        if (formFlag == 1) {
            if (end - p < 3 * valueSize) return null;
            minValue = readValue(data, p, type);
            maxValue = readValue(data, p + valueSize, type);
            stepSize = readValue(data, p + 2 * valueSize, type);
            p += 3 * valueSize;
        } else if (formFlag == 2) {
            if (end - p < 2) return null;
            int count = readU16(data, p);
            p += 2;
            if (count > 1024 || end - p < count * valueSize) return null;
            values = new int[count];
            for (int i = 0; i < count; i++) {
                values[i] = readValue(data, p + i * valueSize, type);
            }
            p += count * valueSize;
        } else if (formFlag != 0) {
            return null;
        }
        if (p != end) return null;
        return new Capability(code, type, valueSize, getSet, defaultValue, currentValue,
                formFlag, minValue, maxValue, stepSize, values);
    }

    private static int valueSizeForType(int type) {
        switch (type) {
            case 1:
            case 2:
                return 1;
            case 3:
            case 4:
                return 2;
            case 5:
            case 6:
                return 4;
            default:
                return -1;
        }
    }

    /**
     * Parses a 0xD212 snapshot: u16 count, then count records of
     * (u16 code, u32 value). Malformed payloads return an empty map.
     */
    static Map<Integer, Integer> parseSnapshot(byte[] payload) {
        Map<Integer, Integer> parsed = snapshotValues(payload);
        return parsed == null ? new LinkedHashMap<>() : parsed;
    }

    private static Map<Integer, Integer> snapshotValues(byte[] payload) {
        LinkedHashMap<Integer, Integer> result = new LinkedHashMap<>();
        if (payload == null || payload.length < 2) return null;
        int count = readU16(payload, 0);
        if (count > 4096 || 2 + count * 6 != payload.length) return null;
        int off = 2;
        for (int i = 0; i < count; i++) {
            int code = readU16(payload, off);
            int value = readU32Int(payload, off + 2);
            if (!isProperty(code) || result.put(code, value) != null) return null;
            off += 6;
        }
        return result;
    }

    static Capability findCapability(List<Capability> caps, int code) {
        if (caps == null) return null;
        for (Capability cap : caps) {
            if (cap != null && cap.code == code) return cap;
        }
        return null;
    }

    // Explicit allowlist: never dump other properties, strings or opaque records.
    private static final int[] PHOTO_CODES = {
            PROP_AF_POINT, PROP_AF_SELECT, PROP_FOCUS_POSITION, PROP_AF_STATUS,
            PROP_FOCUS_MODE, PROP_PROGRAM, PROP_ISO, PROP_EV, PROP_FNUMBER,
            PROP_SHUTTER, PROP_WB, PROP_FILM_SIM, PROP_QUALITY, PROP_ASPECT,
            PROP_FLASH, PROP_CAPTURE_DELAY, PROP_RELEASE_MODE
    };

    static void logDiagnostics(byte[] caps, byte[] snapshot, Consumer<String> log) {
        if (log == null) return;
        Descriptors parsed = descriptors(caps);
        Map<Integer, Integer> values = snapshotValues(snapshot);
        String summary = "settings 0x902B=" + (parsed == null ? failure(caps)
                : (parsed.items.isEmpty() ? "empty" : "ok") + " count=" + parsed.items.size()
                + " skipped=" + parsed.skipped) + " 0xD212=" + (values == null ? failure(snapshot)
                : values.isEmpty() ? "empty" : "ok count=" + values.size());
        log.accept(summary);
        int remaining = 8192 - summary.getBytes(StandardCharsets.UTF_8).length - 2;
        for (int code : PHOTO_CODES) {
            Capability cap = parsed == null ? null : findCapability(parsed.items, code);
            Integer value = values == null ? null : values.get(code);
            if (cap == null && value == null) continue;
            StringBuilder line = new StringBuilder(String.format(Locale.US, "settings 0x%04X", code));
            if (cap != null) {
                line.append(" type=").append(cap.dataType).append(" getSet=").append(cap.getSet)
                        .append(" current=").append(describe(code, cap.currentValue));
                if (cap.formFlag == 1) {
                    line.append(" range=").append(number(cap, cap.minValue)).append("..")
                            .append(number(cap, cap.maxValue)).append(" step=").append(number(cap, cap.stepSize));
                } else if (cap.formFlag == 2) {
                    line.append(" list[").append(cap.values.length).append("]=");
                    for (int i = 0; i < cap.values.length; i++) {
                        if (i == 20) { line.append(",..."); break; }
                        if (i > 0) line.append(',');
                        line.append(number(cap, cap.values[i]));
                    }
                } else line.append(" form=0");
            }
            if (value != null) {
                if (cap == null) line.append(" type=? getSet=?");
                line.append(" D212.current=").append(describe(code, value));
            }
            String text = line.toString();
            remaining -= text.getBytes(StandardCharsets.UTF_8).length + 2;
            if (remaining < 32) {
                log.accept("settings truncated");
                break;
            }
            log.accept(text);
        }
    }

    private static String failure(byte[] data) {
        return data == null || data.length == 0 ? "missing" : "invalid";
    }

    private static long number(Capability cap, int value) {
        return cap.dataType == 6 ? Integer.toUnsignedLong(value) : value;
    }

    private static String describe(int code, int raw) {
        return String.format(Locale.US, "0x%08X (%s)", raw, decode(code, raw));
    }

    private static String decode(int code, int raw) {
        switch (code) {
            case PROP_FNUMBER: return decodeAperture(raw);
            case PROP_SHUTTER: return "Shutter " + decodeShutter(raw);
            case PROP_EV: return "EV " + decodeEv(raw);
            case PROP_ISO: return decodeIso(raw);
            case PROP_WB: return "WB " + whiteBalanceName(raw & 0xffff);
            case PROP_FILM_SIM: return "FilmSim " + filmSimulationName(raw & 0xffff);
            case PROP_FOCUS_MODE: return "FocusMode " + decodeFocusMode(raw & 0xffff);
            case PROP_AF_POINT: return "AFPoint x=" + ((raw >>> 8) & 255) + " y=" + (raw & 255)
                    + " aspectBytes=" + (raw >>> 24) + ":" + ((raw >>> 16) & 255);
            case PROP_AF_SELECT: return "AFSelect #" + raw;
            case PROP_FOCUS_POSITION: return "FocusPosition #" + Integer.toUnsignedLong(raw);
            case PROP_AF_STATUS: return "AFStatus " + decodeAfStatus(raw);
            case PROP_PROGRAM: return "Program " + decodeProgram(raw);
            case PROP_QUALITY: return raw == 4 ? "RAW+JPEG Fine" : "Quality #" + raw;
            case PROP_ASPECT: return raw == 11 ? "L 16:9" : "Aspect #" + raw;
            case PROP_FLASH: return "Flash #" + raw;
            case PROP_CAPTURE_DELAY: return "CaptureDelay #" + raw;
            case PROP_RELEASE_MODE: return "ReleaseMode #" + raw;
            default: return "?";
        }
    }

    // ---- value decoders (returned strings are UI-oriented) ----

    static String decodeAfStatus(int raw) {
        switch (raw) {
            case 0: return "idle";
            case 1: return "busy?";
            case 2: return "focused?";
            case 3: return "failed?";
            default: return "#" + raw;
        }
    }

    static String decodeProgram(int raw) {
        switch (raw) {
            case 1: return "M";
            case 2: return "P";
            case 3: return "A";
            case 4: return "S";
            case 6: return "Auto";
            default: return "#" + raw;
        }
    }

    /** ShutterSpeed2 0xD240: bit31 = 1/denominator, else seconds * 1000. */
    static String decodeShutter(int raw) {
        if (raw == -1) return "----";
        if ((raw & 0x80000000) != 0) {
            int denom = raw & 0x0FFFFFFF;
            return denom > 0 ? "1/" + thousandths(denom) : "?";
        }
        int ms = raw & 0x7FFFFFFF;
        if (ms <= 0) return "?";
        return thousandths(ms) + " с";
    }

    private static String thousandths(int value) {
        return java.math.BigDecimal.valueOf(value, 3).stripTrailingZeros().toPlainString();
    }

    /** FNumber 0x5007: f * 100; 0 = Auto, 0xFFFF = no lens/out of range. */
    static String decodeAperture(int raw) {
        if (raw == 0xFFFF || raw == -1) return "---";
        if (raw == 0) return "Auto";
        if (raw < 0 || raw > 0xFFFF) return "?";
        return String.format(Locale.US, "f/%.1f", raw / 100.0);
    }

    /** ExposureBiasCompensation 0x5010: int16 in 1/1000 EV. */
    static String decodeEv(int raw) {
        int v = (short) (raw & 0xFFFF);
        double ev = v / 1000.0;
        if (Math.abs(ev) < 0.05) return "0.0";
        return String.format(Locale.US, "%+.1f", ev);
    }

    /** ExposureIndex 0xD02A: bits 0-23 are ISO; bit31 = auto, bit30 = emulated. */
    static String decodeIso(int raw) {
        if (raw == -1) return "ISO ---";
        int iso = raw & 0x00FFFFFF;
        StringBuilder sb = new StringBuilder("ISO ").append(iso);
        if ((raw & 0x80000000) != 0) sb.append(" AUTO");
        if ((raw & 0x40000000) != 0) sb.append(" EMU");
        return sb.toString();
    }

    /** FocusMode 0x500A. */
    static String decodeFocusMode(int raw) {
        switch (raw) {
            case 1:
                return "MF";
            case 0x8001:
                return "AF-S";
            case 0x8002:
                return "AF-C";
            default:
                return String.format(Locale.US, "0x%X", raw);
        }
    }

    /**
     * FilmSimulation 0xD001. Values 4-10 intentionally stay numeric until
     * their labels are verified against X-A5 Live View (hkr and libgphoto2
     * disagree for these values).
     */
    static String filmSimulationName(int value) {
        switch (value) {
            case 1:
                return "Provia/Standard";
            case 2:
                return "Velvia/Vivid";
            case 3:
                return "Astia/Soft";
            case 11:
                return "Classic Chrome";
            case 12:
                return "ACROS";
            case 13:
                return "ACROS Yellow";
            case 14:
                return "ACROS Red";
            case 15:
                return "ACROS Green";
            case 16:
                return "ETERNA";
            default:
                return "FilmSim #" + value;
        }
    }

    /** WhiteBalance 0x5005; only values confirmed by hkr are named. */
    static String whiteBalanceName(int value) {
        switch (value) {
            case 2:
                return "AWB";
            case 4:
                return "Daylight";
            case 6:
                return "Incandescent";
            case 0x8001:
                return "Fluorescent 1";
            case 0x8002:
                return "Fluorescent 2";
            case 0x8003:
                return "Fluorescent 3";
            case 0x8006:
                return "Shade";
            case 0x800A:
                return "Underwater";
            case 0x800B:
                return "Color Temp";
            case 0x800C:
                return "Custom";
            default:
                return "WB #" + value;
        }
    }

    /** Maps PTP / local return codes to short user-facing Russian text. */
    static String describePtpError(int rc) {
        switch (rc) {
            case 0:
                return "OK";
            case 0x2019:
                return "Камера занята, попробуйте ещё раз";
            case 0x200A:
            case 0x201C:
            case 0x201D:
                return "Камера не поддерживает это значение в текущем режиме";
            case 0x200F:
                return "Недоступно в текущем режиме или на диске";
            case -4001:
                return "Спуск недоступен во время записи камеры";
            case -4002:
                return "Неверные координаты точки фокуса";
            case -4003:
                return "Тач-фокус недоступен во время записи камеры";
            case -4004:
                return "Недоступно во время записи камеры";
            case -4005:
                return "Неверный аргумент команды";
            case -4006:
                return "Сессия потеряна, переподключитесь";
            case -1:
            case -5:
            case -11:
                return "Сессия потеряна, переподключитесь";
            default:
                if (rc > 0) return String.format(Locale.US, "Ошибка камеры 0x%X", rc);
                return "Ошибка камеры (код " + rc + ")";
        }
    }

    // ---- little-endian helpers ----

    private static int readU8(byte[] data, int off) {
        return data[off] & 0xFF;
    }

    private static int readU16(byte[] data, int off) {
        return (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8);
    }

    private static long readU32(byte[] data, int off) {
        return (data[off] & 0xFFL) | ((data[off + 1] & 0xFFL) << 8) |
                ((data[off + 2] & 0xFFL) << 16) | ((data[off + 3] & 0xFFL) << 24);
    }

    private static int readU32Int(byte[] data, int off) {
        return (int) readU32(data, off);
    }

    private static int readValue(byte[] data, int off, int type) {
        switch (type) {
            case 1: return data[off];
            case 2: return readU8(data, off);
            case 3: return (short) readU16(data, off);
            case 4: return readU16(data, off);
            default: return readU32Int(data, off); // uint32 retained as raw bits
        }
    }
}
