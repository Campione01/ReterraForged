package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

import static org.junit.jupiter.api.Assertions.*;

class MouthPlanTest {
    static final int SIDE = 48, STEP = 8, FIRST = -SIDE * STEP / 2;
    static final int SEA = 63;
    private static final int COAST = -4;

    @Test void aGapWithoutACentreWinnerKeepsTheHigherStreamsSeal() {
        var land = GateFixtures.flatForm(0, null, 0, 0);
        var lines = GateFixtures.drawnVectors(land,
            new GateFixtures.Drawn().at(354, 480, 63, 3).at(322, 480, 63, 3),
            new GateFixtures.Drawn().at(320, 510, 67, 3).at(320, 482, 67, 3));
        var h = land.header;
        var read = h.read.copy();
        read.softWaters = read.riverTable = read.c4Hydraulics = read.poolLips = read.riffleFronts = true;
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, h.spacing, h.width, h.height, SEA, read);
        var form = new StoredForm(header, land.tiles, lines.withTable(RiverTable.neutral(lines, 1)));
        var cells = new DeltaColumns.Builder();
        cells.put(319, 480, DeltaColumns.encode(DeltaColumns.ARM, -2), 4);
        try (var r = new FluvialReader(form.withDeltas(cells.build(), form.tiles))) {
            var out = new BlockSample();
            r.sampleForPlacement(321, 480, 64, out);
            assertEquals(63, out.water);
            r.sampleForPlacement(320, 481, 64, out);
            assertEquals(67, out.water);
            r.sampleForPlacement(320, 480, 64, out);
            assertEquals(67, out.seal);
            assertFalse(Double.isFinite(out.water));
        }
    }

    @Test void aDryShelfNeedsGroundAtTheMouthAndTheMarkSeesTheSameSea() {
        var site = shoreAt(-80, SEA, 42, SEA, true, new Profile(16, 0, 0, 12, 0));
        var table = RiverTable.neutral(site.form.vectors, 1);
        Arrays.fill(table.barLeft, (byte) 32);
        Arrays.fill(table.causes, (byte) RiverTable.CAUSE_BAR);
        var form = site.form.withRiverTable(table);
        form.header.read.softWaters = true;
        var vectors = form.vectors.withMouthFans(MouthFans.record(0, 140, 0, 0, 16, 42));
        try (var survey = FluvialReader.forVerification(form);
             var reader = FluvialReader.forVerification(new StoredForm(form.header, form.tiles, vectors))) {
            var old = new BlockSample();
            var now = new BlockSample();
            int checked = 0;
            for (int x : new int[]{-24, -16, -8, 0, 8, 16}) {
                for (int z = -10; z <= -2; z++) {
                    survey.sampleForPlacement(x, z, SEA - 12, old);
                    if (old.landform != BlockSample.BANK || old.height != SEA || old.stream != 0) continue;
                    reader.sampleForPlacement(x, z, SEA - 12, now);
                    double share = MouthFans.smooth((x + 24) / 16.0);
                    assertEquals(SEA - 12 * share, now.height, 1e-6);
                    assertEquals(share == 0 ? BlockSample.BANK : BlockSample.SEA, now.landform);
                    if (share > 0) {
                        assertEquals(SEA, now.water);
                        assertEquals(0, now.columnClass);
                        checked++;
                    }
                    FilterMark.read(reader, x, z, SEA - 12, now);
                    assertEquals(share == 0 ? BlockSample.BANK : BlockSample.SEA, now.landform);
                    reader.sampleForPlacement(x, z, SEA, now);
                    assertEquals(BlockSample.BANK, now.landform);
                }
            }
            assertTrue(checked > 0);
        }
    }

    @Test void anEmptySurveyStillHandsTheSubmergedRiffleToTheSeaFloor() {
        var site = shoreAt(-80, SEA, 42, SEA, true, new Profile(16, 0, 0, 8, 0));
        var table = RiverTable.neutral(site.form.vectors, 1);
        Arrays.fill(table.reach, (byte) ColumnClass.PLACE_RIFFLE);
        var form = site.form.withRiverTable(table);
        form.header.read.softWaters = true;
        form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        var survey = new MouthSurvey(site.in, new DeltaMouths(site.in, form));
        survey.add(0, 16, 24, 0, 0, 0, 0);
        var sample = new BlockSample();
        try (var reader = FluvialReader.forVerification(form)) {
            var floor = survey.ends(reader);
            floor.sampleForPlacement(0, 0, SEA - 8, sample);
            assertEquals(SEA - 8, sample.bed);
            survey.terminals(reader, new DeltaColumns.Builder(), new Q4PlacementGate.RillIndex(List.of()), null);
        }
        var published = survey.publish(form);
        try (var reader = FluvialReader.forVerification(published)) {
            reader.sampleForPlacement(0, 0, SEA - 8, sample);
            assertEquals(BlockSample.CHANNEL, sample.landform);
            assertEquals(SEA - 8, sample.bed, "published bed at the surveyed mouth");
            assertArrayEquals(new float[]{0}, published.vectors.mouthTapers());
        }
    }

    @Test void aSubmergedBarOrRiffleLosesItsLiftAtTheMouthOnlyOnMarkedLand() {
        for (int place : new int[]{ColumnClass.PLACE_BAR, ColumnClass.PLACE_RIFFLE}) {
            for (boolean marked : new boolean[]{false, true}) {
                var site = shoreAt(-80, SEA, 42, SEA, true, new Profile(16, 0, 0, 12, 0));
                var table = RiverTable.neutral(site.form.vectors, 1);
                Arrays.fill(table.reach, (byte) place);
                var form = site.form.withRiverTable(table);
                form.header.read.softWaters = marked;
                var vectors = marked ? form.vectors.withMouthFans(MouthFans.record(0, 140, 0, 0, 16, 42)) : form.vectors;
                try (var reader = FluvialReader.forVerification(new StoredForm(form.header, form.tiles, vectors))) {
                    var sample = new BlockSample();
                    double crest = SEA - (place == ColumnClass.PLACE_BAR ? 1 : 3);
                    // The end is x=24. The previous width, from -24 to -8, hands the bed to the sea floor.
                    for (int x : new int[]{-24, -16, -8, 24}) {
                        reader.sampleForPlacement(x, 0, SEA - 12, sample);
                        assertEquals(BlockSample.CHANNEL, sample.landform);
                        assertEquals(SEA, sample.water);
                        double share = marked ? MouthFans.smooth((x + 24) / 16.0) : 0;
                        assertEquals(crest + (SEA - 12 - crest) * share, sample.bed, 1e-6);
                    }
                }
            }
        }
    }

    @Test void obliqueFunnelWidthsFollowTheChordAndTheShoreDoesNotStraighten() {
        oblique(24, 24);
        oblique(33, 12);
    }

    private static void oblique(int a, int b) {
        var site = shore(12, 42, SEA, 0, true);
        double length = Math.hypot(a, b), dx = a / length, dz = b / length;
        var line = site.form.vectors;
        line.x[0] = (float) (24 - 140 * dx);
        line.z[0] = (float) (-140 * dz);
        var in = site.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST,
            (x, z) -> x == 24 + a && z == b ? SEA - 4 : SEA + 1));
        var cells = new DeltaColumns.Builder();
        for (int x = -12; x <= a + 12; x++) {
            for (int z = -16; z <= b + 16; z++) {
                if (x == a && z == b || Math.abs(z * dx - x * dz) >= 6) continue;
                cells.put(24 + x, z, DeltaColumns.encode(DeltaColumns.ARM, -2), 12);
            }
        }
        int before = straight(cells, a, b);
        try (var reader = FluvialReader.forVerification(site.form)) {
            var passage = new MouthPassage(in, reader, new DeltaMouths(in, site.form),
                new Q4PlacementGate.RillIndex(List.of()), cells, 0, 12);
            assertTrue(passage.widen() > 0);
        }
        // Measure perpendicular to the chord over four blocks of arc, sampling both edges in sixteenths.
        for (int back : new int[]{10, 18, 24}) {
            double wet = 0;
            for (int row = 0; row < 64; row++) {
                double along = length - back + (row + .5) / 16 - 2;
                for (int col = -192; col < 192; col++) {
                    double across = (col + .5) / 16;
                    int x = (int) Math.round(along * dx - across * dz);
                    int z = (int) Math.round(along * dz + across * dx);
                    if (DeltaColumns.kind(cells.at(24 + x, z)) == DeltaColumns.ARM) wet++;
                }
            }
            assertEquals(12 + 9.6 * MouthFans.smooth(1 - back / 36.0), wet / 1024, 1, a + "/" + b + " at " + back);
        }
        assertTrue(straight(cells, a, b) <= before);
    }

    private static int straight(DeltaColumns.Builder cells, int a, int b) {
        int longest = 0, last = 0, step = 0, run = 0;
        for (int x = 1; x < a; x++) {
            int z = b + 16;
            while (z > -16 && DeltaColumns.kind(cells.at(24 + x, z)) != DeltaColumns.ARM) z--;
            if (x > 1) {
                run = z - last == step ? run + 1 : 1;
                longest = Math.max(longest, run);
                step = z - last;
            }
            last = z;
        }
        return longest;
    }

    @Test void theCombinedWaveAndTaperStayWithinOneAndAHalfBlocksPerStation() {
        var site = shoreAt(130, SEA, 42, SEA, true, new Profile(85, 0, 0, 12, 0));
        var form = site.form.withRiverTable(RiverTable.neutral(site.form.vectors, 1));
        form.header.read.softWaters = true;
        var taper = new StoredForm(form.header, form.tiles, form.vectors.withMouthTapers(new float[]{144}));
        try (var reader = FluvialReader.forVerification(taper); var ordinary = FluvialReader.forVerification(form)) {
            var scratch = new BlockSample();
            double first = reader.arcAt[1] - 144;
            var upstream = RiverEdges.atArc(ordinary, 0, first, new BlockSample());
            var start = RiverEdges.atArc(reader, 0, first + 1e-7, scratch);
            assertEquals(upstream.left(), start.left(), 2e-7);
            assertEquals(upstream.right(), start.right(), 2e-7);
            assertEquals(upstream.trough(12), start.trough(12), 1e-12);
            assertEquals(upstream.deepFraction(.85), start.deepFraction(.85), 1e-12);
            assertEquals(0, MouthTaper.entry(0));
            assertEquals(0, MouthTaper.entry(1e-8), 1e-12);
            double[] banks = new double[2 * 577];
            for (int i = 0; i <= 576; i++) {
                var section = RiverEdges.atArc(reader, 0, first + i * .25, scratch);
                banks[2 * i] = section.left();
                banks[2 * i + 1] = section.right();
                if (i == 0) continue;
                for (int k = 2 * i; k <= 2 * i + 1; k++) {
                    assertTrue(Math.abs(banks[k] - banks[k - 2]) <= .375 + 1e-10, "quarter-station " + i);
                }
            }
            // Read from the opposite end, across all the cache boundaries.
            for (int i = 576; i >= 0; i--) {
                var section = RiverEdges.atArc(reader, 0, first + i * .25, scratch);
                assertEquals(banks[2 * i], section.left());
                assertEquals(banks[2 * i + 1], section.right());
            }
        }
    }

    @Test void theLastPinMustLeaveAWholeBlockForTheTaper() {
        var profile = new Profile(16, 0, 0, 1.5, 0);
        var site = shoreAt(130, SEA, 42, SEA, true, profile, profile);
        // Both tips are at x = 24. A pin at station 60 protects through station 64.
        site.form.vectors.x[0] = -40.5f;
        site.form.vectors.x[2] = -41;
        var form = site.form.withRiverTable(RiverTable.neutral(site.form.vectors, 1));
        form.header.read.softWaters = true;
        var table = form.vectors.table;
        table.islandHalf[15] = table.islandHalf[table.start[1] + 15] = 1;
        var pending = new BitSet();
        pending.set(0, 2);
        var account = new RiverDeltas.Account() {
            @Override public boolean takeIfFree(long bytes) { return true; }
            @Override public void take(long bytes) {}
        };
        try (var reader = FluvialReader.forVerification(form)) {
            assertArrayEquals(new float[]{0, 1}, MouthTaper.survey(site.in, reader, new DeltaColumns.Builder(),
                new Q4PlacementGate.RillIndex(List.of()), pending, account));
        }
    }

    @Test void aTaperWhoseOriginRoundsToTheEndKeepsTheOrdinaryBanks() {
        var site = shoreAt(130, SEA, 42, SEA, true, new Profile(8, 0, 0, 1.5, 0));
        site.form.vectors.x[0] = -40;
        var form = site.form.withRiverTable(RiverTable.neutral(site.form.vectors, 1));
        form.header.read.softWaters = true;
        var tiny = new StoredForm(form.header, form.tiles, form.vectors.withMouthTapers(new float[]{Float.MIN_VALUE}));
        try (var reader = FluvialReader.forVerification(tiny); var ordinary = FluvialReader.forVerification(form)) {
            var expected = RiverEdges.atArc(ordinary, 0, 64, new BlockSample());
            var actual = RiverEdges.atArc(reader, 0, 64, new BlockSample());
            assertEquals(expected.left(), actual.left());
            assertEquals(expected.right(), actual.right());
        }
    }

    @Test void onlyTheStreamWithADryRimGetsATaper() {
        var site = shoreAt(130, SEA, 42, SEA, true, new Profile(16, 0, 0, 1.5, 0));
        var form = site.form.withRiverTable(RiverTable.neutral(site.form.vectors, 1));
        var table = form.vectors.table;
        table.barLeft[table.rows() - 1] = 35;
        table.causes[table.rows() - 1] = RiverTable.CAUSE_BAR;
        form.header.read.softWaters = true;
        var kept = new Q4PlacementGate.RillIndex(List.of());
        var pending = new BitSet();
        pending.set(0);
        var account = new RiverDeltas.Account() {
            @Override public boolean takeIfFree(long bytes) { return true; }
            @Override public void take(long bytes) {}
        };
        float[] lengths;
        try (var reader = FluvialReader.forVerification(form)) {
            var columns = new DeltaColumns.Builder();
            lengths = MouthTaper.survey(site.in, reader, columns, kept, pending, account);
            assertArrayEquals(new float[]{24}, lengths);
            columns.put(24, 8, DeltaColumns.encode(DeltaColumns.OPEN, -2), 0);
            assertArrayEquals(lengths, MouthTaper.survey(site.in, reader, columns, kept, pending, account));
            columns.put(29, 0, DeltaColumns.encode(DeltaColumns.OPEN, -2), 0);
            assertNull(MouthTaper.survey(site.in, reader, columns, kept, pending, account));
        }
        var tapered = new StoredForm(form.header, form.tiles, form.vectors.withMouthTapers(lengths));
        try (var reader = FluvialReader.forVerification(tapered); var ordinary = FluvialReader.forVerification(form)) {
            double end = reader.arcAt[1];
            assertEquals(0, MouthTaper.fraction(reader, 0, end - 24));
            double half = MouthTaper.fraction(reader, 0, end - 12);
            assertEquals(4.875, MouthTaper.halfWidth(reader, 8, half, 0), 1e-12);
            assertEquals(3, MouthTaper.depth(9, 24, 8));
            double tip = MouthTaper.fraction(reader, 0, end);
            assertEquals(5 * 1.75 / 8, MouthTaper.depth(5, 8, 1.75));
            assertEquals(1, MouthTaper.depth(3, 8, 1.75));
            assertEquals(1.5, MouthTaper.halfWidth(reader, 8, tip, -1));
            assertEquals(2, MouthTaper.halfWidth(reader, 8, tip, 1));
            assertEquals(1.25, MouthTaper.halfWidth(reader, 1.25, tip, 1));

            var scratch = new BlockSample();
            var entry = RiverEdges.atArc(ordinary, 0, end - 24, new BlockSample());
            var start = RiverEdges.atArc(reader, 0, end - 24, scratch);
            assertEquals(entry.left(), start.left());
            assertEquals(entry.right(), start.right());
            boolean wave = false;
            for (int back = 8; back >= 0; back--) {
                var banks = RiverEdges.atArc(reader, 0, end - back, scratch);
                assertEquals(0, banks.fade);
                assertEquals(1, banks.bedFade);
                assertTrue(-banks.left() >= 1.5 && banks.right() >= 1.5);
                if (back == 0) assertTrue(-banks.left() <= 2 && banks.right() <= 2);
                wave |= banks.centre() != 0;
            }
            assertTrue(wave);
            double middle = (end - 12) / end;
            var section = RiverEdges.atArc(reader, 0, end - 12, scratch);
            double core = Math.clamp(3 * section.halfWidth() / 8, 1, 3);
            assertEquals(core, section.trough(3), 1e-12);
            assertEquals(.5 + .25 * Math.min(1, section.halfWidth() / 8), section.deepFraction(.75), 1e-12);
            assertTrue(section.warp(reader, 0, middle, 12, 0));
            assertNotEquals(0, section.warpedOffset);
            assertEquals(section.distance(section.warpedOffset), section.pointDistance(reader, 0, middle, 0, 12, 0));
            core = Math.clamp(3 * section.halfWidth() / 8, 1, 3);
            double row = RiverSection.row(reader.v, reader.arcAt, 0, section.warpedSegment, section.warpedT);
            section.bed(reader.v.table, 0, (int) row, (int) row + 1, row - (int) row);
            double depth = section.depth(section.warpedOffset - section.centre(), section.halfWidth(),
                core, Math.min(core, reader.rp.edgeDepth), false);
            assertEquals(SEA - depth, RiverSection.bed(reader, 0, middle, SEA, 0, 12, 0, scratch), 1e-12);
            reader.sampleForPlacement(24, 0, SEA + 1.5, scratch);
            assertEquals(0, scratch.waterSegment);
            assertEquals(1, scratch.waterParameter);
            assertEquals(SEA, scratch.water);
            assertEquals(SEA - 1, scratch.bed);
            assertEquals(scratch.bed, RiverSection.bed(reader, 0, 1, SEA, 0, 24, 0, scratch));
            reader.sampleForPlacement(24, -1, SEA + 1.5, scratch);
            assertEquals(SEA, scratch.water);
            reader.sampleForPlacement(24, 3, SEA + 1.5, scratch);
            assertFalse(Double.isFinite(scratch.water));
        }
        assertThrows(IllegalArgumentException.class, () -> form.vectors.withMouthTapers(new float[]{25}));
    }

    @Test void theOutsideOfASidewaysInletBecomesMudButItsRouteStaysWet() {
        var site = shore(14, 42, SEA, 0, true);
        try (var reader = FluvialReader.forVerification(site.form)) {
            var bend = new MouthTurn(Math.PI / 2, 18, 1, 14, 11, new MouthBanks(reader, 0, 14), new MouthBed());
            short corner = bend.floor(24, 13, 0, 13, 4, 2, true);
            assertEquals(DeltaColumns.LOWERED, DeltaColumns.kind(corner));
            assertEquals(DeltaColumns.LOWERED, DeltaColumns.kind(bend.floor(6, 3, -18, 3, 4, 2, true)));
            for (int i = 0; i < 18; i++) {
                short code = bend.floor(24 + i, 0, i, 0, 4, 2, true);
                assertFalse(DeltaColumns.flat(DeltaColumns.kind(code)));
            }
            assertEquals(DeltaColumns.OPEN, DeltaColumns.kind(bend.floor(24, 0, 0, 0, 4, 4, false)));
        }
    }

    @Test void aTurnKeepsAnotherStreamsArmEvenWhenItsCoastIsOurEnd() {
        var site = shoreAt(-80, SEA, 42, SEA, true, new Profile(16, 0, 0, 12, 0));
        site.form.header.read.softWaters = true;
        site.form.vectors.x[1] = 0;
        Arrays.fill(site.form.vectors.depth, 1);
        site.in.network.mouthFlare = 1.5;
        var mouths = new DeltaMouths(site.in, site.form);
        var kept = new Q4PlacementGate.RillIndex(List.of());
        short arm = DeltaColumns.encode(DeltaColumns.ARM, -.5);
        try (var reader = FluvialReader.forVerification(site.form)) {
            for (int owner : new int[]{0, 1}) {
                var cells = new DeltaColumns.Builder();
                // The first open sea lies due south at (0,36). The bend crosses (-6,9) halfway.
                for (int z = -36; z < 36; z++) {
                    for (int x = -36; x <= 36; x++) cells.put(x, z, arm, 16);
                }
                cells.from(0, 0, 0, false, owner);
                var passage = new MouthPassage(site.in, reader, mouths, kept, cells, 0, 16);
                passage.widen();
                assertEquals(36, passage.outletDistance());
                assertEquals(owner == 0 ? DeltaColumns.encode(DeltaColumns.ARM, -1) : arm, cells.at(-6, 9));
            }
        }
    }

    @Test void aShoulderCannotTakeAnotherMouthsCell() {
        var site = shore(8, 42, SEA, 0, true);
        site.form.header.read.softWaters = true;
        var in = site.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST,
            (x, z) -> x >= 70 || x >= 24 && (z == 0 || z == 1) ? SEA - 3 : SEA + 1));
        var cells = new DeltaColumns.Builder();
        short saved = DeltaColumns.encode(DeltaColumns.LOWERED, .25);
        cells.put(63, -1, saved, 0);
        cells.from(90, -12);
        var mouths = new DeltaMouths(in, site.form);
        var kept = new Q4PlacementGate.RillIndex(List.of());
        try (var reader = FluvialReader.forVerification(site.form)) {
            assertTrue(new MouthPassage(in, reader, mouths, kept, cells, 0, 14.833 / 1.8).widen() > 0);
            assertEquals(saved, cells.at(63, -1));
            assertTrue(cells.belongs(63, -1, 90, -12));
            assertEquals(0, cells.at(62, -1));
            assertEquals(0, cells.at(63, 0));
            assertEquals(0, cells.at(63, 1));
        }
    }

    @Test void theFunnelFollowsAnExistingTwoBlockInletBeyondTheCutSurvey() {
        double width = 14.833 / 1.8;
        assertEquals(9.6, MouthPassage.opening(12, 1.8), 1e-12);
        assertEquals(0, MouthPassage.opening(6, 1.8));
        assertEquals(0, MouthPassage.opening(24, 1.8));
        var site = shore(8, 42, SEA, 0, true);
        var in = site.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST,
            (x, z) -> x >= 70 || x >= 24 && (z == 0 || z == 1) ? SEA - 3 : SEA + 1));
        var cells = new DeltaColumns.Builder();
        var mouths = new DeltaMouths(in, site.form);
        var kept = new Q4PlacementGate.RillIndex(List.of());
        try (var reader = FluvialReader.forVerification(site.form)) {
            assertTrue(new MouthPassage(in, reader, mouths, kept, cells, 0, width).widen() > 0);
            assertEquals(DeltaColumns.ARM, DeltaColumns.kind(cells.at(63, -1)));
            assertEquals(0, cells.at(63, 0));
            assertEquals(0, cells.at(63, 1));
            assertEquals(0, cells.at(69, -1));
            mouths.ocean().clear();
            var pond = new DeltaColumns.Builder();
            assertEquals(0, new MouthPassage(in, reader, mouths, kept, pond, 0, width).widen());
            assertTrue(pond.isEmpty());

            var wide = site.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST,
                (x, z) -> x >= 46 || x >= 24 && (z == 0 || z == 1) ? SEA - 3 : SEA + 1));
            var bay = new DeltaColumns.Builder();
            assertTrue(new MouthPassage(wide, reader, mouths, kept, bay, 0, width).widen() > 0);
            assertEquals(DeltaColumns.ARM, DeltaColumns.kind(bay.at(42, -1)));
            assertEquals(0, bay.at(42, 0));
            assertTrue(mouths.ocean().isEmpty());
        }
    }

    @Test void theFloodContinuesThroughALongInletUntilItFindsAnOpening() {
        var site = shore(18, 42, SEA, 0, true);
        var in = site.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST,
            (x, z) -> x >= 124 || x >= 24 && z >= -4 && z < 4 ? SEA - 3 : SEA + 1));
        var mouths = new DeltaMouths(in, site.form);
        // Eight blocks across for 100 blocks. The eleven-block disk cannot fit in the bay.
        for (int j = 0; j < SIDE; j++) mouths.ocean().clear(j * SIDE, j * SIDE + (128 - FIRST) / STEP);
        try (var reader = FluvialReader.forVerification(site.form)) {
            var passage = new MouthPassage(in, reader, mouths, new Q4PlacementGate.RillIndex(List.of()),
                new DeltaColumns.Builder(), 0, 18);
            assertTrue(passage.widen() > 0);
            assertEquals(100, passage.outletDistance());
        }
    }

    @Test void aFanCrossesTheSubmergedShelfRimWithoutANewStep() {
        var site = shoreAt(SEA, 42, SEA, true, new Profile(56, 0, 0, 8, 0));
        var cells = new DeltaColumns.Builder();
        for (int x = 48; x < 66; x++) {
            for (int z = -48; z <= 48; z++) {
                double depth = MouthSlope.depth(8, 56, Math.max(0, x - 52), 0);
                cells.put(x, z, DeltaColumns.encode(DeltaColumns.LAND, -depth), 0);
            }
        }
        cells.from(48, 0);
        site.form.header.read.softWaters = true;
        var graded = site.form.withDeltas(cells.build(), site.form.tiles);
        var fans = graded.vectors.withMouthFans(MouthFans.record(0, 48, 0, 0, 56, 42));
        try (var before = FluvialReader.forVerification(graded);
             var after = FluvialReader.forVerification(new StoredForm(graded.header, graded.tiles, fans))) {
            var a = new BlockSample();
            var b = new BlockSample();
            boolean lifted = false;
            for (int ray = 0; ray < 4; ray++) {
                double angle = StrictMath.toRadians(30 * ray);
                int oldY = 0, newY = 0;
                for (int d = 0; d <= 64; d++) {
                    int x = ray == 3 ? 65 : 48 + (int) Math.round(d * StrictMath.cos(angle));
                    int z = ray == 3 ? d - 32 : (int) Math.round(d * StrictMath.sin(angle));
                    before.sampleForPlacement(x, z, 55, a);
                    after.sampleForPlacement(x, z, 55, b);
                    assertEquals(a.water, b.water);
                    assertTrue(b.height >= a.height);
                    if (x == 65 && b.height > a.height) lifted = true;
                    int u = (int) Math.floor(a.height), v = (int) Math.floor(b.height);
                    if (d > 0) assertTrue(Math.abs(newY - v) <= Math.max(1, Math.abs(oldY - u)), x + "," + z);
                    oldY = u;
                    newY = v;
                }
            }
            assertTrue(lifted);
        }
    }

    @Test void aShelfMeetsTheSeaFloorAndStopsAtTheOldTrough() {
        assertEquals(1, MouthSlope.depth(8, 56, 0, 0));
        assertEquals(4.5, MouthSlope.depth(8, 56, 7, 0));
        assertEquals(8, MouthSlope.depth(8, 56, 14, 0));
        assertEquals(8, MouthSlope.depth(8, 12, 6, 0));
        assertTrue(MouthSlope.depth(8, 36, 10, 1) < MouthSlope.depth(8, 36, 10, -1));
        short[] grade = new short[9 * 5], target = new short[grade.length];
        for (int x = 1; x <= 7; x++) {
            grade[18 + x] = 448;
            target[18 + x] = (short) (x == 7 ? 448 : 64);
        }
        MouthSlope.limit(target, grade, new MouthCones(9, grade.length), 9);
        for (int x = 1; x <= 7; x++) assertEquals(x * 64, target[18 + x]);
    }

    @Test void theShelfLiftsADeepBeachOnlyUnderTheNewHeader() {
        var site = shoreAt(SEA, 42, SEA, true, new Profile(56, 0, 0, 8, 0));
        var cells = new DeltaColumns.Builder();
        for (int z = 68; z <= 84; z++) cells.put(48, z, DeltaColumns.encode(DeltaColumns.LAND, 1), 0);
        cells.put(53, 76, DeltaColumns.encode(DeltaColumns.OPEN, -6), 0);
        cells.from(COAST, 0, 56);
        site.form.header.read.softWaters = true;
        try (var reader = FluvialReader.forVerification(site.form)) {
            MouthFloor.finish(site.in, reader, cells, new DeltaMouths(site.in, site.form),
                new Q4PlacementGate.RillIndex(List.of()), null);
        }
        assertEquals(DeltaColumns.LAND, DeltaColumns.kind(cells.at(49, 71)));
        assertTrue(DeltaColumns.aboveSea(cells.at(49, 71)) <= -1);
        assertEquals(DeltaColumns.OPEN, DeltaColumns.kind(cells.at(53, 76)));
        assertEquals(0, cells.at(65, 76));
    }

    /** The sea comes four blocks past the line half-way between the last node of the land and the first of the sea. */
    @Test void theShelfBeginsAtTheWaterAndNotBetweenTheNodes() {
        var site = shoreAt(SEA, 42, SEA, true, new Profile(56, 0, 0, 8, 0));
        site.form.header.read.softWaters = true;
        var in = site.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST, (x, z) -> x >= -8 ? SEA - 6 : SEA + 1.5f));
        assertEquals(HydrologyInput.LAND, in.nodeKind[(76 - FIRST) / STEP * SIDE + (-8 - FIRST) / STEP]);
        var cells = new DeltaColumns.Builder();
        cells.put(10, 76, DeltaColumns.encode(DeltaColumns.OPEN, -6), 0);
        cells.from(COAST, 0, 56);
        try (var reader = FluvialReader.forVerification(site.form)) {
            MouthFloor.finish(in, reader, cells, new DeltaMouths(in, site.form), new Q4PlacementGate.RillIndex(List.of()), null);
        }
        for (int z = 72; z <= 80; z++) {
            double before = 1;
            for (int x = -8; x <= 2; x++) {
                double depth = -DeltaColumns.aboveSea(cells.at(x, z));
                assertTrue(depth >= 1 && depth <= before + 1, x + "/" + z + " lies " + depth + " deep beside " + before);
                before = depth;
            }
        }
    }

    @Test void aFanChangesOnlyTheOwnedSeaFloorInBothReads() {
        var site = shoreAt(SEA, 42, SEA, true, new Profile(24, 0, 0, 12, 0));
        var form = site.form;
        var words = MouthFans.record(0, 48, 0, 0, 56, 42);
        var vectors = form.vectors.withMouthFans(words);
        assertThrows(IllegalArgumentException.class, () -> new StoredForm(form.header, form.tiles, vectors));
        form.header.read.softWaters = true;
        var raised = new StoredForm(form.header, form.tiles, vectors);
        var raw = new BlockSample();
        var placed = new BlockSample();
        try (var reader = FluvialReader.forVerification(raised)) {
            reader.sample(68, 0, 51, raw);
            reader.sampleForPlacement(68, 0, 51, placed);
            assertEquals(BlockSample.SEA, placed.landform);
            assertEquals(SEA, placed.water);
            assertTrue(placed.height > 51 && placed.height <= 54);
            assertEquals(raw.height, placed.height);
            assertEquals(placed.bed, placed.height);
            assertEquals(1, MouthFans.border(reader, 68, 0));
            assertEquals(0, MouthFans.border(reader, FIRST + SIDE * STEP, 0));
        }
    }

    @Test void theColumnsOfAMouthDoNotHoldTheBedOfTheRiver() {
        var site = shoreAt(130, SEA, 42, SEA, true, new Profile(52, 0, 0, 6, 0));
        var form = site.form.withRiverTable(RiverTable.neutral(site.form.vectors, 1));
        form.header.read.softWaters = true;
        for (boolean own : new boolean[]{false, true}) {
            var cells = new DeltaColumns.Builder();
            cells.put(4, 0, DeltaColumns.encode(DeltaColumns.OPEN, -3), 0);
            cells.from(own ? 24 : 48, 0);
            var wet = form.withDeltas(cells.build(), form.tiles);
            var rivers = wet.vectors.withMouthFans(MouthFans.record(0, 90, 0, 0, 90, 42, 52));
            try (var reader = FluvialReader.forVerification(new StoredForm(wet.header, wet.tiles, rivers))) {
                var section = RiverEdges.atArc(reader, 0, reader.arcAt[1] - 24, new BlockSample());
                assertEquals(1, section.fade);
            }
        }
    }

    @Test void aCutStartsWithTheTwoMovingMarginsAndTheRiverTrough() {
        var site = shore(52, 42, SEA, 0, true);
        Arrays.fill(site.form.vectors.depth, 9);
        var form = site.form.withRiverTable(RiverTable.neutral(site.form.vectors, 1));
        form.header.read.softWaters = true;
        var cells = new DeltaColumns.Builder();
        for (int z = -20; z <= 20; z++) {
            for (int x = 25; x <= 76; x++) cells.put(x, z, DeltaColumns.encode(DeltaColumns.OPEN, -4), 0);
        }
        var wet = form.withDeltas(cells.from(24, 0).build(), form.tiles);
        var rivers = wet.vectors.withMouthFans(MouthFans.record(0, 160, 0, 0, 52, 42, 52));
        try (var reader = FluvialReader.forVerification(new StoredForm(wet.header, wet.tiles, rivers))) {
            var sample = new BlockSample();
            for (int z : new int[]{-15, 0, 15}) {
                reader.sampleForPlacement(25, z, SEA - 3, sample);
                double first = RiverSection.mouth(reader, 0, 25, z, z, sample);
                assertEquals(SEA, sample.water);
                assertEquals(first + (4 - first) * MouthFans.smooth(1.0 / 52), SEA - sample.bed, 1e-9);
            }
        }
    }

    @Test void theCutRunsOutOnTheFanButTheRiverRetainsItsOwnSection() {
        var site = shoreAt(SEA, 42, SEA, true, new Profile(24, 0, 0, 8, 0));
        var cells = new DeltaColumns.Builder();
        for (int x = 48; x <= 72; x++) {
            cells.put(x, 0, DeltaColumns.encode(x < 60 ? DeltaColumns.ARM : DeltaColumns.OPEN, -4), 24);
        }
        cells.from(24, 0);
        // Published soft waters carry the table that supplies the bank ring.
        var reach = site.form.withRiverTable(RiverTable.neutral(site.form.vectors, 1));
        reach.header.read.softWaters = true;
        var form = reach.withDeltas(cells.build(), reach.tiles);
        var vectors = form.vectors.withMouthFans(MouthFans.record(0, 72, 0, 0, 56, 42, 24));
        try (var reader = FluvialReader.forVerification(new StoredForm(form.header, form.tiles, vectors))) {
            var sample = new BlockSample();
            for (int x : new int[]{48, 60, 72}) {
                reader.sampleForPlacement(x, 0, SEA - 4, sample);
                assertEquals(SEA, sample.water);
                double lift = vectors.fans.lift(x, 0, SEA - 4, SEA);
                assertTrue(lift > 0);
                assertEquals(SEA - 4 + MouthFans.smooth((x - 48) / 24.0) * lift, sample.height, 1e-6);
            }
            reader.sampleForPlacement(24, 0, SEA - 4, sample);
            assertEquals(BlockSample.CHANNEL, sample.landform);
        }
    }

    @Test void aTurnKeepsTheOldSubmergedPassagePastTheEndOfTheDeepLine() {
        var site = shoreAt(SEA, 42, SEA, true, new Profile(17, 0, 0, 1.25, 0));
        var form = site.form.withRiverTable(RiverTable.neutral(site.form.vectors, 1));
        form.header.read.softWaters = true;
        var cells = new DeltaColumns.Builder();
        cells.turn(24, 0, DeltaColumns.encode(DeltaColumns.OPEN, -3), 24, 0, 10, 17);
        try (var reader = FluvialReader.forVerification(form)) {
            var tongue = MouthTongue.at(reader, 24, 0, 42);
            MouthFloor.finish(site.in, reader, cells, new DeltaMouths(site.in, form),
                new Q4PlacementGate.RillIndex(List.of()), null);
            var water = new BlockSample();
            water.height = SEA - 1.25;
            water.landform = BlockSample.SEA;
            int protectedColumns = 0;
            for (int x = 42; x < 24 + tongue.length; x++) {
                for (int z = -24; z <= 24; z++) {
                    if (tongue.bed(x, z, SEA, water.height, water, null) == 0) continue;
                    short bed = cells.at(x, z);
                    assertEquals(DeltaColumns.OPEN, DeltaColumns.kind(bed));
                    assertTrue(DeltaColumns.aboveSea(bed) <= -1.5);
                    protectedColumns++;
                }
            }
            assertTrue(protectedColumns > 100);
        }
    }

    @Test void aPassageCarriesTheThroatOneThirdOfAWidthIntoTheSurveyedSea() {
        var site = shore(12, 42, SEA, 0, true);
        var form = site.form.withRiverTable(RiverTable.neutral(site.form.vectors, 1));
        form.header.read.softWaters = true;
        var in = site.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST,
            (x, z) -> x >= 42 && x != 47 ? SEA - .75f : SEA + 1));
        var cells = new DeltaColumns.Builder();
        for (int x = 12; x < 42; x++) {
            for (int z = -8; z <= 8; z++) cells.put(x, z, DeltaColumns.encode(DeltaColumns.ARM, -2), 12);
        }
        try (var reader = FluvialReader.forVerification(form)) {
            var passage = new MouthPassage(in, reader, new DeltaMouths(in, form),
                new Q4PlacementGate.RillIndex(List.of()), cells, 0, 12);
            passage.widen();
            assertEquals(18, passage.outletDistance());
            for (int x = 42; x <= 49; x++) {
                for (int z = -3; z <= 3; z++) {
                    short code = cells.at(x, z);
                    assertEquals(x == 47 ? DeltaColumns.ARM : DeltaColumns.OPEN, DeltaColumns.kind(code));
                    assertTrue(DeltaColumns.aboveSea(code) <= -1.5);
                }
            }
        }
    }

    @Test void theLastPoolShoalsAndNarrowsBeforeTheEndOfTheRiverCap() {
        var site = shore(40, 42, SEA, 0, true);
        site.form.header.read.softWaters = true;
        Arrays.fill(site.form.vectors.depth, 8);
        try (var reader = FluvialReader.forVerification(site.form)) {
            var tongue = MouthTongue.at(reader, 24, 0, 42);
            assertNotNull(tongue);
            var section = new MouthBed();
            var water = new BlockSample();
            water.landform = BlockSample.SEA;
            water.height = SEA - 2;
            int previousWidth = 60;
            double previousDepth = 9;
            for (int d : new int[]{-8, 0, 20, 38}) {
                int width = 0;
                double depth = 2;
                for (int z = -30; z <= 30; z++) {
                    short code = tongue.bed(24 + d, z, SEA, water.height, water, section);
                    if (code == 0) continue;
                    width++;
                    depth = Math.max(depth, -DeltaColumns.aboveSea(code));
                }
                assertTrue(depth < previousDepth);
                if (d >= 20) assertTrue(width < previousWidth);
                previousDepth = depth;
                previousWidth = width;
            }
            assertEquals(0, previousWidth);
        }
    }

    /** The river above its last stretch keeps its bed, however near to the line of the mouth it lies. */
    @Test void theRunoutFollowsTheRiverAndNotTheLineOfItsMouth() {
        // A loop that comes back abreast of the mouth, 130 blocks beside it.
        aloneInItsLastStretch(new float[]{140, 130, -60, 130, -60, 0, 24, 0}, 40, 104);
        // A reach that turns into its mouth 16 blocks before the end.
        aloneInItsLastStretch(new float[]{8, 130, 8, 0, 24, 0}, 40, 40);
    }

    /**
     * @param line x and z of each vertex, the last one at the mouth. One column of a delta stands at (nearX, nearZ): its cell lies beside the
     *             river, since a cell also grades the river inside it
     */
    private static void aloneInItsLastStretch(float[] line, int nearX, int nearZ) {
        int width = 20, count = line.length / 2;
        var site = shoreAt(SEA, 42, SEA, true, new Profile(width, 0, 0, 1.5, 2));
        site.form.header.read.softWaters = true;
        float[] x = new float[count], z = new float[count], level = new float[count], depth = new float[count], span = new float[count];
        for (int q = 0; q < count; q++) {
            x[q] = line[2 * q];
            z[q] = line[2 * q + 1];
        }
        Arrays.fill(level, SEA);
        Arrays.fill(depth, 5);
        Arrays.fill(span, width);
        int cells = SIDE * STEP / ChannelVectors.INDEX_CELL, segments = count - 1;
        int[] starts = new int[cells * cells + 1], index = new int[cells * cells * segments];
        Arrays.setAll(starts, i -> i * segments);
        Arrays.setAll(index, i -> i % segments);
        var river = ChannelVectors.of(new int[]{0, count}, x, z, level, depth, span, new int[]{2}, new int[]{-1},
            new byte[]{ChannelVectors.END_OCEAN}, new float[0], new int[0], FIRST, FIRST, cells, cells, starts, index);
        var form = new StoredForm(site.form.header, site.form.tiles, river).withRiverTable(RiverTable.neutral(river, 1));
        var columns = new DeltaColumns.Builder();
        columns.put(nearX, nearZ, DeltaColumns.encode(DeltaColumns.LAND, 1), 0);
        columns.from(24, 0);
        int above = 0, last = 0;
        try (var reader = FluvialReader.forVerification(form)) {
            MouthFloor.finish(site.in, reader, columns, new DeltaMouths(site.in, form), new Q4PlacementGate.RillIndex(List.of()), null);
            var sample = new BlockSample();
            double end = reader.arcAt[count - 1];
            for (int bz = -40; bz <= 160; bz++) for (int bx = -20; bx <= 100; bx++) {
                reader.sampleForPlacement(bx, bz, MouthPlan.base(site.in, bx, bz), sample);
                if (sample.landform != BlockSample.CHANNEL) continue;
                int q = sample.waterSegment;
                double back = end - reader.arcAt[q] - sample.waterParameter * (reader.arcAt[q + 1] - reader.arcAt[q]);
                short code = columns.at(bx, bz);
                // The runout dies away over 1.2 widths of river. Grading may go on from there by a block a column.
                if (back > 1.2 * width + 4) {
                    assertEquals(0, code, bx + "/" + bz + ", " + back + " blocks up the river");
                    above++;
                } else if (code != 0) last++;
            }
        }
        assertTrue(above > 500 && last > 100, above + " columns above the last stretch, " + last + " written in it");
    }

    @Test void aShallowRiffleMeetsTheTrunkOverMoreThanAWidth() {
        double before = 1.35, after = 6.1, width = 23;
        assertEquals(before, MouthBed.joined(before, after, 0, width));
        assertEquals(after, MouthBed.joined(before, after, 1.35 * width, width), 1e-12);
        double last = before;
        for (int i = 1; i <= 32; i++) {
            double depth = MouthBed.joined(before, after, i, width);
            assertTrue(depth >= last && depth - last < .25);
            last = depth;
        }
    }

    @Test void theSmallMouthHasRoomForSedimentAboveAFlatShelf() {
        var site = shoreAt(SEA, 42, SEA, true, new Profile(13, 0, 0, 4, 0));
        site.form.header.read.softWaters = true;
        var survey = new MouthSurvey(site.in, new DeltaMouths(site.in, site.form));
        survey.add(0, 13, 24, 0, 0, 100_000, 0);
        var fans = survey.publish(site.form).vectors.fans;
        assertEquals(1, fans.words.length / MouthFans.WORDS);
        int x = fans.words[0], z = fans.words[1];
        assertTrue(Float.intBitsToFloat(fans.words[6]) >= 1);
        assertTrue(fans.lift(x + 13, z, SEA - 4, SEA) > 0);
    }

    /** @param blocks missing from the river's catchment. A sixtieth of them is laid down before its mouth */
    private static MouthFans deposits(double slope, double blocks) {
        var site = shoreAt(SEA, 42, SEA, true, new Profile(40, slope, 0, 8, 0));
        site.form.header.read.softWaters = true;
        site.rivers.sediment()[0] = blocks;
        var mouths = new DeltaMouths(site.in, site.form);
        mouths.find(site.rivers);
        var survey = new MouthSurvey(site.in, mouths);
        try (var reader = FluvialReader.forVerification(site.form); var workers = new RowParallel(1)) {
            MouthPlan.lay(site.in, site.form, reader, site.rivers, new DeltaColumns.Builder(), mouths,
                new Q4PlacementGate.RillIndex(List.of()), new BitSet(), workers, bytes -> {}, survey);
        }
        return survey.publish(site.form).vectors.fans;
    }

    private static double blocks(MouthFans fans) {
        double sum = 0;
        for (int z = -200; z <= 200; z++) for (int x = -200; x <= 200; x++) sum += fans.lift(fans.words[0] + x, fans.words[1] + z, 0, SEA);
        return sum;
    }

    @Test void aRiverLaysDownTheSandItBringsAndOnlyBeforeALowCoast() {
        // Twice the sand, twice the deposit. Its uneven rim holds the volume to within a third.
        double poor = blocks(deposits(0, 3e7)), rich = blocks(deposits(0, 6e7));
        assertTrue(poor > 1500 && poor < 6000, "a deposit of " + poor);
        assertEquals(2, rich / poor, .6);
        assertNull(deposits(0, 1e6), "too little for a block of thickness");
        assertNull(deposits(0.08, 6e7), "a steep coast");
    }

    @Test void positiveRunoutOnAnyArmSetsOneChargedBitPerStream() {
        var land = GateFixtures.flatForm(0, null, 0, 0);
        var lines = new GateFixtures.Drawn[129];
        Arrays.setAll(lines, i -> new GateFixtures.Drawn().at(32, 4 * i, 63, 10).at(64, 4 * i, 63, 10));
        var words = MouthFans.record(63, 88, 504, 0, 24, 42, 4);
        var two = new MouthFans(words, GateFixtures.drawnVectors(land, Arrays.copyOf(lines, 128)));
        var rivers = GateFixtures.drawnVectors(land, lines);
        var three = new MouthFans(words, rivers);
        assertEquals(AdaptiveLeaves.arrayBytes(24) - AdaptiveLeaves.arrayBytes(16), three.bytes() - two.bytes());
        var arms = Arrays.copyOf(words, 3 * MouthFans.WORDS);
        System.arraycopy(MouthFans.record(128, 90, 512, 0, 24, 43, 5), 0, arms, MouthFans.WORDS, MouthFans.WORDS);
        System.arraycopy(MouthFans.record(128, 92, 512, 0, 24, 44), 0, arms, 2 * MouthFans.WORDS, MouthFans.WORDS);
        var fans = new MouthFans(arms, rivers);
        assertTrue(fans.continues(63));
        assertTrue(fans.continues(128));
        assertFalse(fans.continues(0));
        assertFalse(three.continues(128));
    }

    @Test void aFanKeepsTheOldFloorAtBothEndsAndNeverBuildsABeach() {
        var rivers = shore(24, 42, SEA, 0, true).form.vectors;
        for (int width : new int[]{16, 24, 30, 56, 100}) {
            var words = MouthFans.record(0, 0, 0, 0, width, 42);
            double reach = Math.clamp(1.4 * width, 25, 130);
            assertEquals(reach, Float.intBitsToFloat(words[4]), 1e-5);
            // The centre moved .35 R and the three wavelengths can add .35 R.
            int radius = (int) Math.ceil(1.70 * reach);
            var fan = new MouthFans(words, rivers);
            assertEquals(0, fan.lift(radius, 0, 45, SEA));
            assertEquals(0, fan.lift(-(int) Math.ceil(reach), 0, 45, SEA));
            assertTrue(fan.lift(-1, 1, 45, SEA) > 0);
            assertTrue(fan.lift(0, 0, 45, SEA) > 0);
            double thickness = Float.intBitsToFloat(words[6]);
            assertTrue(fan.lift(radius / 2, 0, 45, SEA) > 0);
            for (int x = 1; x < radius; x++) {
                for (double base = 54; base <= 62; base += .25) {
                    double lift = fan.lift(x, 0, base, SEA);
                    assertTrue(lift >= 0 && lift <= Math.max(0, SEA - 1.5 - base));
                    // The same sediment covers every underlying relief up to the sea cap.
                    double layer = fan.lift(x, 0, 40, SEA);
                    double p = .866 * x, q = -.5 * x;
                    double local = thickness + .20 * ShoreCurve.noise(42 + 1613, p, q, 25)
                        + .15 * ShoreCurve.noise(42 + 1627, p, q, 11);
                    assertTrue(layer <= local + 1e-12);
                    if (x == Math.round(.35 * reach)) assertEquals(local, layer, 1e-12);
                    assertEquals(Math.min(layer, Math.max(0, SEA - 1.5 - base)), lift, 1e-12);
                }
            }
            assertThrows(IllegalArgumentException.class, () -> new MouthFans(Arrays.copyOf(words, 11), rivers));
        }
    }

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
    record Shore(HydrologyInput in, StoredForm form, RiverDeltas.Rivers rivers) {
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

    record Profile(int width, double slope, double tilt, double depth, double bend) {}

    private static Shore shore(int seed, float water, boolean ownSea, Profile... banks) {
        return shoreAt(SEA, seed, water, ownSea, banks);
    }

    private static Shore shoreAt(double sea, int seed, float water, boolean ownSea, Profile... banks) {
        return shoreAt(COAST, sea, seed, water, ownSea, banks);
    }

    static Shore shoreAt(int coast, double sea, int seed, float water, boolean ownSea, Profile... banks) {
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
        assertTrue(result.cellCount() <= 1 + MouthPlan.maxCells(shore.rivers, shore.form.header.read.softWaters));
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

    /** Where the coast lies slantwise the bank of a funnel meets it on each side, however far out that is. It never ends inside the land. */
    @Test void aFunnelRunsOutIntoTheShoreOfEachSide() {
        int seed = 1;
        // Without a spit before it.
        while (Math.abs(MouthPlan.drift(COAST, 0, seed)) >= 1.0 / 3) seed++;
        for (double tilt : new double[]{1, 2, 3, -1, -2, -3}) {
            // Without tidal creeks, which would join the bed.
            for (int width : new int[]{16, 19}) {
                var site = shore(width, seed, SEA, 0, true, tilt);
                site.form.header.read.softWaters = true;
                var result = site.lay();
                assertNotNull(result);
                // The side on which the coast goes on beside the outlet.
                int hand = tilt > 0 ? 1 : -1;
                int[] banks = new int[110];
                for (int i = 0; i < banks.length; i++) {
                    int x = COAST - 60 + i, bank = 0;
                    while (bank < 60 && (bank < width / 2 || DeltaColumns.kind(result.at(x, hand * bank)) == DeltaColumns.ARM
                        || MouthPlan.base(site.in, x, hand * bank) < SEA)) bank++;
                    banks[i] = bank;
                    if (i >= 6) {
                        assertTrue(banks[i - 6] - bank <= 6, "coast " + tilt + ", width " + width + ": the bank falls back from " + banks[i - 6] + " to " + bank
                            + " before " + x + ", " + Arrays.toString(banks));
                    }
                }
            }
        }
    }

    /** The tide makes a funnel, and it comes up as far as the river stands level with the sea. */
    @Test void aFunnelBeginsWhereTheRiverHasComeDownToTheSea() {
        for (int width : new int[]{16, 24, 30}) {
            for (double widths : new double[]{1.5, 3, 5}) {
                if (widths * width > 130) continue;
                var site = shore(width, 2, SEA, 0, true);
                site.form.header.read.softWaters = true;
                // So far up the river stands a whole block above the sea, from there down it falls evenly.
                double tide = COAST - widths * width, fall = 168 / (24 - tide);
                site.form.vectors.water[0] = (float) (SEA + fall);
                var form = site.finished();
                String name = "width " + width + ", the sea reaches " + widths + " widths up: ";
                try (var reader = FluvialReader.forVerification(form)) {
                    var out = new BlockSample();
                    int n = 160;
                    int[] top = new int[n * n];
                    byte[] what = new byte[n * n];
                    for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
                        int x = 20 - n + i, z = j - n / 2;
                        reader.sampleForPlacement(x, z, MouthPlan.base(site.in, x, z), out);
                        if (!Double.isFinite(out.water)) continue;
                        top[j * n + i] = (int) Math.floor((float) out.water);
                        what[j * n + i] = (byte) (out.landform == BlockSample.CHANNEL ? 1 : 2);
                    }
                    int open = 0, last = 0;
                    for (int j = 1; j < n - 1; j++) for (int i = 1; i < n - 1; i++) {
                        int at = j * n + i, x = 20 - n + i, z = j - n / 2;
                        for (int step : new int[]{1, n}) {
                            int a = at - step, b = at + step;
                            assertFalse(what[at] + what[b] == 3 && top[at] != top[b],
                                name + "river water stands at " + top[at] + " beside " + top[b] + " at " + x + "/" + z);
                            assertFalse(what[at] == 0 && what[a] + what[b] == 3, name + "one row of dry ground between river and funnel at " + x + "/" + z);
                        }
                        if (x == COAST - width / 2 && what[at] == 2) open++;
                        if (x < tide - 4 && what[at] == 2) last++;
                    }
                    assertEquals(0, last, name + "columns of the funnel above that");
                    assertTrue(open >= 2, name + "columns of the funnel half a width before the coast: " + open);
                }
            }
        }
    }

    @Test void theTraceIncludesTheOuterFlatAndItsNeighboursAtFullSwing() {
        var shore = shore(16, 2, SEA, 0, true);
        var trace = new MouthPlanTrace(shore.form.vectors, 0, 0, COAST, 0, 16, 128, .48, .64, true);
        double edge = trace.half(1, .8) + RiverEdges.amplitude(16) + 1.8 + trace.flat(0, .8);
        assertEquals(33.292, edge, 1e-10);
        int[] queue = new int[256 * 128];
        trace.trace(-192, -64, 256, queue);
        for (int z = 32; z <= Math.floor(edge) + 1; z++) {
            assertNotEquals(0, queue[(64 + z) * 256 + COAST + 192]);
            assertNotEquals(0, queue[(64 - z) * 256 + COAST + 192]);
        }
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
        assertTrue(result.cellCount() <= MouthPlan.maxCells(shore.rivers, shore.form.header.read.softWaters));

        var trace = new MouthPlanTrace(shore.form.vectors, 0, 0, COAST, 0, 24, 140, 0.74, 1.10, false);
        int stride = 320, x0 = -208, z0 = -96;
        int[] queue = new int[stride * 192];
        trace.trace(x0, z0, stride, queue);
        for (int inland : new int[] {0, 40, 90, 140}) {
            int x = COAST - inland;
            int entry = queue[(10 - z0) * stride + x - x0];
            assertNotEquals(0, entry);
            double t = trace.inland(entry, x, 10);
            double distance = Math.abs(trace.beside(entry, x, 10) - trace.shift(t, ShoreCurve.fade(t - 1, 1), 1));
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

    @Test void everyDrawnMouthHasAGradedFloorAndNoThinBank() {
        int[] widths = {8, 12, 16, 20, 24, 32, 40, 41, 10, 14, 19, 26, 30, 35, 38, 40};
        var banks = new Profile[widths.length];
        Arrays.setAll(banks, i -> new Profile(widths[i], 0, 0, 1.5, 0));
        var shore = shore(3, SEA, true, banks);
        var form = shore.finished();
        var delta = form.vectors.deltas;
        try (var reader = FluvialReader.forVerification(form)) {
            var sample = new BlockSample();
            int[] north = new int[-2 * FIRST];
            for (int m = 0; m < widths.length; m++) {
                int centre = m * SIDE * STEP;
                int n = -2 * FIRST;
                boolean[] water = new boolean[n * n];
                int edges = 0;
                Arrays.fill(north, 0);
                for (int z = centre + FIRST + 8; z < centre - FIRST - 8; z++) {
                    int west = 0;
                    for (int x = FIRST + 8; x < -FIRST - 8; x++) {
                        reader.sampleForPlacement(x, z, MouthPlan.base(shore.in, x, z), sample);
                        int bed = Double.isFinite(sample.water) ? (int) Math.floor(sample.height) : 0;
                        water[(z - centre - FIRST) * n + x - FIRST] = bed != 0;
                        if (bed != 0 && (delta.at(x, z) != 0 || delta.at(x - 1, z) != 0 || delta.at(x, z - 1) != 0)) {
                            if (west != 0) assertTrue(Math.abs(bed - west) <= 1, x + "," + z);
                            if (north[x - FIRST] != 0) assertTrue(Math.abs(bed - north[x - FIRST]) <= 1, x + "," + z);
                            edges++;
                        }
                        west = north[x - FIRST] = bed;
                    }
                }
                assertTrue(edges > 0, "mouth " + m);
                checkBanks(water, n, m);
            }
        }
    }

    private static void checkBanks(boolean[] water, int n, int mouth) {
        for (int facing : new int[]{1, n}) {
            int step = facing == 1 ? n : 1;
            for (int j = 9; j < n - 9; j++) {
                int thin = 0;
                for (int k = 9; k < n - 9; k++) {
                    int i = j * facing + k * step;
                    thin = !water[i] && water[i + facing] && water[i - facing] ? thin + 1 : 0;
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
        assertTrue(result.cellCount() <= MouthPlan.maxCells(shore.rivers, shore.form.header.read.softWaters));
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

    @Test void parallelMouthCellsVisitTheSameGroundAndSeaAsTheSerialSurvey() {
        var shore = shore(24, 3, SEA, 0, false);
        record Query(int x, int z, boolean sea) {}
        var scalar = new java.util.HashSet<Query>();
        var batched = java.util.concurrent.ConcurrentHashMap.<Query>newKeySet();
        class Ground implements RiverDeltas.ParallelSeaFloor, RiverDeltas.ShoreColumns {
            @Override public float height(int x, int z) {
                scalar.add(new Query(x, z, false));
                return (float) MouthPlan.base(shore.in, x, z);
            }
            @Override public float seaHeight(int x, int z) {
                scalar.add(new Query(x, z, true));
                return SEA - 8 + ((x + 3 * z) & 3);
            }
            @Override public RiverDeltas.ShoreColumns pointSampler() { return new Ground(); }
            @Override public void heights(int[] x, int[] z, int n, float[] out) {
                for (int i = 0; i < n; i++) {
                    assertTrue(batched.add(new Query(x[i], z[i], false)));
                    out[i] = (float) MouthPlan.base(shore.in, x[i], z[i]);
                }
            }
            @Override public void seaHeights(int[] x, int[] z, int n, float[] out) {
                for (int i = 0; i < n; i++) {
                    assertTrue(batched.add(new Query(x[i], z[i], true)));
                    out[i] = SEA - 8 + ((x[i] + 3 * z[i]) & 3);
                }
            }
        }
        var in = shore.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST, new Ground()))
            .withSeaOwner((x, z) -> true);
        try (var reader = FluvialReader.forVerification(shore.form); var workers = new RowParallel(4)) {
            var mouths = new DeltaMouths(in, shore.form);
            var kept = new Q4PlacementGate.RillIndex(List.of());
            var serial = new DeltaColumns.Builder();
            var parallel = new DeltaColumns.Builder();
            for (var cells : List.of(serial, parallel)) {
                cells.put(-16, 32, DeltaColumns.encode(DeltaColumns.OPEN, -2), 0);
                cells.put(48, 64, DeltaColumns.encode(DeltaColumns.OPEN, -1), 0);
                cells.from(COAST, 0);
                MouthFloor.finish(in, reader, cells, mouths, kept, null, cells == serial ? null : workers);
            }
            assertTrue(batched.size() > 2048);
            assertEquals(scalar, batched);
            var expected = serial.build();
            var actual = parallel.build();
            assertArrayEquals(expected.cells(), actual.cells());
            assertArrayEquals(expected.columns(), actual.columns());
            assertArrayEquals(expected.widths(), actual.widths());
        }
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

    /** A shoal of one column in a sea eight deep: the floor falls away from it the same in every direction, in parts of a block. */
    @Test void theFloorFallsWithTheRealDistanceFromAShoal() {
        class Sea implements TerraceDrainage.HeightSource, RiverDeltas.SeaFloor {
            @Override public float height(int x, int z) { return Float.NaN; }
            @Override public float seaHeight(int x, int z) { return SEA - 8; }
        }
        var shore = shore(24, 3, SEA, 0, false);
        var in = shore.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST, new Sea()))
            .withSeaOwner((x, z) -> true);
        var cells = new DeltaColumns.Builder();
        cells.put(56, 72, DeltaColumns.encode(DeltaColumns.OPEN, -1), 0);
        cells.from(COAST, 0);
        try (var reader = FluvialReader.forVerification(shore.form)) {
            MouthFloor.finish(in, reader, cells, new DeltaMouths(in, shore.form),
                new Q4PlacementGate.RillIndex(List.of()), null);
        }
        for (int dz = -9; dz <= 9; dz++) for (int dx = -9; dx <= 9; dx++) {
            short code = cells.at(56 + dx, 72 + dz);
            double depth = code == 0 ? 8 : -DeltaColumns.aboveSea(code);
            assertEquals(Math.min(8, 1 + Math.hypot(dx, dz)), depth, 1.5 * DeltaColumns.HEIGHT_QUANTUM, dx + "/" + dz);
        }
    }

    @Test void theShelfAtANewShoreMeetsTheBedAcrossTheLastSurveyedCell() {
        var shore = shoreAt(COAST, SEA, 3, SEA, true, new Profile(24, 0, 0, 8, 0));
        shore.form.header.read.softWaters = true;
        shore.form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        var in = shore.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST, (x, z) -> (float) (SEA -
            Math.clamp(Math.min(3 * (x - 63) - 0.5, Math.min(2.5 * (z - 67), 104 - z)), -1, 20))));
        var cells = new DeltaColumns.Builder();
        cells.put(63, 77, DeltaColumns.encode(DeltaColumns.ARM, -1), 24);
        cells.from(COAST, 0, 56, true);
        try (var reader = FluvialReader.forVerification(shore.form)) {
            MouthFloor.finish(in, reader, cells, new DeltaMouths(in, shore.form), new Q4PlacementGate.RillIndex(List.of()), null);
        }
        assertEquals(0, cells.at(96, 75), "the outside floor is natural");
        short edge = cells.at(95, 75);
        double depth = edge == 0 ? 20 : -DeltaColumns.aboveSea(edge);
        assertEquals(19, depth, DeltaColumns.HEIGHT_QUANTUM, "one block above the outside bed");
    }

    @Test void aShoalGradesPastTheCellEdgeWhenTheSurveyIsDeeperThanTheLattice() {
        var shore = shoreAt(COAST, SEA, 3, SEA, true, new Profile(24, 0, 0, 8, 0));
        shore.form.header.read.softWaters = true;
        shore.form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        var in = shore.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST, (x, z) -> SEA - 22));
        var cells = new DeltaColumns.Builder();
        cells.put(63, 72, DeltaColumns.encode(DeltaColumns.OPEN, -1), 0);
        cells.from(COAST, 0);
        try (var reader = FluvialReader.forVerification(shore.form)) {
            MouthFloor.finish(in, reader, cells, new DeltaMouths(in, shore.form), new Q4PlacementGate.RillIndex(List.of()), null);
        }
        for (int x = 63; x <= 85; x++) {
            short code = cells.at(x, 72);
            double depth = code == 0 ? 22 : -DeltaColumns.aboveSea(code);
            assertEquals(Math.min(22, 1 + x - 63), depth, DeltaColumns.HEIGHT_QUANTUM, "depth at " + x);
        }
    }

    /** One block down for each block out takes forty blocks to a floor that lies so deep, not the sixteen of a cell. */
    @Test void aFrontBeforeDeepWaterRunsAllTheWayDown() {
        class Sea implements TerraceDrainage.HeightSource, RiverDeltas.SeaFloor {
            @Override public float height(int x, int z) { return Float.NaN; }
            @Override public float seaHeight(int x, int z) { return SEA - 40; }
        }
        var shore = shore(24, 3, SEA, 0, false);
        for (int n = 0; n < shore.in.nodeKind.length; n++) {
            if (shore.in.nodeKind[n] == HydrologyInput.OCEAN) shore.in.baseElevation[n] = SEA - 40;
        }
        var in = shore.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST, new Sea()))
            .withSeaOwner((x, z) -> true);
        var cells = new DeltaColumns.Builder();
        cells.put(56, 72, DeltaColumns.encode(DeltaColumns.OPEN, -1), 0);
        cells.from(COAST, 0);
        try (var reader = FluvialReader.forVerification(shore.form)) {
            MouthFloor.finish(in, reader, cells, new DeltaMouths(in, shore.form),
                new Q4PlacementGate.RillIndex(List.of()), null);
        }
        for (int d = 1; d <= 44; d++) {
            for (short code : new short[]{cells.at(56 + d, 72), cells.at(56, 72 + d)}) {
                double depth = code == 0 ? 40 : -DeltaColumns.aboveSea(code);
                assertEquals(Math.min(40, 1 + d), depth, 1.5 * DeltaColumns.HEIGHT_QUANTUM, d + " blocks out");
            }
        }
    }

    /** South of the shoal the sea floor falls two blocks for each block out by itself. Only the ramp of the shoal lies on it. */
    @Test void theSeaFloorKeepsItsOwnSlopeBesideAFront() {
        class Sea implements TerraceDrainage.HeightSource, RiverDeltas.SeaFloor {
            static double depth(int z) { return Math.clamp(8 + 2 * (z - 76), 8, 40); }
            @Override public float height(int x, int z) { return Float.NaN; }
            @Override public float seaHeight(int x, int z) { return (float) (SEA - depth(z)); }
        }
        var shore = shore(24, 3, SEA, 0, false);
        for (int n = 0; n < shore.in.nodeKind.length; n++) {
            if (shore.in.nodeKind[n] == HydrologyInput.OCEAN) shore.in.baseElevation[n] = (float) (SEA - Sea.depth(FIRST + n / SIDE * STEP));
        }
        var in = shore.in.withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST, new Sea()))
            .withSeaOwner((x, z) -> true);
        var cells = new DeltaColumns.Builder();
        cells.put(56, 72, DeltaColumns.encode(DeltaColumns.OPEN, -1), 0);
        cells.from(COAST, 0);
        try (var reader = FluvialReader.forVerification(shore.form)) {
            MouthFloor.finish(in, reader, cells, new DeltaMouths(in, shore.form),
                new Q4PlacementGate.RillIndex(List.of()), null);
        }
        for (int z = 56; z <= 120; z++) for (int x = 20; x <= 100; x++) {
            short code = cells.at(x, z);
            double depth = code == 0 ? Sea.depth(z) : -DeltaColumns.aboveSea(code);
            assertEquals(Math.min(Sea.depth(z), 1 + Math.hypot(x - 56, z - 72)), depth, 1.5 * DeltaColumns.HEIGHT_QUANTUM, x + "/" + z);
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
