package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Production fringe claims must retain a certified route to the prior outlet. */
public final class D278LakeFringeRouteFixtures {
    private static final int WIDTH = 10;
    private static final int SIZE = WIDTH * WIDTH;

    public static void main(String[] args) {
        try (var workers = new RowParallel(1)) {
            protectsOutletEscape(workers);
            keepsIndependentLateralClaim(workers);
        }
    }

    private static void protectsOutletEscape(RowParallel workers) {
        int wet = node(4, 4);
        int outlet = node(5, 5);
        int pit = node(4, 5);
        int sill = node(3, 6);
        int terminal = node(2, 7);
        Scene scene = build(workers, wet, outlet, pit, sill, terminal);
        var s = scene.state;
        var flow = scene.flow;
        var topology = scene.topology;
        if (flow.receiver[wet] != outlet || flow.receiver[outlet] != pit
            || flow.receiver[pit] != sill || flow.receiver[sill] != terminal
            || topology.spill(pit) != 10f || topology.basinKey(pit) != topology.basinKey(wet)) {
            throw new AssertionError("C8 fixture needs a raw dry pit on the certified lake outlet route");
        }

        LakeEvolution.alignEpochSpills(s, topology, flow);
        if (s.fringeChanged || s.lakeId.get(pit) != -1 || s.z[pit] != 9f || s.lakeBedFill.get(pit) != 0f
            || s.alluvium[pit] != 1f || s.deposited.get(pit) != 0.25f || s.supply.get(pit) != 0.5f) {
            throw new AssertionError("C8 a fringe claim on the certified outlet route must leave the dry node intact");
        }
        rebuild(scene, workers);
        if (topology.basinKey(wet) != terminal || topology.spill(wet) != 10f
            || flow.receiver[outlet] != pit || s.lakeOutlet[scene.lake] != outlet) {
            throw new AssertionError("C8 the original terminal, spill and outlet must be certified after the veto");
        }
        System.out.println("PASS REV6 C8 a lake fringe claim preserves the certified outlet route");
    }

    private static void keepsIndependentLateralClaim(RowParallel workers) {
        int terminal = node(4, 4);
        int outlet = node(5, 4);
        int pit = node(6, 4);
        int wet = node(6, 5);
        Scene scene = build(workers, wet, outlet, pit, -1, terminal);
        var flow = scene.flow;
        var s = scene.state;
        if (flow.receiver[pit] != outlet || flow.receiver[wet] != outlet
            || stackAt(flow, pit) >= stackAt(flow, wet)) {
            throw new AssertionError("C8 fixture needs an independent dry pit visited before its wet neighbor");
        }

        LakeEvolution.alignEpochSpills(s, scene.topology, flow);
        if (!s.fringeChanged || s.lakeId.get(pit) != scene.lake || s.groundAt(pit) != 9f
            || s.lakeBedFill.get(pit) != 1f || s.alluvium[pit] != 0f || s.supply.get(pit) != 0.5f) {
            throw new AssertionError("C8 a safe fringe claim must keep its ground and exact sediment credit");
        }
        rebuild(scene, workers);
        if (scene.topology.basinKey(pit) != terminal || scene.topology.spill(pit) != 10f
            || s.lakeOutlet[scene.lake] != outlet) {
            throw new AssertionError("C8 a safe fringe claim must retain the certified terminal and spill");
        }
        System.out.println("PASS REV6 C8 a safe lateral fringe claim keeps its ground and sediment");
    }

    private static Scene build(RowParallel workers, int wet, int outlet, int pit, int sill, int terminal) {
        var lattice = new Lattice(WIDTH, WIDTH, 24);
        byte[] land = new byte[SIZE];
        land[wet] = land[outlet] = land[pit] = 1;
        float[] bed = new float[SIZE];
        bed[wet] = bed[pit] = bed[terminal] = 8f;
        bed[outlet] = 10f;
        if (sill >= 0) {
            land[sill] = 1;
            bed[sill] = 10f;
        }
        float[] drivers = new float[SIZE];
        Arrays.fill(drivers, 1f);
        var s = new ErosionState(lattice, bed, land, drivers, drivers, 0f);
        for (int i = 0; i < SIZE; i++) if (land[i] == 0 && i != terminal) s.makeWall(i);
        s.joinWetFringe = true;
        int lake = s.addLake(10f, outlet);
        s.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        s.lakeId.set(wet, lake);
        s.flags[wet] |= NodeFlags.LAKE;
        s.z[wet] = Math.nextUp(10f);
        s.z[pit] = 9f;
        s.alluvium = new float[SIZE];
        s.deposited = new SparseColumn(SIZE, 0f);
        s.lakeBedFill = new SparseColumn(SIZE, 0f);
        s.supply = new SparseColumn(SIZE, 0f);
        s.alluvium[pit] = 1f;
        s.deposited.set(pit, 0.25f);
        s.supply.set(pit, 0.5f);
        var flow = new FlowRouting(lattice);
        var topology = new EpochDrainage(s, flow);
        var scene = new Scene(s, flow, topology, lake);
        rebuild(scene, workers);
        return scene;
    }

    private static int node(int x, int z) { return z * WIDTH + x; }

    private static int stackAt(FlowRouting flow, int node) {
        for (int i = 0; i < flow.stackSize; i++) if (flow.stack[i] == node) return i;
        throw new AssertionError("C8 fixture node missing from the exact stack");
    }

    private static void rebuild(Scene scene, RowParallel workers) {
        var key = new Round6Contracts.EpochKey("fringe-outlet", 30, 7);
        scene.topology.rebuild(key, workers, SolveControl.NONE, new StageTimer(), 1.0);
    }

    private record Scene(ErosionState state, FlowRouting flow, EpochDrainage topology, int lake) {}
}
