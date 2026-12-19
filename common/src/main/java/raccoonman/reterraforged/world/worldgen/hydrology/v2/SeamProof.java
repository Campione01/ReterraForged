package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/** Batch output is live only during DrainageJoins, never part of the carried plates. */
final class SeamProof implements AutoCloseable {
    private static final String PART = "seam-proof";

    static final class Stats {
        long bytes, rounds, locked, searched, exhausted, expanded, propagated, recovery;
        long probes, popped, memoHits, initialLocked, initialSearched, initialExhausted;
    }

    static final class Slot {
        final float[] result;
        final float[] point = new float[1], ground = new float[1], water = new float[1];
        final byte[] type = new byte[1];
        long probes, popped, memoHits;

        Slot(int ports) {
            result = new float[2 * ports];
        }
    }

    final Stats stats = new Stats();
    final Slot[] slots;
    final boolean[] add;
    final int[] panels;
    private final Lease lease;

    SeamProof(RegionalSpill.Grid grid, int threads, Lease lease) {
        this.lease = lease;
        int batch = Math.min(32, Math.max(1, threads));
        int ports = SpillPerimeter.count(grid.edge());
        long slotBytes = Lease.array(8L * ports) + 4 * Lease.array(4) + 512;
        long bytes = Lease.array(grid.panels()) + Lease.array(4L * grid.panels())
            + Lease.array(8L * batch) + batch * slotBytes;
        lease.reserveRequired(PART, bytes);
        try {
            add = new boolean[grid.panels()];
            panels = new int[grid.panels()];
            slots = new Slot[batch];
            for (int i = 0; i < batch; i++) slots[i] = new Slot(ports);
            stats.bytes = bytes;
            lease.allocated(PART, bytes);
        } catch (RuntimeException | Error failure) {
            lease.releaseReserved(PART, bytes);
            throw failure;
        }
    }

    @Override public void close() {
        lease.retire(PART, stats.bytes);
    }
}
