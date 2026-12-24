package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

public final class D278DryRouteGradeFixtures {
    private static final int W = 9, N = W * W;
    private static final int OUTLET = 3 * W + 2, TAIL = OUTLET + 1, RECEIVER = TAIL + 1, PIT = RECEIVER + 1;
    private static final int LAKE = 4 * W + 5, LAKE_EXIT = LAKE + 1;

    public static void main(String[] args) {
        var p = ErosionParameters.builder().set("epochFlow", "true").build();
        try (var parallel = new RowParallel(1)) {
            correctOneFloatReversal(p, parallel);
            vetoUnrepresentableCarry(p, parallel);
            historyIsNotAnIncisionFloor(p, parallel);
            activeFloorVetoesWholeRoute(p, parallel);
        }
    }

    private static void correctOneFloatReversal(ErosionParameters p, RowParallel parallel) {
        Case c = testCase(parallel);
        float originalSpill = c.topology.spill(PIT);
        long terminal = c.topology.basinKey(PIT);
        float[] before = c.state.z.clone();
        float[] cover = c.state.alluvium.clone();
        float[] mobile = SparseColumns.plain(c.state.supply);

        var plan = DryRouteGrade.plan(c.state, p, c.topology, c.flow, SolveControl.NONE);
        plan.apply(c.state, true);
        c.topology.rebuild(c.key, parallel, SolveControl.NONE, new StageTimer(), 1.0);
        LakeEvolution.alignEpochSpills(c.state, c.topology, c.flow, false);
        plan.verify(c.state, c.topology);

        var raw = PitCheck.check(c.state);
        if (raw.localPits != 0 || raw.floodRaised != 0) {
            throw new AssertionError("C6 corrected dry route must be strictly downhill at every link");
        }
        if (plan.cuts().size() != 2 || c.topology.basinKey(PIT) != terminal || c.topology.spill(PIT) > originalSpill
            || c.state.z[PIT] != before[PIT] || c.state.z[LAKE_EXIT] != before[LAKE_EXIT]
            || c.state.lakeId.get(PIT) >= 0 || c.state.lakeLevel[0] != 11f || c.state.groundAt(LAKE) != 2f) {
            throw new AssertionError("C6 must preserve the lower outlet and adjacent lake");
        }
        for (var cut : plan.cuts().values()) {
            int i = cut.node();
            double removed = (double) before[i] - c.state.z[i];
            if (removed <= 0 || (double) cover[i] - c.state.alluvium[i] != removed
                || (double) c.state.supply.get(i) - mobile[i] != removed) {
                throw new AssertionError("C6 terrain, cover and mobile changes must agree exactly");
            }
        }
        System.out.println("PASS REV6 C6 dry-route grade preserves the certified spill and exactly carries its cut");
    }

    private static void vetoUnrepresentableCarry(ErosionParameters p, RowParallel parallel) {
        Case c = testCase(parallel);
        c.state.supply.set(TAIL, 0x1p20f);
        float[] before = c.state.z.clone();
        float[] cover = c.state.alluvium.clone();
        float[] mobile = SparseColumns.plain(c.state.supply);
        var plan = DryRouteGrade.plan(c.state, p, c.topology, c.flow, SolveControl.NONE);
        plan.apply(c.state, true);
        if (!plan.cuts().isEmpty() || !Arrays.equals(before, c.state.z) || !Arrays.equals(cover, c.state.alluvium)
            || !Arrays.equals(mobile, SparseColumns.plain(c.state.supply))) {
            throw new AssertionError("C6 unrepresentable mobile credit must veto the entire route");
        }
        System.out.println("PASS REV6 C6 an unpayable link vetoes the entire dry-route cut");
    }

    private static void historyIsNotAnIncisionFloor(ErosionParameters p, RowParallel parallel) {
        Case c = testCase(parallel);
        var s = c.state;
        float historical = s.z[RECEIVER];
        s.floorRecord = new FloorRecord(N, 30);
        s.floorRecord.put(RECEIVER, historical, RECEIVER, 12);
        s.minElevation = new SparseColumn(N, Float.NEGATIVE_INFINITY);
        s.minElevation.set(RECEIVER, 9f);
        var grade = DryRouteGrade.plan(s, p, c.topology, c.flow, SolveControl.NONE);
        grade.apply(s, true);
        if (grade.cuts().size() != 2 || s.z[RECEIVER] >= historical || s.z[RECEIVER] < s.minElevation.get(RECEIVER)
            || s.floorRecord.height(RECEIVER) != historical || s.floorRecord.step(RECEIVER) != 12
            || PitCheck.check(s).localPits != 0) {
            throw new AssertionError("C7 a historical planed floor must not veto an otherwise legal dry grade");
        }
        System.out.println("PASS REV6 C7 recorded planed floors remain intact during a legal dry route cut");
    }

    private static void activeFloorVetoesWholeRoute(ErosionParameters p, RowParallel parallel) {
        Case c = testCase(parallel);
        var s = c.state;
        s.minElevation = new SparseColumn(N, Float.NEGATIVE_INFINITY);
        s.minElevation.set(TAIL, s.z[TAIL]);
        var grade = DryRouteGrade.plan(s, p, c.topology, c.flow, SolveControl.NONE);
        if (!grade.cuts().isEmpty()) {
            throw new AssertionError("C7 the actual incision floor must veto the whole dry-route cut");
        }
        System.out.println("PASS REV6 C7 an active incision floor vetoes a dry route cut");
    }

    private static Case testCase(RowParallel parallel) {
        var lattice = new Lattice(W, W, 12);
        byte[] owned = new byte[N];
        owned[PIT] = owned[RECEIVER] = owned[TAIL] = owned[LAKE] = 1;
        float[] datum = new float[N];
        datum[PIT] = 8f;
        datum[RECEIVER] = 8f;
        datum[TAIL] = 8f;
        datum[LAKE] = 2f;
        datum[OUTLET] = 9f;
        datum[LAKE_EXIT] = 10.9f;
        float[] drivers = new float[N];
        Arrays.fill(drivers, 1f);
        var s = new ErosionState(lattice, datum, owned, drivers, drivers, 0f);
        for (int i = 0; i < N; i++) {
            if (owned[i] == 0 && i != OUTLET && i != LAKE_EXIT) s.makeWall(i);
        }
        s.joinWetFringe = true;
        s.lakeId.set(LAKE, s.addLake(11f, LAKE_EXIT));
        s.flags[LAKE] |= NodeFlags.LAKE;
        s.flags[RECEIVER] |= NodeFlags.FILLED | NodeFlags.BREACHED;
        s.z[LAKE] = Math.nextUp(11f);
        s.z[PIT] = 10f;
        s.z[RECEIVER] = Math.nextUp(10f);
        s.z[TAIL] = Math.nextDown(10f);
        s.supply = new SparseColumn(N, 0f);
        s.alluvium = new float[N];
        s.deposited = new SparseColumn(N, 0f);
        for (int i : new int[]{PIT, RECEIVER, TAIL}) s.alluvium[i] = s.z[i] - datum[i];
        var flow = new FlowRouting(lattice);
        var topology = new EpochDrainage(s, flow);
        var key = new Round6Contracts.EpochKey("dry-ulp", 30, 1);
        topology.rebuild(key, parallel, SolveControl.NONE, new StageTimer(), 1.0);
        if (flow.receiver[PIT] != RECEIVER || flow.receiver[RECEIVER] != TAIL
            || topology.basinKey(PIT) != OUTLET || PitCheck.check(s).localPits != 1) {
            throw new AssertionError("fixture must expose the dry reversal and lower certified outlet");
        }
        return new Case(s, topology, flow, key);
    }

    private record Case(ErosionState state, EpochDrainage topology, FlowRouting flow,
                        Round6Contracts.EpochKey key) {}
}
