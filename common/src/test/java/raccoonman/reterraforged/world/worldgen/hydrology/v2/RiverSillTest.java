package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverSillTest {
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

    @Test void theBentRiffleStopsAtTheRecessInTheLeftBank() {
        var form = singleStep(24);
        var rows = form.vectors.table;
        rows.causes[21] = rows.causes[22] = RiverTable.CAUSE_SCAR;
        try (var reader = new FluvialReader(form)) {
            var placed = new BlockSample();
            var spill = new BlockSample();
            reader.sampleForPlacement(186, 388, 101.25, placed);
            assertEquals(100.25, placed.water);
            assertEquals(placed.water, LakeSpill.channel(reader, 186, 388, spill));
            reader.sampleForPlacement(186, 389, 101.25, placed);
            assertEquals(99.75, placed.water);
            assertEquals(placed.water, LakeSpill.channel(reader, 186, 389, spill));
        }
    }

    @Test void singleStepMovesAcrossTheWaterButEveryLaneDescendsOnlyOnce() {
        for (int width : new int[]{5, 8, 24, 48}) {
            try (var reader = new FluvialReader(singleStep(width))) {
                var positions = new java.util.HashSet<Integer>();
                var stones = new java.util.HashSet<Integer>();
                var out = new BlockSample();
                var spill = new BlockSample();
                if (width == 24) {
                    assertEquals(100.25, ChannelBanks.channelWater(reader, 186, 389, spill, true));
                    assertEquals(99.75, LakeSpill.channel(reader, 186, 389, spill));
                }
                for (int z = 401 - width / 2; z < 400 + width / 2; z++) {
                    int previous = 100;
                    boolean wet = true;
                    for (int x = 166; x <= 202; x++) {
                        if (x % 16 == 0) out = new BlockSample();
                        reader.sampleForPlacement(x, z, 120, out);
                        if (!Double.isFinite(out.water)) {
                            assertFalse(Double.isFinite(LakeSpill.channel(reader, x, z, spill)), x + "," + z);
                            assertTrue(width >= 6 && Math.abs(z - 400) > (width < 16 ? 1 : RiverIslands.BANK_GAP * 0.5));
                            assertTrue(width / 2 - Math.abs(z - 400) > 1);
                            assertEquals(ColumnClass.PLACE_RIFFLE, ColumnClass.place(out.columnClass));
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
                        if (top != previous) positions.add(x);
                        previous = top;
                    }
                    assertEquals(99, previous);
                }
                if (width < 6) assertEquals(java.util.Set.of(193), positions);
                else assertTrue(positions.size() >= 2, width + " wide " + positions);
                if (width >= 16) assertTrue(193 - java.util.Collections.min(positions) >= width / 3);
                if (width == 48) {
                    long singles = stones.stream().filter(p -> !stones.contains(p - 1) && !stones.contains(p + 1)
                        && !stones.contains(p - 1024) && !stones.contains(p + 1024)).count();
                    assertTrue(singles >= 2 && singles <= 6, "separate stones " + singles);
                }
            }
        }
    }

    @Test void narrowingAcrossAToothBoundaryKeepsEveryOffsetInDownstreamOrder() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var out = new BlockSample();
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
            try (var r = new FluvialReader(form)) {
                boolean advanced = false;
                for (int offset = -width / 2; offset <= width / 2; offset++) {
                    double previous = -1, water = 100, shift = 0;
                    for (int s = 0; s <= 80; s++) {
                        r.sampleForPlacement(100 + s, 400 + offset, 150, out);
                        String where = "width " + width + " offset " + offset + " station " + s;
                        if (Math.abs(offset) == width / 2) {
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
                            assertTrue(shift >= 0 && shift <= 2, where);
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
