package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptiveCoverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveCoverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;

/**
 * Exact world-aligned 8 by 8 pages in (z,x) order. The header holds magic, bounds, mixed page count,
 * four coverage areas and the subset of owned columns that are unattached. All tags precede the masks.
 * Bit (code - 1) of a tag means that code occurs inside the clipped page. Codes 1..5 are attached
 * OWNED, SEA, FOREIGN, GUARD and unattached OWNED. Only multi-bit tags have masks, each eight
 * little-endian 24-bit rows with three bits per column, west first. Zero is reserved for padding.
 */
public final class CoveragePageCodec implements AdaptiveCoverage.ExactColumns {
    private static final int MAGIC = 0x4636503F; // F6P? provisional side section
    private static final int HEADER = 5 * Integer.BYTES + 6 * Long.BYTES;
    private static final int MASK_BYTES = 24;
    private static final int TAG_SHIFT = 16, MASK_SHIFT = 12;
    private static final int TAG_INDEX = (1 << TAG_SHIFT) - 1, MASK_INDEX = (1 << MASK_SHIFT) - 1;
    private static final int LANES = 0x249249; // Low bit of each of eight consecutive three-bit codes.
    private static final int ATTACHED = 1, SEA_CODE = 2, FOREIGN_CODE = 3, GUARD_CODE = 4, UNATTACHED = 5;

    private final Grid grid;
    private final Index index;
    private final byte[][] masks;
    private final Coverage total;
    private final long unattached, mixedColumns;

    private record Grid(Bounds bounds, int width, long count) {
        static Grid of(Bounds b) {
            int width = ((b.x1() - 1) >> 3) - (b.x0() >> 3) + 1;
            int depth = ((b.z1() - 1) >> 3) - (b.z0() >> 3) + 1;
            return new Grid(b, width, (long) width * depth);
        }

        long page(int x, int z) {
            return ((z >> 3) - (bounds.z0() >> 3)) * (long) width + ((x >> 3) - (bounds.x0() >> 3));
        }

        void check(Bounds clip) {
            if (!bounds.contains(clip.x0(), clip.z0()) || !bounds.contains(clip.x1() - 1, clip.z1() - 1)) {
                throw new IllegalArgumentException("Coverage request outside frame: " + clip);
            }
        }
    }

    private static boolean mixed(int tag) { return (tag & (tag - 1)) != 0; }

    private static int code(Kind kind, boolean unattached) {
        if (unattached && kind != Kind.OWNED) throw new IllegalArgumentException("Unattached non-owned column");
        return switch (kind) {
            case OWNED -> unattached ? UNATTACHED : ATTACHED;
            case SEA -> SEA_CODE;
            case FOREIGN -> FOREIGN_CODE;
            case GUARD -> GUARD_CODE;
        };
    }

    private static Kind kind(int code) {
        return switch (code) {
            case ATTACHED, UNATTACHED -> Kind.OWNED;
            case SEA_CODE -> Kind.SEA;
            case FOREIGN_CODE -> Kind.FOREIGN;
            case GUARD_CODE -> Kind.GUARD;
            default -> throw new IllegalArgumentException("Invalid coverage code");
        };
    }

    // A checkpoint and a bitmap per 64 pages give constant-time lookup without an int per tag.
    private static final class Index {
        final byte[][] tags;
        final long[] bits;
        final long[] ranks;
        final long mixedPages;

        Index(byte[][] tags, long count) {
            this.tags = tags;
            this.bits = new long[Math.toIntExact(Math.ceilDiv(count, Long.SIZE))];
            this.ranks = new long[bits.length];
            long next = 0;
            for (long i = 0; i < count; i++) {
                int tag = tag(i);
                if (tag <= 0 || tag > 31) throw new IllegalArgumentException("Invalid coverage tag at " + i);
                if ((i & 63) == 0) ranks[(int) (i >>> 6)] = next;
                if (mixed(tag)) {
                    bits[(int) (i >>> 6)] |= 1L << (i & 63);
                    next++;
                }
            }
            this.mixedPages = next;
        }

        int tag(long page) { return tags[(int) (page >>> TAG_SHIFT)][(int) page & TAG_INDEX]; }

        long ordinal(long page) {
            int block = (int) (page >>> 6);
            return ranks[block] + Long.bitCount(bits[block] & ((1L << (page & 63)) - 1));
        }
    }

    // The first visit validates the complete stream and decides which pages need masks.
    private static final class Tags implements NativeAdaptiveCoverage.ExactRun {
        final Grid grid;
        final byte[][] data;
        final long[] counts = new long[UNATTACHED + 1];
        int x, z;

        Tags(Grid grid) {
            this.grid = grid;
            this.data = new byte[Math.toIntExact(Math.ceilDiv(grid.count, 1 << TAG_SHIFT))][];
            this.x = grid.bounds.x0();
            this.z = grid.bounds.z0();
        }

        @Override public void accept(int row, int left, int right, Kind kind, boolean unattached) {
            Bounds b = grid.bounds;
            if (row != z || left != x || right <= left || right > b.x1() || row >= b.z1()) {
                throw new IllegalArgumentException("Discontinuous native coverage");
            }
            int code = code(kind, unattached), flag = 1 << (code - 1);
            counts[code] += (long) right - left;
            long last = grid.page(right - 1, row);
            for (long page = grid.page(left, row); page <= last; page++) {
                int block = (int) (page >>> TAG_SHIFT);
                if (data[block] == null) data[block] = new byte[blockSize(grid.count, block, TAG_SHIFT)];
                data[block][(int) page & TAG_INDEX] |= (byte) flag;
            }
            x = right;
            if (right == b.x1()) {
                x = b.x0();
                z++;
            }
        }
    }

    private static int blockSize(long count, int block, int shift) {
        return (int) Math.min(1 << shift, count - ((long) block << shift));
    }

    public static CoveragePageCodec build(NativeAdaptiveCoverage source, Bounds bounds) {
        Grid grid = Grid.of(bounds);
        Tags tags = new Tags(grid);
        source.visitRuns(bounds, tags);
        if (tags.z != bounds.z1()) throw new IllegalArgumentException("Incomplete native coverage");
        Index index = new Index(tags.data, grid.count);
        byte[][] masks = new byte[Math.toIntExact(Math.ceilDiv(index.mixedPages, 1 << MASK_SHIFT))][];
        for (int i = 0; i < masks.length; i++) masks[i] = new byte[MASK_BYTES * blockSize(index.mixedPages, i, MASK_SHIFT)];
        if (index.mixedPages != 0) {
            source.visitRuns(bounds, (z, left, right, kind, unattached) -> {
                long first = grid.page(left, z), last = grid.page(right - 1, z);
                int pattern = code(kind, unattached) * LANES;
                for (int block = (int) (first >>> 6); block <= (last >>> 6); block++) {
                    long bits = index.bits[block];
                    if (block == (first >>> 6)) bits &= -1L << (first & 63);
                    if (block == (last >>> 6)) bits &= -1L >>> (63 - (last & 63));
                    while (bits != 0) {
                        long page = ((long) block << 6) + Long.numberOfTrailingZeros(bits);
                        int lo = page == first ? left & 7 : 0;
                        int hi = page == last ? ((right - 1) & 7) + 1 : 8;
                        int row = pattern & lanes(lo, hi);
                        long id = index.ordinal(page);
                        int at = offset(id, z);
                        byte[] mask = masks[(int) (id >>> MASK_SHIFT)];
                        mask[at] |= (byte) row;
                        mask[at + 1] |= (byte) (row >>> 8);
                        mask[at + 2] |= (byte) (row >>> 16);
                        bits &= bits - 1;
                    }
                }
            });
        }
        return new CoveragePageCodec(grid, index, masks, totals(tags.counts), tags.counts[UNATTACHED]);
    }

    private static int lanes(int lo, int hi) { return (1 << (3 * hi)) - (1 << (3 * lo)); }

    private static int offset(long id, int z) { return MASK_BYTES * ((int) id & MASK_INDEX) + 3 * (z & 7); }

    private int row(long id, int z) {
        byte[] mask = masks[(int) (id >>> MASK_SHIFT)];
        int at = offset(id, z);
        return (mask[at] & 255) | ((mask[at + 1] & 255) << 8) | ((mask[at + 2] & 255) << 16);
    }

    private static Coverage totals(long[] counts) {
        return new Coverage(counts[ATTACHED] + counts[UNATTACHED], counts[SEA_CODE], counts[FOREIGN_CODE], counts[GUARD_CODE]);
    }

    private CoveragePageCodec(Grid grid, Index index, byte[][] masks, Coverage total, long unattached) {
        this.grid = grid;
        this.index = index;
        this.masks = masks;
        this.total = total;
        this.unattached = unattached;
        this.mixedColumns = verify();
    }

    // Recount in wire order, independently of the rank lookup and of the native run totals.
    private long verify() {
        Bounds b = grid.bounds;
        long[] counts = new long[UNATTACHED + 1];
        long page = 0, id = 0;
        long columns = 0;
        int lastX = (b.x1() - 1) >> 3, lastZ = (b.z1() - 1) >> 3;
        for (int pz = b.z0() >> 3; pz <= lastZ; pz++) {
            int top = pz == (b.z0() >> 3) ? b.z0() & 7 : 0;
            int bottom = pz == lastZ ? ((b.z1() - 1) & 7) + 1 : 8;
            for (int px = b.x0() >> 3; px <= lastX; px++, page++) {
                int left = px == (b.x0() >> 3) ? b.x0() & 7 : 0;
                int right = px == lastX ? ((b.x1() - 1) & 7) + 1 : 8;
                int area = (right - left) * (bottom - top);
                int tag = index.tag(page);
                if (!mixed(tag)) {
                    counts[Integer.numberOfTrailingZeros(tag) + 1] += area;
                    continue;
                }
                columns += area;
                int seen = 0;
                for (int z = 0; z < 8; z++) {
                    int row = row(id, z);
                    int valid = z >= top && z < bottom ? lanes(left, right) : 0;
                    if ((row & ~valid) != 0) throw new IllegalArgumentException("Nonzero coverage padding");
                    if (valid == 0) continue;
                    row >>>= 3 * left;
                    for (int x = left; x < right; x++, row >>>= 3) {
                        int code = row & 7;
                        if (code == 0 || code > UNATTACHED) throw new IllegalArgumentException("Missing or invalid coverage");
                        counts[code]++;
                        seen |= 1 << (code - 1);
                    }
                }
                if (seen != tag) throw new IllegalArgumentException("Coverage mask disagrees with tag at " + page);
                id++;
            }
        }
        if (id != index.mixedPages || !total.equals(totals(counts)) || unattached != counts[UNATTACHED]) {
            throw new IllegalArgumentException("Coverage totals disagree with pages");
        }
        return columns;
    }

    @Override public Bounds bounds() { return grid.bounds; }

    public long pageCount() { return grid.count; }
    public long mixedPages() { return index.mixedPages; }
    public long mixedColumns() { return mixedColumns; }
    public long unattachedColumns() { return unattached; }
    public long encodedBytes() { return HEADER + pageCount() + MASK_BYTES * mixedPages(); }

    @Override public long bytes() {
        // Codec, grid, bounds, index and coverage records, plus all backing arrays.
        return 256L + StoredFormFiles.arrayBytes(8L * index.bits.length)
            + StoredFormFiles.arrayBytes(8L * index.ranks.length) + bytes(index.tags) + bytes(masks);
    }

    private static long bytes(byte[][] blocks) {
        long bytes = StoredFormFiles.arrayBytes(8L * blocks.length);
        for (byte[] block : blocks) bytes += StoredFormFiles.arrayBytes(block.length);
        return bytes;
    }

    private int codeAt(int x, int z) {
        if (!bounds().contains(x, z)) throw new IllegalArgumentException("Column outside coverage");
        long page = grid.page(x, z);
        int tag = index.tag(page);
        if (!mixed(tag)) return Integer.numberOfTrailingZeros(tag) + 1;
        return (row(index.ordinal(page), z) >>> (3 * (x & 7))) & 7;
    }

    @Override public Kind kindAt(int x, int z) { return kind(codeAt(x, z)); }

    @Override public boolean unattachedAt(int x, int z) { return codeAt(x, z) == UNATTACHED; }

    @Override public Coverage coverage(Bounds box) {
        if (bounds().equals(box)) return total;
        grid.check(box);
        int firstX = box.x0() >> 3, lastX = (box.x1() - 1) >> 3;
        int firstZ = box.z0() >> 3, lastZ = (box.z1() - 1) >> 3;
        long start = grid.page(box.x0(), box.z0());
        long owned = 0, sea = 0, foreign = 0;
        for (int pz = firstZ; pz <= lastZ; pz++) {
            int top = pz == firstZ ? box.z0() & 7 : 0;
            int bottom = pz == lastZ ? ((box.z1() - 1) & 7) + 1 : 8;
            long page = start + (long) (pz - firstZ) * grid.width;
            for (int px = firstX; px <= lastX; px++, page++) {
                int left = px == firstX ? box.x0() & 7 : 0;
                int right = px == lastX ? ((box.x1() - 1) & 7) + 1 : 8;
                int area = (right - left) * (bottom - top);
                int tag = index.tag(page);
                switch (tag) {
                    case 1, 16, 17 -> owned += area; // Either or both ownership flags.
                    case 2 -> sea += area;
                    case 4 -> foreign += area;
                    case 8 -> { } // Guard is the remainder.
                    default -> {
                        long id = index.ordinal(page);
                        int selected = LANES & lanes(left, right);
                        for (int z = top; z < bottom; z++) {
                            // The low two bits project both owned codes to 01, sea to 10 and foreign to 11.
                            int row = row(id, z);
                            int a = row & selected, b = (row >>> 1) & selected;
                            owned += Integer.bitCount(a & ~b);
                            sea += Integer.bitCount(b & ~a);
                            foreign += Integer.bitCount(a & b);
                        }
                    }
                }
            }
        }
        return new Coverage(owned, sea, foreign, box.area() - owned - sea - foreign);
    }

    @Override public void visit(Bounds clip, AdaptiveCoverage.RunConsumer consumer) {
        grid.check(clip);
        for (int z = clip.z0(); z < clip.z1(); z++) {
            int left = clip.x0(), x = left, previous = 0;
            for (long page = grid.page(x, z); x < clip.x1(); page++) {
                int end = Math.min(x | 7, clip.x1() - 1) + 1;
                int tag = index.tag(page);
                boolean mixed = mixed(tag);
                int row = mixed ? row(index.ordinal(page), z) >>> (3 * (x & 7)) : Integer.numberOfTrailingZeros(tag) + 1;
                do {
                    int code = row & 7;
                    if (previous != code) {
                        if (left < x) consumer.accept(z, left, x, kind(previous), previous == UNATTACHED);
                        left = x;
                        previous = code;
                    }
                    x = mixed ? x + 1 : end;
                    row >>>= 3;
                } while (x < end);
            }
            consumer.accept(z, left, x, kind(previous), previous == UNATTACHED);
        }
    }

    public void write(DataOutputStream out) throws IOException {
        Bounds b = bounds();
        out.writeInt(MAGIC);
        out.writeInt(b.x0());
        out.writeInt(b.z0());
        out.writeInt(b.x1());
        out.writeInt(b.z1());
        out.writeLong(index.mixedPages);
        out.writeLong(total.owned());
        out.writeLong(total.sea());
        out.writeLong(total.foreign());
        out.writeLong(total.guard());
        out.writeLong(unattached);
        for (byte[] block : index.tags) out.write(block);
        for (byte[] block : masks) out.write(block);
    }

    /** The caller bounds the section. Read only small blocks until the declared payload is present. */
    public static CoveragePageCodec read(DataInputStream in, long length) throws IOException {
        if (length <= HEADER || in.readInt() != MAGIC) throw new IOException("Invalid coverage page header");
        try {
            Grid grid = Grid.of(new Bounds(in.readInt(), in.readInt(), in.readInt(), in.readInt()));
            long mixed = in.readLong();
            if (mixed < 0 || mixed > grid.count || length != HEADER + grid.count + MASK_BYTES * mixed) {
                throw new IOException("Invalid coverage page length");
            }
            long owned = in.readLong(), sea = in.readLong(), foreign = in.readLong(), guard = in.readLong();
            long unattached = in.readLong();
            if (owned < 0 || sea < 0 || foreign < 0 || guard < 0 || unattached < 0 || unattached > owned) {
                throw new IOException("Invalid coverage areas");
            }
            Coverage total = new Coverage(owned, sea, foreign, guard);
            if (total.area() != grid.bounds.area()) throw new IOException("Invalid coverage frame area");
            byte[][] tags = readBlocks(in, grid.count, TAG_SHIFT, 1);
            Index index = new Index(tags, grid.count);
            if (index.mixedPages != mixed) throw new IOException("Incorrect mixed coverage page count");
            byte[][] masks = readBlocks(in, mixed, MASK_SHIFT, MASK_BYTES);
            return new CoveragePageCodec(grid, index, masks, total, unattached);
        } catch (IllegalArgumentException | ArithmeticException malformed) {
            throw new IOException("Malformed coverage pages", malformed);
        }
    }

    private static byte[][] readBlocks(DataInputStream in, long count, int shift, int stride) throws IOException {
        int blocks = Math.toIntExact(Math.ceilDiv(count, 1 << shift));
        var data = new java.util.ArrayList<byte[]>();
        for (int i = 0; i < blocks; i++) {
            byte[] chunk = new byte[stride * blockSize(count, i, shift)];
            in.readFully(chunk);
            data.add(chunk);
        }
        return data.toArray(byte[][]::new);
    }
}
