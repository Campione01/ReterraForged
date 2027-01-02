package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;

/** Rivers flow along their course, whichever way the landmass finds the segment that wets a block: with valley sides and without. */
class RiverCurrentTest {
    private static StoredForm levelRiver() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 90, 35).to(200, 200, 90, 35, 4));
        var table = RiverTable.neutral(v, 1);
        Arrays.fill(table.grain, (byte) ColumnClass.GRAIN_GRAVEL_SAND);
        Arrays.fill(table.deepAt, (byte) 32);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        form.header.read.softWaters = true;
        form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        return form;
    }

    private static double strength(FluvialReader r, int x, int z) {
        return ChunkCurrent.strength(RiverCurrent.planned(r, x, z, 90, ColumnClass.PLACE_BED, new BlockSample()));
    }

    @Test
    void narrowRapidUsesThePlacedTwoBlockWidth() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn()
            .at(100, 199.647, 99.69, 1.7451).to(200, 199.647, 90, 1.7451, 4));
        Arrays.fill(v.depth, 1.9433f);
        var rows = RiverEdgesTest.meander(v.start, v.x, v.z);
        Arrays.fill(rows.grain, (byte) ColumnClass.GRAIN_ROCK);
        var form = RiverEdgesTest.river(flat, v, rows);
        form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        try (var r = RiverEdgesTest.reader(form, true, true)) {
            assertEquals(Math.nextUp(2.0), RiverChoice.tangent(r, 150, 200, new BlockSample()).width);
            assertEquals(6, 7 * strength(r, 150, 200));
        }
    }

    @Test
    void brookCurrentFollowsTheAcceptedJog() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn()
            .at(64, 512, 103, 6).at(192, 512, 101, 6).at(960, 512, 90, 6));
        var rows = RiverEdgesTest.meander(v.start, v.x, v.z);
        Arrays.fill(rows.bankLeft, (byte) RiverTable.BANK_AS_GROUND);
        Arrays.fill(rows.bankRight, (byte) RiverTable.BANK_AS_GROUND);
        Arrays.fill(rows.grain, (byte) ColumnClass.GRAIN_ROCK);
        Arrays.fill(rows.deepAt, (byte) 64);
        rows.causes[64] = RiverTable.CAUSE_ROCK;
        var form = RiverEdgesTest.river(flat, v, rows);
        form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        try (var r = RiverEdgesTest.reader(form, true, true)) {
            int arc = 67 * RiverTable.ROW_BLOCKS;
            assertEquals(1, RiverEdges.atArc(r, 0, arc, new BlockSample()).centre());
            assertEquals(4, 7 * strength(r, 64 + arc, 513));
            assertEquals(5, 7 * strength(r, 64 + arc, 514));
        }
    }

    @Test
    void levelMainRiverStillHasRoomForRapids() {
        try (var r = new FluvialReader(levelRiver())) {
            double speed = strength(r, 160, 204);
            assertTrue(speed > 0 && speed < 1, "level river step " + 7 * speed);
        }
    }

    @Test
    void deepLineRunsFasterThanTheBanksAcrossAChunkBoundary() {
        try (var r = new FluvialReader(levelRiver())) {
            double deep = strength(r, 160, 204), inner = strength(r, 160, 184);
            assertTrue(deep > inner && inner > 0, "deep " + deep + ", inner " + inner);
            assertTrue(deep > strength(r, 160, 216));
            assertEquals(deep, strength(r, 159, 204));
        }
    }

    @Test
    void softWatersBeforeGradedFillsKeepTheOriginalByte() {
        var form = levelRiver();
        form.header.read.forProducer(StoredForm.WATERFALLS_PRODUCER - 1);
        try (var r = new FluvialReader(form)) {
            for (int z : new int[] {184, 204}) {
                assertEquals(ChunkCurrent.pack(1, 0, 0.995),
                    RiverCurrent.planned(r, 160, z, 90, ColumnClass.PLACE_BED, new BlockSample()));
            }
        }
    }

    @Test
    void aDeeperSandyBedCarriesMoreThanShallowRock() {
        var form = levelRiver();
        var table = form.vectors.table;
        Arrays.fill(table.deepAt, (byte) 0);
        Arrays.fill(table.grain, 0, 10, (byte) ColumnClass.GRAIN_ROCK);
        Arrays.fill(table.grain, 10, table.grain.length, (byte) ColumnClass.GRAIN_FINE_SAND);
        Arrays.fill(table.deepBy, 18, table.deepBy.length, (byte) 32);
        try (var r = new FluvialReader(form)) {
            double sand = strength(r, 160, 200);
            assertTrue(strength(r, 120, 200) < sand);
            assertTrue(sand < strength(r, 180, 200));
        }
    }

    @Test
    void aOneBlockFallJoinsALevelChannelAndSlowsAtSea() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "minHalfWidth", "0.5");
        double sea = flat.header.seaLevel;
        var main = new GateFixtures.Drawn().at(100, 200, sea, 35).to(200, 200, sea, 35, 4);
        var drop = new GateFixtures.Drawn().at(160, 140, sea + 90, 1).to(160, 200, sea, 1, 4);
        var v = GateFixtures.drawnVectors(flat, main, drop);
        v.end[1] = ChannelVectors.END_JOIN;
        v.receiving[1] = 0;
        var table = RiverTable.neutral(v, 1);
        Arrays.fill(table.deepAt, table.start[1], table.deepAt.length, Byte.MAX_VALUE);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        form.header.read.softWaters = true;
        form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        try (var r = new FluvialReader(form)) {
            assertTrue(strength(r, 160, 160) > strength(r, 180, 200));
            assertTrue(strength(r, 160, 200) > 0);
            assertTrue(strength(r, 200, 200) < strength(r, 180, 200));
        }
    }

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

    private static StoredForm divided(double sideReach) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "sideReach", Double.toString(sideReach));
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 90, 20).to(180, 200, 90, 20, 4));
        return new StoredForm(flat.header, flat.tiles, v);
    }

    private static StoredForm island(StoredForm plain, boolean moving) {
        var table = RiverTable.neutral(plain.vectors, 1);
        Arrays.fill(table.barLeft, (byte) 16);
        Arrays.fill(table.islandHalf, (byte) 8);
        Arrays.fill(table.islandTop, (byte) 16);
        Arrays.fill(table.reach, (byte) ColumnClass.PLACE_RIFFLE);
        table.reach[2] = (byte) ColumnClass.PLACE_POOL;
        table.islandAt[9] = -4;
        table.islandAt[11] = 4;
        var form = plain.withRiverTable(table);
        form.header.read.softWaters = moving;
        form.header.read.variedBars = moving;
        if (moving) form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        return form;
    }

    @ParameterizedTest
    @ValueSource(doubles = { 16.0, 0.0 })
    void onlyTheWetArmCarriesTheCurrent(double sideReach) {
        var plain = divided(sideReach);
        var scratch = new BlockSample();
        try (var old = new FluvialReader(plain); var river = new FluvialReader(island(plain, false))) {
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
    @ValueSource(doubles = {16, 0})
    void thePlanCarriesBothMovingArmsAndStopsAtTheBar(double sideReach) {
        var plain = divided(sideReach);
        var placed = new BlockSample();
        var scratch = new BlockSample();
        try (var r = new FluvialReader(island(plain, true))) {
            var owner = new RealisticFluvialOverlay.Island(r, 0, 0, 256, 256);
            var overlay = new RealisticFluvialOverlay(List.of(owner), 256);
            var flow = overlay.newScratch();
            int bars = 0, left = 0, right = 0, dry = 0;
            for (int z = 187; z <= 213; z++) {
                r.sampleForPlacement(140, z, 92, placed);
                int place = ColumnClass.place(placed.columnClass);
                if (!Double.isFinite(placed.water)) {
                    assertEquals(0, RiverCurrent.at(r, 140, z, scratch));
                    if (place == ColumnClass.PLACE_BAR) {
                        assertEquals(BlockSample.BANK, placed.landform);
                        assertEquals(placed.height, scratch.height);
                        dry++;
                    }
                    continue;
                }
                assertEquals(90, placed.water);
                assertEquals(BlockSample.CHANNEL, placed.landform);
                byte arm = overlay.plannedRiverFlow(140, z, 90, place, flow);
                if (place == ColumnClass.PLACE_BAR) {
                    assertEquals(0, arm);
                    bars++;
                } else {
                    assertEquals(ColumnClass.PLACE_RIFFLE, place);
                    assertTrue(ChunkCurrent.x(arm) > 0.9);
                    assertTrue(ChunkCurrent.strength(arm) < ChunkCurrent.strength(ChunkCurrent.pack(1, 0, 0.62)));
                    if (z < 200 && ChunkCurrent.z(arm) > 0) left++;
                    if (z > 200) right++;
                }
            }
            assertTrue(bars > 0 && dry > 0 && left > 0 && right > 0, "both arms, a submerged bar and a dry island");
            byte pool = RiverCurrent.at(r, 108, 195, scratch);
            assertEquals(ColumnClass.PLACE_POOL, ColumnClass.place(scratch.columnClass));
            assertEquals(pool, overlay.plannedRiverFlow(108, 195, 90, ColumnClass.PLACE_POOL, flow));
            byte beside = RiverCurrent.at(r, 116, 195, scratch);
            assertEquals(ColumnClass.PLACE_RIFFLE, ColumnClass.place(scratch.columnClass));
            assertEquals(beside, overlay.plannedRiverFlow(116, 195, 90, ColumnClass.PLACE_RIFFLE, flow));
            assertTrue(ChunkCurrent.x(pool) > 0.9 && ChunkCurrent.strength(pool) > 0.1);
            assertTrue(ChunkCurrent.strength(pool) <= 0.6 * ChunkCurrent.strength(beside));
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
        form.header.read.softWaters = true;
        form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        var scratch = new BlockSample();
        try (var reader = new FluvialReader(form.withDeltas(delta.build(), flat.tiles))) {
            assertNotEquals(0, RiverCurrent.at(reader, 139, 200, scratch));
            assertEquals(0, RiverCurrent.at(reader, 140, 200, scratch));
            assertEquals(BlockSample.DELTA_ARM, scratch.landform);
            assertEquals(0, RiverCurrent.planned(reader, 140, 200, 40, ColumnClass.PLACE_BED, scratch));
            assertNotEquals(0, RiverCurrent.planned(reader, 140, 200, 41, ColumnClass.PLACE_BED, scratch));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void aVanishingIslandDoesNotPushTheOutsideWaterIntoTheBank(int side) {
        var plain = divided(16);
        var table = RiverTable.neutral(plain.vectors, 1);
        table.islandHalf[9] = 8;
        var form = plain.withRiverTable(table);
        form.header.read.softWaters = false;
        try (var r = new FluvialReader(form)) {
            byte flow = RiverCurrent.planned(r, 132, 200 + 9 * side, 90, ColumnClass.PLACE_BED, new BlockSample());
            assertNotEquals(0, flow);
            assertEquals(1.0, ChunkCurrent.x(flow));
            assertEquals(0.0, ChunkCurrent.z(flow));
        }
        var moving = plain.withRiverTable(table);
        moving.header.read.softWaters = true;
        try (var r = new FluvialReader(moving)) {
            var placed = new BlockSample();
            int z = 200 + 13 * side;
            do {
                r.sampleForPlacement(132, z, 92, placed);
                if (Double.isFinite(placed.water)) break;
                z -= side;
            } while (z != 200);
            assertEquals(90, placed.water);
            assertEquals(BlockSample.CHANNEL, placed.landform);
            byte flow = RiverCurrent.planned(r, 132, z, 90, ColumnClass.place(placed.columnClass), new BlockSample());
            assertNotEquals(0, flow);
            assertEquals(1.0, ChunkCurrent.x(flow));
            assertEquals(0.0, ChunkCurrent.z(flow));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void plannedWaterNeedsNoSecondTerrainRead(boolean moving) {
        var form = RiverBandTest.table(RiverBandTest.straight(16));
        form.header.read.softWaters = moving;
        if (moving) form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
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
        brook.header.read.softWaters = moving;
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
