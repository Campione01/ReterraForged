package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.NamedArray;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable.Column;

/** The table along the rivers, its files, its accounts, and what a landmass with one means by a marked node and a dry river. */
@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
class RiverTableTest {
    private static final String DOMAIN = "1".repeat(32);
    /** Blocks of a cell height of 1. */
    private static final int UNITS = 256;

    @Test
    void aForkKeepsTheParentStationAndStartsAtItsStoredWater() {
        var p = new ChannelNetwork.Parameters();
        p.naturalCourses = true;
        var net = ChannelNetwork.loopGeometry(p);
        var parent = new ChannelNetwork.Stream();
        parent.x = new double[] {0, 16, 32};
        parent.z = new double[] {16, 16, 16};
        parent.water = new double[] {90.01, 90, 89.98};
        parent.bed = new double[] {88.01, 88, 87.98};
        parent.width = new double[] {8, 8, 8};
        parent.reaches = new int[] {0};
        var mouth = new ChannelNetwork.Reach();
        mouth.oceanMouth = true;
        net.reaches.add(mouth);
        net.streams.add(parent);
        var arm = new ChannelNetwork.Stream();
        arm.x = new double[] {16, 24, 32};
        arm.z = new double[] {16, 24, 16};
        arm.water = new double[] {90.001, 90.0005, 89.98};
        arm.bed = new double[] {88.001, 88.0005, 87.98};
        arm.width = new double[] {4, 4, 4};
        arm.reaches = new int[] {1};
        arm.receivingStream = 0;
        arm.forkStation = 1;
        arm.joinStation = 2;
        net.reaches.add(new ChannelNetwork.Reach());
        net.streams.add(arm);
        var lattice = new Lattice(5, 5, 8);
        var empty = new float[lattice.size];
        var state = new ErosionState(lattice, empty, new byte[lattice.size], empty, empty, 40);
        var v = ChannelVectors.build(net, state, new ReadParameters(), 0, 0);
        assertArrayEquals(new int[] {0, 3, 6}, v.start);
        assertEquals(16, v.x[1]);
        assertEquals(90, v.water[1]);
        assertEquals(v.water[1], v.water[3]);
        assertEquals(v.water[3], v.water[4]);
        assertEquals(v.water[2], v.water[5]);
    }

    @Test
    void fiveRowsCannotMoveTheStartOfTheSecondRiver() {
        int[] start = {0, 2, 4};
        float[] z = {0, 0, 20, 20};
        byte[][] columns = RiverTable.neutralColumns(5, 1);
        columns[Column.REACH.ordinal()][2] = ColumnClass.PLACE_POOL;
        var table = RiverTable.of(start, new float[] {0, 4, 0, 8}, z, columns,
            new int[] {0, 2, 3}, new byte[3], new byte[3]);
        var lines = ChannelVectors.of(start, new float[] {0, 8, 0, 4}, z, new float[4], new float[4], new float[4],
            new int[] {1, 1}, new int[] {-1, -1}, new byte[] {ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN},
            new float[0], new int[0], 0, 0, 1, 1, new int[] {0, 2}, new int[] {0, 2});
        assertThrows(IllegalArgumentException.class, () -> lines.withTable(table));
    }

    @Test
    void theRowsFollowTheStoredLine() {
        // Ten blocks with a corner, a line without a segment, eight blocks and a bit, a step shorter than a row.
        int[] start = {0, 3, 4, 6, 8};
        float[] x = {0, 3, 6, 50, 0, 0, 9, 10}, z = {0, 4, 8, 50, 20, 28.5f, 9, 9};
        assertArrayEquals(new int[] {0, 4, 4, 8, 10}, RiverTable.rowStarts(start, x, z));

        byte[][] neutral = RiverTable.neutralColumns(3, 1.0);
        for (var column : Column.values()) {
            if (column.second()) continue;
            boolean bank = column == Column.BANK_LEFT || column == Column.BANK_RIGHT;
            assertArrayEquals(bank ? new byte[] {8, 8, 8} : new byte[3], neutral[column.ordinal()], column.name());
        }
        assertThrows(IllegalArgumentException.class, () -> RiverTable.neutralColumns(3, 0.3));
    }

    @Test
    void aNewLandmassHasATableOnlyForAPieceThatNeedsIt() {
        var form = ReleasedReadingTest.landmass();
        var neutral = neutral(form);
        with(RiverPieces.WIDTHS, () -> {
            assertSame(form, RiverTable.lay(form, List.of()));
            assertEquals(FastPreparation.KEPT_BYTES_PER_NODE, FastPreparation.keptBytesPerNode());
        });
        with(RiverPieces.DRY_PATH, () -> {
            var laid = RiverTable.lay(form, List.of());
            assertTrue(laid.header.read.riverTable);
            assertEquals(neutral, laid.vectors.table);
            assertTrue(FastPreparation.keptBytesPerNode() > FastPreparation.KEPT_BYTES_PER_NODE);
        });
        assertFalse(form.header.read.riverTable, "the form that was given stays as it is");
    }

    @Test
    void theFilesGiveTheTableBack(@TempDir Path directory) throws Exception {
        var plain = ReleasedReadingTest.landmass();
        var store = store(directory);
        for (boolean second : new boolean[] {false, true}) {
            var form = plain.withRiverTable(filled(plain.vectors, second));
            form.header.read.poolLips = second;
            var files = write(store, form);
            var read = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, files.raster(), files.vectors());
            assertTrue(read.header.read.riverTable);
            assertEquals(second, read.header.read.poolLips);
            assertEquals(form.vectors.table, read.vectors.table);
            assertEquals(ContentHash.of(form), ContentHash.of(read));
        }
    }

    @Test
    void placementMarksFollowTheStoredTableAcrossOppositeProperties(@TempDir Path directory) throws Exception {
        var plain = ReleasedReadingTest.landmass();
        var store = store(directory);
        assertEquals(StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION, RiverLine.WRITER);
        for (var piece : List.of(RiverPieces.TYPES, RiverPieces.SURFACE, RiverPieces.PLANTS, RiverPieces.SIDES, RiverPieces.POOL_LIPS, RiverPieces.STARTS,
                RiverPieces.LAKES, RiverPieces.BAY_GRASS, RiverPieces.SHORT_RIMS, RiverPieces.MIDDLE_BARS)) {
            System.setProperty("rtf.fluvial." + piece.key(), "true");
        }
        var all = write(store, RiverTable.lay(plain));
        System.setProperty("rtf.fluvial.sides", "false");
        System.setProperty("rtf.fluvial.poolLips", "false");
        System.setProperty("rtf.fluvial.bayGrass", "false");
        System.setProperty("rtf.fluvial.shortRims", "false");
        System.setProperty("rtf.fluvial.middleBars", "false");
        var plants = write(store, RiverTable.lay(plain));
        System.setProperty("rtf.fluvial.plants", "false");
        var restored = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, all.raster(), all.vectors());
        assertTrue(restored.header.read.riverPlants && restored.header.read.valleySides && restored.header.read.poolLips);
        assertTrue(restored.header.read.bayGrass && restored.header.read.shortRims);
        assertTrue(restored.header.read.headHollows && restored.header.read.looseBanks);
        assertTrue(restored.header.read.variedBars && restored.header.read.softWaters);
        System.setProperty("rtf.fluvial.bayGrass", "true");
        System.setProperty("rtf.fluvial.shortRims", "true");
        System.setProperty("rtf.fluvial.middleBars", "true");
        System.setProperty("rtf.fluvial.sides", "true");
        System.setProperty("rtf.fluvial.poolLips", "true");
        var without = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, plants.raster(), plants.vectors());
        assertTrue(without.header.read.riverPlants);
        assertFalse(without.header.read.valleySides);
        assertFalse(without.header.read.headHollows || without.header.read.looseBanks);
        assertFalse(without.header.read.poolLips);
        assertFalse(without.header.read.bayGrass);
        assertFalse(without.header.read.shortRims);
        assertFalse(without.header.read.variedBars);
        assertFalse(plain.header.read.extendedPlacement());
        assertThrows(IllegalArgumentException.class, () -> new ReadParameters().set("riverPlants", "2"));
        assertThrows(IllegalArgumentException.class, () -> new ReadParameters().set("poolLips", "2"));
    }

    @Test
    void theHashKnowsEveryColumn() {
        var plain = ReleasedReadingTest.landmass();
        var form = plain.withRiverTable(filled(plain.vectors, true));
        var table = form.vectors.table;
        var hashes = new HashSet<>(List.of(ContentHash.of(plain), ContentHash.of(plain.withRiverTable(neutral(plain))), ContentHash.of(form)));
        assertEquals(3, hashes.size());
        for (byte[] column : Stream.concat(Arrays.stream(table.columns()), Stream.of(table.types.type(), table.types.strength())).toList()) {
            column[column.length / 2] ^= 1;
            assertTrue(hashes.add(ContentHash.of(form)));
            column[column.length / 2] ^= 1;
        }
        table.types.firstRow()[1]++;
        assertTrue(hashes.add(ContentHash.of(form)));
    }

    @Test
    void damagedTablesAreRefused(@TempDir Path directory) throws Exception {
        var plain = ReleasedReadingTest.landmass();
        var store = store(directory);
        var files = write(store, plain.withRiverTable(filled(plain.vectors, true)));
        var without = write(store, plain);
        var arrays = store.readRequired(files.vectors(), new VectorsArtifactSerializer()).arrays();
        var lines = arrays.stream().filter(a -> !a.name().startsWith("river")).toList();
        var islands = arrays.stream().filter(a -> a.name().startsWith("riverIsland2")).toList();
        assertEquals(20, arrays.size() - lines.size());
        assertEquals(3, islands.size());

        String disagree = "Fluvial vectors and raster disagree about the river table";
        assertEquals(disagree, refusal(store, files, lines), "the header alone");
        assertEquals(disagree, refusal(store, without, arrays), "the table alone");
        assertEquals(disagree, refusal(store, files, Stream.concat(lines.stream(), islands.stream()).toList()), "a second island alone");
        assertEquals("Fluvial vectors identity or array order does not match the raster",
            refusal(store, files, arrays.stream().filter(a -> !a.name().equals("riverReach")).toList()));

        String invalid = "Invalid fluvial vector arrays";
        assertEquals(invalid, refusal(store, files, changed(arrays, "riverBankLeft", column -> Arrays.copyOf(column, column.length - 1))));
        assertEquals(invalid, refusal(store, files, changed(arrays, "riverReach", column -> withLast(column, ColumnClass.PLACE_BACK_SWAMP))));
        assertEquals(invalid, refusal(store, files, changed(arrays, "riverType", column -> withLast(column, RiverTypes.MOUTH + 1))));
        assertEquals("Stored fluvial form content hash does not match",
            refusal(store, files, changed(arrays, "riverBankLeft", column -> withLast(column, column[column.length - 1] + 1))));

        var table = neutral(plain);
        assertThrows(IllegalArgumentException.class, () -> new StoredForm(plain.header, plain.tiles, plain.vectors.withTable(table)));
        assertThrows(IllegalArgumentException.class, () -> new StoredForm(plain.withRiverTable(table).header, plain.tiles, plain.vectors));
    }

    @Test
    void theAccountsHoldTheTable(@TempDir Path directory) throws Exception {
        var plain = ReleasedReadingTest.landmass();
        var form = plain.withRiverTable(filled(plain.vectors, true));
        long starts = AdaptiveLeaves.arrayBytes(4L * plain.vectors.start.length);
        assertArrayEquals(new long[] {224 + 144 + starts, 224 + 176 + starts},
            new long[] {neutral(plain).derivedBytes(), form.vectors.table.derivedBytes()});
        long bytes = form.vectors.table.bytes();
        long arrays = new HeldArrays().from(form.vectors.table).bytes();
        assertTrue(arrays <= bytes && bytes < arrays + 2_000, "headers and the two objects come to the " + arrays + " bytes of the arrays");
        assertEquals(bytes, form.vectors.bytes() - plain.vectors.bytes());
        assertEquals(bytes, ChannelVectors.actualVectorBytes(form.vectors) - ChannelVectors.actualVectorBytes(plain.vectors));
        var limits = ArtifactLimits.PREVIEW;
        assertEquals(bytes, StoredFormFiles.actualPublicationBytes(form, limits).retained()
            - StoredFormFiles.actualPublicationBytes(plain, limits).retained());
        var rows = StoredFormFiles.RowsRoom.NONE;
        long readerDelta = FluvialReader.actualReaderBytes(form.vectors, form.header.read, true)
            - FluvialReader.actualReaderBytes(plain.vectors, plain.header.read, true);
        assertEquals(bytes + readerDelta, StoredFormFiles.actualOpeningBytes(form, limits, rows).reader()
            - StoredFormFiles.actualOpeningBytes(plain, limits, rows).reader());
        long restored = StoredFormFiles.actualVectorReadbackBytes(form);
        assertEquals(bytes, restored - StoredFormFiles.actualVectorReadbackBytes(plain));

        var store = store(directory);
        var files = write(store, form);
        var grants = new ArrayList<Long>();
        try (var raster = store.openRaster(files.raster())) {
            StoredFormFiles.verificationView(store, raster, files, form, () -> false, grants::add);
        }
        assertEquals(restored, grants.getLast(), "what the check of the written files counts is what the account says");
    }

    @Test
    void aMarkedNodeIsAFanOrASwampOnlyWithTheTable() throws Exception {
        var plain = ReleasedReadingTest.landmass();
        // Nodes 800 to 896 along z carry the mark already. The terraces lie on floor nodes: marked as well they are a swamp.
        var tiles = plain.tiles.clone();
        for (int i = 0; i < tiles.length; i++) {
            var tile = tiles[i];
            byte[] marks = tile.flags2.clone();
            for (int e = 0; e < marks.length; e++) if ((tile.flags[e] & StoredForm.FLOODPLAIN) != 0) marks[e] |= StoredForm.CORRIDOR;
            tiles[i] = new StoredForm.Tile(tile.tx, tile.tz, tile.dz, tile.zFinal, tile.flags, tile.lake, tile.rock, tile.alluvium, marks, tile.landLaid);
        }
        var marked = new StoredForm(plain.header, tiles, plain.vectors);
        int fans = 0, swamps = 0, wet = 0;
        try (var before = new FluvialReader(marked); var after = new FluvialReader(marked.withRiverTable(neutral(marked)))) {
            BlockSample a = new BlockSample(), b = new BlockSample();
            var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(after, 0, 0, 1016, 1016)), UNITS);
            var cell = new Cell();
            for (int z = 560; z < 1000; z += 3) for (int x = 40; x < 1000; x += 3) {
                double ground = ReleasedReadingTest.ground(x, z);
                before.sample(x, z, ground, a);
                after.sample(x, z, ground, b);
                assertEquals(0, a.columnClass);
                assertEquals(a.height, b.height);
                assertEquals(a.water, b.water);
                cell.reset().height = (float) (ground / UNITS);
                overlay.compose(cell, x, z);
                assertEquals(b.columnClass, cell.fluvialClass, "what the surface stage gets");
                boolean swamp = x < 560 && z > 608 && z < 728, fan = x > 320 && x < 560 && z > 816 && z < 880;
                boolean bare = x > 600 || z > 768 && (z < 784 || x < 280);
                int band = ColumnClass.band(b.columnClass);
                if (Double.isFinite(b.water)) assertEquals(0, b.columnClass);
                else if (bare || swamp || fan) {
                    int place = bare ? ColumnClass.PLACE_NONE : swamp ? ColumnClass.PLACE_BACK_SWAMP : ColumnClass.PLACE_FAN;
                    assertEquals(ColumnClass.of(ColumnClass.GRAIN_LEAVE, place, band, 0), b.columnClass);
                    if (band != ColumnClass.BAND_NONE) assertTrue(b.distanceToWater <= 12);
                }
                if (swamp || fan) {
                    if (Double.isFinite(b.water)) wet++;
                    else if (swamp) swamps++;
                    else fans++;
                }
            }
        }
        assertTrue(swamps > 1_000 && fans > 1_000 && wet > 100, swamps + " " + fans + " " + wet);
    }

    @Test
    void aDryRiverIsAGrooveWithoutWater() throws Exception {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var lines = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 298, 10).to(900, 200, 296, 10, 8),
            new GateFixtures.Drawn().at(100, 500, 298, 10).to(900, 500, 296, 10, 8));
        for (var refused : List.<Runnable>of(() -> second(lines, 0, -1, ChannelVectors.END_OCEAN, 0),
            () -> second(lines, -1, -1, ChannelVectors.END_OCEAN, 0.5f), () -> second(lines, -1, 0, ChannelVectors.END_OCEAN, 0),
            () -> second(lines, -1, -1, ChannelVectors.END_JOIN, 0), () -> second(lines, -1, 1, ChannelVectors.END_JOIN, 0))) {
            assertThrows(IllegalArgumentException.class, refused::run);
        }
        second(lines, -1, 0, ChannelVectors.END_JOIN, 0);
        second(lines, -1, -1, ChannelVectors.END_CLOSED, 0);
        var dry = second(lines, -1, -1, ChannelVectors.END_OCEAN, 0);
        lines.water[lines.start[1] + 1] += 5;
        assertThrows(IllegalArgumentException.class, () -> second(lines, -1, -1, ChannelVectors.END_OCEAN, 0), "a level that rises");
        lines.water[lines.start[1] + 1] -= 5;

        assertThrows(IllegalArgumentException.class, () -> new StoredForm(flat.header, flat.tiles, dry), "only with a table");
        var header = flat.withRiverTable(neutral(flat)).header;
        var form = new StoredForm(header, flat.tiles, dry.withTable(RiverTable.neutral(dry, header.read.freeboard)));
        assertEquals(1, form.vectors.table.types.pieceAt(form.vectors.table.start[1]));
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            reader.sample(500, 200, 300, out);
            assertTrue(Double.isFinite(out.water));
            reader.sample(500, 500, 300, out);
            assertTrue(Double.isNaN(out.water));
            assertEquals(298.0, out.height, 1e-3, "the middle lies as deep as its river");
            assertEquals(1, out.relict);
            assertEquals(BlockSample.PALEOCHANNEL, out.landform);
            reader.sample(500, 520, 300, out);
            assertEquals(300.0, out.height, 1e-3);
        }
    }

    @Test
    void theDrainageCheckReadsOnlyWhereARowShapesTheGround() {
        var plain = ReleasedReadingTest.landmass();
        var base = new TerraceDrainage.BlockBase(0, 0, (x, z) -> (float) ReleasedReadingTest.ground(x, z));
        var read = plain.header.read;
        var neutral = neutral(plain);
        assertEquals(List.of(), DrainageFootprint.select(plain, plain.withRiverTable(neutral), base).frames());
        byte[][] columns = RiverTable.neutralColumns(neutral.rows(), read.freeboard);
        Arrays.fill(columns[Column.GRAIN.ordinal()], (byte) ColumnClass.GRAIN_MUD);
        var table = RiverTable.of(plain.vectors.start, plain.vectors.x, plain.vectors.z, columns, neutral.types.firstRow(), neutral.types.type(),
            neutral.types.strength());
        assertEquals(List.of(), DrainageFootprint.select(plain, plain.withRiverTable(table), base).frames(), "grain is no height");
        columns[Column.BANK_LEFT.ordinal()][5] += 8;
        var selected = DrainageFootprint.select(plain, plain.withRiverTable(table), base);
        assertTrue(selected.vectorFrames() > 0);
        assertEquals(0, selected.rasterFrames());
    }

    @Test
    void aSharedCourseKeepsItsBanksInBothPacksAndStillComparesWater() {
        var first = ReleasedReadingTest.landmass();
        var last = ReleasedReadingTest.landmass();
        var base = new TerraceDrainage.BlockBase(0, 0, (x, z) -> (float) ReleasedReadingTest.ground(x, z));
        assertSame(first, RiverTable.reference(first, last, null, null));
        var table = neutral(last);
        table.bankLeft[5] += 8;
        var formed = last.withRiverTable(table);
        int opened = DrainageFootprint.select(first, formed, base).vectorFrames();
        assertTrue(opened > 0);
        var reference = RiverTable.reference(first, formed, null, null);
        assertSame(table, reference.vectors.table);
        assertSame(first.tiles, reference.tiles);
        assertSame(first.vectors.water, reference.vectors.water);
        assertEquals(new DrainageFootprint.RiverFrames(opened, 0, 0, 0), DrainageFootprint.riverFrames(reference, formed, base));
        assertTrue(DrainageFootprint.select(reference, formed, base).frames().isEmpty());

        first.vectors.water[0] += 1;
        assertTrue(DrainageFootprint.select(reference, formed, base).vectorFrames() > 0);
    }

    @Test
    void bedContactReservesOneSampleAcrossAllPieces() {
        // Seventeen first rows and two byte columns, fixed overhead, one sample as the point queries claim it.
        assertEquals(112 + 2 * 64 + 512 + PublicationPointLeaseTest.SAMPLE, RiverTable.bedContactBytes(17));
    }

    @Test
    void packingReservesTheRealRowsAndTypes() {
        var plain = ReleasedReadingTest.landmass();
        class Account implements SolveControl, BlockCompositionAssembly.Lease {
            long reserved, live;

            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public BlockCompositionAssembly.Lease riverLease() { return this; }
            @Override public void reserveRequired(String part, long bytes) {
                assertEquals(RiverTable.PART, part);
                reserved += bytes;
            }
            @Override public void allocated(String part, long bytes) {
                live += bytes;
                assertTrue(live <= reserved);
            }
        }
        var account = new Account();
        with(RiverPieces.DRY_PATH, () -> {
            var table = RiverTable.lay(plain, account).vectors.table;
            assertEquals(table.bytes(), account.live);
            assertEquals(account.live, account.reserved);
        });
    }

    private static RiverTable neutral(StoredForm form) {
        return RiverTable.neutral(form.vectors, form.header.read.freeboard);
    }

    /** Other values in every row, all of them within what a writer may store, and two types along every river. */
    private static RiverTable filled(ChannelVectors v, boolean second) {
        int[] start = RiverTable.rowStarts(v.start, v.x, v.z);
        int rows = start[start.length - 1];
        byte[][] columns = new byte[second ? Column.values().length : Column.ISLAND2_AT.ordinal()][rows];
        for (int c = 0; c < columns.length; c++) for (int row = 0; row < rows; row++) {
            columns[c][row] = (byte) switch (Column.values()[c]) {
                case GRAIN -> row % 8 << RiverTable.GRAIN_STRENGTH_SHIFT | row % 6;
                case CAUSES -> row % 8 << RiverTable.CAUSE_RIGHT_SHIFT | (row + 3) % 8;
                case REACH -> row % (ColumnClass.PLACE_DRY_BED + 1);
                case DEEP_AT -> row % 255 - 127;
                default -> 7 * row + c;
            };
        }
        int rivers = start.length - 1;
        int[] first = new int[2 * rivers];
        byte[] type = new byte[first.length], strength = new byte[first.length];
        for (int piece = 0; piece < first.length; piece++) {
            int river = piece / 2;
            first[piece] = start[river] + piece % 2 * (start[river + 1] - start[river]) / 2;
            type[piece] = (byte) (piece % (RiverTypes.MOUTH + 1) | (piece % 3 == 0 ? RiverTypes.GORGE : 0));
            strength[piece] = (byte) (31 * piece);
        }
        return RiverTable.of(v.start, v.x, v.z, columns, first, type, strength);
    }

    /** The two streams with the second as a dry river. */
    private static ChannelVectors second(ChannelVectors v, int parent, int receiving, byte end, float age) {
        return ChannelVectors.of(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, new int[] {-1, receiving},
            new byte[] {ChannelVectors.END_OCEAN, end}, new byte[] {ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_DRY_RIVER},
            new int[] {-1, parent}, new float[] {0, age}, v.lakeLevel, v.lakeNodes, v.indexOriginX, v.indexOriginZ, v.cellsX, v.cellsZ,
            v.cellStart, v.cellSegment);
    }

    private static void with(RiverPieces piece, Runnable check) {
        String property = "rtf.fluvial." + piece.key(), given = System.getProperty(property);
        try {
            System.setProperty(property, "true");
            check.run();
        } finally {
            if (given == null) System.clearProperty(property);
            else System.setProperty(property, given);
        }
    }

    private static HydrologyArtifactStore store(Path directory) throws IOException {
        return new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
    }

    private static StoredFormFiles.Written write(HydrologyArtifactStore store, StoredForm form) throws IOException {
        var seal = ArtifactFingerprint.hashUtf8("river table");
        return StoredFormFiles.write(store, 42L, seal, seal, DOMAIN, UNITS, seal, form);
    }

    private static String refusal(HydrologyArtifactStore store, StoredFormFiles.Written files, List<NamedArray> arrays) throws IOException {
        store.write(files.vectors(), new VectorsArtifactSerializer.Vectors(DOMAIN, files.raster().fingerprint(), arrays),
            new VectorsArtifactSerializer(), CompressionCodec.DEFLATE);
        return assertThrows(RequiredArtifactException.class,
            () -> StoredFormFiles.read(store, ArtifactLimits.PREVIEW, files.raster(), files.vectors())).getMessage();
    }

    private static List<NamedArray> changed(List<NamedArray> arrays, String name, UnaryOperator<byte[]> change) {
        return arrays.stream().map(a -> a.name().equals(name) ? new NamedArray(name, change.apply((byte[]) a.values())) : a).toList();
    }

    private static byte[] withLast(byte[] column, int value) {
        byte[] copy = column.clone();
        copy[copy.length - 1] = (byte) value;
        return copy;
    }
}
