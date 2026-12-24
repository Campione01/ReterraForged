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
    public enum PortReason {
        INITIAL, CHANGED_EXTERNAL, UNCERTIFIED_BOUNDARY, RECOVERY, HOLE, RAISE_CAP, FINAL_TERRAIN, AUDIT_ONLY
    }

    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private static final String PART = "seam-trace";
    private final RegionalSpill.Grid grid;
    private final long[] seen;
    private final int[] reasons;
    private final byte[] portReasons;
    private final long[] searchBins = new long[32];
    private final long[] decreases = new long[2], settled = new long[2];
    private final int[] peak = new int[2];
    private long extraCpu, extraSearches;
    private long referenceExtra = -1;
    private final BufferedWriter writer;
    private final Lease lease;
    private final long charge;
    private Reason frameReason;
    private long requests, unique, generated, used, dependency, hits, threadNs;
    private boolean[] selected;

    static long workspaceBytes(RegionalSpill.Grid grid) {
        long words = Math.ceilDiv((long) grid.width() * grid.height(), 64L);
        return Lease.array(words * 8L) + Lease.array(grid.panels() * 4L)
            + Lease.array(grid.portCount()) + (128L << 10) + 1024;
    }

    static SeamDemand open(RegionalSpill.Grid grid, DrainageJoins.ProofOwner owner) {
        if (!Boolean.getBoolean("bench.t2Features") || !Boolean.getBoolean("rtf.fluvial.publicationMetrics")) return null;
        int words = Math.toIntExact(Math.ceilDiv((long) grid.width() * grid.height(), 64L));
        long bytes = workspaceBytes(grid);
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
        portReasons = new byte[grid.portCount()];
    }

    public long cpu() {
        return threads.isCurrentThreadCpuTimeSupported() ? threads.getCurrentThreadCpuTime() : 0;
    }

    /** One writer per attempt. Independent row tasks contribute once to their physical frame. */
    public static final class Frame {
        private final AtomicLong cpu = new AtomicLong();
        public void add(long elapsed) { cpu.addAndGet(elapsed); }
    }

    void selection(boolean[] selected) {
        this.selected = selected;
        for (int p = 0; p < selected.length; p++) {
            if (selected[p]) panelPorts(p, PortReason.INITIAL);
        }
    }

    // The coordinator attributes shared endpoints once per reason, across versions.
    void panelPorts(int panel, PortReason why) {
        int tx = panel % grid.tilesX(), tz = panel / grid.tilesX();
        for (int j = 0; j < 4 * grid.stride(); j++)
            port(grid.id(tx, tz, j), why);
    }

    /** Additional confirmed consumers (including E4) report at a coordinator barrier. */
    public void port(int worldX, int worldZ, PortReason why) {
        long x = (long) worldX - grid.x0(), z = (long) worldZ - grid.z0();
        if (x < 0 || z < 0 || x >= grid.width() || z >= grid.height()
                || x % grid.stride() != 0 && z % grid.stride() != 0)
            throw new IllegalArgumentException("Outside spill perimeter");
        port(grid.id((int) x, (int) z), why);
    }

    void port(int id, PortReason why) {
        portReasons[id] |= (byte) (1 << why.ordinal());
    }

    void solved(int surface, IndexedSpillQueue heap, int nodes) {
        peak[surface] = Math.max(peak[surface], heap.peak());
        decreases[surface] += heap.decreases();
        settled[surface] += nodes;
    }

    /** Workers own different cut ports, never the same corner. Only aggregate after sampling. */
    synchronized void searched(int id, long nodes, long elapsed) {
        if ((portReasons[id] & 1) != 0) return;
        extraSearches++;
        searchBins[Long.SIZE - Long.numberOfLeadingZeros(nodes)]++;
        if (elapsed < 0 || extraCpu < 0) extraCpu = -1;
        else extraCpu += elapsed;
    }

    long probeCpu() {
        return threads.isCurrentThreadCpuTimeSupported() ? threads.getCurrentThreadCpuTime() : -1;
    }

    /** Only the matching complete reference read set can establish q's denominator. */
    public void reference(boolean[] covered) {
        if (covered.length != grid.panels()) throw new IllegalArgumentException("Different reference grid");
        long total = 0;
        for (int id = 0; id < portReasons.length; id++) {
            if ((portReasons[id] & 1) != 0) continue;
            if (belongs(grid.portX(id), grid.portZ(id), covered)) total++;
        }
        referenceExtra = total;
    }

    record Ports(long initial, long extra, long auditOnly, long[] byReason) {}

    Ports ports() {
        int initial = 0, extra = 0, audit = 0;
        long[] counts = new long[PortReason.values().length];
        int auditBit = 1 << PortReason.AUDIT_ONLY.ordinal();
        for (byte reasons : portReasons) {
            int mask = Byte.toUnsignedInt(reasons);
            if (mask == 0) continue;
            if (mask == auditBit) audit++;
            else if ((mask & 1) != 0) initial++;
            else extra++;
            while (mask != 0) {
                counts[Integer.numberOfTrailingZeros(mask)]++;
                mask &= mask - 1;
            }
        }
        return new Ports(initial, extra, audit, counts);
    }

    private void reportPorts() {
        var counts = ports();
        var detail = new StringJoiner(" ");
        for (var reason : PortReason.values()) detail.add(reason + "=" + counts.byReason[reason.ordinal()]);
        System.err.println("RTF_SEAM_PORTS " + detail + " extraRequired=" + counts.extra + " auditOnly=" + counts.auditOnly
            + " referenceExtra=" + referenceExtra + " q=" + (referenceExtra > 0 ? (double) counts.extra / referenceExtra : "NA")
            + " extraSearches=" + extraSearches + " extraThreadNs=" + extraCpu + " nodeBins=" + java.util.Arrays.toString(searchBins)
            + " capacity=" + grid.portCount() + " peak=" + java.util.Arrays.toString(peak)
            + " decreases=" + java.util.Arrays.toString(decreases) + " settled=" + java.util.Arrays.toString(settled));
    }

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
        return !belongs(x - grid.x0(), z - grid.z0(), selected);
    }

    private boolean belongs(int dx, int dz, boolean[] panels) {
        int s = grid.stride();
        for (int b = Math.max(0, (dz - 1) / s); b <= Math.min(grid.tilesZ() - 1, dz / s); b++)
            for (int a = Math.max(0, (dx - 1) / s); a <= Math.min(grid.tilesX() - 1, dx / s); a++)
                if (panels[b * grid.tilesX() + a]) return true;
        return false;
    }

    public void frame(int x, int z, int edge, float[] values, boolean hit, boolean prefetch, Frame cost) {
        frame(prefetch ? Reason.PREFETCH : frameReason, x, z, edge, values, hit, prefetch, cost.cpu.get());
    }

    /** A square that a worker read through its own point sampler. The source does not report those itself. */
    void window(Reason why, int x, int z, int edge, float[] values, long cpu) {
        frame(why, x, z, edge, values, false, false, cpu);
    }

    private synchronized void frame(Reason why, int x, int z, int edge, float[] values, boolean hit, boolean prefetch,
                                    long cpu) {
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
        record(p, x, z, edge, why, hit, prefetch ? 0 : finite, extra, hit ? 0 : finite, fresh, cpu);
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
            writer.write(DiagnosticLine.join("REQUEST\t", p, "\t", x, "\t", z, "\t", edge, "\t", why, "\t", hit ? 1 : 0,
                "\t", consumed, "\t", extra, "\t", computed, "\t", fresh, "\t", cost, "\n"));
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
            reportPorts();
            System.err.println("RTF_SEAM_DEMAND requests=" + requests + " hits=" + hits + " used=" + used
                + " evaluated=" + generated + " unique=" + unique + " dependency=" + dependency + " threadNs=" + threadNs);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        } finally {
            lease.retire(PART, charge);
        }
    }
}
