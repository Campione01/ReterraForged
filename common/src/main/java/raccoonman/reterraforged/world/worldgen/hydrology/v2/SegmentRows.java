package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.GroupedRows;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.MaterialIo;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.MaterialLease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.MaterialView;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Packed;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Packer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Segment;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.CACHE;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.COLUMN_BYTES;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.FLAGS_OFFSET;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.GROUP_ROWS;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.GROUP_SHIFT;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.LAYER_BYTES;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.MATERIAL_ONLY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.MAX_INPUT;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.PAGE_VIEW;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.SECTION;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.SECTION_BYTES;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.SECTION_ONLY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.SECTION_ROW;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.references;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.rowBytes;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/** Independent of the resident result: no reference to the old table or its byte pages. */
final class SegmentRows extends BlockFacts.Packed implements MaterialView {
    /** Groups of rows with a section in one write. The channel takes one write after the other, so few large ones are faster. */
    private static final int WRITTEN_GROUPS = MAX_INPUT / SECTION_ROW;

    private final boolean metrics;
    final RowParallel workers;
    private Segment source;
    private long[] positions, ends;
    private int[] slot;
    private Page[] cache;
    private int used, limit, current = -1;
    private long accesses, read, loads, evictions, contactHits, contactLookups;

    SegmentRows(Packed input, Segment source, long charge, MaterialLease owner) {
        this(input.size(), new long[Math.ceilDiv(input.size(), GROUP_ROWS) + 1], input.length, source, charge, owner);
        for (int i = 0; i < ends.length; i++) {
            int first = i << GROUP_SHIFT;
            positions[i] = input.address(first);
            ends[i] = input.key(first + rows(i) - 1);
        }
        positions[ends.length] = input.length;
    }

    SegmentRows(int count, long[] positions, long length, Segment source, long charge, MaterialLease owner) {
        super(count, length, charge);
        this.source = source;
        this.positions = positions;
        metrics = owner.observeMaterial();
        workers = owner.materialWorkers();
        int groups = positions.length - 1;
        ends = new long[groups];
        slot = new int[groups];
        Arrays.fill(slot, -1);
        cache = new Page[Math.min(groups, CACHE)];
        for (int i = 0; i < cache.length; i++) cache[i] = new Page();
        limit = cache.length;
    }

    int groups() { return ends.length; }
    int rows(int group) { return Math.min(size() - (group << GROUP_SHIFT), GROUP_ROWS); }
    /** Byte offset of a group in the segment, or the length of all rows for the number of groups. */
    long position(int group) { return positions[group]; }
    /** As Segment.shared of the segment behind these rows. */
    Segment shared() { return source.shared(); }

    /** Hands out the pages of the cache beyond the first ones for good. There are more pages than are kept. */
    Page[] lend(int kept) {
        for (int i = kept; i < used; i++) slot[cache[i].group] = -1;
        used = Math.min(used, kept);
        limit = kept;
        return Arrays.copyOfRange(cache, kept, cache.length);
    }

    /** Counts groups that were read, by whichever way. */
    void loaded(int group, int count) {
        if (!metrics) return;
        loads += count;
        read += positions[group + count] - positions[group];
    }

    /** Writes every group once, before the first read. The pages of the cache are the buffers of the lanes until then. */
    void fill(GroupedRows rows) {
        var shared = workers.threads() > 1 ? source.shared() : null;
        int tasks = Math.ceilDiv(ends.length, WRITTEN_GROUPS);
        if (shared != null) {
            workers.forLanes(cache.length, tasks, (lane, task) -> fill(rows, task, cache[lane].body, shared));
        } else {
            for (int task = 0; task < tasks; task++) fill(rows, task, cache[0].body, source);
        }
    }

    private void fill(GroupedRows rows, int task, ByteBuffer body, Segment target) {
        int first = task * WRITTEN_GROUPS, end = Math.min(ends.length, first + WRITTEN_GROUPS);
        var output = new Packer(body);
        for (int group = first; group < end; group++) {
            if (positions[group + 1] - positions[first] > body.capacity()) {
                target.write(positions[first], body.clear().limit((int) output.position));
                output = new Packer(body);
                first = group;
            }
            ends[group] = rows.encode(group, output);
            if (output.position != positions[group + 1] - positions[first]) {
                throw new IllegalStateException("exact block columns changed while they were written");
            }
        }
        target.write(positions[first], body.clear().limit((int) output.position));
    }

    private Page page(int group) {
        int index = slot[group];
        if (index < 0) {
            if (used < limit) index = used++;
            else {
                index = 0;
                for (int i = 1; i < used; i++) if (cache[i].touched < cache[index].touched) index = i;
                slot[cache[index].group] = -1;
                if (metrics) evictions++;
            }
            cache[index].load(source, group, positions[group], positions[group + 1], rows(group));
            slot[group] = index;
            loaded(group, 1);
        }
        var result = cache[index];
        result.touched = ++accesses;
        return result;
    }

    private Page indexed(int i) {
        return page(Objects.checkIndex(i, size()) >>> GROUP_SHIFT);
    }

    private static int start(Page p, int i) { return p.starts[i & (GROUP_ROWS - 1)]; }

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

    @Override ByteBuffer[] bytes(int i) {
        current = i;
        return indexed(i).view;
    }

    @Override long from(int i) { return start(indexed(i), i); }

    @Override long to(int i) {
        var p = indexed(i);
        int next = (i & (GROUP_ROWS - 1)) + 1;
        return next == GROUP_ROWS || i + 1 == size() ? p.body.limit() : p.starts[next];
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
        int lo = 0, hi = rows(group);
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

    @Override boolean mergeable() { return false; }
    @Override boolean addressable() { return false; }
    @Override Column detached(int i) { return get(i); }

    @Override public Column at(int x, int z) {
        int i = lookup(BlockWindow.key(x, z), false);
        return i < 0 ? null : get(i);
    }

    @Override void write(DataOutputStream output, AdaptiveFacts.Range range) throws IOException {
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

    static final class Page {
        /** Where the measurements of a station lie in the described bed that brings them. Its number in the page lies before them. */
        static final int STATION = Long.BYTES + 3 * Integer.BYTES;
        private static final int WORDS = GROUP_ROWS / Long.SIZE;

        final ByteBuffer body = ByteBuffer.allocate(MAX_INPUT * GROUP_ROWS);
        final ByteBuffer[] view = {body};
        final int[] starts = new int[GROUP_ROWS];
        /** Of a described page: its beds, and those that bring a station which no bed before them has. */
        final long[] beds = new long[WORDS], firsts = new long[WORDS];
        /** The place of every station of a described page, and later its number in the table. */
        final int[] stations = new int[GROUP_ROWS];
        /** Numbers of the stations of the page plus one, by their hash. */
        private final short[] slots = new short[2 * GROUP_ROWS];
        int group = -1;
        long touched;

        static long bytes() {
            return 128L + PAGE_VIEW + references(1) + 2 * Lease.array(4L * GROUP_ROWS) + 2 * Lease.array(8L * WORDS)
                + Lease.array(2L * 2 * GROUP_ROWS) + Lease.array((long) MAX_INPUT * GROUP_ROWS);
        }

        void load(Segment source, int group, long from, long to, int count) {
            body.clear().limit(Math.toIntExact(to - from));
            source.read(from, body);
            int at = 0;
            for (int i = 0; i < count; i++) {
                starts[i] = at;
                at += width(body, at);
            }
            this.group = group;
        }

        private static int width(ByteBuffer rows, int at) {
            int section = (rows.get(at + FLAGS_OFFSET) & SECTION) == 0 ? 0 : SECTION_BYTES;
            return Math.toIntExact(rowBytes(section, rows.getInt(at + 39), rows.getInt(at + 43)));
        }

        /** Bytes that lie free in front of the rows of a group while it is described in its own page. */
        static int describeRoom(int count) { return count * LAYER_BYTES; }

        /**
         * Any worker. Describes the rows that lie in a buffer from this byte on. It may share the memory of this page when
         * describeRoom() is free before them, because a row grows by one layer at most. A row that overrides its placement is left
         * out: its start is the complement of the place where the next one begins. A bed keeps its key and levels, the number of its
         * station in this page and, where it is the first, the station.
         */
        void describe(int group, ByteBuffer rows, int at, int count) {
            var source = new ByteBuffer[] {rows};
            var output = new Packer(body);
            Arrays.fill(beds, 0);
            Arrays.fill(firsts, 0);
            Arrays.fill(slots, (short) 0);
            int known = 0;
            long before = 0;
            for (int i = 0; i < count; i++) {
                long key = rows.getLong(at);
                if (i > 0 && before >= key) throw new IllegalArgumentException("duplicate or unordered exact block columns");
                before = key;
                int next = at + width(rows, at), start = (int) output.position;
                boolean placed = (rows.get(at + FLAGS_OFFSET) & (SECTION_ONLY | MATERIAL_ONLY)) == 0;
                starts[i] = placed ? ~start : start;
                if (DressedRows.isBed(source, at)) {
                    beds[i >>> 6] |= 1L << i;
                    if (bed(rows, at, output, known)) {
                        firsts[i >>> 6] |= 1L << i;
                        known++;
                    }
                } else if (!placed) {
                    output.description(source, at, next);
                }
                at = next;
            }
            body.clear().limit((int) output.position);
            this.group = group;
        }

        /** Whether it brings a station beyond the known ones. Reads the whole row first, for the output can lie over it. */
        private boolean bed(ByteBuffer rows, int at, Packer output, int known) {
            int section = at + COLUMN_BYTES;
            long key = rows.getLong(at), geometry = rows.getLong(at + 30), levels = rows.getLong(section);
            long left = rows.getLong(section + 8), right = rows.getLong(section + 16);
            int solid = rows.getInt(at + 8), water = rows.getInt(at + 12);
            int slot = DressedRows.hash(geometry, levels, left, right) & slots.length - 1, number = slots[slot] - 1;
            while (number >= 0 && !isStation(stations[number], geometry, levels, left, right)) {
                slot = slot + 1 & slots.length - 1;
                number = slots[slot] - 1;
            }
            output.putLong(key);
            output.putInt(solid);
            output.putInt(water);
            output.putInt(number < 0 ? known : number);
            if (number >= 0) return false;
            slots[slot] = (short) (known + 1);
            stations[known] = (int) output.position;
            output.putLong(geometry);
            output.putLong(levels);
            output.putLong(left);
            output.putLong(right);
            return true;
        }

        private boolean isStation(int at, long geometry, long levels, long left, long right) {
            return body.getLong(at) == geometry && body.getLong(at + 8) == levels && body.getLong(at + 16) == left
                && body.getLong(at + 24) == right;
        }

        boolean isBed(int row) { return (beds[row >>> 6] >>> row & 1) != 0; }

        long key(int row) { return body.getLong(starts[row]); }

        /** The end of the rows before this one in a described page of so many rows. */
        int end(int row, int count) {
            if (row == count) return body.limit();
            int start = starts[row];
            return start < 0 ? ~start : start;
        }
    }
}
