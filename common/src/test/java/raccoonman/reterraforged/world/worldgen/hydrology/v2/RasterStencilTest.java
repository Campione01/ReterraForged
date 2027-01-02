package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

class RasterStencilTest {
    @Test
    void onlyMarkedLandFadesAcrossBothExposedFaces() {
        int stride = StoredForm.EDGE;
        int center = stride + 1;
        int lake = center + 4;
        byte[] flags = new byte[stride * stride];
        byte[] mask = new byte[flags.length];
        flags[center] = StoredForm.OWNED | StoredForm.WALL;
        flags[lake] = StoredForm.OWNED | StoredForm.LAKE;
        mask[lake] = StoredForm.WRITE_SUPPORT;
        mask[center] = StoredForm.WRITE_SUPPORT;
        mask[center + 1] = StoredForm.WRITE_SUPPORT;
        mask[center + stride] = StoredForm.WRITE_SUPPORT;
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null, null, null, mask);
        var read = new ReadParameters();
        read.confinedTerrainWrites = true;
        assertEquals(0.5, RasterStencil.support(read, tile, center, -0.25, -0.125));
        read.softWaters = true;
        assertEquals(0.375, RasterStencil.support(read, tile, center, -0.25, -0.125));
        assertEquals(0.5, RasterStencil.support(read, tile, center, -0.25, 0.125));
        assertEquals(0.75, RasterStencil.support(read, tile, center, 0.25, -0.125));
        assertEquals(0.875, RasterStencil.support(read, tile, center, 0.25, 0.125));
        assertEquals(0.5, RasterStencil.support(read, tile, center, -0.25, 0.0));
        assertEquals(0.0, RasterStencil.support(read, tile, center, -0.5, -0.125));
        assertEquals(0.0, RasterStencil.support(read, tile, center - 1, 0.375, -0.125));
        assertEquals(0.5, RasterStencil.support(read, tile, lake, -0.25, -0.125));
    }

    @Test
    void signedUnionBelongsToOneFlagArrayAndOneFirstNode() {
        int stride = StoredForm.EDGE;
        byte[] flags = new byte[stride * stride];
        flags[0] = (byte) StoredForm.OUTSIDE;
        flags[stride + 1] = StoredForm.LAKE;
        flags[2 * stride + 2] = StoredForm.CHANNEL;
        flags[3 * stride + 3] = StoredForm.WALL;
        flags[4] = StoredForm.OCEAN;
        byte[] other = new byte[flags.length];
        other[1] = StoredForm.OWNED;
        var scratch = new BlockSample();
        int common = StoredForm.LAKE | StoredForm.CHANNEL | StoredForm.WALL;
        assertEquals((byte) StoredForm.OUTSIDE | common, RasterStencil.footprintFlags(flags, 0, scratch));
        assertSame(flags, scratch.flagSource);
        assertEquals(RasterStencil.footprintFlags(flags, 0), RasterStencil.footprintFlags(flags, 0, scratch));
        assertEquals(common | StoredForm.OCEAN, RasterStencil.footprintFlags(flags, 1, scratch));
        assertEquals(StoredForm.OWNED, RasterStencil.footprintFlags(other, 1, scratch));
        assertEquals(RasterStencil.footprintFlags(flags, 1), RasterStencil.footprintFlags(flags, 1, scratch));
    }
}
