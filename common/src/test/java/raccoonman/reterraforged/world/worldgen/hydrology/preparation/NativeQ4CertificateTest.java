package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4CertificateTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4LakePlacement;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

class NativeQ4CertificateTest {
    @Test void aTrialKeepsTheLakeTopBeforeTheProducerIsStamped() {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        preset.world().properties.heightReference = 192;
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, 16, 16, 62, new ReadParameters());
        int size = StoredForm.EDGE * StoredForm.EDGE;
        byte[] flags = new byte[size];
        short[] bed = new short[size], lakes = new short[size];
        Arrays.fill(flags, (byte) (StoredForm.OWNED | StoredForm.LAKE));
        Arrays.fill(bed, (short) (97 / StoredForm.Z_QUANTUM));
        Arrays.fill(lakes, (short) 1);
        var tile = new StoredForm.Tile(0, 0, new short[size], bed, flags, lakes);
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[]{100}, new int[]{256}, 0, 0, 1, 1, new int[2], new int[0]);
        var context = CanonicalWorldFixture.context(preset, 0, (x, z) -> true, new AtomicInteger());
        try (var reader = new FluvialReader(new StoredForm(h, new StoredForm.Tile[]{tile}, vectors))) {
            var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 120, 120)), 192);
            var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
            var base = new NativeAdaptivePlacementBase(context, overlay, layout, SolveControl.NONE);
            try (var view = NativeQ4Placement.view(context.generator.getHeightmap(), base, reader, overlay, true, null)) {
                var sample = new BlockSample();
                assertEquals(192, context.levels.worldHeight);
                assertTrue(view.sample(48, 48, sample));
                assertEquals(BlockSample.LAKE, sample.landform);
                assertEquals(100.0, sample.water, "the trial passes the reader's level to the quantizer");
                assertEquals(100, new NativeQ4Placement(context.levels).quantizer().waterTopY(sample.water));
            }
        } finally {
            context.close();
        }
    }

    @Test void preparationKeepsTheStoredWaterBlockAtScale192() {
        var quantizer = new NativeQ4Placement(new Levels(192, 63)).quantizer();
        assertEquals(100, quantizer.waterTopY(100));
        assertEquals(99, quantizer.waterTopY(Math.nextDown(100f)));
    }

    private static final Levels LEVELS = new Levels(256, 8);
    private record Call(int side, int x, int z, long ground, long water, byte mark) {}

    private static final class Trace implements SolveControl {
        int checks, samples, cancelAt;
        boolean interior, step, failOutside;
        Set<Column> missing = Set.of();
        final List<Call> calls = new ArrayList<>();
        long hash;
        @Override public boolean cancelled() {
            checks++;
            hash = 31 * hash + 3;
            calls.add(new Call(0, 0, 0, 0, 0, (byte) 0));
            return checks == cancelAt;
        }
        @Override public void progress(String stage, double fraction) {}
        FilteredBase traced(boolean after) {
            var view = Q4CertificateTest.view(after && !interior, null);
            return new FilteredBase() {
                public double height(int x, int z) { return view.height(x, z); }
                public boolean sample(int x, int z, BlockSample out) {
                    samples++;
                    hash = 31 * (31 * (31 * hash + (after ? 2 : 1)) + x) + z;
                    if (failOutside && (x < -17 || x > 32 || z < -17 || z > 32)
                        || !missing.isEmpty() && missing.contains(new Column(x, z))) {
                        calls.add(new Call(after ? -2 : -1, x, z, 0, 0, (byte) 0));
                        return false;
                    }
                    boolean ok = view.sample(x, z, out);
                    if (step && x >= -40 && x <= 75 && z >= -14 && z <= 31) {
                        out.height = out.bed = 16;
                        out.water = z < 6 ? 20 : 18;
                        out.landform = BlockSample.LAKE;
                        out.lake = 0;
                    }
                    if (interior && after && x == 9 && z == 4) {
                        out.height = out.bed = 21;
                        out.water = Double.NaN;
                        out.landform = BlockSample.FLOODPLAIN;
                        out.lake = -1;
                    }
                    calls.add(new Call(after ? 2 : 1, x, z, Double.doubleToRawLongBits(out.height),
                        Double.doubleToRawLongBits(out.water), out.landform));
                    return ok;
                }
                public void close() { view.close(); }
            };
        }
    }

    @Test void trialSamplesAndChecksStayInTheOriginalOrder() {
        var gate = new NativeQ4Placement(new Levels(256, 8));
        var trace = new Trace();
        var paid = new Column(1, 0);
        var wet = new Column(20, 8);
        var trial = new Trial(20, (x, z, raw, out) -> {}, (x, z, raw, out) -> {}, Set.of(paid),
            Set.of(wet), wet, Set.of(new Column(24, 8)));
        var result = gate.verifyNative(trace.traced(false), trace.traced(true), trial, trace);
        assertEquals(191107689313533369L, trace.hash);
        assertEquals(12, trace.checks);
        assertEquals(25094, trace.samples);
        assertEquals("unpaid halo column changed at Column[x=0, z=0]", result.rejection());
    }

    @Test void distantProtectionAndRetainedLakeReuseVerifiedPlans() {
        var grants = new java.util.ArrayList<Long>();
        var gate = new NativeQ4Placement(new Levels(256, 8), false, grants::add);
        var trace = new Trace();
        trace.interior = true;
        var wet = new Column(20, 8);
        var trial = new Trial(20, (x, z, raw, out) -> {}, (x, z, raw, out) -> {}, Set.of(new Column(9, 4)),
            Set.of(wet), wet, Set.of(new Column(33, 17)));
        var result = gate.verifyNative(trace.traced(false), trace.traced(true), trial, trace);
        assertEquals(new Result(20, 21, 0, 1, null), result);
        assertEquals(715678799085873790L, trace.hash);
        assertEquals(24, trace.checks);
        assertEquals(50872, trace.samples);
        assertEquals(0L, grants.getLast());
        assertTrue(grants.stream().anyMatch(n -> n > 0));
        // The 3x3 halo crosses the resize threshold at nine distinct chunks. One
        // further chunk protects the remote point. Only then is the wet FIFO allocated.
        long resize = 80 + 2 * (32 + 16 * 8) + 2 * (32 + 32 * 8) + 8 * 176;
        assertEquals(resize, Q4LakePlacement.actualPlansBytes(9, false));
        long origins = Q4LakePlacement.originBytes(1);
        assertTrue(grants.contains(origins + resize));
        long plans = Q4LakePlacement.actualPlansBytes(10, false);
        assertTrue(grants.contains(plans + Q4LakePlacement.actualFloodQueueBytes(1)));
        // The distant protected chunk is allocated only after the origin set retires.
        assertEquals(origins + plans - 176 + FluvialWaterPlanner.actualTrialFluidBytes(0), java.util.Collections.max(grants));
        var shortage = new RuntimeException("test grant");
        var refusing = new NativeQ4Placement(new Levels(256, 8), false, n -> { if (n > 0) throw shortage; });
        assertSame(shortage, assertThrows(RuntimeException.class, () ->
            refusing.verifyNative(trace.traced(false), trace.traced(true), trial, trace)));
    }

    private static Trial interiorTrial() {
        var wet = new Column(20, 8);
        return new Trial(20, (x, z, raw, out) -> {}, (x, z, raw, out) -> {}, Set.of(new Column(9, 4)),
            Set.of(wet), wet, Set.of(new Column(33, 17)));
    }

    @Test void cancelledOrMissingFirstColumnPrecedesAnyPageGrant() {
        var grants = new ArrayList<Long>();
        var denied = new IllegalStateException("premature page allocation");
        var gate = new NativeQ4Placement(LEVELS, false, n -> {
            grants.add(n);
            if (n > 0) throw denied;
        });
        for (int check : new int[]{1, 2}) {
            var trace = new Trace();
            trace.interior = true;
            trace.cancelAt = check;
            assertThrows(CancellationException.class, () ->
                gate.verifyNative(trace.traced(false), trace.traced(true), interiorTrial(), trace));
            assertEquals(check, trace.checks);
            assertEquals(check == 1 ? 0 : 2, trace.samples);
        }
        var trace = new Trace();
        trace.missing = Set.of(new Column(9, 4));
        var first = gate.verifyNative(trace.traced(false), trace.traced(true), interiorTrial(), trace);
        assertEquals("missing exact column at (9, 4)", first.rejection());
        assertEquals(1, trace.samples);
        assertEquals(List.of(0L, 0L, 0L), grants);
    }

    /** The independent 4762d9fa paid prefix checks each uncached plan, then samples
     * the ordinary dense planner. The fixtures stop before starting the second plan. */
    private static void legacyPaidPrefix(Trace trace) {
        var before = legacySampler(trace.traced(false));
        var after = legacySampler(trace.traced(true));
        trace.check();
        before.sample(9, 4);
        after.sample(9, 4);
        trace.check();
        FluvialWaterPlanner.plan(LEVELS, before, 0, 0);
        trace.check();
        fail("the requested failure was not reached");
    }

    @Test void midTrialCancellationAndFirstOuterMissKeepTheDenseTrace() {
        for (boolean outer : new boolean[]{false, true}) {
            var old = new Trace();
            var now = new Trace();
            old.interior = now.interior = true;
            old.failOutside = now.failOutside = outer;
            old.step = now.step = outer;
            old.cancelAt = now.cancelAt = 3;
            var grants = new ArrayList<Long>();
            var gate = new NativeQ4Placement(LEVELS, false, grants::add);
            if (outer) {
                var expected = assertThrows(PackedRefusal.class, () -> legacyPaidPrefix(old));
                var result = gate.verifyNative(now.traced(false), now.traced(true), interiorTrial(), now);
                assertEquals(expected.getMessage(), "Uncertified packed Q4: " + result.rejection());
                assertEquals(2503, now.samples);
                assertEquals(2, now.checks);
            } else {
                assertThrows(CancellationException.class, () -> legacyPaidPrefix(old));
                assertThrows(CancellationException.class, () ->
                    gate.verifyNative(now.traced(false), now.traced(true), interiorTrial(), now));
                assertEquals(2502, now.samples);
                assertEquals(3, now.checks);
            }
            assertEquals(old.calls, now.calls);
            assertEquals(0L, grants.getLast());
        }
    }

    @Test void firstBandSplitDenialReleasesOnlyTheTrialWorkspace() {
        var trace = new Trace();
        trace.step = trace.interior = true;
        var grants = new ArrayList<Long>();
        var denial = new IllegalStateException("first band split denied");
        long held = 512 + 4096 + 1024;
        long page = held + Q4LakePlacement.actualPlansBytes(1, false);
        long split = page + FluvialWaterPlanner.actualTrialFluidBytes(2);
        var gate = new NativeQ4Placement(LEVELS, false, n -> {
            grants.add(n);
            if (n == split) throw denial;
        });
        gate.receipts(512);
        gate.proposal(4096);
        gate.readers(1024);
        grants.clear();
        assertSame(denial, assertThrows(IllegalStateException.class, () ->
            gate.verifyNative(trace.traced(false), trace.traced(true), interiorTrial(), trace)));
        assertEquals(2502, trace.samples);
        assertEquals(2, trace.checks);
        assertEquals(List.of(held + 400, page, page + FluvialWaterPlanner.actualTrialFluidBytes(0),
            page + FluvialWaterPlanner.actualTrialFluidBytes(1), split, held), grants);
        gate.readers(0);
        assertEquals(512L + 4096, grants.getLast());
        gate.proposal(0);
        assertEquals(512L, grants.getLast());
        gate.receipts(0);
        assertEquals(0L, grants.getLast());
    }

    @Test void packedEvidenceHasTheSameNativeDecisionAndFirstMissingColumn() {
        var grants = new java.util.ArrayList<Long>();
        var gate = new NativeQ4Placement(new Levels(256, 8), false, grants::add);
        assertFalse(gate.retainFrame());
        assertTrue(new NativeQ4Placement(new Levels(256, 8), true).retainFrame());
        var a = Q4CertificateTest.receipt();
        var wet = new java.util.LinkedHashSet<Column>();
        for (int z = -4; z <= 8; z++) for (int x = 1; x <= 21; x++) {
            if (x != 1 || z != 0) wet.add(new Column(x, z));
        }
        assertEquals(List.copyOf(wet), List.copyOf(a.retainedWet()));
        var old = new Admission(a.epoch(), a.lakeKey(), a.inlet(), a.wetReceiver(), a.wetAnchor(), a.outlet(),
            a.latticeSpacing(), a.paidArea(), a.paidColumns(), a.wetBefore(), a.paidVolume(), a.refundedVolume(),
            a.lakeWater(), Set.of(new Column(1, 0)), null, wet,
            new java.util.LinkedHashMap<>(a.protectedBlocks()), Set.copyOf(a.drySupport()), a.minimumMeanDepth());
        var left = new Trace();
        var right = new Trace();
        legacyPacked(old, left);
        gate.verifyFinalNative(right.traced(true), a, right);
        assertEquals(left.calls, right.calls);
        assertEquals(Q4LakePlacement.actualPlansBytes(4, true), java.util.Collections.max(grants));
        assertEquals(0L, grants.getLast());

        // Same Column.hashCode: the first dense scan reaches the negative z coordinate first.
        var first = new Column(7, -15);
        var second = new Column(6, 16);
        assertEquals(first.hashCode(), second.hashCode());
        var missingOld = new Trace();
        var missingNow = new Trace();
        missingOld.missing = missingNow.missing = Set.of(first, second);
        var expected = assertThrows(PackedRefusal.class, () -> legacyPacked(old, missingOld));
        var observed = assertThrows(PackedRefusal.class, () -> gate.verifyFinalNative(missingNow.traced(true), a, missingNow));
        assertEquals(missingOld.calls, missingNow.calls);
        assertEquals(expected.getMessage(), observed.getMessage());
        assertTrue(observed.getMessage().contains("7, -15"), observed::getMessage);
        assertEquals(0L, grants.getLast());
    }

    // 4762d9fa NativeQ4Placement.verifyFinalNative used a map of dense plans.
    // Keep its independent lookup, sample and check order for the known successful fixture.
    private static void legacyPacked(Admission a, Trace trace) {
        var view = trace.traced(true);
        var sampler = legacySampler(view);
        var plans = new HashMap<Column, WaterPlan>();
        var sample = new BlockSample();
        for (Column point : a.paidBlocks()) {
            trace.check();
            Cell paid = sampler.sample(point.x(), point.z());
            assertEquals(21, WaterSurfaceResolver.floorY(paid, LEVELS));
            assertEquals(WaterSurfaceResolver.NO_WATER, WaterSurfaceResolver.surfaceY(paid, LEVELS));
            assertEquals(FluvialLandform.FLOODPLAIN, paid.fluvialLandform);
            legacyDry(legacyPlan(sampler, plans, point, trace), point, 21);
        }
        assertTrue(view.sample(a.wetAnchor().x(), a.wetAnchor().z(), sample));
        int lake = sample.lake;
        assertTrue(lake >= 0);
        long depth = 0;
        for (Column point : a.retainedWet()) {
            trace.check();
            var plan = legacyPlan(sampler, plans, point, trace);
            assertTrue(view.sample(point.x(), point.z(), sample));
            assertEquals(lake, sample.lake);
            int i = WaterPlan.column(point.x() - plan.minBlockX(), point.z() - plan.minBlockZ());
            assertTrue(plan.hasWater(i));
            assertEquals(FluvialLandform.LAKE, plan.landform(i));
            assertEquals(20, plan.surface(i));
            assertEquals(20, plan.waterTop(i));
            depth += 20L - plan.bed(i);
        }
        assertTrue(depth >= a.minimumMeanDepth() * a.retainedWet().size());
        for (var entry : a.protectedBlocks().entrySet()) {
            trace.check();
            var point = entry.getKey();
            assertTrue(view.sample(point.x(), point.z(), sample));
            assertEquals(entry.getValue(), new ProtectedColumn(sample.height, sample.water, sample.landform));
            if (Double.isNaN(sample.water)) legacyDry(legacyPlan(sampler, plans, point, trace), point, (int) sample.height);
        }
    }

    private static void legacyDry(WaterPlan plan, Column point, int solid) {
        int i = WaterPlan.column(point.x() - plan.minBlockX(), point.z() - plan.minBlockZ());
        assertFalse(plan.hasWater(i));
        assertTrue(!plan.hasSeal(i) || plan.sealTop(i) <= solid);
    }

    private static WaterPlan legacyPlan(FluvialWaterPlanner.ColumnSampler sampler, Map<Column, WaterPlan> plans,
                                        Column point, SolveControl control) {
        var origin = new Column(Math.floorDiv(point.x(), 16) * 16, Math.floorDiv(point.z(), 16) * 16);
        return plans.computeIfAbsent(origin, key -> {
            control.check();
            return FluvialWaterPlanner.plan(LEVELS, sampler, key.x(), key.z());
        });
    }

    private static FluvialWaterPlanner.ColumnSampler legacySampler(FilteredBase view) {
        var sample = new BlockSample();
        var cell = new Cell();
        return (x, z) -> {
            if (!view.sample(x, z, sample)) {
                throw new PackedRefusal("Uncertified packed Q4: missing exact column at (" + x + ", " + z + ")");
            }
            cell.height = (float) (sample.height / LEVELS.worldHeight);
            cell.fluvialLandform = RealisticFluvialOverlay.landform(sample);
            cell.fluvialWaterLevel = FluvialLandform.holdsWater(cell.fluvialLandform)
                ? (float) (sample.water / LEVELS.worldHeight) : 0;
            cell.fluvialBlock = sample.exactColumn;
            return cell;
        };
    }
}
