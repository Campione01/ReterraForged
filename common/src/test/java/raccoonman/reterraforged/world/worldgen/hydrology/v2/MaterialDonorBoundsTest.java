package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;

class MaterialDonorBoundsTest {
    @Test
    void lastInteriorNodeCanReceiveButTheBorderCannot() {
        var a = leaf(-12, -8, -8, -4);
        var b = leaf(-8, -8, -4, -4);
        assertTrue(AdaptiveMaterialRouting.potentialDonorPair(a, b, -20, -16, 5, 5, 4));
        assertTrue(AdaptiveMaterialRouting.potentialDonorPair(b, a, -20, -16, 5, 5, 4));
        assertFalse(AdaptiveMaterialRouting.potentialDonorPair(a, b, -20, -16, 4, 5, 4));
        assertFalse(AdaptiveMaterialRouting.potentialDonorPair(a, b, -12, -16, 5, 5, 4));
        assertFalse(AdaptiveMaterialRouting.potentialDonorPair(a, b, -20, -8, 5, 5, 4));
        var sea = new Leaf(b.bounds(), 8, new Coverage(0, b.bounds().area(), 0, 0), null);
        assertFalse(AdaptiveMaterialRouting.potentialDonorPair(a, sea, -20, -16, 5, 5, 4));
        assertFalse(AdaptiveMaterialRouting.potentialDonorPair(sea, a, -20, -16, 5, 5, 4));
    }

    @Test
    void diagonalMustCrossBothSidesOfTheCornerAtTheSameStep() {
        assertTrue(pair(leaf(4, 4, 6, 6), leaf(6, 6, 9, 9)));
        assertTrue(pair(leaf(4, 7, 6, 9), leaf(6, 4, 9, 7)));
        // The coarse endpoints (4,4) and (8,8) both fit, but (6,6) belongs to neither leaf.
        assertFalse(pair(leaf(4, 4, 6, 7), leaf(6, 7, 9, 9)));
        assertFalse(pair(leaf(4, 6, 6, 9), leaf(6, 4, 9, 6)));
        assertFalse(pair(leaf(4, 5, 7, 8), leaf(7, 5, 9, 8)));
    }

    @Test
    void intervalBoundAgreesWithWalkingShortLinksInClippedFrames() {
        var a = leaf(-8, -8, 0, 0);
        Leaf[] neighbors = {
            leaf(0, -8, 8, 0), leaf(-8, 0, 0, 8), leaf(0, 0, 8, 8),
            leaf(0, -16, 8, -8), leaf(0, -4, 4, 0), leaf(-4, 0, 0, 1)
        };
        for (var b : neighbors) {
            for (int spacing : new int[] {1, 4, 8, 12, 16}) {
                for (int x = -spacing; x < 0; x++) {
                    for (int z = -spacing; z < 0; z++) {
                        int ox = x - 2 * spacing, oz = z - 3 * spacing;
                        boolean expected = walk(a.bounds(), b.bounds(), ox, oz, spacing);
                        assertEquals(expected, AdaptiveMaterialRouting.potentialDonorPair(a, b, ox, oz, 7, 8, spacing));
                        assertEquals(expected, AdaptiveMaterialRouting.potentialDonorPair(b, a, ox, oz, 7, 8, spacing));
                    }
                }
            }
        }
    }

    private static Leaf leaf(int x0, int z0, int x1, int z1) {
        var box = new Bounds(x0, z0, x1, z1);
        return new Leaf(box, 8, new Coverage(box.area(), 0, 0, 0), null);
    }

    private static boolean pair(Leaf a, Leaf b) {
        return AdaptiveMaterialRouting.potentialDonorPair(a, b, 0, 0, 4, 4, 4);
    }

    private static boolean walk(Bounds a, Bounds b, int ox, int oz, int spacing) {
        for (int row = 1; row <= 6; row++) {
            for (int col = 1; col <= 5; col++) {
                int x = ox + col * spacing, z = oz + row * spacing;
                if (!a.contains(x, z)) continue;
                for (int d = 0; d < 8; d++) {
                    int dx = Lattice.DX[d], dz = Lattice.DZ[d];
                    if (col + dx < 1 || col + dx > 5 || row + dz < 1 || row + dz > 6) continue;
                    if (!b.contains(x + dx * spacing, z + dz * spacing)) continue;
                    int i = 1;
                    while (i < spacing && (a.contains(x + dx * i, z + dz * i)
                        || b.contains(x + dx * i, z + dz * i))) i++;
                    if (i == spacing) return true;
                }
            }
        }
        return false;
    }
}
