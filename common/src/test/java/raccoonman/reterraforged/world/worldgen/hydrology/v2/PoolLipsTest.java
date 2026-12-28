package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PoolLipsTest {
    @Test void aTenBlockScourUnderAThreeBlockRiffleShoalsWithoutMovingTheWater() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 400, 90, 40).to(340, 400, 90, 40, 20);
        var v = GateFixtures.drawnVectors(flat, line);
        var table = RiverTable.neutral(v, 1);
        table.types.type()[0] = RiverTypes.MEANDERING;
        Arrays.fill(table.reach, (byte) ColumnClass.PLACE_RIFFLE);
        Arrays.fill(table.reach, 10, 51, (byte) ColumnClass.PLACE_POOL);
        Arrays.fill(table.deepBy, (byte) 64);
        Arrays.fill(table.deepAt, (byte) 35);
        var source = new StoredForm(flat.header, flat.tiles, v);
        var released = source.withRiverTable(table);
        var marked = source.withRiverTable(table);
        marked.header.read.set("poolLips", "1");
        assertFalse(released.header.read.asMap().containsKey("poolLips"));
        assertTrue(marked.header.read.copy().poolLips);
        try (var old = new FluvialReader(released); var shaped = new FluvialReader(marked)) {
            assertEquals(7, bed(old, 137, 406) - bed(old, 138, 406), 1e-6);
            assertEquals(80, bed(shaped, 220, 406), 1e-6);
            assertTrue(bed(shaped, 220, 394) > bed(shaped, 220, 406));
            assertEquals(87, bed(shaped, 304, 406), 1e-6);
            assertTrue(bed(shaped, 260, 406) > 80 && bed(shaped, 260, 406) < 87);
            var before = new BlockSample();
            var after = new BlockSample();
            int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE;
            for (int z = 379; z <= 421; z++) {
                int previous = 0, crest = -1;
                for (int x = 120; x <= 320; x++) {
                    old.sampleForPlacement(x, z, 93, before);
                    shaped.sampleForPlacement(x, z, 93, after);
                    assertEquals(before.water, after.water);
                    assertEquals(before.columnClass, after.columnClass);
                    if (!Double.isFinite(after.water)) {
                        assertEquals(before.height, after.height);
                        continue;
                    }
                    int y = (int) after.bed;
                    if (x > 120) assertTrue(Math.abs(y - previous) <= 2, x + "," + z);
                    if (x > 220 && y == 87 && crest < 0) crest = x;
                    previous = y;
                }
                if (Math.abs(z - 406) <= 7) {
                    assertTrue(crest > 260 && crest <= 300);
                    left = Math.min(left, crest);
                    right = Math.max(right, crest);
                }
            }
            assertTrue(right - left >= 3, "The crest must cross several stations");
        }
    }

    private static double bed(FluvialReader reader, int x, int z) {
        var p = new BlockSample();
        reader.sampleForPlacement(x, z, 93, p);
        return p.bed;
    }
}
