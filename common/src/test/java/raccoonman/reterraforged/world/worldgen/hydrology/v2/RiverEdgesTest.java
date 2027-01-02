package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverEdgesTest {
    private static final int SEAM = -86_528;
    private static final int NORTH = 22_528;

    static FluvialReader reader(StoredForm form, boolean softWaters, boolean window) {
        var h = form.header;
        var read = h.read.copy();
        read.riverTable = read.c4Hydraulics = true;
        read.lakeEnds = read.sameLakeInletBed = form.vectors.lakeCount > 0;
        read.softWaters = softWaters;
        if (!window) read.sideReach = read.sideApron = 0;
        var header = new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
        return new FluvialReader(new StoredForm(header, form.tiles, form.vectors));
    }

    static RiverTable meander(int[] start, float[] x, float[] z) {
        int rows = RiverTable.rowStarts(start, x, z)[1];
        return RiverTable.of(start, x, z, RiverTable.neutralColumns(rows, 1), new int[]{0},
            new byte[]{RiverTypes.MEANDERING}, new byte[1]);
    }

    static StoredForm river(StoredForm flat, ChannelVectors v, RiverTable table) {
        var h = flat.header;
        var read = h.read.copy();
        read.riverTable = true;
        var header = new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
        return new StoredForm(header, flat.tiles, v.withTable(table));
    }

    // One chord across two stored tiles.
    static StoredForm crossing(boolean slant) {
        var read = new ReadParameters();
        read.riverTable = read.c4Hydraulics = read.valleySides = read.looseBanks = true;
        var h = new StoredForm.Header(StoredForm.VERSION, SEAM - 1024, NORTH, 8, 2 * StoredForm.TILE, StoredForm.TILE, 63, read);
        int n = h.width * h.height;
        var flags = new byte[n];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tiles = StoredForm.buildTiles(h, new float[n], new float[n], flags, new short[n], new byte[n]);
        int[] start = {0, 2};
        float[] x = {SEAM - 448, SEAM + (slant ? 448 : 896)};
        float[] z = slant ? new float[]{NORTH + 64, NORTH + 960} : new float[]{NORTH + 508, NORTH + 508};
        float[] width = slant ? new float[]{16, 56} : new float[]{100, 100};
        int cellsX = 1 + (int) Math.ceil((h.width - 1) * h.spacing / ChannelVectors.INDEX_CELL);
        int cellsZ = 1 + (int) Math.ceil((h.height - 1) * h.spacing / ChannelVectors.INDEX_CELL);
        var v = ChannelVectors.index(read, start, x, z, new float[]{124, 108}, new float[]{6, 6}, width,
            new int[]{1}, new int[]{-1}, new byte[]{ChannelVectors.END_OCEAN}, null, null, null, new float[0],
            new int[0], h.originX, h.originZ, cellsX, cellsZ, null, true, null, meander(start, x, z));
        return new StoredForm(h, tiles, v);
    }

    static boolean wetBank(FluvialReader r, int x, int z, RiverEdges section) {
        return wetBank(r, x, z, section, Double.POSITIVE_INFINITY);
    }

    // Exhaust all chords for each of the five centres. No window or RiverChoice.
    static boolean wetBank(FluvialReader r, int x, int z, RiverEdges section, double ground) {
        int centre = raw(r, x, z, section, true, ground);
        if (centre == 0 || Math.abs(centre) == Integer.MAX_VALUE) return centre > 0;
        int water = 0;
        if (raw(r, x - 1, z, section, false, ground) == Math.abs(centre)) water++;
        if (raw(r, x + 1, z, section, false, ground) == Math.abs(centre)) water++;
        if (raw(r, x, z - 1, section, false, ground) == Math.abs(centre)) water++;
        if (raw(r, x, z + 1, section, false, ground) == Math.abs(centre)) water++;
        return water >= (centre > 0 ? 2 : 3);
    }

    private static int raw(FluvialReader r, int x, int z, RiverEdges section, boolean centre, double ground) {
        var v = r.v;
        double rank = Double.POSITIVE_INFINITY;
        int answer = 0;
        for (int s = 0; s < v.streamCount; s++) {
            for (int q = v.start[s]; q < v.start[s + 1] - 1; q++) {
                double t = ChannelBanks.parameterOn(v, q, x, z);
                double w = RiverSection.width(v, q, t), h = RiverSection.halfWidth(w, r.rp.minHalfWidth);
                double offset = RiverSection.offset(v, q, t, x, z);
                double d = Math.abs(offset), jog = RiverEdges.extent(r, q, w);
                if (d >= h + jog || d / h >= rank) continue;
                rank = d / h;
                // A dry point beyond the stored bank must have enough ground even if the vote would wet it.
                if (centre && d >= h && ground >= r.h.seaLevel && Math.floor((float) r.sectionLevel(q, t)) > Math.floor(ground) + 2) {
                    answer = -Integer.MAX_VALUE;
                    continue;
                }
                boolean wet = section.read(r, q, t).distance(offset) < 0;
                int label = centre && (Math.abs(rank - 1) * h > jog || !section.moved(r, q)) ? Integer.MAX_VALUE : s + 1;
                answer = wet ? label : -label;
            }
        }
        return answer;
    }

    static double fixed(int salt, int arc, double key, double f, double a, double b) {
        double lo = RiverEdges.line(salt, arc, key, a), hi = RiverEdges.line(salt, arc, key, b);
        return ((1 - f) * lo + f * hi) / Math.sqrt((1 - f) * (1 - f) + f * f);
    }

    @Test void theBanksLieWhereTheSolvePutThemAcrossATileEdge() {
        for (boolean slant : new boolean[]{false, true}) {
            var form = crossing(slant);
            try (var old = reader(form, false, true); var soft = reader(form, true, true); var full = reader(form, true, false)) {
                var before = new BlockSample();
                var after = new BlockSample();
                var scan = new BlockSample();
                var probe = new BlockSample();
                var bounds = new WaterFootprint();
                var v = form.vectors;
                assertFalse(old.sharesDerivedWith(soft));
                assertEquals(v.width[1] / 2, RiverEdges.radius(soft, 0));
                int wet = 0, dry = 0;
                for (int side : new int[]{-1, 1}) for (int x = SEAM - 320; x <= SEAM + 224; x++) for (int step = 1; step <= 58; step++) {
                    int z = NORTH + (slant ? 512 + x - SEAM : 508) + side * step;
                    double across = slant ? side * step / Math.sqrt(2) : side * step;
                    double t = (x - (double) v.x[0] + (slant ? side * step * 0.5 : 0)) / (v.x[1] - v.x[0]);
                    double width = v.width[0] + t * (v.width[1] - v.width[0]), outside = Math.abs(across) - width / 2;
                    if (Math.abs(outside) > 8 || Math.abs(outside) < 1e-9) continue;
                    String at = x + ", " + z;
                    old.sample(x, z, 160, before);
                    soft.sample(x, z, 160, after);
                    full.sample(x, z, 160, scan);
                    assertTrue(before.owned && after.owned && scan.owned, at);
                    assertEquals(outside < 0, after.landform == BlockSample.CHANNEL, at);
                    assertEquals(before.water, after.water, at);
                    assertEquals(after.water, scan.water, at);
                    assertEquals(outside < 0 ? after.water : Double.NEGATIVE_INFINITY,
                        ChannelBanks.channelWater(soft, x, z, probe, true), at);
                    if (outside >= 0) {
                        assertEquals(outside, after.distanceToWater, 1e-9, at);
                        dry++;
                        continue;
                    }
                    assertEquals(after.bed, scan.bed, at);
                    assertEquals(width, after.channelWidth, at);
                    assertTrue(after.bed <= after.water - 1, at);
                    soft.footprint(x, z, x, z, bounds);
                    assertTrue(bounds.owned && bounds.channel, at);
                    wet++;
                }
                assertTrue(wet > 5_000 && dry > 5_000, wet + " wet, " + dry + " dry");
            }
        }
    }

    @Test void theBedIsHeldOnlyWhereSomebodyElseSaysHowDeepItIs() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var trunk = new GateFixtures.Drawn().at(64, 512, 90, 24).at(512, 512, 90, 24).at(704, 512, 90, 24)
            .at(705, 512, 86, 24).at(960, 512, 86, 24);
        var side = new GateFixtures.Drawn().at(512, 700, 90, 8).at(512, 512, 90, 8);
        var v = GateFixtures.drawnVectors(flat, trunk, side);
        v.receiving[1] = 0;
        v.end[1] = ChannelVectors.END_JOIN;
        try (var r = reader(river(flat, v, RiverTable.neutral(v, 1)), true, true)) {
            var out = new BlockSample();
            // The head, the join at 448 with 16 blocks up and down, the plunge at 640, the mouth.
            for (int arc : new int[]{0, 20, 432, 448, 464, 640, 644, 888, 896}) assertEquals(0, RiverEdges.atArc(r, 0, arc, out).fade, "at " + arc);
            for (int arc : new int[]{28, 200, 424, 472, 560, 624, 660, 800, 880}) assertEquals(1, RiverEdges.atArc(r, 0, arc, out).fade, "at " + arc);
            double last = 0;
            for (int i = 0; i <= 32; i++) {
                double fade = RiverEdges.atArc(r, 0, 20 + i / 4.0, out).fade;
                assertTrue(fade >= last && fade - last < 0.1, "at " + (20 + i / 4.0));
                last = fade;
            }
            assertEquals(0, RiverEdges.atArc(r, 1, 172, out).fade);
            assertEquals(1, RiverEdges.atArc(r, 1, 164, out).fade);
        }
    }

    // The floor of a delta is graded from the bed of the river before its columns are added to the finished lines.
    @Test void aDeltaThatComesLaterChangesNothingOfTheRiverBesideIt() {
        var flat = GateFixtures.flatForm(0, null, 35, 40);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(64, 512, 40, 24).at(960, 512, 40, 24));
        var form = river(flat, v, RiverTable.neutral(v, 1));
        form.header.read.softWaters = true;
        var arms = new DeltaColumns.Builder();
        for (int x = 640; x < 704; x++) for (int d = 12; d <= 24; d++) arms.put(x, 512 + d, DeltaColumns.encode(DeltaColumns.ARM, -2), 14);
        try (var alone = new FluvialReader(form); var delta = new FluvialReader(form.withDeltas(arms.from(960, 512).build(), form.tiles))) {
            var out = new BlockSample();
            var with = new BlockSample();
            int uneven = 0;
            for (int x = 600; x < 740; x++) for (int d = -11; d <= 11; d++) {
                alone.sampleForPlacement(x, 512 + d, 60, out);
                delta.sampleForPlacement(x, 512 + d, 60, with);
                assertEquals(out.water, with.water, x + " / " + d);
                assertEquals(out.bed, with.bed, x + " / " + d);
                if (Math.abs(out.bed - Math.rint(out.bed)) > 0.05) uneven++;
            }
            assertTrue(uneven > 100, "the bed has no unevenness of its own here");
        }
    }

    @Test void onlyTheLakeContactHoldsTheBedOfTheInlet() {
        var flat = GateFixtures.flatForm(0, new int[]{105, 45, 125, 85}, 35, 40);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(64, 512, 40, 56).at(864, 512, 40, 56));
        v.end[0] = ChannelVectors.END_LAKE;
        var table = meander(v.start, v.x, v.z);
        table.reach[0] = ColumnClass.PLACE_ROCK;
        try (var r = reader(river(flat, v, table), true, true)) {
            var scratch = new BlockSample();
            for (int arc = 0; arc <= 800; arc += 40) {
                var e = RiverEdges.atArc(r, 0, arc, scratch);
                assertEquals(28, e.right());
                assertEquals(-28, e.left());
            }
            assertEquals(1, RiverEdges.atArc(r, 0, 680, scratch).fade);
            assertTrue(RiverEdges.atArc(r, 0, 715, scratch).fade > 0);
            assertEquals(0, RiverEdges.atArc(r, 0, 716, scratch).fade);
            assertEquals(0, RiverEdges.atArc(r, 0, 760, scratch).fade);
        }
    }

    @Test void aNarrowPoolsGradeDoesNotComeFromThePreviousRiver() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var broad = new GateFixtures.Drawn().at(64, 256, 90, 56).at(960, 256, 90, 56);
        var brook = new GateFixtures.Drawn().at(64, 512, 90, 3).at(960, 512, 90, 3);
        var v = GateFixtures.drawnVectors(flat, broad, brook);
        var table = RiverTable.neutral(v, 1);
        for (int k = table.start[1]; k < table.start[2]; k++) {
            table.reach[k] = ColumnClass.PLACE_POOL;
            table.deepBy[k] = (byte) (8 - (k & 1));
        }
        try (var r = reader(river(flat, v, table), true, true)) {
            var used = new BlockSample();
            for (int x = 320; x < 384; x++) {
                double t = (x - 64) / 896.0;
                RiverSection.bed(r, 0, t, 90, 0, x, 256, used);
                int q = v.start[1];
                double clean = RiverSection.bed(r, q, t, 90, 0, x, 512, new BlockSample());
                assertEquals(clean, RiverSection.bed(r, q, t, 90, 0, x, 512, used));
                var edge = RiverEdges.at(r, q, t, used);
                assertTrue(edge.bedFade > 0);
                assertEquals(2.5, edge.depth(0, 1.5, 2.5, 1, true));
            }
        }
    }

    @Test void aBorrowedSectionRestoresItsBed() {
        try (var r = reader(crossing(false), true, true)) {
            var scratch = new BlockSample();
            var edges = RiverEdges.at(r, 0, 0.5, scratch);
            edges.bed(r.v.table, 0, 1, 2, .5);
            double depth = edges.depth(4, 50, 7, 1, true);
            double fade = edges.bedFade;
            edges.bedShift = 0.75;
            assertEquals(depth, RiverEdges.at(r, 0, 0.5, scratch).depth(4, 50, 7, 1, true));
            assertEquals(fade, edges.bedFade);
            assertEquals(0, edges.bedShift);
        }
    }

    @Test void theSwingOfAMouthAndTheBedKeepTheStrengthOfTheSketch() {
        double[] widths = {2, 3, 4, 5, 6, 7, 8, 16, 24, 36, 48, 100, 128};
        double[] limits = {0, 0, 1.0 / 3, 2.0 / 3, 1, 1.25, 1.5, 2.5, 2.9, 4, 4.6, 6, 6};
        for (int k = 0; k < widths.length; k++) assertEquals(limits[k], RiverEdges.amplitude(widths[k]), 1e-12);
        // D166 bank and mock2 bed deviations, 5,000 stations with both banks,
        // and both bed shoulders at one quarter of the total width.
        double[] bank = {1.523641, 2.108156, 2.967729, 3.555196};
        double[] bed = {0.30146098, 0.51099135, 0.75260048, 0.74136990};
        var checks = new ArrayList<org.junit.jupiter.api.function.Executable>();
        for (int w : new int[]{16, 30, 56, 90}) {
            var relief = new RiverBedRelief();
            double sum = 0, squares = 0, depthSum = 0, depthSquares = 0;
            for (int arc = 0; arc < 5000; arc++) for (int sign : new int[]{-1, 1}) {
                double move = RiverEdges.swing(sign > 0, arc, 0, w);
                sum += move;
                squares += move * move;
                double slope = RiverEdges.slope(sign > 0, arc, 0, w);
                double d = relief.depth(arc, sign * (w / 4), sign * w / 4.0, w / 2.0,
                    Math.min(9, 1.6 + 0.135 * w), 1, false, slope, w, 1);
                depthSum += d;
                depthSquares += d * d;
            }
            double spread = Math.sqrt(squares / 10000 - sum * sum / 100000000);
            double shoulder = Math.sqrt(depthSquares / 10000 - depthSum * depthSum / 100000000);
            System.out.println("Width " + w + " bank " + spread + " bed " + shoulder);
            int index = checks.size() / 2;
            checks.add(() -> assertEquals(bank[index], spread, 0.05 * bank[index], "bank at " + w));
            checks.add(() -> assertEquals(bed[index], shoulder, 0.05 * bed[index], "bed at " + w));
        }
        assertAll(checks);
    }

    @Test void placementSealsTheBanksAcrossTheTileEdgeInEitherOrder() {
        for (boolean slant : new boolean[]{false, true}) {
            var form = crossing(slant);
            try (var old = reader(form, false, true); var soft = reader(form, true, true)) {
                var before = new GateFixtures.Window(old, SEAM - 64, NORTH + 448, 128, 128, (x, z) -> 80);
                var after = new GateFixtures.Window(soft, SEAM - 64, NORTH + 448, 128, 128, (x, z) -> 80);
                var out = new BlockSample();
                int seals = 0;
                for (int i = 0; i < after.h.length; i++) {
                    // Odd stride visits the whole square, changing readers at the same coordinates.
                    int k = i * 2003 % after.h.length;
                    int x = after.x0 + k % after.n, z = after.z0 + k / after.n;
                    String at = x + ", " + z;
                    old.sample(x, z, 80, out);
                    assertEquals(before.wl[k], out.water, at);
                    assertEquals(before.h[k], out.height, at);
                    soft.sample(x, z, 80, out);
                    assertEquals(after.wl[k], out.water, at);
                    assertEquals(before.wl[k], out.water, at);
                    assertEquals(after.h[k], out.height, at);
                    assertEquals(after.cls[k], out.landform, at);
                    soft.sampleForPlacement(x, z, 80, out);
                    assertEquals(after.wl[k], out.water, at);
                    if (!after.dry(k) || k % after.n == 0 || k % after.n == after.n - 1
                            || k < after.n || k >= after.h.length - after.n) continue;
                    double face = Double.NEGATIVE_INFINITY;
                    for (int d : new int[]{-1, 1, -after.n, after.n}) {
                        if (!after.dry(k + d)) face = Math.max(face, after.wl[k + d]);
                    }
                    if (!Double.isFinite(face)) continue;
                    assertTrue(after.h[k] >= face && out.height >= face, at + " next to " + face);
                    seals++;
                }
                assertTrue(seals > 100, seals + " seals");
            }
        }
    }

    @Test void aSurveyedRimCannotLeaveWaterHolesInEitherBank() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "c4Hydraulics", "1", "riverSurface", "1");
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(64, 512, 90, 40).at(960, 512, 90, 40));
        var form = river(flat, v, meander(v.start, v.x, v.z));
        form.header.read.valleySides = true;
        var rows = new ArrayList<BlockFacts.Column>();
        var lifts = new java.util.HashMap<Long, Double>();
        for (int x = 256; x < 640; x++) for (int sign : new int[]{-1, 1}) {
            // The unsurveyed holes at 19 would have four surveyed dry faces.
            for (int d = 17; d <= 20; d++) {
                if (d == 19 && (x & 1) == 0) continue;
                int z = 512 + sign * d;
                lifts.put(DrainageJoins.key(x, z), 91.0);
                rows.add(new BlockFacts.Column(x, z, 91, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
                    Round6Contracts.Material.BASE, 0, -1, false, -1, null, List.of()));
            }
        }
        var surveyed = new StoredForm(form.header, DrainageTile.pack(form, lifts), form.vectors).withBlockFacts(BlockFacts.of(rows));
        var ground = new BlockSample();
        var actual = new BlockSample();
        surveyed.header.read.softWaters = false;
        try (var old = new FluvialReader(surveyed)) {
            old.sampleForPlacement(320, 529, 89, actual);
            assertTrue(Double.isNaN(actual.water));
            assertEquals(91, actual.height);
        }
        surveyed.header.read.softWaters = form.header.read.softWaters = true;
        try (var control = new FluvialReader(form); var full = new FluvialReader(surveyed)) {
            for (int sign : new int[]{-1, 1}) {
                int holes = 0, held = 0;
                for (int x = 256; x < 640; x++) for (int d = 16; d <= 23; d++) {
                    int z = 512 + sign * d;
                    String at = x + "," + z;
                    control.sampleForPlacement(x, z, 89, ground);
                    full.sampleForPlacement(x, z, 89, actual);
                    assertEquals(d < 20, Double.isFinite(actual.water), at);
                    assertEquals(ground.water, actual.water, at);
                    if (d < 20) {
                        assertNull(actual.exactColumn, at);
                        assertEquals(ground.bed, actual.height, at);
                        if (d == 19 && (x & 1) == 0) holes++;
                    } else if (d == 20) {
                        assertTrue(actual.height >= 91, at);
                        held++;
                    }
                    full.sample(x, z, 89, actual);
                    assertEquals(ground.water, actual.water, at);
                    if (d < 20) assertEquals(ground.bed, actual.height, at);
                }
                assertTrue(holes > 0 && held > 0);
            }
        }
    }

    @Test void aPlainSurveyYieldsToTheCreekOnlyThroughThreeBlocksOfRise() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "c4Hydraulics", "1", "riverSurface", "1");
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(64, 512, 90.75, 5).at(960, 512, 90.75, 5));
        var form = river(flat, v, meander(v.start, v.x, v.z));
        form.header.read.softWaters = form.header.read.valleySides = true;
        var rows = new ArrayList<BlockFacts.Column>();
        for (int x = 256; x < 512; x++) for (int side : new int[]{-1, 1}) {
            int top = side < 0 ? 94 : 93;
            rows.add(new BlockFacts.Column(x, 512 + side * 2, top, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
                Round6Contracts.Material.BASE, 0, -1, false, -1, null, List.of()));
        }
        try (var plain = new FluvialReader(form); var surveyed = new FluvialReader(form.withBlockFacts(BlockFacts.of(rows)))) {
            var bank = new BlockSample();
            var free = new BlockSample();
            for (int x = 256; x < 512; x++) for (int side : new int[]{-1, 1}) {
                int z = 512 + side * 2;
                plain.sampleForPlacement(x, z, 94, free);
                surveyed.sampleForPlacement(x, z, 94, bank);
                assertEquals(90.75, free.water);
                assertEquals(side < 0 ? Double.NaN : free.water, bank.water);
                surveyed.sampleForPlacement(x, z - side, 94, bank);
                assertEquals(90.75, bank.water);
                surveyed.sampleForPlacement(x, z + side, 94, bank);
                assertTrue(Double.isNaN(bank.water));
            }
        }
    }

    @Test void aLowSurveyCannotUndoTheSealOfEitherBank() {
        for (int mode = 0; mode < 3; mode++) for (int drop : new int[]{1, 3}) {
            boolean full = mode != 0, fixed = mode == 2;
            var flat = GateFixtures.flatForm(0, null, 0, 0, "c4Hydraulics", full ? "1" : "0", "riverSurface", "1");
            var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(64, 512, 90, 40).at(960, 512, 90, 40));
            var form = river(flat, v, meander(v.start, v.x, v.z));
            form.header.read.softWaters = form.header.read.valleySides = true;
            var rows = new ArrayList<BlockFacts.Column>();
            for (int x = 256; x < 640; x++) for (int sign : new int[]{-1, 1}) {
                // A survey with a geometry source is fixed, unlike the plain lifts above.
                rows.add(new BlockFacts.Column(x, 512 + sign * 20, 90 - drop, Round6Contracts.NO_Y,
                    Round6Contracts.WetKind.DRY, Round6Contracts.Material.BASE, 0, -1, false, fixed ? 0 : -1, null, List.of()));
            }
            try (var r = new FluvialReader(full ? form.withBlockFacts(BlockFacts.of(rows)) : form)) {
                var out = new BlockSample();
                for (int sign : new int[]{-1, 1}) for (int x = 256; x < 640; x++) {
                    double inside = -90;
                    for (int d = 14; d < 28; d++) {
                        int z = 512 + sign * d;
                        String at = x + "," + z + " mode=" + mode + " drop=" + drop;
                        r.sampleForPlacement(x, z, 90 - drop, out);
                        boolean wet = Double.isFinite(out.water);
                        assertEquals(d < 20, wet, at);
                        if (wet) assertEquals(90, out.water, at);
                        else if (inside < 0) assertTrue(out.height >= 90 && out.height <= 91, at);
                        double top = wet ? -out.water : out.height;
                        assertSealed(inside, top, at);
                        inside = top;
                    }
                }
            }
        }
    }

    @Test void aBankKeepsItsWinnerAndSealThroughASillRiffleSpurAndOneBlockDrop() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1", "heldBetweenRivers", "1");
        var line = new GateFixtures.Drawn().at(64, 512, 100, 24).at(224, 512, 100, 24)
            .at(225, 512, 99, 24).at(704, 512, 99, 24).at(705, 512, 98, 24).at(960, 512, 98, 24);
        var v = GateFixtures.drawnVectors(flat, line);
        var table = meander(v.start, v.x, v.z);
        table.reach[40] = ColumnClass.PLACE_STEP;
        table.grain[40] = ColumnClass.GRAIN_ROCK | ColumnClass.STRENGTH_MAX << RiverTable.GRAIN_STRENGTH_SHIFT;
        table.reach[80] = ColumnClass.PLACE_RIFFLE;
        table.causes[120] = RiverTable.CAUSE_ROCK;
        var form = river(flat, v, table);
        form.header.read.riffleFronts = true;
        try (var r = reader(form, true, true)) {
            var probe = new BlockSample();
            var out = new BlockSample();
            out.pointDetail = true;
            for (int arc : new int[]{160, 320, 480, 640}) {
                var edges = RiverEdges.atArc(r, 0, arc, probe);
                assertEquals(1, edges.fade);
                assertEquals(-12, edges.left());
                assertEquals(12, edges.right());
                if (arc < 640) assertEquals(0, edges.bedFade);
            }
            double[] upstream = new double[33];
            Arrays.fill(upstream, 100);
            double[] previous = new double[33];
            Arrays.fill(previous, 140);
            int exposed = 0;
            for (int x = 160; x <= 800; x++) {
                double beside = 140;
                for (int d = -16; d <= 16; d++) {
                    int i = d + 16;
                    String at = x + "," + d;
                    r.sampleForPlacement(x, 512 + d, 140, out);
                    boolean wet = Double.isFinite(out.water);
                    if (wet) {
                        assertTrue(Math.abs(d) < 12, at);
                        assertTrue(out.water <= upstream[i], at);
                        upstream[i] = out.water;
                        assertTrue(RiverChoice.scan(r, x, 512 + d, probe, true).publish(probe) < 1, at);
                        int q = probe.waterSegment;
                        assertTrue(q >= 0 && out.geometrySegment >= 0, at);
                        double origin = r.arcAt[q] + probe.waterParameter * (r.arcAt[q + 1] - r.arcAt[q]);
                        assertEquals(x - 64, origin, 1e-8, at);
                        int chosen = out.geometrySegment;
                        double station = r.arcAt[chosen] + out.geometryParameter * (r.arcAt[chosen + 1] - r.arcAt[chosen]);
                        assertTrue(station >= origin && station <= origin + 12, at);
                    } else if (x == 544 && d < 0 && d > -12) exposed++;
                    // Signed levels distinguish a wet face from a dry bank.
                    double top = wet ? -out.water : out.height;
                    assertSealed(top, previous[i], at);
                    assertSealed(top, beside, at);
                    previous[i] = beside = top;
                }
            }
            assertTrue(exposed > 0);
        }
    }

    private static void assertSealed(double a, double b, String where) {
        if (a * b < 0) assertTrue(Math.floor(Math.max(a, b)) >= Math.floor(-Math.min(a, b)), where);
    }

    @Test void aRiverThatRunsOutKeepsItsStoredBanksUpToThere() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var trunk = new GateFixtures.Drawn().at(64, 512, 90, 88).at(512, 512, 90, 88).at(672, 512, 90, 88);
        var side = new GateFixtures.Drawn().at(320, 700, 90, 20).at(384, 556, 90, 20)
            .at(460, 556, 90, 20).at(512, 512, 90, 20);
        var v = GateFixtures.drawnVectors(flat, trunk, side);
        v.receiving[1] = 0;
        v.end[1] = ChannelVectors.END_JOIN;
        var form = river(flat, v, RiverTable.neutral(v, 1));
        form.header.read.softWaters = true;
        var taper = form.vectors.withMouthTapers(new float[]{144, 0});
        try (var r = new FluvialReader(new StoredForm(form.header, form.tiles, taper))) {
            var scratch = new BlockSample();
            for (int x = 384; x <= 528; x++) {
                var e = RiverEdges.atArc(r, 0, x - 64, scratch);
                assertEquals(-44, e.left(), 1e-9, "at " + x);
                assertEquals(44, e.right(), 1e-9, "at " + x);
                if (Math.abs(x - 512) <= 16) assertEquals(0, e.bedFade);
            }
            assertTrue(RiverEdges.atArc(r, 0, 608, scratch).halfWidth() < 3);
        }
    }

    @Test void anInletKeepsItsArrivalWhileTheBedUpstreamIsUneven() {
        var flat = GateFixtures.flatForm(0, new int[]{88, 40, 118, 88}, 90, 100);
        var line = new GateFixtures.Drawn().at(64, 512, 102, 24).at(704, 512, 100, 24);
        var v = GateFixtures.drawnVectors(flat, line);
        v.end[0] = ChannelVectors.END_LAKE;
        var form = river(flat, v, meander(v.start, v.x, v.z));
        try (var old = reader(form, false, true); var soft = reader(form, true, true)) {
            var before = new BlockSample();
            var after = new BlockSample();
            int changed = 0, arrived = 0;
            for (int x = 160; x <= 694; x++) for (int z = 496; z <= 528; z++) {
                old.sample(x, z, 140, before);
                soft.sample(x, z, 140, after);
                String at = x + ", " + z;
                assertEquals(before.water, after.water, at);
                if (after.landform != BlockSample.CHANNEL) continue;
                if (x < 704 - 1.5 * 24) {
                    if (before.bed != after.bed) changed++;
                    continue;
                }
                assertEquals(before.bed, after.bed, at);
                arrived++;
            }
            assertTrue(changed > 0 && arrived > 500, changed + " changed, " + arrived + " at the inlet");
        }
    }

    @Test void aFixedIslandKeepsFourWetBlocksInTheNarrowerArm() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(64, 512, 100, 24).at(960, 512, 100, 24);
        var v = GateFixtures.drawnVectors(flat, line);
        var table = meander(v.start, v.x, v.z);
        // The stored half width ends at 7 and leaves only five blocks to the nominal right edge.
        // The shores of the island may wander towards the wide arm alone.
        int first = (192 - 64) / RiverTable.ROW_BLOCKS, end = (640 - 64) / RiverTable.ROW_BLOCKS + 1;
        Arrays.fill(table.islandAt, first, end, (byte) (4 / RiverTable.ISLAND_AT_BLOCKS));
        Arrays.fill(table.islandHalf, first, end, (byte) (3 / RiverTable.ISLAND_HALF_BLOCKS));
        Arrays.fill(table.islandTop, first, end, (byte) (1 / RiverTable.FINE_BLOCKS));
        try (var island = reader(river(flat, v, table), true, true)) {
            var out = new BlockSample();
            for (int x = 192; x <= 640; x++) {
                int dry = 0, runs = 0;
                boolean before = false;
                for (int offset = -3; offset <= 11; offset++) {
                    island.sample(x, 512 + offset, 140, out);
                    String at = x + ", offset " + offset;
                    boolean land = Double.isNaN(out.water);
                    if (land) {
                        assertTrue(offset <= 7, at);
                        assertTrue(out.height >= 100, at);
                        dry++;
                        if (!before) runs++;
                    } else assertEquals(100, out.water, at);
                    before = land;
                }
                // Both ends taper over ten blocks.
                if (x >= 202 && x <= 630) {
                    assertEquals(1, runs, "one island at " + x);
                    assertTrue(dry >= 2, dry + " dry columns at " + x);
                }
            }
        }
    }
}
