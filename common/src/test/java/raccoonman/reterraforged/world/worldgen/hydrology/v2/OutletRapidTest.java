package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OutletRapidTest {
    private static final float LEVEL = 81.5f;

    @Test
    void aHeldLipStillReservesTheTributaryThatEndsOnIt() {
        var f = reach(true, true, 50, false);
        var outlet = new GateFixtures.Drawn().at(320, 480, LEVEL, 50)
            .to(344, 480, LEVEL, 50, 24).to(356, 480, LEVEL - 2, 50, 6)
            .to(448, 480, LEVEL - 2, 50, 92);
        var arm = new GateFixtures.Drawn().at(344, 416, LEVEL + 1, 8).to(344, 480, LEVEL, 8, 8);
        var v = GateFixtures.drawnVectors(f, outlet, arm);
        v.receiving[1] = 0;
        v.end[1] = ChannelVectors.END_JOIN;
        var table = RiverTable.neutral(v, f.header.read.freeboard);
        table.reach[0] = ColumnClass.PLACE_ROCK;
        try (var joined = new FluvialReader(new StoredForm(f.header, f.tiles, v.withTable(table)));
             var alone = new FluvialReader(f)) {
            int row = 24 / RiverTable.ROW_BLOCKS;
            assertTrue(StepFront.held(joined.derived().fronts()[row]));
            assertNull(at(joined, 28));
            assertNotNull(at(alone, 28));
            assertNotNull(at(joined, 48));
        }
    }

    @Test
    void aSteepOutletCarriesItsBedRoundTheFallAndReturnsToTheSamePool() {
        var f = reach(true, true, 50, false);
        for (int q = 0; q < f.vectors.x.length; q++) {
            f.vectors.water[q] = f.vectors.x[q] <= 344 ? LEVEL : LEVEL - 12;
        }
        try (var r = new FluvialReader(f)) {
            var hit = new BlockSample();
            var edges = new RiverEdges();
            double low = 0, high = 0;
            for (int across = -10; across <= 10; across++) {
                double previous = 0;
                for (int x = 20; x < 32; x++) {
                    int q = segment(r, x);
                    hit.waterSegment = q;
                    hit.waterParameter = RiverEdges.fraction(r, q, x);
                    double row = RiverSection.row(r.v, r.arcAt, 0, q, hit.waterParameter);
                    int code = RiffleFront.move(r, 0, row, across, 320 + x, 480 + across, hit, edges);
                    assertEquals(StepFront.WATER, code);
                    double moved = RiverSection.row(r.v, r.arcAt, 0, hit.waterSegment, hit.waterParameter);
                    assertEquals(moved, row + edges.bedShift, 1e-8);
                    assertTrue(moved >= previous && moved < 8);
                    if (x == 20) assertEquals(5, moved);
                    previous = moved;
                    low = Math.min(low, edges.bedShift);
                    high = Math.max(high, edges.bedShift);
                }
            }
            assertTrue(high - low > 1);
        }
    }

    @Test
    void aWideOutletKeepsTheContactAndSetsNoStoneIntoIt() {
        try (var r = new FluvialReader(reach(true, true, 50, false))) {
            var sample = new BlockSample();
            int held = 0;
            for (int x = 320; x < 368; x++) {
                int q = segment(r, x - 320);
                double t = (x - 320 - r.arcAt[q]) / (r.arcAt[q + 1] - r.arcAt[q]);
                double row = RiverSection.row(r.v, r.arcAt, 0, q, t);
                if (!StepFront.held(r.derived().fronts()[(int) row])) continue;
                for (int d = -24; d <= 24; d++) {
                    sample.waterSegment = q;
                    sample.waterParameter = t;
                    assertEquals(0, RiffleFront.move(r, 0, row, d, x, 480 + d, sample));
                    assertEquals(q, sample.waterSegment);
                    assertEquals(t, sample.waterParameter);
                    held++;
                }
            }
            assertTrue(held > 0);
        }
    }

    @Test
    void bothDropsShareOneOffCentreOpeningWithoutMovingTheWaterProjection() {
        try (var r = new FluvialReader(reach(true, true, 34, false))) {
            assertNull(at(r, 0));
            assertNull(at(r, 100));
            var lead = at(r, 16);
            var tail = at(r, 54);
            assertNotNull(lead);
            assertNotNull(tail);
            assertTrue(lead.weight() > 0 && lead.weight() < 1);
            assertTrue(tail.weight() > 0 && tail.weight() < 1);
            // The drops are at 27 and 33. Only the short ledge holds the full contraction.
            assertTrue(at(r, 25).weight() < 1);
            assertTrue(at(r, 36).weight() < 1);
            for (int arc = 26; arc <= 35; arc++) {
                int q = segment(r, arc);
                double t = (arc - r.arcAt[q]) / (r.arcAt[q + 1] - r.arcAt[q]);
                double level = r.effectiveLevel(q, t);
                var slot = at(r, arc);
                assertNotNull(slot);
                assertEquals(1, slot.weight());
                assertEquals(81, slot.upper());
                assertTrue(slot.right() - slot.left() >= 0.30 * 34);
                assertTrue(slot.right() - slot.left() <= 0.45 * 34);
                int count = 0;
                for (int offset = -17; offset <= 17; offset++) {
                    if (slot.shoulder(offset)) {
                        assertEquals(78, slot.bed(320 + arc, 480 + offset, offset, 78));
                    } else {
                        assertTrue(slot.bed(320 + arc, 480 + offset, offset, 78) < 78);
                        count++;
                    }
                }
                assertTrue(count >= 10 && count <= 15);
                assertEquals(81, slot.bankTop(79, 82, 80, 0, 3));
                assertEquals(83, slot.bankTop(79, 82, 83, 2, 1));
                assertEquals(level, r.effectiveLevel(q, t));
            }
        }
    }

    @Test
    void theDrySideMeetsTheBackOfTheRockWithoutATrench() {
        var form = reach(true, true, 34, false);
        java.util.Arrays.fill(form.vectors.table.bankLeft, (byte) RiverTable.BANK_AS_GROUND);
        java.util.Arrays.fill(form.vectors.table.bankRight, (byte) RiverTable.BANK_AS_GROUND);
        try (var r = new FluvialReader(form)) {
            var out = new BlockSample();
            int x = 350, q = segment(r, 30);
            double t = (30 - r.arcAt[q]) / (r.arcAt[q + 1] - r.arcAt[q]);
            var banks = RiverEdges.at(r, q, t, out);
            var slot = OutletRapid.section(r, 0, q, t, banks.left(), banks.right());
            assertNotNull(slot);
            int side = slot.left() - banks.left() > banks.right() - slot.right() ? -1 : 1;
            int z = 480 + side * 18;
            var window = ChannelWindow.at(r, x, z, ColumnComposer.channelCell(r.v, x, z), out);
            window.nearest = q;
            window.nearestT = t;
            double previous = 0;
            for (int d = 0; d <= 24; d++) {
                window.nearestEdge = d;
                out.sideWide = 9;
                OutletRapid.back(r, window, x, z, 91, 1, out);
                assertTrue(out.sideWide >= previous && out.sideWide <= previous + 1);
                if (d == 0) assertEquals(0, out.sideWide);
                previous = out.sideWide;
            }
            assertEquals(9, previous);
        }
    }

    @Test
    void absentMarkOrdinaryRiverAndBrookKeepTheOriginalSection() {
        try (var old = new FluvialReader(reach(false, true, 34, false));
             var ordinary = new FluvialReader(reach(true, false, 34, false));
             var brook = new FluvialReader(reach(true, true, 6, false))) {
            assertNull(at(old, 28));
            assertNull(at(ordinary, 28));
            assertNull(at(brook, 28));
        }
    }

    @Test
    void aBarAndARockCrestCannotEndTheClosingBanks() {
        var marked = reach(true, true, 34, true);
        int row = 44 / RiverTable.ROW_BLOCKS;
        marked.vectors.table.reach[row] = ColumnClass.PLACE_STEP;
        marked.vectors.table.grain[row] = (byte) (ColumnClass.GRAIN_ROCK | ColumnClass.STRENGTH_MAX << RiverTable.GRAIN_STRENGTH_SHIFT);
        try (var r = new FluvialReader(marked);
             var plain = new FluvialReader(reach(true, true, 34, false))) {
            assertTrue(RiverSill.crest(r.v.table, row));
            for (int arc = 12; arc <= 64; arc++) {
                var slot = at(r, arc);
                assertNotNull(slot);
                assertEquals(at(plain, arc), slot);
                assertTrue(slot.right() - slot.left() < 34);
            }
            var a = at(r, 27);
            var b = at(r, 33);
            assertTrue(Math.abs(a.left() + a.right()) + Math.abs(b.left() + b.right()) > 5);
            assertNotEquals(a.left() + a.right(), b.left() + b.right(), 0.01);
        }
    }

    @Test
    void theWateringRecessCannotLeaveWaterBehindTheNose() {
        for (boolean soft : new boolean[]{false, true}) {
            var form = reach(soft, true, 34, false);
            var table = form.vectors.table;
            int row = 28 / RiverTable.ROW_BLOCKS;
            table.types.type()[0] = RiverTypes.POOL_RIFFLE;
            table.causes[row] = (byte) (RiverTable.CAUSE_WATERING_PLACE << RiverTable.CAUSE_RIGHT_SHIFT);
            table.bankRight[row] = 0;
            table.phase[row] = 2;
            try (var r = new FluvialReader(form)) {
                var point = new BlockSample();
                point.entrenched = point.relict = -1;
                point.water = Double.NaN;
                point.distanceToWater = Double.POSITIVE_INFINITY;
                int q = segment(r, 28);
                double t = (28 - r.arcAt[q]) / (r.arcAt[q + 1] - r.arcAt[q]);
                double level = r.effectiveLevel(q, t);
                DryBankCut.strip(r, 348, 498, q, t, 1, 34, level, StoredForm.OWNED, point);
                assertEquals(!soft, Double.isFinite(point.water));
                assertEquals(!soft, RiverSection.recess(r, q, t, 348, 498, 34) > 1);
            }
        }
    }

    @Test
    void placementSpillAndBankSealsSeeOneOpeningAcrossBothDrops() {
        try (var r = new FluvialReader(reach(true, true, 34, false));
             var old = new FluvialReader(reach(false, true, 34, false));
             var unledged = new FluvialReader(besideItsLake(reach(true, true, 34, false)))) {
            var point = new BlockSample();
            var before = new BlockSample();
            var probe = new BlockSample();
            for (int arc = 26; arc <= 35; arc++) {
                int q = segment(r, arc), x = 320 + arc;
                double t = (arc - r.arcAt[q]) / (r.arcAt[q + 1] - r.arcAt[q]);
                var edges = RiverEdges.at(r, q, t, probe);
                double left = edges.left(), right = edges.right();
                var slot = OutletRapid.section(r, 0, q, t, left, right);
                assertNotNull(slot);
                int wet = 0;
                boolean deeper = false;
                for (int offset = (int) Math.floor(left) + 1; offset < right; offset++) {
                    int z = 480 + offset;
                    String at = x + ", " + z;
                    r.sampleForPlacement(x, z, 90, point);
                    double spill = LakeSpill.channel(r, x, z, probe);
                    if (slot.shoulder(offset)) {
                        assertEquals(BlockSample.BANK, point.landform, at);
                        assertTrue(Double.isNaN(point.water), at);
                        assertEquals(Double.NEGATIVE_INFINITY, spill, at);
                        assertTrue(point.height >= slot.upper(), at);
                        for (int k = 0; k < 4; k++) {
                            int nx = x + FluvialReader.OFFSET_X[k], nz = z + FluvialReader.OFFSET_Z[k];
                            assertTrue(point.height >= ChannelBanks.channelWater(r, nx, nz, probe, true), at);
                        }
                    } else {
                        old.sampleForPlacement(x, z, 90, before);
                        assertEquals(BlockSample.CHANNEL, point.landform, at);
                        assertEquals(before.water, point.water, at);
                        assertEquals(point.water, spill, at);
                        double ratio = RiverEdges.at(r, q, t, probe).ratio(offset);
                        assertEquals(point.bed, RiverSection.bed(r, q, t, spill, ratio * ratio, x, z, probe), 1e-9, at);
                        unledged.sampleForPlacement(x, z, 90, before);
                        assertEquals(before.bed + slot.bed(x, z, offset, 0), point.bed, 0.2, at);
                        deeper |= point.bed < before.bed - 0.5;
                        wet++;
                    }
                }
                assertTrue(wet >= 10 && wet <= 15, wet + " wet at " + arc);
                assertTrue(deeper, "the opening is no deeper than the same river without a ledge at " + arc);
            }
        }
    }

    // A ledge stands only where the river takes its water from the lake at the lake's own level.
    private static StoredForm besideItsLake(StoredForm form) {
        for (int i = 0; i < form.vectors.lakeCount; i++) form.vectors.lakeLevel[i] -= 0.01f;
        return form;
    }

    private static int segment(FluvialReader r, double arc) {
        int q = 0;
        while (r.arcAt[q + 1] < arc) q++;
        return q;
    }

    private static OutletRapid at(FluvialReader r, double arc) {
        int q = segment(r, arc);
        double t = (arc - r.arcAt[q]) / (r.arcAt[q + 1] - r.arcAt[q]);
        double half = r.v.width[q] / 2;
        return OutletRapid.section(r, 0, q, t, -half, half);
    }

    private static StoredForm reach(boolean soft, boolean outlet, int width, boolean bar) {
        var f = GateFixtures.flatForm(0, new int[]{10, 40, 40, 80}, 70, LEVEL);
        var read = f.header.read;
        read.softWaters = soft;
        read.lakeEnds = read.riverTable = read.riffleFronts = true;
        var lines = GateFixtures.drawnVectors(f, new GateFixtures.Drawn().at(320, 480, LEVEL, width)
            .to(344, 480, LEVEL, width, 24).to(356, 480, LEVEL - 2, width, 6)
            .to(448, 480, LEVEL - 2, width, 92));
        var table = RiverTable.neutral(lines, read.freeboard);
        if (outlet) table.reach[0] = ColumnClass.PLACE_ROCK;
        if (bar) table.causes[28 / RiverTable.ROW_BLOCKS] = RiverTable.CAUSE_BAR;
        return new StoredForm(f.header, f.tiles, lines.withTable(table));
    }
}
