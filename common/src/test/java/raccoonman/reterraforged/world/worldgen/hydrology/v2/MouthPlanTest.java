package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

import static org.junit.jupiter.api.Assertions.*;

class MouthPlanTest {
    private static final int SIDE = 48, STEP = 8, FIRST = -SIDE * STEP / 2;
    private static final int SEA = 63, COAST = -4;

    @Test void theTerminalStationKeepsTheProfileOnBothSidesOfItsDiameter() {
        var land = GateFixtures.flatForm(0, null, 0, 0);
        var line = GateFixtures.drawnVectors(land, new GateFixtures.Drawn().at(100, 400, 90, 52).to(300, 400, 90, 52, 10));
        Arrays.fill(line.depth, 6.6f);
        var table = RiverTable.neutral(line, 1);
        table.types.type()[0] = RiverTypes.MOUTH;
        Arrays.fill(table.reach, (byte) ColumnClass.PLACE_BED);
        Arrays.fill(table.barRight, 0, table.rows() - 1, (byte) 3);
        Arrays.fill(table.deepAt, 0, table.rows() - 1, (byte) -3);
        try (var reader = new FluvialReader(new StoredForm(land.header, land.tiles, line).withRiverTable(table))) {
            var sample = new BlockSample();
            for (int z = 375; z <= 425; z++) {
                int before = 0;
                for (int x = 298; x <= 302; x++) {
                    reader.sampleForPlacement(x, z, 93, sample);
                    assertEquals(90, sample.water);
                    int bed = (int) Math.floor(sample.bed);
                    if (x != 298) assertTrue(Math.abs(bed - before) <= 1, x + "," + z);
                    before = bed;
                }
            }
        }
    }

    /** A straight eastbound river crosses a level beach between nodes -8 and 0 and ends in shallow sea. */
    private record Shore(HydrologyInput in, StoredForm form, RiverDeltas.Rivers rivers) {
        StoredForm finished() {
            var columns = new DeltaColumns.Builder();
            var mouths = new DeltaMouths(in, form);
            var kept = new Q4PlacementGate.RillIndex(List.of());
            try (var reader = FluvialReader.forVerification(form); var workers = new RowParallel(1)) {
                MouthPlan.lay(in, form, reader, rivers, columns, mouths, kept, new BitSet(), workers);
                MouthFloor.finish(in, reader, columns, mouths, kept, null);
            }
            return form.withDeltas(columns.build(), form.tiles);
        }

        DeltaColumns lay(DeltaColumns.Builder deltas, BitSet built) {
            try (var reader = FluvialReader.forVerification(form); var workers = new RowParallel(1)) {
                MouthPlan.lay(in, form, reader, rivers, deltas, new DeltaMouths(in, form),
                    new Q4PlacementGate.RillIndex(List.of()), built, workers);
            }
            return deltas.build();
        }

        DeltaColumns lay() { return lay(new DeltaColumns.Builder(), new BitSet()); }
    }

    private static Shore shore(int width, int seed, int water, double slope, boolean ownSea) {
        return shore(width, seed, water, slope, ownSea, 0);
    }

    private static Shore shore(int width, int seed, int water, double slope, boolean ownSea, double tilt) {
        return shore(seed, water, ownSea, new Profile(width, slope, tilt, 1.5, 0));
    }

    private record Profile(int width, double slope, double tilt, double depth, double bend) {}

    private static Shore shore(int seed, float water, boolean ownSea, Profile... banks) {
        return shoreAt(SEA, seed, water, ownSea, banks);
    }

    private static Shore shoreAt(double sea, int seed, float water, boolean ownSea, Profile... banks) {
        return shoreAt(COAST, sea, seed, water, ownSea, banks);
    }

    private static Shore shoreAt(int coast, double sea, int seed, float water, boolean ownSea, Profile... banks) {
        return shoreAt(coast, sea, seed, water, ownSea, 0, banks);
    }

    private static Shore shoreAt(int coast, double sea, int seed, float water, boolean ownSea, int poolNodes, Profile... banks) {
        int mouths = banks.length, rows = SIDE * mouths, count = SIDE * rows;
        float[] height = new float[count], driver = new float[count];
        byte[] kind = new byte[count], owned = new byte[count], flags = new byte[count];
        Arrays.fill(driver, 1);
        for (int n = 0; n < count; n++) {
            Profile bank = banks[n / (SIDE * SIDE)];
            int x = FIRST + (n % SIDE) * STEP, z = FIRST + (n / SIDE % SIDE) * STEP;
            double inland = coast + bank.tilt * z + bank.bend * Math.max(0, Math.abs(z) - 48) - x;
            if (x > 48 - poolNodes * STEP && x <= 48 && Math.abs(z) <= STEP) inland = -STEP;
            height[n] = (float) (sea + Math.clamp(3 * inland / STEP, -bank.depth, 1.5) + bank.slope * Math.max(0, inland - STEP / 2));
            kind[n] = inland >= 0 ? HydrologyInput.LAND : HydrologyInput.OCEAN;
            if (inland >= 0 || ownSea) owned[n] = 1;
            flags[n] = (byte) ((owned[n] == 0 ? 0 : StoredForm.OWNED) | (inland >= 0 ? 0 : StoredForm.OCEAN));
        }
        var network = new ChannelNetwork.Parameters();
        network.seed = seed;
        var read = new ReadParameters();
        var input = new HydrologyInput(FIRST, FIRST, STEP, SIDE, rows, sea, height, kind, owned, driver, driver,
            ErosionParameters.builder().build(), network, read, SolveControl.NONE);
        var header = new StoredForm.Header(StoredForm.VERSION, FIRST, FIRST, STEP, SIDE, rows, sea, read);
        var tiles = StoredForm.buildTiles(header, new float[count], height, flags, new short[count], new byte[count]);
        int cells = SIDE * STEP / ChannelVectors.INDEX_CELL;
        int[] segments = new int[cells * cells * mouths], starts = new int[segments.length + 1];
        Arrays.setAll(starts, i -> i);
        Arrays.setAll(segments, i -> 2 * (i / (cells * cells)));
        int[] first = new int[mouths + 1], order = new int[mouths], receiving = new int[mouths], outlet = new int[mouths];
        byte[] end = new byte[mouths];
        float[] x = new float[2 * mouths], z = new float[x.length], level = new float[x.length];
        float[] depth = new float[x.length], span = new float[x.length];
        double[] widths = new double[mouths], depths = new double[mouths], discharge = new double[mouths];
        Arrays.fill(level, water);
        Arrays.fill(depth, 3);
        Arrays.fill(depths, 3);
        Arrays.fill(discharge, 1_000_000);
        Arrays.fill(order, 2);
        Arrays.fill(receiving, -1);
        Arrays.fill(end, ChannelVectors.END_OCEAN);
        for (int i = 0; i < mouths; i++) {
            int q = 2 * i;
            first[i + 1] = q + 2;
            x[q] = -144;
            x[q + 1] = 24;
            z[q] = z[q + 1] = i * SIDE * STEP;
            widths[i] = span[q] = span[q + 1] = banks[i].width;
            outlet[i] = (i * SIDE + SIDE / 2) * SIDE + SIDE / 2;
        }
        var vectors = ChannelVectors.of(first, x, z, level, depth, span, order, receiving, end,
            new float[0], new int[0], FIRST, FIRST, cells, cells * mouths, starts, segments);
        var rivers = new RiverDeltas.Rivers(outlet, discharge, new double[mouths], widths, depths);
        return new Shore(input, new StoredForm(header, tiles, vectors), rivers);
    }

    private static Shore inland() {
        return shoreAt(72, SEA, 3, SEA, true, new Profile(24, 0, 0, 6, 0));
    }

    private static DeltaColumns cut(Shore site, int threads, Q4PlacementGate.RillIndex kept, DeltaColumns.Builder cells) {
        try (var reader = FluvialReader.forVerification(site.form); var workers = new RowParallel(threads)) {
            var mouths = new DeltaMouths(site.in, site.form);
            MouthPlan.lay(site.in, site.form, reader, site.rivers, cells, mouths, kept, new BitSet(), workers);
            MouthFloor.finish(site.in, reader, cells, mouths, kept, null, workers);
            return cells.build();
        }
    }

    @Test void aLowShoreCarriesAContinuousThirdWidthChannelInEitherWorkerOrder() {
        var site = inland();
        var kept = new Q4PlacementGate.RillIndex(List.of());
        var one = cut(site, 1, kept, new DeltaColumns.Builder());
        var eight = cut(site, 8, kept, new DeltaColumns.Builder());
        assertNotNull(one);
        assertArrayEquals(one.columns(), eight.columns());
        assertArrayEquals(one.cells(), eight.cells());
        assertArrayEquals(one.widths(), eight.widths());
        var water = new BitSet();
        int stride = 128, river = 48 * stride + 24, sea = 48 * stride + 100;
        try (var reader = FluvialReader.forVerification(site.form.withDeltas(one, site.form.tiles))) {
            var sample = new BlockSample();
            for (int z = -48; z <= 48; z++) {
                for (int x = 0; x <= 100; x++) {
                    reader.sampleForPlacement(x, z, MouthPlan.base(site.in, x, z), sample);
                    if (Double.isFinite(sample.water)) water.set((z + 48) * stride + x);
                    if (x == 100 && z == 0) assertEquals(BlockSample.SEA, sample.landform);
                }
            }
        }
        assertTrue(water.get(river));
        var joined = new BitSet();
        var queue = new java.util.ArrayDeque<Integer>();
        queue.add(river);
        joined.set(river);
        int[] step = {-1, 1, -stride, stride};
        while (!queue.isEmpty()) {
            int here = queue.remove();
            for (int d : step) {
                int next = here + d;
                if (next < 0 || !water.get(next) || joined.get(next)) continue;
                joined.set(next);
                queue.add(next);
            }
        }
        assertTrue(joined.get(sea));
        for (int x = 37; x <= 72; x++) {
            int longest = 0, wet = 0;
            for (int z = -48; z <= 48; z++) {
                short code = one.at(x, z);
                wet = joined.get((z + 48) * stride + x) && DeltaColumns.kind(code) == DeltaColumns.ARM
                    && DeltaColumns.aboveSea(code) < 0 ? wet + 1 : 0;
                longest = Math.max(longest, wet);
            }
            assertTrue(longest >= 24 * site.in.network.mouthFlare / 3, "section " + x);
        }
    }

    @Test void aTidalPoolOnTheDirectPathNeitherDeflectsNorEndsTheCut() {
        var site = shoreAt(72, SEA, 3, SEA, true, 1, new Profile(24, 0, 0, 6, 0));
        var cells = new DeltaColumns.Builder();
        var ocean = DeltaMouths.openSea(site.in.nodeKind, SIDE, SIDE);
        try (var reader = FluvialReader.forVerification(site.form)) {
            var cut = new MouthCut(site.in, reader, new DeltaMouths(site.in, site.form),
                new Q4PlacementGate.RillIndex(List.of()), cells, 0, 43.2, ocean);
            assertTrue(cut.lay());
        }
        var passage = cells.build();
        assertNotEquals(0, passage.at(38, 0));
        assertEquals(0, passage.at(48, 0));
        assertNotEquals(0, passage.at(66, 0));
    }

    @Test void anEnclosedSeaCrossingTheSurveyRingIsNotAnOutlet() {
        var site = inland();
        for (int n = 0; n < site.in.nodeKind.length; n++) {
            int i = n % SIDE, j = n / SIDE;
            if (i == SIDE - 1 || j == 0 || j == SIDE - 1) {
                site.in.nodeKind[n] = HydrologyInput.LAND;
                site.in.baseElevation[n] = SEA + 12;
            }
        }
        var mouths = new DeltaMouths(site.in, site.form);
        try (var reader = FluvialReader.forVerification(site.form)) {
            var cells = new DeltaColumns.Builder();
            var ocean = DeltaMouths.openSea(site.in.nodeKind, SIDE, SIDE);
            var cut = new MouthCut(site.in, reader, mouths, new Q4PlacementGate.RillIndex(List.of()), cells, 0, 43.2, ocean);
            assertFalse(cut.lay());
            assertTrue(cells.isEmpty());
        }
    }

    private static void refused(Shore site, Q4PlacementGate.RillIndex kept) {
        var cells = new DeltaColumns.Builder();
        try (var reader = FluvialReader.forVerification(site.form)) {
            var cut = new MouthCut(site.in, reader, new DeltaMouths(site.in, site.form), kept, cells, 0,
                site.rivers.width()[0] * site.in.network.mouthFlare, DeltaMouths.openSea(site.in.nodeKind, SIDE, SIDE));
            assertFalse(cut.lay());
            assertTrue(cells.isEmpty());
        }
    }

    @Test void aCliffAcrossTheLowRouteStopsTheCut() {
        var site = inland();
        var input = site.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST,
            (x, z) -> x >= 48 && x <= 56 ? SEA + 18 : (float) MouthPlan.base(site.in, x, z)));
        refused(new Shore(input, site.form, site.rivers), new Q4PlacementGate.RillIndex(List.of()));
    }

    @Test void aRillOrARetainedLakeAcrossThePassageIsUntouched() {
        var barrier = new java.util.HashSet<Q4PlacementGate.Column>();
        for (int z = -160; z <= 160; z++) barrier.add(new Q4PlacementGate.Column(51, z));
        var point = barrier.iterator().next();
        for (boolean lake : new boolean[] { false, true }) {
            var admission = new Q4PlacementGate.Admission(1, 1, point, point, point, point, STEP, 1, 1, 1, 1, 0, SEA,
                lake ? java.util.Set.of() : barrier, null, lake ? barrier : java.util.Set.of(),
                java.util.Map.of(point, new Q4PlacementGate.ProtectedColumn(SEA - 1, SEA, BlockSample.CHANNEL)),
                java.util.Set.of(), 1);
            var kept = Q4PlacementGate.RillIndex.withLakes(List.of(admission), ignored -> {});
            refused(inland(), kept);
        }
    }

    @Test void aCutCannotCrossAnotherDeltasCells() {
        var cells = new DeltaColumns.Builder();
        for (int z = -160; z <= 160; z++) cells.put(51, z, DeltaColumns.encode(DeltaColumns.LAND, 1), 0);
        var result = inland().lay(cells.from(51, 0), new BitSet());
        assertEquals(DeltaColumns.LAND, DeltaColumns.kind(result.at(51, 0)));
        assertEquals(0, result.at(42, 0));
        assertEquals(0, result.at(65, 0));
    }

    @Test void aConnectedShoreKeepsEveryPlannedByteWhenTheSurveyCannotPass() {
        var shore = shoreAt(32, SEA, 3, SEA, true, new Profile(24, 0, 0, 6, 0));
        var ocean = DeltaMouths.openSea(shore.in.nodeKind, SIDE, SIDE);
        // Change only the survey span. The stored river and the shore window stay identical.
        assertTrue(MouthReach.open(shore.in, ocean, 24, 0, 24 * shore.in.network.mouthFlare));
        var plan = shore.lay();
        assertNotNull(plan);
        shore.in.network.mouthFlare = 1;
        assertFalse(MouthReach.open(shore.in, ocean, 24, 0, 24));
        var result = shore.lay();
        assertArrayEquals(plan.cells(), result.cells());
        assertArrayEquals(plan.columns(), result.columns());
        assertArrayEquals(plan.widths(), result.widths());
        assertArrayEquals(plan.mouths(), result.mouths());
        assertArrayEquals(plan.cellMouths(), result.cellMouths());
    }

    @Test void aDisconnectedShoreGetsTheCutAcrossTheDryGap() {
        var shore = inland();
        var result = shore.lay();
        assertNotNull(result);
        assertEquals(DeltaColumns.ARM, DeltaColumns.kind(result.at(54, 0)));
    }

    @Test void aShorePlanReachingOnlyAPondStillGetsTheCut() {
        // The pond at x=32..48 touches the river cap and crosses the window's seaward edge at x=43.
        var shore = shoreAt(72, SEA, 3, SEA, true, 3, new Profile(24, 0, 0, 6, 0));
        var ocean = DeltaMouths.openSea(shore.in.nodeKind, SIDE, SIDE);
        int pond = SIDE / 2 * SIDE + (40 - FIRST) / STEP;
        assertEquals(HydrologyInput.OCEAN, shore.in.nodeKind[pond]);
        assertFalse(ocean.get(pond));
        var result = shore.lay();
        assertNotNull(result);
        assertEquals(0, result.at(40, 0));
        assertEquals(DeltaColumns.ARM, DeltaColumns.kind(result.at(64, 0)));
    }

    @Test void aRefusedCutStillLaysTheShoreStrip() {
        var shore = shore(24, 2, SEA, 0, true);
        // An enclosing ridge beyond the ordinary strip leaves no seaward goal for the cut.
        for (int n = 0; n < shore.in.nodeKind.length; n++) {
            if (n % SIDE == SIDE - 1 || n / SIDE == 0 || n / SIDE == SIDE - 1) {
                shore.in.nodeKind[n] = HydrologyInput.LAND;
                shore.in.baseElevation[n] = SEA + 12;
            }
        }
        var result = shore.lay();
        assertNotNull(result);
        assertEquals(DeltaColumns.ARM, DeltaColumns.kind(result.at(-14, 17)));
    }

    @Test void aFunnelBesideADeltaPreservesItsWholeCellAndItsMouth() {
        var shore = shore(24, 2, SEA, 0, true);
        var deltas = new DeltaColumns.Builder();
        short original = DeltaColumns.encode(DeltaColumns.ARM, -2.5);
        deltas.put(-22, -22, original, 9);
        deltas.from(-117, 14);
        var result = shore.lay(deltas, new BitSet());
        assertNotNull(result);
        assertTrue(result.cellCount() > 1);
        int mouth = result.mouthAt(-22, -22);
        assertEquals(-117, result.mouths()[2 * mouth]);
        assertEquals(14, result.mouths()[2 * mouth + 1]);
        assertEquals(9.0, result.armWidth(-32, -32, -17, -17));
        for (int z = -32; z < -16; z++) {
            for (int x = -32; x < -16; x++) {
                assertEquals(x == -22 && z == -22 ? original : 0, result.at(x, z));
            }
        }
        assertEquals(DeltaColumns.ARM, DeltaColumns.kind(result.at(-14, 17)));
        assertEquals(COAST, result.mouths()[2 * result.mouthAt(-14, 17)]);
        int width = 0;
        for (int z = -48; z <= 48; z++) {
            if (Math.abs(z) < 12 || DeltaColumns.kind(result.at(-14, z)) == DeltaColumns.ARM) width++;
        }
        assertTrue(width >= 48 && width <= 72, "wet width " + width);
        assertTrue(result.cellCount() <= 1 + MouthPlan.maxCells(shore.rivers));
    }

    @Test void aFunnelOpensGraduallyOverTheLastSixWidths() {
        var result = shore(20, 2, SEA, 0, true).lay();
        assertNotNull(result);
        var banks = new BitSet();
        for (int x = COAST - 110; x <= COAST - 10; x++) {
            int z = 11;
            while (DeltaColumns.kind(result.at(x, z)) == DeltaColumns.ARM) z++;
            assertTrue(z > 11, "gap in the widening bank at " + x);
            banks.set(z);
        }
        assertTrue(banks.cardinality() >= 9, "outer edges of the widening bed " + banks);
        assertEquals(0, result.at(COAST - 140, 11));
    }

    @Test void theTwoBanksOpenAtDifferentTimesAndSwingBackToTheOriginalOutlet() {
        var shore = shore(24, 2, SEA, 0, true);
        var result = shore.lay();
        int early = COAST - 90;
        int right = 13, left = 13;
        while (DeltaColumns.kind(result.at(early, right)) == DeltaColumns.ARM) right++;
        while (DeltaColumns.kind(result.at(early, -left)) == DeltaColumns.ARM) left++;
        assertTrue(right >= left + 3, "right " + right + ", left " + left);
        assertEquals(0, result.at(early, 0));
        assertTrue(result.cellCount() <= MouthPlan.maxCells(shore.rivers));

        var trace = new MouthPlanTrace(shore.form.vectors, 0, 0, COAST, 0, 24, 140, 0.74, 1.10);
        int stride = 320, x0 = -208, z0 = -96;
        int[] queue = new int[stride * 192];
        trace.trace(x0, z0, stride, queue);
        for (int inland : new int[] {0, 40, 90, 140}) {
            int x = COAST - inland;
            int entry = queue[(10 - z0) * stride + x - x0];
            assertNotEquals(0, entry);
            double t = trace.inland(entry, x, 10);
            double distance = trace.distance(entry, x, 10, t, ShoreCurve.fade(t - 1, 1), 1);
            if (inland == 0 || inland == 140) assertEquals(10, distance, 1e-8);
            else if (inland == 90) assertTrue(distance < 8);
            else assertTrue(distance > 11);
        }
    }

    @Test void aSpitSheltersStillShallowWaterAndLeavesTheRiverOpen() {
        var result = shore(24, 3, SEA, 0, true).lay();
        assertNotNull(result);
        assertEquals(DeltaColumns.LAND, DeltaColumns.kind(result.at(12, 43)));
        assertTrue(DeltaColumns.aboveSea(result.at(12, 43)) > 0);
        short pool = result.at(-9, 44);
        assertEquals(DeltaColumns.OPEN, DeltaColumns.kind(pool));
        double depth = -DeltaColumns.aboveSea(pool);
        assertTrue(depth >= 1 && depth <= 2);
        for (int x = -80; x <= 24; x++) assertEquals(0, result.at(x, 0), "old bed at " + x);
        int sheltered = 0;
        for (int z = 36; z <= 84; z++) {
            int bar = 0, lagoon = 0;
            for (int x = -24; x <= 36; x++) {
                int kind = DeltaColumns.kind(result.at(x, z));
                if (kind == DeltaColumns.LAND) bar++;
                if (kind == DeltaColumns.OPEN && bar == 0) lagoon++;
            }
            if (bar > 0 && lagoon > 0) sheltered++;
            assertTrue(bar <= 12, "wide spit at " + z);
        }
        assertTrue(sheltered >= 34, "length of sheltered water " + sheltered);
    }

    @Test void theBackwaterFollowsTheOriginalShore() {
        var result = shore(24, 3, SEA, 0, true, 0.25).lay();
        assertNotNull(result);
        int rows = 0;
        for (int z = 44; z <= 76; z++) {
            int bank = COAST + z / 4;
            if (DeltaColumns.kind(result.at(bank - 4, z)) == DeltaColumns.OPEN) rows++;
            assertNotEquals(DeltaColumns.OPEN, DeltaColumns.kind(result.at(bank - 17, z)));
        }
        assertTrue(rows >= 25, "backwater next to the sloping coast in " + rows + " rows");
    }

    @Test void everyDrawnMouthHasAGradedFloorAndBrokenFlatMargins() {
        int[] widths = {8, 12, 16, 20, 24, 32, 40, 41, 10, 14, 19, 26, 30, 35, 38, 40};
        var banks = new Profile[widths.length];
        Arrays.setAll(banks, i -> new Profile(widths[i], 0, 0, 1.5, 0));
        var shore = shore(3, SEA, true, banks);
        var form = shore.finished();
        form.header.read.riverSurface = true;
        var delta = form.vectors.deltas;
        try (var reader = FluvialReader.forVerification(form)) {
            var sample = new BlockSample();
            int[] north = new int[-2 * FIRST];
            for (int m = 0; m < widths.length; m++) {
                int centre = m * SIDE * STEP;
                int n = -2 * FIRST;
                byte[] surface = new byte[n * n];
                int edges = 0;
                Arrays.fill(north, 0);
                for (int z = centre + FIRST + 8; z < centre - FIRST - 8; z++) {
                    int west = 0;
                    for (int x = FIRST + 8; x < -FIRST - 8; x++) {
                        reader.sampleForPlacement(x, z, MouthPlan.base(shore.in, x, z), sample);
                        int bed = Double.isFinite(sample.water) ? (int) Math.floor(sample.height) : 0;
                        int at = (z - centre - FIRST) * n + x - FIRST;
                        if (bed != 0) surface[at] = 1;
                        else if (sample.landform == BlockSample.DELTA) {
                            int zone = RiverCoast.zone(reader, x, z);
                            if (!RiverCoast.beach(RiverCoast.reach((short) 0, zone, false))) surface[at] = 2;
                        }
                        if (bed != 0 && (delta.at(x, z) != 0 || delta.at(x - 1, z) != 0 || delta.at(x, z - 1) != 0)) {
                            if (west != 0) assertTrue(Math.abs(bed - west) <= 1, x + "," + z);
                            if (north[x - FIRST] != 0) assertTrue(Math.abs(bed - north[x - FIRST]) <= 1, x + "," + z);
                            edges++;
                        }
                        west = north[x - FIRST] = bed;
                    }
                }
                assertTrue(edges > 0, "mouth " + m);
                checkMargins(surface, n, m);
            }
        }
    }

    private static void checkMargins(byte[] surface, int n, int mouth) {
        for (int facing : new int[]{1, -1, n, -n}) {
            int step = Math.abs(facing) == 1 ? n : 1;
            for (int j = 9; j < n - 9; j++) {
                int run = 0;
                int thin = 0;
                for (int k = 9; k < n - 9; k++) {
                    int i = j * Math.abs(facing) + k * step;
                    run = surface[i] == 2 && surface[i + facing] != 2 ? run + 1 : 0;
                    if (run > 8) fail("mud edge at mouth " + mouth + " " + (i % n + FIRST) + "," + (i / n + FIRST));
                    thin = surface[i] != 1 && surface[i + facing] == 1 && surface[i - facing] == 1 ? thin + 1 : 0;
                    if (thin > 4) fail("thin bank at mouth " + mouth + " " + (i % n + FIRST) + "," + (i / n + FIRST));
                }
            }
        }
    }

    @Test void crossingACellEdgeDoesNotSaveAThreadOfOldBankBetweenArms() {
        var shore = shore(24, 3, SEA, 0, true);
        var cells = new DeltaColumns.Builder();
        for (int x = -97; x <= -40; x++) {
            int z = 32 + Math.floorDiv(x + 96, 2);
            for (int d = -4; d <= 4; d++) {
                if (d != 0 && d != 1) cells.put(x, z + d, DeltaColumns.encode(DeltaColumns.ARM, -2), 4);
            }
        }
        cells.from(COAST, 0);
        try (var reader = FluvialReader.forVerification(shore.form)) {
            MouthFloor.finish(shore.in, reader, cells, new DeltaMouths(shore.in, shore.form),
                new Q4PlacementGate.RillIndex(List.of()), null);
        }
        var result = cells.build();
        for (int x = -97; x <= -40; x++) {
            int z = 32 + Math.floorDiv(x + 96, 2);
            for (int d = 0; d <= 1; d++) {
                short code = result.at(x, z + d);
                assertEquals(DeltaColumns.ARM, DeltaColumns.kind(code), "former bank at " + x + "," + (z + d));
                assertTrue(DeltaColumns.aboveSea(code) < 0);
            }
        }
    }

    @Test void everyMouthOnTheDrawnShoreKeepsASeaPassageAndUsesItsOwnCoastalCell() {
        int[] widths = {8, 12, 16, 20, 24, 32, 40, 41, 10, 14, 19, 26, 30, 35, 38, 40};
        var banks = new Profile[widths.length];
        Arrays.setAll(banks, i -> new Profile(widths[i], 0, 0, 1.5, 0));
        var shore = shore(3, SEA, true, banks);
        var result = shore.lay();
        assertNotNull(result);
        assertTrue(result.cellCount() <= MouthPlan.maxCells(shore.rivers));
        int left = 0, right = 0, clear = 0;
        for (int i = 0; i < widths.length; i++) {
            int z = i * SIDE * STEP, width = widths[i];
            double drift = MouthPlan.drift(COAST, z, 3);
            assertEquals(drift, MouthPlan.drift(COAST + 1, z + 63, 3));
            boolean chosen = width <= 40 && Math.abs(drift) >= 1.0 / 3;
            checkMouth(result, z, width, drift > 0 ? 1 : -1, chosen);
            if (!chosen) clear++;
            else if (drift > 0) right++;
            else left++;
        }
        assertTrue(left > 0 && right > 0 && clear > 0, left + "/" + right + "/" + clear);
    }

    private static void checkMouth(DeltaColumns result, int z, int width, int hand, boolean chosen) {
        int bay = Math.max(12, width), tip = Integer.MAX_VALUE, strip = 0, nose = 0, shoulder = 0;
        boolean attached = false, pool = false;
        for (int s = FIRST; s < -FIRST; s++) {
            for (int x = COAST - 2 * bay; x <= COAST + 4 * bay; x++) {
                short column = result.at(x, z + hand * s);
                int kind = DeltaColumns.kind(column);
                if (kind == DeltaColumns.LAND) {
                    double rise = DeltaColumns.aboveSea(column);
                    assertTrue(rise >= 1 && rise <= 2);
                    tip = Math.min(tip, s);
                    if (s > bay && x <= COAST + 1) attached = true;
                    if (s == 2 * bay) {
                        strip++;
                        shoulder = x;
                    }
                    nose = Math.max(nose, x);
                } else if (kind == DeltaColumns.OPEN) {
                    double depth = -DeltaColumns.aboveSea(column);
                    assertTrue(depth >= 1 && depth <= 2);
                    if (s == 2 * bay && x < COAST + bay / 2) pool = true;
                }
            }
        }
        assertEquals(chosen, tip != Integer.MAX_VALUE, "spit at " + z);
        assertEquals(chosen, pool, "lagoon at " + z);
        if (!chosen) return;
        assertTrue(attached, "detached from the supplying bank at " + z);
        assertTrue(strip >= 6 && strip <= 14, "sand width " + strip + " at " + z);
        assertTrue(nose > shoulder + bay / 3, "no curve at " + z);
        double opening = width * (width < 12 ? 0.60 : width < 20 ? 0.98 : 1.24);
        double closed = (opening - tip) / (2 * opening);
        assertTrue(closed >= 0.5 && closed <= 0.75, "closure " + closed + " at " + z);
        int passage = z - hand * (int) Math.ceil(0.7 * opening);
        for (int x = COAST + 1; x <= COAST + 4 * bay; x++) {
            assertNotEquals(DeltaColumns.LAND, DeltaColumns.kind(result.at(x, passage)));
        }
    }

    @Test void theSameDriftCannotMakeASpitInDeepWaterOnABentCoastOrAboveTheWidthLimit() {
        for (Profile bank : List.of(new Profile(24, 0, 0, 9, 0), new Profile(24, 0, 0, 1.5, 1),
                new Profile(41, 0, 0, 1.5, 0), new Profile(40, 0, 0, 1.5, 0))) {
            var result = shore(3, SEA, true, bank).lay();
            assertNotNull(result);
            checkMouth(result, 0, bank.width, 1, bank.width == 40);
        }
        assertNull(shore(24, 3, SEA, 0.08, true).lay());
    }

    @Test void theSmallMouthHasADryFlatAndAWindingShallowChannel() {
        var result = shore(2, SEA, true, new Profile(10, 0, 0, 9, 0)).lay();
        assertNotNull(result);
        int dry = 0;
        var turns = new BitSet();
        for (int x = -27; x <= -8; x++) {
            int outer = 0;
            for (int z = 7; z <= 23; z++) {
                short column = result.at(x, z);
                if (DeltaColumns.kind(column) == DeltaColumns.LOWERED) {
                    dry++;
                    assertTrue(DeltaColumns.aboveSea(column) >= 0 && DeltaColumns.aboveSea(column) < 1.5);
                }
                if (DeltaColumns.kind(column) == DeltaColumns.ARM) {
                    outer = z;
                    assertTrue(DeltaColumns.aboveSea(column) < 0 && DeltaColumns.aboveSea(column) > -2);
                }
            }
            if (outer > 0) turns.set(outer);
        }
        assertTrue(dry > 0);
        assertTrue(turns.cardinality() >= 3, "outer edges of the creek " + turns);
        int forks = 0, flat = 0;
        for (int z = 31; z <= 55; z++) {
            int channels = 0;
            boolean inChannel = false;
            for (int x = COAST - 60; x < COAST; x++) {
                short column = result.at(x, z);
                int kind = DeltaColumns.kind(column);
                if (kind == DeltaColumns.ARM && !inChannel) channels++;
                inChannel = kind == DeltaColumns.ARM;
                if (x <= COAST - 20 && kind == DeltaColumns.LOWERED && (int) DeltaColumns.aboveSea(column) == 1) flat++;
            }
            if (channels >= 2) forks++;
        }
        assertTrue(forks >= 8, "rows crossing both branches " + forks);
        assertTrue(flat >= 180, "one-block flat at least 20 blocks inland " + flat);
    }

    @Test void aBuiltDeltaASteepShoreAndForeignSeaLeaveNoNewCells() {
        var made = new BitSet();
        made.set(0);
        assertNull(shore(24, 2, SEA, 0, true).lay(new DeltaColumns.Builder(), made));
        assertNull(shore(24, 2, SEA, 0.08, true).lay());
        assertNull(shore(24, 2, SEA, 0, false).lay());
    }

    @Test void gradeUsesTheSeaFloorBeforeTheDeltaTakesItsOffshoreNodes() {
        class Sea implements TerraceDrainage.HeightSource, RiverDeltas.SeaFloor {
            @Override public float height(int x, int z) { return Float.NaN; }
            @Override public float seaHeight(int x, int z) { return SEA - 8; }
        }
        var shore = shore(24, 3, SEA, 0, false);
        var in = shore.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST, new Sea()))
            .withSeaOwner((x, z) -> true);
        var cells = new DeltaColumns.Builder();
        cells.put(48, 64, DeltaColumns.encode(DeltaColumns.OPEN, -1), 0);
        cells.from(COAST, 0);
        try (var reader = FluvialReader.forVerification(shore.form)) {
            MouthFloor.finish(in, reader, cells, new DeltaMouths(in, shore.form),
                new Q4PlacementGate.RillIndex(List.of()), null);
        }
        for (int d = 1; d < 7; d++) {
            short code = cells.at(48 + d, 64);
            assertEquals(DeltaColumns.LAND, DeltaColumns.kind(code));
            assertEquals(-1 - d, Math.floor(DeltaColumns.aboveSea(code)));
        }
    }

    @Test void theSeaTopSurvivesTheFloatRoundTripAtHeight112() {
        var levels = new Levels(112, 63);
        double sea = levels.water * levels.worldHeight;
        int top = WaterSurfaceResolver.topBlock(levels.water, levels);
        assertEquals(62, top);
        assertTrue(sea < top);
        assertFalse(DeltaColumns.higherWaterBlock(62.1, sea));
        assertTrue(DeltaColumns.higherWaterBlock(63, sea));

        var shore = shoreAt(sea, 3, 62.1f, true, new Profile(24, 0, 0, 8, 0));
        var cells = new DeltaColumns.Builder();
        cells.put(48, 64, DeltaColumns.encode(DeltaColumns.OPEN, -0.75), 0);
        cells.from(COAST, 0);
        try (var reader = FluvialReader.forVerification(shore.form)) {
            MouthFloor.finish(shore.in, reader, cells, new DeltaMouths(shore.in, shore.form),
                new Q4PlacementGate.RillIndex(List.of()), null);
        }
        try (var reader = FluvialReader.forVerification(shore.form.withDeltas(cells.build(), shore.form.tiles))) {
            var sample = new BlockSample();
            for (int d = 0; d < 3; d++) {
                reader.sampleForPlacement(48 + d, 64, top - 8, sample);
                assertEquals(top, WaterSurfaceResolver.topBlock((float) (sample.water / levels.worldHeight), levels));
                assertEquals(top - 1 - d, levels.scale((float) (sample.bed / levels.worldHeight)));
            }
        }
    }

    @Test void aFractionalRiverLevelInTheSeaBlockDoesNotProtectAFormerBank() {
        var shore = shore(3, SEA + 0.265f, true, new Profile(24, 0, 0, 1.5, 0));
        var cells = new DeltaColumns.Builder();
        for (int x = -96; x <= -40; x++) {
            for (int z = 14; z <= 18; z++) cells.put(x, z, DeltaColumns.encode(DeltaColumns.ARM, -2), 5);
        }
        cells.from(COAST, 0);
        try (var reader = FluvialReader.forVerification(shore.form)) {
            MouthFloor.finish(shore.in, reader, cells, new DeltaMouths(shore.in, shore.form),
                new Q4PlacementGate.RillIndex(List.of()), null);
            var sample = new BlockSample();
            for (int x = -96; x <= -40; x++) {
                assertEquals(DeltaColumns.ARM, DeltaColumns.kind(cells.at(x, 13)));
                reader.sampleForPlacement(x, 0, SEA + 1, sample);
                DeltaColumns.apply(DeltaColumns.encode(DeltaColumns.LAND, -0.75), 0, SEA + 1, SEA, sample);
                assertEquals(SEA + 0.265f, sample.water);
                assertEquals(SEA - 0.75, sample.bed);
                assertEquals(0, sample.stream);
            }
        }
    }

    @Test void allEightNeighboursUseThePlacementBase() {
        var site = inland();
        var seen = new BitSet();
        var in = site.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST, (x, z) -> {
            if (Math.abs(x - 48) <= 1 && Math.abs(z) <= 1) seen.set(3 * (z + 1) + x - 47);
            return SEA + 2;
        }));
        try (var reader = FluvialReader.forVerification(site.form)) {
            var cut = new MouthCut(in, reader, new DeltaMouths(in, site.form),
                new Q4PlacementGate.RillIndex(List.of()), new DeltaColumns.Builder(), 0, 60,
                DeltaMouths.openSea(in.nodeKind, SIDE, SIDE));
            assertFalse(cut.besideHigherWater(48, 0, new byte[3][3], 1));
            assertEquals(8, seen.cardinality());
            assertFalse(seen.get(4));
        }
    }

    @Test void theCutLeavesTheLastDryColumnBelowAHigherChannel() {
        var site = shore(24, 2, SEA + 1, 0, true);
        try (var reader = FluvialReader.forVerification(site.form)) {
            var cut = new MouthCut(site.in, reader, new DeltaMouths(site.in, site.form),
                new Q4PlacementGate.RillIndex(List.of()), new DeltaColumns.Builder(), 0, 60,
                DeltaMouths.openSea(site.in.nodeKind, SIDE, SIDE));
            assertTrue(cut.besideHigherWater(-24, 12, new byte[3][3], 1));
            assertFalse(cut.besideHigherWater(-24, 13, new byte[3][3], 1));
        }
    }

    @Test void theBankOfHigherWaterCannotBeLowered() {
        var result = shore(24, 2, SEA + 1, 0, true).lay();
        assertNotNull(result);
        for (int x = -60; x <= -8; x++) {
            assertEquals(0, result.at(x, 12));
            assertEquals(0, result.at(x, -12));
        }
    }

    @Test void onlyAnActiveOceanOutletCanClaimTheShore() {
        var vectors = ChannelVectors.of(new int[]{0, 2, 4, 6, 8}, new float[8], new float[8], new float[8], new float[8],
            new float[8], new int[4], new int[]{-1, -1, -1, -1},
            new byte[]{ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN, ChannelVectors.END_CLOSED, ChannelVectors.END_OCEAN},
            new byte[]{ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_OXBOW, ChannelVectors.KIND_DRY_RIVER},
            new int[]{-1, -1, 0, -1}, new float[4], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
        var rivers = new RiverDeltas.Rivers(new int[]{8, -1, 9, 10}, new double[4], new double[4],
            new double[]{20, 20, 20, 20}, new double[4]);
        var built = new BitSet();
        assertTrue(MouthPlan.eligible(vectors, rivers, built, 0));
        assertFalse(MouthPlan.eligible(vectors, rivers, built, 1));
        assertFalse(MouthPlan.eligible(vectors, rivers, built, 2));
        assertFalse(MouthPlan.eligible(vectors, rivers, built, 3));
    }
}
