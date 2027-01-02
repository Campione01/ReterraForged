package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LakeRimsShoreTest {
    private static final int STEP = 32, ROW = 8;
    private final Lattice grid = new Lattice(24, 19, STEP);
    private final FlowRouting flow = new FlowRouting(grid);
    private final ErosionState state;
    private final byte[] land = new byte[grid.size];
    private final float[] ones = new float[grid.size];

    LakeRimsShoreTest() {
        Arrays.fill(land, HydrologyInput.LAND);
        Arrays.fill(ones, 1);
        float[] base = new float[grid.size];
        Arrays.fill(base, 120);
        state = new ErosionState(grid, base, land, ones, ones, 63);
        Arrays.fill(flow.receiver, -1);
        Arrays.fill(flow.direction, (byte) -1);
    }

    private int node(int x) { return ROW * grid.width + x; }

    private int lake(int x, float level) {
        int id = state.addLake(level, node(x + 2));
        state.flags[node(x + 2)] |= NodeFlags.LAKE_OUTLET;
        for (int dz = 0; dz <= 1; dz++) for (int dx = 0; dx <= 1; dx++) {
            int node = node(x + dx) + dz * grid.width;
            state.z0[node] = 90;
            state.z[node] = level;
            state.flags[node] |= NodeFlags.LAKE | NodeFlags.FILLED;
            state.lakeId.set(node, id);
        }
        return id;
    }

    // The low way lies halfway between two rows of nodes. Only its ends are evident to the lattice.
    private float ground(int x, int z, float crossing) {
        if (z >= ROW * STEP && z <= ROW * STEP + STEP / 2) {
            if (x % STEP == 0 && state.z0[node(x / STEP)] < 120) return state.z0[node(x / STEP)];
            if (z == ROW * STEP + STEP / 2) return x > 12 * STEP ? 110 : crossing;
        }
        return 120;
    }

    private HydrologyInput input(float crossing, int end, SolveControl control) {
        state.z0[node(end)] = state.z[node(end)] = 80;
        var in = new HydrologyInput(0, 0, STEP, grid.width, grid.height, 63, state.z0, land, land, ones, ones,
            ErosionParameters.builder().build(), new ChannelNetwork.Parameters(), new ReadParameters(), control);
        state.starts = ChannelStarts.forCreeks(in, state);
        return in.withBlockBase(new TerraceDrainage.BlockBase(0, 0, new TerraceDrainage.ParallelHeightSource() {
            @Override public float height(int x, int z) { return ground(x, z, crossing); }
            @Override public TerraceDrainage.HeightSource pointSampler() { return this; }
        })).withWornGround(new HydrologyInput.WornGround() {
            @Override public Lane lane(Runnable check) { return (x, z) -> ground(x, z, crossing); }
            @Override public long laneBytes() { return 0; }
        });
    }

    private int settle(HydrologyInput in, int workers) {
        try (var rows = new RowParallel(workers)) {
            return LakeRims.settle(in, state, flow, rows);
        }
    }

    @Test void smoothingCanWearMoreThanSixBlocksFromACrest() {
        int id = lake(7, 120);
        // An unfiltered ridge at 120, worn down to 107.8 between the same two rows.
        var in = input(120, 11, SolveControl.NONE).withWornGround(new HydrologyInput.WornGround() {
            @Override public Lane lane(Runnable check) { return (x, z) -> ground(x, z, 107.8f); }
            @Override public long laneBytes() { return 0; }
        });
        settle(in, 1);
        assertEquals(107.8f, state.lakeLevel[id]);
    }

    @Test void anEqualNeighbourMayOpenTheOnlyWayOut() {
        for (int workers : new int[] {1, 16}) {
            var pair = new LakeRimsShoreTest();
            int first = pair.lake(workers == 1 ? 7 : 11, 120);
            int second = pair.lake(workers == 1 ? 11 : 7, 120);
            int changed = pair.settle(pair.input(112, 15, SolveControl.NONE), workers);
            assertEquals(112, pair.state.lakeLevel[workers == 1 ? first : second]);
            assertEquals(110, pair.state.lakeLevel[workers == 1 ? second : first]);
            assertEquals(2, changed);
        }
    }

    @Test void oneRimLaneFitsWhenFourDoNot() {
        for (int x = 4; x <= 16; x += 4) lake(x, 120);
        class Account implements SolveControl, BlockCompositionAssembly.Lease {
            long held;
            int offers;
            @Override public void reserveRequired(String part, long bytes) {
                held += bytes;
                assertTrue(held <= 32L << 20, "required " + held);
            }
            @Override public boolean reserveIfFree(String part, long bytes) {
                offers++;
                return false;
            }
            @Override public BlockCompositionAssembly.Lease riverLease() { return this; }
            @Override public void progress(String stage, double fraction) {}
            @Override public boolean cancelled() { return false; }
        }
        var account = new Account();
        var in = input(112, 19, account).withWornGround(new HydrologyInput.WornGround() {
            @Override public Lane lane(Runnable check) { return (x, z) -> ground(x, z, 112); }
            @Override public long laneBytes() { return 20L << 20; }
        });
        assertEquals(4, settle(in, 16));
        assertTrue(account.offers > 0);
        assertEquals(0, account.held);
    }

    @Test void aClosedLakeCanOnlyComeDownFromItsBalancedLevel() {
        int id = lake(7, 112.37f);
        state.flags[state.lakeOutlet[id]] &= ~NodeFlags.LAKE_OUTLET;
        state.lakeOutlet[id] = -1;
        state.z0[node(8)] = 100;
        state.z0[node(7) + grid.width] = 112;
        int exposed = node(8) + grid.width;
        state.flags[exposed] = 0;
        state.lakeId.set(exposed, -1);
        state.z[exposed] = state.z0[exposed] = 118;
        settle(input(103, 11, SolveControl.NONE), 1);
        assertEquals(103, state.lakeLevel[id]);
        assertEquals(-1, state.lakeOutlet[id]);
        assertEquals(112, state.z[node(7) + grid.width]);
        settle(input(115, 11, SolveControl.NONE), 1);
        assertEquals(103, state.lakeLevel[id]);
    }

    @Test void theFloodChecksForCancellationOnACachedTile() {
        int id = lake(7, 120);
        class Cancel implements LiveSolveControl {
            boolean stop;
            @Override public int checkpoint(boolean await) {
                if (stop) throw new java.util.concurrent.CancellationException();
                return 1;
            }
            @Override public int threadPriority() { return Thread.NORM_PRIORITY; }
            @Override public boolean cancelled() { return stop; }
            @Override public void progress(String stage, double fraction) {}
        }
        var control = new Cancel();
        var in = input(112, 11, control).withWornGround(new HydrologyInput.WornGround() {
            @Override public Lane lane(Runnable check) {
                return (x, z) -> {
                    control.stop = true;
                    return 100;
                };
            }
            @Override public long laneBytes() { return 0; }
        });
        assertThrows(java.util.concurrent.CancellationException.class, () -> settle(in, 1));
        assertEquals(120, state.lakeLevel[id]);
    }

    @Test void aHalfBlockRemnantLeavesItsBedOnLand() {
        int id = lake(7, 120);
        var in = input(90.5f, 11, SolveControl.NONE);
        settle(in, 1);
        assertTrue(Float.isNaN(state.lakeLevel[id]), "remaining level " + state.lakeLevel[id]);
        assertEquals(-1, state.lakeOutlet[id]);
        assertEquals(0, state.flags[node(9)] & NodeFlags.LAKE_OUTLET);
        assertEquals(-1, state.lakeId.get(node(7)));
        assertEquals(0, state.flags[node(7)] & (NodeFlags.LAKE | NodeFlags.FILLED));
        assertEquals(90, state.z[node(7)]);
    }

    @Test void dryingCannotStrandADrawnInletOnTheDeepestBed() {
        int id = lake(7, 120);
        var in = input(90.5f, 11, SolveControl.NONE);
        state.starts.nodes().set(node(6));
        flow.receiver[node(6)] = node(7);
        assertEquals(0, settle(in, 1));
        assertEquals(120, state.lakeLevel[id]);
        assertEquals(id, state.lakeId.get(node(7)));
    }
}
