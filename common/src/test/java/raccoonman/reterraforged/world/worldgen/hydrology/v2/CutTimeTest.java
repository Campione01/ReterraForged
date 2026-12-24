package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CutTimeTest {
    private final StreamPowerIncision.Profile profile =
        new StreamPowerIncision.Profile(StreamPowerIncision.CutTime.EXACT);
    private final ErosionParameters p = ErosionParameters.builder().set("streamPowerThreshold", "0")
        .set("softIncisionCap", "false").build();
    private final CutReceipt cut = new CutReceipt();

    private final double b1, b2, k1, k2, k3;

    CutTimeTest() {
        float[] base = new float[9], ones = new float[9];
        byte[] owned = new byte[9];
        Arrays.fill(base, 200);
        Arrays.fill(ones, 1);
        Arrays.fill(owned, (byte) 1);
        var state = new ErosionState(new Lattice(3, 3, 8), base, owned, ones, ones, 62);
        var geology = StreamPowerIncision.Geology.create(14L, base);
        for (int x = -4096; x <= 4096; x += 64) {
            state.epochOriginX = x - 8;
            profile.load(geology, state, 4);
            profile.at(0);
            double a = profile.bottom, first = profile.factor;
            if (a > 25) continue;
            profile.at(a);
            double b = profile.bottom, second = profile.factor;
            if (b > 60 || b - a < 2) continue;
            profile.at(b);
            if (profile.bottom - b < 2) continue;
            b1 = 200 - a;
            b2 = 200 - b;
            k1 = first;
            k2 = second;
            k3 = profile.factor;
            return;
        }
        throw new AssertionError("no three-layer native column");
    }

    private void closed(double end, int n, double stock) {
        assertEquals(n, cut.segments);
        double elapsed = 0;
        double level = 200;
        for (var layer : cut.layers) {
            assertEquals(elapsed, layer.start());
            assertEquals(level, layer.entry());
            assertTrue(layer.end() >= elapsed && layer.end() <= 1);
            elapsed = layer.end();
            level = layer.exit();
        }
        assertEquals(end, level);
        assertEquals(stock, cut.remaining);
        assertEquals(1, elapsed + stock);
    }

    @Test
    void homogeneousBedMatchesTheExponentialAndKeepsEulerDefault() {
        double exact = profile.cut(p, 200, 200, 192, 1, 8, 8, 0, 2, 0.1, cut);
        assertEquals(192 + 8 * Math.exp(-0.1), exact, 1e-12);
        closed(exact, 1, 0);
        assertEquals(StreamPowerIncision.CutTime.EULER, StreamPowerIncision.CUT_TIME);
        assertEquals(StreamPowerIncision.CutTime.EXACT, StreamPowerIncision.CutTime.parse("exact"));
        assertThrows(IllegalArgumentException.class, () -> StreamPowerIncision.CutTime.parse("other"));
    }

    @Test
    void oneContactUsesLogarithmicTime() {
        double first = Math.log(100 / (b1 - 100)) / k1;
        double scale = first + Math.log((b1 - 100) / (b1 - 101)) / k2;
        double end = profile.cut(p, 200, 200, 100, 1, 8, 8, 0, 2, scale, cut);
        assertEquals(b1 - 1, end, 1e-11);
        assertEquals(first / scale, cut.layers.getFirst().end(), 1e-12);
        assertEquals(CutReceipt.Exit.CONTACT, cut.layers.getFirst().reason());
        closed(end, 2, 0);
    }

    @Test
    void twoContactsDebitTheSameClock() {
        double first = Math.log(100 / (b1 - 100)) / k1;
        double second = Math.log((b1 - 100) / (b2 - 100)) / k2;
        double scale = first + second + Math.log((b2 - 100) / (b2 - 101)) / k3;
        double end = profile.cut(p, 200, 200, 100, 1, 8, 8, 0, 2, scale, cut);
        assertEquals(b2 - 1, end, 1e-11);
        assertEquals((first + second) / scale, cut.layers.get(1).end(), 1e-12);
        assertEquals(2, profile.crossings);
        closed(end, 3, 0);
    }

    @Test
    void coverExhaustionRenewsTheDepthFactor() {
        var soft = p.toBuilder().set("softIncisionCap", "true").build();
        double end = profile.cut(soft, 200, 200, 192, 1, 8, 8, 0.25, 2, 0.1, cut);
        double time = Math.log(8 / 7.75) / 0.2;
        assertEquals(time, cut.layers.getFirst().end(), 1e-12);
        assertEquals(CutReceipt.Exit.COVER_SPENT, cut.layers.getFirst().reason());
        assertFalse(cut.layers.getLast().mobile());
        assertEquals(192 + 7.75 * Math.exp(-(1 - time) * 0.1 * (1 - 0.25 / 96)), end, 1e-12);
        closed(end, 2, 0);
    }

    @Test
    void thresholdCannotSpendTimeOrCut() {
        var threshold = p.toBuilder().set("streamPowerThreshold", "15").build();
        double end = profile.cut(threshold, 200, 200, 192, 1, 8, 8, 0.25, 2, 0.1, cut);
        assertEquals(200, end);
        assertEquals(CutReceipt.Exit.THRESHOLD, cut.layers.getFirst().reason());
        closed(end, 1, 1);
    }
}
