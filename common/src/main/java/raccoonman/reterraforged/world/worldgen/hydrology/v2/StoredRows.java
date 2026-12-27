package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Extent;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Packed;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockPages.PAGE_ROWS;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockPages.SIDE;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockPages.SIDE_MASK;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockPages.SIDE_SHIFT;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/**
 * The block rows of a landmass as the vectors file holds them: in frames that are written and read each for itself. A frame is a number
 * of whole strips, 32 lines of z each. A strip goes page by page like {@link BlockPages}: which columns of the page have a row, then for
 * every row the difference of its bed and its water to the row before and of the number of its shape to the foretold one, and every shape
 * once, where it is named first. Nothing is rounded or left out. Numbers of one kind lie together in the frame, which is what Deflate
 * needs; packing is the caller's part.
 */
public final class StoredRows {
    /** No table has more frames. */
    public static final int MAX_FRAMES = 64;
    /** A frame has at least so many rows, unless it is the last one. Less leaves workers without work. */
    private static final int MIN_FRAME_ROWS = BlockSection.Rows.STEP_ROWS;

    // The kinds of numbers. A frame begins with the length of each in bytes.
    private static final int PLACES = 0, BEDS = 1, WATERS = 2, NUMBERS = 3, SHAPES = 4, HIGH = 5, LOW = 6, KINDS = 7;
    /** The plain bytes of a frame begin with so many, from which {@link #length} follows. */
    public static final int HEAD_BYTES = KINDS * Integer.BYTES;
    /** An extent goes in two parts: sign, exponent and the first bits, which repeat, and the others, which do not. */
    private static final int LOW_BITS = 48;
    private static final int MAX_PAGE = Integer.MAX_VALUE >> SIDE_SHIFT;

    private final Packed rows;
    private final boolean geometryOnly;
    private final int[] ends; // Of every frame.

    private StoredRows(Packed rows, int[] ends, boolean geometryOnly) {
        this.rows = rows;
        this.ends = ends;
        this.geometryOnly = geometryOnly;
    }

    public boolean geometryOnly() { return geometryOnly; }

    /** The rows of these facts cut into frames, none without rows. Where a frame ends follows from the positions of the rows. */
    public static StoredRows of(BlockFacts facts) { return of(facts, false); }

    public static StoredRows of(BlockFacts facts, boolean geometryOnly) {
        Packed rows = facts.columns;
        if (!rows.addressable()) rows = BlockFacts.resident(rows, rows.size(), Lease.none()).columns;
        int count = rows.size(), least = Math.max(MIN_FRAME_ROWS, Math.ceilDiv(count, MAX_FRAMES)), frames = 0;
        int[] ends = new int[MAX_FRAMES];
        for (int from = 0; from < count; from = ends[frames++]) {
            ends[frames] = count - from <= least ? count : behind(rows, from + least, count, SIDE_SHIFT, line(rows, from + least - 1) >> SIDE_SHIFT);
        }
        return new StoredRows(rows, Arrays.copyOf(ends, frames), geometryOnly);
    }

    public int size() { return rows.size(); }
    public int frames() { return ends.length; }
    private int start(int frame) { return frame == 0 ? 0 : ends[frame - 1]; }

    private static int line(Packed rows, int row) { return BlockWindow.z(rows.key(row)); }

    /** The first row from here on, or the end, whose line shifted so far is above this number. */
    private static int behind(Packed rows, int from, int end, int shift, int number) {
        while (from < end) {
            int mid = (from + end) >>> 1;
            if (line(rows, mid) >> shift <= number) from = mid + 1;
            else end = mid;
        }
        return end;
    }

    /** Finds the rows of a frame in the order they are stored. */
    private static final class Walk {
        private static final long BYTES = 96 + 3 * Lease.array((long) Integer.BYTES * SIDE) + 2 * Lease.array((long) Integer.BYTES * PAGE_ROWS);
        private final Packed rows;
        private final int end;
        private final int[] next = new int[SIDE], stop = new int[SIDE], x = new int[SIDE]; // Of every line of the strip, x that of its next row.
        private int from;
        int strip, page, count;
        final int[] row = new int[PAGE_ROWS], place = new int[PAGE_ROWS]; // The rows of the page.

        Walk(Packed rows, int from, int end) {
            this.rows = rows;
            this.from = from;
            this.end = end;
        }

        boolean nextStrip() {
            if (from == end) return false;
            strip = line(rows, from) >> SIDE_SHIFT;
            for (int line = 0; line < SIDE; line++) {
                next[line] = from;
                from = stop[line] = behind(rows, from, end, 0, strip << SIDE_SHIFT | line);
                look(line);
            }
            return true;
        }

        private void look(int line) { if (next[line] < stop[line]) x[line] = BlockWindow.x(rows.key(next[line])); }

        boolean nextPage() {
            page = Integer.MAX_VALUE;
            for (int line = 0; line < SIDE; line++) if (next[line] < stop[line]) page = Math.min(page, x[line] >> SIDE_SHIFT);
            if (page == Integer.MAX_VALUE) return false;
            count = 0;
            for (int line = 0; line < SIDE; line++) {
                for (; next[line] < stop[line] && x[line] >> SIDE_SHIFT == page; look(line)) {
                    place[count] = line << SIDE_SHIFT | x[line] & SIDE_MASK;
                    row[count++] = next[line]++;
                }
            }
            return true;
        }
    }

    /** Foretells the number of a row's shape: that of the row above it in the page, or of the row before if there is none above. */
    private static final class Foretelling {
        private static final long BYTES = 32 + 2 * Lease.array((long) Integer.BYTES * SIDE);
        private static final int NO_LINE = -2; // Not in front of any line of a page.
        private final int[] numbers = new int[SIDE], lines = new int[SIDE]; // Of the last row in every column of the page.
        private int last;

        void page(int number) {
            Arrays.fill(lines, NO_LINE);
            last = number;
        }

        int number(int place) {
            int column = place & SIDE_MASK;
            return lines[column] == (place >> SIDE_SHIFT) - 1 ? numbers[column] : last;
        }

        void put(int place, int number) {
            numbers[place & SIDE_MASK] = last = number;
            lines[place & SIDE_MASK] = place >> SIDE_SHIFT;
        }
    }

    /** A frame while it is written. It keeps its arrays for the next one. One thread at a time. */
    public static final class Frame {
        /** The arrays would take more than they may. */
        private static final class Full extends RuntimeException {
            Full() { super("The frame has no more room", null, false, false); }
        }

        private final RowShapes shapes = new RowShapes();
        private final Foretelling foretelling = new Foretelling();
        private final byte[][] parts = new byte[KINDS][256];
        private final int[] lengths = new int[KINDS];
        private long room;

        /** Heap that the arrays and what writes a frame take, in bytes. */
        public long bytes() {
            long bytes = Walk.BYTES + Foretelling.BYTES + shapes.bytes();
            for (byte[] part : parts) bytes += Lease.array(part.length);
            return bytes;
        }

        /** The written frame is its head and then these parts, one behind the other. */
        public int parts() { return KINDS; }
        /** The bytes of a part, valid until the next frame is written. */
        public byte[] part(int part) { return parts[part]; }
        /** So many bytes from the start of the array belong to the part. */
        public int length(int part) { return lengths[part]; }

        /** The lengths of all parts, which go in front of them. */
        public byte[] head() {
            byte[] head = new byte[HEAD_BYTES];
            for (int kind = 0; kind < KINDS; kind++) {
                for (int i = 0; i < Integer.BYTES; i++) head[kind * Integer.BYTES + i] = (byte) (lengths[kind] >>> Integer.SIZE - Byte.SIZE * (i + 1));
            }
            return head;
        }

        private void put(int kind, int value) {
            byte[] part = parts[kind];
            if (lengths[kind] == part.length) part = grow(kind);
            part[lengths[kind]++] = (byte) value;
        }

        private byte[] grow(int kind) {
            byte[] part = parts[kind];
            int length = Math.toIntExact(Math.min(2L * part.length, Integer.MAX_VALUE - 8));
            if (length == part.length) throw new IllegalArgumentException("exact block facts exceed a stored frame");
            requireRoom(Lease.array(length));
            return parts[kind] = Arrays.copyOf(part, length);
        }

        private void requireRoom(long more) { if (bytes() + more > room) throw new Full(); }

        private void fixed(int kind, long value, int bytes) {
            for (int shift = (bytes - 1) * Byte.SIZE; shift >= 0; shift -= Byte.SIZE) put(kind, (int) (value >>> shift));
        }

        /** Seven bits at a time, the lowest first. Small numbers take one byte. */
        private void number(int kind, long value) {
            for (; (value & ~127L) != 0; value >>>= 7) put(kind, (int) value & 127 | 128);
            put(kind, (int) value);
        }

        /** The same for a number that is near zero on either side. */
        private void signed(int kind, long value) { number(kind, value << 1 ^ value >> 63); }

        private void write(Walk walk, boolean geometryOnly) {
            Arrays.fill(lengths, 0);
            int bed = 0, water = 0, strip = 0;
            long source = 0;
            for (boolean first = true; walk.nextStrip(); first = false) {
                if (first) signed(PLACES, walk.strip);
                else number(PLACES, walk.strip - strip);
                strip = walk.strip;
                int page = 0;
                for (boolean firstPage = true; walk.nextPage(); firstPage = false) {
                    if (firstPage) signed(PLACES, walk.page);
                    else number(PLACES, walk.page - page);
                    page = walk.page;
                    places(walk);
                    shapes.clear();
                    foretelling.page(0);
                    for (int i = 0; i < walk.count; i++) {
                        Column row = walk.rows.get(walk.row[i]);
                        int known = shapes.count, foretold = foretelling.number(walk.place[i]), number = shapes.number(row, known == 0 ? -1 : foretold);
                        signed(BEDS, row.solidTopY() - bed);
                        bed = row.solidTopY();
                        int level = row.waterTopY() == NO_Y ? water : row.waterTopY();
                        signed(WATERS, level - water);
                        water = level;
                        signed(NUMBERS, number - foretold);
                        foretelling.put(walk.place[i], number);
                        if (number == known) source = shape(shapes.starts[number], bed, source, geometryOnly);
                    }
                    requireRoom(0);
                }
                number(PLACES, 0);
            }
            number(PLACES, 0);
        }

        /** Which lines of the page have rows, and for each of them which columns. */
        private void places(Walk walk) {
            int[] masks = new int[SIDE];
            int lines = 0;
            for (int i = 0; i < walk.count; i++) {
                int line = walk.place[i] >> SIDE_SHIFT;
                masks[line] |= 1 << (walk.place[i] & SIDE_MASK);
                lines |= 1 << line;
            }
            fixed(PLACES, lines, Integer.BYTES);
            for (int mask : masks) if (mask != 0) fixed(PLACES, mask, Integer.BYTES);
        }

        /** Levels and spans relative to the bed of the first row with this shape. Returns the geometry source, to which the next one relates. */
        private long shape(int at, int bed, long before, boolean geometryOnly) {
            long[] data = shapes.data;
            long kind = data[at], material = data[at + 1], geometry = data[at + 2], spans = data[at + 3];
            int flags = RowShapes.flags(kind), faces = (int) (spans >>> 32), layers = (int) spans;
            if (geometryOnly) {
                // Three bits for wet kind, three for section and placement, then the dry landform.
                int wet = (int) kind & 255;
                int dry = wet == Round6Contracts.WetKind.DRY.code ? GeometryRows.landform(BlockFacts.material((int) kind >>> 8 & 255)) : 0;
                number(SHAPES, wet | (flags & ~BlockFacts.BARE_BED) << 2 | dry << 6);
                signed(SHAPES, geometry - before);
                faces = layers = 0;
            } else {
                number(SHAPES, (int) kind & 0xFFFF);
                number(SHAPES, flags);
                number(SHAPES, Integer.toUnsignedLong((int) (kind >>> 32)));
                signed(SHAPES, geometry - before);
                signed(SHAPES, material - geometry);
                number(SHAPES, faces);
                number(SHAPES, layers);
            }
            at += RowShapes.SECTION;
            if ((flags & BlockFacts.SECTION) != 0) {
                level((int) (data[at] >>> 32), bed);
                level((int) data[at], bed);
                for (int side = 1; side <= 2; side++) {
                    fixed(HIGH, data[at + side] >>> LOW_BITS, (Long.SIZE - LOW_BITS) / Byte.SIZE);
                    fixed(LOW, data[at + side], LOW_BITS / Byte.SIZE);
                }
                at += RowShapes.SECTION_LONGS;
            }
            for (int span = 0; span < faces + layers; span++, at += RowShapes.SPAN_LONGS) {
                int bottom = (int) (data[at + 2] >>> 32), top = (int) data[at + 2];
                number(SHAPES, data[at]);
                signed(SHAPES, data[at + 1] - material);
                signed(SHAPES, top);
                signed(SHAPES, bottom - top);
            }
            return geometry;
        }

        /** NO_Y is zero, so that no other level is. */
        private void level(int y, int bed) {
            if (y == NO_Y) {
                number(SHAPES, 0);
                return;
            }
            long above = (long) y - bed;
            number(SHAPES, (above << 1 ^ above >> 63) + 1);
        }
    }

    /**
     * Writes one of the frames, on any thread. False if its arrays would take more heap than so many bytes: then what the target holds
     * is of no use.
     */
    public boolean write(int frame, Frame target, long room) {
        target.room = room;
        try {
            target.write(new Walk(rows, start(frame), ends[frame]), geometryOnly);
            return true;
        } catch (Frame.Full full) {
            return false;
        }
    }

    /**
     * The number of plain bytes in a stored frame that begins with this head.
     *
     * @throws IllegalArgumentException no frame has this head
     */
    public static int length(byte[] head) {
        long length = HEAD_BYTES;
        for (int kind = 0; kind < KINDS; kind++) {
            int size = size(head, kind);
            if (size < 0) throw Decoder.invalid();
            length += size;
        }
        if (length > Integer.MAX_VALUE - 8) throw Decoder.invalid();
        return (int) length;
    }

    private static int size(byte[] head, int kind) {
        int size = 0;
        for (int i = 0; i < Integer.BYTES; i++) size = size << Byte.SIZE | head[kind * Integer.BYTES + i] & 255;
        return size;
    }

    /** Heap that {@link #matches} takes beside the plain bytes while the pages of the frame hold few shapes, as they do in a landmass. */
    public static long matchBytes() { return Decoder.BYTES + Walk.BYTES + BlockPages.Measure.BYTES + new RowShapes().bytes(); }

    /**
     * What a {@link Reader} with a lattice takes for some frames, in bytes of heap.
     *
     * @param first the number of the first strip
     * @param last that of the last one
     * @param strips of all of them
     * @param work the most that one thread needs beside them and beside the plain bytes of its frame
     */
    public record Pages(int first, int last, long strips, long work) {
        /** Of the rows as they stay. */
        public long bytes() { return BlockPages.tableBytes(last - first + 1) + strips; }

        /** Together with the frames behind these. */
        public Pages and(Pages next) { return new Pages(first, next.last, strips + next.strips, Math.max(work, next.work)); }
    }

    /**
     * What reading this frame takes, if these plain bytes, the head and the parts of a stored one, give exactly its rows, or null if they
     * do not. Asked on any thread. All bytes are read whatever the answer is. A frame that this table does not have matches nothing.
     *
     * @throws IllegalArgumentException the bytes are no frame
     */
    public Pages matches(int frame, byte[] plain, int length) {
        var walk = frame < ends.length ? new Walk(rows, start(frame), ends[frame]) : new Walk(rows, 0, 0);
        var stored = new Decoder(plain, length, new RowShapes(), geometryOnly);
        var pages = new BlockPages.Measure(stored.shapes);
        boolean equal = true;
        int first = 0;
        for (boolean firstStrip = true; stored.nextStrip(); firstStrip = false) {
            if (firstStrip) first = stored.strip;
            equal = equal && walk.nextStrip() && walk.strip == stored.strip;
            while (stored.nextPage()) {
                equal = equal && walk.nextPage() && walk.page == stored.page && walk.count == stored.count;
                pages.begin();
                Column row = null;
                for (int i = 0; i < stored.count; i++) {
                    // As in Reader, equal consecutive shapes and levels have identical validation. The
                    // strip, page and place still identify each individual coordinate, including negatives.
                    if (stored.differs(i)) row = stored.column(i);
                    equal = equal && walk.place[i] == stored.places[i]
                        && StoredRowMatch.same(rows, walk.row[i], row, false);
                    pages.row(row.solidTopY(), row.waterTopY());
                }
                pages.endPage(stored.page);
                stored.shapes.clear();
            }
            pages.endStrip();
            equal = equal && !walk.nextPage();
        }
        return equal && !walk.nextStrip() ? new Pages(first, stored.strip, pages.stripBytes, Decoder.BYTES + pages.encoderBytes) : null;
    }

    /** The numbers of a stored frame. Every count is checked against the bytes that are left before room is made for it. */
    private static final class Decoder {
        private static final long BYTES = 96 + 2 * Lease.array((long) Integer.BYTES * KINDS) + Foretelling.BYTES
            + 4 * Lease.array((long) Integer.BYTES * PAGE_ROWS);
        private final byte[] plain;
        private final boolean geometryOnly;
        private final int[] at = new int[KINDS], ends = new int[KINDS];
        private final Foretelling foretelling = new Foretelling();
        private int bed, water;
        private long source;
        private boolean firstStrip = true, firstPage;

        /** The shapes of the pages since the last time it was cleared. */
        final RowShapes shapes;
        int strip, page, count;
        /** Of the rows of the page. */
        final int[] places = new int[PAGE_ROWS], beds = new int[PAGE_ROWS], waters = new int[PAGE_ROWS], numbers = new int[PAGE_ROWS];

        Decoder(byte[] plain, int length, RowShapes shapes, boolean geometryOnly) {
            this.plain = plain;
            this.geometryOnly = geometryOnly;
            this.shapes = shapes;
            if (length < HEAD_BYTES || length != length(plain)) throw invalid();
            for (int kind = 0, end = HEAD_BYTES; kind < KINDS; kind++) {
                at[kind] = end;
                ends[kind] = end += size(plain, kind);
            }
        }

        private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid frame of exact block columns"); }

        private int octet(int kind) {
            if (at[kind] == ends[kind]) throw invalid();
            return plain[at[kind]++] & 255;
        }

        private long fixed(int kind, int bytes) {
            long value = 0;
            for (int i = 0; i < bytes; i++) value = value << Byte.SIZE | octet(kind);
            return value;
        }

        private long number(int kind) {
            int next = octet(kind);
            long value = next & 127;
            for (int shift = 7; next > 127; shift += 7) {
                if (shift >= Long.SIZE) throw invalid();
                next = octet(kind);
                value |= (next & 127L) << shift;
            }
            return value;
        }

        private long signed(int kind) {
            long value = number(kind);
            return value >>> 1 ^ -(value & 1);
        }

        private int count(int kind) {
            long value = number(kind);
            if (value < 0 || value > Integer.MAX_VALUE) throw invalid();
            return (int) value;
        }

        /** The number of a strip or a page behind the one before it, or its own if it is the first. */
        private int next(boolean first, int before) {
            long number = first ? signed(PLACES) : before + (long) count(PLACES);
            if (number < ~MAX_PAGE || number > MAX_PAGE) throw invalid();
            return (int) number;
        }

        /** False behind the last strip, when all bytes have been read. */
        boolean nextStrip() {
            int number = next(firstStrip, strip);
            if (!firstStrip && number == strip) {
                if (!Arrays.equals(at, ends)) throw invalid();
                return false;
            }
            strip = number;
            firstStrip = false;
            firstPage = true;
            return true;
        }

        /** False behind the last page of the strip. */
        boolean nextPage() {
            int number = next(firstPage, page);
            if (!firstPage && number == page) return false;
            page = number;
            firstPage = false;
            count = 0;
            int lines = (int) fixed(PLACES, Integer.BYTES);
            if (lines == 0) throw invalid();
            for (; lines != 0; lines &= lines - 1) {
                int line = Integer.numberOfTrailingZeros(lines), mask = (int) fixed(PLACES, Integer.BYTES);
                if (mask == 0) throw invalid();
                for (; mask != 0; mask &= mask - 1) places[count++] = line << SIDE_SHIFT | Integer.numberOfTrailingZeros(mask);
            }
            int known = shapes.count;
            foretelling.page(known);
            for (int i = 0; i < count; i++) {
                bed += (int) signed(BEDS);
                water += (int) signed(WATERS);
                long shape = foretelling.number(places[i]) + signed(NUMBERS);
                if (shape < known || shape > shapes.count) throw invalid();
                foretelling.put(places[i], numbers[i] = (int) shape);
                if (shape == shapes.count) shape();
                beds[i] = bed;
                waters[i] = water;
            }
            return true;
        }

        private void shape() {
            int kind = count(SHAPES), flags, faces, layers;
            long depth, material;
            if (geometryOnly) {
                source += signed(SHAPES);
                var surface = GeometryRows.surface(BlockFacts.wet(kind & 7), kind >>> 6, source);
                flags = kind >>> 2 & 14;
                kind = kind & 7 | surface.code << 8;
                depth = surface == Round6Contracts.Material.BASE ? 0 : 1;
                material = GeometryRows.source(surface, source);
                faces = layers = 0;
            } else {
                flags = count(SHAPES);
                depth = number(SHAPES);
                if (kind > 0xFFFF || flags > (BlockFacts.BARE_BED | BlockFacts.SECTION | BlockFacts.SECTION_ONLY | BlockFacts.MATERIAL_ONLY)
                    || depth >>> Integer.SIZE != 0) throw invalid();
                source += signed(SHAPES);
                material = source + signed(SHAPES);
                faces = count(SHAPES);
                layers = count(SHAPES);
            }
            // A span takes at least four bytes.
            if (((long) faces + layers) * 4 > ends[SHAPES] - at[SHAPES]) throw invalid();
            int next = shapes.reserve(RowShapes.SECTION + RowShapes.SECTION_LONGS + (long) RowShapes.SPAN_LONGS * (faces + layers));
            long[] data = shapes.data;
            data[next++] = depth << 32 | (long) flags << 16 | kind;
            data[next++] = material;
            data[next++] = source;
            data[next++] = RowShapes.pair(faces, layers);
            if ((flags & BlockFacts.SECTION) != 0) {
                data[next++] = RowShapes.pair(level(), level());
                for (int side = 0; side < 2; side++) data[next++] = fixed(HIGH, (Long.SIZE - LOW_BITS) / Byte.SIZE) << LOW_BITS | fixed(LOW, LOW_BITS / Byte.SIZE);
            }
            for (int span = 0; span < faces + layers; span++) {
                data[next++] = count(SHAPES);
                data[next++] = material + signed(SHAPES);
                int top = (int) signed(SHAPES);
                data[next++] = RowShapes.pair(top + (int) signed(SHAPES), top);
            }
            shapes.end(next);
        }

        private int level() {
            long stored = number(SHAPES);
            if (stored == 0) return NO_Y;
            stored--;
            long y = bed + (stored >>> 1 ^ -(stored & 1));
            if (y != (int) y) throw invalid();
            return (int) y;
        }

        /** A row of the page. Throws unless it is a valid one. */
        Column column(int i) {
            return shapes.column(numbers[i], x(i), z(i), beds[i], waters[i]);
        }

        int x(int i) { return page << SIDE_SHIFT | places[i] & SIDE_MASK; }
        int z(int i) { return strip << SIDE_SHIFT | places[i] >> SIDE_SHIFT; }

        /** Whether anything but the position differs from the row before it, or there is none in the page. */
        boolean differs(int i) { return i == 0 || numbers[i] != numbers[i - 1] || beds[i] != beds[i - 1] || waters[i] != waters[i - 1]; }
    }

    /** Puts the frames of a file together again. */
    public static final class Reader {
        private record Part(List<BlockPages.Strip> strips, int first, int last, int rows, long length, Extent extent) {}

        private final int count;
        private final StoredForm.Header lattice;
        private final boolean geometryOnly;
        private final Part[] parts;
        private final BlockFacts.Packer table;
        private final ConcurrentLinkedQueue<BlockPages.Encoder> encoders = new ConcurrentLinkedQueue<>();

        /**
         * For so many rows in so many frames. With the lattice of the landmass its rows are kept for lookups by position, see
         * {@link AdaptiveFacts#readFrom}, with null as a table in their canonical order.
         *
         * @throws IllegalArgumentException the counts cannot be those of a file
         */
        public Reader(int rows, int frames, StoredForm.Header lattice) {
            this(rows, frames, lattice, false);
        }

        public Reader(int rows, int frames, StoredForm.Header lattice, boolean geometryOnly) {
            this.geometryOnly = geometryOnly;
            if (rows <= 0 || frames <= 0 || frames > MAX_FRAMES || frames > rows || (long) rows * BlockFacts.COLUMN_BYTES > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("invalid exact block column count");
            }
            this.count = rows;
            this.lattice = lattice;
            parts = new Part[frames];
            table = lattice == null ? new BlockFacts.Packer(rows, Lease.none(), "block-columns") : null;
        }

        /**
         * Takes the plain bytes of a frame, which the caller can use again afterwards. Each frame once: with a lattice in any order and
         * on several threads at once, without one in their order.
         *
         * @throws IllegalArgumentException the bytes are no frame, or a row of it is not valid
         */
        public void read(int frame, byte[] plain, int length) {
            var free = encoders.poll();
            var encoder = free == null ? new BlockPages.Encoder() : free;
            var stored = new Decoder(plain, length, encoder.shapes, geometryOnly);
            var strips = new ArrayList<BlockPages.Strip>();
            Extent extent = null;
            long bytes = 0;
            int first = 0, rows = 0;
            while (stored.nextStrip()) {
                if (extent == null) first = stored.strip;
                while (stored.nextPage()) {
                    int water = NO_Y;
                    long rowBytes = 0;
                    for (int i = 0; i < stored.count; i++) {
                        if (stored.differs(i)) {
                            // A row like the one before it is as valid as that one.
                            water = stored.column(i).waterTopY();
                            rowBytes = encoder.shapes.rowBytes(stored.numbers[i]);
                        }
                        bytes += rowBytes;
                        encoder.add(stored.x(i), stored.z(i), stored.beds[i], water, stored.numbers[i]);
                    }
                    rows += stored.count;
                    if (rows > count) throw missing();
                }
                extent = around(extent, encoder.extent());
                if (lattice != null) strips.add(encoder.strip(lattice));
                else encoder.ordered(table::add);
            }
            parts[frame] = new Part(strips, first, stored.strip, rows, bytes, extent);
            encoders.add(encoder);
        }

        private static IllegalArgumentException missing() { return new IllegalArgumentException("missing exact block columns"); }

        private static Extent around(Extent one, Extent other) {
            return one == null ? other : new Extent(Math.min(one.minX(), other.minX()), Math.min(one.minZ(), other.minZ()),
                Math.max(one.maxX(), other.maxX()), Math.max(one.maxZ(), other.maxZ()));
        }

        /** The rows without any runs, after all frames have been read. */
        public BlockFacts finish() {
            var strips = new ArrayList<BlockPages.Strip>();
            Extent extent = null;
            long rows = 0, bytes = 0;
            for (int frame = 0; frame < parts.length; frame++) {
                Part part = parts[frame];
                if (part == null) throw missing();
                if (frame > 0 && parts[frame - 1].last >= part.first) throw BlockFacts.unordered();
                extent = around(extent, part.extent);
                strips.addAll(part.strips);
                rows += part.rows;
                bytes += part.length;
            }
            if (rows != count) throw missing();
            // The canonical section with its count has to fit into an array length, as it does where it is written out.
            if (bytes > Integer.MAX_VALUE - Integer.BYTES) throw new IllegalArgumentException("exact block facts are too large");
            return table != null ? table.finish(extent, geometryOnly)
                : BlockFacts.of(BlockPages.of(strips, count, bytes, extent, lattice, geometryOnly));
        }
    }
}
