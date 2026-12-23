package com.fujimonitor.app;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static com.fujimonitor.app.CameraSettings.*;

public final class CameraSettingsSelfTest {
    private static byte[] le(int value, int size) {
        return Arrays.copyOf(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(value).array(), size);
    }

    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (byte[] part : parts) bytes.writeBytes(part);
        return bytes.toByteArray();
    }

    private static byte[] counted(byte[]... records) {
        return join(le(records.length, 4), join(records));
    }

    private static byte[] record(int code, int type, int value, int form, int... options) {
        int width = type <= 2 ? 1 : type <= 4 ? 2 : 4;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(join(le(code, 2), le(type, 2), le(1, 1), le(0, width),
                le(value, width), le(form, 1)));
        if (form == 2) body.writeBytes(le(options.length, 2));
        for (int option : options) body.writeBytes(le(option, width));
        return join(le(4 + body.size(), 4), body.toByteArray());
    }

    private static byte[] snapshot(int... pairs) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.writeBytes(le(pairs.length / 2, 2));
        for (int i = 0; i < pairs.length; i++) bytes.writeBytes(le(pairs[i], i % 2 == 0 ? 2 : 4));
        return bytes.toByteArray();
    }

    private static String diagnostics(byte[] caps, byte[] snap) {
        StringBuilder text = new StringBuilder();
        logDiagnostics(caps, snap, line -> text.append(line).append("\r\n"));
        assert text.toString().getBytes(StandardCharsets.UTF_8).length <= 8192;
        return text.toString();
    }

    private static void descriptors() {
        int[] expected = {-1, 255, -1, 65535, -1, -1};
        for (int type = 1; type <= 6; type++) {
            byte[] plain = record(PROP_ISO, type, -1, 0);
            plain[8] = 0;
            byte[] range = record(PROP_EV, type, 0, 1, -1, 3, 1);
            byte[] list = record(PROP_WB, type, 2, 2, 2, 4, -1);
            byte[] opaque = record(0xD999, 0xffff, 0xDEADBEEF, 0);
            byte[] payload = counted(plain, opaque, range, list);
            for (byte[] data : new byte[][]{payload, join(plain, opaque, range, list)}) {
                List<Capability> result = parseCapabilities(data);
                assert result.size() == 3;
                assert !result.get(0).isWritable() && result.get(0).currentValue == expected[type - 1];
                Capability ev = findCapability(result, PROP_EV);
                assert ev.isWritable() && ev.minValue == expected[type - 1];
                assert ev.maxValue == 3 && ev.stepSize == 1;
                assert Arrays.equals(result.get(2).values, new int[]{2, 4, expected[type - 1]});
            }
            for (int n = 0; n < payload.length; n++) {
                assert parseCapabilities(Arrays.copyOf(payload, n)).isEmpty() : n;
            }
            assert parseCapabilities(counted(plain, plain)).isEmpty();
            assert parseCapabilities(counted(plain, opaque, opaque)).isEmpty();
            assert parseCapabilities(join(payload, new byte[4])).isEmpty();
            assert parseCapabilities(join(plain, new byte[]{1})).isEmpty();
            assert parseCapabilities(join(le(2, 4), plain, new byte[12])).isEmpty();
            assert parseCapabilities(join(le(1, 4), plain, range)).isEmpty();
            assert parseCapabilities(counted(plain, record(PROP_EV, type, 0, 3))).isEmpty();
            assert parseCapabilities(counted(record(PROP_EV, type, 0, 0, 1))).isEmpty();
            assert parseCapabilities(counted(record(PROP_EV, type, 0, 1, 1, 2))).isEmpty();
            assert parseCapabilities(counted(record(PROP_EV, type, 0, 2, new int[1025]))).isEmpty();
            opaque[8] = 2;
            assert parseCapabilities(counted(plain, opaque)).isEmpty();
            plain[8] = -1;
            assert parseCapabilities(counted(plain)).isEmpty();
            Arrays.fill(payload, 4, 8, (byte) 0xff);
            assert parseCapabilities(payload).isEmpty();
        }
        assert parseCapabilities(null).isEmpty();
        assert parseCapabilities(counted(record(0, 4, 0, 0))).isEmpty();
    }

    private static void snapshots() {
        byte[] data = snapshot(PROP_EV, -667, PROP_SHUTTER, 0x8001E848);
        assert parseSnapshot(data).get(PROP_EV) == -667;
        assert parseSnapshot(data).get(PROP_SHUTTER) == 0x8001E848;
        for (int n = 0; n < data.length; n++) assert parseSnapshot(Arrays.copyOf(data, n)).isEmpty();
        assert parseSnapshot(join(data, new byte[1])).isEmpty();
        assert parseSnapshot(snapshot(PROP_EV, 0, PROP_EV, 1)).isEmpty();
        assert parseSnapshot(snapshot(0, 0)).isEmpty();
        assert parseSnapshot(null).isEmpty();
    }

    private static void output() {
        byte[] caps = counted(record(PROP_EV, 3, -667, 1, -3000, 3000, 333),
                record(PROP_WB, 4, 2, 2, 2, 4), record(PROP_PROGRAM, 4, 1, 0),
                record(0xD999, 6, 0xDEADBEEF, 0), record(0xD998, 7, 0xDEADBEEF, 0));
        byte[] snap = snapshot(PROP_AF_POINT, 0x10090903, PROP_AF_SELECT, 2,
                PROP_FOCUS_POSITION, 17, PROP_AF_STATUS, 0, PROP_ISO, 0x80000190,
                PROP_FNUMBER, 280, PROP_SHUTTER, 0x8001E848, PROP_FOCUS_MODE, 0x8001,
                PROP_FILM_SIM, 1, 0xD999, 0xDEADBEEF);
        String text = diagnostics(caps, snap);
        for (String token : List.of("0x902B=ok", "skipped=1", "0xD212=ok", "0xD17C", "x=9 y=3",
                "0xD245", "0xD171", "0xD209", "0x500E", "Program M", "type=3 getSet=1 current=",
                "EV -0.7", "range=-3000..3000 step=333", "list[2]=2,4", "AWB", "f/2.8",
                "ISO 400 AUTO", "1/125", "AF-S", "Provia")) assert text.contains(token) : token;
        assert !text.contains("D999") && !text.contains("D998") && !text.contains("DEADBEEF");
        assert diagnostics(null, null).contains("missing");
        assert diagnostics(counted(), snapshot()).contains("0xD212=empty");
        assert diagnostics(new byte[]{1}, snap).contains("0x902B=invalid");
        assert diagnostics(caps, new byte[]{1}).contains("0xD212=invalid");
        int[] codes = {PROP_ISO, PROP_EV, PROP_SHUTTER, PROP_WB, PROP_FNUMBER, PROP_PROGRAM,
                PROP_AF_POINT, PROP_AF_STATUS, PROP_AF_SELECT, PROP_FOCUS_MODE, PROP_FOCUS_POSITION,
                PROP_FILM_SIM, PROP_FLASH, PROP_ASPECT, PROP_QUALITY, PROP_CAPTURE_DELAY, PROP_RELEASE_MODE};
        int[] options = new int[1024];
        Arrays.fill(options, Integer.MIN_VALUE);
        byte[][] many = new byte[codes.length][];
        for (int i = 0; i < codes.length; i++) many[i] = record(codes[i], 5, 0, 2, options);
        assert diagnostics(counted(many), snap).contains(",...");
    }

    public static void main(String[] args) {
        descriptors();
        snapshots();
        output();
        assert decodeShutter(125).equals("0.125 с");
        assert decodeShutter(0x80000000 | 2500).equals("1/2.5");
        assert decodeShutter(-1).equals("----");
        assert decodeAperture(0xffff).equals("---");
        assert decodeEv(0xfc18).equals("-1.0");
        assert decodeIso(0x40000064).equals("ISO 100 EMU");
        assert decodeFocusMode(0x8002).equals("AF-C");
        Random random = new Random(902);
        for (int n = 0; n < 10000; n++) {
            byte[] data = new byte[random.nextInt(256)];
            random.nextBytes(data);
            parseCapabilities(data);
            parseSnapshot(data);
        }
        System.out.println("CameraSettings: ALL TESTS PASSED");
    }
}
