package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RiverGrowthTest {
    @Test void aDryLoopBankUsesItsOwnFiniteLevel() {
        var sample = new BlockSample();
        sample.landform = BlockSample.BANK;
        sample.stream = 1;
        sample.water = sample.edgeLevel = Double.NaN;
        sample.height = 65;
        sample.distanceToWater = 2;
        int[] start = {0, 2, 4};
        float[] water = {65, 65, 62, 62};
        assertFalse(RiverDeposit.lowLoop(sample, start, water));
        sample.height = 63;
        assertTrue(RiverDeposit.lowLoop(sample, start, water));
        water[2] = Float.NaN;
        assertFalse(RiverDeposit.lowLoop(sample, start, water));
    }

    @Test void onlyBanksMoreThanTwoBlocksAboveTheDryBedAreRock() {
        assertFalse(RiverDeposit.highBank(92.99, 90, 5, 14));
        assertTrue(RiverDeposit.highBank(93, 90, 5, 14));
        assertTrue(RiverDeposit.highBank(93, 90, -5, 14));
        assertFalse(RiverDeposit.highBank(93, 90, 1, 14));
    }

    @Test void desertGuestHasThreeToSixBlocksOfTurfAndOccasionalTwentyToSixtyBlockGaps() {
        int open = 0, low = 7, high = 0, gaps = 0;
        int changes = 0, previous = 0;
        for (int x = 0; x < 768; x++) {
            int outer = RiverGrowth.oasis(0, x, false), inner = RiverGrowth.oasis(0, x, true);
            if (outer == 0) {
                assertEquals(0, inner);
                open++;
            } else {
                if (open != 0) {
                    assertTrue(open >= 20 && open <= 60);
                    gaps++;
                    open = 0;
                }
                assertTrue(outer >= 3 && inner <= 6 && inner >= outer);
                if (previous > 0 && outer != previous) {
                    assertTrue(Math.abs(previous - outer) <= 3);
                    changes++;
                }
                low = Math.min(low, outer);
                high = Math.max(high, inner);
            }
            previous = outer;
        }
        assertEquals(4, gaps);
        assertTrue(changes > 100);
        assertEquals(3, low);
        assertEquals(6, high);
    }

    @Test void bothEndsOfAnExposedBarInterruptOnlyTheirOwnBank() {
        var table = RiverTable.of(new int[] {0, 2}, new float[] {0, 16}, new float[2],
            RiverTable.neutralColumns(5, 1), new int[] {0}, new byte[] {RiverTypes.DESERT_GUEST}, new byte[] {1});
        table.causes[2] = RiverTable.CAUSE_BAR;
        table.causes[4] = (byte) (RiverTable.CAUSE_SPIT << RiverTable.CAUSE_RIGHT_SHIFT);
        assertFalse(RiverGrowth.dryBar(table, 0, 1, 0));
        assertTrue(RiverGrowth.dryBar(table, 0, 1.2, 0));
        assertTrue(RiverGrowth.dryBar(table, 0, 2.8, 0));
        assertFalse(RiverGrowth.dryBar(table, 0, 2.8, RiverTable.CAUSE_RIGHT_SHIFT));
        assertTrue(RiverGrowth.dryBar(table, 0, 3.5, RiverTable.CAUSE_RIGHT_SHIFT));
    }

    @Test void sparseTuftsHaveTenToThirtyBlockBreaksBetweenGroups() {
        int last = -1, groups = 0, count = 0;
        for (int x = 0; x < 512; x++) {
            if (RiverGrowth.tuftGroup(42, x)) {
                if (last >= 0 && x != last + 1) {
                    assertTrue(x - last - 1 >= 10 && x - last - 1 <= 30);
                    groups++;
                }
                last = x;
            }
            for (int z = 0; z < 12; z++) if (RiverGrowth.tuft(42, x, x, z)) {
                assertTrue(RiverGrowth.tuftGroup(42, x));
                assertFalse(RiverGrowth.tuft(42, x, x, z + 1));
                assertFalse(RiverGrowth.tuft(42, x + 1, x + 1, z));
                count++;
            }
        }
        assertTrue(groups >= 19 && count > 0);
    }

    @Test void onlyTheTwoOldBedMarksGetMarshCoverAndOnlyDryGroundGetsPlants() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        for (boolean enabled : new boolean[] {false, true}) {
            try (var reader = GateFixtures.readerWith(flat, flat.vectors, "riverSurface", enabled ? "1" : "0")) {
                var sample = new BlockSample();
                sample.owned = true;
                sample.waterSegment = sample.bankSegment = sample.stream = sample.lake = -1;
                sample.distanceToWater = 5;
                sample.edgeLevel = Double.NaN;
                for (byte mark : new byte[]{BlockSample.OXBOW, BlockSample.WETLAND, BlockSample.LAKE, BlockSample.PALEOCHANNEL}) {
                    sample.landform = mark;
                    sample.water = 91;
                    int wet = RiverDeposit.column(reader, sample, 120, 120, true);
                    boolean loop = enabled && (mark == BlockSample.OXBOW || mark == BlockSample.WETLAND);
                    assertEquals(loop, RiverDeposit.oldBed(wet));
                    assertEquals(0, wet >>> 16);
                    if (mark == BlockSample.WETLAND) {
                        sample.water = Double.NaN;
                        int dry = RiverDeposit.column(reader, sample, 120, 120, true);
                        assertEquals(enabled, RiverDeposit.oldBed(dry));
                        assertEquals(enabled ? RiverGrowth.BELT : 0, dry >>> 16);
                        assertEquals((short) dry, RiverDeposit.describe(reader, sample, 120, 120));
                    }
                }
            }
        }
    }

    @Test void aWoodedMeanderKeepsItsSurfaceWhenPlantsAreOff() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var line = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 32).to(200, 400, 90, 32, 100));
        var rows = RiverTable.neutral(line, 1);
        rows.types.type()[0] = RiverTypes.MEANDERING;
        rows.islandHalf[10] = 16;
        rows.islandTop[10] = (byte) (RiverTable.ISLAND_WOODED | 8);
        try (var reader = GateFixtures.readerWith(flat, line.withTable(rows), "riverTable", "1")) {
            var sample = new BlockSample();
            sample.waterSegment = sample.lake = -1;
            sample.bankSegment = 0;
            sample.columnClass = ColumnClass.of(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.PLACE_BAR, 0, 7);
            int off = RiverDeposit.column(reader, sample, 140, 400, false);
            int on = RiverDeposit.column(reader, sample, 140, 400, true);
            assertEquals(RiverDeposit.WOODED, off & RiverDeposit.WOODED);
            assertEquals(off, on & 0xffff);
            assertNotEquals(0, on >>> 16);
        }
    }

    @Test void onlyTreeSitesWithinFortyEightBlocksUpstreamSupplyANarrowReach() {
        var table = RiverTable.of(new int[]{0, 2}, new float[]{0, 100}, new float[2], RiverTable.neutralColumns(26, 1),
            new int[]{0}, new byte[]{0}, new byte[]{0});
        table.causes[4] = RiverTable.CAUSE_ROOTS << RiverTable.CAUSE_RIGHT_SHIFT;
        assertTrue(RiverGrowth.upstreamWood(table, 0, 64));
        assertFalse(RiverGrowth.upstreamWood(table, 0, 65));
        assertFalse(RiverGrowth.upstreamWood(table, 0, 12));
        table.islandTop[12] = (byte) RiverTable.ISLAND_WOODED;
        assertTrue(RiverGrowth.upstreamWood(table, 0, 65));
    }

    @Test void beltsVaryAcrossTheSameStretchesAndLeaveOpenBanks() {
        int green = 0, last = -1, gap = 0, stand = 0, rock = -1;
        for (int at = 0; at < 640; at++) {
            int small = RiverGrowth.width(42, at, 6);
            int mid = RiverGrowth.width(42, at, 12);
            int wide = RiverGrowth.width(42, at, 24);
            assertEquals(small == 0, mid == 0);
            assertEquals(small == 0, wide == 0);
            if (wide > 0) {
                assertTrue(small >= 2 && small <= 5);
                assertTrue(mid >= 4 && mid <= 9);
                assertTrue(wide >= 6 && wide <= 12);
                if (last >= 0 && gap > 0) assertTrue(gap >= 15 && gap <= 45);
                green++;
                stand++;
                gap = 0;
            } else {
                if (last >= 0 && stand > 0) assertTrue(stand >= 24 && stand <= 48);
                gap++;
                stand = 0;
            }
            if (at > 0 && wide == 0) last = at;
            if (RiverGrowth.rockGroup(42, at)) {
                if (rock >= 0 && at - rock > 1) assertTrue(at - rock - 1 >= 15 && at - rock - 1 <= 45);
                rock = at;
            }
        }
        assertTrue(green >= 256 && green <= 320, "green stretches " + green);
        assertTrue(rock > 0);
    }
}
