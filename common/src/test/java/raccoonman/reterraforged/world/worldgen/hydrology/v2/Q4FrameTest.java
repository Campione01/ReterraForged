package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate.*;

class Q4FrameTest {
    private static final class Trace implements SolveControl {
        final List<String> calls = new ArrayList<>();
        final String failure;
        int row;

        Trace(String failure) { this.failure = failure; }
        public boolean cancelled() { calls.add("row"); return ++row == 2 && failure.equals("cancel"); }
        public void progress(String stage, double fraction) {}

        FilteredBase view(String name) {
            return new FilteredBase() {
                public double height(int x, int z) {
                    calls.add("height " + x + " " + z);
                    if (failure.equals("height") && x == 1 && z == 0) return Double.MAX_VALUE;
                    return x == -2 ? -0.0 : 16 + Math.scalb((double) x, -20);
                }
                public boolean sample(int x, int z, BlockSample out) {
                    calls.add(name + " " + x + " " + z);
                    out.height = name.equals("before") ? 16 + z * 0.25 : (x == -1 ? -0.0 : 21);
                    out.water = name.equals("before") ? 20 + x * 0.125 : Float.intBitsToFloat(0x7fc1abce);
                    if (failure.equals("throw") && x == 1 && z == 0) throw new IllegalStateException(name);
                    return !failure.equals(name) || x != 1 || z != 0;
                }
                public void close() {}
            };
        }

        Frame run(boolean retain) {
            var bounds = new Q4LakePlacement.Bounds();
            bounds.add(new Column(-2, -1));
            bounds.add(new Column(100, 1));
            return Q4LakePlacement.frame(view("before"), view("after"), bounds, this, retain);
        }

        // 4762d9fa Q4LakePlacement.frame, fixed inclusive bounds [-2,100] x [-1,1].
        Frame legacy() {
            FilteredBase before = view("before"), after = view("after");
            float[] raw = new float[309], bg = new float[309], bw = new float[309];
            float[] ag = new float[309], aw = new float[309];
            var sample = new BlockSample();
            for (int z = -1, i = 0; z <= 1; z++) {
                check();
                for (int x = -2; x <= 100; x++, i++) {
                    raw[i] = (float) before.height(x, z);
                    if (!Float.isFinite(raw[i]) || !before.sample(x, z, sample)) return null;
                    bg[i] = (float) sample.height;
                    bw[i] = (float) sample.water;
                    if (!after.sample(x, z, sample)) return null;
                    ag[i] = (float) sample.height;
                    aw[i] = (float) sample.water;
                }
            }
            return new Frame(-2, -1, 103, 3, raw, bg, bw, ag, aw);
        }
    }

    @Test void retainedPlanesMatchTheLegacyRawBits() {
        Frame expected = new Trace("").legacy(), actual = new Trace("").run(true);
        assertEquals(expected.minX(), actual.minX());
        assertEquals(expected.minZ(), actual.minZ());
        assertEquals(expected.width(), actual.width());
        assertEquals(expected.height(), actual.height());
        assertEquals(expected.bytes(), actual.bytes());
        bits(expected.raw(), actual.raw());
        bits(expected.beforeGround(), actual.beforeGround());
        bits(expected.beforeWater(), actual.beforeWater());
        bits(expected.afterGround(), actual.afterGround());
        bits(expected.afterWater(), actual.afterWater());
    }

    private static void bits(float[] expected, float[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(actual[i]), "column " + i);
        }
    }

    @Test void publicationChecksEverySampleBeforeSettling() {
        for (String failure : List.of("", "height", "before", "after")) {
            var old = new Trace(failure);
            var now = new Trace(failure);
            var full = old.legacy();
            var check = now.run(false);
            assertEquals(old.calls, now.calls);
            assertEquals(failure.isEmpty(), check != null);
            if (check != null) {
                assertEquals(5 * AdaptiveLeaves.arrayBytes(4L * 103 * 3), full.bytes());
                assertEquals(21, full.afterGround()[308]);
                assertEquals(0, check.bytes());
                assertNull(check.raw());
                assertNull(check.beforeGround());
                assertNull(check.beforeWater());
                assertNull(check.afterGround());
                assertNull(check.afterWater());
            } else {
                assertEquals(failure + " 1 0", now.calls.getLast());
            }
            var a = D288BSettlementFixtures.dryLakeHead(new D288BMaterialGrid(14, 12, 4), 160, 0, () -> full != null);
            var b = D288BSettlementFixtures.dryLakeHead(new D288BMaterialGrid(14, 12, 4), 160, 0, () -> check != null);
            assertEquals(a.patch().cells(), b.patch().cells());
            assertEquals(a.patch().cubicBlocks(), b.patch().cubicBlocks());
            assertEquals(a.refund(), b.refund());
            assertEquals(failure.isEmpty() ? 80 : 160, b.refund().cubicBlocks());
        }
        for (boolean retain : new boolean[]{true, false}) {
            var legacy = new Trace("cancel");
            assertThrows(CancellationException.class, legacy::legacy);
            var trace = new Trace("cancel");
            assertThrows(CancellationException.class, () -> trace.run(retain));
            assertEquals(legacy.calls, trace.calls);
            assertEquals(311, trace.calls.size());
            var old = new Trace("throw");
            var now = new Trace("throw");
            var first = assertThrows(IllegalStateException.class, old::legacy);
            assertEquals(first.getMessage(), assertThrows(IllegalStateException.class, () -> now.run(retain)).getMessage());
            assertEquals(old.calls, now.calls);
            var box = new Q4LakePlacement.Bounds();
            box.add(new Column(0, 0));
            box.add(new Column(65535, 65535));
            assertThrows(ArithmeticException.class, () -> Q4LakePlacement.frame(null, null, box, trace, retain));
        }
    }
}
