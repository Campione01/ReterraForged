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
        var cuts = new TreeMap<Integer, Cut>();
        var entries = new ArrayList<Entry>();
        if (!state.joinWetFringe || state.supply == null || state.alluvium == null) {
            return new Plan(cuts, entries);
        }
        for (int q = 0; q < flow.stackSize; q++) {
            if ((q & 0xffff) == 0) control.check();
            int node = flow.stack[q];
            if (!state.active(node) || state.lakeId[node] >= 0) continue;
            int receiver = flow.receiver[node];
            if (receiver < 0 || !state.active(receiver) || state.lakeId[receiver] >= 0) continue;
            if (strictlyBelow(state.z[receiver], state.z[node])) continue;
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

    private static Cut cut(ErosionState s, ErosionParameters parameters, EpochDrainage topology,
                           int node, long basin, float target) {
        if (!s.active(node) || s.lakeId[node] >= 0 || (s.flags[node] & NodeFlags.LAKE_OUTLET) != 0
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
        float oldSupply = s.supply[node];
        float cover = (float) ((double) oldCover - drop);
        float supply = (float) ((double) oldSupply + drop);
        if (!(cover >= 0f) || (double) oldCover - cover != drop || (double) supply - oldSupply != drop) {
            return null;
        }
        float oldDeposit = s.deposited == null ? 0f : s.deposited[node];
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
                s.supply[i] = forward ? cut.supply : cut.oldSupply;
                if (s.deposited != null) s.deposited[i] = forward ? cut.deposit : cut.oldDeposit;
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
