package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.LinkedHashMap;
import java.util.Map;

/** Accumulated wall time per named stage, in insertion order. */
public final class StageTimer {
    private final Map<String, Long> nanos = new LinkedHashMap<>();
    private String current;
    private long started;

    public void start(String stage) {
        stop();
        current = stage;
        started = System.nanoTime();
    }

    public void stop() {
        if (current == null) return;
        nanos.merge(current, System.nanoTime() - started, Long::sum);
        current = null;
    }

    /** Loads accumulated seconds per stage (used to sum several solves). */
    public void preset(Map<String, Double> seconds) {
        for (Map.Entry<String, Double> e : seconds.entrySet()) nanos.merge(e.getKey(), (long) (e.getValue() * 1e9), Long::sum);
    }

    public Map<String, Double> seconds() {
        Map<String, Double> out = new LinkedHashMap<>();
        for (Map.Entry<String, Long> e : nanos.entrySet()) out.put(e.getKey(), e.getValue() / 1e9);
        return out;
    }

    public double total() {
        long t = 0;
        for (long v : nanos.values()) t += v;
        return t / 1e9;
    }
}
