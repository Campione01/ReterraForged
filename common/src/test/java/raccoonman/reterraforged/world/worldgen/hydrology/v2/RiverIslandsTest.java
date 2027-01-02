package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import static org.junit.jupiter.api.Assertions.*;

class RiverIslandsTest {
    private static final int START = 96, AXIS = 240, WATER = 90;

    /** How far both edges of every row of a bar reach out, in blocks: the one at the wider arm and the one at the lee. */
    private static double[][] edges(RiverTable table, int first, int last, double middle) {
        int side = middle > 0 ? 1 : -1;
        double[][] edges = new double[2][last - first + 1];
        for (int row = first; row <= last; row++) {
            double at = table.islandAt[row] * RiverTable.ISLAND_AT_BLOCKS, half = (table.islandHalf[row] & 255) * RiverTable.ISLAND_HALF_BLOCKS;
            edges[0][row - first] = half - side * at;
            edges[1][row - first] = side * at + half;
        }
        return edges;
    }

    /** Places where an edge turns back by more than a block and a half before it goes on. */
    private static List<Integer> bays(double[] edge) {
        var bays = new java.util.ArrayList<Integer>();
        double high = edge[0], low = edge[0];
        int at = 0;
        for (int i = 1; i < edge.length; i++) {
            if (edge[i] < low) {
                low = edge[i];
                at = i;
            }
            if (edge[i] - low > 1.5) {
                if (high - low > 1.5) bays.add(at);
                high = low = edge[i];
            } else high = Math.max(high, edge[i]);
        }
        return bays;
    }

    /** How far an edge stays behind its outline without bays, never above 0. The outline of a bar is bent outwards everywhere. */
    private static double[] dents(double[] edge) {
        double[] dents = new double[edge.length];
        for (int i = 0; i < edge.length; i++) {
            double outline = edge[i];
            for (int a = 0; a < i; a++) {
                for (int b = i + 1; b < edge.length; b++) outline = Math.max(outline, edge[a] + (edge[b] - edge[a]) * (i - a) / (b - a));
            }
            dents[i] = edge[i] - outline;
        }
        return dents;
    }

    /** Deep line of a row of {@link #reach}, share of the half width: it swings from bank to bank and back in 240 blocks. */
    private static double deepLine(int row, int seed) {
        return Math.sin(2 * Math.PI * (row / 60.0 + seed * 0.37));
    }

    /** One draw of bars in a straight reach 64 wide, whose deep line swings by {@code swing} of the half width. */
    private static RiverTable reach(int seed, double swing) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, straight(64));
        var table = RiverTable.neutral(v, 1);
        for (int row = 1; row < table.rows(); row++) table.deepAt[row] = (byte) Math.round(127 * swing * deepLine(row, seed));
        double[] arc = new double[v.x.length];
        Arrays.setAll(arc, i -> v.x[i] - START);
        var maker = new MiddleBars(seed, table, v, arc, 0);
        for (int row = 1; row <= 80; row++) maker.measure(row, 1, 64, 0, (row - 1) / 2);
        maker.lay(80, seed % 3 == 0);
        return table;
    }

    private static double correlation(double[] a, double[] b) {
        double x = Arrays.stream(a).average().orElseThrow(), y = Arrays.stream(b).average().orElseThrow();
        double xx = 0, yy = 0, xy = 0;
        for (int i = 0; i < a.length; i++) {
            xx += (a[i] - x) * (a[i] - x);
            yy += (b[i] - y) * (b[i] - y);
            xy += (a[i] - x) * (b[i] - y);
        }
        return xx == 0 || yy == 0 ? 0 : xy / Math.sqrt(xx * yy);
    }

    @Test void whereTheDeepWaterComesNearTheBarGivesWayAndWhereItLeavesTheBarHoldsOut() {
        int bars = 0, follow = 0;
        for (int seed = 1; seed <= 40; seed++) {
            var still = reach(seed, 0);
            var table = reach(seed, 0.5);
            for (int row = 1; row < table.rows(); row++) {
                if (table.islandHalf[row] == 0) continue;
                int first = row;
                while (table.islandHalf[row + 1] != 0) row++;
                if (row - first < 16) continue;
                double middle = middle(table.islandAt, 0.5 * (first + row));
                double[][] edges = edges(table, first, row, middle), before = edges(still, first, row, middle);
                for (int i = 0; i <= row - first; i++) {
                    assertTrue(edges[0][i] <= 27.5 && edges[1][i] <= 27.5, "An arm keeps four blocks and a half");
                }
                // Behind the head only the current shapes this edge: how far it reaches out against how far away the deep water is.
                int from = 2 * (row - first) / 5, to = row - first - 1;
                double[] out = Arrays.copyOfRange(edges[0], from, to), away = new double[to - from];
                for (int i = 0; i < away.length; i++) away[i] = -Math.signum(middle) * table.deepAt[first + from + i];
                bars++;
                if (correlation(out, away) > 0.7) follow++;
                // The arm is a channel of its own from the head on: a shallow there, then a pool at one side by the width of the arm.
                double swing = 0;
                for (int i = first; i <= row; i++) swing = Math.max(swing, Math.abs(table.deepAt[i]) * RiverTable.DEEP_AT_SHARE);
                assertTrue(row - first < 25 || swing > 0.45, "seed " + seed + ": the deep line leaves the middle of the arm by " + swing);
                // The slack water behind the widest place knows nothing of it.
                int widest = (row - first) / 2 - 1;
                assertEquals(before[1][widest], edges[1][widest], 1.01);
            }
        }
        assertTrue(bars > 25, bars + " bars");
        assertTrue(follow >= 0.9 * bars, follow + " of " + bars + " bars follow the deep line of their arm");
    }

    @Test void theDeepLineOfAnArmStaysWholeWhereTheEdgeOfABarCrossesTheMiddle() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, straight(64));
        var table = RiverTable.neutral(v, 1);
        Arrays.fill(table.deepBy, 1, 60, (byte) (4 / RiverTable.FINE_BLOCKS));
        // Ten blocks to either side of an axis that moves from 6 to 14 blocks beside the middle.
        for (int row = 10; row <= 42; row++) {
            table.islandAt[row] = (byte) Math.round((6 + (row - 10) / 4.0) / RiverTable.ISLAND_AT_BLOCKS);
            table.islandHalf[row] = (byte) (10 / RiverTable.ISLAND_HALF_BLOCKS);
            table.islandTop[row] = MiddleBars.SAND;
        }
        var out = new BlockSample();
        for (double share : new double[]{-0.4, 0, 0.4}) {
            Arrays.fill(table.deepAt, 1, 60, (byte) Math.round(127 * share));
            try (var r = RiverEdgesTest.reader(RiverEdgesTest.river(flat, v, table), true, true)) {
                // The arm lies between the bank and the bar, whose edge moves from 4 blocks on this side of the middle to 4 beyond it.
                double[] before = new double[22];
                for (int x = 48; x <= 160; x++) {
                    double moved = 0;
                    for (int i = 0; i < before.length; i++) {
                        r.sample(START + x, AXIS + i - 27, WATER + 2, out);
                        assertEquals(WATER, out.water);
                        moved += Math.abs(out.bed - before[i]) / before.length;
                        before[i] = out.bed;
                    }
                    if (x > 48) assertTrue(moved < 0.5, "share " + share + ": the bed differs by " + moved + " on the mean from block "
                        + (x - 1) + " to " + x);
                }
            }
        }
    }

    @Test void theCurrentKeepsOneSideOfABarEvenAndTheLeeHasBaysOfUnlikeLength() {
        int bars = 0, ragged = 0;
        var runs = new java.util.ArrayList<Integer>();
        for (int seed = 1; seed <= 40; seed++) {
            var table = reach(seed, 0);
            for (int row = 1; row < table.rows(); row++) {
                if (table.islandHalf[row] == 0) continue;
                int first = row;
                while (table.islandHalf[row + 1] != 0) row++;
                if (row - first < 16) continue;
                bars++;
                double[][] edges = edges(table, first, row, middle(table.islandAt, 0.5 * (first + row)));
                // One pool of the arm at the most lies against the bar and scours one long hollow.
                assertTrue(bays(edges[0]).size() <= 1, "At the current " + bays(edges[0]));
                // The tail narrows all the way, so a bay there does not have to turn back.
                var lee = bays(dents(edges[1]));
                ragged += lee.size();
                for (int i = 1; i < lee.size(); i++) runs.add(lee.get(i) - lee.get(i - 1));
            }
        }
        assertTrue(bars > 25, bars + " bars");
        assertTrue(ragged > bars, ragged + " bays at the lee of " + bars + " bars");
        double mean = runs.stream().mapToInt(i -> i).average().orElseThrow();
        double spread = Math.sqrt(runs.stream().mapToDouble(i -> (i - mean) * (i - mean)).average().orElseThrow());
        assertTrue(spread > 0.25 * mean, "One beat: " + spread + " of " + mean + " rows");
    }

    @Test void aBarLaidAsAPlainRowReadsAsItsRowsSay() {
        var form = cycle(RiverTypes.MEANDERING, 64, 0, true);
        var table = form.vectors.table;
        try (var r = RiverEdgesTest.reader(form, true, true)) {
            int land = 0;
            for (int x = 8; x <= 160; x++) {
                for (int z = -24; z <= 24; z++) {
                    boolean dry = Double.isFinite(RiverSection.island(table, 0, x / 4.0, z));
                    assertEquals(dry, RiverSection.islandAt(r, x / 8, (x % 8) / 8.0, START + x, AXIS + z));
                    if (dry) land++;
                }
            }
            assertTrue(land > 200);
        }
    }

    @Test void theBaysOfABraidStayPutWhenAnotherRiverIsPackedBeforeIt() {
        var braid = new GateFixtures.Drawn().at(START, AXIS, 99, 44).to(936, AXIS, WATER, 44, 8);
        var other = new GateFixtures.Drawn().at(START, 800, 99, 16).at(200, 800, WATER, 16);
        var alone = river(RiverTypes.BRAIDED, braid).vectors.table;
        var packed = river(RiverTypes.BRAIDED, other, braid).vectors.table;
        int bars = 0;
        for (int i = 0; i < alone.rows(); i++) {
            int j = packed.start[1] + i;
            if (alone.islandHalf[i] != 0 || alone.island2Half[i] != 0) bars++;
            assertEquals(alone.islandAt[i], packed.islandAt[j], "left centre at row " + i);
            assertEquals(alone.islandHalf[i], packed.islandHalf[j], "left width at row " + i);
            assertEquals(alone.island2At[i], packed.island2At[j], "right centre at row " + i);
            assertEquals(alone.island2Half[i], packed.island2Half[j], "right width at row " + i);
        }
        assertTrue(bars > 0);
    }

    @Test void braidedBarsStaggerTheirTailsAndLeaveFourBlocksInEveryArm() {
        var line = new GateFixtures.Drawn().at(START, AXIS, 99, 44).to(936, AXIS, WATER, 44, 8);
        var table = river(RiverTypes.BRAIDED, line).vectors.table;
        assertNotNull(table.island2Half);
        int bars = 0, overlaps = 0, previous = -1, end = -1;
        boolean previousRight = false;
        var lengths = new java.util.HashSet<Integer>();
        var spans = new java.util.HashSet<Double>();
        for (int row = 1; row < table.rows() - 1; row++) {
            boolean left = table.islandHalf[row] != 0, right = table.island2Half[row] != 0;
            boolean newLeft = left && table.islandHalf[row - 1] == 0;
            boolean newRight = right && table.island2Half[row - 1] == 0;
            assertFalse(newLeft && newRight);
            assertFalse(left && right && table.islandHalf[row + 1] == 0 && table.island2Half[row + 1] == 0);
            if (newLeft || newRight) {
                byte[] widths = newLeft ? table.islandHalf : table.island2Half;
                int last = row, peak = row;
                while (widths[last + 1] != 0) {
                    last++;
                    if (widths[last] > widths[peak]) peak = last;
                }
                int length = (last - row) * RiverTable.ROW_BLOCKS;
                double width = 2 * widths[peak] * RiverTable.ISLAND_HALF_BLOCKS;
                assertTrue(width >= 8 && width <= 18);
                assertTrue(length >= 30 && length <= 80);
                assertTrue(length >= 3 * width && length <= 5 * width);
                assertTrue(peak - row < last - peak);
                for (int i = row; i < peak; i++) assertTrue(widths[i] <= widths[i + 1]);
                // Bays lie behind the widest place. The spindle around them still runs out to its tip.
                for (int i = peak; i <= last; i++) assertTrue(widths[i] <= widths[peak]);
                assertTrue(widths[last] <= widths[(peak + last) / 2]);
                if (row <= end) {
                    assertNotEquals(previousRight, newRight);
                    assertTrue(3 * (row - previous) >= 2 * (end - previous));
                    assertTrue(row < end && last > end);
                    overlaps++;
                }
                previous = row;
                previousRight = newRight;
                end = last;
                bars++;
                lengths.add(length);
                spans.add(width);
            }
            for (double at = row; at < row + 1; at += 0.25) {
                checkArm(table, at, 22, -22);
                checkArm(table, at, 22, 22);
                if ((left || table.islandHalf[row + 1] != 0) && (right || table.island2Half[row + 1] != 0)) {
                    double a = middle(table.islandAt, at), b = middle(table.island2At, at);
                    assertTrue(a < b);
                    checkArm(table, at, 22, (a + b) * 0.5);
                }
            }
        }
        assertTrue(bars > 3 && overlaps > 0);
        assertTrue(lengths.size() > 1 && spans.size() > 1);
    }

    @Test void aFourBlockMixLeansDownstreamWithoutCuttingTheBar() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var table = RiverTable.neutral(GateFixtures.drawnVectors(flat, straight(48)), 1);
        Arrays.fill(table.islandHalf, 1, 30, (byte) 48);
        var out = new BlockSample();
        for (boolean mature : new boolean[]{false, true}) {
            for (int row = 1; row <= 28; row++) table.islandTop[row] = MiddleBars.top(mature, row, 27, row - 18);
            // A young bar changes from gravel to sand, an established one from turf to sand.
            int previous = 0;
            for (int across : new int[]{-4, 4}) {
                int first = -1, mixed = 0;
                for (int block = 64; block < 88; block++) {
                    int row = block / RiverTable.ROW_BLOCKS;
                    double f = block / (double) RiverTable.ROW_BLOCKS - row;
                    int height = MiddleBars.surface(table, 0, row, row + 1, f, across, block, AXIS, false, out, null, null);
                    int part = ColumnClass.middleBar(out.columnClass);
                    double noise = ShoreCurve.noise(73, block, AXIS, 5);
                    assertEquals(mature && row + f + 0.45 * noise < 18.5 ? 2 : 1, height);
                    if (part == ColumnClass.BAR_GRAVEL_MIX || part == ColumnClass.BAR_SAND_MIX || part == ColumnClass.BAR_TURF_MIX) {
                        if (mixed++ == 0) first = block;
                    }
                }
                assertEquals(4, mixed);
                assertTrue(first > previous);
                previous = first;
            }
        }
    }

    @Test void theTongueChangesOnlyTheMineralCoverInNewWorlds() {
        TestContexts.bootstrapMinecraft();
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var lines = GateFixtures.drawnVectors(flat, straight(64));
        var arc = new double[lines.x.length];
        Arrays.setAll(arc, i -> lines.x[i] - START);
        var table = RiverTable.neutral(lines, 1);
        Arrays.fill(table.islandHalf, 1, 29, (byte) 44);
        var p = Presets.makeRTFDefault();
        for (int version : new int[]{WorldRules.ORIGINAL, WorldRules.RIVER_FACE_COVER, WorldRules.BAR_FRONT}) {
            var levels = new Levels(TestContexts.withRules(p, version));
            var base = new BlockSample();
            var trial = new BlockSample();
            SideSteps.tile(trial, new Cell[1], 1, 0, 0, levels);
            int changed = 0;
            for (boolean mature : new boolean[]{false, true}) {
                for (int i = 1; i <= 28; i++) {
                    byte top = MiddleBars.top(mature, i, 27, i - 18);
                    if (top == MiddleBars.OLD) top |= RiverTable.ISLAND_WOODED;
                    table.islandTop[i] = top;
                }
                for (int block = 4; block < 112; block++) {
                    int row = block / 4;
                    double f = block % 4 * 0.25;
                    for (int x = -10; x <= 10; x++) {
                        int high = MiddleBars.surface(table, 0, row, row + 1, f, x, START + block, AXIS + x,
                            false, base, lines, arc);
                        assertEquals(high, MiddleBars.surface(table, 0, row, row + 1, f, x, START + block, AXIS + x,
                            false, trial, lines, arc));
                        if (base.columnClass == trial.columnClass) continue;
                        assertTrue(mineral(base.columnClass) && mineral(trial.columnClass));
                        changed++;
                    }
                }
            }
            assertEquals(version == WorldRules.BAR_FRONT, changed > 0);
        }
    }

    @Test void gravelFollowsTheWiderArmAndNarrowBarsStayAsDrawn() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var lines = GateFixtures.drawnVectors(flat, straight(64));
        var arc = new double[lines.x.length];
        Arrays.setAll(arc, i -> lines.x[i] - START);
        var table = RiverTable.neutral(lines, 1);
        Arrays.fill(table.islandHalf, 1, 29, (byte) 44);
        for (int i = 1; i <= 28; i++) table.islandTop[i] = MiddleBars.top(false, i, 27, i - 12);
        for (int sign : new int[]{-1, 1}) {
            Arrays.fill(table.islandAt, 1, 29, (byte) (-sign * 14));
            int strong = 0, lee = 0;
            for (int d = 17; d < 83; d++) {
                for (int cross = -10; cross <= 10; cross++) {
                    int part = BarFront.grain(table, lines, arc, 0, table.islandHalf, table.islandAt, table.islandTop,
                        d / 4, d % 4 * 0.25, cross * sign, 11, 0, d < 50 ? ColumnClass.BAR_HEAD : ColumnClass.BAR_TAIL);
                    if (d < 30) assertEquals(ColumnClass.BAR_HEAD, part);
                    if (d > 69) assertEquals(ColumnClass.BAR_TAIL, part);
                    if (part == ColumnClass.BAR_HEAD && cross >= 4) strong++;
                    if (part == ColumnClass.BAR_HEAD && cross <= -4) lee++;
                }
            }
            assertTrue(strong > lee + 35);
        }
        Arrays.fill(table.islandHalf, 1, 29, (byte) 15);
        assertEquals(ColumnClass.BAR_SAND_MIX, BarFront.grain(table, lines, arc, 0, table.islandHalf, table.islandAt,
            table.islandTop, 12, 0.5, 0, 3.75, 0, ColumnClass.BAR_SAND_MIX));
    }

    @Test void theTipIsInsideBothMarginsAndTheRimWaveMovesTheFourBlockMix() {
        assertEquals(5, BarFront.tongue(5, 10, 5, 10));
        assertEquals(-5, BarFront.tongue(-10, 10, 5, 10));
        assertEquals(-5, BarFront.tongue(10, 10, 5, 10));
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var lines = GateFixtures.drawnVectors(flat, straight(64));
        var arc = new double[lines.x.length];
        Arrays.setAll(arc, i -> lines.x[i] - START);
        var table = RiverTable.neutral(lines, 1);
        Arrays.fill(table.islandAt, 1, 29, (byte) -14);
        Arrays.fill(table.islandHalf, 1, 29, (byte) 40);
        for (int i = 1; i <= 28; i++) table.islandTop[i] = MiddleBars.top(false, i, 27, i - 12);
        for (int wave : new int[]{-1, 0, 1}) {
            int gravel = 0, sand = 0, first = -1;
            for (int d = 44; d <= 62; d++) {
                int part = BarFront.grain(table, lines, arc, 0, table.islandHalf, table.islandAt, table.islandTop,
                    d / 4, d % 4 * 0.25, 5, 10, wave, ColumnClass.BAR_TAIL);
                if (part == ColumnClass.BAR_GRAVEL_MIX && gravel++ == 0) first = d;
                if (part == ColumnClass.BAR_SAND_MIX) sand++;
            }
            assertEquals(2, gravel);
            assertEquals(2, sand);
            assertEquals((int) Math.ceil(53 - wave * 1.75), first);
        }
    }

    private static boolean mineral(short marks) {
        return switch (ColumnClass.middleBar(marks)) {
            case ColumnClass.BAR_HEAD, ColumnClass.BAR_TAIL, ColumnClass.BAR_GRAVEL_MIX, ColumnClass.BAR_SAND_MIX -> true;
            default -> false;
        };
    }

    @Test void theMapOfTheEditorDrawsABarByTheRuleOfItsWorld() {
        var form = variedBars();
        form.header.read.riverSurface = true;
        var identity = new PreviewProjection.Identity("bars", 0);
        var request = new PreviewProjection.Request(PreviewProjection.Status.READY, identity);
        var old = new PreviewProjection.Pixel();
        var now = new PreviewProjection.Pixel();
        now.barFront = true;
        var point = new BlockSample();
        point.barFront = true;
        int changed = 0, end = START + (form.vectors.table.rows() - 2) * RiverTable.ROW_BLOCKS;
        try (var reader = new FluvialReader(form)) {
            for (int x = START + 4; x < end; x++) {
                for (int z = AXIS - 19; z <= AXIS + 19; z++) {
                    assertTrue(PreviewProjection.sample(identity, request, (a, b) -> WATER + 2, reader, TOPS, x, z, old));
                    assertTrue(PreviewProjection.sample(identity, request, (a, b) -> WATER + 2, reader, TOPS, x, z, now));
                    assertEquals(old.solidY(), now.solidY());
                    assertEquals(old.waterY(), now.waterY());
                    reader.sample(x, z, WATER + 2, point);
                    short was = old.surface().columnClass, is = now.surface().columnClass;
                    assertEquals(point.columnClass, is);
                    if (was == is) continue;
                    assertTrue(mineral(was) && mineral(is));
                    changed++;
                }
            }
        }
        assertTrue(changed > 0);
    }

    private static final Round6Contracts.Quantizer TOPS = new Round6Contracts.Quantizer() {
        @Override public int solidTopY(double ground) { return (int) Math.floor(ground); }
        @Override public int waterTopY(double water) { return (int) Math.floor(water); }
    };

    private static StoredForm variedBars() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, straight(40));
        var table = RiverTable.neutral(v, 1);
        try (var line = RiverLine.open()) {
            System.setProperty("rtf.fluvial.middleBars", "true");
            double[] arc = new double[v.x.length];
            Arrays.setAll(arc, i -> v.x[i] - START);
            var deposits = new RiverIslands(table, v, 42, RiverPieces.MIDDLE_BARS.on(), arc, 0);
            var rhythm = new RiverRhythm(42, RiverCrossings.NONE);
            for (int n = 0; n < 10; n++) {
                for (int row = 1 + 21 * n; row < 20 + 21 * n; row++) {
                    int q = (row - 1) / 2;
                    deposits.include(row, q, RiverTypes.MEANDERING, 40, 0, rhythm, true, false, 0);
                }
                deposits.finish();
            }
            return new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        }
    }

    @Test void variedBarsAlternateAndKeepBothPassagesThroughTheirWholeLength() {
        var form = variedBars();
        var table = form.vectors.table;
        assertTrue(form.header.read.variedBars);
        int count = 0;
        double previous = 0;
        var out = new BlockSample();
        try (var reader = new FluvialReader(form)) {
            for (int row = 1; row < table.rows(); row++) {
                if (table.islandHalf[row] == 0) continue;
                int first = row, peak = row;
                while (table.islandHalf[row + 1] != 0) {
                    row++;
                    if (table.islandHalf[row] > table.islandHalf[peak]) peak = row;
                }
                double width = table.islandHalf[peak] * 2 * RiverTable.ISLAND_HALF_BLOCKS;
                int length = (row - first) * RiverTable.ROW_BLOCKS;
                assertTrue(width >= 5 && width <= 16);
                assertTrue(length >= 3 * width && length <= 10 * width && length <= 200);
                // The body of the bar lies beside the middle. Single rows give way to the current.
                int from = first + (row - first + 3) / 4, to = row - (row - first + 3) / 4;
                double offset = 0;
                for (int i = from; i <= to; i++) offset += table.islandAt[i] * RiverTable.ISLAND_AT_BLOCKS / (to - from + 1);
                assertTrue(Math.abs(offset) >= 0.12 * 40, "Axis " + offset);
                assertTrue(previous == 0 || previous * offset < 0);
                previous = offset;
                for (double at = first; at <= row; at += 0.25) {
                    assertTrue(Math.abs(middle(table.islandAt, at)) <= 10);
                    checkArm(table, at, 20, -20);
                    checkArm(table, at, 20, 20);
                }
                for (int tip : new int[]{first, row}) {
                    int z = AXIS + (int) Math.round(middle(table.islandAt, tip));
                    reader.sample(START + tip * RiverTable.ROW_BLOCKS, z, WATER + 2, out);
                    int part = tip == first ? ColumnClass.BAR_HEAD : ColumnClass.BAR_TAIL;
                    assertEquals(part, ColumnClass.middleBar(out.columnClass));
                    assertEquals(WATER + 1, out.height);
                }
                count++;
            }
        }
        assertTrue(count >= 2 && count < 10);
    }

    @ParameterizedTest
    @ValueSource(ints = {13, 10})
    void aPinchBesideTheLastRowOrInsideTheBarLeavesOnlyWater(int pinch) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn();
        int end = 13, step = RiverTable.ROW_BLOCKS;
        for (int row = 0; row <= end; row++) {
            line.at(START + row * step, AXIS, WATER, row == pinch && row < end ? 10 : 40);
        }
        line.at(START + end * step + 1, AXIS, WATER, pinch == end ? 8 : 40);
        var v = GateFixtures.drawnVectors(flat, line);
        var table = RiverTable.neutral(v, 1);
        double[] arc = new double[v.x.length];
        Arrays.setAll(arc, i -> v.x[i] - START);
        var bars = new MiddleBars(42, table, v, arc, 0);
        for (int row = 1; row <= end; row++) bars.measure(row, 1, v.width[row], 0, row);
        assertTrue(bars.lay(end, true));
        assertTrue(table.islandHalf[pinch - 1] > 0);
        if (pinch < end) assertTrue(table.islandHalf[pinch + 1] > 0);
        assertEquals(0, table.islandHalf[pinch]);
        assertEquals(0, table.islandTop[pinch]);
        assertEquals(0, table.islandAt[pinch]);
        assertTrue(Double.isNaN(RiverSection.island(table, 0, pinch, 0)));
    }

    private static double middle(byte[] centers, double at) {
        int i = (int) at;
        return (centers[i] + (at - i) * (centers[i + 1] - centers[i])) * RiverTable.ISLAND_AT_BLOCKS;
    }

    private static void checkArm(RiverTable table, double at, double half, double across) {
        double left = RiverSection.edge(table, 0, at, half, across, false);
        double right = RiverSection.edge(table, 0, at, half, across, true);
        assertTrue(right - left >= 4);
        assertTrue(Math.ceil(right) - Math.floor(left) - 1 >= 4);
    }

    @ParameterizedTest
    @ValueSource(ints = {RiverTypes.MEANDERING, RiverTypes.BRAIDED})
    void aWoodedCycleAlwaysKeepsOneRaisedCoreBetweenGravelAndSand(int kind) {
        var form = cycle(kind, 40, 0, true);
        var rows = form.vectors.table;
        int head = -1, tail = -1;
        for (int i = 0; i < rows.rows(); i++) {
            if (rows.islandHalf[i] == 0) continue;
            if (head < 0) head = i;
            else assertEquals(tail + 1, i);
            tail = i;
        }
        assertTrue(head >= 0 && tail > head);
        assertEquals(9, rows.islandTop[head]);
        assertEquals(8, rows.islandTop[tail]);
        int middle = (head + tail) / 2;
        assertEquals(RiverTable.ISLAND_WOODED | 16, rows.islandTop[middle] & 255);
        assertTrue(rows.islandHalf[middle] * RiverTable.ISLAND_HALF_BLOCKS >= 4);
        assertTrue(RiverGrowth.upstreamWood(rows, 0, (middle + 1) * RiverTable.ROW_BLOCKS));
        int x = START + middle * RiverTable.ROW_BLOCKS;
        int z = AXIS + (int) Math.round(rows.islandAt[middle] * RiverTable.ISLAND_AT_BLOCKS);
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            reader.sample(x, z, WATER + 2, out);
            assertEquals(WATER + 2, out.height);
            assertEquals(ColumnClass.BAR_CORE, ColumnClass.middleBar(out.columnClass));
            int flags = RiverDeposit.column(reader, out, x, z, true);
            assertNotEquals(0, flags & RiverDeposit.WOODED);
            assertNotEquals(0, flags >>> 16 & RiverGrowth.WIDE);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {20, 40})
    void aSwampKeepsItsOriginalIslandAndCover(int width) {
        sameSpindle(RiverTypes.ANASTOMOSING, width, 0);
    }

    @Test void aWoodedCycleWithOnlySevenBlocksOfRoomKeepsItsSpindle() {
        sameSpindle(RiverTypes.MEANDERING, 28, 12);
    }

    private static void sameSpindle(int kind, int width, int shelf) {
        var before = cycle(kind, width, shelf, false);
        var after = cycle(kind, width, shelf, true);
        assertFalse(before.header.read.variedBars);
        assertTrue(after.header.read.variedBars);
        assertTrue(Arrays.deepEquals(before.vectors.table.columns(), after.vectors.table.columns()));
        var rows = after.vectors.table;
        assertTrue(rows.islandHalf[20] > 0);
        try (var a = new FluvialReader(before); var b = new FluvialReader(after)) {
            var prior = new BlockSample();
            var now = new BlockSample();
            for (int row = 2; row < 40; row++) {
                int x = START + row * RiverTable.ROW_BLOCKS;
                int z = AXIS + (int) Math.round(rows.islandAt[row] * RiverTable.ISLAND_AT_BLOCKS);
                a.sample(x, z, WATER + 2, prior);
                b.sample(x, z, WATER + 2, now);
                assertEquals(BlockSample.BANK, now.landform);
                assertEquals(prior.height, now.height);
                assertEquals(prior.columnClass, now.columnClass);
                assertEquals(0, ColumnClass.middleBar(now.columnClass));
                assertEquals(RiverDeposit.column(a, prior, x, z, true), RiverDeposit.column(b, now, x, z, true));
            }
        }
    }

    private static StoredForm cycle(int kind, int width, int shelf, boolean varied) {
        try (var line = RiverLine.open()) {
            System.setProperty("rtf.fluvial.middleBars", Boolean.toString(varied));
            System.setProperty("rtf.fluvial.surface", "true");
            System.setProperty("rtf.fluvial.plants", "true");
            var flat = GateFixtures.flatForm(0, null, 0, 0);
            var v = GateFixtures.drawnVectors(flat, straight(width));
            var table = RiverTable.neutral(v, 1);
            table.types.type()[0] = (byte) kind;
            double[] arc = new double[v.x.length];
            Arrays.setAll(arc, i -> v.x[i] - START);
            var deposits = new RiverIslands(table, v, 42, RiverPieces.MIDDLE_BARS.on(), arc, 0);
            var rhythm = new RiverRhythm(42, RiverCrossings.NONE);
            rhythm.roll = 0.95;
            rhythm.shape = 0.6;
            for (int row = 1; row <= 40; row++) {
                table.barLeft[row] = (byte) Math.round(shelf / RiverTable.FINE_BLOCKS);
                deposits.include(row, (row - 1) / 2, kind, width, 0, rhythm, true, false, 0);
            }
            deposits.finish();
            return new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        }
    }

    @Test void aSwampCanDivideBelowTwentyFourAndOnlyOpenArmsCarryTheCurrent() {
        var form = river(RiverTypes.ANASTOMOSING, straight(20));
        var table = form.vectors.table;
        var out = new BlockSample();
        int flowing = 0;
        try (var reader = new FluvialReader(form)) {
            for (int row = 0; row < table.rows(); row++) {
                if (table.islandHalf[row] == 0 || table.reach[row] == ColumnClass.PLACE_POOL) continue;
                int x = START + row * RiverTable.ROW_BLOCKS;
                int z = AXIS + (int) Math.round(table.islandAt[row] * RiverTable.ISLAND_AT_BLOCKS);
                assertEquals(0, RiverCurrent.at(reader, x, z, out));
                assertEquals(BlockSample.BANK, out.landform);
                assertTrue(Double.isNaN(out.water));
                for (int side : new int[] {-1, 1}) {
                    checkArm(table, row, 10, 9 * side);
                    // Roots and rock can stand in the outer blocks of an arm.
                    int middle = AXIS + (int) Math.round(0.5 * (RiverSection.edge(table, 0, row, 10, 9 * side, false)
                        + RiverSection.edge(table, 0, row, 10, 9 * side, true)));
                    byte current = RiverCurrent.at(reader, x, middle, out);
                    assertNotEquals(0, current);
                    assertEquals(WATER, out.water);
                    assertEquals(current, RiverCurrent.planned(reader, x, middle, WATER, table.reach[row], out));
                }
                flowing++;
            }
        }
        assertTrue(flowing > 0);
    }

    @org.junit.jupiter.api.extension.ExtendWith(RiverLine.class)
    @Test void theWholeDepositStaysUnderWaterWhenTooShortTooNarrowOrPinchedBetweenRows() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var narrow = new GateFixtures.Drawn().at(START, AXIS, WATER, 24)
            .to(START + 42, AXIS, WATER, 24, 4).at(START + 43, AXIS, WATER, 12).at(START + 44, AXIS, WATER, 24)
            .to(START + 92, AXIS, WATER, 24, 4);
        var pinch = GateFixtures.drawnVectors(flat, narrow);
        var shortReach = GateFixtures.drawnVectors(flat, straight(24));
        var medium = GateFixtures.drawnVectors(flat, straight(23));
        var wide = GateFixtures.drawnVectors(flat, straight(24));
        checkSite(flat, pinch, 20, false);
        checkSite(flat, shortReach, 6, false);
        checkSite(flat, medium, 20, false);
        checkSite(flat, wide, 20, true);
    }

    @Test void moderateRiversCanCarryOneDryBarAndTwoBoatPassages() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        checkSite(flat, GateFixtures.drawnVectors(flat, straight(17)), 20, false, true);
        for (int width = 18; width < 24; width++) {
            checkSite(flat, GateFixtures.drawnVectors(flat, straight(width)), 20, true, true);
        }
    }

    private static void checkSite(StoredForm flat, ChannelVectors v, int rows, boolean dry) {
        checkSite(flat, v, rows, dry, false);
    }

    private static void checkSite(StoredForm flat, ChannelVectors v, int rows, boolean dry, boolean middleBars) {
        var table = RiverTable.neutral(v, 1);
        double[] arc = new double[v.x.length];
        Arrays.setAll(arc, i -> v.x[i] - START);
        var deposits = new RiverIslands(table, v, 42, middleBars, arc, 0);
        var rhythm = new RiverRhythm(42, RiverCrossings.NONE);
        rhythm.shape = 0.6;
        // A moderate reach can skip an opening. Check the whole reach and sample the bar on its own axis.
        int cycles = middleBars ? table.rows() / (rows + 1) : 1;
        int q = 0, end = 0;
        for (int n = 0; n < cycles; n++) {
            int start = 1 + n * (rows + 1);
            end = start + rows - 1;
            for (int row = start; row <= end; row++) {
                double at = START + row * RiverTable.ROW_BLOCKS;
                while (v.x[q + 1] <= at) q++;
                double width = RiverSection.width(v, q, (at - v.x[q]) / (v.x[q + 1] - v.x[q]));
                deposits.include(row, q, RiverTypes.MEANDERING, width, 0, rhythm, true, false, 0);
            }
            deposits.finish();
        }
        int center = rows / 2;
        if (middleBars && dry) {
            for (int row = 1; row <= end; row++) {
                if (table.islandHalf[row] > table.islandHalf[center]) center = row;
            }
            assertTrue(table.islandHalf[center] > 0);
        }
        int x = START + center * RiverTable.ROW_BLOCKS;
        int z = AXIS + (int) Math.round(table.islandAt[center] * RiverTable.ISLAND_AT_BLOCKS);
        var out = new BlockSample();
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        assertEquals(middleBars, form.header.read.variedBars);
        try (var reader = new FluvialReader(form)) {
            reader.sample(x, z, WATER + 2, out);
            assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(out.columnClass));
            if (dry) {
                assertEquals(BlockSample.BANK, out.landform);
                assertTrue(Double.isNaN(out.water));
                assertTrue(out.height >= WATER);
                for (double at = 1; at < end; at += 0.25) {
                    double half = v.width[0] * 0.5;
                    checkArm(table, at, half, -half);
                    checkArm(table, at, half, half);
                }
            } else {
                assertEquals(BlockSample.CHANNEL, out.landform);
                assertEquals(WATER, out.water);
                assertEquals(WATER - 1, out.bed);
                assertEquals(0, RiverCurrent.at(reader, x, z, out));
                for (byte half : table.islandHalf) assertEquals(0, half);
            }
        }
    }

    @Test void steepDryMouthAndGorgeReachesDoNotGrowIslands() {
        for (int kind : new int[] {RiverTypes.STEP_POOL, RiverTypes.BEDROCK, RiverTypes.KARST, RiverTypes.WADI,
                RiverTypes.MOUTH, RiverTypes.MEANDERING | RiverTypes.GORGE}) {
            var table = river(kind, straight(36)).vectors.table;
            for (byte half : table.islandHalf) assertEquals(0, half);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void theExposedBarAndTheShallowWaterMeetTheBankGraduallyAtBothEnds(int sign) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, straight(40));
        var table = RiverTable.neutral(v, flat.header.read.freeboard);
        byte[] widths = sign > 0 ? table.barRight : table.barLeft;
        int shift = sign > 0 ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        int first = 9, last = 27, peak = 12;
        Arrays.fill(widths, first - 5, last + 6, (byte) (8 / RiverTable.FINE_BLOCKS));
        Arrays.fill(widths, first + 1, last, (byte) (peak / RiverTable.FINE_BLOCKS));
        Arrays.fill(table.causes, first + 1, last, (byte) (RiverTable.CAUSE_BAR << shift));
        RiverBarEnds.taper(table, 0, v.x[v.x.length - 1] - v.x[0]);
        for (int direction : new int[] {-1, 1}) {
            int tip = direction > 0 ? first : last;
            assertEquals(0, widths[tip]);
            assertTrue((widths[tip - direction] & 255) * RiverTable.FINE_BLOCKS < 2);
            double previous = 0;
            int dry = 0;
            for (int d = 0; d <= 2 * peak; d++) {
                double at = tip + direction * (double) d / RiverTable.ROW_BLOCKS;
                double edge = RiverSection.edge(table, 0, at, 20, sign * 19, sign > 0);
                double shallow = 20 - sign * edge;
                assertTrue(shallow >= previous && shallow <= previous + 1);
                if (d < peak) assertTrue(shallow < peak);
                int exposed = 0;
                for (int i = 1; i <= peak; i++) {
                    if (RiverSection.bar(table, 0, at, 20, sign * (20 - i))) exposed++;
                }
                assertTrue(exposed >= dry && exposed <= dry + 1 && exposed <= shallow);
                previous = shallow;
                dry = exposed;
            }
            assertEquals(peak, dry);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void onlyTheInsideOfTheBendHasLevelGravelAllTheWayToTheBank(int sign) {
        var line = new GateFixtures.Drawn().at(START, AXIS, WATER, 20)
            .to(400, AXIS, WATER, 20, 8).to(560, AXIS + sign * 120, WATER, 20, 8);
        var form = river(RiverTypes.POOL_RIFFLE, line);
        var out = new BlockSample();
        try (var reader = new FluvialReader(form)) {
            int bars = 0;
            for (int across = 0; across < 10; across++) {
                int z = AXIS + sign * across;
                reader.sample(392, z, WATER, out);
                if (Double.isFinite(out.water)) {
                    assertEquals(0, bars, "the beach cannot be cut off by water");
                    continue;
                }
                assertEquals(WATER, out.height);
                assertEquals(BlockSample.BANK, out.landform);
                assertEquals(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.grain(out.columnClass));
                assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(out.columnClass));
                int q = (392 - START) / 8;
                assertTrue(RiverSection.landAt(reader, q, 0, 392, z));
                assertFalse(RiverSection.islandAt(reader, q, 0, 392, z));
                assertEquals(0, RiverCurrent.at(reader, 392, z, out));
                bars++;
            }
            assertTrue(bars > 0);
            reader.sample(392, AXIS + sign * 10, WATER, out);
            assertTrue(Double.isNaN(out.water));
            reader.sample(392, AXIS - sign * 9, WATER, out);
            assertEquals(WATER, out.water);
        }
    }

    private static GateFixtures.Drawn straight(double width) {
        return new GateFixtures.Drawn().at(START, AXIS, WATER, width).to(936, AXIS, WATER, width, 8);
    }

    private static StoredForm river(int type, GateFixtures.Drawn... lines) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, lines);
        var rivers = new java.util.ArrayList<ChannelNetwork.Stream>();
        for (int s = 0; s < lines.length; s++) rivers.add(stream(type, v, s));
        String property = "rtf.fluvial." + RiverPieces.TYPES.key(), old = System.setProperty(property, "true");
        try {
            return RiverTable.lay(new StoredForm(flat.header, flat.tiles, v), rivers);
        } finally {
            if (old == null) System.clearProperty(property);
            else System.setProperty(property, old);
        }
    }

    private static ChannelNetwork.Stream stream(int type, ChannelVectors v, int s) {
        var river = new ChannelNetwork.Stream();
        int start = v.start[s], n = v.start[s + 1] - start;
        river.param = new double[n];
        river.width = new double[n];
        double[] along = new double[n];
        byte[] kinds = new byte[n], gorge = new byte[n];
        Arrays.fill(kinds, (byte) (type & 127));
        if ((type & RiverTypes.GORGE) != 0) Arrays.fill(gorge, (byte) 1);
        for (int i = 0; i < n; i++) {
            river.param[i] = i;
            int q = start + i;
            river.width[i] = v.width[q];
            if (i > 0) along[i] = along[i - 1] + Math.hypot(v.x[q] - v.x[q - 1], v.z[q] - v.z[q - 1]);
        }
        river.kinds = new RiverKinds(river.param, along, river.width, kinds, gorge, kinds);
        return river;
    }
}
