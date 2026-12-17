package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/** Area and route evidence from the exact coarse graph on each side of a trial. */
final class CaptureEvidence {
    private static final double RUNOFF_RELATIVE_TOLERANCE = 0.0005;

    record Result(long oldOutlet, long newOutlet, Round6Contracts.Span former, Round6Contracts.Span current,
                  double formerArea, double movedArea, double totalGeometric, double totalWeighted,
                  double outletMovedGeometric, double outletMovedWeighted, float oldMouthBed, float newMouthBed) {}

    private record Outlet(int node, long key, Round6Contracts.Terminal terminal, long cells, double weighted) {}

    /** Reused across all refusals against the same exact epoch surface. */
    static final class Baseline {
        private final Round6Contracts.EpochKey epoch;
        private final int[] roots;
        private final List<Outlet> outlets;
        private final float[] lakeSpills;
        private final double cellArea;
        private final long cells;
        private final double weighted;

        Baseline(ErosionState state, Round6Contracts.Topology flow, SolveControl control) {
            epoch = flow.key();
            cellArea = state.lattice.cellArea();
            roots = new int[flow.nodeCount()];
            Arrays.fill(roots, -1);
            lakeSpills = new float[state.lakeCount];
            Arrays.fill(lakeSpills, Float.NEGATIVE_INFINITY);
            var registered = new ArrayList<Outlet>();
            long volume = 0;
            double runoff = 0.0;
            for (int q = 0; q < flow.orderedCount(); q++) {
                if ((q & 4095) == 0) control.check();
                int node = flow.downstreamFirst(q);
                int receiver = flow.receiver(node);
                if (receiver < 0) {
                    var terminal = flow.terminal(node);
                    long count = cellCount(flow.geometricArea(node), cellArea);
                    double area = flow.weightedArea(node);
                    if (terminal == Round6Contracts.Terminal.NONE || count <= 0 || !Double.isFinite(area) || area < 0.0) {
                        throw new IllegalStateException("invalid pre-capture outlet at node " + node);
                    }
                    roots[node] = node;
                    registered.add(new Outlet(node, flow.nodeKey(node), terminal, count, area));
                    volume += count;
                    runoff += area;
                } else {
                    roots[node] = roots[receiver];
                    if (roots[node] < 0) throw new IllegalStateException("invalid pre-capture receiver order");
                    int lake = state.lakeId[node];
                    if (lake >= 0) lakeSpills[lake] = Math.max(lakeSpills[lake], flow.spill(node));
                }
            }
            if (volume != state.activeCount || !Double.isFinite(runoff)) {
                throw new IllegalStateException("incomplete pre-capture outlet area");
            }
            cells = volume;
            weighted = runoff;
            outlets = List.copyOf(registered);
        }

        Before snapshot(ErosionState state, Round6Contracts.Topology flow, int victim, long oldOutlet,
                        SolveControl control) {
            Path former = path(state, flow, victim, oldOutlet, control);
            if (former == null) return null;
            var donors = new BitSet();
            long donorCount = 0;
            for (int q = 0; q < flow.orderedCount(); q++) {
                if ((q & 4095) == 0) control.check();
                int node = flow.downstreamFirst(q);
                int receiver = flow.receiver(node);
                if (node == victim || (receiver >= 0 && donors.get(receiver))) {
                    donors.set(node);
                    donorCount++;
                }
            }
            if (donorCount == 0 || donorCount * cellArea != flow.geometricArea(victim)) {
                throw new IllegalStateException("incomplete former capture donor area");
            }
            return new Before(this, victim, flow.nodeKey(victim), former, donors, donorCount);
        }

        boolean verifiedLakes(ErosionState state, Round6Contracts.Topology flow, SolveControl control) {
            if (lakeSpills.length != state.lakeCount) return false;
            if (lakeSpills.length == 0) return true;
            for (int q = 0; q < flow.orderedCount(); q++) {
                if ((q & 4095) == 0) control.check();
                int node = flow.downstreamFirst(q);
                int lake = state.lakeId[node];
                if (lake < 0) continue;
                int receiver = flow.receiver(node);
                int outlet = state.lakeOutlet[lake];
                if (receiver < 0 || outlet < 0 || (state.lakeId[receiver] != lake && receiver != outlet)
                    || flow.basinKey(outlet) != flow.basinKey(node) || flow.spill(node) > lakeSpills[lake]
                    || state.groundAt(node) > state.lakeLevel[lake]) return false;
            }
            return true;
        }
    }

    static final class Before {
        private final Baseline baseline;
        private final int victim;
        private final long victimKey;
        private final Path former;
        private final BitSet donors;
        private final long donorCount;

        Before(Baseline baseline, int victim, long victimKey, Path former, BitSet donors, long donorCount) {
            this.baseline = baseline;
            this.victim = victim;
            this.victimKey = victimKey;
            this.former = former;
            this.donors = donors;
            this.donorCount = donorCount;
        }

        float mouthBed() { return former.mouthBed; }

        Result validate(ErosionState state, Round6Contracts.Topology flow, Path current, SolveControl control) {
            if (!baseline.epoch.equals(flow.key()) || baseline.roots.length != flow.nodeCount()
                || victimKey != flow.nodeKey(victim)) throw new IllegalArgumentException("capture comparison changed layout");
            if (former.outlet == current.outlet || !(current.mouthBed < former.mouthBed)) return null;

            // The full exact reroute may bring in more divide cells than the old donor subtree.
            // Every transfer must still go from the checked old outlet to the checked new outlet.
            long transferred = 0;
            long owned = 0;
            double runoff = 0.0;
            for (int q = 0; q < flow.orderedCount(); q++) {
                if ((q & 4095) == 0) control.check();
                int node = flow.downstreamFirst(q);
                if (!flow.owned(node)) continue;
                owned++;
                int formerRoot = baseline.roots[node];
                if (formerRoot < 0) return null;
                long prior = flow.nodeKey(formerRoot);
                long after = flow.basinKey(node);
                if (prior == after) {
                    if (donors.get(node)) return null;
                } else {
                    if (prior != former.outlet || after != current.outlet) return null;
                    transferred++;
                    runoff += baseline.cellArea * state.runoff[node];
                }
            }
            if (owned != baseline.cells || transferred < donorCount || !Double.isFinite(runoff)) return null;

            long total = 0;
            double weighted = 0.0;
            for (Outlet outlet : baseline.outlets) {
                if (flow.nodeKey(outlet.node) != outlet.key || flow.terminal(outlet.node) != outlet.terminal) return null;
                long change = outlet.key == former.outlet ? -transferred : outlet.key == current.outlet ? transferred : 0;
                long count = cellCount(flow.geometricArea(outlet.node), baseline.cellArea);
                double area = flow.weightedArea(outlet.node);
                double expected = outlet.weighted + (change < 0 ? -runoff : change > 0 ? runoff : 0.0);
                if (count < 0 || count != outlet.cells + change || !closeRunoff(expected, area, outlet.weighted)) return null;
                total += count;
                weighted += area;
            }
            if (total != baseline.cells || !closeRunoff(baseline.weighted, weighted, baseline.weighted)) return null;
            double donorArea = donorCount * baseline.cellArea;
            return new Result(former.outlet, current.outlet, former, current, donorArea, donorArea,
                total * baseline.cellArea, weighted, transferred * baseline.cellArea, runoff, former.mouthBed, current.mouthBed);
        }
    }

    static boolean dryOwned(ErosionState state, int node) {
        return state.active(node) && state.lakeId[node] < 0 && (state.flags[node] & NodeFlags.LAKE_OUTLET) == 0
            && (state.bandBase == null || !state.bandBase[node]);
    }

    /** The actual last owned land node through which this route reaches the registered sea. */
    static int landMouth(ErosionState state, Round6Contracts.Topology flow, int start, long outlet, SolveControl control) {
        int node = start;
        for (int hops = 0; hops < flow.nodeCount(); hops++) {
            if ((hops & 4095) == 0) control.check();
            if (!dryOwned(state, node) || flow.basinKey(node) != outlet) return -1;
            int receiver = flow.receiver(node);
            if (receiver < 0) return -1;
            if (flow.terminal(receiver) == Round6Contracts.Terminal.SEA) {
                return flow.nodeKey(receiver) == outlet && (state.bandBase == null || !state.bandBase[receiver]) ? node : -1;
            }
            node = receiver;
        }
        throw new IllegalStateException("cycle in exact capture route");
    }

    static Path path(ErosionState state, Round6Contracts.Topology flow, int start, long outlet, SolveControl control) {
        int mouth = landMouth(state, flow, start, outlet, control);
        if (mouth < 0) return null;
        int terminal = flow.receiver(mouth);
        double[] facts = new double[64 * 4];
        int used = 0;
        for (int node = start; ; node = flow.receiver(node)) {
            if (used == facts.length) facts = Arrays.copyOf(facts, Math.multiplyExact(used, 2));
            facts[used++] = flow.x(node);
            facts[used++] = flow.z(node);
            facts[used++] = state.groundAt(node);
            facts[used++] = node == terminal ? state.seaLevel : Double.NaN;
            if (node == terminal) break;
        }
        return new Path(Arrays.copyOf(facts, used), outlet, state.groundAt(mouth));
    }

    private static long cellCount(double area, double cellArea) {
        long count = Math.round(area / cellArea);
        return count >= 0 && count * cellArea == area ? count : -1;
    }

    private static boolean closeRunoff(double expected, double actual, double before) {
        // The accepted epoch kernel accumulates runoff in floats in downstream donor order.
        double tolerance = Math.max(0.001, Math.max(before, actual) * RUNOFF_RELATIVE_TOLERANCE);
        return Double.isFinite(actual) && actual >= 0.0 && Math.abs(expected - actual) <= tolerance;
    }

    static final class Path implements Round6Contracts.Span {
        private final double[] facts;
        final long outlet;
        final float mouthBed;

        Path(double[] facts, long outlet, float mouthBed) {
            this.facts = facts;
            this.outlet = outlet;
            this.mouthBed = mouthBed;
        }

        @Override public int size() { return facts.length / 4; }
        @Override public double x(int vertex) { return facts[vertex * 4]; }
        @Override public double z(int vertex) { return facts[vertex * 4 + 1]; }
        @Override public double ground(int vertex) { return facts[vertex * 4 + 2]; }
        @Override public double water(int vertex) { return facts[vertex * 4 + 3]; }
    }
}
