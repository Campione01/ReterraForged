package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Comparator;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/** Disjoint runs, sorted north to south and then west to east. Rock, the first ice and the roof are inclusive block Ys. */
public final class GlacierIce {
    public static final int SNOW = 1, PACKED = 2, BLUE = 3, GRAVEL = 4, ANDESITE = 5, GRIT = 6;
    public static final int CRACK = 1, BRIDGE = 2, DEBRIS = 4, TUNNEL = 8, SHAFT = 16;
    /** A dry mineral floor, carried in the survey runs but never returned as glacier cover. */
    public static final int BARE = 32;
    public static final int CAP_BLOCKS = 2, BRIDGE_FLOOR_DEPTH = CAP_BLOCKS + 3;
    private final int firstZ, lastZ;
    private final long[] words;

    private GlacierIce(long[] words) {
        this.words = words;
        this.firstZ = (int) (words[1] >> 32);
        this.lastZ = (int) (words[2 * (int) words[0] - 1] >> 32);
    }

    public long[] words() { return words; }
    private static long bytes(int length) { return 32 + AdaptiveLeaves.arrayBytes(8L * length); }
    public long bytes() { return bytes(words.length); }
    public int seed() { return (int) (words[0] >> 32); }
    public int size() { return words.length - 2 * (int) words[0] - 1; }

    public static int rock(long column) { return (short) column; }
    public static int base(long column) { return (short) (column >> 16); }
    public static int roof(long column) { return (short) (column >> 32); }
    public static int cover(long column) { return (int) (column >> 48) & 255; }
    public static int flags(long column) { return (int) (column >>> 56); }
    public static boolean has(long column, int flag) { return (flags(column) & flag) != 0; }

    public static double lens(int x, int z) {
        return ValueNoise.at(417, x / 22.0, z / 18.0);
    }

    /** Inclusive depth below the roof, in blocks, of the snow or rubble on solid ice. */
    public static double coverDepth(long column, double lens) {
        if (cover(column) == SNOW) return 1 + 4 * lens;
        return has(column, DEBRIS) ? 1 + 2 * lens : 0;
    }

    static long pack(int rock, int base, int roof, int cover, int flags) {
        return (rock & 65535L) | (base & 65535L) << 16 | (roof & 65535L) << 32 | (long) cover << 48 | (long) flags << 56;
    }

    private static long key(int x, int z) { return (long) z << 32 | (x ^ Integer.MIN_VALUE) & 0xffffffffL; }

    /** A miss returns zero. The search does not read a raster tile. */
    public long at(int x, int z) {
        if (z < firstZ || z > lastZ) return 0;
        long key = key(x, z);
        int lo = 0, hi = (int) words[0];
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (words[mid * 2 + 1] <= key) lo = mid + 1;
            else hi = mid;
        }
        if (lo == 0) return 0;
        long d = key - words[lo * 2 - 1];
        long address = words[lo * 2];
        return Long.compareUnsigned(d, address >>> 32) < 0 ? words[(int) address + (int) d] : 0;
    }

    public static GlacierIce decode(long[] words) {
        return decode(words, true);
    }

    public static GlacierIce decode(long[] words, boolean iceShores) {
        if (words.length == 0) return null;
        int runs = (int) words[0];
        if (runs <= 0 || runs > (words.length - 1) / 3) throw new IllegalArgumentException("Ice row count");
        int offset = 1 + 2 * runs;
        long last = Long.MIN_VALUE;
        for (int j = 1; j < 2 * runs + 1; j += 2) {
            long key = words[j], address = words[j + 1];
            int length = (int) (address >>> 32);
            if (length <= 0 || length > words.length - offset || (int) address != offset
                    || j > 1 && key <= last || key >> 32 != (key + length - 1) >> 32) {
                throw new IllegalArgumentException("Ice row extent");
            }
            last = key + length - 1;
            offset += length;
        }
        if (offset != words.length) throw new IllegalArgumentException("Ice column count");
        for (int j = 1 + 2 * runs; j < offset; ++j) {
            long col = words[j];
            if (rock(col) >= base(col) || base(col) > roof(col) || cover(col) < SNOW || cover(col) > GRIT
                    || flags(col) >= BARE && (!iceShores || flags(col) != BARE || cover(col) != ANDESITE || roof(col) != rock(col) + 1)
                    || has(col, BRIDGE) && roof(col) - base(col) < BRIDGE_FLOOR_DEPTH) {
                throw new IllegalArgumentException("Ice column order");
            }
        }
        return new GlacierIce(words);
    }

    static final class Builder implements AutoCloseable {
        private record Run(long key, long[] cells) {}
        private final ArrayList<Run> runs = new ArrayList<>();
        private final Lease lease;
        private long reserved, live;
        private int count;

        Builder() { this(Lease.none()); }
        Builder(Lease lease) { this.lease = lease; }

        void append(int x, int z, long[] columns, int width, int cells, int stretches) {
            if (cells == 0) return;
            // Cover and debris preserve occupancy. Include array headers, Run, list growth and sorting space.
            long payload = 8L * cells;
            long bytes = payload + 128L * stretches + (reserved == 0 ? 4096 : 0);
            lease.reserveRequired("ice-runs", bytes);
            reserved += bytes;
            for (int j = 1; j < columns.length / width - 1; j++) row(x, z + j, columns, j * width, width);
            lease.allocated("ice-runs", payload);
            live += payload;
        }

        @Override public void close() {
            if (reserved > live) lease.releaseReserved("ice-runs", reserved - live);
            if (live != 0) lease.retire("ice-runs", live);
        }

        void row(int x, int z, long[] columns, int first, int width) {
            int end = first + width;
            for (int p = first; p < end;) {
                if (columns[p] == 0) {
                    ++p;
                    continue;
                }
                int start = p++;
                while (p < end && columns[p] != 0) ++p;
                count = Math.addExact(count, p - start);
                runs.add(new Run(key(x + start - first, z), java.util.Arrays.copyOfRange(columns, start, p)));
            }
        }

        GlacierIce build(int seed) {
            if (count == 0) return null;
            runs.sort(Comparator.comparingLong(Run::key));
            int offset = 1 + 2 * runs.size();
            int length = Math.addExact(offset, count);
            long packed = bytes(length);
            lease.reserveRequired("ice-columns", packed);
            long[] data = new long[length];
            data[0] = (long) seed << 32 | runs.size();
            int at = 1;
            for (var run : runs) {
                data[at++] = run.key;
                data[at++] = (long) run.cells.length << 32 | offset;
                System.arraycopy(run.cells, 0, data, offset, run.cells.length);
                offset += run.cells.length;
            }
            var ice = new GlacierIce(data);
            lease.allocated("ice-columns", packed);
            return ice;
        }
    }
}
