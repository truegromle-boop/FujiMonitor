package com.fujimonitor.app;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static com.fujimonitor.app.CameraSettings.*;

public final class MonitorControlsTest {
    private static final int ISO = 0, SHUTTER = 1, F = 2, EV = 3, WB = 4, FILM = 5;
    private static final int M = 1, P = 2, S125 = 0x8001E848;
    private static final int I16 = 3, U16 = 4, U32 = 6;

    private static ByteBuffer le(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void put(ByteBuffer b, int type, int value) {
        if (type == U32) b.putInt(value);
        else b.putShort((short) value);
    }

    // 0x902B: length includes itself; form 0 for steps, form 2 for choices.
    private static byte[] record(int code, int type, boolean writable, int current, int... choices) {
        int width = type == U32 ? 4 : 2;
        int size = 10 + 2 * width + (choices.length == 0 ? 0 : 2 + width * choices.length);
        ByteBuffer b = le(size).putInt(size).putShort((short) code).putShort((short) type);
        b.put((byte) (writable ? 1 : 0));
        put(b, type, 0);
        put(b, type, current);
        b.put((byte) (choices.length == 0 ? 0 : 2));
        if (choices.length != 0) b.putShort((short) choices.length);
        for (int choice : choices) put(b, type, choice);
        return b.array();
    }

    private static byte[] caps(byte[]... records) {
        int size = 4;
        for (byte[] r : records) size += r.length;
        ByteBuffer b = le(size).putInt(records.length);
        for (byte[] r : records) b.put(r);
        return b.array();
    }

    private static byte[] snapshot(int... pairs) {
        assert pairs.length % 2 == 0;
        ByteBuffer b = le(2 + 3 * pairs.length).putShort((short) (pairs.length / 2));
        for (int i = 0; i < pairs.length; i += 2) b.putShort((short) pairs[i]).putInt(pairs[i + 1]);
        return b.array();
    }

    private static byte[] descriptors(int mode, boolean writable) {
        return caps(record(PROP_PROGRAM, U16, false, mode),
                record(PROP_ISO, U32, writable, 400, 0x80000320, 800, 400, 200),
                record(PROP_SHUTTER, U32, writable, S125),
                record(PROP_FNUMBER, U16, writable, 280),
                record(PROP_EV, I16, writable, 0),
                record(PROP_WB, U16, writable, 2, 6, 2, 4),
                record(PROP_FILM_SIM, U16, writable, 1, 3, 1, 2));
    }

    private static byte[] state(int mode, int iso, int wb, int film) {
        return snapshot(PROP_PROGRAM, mode, PROP_FOCUS_MODE, 1, PROP_ISO, iso,
                PROP_SHUTTER, S125, PROP_FNUMBER, 280, PROP_EV, 0, PROP_WB, wb, PROP_FILM_SIM, film);
    }

    private static void expect(MonitorControls c, int index, int dir, int code, int value, int size) {
        String label = "index=" + index + " dir=" + dir;
        assert c.editable(index) : label;
        MonitorControls.Change change = c.plan(index, dir);
        assert change != null : label;
        assert change.code == code && change.value == value && change.size == size
                : label + " got " + change.code + "/" + change.value + "/" + change.size;
    }

    private static void blocked(MonitorControls c, int... indices) {
        for (int i : indices) {
            assert !c.editable(i) : i;
            assert c.plan(i, -1) == null && c.plan(i, 1) == null : i;
        }
    }

    private static void choices() {
        byte[] data = descriptors(M, true);
        byte[] snap = state(M, 400, 2, 1);
        MonitorControls c = new MonitorControls(data, snap, true);
        Arrays.fill(data, (byte) 0);
        Arrays.fill(snap, (byte) 0);
        assert c.manualFocus();
        assert c.value(ISO).contains("400");
        expect(c, ISO, 1, 0xD02A, 800, 4);
        expect(c, ISO, -1, 0xD02A, 200, 4);
        expect(c, WB, 1, 0x5005, 4, 2);
        expect(c, WB, -1, 0x5005, 6, 2);
        expect(c, FILM, 1, 0xD001, 2, 2);
        expect(c, FILM, -1, 0xD001, 3, 2);
        assert c.value(ISO).contains("400") : "planning must not advance the snapshot";

        for (int dir : new int[]{-1, 1}) {
            int iso = dir < 0 ? 200 : 800, wb = dir < 0 ? 6 : 4, film = dir < 0 ? 3 : 2;
            byte[] ends = caps(record(PROP_ISO, U32, true, iso, 0x80000320, 800, 400, 200),
                    record(PROP_WB, U16, true, wb, 6, 2, 4),
                    record(PROP_FILM_SIM, U16, true, film, 3, 1, 2));
            MonitorControls edge = new MonitorControls(ends, state(M, iso, wb, film), true);
            for (int i : new int[]{ISO, WB, FILM}) assert edge.plan(i, dir) == null : i;
            expect(edge, ISO, -dir, 0xD02A, 400, 4);
            expect(edge, WB, -dir, 0x5005, 2, 2);
            expect(edge, FILM, -dir, 0xD001, 1, 2);
        }
    }

    private static void steps() {
        MonitorControls m = new MonitorControls(descriptors(M, true), state(M, 400, 2, 1), true);
        MonitorControls p = new MonitorControls(descriptors(P, true), state(P, 400, 2, 1), true);
        for (int dir : new int[]{-1, 1}) {
            expect(m, SHUTTER, dir, 0xD240, dir, 0);
            expect(m, F, dir, 0x5007, dir, 0);
            expect(p, EV, dir, 0x5010, dir, 0);
        }
        blocked(m, EV);
        blocked(new MonitorControls(descriptors(M, true), snapshot(PROP_PROGRAM, M), true), SHUTTER, F);
        blocked(new MonitorControls(descriptors(P, true), snapshot(PROP_PROGRAM, P), true), EV);
        blocked(new MonitorControls(caps(record(PROP_PROGRAM, U16, false, P)), state(P, 400, 2, 1), true), EV);
    }

    private static void xa5ManualReadback() {
        int s60 = 0x80000000 | 60_000, s50 = 0x80000000 | 50_000;
        byte[] data = caps(record(PROP_PROGRAM, U16, false, M),
                record(PROP_SHUTTER, U32, true, s60),
                record(PROP_FNUMBER, U16, true, 400),
                record(PROP_ISO, U32, true, 5000, 6400, 5000, 4000),
                record(PROP_WB, U16, true, 2, 2, 4, 6),
                record(PROP_FILM_SIM, U16, true, 1, 1, 2, 3));
        MonitorControls before = new MonitorControls(data, snapshot(PROP_PROGRAM, M,
                PROP_SHUTTER, s60, PROP_FNUMBER, 400, PROP_ISO, 5000, PROP_WB, 2, PROP_FILM_SIM, 1), true);

        // Java directions refer to the f-number, not the native opcode argument.
        MonitorControls f45 = before.refreshed(snapshot(PROP_PROGRAM, M, PROP_FNUMBER, 450));
        assert f45.matches(before.plan(F, 1), before) : "F+ must confirm f/4.0 -> f/4.5";
        assert !f45.matches(before.plan(F, -1), before);
        assert before.matches(f45.plan(F, -1), f45);
        assert !before.matches(f45.plan(F, 1), f45);

        // The first D212 after S- still reported 1/60. Check both reads against one command.
        MonitorControls.Change slower = before.plan(SHUTTER, -1);
        MonitorControls stale = before.refreshed(snapshot(PROP_PROGRAM, M, PROP_SHUTTER, s60));
        assert stale.sameValue(SHUTTER, before) && !stale.matches(slower, before);
        MonitorControls later = stale.refreshed(snapshot(PROP_PROGRAM, M, PROP_SHUTTER, s50));
        assert !later.sameValue(SHUTTER, before);
        assert later.matches(slower, before) : "S- must confirm 1/60 -> 1/50";
        assert !later.matches(before.plan(SHUTTER, 1), before);
        assert before.matches(later.plan(SHUTTER, 1), later) : "S+ must confirm 1/50 -> 1/60";
        assert !before.matches(later.plan(SHUTTER, -1), later);

        expect(before, ISO, 1, 0xD02A, 6400, 4);
        expect(before, WB, 1, 0x5005, 4, 2);
        assert before.plan(FILM, -1) == null : "No write below Provia";
        expect(before, FILM, 1, 0xD001, 2, 2);
        MonitorControls updated = before.refreshed(snapshot(PROP_ISO, 6400, PROP_WB, 4, PROP_FILM_SIM, 2));
        for (int i : new int[]{ISO, WB, FILM}) {
            assert !before.matches(before.plan(i, 1), before) : i;
            assert updated.matches(before.plan(i, 1), before) : i;
            assert before.matches(updated.plan(i, -1), updated) : i;
        }
    }

    private static void invalid() {
        int[] all = {ISO, SHUTTER, F, EV, WB, FILM};
        byte[] data = descriptors(M, true), snap = state(M, 400, 2, 1);
        MonitorControls empty = new MonitorControls(null, null, true);
        blocked(empty, all);
        assert !empty.manualFocus();
        assert !new MonitorControls(data, snapshot(PROP_FOCUS_MODE, 0x8001), true).manualFocus();
        blocked(new MonitorControls(null, snap, true), all);
        blocked(new MonitorControls(data, null, true), all);
        blocked(new MonitorControls(data, snap, false), all);
        blocked(new MonitorControls(descriptors(M, false), snap, true), all);
        blocked(new MonitorControls(descriptors(P, false), state(P, 400, 2, 1), true), EV);
        byte[] wrongSize = caps(record(PROP_ISO, U16, true, 400, 800, 400, 200),
                record(PROP_WB, U32, true, 2, 6, 2, 4), record(PROP_FILM_SIM, U32, true, 1, 3, 1, 2));
        blocked(new MonitorControls(wrongSize, snap, true), ISO, WB, FILM);
        byte[] unknown = caps(record(PROP_ISO, U32, true, 400, 800, 200),
                record(PROP_WB, U16, true, 2, 6, 4), record(PROP_FILM_SIM, U16, true, 1, 3, 2));
        blocked(new MonitorControls(unknown, snap, true), ISO, WB, FILM);
        MonitorControls c = new MonitorControls(data, snap, true);
        for (int dir : new int[]{-2, 0, 2}) {
            for (int i : all) assert c.plan(i, dir) == null : i;
        }
    }

    static MonitorControls sampleControls() {
        return new MonitorControls(caps(record(PROP_ISO,U32,true,5000,6400,5000,4000),
                record(PROP_FILM_SIM,U16,true,1,1,2,3)), state(M,5000,2,1),true);
    }

    public static void main(String[] args) {
        MonitorControls before = new MonitorControls(descriptors(M, true), state(M,400,2,1), true);
        MonitorControls partial = before.refreshed(snapshot(PROP_ISO, 800));
        assert !partial.autofocusKnown() && !partial.manualFocus();
        assert partial.matches(before.plan(ISO,1), before);
        assert !partial.matches(before.plan(ISO,-1), before);
        assert !partial.sameValue(ISO,before);
        MonitorControls changed = new MonitorControls(descriptors(M,false),state(M,400,2,1),true);
        assert changed.plan(ISO,1)==null && before.plan(ISO,1)!=null;
        MonitorControls smaller = before.refreshed(snapshot(PROP_FNUMBER, 220));
        assert !smaller.matches(before.plan(F,1),before) && smaller.matches(before.plan(F,-1),before);
        assert !before.matches(before.plan(F,1),before);
        assert !partial.matches(before.plan(F,1),before);
        choices();
        steps();
        xa5ManualReadback();
        invalid();
        System.out.println("MonitorControls: ALL TESTS PASSED");
    }
}
