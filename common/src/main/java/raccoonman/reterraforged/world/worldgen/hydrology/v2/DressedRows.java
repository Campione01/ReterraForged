package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Layer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Packed;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Packer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Section;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.COLUMN_BYTES;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.FLAGS_OFFSET;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.LAYER_BYTES;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.PAGE_ROWS;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.ROW_MASK;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.ROW_SHIFT;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.SECTION;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.SECTION_ONLY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.SECTION_ROW;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.integer;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.octet;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.references;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.wide;

/**
 * The dressed rows of one publication. A surveyed bed without faces wears one layer that follows from its reach and its height, and
 * its section is that of its station. So it keeps only its place, its levels and the number of the station. All other rows keep
 * their canonical bytes in a table of their own. Immutable, read by any number of threads.
 */
final class DressedRows extends BlockFacts.LogicalRows {
    /** The canonical bytes of a dressed bed. */
    private final int bedBytes;
    /** A bed: its key in two halves, the solid and the water level, the number of its station. */
    private static final int BED_INTS = 5;
    /** A station: the geometry source, bank and valley floor as two halves, both extents as raw bits. */
    private static final int STATION_LONGS = 4;
    private static final int WORDS = PAGE_ROWS / Long.SIZE;

    private final Page[] pages;
    private final int[][] beds;
    private final long[][] stations;
    private final int bedCount;
    private final Packed others;

    /** Which rows of a page are beds, and how many of all beds lie before each word. */
    private static final class Page {
        final long[] beds = new long[WORDS];
        final int[] before = new int[WORDS];
        static long charge() { return 40 + Lease.array(8L * WORDS) + Lease.array(4L * WORDS); }
    }

    private DressedRows(Writer writer, Packed others) {
        super(writer.size, (long) writer.bedBytes * writer.bedCount + others.length, writer.bytes + others.bytes, null, others.geometryOnly);
        bedBytes = writer.bedBytes;
        pages = writer.pages;
        beds = writer.beds;
        stations = writer.stations;
        bedCount = writer.bedCount;
        this.others = others;
    }

    private static int bedsBefore(Page[] pages, int row) {
        var page = pages[row >>> ROW_SHIFT];
        int word = (row & ROW_MASK) >>> 6;
        return page.before[word] + Long.bitCount(page.beds[word] & (1L << row) - 1);
    }

    private int bedsBefore(int row) { return row == size() ? bedCount : bedsBefore(pages, row); }

    private boolean isBed(int row) { return (pages[row >>> ROW_SHIFT].beds[(row & ROW_MASK) >>> 6] >>> row & 1) != 0; }

    private static long key(int[] page, int at) { return (long) page[at] << 32 | Integer.toUnsignedLong(page[at + 1]); }

    @Override boolean mergeable() { return true; }
    @Override boolean addressable() { return true; }

    @Override long key(int index) {
        int before = bedsBefore(Objects.checkIndex(index, size()));
        return isBed(index) ? key(beds[before >>> ROW_SHIFT], (before & ROW_MASK) * BED_INTS) : others.key(index - before);
    }

    @Override public boolean overridesPlacement(int index) {
        return !isBed(Objects.checkIndex(index, size())) && others.overridesPlacement(index - bedsBefore(index));
    }

    @Override public Column get(int index) {
        int before = bedsBefore(Objects.checkIndex(index, size()));
        return isBed(index) ? bed(before) : others.get(index - before);
    }

    @Override Column detached(int index) {
        int before = bedsBefore(Objects.checkIndex(index, size()));
        return isBed(index) ? bed(before) : others.detached(index - before);
    }

    private Column bed(int number) {
        int[] page = beds[number >>> ROW_SHIFT];
        int at = (number & ROW_MASK) * BED_INTS, solid = page[at + 2], station = page[at + 4];
        long[] source = stations[station >>> ROW_SHIFT];
        int from = (station & ROW_MASK) * STATION_LONGS;
        long key = key(page, at), geometry = source[from], levels = source[from + 1];
        var section = new Section((int) (levels >>> 32), (int) levels, Double.longBitsToDouble(source[from + 2]),
            Double.longBitsToDouble(source[from + 3]));
        return new Column(BlockWindow.x(key), BlockWindow.z(key), solid, page[at + 3], WetKind.RIVER, Material.BED_GRAVEL, 1, geometry,
            false, geometry, section, List.of(), bedBytes == SECTION_ROW ? List.of()
                : List.of(new Layer(Material.BED_GRAVEL, geometry, solid, solid)), true);
    }

    /** Compare the station and the implied gravel layer without expanding a second copy of this bed. */
    boolean sameFields(int i, Column row, boolean promoted) {
        int number = bedsBefore(i);
        if (!isBed(i)) return StoredRowMatch.same(others, i - number, row, promoted);
        int[] page = beds[number >>> ROW_SHIFT];
        int at = (number & ROW_MASK) * BED_INTS, solid = page[at + 2], station = page[at + 4];
        long[] source = stations[station >>> ROW_SHIFT];
        int from = (station & ROW_MASK) * STATION_LONGS;
        long geometry = source[from];
        if (row.solidTopY() != solid || row.waterTopY() != page[at + 3] || row.wet() != WetKind.RIVER
            || row.material() != Material.BED_GRAVEL || row.materialDepth() != 1 || row.materialSource() != geometry
            || row.geometrySource() != geometry || row.bareBedrock() || row.sectionOnly() == promoted || row.materialOnly()
            || !row.faces().isEmpty() || row.section() == null
            || !StoredRowMatch.section(row.section(), source[from + 1], source[from + 2], source[from + 3])) return false;
        if (bedBytes == SECTION_ROW) return row.layers().isEmpty();
        if (row.layers().size() != 1) return false;
        Layer layer = row.layers().getFirst();
        return layer.material() == Material.BED_GRAVEL && layer.source() == geometry
            && layer.topY() == solid && layer.bottomY() == solid;
    }

    @Override Column find(int x, int z) {
        int row = row(BlockWindow.key(x, z));
        return row < 0 ? null : detached(row);
    }

    @Override long boundary(int row) {
        int before = bedsBefore(row);
        return (long) bedBytes * before + others.boundary(row - before);
    }

    @Override void emit(RowStream out, int from, int to) throws IOException {
        int number = bedsBefore(from);
        while (from < to) {
            long left = pages[from >>> ROW_SHIFT].beds[(from & ROW_MASK) >>> 6] >>> from;
            boolean bed = (left & 1) != 0;
            int run = Math.min(Math.min(to - from, Long.SIZE - (from & 63)), Long.numberOfTrailingZeros(bed ? ~left : left));
            if (bed) for (int end = number + run; number < end; number++) emitBed(out, number, SECTION | SECTION_ONLY);
            else others.emit(out, from - number, from - number + run);
            from += run;
        }
    }

    @Override void emitPlaced(RowStream out, int row) throws IOException {
        int before = bedsBefore(row);
        if (isBed(row)) emitBed(out, before, SECTION);
        else others.emitPlaced(out, row - before);
    }

    private void emitBed(RowStream stream, int number, int flags) throws IOException {
        int[] page = beds[number >>> ROW_SHIFT];
        int at = (number & ROW_MASK) * BED_INTS, solid = page[at + 2], station = page[at + 4];
        long[] source = stations[station >>> ROW_SHIFT];
        int from = (station & ROW_MASK) * STATION_LONGS;
        long geometry = source[from];
        var bytes = stream.next(bedBytes).putInt(page[at]).putInt(page[at + 1]).putInt(solid).putInt(page[at + 3])
            .put((byte) WetKind.RIVER.code).put((byte) Material.BED_GRAVEL.code).putInt(1).putLong(geometry)
            .putLong(geometry).put((byte) flags).putInt(0).putInt(bedBytes == SECTION_ROW ? 0 : 1)
            .putLong(source[from + 1]).putLong(source[from + 2]).putLong(source[from + 3]);
        if (bedBytes != SECTION_ROW) bytes.put((byte) Material.BED_GRAVEL.code).putLong(geometry).putInt(solid).putInt(solid);
    }

    private int words() { return Math.ceilDiv(size(), Long.SIZE); }

    private long offset(int word) { return boundary((int) Math.min(size(), (long) word * Long.SIZE)); }

    /** The last word that starts at or before a canonical offset. */
    private int wordAt(long offset) {
        int lo = 0, hi = words();
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (offset(mid) <= offset) lo = mid;
            else hi = mid;
        }
        return lo;
    }

    /** Whole words around the range, which drops what lies outside. */
    @Override void write(DataOutputStream out, AdaptiveFacts.Range range) throws IOException {
        int from = wordAt(range.first(length)), to = wordAt(range.last(length) - 1) + 1;
        range.skip(offset(from));
        var rows = new RowStream(out);
        emit(rows, from * Long.SIZE, (int) Math.min(size(), (long) to * Long.SIZE));
        rows.flush();
        range.skip(length - offset(to));
    }

    /** Whether description() of this row in its canonical bytes gives the bed that this table keeps by its numbers alone. */
    static boolean isBed(ByteBuffer[] rows, long at) {
        return octet(rows, at + FLAGS_OFFSET) == (SECTION | SECTION_ONLY) && octet(rows, at + 17) == Material.BASE.code
            && octet(rows, at + 16) == WetKind.RIVER.code && integer(rows, at + 39) == 0;
    }

    /** One ordered pass on the coordinator. Workers bring in the rows that were reserved for them. */
    static final class Writer implements AutoCloseable {
        private static final String PART = "block-material";
        private static final long FIXED = 256; // The writer and the table without their arrays.
        private static final int FIRST_SLOTS = 1024;

        private final Lease lease;
        private final int count;
        private final Packer others;
        private final Page[] pages;
        private final int[][] beds;
        private final long[][] stations;
        /** Numbers of the stations plus one, by their hash. At least every other slot is empty. */
        private int[] slots;
        private int size, bedCount, stationCount, recent;
        private long bytes, previous;
        private boolean closed;

        private final int bedBytes;

        Writer(int count, Lease lease) { this(count, lease, false); }

        Writer(int count, Lease lease, boolean geometry) {
            bedBytes = geometry ? SECTION_ROW : SECTION_ROW + LAYER_BYTES;
            this.lease = lease;
            this.count = count;
            others = new Packer(count, lease, PART, geometry);
            try {
                int groups = Math.ceilDiv(count, PAGE_ROWS);
                long charge = FIXED + 3 * references(groups) + Lease.array(4L * FIRST_SLOTS);
                lease.reserveRequired(PART, charge);
                pages = new Page[groups];
                beds = new int[groups][];
                stations = new long[groups][];
                slots = new int[FIRST_SLOTS];
                allocated(charge);
            } catch (RuntimeException | Error failure) {
                others.close();
                throw failure;
            }
        }

        private void allocated(long charge) {
            bytes += charge;
            lease.allocated(PART, charge);
        }

        private void retire(long charge) {
            bytes -= charge;
            lease.retire(PART, charge);
        }

        /** Counts the next rows, which stay within one word of the directory. The bits of that word name the beds among them. */
        private void next(long first, long last, int rows, long bits) {
            if (closed) throw new IllegalStateException("closed exact block writer");
            if (rows > count - size) throw new IllegalArgumentException("too many exact block columns");
            if (size != 0 && previous >= first) throw new IllegalArgumentException("duplicate or unordered exact block columns");
            int group = size >>> ROW_SHIFT;
            if ((size & ROW_MASK) == 0) {
                long charge = Page.charge();
                lease.reserveRequired(PART, charge);
                pages[group] = new Page();
                allocated(charge);
            }
            int word = (size & ROW_MASK) >>> 6;
            if ((size & 63) == 0) pages[group].before[word] = bedCount;
            pages[group].beds[word] |= bits;
            previous = last;
            size += rows;
        }

        /** Where the caller adds the one next row, which has this key and is no bed. */
        Packer other(long key) {
            next(key, key, 1, 0);
            return others;
        }

        void geometry(Column row) {
            long key = row.key();
            if (!row.sectionOnly()) {
                other(key).add(GeometryRows.project(row));
                return;
            }
            next(key, key, 1, 1L << size);
            int[] page = openBeds();
            int to = (bedCount++ & ROW_MASK) * BED_INTS;
            var s = row.section();
            page[to] = (int) (key >>> 32);
            page[to + 1] = (int) key;
            page[to + 2] = row.solidTopY();
            page[to + 3] = row.waterTopY();
            page[to + 4] = station(row.geometrySource(), RowShapes.pair(s.bankY(), s.valleyFloorY()),
                Double.doubleToRawLongBits(s.leftExtent()), Double.doubleToRawLongBits(s.rightExtent()));
        }

        /** Adds SurfaceMaterial.description of a row that does not override its placement. */
        void description(BlockFacts facts, int row) {
            Packed source = facts.columns;
            if (source instanceof BlockFacts.LogicalRows) {
                other(source.key(row)).add(SurfaceMaterial.description(source.get(row)));
                return;
            }
            var rows = source.bytes(row);
            long at = source.from(row), key = wide(rows, at);
            if (!isBed(rows, at)) {
                other(key).description(rows, at, source.to(row));
                return;
            }
            next(key, key, 1, 1L << size);
            int[] page = openBeds();
            int to = (bedCount++ & ROW_MASK) * BED_INTS;
            long section = at + COLUMN_BYTES;
            page[to] = (int) (key >>> 32);
            page[to + 1] = (int) key;
            page[to + 2] = integer(rows, at + 8);
            page[to + 3] = integer(rows, at + 12);
            page[to + 4] = station(wide(rows, at + 30), wide(rows, section), wide(rows, section + 8), wide(rows, section + 16));
        }

        /**
         * Adds rows of a described page without their bytes, which place() brings in later. The page has so many rows in all, and
         * each of them, also a placed one, is one row of this table.
         */
        void reserve(SegmentRows.Page page, int from, int to, int pageRows) {
            while (from < to) {
                int end = Math.min(to, (from | 63) + 1), rows = end - from;
                long beds = page.beds[from >>> 6] & -1L >>> Long.SIZE - rows << from;
                next(page.key(from), page.key(end - 1), rows, beds);
                while (from < end) {
                    long left = beds >>> from;
                    boolean bed = (left & 1) != 0;
                    int run = Math.min(end - from, Long.numberOfTrailingZeros(bed ? ~left : left));
                    if (bed) reserveBeds(page, from, run);
                    else others.reserve(page, from, from + run, pageRows);
                    from += run;
                }
            }
        }

        /** The stations get their numbers and the pages their room in the same order as in description(). */
        private void reserveBeds(SegmentRows.Page page, int from, int rows) {
            while (rows > 0) {
                openBeds();
                int run = Math.min(rows, PAGE_ROWS - (bedCount & ROW_MASK));
                for (long firsts = page.firsts[from >>> 6] >>> from & -1L >>> Long.SIZE - run; firsts != 0; firsts &= firsts - 1) {
                    int at = page.starts[from + Long.numberOfTrailingZeros(firsts)] + SegmentRows.Page.STATION;
                    page.stations[page.body.getInt(at - Integer.BYTES)] = station(page.body.getLong(at), page.body.getLong(at + 8),
                        page.body.getLong(at + 16), page.body.getLong(at + 24));
                }
                bedCount += run;
                from += run;
                rows -= run;
            }
        }

        /** Any worker, while no row is added. Brings in the reserved rows of a page whose first row has this number. */
        void place(SegmentRows.Page page, int firstRow, int pageRows) {
            var body = page.body;
            int number = bedsBefore(pages, firstRow);
            for (int i = 0; i < pageRows; i++) {
                int at = page.starts[i];
                if (at < 0) continue;
                if (page.isBed(i)) {
                    int[] target = beds[number >>> ROW_SHIFT];
                    int to = (number++ & ROW_MASK) * BED_INTS;
                    for (int k = 0; k < BED_INTS - 1; k++) target[to + k] = body.getInt(at + k * Integer.BYTES);
                    target[to + BED_INTS - 1] = page.stations[body.getInt(at + SegmentRows.Page.STATION - Integer.BYTES)];
                    continue;
                }
                int end = i + 1;
                while (end < pageRows && page.starts[end] >= 0 && !page.isBed(end)) end++;
                others.place(page, i, end, pageRows, firstRow + i - number);
                i = end - 1;
            }
        }

        /** The page of the next bed. */
        private int[] openBeds() {
            int group = bedCount >>> ROW_SHIFT;
            if (beds[group] == null) {
                int ints = BED_INTS * Math.min(PAGE_ROWS, count - bedCount);
                long charge = Lease.array((long) Integer.BYTES * ints);
                lease.reserveRequired(PART, charge);
                beds[group] = new int[ints];
                allocated(charge);
            }
            return beds[group];
        }

        /** The number of these measurements, which are those of a new station if they are not known yet. */
        private int station(long geometry, long levels, long left, long right) {
            if (stationCount != 0 && matches(recent, geometry, levels, left, right)) return recent;
            int slot = hash(geometry, levels, left, right) & slots.length - 1;
            for (; slots[slot] != 0; slot = slot + 1 & slots.length - 1) {
                if (matches(slots[slot] - 1, geometry, levels, left, right)) return recent = slots[slot] - 1;
            }
            int group = stationCount >>> ROW_SHIFT, at = (stationCount & ROW_MASK) * STATION_LONGS;
            if (at == 0) {
                int longs = STATION_LONGS * Math.min(PAGE_ROWS, count - stationCount);
                long charge = Lease.array((long) Long.BYTES * longs);
                lease.reserveRequired(PART, charge);
                stations[group] = new long[longs];
                allocated(charge);
            }
            long[] page = stations[group];
            page[at] = geometry;
            page[at + 1] = levels;
            page[at + 2] = left;
            page[at + 3] = right;
            slots[slot] = ++stationCount;
            if (2 * stationCount > slots.length) rehash();
            return recent = stationCount - 1;
        }

        private boolean matches(int station, long geometry, long levels, long left, long right) {
            long[] page = stations[station >>> ROW_SHIFT];
            int at = (station & ROW_MASK) * STATION_LONGS;
            return page[at] == geometry && page[at + 1] == levels && page[at + 2] == left && page[at + 3] == right;
        }

        private void rehash() {
            long charge = Lease.array(8L * slots.length), old = Lease.array(4L * slots.length);
            lease.reserveRequired(PART, charge);
            int[] wider = new int[2 * slots.length];
            allocated(charge);
            for (int station = 0; station < stationCount; station++) {
                long[] page = stations[station >>> ROW_SHIFT];
                int at = (station & ROW_MASK) * STATION_LONGS;
                int slot = hash(page[at], page[at + 1], page[at + 2], page[at + 3]) & wider.length - 1;
                while (wider[slot] != 0) slot = slot + 1 & wider.length - 1;
                wider[slot] = station + 1;
            }
            slots = wider;
            retire(old);
        }

        BlockFacts finish() {
            if (closed || size != count) throw new IllegalArgumentException("missing exact block columns");
            var rest = others.finishUpTo(bedBytes == SECTION_ROW);
            closed = true;
            // Nothing below can fail. A table without a bed needs no directory.
            retire(bedCount == 0 ? bytes : Lease.array(4L * slots.length));
            slots = null;
            return BlockFacts.of(bedCount == 0 ? rest : new DressedRows(this, rest));
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            others.close();
            retire(bytes);
        }
    }

    /** Of the measurements of a station. */
    static int hash(long geometry, long levels, long left, long right) {
        long mixed = ((geometry * 31 + levels) * 31 + left) * 31 + right;
        mixed = (mixed ^ mixed >>> 32) * 0x9e3779b97f4a7c15L;
        return (int) (mixed >>> 32);
    }
}
