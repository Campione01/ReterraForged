package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.COLUMN_BYTES;

/**
 * The block section of a stored payload: a count, the rows and perhaps the unattached runs. arrived() finds the rows from their
 * headers, check() looks into them. The rows stay in the pages they arrive in, because their canonical bytes are what a table keeps,
 * or they become pages for lookups by position.
 */
final class BlockSection {
    private static final int TAG_BYTES = Integer.BYTES;

    /** What becomes of the rows. */
    interface Rows {
        /** At least so many rows, unless they are the last ones, are a step for a worker. Smaller steps leave workers without any. */
        int STEP_ROWS = 16 * BlockFacts.PAGE_ROWS;

        /** Where the next row begins, behind the count. */
        long position();

        /** The next row, whose bytes have arrived. One thread at a time. */
        void add(long key, long length);

        /** Batches of rows that can be checked, each once, in any order and by any thread. */
        int ready();

        /** So many batches make a step. */
        int stepBatches();

        /** Throws unless the rows of the batch are valid. Returns where they lie. */
        BlockFacts.Extent check(int batch);

        /** After all rows have been added and all batches are checked. Without rows the extent is null. */
        BlockFacts finish(BlockFacts.Extent extent);
    }

    private final byte[] tag = new byte[TAG_BYTES];
    private final long length; // Without the tag.
    private final StoredForm.Header lattice;
    private final StoredPages bytes;
    private Rows rows;
    private int count, found, minimumTail;
    private BlockFacts.Extent extent;

    /** With the lattice of the landmass its rows are kept for lookups by position, with null in their canonical bytes. */
    BlockSection(long total, StoredForm.Header lattice) {
        if (total < TAG_BYTES) throw new IllegalArgumentException("truncated exact block facts");
        length = total - TAG_BYTES;
        this.lattice = lattice;
        bytes = new StoredPages(length, lattice != null);
    }

    static BlockFacts read(FactsInput input, StoredForm.Header lattice) throws IOException {
        var section = new BlockSection(input.remaining(), lattice);
        input.getBytes(section.tag, 0, TAG_BYTES);
        section.arrived(TAG_BYTES);
        int checked = 0;
        for (int page = 0; page < section.bytes.pages.length; page++) {
            section.arrived(TAG_BYTES + section.bytes.read(input, page));
            for (; checked < section.ready(); checked++) section.check(checked);
        }
        return section.finish();
    }

    /** Several threads can bring in different bytes at once. */
    void put(long at, byte[] piece, int offset, int size) {
        int head = (int) Math.clamp(TAG_BYTES - at, 0, size);
        if (head > 0) System.arraycopy(piece, offset, tag, (int) at, head);
        if (size > head) bytes.put(at + head - TAG_BYTES, piece, offset + head, size - head);
    }

    /** One thread at a time. All bytes in front of the end have been brought in. */
    void arrived(long end) {
        if (rows == null) {
            if (end < TAG_BYTES) return;
            begin();
        }
        long there = end - TAG_BYTES;
        while (found < count) {
            long at = rows.position();
            if (there - at < COLUMN_BYTES) return;
            long row = BlockFacts.storedRowBytes(bytes.pages, at);
            if (Math.multiplyExact((long) count - found - 1, COLUMN_BYTES) + minimumTail > length - at - row) {
                throw BlockFacts.invalidCounts();
            }
            if (there - at < row) return;
            rows.add(BlockFacts.wide(bytes.pages, at), row);
            found++;
        }
    }

    private void begin() {
        int stored = (tag[0] & 255) << 24 | (tag[1] & 255) << 16 | (tag[2] & 255) << 8 | tag[3] & 255;
        count = stored < 0 ? ~stored : stored;
        minimumTail = stored < 0 ? BlockFacts.MIN_RUN_SECTION_BYTES : 0;
        if (stored == 0 || Math.multiplyExact((long) count, COLUMN_BYTES) + minimumTail > length) {
            throw new IllegalArgumentException("invalid exact block column count");
        }
        rows = lattice == null ? new Table(count, bytes) : new BlockPages.Builder(count, bytes, lattice);
    }

    int ready() { return rows == null ? 0 : rows.ready(); }
    int stepBatches() { return rows == null ? 1 : rows.stepBatches(); }

    /** The bytes that are let go when their rows have been checked, and those of the runs, which stay. */
    long passingBytes() { return lattice == null ? 0 : bytes.heldBytes(); }

    void check(int batch) {
        var part = rows.check(batch);
        synchronized (this) {
            extent = extent == null ? part : new BlockFacts.Extent(Math.min(extent.minX(), part.minX()), Math.min(extent.minZ(), part.minZ()),
                Math.max(extent.maxX(), part.maxX()), Math.max(extent.maxZ(), part.maxZ()));
        }
    }

    /** Checks so many rows in their order, hands each to the consumer and returns the box around them. */
    static BlockFacts.Extent checkRows(ByteBuffer[] pages, long from, int count, Consumer<BlockFacts.Column> valid) {
        int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE, south = 0;
        int north = BlockWindow.z(BlockFacts.wide(pages, from));
        for (int row = 0; row < count; row++) {
            var column = BlockFacts.storedRow(pages, from);
            left = Math.min(left, column.x());
            right = Math.max(right, column.x());
            south = column.z();
            valid.accept(column);
            from += BlockFacts.storedRowBytes(pages, from);
        }
        return new BlockFacts.Extent(left, north, right, south);
    }

    /** After all bytes have arrived and all batches are checked. */
    BlockFacts finish() {
        if (rows == null || found != count) throw new IllegalArgumentException("truncated exact block facts");
        long end = rows.position();
        var facts = rows.finish(extent);
        if (minimumTail != 0) return facts.withStoredRuns(bytes.pages, end, length);
        if (end != length) throw new IllegalArgumentException("trailing adaptive facts data");
        return facts;
    }

    /** The rows as the table that a writer makes of them. */
    private static final class Table implements Rows {
        /** A whole group of the table, whose addresses are settled when its last row is found. */
        private static final int BATCH_ROWS = BlockFacts.PAGE_ROWS;

        private final BlockFacts.Packer table;
        private final StoredPages bytes;
        private final int count;
        private int added;

        Table(int count, StoredPages bytes) {
            this.count = count;
            this.bytes = bytes;
            table = new BlockFacts.Packer(count, BlockCompositionAssembly.Lease.none(), "block-columns");
        }

        @Override public long position() { return table.position; }

        @Override public void add(long key, long length) {
            table.inPlace(key, length);
            added++;
        }

        @Override public int ready() { return added == count ? Math.ceilDiv(count, BATCH_ROWS) : added / BATCH_ROWS; }
        @Override public int stepBatches() { return STEP_ROWS / BATCH_ROWS; }

        @Override public BlockFacts.Extent check(int batch) {
            int from = batch * BATCH_ROWS;
            return checkRows(bytes.pages, table.address(from), Math.min(BATCH_ROWS, count - from), row -> {});
        }

        @Override public BlockFacts finish(BlockFacts.Extent extent) { return table.finish(bytes.pages, extent); }
    }
}
