package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion.Ground;
import raccoonman.reterraforged.world.worldgen.feature.ValleyCover;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static org.junit.jupiter.api.Assertions.*;

class ContinuousSidesTest {
    private static final int AXIS = 420;
    private static final String SIDES = "rtf.fluvial.sides";

    private static FluvialReader open(StoredForm form, boolean enabled) {
        String before = System.setProperty(SIDES, Boolean.toString(enabled));
        try {
            return new FluvialReader(form);
        } finally {
            if (before == null) System.clearProperty(SIDES);
            else System.setProperty(SIDES, before);
        }
    }

    private static StoredForm valley() {
        var flat = GateFixtures.flatForm(0, new int[]{32, 32, 34, 35}, 96, 110,
            "heldBetweenRivers", "1", "riverSurface", "1", "lakeEnds", "1");
        var line = new GateFixtures.Drawn().at(540, AXIS, 116, 14).to(972, AXIS, 84, 14, 6);
        var v = GateFixtures.drawnVectors(flat, line);
        int count = RiverTable.rowStarts(v.start, v.x, v.z)[1];
        var columns = RiverTable.neutralColumns(count, 1);
        Arrays.fill(columns[RiverTable.Column.BANK_LEFT.ordinal()], (byte) RiverTable.BANK_AS_GROUND);
        Arrays.fill(columns[RiverTable.Column.BANK_RIGHT.ordinal()], (byte) RiverTable.BANK_AS_GROUND);
        var table = RiverTable.of(v.start, v.x, v.z, columns, new int[]{0, 57},
            new byte[]{RiverTypes.POOL_RIFFLE, RiverTypes.BEDROCK}, new byte[]{-1, -1});
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, 6, 176, 132, 40, flat.header.read);
        int n = h.width * h.height;
        var flags = new byte[n];
        var marks = new byte[n];
        var rock = new byte[n];
        var lake = new short[n];
        var ground = new float[n];
        for (int j = 0; j < h.height; j++) for (int i = 0; i < h.width; i++) {
            int k = i + h.width * j;
            flags[k] = StoredForm.OWNED;
            ground[k] = 132;
            if (i >= 127) rock[k] = -1;
            if (i >= 121 && i <= 128) flags[k] |= StoredForm.FLOODPLAIN;
            if (i >= 125 && i <= 128) marks[k] |= StoredForm.CORRIDOR;
            if (i == 130) flags[k] |= StoredForm.FILLED;
            if (i >= 112 && i <= 114 && j >= 74 && j <= 77) {
                lake[k] = 1;
                ground[k] = 96;
                flags[k] |= StoredForm.LAKE;
            }
        }
        var tiles = StoredForm.buildTiles(h, new float[n], ground, flags, lake, rock, null, marks);
        return new StoredForm(h, tiles, v).withRiverTable(table);
    }

    @Test void neighbouringSidesAcrossATileBorder() throws IOException {
        var plan = RillPlan.readOrdered(31, true, true,
            i -> new RillPlan.Column(813, 383 + i, 120 - i * 4 / 5, 121 - i * 4 / 5));
        var out = new BlockSample();
        int[] north = new int[241];
        Arrays.fill(north, Integer.MIN_VALUE);
        int westCount = 0, eastCount = 0;
        try (var r = open(valley(), true)) {
            for (int z = 384; z <= 456; z++) {
                int left = Integer.MIN_VALUE;
                for (int x = 648; x <= 888; x++) {
                    r.sampleForPlacement(x, z, 132, out, false, plan);
                    int i = x - 648;
                    if (Double.isFinite(out.water) || out.rillAt(plan, x, z) != null) {
                        left = north[i] = Integer.MIN_VALUE;
                        continue;
                    }
                    int top = (int) Math.floor(out.height);
                    if (left != Integer.MIN_VALUE) adjacent(x, z, left, top);
                    if (north[i] != Integer.MIN_VALUE) adjacent(x, z, north[i], top);
                    north[i] = left = top;
                    if (out.sideCut > 0) {
                        if (x < StoredForm.TILE * 6) westCount++;
                        else eastCount++;
                    }
                }
            }
        }
        assertTrue(westCount > 0 && eastCount > 0);
    }

    private static void adjacent(int x, int z, int a, int b) {
        assertTrue(Math.abs(a - b) <= 4, () -> "At " + x + "," + z + " from " + a + " to " + b);
    }

    @Test void bothBanksLeaveTheLakeOutletAndTheFootOfTheFallOnALean() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "heldBetweenRivers", "1");
        var wide = new GateFixtures.Drawn().at(300, AXIS, 112, 50).at(370, AXIS, 112, 50)
            .at(371, AXIS, 92, 50).to(700, AXIS, 92, 50, 16);
        var v = GateFixtures.drawnVectors(flat, wide);
        var table = RiverTable.neutral(v, 1);
        Arrays.fill(table.bankLeft, (byte) RiverTable.BANK_AS_GROUND);
        Arrays.fill(table.bankRight, (byte) RiverTable.BANK_AS_GROUND);
        table.types.type()[0] = RiverTypes.MOUTH;
        table.reach[0] = ColumnClass.PLACE_ROCK;
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        try (var r = open(form, true)) {
            var out = new BlockSample();
            for (int side : new int[]{-1, 1}) for (int x : new int[]{310, 376, 411, 540}) {
                double level = x < 370 ? 112 : 92;
                int previous = (int) level;
                for (int d = 0; d < 40; d++) {
                    int z = AXIS + side * (25 + d);
                    r.sampleForPlacement(x, z, 132, out);
                    if (d == 0) assertTrue(out.height >= level && out.height <= level + 6);
                    else adjacent(x, z, previous, (int) out.height);
                    previous = (int) out.height;
                }
            }
        }
    }

    @Test void turfBreaksTheOutcropsAndKeepsTheLedges() {
        for (int rock : new int[]{0, ColumnClass.HARD_SIDE}) {
            short marks = (short) (rock | ColumnClass.SIDE);
            assertEquals(Ground.KEEP, ValleyCover.ground((short) (marks | ColumnClass.LEDGE), 14, 75));
            assertEquals(Ground.SCREE, ValleyCover.ground((short) (marks | ColumnClass.of(0, ColumnClass.PLACE_SCREE, 0, 0)), 14, 75));
            int stone = 0;
            for (int z = 380; z < 444; z++) {
                int run = 0;
                for (int x = 660; x < 788; x++) {
                    var cover = ValleyCover.ground(marks, x, z);
                    if (cover == Ground.ROCK) stone++;
                    run = cover == Ground.KEEP || cover == Ground.SCREE ? 0 : run + 1;
                    assertTrue(run <= 32);
                }
            }
            assertTrue(stone > 0 && stone <= 128 * 64 * (rock == 0 ? 0.5 : 0.75));
        }
    }

    @Test void unchangedGroundAtZeroStrengthAndBeyondTheReach() {
        var form = valley();
        Arrays.fill(form.vectors.table.types.type(), (byte) RiverTypes.SNOW);
        try (var on = open(form, true); var off = open(form, false)) {
            var a = new BlockSample();
            var b = new BlockSample();
            for (int z = AXIS - 8; z <= AXIS + 9; z++) {
                on.sampleForPlacement(768, z, 132, a);
                off.sampleForPlacement(768, z, 132, b);
                assertEquals(Double.doubleToRawLongBits(b.height), Double.doubleToRawLongBits(a.height));
                assertEquals(b.water, a.water);
                assertEquals(b.columnClass, a.columnClass);
            }
        }
        form = valley();
        try (var on = open(form, true); var off = open(form, false)) {
            var a = new BlockSample();
            var b = new BlockSample();
            for (int z : new int[]{AXIS - 32, AXIS + 32}) {
                on.sampleForPlacement(768, z, 132, a);
                off.sampleForPlacement(768, z, 132, b);
                assertEquals(Double.doubleToRawLongBits(b.height), Double.doubleToRawLongBits(a.height));
                assertEquals(b.columnClass, a.columnClass);
            }
        }
    }

    @Test void aSpringAboveAFourBlockDropKeepsTheUpperSeal() {
        var plain = GateFixtures.flatForm(0, null, 0, 0, "heldBetweenRivers", "1");
        var creek = new GateFixtures.Drawn().at(400, 400, 213.1, 2.4)
            .at(401, 401, 209.9, 2.4).to(470, 470, 209.9, 4, 5);
        var v = GateFixtures.drawnVectors(plain, creek);
        var table = RiverTable.neutral(v, 1);
        table.types.type()[0] = RiverTypes.STEP_POOL;
        Arrays.fill(table.bankLeft, (byte) RiverTable.BANK_AS_GROUND);
        Arrays.fill(table.bankRight, (byte) RiverTable.BANK_AS_GROUND);
        var form = new StoredForm(plain.header, plain.tiles, v).withRiverTable(table);
        try (var on = open(form, true)) {
            var out = new BlockSample();
            for (int x = 398; x <= 406; x++) {
                on.sampleForPlacement(x, 400, 219, out);
                if (Double.isFinite(out.water)) continue;
                double height = out.height;
                for (int k = 0; k < 4; k++) {
                    on.sampleForPlacement(x + FluvialReader.OFFSET_X[k], 400 + FluvialReader.OFFSET_Z[k], 219, out);
                    if (Double.isFinite(out.water)) assertTrue(height >= out.water && height <= out.water + 6);
                }
            }
        }
    }
}
