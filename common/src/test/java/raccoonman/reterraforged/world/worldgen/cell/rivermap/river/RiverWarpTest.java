package raccoonman.reterraforged.world.worldgen.cell.rivermap.river;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

class RiverWarpTest {
    @Test
    void onlyAnOversizedRiverNeedsTheLongPhase() {
        var river = new River(-200_000_000, 0, 0, 0);
        var warp = new RiverWarp(0, 0.1F, 0.85F, 0.001F, 125);
        assertSame(warp, warp.bind(8, river.length));
        assertSame(warp, warp.bind(9, 85_000_000));
        var wide = warp.bind(9, river.length);
        float phase = NoiseUtil.PI2 * (8 * (river.length * 4.0E-4F));
        assertEquals(-45 * NoiseUtil.wideSin(phase, 1), PosUtil.unpackRightf(wide.getOffset(0, 0, 1, river)));
    }
}
