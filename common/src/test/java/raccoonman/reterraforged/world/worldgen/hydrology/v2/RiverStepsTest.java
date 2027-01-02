package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverStepsTest {
    /** Level of the one lake, as the solver keeps it. */
    private static final double LAKE = 100.2F;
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
        ground.lakeLevel = new float[]{(float) LAKE};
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

    private final CourseLine.Ground land = new CourseLine.Ground() {
        @Override public double height(double x, double z) {
            int column = (int) Math.round(x / 4), row = (int) Math.round(z / 4);
            return column < 0 || row < 0 || column >= grid.width || row >= grid.height ? Double.NaN : ground.z[row * grid.width + column];
        }

        @Override public CourseLine.Refusal refusal(double x, double z) { return null; }

        @Override public boolean terrace(double x, double z, double bankTop) { return false; }

        @Override public double lake(double x, double z) { return x <= shore && z <= beside ? LAKE : Double.NaN; }
    };
    /** Blocks along x and z up to which the lake stands. */
    private double shore = Double.NEGATIVE_INFINITY, beside = Double.POSITIVE_INFINITY;

    private void grade() {
        RiverSteps.grade(net, ground, land, new CourseRules(net.params, grid.spacing, read), SolveControl.NONE);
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

    @Test void aQuickCourseKeepsTheEffectiveTallOptionAfterReleasingTheMouthSurvey() {
        read.softWaters = true;
        for (int flags = 0; flags < 4; flags++) {
            read.waterfalls = (flags & 1) != 0;
            read.tallFalls = (flags & 2) != 0;
            ground.beginCourses(new byte[grid.size], read);
            ground.mouthKinds(null);
            assertEquals(flags == 3, ground.tallFalls);
            assertNull(ground.epochRead);
        }
    }

    @Test void theCliffSpendsOnlyItsOwnHeadAndNeedsTwoShoulders() {
        Arrays.fill(ground.kRock, Drivers.MOUNTAIN);
        for (int z : new int[]{80, 200}) {
            var s = stream(40, z, 4, 0, 120, 10, 160.5, 104.5, RiverTypes.BEDROCK);
            for (int i = 0; i <= s.mouthVertex; i++) {
                s.water[i] = 160.5 - Math.clamp(i - 18, 0, 28) * 2;
                s.bed[i] = s.water[i] - 2;
            }
        }
        Arrays.fill(ground.z, 45 * grid.width, 50 * grid.width, 88);
        read.waterfalls = read.tallFalls = true;
        ground.beginCourses(null, read);
        grade();
        for (int k = 0; k < 2; k++) {
            var s = net.streams.get(k);
            assertEquals(160.5, s.water[0]);
            assertEquals(104.5, s.water[s.mouthVertex]);
            int biggest = 0;
            for (int i = 1; i <= s.mouthVertex; i++) {
                assertTrue(s.water[i] <= s.water[i - 1]);
                assertEquals(s.water[i] - 2, s.bed[i], 1e-8);
                biggest = Math.max(biggest, (int) s.water[i - 1] - (int) s.water[i]);
            }
            if (k == 1) {
                assertTrue(biggest <= 5);
                continue;
            }
            // The same 41 blocks are now split over the two rock benches.
            int lip = 1;
            while ((int) s.water[lip - 1] - (int) s.water[lip] < 10) lip++;
            assertTrue(s.width[lip - 1] >= 4 && s.width[lip - 1] <= 6);
            int foot = lip;
            while (s.x[foot] - s.x[lip] < 18) foot++;
            assertEquals(41, (int) s.water[lip - 1] - (int) s.water[foot]);
            assertTrue(biggest >= 20 && biggest < 30);
            assertTrue(Arrays.stream(s.width).max().orElseThrow() >= 16);
        }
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
        ground.lakeLevel[0] = 100;
        Arrays.fill(s.water, 0, 8, 100);
        Arrays.fill(s.water, 145, 151, 92);
        grade();
        for (int i = 0; i < s.x.length; i++) {
            if (s.param[i] <= 7) assertEquals(100, s.water[i]);
            if (s.param[i] >= 145) assertEquals(92, s.water[i]);
        }
        assertEquals(150, s.param[s.mouthVertex]);
    }

    @Test void aCrowdedJoinSpendsTheWholeRapidBeforeContact() {
        // The join leaves 32 blocks. Three drops share the last possible lip,
        // pushing the head of their rapid into the first drop's 30-block runout.
        var main = stream(40, 260, 4, 0, 150, 52, 100, 96.9, RiverTypes.MEANDERING);
        int pin = 34;
        for (int i = 1; i <= main.mouthVertex; i++) {
            main.water[i] = 99.9 - .5 * Math.clamp(i - 28, 0, 6);
            main.bed[i] = main.water[i] - 2;
        }
        var side = stream(40 + 4 * pin, 20, 0, 4, 60, 8, 96.9, 96.9, RiverTypes.MEANDERING);
        side.receivingStream = 0;
        side.joinStation = pin;
        side.joinWater = main.water[pin];
        net.reaches.getLast().oceanMouth = false;

        grade();

        assertEquals(100, main.water[0]);
        assertEquals(side.joinWater, main.water[side.joinStation]);
        for (int i = 1; i <= side.joinStation; i++) {
            assertTrue(main.water[i] <= main.water[i - 1]);
            if (main.x[i] >= 72) assertEquals(side.joinWater, main.water[i]);
        }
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

    @Test void theDropsOfACalmWindingRiverLieWhereOneBendPassesIntoTheNext() {
        // A bend every hundred blocks and a whole block of fall every 150.
        var s = stream(40, 200, 4, 0, 150, 14, 103.9, 99.9, RiverTypes.MEANDERING);
        for (int i = 0; i < s.z.length; i++) s.z[i] = 200 + 16 * Math.sin(2 * Math.PI * i / 50);
        grade();
        int drops = 0;
        for (int i = 1; i <= s.mouthVertex; i++) {
            assertTrue(s.water[i] <= s.water[i - 1]);
            assertTrue(s.water[i] <= 103.9 - 4 * s.param[i] / 150 + 1e-9, "only ever lower than before");
            if ((int) s.water[i] == (int) s.water[i - 1]) continue;
            double half = (s.x[i] - 40) / 100, away = 100 * Math.abs(half - Math.round(half));
            assertTrue(away <= 14, "step at " + s.x[i] + ", " + away + " blocks from the crossing");
            drops++;
        }
        assertEquals(4, drops);
    }

    /** Blocks along the river to every level it falls. The course may only be left downwards, by two whole levels at the most. */
    private static java.util.List<Double> drops(ChannelNetwork.Stream s, java.util.function.DoubleUnaryOperator course) {
        double[] arc = ChannelNetwork.arc(ChannelNetwork.profile(s));
        var drops = new java.util.ArrayList<Double>();
        for (int i = 1; i <= s.mouthVertex; i++) {
            assertTrue(s.water[i] <= s.water[i - 1], "never rising");
            double line = course.applyAsDouble(s.param[i]);
            assertTrue(s.water[i] <= line + 1e-9, "above the course at " + arc[i]);
            assertTrue(Math.floor(line) - Math.floor(s.water[i]) <= 2, "a trench of " + (line - s.water[i]) + " at " + arc[i]);
            for (int y = (int) Math.floor(s.water[i - 1]); y > Math.floor(s.water[i]); y--) drops.add(arc[i - 1]);
        }
        return drops;
    }

    /** As at 29371 / 16349 of X 42, 34 wide: the course falls by a block every 60, and three drops lay on one shallow, two blocks apart. */
    @Test void aShallowTakesOneDropAndTheOthersKeepTheRoomOfARiffle() {
        var s = stream(40, 200, 4, 0, 150, 34, 109.9, 99.9, RiverTypes.POOL_RIFFLE);
        for (int i = 0; i < s.z.length; i++) s.z[i] = 200 + 34 * Math.sin(2 * Math.PI * i / 100);
        grade();
        var drops = drops(s, at -> 109.9 - at / 15);
        assertEquals(10, drops.size());
        for (int k = 1; k < drops.size(); k++) {
            assertTrue(drops.get(k) - drops.get(k - 1) >= Riffle.above(34) - 1e-6, "drops at " + drops);
        }
    }

    /** As at 11645 / 20165, 56 wide: the still water below a join ends, and the next drops lay there together. */
    @Test void belowAJoinTheDropsDoNotPileUpWhereTheStillWaterEnds() {
        var main = stream(40, 200, 4, 0, 150, 40, 104.9, 99.9, RiverTypes.POOL_RIFFLE);
        int pin = 40;
        double level = main.water[pin];
        var side = stream(200, 20, 0, 4, 45, 10, level + 4, level, RiverTypes.POOL_RIFFLE);
        side.receivingStream = 0;
        side.joinStation = pin;
        side.joinWater = level;
        net.reaches.getLast().oceanMouth = false;
        grade();
        assertEquals(level, main.water[side.joinStation]);
        double join = main.x[side.joinStation], last = join;
        int below = 0;
        for (int i = side.joinStation + 1; i <= main.mouthVertex; i++) {
            assertTrue(main.water[i] <= main.water[i - 1]);
            if ((int) main.water[i] == (int) main.water[i - 1]) continue;
            assertEquals(1, (int) main.water[i - 1] - (int) main.water[i]);
            if (below++ > 0) assertTrue(main.x[i - 1] - last >= Riffle.above(40) - 1e-6, "drops at " + last + " and " + main.x[i - 1] + ", join at " + join);
            last = main.x[i - 1];
        }
        assertEquals((int) level - 99, below);
    }

    /** As at 29774 / 28068, 62 wide: many levels in forty blocks are a rapid, however wide the river is. */
    @Test void aShortSteepPlaceOnAWideRiverIsARapidWhereTheCourseHasIt() {
        for (int levels : new int[]{2, 5, 8}) {
            net.streams.clear();
            net.reaches.clear();
            var s = stream(40, 200, 4, 0, 150, 62, 110.9, 100, RiverTypes.POOL_RIFFLE);
            java.util.function.DoubleUnaryOperator course = at -> 110.9 - levels * Math.clamp((at - 110) / 10, 0, 1) - 0.8 * at / 150;
            for (int i = 0; i <= s.mouthVertex; i++) {
                s.water[i] = course.applyAsDouble(i);
                s.bed[i] = s.water[i] - 2;
            }
            grade();
            var drops = drops(s, course);
            assertEquals(levels, drops.size());
            long there = drops.stream().filter(at -> at > 430).count();
            assertTrue(levels == 2 ? there == 1 : there >= levels - 2, levels + " levels: drops at " + drops);
            for (int k = 1; k < drops.size() && drops.get(k) <= 430; k++) {
                assertTrue(drops.get(k) - drops.get(k - 1) >= Riffle.above(62) - 1e-6, levels + " levels: drops at " + drops);
            }
        }
    }

    /** A river from a lake to the sea. Its bed is cut a block under the ground from the first point below the lake on. */
    private ChannelNetwork.Stream outlet(int z, int width, double lake) {
        var s = stream(40, z, 4, 0, 150, width, lake, lake - 1.4, RiverTypes.POOL_RIFFLE);
        net.reaches.getLast().fromLake = 0;
        for (int i = 1; i <= s.mouthVertex; i++) {
            s.water[i] = lake - 1 - 0.4 * i / 150;
            s.bed[i] = s.water[i] - 2;
        }
        return s;
    }

    private void join(ChannelNetwork.Stream side, int receiver, int station) {
        side.receivingStream = receiver;
        side.joinStation = station;
        side.joinWater = side.water[side.mouthVertex] = net.streams.get(receiver).water[station];
        net.reaches.getLast().oceanMouth = false;
    }

    /** Blocks along the river over which it stands at the level of its lake. */
    private static double held(ChannelNetwork.Stream s) {
        double[] arc = ChannelNetwork.arc(ChannelNetwork.profile(s));
        int i = 0;
        while (s.water[i + 1] == s.water[0]) i++;
        for (int q = 1; q <= s.mouthVertex; q++) {
            assertTrue(s.water[q] <= s.water[q - 1], "never rising");
            assertEquals(2, s.water[q] - s.bed[q], 1e-9, "the bed goes with the water");
        }
        return arc[i];
    }

    /** The same for a gentle river. Behind that it has to be lower by one level. */
    private static double pool(ChannelNetwork.Stream s) {
        double[] arc = ChannelNetwork.arc(ChannelNetwork.profile(s));
        double end = held(s);
        for (int q = 1; q <= s.mouthVertex && arc[q] < end + 20; q++) {
            if (arc[q] > end + 4) assertEquals(Math.floor(s.water[0]) - 1, Math.floor(s.water[q]), "at " + arc[q]);
        }
        return end;
    }

    /** As at 29016 / 22536 of X 42: the lake at 100.15, the river at 99.15 right behind it, and the plain on both sides at 100.3. */
    @Test void aRiverKeepsTheLevelOfItsLakeDownToItsFirstShallow() {
        Arrays.fill(ground.z, 100.3F);
        for (int width : new int[]{8, 24, 50}) {
            net.streams.clear();
            net.reaches.clear();
            var s = outlet(200, width, LAKE);
            grade();
            double room = Riffle.above(width);
            assertEquals(room, pool(s), 4 + 1e-6, width + " wide");
            var drops = drops(s, at -> at * 4 < room + 4 ? LAKE : 99.2 - 0.4 * at / 150);
            assertEquals(2, drops.size());
            assertTrue(drops.get(1) - drops.get(0) >= room - 1e-6, "drops at " + drops);
            assertEquals(LAKE - 1.4, s.water[s.mouthVertex], 1e-9);
        }
    }

    @Test void theFirstDropBelowALakeTakesTheCrossingBesideItsPlace() {
        Arrays.fill(ground.z, 100.3F);
        var s = outlet(200, 34, LAKE);
        // A bend every forty-four blocks. The crossing lies half a width below the turn, the room ends at 54.
        for (int i = 0; i < s.z.length; i++) s.z[i] = 200 + 5 * Math.sin(2 * Math.PI * i / 22);
        grade();
        double[] arc = ChannelNetwork.arc(ChannelNetwork.profile(s));
        var crossings = RiverCrossings.of(i -> s.x[i], i -> s.z[i], i -> s.width[i], i -> arc[i], s.mouthVertex);
        double at = pool(s), nearest = Double.POSITIVE_INFINITY;
        for (int c = 0; c < crossings.count(); c++) nearest = Math.min(nearest, Math.abs(crossings.at(c) - at));
        assertTrue(nearest <= 5, "first drop at " + at + ", " + nearest + " from a crossing");
        assertEquals(Riffle.above(34), at, 17 + 4);
    }

    /** The ground on one side falls away thirty-six blocks below the lake, ten blocks from the water. */
    @Test void theLakeGoesNoFartherDownItsRiverThanTheGroundBesideCarriesIt() {
        Arrays.fill(ground.z, 100.3F);
        for (int row = 58; row < grid.height; row++) Arrays.fill(ground.z, row * grid.width + 19, (row + 1) * grid.width, 99.4F);
        var s = outlet(200, 40, LAKE);
        grade();
        double at = pool(s);
        assertTrue(at > 20 && at <= 36, "first drop at " + at);

        // Nowhere on the way is the ground as high as the lake: the river keeps its own course.
        net.streams.clear();
        net.reaches.clear();
        Arrays.fill(ground.z, 99.9F);
        var low = outlet(200, 40, LAKE);
        grade();
        assertTrue(pool(low) <= 4);
    }

    /** No water comes down a dry river, so its lake has nothing to go on with. */
    @Test void steepOutletsBrooksAndDryRiversFallWhereTheirCourseDoes() {
        Arrays.fill(ground.z, 180);
        var steep = ledge(100, 40);
        var brook = outlet(200, 6, LAKE);
        var dry = dry(300, 40);
        grade();
        assertTrue(steep.water[2] < 100);
        assertTrue(brook.water[2] < 100);
        assertTrue(dry.water[2] < 100, "a dry river at the level of its lake");
    }

    private ChannelNetwork.Stream ledge(int z, int width) {
        var s = outlet(z, width, LAKE);
        for (int i = 20; i <= s.mouthVertex; i++) s.bed[i] = (s.water[i] -= 1) - 2;
        return s;
    }

    private ChannelNetwork.Stream dry(int z, int width) {
        var s = outlet(z, width, LAKE);
        byte[] desert = new byte[s.x.length];
        Arrays.fill(desert, (byte) RiverTypes.WADI);
        s.kinds = new RiverKinds(s.param, ChannelNetwork.arc(ChannelNetwork.profile(s)), s.width, desert, new byte[desert.length], desert);
        return s;
    }

    /** A river cannot be lower than a lake that stands in it, whatever its kind and wherever its course falls. */
    @Test void everyRiverFallsBehindTheShoreOfItsLake() {
        Arrays.fill(ground.z, 100.3F);
        // The reader takes the lake away over this many blocks beside a lower river, so the fall keeps clear of it by as much.
        for (int strip : new int[]{0, 4}) {
            read.lakeStrip = strip;
            ground.beginCourses(null, read);
            net.streams.clear();
            net.reaches.clear();
            shore = 72;
            var rivers = java.util.List.of(ledge(60, 30), outlet(160, 6, LAKE), dry(260, 30));
            grade();
            for (var s : rivers) clearOf(shore, strip, held(s));

            // A lake that reaches farther than the room of a riffle keeps its level there as well.
            net.streams.clear();
            net.reaches.clear();
            shore = 140;
            var s = outlet(200, 24, LAKE);
            grade();
            clearOf(shore, strip, pool(s));
        }
    }

    /** The fall begins at the first station that lies clear of the shore. */
    private static void clearOf(double shore, double strip, double held) {
        double clear = held - (shore - 40) - Math.max(CourseRules.BANK_BLOCKS, strip);
        assertTrue(clear >= 0 && clear < 4, "first drop at " + held + ", " + strip + " blocks of strip");
    }

    /** As at 30108 / 13068: by its lattice the lake ends right behind its own node, but it spills over the first node of its river. */
    @Test void aLakeIsLevelAsFarAsItsSill() {
        Arrays.fill(ground.z, 100.3F);
        var s = ledge(200, 12);
        for (int i = 0; i < s.param.length; i++) s.param[i] = i < 4 ? i / 4.0 - 1 : i - 4;
        grade();
        assertEquals(16, held(s), 1e-6);
    }

    /** As at 29184 / 12696: the way to the next lake is so short that the level of its mouth has reached the first point, and that its
     * first node lies at the shore of the other lake. It falls behind its own one, not out in the lower water. */
    @Test void aShortRiverBeginsAtTheLevelOfItsOwnLake() {
        Arrays.fill(ground.z, 100.3F);
        shore = 48;
        var s = stream(40, 200, 4, 0, 7, 6, 98.1, 98.1, RiverTypes.POOL_RIFFLE);
        for (int i = 0; i < s.param.length; i++) s.param[i] = i < 6 ? i / 6.0 - 1 : i - 6;
        net.reaches.getLast().fromLake = 0;
        net.reaches.getLast().oceanMouth = false;
        net.reaches.getLast().lakeMouth = true;
        grade();
        assertEquals(LAKE, s.water[0]);
        clearOf(shore, 0, held(s));
        assertEquals(98.1, s.water[s.mouthVertex]);
    }

    /** From 56 on the ground on one side lies four blocks under the lake, which still stands on the other. */
    @Test void aLedgeFallsBeforeTheShoreWhereTheGroundOnOneSideIsLow() {
        Arrays.fill(ground.z, 100.3F);
        for (int row = 52; row < grid.height; row++) Arrays.fill(ground.z, row * grid.width + 14, (row + 1) * grid.width, 96);
        shore = 74;
        beside = 195;
        var s = ledge(200, 12);
        grade();
        double at = held(s);
        assertTrue(at >= 8 && at < 16, "first drop at " + at);
    }

    /** A brook from the hill, one from the same lake, and a brook of the first one. All come in where the lake goes on down its river. */
    @Test void whatComesInWhereTheLakeStandsInItsRiverRisesWithIt() {
        Arrays.fill(ground.z, 100.3F);
        var main = outlet(200, 40, LAKE);
        var hill = stream(72, 20, 0, 4, 45, 10, 104, 99.2, RiverTypes.POOL_RIFFLE);
        for (int i = 0; i <= 45; i++) hill.bed[i] = (hill.water[i] = Math.max(99.3, 104 - 0.2 * i)) - 2;
        join(hill, 0, 8);
        var lake = stream(56, 260, 0, -4, 15, 10, LAKE, 99.2, RiverTypes.POOL_RIFFLE);
        net.reaches.getLast().fromLake = 0;
        for (int i = 1; i <= 15; i++) lake.bed[i] = (lake.water[i] = 99.2) - 2;
        join(lake, 0, 4);
        var second = stream(12, 160, 4, 0, 15, 8, 102, 99.3, RiverTypes.POOL_RIFFLE);
        join(second, 1, 35);
        grade();
        assertEquals(60, pool(main), 4 + 1e-6);
        for (var side : java.util.List.of(hill, lake)) assertEquals(LAKE, main.water[side.joinStation]);
        assertEquals(LAKE, hill.water[second.joinStation]);
        for (var side : java.util.List.of(hill, lake, second)) {
            assertEquals(LAKE, side.water[side.mouthVertex]);
            assertEquals(LAKE, side.joinWater);
            for (int i = 1; i <= side.mouthVertex; i++) assertTrue(side.water[i] <= side.water[i - 1]);
        }
        for (double y : lake.water) assertEquals(LAKE, y, "the way from the lake into its own river is level");
        assertEquals(104, hill.water[0]);
    }

    /** The ground beside the brook lies lower than the lake, so its mouth cannot rise and the river falls before it. */
    @Test void theLakeEndsBeforeABrookThatCannotRise() {
        Arrays.fill(ground.z, 100.3F);
        for (int row = 0; row < 35; row++) Arrays.fill(ground.z, row * grid.width, (row + 1) * grid.width, 99.6F);
        var main = outlet(200, 16, LAKE);
        var side = stream(88, 20, 0, 4, 45, 10, 99.3, 99.2, RiverTypes.POOL_RIFFLE);
        side.water[0] = 101;
        join(side, 0, 12);
        double level = main.water[12];
        grade();
        assertEquals(level, main.water[side.joinStation]);
        assertEquals(level, side.water[side.mouthVertex]);
        double at = pool(main);
        assertTrue(at > 4 && at <= 48 - 2 * 16 + 4, "first drop at " + at);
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
