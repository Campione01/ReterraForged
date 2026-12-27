package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LakeShoreTest {
    private static final int SIDE = 96, STEP = 12;
    private static final float LEVEL = 105.375f;

    @FunctionalInterface
    private interface Mask { int lake(int x, int z); }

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

    @Test void theInletMeetsTheLakeFloorWithoutAnEndPoolOrAClosingBank() {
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
        try (var reader = new FluvialReader(form)) {
            var point = new BlockSample();
            for (int z = 478; z <= 482; z++) {
                reader.sampleForPlacement(452, z, LEVEL, point);
                assertEquals(ColumnClass.PLACE_POOL, ColumnClass.place(point.columnClass));
                assertTrue(point.water - point.bed > 8, "shoal in a pool at " + z);
            }
            for (int x = 465; x <= 528; x++) {
                reader.sampleForPlacement(x, 480, LEVEL, point);
                assertEquals(LEVEL, point.water);
                if (x == 465) assertTrue(point.bed <= LEVEL - 8);
                if (x >= 492) assertNotEquals(ColumnClass.PLACE_POOL, ColumnClass.place(point.columnClass));
                if (x >= 513) assertTrue(point.bed >= LEVEL - 3, x + " " + point.bed);
            }
            for (int z = 480; z <= 510; z++) {
                reader.sampleForPlacement(500, z, LEVEL, point);
                assertEquals(LEVEL, point.water, "bank in the opening at " + z);
            }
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

    @Test void thirtyDegreeShoreDoesNotKeepTheLatticeStepsAfterMajoritySmoothing() {
        // Same 506 columns and 7x7 majority with read.lakeEnds off.
        int lattice = 18;
        var shore = longRuns();
        assertTrue(20 * shore.size() <= lattice, "lattice " + lattice + ", runs at " + shore);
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
