package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrookJogsTest {
    private static final int MARK = 64;
    private static final int LEFT = RiverTable.CAUSE_ROCK;
    private static final int RIGHT = LEFT << RiverTable.CAUSE_RIGHT_SHIFT;

    private static StoredForm brook(int marks, int width) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(64, 512, 110, width).at(960, 512, 90, width));
        var rows = RiverEdgesTest.meander(v.start, v.x, v.z);
        Arrays.fill(rows.bankLeft, (byte) RiverTable.BANK_AS_GROUND);
        Arrays.fill(rows.bankRight, (byte) RiverTable.BANK_AS_GROUND);
        rows.causes[MARK] = (byte) marks;
        return RiverEdgesTest.river(flat, v, rows);
    }

    @Test void onlyRockOnGroundSteersTheSameStreamAndEachSideVotesOnce() {
        var table = brook(LEFT, 6).vectors.table;
        int[] quarters = {0, 0, 3, 4, 0};
        for (int d = -4; d <= 4; d++) assertEquals(quarters[Math.abs(d)], BrookJogs.score(table, 0, MARK + d));
        table.causes[MARK + 1] = LEFT;
        assertEquals(4, BrookJogs.score(table, 0, MARK + 3));
        table.causes[MARK + 1] = RIGHT;
        assertEquals(1, BrookJogs.score(table, 0, MARK + 3));
        table.causes[MARK + 1] = RiverTable.CAUSE_ROOTS;
        table.bankRight[MARK] = 8;
        assertEquals(0, BrookJogs.score(table, 0, MARK + 3));
        table.bankRight[MARK] = (byte) RiverTable.BANK_AS_GROUND;
        table.bankLeft[MARK] = 8;
        assertEquals(0, BrookJogs.score(table, 0, MARK + 3));
    }

    @Test void neighbouringRowsOfAnotherBrookCannotSteerThisOne() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat,
            new GateFixtures.Drawn().at(64, 512, 110, 6).at(960, 512, 90, 6),
            new GateFixtures.Drawn().at(64, 768, 110, 6).at(960, 768, 90, 6));
        var table = RiverTable.neutral(v, 1);
        int end = table.start[1] - 1;
        table.bankLeft[end] = table.bankRight[end] = (byte) RiverTable.BANK_AS_GROUND;
        table.causes[end] = LEFT;
        assertEquals(4, BrookJogs.score(table, 0, end - 3));
        assertEquals(0, BrookJogs.score(table, 1, end + 3));
    }

    @Test void theJogComesAndGoesInACurveAndStopsAtEightWide() {
        try (var left = RiverEdgesTest.reader(brook(LEFT, 6), true, true); var right = RiverEdgesTest.reader(brook(RIGHT, 6), true, true)) {
            var jogs = left.derived().jogs();
            assertEquals(1, jogs.shift(left, 0, MARK + 3, 6));
            assertEquals(-1, right.derived().jogs().shift(right, 0, MARK + 3, 6));
            assertEquals(0.75 * 0.15625, jogs.shift(left, 0, MARK + 1.25, 6));
            assertEquals(1 - 0.15625, jogs.shift(left, 0, MARK + 3.25, 6));
            assertEquals(0.5 * 1.375, jogs.shift(left, 0, MARK + 3, 7.5));
            assertEquals(0, jogs.shift(left, 0, MARK + 3, 8));
            assertEquals(0, jogs.shift(left, 0, MARK + 4, 6));
        }
    }

    @Test void aBrookWithoutARockAsksNothingAndOneBesideAnotherWaterStaysInItsBed() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        for (int apart : new int[]{0, 10, 14}) {
            var brook = new GateFixtures.Drawn().at(64, 512, 110, 6).at(320, 512, 105, 6).at(576, 512, 100, 6).at(960, 512, 90, 6);
            var other = new GateFixtures.Drawn().at(64, 512 + apart, 80, 6).at(960, 512 + apart, 60, 6);
            var v = apart == 0 ? GateFixtures.drawnVectors(flat, brook) : GateFixtures.drawnVectors(flat, brook, other);
            var rows = RiverTable.neutral(v, 1);
            Arrays.fill(rows.bankLeft, (byte) RiverTable.BANK_AS_GROUND);
            Arrays.fill(rows.bankRight, (byte) RiverTable.BANK_AS_GROUND);
            rows.causes[MARK + 32] = LEFT;
            try (var r = RiverEdgesTest.reader(RiverEdgesTest.river(flat, v, rows), true, true)) {
                var jogs = r.derived().jogs();
                boolean room = apart != 10;
                assertFalse(jogs.on(0));
                assertEquals(room, jogs.on(1), "apart " + apart);
                assertFalse(jogs.on(2));
                assertEquals(0, RiverEdges.pad(r, 0));
                assertEquals(room ? 1 : 0, RiverEdges.pad(r, 1));
                assertEquals(room ? 1 : 0, RiverEdges.atArc(r, 0, 4 * (MARK + 35), new BlockSample()).centre());
            }
        }
    }

    @Test void twoBrooksTurningTowardEachOtherKeepThreeDryColumns() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat,
            new GateFixtures.Drawn().at(64, 512.5, 110, 7).at(960, 512.5, 90, 7),
            new GateFixtures.Drawn().at(64, 524.5, 110, 7).at(960, 524.5, 90, 7));
        var rows = RiverTable.neutral(v, 1);
        Arrays.fill(rows.bankLeft, (byte) RiverTable.BANK_AS_GROUND);
        Arrays.fill(rows.bankRight, (byte) RiverTable.BANK_AS_GROUND);
        rows.causes[MARK] = LEFT;
        rows.causes[rows.start[1] + MARK] = RIGHT;
        var form = RiverEdgesTest.river(flat, v, rows);
        form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        try (var r = RiverEdgesTest.reader(form, true, true)) {
            int at = (MARK + 3) * RiverTable.ROW_BLOCKS;
            var scratch = new BlockSample();
            double north = 512.5 + RiverEdges.atArc(r, 0, at, scratch).right();
            double south = 524.5 + RiverEdges.atArc(r, 1, at, scratch).left();
            int dry = (int) Math.floor(south) - (int) Math.ceil(north) + 1;
            assertTrue(dry >= 3, dry + " dry columns between " + north + " and " + south);
        }
    }

    @Test void bothPoolsSwingAwayAndTheSpurFollowsItsOwnBankWithoutChangingTheGrade() {
        for (int mark : new int[]{LEFT, RIGHT, LEFT | RIGHT}) {
            var form = brook(mark, 6);
            try (var r = RiverEdgesTest.reader(form, true, true);
                 var old = RiverEdgesTest.reader(form, false, true);
                 var plain = RiverEdgesTest.reader(brook(0, 6), true, true)) {
                var scratch = new BlockSample();
                for (int d = -16; d <= 16; d++) {
                    int arc = MARK * RiverTable.ROW_BLOCKS + d;
                    var e = RiverEdges.atArc(r, 0, arc, scratch);
                    double half = e.halfWidth(), centre = e.centre();
                    assertTrue(e.left() >= -4 && e.left() <= -2 && e.right() >= 2 && e.right() <= 4);
                    if (Math.abs(d) <= 4) {
                        assertEquals(0, e.bedFade);
                        var free = RiverEdges.atArc(plain, 0, arc, scratch);
                        assertEquals(free.centre(), centre, 1e-12);
                        assertEquals(free.halfWidth(), half, 1e-12);
                    }
                    if (Math.abs(d) >= 12) {
                        var free = RiverEdges.atArc(plain, 0, arc, scratch);
                        assertEquals(free.halfWidth(), half, 1e-12);
                        if (Math.abs(d) == 12 && mark != (LEFT | RIGHT)) {
                            assertEquals((mark == LEFT ? 1 : -1) * (1 - Math.abs(half - 3)), centre, 1e-12);
                        } else if (mark == (LEFT | RIGHT) || Math.abs(d) == 16) {
                            assertEquals(free.centre(), centre, 1e-12);
                        }
                    }
                    var original = RiverEdges.atArc(old, 0, arc, scratch);
                    assertEquals(0, original.centre());
                    assertEquals(3, original.halfWidth());
                    r.sample(64 + arc, 512, 130, scratch);
                    assertEquals(old.effectiveLevel(0, arc / 896.0), scratch.water);
                    assertTrue(scratch.bed <= scratch.water - 1);
                }
            }
        }
    }
}
