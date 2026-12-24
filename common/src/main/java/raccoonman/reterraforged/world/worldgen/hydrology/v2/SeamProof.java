package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.ArrayBlockingQueue;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/** Batch output is live only during DrainageJoins, never part of the carried plates. */
final class SeamProof implements AutoCloseable {
    private static final String PART = "seam-proof";

    static final class Stats {
        long bytes, rounds, locked, searched, exhausted, expanded, propagated, recovery;
        long probes, popped, memoHits, initialLocked, initialSearched, initialExhausted;
        /** Windows read on both surfaces to find the panels that differ, and those panels. */
        long windows, differing;
        /** Search tasks of the certification. A panel has at least one on each surface with a dry column. */
        long tasks;
    }

    /** One search task's answers for the cut columns of a panel. */
    static final class Slot {
        final int[] ids;
        final float[] levels;
        final float[] point = new float[1], ground = new float[1], water = new float[1];
        final byte[] type = new byte[1];
        long probes, popped, memoHits;

        Slot(int ports) {
            ids = new int[ports];
            levels = new float[ports];
        }
    }

    final Stats stats = new Stats();
    /** The columns of each selected panel at which the two forms can read differently. Null compares whole panels. */
    DrainageFootprint.Frame[] footprint;
    /** What the certification asks its owner for. Null without an owner. */
    SpillRoom room;
    private final ArrayBlockingQueue<Slot> slots;
    final boolean[] add;
    final int[] panels;
    private final Lease lease;

    SeamProof(RegionalSpill.Grid grid, int threads, Lease lease) {
        this.lease = lease;
        int batch = Math.min(RegionalSpill.BATCH, Math.max(1, threads));
        int ports = SpillPerimeter.count(grid.edge());
        long slotBytes = Lease.array(8L * ports) + 4 * Lease.array(4) + 512;
        long bytes = Lease.array(grid.panels()) + Lease.array(4L * grid.panels())
            + Lease.array(8L * batch) + batch * slotBytes;
        lease.reserveRequired(PART, bytes);
        try {
            add = new boolean[grid.panels()];
            panels = new int[grid.panels()];
            slots = new ArrayBlockingQueue<>(batch);
            for (int i = 0; i < batch; i++) slots.add(new Slot(ports));
            stats.bytes = bytes;
            lease.allocated(PART, bytes);
        } catch (RuntimeException | Error failure) {
            lease.releaseReserved(PART, bytes);
            throw failure;
        }
    }

    /** Coordinator only, see {@link SpillRoom#reserve}. */
    int reserve(int workers, int panels) {
        return room == null ? workers : room.reserve(workers, panels);
    }

    /** A pool with more workers than this proof was made for has no slot for each of them. */
    Slot take() {
        return slots.remove();
    }

    void give(Slot slot) {
        slots.add(slot);
    }

    @Override public void close() {
        lease.retire(PART, stats.bytes);
    }
}
