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
