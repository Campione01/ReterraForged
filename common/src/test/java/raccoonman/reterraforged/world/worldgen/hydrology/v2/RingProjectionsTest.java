package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RingProjectionsTest {
    @Test
    void adjacentRingsReuseOnlyTheSameReadersChordAndPosition() {
        var diagonal = RiverEdgesTest.crossing(true);
        int x = (int) ((diagonal.vectors.x[0] + diagonal.vectors.x[1]) / 2);
        int z = (int) ((diagonal.vectors.z[0] + diagonal.vectors.z[1]) / 2) + 6;
        try (var r = RiverEdgesTest.reader(diagonal, true, true);
             var other = RiverEdgesTest.reader(RiverEdgesTest.crossing(false), true, true)) {
            var out = new BlockSample();
            var reference = new BlockSample();
            RiverChoice direct = RiverChoice.scan(r, x, z, reference, true);
            assertTrue(direct.ratio < 1);
            double level = direct.neighbor(r, x, z, reference, true);
            assertTrue(Double.isFinite(level));
            assertEquals(level, ChannelBanks.channelWater(r, x, z, out, true));
            ChannelBanks.channelWater(r, x + 1, z, out, true);
            ChannelBanks.channelWater(r, x, z + 1, out, true);
            var rows = out.ringProjections;
            int slot = rows.slot(r, x, z);
            var replay = new RiverChoice().begin();
            assertFalse(rows.replay(slot, 1, x, z, replay));
            assertTrue(rows.replay(slot, 0, x, z, replay));
            replay.shore(r, x, z, ChannelWindow.edges(out), null, out, true);
            assertEquals(Double.doubleToRawLongBits(direct.publish(reference)),
                Double.doubleToRawLongBits(replay.publish(out)));
            assertEquals(Double.doubleToRawLongBits(direct.parameter), Double.doubleToRawLongBits(replay.parameter));
            assertEquals(Double.doubleToRawLongBits(direct.ratio), Double.doubleToRawLongBits(replay.ratio));
            assertEquals(Double.doubleToRawLongBits(direct.width), Double.doubleToRawLongBits(replay.width));

            // The empty partial list must still be dry after a full hit at the same block.
            out.candidateCount = 0;
            assertEquals(Double.NEGATIVE_INFINITY, ChannelBanks.channelWater(r, x, z, out, false));
            out.candidates[0] = 0;
            out.candidateCount = 1;
            assertEquals(level, ChannelBanks.channelWater(r, x, z, out, false));
            assertEquals(reference.waterSegment, out.waterSegment);
            assertEquals(reference.waterParameter, out.waterParameter);
            assertFalse(rows.replay(rows.slot(r, x + 16, z + 3), 0, x + 16, z + 3, replay));
            rows.remember(x, z, 0, RingProjections.DRY);
            assertEquals(RingProjections.DRY, rows.face(x, z, 0));
            assertEquals(RingProjections.MISS, rows.face(x, z, Long.MIN_VALUE));
            assertEquals(RingProjections.MISS, rows.face(x + 64, z, 0));
            assertEquals(RingProjections.MISS, RingProjections.at(other, out).face(x, z, 0));
            double expected = RiverChoice.scan(other, x, z, reference, true).neighbor(other, x, z, reference, true);
            assertEquals(expected, ChannelBanks.channelWater(other, x, z, out, true));
            assertEquals(reference.waterParameter, out.waterParameter);
            assertNotEquals(replay.parameter, out.waterParameter);
        }
    }
}
