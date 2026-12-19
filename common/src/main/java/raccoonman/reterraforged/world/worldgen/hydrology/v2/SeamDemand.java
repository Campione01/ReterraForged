package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.StringJoiner;
import java.util.concurrent.atomic.AtomicLong;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/**
 * Attempt-local T2 evidence. Only REQUEST rows carry charges. PANEL rows are
 * reason sets and have zero cost. A physical cache hit pays for reading, never
 * for the original generation a second time. No filtered placement tiles are
 * used in this stage. A point is logged only when the raw sampler is invoked.
 */
public final class SeamDemand implements AutoCloseable {
    public enum Reason {
        GORGE, PREFETCH, SELECTED, DRY_RIM, BEFORE_CUT, AFTER_CUT, CAPACITY, PROPAGATION,
        RECOVERY_BUILD, FILL, MARGIN, ENCLOSURE, ROUTE
    }
    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private static final String PART = "seam-trace";
    private final RegionalSpill.Grid grid;
    private final long[] seen;
    private final int[] reasons;
    private final BufferedWriter writer;
    private final Lease lease;
    private final long charge;
    private Reason frameReason;
    private long requests, unique, generated, used, dependency, hits, threadNs;
    private boolean[] selected;

    static SeamDemand open(RegionalSpill.Grid grid, DrainageJoins.ProofOwner owner) {
        if (!Boolean.getBoolean("bench.t2Features") || !Boolean.getBoolean("rtf.fluvial.publicationMetrics")) return null;
        int words = Math.toIntExact(Math.ceilDiv((long) grid.width() * grid.height(), 64L));
        long bytes = Lease.array(words * 8L) + Lease.array(grid.panels() * 4L) + (128L << 10);
        Lease lease = owner.proofLease();
        lease.reserveRequired(PART, bytes);
        BufferedWriter writer = null;
        try {
            writer = owner.openSeamTrace();
            var demand = new SeamDemand(grid, words, lease, bytes, writer);
            lease.allocated(PART, bytes);
            return demand;
        } catch (RuntimeException | Error failure) {
            try {
                if (writer != null) writer.close();
            } catch (IOException | RuntimeException | Error cleanup) {
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
            try {
                lease.releaseReserved(PART, bytes);
            } catch (RuntimeException | Error cleanup) {
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    SeamDemand(RegionalSpill.Grid grid, int words, Lease lease, long charge, BufferedWriter writer) {
        this.grid = grid;
        this.writer = writer;
        this.lease = lease;
        this.charge = charge;
        seen = new long[words];
        reasons = new int[grid.panels()];
    }

    public long cpu() {
        return threads.isCurrentThreadCpuTimeSupported() ? threads.getCurrentThreadCpuTime() : 0;
    }

    /** One writer per attempt. Independent row tasks contribute once to their physical frame. */
    public static final class Frame {
        private final AtomicLong cpu = new AtomicLong();
        public void add(long elapsed) { cpu.addAndGet(elapsed); }
    }

    void selection(boolean[] selected) { this.selected = selected; }
    void reason(Reason reason) { frameReason = reason; }

    private int panel(int x, int z) {
        int tx = Math.min(grid.tilesX() - 1, (x - grid.x0()) / grid.stride());
        int tz = Math.min(grid.tilesZ() - 1, (z - grid.z0()) / grid.stride());
        return tz * grid.tilesX() + tx;
    }

    private int mark(int x, int z) {
        long at = (long) (z - grid.z0()) * grid.width() + x - grid.x0();
        int i = (int) (at >>> 6);
        long bit = 1L << at;
        if ((seen[i] & bit) != 0) return 0;
        seen[i] |= bit;
        return 1;
    }

    /** A query at a shared corner is within the initial footprint if any owner was selected. */
    private boolean outside(int x, int z) {
        int dx = x - grid.x0(), dz = z - grid.z0(), s = grid.stride();
        for (int b = Math.max(0, (dz - 1) / s); b <= Math.min(grid.tilesZ() - 1, dz / s); b++)
            for (int a = Math.max(0, (dx - 1) / s); a <= Math.min(grid.tilesX() - 1, dx / s); a++)
                if (selected[b * grid.tilesX() + a]) return false;
        return true;
    }

    public void frame(int x, int z, int edge, float[] values, boolean hit, boolean prefetch, Frame cost) {
        Reason why = prefetch ? Reason.PREFETCH : frameReason;
        int finite = 0, fresh = 0, extra = 0;
        int p = panel(x, z);
        boolean external = !selected[p];
        for (int i = 0; i < edge * edge; i++) {
            if (!Float.isFinite(values[i])) continue;
            finite++;
            int a = i % edge, b = i / edge;
            int first = mark(x + a, z + b);
            fresh += first;
            if (first != 0 && external && (a > 0 && b > 0 && a + 1 < edge && b + 1 < edge || outside(x + a, z + b)))
                extra++;
        }
        record(p, x, z, edge, why, hit, prefetch ? 0 : finite, extra, hit ? 0 : finite, fresh, cost.cpu.get());
    }

    TerraceDrainage.HeightSource points(TerraceDrainage.HeightSource source, Reason why) {
        return (x, z) -> {
            long start = cpu();
            float raw = source.height(x, z);
            long cost = cpu() - start;
            synchronized (this) {
                int valid = Float.isFinite(raw) ? 1 : 0;
                int fresh = valid == 0 ? 0 : mark(x, z);
                int extra = fresh != 0 && why != Reason.GORGE && outside(x, z) ? 1 : 0;
                record(panel(x, z), x, z, 1, why, false, valid, extra, valid, fresh, cost);
            }
            return raw;
        };
    }

    private void record(int p, int x, int z, int edge, Reason why, boolean hit,
                        int consumed, int extra, int computed, int fresh, long cost) {
        reasons[p] |= 1 << why.ordinal();
        requests++;
        if (hit) hits++;
        unique += fresh;
        used += consumed;
        dependency += extra;
        generated += computed;
        threadNs += cost;
        try {
            writer.write("REQUEST\t" + p + "\t" + x + "\t" + z + "\t" + edge + "\t" + why + "\t" + (hit ? 1 : 0)
                + "\t" + consumed + "\t" + extra + "\t" + computed + "\t" + fresh + "\t" + cost + "\n");
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    @Override public void close() {
        try (writer) {
            for (int p = 0; p < reasons.length; p++) {
                if (reasons[p] == 0) continue;
                StringJoiner names = new StringJoiner("|");
                for (Reason r : Reason.values()) if ((reasons[p] & (1 << r.ordinal())) != 0) names.add(r.name());
                int x = grid.x0() + p % grid.tilesX() * grid.stride();
                int z = grid.z0() + p / grid.tilesX() * grid.stride();
                writer.write("PANEL\t" + p + "\t" + x + "\t" + z + "\t" + grid.edge() + "\t" + names
                    + "\t0\t0\t0\t0\t0\t0\n");
            }
            System.err.println("RTF_SEAM_DEMAND requests=" + requests + " hits=" + hits + " used=" + used
                + " evaluated=" + generated + " unique=" + unique + " dependency=" + dependency + " threadNs=" + threadNs);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        } finally {
            lease.retire(PART, charge);
        }
    }
}
