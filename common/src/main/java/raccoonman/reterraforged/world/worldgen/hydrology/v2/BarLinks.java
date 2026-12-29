package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * Temporary connections for a padded tile. Only the winner of the full wet search can use a
 * column. Ties go to the first segment in index order in both the section and the outward walk.
 */
public final class BarLinks {
    private static final class Page {
        final Object reader;
        // Two bits per block in one chunk. Zero is unknown, one connected, two detached.
        final long[] bits = new long[8];

        Page(Object reader) { this.reader = reader; }
    }

    private final int left, north, side;
    private final Page[] pages;

    /** Origin in blocks and padded side in chunks. Allocate a page only when a bar needs it. */
    public BarLinks(int left, int north, int side) {
        this.left = left;
        this.north = north;
        this.side = side;
        pages = new Page[side * side];
    }

    /** Each fill owns a disjoint chunk rectangle. Composition owns them all after the fills join. */
    public void bind(Object scratch, int x, int z, int endX, int endZ) {
        if (scratch instanceof BlockSample out) out.bars = new Walk(x, z, endX, endZ);
    }

    final class Walk {
        private final int x0, z0, x1, z1;
        private int[] path;
        private int count;
        double direct;

        Walk(int x, int z, int endX, int endZ) {
            x0 = left + 16 * x;
            z0 = north + 16 * z;
            x1 = left + 16 * endX;
            z1 = north + 16 * endZ;
        }

        int slot(Object reader, int x, int z) {
            // A seal or a step can cross into another task. Check before reading even the page reference.
            if (x < x0 || z < z0 || x >= x1 || z >= z1) return -1;
            int dx = x - left, dz = z - north;
            int page = (dz >> 4) * side + (dx >> 4);
            Page p = pages[page];
            if (p == null) pages[page] = new Page(reader);
            else if (p.reader != reader) return -1;
            return (page << 8) | ((dz & 15) << 4) | (dx & 15);
        }

        int answer(int slot) {
            return (int) (pages[slot >>> 8].bits[(slot >>> 5) & 7] >>> (2 * (slot & 31))) & 3;
        }

        void remember(int slot) {
            if (path == null) path = new int[16];
            if (count == path.length) path = Arrays.copyOf(path, 2 * count);
            path[count++] = slot;
        }

        boolean finish(boolean connected) {
            long code = connected ? 1 : 2;
            while (count > 0) {
                int slot = path[--count];
                pages[slot >>> 8].bits[(slot >>> 5) & 7] |= code << (2 * (slot & 31));
            }
            return connected;
        }
    }
}
