package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import org.junit.jupiter.api.Test;

class LoopSiltTest {
    /** A loop of 8 wide whose two ends the solve has closed, with a neck in the middle of its bend. */
    private static FluvialReader silted() {
        var reader = DrawnLoop.reader(true, true);
        reader.rp.softWaters = true;
        var v = reader.v;
        v.width[v.start[1]] = v.width[v.start[2] - 1] = 0;
        v.width[(v.start[1] + v.start[2] - 1) / 2] = 3;
        return reader;
    }

    private static boolean[][] wet(FluvialReader reader) {
        var sample = new BlockSample();
        boolean[][] wet = new boolean[110][100];
        for (int z = 30; z <= 98; z++) {
            for (int x = 8; x <= 108; x++) {
                reader.sampleForPlacement(x, z, 77.625, sample);
                wet[x][z] = sample.landform == BlockSample.OXBOW && Double.isFinite(sample.water);
            }
        }
        return wet;
    }

    @Test
    void theStoredWidthSaysWhereALoopIsOpenAndItsWaterStaysOnePiece() {
        try (var reader = silted()) {
            var v = reader.v;
            boolean[][] wet = wet(reader);
            int count = 0;
            var queue = new ArrayDeque<int[]>();
            boolean[][] seen = new boolean[110][100];
            for (int z = 31; z <= 97; z++) {
                for (int x = 9; x <= 107; x++) {
                    double least = Double.POSITIVE_INFINITY;
                    for (int q = v.start[1]; q + 1 < v.start[2]; q++) {
                        double t = ChannelBanks.parameterOn(v, q, x, z), half = 0.5 * RiverSection.width(v, q, t);
                        least = Math.min(least, Math.hypot(x - v.x[q] - t * (v.x[q + 1] - v.x[q]), z - v.z[q] - t * (v.z[q + 1] - v.z[q])) - half);
                    }
                    if (!wet[x][z]) continue;
                    assertTrue(least <= 1e-6, "Water beyond the stored width at " + x + " / " + z);
                    assertTrue(wet[x - 1][z] || wet[x + 1][z], x + " / " + z);
                    assertTrue(wet[x][z - 1] || wet[x][z + 1], x + " / " + z);
                    if (count++ == 0) queue.add(new int[] {x, z});
                }
            }
            seen[queue.getFirst()[0]][queue.getFirst()[1]] = true;
            int reached = 0;
            while (!queue.isEmpty()) {
                int[] at = queue.poll();
                reached++;
                for (int i = 0; i < 4; i++) {
                    int x = at[0] + (i == 0 ? 1 : i == 1 ? -1 : 0), z = at[1] + (i == 2 ? 1 : i == 3 ? -1 : 0);
                    if (!wet[x][z] || seen[x][z]) continue;
                    seen[x][z] = true;
                    queue.add(new int[] {x, z});
                }
            }
            assertEquals(count, reached);
            int neck = 0, pool = 0;
            for (int i = -5; i <= 5; i++) {
                if (wet[96 + i][64]) neck++;
                if (wet[70][40 + i]) pool++;
            }
            assertTrue(neck >= 2 && neck <= 3, "neck " + neck);
            assertTrue(pool >= 6, "pool " + pool);
            assertFalse(wet[20][40] || wet[20][88]);
        }
    }

    @Test void aDiagonalTipNeedsFourOpenCentresAtItsCorner() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var lines = GateFixtures.drawnVectors(flat,
            new GateFixtures.Drawn().at(4, 12, 74, 8).at(4, 116, 74, 8),
            new GateFixtures.Drawn().at(16, 40, 74.625, 0).at(55, 79, 74.625, 8)
                .at(50, 90, 74.625, 8).at(16, 90, 74.625, 0));
        var v = ChannelVectors.index(flat.header.read, lines.start, lines.x, lines.z, lines.water, lines.depth, lines.width,
            lines.order, lines.receiving, new byte[]{ChannelVectors.END_OCEAN, ChannelVectors.END_CLOSED},
            new byte[]{ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_OXBOW}, new int[]{-1, 0}, new float[2],
            lines.lakeLevel, lines.lakeNodes, 0, 0, lines.cellsX, lines.cellsZ, null, true, null, null);
        var form = RiverEdgesTest.river(flat, v, RiverTable.neutral(v, 1));
        form.header.read.forProducer(StoredForm.CURRENT_PRODUCER).riverSurface = true;
        try (var r = RiverEdgesTest.reader(form, true, true)) {
            var sample = new BlockSample();
            // The corner at (30.5, 53.5) is open but the upstream centre (30, 53) is still silted.
            r.sampleForPlacement(30, 53, 77.625, sample);
            assertTrue(Double.isNaN(sample.water));
            r.sampleForPlacement(31, 54, 77.625, sample);
            assertEquals(74.625, sample.water);
            r.sampleForPlacement(31, 53, 77.625, sample);
            assertTrue(Double.isNaN(sample.water), "one wet column at the tapered tip, water " + sample.water);
        }
    }

    @Test
    void theGroundOfAClosedEndRisesFromTheWaterToTheOldBank() {
        try (var reader = silted()) {
            var sample = new BlockSample();
            double before = 0;
            for (int x : new int[] {34, 28, 22, 17}) {
                reader.sampleForPlacement(x, 40, 77.625, sample);
                assertTrue(Double.isNaN(sample.water));
                assertTrue(sample.height >= 74.625 && sample.height <= 77.625 && sample.height >= before, x + ": " + sample.height);
                assertTrue(sample.distanceToWater > 0);
                before = sample.height;
            }
            assertTrue(before > 75.625);
        }
    }

    @Test
    void noWaterStandsBesideLowerGround() {
        try (var r = silted()) {
            var sample = new BlockSample();
            boolean[][] wet = wet(r);
            for (int z = 31; z <= 97; z++) {
                for (int x = 9; x <= 107; x++) {
                    if (!wet[x][z]) continue;
                    for (int i = 0; i < 4; i++) {
                        r.sampleForPlacement(x + (i == 0 ? 1 : i == 1 ? -1 : 0), z + (i == 2 ? 1 : i == 3 ? -1 : 0), 77.625, sample);
                        if (!Double.isFinite(sample.water)) assertTrue(sample.height >= 74.625);
                    }
                }
            }
        }
    }

    @Test
    void aDryParentStillLeavesAPoolBetweenTwoSiltedEnds() {
        try (var reader = silted()) {
            reader.v.kind[0] = ChannelVectors.KIND_DRY_RIVER;
            reader.rp.softWaters = false;
            assertFalse(LoopSilt.stillReach(reader, 1));
            reader.rp.softWaters = true;
            assertTrue(LoopSilt.stillReach(reader, 1));
            var sample = new BlockSample();
            for (int z : new int[]{40, 88}) {
                reader.sampleForPlacement(16, z, 77.625, sample);
                assertTrue(Double.isNaN(sample.water));
                // The straight stretch. From 68 on the bend is nearer to its inner side.
                for (int x = 40; x < 68; x++) {
                    for (int side = -4; side <= 4; side++) {
                        reader.sampleForPlacement(x, z + side, 77.625, sample);
                        if (Math.abs(side) <= 1) assertEquals(74.625, sample.water);
                        if (Double.isFinite(sample.water)) {
                            assertEquals(74.625, sample.water);
                            assertTrue(sample.bed <= sample.water - 1);
                            assertTrue(Math.abs(side) < 4);
                        }
                    }
                }
            }
        }
    }
}
