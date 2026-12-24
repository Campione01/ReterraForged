package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/** Only the committed application mask is stored. A zero height is a value, not a missing bit. */
public final class BaseOverridePage {
    private static final int SIDE = 32, WORDS = 16;
    private final int pageX, pageZ;
    private final long[] mask;
    private final int[] bits;

    /** Bits are in increasing local z, x order, one normalized float for each set bit. */
    public BaseOverridePage(int pageX, int pageZ, long[] applicationMask, int[] rawBits) {
        Math.multiplyExact(pageX, SIDE);
        Math.multiplyExact(pageZ, SIDE);
        if (applicationMask.length != WORDS) throw new IllegalArgumentException("Invalid application mask");
        this.pageX = pageX;
        this.pageZ = pageZ;
        this.mask = applicationMask.clone();
        int n = 0;
        for (long word : mask) n += Long.bitCount(word);
        if (n == 0 || rawBits.length != n) throw new IllegalArgumentException("Missing or surplus base bits");
        bits = rawBits.clone();
        for (int value : bits) {
            if (!Float.isFinite(Float.intBitsToFloat(value))) throw new IllegalArgumentException("Non-finite publication base");
        }
    }

    /** The caller supplies eligibility, independent of presence of an exact column. */
    public static BaseOverridePage capture(SurfaceView source, SurfaceView.Key key, int pageX, int pageZ, long[] applicationMask) {
        if (key.layer() != SurfaceView.Layer.PUBLICATION_BASE || key.unit() != SurfaceView.Unit.NORMALIZED_FLOAT
            || applicationMask.length != WORDS) throw new IllegalArgumentException("Expected a normalized publication base");
        int n = 0;
        for (long word : applicationMask) n += Long.bitCount(word);
        int[] values = new int[n];
        int x0 = Math.multiplyExact(pageX, SIDE), z0 = Math.multiplyExact(pageZ, SIDE);
        int i = 0;
        for (int k = 0; k < WORDS; k++) {
            for (long word = applicationMask[k]; word != 0; word &= word - 1) {
                int at = 64 * k + Long.numberOfTrailingZeros(word);
                values[i++] = (int) source.bitsAt(key, x0 + at % SIDE, z0 + at / SIDE);
            }
        }
        return new BaseOverridePage(pageX, pageZ, applicationMask, values);
    }

    public long key() { return MaterialSnapshot.columnOrder(pageX, pageZ); }
    public int count() { return bits.length; }
    public long encodedBytes() { return 8L + WORDS * 8L + 4L * bits.length; }
    public long bytes() { return 48 + Lease.array(8L * WORDS) + Lease.array(4L * bits.length); }

    /** Next applied local coordinate in Z/X order, or -1. */
    public int next(int start) {
        if (start < 0) throw new IndexOutOfBoundsException(start);
        for (int i = start >>> 6; i < WORDS; i++) {
            long word = mask[i];
            if (i == start >>> 6) word &= -1L << start;
            if (word != 0) return (i << 6) + Long.numberOfTrailingZeros(word);
        }
        return -1;
    }

    public int worldX(int local) { return pageX * SIDE + (local & 31); }
    public int worldZ(int local) { return pageZ * SIDE + (local >>> 5); }

    public boolean applies(int x, int z) {
        if ((x >> 5) != pageX || (z >> 5) != pageZ) return false;
        int i = (z & 31) * SIDE + (x & 31);
        return (mask[i >>> 6] & (1L << i)) != 0;
    }

    public int bitsAt(int x, int z) {
        if (!applies(x, z)) throw new IllegalArgumentException("No base override here");
        int i = (z & 31) * SIDE + (x & 31);
        int word = i >>> 6;
        int rank = Long.bitCount(mask[word] & ((1L << i) - 1));
        for (int j = 0; j < word; j++) rank += Long.bitCount(mask[j]);
        return bits[rank];
    }

    public void write(DataOutputStream out) throws IOException {
        out.writeInt(pageX);
        out.writeInt(pageZ);
        for (long value : mask) out.writeLong(value);
        for (int value : bits) out.writeInt(value);
    }

    /** Interleave page rows. Neither page boundaries nor unset padding enter the digest. */
    static void canonical(List<BaseOverridePage> pages, DataOutputStream out) throws IOException {
        long count = 0, last = 0;
        for (var p : pages) {
            if (count > 0 && p.key() <= last) throw new IllegalArgumentException("Unordered base pages");
            last = p.key();
            count += p.count();
        }
        out.writeLong(count);
        for (int start = 0, end; start < pages.size(); start = end) {
            int pz = pages.get(start).pageZ;
            end = start + 1;
            while (end < pages.size() && pages.get(end).pageZ == pz) end++;
            for (int dz = 0; dz < SIDE; dz++) {
                for (int j = start; j < end; j++) {
                    var p = pages.get(j);
                    int row = (int) (p.mask[dz / 2] >>> ((dz & 1) * SIDE));
                    while (row != 0) {
                        int x = p.pageX * SIDE + Integer.numberOfTrailingZeros(row);
                        int z = pz * SIDE + dz;
                        out.writeLong(MaterialSnapshot.columnOrder(x, z));
                        out.writeInt(p.bitsAt(x, z));
                        row &= row - 1;
                    }
                }
            }
        }
    }
}
