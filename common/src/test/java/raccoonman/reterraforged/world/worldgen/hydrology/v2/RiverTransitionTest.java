package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RiverTransitionTest {
    @Test void patchesStayWithinSixteenToFortyEightBlocksAndOnTheirOwnStream() {
        assertEquals(16, RiverTransition.span(4));
        assertEquals(32, RiverTransition.span(16));
        assertEquals(48, RiverTransition.span(60));
        var table = RiverTable.of(new int[] {0, 2, 4}, new float[] {0, 96, 0, 16}, new float[4],
            RiverTable.neutralColumns(30, 1), new int[] {0, 12, 25},
            new byte[] {RiverTypes.MEANDERING, RiverTypes.BEDROCK, RiverTypes.DESERT_GUEST}, new byte[3]);
        for (double width : new double[] {4, 16, 60}) {
            double halfRows = RiverTransition.span(width) / (2 * RiverTable.ROW_BLOCKS);
            int toRock = 0, toSand = 0;
            for (int z = -64; z < 64; z++) {
                assertEquals(0, RiverTransition.piece(table, 0, 0, 11.5 - halfRows, width, 0, z));
                assertEquals(1, RiverTransition.piece(table, 0, 1, 11.5 + halfRows, width, 0, z));
                assertEquals(1, RiverTransition.piece(table, 0, 1, 24, width, 0, z));
                assertEquals(2, RiverTransition.piece(table, 1, 2, 25, width, 0, z));
                toRock += RiverTransition.piece(table, 0, 0, 11.25, width, 0, z);
                toSand += 1 - RiverTransition.piece(table, 0, 1, 11.75, width, 0, z);
            }
            assertTrue(toRock > 1 && toSand > 1);
        }
    }

    @Test void grainChangesWithoutMovingTheBankOrLosingThePlantMarks() {
        short bank = ColumnClass.of(ColumnClass.GRAIN_FINE_SAND, ColumnClass.PLACE_BAR, ColumnClass.BAND_WET_EDGE, 7);
        int marks = RiverDeposit.LOW | RiverGrowth.BELT << 16;
        assertEquals(bank, RiverDeposit.cover(bank, marks));
        short other = RiverDeposit.cover(bank, marks | ColumnClass.GRAIN_ROCK << 24);
        assertEquals(ColumnClass.GRAIN_ROCK, ColumnClass.grain(other));
        assertEquals(bank & ~7, other & ~7);
    }
}
