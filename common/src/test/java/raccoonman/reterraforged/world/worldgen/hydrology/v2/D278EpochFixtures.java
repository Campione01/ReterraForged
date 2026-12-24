package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

public final class D278EpochFixtures {
    private static final Round6Contracts.EpochKey START = new Round6Contracts.EpochKey("two-outlets", 15, 0);

    public static void main(String[] args) {
        optionalShapeGuard();
        routeAndPasses();
        rollback();
        fixedAge();
    }

    private static void optionalShapeGuard() {
        var state = flat();
        int side = 4 * state.lattice.width + 4;
        int channel = side + 1;
        state.z[channel] = 10f;
        state.beginOptionalShape(state.z.clone());
        state.z[channel] = 7f;
        need(state.floorAt(side, 3f, 20f) == Math.nextUp(10f), "optional cut crossed its pre-stage drainage floor");
        int at = side + state.lattice.width;
        need(state.floorAt(at, 24f, 20f) == 24f, "optional cut guard changed a non-cut value");
        need(state.endOptionalShape() == 1, "borrowed floor did not account for its clipped proposal");
        need(state.floorAt(side, 3f, 20f) == 3f, "shape floor leaked beyond its stage");
        System.out.println("PASS REV6 R2 optional shape cuts respect pre-stage drainage without adding material");
    }

    private static void routeAndPasses() {
        var lattice = new Lattice(10, 9, 12.0);
        float[] ground = new float[lattice.size];
        float[] rain = new float[lattice.size];
        byte[] land = new byte[lattice.size];
        Arrays.fill(ground, 60f);
        for (int z = 2; z <= 6; z++) {
            for (int x = 1; x < 9; x++) {
                int i = z * lattice.width + x;
                land[i] = 1;
                ground[i] = 12f + (float) ((x + z * 3) % 5);
                rain[i] = 1f + (i % 5) * .25f;
            }
        }
        int west = 3 * lattice.width;
        int east = 7 * lattice.width + 9;
        int lake = 4 * lattice.width + 3;
        int lakeNext = lake + 1;
        int spill = lake - lattice.width - 1;
        int seam = 6 * lattice.width + 8;
        ground[lake] = 3;
        ground[lakeNext] = 4;
        ground[spill] = 12;
        ground[seam] = 22;
        var state = new ErosionState(lattice, ground, land, rain, rain, 0.0);
        for (int i = 0; i < lattice.size; i++) if (!state.active(i)) state.makeWall(i);
        state.makeFixedOutlet(west, 0f);
        state.makeFixedOutlet(east, 0f);
        // Even a corrupt low wall cannot act as a terminal or an intermediate receiver.
        state.z[2 * lattice.width] = -50f;
        int id = state.addLake(13f, spill);
        state.lakeId.set(lake, id);
        state.lakeId.set(lakeNext, id);
        state.flags[lake] |= NodeFlags.LAKE;
        state.flags[lakeNext] |= NodeFlags.LAKE;
        state.flags[spill] |= NodeFlags.LAKE_OUTLET;
        state.z[lake] = 13f;
        state.z[lakeNext] = 13f;
        state.z[west + 1] = 1f;
        state.z[spill] = 2f;
        var routing = new FlowRouting(lattice);
        var flow = new EpochDrainage(state, routing);
        try (var workers = new RowParallel(4)) {
            flow.rebuild(START, workers, SolveControl.NONE, new StageTimer(), 1.0);
            compareOracle(state, flow);
            long before = flow.basinKey(lake);
            int newSpill = lakeNext + lattice.width + 1;
            state.z[seam] = 3f;
            state.z[seam - 1] = 5f;
            state.z[newSpill + 1] = 8f;
            state.z[newSpill] = 11f;
            state.z[spill] = 20f;
            state.flags[spill] &= ~NodeFlags.LAKE_OUTLET;
            state.flags[newSpill] |= NodeFlags.LAKE_OUTLET;
            state.lakeOutlet[id] = newSpill;
            flow.rebuild(new Round6Contracts.EpochKey("two-outlets", 15, 1),
                workers, SolveControl.NONE, new StageTimer(), 1.0);
            compareOracle(state, flow);
            need(flow.changedReceivers() > 0 && flow.changedBasins() > 0 && flow.changedDivides() > 0, "divide stood still");
            need(flow.basinKey(lake) != before, "lowered pass did not change lake outlet basin");
            state.lakeLevel[id] = 10f;
            flow.rebuild(new Round6Contracts.EpochKey("two-outlets", 15, 2),
                workers, SolveControl.NONE, new StageTimer(), 1.0);
            float beforeSpill = flow.spill(lake);
            float oldDryOutlet = state.z[newSpill];
            need(LakeEvolution.alignEpochSpills(state, flow, routing) == 1 && state.lakeLevel[id] == beforeSpill
                && oldDryOutlet == state.z[newSpill], "registered lake outlet did not keep a connected water plane");
            compareOracle(state, flow);
        }
        splitShallowLake();
        System.out.println("PASS REV6 R3 exact priority flood and legal outlets after every epoch");
        System.out.println("PASS REV6 R8 basin labels and saddles follow each committed divide");
    }

    private static void splitShallowLake() {
        var state = flat();
        int west = 4 * state.lattice.width + 3;
        int outlet = west - 1;
        state.z[outlet] = 10f;
        state.z[outlet - 1] = 6f;
        int id = state.addLake(15f, outlet);
        for (int i = west; i <= west + 2; i++) {
            state.z0[i] = 12f;
            state.z[i] = 15f;
            state.lakeId.set(i, id);
            state.flags[i] |= NodeFlags.LAKE;
        }
        var routing = new FlowRouting(state.lattice);
        var next = new EpochDrainage(state, routing);
        try (var workers = new RowParallel(2)) {
            next.rebuild(START, workers, SolveControl.NONE, new StageTimer(), 1.0);
            state.z0[west + 1] = 17f;
            var lakes = new LakeEvolution(state.lattice);
            lakes.relevel(state, null, routing);
            need(state.lakeId.get(west) != state.lakeId.get(west + 2) && state.lakeId.get(west + 1) < 0,
                "raising a bed disconnected a lake sharing one spill");
            need(state.lakeOutlet[state.lakeId.get(west + 2)] == west + 1, "detached lake spill is not its old path");
            next.rebuild(new Round6Contracts.EpochKey("two-outlets", 15, 1),
                workers, SolveControl.NONE, new StageTimer(), 1.0);
            compareOracle(state, next);
        }
    }

    private static void compareOracle(ErosionState state, EpochDrainage flow) {
        int size = state.lattice.size;
        float[] level = new float[size];
        int[] rank = new int[size];
        Arrays.fill(level, Float.POSITIVE_INFINITY);
        Arrays.fill(rank, size);
        for (int i = 0; i < size; i++) {
            if (flow.terminal(i) != Round6Contracts.Terminal.NONE) {
                level[i] = state.z[i];
                rank[i] = 0;
            }
        }
        for (int iteration = 0; iteration < size; iteration++) {
            for (int i = 0; i < size; i++) {
                if (!state.active(i)) continue;
                int lake = state.lakeId.get(i);
                float ground = lake < 0 ? state.z[i] : state.lakeLevel[lake];
                for (int offset : state.lattice.offset) {
                    int j = i + offset;
                    if (lake < 0 || state.lakeId.get(j) == lake || state.lakeOutlet[lake] == j) {
                        level[i] = Math.min(level[i], Math.max(ground, level[j]));
                    }
                }
            }
        }
        for (int iteration = 0; iteration < size; iteration++) {
            for (int i = 0; i < size; i++) {
                if (!state.active(i)) continue;
                for (int offset : state.lattice.offset) {
                    int j = i + offset;
                    int lake = state.lakeId.get(i);
                    if (lake >= 0 && state.lakeId.get(j) != lake && state.lakeOutlet[lake] != j) continue;
                    if (level[j] < level[i]) rank[i] = 0;
                    if (level[j] == level[i]) rank[i] = Math.min(rank[i], rank[j] + 1);
                }
            }
        }
        int[] counts = new int[size];
        double[] runoff = new double[size];
        for (int i = 0; i < size; i++) {
            need(flow.spill(i) == level[i], "minimax mismatch at " + i);
            if (!state.active(i)) continue;
            need(flow.flatRank(i) == rank[i], "flat rank mismatch at " + i);
            need(flow.receiver(i) == oracleReceiver(state, i, level, rank), "D8 mismatch at " + i);
            int j = i;
            int steps = 0;
            while (state.active(j)) {
                counts[j]++;
                runoff[j] += state.rain[i];
                j = flow.receiver(j);
                need(j >= 0 && steps++ < size, "missing or cyclic receiver at " + i);
            }
            counts[j]++;
            runoff[j] += state.rain[i];
            need(flow.basinKey(i) == j && flow.terminal(j) != Round6Contracts.Terminal.NONE, "incorrect basin at " + i);
        }
        var passes = new TreeMap<Long, Round6Contracts.Saddle>();
        for (int i = 0; i < size; i++) {
            need(flow.geometricArea(i) == counts[i] * state.lattice.cellArea(), "geometric area at " + i);
            need(flow.weightedArea(i) == runoff[i] * state.lattice.cellArea(), "weighted area at " + i);
            if (!state.active(i)) continue;
            for (int offset : state.lattice.offset) {
                int j = i + offset;
                long first = flow.basinKey(i);
                long second = flow.basinKey(j);
                if (!state.active(j) || first >= second) continue;
                long pair = (first << 32) | second;
                float height = Math.max(state.groundAt(i), state.groundAt(j));
                var candidate = new Round6Contracts.Saddle(first, second, i, j, height);
                passes.merge(pair, candidate, (a, b) -> a.passHeight() < b.passHeight() ||
                    a.passHeight() == b.passHeight() && (a.firstNode() < b.firstNode() ||
                    a.firstNode() == b.firstNode() && a.secondNode() < b.secondNode()) ? a : b);
            }
        }
        int at = 0;
        need(passes.size() == flow.saddleCount(), "wrong saddle count");
        for (var saddle : passes.values()) need(saddle.equals(flow.saddle(at++)), "saddle differs from exhaustive pass minimum");
    }

    private static int oracleReceiver(ErosionState state, int from, float[] level, int[] rank) {
        int lake = state.lakeId.get(from);
        int winner = -1;
        double best = Double.NEGATIVE_INFINITY;
        int bestRank = Integer.MAX_VALUE;
        for (int d = 0; d < 8; d++) {
            int to = from + state.lattice.offset[d];
            if (lake >= 0 && state.lakeId.get(to) != lake && state.lakeOutlet[lake] != to) continue;
            if (level[to] > level[from] || (level[to] == level[from] && rank[to] >= rank[from])) continue;
            int choiceRank = level[to] < level[from] ? -1 : rank[to];
            double slope = (choiceRank < 0 ? (double) level[from] - level[to] : (double) state.groundAt(from) - state.groundAt(to))
                * state.lattice.inverseDistance[d];
            if (choiceRank < bestRank || (choiceRank == bestRank && (slope > best || (slope == best && to < winner)))) {
                winner = to;
                best = slope;
                bestRank = choiceRank;
            }
        }
        return winner;
    }

    private static void rollback() {
        var state = flat();
        var p = parameters(1);
        int middle = 4 * state.lattice.width + 4;
        int fixed = 0;
        var routing = new FlowRouting(state.lattice);
        var flow = new EpochDrainage(state, routing);
        boolean[] cancelled = {false};
        SolveControl control = new SolveControl() {
            @Override public boolean cancelled() { return cancelled[0]; }
            @Override public void progress(String stage, double fraction) {}
        };
        var proposal = new EpochTransaction(state, flow, p, control, null);
        var sediment = new SedimentTransport.Report();
        state.alluvium = new float[state.lattice.size];
        float[] before = state.z.clone();
        int[] lakeIds = SparseColumns.plain(state.lakeId);
        try (var workers = new RowParallel(1)) {
            flow.rebuild(START, workers, control, new StageTimer(), 1.0);
            int[] committedReceivers = routing.receiver.clone();
            for (String fault : new String[]{"nan", "negative", "cycle", "coast", "ledger", "cancel"}) {
                proposal.begin(new Round6Contracts.EpochKey("two-outlets", 15, 1), sediment, false);
                proposal.stage(Round6Contracts.Stage.VALIDATION);
                try {
                    switch (fault) {
                        case "nan" -> state.z[middle] = Float.NaN;
                        case "negative" -> state.alluvium[middle] = -1f;
                        case "cycle" -> routing.receiver[middle] = middle;
                        case "coast" -> state.z[fixed] += 0.5f;
                        case "ledger" -> {
                            proposal.ledger().reserve(1, middle, 1.0);
                            proposal.ledger().settle(1, 1.5);
                        }
                        case "cancel" -> cancelled[0] = true;
                        default -> throw new AssertionError(fault);
                    }
                    proposal.validate(new double[4], workers, null, 1.0);
                    proposal.commit();
                    throw new AssertionError("epoch committed " + fault);
                } catch (IllegalArgumentException | IllegalStateException expected) {
                    proposal.rollback();
                    cancelled[0] = false;
                }
                need(Arrays.equals(before, state.z) && Arrays.equals(lakeIds, SparseColumns.plain(state.lakeId))
                    && Arrays.equals(committedReceivers, routing.receiver) && START.equals(flow.key())
                    && state.alluvium[middle] == 0f, "rollback changed the committed state: " + fault);
            }
        }
        System.out.println("PASS REV6 R20 invalid or cancelled epoch leaves the committed state intact");
    }

    private static void fixedAge() {
        var fast = flat();
        var slow = flat();
        var a = ErosionSolver.run(fast, parameters(1), null);
        SolveControl clock = new SolveControl() {
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {
                java.util.concurrent.locks.LockSupport.parkNanos(200_000);
            }
        };
        var b = ErosionSolver.run(slow, parameters(4), null, clock);
        need(a.stepReport.size() == 15 && a.stepReport.equals(b.stepReport)
            && Round6Contracts.FIXED_AGE_COMPLETE.equals(a.stopReason) && a.stopReason.equals(b.stopReason), "wrong fixed-age receipt");
        need(((int) ((Map<?, ?>) a.stepReport.get(14)).get("stabilityEpochs")) == 15, "flat fixture failed to observe stability");
        need(Arrays.equals(fast.finalElevation(), slow.finalElevation()) && Arrays.equals(a.routing.receiver, b.routing.receiver),
            "age changed under workers or clock");
        System.out.println("PASS REV6 R19 fixed age and epoch reports ignore wall time");
    }

    private static ErosionParameters parameters(int workers) {
        return ErosionParameters.builder().set("steps", "15").set("epochFlow", "true").set("strength", "0")
            .set("diffusion", "0").set("threads", Integer.toString(workers)).build();
    }

    private static ErosionState flat() {
        var lattice = new Lattice(10, 9, 12.0);
        float[] ground = new float[lattice.size];
        float[] driver = new float[lattice.size];
        byte[] land = new byte[lattice.size];
        Arrays.fill(driver, 1f);
        for (int i = 0; i < lattice.size; i++) {
            if (lattice.onBorder(i)) continue;
            land[i] = 1;
            ground[i] = 20f;
        }
        return new ErosionState(lattice, ground, land, driver, driver, 0.0);
    }

    private static void need(boolean condition, String why) {
        if (!condition) throw new AssertionError(why);
    }
}
