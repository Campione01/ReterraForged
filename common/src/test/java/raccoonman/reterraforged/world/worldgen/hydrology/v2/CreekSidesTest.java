package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.climate.Climate;
import raccoonman.reterraforged.world.worldgen.cell.climate.ClimateModule;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeResolver;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Filterable;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Steepness;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

import static org.junit.jupiter.api.Assertions.*;

class CreekSidesTest {
    private static final int AXIS = 400, LEVEL = 90;

    private static FluvialReader reader(StoredForm form, boolean sides) {
        var h = form.header;
        var read = h.read.copy();
        read.valleySides = sides;
        return new FluvialReader(new StoredForm(new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read),
            form.tiles, form.vectors));
    }

    private static StoredForm drawn(int width, int type) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1", "heldBetweenRivers", "1");
        var line = new GateFixtures.Drawn().at(100, AXIS, LEVEL, width).to(900, AXIS, LEVEL, width, 8);
        var v = GateFixtures.drawnVectors(flat, line);
        int count = RiverTable.rowStarts(v.start, v.x, v.z)[1];
        var columns = RiverTable.neutralColumns(count, 1);
        for (int i = 0; i < count; i++) {
            // A fixed row between banks which use the uncut ground.
            byte bank = (byte) (i % 4 == 0 ? 0 : RiverTable.BANK_AS_GROUND);
            columns[RiverTable.Column.BANK_LEFT.ordinal()][i] = bank;
            columns[RiverTable.Column.BANK_RIGHT.ordinal()][i] = bank;
        }
        var table = RiverTable.of(v.start, v.x, v.z, columns, new int[]{0}, new byte[]{(byte) type}, new byte[]{-1});
        return new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
    }

    @Test void surveyedBanksKeepTheDiagonalSealAtAThreeBlockFallWithoutFins() {
        surveyedBanksKeepTheDiagonalSealAtAThreeBlockFallWithoutFins(false);
        surveyedBanksKeepTheDiagonalSealAtAThreeBlockFallWithoutFins(true);
    }

    private static void surveyedBanksKeepTheDiagonalSealAtAThreeBlockFallWithoutFins(boolean moved) {
        int edge = 96, left = 400, north = AXIS - edge / 2, lip = left + edge / 2;
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1", "heldBetweenRivers", "1",
            "sideReach", "32", "waterSearch", "32");
        var line = new GateFixtures.Drawn().at(100, AXIS, 90, 4).to(lip - 1, AXIS, 90, 4, 8)
            .to(lip, AXIS, 87, 4, 1).to(900, AXIS, 87, 4, 8);
        var v = GateFixtures.drawnVectors(flat, line);
        var table = RiverTable.neutral(v, 1);
        table.types.type()[0] = RiverTypes.STEP_POOL;
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        form.header.read.valleySides = true;
        form.header.read.softWaters = moved;
        var rows = new ArrayList<BlockFacts.Column>();
        var dirt = Round6Contracts.Material.COLLUVIAL_SLOPE;
        for (int x = left - 1; x <= left + edge; x++) {
            int water = x < lip ? 90 : 87;
            for (int d = -1; d <= 1; d++) {
                rows.add(new BlockFacts.Column(x, AXIS + d, water - 2, water, Round6Contracts.WetKind.RIVER,
                    Round6Contracts.Material.BASE, 0, -1, false, -1, null, List.of()));
            }
            for (int d : new int[]{-2, 2}) {
                rows.add(new BlockFacts.Column(x, AXIS + d, 130, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
                    dirt, 2, 3, false, -1, null, List.of(new BlockFacts.Face(0, 129, 130, dirt, 3)),
                    List.of(new BlockFacts.Layer(dirt, 3, 129, 130))));
            }
        }
        try (var exact = new FluvialReader(form.withBlockFacts(BlockFacts.of(rows)))) {
            var island = new RealisticFluvialOverlay.Island(exact, 0, 0, 1016, 1016);
            var overlay = new RealisticFluvialOverlay(List.of(island), 256);
            var cells = new Cell[edge * edge];
            float[] cut = new float[cells.length];
            var sample = new BlockSample();
            var steps = SideSteps.tile(sample, cells, edge, left, north, 256);
            for (int i = 0; i < cells.length; i++) {
                Cell c = cells[i] = new Cell();
                int z = north + i / edge;
                // Water extends one column either side of AXIS. Both shoulders stand
                // thirty blocks away. Only the smaller ledge can fit a ramp.
                int fromWater = Math.abs(z - AXIS) - 1;
                int hill = fromWater < 30 ? 0 : z < AXIS ? 12 : 5;
                c.height = (130 + hill) / 256F;
                steps.column(i);
                overlay.compose(c, left + i % edge, z, sample);
                // The hard bank is the finished ground entering the bluff pass.
                // The opposite bank keeps the surveyed profile of the hill case.
                if (i % edge >= 8 && i % edge < edge - 8 && z > AXIS + 1 && fromWater <= 8) {
                    c.height = ((left + i % edge < lip ? 90 : 87) + 9) / 256F;
                    c.fluvialClass |= ColumnClass.HARD_SIDE;
                }
                cut[i] = c.height;
            }
            SideSteps.finish(sample);
            boolean repaired = false;
            int[] top = new int[cells.length];
            for (int i = 0; i < cells.length; i++) {
                Cell c = cells[i];
                top[i] = (int) (256 * Math.max(c.height, c.fluvialWaterLevel));
                int x = left + i % edge, z = north + i / edge;
                int distance = Math.abs(z - AXIS) - 1;
                float lift = (c.height - cut[i]) * 256;
                if ((c.fluvialFlags & Cell.BLUFF) != 0) {
                    assertTrue(lift <= 0 && distance > 0 && distance <= 10, "dry cut at " + x + "," + z);
                } else {
                    assertTrue(lift >= 0 && lift <= 4, "lift at " + x + "," + z);
                    if (distance <= 10) assertEquals(cut[i], c.height);
                }
                if (distance == 29 && x >= left + 12 && x < left + edge - 12) {
                    if (z < AXIS) {
                        assertTrue(256 * (cut[i - edge] - cut[i]) > 8);
                        assertEquals(cut[i], c.height);
                    } else if (lift > 0) {
                        repaired = true;
                        assertTrue((int) (cells[i + edge].height * 256) - top[i] <= 4);
                    }
                }
                if (Math.abs(z - AXIS) <= 1) assertEquals(x < lip ? 90 : 87, top[i]);
                if (Math.abs(z - AXIS) != 2) continue;
                int high = x <= lip ? 90 : 87;
                assertTrue(top[i] >= high + 1 && top[i] <= high + 4, x + "," + z + " top " + top[i]);
                assertNull(c.fluvialBlock);
                assertTrue((c.fluvialClass & ColumnClass.SIDE) != 0);
                assertNull(exact.materialAt(x, z, 0, 256, top[i], Round6Contracts.NO_Y, new int[4]));
            }
            assertTrue(repaired, "the smaller shoulder still needs its lift");
            int run = 0, previous = -1, shortest = 4, longest = 0;
            boolean rock = false, soil = false, scree = false;
            for (int x = 12; x < edge - 12; x++) {
                int p = (AXIS + 2 - north) * edge + x;
                int water = top[p - edge];
                assertEquals(water + 9, (int) (cut[p] * 256));
                run = previous == top[p] ? run + 1 : 1;
                assertTrue(run <= 6);
                previous = top[p];
                if (Math.abs(left + x - lip) <= 3) continue;
                int width = 1;
                for (int d = 0; d < 8; d++) {
                    int q = p + d * edge;
                    int rise = top[q] - top[q - edge];
                    if (d > 0 && top[q] < water + 9) {
                        if (rise == 0) width++;
                        else {
                            assertTrue(rise >= 2 && rise <= 4);
                            assertTrue(width >= 1 && width <= 3);
                            shortest = Math.min(shortest, width);
                            longest = Math.max(longest, width);
                            width = 1;
                        }
                    }
                    if ((cells[q].fluvialFlags & Cell.BLUFF) == 0) continue;
                    short marks = cells[q].fluvialClass;
                    int place = ColumnClass.place(marks);
                    if (rise >= 2 && d > 0) assertEquals(ColumnClass.PLACE_ROCK, place);
                    rock |= place == ColumnClass.PLACE_ROCK;
                    soil |= (marks & ColumnClass.LEDGE) != 0;
                    scree |= place == ColumnClass.PLACE_SCREE;
                }
            }
            assertTrue(shortest < longest);
            assertTrue(rock && soil && scree);
            for (int i = 0; i < cells.length; i++) {
                if (Math.abs(north + i / edge - AXIS) <= 1) continue;
                for (int stride : new int[]{1, edge}) {
                    int at = stride == 1 ? i % edge : i / edge;
                    int low = top[i], high = top[i];
                    for (int d = 1; d <= 3; d++) {
                        if (at >= d) low = Math.min(low, top[i - stride * d]);
                        if (at + d < edge) high = Math.min(high, top[i + stride * d]);
                    }
                    assertTrue(top[i] - Math.max(low, high) < 4, "fin at " + i);
                }
            }
        }
        coldBank(form);
    }

    // Upstream on the same hill, the north bank starts in tundra. The south bank
    // separates the lower channel from higher water owned by another island.
    private static void coldBank(StoredForm form) {
        int edge = 64, left = 304, north = AXIS - edge / 2;
        var land = bankClimate();
        var main = new ArrayList<BlockFacts.Column>();
        var other = new ArrayList<BlockFacts.Column>();
        for (int x = left; x < left + edge; x++) {
            for (int d = -3; d <= 3; d++) {
                boolean dry = d <= -2 || d == 2;
                int level = d == 1 ? 70 : LEVEL;
                (d == 3 ? other : main).add(new BlockFacts.Column(x, AXIS + d, dry ? 100 : level - 2,
                    dry ? Round6Contracts.NO_Y : level, dry ? Round6Contracts.WetKind.DRY : Round6Contracts.WetKind.RIVER,
                    Round6Contracts.Material.BASE, 0, -1, false, -1, null, List.of()));
            }
        }
        try (var a = new FluvialReader(form.withBlockFacts(BlockFacts.of(main)));
             var b = new FluvialReader(form.withBlockFacts(BlockFacts.of(other)))) {
            var overlay = new RealisticFluvialOverlay(List.of(
                new RealisticFluvialOverlay.Island(a, 0, 0, 1016, AXIS + 2),
                new RealisticFluvialOverlay.Island(b, 0, AXIS + 3, 1016, 1016)), 256);
            Cell[] cells = new Cell[edge * edge];
            var tile = new BlockSample();
            var steps = SideSteps.tile(tile, cells, edge, left, north, land.levels());
            for (int i = 0; i < cells.length; i++) {
                int x = left + i % edge, z = north + i / edge;
                Cell cell = cells[i] = new Cell();
                land.applyLand(cell, x, z, true);
                steps.column(i);
                overlay.compose(cell, x, z, tile);
            }
            SideSteps.finish(tile);
            var point = new BlockSample();
            var c = new Cell();
            for (int z = AXIS - 16; z < AXIS + 16; z++) for (int x = left + 16; x < left + edge - 16; x++) {
                Cell expected = cells[(z - north) * edge + x - left];
                land.applyLand(c.reset(), x, z, true);
                point.terrainSource = land;
                overlay.compose(c, x, z, point);
                assertEquals(expected.height, c.height, x + "," + z);
                assertEquals(expected.fluvialWaterLevel, c.fluvialWaterLevel);
                assertEquals(expected.fluvialFlags & Cell.BLUFF, c.fluvialFlags & Cell.BLUFF);
                if (z == AXIS - 2) {
                    assertSame(BiomeType.TUNDRA, c.biome);
                    assertTrue(Double.isNaN(point.water));
                    assertEquals(100, (int) (256 * c.height));
                }
                if (z == AXIS - 3) {
                    assertTrue(RiverBluffs.bank(point, c, land.levels().riverFaceCover));
                    assertEquals(100, (int) (256 * c.height));
                }
                if (z == AXIS - 1) assertEquals(LEVEL, (int) (256 * c.fluvialWaterLevel));
                if (z == AXIS + 2) {
                    assertTrue(Double.isNaN(point.water));
                    assertEquals(91, (int) (256 * c.height));
                }
            }
        }
    }

    private static Heightmap bankClimate() {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        var levels = new Levels(256, 63);
        var points = preset.world().controlPoints;
        var plain = new Continent() {
            @Override public void apply(Cell c, float x, float z) { c.continentEdge = 1; }
            @Override public float getEdgeValue(float x, float z) { return 1; }
            @Override public long getNearestCenter(float x, float z) { throw new AssertionError(); }
            @Override public Rivermap getRivermap(int x, int z) { throw new AssertionError(); }
        };
        var module = new ClimateModule(new Seed(42), plain, points, preset.climate(), levels) {
            @Override public void apply(Cell c, float x, float z, float ox, float oz, boolean mask) {
                c.biome = z == AXIS - 2 ? BiomeType.TUNDRA : BiomeType.GRASSLAND;
                c.biomeRegionEdge = 1;
            }
        };
        var zero = Noises.constant(0.0F);
        var climate = new Climate(42, zero, zero, 0, levels, module);
        return new Heightmap((c, x, z) -> c.height = LEVEL / 256F, (c, x, z) -> {}, plain, climate, levels, points,
            1, zero, new FakeWaterBiomeResolver(preset.fakeWaterBiomes(), levels));
    }

    @Test void aSpringTracksTheWetBlockBelowItsFirstDrop() {
        try (var active = reader(drawn(4, RiverTypes.STEP_POOL), true)) {
            var side = new BlockSample();
            side.sideWide = 2;
            CreekSides.spring(active, 1, 0, 108, AXIS + 2, 0.7, 89.9, 95, side);
            assertEquals(90, 95 - side.sideWide);
            side.sideWide = 2;
            CreekSides.spring(active, 3, 0, 124, AXIS + 2, 0.7, 89.9, 95, side);
            assertEquals(2, side.sideWide);
        }
    }

    @Test void bothBanksRiseToTheHillsideWithoutIsolatedColumns() {
        bothBanksRiseToTheHillsideWithoutIsolatedColumns(false);
        bothBanksRiseToTheHillsideWithoutIsolatedColumns(true);
    }

    private static void bothBanksRiseToTheHillsideWithoutIsolatedColumns(boolean moved) {
        for (int type : new int[]{RiverTypes.POOL_RIFFLE, RiverTypes.STEP_POOL}) {
            var form = drawn(4, type);
            form.header.read.softWaters = moved;
            try (var active = reader(form, true); var off = reader(form, false)) {
                var out = new BlockSample();
                var ordinary = new BlockSample();
                double min = 2, max = 0;
                for (int side : new int[]{-1, 1}) {
                    double[] previous = new double[9];
                    for (int x = 400; x <= 480; x++) {
                        double lower = LEVEL;
                        int first = firstDry(active, x - 100, side, out);
                        for (int d = 0; d <= 8; d++) {
                            int z = AXIS + side * (first + d);
                            double ground = LEVEL + 7 + side * d * 0.125;
                            active.sampleForPlacement(x, z, ground, out);
                            assertTrue(out.creekSide());
                            assertTrue(Double.isNaN(out.water));
                            assertTrue(out.height >= LEVEL && out.height <= ground);
                            double step = out.height - lower;
                            assertTrue(step >= -0.125 && step <= 1.5);
                            if (out.height < ground) {
                                assertTrue(step >= 1);
                                if (d > 0) {
                                    min = Math.min(min, step);
                                    max = Math.max(max, step);
                                }
                            }
                            if (x > 400) assertTrue(Math.abs(Math.floor(out.height) - Math.floor(previous[d])) <= 1);
                            previous[d] = lower = out.height;
                        }
                        assertEquals(LEVEL + 7 + side, lower);
                    }
                }
                assertTrue(max > min);
                for (int z = AXIS - 1; z <= AXIS + 1; z++) {
                    active.sampleForPlacement(432, z, 98, out);
                    off.sampleForPlacement(432, z, 98, ordinary);
                    assertEquals(LEVEL, out.water);
                    assertEquals(ordinary.water, out.water);
                    assertEquals(ordinary.bed, out.bed);
                    assertEquals(ordinary.channelWidth, out.channelWidth);
                    assertFalse(out.creekSide());
                }
            }
        }
    }

    private static int firstDry(FluvialReader reader, int arc, int side, BlockSample scratch) {
        return (int) Math.ceil(RiverEdges.atArc(reader, 0, arc, scratch).bank(side));
    }

    @Test void aDeepCutMeetsTheValleyAndOnlyNarrowStreamsUseTheShortSlope() {
        aDeepCutMeetsTheValleyAndOnlyNarrowStreamsUseTheShortSlope(false);
        aDeepCutMeetsTheValleyAndOnlyNarrowStreamsUseTheShortSlope(true);
    }

    private static void aDeepCutMeetsTheValleyAndOnlyNarrowStreamsUseTheShortSlope(boolean moved) {
        for (int width : new int[]{4, 8}) {
            var form = drawn(width, RiverTypes.POOL_RIFFLE);
            form.header.read.softWaters = moved;
            try (var active = reader(form, true); var off = reader(form, false)) {
                var out = new BlockSample();
                var old = new BlockSample();
                int z = AXIS + firstDry(active, 344, 1, out);
                off.sampleForPlacement(444, z, 98, old);
                active.sampleForPlacement(444, z, 98, out, true);
                assertEquals(old.height, out.height);
                assertFalse(out.creekSide());
                active.sampleForPlacement(444, z, 98, out);
                assertEquals(width < 8, out.creekSide());
                if (width == 8) {
                    assertEquals(old.height, out.height);
                    continue;
                }
                assertEquals(LEVEL + 1, out.height);
                assertTrue(old.height > out.height + 2);
                active.sampleForPlacement(444, z + 8, 117, out);
                double rim = out.height;
                active.sampleForPlacement(444, z + 9, 117, out);
                assertFalse(out.creekSide());
                assertTrue((out.shape & ColumnComposer.VALLEY_SIDE) != 0);
                assertTrue(out.height >= rim - 1 && out.height < 117);
            }
        }
    }

    @Test void detailedRillKeepsItsPlannedTopsUpToTheReceivingChannel() throws IOException {
        var plan = RillPlan.readOrdered(3, true, true, i -> switch (i) {
            case 0 -> new RillPlan.Column(448, AXIS - 40, 89, 90);
            case 1 -> new RillPlan.Column(448, AXIS - 39, 88, 88, RillPlan.Role.DRY_GULLY);
            default -> new RillPlan.Column(448, AXIS, 84, 85);
        });
        var id = new PreviewProjection.Identity("rill", 1);
        var request = new PreviewProjection.Request(PreviewProjection.Status.READY, id);
        var pixel = new PreviewProjection.Pixel();
        try (var active = reader(drawn(8, RiverTypes.POOL_RIFFLE), true)) {
            var island = new RealisticFluvialOverlay.Island(active, 0, 0, 1015, 1015).withRills(plan);
            var overlay = new RealisticFluvialOverlay(List.of(island), 256);
            var cell = new Cell();
            cell.height = 98 / 256F;
            overlay.compose(cell, 448, AXIS - 40);
            assertNotNull(cell.fluvialRill);
            assertTrue(PreviewProjection.sample(id, request, (x, z) -> 98, active, plan, TOPS, 448, AXIS - 40, pixel));
            assertEquals(Round6Contracts.WetKind.RIVER, pixel.facts().wet);
            assertEquals(89, pixel.solidY());
            assertEquals(cell.fluvialRill.bedY(), pixel.facts().bedY);
            assertEquals(cell.fluvialRill.waterY(), pixel.waterY());
            assertTrue(PreviewProjection.sample(id, request, (x, z) -> 98, active, plan, TOPS, 448, AXIS - 39, pixel));
            assertEquals(88, pixel.solidY());
            assertEquals(Round6Contracts.NO_Y, pixel.waterY());
            assertEquals(Round6Contracts.WetKind.DRY, pixel.facts().wet);
            assertTrue(PreviewProjection.sample(id, request, (x, z) -> 98, active, plan, TOPS, 448, AXIS, pixel));
            assertEquals(LEVEL, pixel.waterY());
        }
    }

    private static final Round6Contracts.Quantizer TOPS = new Round6Contracts.Quantizer() {
        public int solidTopY(double ground) { return (int) Math.floor(ground); }
        public int waterTopY(double water) { return (int) Math.floor(water); }
    };

    @Test void detailedPreviewProjectsThePlacedBankOfTheIslandsRill() throws IOException {
        var form = GateFixtures.flatForm(0, null, 0, 0);
        var plan = RillPlan.readOrdered(81, true, true, i -> new RillPlan.Column(448, 360 + i, LEVEL - 1, LEVEL));
        var id = new PreviewProjection.Identity("creek", 1);
        var request = new PreviewProjection.Request(PreviewProjection.Status.READY, id);
        var pixel = new PreviewProjection.Pixel();
        try (var active = reader(form, true)) {
            var placed = new BlockSample();
            active.sampleForPlacement(447, AXIS, 98, placed, false, plan);
            assertEquals(LEVEL + 1, placed.height);
            assertTrue(PreviewProjection.sample(id, request, (x, z) -> 98, active, TOPS, 447, AXIS, pixel));
            assertEquals(98, pixel.solidY());
            assertTrue(PreviewProjection.sample(id, request, (x, z) -> 98, active, plan, TOPS, 447, AXIS, pixel));
            assertEquals(placed.height, pixel.facts().ground);
            assertEquals(LEVEL + 1, pixel.solidY());
        }
    }

    @Test void rillsShapeBothSidesBeyondTheChannelIndexAndKeepTheirExactBed() throws IOException {
        var form = GateFixtures.flatForm(0, null, 0, 0);
        int axis = 448;
        var plan = RillPlan.readOrdered(81, true, true, i -> new RillPlan.Column(axis, 360 + i, LEVEL - 1, LEVEL));
        try (var active = reader(form, true); var off = reader(form, false)) {
            var out = new BlockSample();
            for (int side : new int[]{-1, 1}) {
                double previous = LEVEL;
                for (int d = 1; d <= 8; d++) {
                    int x = axis + side * d;
                    active.sampleForPlacement(x, AXIS, 98, out, false, plan);
                    // A wet rill marks only the part of its profile that actually cut the ground.
                    assertEquals(out.height < 98, out.creekSide());
                    if (d == 1) assertEquals(LEVEL + 1, out.height);
                    assertTrue(out.height >= previous && out.height <= previous + 1.5);
                    assertTrue(out.height == 98 || out.height >= previous + 1);
                    assertNull(out.rillAt(plan, x, AXIS));
                    previous = out.height;
                }
                assertEquals(98, previous);
            }
            active.sampleForPlacement(axis, AXIS, 98, out, false, plan);
            assertFalse(out.creekSide());
            assertEquals(plan.at(axis, AXIS), out.rillAt(plan, axis, AXIS));
            off.sampleForPlacement(axis - 1, AXIS, 98, out, false, plan);
            assertEquals(98, out.height);
            assertFalse(out.creekSide());
        }
    }

    @Test void highestAdjacentWaterSealsTheInsideOfATurnAcrossTheRowBoundary() throws IOException {
        var form = GateFixtures.flatForm(0, null, 0, 0);
        var bend = List.of(new RillPlan.Column(447, 401, 89, 90), new RillPlan.Column(448, 400, 90, 91),
            new RillPlan.Column(448, 401, 89, 90));
        var out = new BlockSample();
        try (var active = reader(form, true)) {
            for (boolean steps : new boolean[]{false, true}) {
                var plan = RillPlan.readOrdered(bend.size(), true, steps, bend::get);
                active.sampleForPlacement(447, 400, 99, out, false, plan);
                assertEquals(steps ? 91 : 92, out.height);
                assertEquals(out.height, out.floor);
                assertTrue(Double.isNaN(out.water));
            }
            var dry = RillPlan.of(List.of(new RillPlan.Column(448, 400, 89, 89, RillPlan.Role.DRY_GULLY)));
            active.sampleForPlacement(447, 400, 99, out, false, dry);
            assertFalse(out.creekSide());
            assertEquals(99, out.height);
        }
    }

    @Test void aBorderRowUsesBothApronsAndForgetsThePreviousPlan() throws IOException {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var h = flat.header;
        var shifted = new StoredForm.Header(h.version, -512, -512, h.spacing, h.width, h.height, h.seaLevel, h.read);
        var brook = List.of(new RillPlan.Column(-129, 0, 89, 90), new RillPlan.Column(-128, -1, 90, 91));
        var out = new BlockSample();
        try (var active = reader(new StoredForm(shifted, flat.tiles, flat.vectors), true)) {
            for (boolean steps : new boolean[]{false, true}) {
                var plan = RillPlan.readOrdered(brook.size(), true, steps, brook::get);
                for (int x : new int[]{-129, -128}) {
                    int z = x == -129 ? -1 : 0;
                    active.sampleForPlacement(x, z, 99, out, false, plan);
                    assertEquals(steps ? 91 : 92, out.height);
                    assertNull(out.rillAt(plan, x, z));
                    var exact = brook.get(x + 129);
                    active.sampleForPlacement(x, exact.z(), 99, out, false, plan);
                    assertEquals(exact, out.rillAt(plan, x, exact.z()));
                }
            }
            active.sampleForPlacement(-128, 0, 99, out, false, RillPlan.EMPTY);
            assertNull(out.rillAt(RillPlan.EMPTY, -129, 0));
            assertEquals(99, out.height);
        }
    }

    @Test void theCutCannotTurnTurfIntoRockOrHideANaturallySteepBank() {
        theCutCannotTurnTurfIntoRockOrHideANaturallySteepBank(false);
        theCutCannotTurnTurfIntoRockOrHideANaturallySteepBank(true);
    }

    private static void theCutCannotTurnTurfIntoRockOrHideANaturallySteepBank(boolean moved) {
        var form = drawn(4, RiverTypes.POOL_RIFFLE);
        form.header.read.softWaters = moved;
        try (var active = reader(form, true)) {
            var island = new RealisticFluvialOverlay.Island(active, 0, 0, 1016, 1016);
            var overlay = new RealisticFluvialOverlay(List.of(island), 256);
            var water = new Cell();
            water.fluvialLandform = FluvialLandform.CHANNEL;
            water.fluvialWaterLevel = LEVEL / 256F;
            water.height = (LEVEL - 2) / 256F;
            var surroundings = new Filterable() {
                public int getBlockX() { return 0; }
                public int getBlockZ() { return 0; }
                public Size getBlockSize() { return Size.make(4, 0); }
                public Cell[] getBacking() { return new Cell[]{water}; }
                public Cell getCellRaw(int x, int z) { return water; }
            };
            var slope = new Steepness(1, 10, 40 / 256F);
            for (float gradient : new float[]{0.05F, 0.8F}) {
                var side = new Cell();
                side.height = 98 / 256F;
                side.gradient = gradient;
                overlay.compose(side, 440, AXIS + firstDry(active, 340, 1, new BlockSample()));
                assertTrue((side.fluvialFlags & Cell.CREEK_SIDE) != 0);
                slope.visit(surroundings, side, 1, 1);
                assertEquals(gradient, side.fluvialBankBaseGradient);
                assertEquals(98 / 256F, side.fluvialBankBaseHeight);
                side.fluvialFlags &= ~Cell.CREEK_SIDE;
                slope.visit(surroundings, side, 1, 1);
                assertTrue(side.fluvialBankBaseGradient > 0.5F);
            }
        }
    }

    @Test void aDryCreekBankStillSlopesInsideTheOuterLakeStencil() {
        aDryCreekBankStillSlopesInsideTheOuterLakeStencil(false);
        aDryCreekBankStillSlopesInsideTheOuterLakeStencil(true);
    }

    private static void aDryCreekBankStillSlopesInsideTheOuterLakeStencil(boolean moved) {
        var flat = GateFixtures.flatForm(0, new int[]{40, 40, 50, 60}, 80, 96,
            "riverSurface", "1", "heldBetweenRivers", "1", "lakeEnds", "1");
        var line = new GateFixtures.Drawn().at(413, 320, 90, 4).to(413, 480, 90, 4, 8);
        var v = GateFixtures.drawnVectors(flat, line);
        var table = RiverTable.neutral(v, 1);
        table.types.type()[0] = RiverTypes.STEP_POOL;
        java.util.Arrays.fill(table.bankLeft, (byte) RiverTable.BANK_AS_GROUND);
        java.util.Arrays.fill(table.bankRight, (byte) RiverTable.BANK_AS_GROUND);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        form.header.read.softWaters = moved;
        try (var r = reader(form, true)) {
            var out = new BlockSample();
            for (int side : new int[]{1, -1}) {
                int x = 413 - side * firstDry(r, 80, side, out);
                r.sampleForPlacement(x, AXIS, 99, out);
                assertTrue(out.creekSide());
                assertEquals(91, out.height);
            }
            r.sampleForPlacement(402, AXIS, 90, out);
            assertTrue(out.height >= 96);
        }
    }
}
