package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class LakeOutletSillTest {
    // The receiver occupies the next block down, with a grade of 1/512 along the chord.
    private static final float LOWER = 99.875f;

    @Test
    void aSteepOutletKeepsItsLevelAndReturnsToTheOldWidth() {
        var net = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var reach = new ChannelNetwork.Reach();
        reach.fromLake = 0;
        net.reaches.add(reach);
        var river = new ChannelNetwork.Stream();
        river.reaches = new int[] {0};
        river.x = new double[41];
        river.z = new double[41];
        river.width = new double[41];
        river.bed = new double[41];
        river.water = new double[41];
        for (int i = 0; i < river.x.length; i++) {
            river.x[i] = 4 * i;
            river.water[i] = 235 - Math.max(0, i - 6) * 0.2;
            river.bed[i] = river.water[i] - 5;
        }
        Arrays.fill(river.width, 12);
        net.streams.add(river);
        var before = river.water.clone();
        LakeOutletSill.shape(net, false);
        assertArrayEquals(before, river.water);
        assertEquals(9.36, river.width[0], 1e-6);
        assertEquals(1.75, river.water[0] - river.bed[0]);
        assertEquals(12, river.width[10]);
        assertEquals(5, river.water[40] - river.bed[40]);
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var lines = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 235, 9).to(260, 200, 229, 12, 5));
        var table = RiverTable.neutral(lines, 1);
        LakeOutletSill.rows(table, lines, net);
        assertEquals(ColumnClass.PLACE_ROCK, table.reach[0]);
        assertTrue(contains(table.reach, ColumnClass.PLACE_STEP));
        assertTrue(contains(table.reach, ColumnClass.PLACE_POOL));
    }

    @Test
    void earlyDropsKeepBothLakeHeadsAndLeaveARockSpringAlone() {
        var flat = GateFixtures.flatForm(0, new int[] {32, 48, 40, 62}, 97, 100.2f);
        var lines = GateFixtures.drawnVectors(flat,
            new GateFixtures.Drawn().at(320, 200, 100.2, 40).at(321, 200, 95.2, 40).at(500, 200, 95.2, 40),
            new GateFixtures.Drawn().at(320, 400, 100.2, 40).at(324, 400, 99.1973, 40).at(500, 400, 99.1973, 40),
            new GateFixtures.Drawn().at(320, 480, 100.2, 40).at(323, 480, 100.2, 40).at(324, 480, 95.2, 40).at(500, 480, 95.2, 40));
        var net = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        for (int s = 0; s < lines.streamCount; s++) {
            var reach = new ChannelNetwork.Reach();
            reach.fromLake = s == 0 ? -1 : 0;
            net.reaches.add(reach);
            var river = new ChannelNetwork.Stream();
            river.reaches = new int[] {s};
            river.x = new double[lines.start[s + 1] - lines.start[s]];
            for (int i = 0; i < river.x.length; i++) river.x[i] = lines.x[lines.start[s] + i];
            net.streams.add(river);
        }
        var table = RiverTable.neutral(lines, 1);
        LakeOutletSill.rows(table, lines, net);
        var form = new StoredForm(flat.header, flat.tiles, lines).withRiverTable(table);
        var v = RiverSteps.finish(form).vectors;
        RiverRows.grade(v);
        int ledge = table.start[2];
        assertAll(
            () -> assertFalse(LakeOutletSill.outlet(v, 0)),
            () -> assertTrue(RiverSill.crest(table, 0)),
            () -> assertTrue(LakeOutletSill.outlet(v, 1), "first crossing rounds to the head"),
            () -> assertFalse(LakeOutletSill.ledge(v, 1)),
            () -> assertTrue(LakeOutletSill.ledge(v, 2), "the multi-block face covers the head"),
            () -> assertTrue(RiverSill.crest(table, ledge) && RiverSill.crest(table, ledge + 1)),
            () -> assertArrayEquals(new int[] {v.start[1], v.start[2]}, LakeEnds.index(v)));
    }

    @Test
    void theFullSillCrossesTheBankIndexAndTileBoundary() {
        var form = outlet(false, true);
        assertEquals(39, form.vectors.width[0]);
        assertEquals(-1, ColumnComposer.channelCell(form.vectors, 255, 128));
        assertTrue(ColumnComposer.channelCell(form.vectors, 256, 128) >= 0);
        try (var reader = new FluvialReader(form)) {
            assertEquals(88, bed(reader, 224, 0), 1e-9);
            assertEquals(88.012136, bed(reader, 225, 0), 1e-9);
            assertEquals(94.934576, bed(reader, 255, 0), 1e-9);
            assertEquals(95.221248, bed(reader, 256, 0), 1e-9);
            assertEquals(98.25, bed(reader, 276, 0), 1e-9);
        }
        try (var reader = new FluvialReader(outlet(false, false))) {
            assertNull(reader.derived().lakeEnds());
            assertEquals(88, bed(reader, 276, 0), 1e-9);
        }
    }

    @Test
    void aSillDoesNotLiftTheBedAcrossAnEqualLevelDivide() {
        try (var reader = new FluvialReader(outlet(true, true))) {
            assertEquals(-1, reader.latticeLakeAt(312, 128));
            assertEquals(88, bed(reader, 276, 2), 1e-9);
            assertEquals(98.25, bed(reader, 324, 0), 1e-9);
        }
    }

    @Test
    void oneChordCanDrainOneLakeAndFeedAnother() {
        try (var reader = new FluvialReader(outlet(false, true))) {
            assertFalse(LakeEnds.drowned(reader, 0));
            assertArrayEquals(new int[] {1, 0}, reader.derived().lakeEnds());
            assertEquals(98.25, bed(reader, 324, 0), 1e-9);
            double inlet = bed(reader, 388, 1);
            assertTrue(inlet >= 95 && inlet <= 98);
        }
    }

    @Test
    void theSillLipStaysFixedButItsToeCarriesRelief() {
        var form = outlet(false, true);
        form.header.read.softWaters = true;
        try (var reader = new FluvialReader(form)) {
            var waves = new LakeShallows();
            int moved = 0;
            // Pin at 324 and original width 50. The lip ends at 274, the toe at 263.75.
            for (int x = 264; x <= 284; x++) {
                double bed = 98.25 - Math.max(0, 274 - x);
                double height = waves.floor(reader, form.tiles[0], x, 128, 100, -1, bed, 1);
                if (x >= 274) assertEquals(bed, height);
                else if (bed != height) moved++;
            }
            assertTrue(moved > 0);
        }
    }

    private static double bed(FluvialReader reader, int x, int lake) {
        var out = new BlockSample();
        reader.sample(x, 128, 110, out);
        assertEquals(BlockSample.LAKE, out.landform);
        assertEquals(lake, out.lake);
        assertEquals(lake == 1 ? LOWER : 100, out.water);
        assertEquals(out.bed, out.height);
        return out.bed;
    }

    private static StoredForm outlet(boolean divide, boolean enabled) {
        var read = new ReadParameters();
        read.riverTable = true;
        read.lakeEnds = enabled;
        var grid = new Lattice(256, 128, 2);
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, grid.spacing, grid.width, grid.height, 62, read);
        float[] heights = new float[grid.size], drivers = new float[grid.size];
        byte[] flags = new byte[grid.size];
        short[] ids = new short[grid.size];
        Arrays.fill(drivers, 1);
        for (int i = 0; i < grid.size; i++) {
            double x = i % grid.width * grid.spacing;
            flags[i] = StoredForm.OWNED;
            heights[i] = 110;
            if (x > 340 && x < 368 || divide && x == 312) continue;
            int lake = x >= 368 ? 1 : divide && x < 312 ? 2 : 0;
            ids[i] = (short) (lake + 1);
            flags[i] |= StoredForm.LAKE;
            heights[i] = 88;
        }
        var state = new ErosionState(grid, heights, flags, drivers, drivers, h.seaLevel);
        for (int i = 0; i < (divide ? 3 : 2); i++) state.addLake(i == 1 ? LOWER : 100, -1);
        for (int i = 0; i < grid.size; i++) if (ids[i] != 0) state.lakeId.set(i, ids[i] - 1);
        var tiles = StoredForm.buildTiles(h, new float[grid.size], heights, flags, ids, new byte[grid.size]);
        var net = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var reach = new ChannelNetwork.Reach();
        reach.fromLake = 0;
        reach.lakeMouth = true;
        net.reaches.add(reach);
        var river = new ChannelNetwork.Stream();
        river.reaches = new int[] {0};
        river.x = new double[] {324, 388};
        river.z = new double[] {128, 128};
        river.width = new double[] {50, 50};
        river.water = new double[] {100, LOWER};
        river.bed = new double[] {88, 88};
        net.streams.add(river);
        LakeOutletSill.shape(net, false);
        var lines = ChannelVectors.build(net, state, read, h.originX, h.originZ);
        var table = RiverTable.neutral(lines, read.freeboard);
        LakeOutletSill.rows(table, lines, net);
        return new StoredForm(h, tiles, lines.withTable(table));
    }

    private static boolean contains(byte[] places, int place) {
        for (byte value : places) if (value == place) return true;
        return false;
    }
}
