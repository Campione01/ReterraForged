package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TileChannelsTest {
    /** All columns outside of a bend have one section, that of its vertex. The gravel on one of them says nothing about the next. */
    @Test void everyColumnRoundABendGetsItsOwnGravel() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(512, 64, 90, 64).at(512, 512, 90, 64).at(832, 832, 90, 64));
        var table = RiverEdgesTest.meander(v.start, v.x, v.z);
        for (int i = 100; i < 124; i++) {
            table.barRight[i] = (byte) (9 / RiverTable.FINE_BLOCKS);
            table.causes[i] = (byte) (RiverTable.CAUSE_BAR << RiverTable.CAUSE_RIGHT_SHIFT);
        }
        try (var r = RiverEdgesTest.reader(RiverEdgesTest.river(flat, v, table), true, true)) {
            var tile = new TileChannels(4);
            var marked = new BlockSample();
            var placed = new BlockSample();
            int gravel = 0, water = 0;
            // The river comes from the north and turns to the left. The outside of the bend lies in the west.
            for (int i = 0; i < 1024; i++) tile.mark(i, r, 476 + 16 * (i >> 8) + (i & 15), 520 + (i >> 4 & 15), 96, marked);
            for (int i = 0; i < 1024; i++) {
                int x = 476 + 16 * (i >> 8) + (i & 15), z = 520 + (i >> 4 & 15);
                tile.place(i, r, x, z, 96, placed, false, null);
                var direct = new BlockSample();
                r.sampleForPlacement(x, z, 96, direct);
                assertEquals(direct.water, placed.water, x + ", " + z);
                assertEquals(direct.columnClass, placed.columnClass, x + ", " + z);
                if (Double.isFinite(direct.water)) water++;
                else if (ColumnClass.grain(direct.columnClass) == ColumnClass.GRAIN_COARSE_GRAVEL) gravel++;
            }
            assertTrue(gravel > 50 && water > 300, gravel + " gravel, " + water + " water");
        }
    }

    @Test void aFaceAskedBeforeItsMarkKeepsTheSameWaterAndBed() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(64, 512, 90, 36).to(896, 512, 90, 36, 16);
        var v = GateFixtures.drawnVectors(flat, line);
        var table = RiverEdgesTest.meander(v.start, v.x, v.z);
        for (int i = 80; i < 94; i++) table.deepBy[i] = (byte) (i % 9);
        var form = RiverEdgesTest.river(flat, v, table);
        form.header.read.valleySides = true;
        try (var r = RiverEdgesTest.reader(form, true, true)) {
            var tile = new TileChannels(1);
            var marked = new BlockSample();
            var placed = new BlockSample();
            var direct = new BlockSample();
            int wet = 0;
            // Read inland first so the dry seals ask for the next row's water.
            for (int i = 255; i >= 0; i--) {
                int x = 400 + (i & 15), z = 523 + (i >> 4);
                tile.mark(i, r, x, z, 96, marked);
                FilterMark.read(r, x, z, 96, direct);
                assertEquals(direct.landform, marked.landform);
                assertEquals(direct.water, marked.water);
                assertEquals(direct.seal, marked.seal);
                if (Double.isFinite(marked.water)) wet++;
            }
            assertTrue(wet > 0 && wet < 256);
            for (int i = 0; i < 256; i++) {
                int x = 400 + (i & 15), z = 523 + (i >> 4);
                tile.place(i, r, x, z, 94, placed, false, null);
                r.sampleForPlacement(x, z, 94, direct);
                assertEquals(direct.water, placed.water);
                assertEquals(direct.bed, placed.bed);
                assertEquals(direct.columnClass, placed.columnClass);
            }
        }
    }

    @Test void dryEdgesSurviveAnotherFillOrderAndAChangeOfGround() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(96, 512, 90, 42).at(448, 512, 90, 42)
            .to(544, 512, 90, 42, 1).at(960, 512, 90, 42);
        var v = GateFixtures.drawnVectors(flat, line);
        var form = RiverEdgesTest.river(flat, v, RiverEdgesTest.meander(v.start, v.x, v.z));
        form.header.read.valleySides = true;
        try (var r = RiverEdgesTest.reader(form, true, true)) {
            var tile = new TileChannels(1);
            var mark = new BlockSample();
            var cached = new BlockSample();
            var direct = new BlockSample();
            for (int sign : new int[]{-1, 1}) {
                for (int i = 0; i < 256; i++) {
                    tile.mark(i, r, 480 + (i & 15), 512 + sign * (22 + (i >> 4)), 128, mark);
                }
                for (int i = 255; i >= 0; i--) {
                    int x = 480 + (i & 15), z = 512 + sign * (22 + (i >> 4));
                    double a = tile.place(i, r, x, z, 138, cached, false, null);
                    double b = r.sampleForPlacement(x, z, 138, direct);
                    assertEquals(Double.doubleToRawLongBits(b), Double.doubleToRawLongBits(a));
                    assertEquals(direct.landform, cached.landform);
                    assertEquals(direct.sideCut, cached.sideCut);
                }
                tile.reset();
            }
        }
    }

    @Test void aMouthScratchBelongsToOneBatchAndReturnsWithoutItsRaster() {
        var tile = new TileChannels(1);
        var first = new BlockSample();
        var second = new BlockSample();
        var placement = new BlockSample();
        var probe = new BlockSample();
        probe.flagSource = new byte[1];
        ChannelWindow.edges(probe);
        long before = tile.bytes();
        first.bare = probe;
        tile.returnBare(first);
        assertNull(first.bare);
        tile.takeBare(second);
        tile.takeBare(placement);
        assertSame(probe, second.bare);
        assertNull(placement.bare);
        tile.returnBare(second);
        tile.reset();
        assertTrue(tile.bytes() > before);
        tile.takeBare(placement);
        assertSame(probe, placement.bare);
        assertNull(probe.flagSource);
    }
}
