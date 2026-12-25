package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

/** Stored bytes in the pages of a block table. A page exists as soon as one of its bytes has arrived, whatever length was declared. */
final class StoredPages {
    final ByteBuffer[] pages;
    private final long length;

    StoredPages(long length) {
        this.length = length;
        pages = new ByteBuffer[Math.toIntExact(Math.ceilDiv(length, BlockFacts.PAGE_BYTES))];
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
            }
            return pages[number];
        }
    }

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
