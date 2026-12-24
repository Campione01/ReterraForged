package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EpochUnpitTest {
    private static ErosionState slope(boolean flat) {
        Lattice lattice = new Lattice(257, 257, 8);
        byte[] land = new byte[lattice.size];
        float[] z = new float[lattice.size], drivers = new float[lattice.size];
        Arrays.fill(drivers, 1);
        Arrays.fill(land, (byte) 1);
        if (!flat) {
            for (int i = 0; i < z.length; i++) z[i] = i % lattice.width + 1;
            for (int row : new int[]{63, 64, 127, 128}) {
                z[row * lattice.width + 50] = 2;
                z[row * lattice.width + 190] = 3;
            }
        }
        var st = new ErosionState(lattice, z, land, drivers, drivers, drivers, 0);
        st.alluvium = new float[lattice.size];
        return st;
    }

    @Test void sharedRimsAndBandSeamsMatchTheOriginalFlood() {
        var reference = slope(false);
        var changed = new boolean[reference.lattice.size];
        long original;
        try (var rows = new RowParallel(1)) {
            original = ErosionSolver.unpit(reference, ErosionParameters.builder().build(), rows, changed);
        }
        assertTrue(original > 0);
        for (int threads : new int[]{1, 4, 16}) {
            var state = slope(false);
            var touched = new boolean[state.lattice.size];
            try (var rows = new RowParallel(threads)) {
                assertEquals(original, EpochUnpit.attempt(state, touched, new LakeEvolution(state.lattice), rows));
            }
            assertArrayEquals(reference.z, state.z);
            assertArrayEquals(reference.alluvium, state.alluvium);
            assertArrayEquals(changed, touched);
        }
    }

    // Ridges and hollows across many bands, with base cells, walls, a few level steps and single pits on the slopes.
    private static ErosionState rough(int seed) {
        var lattice = new Lattice(310, 290, 8);
        byte[] land = new byte[lattice.size];
        float[] z = new float[lattice.size], drivers = new float[lattice.size];
        Arrays.fill(drivers, 1);
        var random = new SplittableRandom(seed);
        for (int i = 0; i < z.length; i++) {
            double x = i % lattice.width, y = i / lattice.width;
            z[i] = (float) (90 + 60 * ValueNoise.at(seed, x / 70, y / 70) + 14 * ValueNoise.at(seed + 1, x / 11, y / 11)
                + 0.4 * random.nextDouble());
            if (random.nextInt(9) == 0) z[i] = Math.round(z[i]);
            land[i] = (byte) (random.nextInt(4_000) == 0 ? 0 : 1);
        }
        var st = new ErosionState(lattice, z, land, drivers, drivers, drivers, 0);
        for (int k = 0; k < 400; k++) {
            int i = random.nextInt(z.length);
            if (k < 40) for (int j = i; j < Math.min(z.length, i + 25); j++) st.makeWall(j);
            else if (st.active(i)) st.flags[i] |= NodeFlags.LAKE;
        }
        st.alluvium = new float[lattice.size];
        return st;
    }

    @Test void roughGroundMatchesTheOriginalFlood() {
        for (int seed = 1; seed <= 6; seed++) {
            var reference = rough(seed);
            var changed = new boolean[reference.lattice.size];
            long original;
            try (var rows = new RowParallel(1)) {
                original = ErosionSolver.unpit(reference, ErosionParameters.builder().build(), rows, changed);
            }
            assertTrue(original > 4_000, "raised " + original);
            for (int threads : new int[]{1, 16}) {
                String at = "seed " + seed + " workers " + threads;
                var state = rough(seed);
                var touched = new boolean[state.lattice.size];
                var lakes = new LakeEvolution(state.lattice);
                Arrays.fill(lakes.scratchIds(), -1);
                try (var rows = new RowParallel(threads)) {
                    assertEquals(original, EpochUnpit.attempt(state, touched, lakes, rows), at);
                }
                assertArrayEquals(reference.z, state.z, at);
                assertArrayEquals(reference.alluvium, state.alluvium, at);
                assertArrayEquals(changed, touched, at);
                assertArrayEquals(new byte[touched.length], lakes.scratchMarks(), at);
            }
        }
    }

    private static ErosionState separatedBasins() {
        var lattice = new Lattice(129, 129, 8);
        byte[] land = new byte[lattice.size];
        float[] z = new float[lattice.size], drivers = new float[lattice.size];
        Arrays.fill(drivers, 1);
        for (int i = 0; i < z.length; i++) {
            int x = i % lattice.width, y = i / lattice.width;
            // Separate the two basins with two distinct columns of rim seeds.
            if (lattice.onBorder(i) || x == 63 || x == 64) {
                z[i] = 100;
            } else {
                land[i] = 1;
                z[i] = Math.abs(x - (x < 63 ? 31 : 96)) + Math.abs(y - 64);
            }
        }
        // Both summits enter the flood without being raised.
        z[8 * lattice.width + 9] = z[8 * lattice.width + 80] = 150;
        var st = new ErosionState(lattice, z, land, drivers, drivers, drivers, 0);
        st.flags[64 * lattice.width + 31] |= NodeFlags.LAKE;
        st.alluvium = new float[lattice.size];
        Arrays.fill(st.alluvium, 0.25f);
        st.epochWriteMask = new EpochWriteMask(lattice.size);
        st.epochWriteMask.begin(lattice.size);
        return st;
    }

    @Test void nearlyFullSlicesStageOnlyRaisedNodesAndKeepTheOriginalFloodBits() {
        var reference = separatedBasins();
        var changed = new boolean[reference.lattice.size];
        long original;
        try (var rows = new RowParallel(1)) {
            original = ErosionSolver.unpit(reference, ErosionParameters.builder().build(), rows, changed);
        }
        assertEquals(reference.activeCount - 2L, original);
        for (int threads : new int[]{1, 4, 16}) {
            var state = separatedBasins();
            var touched = new boolean[state.lattice.size];
            var lakes = new LakeEvolution(state.lattice);
            Arrays.fill(lakes.scratchHeights(), Float.NaN);
            Arrays.fill(lakes.scratchNodes(), -1);
            try (var rows = new RowParallel(threads)) {
                assertEquals(original, EpochUnpit.attempt(state, touched, lakes, rows));
            }
            assertArrayEquals(reference.z, state.z);
            assertArrayEquals(reference.alluvium, state.alluvium);
            assertArrayEquals(changed, touched);
            for (int i = 0; i < touched.length; i++) {
                assertEquals(changed[i], state.epochWriteMask.containsProposed(i));
                assertEquals(0, lakes.scratchMarks()[i]);
            }
        }
    }

    @Test void singleSeedThenNoPitsThenSealedPitReuseTheSameScratch() {
        var lattice = new Lattice(64, 64, 8);
        int pit = 32 * lattice.width + 32;
        byte[] land = new byte[lattice.size];
        float[] z = new float[lattice.size], drivers = new float[lattice.size];
        Arrays.fill(drivers, 1);
        Arrays.fill(z, 1);
        land[pit] = 1;
        z[pit] = 0;
        var state = new ErosionState(lattice, z, land, drivers, drivers, drivers, 0);
        for (int k = 1; k < 8; k++) state.makeWall(pit + lattice.offset[k]);
        var lakes = new LakeEvolution(lattice);
        var touched = new boolean[lattice.size];
        try (var rows = new RowParallel(4)) {
            assertEquals(1L, EpochUnpit.attempt(state, touched, lakes, rows));
            assertEquals(Math.nextUp(1f), state.z[pit]);
            assertTrue(touched[pit]);
            touched[pit] = false;
            assertEquals(0L, EpochUnpit.attempt(state, touched, lakes, rows));
            state.makeWall(pit + lattice.offset[0]);
            assertEquals(0L, EpochUnpit.attempt(state, touched, lakes, rows));
            assertFalse(touched[pit]);
            assertEquals(Math.nextUp(1f), state.z[pit]);
        }
    }

    @Test void denseFrontierReturnsToTheOriginalPathBeforeAnyWrite() {
        var state = slope(true);
        var touched = new boolean[state.lattice.size];
        try (var rows = new RowParallel(4)) {
            assertEquals(-1, EpochUnpit.attempt(state, touched, new LakeEvolution(state.lattice), rows));
        }
        assertArrayEquals(state.z0, state.z);
        assertArrayEquals(new boolean[touched.length], touched);
    }
}
