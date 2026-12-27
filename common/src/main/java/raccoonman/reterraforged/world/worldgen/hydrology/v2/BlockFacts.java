package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/** Sparse exact-block columns and native ownership spans. Geometry identities refer to the stored point facts. */
public final class BlockFacts {
    static final int BARE_BED = 1;
    static final int SECTION = 1 << 1;
    static final int SECTION_ONLY = 1 << 2;
    static final int MATERIAL_ONLY = 1 << 3;
    static final int COLUMN_BYTES = 3 * Long.BYTES + 5 * Integer.BYTES + 3 * Byte.BYTES;
    static final int SECTION_BYTES = 2 * Integer.BYTES + 2 * Double.BYTES;
    private static final int FACE_BYTES = 2 * Byte.BYTES + 2 * Integer.BYTES + Long.BYTES;
    static final int LAYER_BYTES = FACE_BYTES - Byte.BYTES;
    static final int RUN_INTS = 3, RUN_BYTES = RUN_INTS * Integer.BYTES;
    static final int MAX_RUNS = 1 << 24; // The native coverage run limit.
    static final int MIN_RUN_SECTION_BYTES = Integer.BYTES + RUN_BYTES;
    static final int MIN_BYTES = Integer.BYTES + Math.min(COLUMN_BYTES, MIN_RUN_SECTION_BYTES);

    private static final int BYTE_SHIFT = 18;
    static final int PAGE_BYTES = 1 << BYTE_SHIFT;
    private static final int BYTE_MASK = PAGE_BYTES - 1;
    static final int ROW_SHIFT = 12, PAGE_ROWS = 1 << ROW_SHIFT, ROW_MASK = PAGE_ROWS - 1;
    static final int FLAGS_OFFSET = COLUMN_BYTES - 2 * Integer.BYTES - 1;
    private static final int MAX_ARRAY = Integer.MAX_VALUE - 8;
    static final long PAGE_VIEW = 96L; // HeapByteBuffer, big-endian with absolute access.
    // BlockFacts (64), list with an owner id and cursor (112), one decoded row (112),
    // section (48) and two lazy span views (2 x 64). All spans borrow the same byte pages.
    static final long COLUMN_FIXED = 464L;
    private static final Material[] MATERIALS = Material.values();
    private static final WetKind[] WET_KINDS = WetKind.values();

    public static final BlockFacts EMPTY = new BlockFacts(List.of());

    /** Scan keys and placement flags without expanding sections or material spans. */
    public interface ColumnIndex {
        int x(int index);
        int z(int index);
        boolean overridesPlacement(int index);
    }

    /** Exact bank and valley measurements where the compiled section supplies them. */
    public record Section(int bankY, int valleyFloorY, double leftExtent, double rightExtent) {
        public Section {
            if (!Double.isFinite(leftExtent) || !Double.isFinite(rightExtent) || leftExtent < 0 || rightExtent < 0) {
                throw new IllegalArgumentException("invalid exact valley extents");
            }
        }
    }

    /** Inclusive vertical span on a cardinal side, ordered north, west, east, south. */
    public record Face(int side, int bottomY, int topY, Material material, long source) {
        public Face {
            if (side < 0 || side > 3) throw new IllegalArgumentException("invalid material face side");
            requireMaterialSpan(bottomY, topY, material, source);
        }
    }

    /** Inclusive vertical solid layer ranked by the final material compiler. */
    public record Layer(Material material, long source, int bottomY, int topY) {
        public Layer {
            requireMaterialSpan(bottomY, topY, material, source);
        }
    }

    private static void requireMaterialSpan(int bottomY, int topY, Material material, long source) {
        if (bottomY == NO_Y || bottomY > topY || material == null || material == Material.BASE || source < 0) {
            throw new IllegalArgumentException("invalid exact material span");
        }
    }

    /** Surveyed sections and dry material spans can describe existing blocks without overriding placement. */
    public record Column(int x, int z, int solidTopY, int waterTopY, WetKind wet, Material material,
                         int materialDepth, long materialSource, boolean bareBedrock, long geometrySource,
                         Section section, List<Face> faces, List<Layer> layers, boolean sectionOnly, boolean materialOnly) {
        public Column {
            if (solidTopY == NO_Y || wet == null || (wet == WetKind.DRY ? waterTopY != NO_Y : waterTopY <= solidTopY)
                || (wet == WetKind.WETLAND && waterTopY != (long) solidTopY + 1)) {
                throw new IllegalArgumentException("invalid exact block water interval");
            }
            if (section != null && wet == WetKind.RIVER && section.bankY() != NO_Y && waterTopY > section.bankY()) {
                throw new IllegalArgumentException("exact water stands above its active bank");
            }
            if (sectionOnly && (section == null || wet != WetKind.RIVER || geometrySource < 0)) {
                throw new IllegalArgumentException("section-only facts require an active river survey");
            }
            if (materialOnly && (wet != WetKind.DRY || section != null || geometrySource != NO_KEY
                    || material != Material.ALLUVIAL_PLAIN && material != Material.COLLUVIAL_SLOPE && material != Material.TALUS)) {
                throw new IllegalArgumentException("material-only facts require a dry sediment layer");
            }
            if (material == null || geometrySource < NO_KEY
                || (material == Material.BASE ? materialDepth != 0 || materialSource != NO_KEY
                    : materialDepth <= 0 || materialSource < 0 || (long) solidTopY - materialDepth + 1 <= NO_Y)
                || (bareBedrock && (wet != WetKind.RIVER && wet != WetKind.OPEN_BRANCH || material != Material.BASE))) {
                throw new IllegalArgumentException("invalid exact block material");
            }
            // Internal views have already been checked against their original ceiling. Public callers
            // can reuse one on a lower column, in which case the new bound must still be checked.
            if (!(faces instanceof Faces view && view.ceiling <= solidTopY)) {
                faces = List.copyOf(faces);
                Face previous = null;
                for (Face face : faces) {
                    checkFace(previous, face, solidTopY);
                    previous = face;
                }
            }
            if (!(layers instanceof Layers view && view.ceiling <= solidTopY)) {
                layers = List.copyOf(layers);
                int lastTop = NO_Y;
                for (Layer layer : layers) {
                    checkLayer(lastTop, layer, solidTopY);
                    lastTop = layer.topY();
                }
            }
        }

        public boolean overridesPlacement() { return !sectionOnly && !materialOnly; }

        public Column(int x, int z, int solidTopY, int waterTopY, WetKind wet, Material material,
                      int materialDepth, long materialSource, boolean bareBedrock, long geometrySource,
                      Section section, List<Face> faces, List<Layer> layers, boolean sectionOnly) {
            this(x, z, solidTopY, waterTopY, wet, material, materialDepth, materialSource, bareBedrock, geometrySource,
                section, faces, layers, sectionOnly, false);
        }

        public Column(int x, int z, int solidTopY, int waterTopY, WetKind wet, Material material,
                      int materialDepth, long materialSource, boolean bareBedrock, long geometrySource,
                      Section section, List<Face> faces, List<Layer> layers) {
            this(x, z, solidTopY, waterTopY, wet, material, materialDepth, materialSource, bareBedrock, geometrySource,
                section, faces, layers, false);
        }

        public Column(int x, int z, int solidTopY, int waterTopY, WetKind wet, Material material,
                      int materialDepth, long materialSource, boolean bareBedrock, long geometrySource,
                      Section section, List<Face> faces, boolean sectionOnly) {
            this(x, z, solidTopY, waterTopY, wet, material, materialDepth, materialSource, bareBedrock, geometrySource,
                section, faces, List.of(), sectionOnly);
        }

        public Column(int x, int z, int solidTopY, int waterTopY, WetKind wet, Material material,
                      int materialDepth, long materialSource, boolean bareBedrock, long geometrySource,
                      Section section, List<Face> faces) {
            this(x, z, solidTopY, waterTopY, wet, material, materialDepth, materialSource, bareBedrock, geometrySource,
                section, faces, List.of());
        }

        public int waterFromY() {
            return wet == WetKind.DRY ? NO_Y : solidTopY + 1;
        }

        long key() {
            return BlockWindow.key(x, z);
        }

        Column withSection(Section measured) {
            return new Column(x, z, solidTopY, waterTopY, wet, material, materialDepth, materialSource, bareBedrock,
                geometrySource, measured, faces, layers, sectionOnly, materialOnly);
        }

        Column withMaterial(SurfaceMaterial.Facts facts) {
            if (facts.solidTopY() != solidTopY || facts.waterTopY() != waterTopY || facts.wet() != wet) {
                throw new IllegalArgumentException("material facts changed the resolved block column");
            }
            var faces = facts.faces().stream().map(f -> new Face(f.side(), f.bottomY(), f.topY(), f.material(), f.source())).toList();
            var layers = facts.layers().stream().map(l -> new Layer(l.material(), l.source(), l.bottomY(), l.topY())).toList();
            return new Column(x, z, solidTopY, waterTopY, wet, facts.primary(), facts.depth(), facts.source(), facts.bareBedrock(),
                geometrySource, section, faces, layers, sectionOnly, materialOnly);
        }
    }

    private static void checkFace(Face previous, Face face, int solid) {
        if (previous != null && (face.side() < previous.side()
                || face.side() == previous.side() && face.bottomY() <= previous.topY()) || face.topY() > solid) {
            throw new IllegalArgumentException("overlapping or unordered exact material faces");
        }
    }

    private static void checkLayer(int lastTop, Layer layer, int solid) {
        if (layer.bottomY() <= lastTop || layer.topY() > solid) {
            throw new IllegalArgumentException("overlapping or unordered exact material layers");
        }
    }

    /** The smallest box around the rows of a table, all corners inclusive. */
    record Extent(int minX, int minZ, int maxX, int maxZ) {}

    // Canonical bytes may straddle a page at any byte, including in a key or a signed zero.
    static int octet(ByteBuffer[] pages, long at) {
        return Byte.toUnsignedInt(pages[(int) (at >>> BYTE_SHIFT)].get((int) at & BYTE_MASK));
    }

    static int integer(ByteBuffer[] pages, long at) {
        int offset = (int) at & BYTE_MASK;
        if (offset <= PAGE_BYTES - Integer.BYTES) return pages[(int) (at >>> BYTE_SHIFT)].getInt(offset);
        return octet(pages, at) << 24 | octet(pages, at + 1) << 16 | octet(pages, at + 2) << 8 | octet(pages, at + 3);
    }

    static long wide(ByteBuffer[] pages, long at) {
        int offset = (int) at & BYTE_MASK;
        if (offset <= PAGE_BYTES - Long.BYTES) return pages[(int) (at >>> BYTE_SHIFT)].getLong(offset);
        return (long) integer(pages, at) << 32 | Integer.toUnsignedLong(integer(pages, at + Integer.BYTES));
    }

    private static Material material(ByteBuffer[] pages, long at) {
        return material(octet(pages, at));
    }

    static Material material(int code) { return code(code, MATERIALS, m -> m.code); }
    static WetKind wet(int code) { return code(code, WET_KINDS, w -> w.code); }

    private static final class Faces extends AbstractList<Face> implements RandomAccess {
        private final ByteBuffer[] pages;
        private final long start;
        private final int count, ceiling;

        Faces(ByteBuffer[] pages, long start, int count, int ceiling) {
            this.pages = pages;
            this.start = start;
            this.count = count;
            this.ceiling = ceiling;
        }

        @Override public int size() { return count; }

        @Override public Face get(int index) {
            long at = start + (long) Objects.checkIndex(index, count) * FACE_BYTES;
            return new Face(octet(pages, at), integer(pages, at + 10), integer(pages, at + 14),
                material(pages, at + 1), wide(pages, at + 2));
        }
    }

    private static final class Layers extends AbstractList<Layer> implements RandomAccess {
        private final ByteBuffer[] pages;
        private final long start;
        private final int count, ceiling;

        Layers(ByteBuffer[] pages, long start, int count, int ceiling) {
            this.pages = pages;
            this.start = start;
            this.count = count;
            this.ceiling = ceiling;
        }

        @Override public int size() { return count; }

        @Override public Layer get(int index) {
            long at = start + (long) Objects.checkIndex(index, count) * LAYER_BYTES;
            return new Layer(material(pages, at), wide(pages, at + 1), integer(pages, at + 9), integer(pages, at + 13));
        }
    }

    /** Only a pre-material table owned by a single synchronous publication can be spilled.
     * The lease owner keeps the dedicated reservation through a possible Q4 retry. */
    public interface MaterialLease extends Lease {
        default Segment materialSegment(long bytes) { return null; }
        /** The workers of the publication for whole groups of rows. Null leaves every row to the coordinator. */
        default RowParallel materialWorkers() { return null; }
        default boolean observeMaterial() { return false; }
    }

    /** Offsets in bytes from the first row. Coordinator. */
    public interface Segment {
        void write(long offset, ByteBuffer source);
        void read(long offset, ByteBuffer destination);
        /**
         * The same bytes for several workers at once, each with a range of its own. Called outside a batch: the room of the whole
         * segment is secured here, and no transfer asks the control. Null when only the coordinator may transfer.
         */
        default Segment shared() { return null; }
    }

    public record MaterialIo(long written, long read, long loads, long evictions, long contactHits, long contactLookups) {}

    public interface MaterialView {
        int currentRow();
        int pageEnd();
        MaterialIo io();
        void release(Lease lease);
    }

    /** Rows of a segment that are read, written and cached together. */
    static final int GROUP_SHIFT = 10, GROUP_ROWS = 1 << GROUP_SHIFT;
    static final int CACHE = 16;
    // The native interim row either has a section or is a dry material row with
    // at most two layers and eight faces. Only these bounded rows enter this path.
    static final int MAX_INPUT = COLUMN_BYTES + 2 * LAYER_BYTES + 8 * FACE_BYTES;
    /** A row with a section and no span. */
    static final int SECTION_ROW = COLUMN_BYTES + SECTION_BYTES;

    /** Rows in ascending order, each no wider than MAX_INPUT, that several workers can encode in groups of GROUP_ROWS. */
    interface GroupedRows {
        int size();
        /** Byte offset of every group and, behind the last one, the length of all rows. Not changed afterwards. */
        long[] positions();
        /** Any worker. Adds the rows of one group and returns the key of the last. */
        long encode(int group, Packer output);
    }

    /** The complete adaptive frame fits a signed int, so an encodable group never
     * needs a wide relative offset. Charge the outgoing directory at growth as well. */
    static long packedBound(int count, long body) {
        if (count == 0) return 0;
        long groups = Math.ceilDiv((long) count, PAGE_ROWS);
        return COLUMN_FIXED + 3 * references(Math.toIntExact(groups))
            + groups * Lease.array(4L * (PAGE_ROWS + 1)) + dataBound(body);
    }

    static long editLogBound(long body) {
        return 192 + dataBound(body);
    }

    private static long dataBound(long body) {
        long pages = Math.max(1, Math.ceilDiv(body, PAGE_BYTES));
        return Lease.array(16L * pages) + Lease.array(8L * pages)
            + (pages + 1) * (PAGE_VIEW + Lease.array(PAGE_BYTES));
    }

    static long runBound(int runs) {
        if (runs == 0) return 0;
        long pages = Math.ceilDiv((long) RUN_INTS * runs, Runs.PAGE);
        return 176 + Lease.array(8 * pages) + pages * Lease.array(4L * Runs.PAGE);
    }

    /** Sparse last-key directory. Addresses are logical byte positions in the unpadded segment. */
    public static long materialCacheBytes(int count) {
        if (count == 0) return 0;
        int groups = Math.ceilDiv(count, GROUP_ROWS);
        int slots = Math.min(CACHE, groups);
        long directory = references(groups) + references(groups + 1) + references(slots) + Lease.array(4L * groups);
        return 2048L + directory + slots * SegmentRows.Page.bytes();
    }

    /** Immutable. The directory keys are the last signed key in each index page. Neither a miss nor
     * a cardinal-height hit constructs a Column, and no published view retains the build lease. */
    static class Packed extends AbstractList<Column> implements RandomAccess, ColumnIndex, SurfaceMaterial.Lookup {
        private final ByteBuffer[] data;
        private final Object[] offsets;
        private final long[] bases, last;
        final long length, bytes;
        private final int count;
        /** The geometry writer or decoder already supplied the canonical surface descriptions. */
        final boolean geometryOnly;
        /** Where all rows lie, or null when nobody has looked. */
        final Extent extent;
        private final long coordinator = Thread.currentThread().threadId();
        private Column recent;

        Packed() {
            data = new ByteBuffer[0];
            offsets = new Object[0];
            bases = last = new long[0];
            length = bytes = count = 0;
            geometryOnly = false;
            extent = null;
        }

        Packed(int count, long length, long charge) { this(count, length, charge, null, false); }

        Packed(int count, long length, long charge, Extent extent, boolean geometryOnly) {
            this.geometryOnly = geometryOnly;
            this.extent = extent;
            this.count = count;
            this.length = length;
            this.bytes = charge;
            data = null;
            offsets = null;
            bases = last = null;
        }

        Packed(Packer builder, Extent extent, boolean geometryOnly) {
            data = builder.data;
            offsets = builder.offsets;
            bases = builder.bases;
            last = builder.last;
            length = builder.position;
            count = builder.size;
            this.extent = extent;
            this.geometryOnly = geometryOnly;
            bytes = builder.bytes;
        }

        @Override public int size() { return count; }

        private static long relative(Object page, int row) {
            if (page == null) return (long) row * COLUMN_BYTES;
            return page instanceof int[] narrow ? narrow[row] : ((long[]) page)[row];
        }

        long address(int index) {
            int page = Objects.checkIndex(index, count) >>> ROW_SHIFT;
            return bases[page] + relative(offsets[page], index & ROW_MASK);
        }

        /** The byte pages that hold a row in its canonical encoding, from its first byte to the one behind it.
         * They stay valid until another row is read. A logical table has none. */
        ByteBuffer[] bytes(int index) { return data; }
        long from(int index) { return address(index); }
        long to(int index) { return boundary(index + 1); }

        long key(int index) { return wide(data, address(index)); }
        @Override public int x(int index) { return BlockWindow.x(key(index)); }
        @Override public int z(int index) { return BlockWindow.z(key(index)); }
        @Override public boolean overridesPlacement(int index) {
            return (octet(data, address(index) + FLAGS_OFFSET) & (SECTION_ONLY | MATERIAL_ONLY)) == 0;
        }

        private long locate(long key, BlockSample sample) {
            if (sample != null) {
                int i = sample.nextExact;
                if (i >= 0 && i <= count) {
                    // An arbitrary hint, even from another product, is usable only
                    // on equality or inside a proven gap of this sorted table.
                    if (i < count) {
                        long at = address(i);
                        long next = wide(data, at);
                        if (key == next) {
                            sample.nextExact = i + 1;
                            return at;
                        }
                        if (key < next && (i == 0 || key(i - 1) < key)) return -1;
                    } else if (i == 0 || key(i - 1) < key) return -1;
                }
            }
            // The directory of a writer that got fewer rows than announced ends with unused groups.
            int groups = Math.ceilDiv(count, PAGE_ROWS), page = Arrays.binarySearch(last, 0, groups, key);
            if (page < 0) page = ~page;
            if (page == groups) {
                if (sample != null) sample.nextExact = count;
                return -1;
            }
            Object rows = offsets[page];
            long base = bases[page];
            int lo = 0, hi = Math.min(PAGE_ROWS, count - (page << ROW_SHIFT));
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                long at = base + relative(rows, mid), found = wide(data, at);
                if (found == key) {
                    if (sample != null) sample.nextExact = (page << ROW_SHIFT) + mid + 1;
                    return at;
                }
                if (found < key) lo = mid + 1;
                else hi = mid;
            }
            if (sample != null) sample.nextExact = (page << ROW_SHIFT) + lo;
            return -1;
        }

        @Override public Column at(int x, int z) {
            return at(x, z, null);
        }

        Column at(int x, int z, BlockSample sample) {
            // Native final verification reads the same position through the reader and
            // overlay in immediate succession and checks object identity. Only the assembling
            // coordinator touches this cursor; concurrent terrain readers cannot displace it.
            boolean owner = Thread.currentThread().threadId() == coordinator;
            if (owner && recent != null && recent.x() == x && recent.z() == z) return recent;
            long at = locate(BlockWindow.key(x, z), sample);
            if (at < 0) return null;
            // A tile can keep this single result after its reader lease ends.
            Column row = expand(data, at, true);
            if (owner) recent = row;
            return row;
        }

        @Override public int solidTop(int x, int z) {
            long at = locate(BlockWindow.key(x, z), null);
            return at < 0 ? NO_Y : integer(data, at + Long.BYTES);
        }

        @Override public Column get(int index) { return expand(data, address(index), false); }

        /** As get, for a caller that keeps the row beyond the table. */
        Column detached(int index) { return expand(data, address(index), true); }

        /** Whether PageMerge can build on these rows, which then stay as they are. */
        boolean mergeable() { return true; }

        /** Whether any number of threads can read rows and write ranges of them, in any order. */
        boolean addressable() { return true; }

        private static <T> List<T> snapshot(List<T> spans) {
            return switch (spans.size()) {
                case 0 -> List.of();
                case 1 -> List.of(spans.getFirst());
                case 2 -> List.of(spans.get(0), spans.get(1));
                default -> List.copyOf(spans);
            };
        }

        static Column expand(ByteBuffer[] data, long at, boolean detached) {
            long key = wide(data, at);
            int solid = integer(data, at + 8), flags = octet(data, at + FLAGS_OFFSET);
            int faces = integer(data, at + 39), layers = integer(data, at + 43);
            long start = at + COLUMN_BYTES;
            Section section = null;
            if ((flags & SECTION) != 0) {
                section = new Section(integer(data, start), integer(data, start + 4),
                    Double.longBitsToDouble(wide(data, start + 8)), Double.longBitsToDouble(wide(data, start + 16)));
                start += SECTION_BYTES;
            }
            List<Face> faceList = faces == 0 ? List.of() : new Faces(data, start, faces, solid);
            List<Layer> layerList = layers == 0 ? List.of() : new Layers(data, start + (long) faces * FACE_BYTES, layers, solid);
            return new Column(BlockWindow.x(key), BlockWindow.z(key), solid, integer(data, at + 12),
                wet(octet(data, at + 16)), material(data, at + 17),
                integer(data, at + 18), wide(data, at + 22), (flags & BARE_BED) != 0, wide(data, at + 30), section,
                detached ? snapshot(faceList) : faceList, detached ? snapshot(layerList) : layerList,
                (flags & SECTION_ONLY) != 0, (flags & MATERIAL_ONLY) != 0);
        }

        /** The canonical rows. An implementation without row addresses may write what the range then drops. */
        void write(DataOutputStream output, AdaptiveFacts.Range range) throws IOException {
            long first = range.first(length), last = range.last(length);
            range.skip(first);
            var rows = new RowStream(output);
            emitRange(rows, first, last);
            rows.flush();
            range.skip(length - last);
        }

        /** Canonical offset of a row, or the length of all rows for their number. */
        long boundary(int row) {
            return row == count ? length : address(row);
        }

        /** Whole rows in their canonical bytes. */
        void emit(RowStream out, int from, int to) throws IOException {
            if (from < to) emitRange(out, boundary(from), boundary(to));
        }

        /** One row in its canonical bytes, except that it overrides its placement. */
        void emitPlaced(RowStream out, int row) throws IOException {
            long at = address(row), flags = at + FLAGS_OFFSET;
            emitRange(out, at, flags);
            out.next(1).put((byte) (octet(data, flags) & ~(SECTION_ONLY | MATERIAL_ONLY)));
            emitRange(out, flags + 1, boundary(row + 1));
        }

        private void emitRange(RowStream out, long from, long end) throws IOException {
            while (from < end) {
                int offset = (int) from & BYTE_MASK;
                int n = (int) Math.min(end - from, PAGE_BYTES - offset);
                out.bytes(data[(int) (from >>> BYTE_SHIFT)].array(), offset, n);
                from += n;
            }
        }
    }

    static long rowBytes(int sectionBytes, int faces, int layers) {
        long spans = Math.addExact(Math.multiplyExact((long) faces, FACE_BYTES), Math.multiplyExact((long) layers, LAYER_BYTES));
        return Math.addExact(COLUMN_BYTES + (long) sectionBytes, spans);
    }

    static long references(int count) { return Lease.array(Math.multiplyExact(8L, count)); }

    /** Append-only backing for the mutable assembly table. Addresses are long byte offsets, valid
     * from zero. A detached result never pins the log or a retired directory after a replacement. */
    static final class EditLog implements AutoCloseable {
        private final Packer output;

        EditLog(Lease lease) { output = new Packer(lease); }

        long append(Column column) {
            long at = output.position;
            output.add(column);
            return at;
        }

        Column get(long address) {
            check(address);
            return Packed.expand(output.data, address, true);
        }

        /** The solidTopY of get(). */
        int solidTop(long address) {
            check(address);
            return integer(output.data, address + Long.BYTES);
        }

        private void check(long address) {
            if (output.closed) throw new IllegalStateException("closed exact block edit log");
            Objects.checkIndex(address, output.position);
        }

        /** Bytes of the row at this address. */
        long length(long address) {
            var data = output.data;
            int section = (octet(data, address + FLAGS_OFFSET) & SECTION) == 0 ? 0 : SECTION_BYTES;
            return rowBytes(section, integer(data, address + 39), integer(data, address + 43));
        }

        long bytes() { return output.bytes(); }
        @Override public void close() { output.close(); }
    }

    /** One ordered pass. Only the byte-page directory can move. The byte and row pages themselves
     * never move, except for a small first page if a short list has unusually large spans. */
    static final class Packer implements AutoCloseable {
        private final Lease lease;
        private final String part;
        private final int count;
        private final boolean implicitOffsets;
        private final Object[] offsets;
        private final long[] bases, last;
        private ByteBuffer[] data;
        private ByteBuffer current;
        private int cursor, size;
        private boolean wideInput;
        private long bytes, previous;
        long position;
        private boolean closed;

        // Edits use the same wire writer with an external, mutable index.
        private Packer(Lease lease) {
            this.lease = lease;
            implicitOffsets = false;
            part = "block-edits";
            count = 0;
            offsets = null;
            bases = last = null;
            long charge = Math.addExact(192L, references(1)); // EditLog and writer
            lease.reserveRequired(part, charge);
            data = new ByteBuffer[1];
            allocated(charge);
        }

        /** Rows without an index, into one page that is large enough for all of them. The caller accounts for the page. */
        Packer(ByteBuffer page) {
            lease = Lease.none();
            implicitOffsets = false;
            part = "";
            count = 0;
            offsets = null;
            bases = last = null;
            data = new ByteBuffer[] {page};
            current = page.clear();
        }

        Packer(int count, Lease lease, String part) {
            this(count, lease, part, false);
        }

        Packer(int count, Lease lease, String part, boolean implicitOffsets) {
            this.implicitOffsets = implicitOffsets;
            long minimum = Math.multiplyExact((long) count, COLUMN_BYTES);
            if (count < 0) {
                throw new IllegalArgumentException("invalid exact block column count");
            }
            this.count = count;
            this.lease = lease;
            this.part = part;
            int groups = Math.toIntExact(Math.ceilDiv((long) count, PAGE_ROWS));
            int pages = Math.toIntExact(Math.ceilDiv(minimum, PAGE_BYTES));
            long charge = count == 0 ? 0 : Math.addExact(COLUMN_FIXED,
                Math.addExact(Math.multiplyExact(3L, references(groups)), references(pages)));
            if (charge != 0) lease.reserveRequired(part, charge);
            offsets = new Object[groups];
            bases = new long[groups];
            last = new long[groups];
            data = new ByteBuffer[pages];
            if (charge != 0) allocated(charge);
        }

        long bytes() { return bytes; }

        private void allocated(long charge) {
            bytes = Math.addExact(bytes, charge);
            lease.allocated(part, charge);
        }

        private void retire(long charge) {
            bytes = Math.subtractExact(bytes, charge);
            lease.retire(part, charge);
        }

        private void extendDirectory() {
            int capacity = Math.toIntExact(Math.min(MAX_ARRAY, Math.multiplyExact(2L, data.length)));
            long charge = references(capacity), old = references(data.length);
            lease.reserveRequired(part, charge);
            data = Arrays.copyOf(data, capacity);
            allocated(charge);
            retire(old);
        }

        private int firstPageBytes() {
            return (int) Math.min(PAGE_BYTES, Math.multiplyExact(128L, count));
        }

        private void extend() {
            int page = Math.toIntExact(position >>> BYTE_SHIFT);
            if (page == data.length) extendDirectory();
            boolean grow = data[page] != null;
            int length = PAGE_BYTES;
            if (page == 0 && !grow) length = offsets == null ? 8192 : firstPageBytes();
            long charge = Math.addExact(PAGE_VIEW, Lease.array(length));
            long old = grow ? Math.addExact(PAGE_VIEW, Lease.array(current.capacity())) : 0;
            lease.reserveRequired(part, charge);
            current = data[page] = grow ? ByteBuffer.wrap(Arrays.copyOf(current.array(), length)) : ByteBuffer.allocate(length);
            allocated(charge);
            if (grow) retire(old);
            else cursor = 0;
        }

        void putByte(int value) {
            if (current == null || cursor == current.capacity()) extend();
            current.put(cursor++, (byte) value);
            position++;
        }

        void putInt(int value) {
            if (current != null && cursor <= current.capacity() - Integer.BYTES) {
                current.putInt(cursor, value);
                cursor += Integer.BYTES;
                position += Integer.BYTES;
            } else {
                putByte(value >>> 24);
                putByte(value >>> 16);
                putByte(value >>> 8);
                putByte(value);
            }
        }

        void putLong(long value) {
            if (current != null && cursor <= current.capacity() - Long.BYTES) {
                current.putLong(cursor, value);
                cursor += Long.BYTES;
                position += Long.BYTES;
            } else {
                putInt((int) (value >>> 32));
                putInt((int) value);
            }
        }

        private void index(long key, long end) {
            if (size >= count) throw new IllegalArgumentException("too many exact block columns");
            if (size != 0 && previous >= key) throw unordered();
            int group = size >>> ROW_SHIFT, row = size & ROW_MASK;
            if (row == 0) bases[group] = position;
            // Every synthetic placement has only the 47-byte header. If a wider row
            // ever occurs, materialize this group's offsets including its fixed prefix.
            if (offsets[group] == null) {
                if (implicitOffsets && end - position == COLUMN_BYTES) {
                    last[group] = previous = key;
                    size++;
                    return;
                }
                int length = 1 + Math.min(PAGE_ROWS, count - (size - row));
                long charge = Lease.array(Math.multiplyExact((long) Integer.BYTES, length));
                lease.reserveRequired(part, charge);
                int[] starts = new int[length];
                for (int i = 1; i <= row; i++) starts[i] = i * COLUMN_BYTES;
                offsets[group] = starts;
                allocated(charge);
            }
            // Entry zero is the page base. Each checked end is the start of the following row.
            long relative = Math.subtractExact(end, bases[group]);
            if (relative > Integer.MAX_VALUE && offsets[group] instanceof int[] narrow) {
                // An unusually wide group can cross the signed-int range. Keep every other group narrow.
                long charge = Lease.array(Math.multiplyExact(8L, narrow.length));
                lease.reserveRequired(part, charge);
                long[] wide = new long[narrow.length];
                for (int i = 0; i <= row; i++) wide[i] = narrow[i];
                offsets[group] = wide;
                allocated(charge);
                retire(Lease.array(Math.multiplyExact(4L, narrow.length)));
            }
            if (offsets[group] instanceof int[] narrow) narrow[row + 1] = Math.toIntExact(relative);
            else ((long[]) offsets[group])[row + 1] = relative;
            last[group] = previous = key;
            size++;
        }

        private long end(long length) {
            if (closed) throw new IllegalStateException("closed exact block writer");
            long end = Math.addExact(position, length);
            if (Math.ceilDiv(end, PAGE_BYTES) > MAX_ARRAY) {
                throw new IllegalArgumentException("exact block facts exceed the page directory");
            }
            return end;
        }

        private void start(long key, long length) {
            long end = end(length);
            if (offsets != null) {
                index(key, end);
                if (length > MAX_INPUT) wideInput = true;
            }
        }

        /** Adds a row whose canonical bytes lie at this position of the pages that finish(pages) hands over. */
        void inPlace(long key, long length) {
            start(key, length);
            position += length;
        }

        /** Where an added row begins. The offsets of a group stay as they are after its last row. */
        long address(int row) {
            return bases[row >>> ROW_SHIFT] + Packed.relative(offsets[row >>> ROW_SHIFT], row & ROW_MASK);
        }

        /** The table of the rows added by inPlace(), charged and laid out as if every row had been written here. */
        BlockFacts finish(ByteBuffer[] pages, Extent extent) {
            int used = Math.toIntExact(Math.ceilDiv(position, PAGE_BYTES));
            while (data.length < used) extendDirectory();
            for (int page = 0; page < used; page++) {
                boolean small = page == 0 && position <= firstPageBytes();
                int length = small ? firstPageBytes() : PAGE_BYTES;
                data[page] = pages[page].capacity() == length ? pages[page]
                    : ByteBuffer.wrap(Arrays.copyOf(pages[page].array(), length));
                allocated(Math.addExact(PAGE_VIEW, Lease.array(length)));
            }
            return finish(extent, false);
        }

        /** Adds rows of a described page without their bytes, which place() brings in later. The page has so many rows in all. */
        void reserve(SegmentRows.Page page, int from, int to, int pageRows) {
            end(page.end(to, pageRows) - page.starts[from]);
            for (int run; from < to; from += run) {
                int group = size >>> ROW_SHIFT, row = size & ROW_MASK, start = page.starts[from];
                run = Math.min(to - from, PAGE_ROWS - row);
                int length = page.end(from + run, pageRows) - start;
                index(page.key(from), position + page.end(from + 1, pageRows) - start);
                if (size + run - 1 > count) throw new IllegalArgumentException("too many exact block columns");
                // describe() has compared the keys inside a page.
                long base = position - bases[group] - start;
                if (offsets[group] instanceof int[] narrow && base + start + length <= Integer.MAX_VALUE) {
                    for (int i = 1; i < run; i++) narrow[row + i + 1] = (int) (base + page.end(from + i + 1, pageRows));
                    size += run - 1;
                    last[group] = previous = page.key(from + run - 1);
                } else {
                    for (int i = 1; i < run; i++) index(page.key(from + i), position + page.end(from + i + 1, pageRows) - start);
                }
                for (int left = length, n; left > 0; left -= n) {
                    if (current == null || cursor == current.capacity()) extend();
                    n = Math.min(left, current.capacity() - cursor);
                    cursor += n;
                    position += n;
                }
            }
        }

        /** Any worker, while no row is added. Brings in the bytes of reserved rows that follow each other. The first has this number. */
        void place(SegmentRows.Page page, int from, int to, int pageRows, int number) {
            int at = page.starts[from], end = page.end(to, pageRows);
            long target = bases[number >>> ROW_SHIFT] + Packed.relative(offsets[number >>> ROW_SHIFT], number & ROW_MASK);
            for (int n; at < end; at += n, target += n) {
                var output = data[(int) (target >>> BYTE_SHIFT)];
                int offset = (int) target & BYTE_MASK;
                n = Math.min(end - at, output.capacity() - offset);
                output.put(offset, page.body, at, n);
            }
        }

        // Publication merges a small set of resolved placements into an already dressed table.
        // Copy unchanged records in their original encoding, even across different byte pages.
        void copy(BlockFacts facts, int row) {
            Packed source = facts.columns;
            if (source instanceof SegmentRows || source instanceof LogicalRows) {
                add(source.get(row));
                return;
            }
            long from = source.address(row);
            long end = row + 1 == source.size() ? source.length : source.address(row + 1);
            start(wide(source.data, from), end - from);
            splice(source.data, from, end);
        }

        private void splice(ByteBuffer[] source, long from, long end) {
            while (from < end) {
                if (current == null || cursor == current.capacity()) extend();
                int at = (int) from & BYTE_MASK;
                int n = (int) Math.min(end - from, Math.min(PAGE_BYTES - at, current.capacity() - cursor));
                current.put(cursor, source[(int) (from >>> BYTE_SHIFT)], at, n);
                cursor += n;
                position += n;
                from += n;
            }
        }

        /** Adds SurfaceMaterial.description of a row that does not override its placement, from the row's own bytes. */
        void description(ByteBuffer[] pages, long from, long end) {
            int flags = octet(pages, from + FLAGS_OFFSET);
            if ((flags & SECTION_ONLY) == 0 || (flags & BARE_BED) != 0 || material(pages, from + 17) != Material.BASE) {
                start(wide(pages, from), end - from);
                splice(pages, from, end);
                return;
            }
            // The bed gets its one layer in place of any other. Position, water, section and faces stay.
            int solid = integer(pages, from + 8), faces = integer(pages, from + 39);
            long geometry = wide(pages, from + 30), body = from + COLUMN_BYTES;
            start(wide(pages, from), rowBytes(SECTION_BYTES, faces, 1));
            splice(pages, from, from + 17);
            putByte(Material.BED_GRAVEL.code);
            putInt(1);
            putLong(geometry);
            splice(pages, from + 30, from + 43);
            putInt(1);
            splice(pages, body, body + SECTION_BYTES + (long) faces * FACE_BYTES);
            span(Material.BED_GRAVEL, geometry, solid, solid);
        }

        void begin(Column column, int faces, int layers) {
            long key = column.key();
            Section section = column.section();
            start(key, rowBytes(section == null ? 0 : SECTION_BYTES, faces, layers));
            putLong(key);
            putInt(column.solidTopY());
            putInt(column.waterTopY());
            putByte(column.wet().code);
            putByte(column.material().code);
            putInt(column.materialDepth());
            putLong(column.materialSource());
            putLong(column.geometrySource());
            putByte((column.bareBedrock() ? BARE_BED : 0) | (section != null ? SECTION : 0)
                | (column.sectionOnly() ? SECTION_ONLY : 0) | (column.materialOnly() ? MATERIAL_ONLY : 0));
            putInt(faces);
            putInt(layers);
            if (section != null) {
                putInt(section.bankY());
                putInt(section.valleyFloorY());
                putLong(Double.doubleToLongBits(section.leftExtent()));
                putLong(Double.doubleToLongBits(section.rightExtent()));
            }
        }

        void span(Material material, long source, int bottom, int top) {
            putByte(material.code);
            putLong(source);
            putInt(bottom);
            putInt(top);
        }

        void add(Column column) {
            begin(column, column.faces().size(), column.layers().size());
            for (Face face : column.faces()) {
                putByte(face.side());
                span(face.material(), face.source(), face.bottomY(), face.topY());
            }
            for (Layer layer : column.layers()) span(layer.material(), layer.source(), layer.bottomY(), layer.topY());
        }

        // The material compiler has already resolved a disjoint ascending partition. Each exposed
        // side is exactly a suffix clipped to that side's first visible y, in cardinal order.
        void dressed(Column header, SurfaceMaterial.Layer[] ranked, int count, int[] cardinal) {
            int faces = 0;
            for (int ground : cardinal) {
                if (ground == NO_Y || ground >= header.solidTopY()) continue;
                for (int i = 0; i < count; i++) if (ranked[i].topY() > ground) faces = Math.incrementExact(faces);
            }
            begin(header, faces, count);
            for (int side = 0; side < cardinal.length; side++) {
                int ground = cardinal[side];
                if (ground == NO_Y || ground >= header.solidTopY()) continue;
                for (int i = 0; i < count; i++) {
                    var layer = ranked[i];
                    if (layer.topY() <= ground) continue;
                    putByte(side);
                    span(layer.material(), layer.source(), Math.max(ground + 1, layer.bottomY()), layer.topY());
                }
            }
            for (int i = 0; i < count; i++) {
                var layer = ranked[i];
                span(layer.material(), layer.source(), layer.bottomY(), layer.topY());
            }
        }

        BlockFacts finish() { return finish(null, false); }

        BlockFacts finish(Extent extent, boolean geometryOnly) {
            if (closed || size != count) throw new IllegalArgumentException("missing exact block columns");
            BlockFacts result = count == 0 ? EMPTY : new BlockFacts(new Packed(this, extent, geometryOnly), null, null);
            closed = true;
            return result;
        }

        /** The rows of a writer whose count was an upper limit. */
        Packed finishUpTo(boolean geometryOnly) {
            if (closed) throw new IllegalStateException("closed exact block writer");
            closed = true;
            return new Packed(this, null, geometryOnly);
        }

        @Override public void close() {
            if (!closed) {
                data = null;
                current = null;
                if (bytes != 0) retire(bytes);
                closed = true;
            }
        }
    }

    /** Non-contiguous representations share the public list, lookup and canonical writer contracts. */
    abstract static class LogicalRows extends Packed {
        private final long owner = Thread.currentThread().threadId();
        private Column previous;

        LogicalRows(int count, long length, long charge) { super(count, length, charge); }

        LogicalRows(int count, long length, long charge, Extent extent, boolean geometryOnly) {
            super(count, length, charge, extent, geometryOnly);
        }

        abstract Column find(int x, int z);
        @Override public abstract Column get(int index);
        @Override abstract long key(int index);
        @Override public abstract boolean overridesPlacement(int index);

        @Override Column detached(int index) { return get(index); }
        @Override boolean mergeable() { return false; }
        @Override boolean addressable() { return false; }

        /** The row with this key, or -1. */
        final int row(long key) {
            int lo = 0, hi = size();
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                long found = key(mid);
                if (found == key) return mid;
                if (found < key) lo = mid + 1;
                else hi = mid;
            }
            return -1;
        }

        @Override final Column at(int x, int z, BlockSample sample) {
            // Never reuse the packed array cursor in BlockSample for a different index layout.
            boolean local = owner == Thread.currentThread().threadId();
            if (local && previous != null && previous.x() == x && previous.z() == z) return previous;
            Column c = find(x, z);
            if (local) previous = c;
            return c;
        }

        @Override public final int solidTop(int x, int z) {
            Column c = at(x, z);
            return c == null ? NO_Y : c.solidTopY();
        }

        @Override void write(DataOutputStream out, AdaptiveFacts.Range range) throws IOException {
            for (Column row : this) writeCanonical(row, out);
        }
    }

    private static final class IndexedRows extends LogicalRows {
        final CompactColumnIndex index;

        IndexedRows(CompactColumnIndex index) {
            super(index.size(), index.canonicalBytes(), Math.addExact(COLUMN_FIXED, index.bytes()));
            this.index = index;
        }

        @Override long key(int i) { return MaterialSnapshot.columnOrder(index.x(i), index.z(i)); }
        @Override public boolean overridesPlacement(int i) { return index.overridesPlacement(i); }
        @Override public Column get(int i) { return index.get(i); }
        @Override Column find(int x, int z) { return index.column(x, z); }
    }

    /** Replace just the exact rows. Ownership and detached signed runs are separate from the page index. */
    public BlockFacts withCompactColumns(CompactColumnIndex index) {
        return index.isEmpty() ? ownershipOnly() : new BlockFacts(new IndexedRows(index), runs, runBounds);
    }

    // Same logical stream as Packer.begin/add, regardless of dictionary, page or chunk order.
    private static void writeCanonical(Column row, DataOutputStream out) throws IOException {
        out.writeLong(MaterialSnapshot.columnOrder(row.x(), row.z()));
        out.writeInt(row.solidTopY());
        out.writeInt(row.waterTopY());
        out.writeByte(row.wet().code);
        out.writeByte(row.material().code);
        out.writeInt(row.materialDepth());
        out.writeLong(row.materialSource());
        out.writeLong(row.geometrySource());
        var section = row.section();
        out.writeByte((row.bareBedrock() ? BARE_BED : 0) | (section != null ? SECTION : 0)
            | (row.sectionOnly() ? SECTION_ONLY : 0) | (row.materialOnly() ? MATERIAL_ONLY : 0));
        out.writeInt(row.faces().size());
        out.writeInt(row.layers().size());
        if (section != null) {
            out.writeInt(section.bankY());
            out.writeInt(section.valleyFloorY());
            out.writeLong(Double.doubleToRawLongBits(section.leftExtent()));
            out.writeLong(Double.doubleToRawLongBits(section.rightExtent()));
        }
        for (var face : row.faces()) {
            out.writeByte(face.side());
            writeSpan(out, face.material(), face.source(), face.bottomY(), face.topY());
        }
        for (var layer : row.layers()) writeSpan(out, layer.material(), layer.source(), layer.bottomY(), layer.topY());
    }

    private static void writeSpan(DataOutputStream out, Material material, long source, int bottom, int top) throws IOException {
        out.writeByte(material.code);
        out.writeLong(source);
        out.writeInt(bottom);
        out.writeInt(top);
    }

    /** The rows in their segment, or null when they are resident. */
    SegmentRows segmentRows() { return columns instanceof SegmentRows external ? external : null; }

    boolean canShareMaterial() {
        return !columns.isEmpty() && columns.mergeable();
    }

    final Packed columns;
    private final Runs runs;
    private final Bounds runBounds;

    private BlockFacts(List<Column> columns) {
        this(columns.isEmpty() ? new Packed() : sorted(columns, Lease.none(), "block-columns"), null, null);
    }

    private BlockFacts(Packed columns, Runs runs, Bounds runBounds) {
        this.columns = columns;
        this.runs = runs;
        this.runBounds = runBounds;
    }

    /** The same runs with these rows. */
    BlockFacts withRows(Packed rows) { return new BlockFacts(rows, runs, runBounds); }

    static BlockFacts fromOrdered(Iterable<Column> ordered, int count, Lease lease) {
        try (var output = new Packer(count, lease, "block-columns")) {
            for (Column column : ordered) output.add(column);
            if (count == 0 || !(lease instanceof MaterialLease owner) || output.wideInput) return output.finish();
            if (output.size != count) throw new IllegalArgumentException("missing exact block columns");
            Segment segment = owner.materialSegment(output.position);
            if (segment == null) return output.finish();

            // Build the sparse directory before dropping the resident buffers. Only the
            // canonical row bodies are external, without page padding or a second copy.
            long charge = materialCacheBytes(count);
            lease.reserveRequired("material-cache", charge);
            var view = new SegmentRows(new Packed(output, null, false), segment, charge, owner);
            lease.allocated("material-cache", charge);
            try {
                long at = 0;
                for (ByteBuffer page : output.data) {
                    if (at == output.position) break;
                    int size = (int) Math.min(page.capacity(), output.position - at);
                    segment.write(at, page.duplicate().limit(size));
                    at += size;
                }
                return new BlockFacts(view, null, null);
            } catch (RuntimeException | Error failed) {
                view.release(lease);
                throw failed;
            }
        }
    }

    /** The ordered rows as a resident table, whatever the lease offers. */
    static BlockFacts resident(Iterable<Column> ordered, int count, Lease lease) {
        try (var output = new Packer(count, lease, "block-columns")) {
            for (Column column : ordered) output.add(column);
            return output.finish();
        }
    }

    /** The ordered rows in their segment, written group by group without a resident table. The lease supplies the workers. */
    static BlockFacts fromGroups(GroupedRows rows, Segment segment, MaterialLease owner) {
        long[] positions = rows.positions();
        long charge = materialCacheBytes(rows.size());
        owner.reserveRequired("material-cache", charge);
        var view = new SegmentRows(rows.size(), positions, positions[positions.length - 1], segment, charge, owner);
        owner.allocated("material-cache", charge);
        try {
            view.fill(rows);
            return new BlockFacts(view, null, null);
        } catch (RuntimeException | Error failed) {
            view.release(owner);
            throw failed;
        }
    }

    public static BlockFacts of(List<Column> columns) {
        if (columns.isEmpty()) return EMPTY;
        return columns instanceof Packed packed ? new BlockFacts(packed, null, null) : new BlockFacts(columns);
    }

    public BlockFacts withColumns(List<Column> columns) {
        if (columns.isEmpty()) return ownershipOnly();
        if (columns == this.columns) return this;
        Packed packed = columns instanceof Packed existing ? existing : sorted(columns, Lease.none(), "block-columns");
        return new BlockFacts(packed, runs, runBounds);
    }

    static BlockFacts materialInput(List<Column> columns, Lease lease) {
        if (columns instanceof Packed) return of(columns);
        return new BlockFacts(sorted(columns, lease, "block-material-scratch"), null, null);
    }

    private static Packed sorted(List<Column> input, Lease lease, String part) {
        // Only the public, potentially unordered fallback needs a temporary permutation. The native
        // assembly and material passes always provide ordered rows or this class's own immutable view.
        if (input.size() > MAX_ARRAY) throw new IllegalArgumentException("too many columns to sort");
        try (var output = new Packer(input.size(), lease, part)) {
            long scratch = references(input.size());
            lease.reserveRequired(part, scratch);
            Column[] rows = input.toArray(new Column[input.size()]);
            lease.allocated(part, scratch);
            try {
                for (int root = rows.length / 2 - 1; root >= 0; root--) sift(rows, root, rows.length);
                for (int end = rows.length - 1; end > 0; end--) {
                    Column first = rows[0];
                    rows[0] = rows[end];
                    rows[end] = first;
                    sift(rows, 0, end);
                }
                for (Column row : rows) output.add(row);
                return output.finish().columns;
            } finally {
                lease.retire(part, scratch);
            }
        }
    }

    private static void sift(Column[] rows, int root, int end) {
        Column value = rows[root];
        while (root < end / 2) {
            int child = 2 * root + 1;
            if (child + 1 < end && rows[child + 1].key() > rows[child].key()) child++;
            if (value.key() >= rows[child].key()) break;
            rows[root] = rows[child];
            root = child;
        }
        rows[root] = value;
    }

    SurfaceMaterial.Lookup lookup() { return columns; }

    public BlockFacts ownershipOnly() {
        if (runBounds == null) return EMPTY;
        return columns.isEmpty() ? this : new BlockFacts(EMPTY.columns, runs, runBounds);
    }

    /** Triples of (z, inclusive x0, exclusive x1), sorted by signed z then x. Both producers retain
     * the same pages. A truncated input can allocate only a directory and the pages reached so far. */
    private static final class Runs {
        private static final int SHIFT = 14, PAGE = 1 << SHIFT, MASK = PAGE - 1;
        private final int[][] pages;
        private final int length;
        private long bytes;

        Runs(int count) {
            length = Math.multiplyExact(count, RUN_INTS);
            pages = new int[Math.toIntExact(Math.ceilDiv((long) length, PAGE))][];
            bytes = Math.addExact(112L, references(pages.length)); // Runs and Bounds
        }

        long bytes() { return bytes; }

        void put(int index, int value) {
            int page = index >>> SHIFT;
            if ((index & MASK) == 0) {
                int size = Math.min(PAGE, length - index);
                bytes = Math.addExact(bytes, Lease.array(Math.multiplyExact(4L, size)));
                pages[page] = new int[size];
            }
            pages[page][index & MASK] = value;
        }

        int get(int index) { return pages[index >>> SHIFT][index & MASK]; }

        void write(DataOutputStream output, AdaptiveFacts.Range range) throws IOException {
            long total = (long) Integer.BYTES * length;
            int first = (int) (range.first(total) / Integer.BYTES), last = (int) Math.ceilDiv(range.last(total), Integer.BYTES);
            range.skip((long) Integer.BYTES * first);
            for (int i = first; i < last; i++) output.writeInt(get(i));
            range.skip((long) Integer.BYTES * (length - last));
        }
    }

    @FunctionalInterface
    public interface RunSink { void add(int z, int x0, int x1); }

    /** Installs sorted, maximal spans without allocating an object per run or sharing a mutable input array. */
    public BlockFacts withUnattachedRuns(int count, Consumer<RunSink> source) {
        if (count < 1 || count > MAX_RUNS) throw new IllegalArgumentException("invalid unattached run count");
        var entries = new Runs(count);
        int[] next = {0};
        source.accept((z, x0, x1) -> {
            int at = next[0];
            if (at == entries.length) throw new IllegalArgumentException("too many unattached runs");
            entries.put(at, z);
            entries.put(at + 1, x0);
            entries.put(at + 2, x1);
            next[0] += RUN_INTS;
        });
        if (next[0] != entries.length) throw new IllegalArgumentException("missing unattached runs");
        return new BlockFacts(columns, entries, boundsOfRuns(entries));
    }

    private static Bounds boundsOfRuns(Runs entries) {
        int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE;
        for (int i = 0; i < entries.length; i += RUN_INTS) {
            int z = entries.get(i), x0 = entries.get(i + 1), x1 = entries.get(i + 2);
            if (z == Integer.MAX_VALUE || x0 >= x1 || i > 0 && (entries.get(i - RUN_INTS) > z
                    || entries.get(i - RUN_INTS) == z && entries.get(i - 1) >= x0)) {
                throw new IllegalArgumentException("empty, overlapping, adjacent or unordered unattached runs");
            }
            left = Math.min(left, x0);
            right = Math.max(right, x1);
        }
        return new Bounds(left, entries.get(0), right, entries.get(entries.length - RUN_INTS) + 1);
    }

    public List<Column> columns() {
        return columns;
    }

    public boolean isEmpty() {
        return columns.isEmpty() && runBounds == null;
    }

    /** Smallest half-open box enclosing all unattached runs, or null if there are none. */
    public Bounds unattachedBounds() { return runBounds; }

    int unattachedRunCount() { return runs == null ? 0 : runs.length / RUN_INTS; }

    boolean matchesUnattachedRun(int index, int z, int left, int right) {
        if (index < 0 || index >= unattachedRunCount()) return false;
        int at = index * RUN_INTS;
        return runs.get(at) == z && runs.get(at + 1) == left && runs.get(at + 2) == right;
    }

    public boolean unattachedAt(int x, int z) {
        if (runBounds == null || !runBounds.contains(x, z)) return false;
        int i = firstRun(x, z);
        return i < runs.length && runs.get(i) == z && runs.get(i + 1) <= x;
    }

    public boolean touchesUnattached(int x0, int z0, int x1, int z1) {
        if (runBounds == null || x0 >= x1 || z0 >= z1 || x1 <= runBounds.x0() || x0 >= runBounds.x1()
                || z1 <= runBounds.z0() || z0 >= runBounds.z1()) return false;
        for (int i = firstRun(x0, z0); i < runs.length && runs.get(i) < z1; i += RUN_INTS) {
            if (runs.get(i + 1) < x1 && runs.get(i + 2) > x0) return true;
        }
        return false;
    }

    private int firstRun(int x, int z) {
        int lo = 0, hi = runs.length / RUN_INTS;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1, i = mid * RUN_INTS;
            if (runs.get(i) < z || runs.get(i) == z && runs.get(i + 2) <= x) lo = mid + 1;
            else hi = mid;
        }
        return lo * RUN_INTS;
    }

    public Column column(int x, int z) {
        return columns.at(x, z);
    }

    Column column(int x, int z, BlockSample sample) {
        return columns instanceof SegmentRows ? columns.at(x, z) : columns.at(x, z, sample);
    }

    void requireCompatible(StoredForm.Header header) {
        if (columns.extent != null) {
            if (!inLattice(header, columns.extent)) throw outsideLattice();
        } else {
            for (int i = 0; i < columns.size(); i++) {
                long key = columns.key(i);
                requireInLattice(header, BlockWindow.x(key), BlockWindow.z(key));
            }
        }
        if (runBounds != null) {
            requireInLattice(header, runBounds.x0(), runBounds.z0());
            requireInLattice(header, runBounds.x1() - 1, runBounds.z1() - 1);
        }
    }

    private static void requireInLattice(StoredForm.Header header, int x, int z) {
        if (!inLattice(header, x, z)) throw outsideLattice();
    }

    private static IllegalArgumentException outsideLattice() {
        return new IllegalArgumentException("exact block facts lie outside the stored lattice");
    }

    private static boolean inLattice(StoredForm.Header header, int x, int z) {
        double u = (x - header.originX) / header.spacing, v = (z - header.originZ) / header.spacing;
        return 0 <= u && u < header.width && 0 <= v && v < header.height;
    }

    /** The lattice is a rectangle, so it holds every column of the box when it holds two opposite corners. */
    static boolean inLattice(StoredForm.Header header, Extent all) {
        return inLattice(header, all.minX(), all.minZ()) && inLattice(header, all.maxX(), all.maxZ());
    }

    /** Retained charge, including page tails and directories. Ownership-only views share the runs. */
    public long bytes() {
        if (runs == null) return columnBytes();
        return Math.addExact(columns.isEmpty() ? 64L : columnBytes(), runs.bytes());
    }

    long columnBytes() { return columns.bytes; }

    long encodedBytes() {
        long bytes = Math.addExact(Integer.BYTES, columns.length);
        return runs == null ? bytes : Math.addExact(bytes, Math.addExact(Integer.BYTES, Math.multiplyExact(4L, runs.length)));
    }

    /** Whether a range of the canonical bytes is found without the rows before it, by any number of threads. */
    boolean addressable() {
        return columns.addressable();
    }

    /** Writes the canonical section to the output of a range, which drops or skips what lies outside. */
    void write(DataOutputStream output, AdaptiveFacts.Range range) throws IOException {
        // Positive counts retain the legacy wire format. A complemented count introduces the trailing span section.
        output.writeInt(runBounds == null ? columns.size() : ~columns.size());
        if (range.reaches(columns.length)) columns.write(output, range);
        if (runBounds != null) {
            output.writeInt(runs.length / RUN_INTS);
            if (range.reaches((long) Integer.BYTES * runs.length)) runs.write(output, range);
        }
    }

    /** With the lattice of the landmass its rows are kept for lookups by position, with null in their canonical bytes. */
    static BlockFacts read(FactsInput input, StoredForm.Header lattice) throws IOException {
        return BlockSection.read(input, lattice);
    }

    /** These rows with the runs that lie behind them in a stored section, from their count to the end. */
    BlockFacts withStoredRuns(ByteBuffer[] data, long at, long end) {
        int count = integer(data, at);
        at += Integer.BYTES;
        if (count < 1 || count > MAX_RUNS || Math.multiplyExact((long) count, RUN_BYTES) != end - at) {
            throw new IllegalArgumentException("invalid unattached run section length");
        }
        var entries = new Runs(count);
        for (int i = 0; i < entries.length; i++) entries.put(i, integer(data, at + (long) Integer.BYTES * i));
        return new BlockFacts(columns, entries, boundsOfRuns(entries));
    }

    /** Bytes of the row at this address, from its header alone, which has to be there. */
    static long storedRowBytes(ByteBuffer[] data, long at) {
        int flags = octet(data, at + FLAGS_OFFSET), faces = integer(data, at + 39), layers = integer(data, at + 43);
        if (faces < 0 || layers < 0 || (flags & ~(BARE_BED | SECTION | SECTION_ONLY | MATERIAL_ONLY)) != 0) {
            throw invalidCounts();
        }
        return rowBytes((flags & SECTION) != 0 ? SECTION_BYTES : 0, faces, layers);
    }

    static IllegalArgumentException invalidCounts() {
        return new IllegalArgumentException("invalid exact block material counts or flags");
    }

    static IllegalArgumentException unordered() {
        return new IllegalArgumentException("duplicate or unordered exact block columns");
    }

    /** The row at this address, whose spans stay views of the bytes. Throws unless these are what a writer makes of a valid column. */
    static Column storedRow(ByteBuffer[] data, long at) {
        Column row = Packed.expand(data, at, false);
        Face previous = null;
        for (int i = 0, n = row.faces().size(); i < n; i++) {
            Face face = row.faces().get(i);
            checkFace(previous, face, row.solidTopY());
            previous = face;
        }
        int lastTop = NO_Y;
        for (int i = 0, n = row.layers().size(); i < n; i++) {
            Layer layer = row.layers().get(i);
            checkLayer(lastTop, layer, row.solidTopY());
            lastTop = layer.topY();
        }
        return row;
    }

    private static <T> T code(int found, T[] values, ToIntFunction<T> code) {
        if (found < values.length && code.applyAsInt(values[found]) == found) return values[found];
        for (T value : values) if (code.applyAsInt(value) == found) return value;
        throw new IllegalArgumentException("invalid exact block fact code " + found);
    }
}
