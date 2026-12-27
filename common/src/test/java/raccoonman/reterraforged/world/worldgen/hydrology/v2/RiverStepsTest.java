package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverStepsTest {
    private final Lattice grid = new Lattice(181, 101, 4);
    private final ChannelNetwork net = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
    private final ReadParameters read = new ReadParameters();
    private final ErosionState ground;

    RiverStepsTest() {
        byte[] land = new byte[grid.size];
        Arrays.fill(land, HydrologyInput.LAND);
        float[] heights = new float[grid.size], unit = new float[grid.size];
        Arrays.fill(heights, 180);
        Arrays.fill(unit, 1);
        ground = new ErosionState(grid, heights, land, unit, unit, 62);
        net.params.naturalCourses = true;
        net.params.seed = 42;
    }

    private ChannelNetwork.Stream stream(int x, int z, int dx, int dz, int links, int width, double high, double low, int type) {
        var s = new ChannelNetwork.Stream();
        s.reaches = new int[]{net.reaches.size()};
        var reach = new ChannelNetwork.Reach();
        reach.oceanMouth = true;
        net.reaches.add(reach);
        int n = links + 1;
        var rows = new double[7][n];
        s.order = 1;
        s.nodes = new int[links];
        for (int i = 0; i <= links; i++) {
            rows[0][i] = x + dx * i;
            rows[1][i] = z + dz * i;
            rows[2][i] = high + (low - high) * i / links;
            rows[3][i] = rows[2][i] - 2;
            rows[4][i] = rows[5][i] = width;
            rows[6][i] = i;
            if (i < links) s.nodes[i] = (int) (rows[0][i] / 4) + grid.width * (int) (rows[1][i] / 4);
        }
        ChannelNetwork.setProfile(s, rows);
        s.mouthVertex = links;
        var along = ChannelNetwork.arc(rows);
        s.length = along[links];
        byte[] types = new byte[n];
        Arrays.fill(types, (byte) type);
        s.kinds = new RiverKinds(s.param, along, s.width, types, new byte[n], types);
        net.streams.add(s);
        return s;
    }

    private void grade() {
        RiverSteps.grade(net, ground, new CourseRules(net.params, grid.spacing, read), SolveControl.NONE);
    }

    private ChannelVectors stored() {
        var v = ChannelVectors.build(net, ground, read, 0, 0);
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 4, grid.width, grid.height, 62, read);
        var form = new StoredForm(header, new StoredForm.Tile[header.tilesX * header.tilesZ], v);
        var table = RiverTable.neutral(v, 1);
        for (int k = 0; k < v.streamCount; k++) {
            table.types.type()[table.types.pieceAt(table.start[k])] = (byte) net.streams.get(k).kinds.typeAt(0);
        }
        var finished = RiverSteps.finish(form.withRiverTable(table)).vectors;
        RiverRows.grade(finished);
        return finished;
    }

    @Test void hardLipsHaveOneFaceAndCutTheirPlungePool() {
        var s = stream(40, 80, 4, 0, 150, 10, 145.8, 85.6, RiverTypes.STEP_POOL);
        Arrays.fill(ground.kRock, Drivers.MOUNTAIN);
        grade();
        int falls = 0;
        for (int i = 1; i < s.water.length; i++) {
            assertTrue(s.water[i] <= s.water[i - 1]);
            assertTrue(s.water[i] <= 145.8 - 60.2 * s.param[i] / 150 + 1e-8);
            int h = (int) s.water[i - 1] - (int) s.water[i];
            assertTrue(h <= 5);
            if (h > 1) {
                assertTrue(s.x[i] - s.x[i - 1] <= 0.61);
                falls++;
            }
        }
        assertTrue(falls > 5);
        var v = stored();
        int pools = 0;
        for (int i = 1; i < v.table.rows(); i++) {
            if (v.table.reach[i] != ColumnClass.PLACE_POOL) continue;
            assertEquals(ColumnClass.PLACE_STEP, v.table.reach[i - 1]);
            assertTrue(v.table.deepBy[i] * RiverTable.FINE_BLOCKS >= 3);
            pools++;
        }
        assertTrue(pools > 5);
    }

    @Test void softRockSplitsTheSameFallIntoShortFlights() {
        var s = stream(40, 80, 4, 0, 150, 10, 145.8, 85.6, RiverTypes.STEP_POOL);
        grade();
        int length = 0, flights = 0;
        double prior = -100;
        for (int i = 1; i < s.water.length; i++) {
            int drop = (int) s.water[i - 1] - (int) s.water[i];
            if (drop == 0) continue;
            assertEquals(1, drop);
            if (s.x[i] - prior > 8) {
                if (length >= 2 && length <= 3) flights++;
                length = 0;
            }
            length++;
            prior = s.x[i];
        }
        assertTrue(flights > 5);
        assertEquals(85.6, s.water[s.mouthVertex], 1e-9);
    }

    @Test void aMatchedPinAlsoMeetsAtFirstContactAndHasTwoClearWidths() {
        var main = stream(40, 260, 4, 0, 150, 24, 94, 88, RiverTypes.MEANDERING);
        int pin = 75;
        double level = main.water[pin], joinX = main.x[pin];
        var side = stream(340, 20, 0, 4, 60, 10, 120, level, RiverTypes.STEP_POOL);
        side.receivingStream = 0;
        side.joinStation = pin;
        side.joinWater = level;
        net.reaches.getLast().oceanMouth = false;
        assertTrue(side.water[56] > level + 1);
        grade();
        assertEquals(joinX, main.x[side.joinStation]);
        assertEquals(level, main.water[side.joinStation]);
        assertEquals(level, side.water[side.mouthVertex]);
        for (int i = 0; i < side.x.length; i++) {
            if (side.z[i] >= 240) assertEquals(level, side.water[i]);
        }
        for (int i = 0; i < side.joinStation; i++) {
            if (main.x[i] >= joinX - 48) assertEquals(level, main.water[i]);
        }
        var v = stored();
        assertEquals(v.water[v.start[2] - 1], v.water[v.start[2] - 2]);
    }

    @Test void anOutletKeepsTheWholeLakeLipAndTheMouthKeepsItsGrade() {
        var s = stream(40, 80, 4, 0, 150, 10, 100, 92, RiverTypes.POOL_RIFFLE);
        net.reaches.getFirst().fromLake = 0;
        Arrays.fill(s.water, 0, 8, 100);
        Arrays.fill(s.water, 145, 151, 92);
        grade();
        for (int i = 0; i < s.x.length; i++) {
            if (s.param[i] <= 7) assertEquals(100, s.water[i]);
            if (s.param[i] >= 145) assertEquals(92, s.water[i]);
        }
        assertEquals(150, s.param[s.mouthVertex]);
    }

    @Test void theJoinKeepsItsLevelAndSpendsOnlyTheRoomBeforeTheNextPin() {
        var main = stream(40, 260, 4, 0, 150, 14, 100, 100, RiverTypes.STEP_POOL);
        Arrays.fill(ground.kRock, Drivers.MOUNTAIN);
        for (int i = 41; i <= main.mouthVertex; i++) {
            main.water[i] = i <= 90 ? 96 : 92;
            main.bed[i] = main.water[i] - 2;
        }
        for (int pin : new int[]{40, 90, 102}) {
            var side = stream(40 + 4 * pin, 20, 0, 4, 60, 8, main.water[pin], main.water[pin], RiverTypes.STEP_POOL);
            side.receivingStream = 0;
            side.joinStation = pin;
            side.joinWater = main.water[pin];
            net.reaches.getLast().oceanMouth = false;
        }
        grade();
        assertEquals(100, main.water[net.streams.get(1).joinStation]);
        assertEquals(96, main.water[net.streams.get(2).joinStation]);
        assertEquals(92, main.water[net.streams.get(3).joinStation]);
        for (int i = 1; i < main.water.length; i++) {
            assertTrue(main.water[i] <= main.water[i - 1]);
            if (main.x[i] <= 250) assertEquals(100, main.water[i]);
            if (main.x[i] >= 400 && main.x[i] <= 410) assertEquals(96, main.water[i]);
            if (main.x[i] >= 420) assertEquals(92, main.water[i]);
        }
    }

    @Test void gentleWaterUsesIrregularRifflesAndKeepsTheFullFall() {
        var s = stream(40, 80, 4, 0, 150, 14, 105.8, 101.6, RiverTypes.MEANDERING);
        grade();
        assertEquals(105.8, s.water[0]);
        assertEquals(101.6, s.water[s.mouthVertex]);
        int level = 0, kept = 0;
        for (int i = 1; i < s.x.length; i++) {
            double line = 105.8 - 4.2 * s.param[i] / 150;
            assertTrue(s.water[i] <= s.water[i - 1]);
            assertTrue(s.water[i] <= line + 1e-9);
            assertEquals(2, s.water[i] - s.bed[i], 1e-9);
            if ((int) s.water[i] == (int) s.water[i - 1]) level++;
            if (s.water[i] >= line - 1e-9) kept++;
        }
        assertTrue(level > 120);
        // The shore reads the height within a block. Away from an early step it is the height of the course.
        assertTrue(kept > 75);
        var v = stored();
        int count = 0;
        double previous = 0, shortest = 600, longest = 0;
        for (int q = 0; q + 1 < v.x.length; q++) {
            int drop = (int) v.water[q] - (int) v.water[q + 1];
            if (drop == 0) continue;
            assertEquals(1, drop);
            double share = (v.water[q] - (int) v.water[q]) / (v.water[q] - (double) v.water[q + 1]);
            double lip = v.x[q] - v.x[0] + share * (v.x[q + 1] - v.x[q]);
            int row = (int) Math.round(lip / RiverTable.ROW_BLOCKS);
            assertEquals(ColumnClass.PLACE_RIFFLE, v.table.reach[row]);
            if (count > 0) {
                shortest = Math.min(shortest, lip - previous);
                longest = Math.max(longest, lip - previous);
            }
            previous = lip;
            count++;
        }
        assertEquals(4, count);
        assertTrue(longest - shortest > 4);
    }

    @Test void aFaceSplitByAVertexKeepsItsPool() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        for (boolean split : new boolean[]{false, true}) {
            var line = new GateFixtures.Drawn().at(100, 400, 100, 14).to(200, 400, 100, 14, 20);
            if (split) line.at(200.3, 400, 99.8, 14);
            line.at(200.6, 400, 98.9, 14).to(300, 400, 98.9, 14, 20);
            var v = GateFixtures.drawnVectors(flat, line);
            var table = RiverTable.neutral(v, 1);
            Arrays.fill(table.types.type(), (byte) RiverTypes.POOL_RIFFLE);
            Arrays.fill(table.reach, (byte) ColumnClass.PLACE_BED);
            RiverSteps.finish(new StoredForm(flat.header, flat.tiles, v).withRiverTable(table));
            int row = 100 / RiverTable.ROW_BLOCKS;
            assertEquals(ColumnClass.PLACE_STEP, table.reach[row], "split " + split);
            assertEquals(ColumnClass.PLACE_POOL, table.reach[row + 1], "split " + split);
            assertTrue(table.deepBy[row + 1] * RiverTable.FINE_BLOCKS >= 4, "split " + split);
        }
    }
}
