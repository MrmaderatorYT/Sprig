package com.ccs.sprig.core.compare;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Word, line and byte comparison of two messages using Myers' O(ND) shortest-edit-script algorithm on
 * interned units, after trimming the common prefix and suffix. The edit distance search is bounded; when
 * the inputs differ more than the bound allows, the remaining middle is reported as one replaced block
 * and {@link Result#approximate} is set, so a huge diff never exhausts memory or time.
 */
public final class Comparer {
    public static final int MAX_BYTES = 2 * 1024 * 1024, MAX_UNITS = 100_000, MAX_EDIT_DISTANCE = 1_000;
    public enum Mode { WORDS, LINES, BYTES }
    public enum Kind { SAME, DELETED, INSERTED }

    public static final class Chunk {
        public final Kind kind;
        public final String text;
        public final int units;
        Chunk(Kind kind, String text, int units) { this.kind = kind; this.text = text; this.units = units; }
    }

    public static final class Result {
        public final List<Chunk> chunks;
        public final int leftUnits, rightUnits, deleted, inserted;
        public final boolean approximate, identical;
        Result(List<Chunk> chunks, int leftUnits, int rightUnits, boolean approximate) {
            this.chunks = Collections.unmodifiableList(chunks); this.leftUnits = leftUnits; this.rightUnits = rightUnits; this.approximate = approximate;
            int d = 0, i = 0;
            for (Chunk c : chunks) { if (c.kind == Kind.DELETED) d += c.units; else if (c.kind == Kind.INSERTED) i += c.units; }
            deleted = d; inserted = i; identical = d == 0 && i == 0;
        }
        /** Fraction of units unchanged, relative to the longer side. */
        public double similarity() {
            int longest = Math.max(leftUnits, rightUnits);
            if (longest == 0) return 1;
            int same = 0;
            for (Chunk c : chunks) if (c.kind == Kind.SAME) same += c.units;
            return (double) same / longest;
        }
    }

    private Comparer() { }

    public static Result compare(byte[] left, byte[] right, Mode mode) {
        if (left == null || right == null || mode == null) throw new IllegalArgumentException("Choose two messages and a mode");
        if (left.length > MAX_BYTES || right.length > MAX_BYTES) throw new IllegalArgumentException("Each side is limited to 2 MiB");
        List<String> a = units(left, mode), b = units(right, mode);
        if (a.size() > MAX_UNITS || b.size() > MAX_UNITS) throw new IllegalArgumentException("Each side is limited to " + MAX_UNITS + " units; use line mode");
        Map<String, Integer> ids = new HashMap<>();
        int[] x = intern(a, ids), y = intern(b, ids);
        int prefix = 0, n = x.length, m = y.length;
        while (prefix < n && prefix < m && x[prefix] == y[prefix]) prefix++;
        int suffix = 0;
        while (suffix < n - prefix && suffix < m - prefix && x[n - 1 - suffix] == y[m - 1 - suffix]) suffix++;
        List<int[]> ops = new ArrayList<>(); // {kind, fromA, toA or fromB, toB}
        boolean approximate = !myers(x, prefix, n - suffix, y, prefix, m - suffix, ops);
        List<Chunk> chunks = new ArrayList<>();
        add(chunks, Kind.SAME, a, 0, prefix, mode);
        for (int[] op : ops) {
            if (op[0] == 0) add(chunks, Kind.SAME, a, op[1], op[2], mode);
            else if (op[0] == 1) add(chunks, Kind.DELETED, a, op[1], op[2], mode);
            else add(chunks, Kind.INSERTED, b, op[1], op[2], mode);
        }
        add(chunks, Kind.SAME, a, n - suffix, n, mode);
        return new Result(chunks, n, m, approximate);
    }

    /** Splits into units: words keep their trailing whitespace separate so the diff reconstructs both inputs exactly. */
    static List<String> units(byte[] data, Mode mode) {
        List<String> out = new ArrayList<>();
        if (mode == Mode.BYTES) {
            for (byte value : data) out.add(String.valueOf((char) (value & 0xff)));
            return out;
        }
        String text = new String(data, StandardCharsets.ISO_8859_1);
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (mode == Mode.LINES) {
                if (c == '\n') { out.add(text.substring(start, i + 1)); start = i + 1; }
                continue;
            }
            boolean boundary = Character.isWhitespace(c) || "<>=&\"',;:{}[]()/?".indexOf(c) >= 0;
            if (boundary) {
                if (i > start) out.add(text.substring(start, i));
                out.add(String.valueOf(c));
                start = i + 1;
            }
        }
        if (start < text.length()) out.add(text.substring(start));
        return out;
    }

    private static int[] intern(List<String> units, Map<String, Integer> ids) {
        int[] out = new int[units.size()];
        for (int i = 0; i < out.length; i++) {
            Integer id = ids.get(units.get(i));
            if (id == null) { id = ids.size(); ids.put(units.get(i), id); }
            out[i] = id;
        }
        return out;
    }

    /**
     * Greedy forward Myers keeping, for each distance d, the frontier slice k ∈ [-d-1, d+1] that iteration d read,
     * so memory is O(D²) ints for D ≤ MAX_EDIT_DISTANCE (about 4 MiB at the bound). Returns false and emits one
     * replace block when the distance exceeds the bound.
     */
    private static boolean myers(int[] a, int aFrom, int aTo, int[] b, int bFrom, int bTo, List<int[]> ops) {
        int n = aTo - aFrom, m = bTo - bFrom;
        if (n == 0 && m == 0) return true;
        if (n == 0) { ops.add(new int[]{2, bFrom, bTo}); return true; }
        if (m == 0) { ops.add(new int[]{1, aFrom, aTo}); return true; }
        int max = Math.min(n + m, MAX_EDIT_DISTANCE), offset = max + 1;
        List<int[]> trace = new ArrayList<>();
        int[] v = new int[2 * max + 3];
        int found = -1;
        for (int d = 0; d <= max && found < 0; d++) {
            int[] before = new int[2 * d + 3];
            System.arraycopy(v, offset - d - 1, before, 0, 2 * d + 3);
            trace.add(before);
            for (int k = -d; k <= d; k += 2) {
                int x = (k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1])) ? v[offset + k + 1] : v[offset + k - 1] + 1;
                int y = x - k;
                while (x < n && y < m && a[aFrom + x] == b[bFrom + y]) { x++; y++; }
                v[offset + k] = x;
                if (x >= n && y >= m) { found = d; break; }
            }
        }
        if (found < 0) {
            ops.add(new int[]{1, aFrom, aTo});
            ops.add(new int[]{2, bFrom, bTo});
            return false;
        }
        List<int[]> reversed = new ArrayList<>();
        int x = n, y = m;
        for (int d = found; d >= 0; d--) {
            if (d == 0) { if (x > 0) reversed.add(new int[]{0, aFrom, aFrom + x}); break; }
            int[] before = trace.get(d);
            int k = x - y;
            boolean down = k == -d || (k != d && at(before, d, k - 1) < at(before, d, k + 1));
            int prevK = down ? k + 1 : k - 1, prevX = at(before, d, prevK), prevY = prevX - prevK;
            int snakeStart = down ? prevX : prevX + 1;
            if (x > snakeStart) reversed.add(new int[]{0, aFrom + snakeStart, aFrom + x});
            if (down) reversed.add(new int[]{2, bFrom + prevY, bFrom + prevY + 1});
            else reversed.add(new int[]{1, aFrom + prevX, aFrom + prevX + 1});
            x = prevX; y = prevY;
        }
        Collections.reverse(reversed);
        ops.addAll(reversed);
        merge(ops);
        return true;
    }

    private static int at(int[] before, int d, int k) { return before[k + d + 1]; }

    private static void merge(List<int[]> ops) {
        List<int[]> merged = new ArrayList<>(ops.size());
        for (int[] op : ops) {
            int[] last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && last[0] == op[0] && last[2] == op[1]) last[2] = op[2]; else merged.add(op);
        }
        ops.clear();
        ops.addAll(merged);
    }

    private static void add(List<Chunk> chunks, Kind kind, List<String> source, int from, int to, Mode mode) {
        if (to <= from) return;
        StringBuilder text = new StringBuilder();
        for (int i = from; i < to; i++) text.append(source.get(i));
        Chunk last = chunks.isEmpty() ? null : chunks.get(chunks.size() - 1);
        if (last != null && last.kind == kind) chunks.set(chunks.size() - 1, new Chunk(kind, last.text + text, last.units + (to - from)));
        else chunks.add(new Chunk(kind, text.toString(), to - from));
    }

    /** Hex view of a byte-mode chunk, for display. */
    public static String hex(String latin1) {
        StringBuilder out = new StringBuilder(latin1.length() * 3);
        for (int i = 0; i < latin1.length(); i++) { if (i > 0) out.append(' '); out.append(String.format("%02x", (int) latin1.charAt(i) & 0xff)); }
        return out.toString();
    }
}
