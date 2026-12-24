package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

class ValleyJointFloodTest {
    private static final int EDGE = 9, MID = 4 * EDGE + 4;

    // Two spill points enter the same flat from opposite sides. The lower id
    // on the left wins even on the column immediately beside the right crest.
    private static float[] trough() {
        float[] g = new float[EDGE * EDGE];
        Arrays.fill(g, 20);
        Arrays.fill(g, MID - 4, MID + 5, 0);
        g[MID] = -0.0f;
        g[MID - 3] = g[MID + 3] = 5;
        g[MID - 4] = g[MID + 4] = Float.NEGATIVE_INFINITY;
        // A separate low sees just one crest, reached from the top edge.
        g[2] = 1;
        g[EDGE + 2] = 3;
        g[2 * EDGE + 2] = -2;
        return g;
    }

    @Test void cappedDiscoveryAndLazyCrestsKeepLowerIdOnTiedFronts() {
        var g = trough();
        var full = new ValleyFlood(EDGE);
        full.compute(g);
        var panel = new ValleyFlood(EDGE);
        panel.discover(g, 5);
        for (int k = 0; k < g.length; k++) {
            if (full.level[k] > 5) continue;
            assertEquals(Float.floatToRawIntBits(full.level[k]), Float.floatToRawIntBits(panel.level[k]));
            assertEquals(full.outlet[k], panel.outlet[k]);
            assertEquals(full.end[k], panel.end[k]);
        }
        panel.levels(g);
        assertEquals(MID - 3, panel.crest(MID + 2, g, null), "east propagation");
        for (int k = g.length - 1; k >= 0; k--) {
            if (g[k] < full.level[k]) assertEquals(full.outlet[k], panel.crest(k, g, null));
        }

        int[] domain = {MID - EDGE - 2, MID - EDGE - 1, MID - EDGE, MID - EDGE + 1, MID - EDGE + 2, MID - 3, MID - 2, MID - 1,
            MID, MID + 1, MID + 2, MID + 3, MID + EDGE - 2, MID + EDGE - 1, MID + EDGE, MID + EDGE + 1, MID + EDGE + 2};
        var seeds = new java.util.BitSet();
        for (int j = 0; j < domain.length; j++) {
            if (Math.abs(domain[j] - MID) <= 2) continue;
            seeds.set(domain[j]);
            domain[j] = ~domain[j];
        }
        var old = new LegacyFlood(EDGE, SolveControl.NONE);
        old.project(g, domain);
        panel.levels(g, domain, domain.length);
        for (int k = MID - 2; k <= MID + 2; k++) {
            assertEquals(old.level[k], panel.level[k]);
            assertEquals(old.outlet[k], panel.crest(k, g, seeds));
        }
    }

    // The relief panel keeps no ends. It asks for the end of a few cells after the raster passes, in several turns.
    @Test void knownLevelsGiveTheEndsAndDepthsOfTheFullFlood() {
        var random = new java.util.Random(71);
        int dry = 0, wet = 0, stops = 0;
        for (int n : new int[]{5, 12, 41}) {
            var full = new ValleyFlood(n);
            var lean = ValleyFlood.withoutEnds(n, SolveControl.NONE);
            for (int round = 0; round < 120; round++) {
                float[] g = new float[n * n], raw = new float[n * n], natural = new float[n * n];
                for (int k = 0; k < g.length; k++) {
                    g[k] = random.nextInt(round % 3 == 0 ? 400 : 23) == 0 ? Float.NEGATIVE_INFINITY : random.nextInt(1 + round % 9);
                    raw[k] = Float.isFinite(g[k]) ? random.nextInt(9) : g[k];
                }
                lean.levels(g);
                lean.depths(raw, natural);
                full.compute(raw);
                for (int k = 0; k < g.length; k++) assertEquals(full.level[k] - raw[k], natural[k]);
                full.compute(g);
                assertArrayEquals(full.level, lean.level);
                var cells = new java.util.BitSet();
                boolean finite = false;
                for (int j = 0; j < 4; j++) {
                    int k = (1 + random.nextInt(n - 2)) * n + 1 + random.nextInt(n - 2);
                    if (!Float.isFinite(g[k])) continue;
                    cells.set(k);
                    finite |= Float.isFinite(g[full.end[k]]);
                }
                lean.seedEnds(g);
                int answer;
                while ((answer = lean.finiteEnd(g, cells, 7)) < 0) stops++;
                assertEquals(finite ? 1 : 0, answer, "n=" + n + " round " + round);
                if (finite) dry++;
                else wet++;
                // The outlets are free again for the canonical crests.
                for (int k = cells.nextSetBit(0); k >= 0; k = cells.nextSetBit(k + 1)) {
                    assertEquals(full.outlet[k], lean.crest(k, g, null));
                }
            }
        }
        assertTrue(dry > 50 && wet > 20 && stops > 100, dry + " dry, " + wet + " wet, " + stops + " stops");
    }

    @Test void aCancelledCrestCanBeAskedForAgainOnNewLevels() {
        float[] g = trough();
        boolean[] cancel = {false};
        var interrupted = new ValleyFlood(EDGE, new SolveControl() {
            @Override public boolean cancelled() { return cancel[0]; }
            @Override public void progress(String stage, double fraction) { fail(); }
        });
        interrupted.levels(g);
        cancel[0] = true;
        assertThrows(CancellationException.class, () -> interrupted.crest(MID, g, null));
        cancel[0] = false;
        interrupted.levels(g);
        assertEquals(MID - 3, interrupted.crest(MID, g, null));
    }

    @Test void fullWidthReplayRestoresOriginalSampleBitsWithoutHeightQueries() {
        int edge = 73, h = 12;
        var grid = new Lattice(18, 18, h);
        float[] raw = new float[grid.size], dz = new float[grid.size];
        byte[] flags = new byte[grid.size], extra = new byte[grid.size];
        Arrays.fill(raw, 130);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
        int node = 8 * grid.width + 7;
        dz[node] = -21;
        flags[node] |= StoredForm.FLOODPLAIN;
        var state = new ErosionState(grid, raw, flags.clone(), raw, raw, 62);
        var read = new ReadParameters();
        var source = new TerraceDrainage.ParallelHeightSource() {
            @Override public float height(int x, int z) { return fail("shared point sampler"); }
            @Override public TerraceDrainage.HeightSource pointSampler() {
                return (x, z) -> (x + z) % 31 == 0 ? Float.NaN : 120 + (x - z) / 11f;
            }
        };
        var reference = source.pointSampler();
        var scalar = new ValleySection(state, -9, 7, dz, raw, flags, extra, read);
        float[] expected = new float[edge * edge];
        for (int i = 0; i < expected.length; i++)
            expected[i] = (float) scalar.sample(48 + i % edge, 60 + i / edge, reference);
        for (int n : new int[]{1, 2, 4, 8, 16}) {
            var stats = new ValleyGradeProjection.Counts();
            try (var rows = new RowParallel(n)) {
                stats.pool = rows;
                var section = new ValleySection(state, -9, 7, dz, raw, flags, extra, read);
                section.begin(stats);
                var base = new float[edge * edge];
                var initial = new float[edge * edge];
                assertTrue(section.preparePanel(48, 60, edge, source, initial, base, 0, SolveControl.NONE));
                assertArrayEquals(expected, initial);
                Arrays.fill(initial, Float.NaN);
                assertTrue(section.replayPanel(48, 60, edge, base, initial, SolveControl.NONE));
                assertArrayEquals(expected, initial);
            } finally {
                stats.workspace.close();
            }
        }
    }
}
