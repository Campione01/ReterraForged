package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Downstream caps on the actual read bed at rasterized centres, independent of water level. */
final class GorgeGrade {
    record Grades(Map<Long, Double> cuts, int centres, int links) {}

    private static final class Bed {
        final double original;
        double height;
        final Set<Bed> downstream = new HashSet<>(2);
        boolean queued = true;

        Bed(double height) {
            this.original = height;
            this.height = height;
        }
    }

    static Grades measure(FluvialReader reader, TerraceDrainage.HeightSource base, SolveControl control) {
        ChannelVectors v = reader.vectors();
        if (v.shoulder == null) return new Grades(Map.of(), 0, 0);

        var beds = new HashMap<Long, Bed>();
        var sample = new BlockSample();
        int links = 0;
        for (int stream = 0; stream < v.streamCount; stream++) {
            control.check();
            Bed upstream = null;
            for (int q = v.start[stream]; q + 1 < v.start[stream + 1]; q++) {
                if (!Float.isFinite(v.shoulder[q]) || !Float.isFinite(v.shoulder[q + 1])) {
                    upstream = null;
                    continue;
                }
                double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
                // Half-block spacing never skips a raster column between successive projections.
                int steps = Math.max(1, (int) Math.ceil(2 * Math.hypot(dx, dz)));
                for (int k = 0; k <= steps; k++) {
                    int x = (int) Math.round(v.x[q] + dx * k / steps);
                    int z = (int) Math.round(v.z[q] + dz * k / steps);
                    float raw = base.height(x, z);
                    if (!Float.isFinite(raw)) { upstream = null; continue; }
                    reader.sample(x, z, raw, sample);
                    if (sample.landform != BlockSample.CHANNEL || sample.entrenched != stream) {
                        upstream = null;
                        continue;
                    }
                    Bed next = beds.get(DrainageJoins.key(x, z));
                    if (next == null) {
                        next = new Bed(sample.bed);
                        beds.put(DrainageJoins.key(x, z), next);
                    }
                    if (upstream != null && upstream != next && upstream.downstream.add(next)) links++;
                    upstream = next;
                }
            }
        }
        // Shared columns and repeated projections impose the same upper bound on every downstream branch.
        var active = new ArrayDeque<>(beds.values());
        while (!active.isEmpty()) {
            Bed bed = active.removeFirst();
            bed.queued = false;
            for (Bed downstream : bed.downstream) {
                if (downstream.height <= bed.height) continue;
                downstream.height = bed.height;
                if (!downstream.queued) {
                    downstream.queued = true;
                    active.addLast(downstream);
                }
            }
        }
        var cuts = new HashMap<Long, Double>();
        for (var entry : beds.entrySet()) {
            Bed bed = entry.getValue();
            if (bed.height < bed.original) cuts.put(entry.getKey(), bed.height);
        }
        return new Grades(cuts, beds.size(), links);
    }
}
