package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GravelBarTest {
    private static StoredForm form(boolean anotherReach) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(300, 300, 90.49, 12).to(340, 300, 89.49, 12, 40);
        var other = new GateFixtures.Drawn().at(300, 290, 90, 12).to(340, 290, 90, 12, 40);
        var v = anotherReach ? GateFixtures.drawnVectors(flat, line, other) : GateFixtures.drawnVectors(flat, line);
        var table = RiverTable.neutral(v, flat.header.read.freeboard);
        table.causes[5] = RiverTable.CAUSE_BAR;
        table.barLeft[5] = 14;
        return new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
    }

    @Test
    void placementUsesTheMarkOnlyForTheSameLandmassAndStillSealsTheBar() {
        try (var open = new FluvialReader(form(false)); var blocked = new FluvialReader(form(true))) {
            var grid = new BarLinks(304, 288, 2);
            var mark = new BlockSample();
            grid.bind(mark, 1, 0, 2, 1);
            open.sampleBeforeShore(320, 295, 90, mark);
            var placed = new BlockSample();
            grid.bind(placed, 0, 0, 2, 2);
            assertEquals(1, placed.bars.answer(placed.bars.slot(open.identity, 320, 295)));
            var scalar = new BlockSample();
            for (var reader : new FluvialReader[] { open, blocked }) {
                reader.sampleForPlacement(320, 295, 91, scalar);
                reader.sampleForPlacement(320, 295, 91, placed);
                assertEquals(reader == open ? BlockSample.BANK : BlockSample.CHANNEL, placed.landform);
                assertEquals(scalar.height, placed.height);
                assertEquals(scalar.water, placed.water);
                assertEquals(scalar.columnClass, placed.columnClass);
            }
            assertEquals(-1, placed.bars.slot(blocked.identity, 320, 295));
            new BarLinks(320, 288, 1).bind(mark, 0, 0, 1, 1);
            blocked.sampleBeforeShore(320, 295, 90, mark);
            assertEquals(2, mark.bars.answer(mark.bars.slot(blocked.identity, 320, 295)));
        }
    }

    @Test
    void aTieInOnlyOneProjectionCannotPublishEitherAnswer() {
        try (var r = new FluvialReader(form(false))) {
            var out = new BlockSample();
            new BarLinks(320, 288, 1).bind(out, 0, 0, 1, 1);
            // The next bar at z=295 lies five blocks off the axis. Straddle its strict threshold by one ulp.
            double tie = 5.0 / 6;
            int slot = out.bars.slot(r.identity, 320, 296);
            assertTrue(GravelBar.attached(r, 0, 320, 296, Math.nextDown(tie), tie, out.bars));
            assertEquals(0, out.bars.answer(slot));
            assertEquals(1, out.bars.answer(out.bars.slot(r.identity, 320, 295)));
            assertFalse(GravelBar.attached(r, 0, 320, 296, tie, Math.nextDown(tie), out.bars));
            assertEquals(0, out.bars.answer(slot));
        }
    }

    @Test
    void aStepAcrossFillTasksAndALocalInletDoNotBorrowAnotherWinner() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(300, 300, 90, 12).to(340, 300, 90, 12, 40);
        var inlet = new GateFixtures.Drawn().at(300, 301, 91, 12).to(340, 301, 91, 12, 40);
        var v = GateFixtures.drawnVectors(flat, line, inlet);
        var table = RiverTable.neutral(v, flat.header.read.freeboard);
        for (int row : new int[] { 5, table.start[1] + 5 }) {
            table.causes[row] = RiverTable.CAUSE_BAR;
            table.barLeft[row] = 32;
        }
        try (var r = new FluvialReader(new StoredForm(flat.header, flat.tiles, v).withRiverTable(table))) {
            var grid = new BarLinks(320, 280, 2);
            var out = new BlockSample();
            grid.bind(out, 0, 1, 1, 2);
            // Only the first river can follow z=295 to land. That step is outside this fill task.
            assertEquals(Double.NEGATIVE_INFINITY, ChannelBanks.channelWater(r, 320, 296, out, true));
            grid.bind(out, 0, 0, 2, 2);
            assertEquals(0, out.bars.answer(out.bars.slot(r.identity, 320, 295)));
            assertEquals(1, out.bars.answer(out.bars.slot(r.identity, 320, 296)));
            out.candidates[0] = v.start[1];
            out.candidateCount = 1;
            assertEquals(91, ChannelBanks.channelWater(r, 320, 296, out, false));
            assertFalse(RiverSection.landAt(r, v.start[1], 0.5, 320, 296));
        }
    }

    @Test
    void theTipInsideAReturningBendIsAShoal() {
        try (var r = new FluvialReader(form(true))) {
            var out = new BlockSample();
            r.sample(320, 295, 90, out);
            assertEquals(BlockSample.CHANNEL, out.landform);
            assertTrue(Double.isFinite(out.water));
            assertEquals(1, out.water - out.height, 1e-6);
            assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(out.columnClass));
        }
    }

    @Test
    void theAttachedTipMeetsTheHigherWaterOnItsUpstreamFace() {
        try (var r = new FluvialReader(form(false))) {
            var out = new BlockSample();
            r.sample(319, 295, 90, out);
            double higher = out.water;
            assertEquals(90, Math.floor(higher));
            r.sample(320, 295, 90, out);
            assertEquals(BlockSample.BANK, out.landform);
            assertTrue(Double.isNaN(out.water));
            assertEquals(higher, out.height);
        }
    }
}
