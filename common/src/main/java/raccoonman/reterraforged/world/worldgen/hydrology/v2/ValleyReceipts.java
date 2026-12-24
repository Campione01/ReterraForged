package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Exact, one-consumer evidence for projection reuse. Groups claim their pages
 * before rejected panels and individual profiles. A miss never authorizes a move.
 */
final class ValleyReceipts {
    static final int SIDE = 8;
    private static final int WORDS = 8 * SIDE * SIDE;
    private final Map<Integer, Page> pages = new HashMap<>();
    private final Map<Integer, Profile> fine = new HashMap<>();
    private final Map<Integer, Panel> panels = new HashMap<>();
    private static final long PROFILE_BYTES = 192;
    private static final long PANEL_BYTES = 288;
    final LinkedList<Profile> deferred = new LinkedList<>();
    private final LinkedList<Panel> cold = new LinkedList<>();
    private final long limit;
    private long bytes = 1024;
    // Share of the same handoff kept for the dry residual receipt.
    static final long RELIEF = 256L << 10;
    static final int KEY_NODES = 4096;
    static final long KEY_BYTES = 1024 + 12L * KEY_NODES;
    private Relief relief;

    ValleyReceipts(long limit) { this.limit = limit; }

    long bytes() { return bytes + PROFILE_BYTES * deferred.size() + PANEL_BYTES * cold.size(); }
    int pageCount() { return pages.size(); }

    record Profile(int anchor, int reach, long low, boolean seed, boolean wide, long[] basin) {}
    record Group(int[] members, int[] moves, long rows, long rounds) {}
    record Panel(int anchor, int radius, boolean wide, int expansions, boolean truncated,
                 BitSet hot, long[] basin, Group group) {}

    // A receipt's minimum charge covers its pending entry and list node. Use
    // the memo reservation, so optional evidence cannot crowd out the solve.
    void deferProfile(int anchor, int reach, long low, boolean seed, boolean wide) {
        if (PROFILE_BYTES > spare() - RELIEF) return;
        deferred.addLast(new Profile(anchor, reach, low, seed, wide, null));
    }

    void deferCold(int anchor, int radius, boolean wide, int expansions) {
        long ceiling = limit - RELIEF - PANEL_BYTES;
        if (bytes + PANEL_BYTES * cold.size() > ceiling) return;
        trim(ceiling);
        cold.addLast(new Panel(anchor, radius, wide, expansions, false, new BitSet(), null, null));
    }

    // Groups and their pages take priority, then cold panels, then profiles.
    // Evict tails to preserve discovery order and release the list nodes too.
    private void trim(long ceiling) {
        while (!deferred.isEmpty() && bytes() > ceiling) deferred.removeLast();
        while (!cold.isEmpty() && bytes() > ceiling) cold.removeLast();
    }

    void saveDeferred(ValleyGradeProjection.Inputs in) {
        while (!cold.isEmpty()) {
            in.control().check();
            savePanel(in, cold.removeFirst(), null);
        }
        int saved = 0;
        while (!deferred.isEmpty()) {
            if ((saved++ & 255) == 0) in.control().check();
            saveProfile(in, deferred.removeFirst());
        }
    }

    private boolean room(long charge) { return room(charge, limit - RELIEF); }

    private boolean room(long charge, long ceiling) {
        if (charge > ceiling - bytes) return false;
        trim(ceiling - charge);
        bytes += charge;
        return true;
    }

    // The value is immutable. Only a memo removed from the weak handoff is
    // checked, and all checks finish before the output is applied.
    static final class Page {
        private final byte[] data;
        private int result;

        Page(byte[] data) { this.data = data; }

        boolean matches(ValleyGradeProjection.Inputs in, int base) {
            if (result != 0) return result > 0;
            var inflater = new Inflater();
            try {
                inflater.setInput(data);
                byte[] original = new byte[WORDS * 4];
                result = inflater.inflate(original) == original.length && inflater.finished()
                    && Arrays.equals(original, values(in, base)) ? 1 : -1;
            } catch (DataFormatException invalid) {
                result = -1;
            } finally {
                inflater.end();
            }
            return result > 0;
        }
    }

    // Planar byte order keeps nearby exponents, small offsets and flags together.
    private static void put(byte[] data, int slot, int value) {
        for (int b = 0; b < 4; b++) data[slot + b * WORDS] = (byte) (value >>> (b * 8));
    }

    private static byte[] values(ValleyGradeProjection.Inputs in, int base) {
        byte[] data = new byte[WORDS * 4];
        ErosionState state = in.state();
        int w = state.lattice.width;
        for (int z = 0; z < SIDE && base / w + z < state.lattice.height; z++) {
            for (int x = 0; x < SIDE && base % w + x < w; x++) {
                int j = base + z * w + x;
                int at = z * SIDE + x;
                int flags = (in.flags()[j] & 255) | ((in.extra()[j] & 255) << 8) | ((state.flags[j] & 255) << 16);
                if (state.epochWriteMask.containsCommittedLand(j)) flags |= 1 << 24;
                if (in.blocked().get(j)) flags |= 1 << 25;
                int lake = state.lakeId.get(j);
                put(data, at, flags);
                put(data, at + 64, in.flow().receiver[j] - j);
                put(data, at + 128, lake);
                put(data, at + 192, Float.floatToRawIntBits(state.z0[j]));
                put(data, at + 256, Float.floatToRawIntBits(state.z[j]));
                put(data, at + 320, Float.floatToRawIntBits(in.dz()[j]));
                put(data, at + 384, Float.floatToRawIntBits(in.floor()[j]));
                put(data, at + 448, lake < 0 ? 0 : Float.floatToRawIntBits(state.lakeLevel[lake]));
            }
        }
        return data;
    }

    private boolean page(ValleyGradeProjection.Inputs in, int key, boolean save) {
        Page cached = pages.get(key);
        if (!save) return cached != null && cached.matches(in, key);
        if (cached != null) return true;
        if (bytes + 192 >= limit - RELIEF) return false;
        byte[] data = encode(values(in, key));
        if (!room(192L + data.length)) return false;
        pages.put(key, new Page(data));
        return true;
    }

    static byte[] encode(byte[] raw) {
        var encoder = new Deflater(Deflater.BEST_SPEED);
        try {
            encoder.setInput(raw);
            encoder.finish();
            byte[] out = new byte[raw.length + (raw.length >>> 4) + 128];
            int used = encoder.deflate(out);
            if (!encoder.finished()) throw new IllegalStateException("Incomplete valley snapshot");
            return Arrays.copyOf(out, used);
        } finally {
            encoder.end();
        }
    }

    // Same-basin is relative to an anchor and cannot be shared as an absolute flag.
    // The halo is included even when the first probe stopped on a flat rim.
    private long[] evidence(ValleyGradeProjection.Inputs in, int i, int radius, long[] old) {
        boolean save = old == null;
        ErosionState s = in.state();
        int w = s.lattice.width, h = s.lattice.height;
        int x0 = Math.max(0, i % w - radius), x1 = Math.min(w, i % w + radius + 1);
        int z0 = Math.max(0, i / w - radius), z1 = Math.min(h, i / w + radius + 1);
        for (int z = z0 & -SIDE; z < z1; z += SIDE) {
            for (int x = x0 & -SIDE; x < x1; x += SIDE) {
                if (!page(in, z * w + x, save)) return null;
            }
        }
        // hasOutlet was checked during discovery. Follow the actual complete
        // chain including the terminal, even when it leaves this rectangle.
        for (int j = i, steps = 0; j >= 0; j = in.flow().receiver[j], steps++) {
            if ((steps & 4095) == 0) in.control().check();
            int key = (j / w & -SIDE) * w + (j % w & -SIDE);
            if (!page(in, key, save)) return null;
            if (!s.active(j) || s.lakeId.get(j) >= 0 || (in.flags()[j] & StoredForm.OCEAN) != 0) break;
        }
        int count = Math.ceilDiv((x1 - x0) * (z1 - z0), 64);
        if (save && !room(48L + 8L * count)) return null;
        long[] result = save ? new long[count] : old;
        int k = 0;
        for (int z = z0; z < z1; z++) {
            for (int j = z * w + x0; j < z * w + x1; j++, k++) {
                boolean match = s.sameEpochBasin(i, j);
                long bit = 1L << (k & 63);
                if (save) {
                    if (match) result[k >>> 6] |= bit;
                } else if (((old[k >>> 6] & bit) != 0) != match) return null;
            }
        }
        return result;
    }

    void saveProfile(ValleyGradeProjection.Inputs in, Profile entry) {
        if (!room(PROFILE_BYTES)) return;
        long[] mask = evidence(in, entry.anchor, entry.reach, null);
        if (mask != null) fine.put(entry.anchor, new Profile(entry.anchor, entry.reach, entry.low, entry.seed, entry.wide, mask));
    }

    Profile profile(ValleyGradeProjection.Inputs in, int i) {
        Profile entry = fine.get(i);
        return entry != null && evidence(in, i, entry.reach, entry.basin) != null ? entry : null;
    }

    void savePanel(ValleyGradeProjection.Inputs in, Panel entry, Group group) {
        int h = (int) in.state().lattice.spacing;
        long cost = PANEL_BYTES + 8L * Math.ceilDiv(entry.hot.length(), 64);
        if (!room(cost)) return;
        long[] mask = evidence(in, entry.anchor, Math.ceilDiv(entry.radius, h) + 5, null);
        if (mask == null) return;
        BitSet retained = entry.hot.isEmpty() ? new BitSet() : BitSet.valueOf(entry.hot.toLongArray());
        panels.put(entry.anchor, new Panel(entry.anchor, entry.radius, entry.wide, entry.expansions,
            entry.truncated, retained, mask, group));
    }

    Group saveGroup(int[] members, int[] moves, long rows, long rounds) {
        if (!room(160L + 4L * (members.length + moves.length))) return null;
        return new Group(members, moves, rows, rounds);
    }

    Panel panel(ValleyGradeProjection.Inputs in, int i, boolean wide) {
        Panel entry = panels.get(i);
        int h = (int) in.state().lattice.spacing;
        return entry != null && entry.wide == wide
            && evidence(in, i, Math.ceilDiv(entry.radius, h) + 5, entry.basin) != null ? entry : null;
    }

    static boolean sameGroup(Group group, int[] members) {
        return group != null && Arrays.equals(group.members, members);
    }

    /**
     * The complete outcome of the residual pass of one pack. Its result is a
     * function of the digest input below and of the recorded basin answers.
     * Each query is an anchor and a node, the node complemented when the
     * answer was false. Before and after hold raw dz and floor bits.
     */
    record Relief(byte[] key, int[] nodes, int[] before, int[] after, int[] queries) {
        static long bound(long nodes, long pairs) { return 288 + 20 * nodes + 8 * pairs; }

        long bytes() { return bound(nodes.length, queries.length / 2) + key.length - 32; }

        // Every check runs before the first write, so a miss or a
        // cancellation leaves the pack input untouched.
        boolean replay(ValleyGradeProjection.Inputs in, byte[] current) {
            if (!Arrays.equals(key, current)) return false;
            ErosionState s = in.state();
            for (int q = 0; q < queries.length; q += 2) {
                if ((q & 131071) == 0) in.control().check();
                int node = queries[q + 1];
                if (s.sameEpochBasin(queries[q], node < 0 ? ~node : node) != node >= 0) return false;
            }
            float[] dz = in.dz(), floor = in.floor();
            for (int j = 0; j < nodes.length; j++) {
                if ((j & 65535) == 0) in.control().check();
                int i = nodes[j];
                if (Float.floatToRawIntBits(dz[i]) != before[2 * j]
                        || Float.floatToRawIntBits(floor[i]) != before[2 * j + 1]) return false;
            }
            in.control().check();
            for (int j = 0; j < nodes.length; j++) {
                dz[nodes[j]] = Float.intBitsToFloat(after[2 * j]);
                floor[nodes[j]] = Float.intBitsToFloat(after[2 * j + 1]);
            }
            return true;
        }
    }

    // RELIEF only keeps a share free. The receipt may also use joint
    // capacity the memo left unused.
    long spare() { return limit - bytes(); }

    void saveRelief(Relief entry) {
        if (entry != null && room(entry.bytes(), limit)) relief = entry;
    }

    Relief relief() { return relief; }

    // Every value the residual pass reads from the packing input or the epoch
    // mask, at full precision. Basin membership is recorded per query instead.
    // The caller charges the scratch buffer, KEY_BYTES.
    static byte[] reliefKey(ValleyGradeProjection.Inputs in) {
        return reliefKey(in, null);
    }

    static byte[] reliefKey(ValleyGradeProjection.Inputs in, ValleyWater water) {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
        ErosionState s = in.state();
        int n = s.lattice.size;
        ByteBuffer buffer = ByteBuffer.allocate(16 + 12 * KEY_NODES);
        buffer.putInt(s.lattice.width).putInt(s.lattice.height).putDouble(s.lattice.spacing);
        float[] dz = in.dz(), floor = in.floor();
        byte[] flags = in.flags(), extra = in.extra();
        for (int start = 0, end; start < n; start = end) {
            if ((start & 262143) == 0) in.control().check();
            end = start + Math.min(KEY_NODES, n - start);
            for (int i = start; i < end; i++) {
                int bits = (flags[i] & 255) | (extra[i] & 255) << 8 | (s.flags[i] & 255) << 16;
                if (s.lakeId.get(i) >= 0) bits |= 1 << 24;
                if (s.epochWriteMask.containsCommitted(i)) bits |= 1 << 25;
                if (s.epochWriteMask.containsCommittedLand(i)) bits |= 1 << 26;
                buffer.putInt(Float.floatToRawIntBits(dz[i])).putInt(Float.floatToRawIntBits(floor[i])).putInt(bits);
            }
            sha.update(buffer.array(), 0, buffer.position());
            buffer.clear();
        }
        if (water != null) water.stamp(sha, buffer, in.control());
        return sha.digest();
    }
}
