package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** One coordinator. The largest flood window is reused in the account as the previous site goes out of scope. */
final class FanWorkspace implements AutoCloseable {
    static final String PART = "river-fans";
    private static final int BATCH = 64;
    private final BlockCompositionAssembly.Lease lease;
    private final long mask;
    private long reserved, window;

    FanWorkspace(SolveControl control, Lattice lattice) {
        lease = control.riverLease();
        mask = 32 + ErosionSolver.regions(control).array(8L * Math.ceilDiv(lattice.size, Long.SIZE));
        reserve(2 * mask + 1024);
    }

    private void reserve(long bytes) {
        lease.reserveRequired(PART, bytes);
        reserved += bytes;
    }

    // Candidate, sorted and selected references, retained fan and list growth.
    void candidate(int index) {
        if (index % BATCH == 0) reserve(160L * BATCH);
    }

    // Height, visited bit and one queued spill per cell, including queue growth.
    void window(int cells) {
        long bytes = 64L * cells;
        if (bytes > window) {
            reserve(bytes - window);
            window = bytes;
        }
    }

    long keep(int fans) {
        long retained = mask + 512 + 80L * fans;
        lease.allocated(PART, retained);
        reserved -= retained;
        return retained;
    }

    @Override public void close() { lease.releaseReserved(PART, reserved); }
}
