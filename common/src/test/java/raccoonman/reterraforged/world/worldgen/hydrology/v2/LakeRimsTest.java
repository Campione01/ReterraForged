package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastPreparation;

import static org.junit.jupiter.api.Assertions.*;

/** Whole solves of a round hill with a lake in its crater. The rim lies at 120 at every node. */
@ExtendWith(RiverLine.class)
class LakeRimsTest {
    private static final int SIDE = 75, SPACING = 8, CENTER = 240, GULLY = 112, NO_RIVER = 40_000_000;

    private interface Ground { double at(int x, int z); }

    private static double crater(int x, int z) {
        double r = Math.hypot(x - CENTER, z - CENTER);
        return r < 80 ? 90 + r * 30 / 80 : Math.max(70, rim(r, 92, 120));
    }

    /** Twelve blocks wide, so that no step between two nodes passes over it, and too gentle behind to slide. */
    private static double rim(double r, double outer, double height) { return height - 0.8 * Math.max(0, r - outer); }

    /** Five blocks wide, in the middle between two rows of nodes, which both keep their height. */
    private static boolean gully(int x, int z) { return x > CENTER && Math.abs(z - CENTER - SPACING / 2) <= 2; }

    private static double cut(int x, int z) { return gully(x, z) ? Math.min(crater(x, z), GULLY) : crater(x, z); }

    /** Another crater to the east with its rim at 116, and a gully of 112 from the first one into it. */
    private static double twins(int x, int z) {
        double first = Math.hypot(x - CENTER, z - CENTER), second = Math.hypot(x - 400, z - CENTER);
        double height = first < 80 ? 90 + first * 30 / 80 : second < 70 ? 100 + second * 16 / 70
            : Math.max(70, Math.max(rim(first, 92, 120), rim(second, 82, 116)));
        return gully(x, z) && x < 340 ? Math.min(height, GULLY) : height;
    }

    /** Much rain, so that each lake runs over, and a river only from so much of it. */
    private static HydrologyInput input(Ground raw, Ground worn, int areaChannel, int workers) {
        int n = SIDE * SIDE;
        float[] base = new float[n], ones = new float[n], wet = new float[n];
        byte[] kind = new byte[n], owned = new byte[n];
        Arrays.fill(ones, 1);
        Arrays.fill(wet, 10);
        for (int z = 1; z < SIDE - 1; z++) for (int x = 1; x < SIDE - 1; x++) {
            int i = z * SIDE + x;
            base[i] = (float) raw.at(x * SPACING, z * SPACING);
            kind[i] = HydrologyInput.LAND;
            owned[i] = 1;
        }
        var erosion = ErosionParameters.builder().set("threads", Integer.toString(workers)).set("steps", "1").set("upliftSteps", "0")
            .set("dither", "0").set("sediment", "false").set("seaLevel", "0").set("lakeMinArea", "1").set("lakeMinDepth", "2")
            .set("breachMaxDepth", "0").set("diffusion", "0").set("streamPowerThreshold", "1.0e12").build();
        var in = new HydrologyInput(0, 0, SPACING, SIDE, SIDE, 0, base, kind, owned, ones, wet, erosion,
            new ChannelNetwork.Parameters().set("seed", "0").set("areaChannel", Integer.toString(areaChannel)), new ReadParameters(), SolveControl.NONE, null,
            HydrologyInput.BoundaryMode.OWNED_DIVIDE);
        in = in.withBlockBase(new TerraceDrainage.BlockBase(0, 0, new TerraceDrainage.ParallelHeightSource() {
            @Override public float height(int x, int z) { return (float) raw.at(x, z); }
            @Override public TerraceDrainage.HeightSource pointSampler() { return this; }
        }));
        return worn == null ? in : in.withWornGround(new HydrologyInput.WornGround() {
            @Override public Lane lane(Runnable check) { return worn::at; }
            @Override public long laneBytes() { return 0; }
        });
    }

    private static <T> T starts(Supplier<T> solve) {
        String old = System.setProperty("rtf.fluvial.starts", "true");
        try {
            return solve.get();
        } finally {
            if (old == null) System.clearProperty("rtf.fluvial.starts");
            else System.setProperty("rtf.fluvial.starts", old);
        }
    }

    private static FastPreparation.Detailed quick(Ground raw, Ground worn, int areaChannel) {
        return starts(() -> FastPreparation.solveDetailed(input(raw, worn, areaChannel, 4)));
    }

    /** The level of the lake over a place, NaN for dry ground. */
    private static double level(ErosionState state, int x, int z) {
        int lake = state.lakeId.get(z / SPACING * SIDE + x / SPACING);
        return lake < 0 ? Double.NaN : state.lakeLevel[lake];
    }

    @Test void aLakeStandsAtTheGullyBetweenTwoNodes() {
        var before = quick(LakeRimsTest::cut, null, NO_RIVER);
        var after = quick(LakeRimsTest::cut, LakeRimsTest::cut, NO_RIVER);
        assertTrue(level(before.terrain(), CENTER, CENTER) > 118, "the lattice alone knows no gully");
        double level = level(after.terrain(), CENTER, CENTER);
        assertEquals(GULLY, level, 0.05, "the lake stands over the gully in its rim");
        // What has come out of the water is the old ground again, and nobody else has moved.
        float[] ground = after.terrain().finalElevation();
        assertArrayEquals(before.terrain().finalElevation(), ground);
        int dry = 0, wet = 0;
        var sample = new BlockSample();
        for (int i = 0; i < ground.length; i++) {
            if (before.terrain().lakeId.get(i) < 0) continue;
            boolean lake = after.terrain().lakeId.get(i) >= 0;
            assertEquals(ground[i] < level, lake);
            assertEquals(lake, (after.terrain().flags[i] & NodeFlags.LAKE) != 0);
            assertEquals(lake ? (float) level : ground[i], after.terrain().z[i]);
            if (lake) wet++;
            else dry++;
        }
        assertTrue(dry > 20 && wet > 100, dry + " dry, " + wet + " wet");
        assertArrayEquals(before.routing().receiver, after.routing().receiver);
        // Through the reader: water in the middle at the new level, none at the old shore, none in the gully's far end.
        after.result().reader().sample(CENTER, CENTER, crater(CENTER, CENTER), sample);
        assertEquals(GULLY, sample.water, 0.05);
        for (int x : new int[] {CENTER - 72, CENTER + 100}) {
            int z = CENTER + SPACING / 2;
            after.result().reader().sample(x, z, cut(x, z), sample);
            assertFalse(Double.isFinite(sample.water), "water at " + x);
        }
    }

    /** Silt is laid under water. What was laid under the old level goes down with the lake, and none of it holds the lake up. */
    @Test void theSiltOfALakeGoesDownWithItsWater() {
        var solved = quick(LakeRimsTest::cut, null, NO_RIVER);
        var state = solved.terrain();
        double old = level(state, CENTER, CENTER);
        float[] bed = state.finalElevation();
        state.lakeBedFill = new SparseColumn(state.lattice.size, 0f);
        int silted = 0;
        for (int i = 0; i < bed.length; i++) {
            if (state.lakeId.get(i) < 0 || Math.abs(i % SIDE * SPACING - CENTER) < 24 || bed[i] > old - 1) continue;
            state.lakeBedFill.set(i, (float) old - 1 - bed[i]);
            silted++;
        }
        assertTrue(silted > 100);
        var lakes = new java.util.BitSet();
        for (int i = 0; i < bed.length; i++) if (state.lakeId.get(i) >= 0) lakes.set(i);
        try (var rows = new RowParallel(2)) {
            assertEquals(1, LakeRims.settle(input(LakeRimsTest::cut, LakeRimsTest::cut, NO_RIVER, 2), state, solved.routing(), rows));
        }
        double level = level(state, CENTER, CENTER);
        assertEquals(GULLY, level, 0.05);
        int covered = 0;
        for (int i = lakes.nextSetBit(0); i >= 0; i = lakes.nextSetBit(i + 1)) {
            assertEquals(bed[i] < level, state.lakeId.get(i) >= 0, "at " + i % SIDE + "/" + i / SIDE + " with its bed at " + bed[i]);
            float ground = state.groundAt(i);
            assertTrue(ground >= bed[i] && ground <= Math.max(bed[i], level - 1 + 1e-3), "silt up to " + ground + " on " + bed[i]);
            if (ground > bed[i]) covered++;
        }
        assertTrue(covered > 50);
    }

    @Test void theFullModeKnowsTheGullyToo() {
        var solved = starts(() -> HydrologySolver.solveDetailed(input(LakeRimsTest::cut, LakeRimsTest::cut, NO_RIVER, 4)));
        assertEquals(GULLY, level(solved.state, CENTER, CENTER), 0.05);
    }

    @Test void theGroundAfterTheFiltersDecides() {
        // Wear a gully into an unbroken rim, then fill one the bare ground has.
        Ground notch = (x, z) -> gully(x, z) ? Math.min(crater(x, z), 115) : crater(x, z);
        assertEquals(115, level(quick(LakeRimsTest::crater, notch, NO_RIVER).terrain(), CENTER, CENTER), 0.05);
        assertTrue(level(quick(notch, LakeRimsTest::crater, NO_RIVER).terrain(), CENTER, CENTER) > 118);
    }

    @Test void aLakeComesDownNoFurtherThanTheWaterItRunsInto() {
        var before = quick(LakeRimsTest::twins, null, NO_RIVER).terrain();
        var after = quick(LakeRimsTest::twins, LakeRimsTest::twins, NO_RIVER).terrain();
        double lower = level(before, 400, CENTER);
        assertTrue(lower > GULLY + 2 && lower < level(before, CENTER, CENTER) - 1, "the lower lake at " + lower);
        assertEquals(lower, level(after, 400, CENTER));
        assertEquals(lower, level(after, CENTER, CENTER));
    }

    @Test void aLakeWithARiverAtItsOutletKeepsItsLevel() {
        var solved = quick(LakeRimsTest::cut, LakeRimsTest::cut, 100_000);
        var state = solved.terrain();
        assertTrue(state.starts.drawn(state.lakeOutlet[state.lakeId.get(CENTER / SPACING * SIDE + CENTER / SPACING)]), "no river at the outlet");
        assertTrue(level(state, CENTER, CENTER) > 118);
    }

    @Test void oneWorkerFindsTheSameLevelsAsEight() {
        String one = starts(() -> FastPreparation.solve(input(LakeRimsTest::twins, LakeRimsTest::twins, NO_RIVER, 1)).contentHash);
        assertEquals(one, starts(() -> FastPreparation.solve(input(LakeRimsTest::twins, LakeRimsTest::twins, NO_RIVER, 8)).contentHash));
    }
}
