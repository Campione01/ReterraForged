package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

/** Stored bytes in the pages of a block table. A page exists as soon as one of its bytes has arrived, whatever length was declared. */
final class StoredPages {
    final ByteBuffer[] pages;
    private final long length;
    /** Who still needs a page: the batches with bytes in it, and the thread that has not yet passed its end. Null when all pages stay. */
    private final AtomicIntegerArray users;
    private final AtomicInteger held = new AtomicInteger();

    StoredPages(long length) { this(length, false); }

    /** Passing pages are dropped when all batches with bytes in them have been handed over and released. */
    StoredPages(long length, boolean passing) {
        this.length = length;
        pages = new ByteBuffer[Math.toIntExact(Math.ceilDiv(length, BlockFacts.PAGE_BYTES))];
        users = passing ? new AtomicIntegerArray(pages.length) : null;
        for (int page = 0; passing && page < pages.length; page++) users.setPlain(page, 1);
    }

    /** Several threads can bring in different bytes at once. */
    void put(long at, byte[] bytes, int offset, int count) {
        while (count > 0) {
            int from = (int) (at & (BlockFacts.PAGE_BYTES - 1)), n = Math.min(count, BlockFacts.PAGE_BYTES - from);
            page((int) (at / BlockFacts.PAGE_BYTES)).put(from, bytes, offset, n);
            at += n;
            offset += n;
            count -= n;
        }
    }

    /** Brings in the bytes of one page. Returns the end of the page. */
    long read(FactsInput input, int number) throws IOException {
        long start = (long) number * BlockFacts.PAGE_BYTES;
        int n = (int) Math.min(BlockFacts.PAGE_BYTES, length - start);
        input.getBytes(page(number).array(), 0, n);
        return start + n;
    }

    private ByteBuffer page(int number) {
        synchronized (pages) {
            // Only a short table has less than a whole page, as the one that a writer makes.
            if (pages[number] == null) {
                pages[number] = ByteBuffer.allocate((int) (pages.length == 1 ? length : BlockFacts.PAGE_BYTES));
                held.getAndIncrement();
            }
            return pages[number];
        }
    }

    /** The bytes [from, to), which have all arrived, belong to a batch from now on. Batches follow each other from the first byte on. */
    void handOver(long from, long to) {
        for (int page = (int) (from / BlockFacts.PAGE_BYTES); page <= (to - 1) / BlockFacts.PAGE_BYTES; page++) {
            users.getAndIncrement(page);
            if ((page + 1L) * BlockFacts.PAGE_BYTES <= to) leave(page);
        }
    }

    /** The batch of these bytes needs them no more. */
    void release(long from, long to) {
        for (int page = (int) (from / BlockFacts.PAGE_BYTES); page <= (to - 1) / BlockFacts.PAGE_BYTES; page++) leave(page);
    }

    private void leave(int page) {
        if (users.decrementAndGet(page) != 0) return;
        pages[page] = null;
        held.getAndDecrement();
    }

    /** The bytes of all pages that have begun to arrive and are not dropped. */
    long heldBytes() { return (long) held.get() * BlockFacts.PAGE_BYTES; }

    /** The bytes [from, to), which have all arrived. */
    FactsInput input(long from, long to) {
        return FactsInput.open(new InputStream() {
            private long at = from;

            @Override public int read() throws IOException {
                if (at == to) throw new EOFException("truncated adaptive facts payload");
                return BlockFacts.octet(pages, at++);
            }

            @Override public int read(byte[] bytes, int offset, int count) {
                int start = (int) (at & (BlockFacts.PAGE_BYTES - 1));
                int n = (int) Math.min(count, Math.min(to - at, BlockFacts.PAGE_BYTES - start));
                pages[(int) (at / BlockFacts.PAGE_BYTES)].get(start, bytes, offset, n);
                at += n;
                return n;
            }
        }, to - from);
    }
}
