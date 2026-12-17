package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePasses.Proof;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class NativeOwnedRootTest {
    private static final Profile PROFILE = new Profile(128, 32, 4);
    private static final Bounds ROOT = new Bounds(-128, 0, 0, 128);
    private static final Bounds FRAME = new Bounds(-129, -1, 1, 129);

    @Test
    void climateRowsMatchScalarBitsAcrossControlEdgesAndLeaveMissingRowsUntouched() {
        for (int origin : new int[]{-128, Integer.MIN_VALUE + 4096, Integer.MAX_VALUE - 4095}) {
            var climate = climate(origin, origin, 5, 3);
            var output = new float[262];
            for (int dz = 0; dz <= 128; dz++) {
                for (int dx : new int[]{0, 1, 17, 63, 64, 129, 255, 256}) {
                    int count = 257 - dx;
                    Arrays.fill(output, -0.0f);
                    assertTrue(climate.tryFillRow(origin + dx, origin + dz, output, 2, count));
                    assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits(output[1]));
                    assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits(output[2 + count]));
                    for (int i = 0; i < count; i++) {
                        assertTrue(output[i + 2] > 0f);
                        assertEquals(Float.floatToRawIntBits(climate.weightAt(origin + dx + i, origin + dz)),
                            Float.floatToRawIntBits(output[i + 2]));
                    }
                }
            }
            Arrays.fill(output, -0.0f);
            assertFalse(climate.tryFillRow(origin + 255, origin, output, 0, 3));
            assertFalse(climate.tryFillRow(origin - 1, origin, output, 0, 2));
            assertFalse(climate.tryFillRow(origin, origin + 129, output, 0, 1));
            assertFalse(climate.tryFillRow(Integer.MAX_VALUE, origin, output, 0, 2));
            assertFalse(climate.tryFillRow(origin, Integer.MIN_VALUE, output, 0, 1));
            assertTrue(climate.tryFillRow(origin, origin, output, output.length, 0));
            for (float value : output) assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits(value));
        }
        var singleton = climate(0, 0, 1, 1);
        float[] only = new float[1];
        assertTrue(singleton.tryFillRow(0, 0, only, 0, 1));
        assertEquals(Float.floatToRawIntBits(singleton.weightAt(0, 0)), Float.floatToRawIntBits(only[0]));
    }

    @Test
    void incompleteClimateRowsPreserveTheFirstHeightOrMissingRunoffRefusal() {
        var owned = new NativeAdaptiveCoverage(FRAME, SolveControl.NONE, (x, z) -> Kind.OWNED);
        for (boolean lastRow : new boolean[]{false, true}) {
            var rain = new NativeOwnedRoot.ClimateRunoff(climate(-128, 0, lastRow ? 3 : 2, lastRow ? 2 : 3));
            int missingX = lastRow ? -128 : -63, missingZ = lastRow ? 65 : 0;
            for (boolean failAtMissingHeight : new boolean[]{false, true}) {
                var reads = new AtomicInteger();
                var actual = assertThrows(Refusal.class, () -> NativeOwnedRoot.stage(ROOT, PROFILE, FRAME, owned, box -> {}, (x, z) -> {
                    reads.incrementAndGet();
                    if (x == missingX && z == missingZ && failAtMissingHeight) throw new Refusal(Reason.UNCERTIFIED_LEAF, "height");
                    return -0.0f;
                }, rain, SolveControl.NONE, (box, proof) -> fail()));
                assertEquals(missingZ * PROFILE.coarse() + missingX - ROOT.x0() + 1, reads.get());
                assertEquals(failAtMissingHeight ? Reason.UNCERTIFIED_LEAF : Reason.MISSING_SURFACE, actual.reason());
                assertEquals(new Refusal(actual.reason(), failAtMissingHeight ? "height" :
                    "no exact climate runoff at " + missingX + ", " + missingZ).getMessage(), actual.getMessage());
            }
        }
    }

    private static ClimateRunoffControls climate(int x, int z, int width, int height) {
        return ClimateRunoffControls.build(42, "0".repeat(64), "row-test",
            new ClimateRunoffControls.ControlBounds(x, z, width, height), (wx, wz, sample) -> {
                int bits = Integer.rotateLeft(wx * 137, 13) ^ (wz * 727);
                var biome = (bits & 1024) == 0 ? ClimateRunoffControls.Biome.DESERT : ClimateRunoffControls.Biome.GRASSLAND;
                sample.set((bits >>> 24) / 64f - 2f, ((bits >>> 12) & 255) / 77f - 1f,
                    (bits & 512) != 0 ? -0.0f : (bits >>> 16) & 255, biome);
            }, SolveControl.NONE);
    }

    @Test
    void stagedRootReportsTheFirstInvalidColumnInTheScalarOrder() {
        var owned = new NativeAdaptiveCoverage(FRAME, SolveControl.NONE, (x, z) -> Kind.OWNED);
        var scalar = new NativeAdaptivePasses(PROFILE.coarse(), owned, SolveControl.NONE);
        for (boolean invalidHeight : new boolean[]{false, true}) {
            NativeAdaptivePasses.Height raw = (x, z) -> z == 7 && x == -42 && invalidHeight || z == 8 ? Float.NaN : height(x, z);
            NativeAdaptivePasses.Height rain = (x, z) -> z == 7 && x == -42 ? Float.POSITIVE_INFINITY : runoff(x, z);
            var root = NativeOwnedRoot.stage(ROOT, PROFILE, FRAME, owned, box -> {}, raw, rain, SolveControl.NONE,
                (box, proof) -> fail("an invalid root was committed"));
            var expected = assertThrows(Refusal.class, () -> scalar.prove(ROOT, ROOT.area(),
                (x, z) -> new Sample(raw.at(x, z), rain.at(x, z)), null));
            var actual = assertThrows(Refusal.class, root::evaluate);
            assertEquals(expected.reason(), actual.reason());
            assertEquals(expected.getMessage(), actual.getMessage());
        }
    }

    @Test
    void parallelProofsMatchScalarPerimeterBitsAndRespectTheOneColumnHalo() {
        var owned = new NativeAdaptiveCoverage(FRAME, SolveControl.NONE, (x, z) -> Kind.OWNED);
        var expected = new ArrayList<Entry>();
        reference(ROOT, 0, new NativeAdaptivePasses(PROFILE.coarse(), owned, SolveControl.NONE), expected);
        assertTrue(expected.stream().anyMatch(e -> e.level == 2));
        var owner = Thread.currentThread();
        var reads = new AtomicInteger();
        var commits = new AtomicInteger();
        var root = NativeOwnedRoot.stage(ROOT, PROFILE, FRAME, owned, box -> assertEquals(ROOT, box), (x, z) -> {
            assertSame(owner, Thread.currentThread());
            reads.incrementAndGet();
            return height(x, z);
        }, NativeOwnedRootTest::runoff, SolveControl.NONE, (box, proof) -> {
            assertSame(owner, Thread.currentThread());
            Entry scalar = expected.get(commits.getAndIncrement());
            assertEquals(scalar.bounds, box);
            assertEquals(scalar.proof.x(), proof.x());
            assertEquals(scalar.proof.z(), proof.z());
            assertEquals(scalar.proof.sample(), proof.sample());
            assertEquals(scalar.proof.rawBoundary(), proof.rawBoundary());
            assertEquals(scalar.proof.raisedBoundary(), proof.raisedBoundary());
            assertEquals(scalar.proof.grade(), proof.grade());
            float[] perimeter = scalar.proof.perimeter();
            assertEquals(perimeter.length, proof.perimeter().length);
            for (int i = 0; i < perimeter.length; i++) {
                assertEquals(Float.floatToRawIntBits(perimeter[i]), Float.floatToRawIntBits(proof.perimeter()[i]));
            }
        });
        assertNotNull(root);
        assertEquals(ROOT.area(), reads.get());
        try (var rows = new RowParallel(2)) {
            rows.forTasks(2, i -> {
                if (i == 0) {
                    assertNotSame(owner, Thread.currentThread());
                    root.evaluate();
                }
            });
        }
        assertEquals(0, commits.get());
        for (Entry scalar : expected) {
            var site = root.visit(scalar.bounds, scalar.level);
            if (scalar.level < 2 && scalar.proof.raisedBoundary()) assertNull(site);
            else {
                assertNotNull(site);
                assertEquals(scalar.proof.x(), site.x());
                assertEquals(scalar.proof.z(), site.z());
                assertEquals(scalar.proof.sample(), site.base());
            }
        }
        assertEquals(expected.size(), commits.get());
        assertEquals(ROOT.area(), reads.get());

        var coast = new NativeAdaptiveCoverage(FRAME, SolveControl.NONE,
            (x, z) -> x == ROOT.x1() && z == ROOT.z0() + 37 ? Kind.SEA : Kind.OWNED);
        assertNull(NativeOwnedRoot.stage(ROOT, PROFILE, FRAME, coast, box -> fail("prefilled an ineligible coastal root"),
            NativeOwnedRootTest::height, NativeOwnedRootTest::runoff, SolveControl.NONE, (box, proof) -> fail()));
    }

    private record Entry(Bounds bounds, int level, Proof proof) {}

    private static void reference(Bounds box, int level, NativeAdaptivePasses passes, List<Entry> output) {
        var proof = passes.prove(box, box.area(), (x, z) -> new Sample(height(x, z), runoff(x, z)), null);
        assertNotNull(proof);
        output.add(new Entry(box, level, proof));
        if (level == 2 || !proof.raisedBoundary()) return;
        int step = level == 0 ? PROFILE.middle() : PROFILE.thalweg();
        for (int z = box.z0(); z < box.z1(); z += step) for (int x = box.x0(); x < box.x1(); x += step) {
            reference(new Bounds(x, z, x + step, z + step), level + 1, passes, output);
        }
    }

    private static float height(int x, int z) {
        return Math.floorMod(x, 32) == 16 ? 7f : (z & 1) == 0 ? -0.0f : 0.0f;
    }

    private static float runoff(int x, int z) { return (x + z) % 5 == 0 ? 0x1.8p43f : 0x1.4p-9f; }
}
