package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CutReceiptTest {
    private final StreamPowerIncision.Profile profile = new StreamPowerIncision.Profile();
    private final ErosionParameters p = ErosionParameters.builder().build();

    @Test
    @ResourceLock(Resources.SYSTEM_ERR)
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void previewDefaultsDoNotEnableStrataDiagnostics() {
        String flag = "rtf.fluvial.publicationMetrics";
        String saved = System.getProperty(flag);
        var original = System.err;
        var bytes = new ByteArrayOutputStream();
        try (var capture = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            System.setErr(capture);
            System.clearProperty(flag);
            StreamPowerIncision.Geology.create(14L, new float[1]);
            assertFalse(bytes.toString(StandardCharsets.UTF_8).contains("RTF_STRATA"));
            System.setProperty(flag, "true");
            StreamPowerIncision.Geology.create(14L, new float[1]);
            assertTrue(bytes.toString(StandardCharsets.UTF_8).contains("RTF_STRATA seed=14"));
        } finally {
            System.setErr(original);
            if (saved == null) System.clearProperty(flag);
            else System.setProperty(flag, saved);
        }
    }

    private int contact() {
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
            int depth = (int) profile.bottom;
            if (depth > 25) continue;
            profile.at(depth);
            if (profile.hard && profile.bottom - depth > 8) return 200 - depth;
        }
        throw new AssertionError("missing contact");
    }

    @Test
    void crossingSpendsOnlyTheTimeToTheContact() {
        int b = contact();
        var cut = new CutReceipt();
        double observed = profile.cut(p, 200, b + 1, b - 2, 1, 200, 8, 0, 2, p.incisionPerStep(), cut);
        assertEquals(profile.cut(p, 200, b + 1, b - 2, 1, 200, 8, 0, 2), observed);
        // The contact time is independent of whether the next layer is erodible.
        var first = cut.layers.getFirst();
        assertEquals(0, first.start());
        assertEquals(1, cut.remaining + cut.layers.getLast().end(), 1e-12);
        assertEquals(CutReceipt.Exit.CONTACT, first.reason());
        assertEquals(1.0 / (first.rate() * (b - first.goal())), first.end(), 1e-12);
        assertEquals(first.end(), cut.layers.get(1).start());
    }

    @Test
    void coverAndRockStayInsideOneStepAndReportTheSameOrdinaryCut() {
        int b = contact();
        var cut = new CutReceipt();
        double expected = profile.cut(p, 200, b, b - 8, 1, 200, 8, 0.25, 2);
        assertEquals(expected, profile.cut(p, 200, b, b - 8, 1, 200, 8, 0.25, 2, p.incisionPerStep(), cut));
        assertEquals(2, cut.layers.size());
        var first = cut.layers.getFirst();
        var second = cut.layers.getLast();
        assertEquals(CutReceipt.Exit.COVER_SPENT, first.reason());
        assertTrue(first.mobile());
        assertFalse(second.mobile());
        assertEquals(first.end(), second.start());
        assertEquals(first.exit(), second.entry());
        assertEquals(expected, second.exit());
        assertEquals(1, second.end());
        assertEquals(0, cut.remaining);
    }

    @Test
    void resistantBedPreservesAllUnusedTime() {
        int b = contact();
        var cut = new CutReceipt();
        assertEquals(b, profile.cut(p, 200, b, b - 0.25, 1, 200, 8, 0, 2, p.incisionPerStep(), cut));
        assertEquals(1, cut.remaining);
        assertEquals(2, cut.layers.getFirst().kind());
        assertEquals(CutReceipt.Exit.THRESHOLD, cut.layers.getFirst().reason());
    }
}
