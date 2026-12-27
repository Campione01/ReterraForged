package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class BedBoundaryTest {
    private static final int WIDTH = 28, LEFT = 160, NORTH = 387, ROWS = 160;

    @Test void noReachBoundaryRunsStraightForMoreThanAThirdOfTheChannel() {
        var ground = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var line = GateFixtures.drawnVectors(ground, new GateFixtures.Drawn().at(LEFT, 400.5, 90, WIDTH)
            .to(LEFT + ROWS * 4, 400.5, 90, WIDTH, 8));
        var table = RiverTable.of(line.start, line.x, line.z, RiverTable.neutralColumns(ROWS + 1, 1),
            new int[] {0, 40, 80, 120}, new byte[] {RiverTypes.POOL_RIFFLE, RiverTypes.KARST,
                RiverTypes.POOL_RIFFLE, RiverTypes.KARST}, new byte[4]);
        int[] reaches = {ColumnClass.PLACE_RIFFLE, ColumnClass.PLACE_BED, ColumnClass.PLACE_POOL, ColumnClass.PLACE_STEP};
        for (int row = 0; row < table.rows(); row++) {
            table.reach[row] = (byte) reaches[(row / 8) % reaches.length];
            table.grain[row] = ColumnClass.GRAIN_COARSE_GRAVEL;
        }
        // End in a full reach so the last cap has no artificial change of its own.
        table.reach[ROWS] = table.reach[ROWS - 1];
        // A kind boundary alone, plus two kind changes at the same place as a reach boundary.
        for (int i = 40; i < 48; i++) table.reach[i] = table.reach[39];
        try (var reader = GateFixtures.readerWith(ground, line.withTable(table), "riverTable", "1")) {
            var sample = new BlockSample();
            int borders = 0;
            for (int r = 1; r < table.rows(); r++) {
                int left = material(table, r - 1), right = material(table, r);
                if (left == right) continue;
                int seam = LEFT + r * RiverTable.ROW_BLOCKS - 2;
                int[] straight = new int[17];
                int centre = 0, banks = 0;
                for (int z = NORTH; z < NORTH + WIDTH; z++) {
                    int previous = left, last = 0;
                    for (int dx = -9; dx <= 8; dx++) {
                        int x = seam + dx;
                        reader.sampleForPlacement(x, z, 101, sample);
                        assertEquals(BlockSample.CHANNEL, sample.landform);
                        short physical = sample.columnClass;
                        double level = sample.water, bed = sample.bed;
                        long layers = RiverDeposit.layers(reader, sample, x, z, true);
                        assertEquals(physical, sample.columnClass);
                        assertEquals(level, sample.water);
                        assertEquals(bed, sample.bed);
                        int choice = (int) (layers >>> 32);
                        int place = choice == 0 ? ColumnClass.place(physical) : choice >> 3 & 7;
                        int next = place | (RiverDeposit.bedReach((short) layers, (short) choice) & RiverDeposit.KARST);
                        assertTrue(next == left || next == right);
                        if (dx == -9) assertEquals(previous, next);
                        else if (next == previous) straight[dx + 8] = 0;
                        else {
                            last = dx;
                            assertTrue(++straight[dx + 8] <= WIDTH / 3, "row " + r + " at " + x + "," + z);
                        }
                        previous = next;
                    }
                    assertEquals(right, previous);
                    if (z >= NORTH + 12 && z < NORTH + 16) centre += last;
                    if (z < NORTH + 2 || z >= NORTH + WIDTH - 2) banks += last;
                }
                assertTrue(centre > banks, "no downstream tongue at row " + r);
                borders++;
            }
            assertEquals(19, borders);
            reader.sampleForPlacement(LEFT + 30, 400, 101, sample);
            sample.columnClass = ColumnClass.of(ColumnClass.GRAIN_ROCK, ColumnClass.PLACE_STEP, 0, 7);
            assertEquals(0L, RiverDeposit.layers(reader, sample, LEFT + 30, 400, true) >>> 32);
        }
    }

    private static int material(RiverTable table, int row) {
        int kind = table.types.type()[table.types.pieceAt(row)];
        return table.reach[row] | (kind == RiverTypes.KARST ? RiverDeposit.KARST : 0);
    }
}
