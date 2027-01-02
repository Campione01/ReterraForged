package raccoonman.reterraforged.world.worldgen.noise.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.JsonOps;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeNoise.EdgeType;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.climate.ClimateModule;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.CensusDomain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.function.CellFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.util.Seed;

class LatticeAxisTest {
	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void distantBiomeEdgesKeepTheirPhaseOnBothSidesOfTheWorld() throws ReflectiveOperationException {
		var temperature = ClimateModule.class.getDeclaredField("temperature");
		temperature.setAccessible(true);
		for (int rules : new int[] {8, 9}) {
			var preset = TestContexts.withRules(TestContexts.preset(), rules);
			preset.biomes().enabled = false;
			preset.climate().biomeEdgeShape.type = EdgeType.SIN;
			preset.climate().biomeEdgeShape.strength = 500;
			preset.climate().biomeShape.biomeSize = 1;
			preset.climate().temperature.scale = 1;
			var world = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 0,
				TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
			try {
				var climate = world.generator.getHeightmap().climate();
				assertEquals(rules == 9, hasWideLeaf((Noise) temperature.get(climate.biomeNoise())));
				var edge = climate.offsetX();
				for (float x : new float[] {3_000_000, -3_000_000, 4_000_000, 4_000_003, -4_000_000, -4_000_003}) {
					float sine = NoiseUtil.sin(x);
					if (rules == 9 && Math.abs(x) >= 4_000_000) {
						// Double phase gives bins 3163 and 1023. Masking the rounded float would give 3072 and 1024.
						int bin = Math.abs(x) == 4_000_000 ? 3163 : 1023;
						if (x < 0) bin = 4096 - bin;
						sine = (float) Math.sin((bin + 0.5F) / 4096 * NoiseUtil.PI2);
					}
					float expected = (NoiseUtil.map(sine, -1, 1, 2) - 0.5F) * 500;
					same(expected, edge.compute(x, 0, 0) * climate.offsetDistance());
				}
			} finally {
				world.close();
			}
		}
	}

	@Test
	void temperatureOnlyBindsWideWhenTheZPhaseCanOverflow() {
		var temperature = new LegacyTemperature(1, 1);
		assertSame(temperature, NoiseGraph.bind(temperature, 9, 1.0F / 50));
		var wide = NoiseGraph.bind(temperature, 9, 1);
		same(temperature.compute(0, 3_000_000, 0), wide.compute(0, 3_000_000, 0));
		assertTrue(wide.compute(0, 4_000_000, 0) < 0.01F);
		assertTrue(wide.compute(0, 4_000_003, 0) > 0.99F);
	}

	@Test
	void importedOneBlockIslandsUseTheSameDistantSitesForGeometryAndBiomes() {
		float at = 25_000_000F * 100;
		var selector = Noises.worley(31627, 1);
		assertSame(selector, NoiseGraph.bind(selector, 9, 1));
		assertSame(selector, NoiseGraph.bind(selector, 8, 100));
		assertEquals(0.5120573F, selector.compute(at, at, 0), 0.000001F);
		var wide = NoiseGraph.bind(selector, 9, 100);
		// At the first column cell offset (0,-1) wins. One float step east it is (-1,-1).
		assertEquals(0.8311373F, wide.compute(at, at, 0), 0.000001F);
		assertEquals(0.4414959F, wide.compute(Math.nextUp(at), at, 0), 0.000001F);
		var preset = TestContexts.preset();
		var settings = preset.island();
		settings.generationMode = IslandGenerationMode.ENHANCED;
		settings.islandSize = 1;
		settings.islandHorizontalScale = 3;
		settings.mushroomIslandChance = 0.5F;
		settings.mountainChance = settings.volcanoChance = 0;
		var islands = new ArchipelagoPopulator(settings, new Levels(256, 63), preset.world().controlPoints,
			new Seed(-764321).offset(764321).root(), true, false, false, 0.01F, 9);
		for (Cell cell : new Cell[] {new Cell(), new Cell.GeometrySample()}) {
			islands.applySampled(cell, at, at, 1, 1);
			assertSame(TerrainType.MUSHROOM_FIELDS, cell.terrain);
			cell.continentEdge = 0;
			islands.applySampled(cell, Math.nextUp(at), at, 1, 1);
			assertSame(TerrainType.ISLAND, cell.terrain);
		}
	}

	@Test
	void importedTenBlockRegionsMeasureTheTwoNearestSitesLocally() {
		Noise edge = Noises.worleyEdge(0, 10, EdgeFunction.DISTANCE_2_DIV, DistanceFunction.EUCLIDEAN);
		assertSame(edge, NoiseGraph.bind(edge, 8, 1000));
		assertSame(edge, NoiseGraph.bind(edge, 9, 100));
		Noise wide = NoiseGraph.bind(edge, 9, 1000);
		float at = 25_000_000F * 1000;
		// The two nearest sites are at offsets (0,0) and (0,-1) in cell coordinates.
		assertEquals(0.3993404F / 0.4705759F, wide.compute(at, at, 0), 0.000001F);
		same(edge.compute(813.5F, -3, 0), wide.compute(813.5F, -3, 0));
	}

	@Test
	void theApronAndTheCentredOutlineSeeDifferentCoordinateScales() throws ReflectiveOperationException {
		var volcano = TestContexts.preset().terrain().volcano;
		volcano.horizontalScale = 0.1F;
		var cone = VolcanoPopulator.class.getDeclaredField("cone");
		var centred = VolcanoPopulator.class.getDeclaredField("centred");
		var outline = centred.getType().getDeclaredField("outline");
		cone.setAccessible(true);
		centred.setAccessible(true);
		outline.setAccessible(true);
		for (int period : new int[] {10, 1}) {
			var region = new RegionConfig(0, period, Noises.simplex(1, 400, 1), Noises.simplex(2, 400, 1), 200);
			var placement = new VolcanoPopulator.Placement(new RegionModule(region), 0.01F, 384);
			var populator = VolcanoPopulator.make(new Seed(0), region, new Levels(256, 63), volcano, placement, false, 9);
			var apron = (Noise) cone.get(populator);
			assertTrue(hasWideLeaf(apron, Worley.class));
			assertTrue(hasWideLeaf(apron, WorleyEdge.class));
			var domain = (Domain) outline.get(centred.get(populator));
			assertEquals(period == 1, hasWideLeaf(CensusDomain.mappedX(domain)));
			assertEquals(period == 1, hasWideLeaf(CensusDomain.mappedZ(domain)));
		}
	}

	@Test
	void onlyTheHashWrapsForWhiteNoiseAndCellLookups() {
		Noise white = Noises.white(7, 1);
		assertSame(white, NoiseGraph.bind(white, 9, 1));
		same(white.compute(512, -2.75F, 0), NoiseGraph.bind(white, 9, 200).compute(-0x1p32F + 512, -2.75F, 0));
		var inner = Noises.white(7, 2);
		var cells = Noises.worley(0, 1, CellFunction.NOISE_LOOKUP, DistanceFunction.EUCLIDEAN, inner);
		float at = 2_500_000_000F;
		same(inner.compute(at, at, 0), NoiseGraph.bind(cells, 9, 100).compute(at, at, 0));
	}

	@Test
	void theSmallestGlobalScaleReachesIslandOutlinesAndTheGroundUnderCones() throws ReflectiveOperationException {
		var preset = TestContexts.preset();
		var islands = preset.island();
		islands.generationMode = IslandGenerationMode.ENHANCED;
		islands.islandSize = 50;
		islands.islandHorizontalScale = 3;
		var volcano = preset.terrain().volcano;
		volcano.horizontalScale = 0.1F;
		var region = new RegionConfig(0, 125, Noises.simplex(1, 400, 1), Noises.simplex(2, 400, 1), 200);
		var levels = new Levels(256, 63);
		var cone = VolcanoPopulator.class.getDeclaredField("cone");
		cone.setAccessible(true);
		for (int rules : new int[] {8, 9}) {
			for (float global : new float[] {1.0F, 0.01F}) {
				var archipelago = new ArchipelagoPopulator(islands, levels, preset.world().controlPoints, 0,
					true, true, false, global, rules);
				var placement = new VolcanoPopulator.Placement(new RegionModule(region), global, 384);
				var populator = VolcanoPopulator.make(new Seed(0), region, levels, volcano, placement, false, rules);
				boolean wide = rules == 9 && global == 0.01F;
				assertEquals(wide, hasWideLeaf(archipelago.censusSize()));
				assertEquals(wide, hasWideLeaf((Noise) cone.get(populator)));
			}
		}
	}

	@Test
	void standaloneTerrainKeysKeepTheirEncodedSources() {
		var before = TestContexts.noise(TestContexts.withRules(TestContexts.preset(), 8));
		var after = TestContexts.noise(TestContexts.withRules(TestContexts.preset(), 9));
		for (var key : java.util.List.of(PresetTerrainNoise.EROSION, PresetTerrainNoise.RIDGES)) {
			var raw = before.getOrThrow(key).value();
			var bound = after.getOrThrow(key).value();
			assertTrue(hasWideLeaf(bound));
			assertTrue(Float.isFinite(bound.compute(30_000_000, 0, 0)));
			assertEquals(Noise.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, raw).getOrThrow(),
				Noise.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, bound).getOrThrow());
		}
	}

	private static boolean hasWideLeaf(Noise noise) {
		return hasWideLeaf(noise, Noise.class);
	}

	private static boolean hasWideLeaf(Noise noise, Class<? extends Noise> type) {
		boolean[] found = {false};
		noise.mapAll(node -> {
			if (node instanceof WideLattice wide && type.isInstance(wide.source())) found[0] = true;
			return node;
		});
		return found[0];
	}

	@Test
	void cubicBiomeEdgeKeepsTheOldClimateOffsetUntilRulesNine() {
		var leaf = new Cubic(1, 3, 10, 1);
		for (int version = 0; version <= 8; version++) {
			Noise old = NoiseGraph.bind(leaf, version, 1);
			assertSame(leaf, old);
			same(1, old.compute(22_000_000, 0, 0));
		}
		Noise wide = NoiseGraph.bind(leaf, 9, 1);
		assertInstanceOf(WideLattice.class, wide);
		assertEquals(0.37493F, wide.compute(22_000_000, 0, 0), 0.00001F);
	}

	@Test
	void theLastBiomeOctaveSurvivesAnOverflowOfTheSkewedSum() {
		for (var type : new EdgeType[] {EdgeType.SIMPLEX, EdgeType.SIMPLEX2, EdgeType.SIMPLEX_RIDGE}) {
			Noise edge = new BiomeNoise(type, 1, 4, 5.5F, 10, 1).build(0);
			assertSame(edge, NoiseGraph.bind(edge, 8, 1));
			float value = NoiseGraph.bind(edge, 9, 1).compute(650_000, 650_000, 0);
			assertTrue(Float.isFinite(value));
			assertNotEquals(edge.compute(650_000, 650_000, 0), value);
		}

		// On the diagonal only the nearest corner contributes here, at (index, index) / sqrt(3).
		int index = 1_125_833_025;
		float x = 650_000_000, dx = (float) (x - index / Math.sqrt(3.0));
		float t = 0.5F - dx * dx - dx * dx;
		t *= t;
		float expected = Simplex.SCALE * t * t * NoiseUtil.gradCoord2D_24(3, index, index, dx, dx);
		assertEquals(0.0F, Simplex.sample(x, x, 3));
		assertEquals(expected, WideLattice.simplex(x, x, 3, Simplex.SCALE), 0.00001F);
	}

	@Test
	void skewAloneCanRequireAWideSumAndOnlyTheHashWraps() {
		var curve = Interpolation.CURVE3;
		for (Noise leaf : new Noise[] {new Simplex(0.022F, 4, 10, 1, curve), new Simplex2(0.022F, 4, 10, 1, curve),
				new SimplexRidge(0.022F, 4, 10, 1, curve)}) {
			assertSame(leaf, NoiseGraph.bind(leaf, 8, 1));
			assertSame(leaf, NoiseGraph.bind(leaf, 9, 0.9F));
			Noise wide = NoiseGraph.bind(leaf, 9, 1);
			assertInstanceOf(WideLattice.class, wide);
			same(leaf.compute(-3.75F, 0.125F, 12), wide.compute(-3.75F, 0.125F, 12));
		}
		// Opposite translations leave the skew unchanged and move each index by a hash period.
		assertEquals(Simplex.sample(0, 256, 7), WideLattice.simplex(0x1p32F, -0x1p32F + 256, 7, Simplex.SCALE), 0.0002F);
	}

	@Test
	void theScaleAndTheReachOfTheWarpCountBeforeChoosingALattice() {
		var leaf = new Cubic(1, 2, 71, 1);
		assertSame(leaf, NoiseGraph.bind(leaf, 9, 1));
		assertInstanceOf(WideLattice.class, NoiseGraph.bind(leaf, 9, 2));
		var scaled = (Frequency) NoiseGraph.bind(Noises.frequency(leaf, 2), 9, 1);
		assertInstanceOf(WideLattice.class, scaled.input());
		Noise graph = Noises.warpPerlin(leaf, 0, 20, 1, 1_000_000);
		assertSame(graph, NoiseGraph.bind(graph, 8, 1));
		assertInstanceOf(WideLattice.class, ((Warp) NoiseGraph.bind(graph, 9, 1)).input());
	}

	@Test
	void wideLeavesKeepTheirInRangeBitsAndOrdinaryRecipesKeepTheirClasses() {
		var curve = Interpolation.CURVE3;
		for (Noise leaf : new Noise[] {new Cubic(1, 3, 10, 1), new Perlin(7, 1, 3, 10, 0.5F, curve),
				new Perlin2(7, 1, 3, 10, 0.5F, curve), new PerlinRidge(1, 3, 10, 0.5F, curve),
				new Billow(1, 3, 10, 0.5F, curve)}) {
			assertSame(leaf, NoiseGraph.bind(leaf, 8, 1));
			assertSame(leaf, NoiseGraph.bind(leaf, 9, 0.5F));
			Noise wide = NoiseGraph.bind(leaf, 9, 1);
			assertInstanceOf(WideLattice.class, wide);
			same(leaf.compute(-3.75F, 0.125F, 12), wide.compute(-3.75F, 0.125F, 12));
		}
	}

	@Test
	void inRangeAxesKeepTheirFloorAndRawDisplacement() {
		for (float x : new float[] {-0.0F, -3, -3.25F, 0.125F, Math.nextUp(-0x1p31F), Math.nextDown(0x1p31F)}) {
			int index = NoiseUtil.floor(x);
			assertEquals(index, LatticeAxis.index(x));
			same(x - index, LatticeAxis.offset(x, index));
		}
	}

	@Test
	void aLargeAxisKeepsTheLowHashBitsAndTheOtherAxisKeepsItsFraction() {
		assertEquals(Integer.MIN_VALUE, LatticeAxis.index(-0x1p31F));
		assertEquals(Integer.MIN_VALUE, LatticeAxis.index(0x1p31F));
		assertEquals(Integer.MAX_VALUE - 255, LatticeAxis.index(Math.nextDown(-0x1p31F)));
		assertEquals(0.0F, LatticeAxis.offset(-0x1p31F, Integer.MIN_VALUE));
		check(0x1p32F + 512, 512, -2.375F);
		check(-0x1p32F + 256, 256, -3);
		check(Float.MAX_VALUE, 0, 0.75F);
	}

	private static void check(float large, float reduced, float other) {
		Interpolation curve = Interpolation.CURVE3;
		same(Perlin.sample(reduced, other, 7, curve), WideLattice.sample(large, other, 7, curve, false));
		same(Perlin2.sample(other, reduced, 7, curve), WideLattice.sample(other, large, 7, curve, true));
		same(Cubic.sample(reduced, other, 7), WideLattice.cubic(large, other, 7));
	}

	private static void same(float expected, float actual) {
		assertTrue(Float.isFinite(actual));
		assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual));
	}
}
