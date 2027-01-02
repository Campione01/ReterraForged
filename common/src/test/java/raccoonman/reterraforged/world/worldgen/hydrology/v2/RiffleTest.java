package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleBinaryOperator;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.RiverLevels;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

import static org.junit.jupiter.api.Assertions.*;

/** The shallow at which a calm river lets itself down by a block, as the reader shapes it and as the game's water settles on it. */
class RiffleTest {
    private static final int HEAD = RapidRocksTest.HEAD, SIDE = 336, CORNER = 500 - 500 % 16 - SIDE / 2 + 8;
    private static Levels levels;

    @BeforeAll static void setUp() {
        TestContexts.bootstrapMinecraft();
        var recipe = TestContexts.preset().forNewWorld();
        recipe.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        recipe.rivers().waterfalls.enabled = true;
        levels = new Levels(recipe);
    }

    @Test void anUnrelatedRiffleLeavesTheLakeAtTheOriginAlone() {
        var flat = GateFixtures.flatForm(0, new int[]{64, 64, 65, 72}, 95, 100.25f);
        var h = flat.header;
        double origin = -64 * h.spacing;
        var header = new StoredForm.Header(StoredForm.VERSION, origin, origin, h.spacing, h.width, h.height, h.seaLevel, h.read);
        var inlet = new GateFixtures.Drawn().at(0, -80, 100.25, 3).at(0, 0, 100.25, 3);
        var river = new GateFixtures.Drawn().at(40, -80, 100.25, 12).at(40, -16.5, 100.25, 12)
            .at(40, -15.5, 99.75, 12).at(40, 100, 99.75, 12);
        var d = GateFixtures.drawnVectors(flat, inlet, river);
        d.end[0] = ChannelVectors.END_LAKE;
        var v = ChannelVectors.index(h.read, d.start, d.x, d.z, d.water, d.depth, d.width, d.order,
            d.receiving, d.end, null, null, null, d.lakeLevel, d.lakeNodes, origin, origin,
            d.cellsX, d.cellsZ, null, true, null, null);
        var rows = RiverTable.neutral(v, 1);
        Arrays.fill(rows.grain, (byte) ColumnClass.GRAIN_GRAVEL_SAND);
        var form = new StoredForm(header, flat.tiles, v).withRiverTable(rows);
        var read = form.header.read;
        read.riffleFronts = read.softWaters = read.waterfalls = read.lakeEnds = read.sameLakeInletBed = true;
        read.riverSurface = read.poolLips = true;
        read.forProducer(StoredForm.CURRENT_PRODUCER);
        for (boolean northFirst : new boolean[]{true, false}) {
            try (var reader = new FluvialReader(form)) {
                var point = new BlockSample();
                if (northFirst) {
                    reader.sampleForPlacement(3, -1, 95, point);
                    assertTrue(point.basinCell >= 0);
                }
                reader.sampleForPlacement(3, 1, 95, point);
                assertEquals(100.25, point.water, "north first " + northFirst);
                assertEquals(BlockSample.LAKE, point.landform);
            }
        }
    }

    @Test void aWholeLevelKeepsItsWaterOverTheGravelAtScale192() {
        var scale = new Levels(192, 63);
        var form = winding(RapidRocksTest.river(StoredForm.CURRENT_PRODUCER, RiverTypes.NONE, 12, 0, 0, HEAD), 0, HEAD);
        form.vectors.water[0] = form.vectors.water[1] = 100;
        try (var reader = new FluvialReader(form)) {
            var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016);
            var overlay = new RealisticFluvialOverlay(List.of(island), scale.worldHeight);
            var cell = new Cell();
            var scratch = overlay.newScratch();
            FluvialWaterPlanner.ColumnSampler columns = (x, z) -> {
                cell.reset().height = scale.scale(120);
                overlay.mark(cell, x, z, scratch);
                overlay.compose(cell, x, z, scratch);
                return cell;
            };
            var plan = FluvialWaterPlanner.plan(scale, columns, 480, 496);
            int gravel = 0;
            for (int x = 480; x < 496; x++) {
                columns.sample(x, 500);
                if (!ColumnClass.running(cell.fluvialClass)) continue;
                gravel++;
                assertEquals(99, WaterSurfaceResolver.floorY(cell, scale));
                assertEquals(100, WaterSurfaceResolver.surfaceY(cell, scale), "water over gravel at " + x);
                assertEquals(100, plan.waterTop(x - 480 + 16 * 4));
            }
            assertTrue(gravel > 0);
            assertEquals(100, RiverLevels.highestBlock(overlay, 494, 500, new int[]{480, 496, 495, 511}, false, scale));
        }
        for (boolean current : new boolean[]{false, true}) {
            var lake = GateFixtures.flatForm(0, new int[]{54, 54, 70, 70}, 97, 100);
            lake.header.read.forProducer(current ? StoredForm.CURRENT_PRODUCER : StoredForm.WATERFALLS_PRODUCER - 1);
            try (var reader = new FluvialReader(lake)) {
                var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016);
                var overlay = new RealisticFluvialOverlay(List.of(island), scale.worldHeight);
                var cell = new Cell();
                cell.height = scale.scale(97);
                overlay.mark(cell, 496, 496);
                overlay.compose(cell, 496, 496);
                assertEquals(current ? 100 : 99, WaterSurfaceResolver.surfaceY(cell, scale));
            }
        }
    }

    @Test void aLakeAboveANegativeSeaCanEndAtOrBelowZero() {
        var scale = new Levels(256, -17);
        for (int top : new int[]{-1, 0}) {
            for (boolean current : new boolean[]{false, true}) {
                var lake = GateFixtures.flatForm(0, new int[]{54, 54, 70, 70}, top - 1, top);
                var h = lake.header;
                var header = new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height,
                    scale.waterY, h.read.forProducer(current ? StoredForm.CURRENT_PRODUCER : 33));
                try (var reader = new FluvialReader(new StoredForm(header, lake.tiles, lake.vectors))) {
                    var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016);
                    var overlay = new RealisticFluvialOverlay(List.of(island), scale.worldHeight);
                    var cell = new Cell();
                    cell.height = scale.scale(top - 1);
                    overlay.mark(cell, 496, 496);
                    overlay.compose(cell, 496, 496);
                    assertEquals(FluvialLandform.LAKE, cell.fluvialLandform);
                    assertEquals(top - 1, WaterSurfaceResolver.floorY(cell, scale));
                    assertEquals(current ? top : WaterSurfaceResolver.NO_WATER, WaterSurfaceResolver.surfaceY(cell, scale));
                    cell.height = scale.scale(top);
                    assertEquals(WaterSurfaceResolver.NO_WATER, WaterSurfaceResolver.surfaceY(cell, scale));
                }
            }
        }
    }

    @Test void aOneDeepStepKeepsTheBlockOfItsStoredCrossing() {
        for (boolean rising : new boolean[]{false, true}) {
            var flat = GateFixtures.flatForm(0, new int[]{55, 58, 60, 62}, 99, 100);
            float end = rising ? Math.nextUp(496f) : Math.nextDown(496f);
            double low = rising ? 99.9f : 100, high = rising ? 100 : 99.9f;
            var line = new GateFixtures.Drawn().at(320, 500, low, 6)
                .at(rising ? end - 1.25 : end, 500, low, 6)
                .at(rising ? end : end + 1.25, 500, high, 6).at(720, 500, high, 6);
            var v = GateFixtures.drawnVectors(flat, line);
            var rows = RiverTable.neutral(v, 1);
            Arrays.fill(rows.grain, (byte) ColumnClass.GRAIN_GRAVEL_SAND);
            Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_RIFFLE);
            Arrays.fill(rows.deepBy, (byte) 1);
            var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
            form.header.read.softWaters = form.header.read.riverSurface = true;
            form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
            try (var reader = new FluvialReader(form)) {
                var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016);
                for (int units : new int[]{256, 192, 224, 112}) {
                    var scale = new Levels(units, 63);
                    var overlay = new RealisticFluvialOverlay(List.of(island), units);
                    var cell = new Cell();
                    var scratch = overlay.newScratch();
                    FluvialWaterPlanner.ColumnSampler columns = (x, z) -> {
                        cell.reset().height = scale.scale(105);
                        overlay.mark(cell, x, z, scratch);
                        overlay.compose(cell, x, z, scratch);
                        return cell;
                    };
                    var plan = FluvialWaterPlanner.plan(scale, columns, 496, 496);
                    String where = units + " rising " + rising;
                    int top = RiverSteps.top(100 - (100 - 99.9f) / 40960);
                    assertEquals(top, WaterSurfaceResolver.surfaceY(columns.sample(496, 500), scale), where);
                    assertEquals(top - 1, WaterSurfaceResolver.floorY(cell, scale), where);
                    assertEquals(top, plan.waterTop(64), where);
                    assertEquals(99, WaterSurfaceResolver.surfaceY(columns.sample(rising ? 494 : 498, 500), scale), where);
                    assertEquals(100, WaterSurfaceResolver.surfaceY(columns.sample(456, 480), scale), where);
                }
            }
        }
    }

    // The deep water runs on one side above each lip and on the other below it.
    private static StoredForm winding(StoredForm form, double swing, double... lips) {
        form.header.read.riverSurface = form.header.read.poolLips = true;
        var table = form.vectors.table;
        for (int i = 0; i < table.deepAt.length; i++) {
            int side = 0;
            for (double lip : lips) if (i * RiverTable.ROW_BLOCKS > lip) side++;
            table.deepAt[i] = (byte) Math.round((side % 2 == 0 ? 127 : -127) * swing);
        }
        return form;
    }

    /** Every chunk of the river planned by itself and put beside its neighbours. */
    private static final class Settled {
        final int[] bed = new int[SIDE * SIDE], top = new int[SIDE * SIDE];
        final byte[][] water = new byte[SIDE * SIDE][];
        final double width, dx, dz;
        private final int middleX, middleZ;
        private final DoubleBinaryOperator ground;
        /** Columns of gravel without water, and columns that the reader wets and the game would leave dry. */
        int dry, drained;

        /** @param width of the band round the straight line in which there is water */
        Settled(StoredForm form, double width, double angle, FluvialWaterPlanner.Freezer freezer) {
            this(form, width, angle, freezer, 500, 500, (x, z) -> 120);
        }

        /** A river through another middle than 500 / 500, on a ground of its own. */
        Settled(StoredForm form, double width, double angle, FluvialWaterPlanner.Freezer freezer, int middleX, int middleZ, DoubleBinaryOperator ground) {
            this.width = width;
            this.middleX = middleX;
            this.middleZ = middleZ;
            this.ground = ground;
            dx = Math.cos(angle);
            dz = Math.sin(angle);
            Arrays.fill(top, Integer.MIN_VALUE);
            try (var r = new FluvialReader(form)) {
                var out = new BlockSample();
                var cell = new Cell();
                for (int cz = CORNER; cz < CORNER + SIDE; cz += 16) {
                    for (int cx = CORNER; cx < CORNER + SIDE; cx += 16) {
                        if (Math.abs(across(cx + 8, cz + 8)) > width * .5 + 20 || Math.abs(along(cx + 8, cz + 8) - HEAD) > HEAD - 24) continue;
                        var plan = FluvialWaterPlanner.plan(levels, (x, z) -> column(r, x, z, out, cell), cx, cz, freezer);
                        for (int i = 0; i < WaterPlan.COLUMNS; i++) {
                            int at = at(cx + i % 16, cz + i / 16);
                            if (plan.hasWater(i)) {
                                bed[at] = plan.bed(i);
                                top[at] = plan.waterTop(i);
                                water[at] = plan.profile(i);
                            } else if (plan.landform(i) == FluvialLandform.CHANNEL && plan.hasSeal(i)) {
                                // Gravel the water did not reach. A dry bank is as good as a column nobody planned.
                                bed[at] = top[at] = plan.sealTop(i);
                                water[at] = new byte[0];
                                dry++;
                            }
                            if (plan.hasWater(i) || Math.abs(along(cx + i % 16, cz + i / 16) - HEAD) > HEAD - 60) continue;
                            sample(r, cx + i % 16, cz + i / 16, out);
                            if (Double.isFinite(out.water) && !ColumnClass.running(out.columnClass)) drained++;
                        }
                    }
                }
            }
        }

        private Cell column(FluvialReader r, int x, int z, BlockSample out, Cell cell) {
            cell.reset();
            if (Math.abs(across(x, z)) > width * .5 + 10) return cell;
            sample(r, x, z, out);
            cell.height = (float) (out.height / levels.worldHeight);
            if (!Double.isFinite(out.water)) return cell;
            cell.fluvialLandform = out.landform == BlockSample.LAKE ? FluvialLandform.LAKE : FluvialLandform.CHANNEL;
            cell.fluvialWaterLevel = (float) (out.water / levels.worldHeight);
            cell.fluvialFlags = Cell.RIVER_SURFACE;
            int layers = (int) RiverDeposit.layers(r, out, x, z, false);
            cell.fluvialReach = (short) layers;
            cell.fluvialClass = RiverDeposit.cover(out.columnClass, layers);
            return cell;
        }

        void sample(FluvialReader r, int x, int z, BlockSample out) {
            r.sampleForPlacement(x, z, ground.applyAsDouble(x, z), out);
        }

        double along(double x, double z) { return HEAD + (x - middleX) * dx + (z - middleZ) * dz; }

        double across(double x, double z) { return (z - middleZ) * dx - (x - middleX) * dz; }

        int at(int x, int z) { return x - CORNER + (z - CORNER) * SIDE; }

        /** Ninths of a block from the bed of the world to the open water, or -1. */
        int surface(int i) {
            if (water[i] == null || water[i].length == 0) return -1;
            int level = WaterPlan.level(water[i][water[i].length - 1]);
            return 9 * top[i] + (level == 8 ? 8 : 8 - level);
        }

        /** Faces between two columns of water at which the surface stands more than six ninths of a block higher on one side. */
        int walls(double from, double to) {
            int walls = 0;
            for (int i = 0; i < top.length; i++) {
                int x = CORNER + i % SIDE, z = CORNER + i / SIDE;
                double along = along(x, z);
                if (along < from || along > to || i % SIDE == SIDE - 1 || i / SIDE == SIDE - 1) continue;
                int here = surface(i), right = surface(i + 1), below = surface(i + SIDE);
                if (here < 0) continue;
                if (right >= 0 && Math.abs(here - right) > 6) walls++;
                if (below >= 0 && Math.abs(here - below) > 6) walls++;
            }
            return walls;
        }

        private byte get(int i, int y) {
            if (water[i] == null || y <= bed[i]) return -1;
            return y > top[i] ? 0 : water[i][y - bed[i] - 1];
        }

        /** The first block that the game would change on its next tick, by FlowingFluid of 1.21.1, or null. */
        String restless() {
            int[] sides = {-1, 1, -SIDE, SIDE};
            for (int i = 0; i < top.length; i++) {
                if (water[i] == null || i % SIDE < 1 || i % SIDE > SIDE - 2 || i / SIDE < 1 || i / SIDE > SIDE - 2) continue;
                int x = CORNER + i % SIDE, z = CORNER + i / SIDE;
                if (Math.abs(along(x, z) - HEAD) > HEAD - 60) continue;
                for (int y = bed[i] + 1; y <= top[i]; y++) {
                    byte code = get(i, y), below = get(i, y - 1);
                    int sources = 0, most = 0;
                    for (int side : sides) {
                        byte beside = get(i + side, y);
                        if (beside == WaterPlan.SOURCE) sources++;
                        most = Math.max(most, amount(beside));
                    }
                    String where = " at " + x + " / " + y + " / " + z + ", " + Math.round(along(x, z)) + " along, " + Math.round(across(x, z)) + " across";
                    if (code != WaterPlan.SOURCE) {
                        boolean source = sources >= 2 && (below == -1 || below == WaterPlan.SOURCE);
                        int due = source ? 9 : amount(get(i, y + 1)) > 0 ? 8 : most - 1;
                        int is = code == WaterPlan.FALLING ? 8 : amount(code);
                        if (due != is) return "water of " + is + " would become " + due + where;
                    }
                    if ((code == WaterPlan.SOURCE || below == -1) && amount(code) > 1) {
                        for (int side : sides) if (get(i + side, y) == 0) return "water would run on to a dry place beside" + where;
                    }
                }
            }
            return null;
        }

        private static int amount(byte code) {
            return code <= 0 ? 0 : code == WaterPlan.SOURCE || code == WaterPlan.FALLING ? 8 : 8 - WaterPlan.level(code);
        }
    }

    @Test void aCalmRiverRunsOutOverGravelInsteadOfStandingAtAWall() {
        double[] widths = {9, 12, 16, 24, 40, 70};
        int[] kinds = {RiverTypes.NONE, RiverTypes.POOL_RIFFLE, RiverTypes.MEANDERING, RiverTypes.BRAIDED};
        var seen = new ArrayList<String>();
        double worst = 0;
        String restless = null;
        for (int n = 0; n < 12; n++) {
            double width = widths[n % widths.length], angle = n % 3 == 0 ? 0 : .22 + .37 * n, lip = 170 + n;
            var form = winding(RapidRocksTest.river(StoredForm.WATERFALLS_PRODUCER, kinds[n % kinds.length], width, angle, 37 * n, lip), n % 4 * .25, lip);
            var settled = new Settled(form, width, angle, FluvialWaterPlanner.Freezer.NEVER);
            int walls = settled.walls(40, 300);
            worst = Math.max(worst, walls / width);
            seen.add(String.format(Locale.ROOT, "%.0f wide at %.2f: %d (%d dry)", width, angle, walls, settled.dry));
            String now = settled.restless();
            if (restless == null && now != null) restless = width + " wide at " + angle + ": " + now;
        }
        String said = "faces of more than six ninths of a block between two waters: " + seen + "; not at rest: " + restless;
        assertTrue(worst < .12, said);
        assertNull(restless, said);
    }

    // A bend holds the level of its end, so the water falls before the stored drop. The gravel follows the water.
    @Test void aDropHeldByABendHasItsRiffleWhereTheWaterFalls() {
        var seen = new ArrayList<String>();
        double worst = 0;
        for (double turn : new double[]{.05, .1, .2, .3}) {
            for (double width : new double[]{12, 24, 48}) {
                double lip = 170, x = 500 - HEAD, dx = Math.cos(turn), dz = Math.sin(turn);
                var flat = GateFixtures.flatForm(0, null, 0, 0);
                var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(x, 500, 100.25, width).at(x + lip - .5, 500, 100.25, width)
                    .at(x + lip + .5, 500, 99.75, width).at(x + lip + .5 + 150 * dx, 500 + 150 * dz, 99.75, width));
                var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
                form.header.read.riffleFronts = form.header.read.softWaters = form.header.read.waterfalls = true;
                form.header.read.forProducer(StoredForm.WATERFALLS_PRODUCER);
                int walls = new Settled(winding(form, .4, lip), width, 0, FluvialWaterPlanner.Freezer.NEVER).walls(40, lip + 30);
                worst = Math.max(worst, walls / width);
                seen.add(String.format(Locale.ROOT, "%.0f wide, turn %.2f: %d", width, turn, walls));
            }
        }
        assertTrue(worst < .12, "faces of more than six ninths of a block between two waters: " + seen);
    }

    // Outside a bend a whole fan of blocks has the station of one vertex, and where a river narrows its banks keep that of the wide part.
    // Where the gravel begins right behind them no pool may stay there.
    @Test void theGravelBehindABendReachesTheOuterBank() {
        var seen = new ArrayList<String>();
        int riffles = 0;
        for (double turn : new double[]{-.7, -.3, .3, .7}) {
            for (double back : new double[]{14, 18, 24}) {
                for (double width : new double[]{56, 28}) {
                    // The pool above is 56 wide in both. A river narrows by eight blocks in ten at most.
                    double x = 500 + 7 * turn, z = 500 + back, wide = Math.min(56, width + .8 * back), run = Math.max(1, (56 - wide) / .8);
                    double dx = Math.cos(.15), dz = Math.sin(.15), ux = Math.cos(.15 + turn), uz = Math.sin(.15 + turn);
                    var flat = GateFixtures.flatForm(0, null, 0, 0);
                    double bx = x - back * dx, bz = z - back * dz;
                    var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(bx - 150 * ux, bz - 150 * uz, 100.25, 56)
                        .at(bx - run * ux, bz - run * uz, 100.25, 56).at(bx, bz, 100.25, wide)
                        .at(x - .5 * dx, z - .5 * dz, 100.25, width).at(x + .5 * dx, z + .5 * dz, 99.75, width).at(x + 150 * dx, z + 150 * dz, 99.75, width));
                    var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
                    form.header.read.riffleFronts = form.header.read.softWaters = form.header.read.waterfalls = true;
                    form.header.read.forProducer(StoredForm.WATERFALLS_PRODUCER);
                    if (gravel(winding(form, .4, 150 + back))[0] > 0) riffles++;
                    String restless = new Settled(form, 160, 0, FluvialWaterPlanner.Freezer.NEVER).restless();
                    if (restless != null) seen.add(width + " wide, turn " + turn + ", " + back + " blocks before: " + restless);
                }
            }
        }
        assertEquals(List.of(), seen);
        // The sharpest of these bends swing back over the rim. They keep a plain step.
        assertTrue(riffles >= 10, "riffles in 24 rivers: " + riffles);
    }

    // {columns of gravel under running water, those of them whose grain is mud or rock}
    private static int[] gravel(StoredForm form) {
        int[] found = new int[2];
        try (var r = new FluvialReader(form)) {
            var out = new BlockSample();
            for (int z = 440; z <= 560; z++) {
                for (int x = 440; x <= 560; x++) {
                    r.sampleForPlacement(x, z, 120, out);
                    if (out.landform != BlockSample.CHANNEL || !ColumnClass.running(out.columnClass)) continue;
                    assertEquals(Math.floor(out.water) - 1, Math.floor(out.bed), "one block under the upper water at " + x + " / " + z);
                    found[0]++;
                    int grain = ColumnClass.grain(out.columnClass);
                    if (grain == ColumnClass.GRAIN_MUD || grain == ColumnClass.GRAIN_ROCK) found[1]++;
                }
            }
        }
        return found;
    }

    @Test void aLooseLipCannotSeatRunningGravelOnTheRockJustUpstream() {
        var form = winding(RapidRocksTest.river(StoredForm.CURRENT_PRODUCER, RiverTypes.NONE, 12, 0, 0, HEAD), 0, HEAD);
        var table = form.vectors.table;
        Arrays.fill(table.grain, (byte) ColumnClass.GRAIN_COARSE_GRAVEL);
        table.grain[HEAD / RiverTable.ROW_BLOCKS - 1] = ColumnClass.GRAIN_ROCK;
        int[] found = gravel(form);
        assertEquals(0, found[1], "running gravel columns over rock");
        assertEquals(0, found[0], "the band needs a continuous loose bed");
    }

    @Test void onlyALooseAndGentleBedBuildsARiffle() {
        double[] one = {170}, steep = {50, 74, 98, 122, 146, 170, 194, 218, 242, 266, 290};
        for (double width : new double[]{12, 30}) {
            for (int grain = ColumnClass.GRAIN_ROCK; grain <= ColumnClass.GRAIN_MUD; grain++) {
                for (double[] lips : new double[][]{one, steep}) {
                    var form = winding(RapidRocksTest.river(StoredForm.WATERFALLS_PRODUCER, RiverTypes.NONE, width, .5, 7 * grain, lips), .5, lips);
                    Arrays.fill(form.vectors.table.grain, (byte) grain);
                    int[] found = gravel(form);
                    boolean loose = grain != ColumnClass.GRAIN_ROCK && lips == one;
                    assertEquals(loose, found[0] > 0, width + " wide, grain " + grain + ", " + lips.length + " drops: " + found[0]);
                    assertEquals(0, found[1]);
                }
            }
        }
    }

    // High water of one column along a bank holds no source and runs dry after seven blocks.
    @Test void aFlightKeepsItsBanksWet() {
        double[][] flights = {{150, 153, 156}, {150, 158}, {140, 142, 144, 146, 148, 150}, {120, 126, 131, 137, 142}};
        var seen = new ArrayList<String>();
        int drained = 0, rivers = 0;
        for (double width : new double[]{9, 13, 18, 28, 44}) {
            for (int kind : new int[]{RiverTypes.NONE, RiverTypes.STEP_POOL}) {
                double[] lips = flights[rivers++ % flights.length];
                double angle = .37 * rivers;
                var settled = new Settled(RapidRocksTest.river(StoredForm.WATERFALLS_PRODUCER, kind, width, angle, 41 * rivers, lips), width, angle,
                    FluvialWaterPlanner.Freezer.NEVER);
                drained += settled.drained;
                seen.add(String.format(Locale.ROOT, "%.0f wide, %d drops: %d", width, lips.length, settled.drained));
            }
        }
        assertEquals(0, drained, "columns of water that run dry: " + seen);
    }

    /**
     * A river that leaves a lake 100 blocks above the middle of the picture and falls by one block at each lip, given in blocks from its
     * head. The solve writes the sill.
     */
    private static final class Outlet implements CourseLine.Ground {
        private static final int BEFORE = 100, HALF_LAKE = 80;
        final double width, angle;
        final int headX, headZ;
        final StoredForm form;

        /** @param turn of the river at {@code turnAt} blocks from its head */
        Outlet(double width, double angle, int phase, double turnAt, double turn, double... lips) {
            this(width, angle, phase, false, turnAt, turn, lips);
        }

        /** With high banks the course may fall at once. The stored river first takes the level of its lake. */
        Outlet(double width, double angle, int phase, boolean fill, double turnAt, double turn, double... lips) {
            this.width = width;
            this.angle = angle;
            double dx = Math.cos(angle), dz = Math.sin(angle), level = 100.25;
            // The head of an outlet is a node of its lake.
            int i = (int) Math.round((500 - BEFORE * dx) / GateFixtures.FLAT_SPACING), j = (int) Math.round((500 - BEFORE * dz) / GateFixtures.FLAT_SPACING);
            int reach = (int) (HALF_LAKE / GateFixtures.FLAT_SPACING);
            headX = (int) (i * GateFixtures.FLAT_SPACING);
            headZ = (int) (j * GateFixtures.FLAT_SPACING);
            var flat = GateFixtures.flatForm(0, new int[]{i - reach, j - reach, i, j + reach}, 95, (float) level);
            var line = new GateFixtures.Drawn().at(headX, headZ, level, width * LakeOutletSill.THROAT);
            double x = headX, z = headZ, gone = 0;
            for (double lip : lips) {
                if (gone < turnAt && lip > turnAt) {
                    line.at(headX + turnAt * dx, headZ + turnAt * dz, level, width);
                    x = headX + turnAt * (dx - Math.cos(angle + turn));
                    z = headZ + turnAt * (dz - Math.sin(angle + turn));
                    dx = Math.cos(angle + turn);
                    dz = Math.sin(angle + turn);
                }
                line.at(x + (lip - .5) * dx, z + (lip - .5) * dz, level, width);
                level = Math.floor(level) - .25;
                line.at(x + (lip + .5) * dx, z + (lip + .5) * dz, level, width);
                gone = lip;
            }
            if (gone < turnAt) {
                if (fill) line.to(x + turnAt * dx, z + turnAt * dz, level, width, RiverTable.ROW_BLOCKS);
                else line.at(x + turnAt * dx, z + turnAt * dz, level, width);
                x += turnAt * (dx - Math.cos(angle + turn));
                z += turnAt * (dz - Math.sin(angle + turn));
                dx = Math.cos(angle + turn);
                dz = Math.sin(angle + turn);
            }
            line.at(x + 280 * dx, z + 280 * dz, level, width);
            form = stored(flat, line, width, phase, fill ? this : null);
        }

        private static StoredForm stored(StoredForm flat, GateFixtures.Drawn line, double width, int phase, CourseLine.Ground ground) {
            var v = GateFixtures.drawnVectors(flat, line);
            var net = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
            var lake = new ChannelNetwork.Reach();
            lake.fromLake = 0;
            net.reaches.add(lake);
            var river = new ChannelNetwork.Stream();
            river.reaches = new int[]{0};
            int n = v.x.length;
            ChannelNetwork.setProfile(river, new double[7][n]);
            river.mouthVertex = n - 1;
            for (int k = 0; k < n; k++) {
                river.x[k] = v.x[k];
                river.z[k] = v.z[k];
                river.water[k] = v.water[k];
                river.bed[k] = river.water[k] - v.depth[k];
                river.width[k] = width;
                river.param[k] = k - 1;
            }
            net.streams.add(river);
            if (ground != null) {
                var rules = new CourseRules(net.params, flat.header.spacing, flat.header.read);
                OutletPool.fill(net, ground, rules, flat.header.read.lakeStrip, SolveControl.NONE);
                for (int k = 0; k < n; k++) v.water[k] = (float) river.water[k];
            }
            var rows = RiverTable.neutral(v, 1);
            Arrays.fill(rows.phase, (byte) phase);
            Arrays.fill(rows.grain, (byte) ColumnClass.GRAIN_GRAVEL_SAND);
            LakeOutletSill.rows(rows, v, net);
            var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
            var read = form.header.read;
            read.riffleFronts = read.softWaters = read.waterfalls = read.lakeEnds = read.sameLakeInletBed = true;
            read.riverSurface = read.poolLips = true;
            read.forProducer(StoredForm.WATERFALLS_PRODUCER);
            return form;
        }

        @Override public double lake(double x, double z) {
            return x <= headX && x >= headX - HALF_LAKE && Math.abs(z - headZ) <= HALF_LAKE ? 100.25 : Double.NaN;
        }

        @Override public double height(double x, double z) { return Double.isFinite(lake(x, z)) ? 95 : 120; }
        @Override public CourseLine.Refusal refusal(double x, double z) { return null; }
        @Override public boolean terrace(double x, double z, double bankTop) { return false; }

        Settled settle() {
            return new Settled(form, 2 * HALF_LAKE, angle, FluvialWaterPlanner.Freezer.NEVER, (int) Math.round(headX + BEFORE * Math.cos(angle)),
                (int) Math.round(headZ + BEFORE * Math.sin(angle)), this::height);
        }

        /** Dry columns well inside the river, up to so many blocks from the lake. */
        int stones(FluvialReader r, double upTo) {
            var out = new BlockSample();
            int found = 0;
            double dx = Math.cos(angle), dz = Math.sin(angle);
            for (int z = headZ - 200; z <= headZ + 200; z++) {
                for (int x = headX; x <= headX + 200; x++) {
                    double along = (x - headX) * dx + (z - headZ) * dz, across = (z - headZ) * dx - (x - headX) * dz;
                    if (along < 10 || along > upTo || Math.abs(across) > .35 * width) continue;
                    r.sampleForPlacement(x, z, height(x, z), out);
                    if (!Double.isFinite(out.water)) found++;
                }
            }
            return found;
        }
    }

    // The first chords of three gentle outlets. Keep the float coordinates of the turns when moving them onto the test land.
    @Test void theShortPoolHasRoomForGravelBetweenItsBanks() {
        shallow(false, new GateFixtures.Drawn().at(23508, 10056, 93.00267, 26.967596)
            .at(23513.164, 10058.623, 93.00267, 26.937157).at(23518.07, 10061.979, 93.00267, 26.947054)
            .at(23522.184, 10065.2, 93.00267, 24.909616).at(23526.66, 10069.617, 93.00267, 24.478786)
            .at(23532.281, 10075.085, 92.002655, 28.544857).at(23538.139, 10079.369, 92.002655, 31.848953));
    }

    @Test void theShortDiagonalPoolLeavesItsShoreClear() {
        shallow(false, new GateFixtures.Drawn().at(24840, 10788, 93.00302, 16.666138)
            .at(24835.723, 10783.624, 93.00302, 16.728031).at(24828.178, 10774.801, 93.00302, 16.694958)
            .at(24824.797, 10770.481, 92.16968, 16.35291).at(24821.42, 10766.083, 92.08634, 18.657291)
            .at(24817.818, 10762.013, 92.003006, 20.860168));
    }

    @Test void theInsideOfABendHasRoomForAStraightRim() {
        shallow(true, new GateFixtures.Drawn().at(11268, 19068, 77.525, 44.37767)
            .at(11280.684, 19080.045, 77.525, 40.77707).at(11285.91, 19082.795, 77.525, 42.681538)
            .at(11290.639, 19085.896, 77.525, 45.496403).at(11303.946, 19091.688, 77.525, 47.817368)
            .at(11311.647, 19095.643, 77.525, 48.95024).at(11318.319, 19100.959, 77.525, 50.93834)
            .at(11319.134, 19101.906, 76.9, 51.06886).at(11323.832, 19107.371, 76.52497, 51.821404)
            .at(11328.835, 19114.08, 76.52497, 53.390266));
    }

    private static void shallow(boolean straight, GateFixtures.Drawn line) {
        double[] first = line.v.getFirst(), last = line.v.getLast(), prior = line.v.get(line.v.size() - 2);
        double x0 = first[0], z0 = first[1];
        for (double[] point : line.v) {
            point[0] = (float) point[0] - x0 + 480;
            point[1] = (float) point[1] - z0 + 480;
        }
        line.at(last[0] + 24 * (last[0] - prior[0]), last[1] + 24 * (last[1] - prior[1]), last[2], last[3]);
        int[] shore = last[0] > 480 ? new int[]{34, 34, 40, 40} : new int[]{40, 40, 46, 46};
        var flat = GateFixtures.flatForm(0, shore, first[2] - 5, (float) first[2]);
        var h = flat.header;
        var header = new StoredForm.Header(h.version, h.originX, h.originZ, 12, h.width, h.height, h.seaLevel, h.read);
        var land = new StoredForm(header, flat.tiles, flat.vectors);
        var form = Outlet.stored(land, line, first[3] / LakeOutletSill.THROAT, 0, null);
        try (var r = new FluvialReader(form)) {
            int runs = 0, rim = -1;
            var out = new BlockSample();
            for (int z = 400; z <= 560; z++) {
                boolean pool = false;
                for (int x = 400; x <= 560; x++) {
                    r.sampleForPlacement(x, z, 120, out);
                    if (!ColumnClass.running(out.columnClass)) {
                        pool = Math.floor(out.water) == Math.floor(first[2]);
                        continue;
                    }
                    if (straight && pool) {
                        if (rim < 0) rim = x;
                        assertEquals(rim, x, "a straight rim from bank to bank");
                    }
                    pool = false;
                    int q = out.waterSegment;
                    double at = r.arcAt[q] + out.waterParameter * (r.arcAt[q + 1] - r.arcAt[q]);
                    assertTrue(at >= .5 * land.header.spacing, "gravel on the shore at " + at);
                    assertEquals(Math.floor(first[2]), Math.floor(out.water));
                    runs++;
                }
            }
            assertTrue(runs >= first[3], "running gravel columns at " + x0 + " / " + z0 + ": " + runs);
            if (straight) assertTrue(rim > 480);
        }
        double angle = Math.atan2(last[1] - 480, last[0] - 480);
        var settled = new Settled(form, 160, angle, FluvialWaterPlanner.Freezer.NEVER, 480, 480, (x, z) -> 120);
        assertNull(settled.restless());
        int walls = settled.walls(HEAD - 10, HEAD + 80);
        assertTrue(walls < .12 * first[3], walls + " faces at " + x0 + " / " + z0);
    }

    @Test void aLakeStopsAtTheStoredDropWhereTheGroundFallsAway() {
        var outlet = new Outlet(8, 0, 0, 400, 0, 6.5);
        try (var r = new FluvialReader(outlet.form)) {
            var out = new BlockSample();
            // The ground at the first node past the lake carries the lower pool alone.
            int x = outlet.headX + (int) GateFixtures.FLAT_SPACING;
            r.sampleForPlacement(x, outlet.headZ, 99.875, out);
            assertEquals(99.75, out.water, "the stored river has already fallen below the lake");
            assertFalse(ColumnClass.running(out.columnClass));
        }
    }

    @Test void anEightBlockOutletHasOneStraightRimAcrossChunks() {
        var outlet = new Outlet(8, .78, 0, 400, 0, Riffle.above(8));
        try (var r = new FluvialReader(outlet.form)) {
            var tile = new TileChannels(4);
            var point = new BlockSample();
            var placed = new BlockSample();
            // Mark four whole chunks first, then read across their borders.
            for (int i = 0; i < 1024; i++) {
                int x = outlet.headX + (i & 15) + 16 * (i >> 8 & 1), z = outlet.headZ + (i >> 4 & 15) + 16 * (i >> 9);
                tile.mark(i, r, x, z, outlet.height(x, z), placed);
            }
            boolean[] above = new boolean[32];
            int rim = -1, faces = 0;
            for (int dz = 0; dz < 32; dz++) {
                boolean left = false;
                for (int dx = 0; dx < 32; dx++) {
                    int x = outlet.headX + dx, z = outlet.headZ + dz;
                    int i = 256 * (2 * (dz / 16) + dx / 16) + 16 * (dz % 16) + dx % 16;
                    double ground = outlet.height(x, z);
                    tile.place(i, r, x, z, ground, placed, false, null);
                    r.sampleForPlacement(x, z, ground, point);
                    assertEquals(point.water, placed.water);
                    assertEquals(point.bed, placed.bed);
                    assertEquals(point.columnClass, placed.columnClass);
                    boolean runs = ColumnClass.running(point.columnClass);
                    if (runs) {
                        assertTrue(dx > .5 * GateFixtures.FLAT_SPACING, "gravel inside the lake");
                        assertFalse(above[dx], "the rim turned a corner");
                        if (left) {
                            if (faces == 0) rim = x;
                            faces++;
                            assertEquals(rim, x);
                        }
                    }
                    left = above[dx] = !runs && point.water >= 100;
                }
            }
            assertTrue(faces >= 8, "the rim crosses the river from bank to bank");
        }
    }

    // A lake is a pool like any other. Where its river goes on gently, no rock stands in the outlet.
    @Test void aLakeEndsOverGravelWhereItsRiverGoesOnGently() {
        var seen = new ArrayList<String>();
        double worst = 0;
        int stones = 0, n = 0;
        String restless = null;
        for (double width : new double[]{14, 22, 30, 50}) {
            for (double angle : new double[]{0, .2, .4, .78}) {
                // Most courses fall within a width of their lake, many right behind it.
                for (double lip : new double[]{3.5, .7 * width + 5, 1.5 * width + 20}) {
                    var outlet = new Outlet(width, angle, 23 * n++, true, 400, 0, lip);
                    try (var r = new FluvialReader(outlet.form)) {
                        int found = outlet.stones(r, lip + 2 * width);
                        var settled = outlet.settle();
                        int walls = settled.walls(40, 300);
                        stones += found;
                        worst = Math.max(worst, walls / width);
                        seen.add(String.format(Locale.ROOT, "%.0f wide at %.2f, drop at %.0f: %d and %d dry inside%n", width, angle, lip, walls, found));
                        String now = settled.restless();
                        if (restless == null && now != null) restless = width + " wide at " + angle + ", drop at " + lip + ": " + now;
                    }
                }
            }
        }
        String said = "faces of more than six ninths of a block between two waters: " + seen + "; not at rest: " + restless;
        assertEquals(0, stones, said);
        assertTrue(worst < .12, said);
        assertNull(restless, said);
    }

    @Test void aSteepOutletKeepsItsLedge() {
        for (double width : new double[]{22, 34}) {
            var outlet = new Outlet(width, .4, 9, 400, 0, 1.5 * width, 1.5 * width + 9, 1.5 * width + 30);
            try (var r = new FluvialReader(outlet.form)) {
                assertTrue(outlet.stones(r, 2 * width + 30) > 2 * width, width + " wide: rock stands on both sides of the opening");
            }
        }
    }

    // A landmass read from its file learns only later which rivers begin at a lake. A bend right below the drop lowers the water of all others.
    @Test void aLandReadAgainHasTheSameGravelAtItsLakes() {
        int waiting = 0, gravel = 0;
        for (double turn : new double[]{.3, .5, .8}) {
            for (double after : new double[]{6, 14, 24}) {
                double width = 24, lip = 1.5 * width + 20;
                var outlet = new Outlet(width, 0, 5, lip + after, turn, lip);
                var source = outlet.form.source();
                int[] reads = {0};
                TileSource counted = (x, z) -> {
                    reads[0]++;
                    return source.tile(x, z);
                };
                try (var solved = new FluvialReader(outlet.form);
                     var stored = FluvialReader.fromStored(outlet.form.header, counted, outlet.form.vectors, AdaptiveFacts.EMPTY)) {
                    if (stored.pending != null && stored.pending[0] != null) waiting++;
                    String where = "turn " + turn + ", " + after + " blocks below the drop";
                    assertEquals(0, reads[0], "opening the landmass reads no tile");
                    assertArrayEquals(solved.fronts(0), stored.fronts(0), where);
                    for (byte tag : solved.fronts(0)) if (Riffle.marks(tag) && !Riffle.beds(solved, tag)) gravel++;
                }
            }
        }
        assertEquals(9, waiting);
        assertTrue(gravel > 0);
    }

    // The rim of a pool has to be straight. The gravel below it runs out as the bed does, on a flat reach and on a steeper one.
    @Test void theGravelRunsOutUnevenly() {
        double[][] reaches = {{170}, {50, 110, 170, 230, 290}};
        for (double[] lips : reaches) {
            for (int grain = ColumnClass.GRAIN_COARSE_GRAVEL; grain <= ColumnClass.GRAIN_FINE_SAND; grain++) {
                int[] lengths = new int[8];
                int lanes = 0;
                for (int key = 0; key < 4; key++) {
                    var form = winding(RapidRocksTest.river(StoredForm.WATERFALLS_PRODUCER, RiverTypes.NONE, 40, 0, 31 * key + grain, lips), .3, lips);
                    Arrays.fill(form.vectors.table.grain, (byte) grain);
                    try (var r = new FluvialReader(form)) {
                        var out = new BlockSample();
                        for (int z = 485; z <= 515; z++) {
                            int run = 0;
                            for (int x = CORNER + 24; x < CORNER + SIDE - 24; x++) {
                                r.sampleForPlacement(x, z, 120, out);
                                if (out.landform == BlockSample.CHANNEL && ColumnClass.running(out.columnClass)) {
                                    run++;
                                } else if (run > 0) {
                                    lengths[run]++;
                                    lanes++;
                                    run = 0;
                                }
                            }
                        }
                    }
                }
                String said = lips.length + " drops, grain " + grain + ", lanes by length of the gravel: " + Arrays.toString(lengths);
                assertTrue(lanes > 100, said);
                for (int count : lengths) assertTrue(count < .6 * lanes, said);
            }
        }
    }

    // Everything the game could freeze freezes, and the shallow still runs.
    @Test void iceNeverCutsOffTheWaterOverTheGravel() {
        for (double width : new double[]{12, 30, 60}) {
            double angle = width == 30 ? 0 : 1.1;
            var form = winding(RapidRocksTest.river(StoredForm.WATERFALLS_PRODUCER, RiverTypes.NONE, width, angle, 5, 170), .6, 170);
            var warm = new Settled(form, width, angle, FluvialWaterPlanner.Freezer.NEVER);
            var cold = new Settled(form, width, angle, (x, y, z) -> true);
            int ice = 0, running = 0;
            for (int i = 0; i < warm.top.length; i++) {
                if (warm.water[i] == null || warm.water[i].length == 0) continue;
                byte before = warm.water[i][warm.water[i].length - 1];
                assertTrue(cold.water[i] != null && cold.water[i].length > 0, width + " wide: a column dried up");
                byte after = cold.water[i][cold.water[i].length - 1];
                if (after == WaterPlan.ICE) ice++;
                if (WaterPlan.level(before) <= 0) continue;
                running++;
                assertEquals(before, after, width + " wide: the running water changed");
            }
            assertTrue(running > width, width + " wide: " + running + " running");
            assertTrue(ice > width, width + " wide: " + ice + " ice");
        }
    }

    @Test void aRiffleSeenInAnyOrderIsTheSame() {
        double[] lips = {120, 195};
        try (var r = new FluvialReader(winding(RapidRocksTest.river(StoredForm.WATERFALLS_PRODUCER, RiverTypes.NONE, 34, .7, 21, lips), .8, lips))) {
            long rows = RapidRocksTest.read(r, 127, 1, false);
            assertEquals(rows, RapidRocksTest.read(r, 127, 128, false), "down the columns");
            assertEquals(rows, RapidRocksTest.read(r, 127, 4001, false), "to and fro");
            assertEquals(rows, RapidRocksTest.read(r, 127, 1, true), "each column by itself");
        }
    }
}
