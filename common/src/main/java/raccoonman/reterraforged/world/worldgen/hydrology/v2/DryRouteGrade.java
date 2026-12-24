package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Realizes a representable dry flat-rank route using only paid, downstream cover cuts. */
final class DryRouteGrade {
    private DryRouteGrade() {}

    static Plan plan(ErosionState state, ErosionParameters parameters,
                     EpochDrainage topology, FlowRouting flow, SolveControl control) {
        return plan(state, parameters, topology, flow, control, null);
    }

    /** Workers only narrow the walk to its possible starts, in the flow's idle exit column. Null walks the whole stack. */
    static Plan plan(ErosionState state, ErosionParameters parameters,
                     EpochDrainage topology, FlowRouting flow, SolveControl control, RowParallel workers) {
        var cuts = new TreeMap<Integer, Cut>();
        var entries = new ArrayList<Entry>();
        if (!state.joinWetFringe || state.supply == null || state.alluvium == null) {
            return new Plan(cuts, entries);
        }
        int[] walk = flow.stack;
        int count = flow.stackSize;
        if (workers != null && workers.threads() > 1 && flow.exitScratch != null) {
            walk = flow.exitScratch;
            count = starts(state, flow, workers, walk);
            control.check();
        }
        for (int q = 0; q < count; q++) {
            if ((q & 0xffff) == 0) control.check();
            int node = walk[q];
            if (!start(state, flow, node)) continue;
            int receiver = flow.receiver[node];
            float inlet = height(state, cuts, node);
            float down = height(state, cuts, receiver);
            if (strictlyBelow(down, inlet) || down > Math.nextUp(inlet)
                || topology.spill(node) != topology.spill(receiver) || hasDescent(state, cuts, node)) continue;

            long basin = topology.basinKey(node);
            var trial = new TreeMap<Integer, Cut>();
            float upper = inlet;
            int step = receiver;
            while (step >= 0 && !strictlyBelow(height(state, cuts, step), upper)) {
                var cut = cut(state, parameters, topology, step, basin, Math.nextDown(upper));
                if (cut == null) break;
                trial.put(step, cut);
                upper = cut.after;
                step = flow.receiver[step];
            }
            if (step < 0 || !strictlyBelow(height(state, cuts, step), upper)) continue;
            cuts.putAll(trial);
            entries.add(new Entry(node, topology.spill(node), basin));
        }
        return new Plan(cuts, entries);
    }

    // The planned cuts are kept apart from the terrain, so no cut can add or remove a start.
    private static boolean start(ErosionState state, FlowRouting flow, int node) {
        if (!state.active(node) || state.lakeId.get(node) >= 0) return false;
        int receiver = flow.receiver[node];
        return receiver >= 0 && state.active(receiver) && state.lakeId.get(receiver) < 0
            && !strictlyBelow(state.z[receiver], state.z[node]);
    }

    // Collects the starts in stack order. A band that does not fill its slice ends it with -1.
    private static int starts(ErosionState state, FlowRouting flow, RowParallel workers, int[] out) {
        int size = flow.stackSize, bands = LakeEvolution.bands(size);
        workers.forTasks(bands, b -> {
            int put = LakeEvolution.edge(size, b, bands), end = LakeEvolution.edge(size, b + 1, bands);
            for (int q = put; q < end; q++) {
                int node = flow.stack[q];
                if (start(state, flow, node)) out[put++] = node;
            }
            if (put < end) out[put] = -1;
        });
        int count = 0;
        for (int b = 0; b < bands; b++) {
            int end = LakeEvolution.edge(size, b + 1, bands);
            for (int q = LakeEvolution.edge(size, b, bands); q < end && out[q] >= 0; q++) out[count++] = out[q];
        }
        return count;
    }

    private static Cut cut(ErosionState s, ErosionParameters parameters, EpochDrainage topology,
                           int node, long basin, float target) {
        if (!s.active(node) || s.lakeId.get(node) >= 0 || (s.flags[node] & NodeFlags.LAKE_OUTLET) != 0
            || topology.basinKey(node) != basin || !Float.isFinite(target)) {
            return null;
        }
        float before = s.z[node];
        double drop = (double) before - target;
        // Match incision's actual floor. The planed floor record is terrain history.
        if (!(drop > 0.0) || drop > parameters.epsilon || s.floorAt(node, target, before) != target) {
            return null;
        }

        float oldCover = s.alluvium[node];
        float oldSupply = s.supply.get(node);
        float cover = (float) ((double) oldCover - drop);
        float supply = (float) ((double) oldSupply + drop);
        if (!(cover >= 0f) || (double) oldCover - cover != drop || (double) supply - oldSupply != drop) {
            return null;
        }
        float oldDeposit = s.deposited == null ? 0f : s.deposited.get(node);
        double recovered = Math.min(oldDeposit, drop);
        float deposit = (float) ((double) oldDeposit - recovered);
        if ((double) oldDeposit - deposit != recovered || deposit > cover) return null;

        return new Cut(node, before, target, oldCover, cover, oldSupply, supply, oldDeposit, deposit,
            topology.spill(node), basin);
    }

    static boolean strictlyBelow(float down, float up) {
        return down < up;
    }

    private static float height(ErosionState s, Map<Integer, Cut> cuts, int node) {
        Cut cut = cuts.get(node);
        return cut == null ? s.z[node] : cut.after;
    }

    private static boolean hasDescent(ErosionState s, Map<Integer, Cut> cuts, int node) {
        float own = height(s, cuts, node);
        for (int offset : s.lattice.offset) {
            if (strictlyBelow(height(s, cuts, node + offset), own)) return true;
        }
        return false;
    }

    record Entry(int node, float spill, long basin) {}

    record Cut(int node, float before, float after, float oldCover, float cover, float oldSupply, float supply,
               float oldDeposit, float deposit, float spill, long basin) {
        double heightRemoved() { return (double) before - after; }
    }

    record Plan(TreeMap<Integer, Cut> cuts, List<Entry> entries) {
        void apply(ErosionState s, boolean forward) {
            for (Cut cut : cuts.values()) {
                int i = cut.node;
                s.z[i] = forward ? cut.after : cut.before;
                s.alluvium[i] = forward ? cut.cover : cut.oldCover;
                s.supply.set(i, forward ? cut.supply : cut.oldSupply);
                if (s.deposited != null) s.deposited.set(i, forward ? cut.deposit : cut.oldDeposit);
            }
        }

        void verify(ErosionState s, EpochDrainage topology) {
            for (Entry entry : entries) verifyNode(s, topology, entry.node, entry.spill, entry.basin);
            for (Cut cut : cuts.values()) verifyNode(s, topology, cut.node, cut.spill, cut.basin);
        }

        private static void verifyNode(ErosionState s, EpochDrainage topology, int node, float spill, long basin) {
            int receiver = topology.receiver(node);
            if (topology.basinKey(node) != basin || topology.spill(node) > spill || receiver < 0
                || !strictlyBelow(s.z[receiver], s.z[node])) {
                throw new IllegalStateException("dry grade changed the certified outlet, spill or descent at " + node);
            }
        }
    }
}
