package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.COLUMN_BYTES;

/**
 * The block section of a stored payload: a count, the rows and perhaps the unattached runs. The canonical bytes of a row are what a
 * table keeps, so they stay in the pages they arrive in. arrived() finds the rows from their headers, check() looks into them.
 */
final class BlockSection {
    /** A whole group of the table, whose addresses are settled when its last row is found. */
    private static final int BATCH_ROWS = BlockFacts.PAGE_ROWS;
    private static final int TAG_BYTES = Integer.BYTES;

    private final byte[] tag = new byte[TAG_BYTES];
    private final long length; // Without the tag.
    private final StoredPages bytes;
    private BlockFacts.Packer table;
    private int count, found, minimumTail;
    private int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

    BlockSection(long total) {
        if (total < TAG_BYTES) throw new IllegalArgumentException("truncated exact block facts");
        length = total - TAG_BYTES;
        bytes = new StoredPages(length);
    }

    static BlockFacts read(FactsInput input) throws IOException {
        var section = new BlockSection(input.remaining());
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
        if (table == null) {
            if (end < TAG_BYTES) return;
            begin();
        }
        long there = end - TAG_BYTES;
        while (found < count) {
            long at = table.position;
            if (there - at < COLUMN_BYTES) return;
            long row = BlockFacts.storedRowBytes(bytes.pages, at);
            if (Math.multiplyExact((long) count - found - 1, COLUMN_BYTES) + minimumTail > length - at - row) {
                throw BlockFacts.invalidCounts();
            }
            if (there - at < row) return;
            table.inPlace(BlockFacts.wide(bytes.pages, at), row);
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
        table = new BlockFacts.Packer(count, BlockCompositionAssembly.Lease.none(), "block-columns");
    }

    /** Batches of rows that can be checked, each once, in any order and by any thread. */
    int ready() { return found == count ? Math.ceilDiv(count, BATCH_ROWS) : found / BATCH_ROWS; }

    void check(int batch) {
        int from = batch * BATCH_ROWS, to = Math.min(count, from + BATCH_ROWS);
        int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE;
        long first = table.address(from), at = first;
        int north = BlockWindow.z(BlockFacts.wide(bytes.pages, first)), south = north;
        for (int row = from; row < to; row++) {
            long key = BlockFacts.wide(bytes.pages, at);
            left = Math.min(left, BlockWindow.x(key));
            right = Math.max(right, BlockWindow.x(key));
            south = BlockWindow.z(key);
            BlockFacts.checkStoredRow(bytes.pages, at);
            at += BlockFacts.storedRowBytes(bytes.pages, at);
        }
        synchronized (this) {
            minX = Math.min(minX, left);
            maxX = Math.max(maxX, right);
            minZ = Math.min(minZ, north);
            maxZ = Math.max(maxZ, south);
        }
    }

    /** After all bytes have arrived and all batches are checked. */
    BlockFacts finish() {
        if (table == null || found != count) throw new IllegalArgumentException("truncated exact block facts");
        long end = table.position;
        var facts = table.finish(bytes.pages, count == 0 ? null : new BlockFacts.Extent(minX, minZ, maxX, maxZ));
        if (minimumTail != 0) return facts.withStoredRuns(bytes.pages, end, length);
        if (end != length) throw new IllegalArgumentException("trailing adaptive facts data");
        return facts;
    }
}
