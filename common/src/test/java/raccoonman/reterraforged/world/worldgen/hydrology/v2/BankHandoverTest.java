package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BankHandoverTest {
    private static final byte GROUND = (byte) RiverTable.BANK_AS_GROUND;
    private static final int WATER = 280;

    private static StoredForm reach() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var path = new GateFixtures.Drawn().at(100, 200, WATER, 6).to(260, 200, WATER, 6, 4);
        var v = GateFixtures.drawnVectors(flat, path);
        var rows = RiverTable.of(v.start, v.x, v.z, RiverTable.neutralColumns(41, 1),
            new int[] {0}, new byte[] {RiverTypes.SNOW}, new byte[] {1});
        for (byte[] side : new byte[][] {rows.bankLeft, rows.bankRight}) {
            Arrays.fill(side, 0, 12, GROUND);
            Arrays.fill(side, 16, 18, GROUND);
            Arrays.fill(side, 24, 41, GROUND);
        }
        rows.bankLeft[12] = 0;
        rows.bankRight[12] = (byte) RiverTable.SHORT_BANK;
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        form.header.read.softWaters = form.header.read.shortRims = true;
        return form;
    }

    private static void write(StoredForm form) {
        float[] base = new float[form.header.width * form.header.height];
        Arrays.fill(base, 300);
        BankHandover.write(form, base, 42, BlockCompositionAssembly.Lease.none());
    }

    @Test void eachToeCutsIntoTheWallAndTheShortSpurTakesBothCuts() {
        var form = reach();
        write(form);
        var table = form.vectors.table;
        for (byte[] tops : new byte[][] {table.leftTop(), table.rightTop()}) {
            assertEquals(255, tops[0] & 255);
            assertEquals(255, tops[40] & 255);
            for (int i = 12; i < 24; i++) {
                if (i == 16 || i == 17) {
                    assertTrue((tops[i] & 255) > 8 && (tops[i] & 255) < 80);
                } else {
                    assertEquals((tops == table.leftTop() ? table.bankLeft : table.bankRight)[i], tops[i]);
                }
            }
        }
        checkPair(table, 12, -1);
        checkPair(table, 23, 1);
    }

    private static void checkPair(RiverTable table, int from, int direction) {
        int left = run(table.leftTop(), from, direction), right = run(table.rightTop(), from, direction);
        assertTrue(Math.abs(left - right) >= 1 && Math.abs(left - right) <= 3);
    }

    private static int run(byte[] tops, int from, int direction) {
        int previous = RiverTable.bank(tops, from, 8), firstRise = -1, firstStep = 0;
        boolean broken = false;
        for (int i = 1; i <= 7; i++) {
            int top = tops[from + i * direction] & 255;
            if (top == 255) {
                assertTrue(firstRise >= 1 && i - firstRise >= 2 && i - firstRise <= 4);
                assertTrue(broken);
                return i;
            }
            assertTrue(top >= previous && top <= 160);
            if (top > 9 && firstRise < 0) {
                firstRise = i;
                firstStep = top - previous;
            } else if (firstRise > 0 && top - previous != firstStep) broken = true;
            previous = top;
        }
        throw new AssertionError("the side never returned to ground");
    }

    @Test void twoBlocksOfNeutralFreeboardSurviveOpeningAMarkedTable() {
        var v = reach().vectors;
        var rows = RiverTable.neutral(v, 2);
        var kinds = rows.types;
        var opened = RiverTable.attach(v, rows.columns(), kinds.firstRow(), kinds.type(), kinds.strength(), true);
        assertEquals(16, rows.bankLeft[0]);
        assertArrayEquals(rows.bankLeft, opened.table.bankLeft);
        assertArrayEquals(rows.bankRight, opened.table.bankRight);
    }

    @Test void storedCeilingsDoNotChangeTheSealOrTheWater() {
        var before = reach();
        var marked = reach();
        write(marked);
        var v = marked.vectors;
        var rows = v.table;
        var types = rows.types;
        var opened = RiverTable.attach(v, rows.columns(), types.firstRow(), types.type(), types.strength(), true);
        assertArrayEquals(before.vectors.table.bankLeft, opened.table.bankLeft);
        assertArrayEquals(before.vectors.table.bankRight, opened.table.bankRight);
        assertEquals(rows.bytes(), opened.table.bytes());
        assertSame(rows.leftTop(), RiverTable.attach(v, rows.columns(), types.firstRow(), types.type(), types.strength(), false).table.bankLeft);
        var restored = new StoredForm(marked.header, marked.tiles, opened);
        try (var a = new FluvialReader(before); var b = new FluvialReader(restored)) {
            var old = new BlockSample();
            var now = new BlockSample();
            int changes = 0;
            for (int x = 100; x < 260; x++) {
                int q = (x - 100) / 4;
                double t = (x - 100) % 4 / 4.0;
                for (int z = 192; z <= 208; z++) {
                    for (int rise : new int[] {1, 20}) {
                        assertEquals(RiverSection.sealRise(a, q, t, x, z, rise), RiverSection.sealRise(b, q, t, x, z, rise));
                    }
                    a.sample(x, z, 300, old);
                    b.sample(x, z, 300, now);
                    assertEquals(old.water, now.water);
                    if (Double.isFinite(old.water)) assertEquals(old.height, now.height);
                    else {
                        assertTrue(now.height >= WATER && now.height <= 300);
                        if (now.height < old.height) changes++;
                    }
                }
            }
            assertTrue(changes > 0);
        }
    }
}
