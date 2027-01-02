package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Random;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReliefScanTest {
    private static final int SIDE = 420, H = 12, RADIUS = 96;

    /** Broad hollows with cut channels, so that floods differ in size by orders of magnitude. The base of two in three has
     * deep basins. In one of these a trench opens them, but only in the cut surface: a hollow in there is deep, but no
     * deeper than the base. */
    private static final class Terrain implements ReliefScan.SplitGround {
        final float[] base = new float[SIDE * SIDE], surface = new float[SIDE * SIDE];
        int loads, quarters, columns;
        boolean split;

        Terrain(long seed) {
            var random = new Random(seed);
            boolean open = seed % 3 == 1;
            int swing = seed % 3 == 0 ? 9 : open ? 40 : 24, gaps = seed % 3 == 0 ? 20 : 1;
            for (int p = 0; p < base.length; p++) {
                int x = p % SIDE, z = p / SIDE;
                base[p] = Math.round(8 * (150 + swing * Math.sin(x * 0.031 + seed) * Math.cos(z * 0.027)) + random.nextInt(3)) / 8f;
                boolean trench = Math.floorMod(z, 97) < 7, cut = Math.floorMod(x + 7 * (z / 40), 61) < 9;
                if (open && trench) surface[p] = Math.min(base[p] - 1, 118);
                else if (open ? cut && Math.floorMod(z + 3, 97) >= 13 : cut || trench) {
                    surface[p] = base[p] - 3 - (x + z) % 5 * 3.5f;
                } else surface[p] = base[p];
                if (random.nextInt(180000) < gaps) surface[p] = base[p] = Float.NEGATIVE_INFINITY;
            }
        }

        @Override public void load(int x, int z, float[] base, float[] surface, int offset) {
            loads++;
            read(x, z, base, surface, offset, ReliefScan.EDGE, ReliefScan.EDGE);
        }

        @Override public boolean divides(int x, int z) { return split; }

        @Override public void part(int x, int z, int width, int height, float[] base, float[] surface, int offset) {
            quarters++;
            read(x, z, base, surface, offset, width, height);
        }

        private void read(int x, int z, float[] base, float[] surface, int offset, int width, int height) {
            columns += width * height;
            for (int j = 0; j < height; j++) for (int i = 0; i < width; i++) {
                int p = j * ReliefScan.EDGE + i;
                int a = x + p % ReliefScan.EDGE, b = z + p / ReliefScan.EDGE;
                boolean out = a < 0 || b < 0 || a >= SIDE || b >= SIDE;
                base[offset + p] = out ? Float.NEGATIVE_INFINITY : this.base[b * SIDE + a];
                surface[offset + p] = out ? Float.NEGATIVE_INFINITY : this.surface[b * SIDE + a];
            }
        }

        @Override public void change(int x, int z, float base, double[] splineAndFade) {
            splineAndFade[0] = surface[z * SIDE + x] - (double) base;
            splineAndFade[1] = 0;
        }
    }

    private static ReliefScan scan(Terrain terrain, int tiles, BooleanSupplier late) {
        return new ReliefScan(terrain, H, RADIUS, tiles, ReliefScan.NATIVE_BUDGET, SolveControl.NONE, late);
    }

    // Without exits any way out ends a search, so only the exit flag may be another one.
    @Test void neitherTilesNorPausesNorTheWayOutChangeAnAnswer() {
        int[] answers = new int[4];
        int full = 0, pauses = 0, exits = 0, proofs = 0, fewer = 0, quarters = 0;
        for (long seed = 1; seed <= 6; seed++) {
            var terrain = new Terrain(seed);
            var few = scan(terrain, ReliefScan.tiles(RADIUS) / 3, () -> false);
            var slow = scan(terrain, ReliefScan.tiles(RADIUS), () -> true);
            var random = new Random(seed);
            for (int i = 0; i < 60; i++) {
                int x = random.nextInt(SIDE - 2 * RADIUS), z = random.nextInt(SIDE - 2 * RADIUS);
                for (boolean proven : new boolean[]{false, true}) {
                    String label = "seed " + seed + " at " + x + "," + z + " proven=" + proven;
                    var fresh = scan(terrain, ReliefScan.tiles(RADIUS), () -> false);
                    terrain.split = false;
                    int answer = fresh.decide(x, z, RADIUS, proven, true);
                    terrain.split = true;
                    assertTrue(answer == ReliefScan.SETTLED || answer == ReliefScan.DENSE, label);
                    answers[answer + (proven ? 2 : 0)]++;
                    if (fresh.dry) exits++;
                    if (answer == ReliefScan.SETTLED && fresh.reason != 0) proofs++;

                    for (boolean flag : new boolean[]{true, false}) {
                        int again = few.decide(x, z, RADIUS, proven, flag);
                        if (again == ReliefScan.FULL) full += flag ? 1 : 0;
                        else {
                            fewer += flag ? 0 : 1;
                            assertEquals(answer, again, label);
                            if (flag) assertEquals(fresh.dry, few.dry, label);
                            assertEquals(fresh.reason, few.reason, label);
                        }

                        again = slow.decide(x, z, RADIUS, proven, flag);
                        while (again == ReliefScan.PAUSED) {
                            assertTrue(slow.paused());
                            pauses++;
                            again = slow.resume();
                        }
                        assertFalse(slow.paused());
                        assertEquals(answer, again, label);
                        if (flag) assertEquals(fresh.dry, slow.dry, label);
                        assertEquals(fresh.reason, slow.reason, label);
                    }
                }
            }
            quarters += terrain.quarters;
        }
        assertTrue(quarters > 0);
        for (int count : answers) assertTrue(count > 0, java.util.Arrays.toString(answers));
        assertTrue(full > 0 && pauses > 0 && exits > 0 && proofs > 0 && fewer > 0,
            full + " full, " + pauses + " pauses, " + exits + " exits, " + proofs + " proofs, " + fewer + " with few tiles");
    }

    @Test void aDryRimReachedFirstDoesNotNeedTheLowerRowsOfTheFlat() {
        var terrain = new Terrain(1);
        terrain.split = true;
        java.util.Arrays.fill(terrain.base, 100);
        java.util.Arrays.fill(terrain.surface, 100);
        int low = 192 * SIDE + 192;
        terrain.surface[low] = 97;
        // The wet neighbour waits behind an unbroken way north on the flat.
        terrain.surface[low + SIDE] = terrain.base[low + SIDE] = Float.NEGATIVE_INFINITY;
        var scan = scan(terrain, ReliefScan.tiles(RADIUS), () -> false);
        assertEquals(ReliefScan.SETTLED, scan.decide(96, 96, RADIUS, false, true));
        assertTrue(scan.dry);
        assertTrue(terrain.columns <= 4 * 256 + 2 * RADIUS, "read " + terrain.columns);
    }

    @Test void aSiteReusesTheTilesOfItsNeighbour() {
        var terrain = new Terrain(2);
        var scan = scan(terrain, ReliefScan.tiles(RADIUS), () -> false);
        scan.decide(100, 100, RADIUS, true, true);
        int first = terrain.loads;
        scan.decide(100, 100, RADIUS, true, true);
        assertEquals(first, terrain.loads);
    }
}
