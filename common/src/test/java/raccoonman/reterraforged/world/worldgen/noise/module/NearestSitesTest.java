package raccoonman.reterraforged.world.worldgen.noise.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

class NearestSitesTest {
    private static final int LANES = 256, SITES = 9;

    // Lanes and sites lie on halves and quarters, so that equal distances are exact and frequent.
    @Test
    void theFirstOfTwoEquallyNearSitesWinsAsInAPointSearch() {
        var random = new Random(20261222);
        float[] x = new float[LANES], z = new float[LANES], first = new float[LANES], second = new float[LANES];
        var sites = new NearestSites(LANES, first, second);
        int ties = 0;
        for (int round = 0; round < 200; round++) {
            boolean natural = round % 2 == 0;
            int left = random.nextInt(2000) - 1000, top = random.nextInt(2000) - 1000;
            for (int i = 0; i < LANES; i++) {
                x[i] = left + random.nextInt(8) * 0.25F;
                z[i] = top + random.nextInt(8) * 0.25F;
            }
            assertTrue(sites.group(x, z, LANES));
            var cells = sites.cells();
            for (int group = 0; group < cells.groups(); group++) {
                float[] siteX = new float[SITES], siteZ = new float[SITES];
                for (int site = 0; site < SITES; site++) {
                    siteX[site] = cells.cellX(group) + NearestSites.column(site) + random.nextInt(2) * 0.5F;
                    siteZ[site] = cells.cellZ(group) + NearestSites.row(site) + random.nextInt(2) * 0.5F;
                    sites.place(site, siteX[site], siteZ[site]);
                }
                sites.measure(group, natural);
                int guess = -1;
                for (int place = cells.from(group); place < cells.to(group); place++) {
                    int lane = cells.lane(place), nearest = -1, equal = 0;
                    float lowest = Float.MAX_VALUE;
                    for (int site = 0; site < SITES; site++) {
                        float dx = siteX[site] - x[lane], dz = siteZ[site] - z[lane];
                        float distance = natural ? Math.abs(dx) + Math.abs(dz) + (dx * dx + dz * dz) : dx * dx + dz * dz;
                        if (distance == lowest) equal++;
                        if (distance >= lowest) continue;
                        lowest = distance;
                        nearest = site;
                        equal = 0;
                    }
                    if (equal != 0) ties++;
                    assertEquals(nearest, sites.winner(place, -1), "round " + round + " lane " + lane);
                    assertEquals(nearest, sites.winner(place, guess), "round " + round + " lane " + lane + " after " + guess);
                    guess = nearest;
                }
            }
        }
        assertTrue(ties > 5_000, ties + " ties");
    }
}
