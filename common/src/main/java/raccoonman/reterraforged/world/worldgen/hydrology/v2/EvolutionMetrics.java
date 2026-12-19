package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.LinkedHashMap;

/** Research counters for a synchronous island solve. Only the coordinator switches
 * phases, at barriers. Use the very same worker set as the bench stage receipt. */
public final class EvolutionMetrics {
    private static final boolean ENABLED = Boolean.getBoolean("rtf.fluvial.memoryMetrics")
        && Boolean.getBoolean("rtf.fluvial.publicationMetrics");
    private final ThreadMXBean bean;
    private final long[] workers;
    private final LinkedHashMap<String, long[]> totals = new LinkedHashMap<>();
    private long wall, driver, leaves;
    private String phase;

    EvolutionMetrics(ThreadMXBean bean) {
        this.bean = bean;
        workers = Arrays.stream(bean.getThreadInfo(bean.getAllThreadIds(), 0))
            .filter(info -> info != null && info.getThreadName().startsWith("RTF-Hydrology-Leaf-"))
            .mapToLong(java.lang.management.ThreadInfo::getThreadId).toArray();
    }

    private long team() {
        if (!bean.isThreadCpuTimeSupported() || !bean.isThreadCpuTimeEnabled()) return 0;
        long sum = 0;
        for (long id : workers) sum += Math.max(0L, bean.getThreadCpuTime(id));
        return sum;
    }

    private String switchTo(String next) {
        String before = phase;
        if (next == before) return before;
        long t = System.nanoTime(), d = currentCpu(bean), w = team();
        if (before != null) {
            long[] row = totals.computeIfAbsent(before, k -> new long[4]);
            row[0] += t - wall;
            row[1] += d - driver;
            row[2] += w - leaves;
            row[3]++;
        }
        wall = t;
        driver = d;
        leaves = w;
        phase = next;
        return before;
    }

    static EvolutionMetrics begin(RowParallel rows) {
        if (!ENABLED) return null;
        var clock = new EvolutionMetrics(ManagementFactory.getThreadMXBean());
        rows.evolutionMetrics = clock;
        clock.switchTo("other");
        return clock;
    }

    static String mark(RowParallel rows, String name) {
        if (!ENABLED || rows == null || rows.evolutionMetrics == null) return null;
        return rows.evolutionMetrics.switchTo(name);
    }

    public static String admission(EvolutionMetrics clock, String name) {
        return clock == null ? null : clock.switchTo(name);
    }

    void finish() {
        switchTo(null);
        totals.forEach((name, row) -> System.err.println("RTF_EPOCH_COST " + name + " " + row[0]
            + " " + row[1] + " " + row[2] + " " + row[3] + " " + workers.length));
    }

    static long startCoverage() { return ENABLED ? System.nanoTime() : 0L; }

    static void coverage(long start, long cpu, AdaptiveDrainage.Snapshot flow) {
        if (ENABLED) System.err.println("RTF_COVERAGE_COST " + (System.nanoTime() - start) + " "
            + (coordinator() - cpu) + " " + flow.nodeCount());
    }

    static long threadCpu() {
        var clock = ManagementFactory.getThreadMXBean();
        return clock.isCurrentThreadCpuTimeSupported() ? clock.getCurrentThreadCpuTime() : -1;
    }

    static long coordinator() {
        return ENABLED ? currentCpu(ManagementFactory.getThreadMXBean()) : 0L;
    }

    private static long currentCpu(ThreadMXBean clock) {
        return clock.isCurrentThreadCpuTimeSupported() && clock.isThreadCpuTimeEnabled()
            ? Math.max(0L, clock.getCurrentThreadCpuTime()) : 0L;
    }
}
