package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;

class MouthFlatsTest {
    @Test
    void raisedAndLoweredMarshShareTheSameGroundInsideAndAtTheRim() {
        int sea = 62;
        short raised = MouthPlan.marshFlat(62.6 - sea, 0, 1);
        short lowered = MouthPlan.marshFlat(63.6 - sea, 0, 1);
        assertEquals(DeltaColumns.RAISED, DeltaColumns.kind(raised));
        assertEquals(DeltaColumns.LOWERED, DeltaColumns.kind(lowered));
        var builder = new DeltaColumns.Builder();
        for (int x : new int[]{380, 400}) {
            builder.put(x, 444, raised, 0);
            builder.put(x, 445, lowered, 0);
        }
        var marsh = builder.from(400, 400).build();
        assertThrows(IllegalArgumentException.class,
            () -> DeltaColumns.of(marsh.cells(), marsh.columns(), marsh.widths(), marsh.mouths(), marsh.cellMouths()));
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var h = flat.header;
        var header = new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, sea, h.read);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, sea, 10).to(400, 400, sea, 10, 10));
        var form = new StoredForm(header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, h.read.freeboard));
        try (var reader = new FluvialReader(form.withDeltas(marsh, form.tiles))) {
            var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 1000, 1000)), 512);
            for (int x : new int[]{380, 400}) {
                for (int z = 444; z <= 445; z++) {
                    var cell = new Cell();
                    cell.height = (float) ((z == 444 ? 62.6 : 63.6) / 512);
                    overlay.mark(cell, x, z);
                    assertTrue(cell.fluvialWetland);
                    assertEquals(FluvialLandform.DELTA, cell.fluvialLandform);
                    overlay.composeWithShores(cell, x, z, overlay.newScratch());
                    assertEquals(63.109375, cell.height * 512);
                    assertEquals(FluvialLandform.DELTA, cell.fluvialLandform);
                    assertEquals(0, cell.fluvialClass);
                    assertTrue((cell.fluvialReach & RiverDeposit.COAST) != 0);
                    assertEquals(x == 400, (cell.fluvialReach & RiverDeposit.LOW) != 0);
                }
            }
        }
    }

    @Test
    void anOlderLandJoinRaisesDryGroundWithoutMakingItMarsh() {
        var builder = new DeltaColumns.Builder();
        builder.put(0, 0, DeltaColumns.encode(DeltaColumns.LAND, 1.11), 0);
        var built = builder.from(0, 0).build();
        var old = DeltaColumns.of(built.cells(), built.columns(), built.widths(), built.mouths(), built.cellMouths());
        var column = new BlockSample();
        column.owned = true;
        column.height = 62.6;
        column.water = Double.NaN;
        old.apply(0, 0, 62.6, 62, column);
        assertEquals(63.109375, column.height);
        assertEquals(BlockSample.NONE, column.landform);
        assertTrue(Double.isNaN(column.water));
    }

    @Test
    void cutFlatsKeepTheOriginalHeightQuantumAndRequireTheNewReader() {
        var builder = new DeltaColumns.Builder();
        for (int i = 0; i < 3; i++) {
            double high = switch (i) { case 0 -> 0; case 1 -> 13.0 / 64; default -> 127; };
            short code = DeltaColumns.encode(DeltaColumns.LOWERED, high);
            assertEquals(DeltaColumns.LOWERED, DeltaColumns.kind(code));
            assertEquals(high, DeltaColumns.aboveSea(code));
            builder.put(i, 0, code, 0);
        }
        var built = builder.from(0, 0).build();
        var cuts = DeltaColumns.of(built.cells(), built.columns(), built.widths(), built.mouths(), built.cellMouths(), true);
        assertThrows(IllegalArgumentException.class,
            () -> DeltaColumns.of(built.cells(), built.columns(), built.widths(), built.mouths(), built.cellMouths()));
        var column = new BlockSample();
        column.owned = true;
        column.height = 64;
        column.water = Double.NaN;
        DeltaColumns.apply(cuts.at(1, 0), 0, 64, 62, column);
        assertEquals(62 + 13.0 / 64, column.height);
        assertTrue(Double.isNaN(column.water));
        assertEquals(BlockSample.DELTA, column.landform);
        column.water = 62;
        column.height = 59;
        DeltaColumns.apply(cuts.at(0, 0), 0, 64, 62, column);
        assertEquals(59, column.height);
        assertEquals(62, column.water);
    }
}
