package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;

class FinalRiverCurrentTest {
    @Test
    void finalChannelCrossesChunkEdgeAndUsesDownstreamNotWorldAxisOrHeightGradient() {
        var reader = fixture();
        var sample = new BlockSample();
        reader.sample(15, 12, 70, sample);
        assertEquals(BlockSample.CHANNEL, sample.landform);
        byte left = reader.current(sample);
        reader.sample(16, 12, 65, sample);
        byte right = reader.current(sample);
        assertNotEquals(0, left);
        assertNotEquals(0, right);
        assertTrue(ChunkCurrent.x(left) > 0.9 && ChunkCurrent.x(right) > 0.9);
        assertTrue(ChunkCurrent.x(left) * ChunkCurrent.x(right) + ChunkCurrent.z(left) * ChunkCurrent.z(right) > 0.9);
        reader.sample(28, 30, 65, sample);
        assertEquals(BlockSample.CHANNEL, sample.landform);
        assertTrue(ChunkCurrent.z(reader.current(sample)) > 0.9);
    }

    @Test
    void dryAndOpenSeaDoNotReuseAnEarlierWetSample() {
        var reader = fixture();
        var sample = new BlockSample();
        reader.sample(16, 12, 65, sample);
        assertNotEquals(0, reader.current(sample));
        reader.sample(12, 26, 65, sample);
        assertEquals(0, reader.current(sample));
        reader.sample(12, 26, -6, sample);
        assertEquals(0, reader.current(sample));
        reader.sample(-1, -1, 65, sample);
        assertFalse(sample.owned);
        assertEquals(0, reader.current(sample));
    }

    private static FluvialReader fixture() {
        var header = new StoredForm.Header(0, 0, 1, 32, 32, 0, new ReadParameters());
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        var vectors = ChannelVectors.of(new int[]{0, 3}, new float[]{1, 28, 28}, new float[]{12, 12, 31},
            new float[]{58, 58, 58}, new float[]{3, 3, 3}, new float[]{5, 5, 5}, new int[]{1}, new int[]{-1},
            new byte[]{ChannelVectors.END_OCEAN}, new float[0], new int[0], 0, 0, 1, 1, new int[]{0, 2}, new int[]{0, 1});
        return new FluvialReader(header, (x, z) -> x == 0 && z == 0 ? tile : null, vectors);
    }
}
