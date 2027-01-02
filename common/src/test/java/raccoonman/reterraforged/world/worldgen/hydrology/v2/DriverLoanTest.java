package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/** A publication solve works in the sampled driver columns of its input and puts every bit of them back. */
@ResourceLock(value = Resources.SYSTEM_PROPERTIES, mode = ResourceAccessMode.READ)
class DriverLoanTest {
    @Test void packedRowsKeepEveryBit() {
        var random = new SplittableRandom(20261222);
        float[] palette = {0f, -0f, 1f, Float.MIN_VALUE, Float.POSITIVE_INFINITY, Float.NaN, Float.intBitsToFloat(0x7fc01234),
            Float.intBitsToFloat(0xffc00001)};
        for (int width : new int[] {1, 7, 64}) {
            var values = new float[400 * width];
            int runs = 0;
            for (int at = 0; at < values.length; at += width) {
                if (at > 0 && random.nextInt(3) > 0) {
                    System.arraycopy(values, at - width, values, at, width);
                } else {
                    for (int i = at; i < at + width; ) {
                        float value = palette[random.nextInt(palette.length)];
                        for (int end = Math.min(at + width, i + 1 + random.nextInt(9)); i < end; i++) values[i] = value;
                    }
                }
                int[] row = bits(Arrays.copyOfRange(values, at, at + width));
                if (at > 0 && Arrays.equals(row, bits(Arrays.copyOfRange(values, at - width, at)))) continue;
                runs++;
                for (int i = 1; i < width; i++) if (row[i] != row[i - 1]) runs++;
            }
            assertNull(DriverLoan.Rows.of(values, width, runs - 1));
            var restored = new float[values.length];
            Arrays.fill(restored, 7f);
            DriverLoan.Rows.of(values, width, runs).restore(restored);
            assertArrayEquals(bits(values), bits(restored));
        }
    }

    @Test void theSolveOnLentDriversIsTheOneOnCopiesForAnyWorkerCount() {
        String expected = null;
        var copies = new java.util.HashMap<Integer, Long>();
        for (boolean lent : new boolean[] {false, true}) for (int threads : new int[] {1, 16}) {
            var preparation = new Preparation(lent, threads, false);
            var solved = HydrologySolver.solveForPublication(preparation.input);
            if (expected == null) {
                expected = solved.result.contentHash;
                assertFalse(solved.result.empty);
            }
            assertEquals(expected, solved.result.contentHash, () -> "lent " + preparation.lent + ", threads " + threads);
            assertEquals(1, preparation.packs);
            // Lent columns take the place of three: rock, rain and the opening cover.
            if (lent) assertEquals(copies.get(threads) - 3L * Float.BYTES * preparation.input.rain.length, preparation.material);
            else copies.put(threads, preparation.material);
            preparation.assertSampledDrivers();
            assertEquals(lent, solved.state.kRock == null);
            assertEquals(lent, solved.state.rain == null);
        }
    }

    @Test void aCancelledOrFailedSolveGivesTheSampledDriversBack() {
        var preparation = new Preparation(true, 16, false);
        preparation.cancelAt = 0.5;
        assertThrows(CancellationException.class, () -> HydrologySolver.solveForPublication(preparation.input));
        assertEquals(0, preparation.packs);
        preparation.assertSampledDrivers();
        preparation.cancelAt = Double.POSITIVE_INFINITY;
        preparation.cancelled = false;
        for (var failure : List.of(new IllegalStateException("not packed"), new Error("not packed"))) {
            preparation.failure = failure;
            assertSame(failure, assertThrows(failure.getClass(), () -> HydrologySolver.solveForPublication(preparation.input)));
            preparation.assertSampledDrivers();
        }
        preparation.failure = null;
        assertEquals(HydrologySolver.solveForPublication(new Preparation(false, 1, false).input).result.contentHash,
            HydrologySolver.solveForPublication(preparation.input).result.contentHash);
    }

    @Test void theAttemptAfterAPackedRefusalStartsOnTheSampledDrivers() {
        class NoLakes implements Q4PlacementGate, Round6Contracts.Quantizer {
            @Override public Round6Contracts.Quantizer quantizer() { return this; }
            @Override public int solidTopY(double y) { return (int) Math.floor(y); }
            @Override public int waterTopY(double y) { return (int) Math.floor(y); }
            @Override public float dryHeadGround(double water) { return (float) (water + 1); }
            @Override public Result verify(TerraceDrainage.BlockBase base, Trial trial, SolveControl control) {
                throw new AssertionError("no lake trial");
            }
        }
        var preparation = new Preparation(true, 16, false);
        preparation.failure = new Q4PlacementGate.PackedRefusal("no packed lake");
        var input = preparation.input.withQ4Placement(new NoLakes(), (reader, window, control) -> { throw new AssertionError("no lake"); }, 0, () -> {
            assertEquals(1, preparation.packs);
            preparation.assertSampledDrivers();
            preparation.failure = null;
        });
        var solved = HydrologySolver.solveForPublication(input);
        assertEquals(2, preparation.packs);
        preparation.assertSampledDrivers();
        assertEquals(HydrologySolver.solveForPublication(new Preparation(false, 1, false).input).result.contentHash, solved.result.contentHash);
    }

    @Test void driversThatDoNotPackAreCopied() {
        var preparation = new Preparation(true, 1, true);
        preparation.lent = false;
        var solved = HydrologySolver.solveForPublication(preparation.input);
        assertEquals(1, preparation.packs);
        assertNotNull(solved.state.kRock);
        assertNotNull(solved.state.rain);
        preparation.assertSampledDrivers();
    }

    private static int[] bits(float[] values) {
        var bits = new int[values.length];
        for (int i = 0; i < bits.length; i++) bits[i] = Float.floatToRawIntBits(values[i]);
        return bits;
    }

    /** The island of the epoch tests with what the native preparation adds to its input. */
    static class Preparation implements SolveControl {
        final HydrologyInput input;
        final int[] rock, rain;
        boolean lent;
        volatile boolean cancelled;
        double cancelAt = Double.POSITIVE_INFINITY;
        Throwable failure;
        int packs, routes;
        long material;
        ErosionState state;
        EpochDrainage topology;
        RegularFlow flow;

        Preparation(boolean lent, int threads, boolean noise) {
            this.lent = lent;
            var island = new BorrowedTerrainTest.Island();
            shape(island);
            var lattice = island.lattice;
            int side = lattice.width, spacing = (int) lattice.spacing, extent = side * spacing;
            var owned = new byte[lattice.size];
            var random = new SplittableRandom(42);
            for (int i = 0; i < lattice.size; i++) {
                int cell = i / side / 8 * 5 + i % side / 8;
                owned[i] = (byte) (island.kinds[i] == HydrologyInput.LAND ? 1 : 0);
                island.rock[i] = noise ? 0.5f + random.nextFloat() : 0.5f + cell % 4 * 0.3f;
                island.rain[i] = 0.25f + cell % 7 * 0.25f;
            }
            int across = Math.ceilDiv(extent, 64) + 1, controls = across * across;
            var terrain = new int[controls];
            var moisture = new float[controls];
            for (int i = 0; i < controls; i++) {
                terrain[i] = i * 5 % 14;
                moisture[i] = Drivers.MOISTURE_LOW + i % 9 / 8f * (Drivers.MOISTURE_HIGH - Drivers.MOISTURE_LOW);
            }
            var known = new BitSet();
            known.set(0, controls);
            var climate = ClimateRunoffControls.build(42, "0".repeat(64), "loan", ClimateRunoffControls.ControlBounds.enclosing(0, 0, spacing, side, side),
                (x, z, sample) -> sample.set((float) Math.sin(x * 0.01), (float) Math.cos(z * 0.02), 20 + x / 8f,
                    ClimateRunoffControls.Biome.values()[0]), SolveControl.NONE);
            var domain = new AdaptiveDrainage.Domain(new AdaptiveDrainage.Bounds(0, 0, extent, extent),
                new AdaptiveDrainage.Profile(128, 32, spacing), island, 1 << 16);
            var adaptive = new AdaptiveEpochInput("loan", domain, (state, topology) -> {
                this.state = state;
                this.topology = (EpochDrainage) topology;
                return leaf -> leaf.site().base();
            }, (flow, state) -> {
                this.flow = (RegularFlow) flow;
                routes++;
                return List.of();
            }, 16, (form, state, control) -> finish());
            var parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15").set("threads", Integer.toString(threads))
                .set("upliftFactor", "0.4").set("upliftSteps", "6").set("sediment", "true").set("captureBudget", "0").set("beltPlaneMax", "4").build();
            var prepared = new HydrologyInput(0, 0, spacing, side, side, 63.3, island.terrain, island.kinds, owned,
                island.rock, island.rain, parameters, new ChannelNetwork.Parameters().set("c4Hydraulics", "1"), new ReadParameters(), this, null,
                HydrologyInput.BoundaryMode.OWNED_DIVIDE)
                .withDriverControls(new HydrologyInput.DriverControlSource(new Drivers.Controls(0, 0, across, across, terrain, moisture, known),
                    "a".repeat(64))).withClimateRunoff(climate).withAdaptiveEpoch(adaptive);
            input = lent ? prepared.lendingDrivers() : prepared;
            rock = bits(island.rock);
            rain = bits(island.rain);
        }

        /** Changes the island before it is sampled. */
        void shape(BorrowedTerrainTest.Island island) {}

        /** The form is packed, and nothing of the solve has been given back for the survey. */
        void atPack() {}

        private void packed() {
            packs++;
            atPack();
            if (failure instanceof Error error) throw error;
            if (failure != null) throw (RuntimeException) failure;
            material = ErosionSolver.publicationMaterial(state);
            assertEquals(lent, state.kRock == input.erodibility);
            assertEquals(lent, state.rain == null);
            assertEquals(lent, state.openingNativeCover == input.rain);
            if (lent) {
                assertFalse(Arrays.equals(rock, bits(input.erodibility)), "the solve never worked in the lent column");
                assertThrows(IllegalStateException.class, () -> HydrologySolver.solveForPublication(input));
            }
        }

        BlockFacts finish() { return BlockFacts.EMPTY; }

        void assertSampledDrivers() {
            assertArrayEquals(rock, bits(input.erodibility));
            assertArrayEquals(rain, bits(input.rain));
        }

        @Override public boolean cancelled() { return cancelled; }

        @Override public void progress(String stage, double fraction) {
            cancelled = stage.equals("erosion") && fraction >= cancelAt;
            if (stage.equals("stored form") && fraction == 1.0) packed();
        }
    }
}
