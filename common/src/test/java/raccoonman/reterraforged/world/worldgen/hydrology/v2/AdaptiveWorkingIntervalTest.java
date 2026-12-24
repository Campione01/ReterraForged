package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class AdaptiveWorkingIntervalTest {
    @Test
    void boundedRiseEnclosesRoundedDatumAndRejectsAMixedWaterPlane() {
        var fixture = new WorkingSurfaceFixture(7, 3.0);
        var state = fixture.state;
        var box = new AdaptiveDrainage.Bounds(3, 3, 15, 15);
        for (int i = 0; i < state.lattice.size; i++) {
            if (state.active(i)) state.z[i] = i % 2 == 0 ? Math.nextUp(63.125f) : Math.nextDown(62.875f);
        }
        for (double datum : new double[]{1.0, Math.nextDown(0.625)}) {
            var view = fixture.view(datum);
            double required = view.requiredRawRise(box, 4096);
            assertTrue(required >= (Math.nextUp(63.125f) - Math.nextDown(62.875f)) / datum);
            assertTrue(required < 1.0);
            for (int z = box.z0(); z < box.z1(); z++) {
                for (int x = box.x0(); x < box.x1(); x++) {
                    int px = x + Integer.compare(9, x), pz = z + Integer.compare(9, z);
                    float child = height(x, z), parent = height(px, pz);
                    assertTrue(view.elevation(x, z, child) >= view.elevation(px, pz, parent));
                }
            }
        }
        int lake = state.addLake(80, -1);
        for (int i = 0; i < state.lattice.size; i++) state.lakeId.set(i, lake);
        var wet = fixture.view(0.75);
        assertTrue(Double.isFinite(wet.requiredRawRise(box, 4096)));
        assertEquals(80f, wet.elevation(5, 5, 0));
        state.lakeId.set(3 * state.lattice.width + 3, -1);
        assertEquals(Double.POSITIVE_INFINITY, fixture.view(0.75).requiredRawRise(box, 4096));
        state.z[3 * state.lattice.width + 3] = Float.NaN;
        assertTrue(Double.isNaN(fixture.view(1.0).requiredRawRise(box, 4096)));
    }

    private static float height(int x, int z) {
        return 4096 - 10 + Math.max(Math.abs(x - 9), Math.abs(z - 9));
    }

    @Test
    void stagedRowsKeepScalarBitsAcrossControlBoundariesAndStopAtTheFirstInvalidColumn() {
        var fixture = new WorkingSurfaceFixture(9, 2.5, -11, -13);
        var state = fixture.state;
        int blue = state.addLake(80, -1), green = state.addLake(85, -1);
        for (int i = 0; i < state.lattice.size; i++) {
            if (state.active(i)) state.z[i] += (i % 7 - 3) * 0.1875f;
            int col = i % state.lattice.width;
            state.lakeId.set(i, col >= 3 && col < 6 ? (i % 2 == 0 ? blue : green) : -1);
        }
        int missingBits = 0x7fc00175;
        for (double datum : new double[]{1.0, Math.nextDown(0.625)}) {
            var view = fixture.view(datum);
            for (int z = -13; z <= 7; z++) {
                float[] row = new float[25];
                Arrays.fill(row, Float.intBitsToFloat(missingBits));
                for (int i = 2; i < 23; i++) {
                    if (i % 7 != 1) row[i] = i % 4 == 0 ? -0f : Math.nextUp((i - 5) * 7.125f);
                }
                float[] expected = row.clone();
                for (int i = 2; i < 23; i++) {
                    if (!Float.isNaN(row[i])) expected[i] = view.elevation(-11 + i - 2, z, row[i]);
                }
                assertEquals(-1, view.projectRow(-11, z, row, 2, 23));
                for (int i = 0; i < row.length; i++) {
                    assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(row[i]));
                }
            }
            float[] outside = {13f, Float.NaN, 11f, 7f};
            assertEquals(2, view.projectRow(-13, -13, outside, 1, 4));
            assertEquals(7f, outside[3]);
            float[] invalid = {Float.NaN, 17f, Float.POSITIVE_INFINITY, 11f};
            assertEquals(2, view.projectRow(-11, -13, invalid, 0, 4));
            assertEquals(view.elevation(-10, -13, 17f), invalid[1]);
            assertEquals(11f, invalid[3]);
        }
    }
}
