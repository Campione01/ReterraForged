package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;

/** Rivers flow along their course, whichever way the landmass finds the segment that wets a block: with valley sides and without. */
class RiverCurrentTest {
    @ParameterizedTest
    @ValueSource(doubles = { 16.0, 0.0 })
    void aRiverFlowsDownItsCourseAcrossChunks(double sideReach) {
        var reader = river(sideReach);
        var scratch = new BlockSample();
        byte left = RiverCurrent.at(reader, 15, 12, scratch), right = RiverCurrent.at(reader, 16, 12, scratch);
        assertTrue(ChunkCurrent.x(left) > 0.9 && ChunkCurrent.x(right) > 0.9, "east");
        assertTrue(ChunkCurrent.x(left) * ChunkCurrent.x(right) + ChunkCurrent.z(left) * ChunkCurrent.z(right) > 0.9, "the same on both sides");
        assertTrue(ChunkCurrent.z(RiverCurrent.at(reader, 28, 26, scratch)) > 0.9, "south behind the bend");
        assertTrue(ChunkCurrent.strength(RiverCurrent.at(reader, 2, 12, scratch)) < ChunkCurrent.strength(left), "weaker at the spring");
    }

    @ParameterizedTest
    @ValueSource(doubles = { 16.0, 0.0 })
    void onlyTheRiversOwnColumnsFlow(double sideReach) {
        var reader = river(sideReach);
        var scratch = new BlockSample();
        assertNotEquals(0, RiverCurrent.at(reader, 16, 12, scratch));
        assertEquals(0, RiverCurrent.at(reader, 12, 18, scratch), "dry ground beside it, asked with the same scratch");
        assertEquals(0, RiverCurrent.at(reader, -40, -40, scratch), "beyond the landmass");
        reader.sample(10, 24, 65, scratch);
        assertEquals(BlockSample.OXBOW, scratch.landform);
        assertEquals(0, RiverCurrent.at(reader, 10, 24, scratch), "an oxbow stands");
    }

    @ParameterizedTest
    @ValueSource(doubles = { 16.0, 0.0 })
    void onlyTheWetArmCarriesTheCurrent(double sideReach) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "sideReach", Double.toString(sideReach));
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 90, 20).to(180, 200, 90, 20, 4));
        var plain = new StoredForm(flat.header, flat.tiles, v);
        var table = RiverTable.neutral(v, 1);
        Arrays.fill(table.barLeft, (byte) 16);
        Arrays.fill(table.islandHalf, (byte) 8);
        Arrays.fill(table.islandTop, (byte) 16);
        Arrays.fill(table.reach, (byte) ColumnClass.PLACE_RIFFLE);
        table.reach[2] = (byte) ColumnClass.PLACE_POOL;
        table.islandAt[9] = -4;
        table.islandAt[11] = 4;
        var scratch = new BlockSample();
        try (var old = new FluvialReader(plain); var river = new FluvialReader(plain.withRiverTable(table))) {
            byte legacy = RiverCurrent.at(old, 140, 191, scratch);
            assertEquals(ChunkCurrent.pack(1, 0, 0.62), legacy);
            assertEquals(0, RiverCurrent.at(river, 140, 191, scratch));
            assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(scratch.columnClass));
            assertEquals(BlockSample.CHANNEL, scratch.landform);
            assertEquals(90.0, scratch.water);
            byte arm = RiverCurrent.at(river, 140, 195, scratch);
            assertEquals(ColumnClass.PLACE_RIFFLE, ColumnClass.place(scratch.columnClass));
            assertTrue(ChunkCurrent.x(arm) > 0.9 && ChunkCurrent.z(arm) > 0);
            assertTrue(ChunkCurrent.strength(arm) < ChunkCurrent.strength(legacy));
            assertEquals(0, RiverCurrent.at(river, 140, 200, scratch));
            assertTrue(Double.isNaN(scratch.water));
            assertEquals(92.0, scratch.height);
            byte pool = RiverCurrent.at(river, 108, 195, scratch);
            assertEquals(ColumnClass.PLACE_POOL, ColumnClass.place(scratch.columnClass));
            byte beside = RiverCurrent.at(river, 116, 195, scratch);
            assertEquals(ColumnClass.PLACE_RIFFLE, ColumnClass.place(scratch.columnClass));
            assertTrue(ChunkCurrent.x(pool) > 0.9 && ChunkCurrent.strength(pool) > 0.1);
            assertTrue(ChunkCurrent.strength(pool) <= 0.6 * ChunkCurrent.strength(beside));
            assertEquals(legacy, RiverCurrent.at(old, 140, 191, scratch));
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = { 16.0, 0.0 })
    void aDeltaArmOverTheMainChannelHasNoCurrent(double sideReach) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "sideReach", Double.toString(sideReach));
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 40, 12).to(180, 200, 40, 12, 4));
        var delta = new DeltaColumns.Builder();
        delta.put(140, 200, DeltaColumns.encode(DeltaColumns.ARM, -2), 4);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        var scratch = new BlockSample();
        try (var reader = new FluvialReader(form.withDeltas(delta.build(), flat.tiles))) {
            assertNotEquals(0, RiverCurrent.at(reader, 139, 200, scratch));
            assertEquals(0, RiverCurrent.at(reader, 140, 200, scratch));
            assertEquals(BlockSample.DELTA_ARM, scratch.landform);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void aVanishingIslandDoesNotPushTheOutsideWaterIntoTheBank(int side) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 90, 20).to(180, 200, 90, 20, 4));
        var table = RiverTable.neutral(v, 1);
        table.islandHalf[9] = 8;
        try (var r = new FluvialReader(new StoredForm(flat.header, flat.tiles, v).withRiverTable(table))) {
            byte flow = RiverCurrent.planned(r, 132, 200 + 9 * side, 90, ColumnClass.PLACE_BED, new BlockSample());
            assertNotEquals(0, flow);
            assertEquals(1.0, ChunkCurrent.x(flow));
            assertEquals(0.0, ChunkCurrent.z(flow));
        }
    }

    @org.junit.jupiter.api.Test
    void plannedWaterNeedsNoSecondTerrainRead() {
        var form = RiverBandTest.table(RiverBandTest.straight(16));
        try (var reader = new FluvialReader(form.header, (x, z) -> {
            throw new AssertionError("the plan already owns the wet column");
        }, form.vectors)) {
            var scratch = new BlockSample();
            assertEquals(0, RiverCurrent.planned(reader, 140, 200, 90, ColumnClass.PLACE_BAR, scratch));
            byte flow = RiverCurrent.planned(reader, 140, 200, 90, ColumnClass.PLACE_RIFFLE, scratch);
            byte pool = RiverCurrent.planned(reader, 140, 200, 90, ColumnClass.PLACE_POOL, scratch);
            assertTrue(0 < ChunkCurrent.strength(pool) && ChunkCurrent.strength(pool) < ChunkCurrent.strength(flow));
        }
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var brook = RiverBandTest.table(new StoredForm(flat.header, flat.tiles,
            GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 90, 5).to(260, 200, 90, 5, 4))));
        try (var reader = new FluvialReader(brook.header, (x, z) -> null, brook.vectors)) {
            assertEquals(0, RiverCurrent.planned(reader, 140, 200, 90, ColumnClass.PLACE_POOL, new BlockSample()));
        }
    }

    /** A river over a chunk border, east along z = 12, then south along x = 28 into the sea, and an oxbow of it along z = 24. */
    private static FluvialReader river(double sideReach) {
        var read = new ReadParameters();
        read.sideReach = sideReach;
        var header = new StoredForm.Header(StoredFormFiles.STORED_FORM_VERSION, 0, 0, 1, 32, 32, 0, read);
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        var vectors = ChannelVectors.of(new int[] { 0, 3, 5 }, new float[] { 1, 28, 28, 5, 15 }, new float[] { 12, 12, 31, 24, 24 },
            new float[] { 58, 57, 50, 56, 56 }, new float[] { 3, 3, 3, 2, 2 }, new float[] { 5, 5, 5, 4, 4 }, new int[] { 1, 1 }, new int[] { -1, -1 },
            new byte[] { ChannelVectors.END_OCEAN, ChannelVectors.END_CLOSED }, new byte[] { ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_OXBOW },
            new int[] { -1, 0 }, new float[] { 0, 0.5F }, new float[0], new int[0], 0, 0, 1, 1, new int[] { 0, 3 }, new int[] { 0, 1, 3 });
        return new FluvialReader(header, (x, z) -> x == 0 && z == 0 ? tile : null, vectors);
    }
}
