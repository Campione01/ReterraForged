package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EpochRollbackLayerTest {
    @Test
    void rollbackRestoresZeroBlocksAndEveryNonzeroBitPatternAcrossSaves() {
        float[] source = new float[33_027];
        Arrays.fill(source, 0, 16_384, 1.25f);
        source[16_384 + 511] = -0f;
        source[source.length - 1] = Float.intBitsToFloat(0x7fc01234);
        var backup = new EpochRollbackLayer(source.length);
        float[] expected = source.clone();
        backup.save(source);
        long initial = backup.payloadBytes();
        Arrays.fill(source, 7f);
        backup.restore(source);
        for (int i = 0; i < source.length; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(source[i]));
        }
        Arrays.fill(source, 0f);
        backup.save(source);
        assertTrue(backup.payloadBytes() < initial);
        Arrays.fill(source, -0f);
        backup.restore(source);
        for (float value : source) assertEquals(0, Float.floatToRawIntBits(value));
    }
}
