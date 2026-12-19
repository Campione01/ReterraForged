package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.management.ManagementFactory;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import com.google.gson.Gson;

/** Bench diagnostics, owned by the calling coordinator. No values participate in the solve. */
final class SeamMetrics {
    private static final class Phase {
        long wallNs, processNs, coordinatorNs;
    }

    private final java.lang.management.ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private final com.sun.management.OperatingSystemMXBean os =
        ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean bean ? bean : null;
    private final Map<Long, Long> leaves = new HashMap<>();
    private final Map<String, Phase> phases = new LinkedHashMap<>();
    private Phase phase;
    private long wall, process, coordinator;
    int workerIds;
    long frames;
    RegionalSpill.Counts counts;

    SeamMetrics() {
        sampleLeaves();
        phase(null);
    }

    private long sampleLeaves() {
        if (!threads.isThreadCpuTimeSupported() || !threads.isThreadCpuTimeEnabled()) return -1;
        for (var info : threads.getThreadInfo(threads.getAllThreadIds(), 0)) {
            if (info == null || !info.getThreadName().startsWith("RTF-Hydrology-Leaf-")) continue;
            long id = info.getThreadId(), cpu = threads.getThreadCpuTime(id);
            if (cpu >= 0) leaves.put(id, cpu);
        }
        workerIds = leaves.size();
        return leaves.values().stream().mapToLong(Long::longValue).sum();
    }

    private long initialWorkers;

    void phase(String name) {
        long w = System.nanoTime(), p = os == null ? 0 : os.getProcessCpuTime();
        long c = threads.isCurrentThreadCpuTimeSupported() ? threads.getCurrentThreadCpuTime() : 0;
        if (phase != null) {
            phase.wallNs += w - wall;
            phase.processNs += p - process;
            phase.coordinatorNs += c - coordinator;
        } else {
            initialWorkers = leaves.values().stream().mapToLong(Long::longValue).sum();
        }
        wall = w;
        process = p;
        coordinator = c;
        phase = phases.computeIfAbsent(name == null ? "other" : name, ignored -> new Phase());
    }

    SeamProof.Stats proof;
    SeamDemand demand;

    void report() {
        phase(null);
        long workers = sampleLeaves();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("counts", counts);
        out.put("frames", frames);
        out.put("proof", proof);
        out.put("phases", phases);
        out.put("wallNs", phases.values().stream().mapToLong(t -> t.wallNs).sum());
        out.put("processNs", phases.values().stream().mapToLong(t -> t.processNs).sum());
        out.put("coordinatorNs", phases.values().stream().mapToLong(t -> t.coordinatorNs).sum());
        out.put("workerNs", workers < 0 || workerIds == 0 ? -1 : workers - initialWorkers);
        out.put("workerIds", workerIds);
        System.err.println("RTF_SEAMS " + new Gson().toJson(out));
    }
}
