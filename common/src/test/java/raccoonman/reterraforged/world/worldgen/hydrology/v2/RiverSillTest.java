package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverSillTest {
    @Test void anUntaggedFallRockStaysDryEvenAfterAWetSealVote() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 400, 100, 36).at(140, 400, 100, 36)
            .at(140.6, 400, 92, 36).at(200, 400, 92, 36);
        var v = GateFixtures.drawnVectors(flat, line);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        form.header.read.riffleFronts = form.header.read.waterfalls = true;
        v = form.vectors;
        v.table.types.type()[0] = RiverTypes.BEDROCK;
        RiverSill.lay(v, 0, v.table.start[1] - 1, 100, 1, 40, 8);
        try (var r = RiverEdgesTest.reader(form, true, true)) {
            int x = 136, z = 407;
            assertEquals(0, r.fronts(0)[9]);
            var placed = new BlockSample();
            r.sampleForPlacement(x, z, 120, placed);
            assertEquals(BlockSample.BANK, placed.landform);
            assertEquals(-1, placed.waterSegment);
            var direct = new BlockSample();
            FilterMark.read(r, x, z, 120, direct);
            assertEquals(placed.landform, direct.landform);
            assertEquals(Double.NEGATIVE_INFINITY, ChannelBanks.channelWater(r, x, z, new BlockSample(), true));

            var mark = new BlockSample();
            var window = ChannelWindow.at(r, x, z, ColumnComposer.channelCell(v, x, z), mark);
            var votes = window.seals(x, z);
            assertNotNull(votes);
            votes.remember(x, z, 0, .9);
            var tile = new TileChannels(1);
            tile.mark(0, r, x, z, 120, mark);
            assertEquals(placed.landform, mark.landform);
            assertEquals(-1, mark.waterSegment);
            tile.mark(1, r, x, 400, 120, mark);
            assertEquals(BlockSample.CHANNEL, mark.landform);
        }
    }

    @Test void aFailedLakeReadLeavesNoHalfMeasuredCrest() {
        // The second river's fall stands before the first turn below its lake. Its levels wait for the lake's own tile.
        var flat = GateFixtures.flatForm(0, new int[]{10, 60, 10, 60}, 110, 120);
        var v = GateFixtures.drawnVectors(flat,
            new GateFixtures.Drawn().at(80, 200, 119, 36).at(140, 200, 119, 36).at(140.6, 200, 111, 36).at(240, 200, 111, 36),
            new GateFixtures.Drawn().at(80, 480, 120, 36).at(140, 480, 120, 36).at(140.6, 480, 112, 36)
                .at(152, 480, 112, 36).at(152, 520, 100, 36).at(152, 600, 99, 36));
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        var read = form.header.read;
        read.riffleFronts = read.softWaters = read.waterfalls = read.c4Hydraulics = true;
        v = form.vectors;
        for (int s = 0; s < 2; s++) {
            double length = s == 0 ? 160 : 192;
            RiverSill.lay(v, v.table.start[s], v.table.start[s + 1] - 1, length, v.start[s] + 1, 60, 8);
        }
        var source = form.source();
        var fault = new IllegalStateException("unavailable lake tile");
        boolean[] fail = {false};
        TileSource tiles = (x, z) -> {
            if (fail[0]) throw fault;
            return source.tile(x, z);
        };
        try (var r = new FluvialReader(form.header, tiles, v)) {
            int row = v.table.start[1] + 14, head = v.start[1];
            var scratch = at(v.start[0]);
            assertNotEquals(0, RiverSill.move(r, 0, 14, 4, scratch));
            fail[0] = true;
            scratch.waterSegment = head;
            assertSame(fault, assertThrows(IllegalStateException.class, () -> RiverSill.move(r, 1, row, 4, scratch)));
            fail[0] = false;
            for (int across = -17; across <= 17; across++) {
                var fresh = at(head);
                int front = RiverSill.move(r, 1, row, across, fresh);
                scratch.waterSegment = head;
                scratch.waterParameter = 56 / 60.0;
                assertEquals(front, RiverSill.move(r, 1, row, across, scratch), "front at " + across);
                assertEquals(fresh.waterSegment, scratch.waterSegment, "chord at " + across);
                assertEquals(fresh.waterParameter, scratch.waterParameter, "station at " + across);
            }
        }
    }

    private static BlockSample at(int segment) {
        var sample = new BlockSample();
        sample.waterSegment = segment;
        sample.waterParameter = 56 / 60.0;
        return sample;
    }

    @Test void aLipHeldByAJoinStaysWhereItIsWithoutAStone() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 400, 100.2, 19.9).at(192, 400, 100.2, 19.9)
            .at(193, 400, 99.9, 19.9).at(300, 400, 99.9, 19.9);
        var v = GateFixtures.drawnVectors(flat, line);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        form.header.read.riffleFronts = form.header.read.softWaters = true;
        try (var r = new FluvialReader(form)) {
            var tags = r.fronts(0);
            Arrays.fill(tags, RiffleFront.PIN);
            StepFront.build(r, 0, tags);
            assertTrue(StepFront.held(tags[23]));
            var sample = new BlockSample();
            for (int i = -7; i <= 7; i++) {
                sample.waterSegment = 2;
                sample.waterParameter = 1.0 / 107;
                assertEquals(0, RiffleFront.move(r, 0, 23.5, i, 194, 400 + i, sample));
                assertEquals(2, sample.waterSegment);
                assertEquals(1.0 / 107, sample.waterParameter);
            }
        }
    }

    @Test void aFlightBreaksOnObliqueShelvesWithWaterBetweenThem() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 400, 150.5, 17).to(220, 400, 90.5, 17, 4);
        var v = GateFixtures.drawnVectors(flat, line);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        form.header.read.riffleFronts = form.header.read.softWaters = form.header.read.waterfalls = true;
        try (var r = new FluvialReader(form)) {
            var p = new BlockSample();
            int broken = 0, together = 0, glide = 0;
            int[] last = {150, 150, 150};
            for (int x = 0; x < 100; x++) {
                for (int lane = -1; lane <= 1; lane++) {
                    p.waterSegment = x / 4;
                    p.waterParameter = (x % 4) * .25;
                    int d = lane * 2;
                    assertFalse(RiffleFront.exposed(RiffleFront.move(r, 0, x * .25, d, 100 + x, 400 + d, p)));
                    int y = (int) Math.floor((float) r.effectiveLevel(p.waterSegment, p.waterParameter));
                    int drop = last[lane + 1] - y;
                    assertTrue(drop >= 0);
                    if (drop >= 2) together++;
                    last[lane + 1] = y;
                }
                if (last[0] != last[2]) broken++;
                if (last[1] == last[0] && last[0] == last[2]) glide++;
            }
            assertTrue(together > 0 && broken > 0 && glide > 0);
        }
    }

    @Test void theLastLedgeDividesTheCurtainAndShedsRockFromBothWalls() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        int ribs = 0, left = 0, right = 0;
        // Each fall keeps some of its rock. Together they show all of it.
        for (int middle = 400; middle < 412; middle++) {
            var line = new GateFixtures.Drawn().at(100, middle, 135, 9).at(150, middle, 135, 9)
                .at(150.6, middle, 112, 9).at(165, middle, 112, 9).at(165.6, middle, 100, 9)
                .at(171, middle, 100, 17).at(178, middle, 100, 16).at(220, middle, 100, 9);
            var v = GateFixtures.drawnVectors(flat, line);
            var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
            form.header.read.waterfalls = form.header.read.tallFalls = true;
            v = form.vectors;
            RiverSill.lay(v, 0, v.table.start[1] - 1, 120, 3, 65, 12);
            try (var r = new FluvialReader(form)) {
                var p = new BlockSample();
                int rib = 0;
                for (int x = 165; x < 181; x++) {
                    for (int z = -7; z <= 7; z++) {
                        p.waterSegment = x == 165 ? 3 : x < 171 ? 4 : x < 178 ? 5 : 6;
                        p.waterParameter = ChannelBanks.parameterOn(v, p.waterSegment, x, middle + z);
                        if (!RiffleFront.exposed(FallLanding.stone(r, 0, (x - 100) / 4, z, p))) continue;
                        if (x == 165) {
                            assertTrue(Math.abs(z) >= 1 && Math.abs(z) <= 3);
                            rib++;
                        } else {
                            assertTrue(Math.abs(z) >= 3);
                            if (z < 0) left++;
                            else right++;
                        }
                    }
                }
                assertTrue(rib <= 2);
                ribs += rib;
            }
        }
        assertTrue(ribs > 0 && left > 0 && right > 0 && left != right);
        for (int d : new int[]{-3, 3}) {
            assertEquals(0, FallLanding.apron(9, 4.5, d, 0));
            assertEquals(0, FallLanding.apron(9, 6, d, 3.5));
        }
    }

    @Test void aBroadLipLeavesUnequalRockShelvesAndAnOpenCentre() {
        int seed = 93, both = 0;
        double left = 0, right = 0;
        for (int x = -19; x <= 19; x++) {
            double retreat = FallLip.retreat(seed, 20, 0.3, x, 20 - Math.abs(x));
            if (x < -8) left = Math.max(left, retreat);
            else right = Math.max(right, retreat);
        }
        for (int key = 93; key < 113; key++) {
            int main = 0, spur = 0;
            for (int x = -19; x <= 19; x++) {
                for (int z = -10; z <= 5; z++) {
                    if (RiffleFront.exposed(FallLip.ledge(key, 20, 0.3, x, z))) {
                        assertTrue(Math.abs(x) >= 2);
                        if (x < 0) main++;
                        else spur++;
                    }
                    assertEquals(0, FallLip.ledge(key, 3, 0.3, x, z));
                }
            }
            if (main == 0 || spur == 0) continue;
            assertTrue(main > spur && spur >= 5);
            both++;
        }
        assertTrue(both > 0);
        assertTrue(left > 0 && right > left + 0.5 && right >= 6 && right <= 14);
        assertEquals(0, FallLip.retreat(seed, 20, 0.3, -20, 0));
    }

    @Test void aLevelRowBetweenTwoDropsInAPoolDoesNotLeaveAStraightLip() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 400, 102.25, 64).at(192, 400, 102.25, 64)
            .at(193, 400, 101.75, 64).at(200, 400, 101.75, 64).at(201, 400, 100.75, 64).at(300, 400, 100.75, 64);
        for (boolean soft : new boolean[]{false, true}) {
            var v = GateFixtures.drawnVectors(flat, line);
            var rows = RiverTable.neutral(v, 1);
            Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_POOL);
            var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
            form.header.read.riffleFronts = true;
            form.header.read.softWaters = soft;
            try (var r = new FluvialReader(form)) {
                var lips = new java.util.HashSet<Integer>();
                var sample = new BlockSample();
                for (int z = 380; z <= 420; z++) {
                    int high = 102;
                    for (int x = 160; x <= 205; x++) {
                        r.sampleForPlacement(x, z, 120, sample);
                        if (!Double.isFinite(sample.water)) continue;
                        int y = (int) Math.floor((float) sample.water);
                        assertTrue(y <= high);
                        if (high == 102 && y < high) lips.add(x);
                        high = y;
                    }
                    assertEquals(100, high);
                }
                if (soft) assertTrue(lips.size() >= 4);
                else assertEquals(java.util.Set.of(193), lips);
            }
        }
    }

    @Test void channelFloorEligibilitySurvivesUntilTheIceDepthIsKnown() {
        for (boolean soft : new boolean[]{false, true}) {
            var form = singleStep(8);
            form.header.read.riverSurface = true;
            form.header.read.softWaters = soft;
            Arrays.fill(form.vectors.table.reach, (byte) ColumnClass.PLACE_POOL);
            try (var r = new FluvialReader(form)) {
                var sample = new BlockSample();
                r.sampleForPlacement(150, 400, 120, sample);
                assertTrue(sample.height > r.h.seaLevel + 1);
                int deposit = RiverDeposit.column(r, sample, 150, 400, false);
                short marks = RiverDeposit.cover(sample.columnClass, deposit);
                assertEquals(soft, (marks & ColumnClass.CHANNEL_FLOOR) != 0);
            }
        }
    }

    @Test void aRoundedLipAtADoubleVertexUsesTheIncomingWidthInEitherOrder() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100.5, 400, 100.25, 90).at(200.5, 400, 100, 90)
            .at(200.5, 400, 100, 36).at(201.5, 400, 99.75, 36).at(300.5, 400, 99.75, 36);
        var v = GateFixtures.drawnVectors(flat, line);
        var rows = RiverTable.neutral(v, 1);
        rows.phase[25] = 1;
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        form.header.read.riffleFronts = form.header.read.softWaters = true;
        try (var reader = new FluvialReader(form)) {
            // Arc 100 rounds onto the incoming 90-wide chord. Its 24-block
            // approach covers row 19, beyond the 36-wide chord's reach.
            assertNotEquals(0, reader.derived().fronts()[19]);
            for (int first : new int[]{200, 201}) {
                var same = new BlockSample();
                reader.sampleForPlacement(first, 400, 120, same);
                reader.sampleForPlacement(401 - first, 400, 120, same);
                for (int z = 432; z <= 436; z++) {
                    var fresh = new BlockSample();
                    reader.sampleForPlacement(200, z, 120, fresh);
                    reader.sampleForPlacement(200, z, 120, same);
                    assertEquals(fresh.water, same.water);
                    assertEquals(fresh.height, same.height);
                    assertEquals(fresh.columnClass, same.columnClass);
                }
            }
        }
    }

    @Test void aVerticalDropAtOneStationKeepsBothPoolsAndAFiniteBed() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var step = new GateFixtures.Drawn().at(100, 400, 65.5, 32).at(192, 400, 65.5, 32)
            .at(192, 400, 64.5, 32).at(192, 400, 62.5, 32).at(300, 400, 62.5, 32);
        var brook = new GateFixtures.Drawn().at(100, 500, 65.5, 3).at(300, 500, 65.5, 3);
        var v = GateFixtures.drawnVectors(flat, step, brook);
        var rows = RiverTable.neutral(v, 1);
        Arrays.fill(rows.reach, 0, rows.start[1], (byte) ColumnClass.PLACE_STEP);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        form.header.read.riffleFronts = form.header.read.softWaters = true;
        try (var reader = new FluvialReader(form)) {
            int tag = reader.derived().fronts()[22] & 255;
            assertTrue(tag > 0 && tag <= StepFront.ROWS);
            var out = new BlockSample();
            for (int z : new int[]{400, 500}) {
                double prior = 65.5;
                for (int x = 164; x <= 200; x++) {
                    reader.sampleForPlacement(x, z, 100, out);
                    assertTrue(out.water <= prior && out.water >= 62.5);
                    assertTrue(out.bed > 0 && out.bed <= out.water - 1);
                    prior = out.water;
                }
                assertEquals(z == 400 ? 62.5 : 65.5, prior);
            }
        }
    }

    @Test void theThreeDropsOfASoftStepShareAWetBrokenFront() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 400, 65.5, 64).at(192, 400, 65.5, 64)
            .at(193, 400, 64.9, 64).at(195, 400, 63.9, 64).at(197, 400, 62.9, 64).at(300, 400, 62.9, 64);
        var v = GateFixtures.drawnVectors(flat, line);
        var rows = RiverTable.neutral(v, 1);
        rows.types.type()[0] = RiverTypes.STEP_POOL;
        Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_STEP);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        form.header.read.riffleFronts = true;
        form.header.read.softWaters = true;
        try (var reader = new FluvialReader(form)) {
            var placed = new BlockSample();
            var spill = new BlockSample();
            var leads = new java.util.HashSet<Integer>();
            for (int z = 375; z <= 425; z++) {
                int top = 65;
                for (int x = 176; x <= 201; x++) {
                    reader.sampleForPlacement(x, z, 100, placed);
                    if (placed.waterSegment < 0) {
                        assertEquals(BlockSample.BANK, placed.landform);
                        assertEquals(ColumnClass.PLACE_RIFFLE, ColumnClass.place(placed.columnClass));
                        assertTrue(Math.abs(z - 400) > 2);
                        assertEquals(Double.NEGATIVE_INFINITY, LakeSpill.channel(reader, x, z, spill));
                        continue;
                    }
                    assertTrue(placed.water >= placed.bed + 1);
                    assertEquals(placed.water, LakeSpill.channel(reader, x, z, spill));
                    int y = (int) Math.floor((float) placed.water);
                    assertTrue(y <= top);
                    if (top == 65 && y < top) leads.add(x);
                    top = y;
                }
                assertEquals(62, top);
            }
            assertTrue(leads.size() >= 5);
        }
    }

    private static StoredForm twoFalls(boolean prefix) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var river = new GateFixtures.Drawn().at(100, 400, 100.25, 14)
            .at(192, 400, 100.25, 14).at(193, 400, 99.75, 14)
            .at(292, 400, 99.75, 14).at(293, 400, 97.75, 14).at(400, 400, 97.75, 14);
        // A distant river shifts the table by seven rows and reverses the old front's parity.
        var other = new GateFixtures.Drawn().at(100, 100, 80, 8).at(124, 100, 80, 8);
        var v = prefix ? GateFixtures.drawnVectors(flat, other, river) : GateFixtures.drawnVectors(flat, river);
        var table = RiverTable.neutral(v, 1);
        int stream = prefix ? 1 : 0;
        table.types.type()[stream] = RiverTypes.POOL_RIFFLE;
        int start = table.start[stream];
        Arrays.fill(table.reach, start, table.rows(), (byte) ColumnClass.PLACE_BED);
        Arrays.fill(table.reach, start + 24, start + 41, (byte) ColumnClass.PLACE_POOL);
        Arrays.fill(table.deepBy, start + 24, start + 41, (byte) 32);
        var form = RiverSteps.finish(new StoredForm(flat.header, flat.tiles, v).withRiverTable(table));
        form.header.read.poolLips = form.header.read.riffleFronts = true;
        return form;
    }

    @Test void prefixingAnotherRiverKeepsTheSameFrontPoolAndSill() {
        var first = twoFalls(false);
        var later = twoFalls(true);
        assertTrue(RiverTable.sameShape(first.vectors, 0, later.vectors, 1, 1));
        assertEquals(7, later.vectors.table.start[1]);
        try (var a = new FluvialReader(first); var b = new FluvialReader(later)) {
            assertTrue(RiverSill.crest(a.v.table, 48));
            assertTrue(a.derived().fronts()[23] > 0);
            assertNotEquals(0, a.derived().poolLips()[25] & 255);
            var before = new BlockSample();
            var after = new BlockSample();
            for (int z = 394; z <= 406; z++) {
                for (int x = 184; x <= 300; x++) {
                    a.sampleForPlacement(x, z, 120, before);
                    b.sampleForPlacement(x, z, 120, after);
                    assertEquals(before.water, after.water, x + "," + z);
                    assertEquals(before.height, after.height, x + "," + z);
                }
            }
        }
    }

    private static StoredForm singleStep(int width) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 400, 100.25, width)
            .at(192, 400, 100.25, width).at(193, 400, 99.75, width).at(300, 400, 99.75, width);
        var v = GateFixtures.drawnVectors(flat, line);
        var table = RiverTable.neutral(v, 1);
        table.types.type()[0] = RiverTypes.POOL_RIFFLE;
        var form = RiverSteps.finish(new StoredForm(flat.header, flat.tiles, v).withRiverTable(table));
        form.header.read.poolLips = true;
        form.header.read.riffleFronts = true;
        return form;
    }

    @Test void aDryLiftOnAProducer33RockShoalIsNotARaisedBoulder() {
        var form = singleStep(24);
        form.header.read.softWaters = false;
        Arrays.fill(form.vectors.table.grain, (byte) ColumnClass.GRAIN_ROCK);
        var out = new BlockSample();
        BlockFacts.Column lift = null;
        try (var reader = new FluvialReader(form)) {
            for (int z = 389; z <= 411 && lift == null; z++) {
                for (int x = 180; x <= 192; x++) {
                    reader.sampleForPlacement(x, z, 120, out);
                    if (ColumnClass.place(out.columnClass) != ColumnClass.PLACE_RIFFLE
                            || ColumnClass.band(out.columnClass) != ColumnClass.BAND_WET_EDGE) continue;
                    lift = new BlockFacts.Column(x, z, 101, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
                        Round6Contracts.Material.BASE, 0, Round6Contracts.NO_KEY, false, Round6Contracts.NO_KEY, null, java.util.List.of());
                    break;
                }
            }
        }
        assertNotNull(lift);
        try (var reader = new FluvialReader(form.withBlockFacts(BlockFacts.of(java.util.List.of(lift))))) {
            reader.sampleForPlacement(lift.x(), lift.z(), 120, out);
            assertEquals(101, out.height);
            assertEquals(ColumnClass.GRAIN_ROCK, ColumnClass.grain(out.columnClass));
            assertEquals(ColumnClass.PLACE_RIFFLE, ColumnClass.place(out.columnClass));
            assertEquals(ColumnClass.BAND_FLOODED, ColumnClass.band(out.columnClass));
            assertFalse(ColumnClass.raisedBoulder(out.columnClass));
        }
    }

    @Test void theBentRiffleStopsAtTheLeftRecessOnlyOnTheOriginalBank() {
        checkRecess(false);
        checkRecess(true);
    }

    private static void checkRecess(boolean moved) {
        var form = singleStep(24);
        form.header.read.softWaters = moved;
        var rows = form.vectors.table;
        rows.causes[21] = rows.causes[22] = RiverTable.CAUSE_SCAR;
        try (var reader = new FluvialReader(form)) {
            var placed = new BlockSample();
            var spill = new BlockSample();
            int z = moved ? 400 + (int) Math.floor(RiverEdges.atArc(reader, 0, 86, spill).left()) : 388;
            for (int i = 0; i < 2; i++) {
                reader.sampleForPlacement(186, z + i, 101.25, placed);
                // On the moved bank both lie in the riffle, whose gravel keeps the level of the pool above it.
                assertEquals(moved || i == 0 ? 100.25 : 99.75, placed.water);
                assertEquals(placed.water, LakeSpill.channel(reader, 186, z + i, spill));
            }
        }
    }

    @Test void singleStepMovesAcrossTheWaterButEveryLaneDescendsOnlyOnce() {
        singleStep(false);
        singleStep(true);
    }

    private static void singleStep(boolean moved) {
        for (int width : new int[]{5, 8, 24, 48}) {
            var form = singleStep(width);
            form.header.read.softWaters = moved;
            try (var reader = new FluvialReader(form)) {
                var positions = new java.util.HashSet<Integer>();
                var stones = new java.util.HashSet<Integer>();
                var out = new BlockSample();
                var spill = new BlockSample();
                var probe = new BlockSample();
                var shore = new RiverEdges();
                if (width == 24 && !moved) {
                    assertEquals(100.25, ChannelBanks.channelWater(reader, 186, 389, spill, true));
                    assertEquals(99.75, LakeSpill.channel(reader, 186, 389, spill));
                }
                int radius = moved ? (int) Math.ceil(width * 0.5 + RiverEdges.amplitude(width)) : width / 2;
                for (int z = 401 - radius; z < 400 + radius; z++) {
                    int previous = 100;
                    boolean seen = false;
                    boolean wet = true;
                    for (int x = 166; x <= 202; x++) {
                        if (x % 16 == 0) out = new BlockSample();
                        reader.sampleForPlacement(x, z, 120, out);
                        double gap = (moved ? RiverEdges.atArc(reader, 0, x - 100, probe).bank(z - 400) : width / 2)
                            - Math.abs(z - 400);
                        if (moved && !RiverEdgesTest.wetBank(reader, x, z, shore)) {
                            seen = false;
                            assertTrue(Double.isNaN(out.water), x + "," + z);
                            assertFalse(Double.isFinite(LakeSpill.channel(reader, x, z, spill)), x + "," + z);
                            continue;
                        }
                        if (!Double.isFinite(out.water)) {
                            assertFalse(Double.isFinite(LakeSpill.channel(reader, x, z, spill)), x + "," + z);
                            assertTrue(width >= 6 && Math.abs(z - 400) > (width < 16 ? 1 : RiverIslands.BANK_GAP * 0.5));
                            assertTrue(gap > 1);
                            assertEquals(ColumnClass.PLACE_RIFFLE, ColumnClass.place(out.columnClass));
                            assertFalse(moved, "a stone at " + x + "," + z);
                            assertFalse(ColumnClass.raisedBoulder(out.columnClass));
                            assertEquals(ColumnClass.BAND_WET_EDGE, ColumnClass.band(out.columnClass));
                            assertTrue(out.height >= (wet ? previous : 99));
                            assertEquals(100, (int) Math.floor((float) out.height));
                            stones.add(z * 1024 + x);
                            wet = false;
                            continue;
                        }
                        wet = true;
                        assertEquals(out.water, LakeSpill.channel(reader, x, z, spill), x + "," + z);
                        int top = (int) Math.floor((float) out.water);
                        assertTrue(top == previous || previous == 100 && top == 99);
                        // Water returning after an exposed bank is not another fall.
                        if (width < 6) assertEquals(x < 193 ? 100 : 99, top);
                        if (top != previous && (!moved || seen)) positions.add(x);
                        seen = true;
                        previous = top;
                    }
                    if (!moved || RiverEdgesTest.wetBank(reader, 202, z, shore)) {
                        assertTrue(seen);
                        assertEquals(99, previous);
                    }
                }
                if (width < 6) assertEquals(java.util.Set.of(193), positions);
                else assertTrue(positions.size() >= 2, width + " wide " + positions);
                if (width >= 16 && !moved) assertTrue(193 - java.util.Collections.min(positions) >= width / 3);
                if (width == 48 && !moved) {
                    long singles = stones.stream().filter(p -> !stones.contains(p - 1) && !stones.contains(p + 1)
                        && !stones.contains(p - 1024) && !stones.contains(p + 1024)).count();
                    assertTrue(singles >= 2 && singles <= 6, "separate stones " + singles);
                }
            }
        }
    }

    @Test void narrowingAcrossAToothBoundaryKeepsEveryOffsetInDownstreamOrder() {
        checkDownstreamOrder(false);
        checkDownstreamOrder(true);
    }

    private static void checkDownstreamOrder(boolean softWaters) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var out = new BlockSample();
        var probe = new BlockSample();
        for (int width : new int[]{20, 14}) {
            double narrow = width - 0.02;
            var line = new GateFixtures.Drawn().at(100, 400, 100, width)
                .at(138, 400, 100, width).at(139, 400, 100, narrow)
                .at(140, 400, 100, narrow).at(140.6, 400, 97.9, narrow)
                .at(180, 400, 97.9, narrow);
            var v = GateFixtures.drawnVectors(flat, line);
            var table = RiverTable.neutral(v, 1);
            table.types.type()[0] = RiverTypes.STEP_POOL;
            Arrays.fill(table.reach, (byte) ColumnClass.PLACE_BED);
            // Row ten has an even seed at width 20. The seven-block boundary
            // changes the tooth count for an odd seed.
            table.phase[40 / RiverTable.ROW_BLOCKS] = (byte) (width == 20 ? 0 : 1);
            var form = RiverSteps.finish(new StoredForm(flat.header, flat.tiles, v).withRiverTable(table));
            form.header.read.softWaters = softWaters;
            try (var r = new FluvialReader(form)) {
                boolean advanced = false;
                int radius = width / 2 + 1;
                for (int offset = -radius; offset <= radius; offset++) {
                    double previous = -1, water = 100, shift = 0;
                    for (int s = 0; s <= 80; s++) {
                        r.sampleForPlacement(100 + s, 400 + offset, 150, out);
                        String where = "softWaters " + softWaters + " width " + width + " offset " + offset + " station " + s;
                        if (Math.abs(offset) >= width / 2) {
                            assertTrue(Double.isNaN(out.water), where);
                            continue;
                        }
                        assertTrue(Double.isFinite(out.water), where);
                        int q = out.waterSegment;
                        assertTrue(q >= 0, where);
                        double at = r.arcAt[q] + out.waterParameter * (r.arcAt[q + 1] - r.arcAt[q]);
                        assertTrue(at >= previous, where);
                        assertTrue(out.water <= water, where);
                        if (s == 38) {
                            shift = at - s;
                            assertTrue(shift >= 0 && shift <= (softWaters ? RiverTable.ROW_BLOCKS : 2), where);
                            advanced |= shift > 1;
                        }
                        if (s == 39) assertEquals(shift, at - s, 1e-9, where);
                        if (s == 80) assertEquals(97.9f, out.water, where);
                        previous = at;
                        water = out.water;
                    }
                }
                assertTrue(advanced, "No notch at width " + width);
            }
        }
    }
}
