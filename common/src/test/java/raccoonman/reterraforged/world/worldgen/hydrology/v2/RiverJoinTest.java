package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverJoinTest {
    private static StoredForm river(GateFixtures.Drawn... lines) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, lines);
        var table = RiverTable.neutral(v, 1);
        Arrays.fill(table.types.type(), (byte) RiverTypes.POOL_RIFFLE);
        Arrays.fill(table.reach, (byte) ColumnClass.PLACE_BED);
        return new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
    }

    private static StoredForm fall(int blocks, int width) {
        var line = new GateFixtures.Drawn().at(100, 400, 100, width).to(201, 400, 100, width, 8)
            .at(201.6, 400, 100.9 - blocks, width).to(300, 400, 100.9 - blocks, width, 8);
        var form = river(line);
        Arrays.fill(form.vectors.depth, 10);
        RiverSteps.finish(form);
        RiverRows.grade(form.vectors);
        return form;
    }

    @Test void aTenBlockHoleRisesToRockAcrossTheLipAndKeepsThePoolBelowIt() {
        var form = fall(4, 16);
        var reader = new FluvialReader(form.header, form.source(), form.vectors);
        var out = new BlockSample();
        for (int z = 393; z <= 407; z++) {
            reader.sample(201, z, 65, out);
            assertTrue(ColumnClass.sill(out.columnClass));
            assertTrue(out.water - out.bed >= 1 && out.water - out.bed <= 2);
        }
        var rows = form.vectors.table;
        for (int i = 1; i <= 25; i++) {
            assertTrue((rows.deepBy[i - 1] - rows.deepBy[i]) * RiverTable.FINE_BLOCKS <= RiverTable.ROW_BLOCKS);
        }
        reader.sample(208, 400, 150, out);
        assertTrue(out.water - out.bed >= 5);
        var single = fall(1, 16);
        new FluvialReader(single.header, single.source(), single.vectors).sample(201, 400, 150, out);
        assertTrue(out.water - out.bed <= 3);
        assertFalse(ColumnClass.sill(out.columnClass));
    }

    @Test void tributaryAndReturningArmMeetTheDeepBedWithoutAWall() {
        var trunk = new GateFixtures.Drawn().at(100, 400, 100, 24).to(500, 400, 100, 24, 10);
        var side = new GateFixtures.Drawn().at(200, 300, 100, 5).to(200, 400, 100, 5, 6);
        var arm = new GateFixtures.Drawn().at(300, 400, 100, 5).to(300, 480, 100, 5, 6)
            .to(400, 480, 100, 5, 6).to(400, 400, 100, 5, 6);
        var form = river(trunk, side, arm);
        var v = form.vectors;
        Arrays.fill(v.depth, 0, v.start[1], 10);
        for (int i = 1; i <= 2; i++) {
            v.receiving[i] = 0;
            v.end[i] = ChannelVectors.END_JOIN;
        }
        var reader = new FluvialReader(form.header, form.source(), v);
        var out = new BlockSample();
        for (int x : new int[]{200, 300, 400}) {
            double previous = 98;
            for (int d = 16; d >= 0; d--) {
                reader.sample(x, 400 + (x == 200 ? -d : d), 150, out);
                assertEquals(100, out.water);
                assertTrue(previous >= out.bed && previous - out.bed <= 1);
                previous = out.bed;
            }
            assertEquals(90, previous);
        }
    }

    @Test void aLevelRockRapidStillDescendsIntoTheReceiver() {
        var trunk = new GateFixtures.Drawn().at(100, 400, 100.35, 9).to(300, 400, 100.35, 9, 10);
        var side = new GateFixtures.Drawn().at(200, 374, 103, 3.6).at(200, 384, 103, 3.6)
            .at(200, 385, 100.35, 3.6).to(200, 400, 100.35, 3.6, 8);
        var form = river(trunk, side);
        var v = form.vectors;
        v.receiving[1] = 0;
        v.end[1] = ChannelVectors.END_JOIN;
        Arrays.fill(v.depth, 0, v.start[1], 4);
        var rows = v.table;
        int end = rows.start[2];
        for (int i = end - 2; i < end; i++) {
            rows.reach[i] = ColumnClass.PLACE_STEP;
            rows.grain[i] = ColumnClass.GRAIN_ROCK | ColumnClass.STRENGTH_MAX << RiverTable.GRAIN_STRENGTH_SHIFT;
            rows.deepBy[i] = -7;
        }
        var reader = new FluvialReader(form.header, form.source(), v);
        var out = new BlockSample();
        int previous = 98;
        for (int z = 385; z <= 400; z++) {
            reader.sample(200, z, 150, out);
            int floor = (int) Math.floor(out.bed);
            assertTrue(previous >= floor && previous - floor <= 1);
            previous = floor;
        }
        assertEquals(96, previous);
    }

    @Test void waterAndRockFollowTheNotchesInsideTheSealedBanks() {
        for (int width : new int[]{8, 24}) {
            var form = fall(4, width);
            var reader = new FluvialReader(form.header, form.source(), form.vectors);
            var out = new BlockSample();
            int lobes = 0;
            boolean cut = false;
            for (int z = 401 - width / 2; z < 400 + width / 2; z++) {
                double high = 100, lip = -1;
                for (int x = 196; x <= 203; x++) {
                    reader.sample(x, z, 150, out);
                    assertTrue(out.water <= high);
                    if (out.water == 100) {
                        lip = x;
                        if (x >= 200) assertTrue(ColumnClass.sill(out.columnClass));
                    }
                    high = out.water;
                }
                assertTrue(lip >= 201 - (width < 20 ? 2 : 4) && lip <= 201);
                if (lip < 201 && !cut) lobes++;
                cut = lip < 201;
            }
            assertTrue(lobes >= 2 && lobes <= 4);
            for (int side : new int[]{-1, 1}) {
                reader.sample(201, 400 + side * width / 2, 150, out);
                assertTrue(Double.isNaN(out.water));
                assertTrue(out.height >= 100);
            }
        }
    }
}
