package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles;
import raccoonman.reterraforged.world.worldgen.feature.ConeCover;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.RegionalCraterReserve;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CraterReserve;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

class VolcanoFieldTest {
    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    private static GeneratorContext world(int rules, boolean enabled) {
        var preset = TestContexts.withRules(TestContexts.preset(), rules);
        preset.rivers().hydrologyMode = HydrologyMode.FLAT;
        var settings = preset.terrain().stratovolcano;
        settings.enabled = enabled;
        settings.chance = settings.oceanicChance = settings.activeCraterChance = 1;
        var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, 2, false, null);
        context.generator.setExecutor(Runnable::run);
        return context;
    }

    @Test
    void bareLavaOnlyStopsNaturalTrunksOnItsOwnSurface() throws Exception {
        // Only the level types are needed. The tile cache and the trunk lookups are real.
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        var allocator = (sun.misc.Unsafe) field.get(null);
        var generation = (WorldGenRegion) allocator.allocateInstance(WorldGenRegion.class);
        var playing = (ServerLevel) allocator.allocateInstance(ServerLevel.class);
        var context = world(WorldRules.STRATOVOLCANOES, true);
        try {
            var vent = context.generator.getHeightmap().volcanoes().site(-1, 0).vent;
            var trunk = new BlockPos((vent.x() + 100) | 1, 97, vent.z());
            int cx = trunk.getX() >> 4, cz = trunk.getZ() >> 4;
            var margin = new ConeTerrain.Palette(vent.seed(), 800).at(.2F, .5F, 0, ConeTerrain.Surface.MARGIN);
            TestTiles.edit(context, tile -> {
                // A template rooted one block west also stands on the filtered margin.
                tile.lookup(trunk.getX() - 1, trunk.getZ()).reset().terrain = TerrainType.FLATS;
                var support = tile.lookup(trunk.getX(), trunk.getZ()).reset();
                support.height = 96.51F / context.levels.worldHeight;
                support.terrain = margin;
            });
            long[] template = { 0, ChunkPos.asLong(1, 0) };
            assertNull(context.cache.provideAtChunkIfPresent(cx, cz));
            assertTrue(ConeCover.refusesTree(generation, context, trunk, null));
            assertNotNull(context.cache.provideAtChunkIfPresent(cx, cz));
            assertTrue(ConeCover.refusesTree(generation, context, trunk, null));
            context.cache.drop(context.cache.chunkToTile(cx), context.cache.chunkToTile(cz));
            assertNull(context.cache.provideAtChunkIfPresent(cx, cz));
            assertTrue(ConeCover.refusesTrunk(generation, context, trunk.west(), template));
            assertNotNull(context.cache.provideAtChunkIfPresent(cx, cz));
            assertTrue(ConeCover.refusesTrunk(generation, context, trunk.west(), template));
            assertFalse(ConeCover.refusesTree(generation, context, trunk.above(20), null));
            assertFalse(ConeCover.refusesTrunk(generation, context, trunk.west().above(20), template));
            for (var planted : new BlockPos[] { trunk, trunk.above(20) }) {
                assertFalse(ConeCover.refusesTree(playing, context, planted, null));
                assertFalse(ConeCover.refusesTrunk(playing, context, planted.west(), template));
            }
        } finally {
            context.close();
        }
    }

    @Test
    void offAndHistoricalSettingsUseTheSameTerrainWithoutSites() {
        var old = world(WorldRules.STRATOVOLCANOES - 1, true);
        var off = world(WorldRules.STRATOVOLCANOES, false);
        try {
            var a = old.generator.getHeightmap();
            var b = off.generator.getHeightmap();
            assertNull(a.volcanoes());
            assertNull(b.volcanoes());
            assertNull(a.regionalPipes());
            assertNull(b.regionalPipes());
            Cell one = new Cell(), two = new Cell();
            for (int i = -32; i < 32; i++) {
                a.applyTerrain(one.reset(), 31 * i, -73 * i);
                b.applyTerrain(two.reset(), 31 * i, -73 * i);
                assertEquals(Float.floatToRawIntBits(one.height), Float.floatToRawIntBits(two.height));
                assertSame(one.terrain, two.terrain);
            }
        } finally {
            old.close();
            off.close();
        }
    }

    private static GeneratorContext coastalVent(int top) {
        var preset = Presets.makeRTFDefault().forNewWorld();
        preset.world().properties.worldHeight = top;
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        preset.terrain().subOctaveDetail = true;
        var settings = preset.terrain().stratovolcano;
        settings.enabled = true;
        settings.heightScale = 2;
        settings.footprintScale = .25f;
        return GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 3, 2, false, null);
    }

    @Test
    void nonFiniteFoundationOrCrestDropsTheMountain() {
        var context = coastalVent(2032);
        try {
            var map = context.generator.getHeightmap();
            var model = map.volcanoes().site(-26, -11).model;
            int ceiling = 2032 - map.levels().waterY;
            var badFoundation = VolcanoSettings.create(context, map.continent(), null,
                (cell, x, z) -> cell.height = Float.NaN);
            assertNull(SummitFit.fit(badFoundation, model, ceiling));
            // The high point 14 blocks east lies between foundation samples.
            var badCrest = VolcanoSettings.create(context, map.continent(), null,
                (cell, x, z) -> cell.height = x == model.vent.x() + 14 && z == model.vent.z() ? Float.NaN : map.levels().water);
            assertNull(SummitFit.fit(badCrest, model, ceiling));
        } finally {
            context.close();
        }
    }

    @Test
    void onlyTheVentThatRunsOutOfRoomChangesScale() {
        for (int top : new int[]{1216, 2032}) {
            var context = coastalVent(top);
            try {
                var map = context.generator.getHeightmap();
                var field = map.volcanoes();
                var m = field.site(-26, -11);
                assertNotNull(m);
                int x = m.vent.x(), z = m.vent.z();
                assertEquals(-38404, x);
                assertEquals(-15637, z);
                var single = new Cell();
                if (top == 1216) {
                    assertSame(m, m.model);
                    map.applyTerrainForFilters(single.reset(), x + 14, z);
                    assertEquals(1205.9204f, single.height * context.levels.worldHeight);
                    continue;
                }
                assertTrue(m.model.surface(14, 0) + context.levels.waterY >= top);
                assertTrue(m.scale < 1);
                assertEquals(m.model.peak * m.scale, m.peak);
                assertEquals(m.model.radius * m.scale, m.radius);
                assertEquals(m.model.vent.rim() * m.scale, m.vent.rim());
                assertNull(SummitFit.fit(field, m.model, 320 - context.levels.waterY));
                assertEquals(m.vent, field.liveNear(x, z, 0));
                assertTrue(field.reserved(x, z, 0));
                float edge = x + m.radius * 1.55f;
                assertTrue(field.intersectsChunk(x, z, x + 15, z + 15));
                assertTrue(field.intersects((int) Math.floor(edge), z, (int) Math.ceil(edge), z));
                var cells = new Cell[] {new Cell(), new Cell(), new Cell()};
                float[] xs = {x + 14, x + 98, x + 223};
                var batch = map.terrainBatch(cells.length);
                batch.filters(cells, xs, new float[]{z, z, z}, cells.length);
                batch.reset();
                for (int i = 0; i < cells.length; i++) {
                    map.applyTerrainForFilters(single.reset(), xs[i], z);
                    assertEquals(single.height, cells[i].height);
                    assertSame(single.terrain, cells[i].terrain);
                    assertTrue(context.levels.scale(single.height) < top - 9);
                }
            } finally {
                context.close();
            }
        }
    }

    @Test
    void wideSupportReachesALiveVentBeyondItsTerrainFootprint() {
        var inland = new Continent() {
            @Override public float getEdgeValue(float x, float z) { return 1; }
            @Override public void apply(Cell cell, float x, float z) { cell.continentEdge = 1; }
            @Override public long getNearestCenter(float x, float z) { throw new UnsupportedOperationException(); }
            @Override public Rivermap getRivermap(int x, int z) { throw new UnsupportedOperationException(); }
        };
        var levels = new Levels(384, 63);
        var shape = new VolcanoField.Shape(200, 1, .11f, 0, 1, .75f, .7f, .65f, false);
        var field = new VolcanoField(91470, shape, 384, levels, TestContexts.preset().world().controlPoints,
            inland, null, (cell, x, z) -> cell.height = levels.water);
        var owner = field.site(6, 0);
        assertNotNull(owner);
        assertSame(owner.model, owner);
        assertEquals(4130, owner.vent.x());
        assertEquals(348, owner.vent.z());
        assertEquals(170.017f, owner.radius, .001f);
        assertEquals(8.360f, owner.vent.rim(), .001f);
        assertTrue(owner.vent.x() + 1.55f * owner.radius < 4410);

        int support = CraterReserve.support(96);
        assertFalse(field.reserved(4416, 384, CraterReserve.support(32)));
        assertFalse(field.reserved(4416, 384, support - 6));
        assertTrue(field.reserved(4416, 384, support));
        assertEquals(owner.vent, field.liveNear(4416, 384, support + 8));
    }

    @Test
    void coarseSupportReachesARegionalPipeTwoCellsAway() {
        var zero = Noises.constant(0);
        var config = new RegionConfig(-7, 125, zero, zero, 0); // Census seed 0.
        var regions = new RegionModule(config);
        var settings = TestContexts.preset().terrain().volcano;
        settings.weight = settings.horizontalScale = 1;
        var placement = new VolcanoPopulator.Placement(regions, 1, 384, true);
        var cone = VolcanoPopulator.make(new Seed(0), config, new Levels(256, 63), settings,
            placement, false, WorldRules.STRATOVOLCANOES);
        CellPopulator plain = (cell, x, z) -> {};
        var slots = new java.util.ArrayList<>(java.util.Collections.nCopies(101, plain));
        slots.set(50, cone);
        var pipes = new RegionalPipes(regions, new RegionSelector(slots), settings.horizontalScale);

        // Both nodes lie in region (-2,0). The pipe near (6,55) belongs to (0,0).
        int support = CraterReserve.support(80);
        assertEquals(227, support);
        assertFalse(pipes.nearby(-208, 64, 2, 1, 80, 0));
        assertTrue(pipes.nearby(-208, 64, 2, 1, 80, support));
        assertFalse(pipes.reserved(-128, 64, 0));
        assertTrue(pipes.reserved(-128, 64, support));

        int side = 13, n = side * side;
        byte[] kind = new byte[n];
        java.util.Arrays.fill(kind, HydrologyInput.LAND);
        var grid = new HydrologyInput(-768, -576, 80, side, side, 0,
            new float[n], kind, new byte[n], new float[n], new float[n], null, null, null, null);
        var frozen = new java.util.BitSet(n);
        new RegionalCraterReserve(pipes).freeze(grid, kind, frozen::set);
        assertTrue(frozen.get(8 * side + 8));
    }

    @Test
    void smallPipeReservesTheWidthUsedToDrawIt() {
        var preset = TestContexts.preset().forNewWorld();
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        preset.world().properties.shoreProfile = ShoreProfileMode.OFF;
        var terrain = preset.terrain();
        terrain.general.terrainRegionSize = 1000;
        terrain.stratovolcano.chance = terrain.stratovolcano.oceanicChance = 0;
        terrain.stratovolcano.activeCraterChance = 1;
        terrain.volcano.horizontalScale = -1;
        terrain.volcano.weight = 1;
        terrain.steppe.weight = terrain.plains.weight = terrain.hills.weight = terrain.dales.weight = 0;
        terrain.plateau.weight = terrain.badlands.weight = terrain.torridonian.weight = terrain.mountains.weight = 0;
        var small = preset.copy();
        small.terrain().stratovolcano.enabled = false;
        var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, 2, false, null);
        var regional = GeneratorContext.makeCached(small, TestContexts.noise(small), 42, 2, 2, false, null);
        try {
            var map = context.generator.getHeightmap();
            var off = regional.generator.getHeightmap();
            var cell = new Cell();
            map.region().apply(cell, 0, 0);
            int x = Math.round(cell.terrainRegionCenterX), z = Math.round(cell.terrainRegionCenterZ);
            assertTrue(map.volcanoes().reserved(x + 17, z, 1));
            assertFalse(map.volcanoes().reserved(x + 100, z, 1));
            assertNull(map.volcanoes().liveNear(x, z, 16));
            assertFalse(map.volcanoes().anyLiveNear(x - 16, z - 16, x + 16, z + 16, vent -> true));
            assertEquals(-1, terrain.volcano.horizontalScale);
            assertNull(off.volcanoes());
            var reserve = RegionalCraterReserve.of(off);
            assertNotNull(reserve);
            // The wet-column check has no lattice padding.
            assertTrue(reserve.reserved(x, z, 0));
            assertTrue(reserve.reserved(x + 17, z, 1));
            assertFalse(reserve.reserved(x + 100, z, 1));
            assertFalse(off.regionalPipes().nearby(x + 100, z, 3, 3, 4, 0));
            // Both solvers freeze the entire support, including across a scan boundary.
            int width = 129, height = 5, n = width * height;
            byte[] kind = new byte[n];
            java.util.Arrays.fill(kind, HydrologyInput.LAND);
            kind[2 * width + 63] = HydrologyInput.OCEAN;
            kind[2 * width + 65] = HydrologyInput.OUTSIDE;
            var grid = new HydrologyInput(x - 256, z - 8, 4, width, height, 0,
                new float[n], kind, new byte[n], new float[n], new float[n], null, null, null, null);
            var expected = new java.util.BitSet(n);
            var actual = new java.util.BitSet(n);
            RegionalCraterReserve.of(map).freeze(grid, kind, expected::set);
            reserve.freeze(grid, kind, actual::set);
            assertTrue(expected.get(2 * width + 64));
            assertEquals(expected, actual);
        } finally {
            regional.close();
            context.close();
        }
    }

    @Test
    void coverUsesTheSameWarpedSquareAndOnlyTheLavaThatRemains() {
        byte[] marks = new byte[16];
        float[] rock = new float[16];
        marks[5] = (byte) (Flank.FAN | 5);
        marks[6] = (byte) (Flank.SCREE | 10);
        marks[9] = (byte) (Flank.FLOW | 15);
        marks[10] = Flank.FLOW;
        rock[9] = 2;
        var grid = new Flank(new VolcanoField.Vent(0, 0, 1, 128), 32, 4, new float[16], rock, marks);
        assertEquals(.5f, grid.weathering(0, .5f, .5f));
        assertEquals(.25f, grid.recent(0, .5f, .5f));
        assertEquals(Flank.Ground.FAN, Flank.ground(grid.deposit(0, .2f, .3f), 2, 0));
        assertEquals(Flank.Ground.SCREE, Flank.ground(grid.deposit(0, .7f, .3f), 2, 0));
        assertEquals(Flank.Ground.LAVA, Flank.ground(grid.deposit(0, .2f, .9f), 2, 2));
        assertEquals(Flank.Ground.ROCK, Flank.ground(grid.deposit(0, .7f, .9f), -12, 0));
        assertEquals(Flank.Ground.ASH, Flank.ground(grid.deposit(0, .7f, .9f), 0, 0));
    }

    @Test
    void sideConesDifferInNumberPlaceAndSizeAndNeverOutgrowTheSummit() {
        var shape = new VolcanoField.Shape(1920, 1, 1, 1, .5f, .75f, 1, .65f, false);
        var without = new VolcanoField.Shape(1920, 1, 1, 1, .5f, .75f, 0, .65f, false);
        int[] counts = new int[8];
        double nearest = 9, farthest = 0, least = 9, most = 0;
        for (int i = 0; i < 300; i++) {
            int key = 7919 * i + 13;
            var m = new Massif(0, 0, key, 1920, false, 700, shape);
            var bare = new Massif(0, 0, key, 1920, false, 700, without);
            var cones = java.util.Arrays.stream(m.spurs).filter(s -> !s.remnant()).toList();
            counts[cones.size()]++;
            for (int a = 0; a < cones.size(); a++) {
                var c = cones.get(a);
                nearest = Math.min(nearest, c.offset());
                farthest = Math.max(farthest, c.offset());
                least = Math.min(least, c.width());
                most = Math.max(most, c.width());
                for (int b = 0; b < a; b++) {
                    var o = cones.get(b);
                    double dx = c.axis().x() * c.offset() - o.axis().x() * o.offset(), dz = c.axis().z() * c.offset() - o.axis().z() * o.offset();
                    assertTrue(Math.hypot(dx, dz) > c.width() + o.width(), "two cones of vent " + key + " stand in each other");
                }
            }
            if (i % 5 != 0) continue;
            // The fit asks only for the crest inside 1.6 rims. Nothing outside may be higher, and no cone may reach in.
            float inside = 0, outside = 0, core = 1.6f * m.vent.rim();
            for (int z = -1920; z <= 1920; z += 24) for (int x = -1920; x <= 1920; x += 24) {
                float y = m.surface(x, z);
                if (Massif.distance(x, z) <= core) {
                    inside = Math.max(inside, y);
                    assertEquals(bare.surface(x, z), y);
                } else outside = Math.max(outside, y);
            }
            assertTrue(outside < inside, "vent " + key + ": " + outside + " on the flank, " + inside + " at the crater");
        }
        String found = java.util.Arrays.toString(counts) + ", offset " + nearest + " to " + farthest + ", width " + least + " to " + most;
        assertEquals(0, counts[0] + counts[7], found);
        for (int n = 1; n <= 6; n++) assertTrue(counts[n] >= 20, found);
        assertTrue(nearest < .42 && farthest > .72 && least < .075 && most > .14, found);
    }

    @Test
    void oppositeOrdersShareTheColdFlankAndMatchThePointSampler() throws Exception {
        var context = world(WorldRules.STRATOVOLCANOES, true);
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var map = context.generator.getHeightmap();
            var field = map.volcanoes();
            var m = field.site(-1, 0);
            var gate = new java.util.concurrent.CyclicBarrier(2);
            int n = 128;
            var jobs = new java.util.ArrayList<java.util.concurrent.Future<Cell[]>>();
            for (int direction : new int[]{1, -1}) {
                jobs.add(workers.submit(() -> {
                    var cells = new Cell[n];
                    float[] x = new float[n], z = new float[n];
                    for (int i = 0; i < n; i++) {
                        int j = direction > 0 ? i : n - 1 - i;
                        cells[j] = new Cell();
                        x[j] = m.vent.x() + (i - 64) * m.radius / 80;
                        z[j] = m.vent.z() + m.radius * .23f;
                    }
                    var batch = map.terrainBatch(n);
                    gate.await();
                    batch.filters(cells, x, z, n);
                    batch.reset();
                    return cells;
                }));
            }
            var forward = jobs.get(0).get();
            var backward = jobs.get(1).get();
            Cell single = new Cell();
            for (int i = 0; i < n; i++) {
                map.applyTerrainForFilters(single.reset(), m.vent.x() + (i - 64) * m.radius / 80,
                    m.vent.z() + m.radius * .23f);
                assertEquals(single.height, forward[i].height);
                assertEquals(single.height, backward[n - 1 - i].height);
                assertSame(single.terrain, forward[i].terrain);
                assertEquals(single.erosionMask, backward[n - 1 - i].erosionMask);
            }
        } finally {
            context.close();
        }
    }

    @Test
    void flatHydrologySeesOneBedFromBothTilesAndTheLattice() {
        var context = world(WorldRules.STRATOVOLCANOES, true);
        try {
            var map = context.generator.getHeightmap();
            assertNull(map.regionalPipes());
            assertNull(RegionalCraterReserve.of(map));
            VolcanoField field = map.volcanoes();
            assertNotNull(field);
            var vent = field.site(-1, 0).vent;
            assertTrue(field.reserved(vent.x(), vent.z(), 0));
            int seam = Math.round(vent.x() / 64f) * 64;
            int z = vent.z();
            var points = new Cell[] {new Cell(), new Cell()};
            var terrain = map.terrainBatch(2);
            terrain.lattice(points, new float[]{seam, seam - 1}, new float[]{z, z}, 2);
            terrain.reset();
            var scalar = new Cell();
            for (int i = 0; i < 2; i++) {
                int x = seam - i;
                map.applyTerrain(scalar.reset(), x, z);
                assertEquals(scalar.height, points[i].height);
                assertTrue(map.liveCrater(scalar, x, z));
                assertTrue(scalar.height > map.levels().water);
                try (var tile = context.generator.generate(x >> 6, z >> 6).join()) {
                    var cell = tile.lookup(x, z);
                    assertEquals(scalar.height, cell.height);
                    assertFalse(cell.terrain.isLake() || cell.terrain.isRiver());
                }
            }
            scalar.reset().height = 10;
            scalar.terrain = TerrainType.FLATS;
            field.apply(scalar, vent.x(), vent.z());
            assertEquals(10f, scalar.height);
        } finally {
            context.close();
        }
    }
}
