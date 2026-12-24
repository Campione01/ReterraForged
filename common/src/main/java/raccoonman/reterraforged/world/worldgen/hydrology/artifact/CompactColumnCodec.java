package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BaseOverridePage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CompactColumnIndex;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement.WetColumn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.MaterialSnapshot;

/** Exact columns, independent certified shores and committed application bits.
 * The three streams can occupy the same coordinate without changing one another. */
public final class CompactColumnCodec {
    private static final int HEADER = Long.BYTES + 2 * Integer.BYTES;
    private final CompactColumnIndex index;
    private final List<WetColumn> shore;
    private final List<BaseOverridePage> bases;
    private final long encodedBytes;
    private final long occupied, exceptions, overlaps;

    private CompactColumnCodec(CompactColumnIndex index, List<WetColumn> shore, List<BaseOverridePage> bases) {
        this.index = index;
        this.shore = List.copyOf(shore);
        this.bases = List.copyOf(bases);
        long size = HEADER + index.encodedBytes();
        long last = 0, overlap = 0, special = index.exceptionCount();
        for (int i = 0; i < shore.size(); i++) {
            var wet = shore.get(i);
            long key = MaterialSnapshot.shoreOrder(wet.x(), wet.z());
            if (i != 0 && key <= last) throw new IllegalArgumentException("Unordered shore");
            last = key;
            var row = index.column(wet.x(), wet.z());
            if (row != null) overlap++;
            if (row == null || CompactColumnIndex.ordinary(row)) special++;
            size += narrow(wet.base()) ? 33 : 37;
        }
        long onlyBase = 0;
        for (int i = 0; i < bases.size(); i++) {
            var page = bases.get(i);
            if (i != 0 && page.key() <= last) throw new IllegalArgumentException("Unordered application pages");
            last = page.key();
            size = Math.addExact(size, page.encodedBytes());
            for (int bit = page.next(0); bit >= 0; bit = page.next(bit + 1)) {
                int x = page.worldX(bit), z = page.worldZ(bit);
                var row = index.column(x, z);
                if ((row == null || CompactColumnIndex.ordinary(row)) && !hasShore(x, z)) {
                    special++;
                    if (row == null) onlyBase++;
                }
            }
        }
        overlaps = overlap;
        occupied = (long) index.size() + shore.size() - overlap + onlyBase;
        exceptions = special;
        encodedBytes = size;
    }

    private boolean hasShore(int x, int z) {
        long key = MaterialSnapshot.shoreOrder(x, z);
        int lo = 0, hi = shore.size();
        while (lo < hi) {
            int i = (lo + hi) >>> 1;
            var wet = shore.get(i);
            long at = MaterialSnapshot.shoreOrder(wet.x(), wet.z());
            if (at == key) return true;
            if (at < key) lo = i + 1;
            else hi = i;
        }
        return false;
    }

    public static CompactColumnCodec build(AdaptiveFacts facts, List<BaseOverridePage> bases) {
        var index = CompactColumnIndex.build(facts.blockFacts().columns());
        var shore = facts.lakeShore();
        return new CompactColumnCodec(index, shore == null ? List.of() : shore.columns(), bases);
    }

    public CompactColumnIndex index() { return index; }
    public List<BaseOverridePage> bases() { return bases; }
    public long shoreOverlap() { return overlaps; }
    public long encodedBytes() { return encodedBytes; }

    public AdaptiveFacts restore(AdaptiveFacts metadata) {
        return metadata.restoreExactColumns(index, shore);
    }

    /** The offset is relative to the start of this section, including the index length word. */
    public long pageOffset(int page) { return Math.addExact(Long.BYTES, index.pageOffset(page)); }

    /** Only the producer knows the repair count. Counting all dry placements would count terraces too. */
    public PreparationMetrics.ColumnCost cost(PreparationMetrics.WorkSample sample, long repaired, long start,
                                               int blockSize, boolean reading) {
        long crossings = 0;
        for (int i = 0; i < index.pageCount(); i++) {
            long at = Math.addExact(start, pageOffset(i));
            crossings += Math.addExact(at, index.pageLength(i) - 1) / blockSize - at / blockSize;
        }
        return new PreparationMetrics.ColumnCost(sample, occupied, exceptions, encodedBytes, index.pageCount(),
            repaired, index.largestPageBytes(), crossings, reading ? encodedBytes : 0, reading ? 0 : encodedBytes);
    }

    private static boolean narrow(double value) {
        return Double.doubleToRawLongBits(value) == Double.doubleToRawLongBits((double) (float) value);
    }

    public void write(DataOutputStream out) throws IOException {
        out.writeLong(index.encodedBytes());
        index.write(out);
        out.writeInt(shore.size());
        for (var wet : shore) {
            out.writeInt(wet.x());
            out.writeInt(wet.z());
            out.writeInt(wet.lake());
            boolean single = narrow(wet.base());
            out.writeByte(single ? 4 : 8);
            if (single) out.writeInt(Float.floatToRawIntBits((float) wet.base()));
            else out.writeLong(Double.doubleToRawLongBits(wet.base()));
            out.writeLong(Double.doubleToRawLongBits(wet.bed()));
            out.writeLong(Double.doubleToRawLongBits(wet.level()));
        }
        out.writeInt(bases.size());
        for (var page : bases) page.write(out);
    }

    public static CompactColumnCodec read(DataInputStream in, long length) throws IOException {
        long bytes = in.readLong();
        if (bytes < 0 || bytes > length - HEADER) throw new IOException("Invalid compact section length");
        var index = CompactColumnIndex.read(in, bytes);
        long left = length - HEADER - bytes;
        int count = in.readInt();
        if (count < 0 || count * 33L > left) throw new IOException("Invalid shore count");
        var shore = new ArrayList<WetColumn>();
        for (int i = 0; i < count; i++) {
            int x = in.readInt(), z = in.readInt(), lake = in.readInt(), width = in.readUnsignedByte();
            if ((width != 4 && width != 8) || left < 29 + width) throw new IOException("Invalid shore base length");
            double base = width == 4 ? Float.intBitsToFloat(in.readInt()) : Double.longBitsToDouble(in.readLong());
            if (width == 8 && narrow(base)) throw new IOException("Noncanonical shore base");
            shore.add(new WetColumn(x, z, base, in.readDouble(), in.readDouble(), lake));
            left -= 29 + width;
        }
        int pages = in.readInt();
        if (pages < 0 || pages * 140L > left) throw new IOException("Invalid base page count");
        var bases = new ArrayList<BaseOverridePage>();
        for (int i = 0; i < pages; i++) {
            int px = in.readInt(), pz = in.readInt(), n = 0;
            long[] mask = new long[16];
            for (int j = 0; j < mask.length; j++) n += Long.bitCount(mask[j] = in.readLong());
            left -= 136L + 4L * n;
            if (left < 0 || n == 0) throw new IOException("Invalid application bits");
            int[] bits = new int[n];
            for (int j = 0; j < n; j++) bits[j] = in.readInt();
            bases.add(new BaseOverridePage(px, pz, mask, bits));
        }
        if (left != 0) throw new IOException("Trailing column data");
        return new CompactColumnCodec(index, shore, bases);
    }
}
