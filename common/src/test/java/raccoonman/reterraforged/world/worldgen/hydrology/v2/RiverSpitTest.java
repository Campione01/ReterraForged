package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RiverSpitTest {
    @Test void theDryCoverFollowsThePointOnBothBanks() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 24).to(200, 400, 90, 24, 100));
        var rows = RiverTable.neutral(line, 1);
        rows.types.type()[0] = RiverTypes.POOL_RIFFLE;
        for (int i = 9; i <= 11; i++) {
            rows.causes[i] = (byte) (RiverTable.CAUSE_SPIT | RiverTable.CAUSE_SPIT << RiverTable.CAUSE_RIGHT_SHIFT);
        }
        rows.barLeft[10] = rows.barRight[10] = (byte) (3 / RiverTable.FINE_BLOCKS);
        var v = line.withTable(rows);
        try (var r = GateFixtures.readerWith(flat, v, "riverTable", "1", "riverSurface", "1");
             var off = GateFixtures.readerWith(flat, v, "riverTable", "1", "riverSurface", "0")) {
            for (int side : new int[] {-1, 1}) {
                assertEquals(RiverTable.CAUSE_SPIT, cause(r, 140, side, 2));
                assertEquals(RiverTable.CAUSE_SPIT, cause(r, 142, side, 1));
                assertEquals(RiverTable.CAUSE_NONE, cause(r, 142, side, 2));
                assertEquals(RiverTable.CAUSE_NONE, cause(r, 138, side, 2));
                assertEquals(RiverTable.CAUSE_NONE, cause(r, 144, side, 0));
                assertEquals(RiverTable.CAUSE_SPIT, cause(off, 144, side, 0));
            }
        }
    }

    private static int cause(FluvialReader reader, int x, int side, int distance) {
        var bank = new BlockSample();
        bank.waterSegment = bank.lake = bank.relict = -1;
        bank.water = Double.NaN;
        bank.bankSegment = 0;
        bank.edgeLevel = 90;
        bank.height = 92;
        bank.distanceToWater = distance;
        RiverBand.apply(bank);
        return RiverDeposit.cause(RiverDeposit.describe(reader, bank, x, 400 + side * (12 + distance)));
    }

    @Test void sandStopsTwoBlocksAboveTheLocalWaterEvenWhenTheRowContinues() {
        var bank = new BlockSample();
        bank.water = Double.NaN;
        bank.lake = bank.relict = -1;
        bank.edgeLevel = 65.75;
        bank.distanceToWater = 1;
        for (int place : new int[] {ColumnClass.PLACE_NONE, ColumnClass.PLACE_SPIT, ColumnClass.PLACE_BAR}) {
            short reach = (short) ((place == ColumnClass.PLACE_NONE ? RiverTable.CAUSE_SPIT : RiverTable.CAUSE_NONE) << 12);
            bank.columnClass = ColumnClass.of(ColumnClass.GRAIN_COARSE_GRAVEL, place, 0, ColumnClass.STRENGTH_MAX);
            for (int rise : new int[] {2, 3, 7}) {
                bank.height = 65 + rise;
                RiverBand.apply(bank);
                assertEquals(rise > 2, RiverDeposit.highDeposit(reach, bank.columnClass));
            }
        }
    }
}
