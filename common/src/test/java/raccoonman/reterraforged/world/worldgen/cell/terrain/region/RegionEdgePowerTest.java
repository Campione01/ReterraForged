package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

class RegionEdgePowerTest {
    // An edge is 1 minus a float from 0 to 1, so these are all its values from 2^-24 up.
    @Test
    void theRootAnswersAsTheLibraryPowerForEveryEdge() {
        int different = 0;
        for (int i = 0; i <= 1 << 24; i++) {
            float edge = i * 0x1p-24F;
            if (Float.floatToRawIntBits(NoiseUtil.pow(edge, 1.5F)) != Float.floatToRawIntBits(RegionModule.power3Over2(edge))) different++;
        }
        assertEquals(0, different);
        for (float edge : new float[] {Float.MIN_VALUE, Float.MIN_NORMAL, 3.7E-30F, -0.0F, -1.0F, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertEquals(Float.floatToIntBits(NoiseUtil.pow(edge, 1.5F)), Float.floatToIntBits(RegionModule.power3Over2(edge)), "edge " + edge);
        }
    }
}
