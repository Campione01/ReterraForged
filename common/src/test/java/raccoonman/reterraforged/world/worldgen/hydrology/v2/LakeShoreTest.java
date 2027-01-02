package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class LakeShoreTest {
    private static final int SIDE = 96, STEP = 12;
    private static final float LEVEL = 105.375f;

    @FunctionalInterface
    private interface Mask { int lake(int x, int z); }

    public static StoredForm certifiedNotch() {
        var notch = raccoonman.reterraforged.world.worldgen.surface.fluvial.LakeDivideTest.shore(63);
        var shore = new LakeShoreRefinement(List.of(new LakeShoreRefinement.WetColumn(0, 5, 99.75, 99, 100, 0)));
        return notch.withAdaptiveFacts(shore, List.of());
    }

    public static StoredForm movingShore() {
        var shore = draw((x, z) -> z < 48 ? 1 : 0, LEVEL);
        shore.header.read.forProducer(StoredForm.WATERFALLS_PRODUCER).softWaters = true;
        return shore;
    }

    private static StoredForm draw(Mask mask, float... levels) {
        var read = GateFixtures.flatForm(0, null, 0, 0).header.read.copy();
        read.riverTable = false;
        read.lakeEnds = read.sameLakeInletBed = true;
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, STEP, SIDE, SIDE, 64, read);
        int n = SIDE * SIDE;
        var flags = new byte[n];
        var ids = new short[n];
        var heights = new float[n];
        int[] nodes = new int[levels.length];
        for (int i = 0; i < n; i++) {
            int id = mask.lake(i % SIDE, i / SIDE);
            flags[i] = StoredForm.OWNED;
            heights[i] = LEVEL;
            if (id == 0) continue;
            nodes[id - 1]++;
            flags[i] |= StoredForm.LAKE;
            ids[i] = (short) id;
            heights[i] -= 2;
        }
        var tiles = StoredForm.buildTiles(h, new float[n], heights, flags, ids, new byte[n]);
        var v = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], levels, nodes, 0, 0, 1, 1, new int[2], new int[0]);
        return new StoredForm(h, tiles, v);
    }

    @Test void theInletKeepsItsChannelIntoTheLakeWithoutAnEndPoolOrAClosingBank() {
        var shore = draw((x, z) -> x >= 43 || x >= 41 && z >= 42 ? 1 : 0, LEVEL);
        var v = GateFixtures.drawnVectors(shore, new GateFixtures.Drawn().at(300, 480, LEVEL + 3, 24)
            .to(435, 480, LEVEL, 24, 15).to(516, 480, LEVEL, 24, 9));
        v.end[0] = ChannelVectors.END_LAKE;
        java.util.Arrays.fill(v.depth, 10);
        var table = RiverTable.neutral(v, 1);
        java.util.Arrays.fill(table.reach, (byte) ColumnClass.PLACE_POOL);
        int shoal = (452 - 300) / RiverTable.ROW_BLOCKS;
        table.islandTop[shoal] = (byte) (0x40 | 12);
        var form = new StoredForm(shore.header, shore.tiles, v).withRiverTable(table);
        form.header.read.forProducer(StoredForm.WATERFALLS_PRODUCER).softWaters = true;
        try (var reader = new FluvialReader(form)) {
            var point = new BlockSample();
            for (int z = 478; z <= 482; z++) {
                reader.sampleForPlacement(452, z, LEVEL, point);
                assertEquals(ColumnClass.PLACE_POOL, ColumnClass.place(point.columnClass));
                assertTrue(point.water - point.bed > 8, "shoal in a pool at " + z);
            }
            double previous = LEVEL - 10;
            for (int x = 465; x <= 560; x++) {
                reader.sampleForPlacement(x, 480, LEVEL, point);
                assertEquals(LEVEL, point.water);
                assertTrue(Math.abs(point.bed - previous) <= 1, "bed at " + x + " " + previous + " to " + point.bed);
                previous = point.bed;
                if (x <= 516) assertTrue(point.bed <= LEVEL - 8, x + " " + point.bed);
                if (x >= 492) assertNotEquals(ColumnClass.PLACE_POOL, ColumnClass.place(point.columnClass));
                // The channel, 24 wide, has ended 30 blocks past the pin.
                if (x >= 548) assertTrue(point.bed >= LEVEL - 4, x + " " + point.bed);
            }
            for (int z = 480; z <= 510; z++) {
                reader.sampleForPlacement(500, z, LEVEL, point);
                assertEquals(LEVEL, point.water, "bank in the opening at " + z);
            }
        }
    }

    @Test void aLinkOfAnOlderLandmassStillJumpsAtTheFirstLakeWeightAndANewOneDoesNot() {
        var form = draw((x, z) -> x < 40 ? 1 : x >= 66 ? 2 : 0, LEVEL, LEVEL);
        form.header.read.sameLakeInletBed = false;
        var v = GateFixtures.drawnVectors(form, new GateFixtures.Drawn().at(432, 576, LEVEL, 40)
            .to(804, 576, LEVEL, 40, STEP));
        v.end[0] = ChannelVectors.END_LAKE;
        java.util.Arrays.fill(v.depth, 8);
        var old = new StoredForm(form.header, form.tiles, v);
        var read = form.header.read.copy();
        read.forProducer(StoredForm.WATERFALLS_PRODUCER).softWaters = true;
        var h = form.header;
        var header = new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
        try (var before = new FluvialReader(old);
             var after = new FluvialReader(new StoredForm(header, form.tiles, v))) {
            var a = new BlockSample();
            var b = new BlockSample();
            assertTrue(LakeEnds.drowned(after, 0));
            // The first nonzero spline weight starts just after 64 * STEP.
            before.sampleForPlacement(768, 576, LEVEL, a);
            before.sampleForPlacement(769, 576, LEVEL, b);
            assertTrue(b.bed - a.bed > 6);
            double previous = LEVEL - 8;
            for (int x = 700; x <= 860; x++) {
                before.sampleForPlacement(x, 576, LEVEL, a);
                after.sampleForPlacement(x, 576, LEVEL, b);
                assertEquals(a.water, b.water);
                assertTrue(b.bed < Math.floor(b.water));
                assertTrue(Math.abs(b.bed - previous) <= 1, "bed at " + x + " " + previous + " to " + b.bed);
                if (x <= 804) assertTrue(b.bed <= LEVEL - 7, "the link gives up its bed at " + x + " " + b.bed);
                previous = b.bed;
            }
            assertEquals(BlockSample.LAKE, b.landform);
            // Its channel, 40 wide, is gone 48 blocks into the lake, whose floor lies two deep.
            assertTrue(b.bed >= LEVEL - 4 && b.bed <= LEVEL - 1, "floor " + b.bed);
        }
    }

    @Test void aNodeLineBetweenEqualWaterBlocksOnlyStandsWhereTheGroundRises() {
        var form = draw((x, z) -> x < 48 ? 1 : x > 48 ? 2 : 0, LEVEL, LEVEL + 0.0005f);
        try (var reader = new FluvialReader(form)) {
            var point = new BlockSample();
            int high = 0;
            for (int z = 360; z < 620; z++) {
                for (int x = 48 * STEP - 2; x <= 48 * STEP + 2; x++) {
                    reader.sampleForPlacement(x, z, LEVEL - 1, point);
                    assertEquals(105, Math.floor(point.water), x + "," + z);
                    reader.sampleForPlacement(x, z, LEVEL + 2, point);
                    if (!Double.isFinite(point.water)) high++;
                }
            }
            assertTrue(high > 0);
        }
    }

    @Test void ridgeMovesOnTheLatticeAndLeavesBothSpillsAndEqualPlanesAlone() {
        for (float high : new float[]{LEVEL, LEVEL + 2}) {
            var form = draw((x, z) -> z < 48 ? 1 : z > 48 ? 2 : 0, LEVEL, high);
            var tile = form.tiles[0];
            int centre = (48 + StoredForm.APRON_LO) * StoredForm.EDGE + StoredForm.APRON_LO;
            for (int i = 0; i < SIDE; i++) tile.flags[centre + i] |= StoredForm.FILLED;
            var previous = tile.lake.clone();
            int spill = 48 * SIDE + 34, channel = 48 * SIDE + 64;
            LakeRidge.project(form.header, form.tiles, form.vectors, n -> n == spill ? NodeFlags.LAKE_OUTLET
                : n == channel ? NodeFlags.CHANNEL : n / SIDE == 48 ? NodeFlags.FILLED | NodeFlags.BREACHED : NodeFlags.LAKE, SolveControl.NONE);
            assertArrayEquals(new float[]{LEVEL, high}, form.vectors.lakeLevel);
            if (high == LEVEL) {
                assertArrayEquals(previous, tile.lake);
                continue;
            }
            int[] counts = new int[2];
            int widest = 0, moved = 0;
            for (int x = 0; x < SIDE; x++) {
                int width = 0;
                for (int z = 0; z < SIDE; z++) {
                    int p = centre + x + (z - 48) * StoredForm.EDGE;
                    if (tile.lake[p] == 0) width++;
                    else counts[tile.lake[p] - 1]++;
                    if (x == 34 || x == 64) assertEquals(previous[p], tile.lake[p]);
                }
                assertTrue(width >= 1 && width <= 4);
                if (tile.lake[centre + x] != 0) moved++;
                widest = Math.max(widest, width);
            }
            assertTrue(moved > 0 && widest >= 3);
            assertArrayEquals(counts, form.vectors.lakeNodes);
        }
    }

    @Test void aLakeIdOutsideOwnershipGivesTheRidgeNoRoom() {
        var form = draw((x, z) -> z < 48 ? 1 : z > 48 ? 2 : 0, LEVEL, LEVEL + 2);
        var tile = form.tiles[0];
        int first = (47 + StoredForm.APRON_LO) * StoredForm.EDGE + StoredForm.APRON_LO;
        for (int x = 0; x < SIDE; x++) {
            tile.flags[first + x] &= ~StoredForm.OWNED;
            tile.flags[first + x + StoredForm.EDGE] |= StoredForm.FILLED;
        }
        var heights = tile.zFinal.clone();
        var changes = tile.dz.clone();
        LakeRidge.project(form.header, form.tiles, form.vectors, n -> n / SIDE == 48 ? NodeFlags.FILLED : NodeFlags.LAKE, SolveControl.NONE);
        for (int p = first; p < first + SIDE; p++) {
            assertEquals(StoredForm.LAKE, tile.flags[p]);
            assertEquals(1, tile.lake[p]);
            assertEquals(heights[p], tile.zFinal[p]);
            assertEquals(changes[p], tile.dz[p]);
        }
        assertTrue(form.vectors.lakeNodes[1] < 47 * SIDE);
    }

    @Test void theLastWideRowReturnsToTheSaddleBeforeAnUnbridgeableNarrowing() {
        var form = draw((x, z) -> z == 48 || x % 5 == 0 && Math.abs(z - 48) == 2 ? 0 : z < 48 ? 1 : 2, LEVEL, LEVEL + 2);
        var tile = form.tiles[0];
        int first = (48 + StoredForm.APRON_LO) * StoredForm.EDGE + StoredForm.APRON_LO;
        for (int x = 0; x < SIDE; x++) tile.flags[first + x] |= StoredForm.FILLED;
        LakeRidge.project(form.header, form.tiles, form.vectors, n -> n / SIDE == 48 ? NodeFlags.FILLED : NodeFlags.LAKE, SolveControl.NONE);
        int shifted = 0;
        for (int x = 1; x < SIDE; x++) {
            if (x % 5 == 0) assertEquals(0, tile.lake[first + x - 1], "before pinch at " + x);
            if (tile.lake[first + x] != 0) shifted++;
            for (int z = -5; z <= 5; z++) {
                int p = first + x + z * StoredForm.EDGE;
                if (tile.lake[p] == 0) continue;
                for (int dz = -1; dz <= 1; dz++) {
                    int other = tile.lake[p - 1 + dz * StoredForm.EDGE];
                    assertTrue(other == 0 || other == tile.lake[p], "contact at " + x + "," + z);
                }
            }
        }
        assertTrue(shifted > 0);
    }

    @Test void thirtyDegreeShoreDoesNotKeepTheLatticeStepsAfterMajoritySmoothing() {
        // Same 506 columns and 7x7 majority with read.lakeEnds off.
        int lattice = 18;
        var shore = longRuns();
        assertTrue(20 * shore.size() <= lattice, "lattice " + lattice + ", runs at " + shore);
    }

    @Test void anExactBankIsDryButAChangeOfMaterialAloneIsNot() {
        int side = LakeBasin.SIDE;
        var basin = new LakeBasin();
        basin.lake = new short[side * side];
        var rows = new ArrayList<BlockFacts.Column>();
        for (int z = 0; z < side; z++) {
            for (int x = 0; x <= 34; x++) basin.lake[z * side + x] = 1;
            for (int x = 31; x <= 34; x++) {
                rows.add(new BlockFacts.Column(x, z, (int) LEVEL, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
                    Round6Contracts.Material.ALLUVIAL_PLAIN, 1, GeometryRows.LOCAL_SURFACE, false, Round6Contracts.NO_KEY,
                    null, List.of(), List.of(), false, x <= 32));
            }
        }
        LakeColumns.dryBank(basin, BlockFacts.of(rows));
        for (int z = 8; z < side - 8; z++) {
            assertEquals(1, basin.lake[z * side + 31]);
            assertEquals(1, basin.lake[z * side + 32]);
            assertEquals(0, basin.lake[z * side + 33]);
            assertEquals(0, basin.lake[z * side + 34]);
        }
    }

    private static List<String> longRuns() {
        var form = draw((x, z) -> z < 16 + x / Math.sqrt(3) ? 1 : 0, LEVEL);
        int size = 512;
        boolean[][] wet = new boolean[size][size];
        try (var reader = new FluvialReader(form)) {
            var point = new BlockSample();
            for (int z = 0; z < size; z++) {
                for (int x = 0; x < size; x++) {
                    reader.sampleForPlacement(x + 256, z + 256, LEVEL, point);
                    if (Double.isFinite(point.water)) {
                        assertEquals(LEVEL, point.water);
                        wet[z][x] = true;
                    }
                }
            }
        }
        int previous = 0, length = 0;
        var runs = new ArrayList<String>();
        for (int x = 3; x < size - 3; x++) {
            int edge = 0;
            for (int z = 3; z < size - 3; z++) {
                int count = 0;
                for (int j = z - 3; j <= z + 3; j++) {
                    for (int i = x - 3; i <= x + 3; i++) if (wet[j][i]) count++;
                }
                if (count >= 25) edge = z;
            }
            // The dry corners are exactly level, so the original water covers every
            // cell with a wet corner. Its mean contour lies half a cell out on both axes.
            double shift = 0.5 * (STEP - 1);
            assertEquals(16 * STEP + shift + (x + 256 + shift) / Math.sqrt(3) - 256, edge, STEP);
            length = previous == edge ? length + 1 : 1;
            if (length == 9) runs.add((x + 256 - 8) + "," + (edge + 256));
            previous = edge;
        }
        return runs;
    }
}
