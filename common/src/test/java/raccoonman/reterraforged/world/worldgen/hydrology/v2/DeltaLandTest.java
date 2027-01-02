package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DeltaLandTest {
    private record Site(StoredForm form, DeltaSea sea) {}

    private static Site coast() {
        int n = GateFixtures.FLAT_N, count = n * n;
        float[] base = new float[count], driver = new float[count];
        byte[] kind = new byte[count], own = new byte[count], flags = new byte[count];
        Arrays.fill(driver, 1);
        Arrays.fill(own, (byte) 1);
        for (int i = 0; i < count; i++) {
            boolean land = i % n < 48;
            base[i] = land ? 41 : 36;
            kind[i] = land ? HydrologyInput.LAND : HydrologyInput.OCEAN;
            flags[i] = (byte) (StoredForm.OWNED | (land ? 0 : StoredForm.OCEAN));
        }
        var read = new ReadParameters();
        var in = new HydrologyInput(0, 0, 8, n, n, 40, base, kind, own, driver, driver,
            ErosionParameters.builder().build(), new ChannelNetwork.Parameters(), read, SolveControl.NONE);
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, n, n, 40, read);
        var tiles = StoredForm.buildTiles(h, new float[count], base, flags, new short[count], new byte[count]);
        var blank = GateFixtures.flatForm(0, null, 0, 0);
        var parent = GateFixtures.drawnVectors(blank, new GateFixtures.Drawn().at(368, 512, 40, 32).at(512, 512, 40, 32));
        var form = new StoredForm(h, tiles, parent);
        var mouth = new DeltaMouths.Mouth(0, 512, 512, 32, 3, 75000, 180);
        var sea = new DeltaSea(in, new DeltaMouths(in, form), mouth);
        sea.measure(new DeltaColumns.Builder(), 448, 512, 160);
        return new Site(form, sea);
    }

    @Test void aNarrowPlaceOfAnArmOpensToItsOldWidth() {
        // Four columns of core water. A cove on just one shore made it wider.
        var arms = new DeltaArms(coast().sea, new double[]{448, 544}, new double[]{512, 512}, 0, 4, 2, 180, 1, 7).grow().arms();
        var path = new DeltaFairway(512, 512, 13, arms);
        var columns = new DeltaColumns.Builder();
        byte[] old = new byte[96 * 16], now = new byte[old.length];
        short ground = DeltaColumns.encode(DeltaColumns.LAND, .25);
        for (int x = 0; x < 96; x++) for (int z = 0; z < 16; z++) {
            int i = z * 96 + x;
            if (z >= 6 && z < 13) old[i] = 1;
            if (z >= 6 && z < ((x >= 43 && x <= 47) ? 10 : 12)) now[i] = 1;
            columns.put(448 + x, 504 + z, now[i] == 0 ? ground : DeltaColumns.encode(DeltaColumns.ARM, -1), 4);
        }
        columns.from(512, 512);
        path.measure(448, 504, 96, old, now, bytes -> {});
        assertEquals(ground, columns.at(493, 514));
        path.open(columns);
        for (int x = 491; x <= 495; x++) {
            assertEquals(DeltaColumns.ARM, DeltaColumns.kind(columns.at(x, 514)));
            assertEquals(DeltaColumns.ARM, DeltaColumns.kind(columns.at(x, 515)));
            assertEquals(ground, columns.at(x, 516));
            assertEquals(ground, columns.at(x, 509));
        }
        assertEquals(ground, columns.at(480, 516));
    }

    /** The arms of a river of this width before a wide open coast. */
    private static List<DeltaArms.Arm> winding(double width, int divisions, long seed) {
        var sea = coast().sea;
        var grown = new DeltaArms(sea, new double[]{448, 544}, new double[]{512, 512}, 0, width, 2, 280, divisions, seed).grow();
        DeltaBends.lay(sea, grown);
        return grown.arms();
    }

    /** From one side to the other in five to seven widths, as its river does, however narrow it is. */
    @Test void anArmTurnsAsOftenAsItsRiver() {
        for (double width : new double[]{4, 6, 9}) {
            double widths = 0;
            int turns = 0;
            for (int seed = 1; seed <= 8; seed++) {
                for (var arm : winding(width, 1, seed)) {
                    int last = 0, side = 0;
                    // It leaves the river and runs out into the sea along its course, within a third of a bend.
                    int ends = (int) Math.ceil(2.5 * arm.width / DeltaArms.STEP);
                    for (int q = arm.own + ends; q + ends < arm.points; q++) {
                        double bend = arm.width * ChannelNetwork.menger(arm.x, arm.z, q - 1, q, q + 1);
                        if (Math.abs(bend) < 0.02 || Math.signum(bend) == side) continue;
                        if (side != 0) {
                            // The first change of side only begins a length.
                            if (last != 0) {
                                turns++;
                                widths += (q - last) * DeltaArms.STEP / arm.width;
                            }
                            last = q;
                        }
                        side = (int) Math.signum(bend);
                    }
                }
            }
            assertTrue(turns >= 12, "a river " + width + " wide has so many whole bends in its arms: " + turns);
            assertEquals(6, widths / turns, 1, "widths from turn to turn in the arms of a river " + width + " wide");
        }
    }

    /** Water that has to turn within less than one and a half of its widths cuts the corner off. No arm has one, at a fork neither. */
    @Test void noArmHasASharpCorner() {
        for (double width : new double[]{4, 6, 9, 12}) {
            for (int seed = 1; seed <= 8; seed++) {
                for (var arm : winding(width, width < 9 ? 1 : 2, seed)) {
                    for (int q = arm.own + 1; q + 1 < arm.points; q++) {
                        double radius = 1 / Math.abs(ChannelNetwork.menger(arm.x, arm.z, q - 1, q, q + 1));
                        assertTrue(radius >= 1.5 * arm.width, "arm " + arm.key + ", " + arm.width + " wide, seed " + seed + ", radius at " + q
                            + " of " + arm.points + ": " + radius);
                    }
                }
            }
        }
    }

    /** Behind a fork both arms go on in the bend that the river has there, each turned by its share of the 72 degrees between them. */
    @Test void aBendGoesOnThroughAFork() {
        int forks = 0;
        double bent = 0;
        for (double width : new double[]{9, 12}) {
            for (int seed = 1; seed <= 8; seed++) {
                for (var arm : winding(width, 2, seed)) {
                    var from = arm.parent;
                    // Up to the first fork it is the river's own line.
                    if (from == null || from.parent == null) continue;
                    int end = from.points - 1;
                    double before = StrictMath.atan2(from.z[end] - from.z[end - 1], from.x[end] - from.x[end - 1]);
                    double after = StrictMath.atan2(arm.z[1] - arm.z[0], arm.x[1] - arm.x[0]);
                    double turn = Math.toDegrees(Math.abs(DeltaArms.turn(after - before)));
                    // Half a step before the fork and half a step behind it the line may have turned as sharply as anywhere.
                    double step = Math.toDegrees(DeltaArms.STEP / (1.5 * arm.width));
                    assertEquals(72 * (1 - arm.share / from.share), turn, step, "arm " + arm.key + " of a river " + width + " wide, seed " + seed);
                    double course = StrictMath.atan2(from.z[end] - from.z[from.own], from.x[end] - from.x[from.own]);
                    bent += Math.toDegrees(Math.abs(DeltaArms.turn(before - course)));
                    forks++;
                }
            }
        }
        assertTrue(bent / forks > 8, "degrees by which a river has turned at a fork, on the average: " + bent / forks);
    }

    /** One row across an arm in its new land: how it bends just above, and the water from its left to its right bank in half blocks. */
    private record Section(double width, double bend, double[] depth) {
        double deepest() { return Arrays.stream(depth).max().orElse(0); }

        double wide() { return Arrays.stream(depth).filter(d -> d > 0).count() / 2.0; }

        /** Where most of the water lies, blocks to the right of the middle. */
        double middle() {
            double sum = 0, all = 0;
            for (int i = 0; i < depth.length; i++) {
                sum += depth[i] * (i - depth.length / 2) / 2.0;
                all += depth[i];
            }
            return sum / all;
        }
    }

    private static List<List<Section>> sections() { return sections(12, 4, 75000); }

    /** Every four blocks along the arms of deltas that a river lays before an open coast, two widths off the forks. */
    private static List<List<Section>> sections(double width, double deep, double volume) {
        var site = coast();
        var arms = new java.util.ArrayList<List<Section>>();
        try (var reader = FluvialReader.forVerification(site.form)) {
            var end = new DeltaLines.Line(DeltaLines.Kind.RIVER, null, new double[]{368, 512}, new double[]{512, 512}, width / 2, deep);
            for (int seed = 1; seed <= 6; seed++) {
                var today = new DeltaToday(site.sea, reader, 40, new Q4PlacementGate.RillIndex(List.of()), new DeltaColumns.Builder(), end,
                    new double[]{width / 2, width / 2}, seed);
                var grown = new DeltaArms(site.sea, new double[]{448, 544}, new double[]{512, 512}, 0, width, deep, 280, 1, seed).grow();
                DeltaBends.lay(site.sea, grown);
                var lines = new DeltaLines(new double[]{368, 448}, new double[]{512, 512}, width, deep, grown.arms());
                var land = new DeltaLand(new DeltaSquares.Planes(), new DeltaSquares.Floor(site.sea, today, 40), today, lines, grown.arms(),
                    280, volume, site.form.vectors, 0, 0, 80);
                assertTrue(land.plan() > 0);
                var laid = land.lay();
                assertEquals(DeltaLand.Failure.NONE, laid.failure());
                for (var arm : grown.arms()) {
                    if (arm.parent == null) continue;
                    var rows = new java.util.ArrayList<Section>();
                    int free = (int) Math.ceil(2 * arm.width / DeltaArms.STEP) + 3;
                    for (int q = free; q < arm.points * 3 / 4; q++) {
                        double dx = arm.x[q + 1] - arm.x[q - 1], dz = arm.z[q + 1] - arm.z[q - 1], length = Math.hypot(dx, dz);
                        int n = 2 * (int) Math.ceil(arm.width / 2 + 5);
                        double[] depth = new double[2 * n + 1];
                        for (int side = -1; side <= 1; side += 2) {
                            for (int i = side < 0 ? 0 : 1; i <= n; i++) {
                                double s = side * i / 2.0;
                                short column = laid.columns().at((int) Math.floor(arm.x[q] - s * dz / length), (int) Math.floor(arm.z[q] + s * dx / length));
                                if (DeltaColumns.kind(column) != DeltaColumns.ARM) break;
                                depth[n + side * i] = -DeltaColumns.aboveSea(column);
                            }
                        }
                        // The current carries a turn on over about a width, in every river.
                        int turn = q - (int) Math.round(arm.width / DeltaArms.STEP);
                        rows.add(new Section(arm.width, arm.width * ChannelNetwork.menger(arm.x, arm.z, turn - 2, turn, turn + 2), depth));
                    }
                    arms.add(rows);
                }
            }
        }
        return arms;
    }

    /** The current of a bend digs at its outside. Where one bend passes into the next the water spreads over a shallow. */
    @Test void theDeepWaterOfAnArmLiesAtTheOutsideOfItsBends() {
        int bends = 0, outside = 0, straight = 0;
        double pools = 0, shallows = 0;
        for (var arm : sections()) {
            for (var row : arm) {
                if (Math.abs(row.bend) > 0.2) {
                    bends++;
                    if (row.middle() * row.bend < 0) outside++;
                    pools += row.deepest();
                } else if (Math.abs(row.bend) < 0.05) {
                    straight++;
                    shallows += row.deepest();
                }
            }
        }
        assertTrue(bends > 30 && straight > 10, bends + " rows in bends, " + straight + " between them");
        assertTrue(outside > 0.85 * bends, outside + " of " + bends + " rows in bends have their deep water outside");
        assertTrue(pools / bends > shallows / straight + 0.5, "in bends " + pools / bends + " deep, between them " + shallows / straight);
    }

    /** The deep water of a pool runs out in a tongue beside one bank. It does not end square across the whole bed. */
    @Test void aPoolOfAnArmRunsOutInATongue() {
        int ends = 0;
        double share = 0;
        for (var arm : sections(24, 6, 90000)) {
            for (int depth = 3; depth <= 5; depth++) {
                int least = depth;
                double before = Double.NaN;
                for (var row : arm) {
                    double wide = Arrays.stream(row.depth).filter(d -> d >= least).count() / 2.0;
                    if (before * wide == 0 && before + wide > 0) {
                        ends++;
                        share += (before + wide) / row.width;
                    }
                    before = wide;
                }
            }
        }
        assertTrue(ends > 30, ends + " ends");
        assertTrue(share / ends < 0.35, "within four blocks of its end the deep water still takes " + share / ends + " of the bed, " + ends + " ends");
    }

    /** Held back by the sea an arm does not work on its banks. */
    @Test void anArmIsAsWideAsItsWaterAllAlong() {
        double most = 0;
        for (var arm : sections()) for (var row : arm) most = Math.max(most, Math.abs(row.wide() - row.width));
        assertTrue(most <= 1.5, "an arm differs from its width by " + most);
    }

    @Test void anArmStopsAtTheFirstRowOwnedByAnotherMouth() {
        var arms = new DeltaArms(coast().sea, new double[]{448, 544}, new double[]{509, 509}, 0, 4, 2, 180, 1, 7).grow().arms();
        var path = new DeltaFairway(512, 512, 13, arms);
        var columns = new DeltaColumns.Builder();
        byte[] old = new byte[96 * 24], now = new byte[old.length];
        short ground = DeltaColumns.encode(DeltaColumns.LAND, .25);
        for (int x = 0; x < 96; x++) for (int z = 11; z <= 17; z++) {
            old[z * 96 + x] = 1;
            if (z < 15) now[z * 96 + x] = 1;
            columns.put(448 + x, 496 + z, z < 15 ? DeltaColumns.encode(DeltaColumns.ARM, -1) : ground, 4);
        }
        columns.from(512, 512);
        path.measure(448, 496, 96, old, now, bytes -> {});
        var later = new DeltaColumns.Builder();
        later.put(488, 502, ground, 0);
        columns.lay(later.from(480, 496));
        path.open(columns);
        // The new mouth took the cell containing row 15. Row 16 still belongs to this arm.
        assertEquals(ground, columns.at(493, 511));
        assertEquals(ground, columns.at(493, 512));
        assertEquals(DeltaColumns.ARM, DeltaColumns.kind(columns.at(496, 512)));
    }

    private static double farCoast(double swing, double z) { return 480 + swing * Math.sin(2 * Math.PI * z / 64); }

    /** A river of 24 from the west into a sea with a coast across it that swings so far. Every node that lies on it sees the same line. */
    private static Site strait(double swing) {
        return strait(swing, 0);
    }

    private static Site strait(double swing, float cut) {
        return strait(swing, cut, false);
    }

    private static Site strait(double swing, float cut, boolean spit) {
        class Ground implements RiverDeltas.ParallelSeaFloor, RiverDeltas.ShoreColumns {
            @Override public float height(int x, int z) {
                if (spit) return (float) Math.max(Math.clamp(40 + .25 * (160 - x), 23, 45), 44 - 21.0 * Math.abs(x - 416) / 32);
                return (float) (40 + Math.clamp(Math.max(0.25 * (x - farCoast(swing, z)), 0.25 * (160 - x)), -5, 5));
            }
            @Override public float seaHeight(int x, int z) { return height(x, z); }
            @Override public RiverDeltas.ShoreColumns pointSampler() { return this; }
            @Override public void heights(int[] x, int[] z, int count, float[] heights) {
                for (int i = 0; i < count; i++) heights[i] = height(x[i], z[i]);
            }
            @Override public void seaHeights(int[] x, int[] z, int count, float[] heights) { heights(x, z, count, heights); }
        }
        var ground = new Ground();
        int n = 40, step = 32, count = n * n;
        float[] base = new float[count], driver = new float[count];
        byte[] kind = new byte[count], own = new byte[count], flags = new byte[count];
        Arrays.fill(driver, 1);
        Arrays.fill(own, (byte) 1);
        for (int i = 0; i < count; i++) {
            base[i] = ground.height(i % n * step, i / n * step);
            boolean land = base[i] >= 40;
            kind[i] = land ? HydrologyInput.LAND : HydrologyInput.OCEAN;
            flags[i] = (byte) (StoredForm.OWNED | (land ? 0 : StoredForm.OCEAN));
        }
        float[] solved = base.clone(), change = new float[count];
        for (int i = 0; i < count; i++) {
            if (spit) {
                if (i % n * step == 416) {
                    solved[i] -= cut;
                    change[i] = -cut;
                }
                continue;
            }
            if (i % n * step < 480) continue;
            base[i] += cut;
            change[i] = -cut;
        }
        var read = new ReadParameters();
        var in = new HydrologyInput(0, 0, step, n, n, 40, base, kind, own, driver, driver, ErosionParameters.builder().build(),
            new ChannelNetwork.Parameters(), read, SolveControl.NONE).withBlockBase(new TerraceDrainage.BlockBase(0, 0, ground));
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, step, n, n, 40, read);
        var tiles = StoredForm.buildTiles(h, change, solved, flags, new short[count], new byte[count]);
        var form = new StoredForm(h, tiles, GateFixtures.drawnVectors(GateFixtures.flatForm(0, null, 0, 0),
            new GateFixtures.Drawn().at(40, 640, 40, 24).at(160, 640, 40, 24)));
        var sea = new DeltaSea(in, new DeltaMouths(in, form), new DeltaMouths.Mouth(0, 160, 640, 24, 3, 75000, 240));
        sea.measure(new DeltaColumns.Builder(), 130, 640, 160);
        return new Site(form, sea);
    }

    @Test void aFacingSpitCanConsistEntirelyOfCorrectedLand() {
        var site = strait(0, 3, true);
        try (var reader = FluvialReader.forVerification(site.form)) {
            var sample = new BlockSample();
            reader.sampleForPlacement(414, 642, 42.6875, sample);
            assertTrue(Double.isNaN(sample.water));
            assertEquals(-DeltaMouths.STRAIT, site.sea.room(406, 642), "last sea square before the spit");
        }
    }

    @Test void theStraitStartsWhereTheReaderKeepsCorrectedGroundDry() {
        var site = strait(0, 3);
        try (var reader = FluvialReader.forVerification(site.form)) {
            var sample = new BlockSample();
            reader.sampleForPlacement(478, 642, 39.5, sample);
            assertEquals(BlockSample.SEA, sample.landform);
            reader.sampleForPlacement(482, 642, 40.5, sample);
            assertTrue(Double.isNaN(sample.water));
            assertEquals(-DeltaMouths.STRAIT, site.sea.room(478, 642), "room at the last sea square");
        }
    }

    @Test void aStraitIsAsWideAsTheRealCoastLeavesIt() {
        var sea = strait(14).sea;
        for (int z = 560; z <= 720; z += 4) {
            int x = 300;
            while (x < 540 && sea.room(x, z) > 0) x++;
            double away = Double.POSITIVE_INFINITY;
            for (double s = z - 80; s <= z + 80; s += 0.5) away = Math.min(away, Math.hypot(farCoast(14, s) - x, s - z));
            assertEquals(DeltaMouths.STRAIT, away, 1.5 * DeltaSea.SQUARE, "strait at " + x + "/" + z);
        }
    }

    /** New land that reaches across to the strait has the same uneven front there as before the open sea, and not a copy of the coast. */
    @Test void theFrontOnAStraitIsNoCopyOfTheCoastAcrossIt() {
        var site = strait(0);
        try (var reader = FluvialReader.forVerification(site.form)) {
            var end = new DeltaLines.Line(DeltaLines.Kind.RIVER, null, new double[]{40, 160}, new double[]{640, 640}, 12, 3);
            int limit = 300, rows = 0, on = 0, least = 480;
            while (site.sea.room(limit, 640) > 0) limit++;
            for (int seed = 1; seed <= 6; seed++) {
                var today = new DeltaToday(site.sea, reader, 40, new Q4PlacementGate.RillIndex(List.of()), new DeltaColumns.Builder(), end, new double[]{12, 12}, seed);
                var arms = new DeltaArms(site.sea, new double[]{130, 170}, new double[]{640, 640}, 0, 24, 3, 300, 1, 7).grow().arms();
                var lines = new DeltaLines(new double[]{40, 130}, new double[]{640, 640}, 24, 3, arms);
                var land = new DeltaLand(new DeltaSquares.Planes(), new DeltaSquares.Floor(site.sea, today, 40), today, lines, arms, 300, 500000, null, 0, 0, 90);
                assertTrue(land.plan() > 0);
                var laid = land.lay();
                assertEquals(DeltaLand.Failure.NONE, laid.failure());
                for (int z = 580; z < 700; z++) {
                    int x = 480;
                    while (x > 200 && !dry(laid.columns().at(x, z))) x--;
                    // Rows that end far short of the strait say nothing about it.
                    if (x < limit - 24) continue;
                    rows++;
                    if (Math.abs(x + 1 - limit) <= 1) on++;
                    least = Math.min(least, 479 - x);
                }
            }
            assertTrue(rows > 300, "rows that reach the strait " + rows);
            assertTrue(4 * on < rows, on + " of " + rows + " rows end on one line");
            assertTrue(least >= DeltaMouths.STRAIT / 2, "strait of " + least);
        }
    }

    private static boolean dry(short column) { return DeltaColumns.kind(column) == DeltaColumns.LAND && DeltaColumns.aboveSea(column) >= 0; }

    @Test void aDryMouthFillMeetsTheLastStepAcrossACellBoundary() {
        var ground = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 200, 41, 10).at(143, 200, 41, 10)
            .at(144, 200, 40, 10).at(180, 200, 40, 10);
        var v = GateFixtures.drawnVectors(ground, line);
        var form = new StoredForm(ground.header, ground.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        var fill = new DeltaColumns.Builder();
        short land = DeltaColumns.encode(DeltaColumns.LAND, 17 * DeltaColumns.HEIGHT_QUANTUM);
        short arm = DeltaColumns.encode(DeltaColumns.ARM, -2);
        fill.put(144, 200, land, 0);
        fill.put(145, 200, land, 0);
        fill.put(144, 201, arm, 4);
        try (var reader = new FluvialReader(form)) {
            assertEquals(1, fill.sealBanks(reader));
        }
        assertEquals(land, fill.at(145, 200));
        assertEquals(arm, fill.at(144, 201));
        var out = new BlockSample();
        try (var reader = new FluvialReader(form.withDeltas(fill.build(), form.tiles))) {
            reader.sample(143, 200, 45, out);
            assertEquals(BlockSample.CHANNEL, out.landform);
            assertEquals(41, out.water);
            reader.sample(144, 200, 45, out);
            assertEquals(BlockSample.DELTA, out.landform);
            assertTrue(Double.isNaN(out.water));
            assertEquals(41, out.height);
            reader.sample(145, 200, 45, out);
            assertEquals(40 + 17 * DeltaColumns.HEIGHT_QUANTUM, out.height);
        }
    }

    @Test void aFoldedArmKeepsTheFirstNearestPointAcrossTheWholePiece() {
        double[] x = {-24, -10, -6, -2, 2, 6, 10, 10, 6, 2, -2, -6, -10, -24};
        double[] z = {-5, -5, -5, -5, -5, -5, -5, 5, 5, 5, 5, 5, 5, 5};
        var lines = new DeltaLines(x, z, 8, 2, java.util.List.of());
        var cell = lines.new Reach();
        var piece = lines.new Reach();
        cell.enter(0, 0, 10.7);
        piece.enter(0, 0, 10.7);
        piece.closer(new int[] {0}, 1, 0, 0, 2.84);
        for (int i = -2; i <= 2; i++) for (int j = -2; j <= 2; j++) {
            cell.at(0, i, j);
            piece.at(0, i, j);
            assertEquals(cell.distance[0], piece.distance[0]);
            assertEquals(cell.along[0], piece.along[0]);
        }
        piece.at(0, 0, 0);
        assertEquals(24, piece.along[0]);
    }

    @Test void aDistantRunDoesNotHideTheReturnOfAnArmAtTheEdgeOfACell() {
        double[] x = new double[25], z = new double[25];
        for (int i = 0; i <= 12; i++) {
            x[i] = x[24 - i] = 8 * i;
            z[24 - i] = 16;
        }
        var lines = new DeltaLines(x, z, 8, 2, java.util.List.of());
        var reach = lines.new Reach();
        reach.enter(0, 0, 10.7);
        reach.at(0, 0, 10);
        assertEquals(6, reach.distance[0]);
        assertEquals(lines.lines.getFirst().along[24], reach.along[0]);
    }

    private static final int SIDE = 64, MIDDLE = 32, RADIUS = 25;

    /** A bay in the east side of a round delta, nearly half as wide as the delta. */
    private static boolean bay(int x, int z) { return x > MIDDLE - 15 && Math.abs(z - MIDDLE) < 12; }

    private static double oneBody(boolean bay) {
        var land = new BitSet();
        for (int at = 0; at < SIDE * SIDE; at++) {
            int x = at % SIDE, z = at / SIDE;
            boolean disc = (x - MIDDLE) * (x - MIDDLE) + (z - MIDDLE) * (z - MIDDLE) <= RADIUS * RADIUS;
            if (disc && !(bay && bay(x, z))) land.set(at);
        }
        return DeltaLand.oneBody(SIDE, land, new BitSet(), new BitSet());
    }

    @Test void aWideBaySetsADeltaBackAndAFullDiscIsOneBody() {
        assertEquals(1.0, oneBody(false));
        double divided = oneBody(true);
        assertTrue(divided > 0 && divided < 0.9, () -> "a wide bay counts for nothing: " + divided);
    }
}
