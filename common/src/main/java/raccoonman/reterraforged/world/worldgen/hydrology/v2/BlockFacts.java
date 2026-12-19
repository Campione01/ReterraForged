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
    private static final int BARE_BED = 1;
    private static final int SECTION = 1 << 1;
    private static final int SECTION_ONLY = 1 << 2;
    private static final int MATERIAL_ONLY = 1 << 3;
    private static final int COLUMN_BYTES = 3 * Long.BYTES + 5 * Integer.BYTES + 3 * Byte.BYTES;
    private static final int SECTION_BYTES = 2 * Integer.BYTES + 2 * Double.BYTES;
    private static final int FACE_BYTES = 2 * Byte.BYTES + 2 * Integer.BYTES + Long.BYTES;
    private static final int LAYER_BYTES = FACE_BYTES - Byte.BYTES;
    private static final int RUN_INTS = 3, RUN_BYTES = RUN_INTS * Integer.BYTES;
    private static final int MAX_RUNS = 1 << 24; // The native coverage run limit.
    private static final int MIN_RUN_SECTION_BYTES = Integer.BYTES + RUN_BYTES;
    static final int MIN_BYTES = Integer.BYTES + Math.min(COLUMN_BYTES, MIN_RUN_SECTION_BYTES);

    private static final int BYTE_SHIFT = 18, PAGE_BYTES = 1 << BYTE_SHIFT, BYTE_MASK = PAGE_BYTES - 1;
    private static final int ROW_SHIFT = 12, PAGE_ROWS = 1 << ROW_SHIFT, ROW_MASK = PAGE_ROWS - 1;
    private static final int FLAGS_OFFSET = COLUMN_BYTES - 2 * Integer.BYTES - 1;
    private static final int MAX_ARRAY = Integer.MAX_VALUE - 8;
    private static final long PAGE_VIEW = 96L; // HeapByteBuffer, big-endian with absolute access.
    // BlockFacts (64), list with an owner id and cursor (112), one decoded row (112),
    // section (48) and two lazy span views (2 x 64). All spans borrow the same byte pages.
    private static final long COLUMN_FIXED = 464L;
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
            if (section != null && wet == WetKind.RIVER && section.bankY() != NO_Y && waterTopY >= section.bankY()) {
                throw new IllegalArgumentException("exact water reaches its active bank");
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

        private long key() {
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

    // Canonical bytes may straddle a page at any byte, including in a key or a signed zero.
    private static int octet(ByteBuffer[] pages, long at) {
        return Byte.toUnsignedInt(pages[(int) (at >>> BYTE_SHIFT)].get((int) at & BYTE_MASK));
    }

    private static int integer(ByteBuffer[] pages, long at) {
        int offset = (int) at & BYTE_MASK;
        if (offset <= PAGE_BYTES - Integer.BYTES) return pages[(int) (at >>> BYTE_SHIFT)].getInt(offset);
        return octet(pages, at) << 24 | octet(pages, at + 1) << 16 | octet(pages, at + 2) << 8 | octet(pages, at + 3);
    }

    private static long wide(ByteBuffer[] pages, long at) {
        int offset = (int) at & BYTE_MASK;
        if (offset <= PAGE_BYTES - Long.BYTES) return pages[(int) (at >>> BYTE_SHIFT)].getLong(offset);
        return (long) integer(pages, at) << 32 | Integer.toUnsignedLong(integer(pages, at + Integer.BYTES));
    }

    private static Material material(ByteBuffer[] pages, long at) {
        return code(octet(pages, at), MATERIALS, m -> m.code);
    }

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
        default boolean observeMaterial() { return false; }
    }

    public interface Segment {
        void write(long offset, ByteBuffer source);
        void read(long offset, ByteBuffer destination);
    }

    public record MaterialIo(long written, long read, long loads, long evictions, long contactHits, long contactLookups) {}

    public interface MaterialView {
        int currentRow();
        int pageEnd();
        MaterialIo io();
        void release(Lease lease);
    }

    private static final int GROUP_SHIFT = 10, GROUP_ROWS = 1 << GROUP_SHIFT;
    private static final int CACHE = 16;
    // The native interim row either has a section or is a dry material row with
    // at most two layers and eight faces. Only these bounded rows enter this path.
    private static final int MAX_INPUT = COLUMN_BYTES + 2 * LAYER_BYTES + 8 * FACE_BYTES;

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
        long page = 96L + PAGE_VIEW + references(1) + Lease.array(4L * GROUP_ROWS) + Lease.array((long) MAX_INPUT * GROUP_ROWS);
        return 2048L + directory + slots * page;
    }

    private static final class CachedRows {
        final ByteBuffer body = ByteBuffer.allocate(MAX_INPUT * GROUP_ROWS);
        final ByteBuffer[] view = {body};
        final int[] starts = new int[GROUP_ROWS];
        int group = -1;
        long touched;

        void load(Segment source, int group, long from, long to, int count) {
            body.clear().limit(Math.toIntExact(to - from));
            source.read(from, body);
            int at = 0;
            for (int i = 0; i < count; i++) {
                starts[i] = at;
                int section = (body.get(at + FLAGS_OFFSET) & SECTION) == 0 ? 0 : SECTION_BYTES;
                at += Math.toIntExact(rowBytes(section, body.getInt(at + 39), body.getInt(at + 43)));
            }
            this.group = group;
        }
    }

    /** Independent of the resident result: no reference to the old table or its byte pages. */
    private static final class External extends Packed implements MaterialView {
        private final boolean metrics;
        private Segment source;
        private long[] positions, ends;
        private int[] slot;
        private CachedRows[] cache;
        private int used, current = -1;
        private long accesses, read, loads, evictions, contactHits, contactLookups;

        External(Packed input, Segment source, long charge, boolean metrics) {
            super(input.size(), input.length, charge);
            this.source = source;
            this.metrics = metrics;
            int groups = Math.ceilDiv(input.size(), GROUP_ROWS);
            positions = new long[groups + 1];
            ends = new long[groups];
            slot = new int[groups];
            Arrays.fill(slot, -1);
            cache = new CachedRows[Math.min(groups, CACHE)];
            for (int i = 0; i < cache.length; i++) cache[i] = new CachedRows();
            for (int i = 0; i < groups; i++) {
                int first = i << GROUP_SHIFT;
                int rows = Math.min(input.size() - first, GROUP_ROWS);
                positions[i] = input.address(first);
                ends[i] = input.key(first + rows - 1);
            }
            positions[groups] = input.length;
        }

        private CachedRows page(int group) {
            int index = slot[group];
            if (index < 0) {
                if (used < cache.length) index = used++;
                else {
                    index = 0;
                    for (int i = 1; i < used; i++) if (cache[i].touched < cache[index].touched) index = i;
                    slot[cache[index].group] = -1;
                    if (metrics) evictions++;
                }
                long start = positions[group], end = positions[group + 1];
                cache[index].load(source, group, start, end, Math.min(GROUP_ROWS, size() - (group << GROUP_SHIFT)));
                slot[group] = index;
                if (metrics) {
                    loads++;
                    read += end - start;
                }
            }
            var result = cache[index];
            result.touched = ++accesses;
            return result;
        }

        private CachedRows indexed(int i) {
            return page(Objects.checkIndex(i, size()) >>> GROUP_SHIFT);
        }

        private static int start(CachedRows p, int i) { return p.starts[i & (GROUP_ROWS - 1)]; }

        @Override long key(int i) {
            var p = indexed(i);
            return p.body.getLong(start(p, i));
        }

        @Override public boolean overridesPlacement(int i) {
            var p = indexed(i);
            return (p.body.get(start(p, i) + FLAGS_OFFSET) & (SECTION_ONLY | MATERIAL_ONLY)) == 0;
        }

        // Only row iteration advances the cursor. Cardinal lookups read solidTop directly.
        @Override public int currentRow() { return current; }
        @Override public int pageEnd() { return Math.min(size() - 1, current | (GROUP_ROWS - 1)) + 1; }

        @Override public Column get(int i) {
            var p = indexed(i);
            current = i;
            // An escaped row must not hold spans into an evictable byte buffer.
            return Packed.expand(p.view, start(p, i), true);
        }

        private int lookup(long key, boolean contact) {
            int group = Arrays.binarySearch(ends, key);
            if (group < 0) group = ~group;
            if (group == ends.length) return -1;
            if (contact && metrics) {
                contactLookups++;
                if (slot[group] >= 0) contactHits++;
            }
            var p = page(group);
            int first = group << GROUP_SHIFT;
            int lo = 0, hi = Math.min(GROUP_ROWS, size() - first);
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                long found = p.body.getLong(p.starts[mid]);
                if (found == key) return first + mid;
                if (found < key) lo = mid + 1;
                else hi = mid;
            }
            return -1;
        }

        @Override public int solidTop(int x, int z) {
            int i = lookup(BlockWindow.key(x, z), true);
            if (i < 0) return NO_Y;
            var p = cache[slot[i >>> GROUP_SHIFT]];
            return p.body.getInt(start(p, i) + Long.BYTES);
        }

        @Override public Column at(int x, int z) {
            int i = lookup(BlockWindow.key(x, z), false);
            return i < 0 ? null : get(i);
        }

        @Override void write(DataOutputStream output) throws IOException {
            for (int i = 0; i < ends.length; i++) {
                var p = page(i);
                output.write(p.body.array(), 0, p.body.limit());
            }
        }

        @Override public MaterialIo io() {
            return new MaterialIo(length, read, loads, evictions, contactHits, contactLookups);
        }

        @Override public void release(Lease lease) {
            if (source == null) return;
            source = null;
            cache = null;
            positions = ends = null;
            slot = null;
            lease.retire("material-cache", bytes);
        }
    }

    /** Immutable. The directory keys are the last signed key in each index page. Neither a miss nor
     * a cardinal-height hit constructs a Column, and no published view retains the build lease. */
    private static class Packed extends AbstractList<Column> implements RandomAccess, ColumnIndex, SurfaceMaterial.Lookup {
        private final ByteBuffer[] data;
        private final Object[] offsets;
        private final long[] bases, last;
        final long length, bytes;
        private final int count;
        private final long coordinator = Thread.currentThread().threadId();
        private Column recent;

        Packed() {
            data = new ByteBuffer[0];
            offsets = new Object[0];
            bases = last = new long[0];
            length = bytes = count = 0;
        }

        Packed(int count, long length, long charge) {
            this.count = count;
            this.length = length;
            this.bytes = charge;
            data = null;
            offsets = null;
            bases = last = null;
        }

        Packed(Packer builder) {
            data = builder.data;
            offsets = builder.offsets;
            bases = builder.bases;
            last = builder.last;
            length = builder.position;
            count = builder.size;
            bytes = builder.bytes;
        }

        @Override public int size() { return count; }

        private static long relative(Object page, int row) {
            return page instanceof int[] narrow ? narrow[row] : ((long[]) page)[row];
        }

        private long address(int index) {
            int page = Objects.checkIndex(index, count) >>> ROW_SHIFT;
            return bases[page] + relative(offsets[page], index & ROW_MASK);
        }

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
            int page = Arrays.binarySearch(last, key);
            if (page < 0) page = ~page;
            if (page == last.length) {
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

        private Column at(int x, int z, BlockSample sample) {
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

        private static <T> List<T> snapshot(List<T> spans) {
            return switch (spans.size()) {
                case 0 -> List.of();
                case 1 -> List.of(spans.getFirst());
                case 2 -> List.of(spans.get(0), spans.get(1));
                default -> List.copyOf(spans);
            };
        }

        private static Column expand(ByteBuffer[] data, long at, boolean detached) {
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
                code(octet(data, at + 16), WET_KINDS, w -> w.code), material(data, at + 17),
                integer(data, at + 18), wide(data, at + 22), (flags & BARE_BED) != 0, wide(data, at + 30), section,
                detached ? snapshot(faceList) : faceList, detached ? snapshot(layerList) : layerList,
                (flags & SECTION_ONLY) != 0, (flags & MATERIAL_ONLY) != 0);
        }

        void write(DataOutputStream output) throws IOException {
            long remaining = length;
            for (ByteBuffer page : data) {
                if (remaining == 0) break;
                int count = (int) Math.min(remaining, page.capacity());
                output.write(page.array(), 0, count);
                remaining -= count;
            }
        }
    }

    private static long rowBytes(int sectionBytes, int faces, int layers) {
        long spans = Math.addExact(Math.multiplyExact((long) faces, FACE_BYTES), Math.multiplyExact((long) layers, LAYER_BYTES));
        return Math.addExact(COLUMN_BYTES + (long) sectionBytes, spans);
    }

    private static long references(int count) { return Lease.array(Math.multiplyExact(8L, count)); }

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
            if (output.closed) throw new IllegalStateException("closed exact block edit log");
            Objects.checkIndex(address, output.position);
            return Packed.expand(output.data, address, true);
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
        private final Object[] offsets;
        private final long[] bases, last;
        private ByteBuffer[] data;
        private ByteBuffer current;
        private int cursor, size;
        private boolean wideInput;
        private long bytes, position, previous;
        private boolean closed;

        // Edits use the same wire writer with an external, mutable index.
        private Packer(Lease lease) {
            this.lease = lease;
            part = "block-edits";
            count = 0;
            offsets = null;
            bases = last = null;
            long charge = Math.addExact(192L, references(1)); // EditLog and writer
            lease.reserveRequired(part, charge);
            data = new ByteBuffer[1];
            allocated(charge);
        }

        Packer(int count, Lease lease, String part) {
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

        private void extend() {
            int page = Math.toIntExact(position >>> BYTE_SHIFT);
            if (page == data.length) {
                int capacity = Math.toIntExact(Math.min(MAX_ARRAY, Math.multiplyExact(2L, data.length)));
                long charge = references(capacity), old = references(data.length);
                lease.reserveRequired(part, charge);
                data = Arrays.copyOf(data, capacity);
                allocated(charge);
                retire(old);
            }
            boolean grow = data[page] != null;
            int length = PAGE_BYTES;
            if (page == 0 && !grow) length = offsets == null ? 8192 : (int) Math.min(PAGE_BYTES, Math.multiplyExact(128L, count));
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

        private void putInt(int value) {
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

        private void putLong(long value) {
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
            if (size != 0 && previous >= key) throw new IllegalArgumentException("duplicate or unordered exact block columns");
            int group = size >>> ROW_SHIFT, row = size & ROW_MASK;
            if (row == 0) {
                int length = Math.addExact(1, Math.min(PAGE_ROWS, count - size));
                long charge = Lease.array(Math.multiplyExact((long) Integer.BYTES, length));
                lease.reserveRequired(part, charge);
                offsets[group] = new int[length];
                allocated(charge);
                bases[group] = position;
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

        private void start(long key, long length) {
            if (closed) throw new IllegalStateException("closed exact block writer");
            long end = Math.addExact(position, length);
            if (Math.ceilDiv(end, PAGE_BYTES) > MAX_ARRAY) {
                throw new IllegalArgumentException("exact block facts exceed the page directory");
            }
            if (offsets != null) {
                index(key, end);
                if (length > MAX_INPUT) wideInput = true;
            }
        }

        // Publication merges a small set of resolved placements into an already dressed table.
        // Copy unchanged records in their original encoding, even across different byte pages.
        void copy(BlockFacts facts, int row) {
            Packed source = facts.columns;
            if (source instanceof External) {
                add(source.get(row));
                return;
            }
            long from = source.address(row);
            long end = row + 1 == source.size() ? source.length : source.address(row + 1);
            start(wide(source.data, from), end - from);
            while (from < end) {
                if (current == null || cursor == current.capacity()) extend();
                int at = (int) from & BYTE_MASK;
                int n = (int) Math.min(end - from, Math.min(PAGE_BYTES - at, current.capacity() - cursor));
                current.put(cursor, source.data[(int) (from >>> BYTE_SHIFT)], at, n);
                cursor += n;
                position += n;
                from += n;
            }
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

        BlockFacts finish() {
            if (closed || size != count) throw new IllegalArgumentException("missing exact block columns");
            BlockFacts result = count == 0 ? EMPTY : new BlockFacts(new Packed(this), null, null);
            closed = true;
            return result;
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

    private final Packed columns;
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
            var view = new External(new Packed(output), segment, charge, owner.observeMaterial());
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

        void write(DataOutputStream output) throws IOException {
            for (int[] page : pages) for (int entry : page) output.writeInt(entry);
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
        return columns instanceof External ? columns.at(x, z) : columns.at(x, z, sample);
    }

    void requireCompatible(StoredForm.Header header) {
        for (int i = 0; i < columns.size(); i++) {
            long key = columns.key(i);
            requireInLattice(header, BlockWindow.x(key), BlockWindow.z(key));
        }
        if (runBounds != null) {
            requireInLattice(header, runBounds.x0(), runBounds.z0());
            requireInLattice(header, runBounds.x1() - 1, runBounds.z1() - 1);
        }
    }

    private static void requireInLattice(StoredForm.Header header, int x, int z) {
        double u = (x - header.originX) / header.spacing, v = (z - header.originZ) / header.spacing;
        if (!(0 <= u && u < header.width && 0 <= v && v < header.height)) {
            throw new IllegalArgumentException("exact block facts lie outside the stored lattice");
        }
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

    void write(DataOutputStream output) throws IOException {
        // Positive counts retain the legacy wire format. A complemented count introduces the trailing span section.
        output.writeInt(runBounds == null ? columns.size() : ~columns.size());
        columns.write(output);
        if (runBounds != null) {
            output.writeInt(runs.length / RUN_INTS);
            runs.write(output);
        }
    }

    static BlockFacts read(FactsInput input) throws IOException {
        if (input.remaining() < Integer.BYTES) throw new IllegalArgumentException("truncated exact block facts");
        int tag = input.getInt(), count = tag < 0 ? ~tag : tag;
        int minimumTail = tag < 0 ? MIN_RUN_SECTION_BYTES : 0;
        if (tag == 0 || Math.addExact(Math.multiplyExact((long) count, COLUMN_BYTES), minimumTail) > input.remaining()) {
            throw new IllegalArgumentException("invalid exact block column count");
        }
        BlockFacts checked;
        try (var output = new Packer(count, Lease.none(), "block-columns")) {
            for (int i = 0; i < count; i++) {
                long tail = Math.addExact(Math.multiplyExact((long) count - i - 1, COLUMN_BYTES), minimumTail);
                readColumn(input, output, tail);
            }
            checked = output.finish();
        }
        if (tag > 0) return checked;
        int runCount = input.getInt();
        if (runCount < 1 || runCount > MAX_RUNS || Math.multiplyExact((long) runCount, RUN_BYTES) != input.remaining()) {
            throw new IllegalArgumentException("invalid unattached run section length");
        }
        var entries = new Runs(runCount);
        for (int i = 0; i < entries.length; i++) entries.put(i, input.getInt());
        return new BlockFacts(checked.columns, entries, boundsOfRuns(entries));
    }

    private static void readColumn(FactsInput input, Packer output, long tail) throws IOException {
        long key = input.getLong();
        int solid = input.getInt(), water = input.getInt();
        var wet = code(Byte.toUnsignedInt(input.get()), WET_KINDS, w -> w.code);
        var material = code(Byte.toUnsignedInt(input.get()), MATERIALS, m -> m.code);
        int depth = input.getInt();
        long materialSource = input.getLong(), geometrySource = input.getLong();
        int flags = input.get();
        int faceCount = input.getInt(), layerCount = input.getInt();
        int sectionBytes = (flags & SECTION) != 0 ? SECTION_BYTES : 0;
        if (faceCount < 0 || layerCount < 0 || (flags & ~(BARE_BED | SECTION | SECTION_ONLY | MATERIAL_ONLY)) != 0
            || Math.addExact(tail, rowBytes(sectionBytes, faceCount, layerCount) - COLUMN_BYTES) > input.remaining()) {
            throw new IllegalArgumentException("invalid exact block material counts or flags");
        }
        Section section = sectionBytes == 0 ? null : new Section(input.getInt(), input.getInt(), input.getDouble(), input.getDouble());
        var header = new Column(BlockWindow.x(key), BlockWindow.z(key), solid, water, wet, material, depth, materialSource,
            (flags & BARE_BED) != 0, geometrySource, section, List.of(), List.of(), (flags & SECTION_ONLY) != 0,
            (flags & MATERIAL_ONLY) != 0);
        output.begin(header, faceCount, layerCount);
        Face previous = null;
        for (int j = 0; j < faceCount; j++) {
            int side = input.get();
            var type = code(Byte.toUnsignedInt(input.get()), MATERIALS, m -> m.code);
            long source = input.getLong();
            var face = new Face(side, input.getInt(), input.getInt(), type, source);
            checkFace(previous, face, solid);
            output.putByte(side);
            output.span(type, source, face.bottomY(), face.topY());
            previous = face;
        }
        int lastTop = NO_Y;
        for (int j = 0; j < layerCount; j++) {
            var type = code(Byte.toUnsignedInt(input.get()), MATERIALS, m -> m.code);
            var layer = new Layer(type, input.getLong(), input.getInt(), input.getInt());
            checkLayer(lastTop, layer, solid);
            output.span(type, layer.source(), layer.bottomY(), layer.topY());
            lastTop = layer.topY();
        }
    }

    private static <T> T code(int found, T[] values, ToIntFunction<T> code) {
        if (found < values.length && code.applyAsInt(values[found]) == found) return values[found];
        for (T value : values) if (code.applyAsInt(value) == found) return value;
        throw new IllegalArgumentException("invalid exact block fact code " + found);
    }
}
