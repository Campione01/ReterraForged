package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/** Two fixed-size int vectors. The tail page is exact and a drained heap can be
 * lent to the other surface without retaining either surface's levels. */
final class SpillQueuePages implements AutoCloseable {
    private static final String PART = "spill-queue";
    private static final int SHIFT = 14;
    static final int SIZE = 1 << SHIFT;
    private static final int MASK = SIZE - 1;

    private final Lease lease;
    private final long bytes;
    private final int[][] ids, positions;

    static long bytes(int capacity) {
        int count = Math.ceilDiv(capacity, SIZE);
        long vector = Lease.array(8L * count) + (capacity / SIZE) * Lease.array(4L * SIZE);
        if ((capacity & MASK) != 0) vector += Lease.array(4L * (capacity & MASK));
        return 256L + 2 * vector;
    }

    SpillQueuePages(int capacity, Lease lease) {
        this.lease = lease;
        bytes = bytes(capacity);
        lease.reserveRequired(PART, bytes);
        try {
            ids = new int[Math.ceilDiv(capacity, SIZE)][];
            positions = new int[ids.length][];
            for (int p = 0; p < ids.length; p++) {
                int n = Math.min(SIZE, capacity - (p << SHIFT));
                ids[p] = new int[n];
                positions[p] = new int[n];
            }
            lease.allocated(PART, bytes);
        } catch (RuntimeException | Error failure) {
            lease.releaseReserved(PART, bytes);
            throw failure;
        }
    }

    void reset() {
        for (int[] page : positions) Arrays.fill(page, 0);
    }

    int id(int at) { return ids[at >>> SHIFT][at & MASK]; }

    void put(int at, int id) {
        ids[at >>> SHIFT][at & MASK] = id;
        positions[id >>> SHIFT][id & MASK] = at + 1;
    }

    // Zero is unseen, positive is heap index + 1, negative is final.
    int position(int id) { return positions[id >>> SHIFT][id & MASK]; }
    void settle(int id) { positions[id >>> SHIFT][id & MASK] = -1; }

    @Override public void close() {
        lease.retire(PART, bytes);
    }
}
