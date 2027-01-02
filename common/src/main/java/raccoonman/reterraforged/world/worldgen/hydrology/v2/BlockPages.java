package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Extent;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Layer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Section;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/**
 * The rows of an open landmass, found by their position. A page holds 32 by 32 columns: a mask of those that have a row, for each row
 * as many bits of its bed, its water and its shape as the page needs, and every shape once. A shape is all the rest of a row, with
 * spans relative to the bed. Nothing is rounded, so a column is the one that was stored. Any number of threads look at once, without
 * a lock, a cache or a search. The canonical order of the rows is only there for a walk over all of them.
 */
final class BlockPages extends BlockFacts.LogicalRows {
    static final int SIDE_SHIFT = 5, SIDE = 1 << SIDE_SHIFT, SIDE_MASK = SIDE - 1, PAGE_ROWS = SIDE * SIDE;

    // A page in longs. Its narrow shapes, the places of its wide ones, its rows and the wide shapes follow the sources.
    private static final int MASK_LONGS = PAGE_ROWS / Long.SIZE;
    private static final int RANKS = MASK_LONGS, RANK_BITS = 16; // Rows in front of every long of the mask.
    private static final int LOWS = RANKS + MASK_LONGS * RANK_BITS / Long.SIZE; // The lowest bed, then the lowest water.
    private static final int SIZES = LOWS + 1, SOURCES = SIZES + 1;

    // The sizes of a page: the bits that a row spends on its shape, bed and water, and how much there is of the rest.
    private static final int BITS_MASK = 63, SOLID_BITS = 6, WATER_BITS = 12;
    private static final int COUNT_MASK = 4095, SOURCE_COUNT = 18, NARROW_COUNT = 30, WIDE_COUNT = 42;

    // A narrow shape: one long of fields and the two extents of its section. It has no faces and at most its surface layer.
    private static final int NARROW_LONGS = 3;
    private static final int WET_MASK = 7, MATERIAL = 3, MATERIAL_MASK = 15, FLAGS = 7, FLAGS_MASK = 15, LAYER = 11, DEPTH = 12, DEPTH_MASK = 63;
    private static final int GEOMETRY = 18, SOURCE = 29, SOURCE_MASK = 2047, BANK = 40, VALLEY = 52, LEVEL_MASK = 4095;
    /** A level is stored as its height above so many blocks below the lowest bed of the page, zero stands for NO_Y. */
    private static final int LEVEL_BIAS = 1024;

    /** The pages of 32 rows of z. */
    static final class Strip {
        final int number, rows;
        private final int west, words;
        /** Per 64 pages a mask of those that exist and how many are in front of it, the place of every page, the pages, one long of nothing. */
        final long[] data;

        Strip(int number, int rows, int west, int words, long[] data) {
            this.number = number;
            this.rows = rows;
            this.west = west;
            this.words = words;
            this.data = data;
        }

        /** Where the page with this x >> 5 begins, or -1. */
        int page(int column) {
            int at = column - west, word = at >> 6;
            if (at < 0 || word >= words) return -1;
            long mask = data[2 * word], own = 1L << at;
            return (mask & own) == 0 ? -1 : (int) data[2 * words + (int) data[2 * word + 1] + Long.bitCount(mask & own - 1)];
        }

        long bytes() { return bytes(data.length); }

        private static long bytes(long longs) { return 48 + Lease.array(Long.BYTES * longs); }
    }

    /** What a table of so many strips takes beside them. */
    static long tableBytes(int strips) {
        return BlockFacts.COLUMN_FIXED + Lease.array((long) Long.BYTES * strips) + Lease.array((long) Integer.BYTES * strips);
    }

    /** Rows of which one lies outside the lattice. Only their extent is asked for, by the check that refuses them. */
    private static final class Outside extends BlockFacts.LogicalRows {
        Outside(int count, long length, Extent extent, boolean geometryOnly) {
            super(count, length, BlockFacts.COLUMN_FIXED, extent, geometryOnly);
        }

        @Override Column find(int x, int z) { throw refused(); }
        @Override public Column get(int index) { throw refused(); }
        @Override long key(int index) { throw refused(); }
        @Override public boolean overridesPlacement(int index) { throw refused(); }

        private static IllegalStateException refused() { return new IllegalStateException("exact block facts outside the stored lattice are not read"); }
    }

    private final int north;
    private final Strip[] strips;
    private final int[] firsts; // Rows in front of every strip.

    private BlockPages(int count, long length, long charge, Extent extent, int north, Strip[] strips, int[] firsts, boolean geometryOnly) {
        super(count, length, charge, extent, geometryOnly);
        this.north = north;
        this.strips = strips;
        this.firsts = firsts;
    }

    /**
     * The table of these strips, which have ascending numbers and hold so many rows of so many canonical bytes in this box. Rows of which
     * one lies outside the lattice have no strips. They are left to the check of the facts, which refuses them.
     */
    static BlockFacts.Packed of(List<Strip> made, int count, long length, Extent extent, StoredForm.Header lattice, boolean geometryOnly) {
        if (!BlockFacts.inLattice(lattice, extent)) return new Outside(count, length, extent, geometryOnly);
        int north = extent.minZ() >> SIDE_SHIFT;
        var strips = new Strip[(extent.maxZ() >> SIDE_SHIFT) - north + 1];
        var firsts = new int[strips.length];
        long bytes = tableBytes(strips.length);
        for (Strip strip : made) {
            strips[strip.number - north] = strip;
            bytes += strip.bytes();
        }
        for (int i = 1; i < strips.length; i++) firsts[i] = firsts[i - 1] + (strips[i - 1] == null ? 0 : strips[i - 1].rows);
        return new BlockPages(count, length, bytes, extent, north, strips, firsts, geometryOnly);
    }

    // Occupied positions on an aligned page row, including the bank halo.
    // The caller masks off any unwanted bits beyond the eastern edge.
    long bankRow(int left, int z, int halo) {
        int line = (z >> SIDE_SHIFT) - north;
        if (line < 0 || line >= strips.length || strips[line] == null) return 0;
        Strip strip = strips[line];
        int page = left >> SIDE_SHIFT;
        return bits(strip, page - 1, z) >>> (SIDE - halo)
            | bits(strip, page, z) << halo
            | bits(strip, page + 1, z) << (SIDE + halo);
    }

    private static long bits(Strip strip, int page, int z) {
        int at = strip.page(page);
        if (at < 0) return 0;
        long pair = strip.data[at + ((z & SIDE_MASK) >>> 1)];
        return (pair >>> ((z & 1) * SIDE)) & 0xffffffffL;
    }

    /** The mask stores two consecutive 32-bit lines per word. Any row can conservatively signal water. */
    boolean anyInBox(int x0, int z0, int x1, int z1) {
        int first = x0 >> SIDE_SHIFT, last = x1 >> SIDE_SHIFT;
        int top = Math.max(north, z0 >> SIDE_SHIFT), bottom = Math.min(north + strips.length - 1, z1 >> SIDE_SHIFT);
        for (int sz = top; sz <= bottom; sz++) {
            Strip strip = strips[sz - north];
            if (strip == null) continue;
            int start = Math.max(0, z0 - (sz << SIDE_SHIFT)), end = Math.min(SIDE_MASK, z1 - (sz << SIDE_SHIFT));
            int west = Math.max(first, strip.west), east = Math.min(last, strip.west + (strip.words << 6) - 1);
            for (int sx = west; sx <= east; sx++) {
                int page = strip.page(sx);
                if (page < 0) continue;
                int mask = sx == first ? -1 << (x0 & SIDE_MASK) : -1;
                if (sx == last) mask &= -1 >>> (SIDE_MASK - (x1 & SIDE_MASK));
                for (int line = start; line <= end; line++) {
                    int bits = (int) (strip.data[page + (line >>> 1)] >>> ((line & 1) * SIDE));
                    if ((bits & mask) != 0) return true;
                }
            }
        }
        return false;
    }

    @Override Column find(int x, int z) {
        return find(x, z, null);
    }

    // The bank patch asks only for the survey mark. Keep these scalars in
    // its scratch instead of constructing a Column and its Section per face.
    static final class Contact {
        WetKind wet;
        Round6Contracts.Material material;
        long geometry;
        boolean section;
        int top;

        void read(BlockFacts facts, int x, int z) {
            wet = null;
            Column row = facts.columns instanceof BlockPages pages ? pages.find(x, z, this) : facts.column(x, z);
            if (row != null && row.overridesPlacement()) {
                wet = row.wet();
                top = row.waterTopY();
                material = row.material();
                section = row.section() != null;
                geometry = row.geometrySource();
            }
        }
    }

    private Column find(int x, int z, Contact contact) {
        int line = (z >> SIDE_SHIFT) - north;
        if (line < 0 || line >= strips.length) return null;
        Strip strip = strips[line];
        if (strip == null) return null;
        int page = strip.page(x >> SIDE_SHIFT);
        if (page < 0) return null;
        int place = place(x, z), word = place >>> 6;
        long[] data = strip.data;
        long mask = data[page + word], own = 1L << place;
        return (mask & own) == 0 ? null : column(data, page, rank(data, page, word) + Long.bitCount(mask & own - 1), x, z, contact);
    }

    /** The bit of a column in the mask of its page. The rows of a page have the same order, which is the canonical one. */
    private static int place(int x, int z) { return (z & SIDE_MASK) << SIDE_SHIFT | x & SIDE_MASK; }

    private static int rank(long[] data, int page, int word) {
        return (int) (data[page + RANKS + (word >>> 2)] >>> (word & 3) * RANK_BITS) & (1 << RANK_BITS) - 1;
    }

    /** At most 32 bits from this one on. The long behind the last page lets a row without bits stand at the end. */
    private static int field(long[] data, long at, int bits) {
        int word = (int) (at >>> 6), shift = (int) at & 63;
        long value = data[word] >>> shift;
        if (shift + bits > Long.SIZE) value |= data[word + 1] << Long.SIZE - shift;
        return (int) (value & (1L << bits) - 1);
    }

    private static Column column(long[] data, int page, int row, int x, int z, Contact contact) {
        long lows = data[page + LOWS], sizes = data[page + SIZES];
        int low = (int) (lows >>> 32), narrow = (int) (sizes >>> NARROW_COUNT) & COUNT_MASK;
        int shapeBits = (int) sizes & BITS_MASK, solidBits = (int) (sizes >>> SOLID_BITS) & BITS_MASK, waterBits = (int) (sizes >>> WATER_BITS) & BITS_MASK;
        int shapes = page + SOURCES + ((int) (sizes >>> SOURCE_COUNT) & COUNT_MASK), wide = shapes + NARROW_LONGS * narrow;
        long at = ((long) wide + ((int) (sizes >>> WIDE_COUNT) & COUNT_MASK)) * Long.SIZE + (long) row * (shapeBits + solidBits + waterBits);
        int shape = field(data, at, shapeBits), solid = low + field(data, at + shapeBits, solidBits);
        int water = (int) lows + field(data, at + shapeBits + solidBits, waterBits);
        if (contact != null && shape < narrow) {
            long bits = data[shapes + NARROW_LONGS * shape];
            int flags = (int) (bits >>> FLAGS) & FLAGS_MASK;
            if ((flags & (BlockFacts.SECTION_ONLY | BlockFacts.MATERIAL_ONLY)) == 0) {
                contact.wet = BlockFacts.wet((int) bits & WET_MASK);
                contact.top = contact.wet == WetKind.DRY ? NO_Y : water;
                contact.material = BlockFacts.material((int) (bits >>> MATERIAL) & MATERIAL_MASK);
                contact.section = (flags & BlockFacts.SECTION) != 0;
                contact.geometry = data[page + SOURCES + ((int) (bits >>> GEOMETRY) & SOURCE_MASK)];
            }
            return null;
        }
        return shape < narrow ? narrow(data, shapes + NARROW_LONGS * shape, page + SOURCES, low, x, z, solid, water)
            : RowShapes.column(data, page + (int) data[wide + shape - narrow], x, z, solid, water);
    }

    private static Column narrow(long[] data, int at, int sources, int low, int x, int z, int solid, int water) {
        long shape = data[at];
        var material = BlockFacts.material((int) (shape >>> MATERIAL) & MATERIAL_MASK);
        int flags = (int) (shape >>> FLAGS) & FLAGS_MASK, depth = (int) (shape >>> DEPTH) & DEPTH_MASK;
        long source = data[sources + ((int) (shape >>> SOURCE) & SOURCE_MASK)];
        Section section = (flags & BlockFacts.SECTION) == 0 ? null : new Section(level(shape >>> BANK, low), level(shape >>> VALLEY, low),
            Double.longBitsToDouble(data[at + 1]), Double.longBitsToDouble(data[at + 2]));
        List<Layer> layers = (shape >>> LAYER & 1) == 0 ? List.of() : List.of(new Layer(material, source, solid - depth + 1, solid));
        var wet = BlockFacts.wet((int) shape & WET_MASK);
        return new Column(x, z, solid, wet == WetKind.DRY ? NO_Y : water, wet, material, depth, source, (flags & BlockFacts.BARE_BED) != 0,
            data[sources + ((int) (shape >>> GEOMETRY) & SOURCE_MASK)], section, List.of(), layers,
            (flags & BlockFacts.SECTION_ONLY) != 0, (flags & BlockFacts.MATERIAL_ONLY) != 0);
    }

    private static int level(long stored, int low) {
        int above = (int) stored & LEVEL_MASK;
        return above == 0 ? NO_Y : low - LEVEL_BIAS + above;
    }

    // The canonical order runs through all pages of a strip for every z, so one row by its number costs a walk through its strip.
    @Override public Column get(int index) {
        Objects.checkIndex(index, size());
        int strip = Arrays.binarySearch(firsts, index);
        if (strip < 0) strip = -strip - 2;
        while (strips[strip] == null || firsts[strip] + strips[strip].rows <= index) strip++;
        var walk = new Walk(strip);
        walk.skip(index - firsts[strip]);
        return walk.next();
    }

    @Override long key(int index) { return get(index).key(); }
    @Override public boolean overridesPlacement(int index) { return get(index).overridesPlacement(); }
    @Override public Iterator<Column> iterator() { return new Walk(0); }

    /** All rows from a strip on in canonical order. */
    private final class Walk implements Iterator<Column> {
        private int strip, line, slot, columns, left;
        private int[] west, pages; // The x >> 5 and the place of every page of the strip.

        Walk(int strip) {
            this.strip = strip - 1;
            left = size() - firsts[strip];
            line = SIDE;
            west = new int[0];
        }

        @Override public boolean hasNext() { return left > 0; }

        /** Goes to the next line of a page that has a column. */
        private void advance() {
            while (columns == 0) {
                if (++slot >= west.length) {
                    slot = 0;
                    if (++line >= SIDE) enter();
                }
                columns = (int) (strips[strip].data[pages[slot] + (line >>> 1)] >>> (line & 1) * SIDE);
            }
        }

        private void enter() {
            do strip++; while (strips[strip] == null);
            line = 0;
            Strip here = strips[strip];
            int count = 0;
            for (int word = 0; word < here.words; word++) count += Long.bitCount(here.data[2 * word]);
            west = new int[count];
            pages = new int[count];
            for (int word = 0, i = 0; word < here.words; word++) {
                for (long mask = here.data[2 * word]; mask != 0; mask &= mask - 1, i++) {
                    west[i] = here.west + 64 * word + Long.numberOfTrailingZeros(mask);
                    pages[i] = (int) here.data[2 * here.words + i];
                }
            }
        }

        void skip(int rows) {
            left -= rows;
            for (advance(); rows >= Integer.bitCount(columns); advance()) {
                rows -= Integer.bitCount(columns);
                columns = 0;
            }
            for (; rows > 0; rows--) columns &= columns - 1;
        }

        @Override public Column next() {
            if (left == 0) throw new NoSuchElementException();
            advance();
            left--;
            int x = west[slot] << SIDE_SHIFT | Integer.numberOfTrailingZeros(columns), z = strips[strip].number << SIDE_SHIFT | line;
            columns &= columns - 1;
            return find(x, z);
        }
    }

    /**
     * Makes the pages of a stored section while it arrives. A batch is a step made of whole strips. Whoever checks its rows also puts
     * them into pages, and the stored bytes are let go behind it.
     */
    static final class Builder implements BlockSection.Rows {
        private final StoredForm.Header lattice;
        private final StoredPages bytes;
        private final int count;
        private final long[] starts; // Of every batch, and behind the last one.
        private final int[] rows;
        private final Strip[][] made;
        private final ConcurrentLinkedQueue<Encoder> encoders = new ConcurrentLinkedQueue<>();
        private int batches, added, open;
        private long position, previous;

        /** The bytes let their pages go. A row outside the lattice is left to the check of the facts, which refuses it. */
        Builder(int count, StoredPages bytes, StoredForm.Header lattice) {
            this.count = count;
            this.bytes = bytes;
            this.lattice = lattice;
            made = new Strip[count / STEP_ROWS + 1][];
            starts = new long[made.length + 1];
            rows = new int[made.length + 1];
        }

        @Override public long position() { return position; }

        @Override public void add(long key, long length) {
            if (added != 0 && previous >= key) throw BlockFacts.unordered();
            int strip = BlockWindow.z(key) >> SIDE_SHIFT;
            if (strip != open && added - rows[batches] >= STEP_ROWS) close();
            open = strip;
            previous = key;
            position += length;
            if (++added == count) close();
        }

        private void close() {
            bytes.handOver(starts[batches], position);
            batches++;
            starts[batches] = position;
            rows[batches] = added;
        }

        @Override public int ready() { return batches; }
        @Override public int stepBatches() { return 1; }

        @Override public Extent check(int batch) {
            Encoder free = encoders.poll(), encoder = free == null ? new Encoder() : free;
            var strips = new ArrayList<Strip>(1);
            var last = new int[] {-1}; // The shape of the row before this one.
            Extent extent = BlockSection.checkRows(bytes.pages, starts[batch], rows[batch + 1] - rows[batch], row -> {
                if (encoder.holdsOther(row.z() >> SIDE_SHIFT)) {
                    strips.add(encoder.strip(lattice));
                    last[0] = -1;
                }
                last[0] = encoder.shapes.number(row, last[0]);
                encoder.add(row.x(), row.z(), row.solidTopY(), row.waterTopY(), last[0]);
            });
            strips.add(encoder.strip(lattice));
            made[batch] = strips.toArray(Strip[]::new);
            encoders.add(encoder);
            bytes.release(starts[batch], starts[batch + 1]);
            return extent;
        }

        @Override public BlockFacts finish(Extent extent) {
            if (added != count) throw new IllegalArgumentException("missing exact block columns");
            if (count == 0) return BlockFacts.EMPTY;
            var strips = new ArrayList<Strip>();
            // One strip is null when a row of it lies outside the lattice.
            for (int batch = 0; batch < batches; batch++) strips.addAll(Arrays.asList(made[batch]));
            return BlockFacts.of(BlockPages.of(strips, count, position, extent, lattice, false));
        }
    }

    /**
     * How one page after the other holds its rows: so many bits for each as its levels and shapes need, and which of the shapes are narrow.
     * It keeps its arrays for the next one.
     */
    private static final class Layout {
        private static final int FIRST_NUMBERS = 256;
        static final long BYTES = 96 + 2 * Lease.array((long) Integer.BYTES * FIRST_NUMBERS) + Lease.array((long) Long.BYTES * NARROW_LONGS * PAGE_ROWS)
            + Lease.array(2L * Long.BYTES * PAGE_ROWS) + Lease.array((long) Integer.BYTES * PAGE_ROWS);
        private final RowShapes shapes;
        private int rows, low, high, lowWater, highWater;

        // The numbers of the shapes and the sources in the page. A shape has one when its mark is that of the page.
        private int[] numbers = new int[FIRST_NUMBERS], marks = new int[FIRST_NUMBERS];
        private int mark, narrowCount, wideCount, sourceCount, wideLongs;
        private final long[] narrow = new long[NARROW_LONGS * PAGE_ROWS], sources = new long[2 * PAGE_ROWS];
        private final int[] wide = new int[PAGE_ROWS];

        Layout(RowShapes shapes) { this.shapes = shapes; }

        /** Begins a page. All its shapes are known by now. */
        void begin() {
            rows = narrowCount = wideCount = sourceCount = wideLongs = 0;
            low = lowWater = Integer.MAX_VALUE;
            high = highWater = Integer.MIN_VALUE;
            mark++;
            if (marks.length < shapes.count) {
                marks = new int[shapes.starts.length];
                numbers = new int[shapes.starts.length];
            }
        }

        /** Takes the levels of a row. All rows of the page come before the first of its shapes. */
        void row(int solid, int water) {
            rows++;
            low = Math.min(low, solid);
            high = Math.max(high, solid);
            if (water == NO_Y) return;
            lowWater = Math.min(lowWater, water);
            highWater = Math.max(highWater, water);
        }

        /** Takes a shape that a row of the page has. */
        void shape(int shape) {
            if (marks[shape] == mark) return;
            marks[shape] = mark;
            int start = shapes.starts[shape];
            if (narrow(start)) {
                numbers[shape] = narrowCount++;
            } else {
                numbers[shape] = ~wideCount;
                wide[wideCount++] = shape;
                wideLongs += shapes.starts[shape + 1] - start;
            }
        }

        int lowestWater() { return lowWater > highWater ? 0 : lowWater; }
        int shapeBits() { return bits(narrowCount + wideCount - 1); }
        int solidBits() { return bits((long) high - low); }
        int waterBits() { return lowWater > highWater ? 0 : bits((long) highWater - lowWater); }

        private static int bits(long largest) { return Long.SIZE - Long.numberOfLeadingZeros(largest); }

        // Where the parts of the page begin, and its length.
        int narrowAt() { return SOURCES + sourceCount; }
        int wideAt() { return narrowAt() + NARROW_LONGS * narrowCount; }
        int rowsAt() { return wideAt() + wideCount; }
        int longs() { return rowsAt() + (int) Math.ceilDiv((long) rows * (shapeBits() + solidBits() + waterBits()), Long.SIZE) + wideLongs; }

        /** Adds the wide shape at this place to the narrow ones of the page if it can be one. */
        private boolean narrow(int at) {
            long[] data = shapes.data;
            long kind = data[at], source = data[at + 1], spans = data[at + 3];
            int wet = (int) kind & 255, material = (int) kind >>> 8 & 255, flags = RowShapes.flags(kind), depth = (int) (kind >>> 32);
            if (wet > WET_MASK || material > MATERIAL_MASK || flags > FLAGS_MASK || depth < 0 || depth > DEPTH_MASK || spans >>> 1 != 0) return false;
            int next = at + RowShapes.SECTION, bank = 0, valley = 0;
            long left = 0, right = 0;
            if ((flags & BlockFacts.SECTION) != 0) {
                bank = above((int) (data[next] >>> 32), low);
                valley = above((int) data[next], low);
                if (bank < 0 || valley < 0) return false;
                left = data[next + 1];
                right = data[next + 2];
                next += RowShapes.SECTION_LONGS;
            }
            // The one layer has to be the material of the column in its depth, down from the bed.
            if (spans == 1 && (data[next] != material || data[next + 1] != source || data[next + 2] != RowShapes.pair(depth - 1, 0))) return false;
            int out = NARROW_LONGS * narrowCount;
            narrow[out] = wet | material << MATERIAL | flags << FLAGS | (int) spans << LAYER | depth << DEPTH
                | (long) source(data[at + 2]) << GEOMETRY | (long) source(source) << SOURCE | (long) bank << BANK | (long) valley << VALLEY;
            narrow[out + 1] = left;
            narrow[out + 2] = right;
            return true;
        }

        /** The stored level, or -1 when it does not fit. */
        private static int above(int y, int low) {
            if (y == NO_Y) return 0;
            long above = (long) y - low + LEVEL_BIAS;
            return above > 0 && above <= LEVEL_MASK ? (int) above : -1;
        }

        /** The place of a source among the few of the page. */
        private int source(long value) {
            for (int i = sourceCount - 1; i >= 0; i--) if (sources[i] == value) return i;
            sources[sourceCount] = value;
            return sourceCount++;
        }
    }

    /**
     * Counts what rows take as pages while they are at hand page by page, strip after strip, without making the pages. The shapes are those
     * of one page at a time.
     */
    static final class Measure {
        static final long BYTES = 96 + Layout.BYTES;
        private final RowShapes shapes;
        private final Layout page;
        private int west, east, pages, rows, named; // Of the strip.
        private long shapeLongs, longs;
        /** Of all strips, and of the arrays that the Encoder needs for the one that takes most. */
        long stripBytes, encoderBytes;

        Measure(RowShapes shapes) {
            this.shapes = shapes;
            page = new Layout(shapes);
        }

        /** Begins a page, whose shapes are at hand. */
        void begin() { page.begin(); }

        void row(int solid, int water) { page.row(solid, water); }

        /** Ends the page with this x >> 5. */
        void endPage(int column) {
            for (int shape = 0; shape < shapes.count; shape++) page.shape(shape);
            if (pages++ == 0) west = column;
            east = column;
            rows += page.rows;
            named += shapes.count;
            shapeLongs += shapes.starts[shapes.count];
            longs += page.longs();
        }

        void endStrip() {
            int columns = east - west + 1;
            longs += Encoder.directoryLongs(Encoder.words(columns), pages) + 1;
            stripBytes += Strip.bytes(longs);
            encoderBytes = Math.max(encoderBytes, Encoder.bytes(longs, named, shapeLongs, rows, columns));
            pages = rows = named = 0;
            shapeLongs = longs = 0;
        }
    }

    /**
     * Takes the rows of one strip after the other, page by page or line by line, and makes pages or an ordered table of them. It keeps
     * its arrays for the next one.
     */
    static final class Encoder {
        private static final int X = 0, Z = 1, SOLID = 2, WATER = 3, SHAPE = 4, ROW_INTS = 5;
        private static final int FIRST_ROWS = BlockFacts.PAGE_ROWS, FIRST_LONGS = 1 << 13;

        /** The shapes of the strip. A shape may be there twice, once for each page that names it. */
        final RowShapes shapes = new RowShapes();
        private final Layout layout = new Layout(shapes);
        private int[] rows = new int[FIRST_ROWS * ROW_INTS];
        private int count, minX, minZ, maxX, maxZ;

        private int[] order = new int[FIRST_ROWS];
        private long[] out = new long[FIRST_LONGS];
        private int size;

        /** Upper bound of its arrays for a strip of so many longs, with so many shapes in so many longs and rows in so many columns of pages. */
        private static long bytes(long longs, int shapes, long shapeLongs, int rows, int columns) {
            return Layout.BYTES + 2 * grown(Layout.FIRST_NUMBERS, shapes + 1L, Integer.BYTES) + RowShapes.bytes(shapes, shapeLongs)
                + grown(FIRST_ROWS, rows, ROW_INTS * Integer.BYTES) + grown(FIRST_ROWS, rows, Integer.BYTES)
                + Lease.array((long) Integer.BYTES * columns) + grown(FIRST_LONGS, longs, Long.BYTES);
        }

        /** Of an array that is doubled until so many elements fit into it, with the one that it takes the place of. */
        static long grown(int first, long needed, int width) {
            return needed <= first ? Lease.array((long) width * first) : Lease.array(2 * width * needed) + Lease.array(width * needed);
        }

        boolean holdsOther(int strip) { return count != 0 && rows[Z] >> SIDE_SHIFT != strip; }

        /** The rows of a page come in the order of its places. A dry row has NO_Y for its water. */
        void add(int x, int z, int solid, int water, int shape) {
            if (count == 0) {
                minX = minZ = Integer.MAX_VALUE;
                maxX = maxZ = Integer.MIN_VALUE;
            }
            minX = Math.min(minX, x);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxZ = Math.max(maxZ, z);
            int at = count++ * ROW_INTS;
            if (at == rows.length) rows = Arrays.copyOf(rows, 2 * at);
            rows[at + X] = x;
            rows[at + Z] = z;
            rows[at + SOLID] = solid;
            rows[at + WATER] = water;
            rows[at + SHAPE] = shape;
        }

        /** The box around the rows at hand, of which there is at least one. */
        Extent extent() { return new Extent(minX, minZ, maxX, maxZ); }

        /** The pages of all rows since the last call. Null when one lies outside the lattice, which bounds what a strip can take. */
        Strip strip(StoredForm.Header lattice) {
            Strip strip = BlockFacts.inLattice(lattice, extent()) ? pages(minZ >> SIDE_SHIFT) : null;
            clear();
            return strip;
        }

        /** Hands on all rows since the last call in the canonical order. They have come page by page. Throws at the first that is not valid. */
        void ordered(Consumer<Column> target) {
            if (order.length < count) order = new int[rows.length / ROW_INTS];
            var next = new int[SIDE];
            for (int row = 0; row < count; row++) next[rows[row * ROW_INTS + Z] & SIDE_MASK]++;
            for (int line = 0, from = 0; line < SIDE; line++) {
                int length = next[line];
                next[line] = from;
                from += length;
            }
            for (int row = 0; row < count; row++) order[next[rows[row * ROW_INTS + Z] & SIDE_MASK]++] = row * ROW_INTS;
            for (int i = 0; i < count; i++) {
                int row = order[i];
                target.accept(shapes.column(rows[row + SHAPE], rows[row + X], rows[row + Z], rows[row + SOLID], rows[row + WATER]));
            }
            clear();
        }

        private void clear() {
            shapes.clear();
            count = 0;
        }

        /** Of the masks for so many places of pages. */
        private static int words(int columns) { return Math.ceilDiv(columns, Long.SIZE); }

        /** In front of the pages of a strip. */
        private static int directoryLongs(int words, int pages) { return 2 * words + pages; }

        private Strip pages(int number) {
            int west = minX >> SIDE_SHIFT, columns = (maxX >> SIDE_SHIFT) - west + 1, words = words(columns);
            var ends = new int[columns];
            for (int row = 0; row < count; row++) ends[(rows[row * ROW_INTS + X] >> SIDE_SHIFT) - west]++;
            int pages = 0;
            for (int i = 0, end = 0; i < columns; i++) {
                if (ends[i] != 0) pages++;
                end += ends[i];
                ends[i] = end - ends[i]; // The start until the rows are in their place.
            }
            if (order.length < count) order = new int[rows.length / ROW_INTS];
            for (int row = 0; row < count; row++) order[ends[(rows[row * ROW_INTS + X] >> SIDE_SHIFT) - west]++] = row * ROW_INTS;

            size = 0;
            reserve(directoryLongs(words, pages));
            for (int i = 0, page = 0, from = 0; i < columns; from = ends[i++]) {
                if ((i & 63) == 0) out[(i >>> 6) * 2 + 1] = page;
                if (from == ends[i]) continue;
                out[(i >>> 6) * 2] |= 1L << i;
                out[2 * words + page++] = size;
                page(from, ends[i]);
            }
            reserve(1);
            return new Strip(number, count, west, words, Arrays.copyOf(out, size));
        }

        /** Appends so many zeros. */
        private void reserve(int longs) {
            int end = Math.addExact(size, longs);
            if (end > out.length) out = Arrays.copyOf(out, Math.toIntExact(Math.max(end, Math.min(2L * out.length, Integer.MAX_VALUE - 8))));
            Arrays.fill(out, size, end, 0);
            size = end;
        }

        private void page(int from, int to) {
            layout.begin();
            for (int i = from; i < to; i++) layout.row(rows[order[i] + SOLID], rows[order[i] + WATER]);
            for (int i = from; i < to; i++) layout.shape(rows[order[i] + SHAPE]);

            int low = layout.low, lowWater = layout.lowestWater(), narrowCount = layout.narrowCount, page = size;
            int shapeBits = layout.shapeBits(), solidBits = layout.solidBits(), waterBits = layout.waterBits(), rowBits = shapeBits + solidBits + waterBits;
            reserve(layout.longs());
            out[page + LOWS] = RowShapes.pair(low, lowWater);
            out[page + SIZES] = shapeBits | (long) solidBits << SOLID_BITS | (long) waterBits << WATER_BITS | (long) layout.sourceCount << SOURCE_COUNT
                | (long) narrowCount << NARROW_COUNT | (long) layout.wideCount << WIDE_COUNT;
            System.arraycopy(layout.sources, 0, out, page + SOURCES, layout.sourceCount);
            System.arraycopy(layout.narrow, 0, out, page + layout.narrowAt(), NARROW_LONGS * narrowCount);
            int[] starts = shapes.starts, numbers = layout.numbers;
            for (int i = 0, wideAt = page + layout.wideAt(), next = size - layout.wideLongs; i < layout.wideCount; i++) {
                int start = starts[layout.wide[i]], length = starts[layout.wide[i] + 1] - start;
                out[wideAt + i] = next - page;
                System.arraycopy(shapes.data, start, out, next, length);
                next += length;
            }

            long at = ((long) page + layout.rowsAt()) * Long.SIZE;
            for (int i = from; i < to; i++) {
                int row = order[i], place = place(rows[row + X], rows[row + Z]), number = numbers[rows[row + SHAPE]], water = rows[row + WATER];
                out[page + (place >>> 6)] |= 1L << place;
                put(at, number < 0 ? narrowCount + ~number : number);
                put(at + shapeBits, rows[row + SOLID] - low);
                put(at + shapeBits + solidBits, water == NO_Y ? 0 : water - lowWater);
                at += rowBits;
            }
            for (int word = 0, rank = 0; word < MASK_LONGS; word++) {
                out[page + RANKS + (word >>> 2)] |= (long) rank << (word & 3) * RANK_BITS;
                rank += Long.bitCount(out[page + word]);
            }
        }

        /** The bits of a field that are not zero begin here. */
        private void put(long at, int value) {
            int word = (int) (at >>> 6), shift = (int) at & 63;
            long bits = Integer.toUnsignedLong(value);
            out[word] |= bits << shift;
            if (shift != 0 && bits >>> Long.SIZE - shift != 0) out[word + 1] |= bits >>> Long.SIZE - shift;
        }
    }
}
