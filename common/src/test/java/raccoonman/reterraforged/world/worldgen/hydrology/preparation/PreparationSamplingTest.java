package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.InputRules;

class PreparationSamplingTest {

	private static final int SEED = 0;
	private static final float SEA_LEVEL = 62.0F;
	private static final HydrologyBounds OWNER_BOUNDS = new HydrologyBounds(-19183, 2331, 23231, 39167);
	// A bounded cut over the default preset's small island; enough rows for four driver bands.
	private static final PreparationLattice REAL_CUT = new PreparationLattice(-4224, 22656, 16, 97, 97, false);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void plansOwnerLatticeAtExactBinaryBudgets() {
		FluvialQuality[] qualities = {FluvialQuality.DRAFT, FluvialQuality.FAST, FluvialQuality.BALANCED, FluvialQuality.DETAILED};
		int[] budgets = {3_145_728, 6_291_456, 12_582_912, 25_165_824};
		int[] chosenSpacings = {24, 16, 12, 8};
		for (int i = 0; i < qualities.length; i++) {
			assertEquals(budgets[i], qualities[i].nodeBudget(), qualities[i].name());
			assertEquals(chosenSpacings[i], PreparationLattice.plan(OWNER_BOUNDS, 0, 0, budgets[i]).spacing(), qualities[i].name());
		}
		assertEquals(24, PreparationLattice.plan(OWNER_BOUNDS, 0, 0, 6_000_000).spacing());
		assertEquals(12, PreparationLattice.plan(OWNER_BOUNDS, 0, 0, 24_000_000).spacing());

		int[][] thresholds = {
			{8, 5305, 4609, 24_450_745}, {12, 3537, 3073, 10_869_201}, {16, 2653, 2305, 6_115_165},
			{24, 1769, 1537, 2_718_953}, {32, 1327, 1153, 1_530_031}
		};
		for (int i = 0; i < thresholds.length; i++) {
			int[] threshold = thresholds[i];
			var exact = PreparationLattice.plan(OWNER_BOUNDS, 0, 0, threshold[3]);
			assertEquals(new PreparationLattice(-19200, 2304, threshold[0], threshold[1], threshold[2], true), exact);
			assertEquals(threshold[3], exact.nodes());
			assertEquals(23232, exact.maxX());
			assertEquals(39168, exact.maxZ());
			var oneBelow = PreparationLattice.plan(OWNER_BOUNDS, 0, 0, threshold[3] - 1);
			if (i + 1 < thresholds.length) {
				assertTrue(oneBelow.enclosed());
				assertEquals(thresholds[i + 1][0], oneBelow.spacing());
			} else {
				assertFalse(oneBelow.enclosed());
				assertEquals(PreparationLattice.plan(null, 0, 0, threshold[3] - 1), oneBelow);
			}
		}
	}

	@Test
	void cutLatticeUsesLargestAlignedSquareWithinBudget() {
		FluvialQuality[] qualities = {FluvialQuality.DRAFT, FluvialQuality.FAST, FluvialQuality.BALANCED, FluvialQuality.DETAILED};
		int[] sides = {28_224, 39_936, 56_640, 80_064};
		int anchorX = -725;
		int anchorZ = 1023;
		for (int i = 0; i < qualities.length; i++) {
			int budget = qualities[i].nodeBudget();
			var cut = PreparationLattice.plan(null, anchorX, anchorZ, budget);
			assertFalse(cut.enclosed());
			assertEquals(16, cut.spacing());
			assertEquals(sides[i], cut.maxX() - cut.originX());
			assertEquals(sides[i], cut.maxZ() - cut.originZ());
			assertEquals(0, Math.floorMod(cut.originX(), 192));
			assertEquals(0, Math.floorMod(cut.originZ(), 192));
			assertTrue(Math.abs(cut.originX() + sides[i] / 2 - anchorX) <= 96);
			assertTrue(Math.abs(cut.originZ() + sides[i] / 2 - anchorZ) <= 96);
			assertTrue(cut.nodes() <= budget);
			assertTrue((long) (cut.width() + 12) * (cut.height() + 12) > budget);
		}
	}

	@Test
	void kindAndOwnershipMatchFrozenRulesOnTheSameRawFields() throws FluvialPreparationRefusedException {
		var lattice = new PreparationLattice(-192, -384, 16, 25, 25, true);
		float[] base = new float[lattice.nodes()];
		Arrays.fill(base, SEA_LEVEL);
		byte[] candidates = new byte[lattice.nodes()];
		byte[] connected = new byte[lattice.nodes()];
		long[] maps = new long[lattice.nodes()];
		int[] island = {index(lattice, 3, 3), index(lattice, 4, 4), index(lattice, 5, 5), index(lattice, 6, 5)};
		long[] keys = {pack(11, -7), pack(-8, -19), pack(11, -7), pack(11, 2)};
		for (int i = 0; i < island.length; i++) {
			int node = island[i];
			base[node] = 90.0F;
			candidates[node] = NodeKindBuilder.CANDIDATE;
			connected[node] = 1;
			maps[node] = keys[i];
		}
		int foreignLand = index(lattice, 9, 5);
		base[foreignLand] = 78.0F;
		candidates[foreignLand] = NodeKindBuilder.CANDIDATE;
		maps[foreignLand] = pack(-100, 2);
		// Above sea by one float step, but not even a land candidate.
		int highNonCandidate = index(lattice, 6, 4);
		base[highNonCandidate] = Math.nextUp(SEA_LEVEL);

		int previousLand = island[3];
		int previousOcean = index(lattice, 7, 6);
		Set<Long> alreadyOwned = Set.of(blockKey(lattice, previousLand), blockKey(lattice, previousOcean));
		long[] coarseLand = {pack(-9, -21)};
		var result = NodeKindBuilder.build(lattice, base, candidates, maps, coarseLand, 16, 0, 0, SEA_LEVEL,
			() -> false, alreadyOwned::contains);

		byte[] kinds = InputRules.nodeKinds(base, connected, SEA_LEVEL);
		assertArrayEquals(kinds, result.nodeKind());
		assertEquals(8, InputRules.OWN_RING);
		byte[] owned = InputRules.ownership(kinds, lattice.width(), lattice.height(), 6);
		assertEquals(1, owned[previousLand]);
		assertEquals(1, owned[previousOcean]);
		owned[previousLand] = 0;
		owned[previousOcean] = 0;
		assertArrayEquals(owned, result.owned());
		assertEquals(HydrologyInput.LAND, result.nodeKind()[previousLand]);
		assertEquals(HydrologyInput.OUTSIDE, result.nodeKind()[foreignLand]);
		assertEquals(0, result.owned()[foreignLand]);
		assertEquals(HydrologyInput.OUTSIDE, result.nodeKind()[highNonCandidate]);
		assertEquals(HydrologyInput.OCEAN, result.nodeKind()[index(lattice, 12, 5)]);
		assertEquals(1, result.owned()[index(lattice, 12, 5)], "the sixth ocean node is owned at spacing 16");
		assertEquals(0, result.owned()[index(lattice, 13, 5)], "the seventh ocean node is not owned");
		assertEquals(island.length, result.landNodes());
		assertArrayEquals(new long[] {pack(-8, -19), pack(11, 2), pack(11, -7)}, result.riverContinents());
	}

	@Test
	void rejectsConnectedLandOnEnclosedBorderButAllowsItOnCut() throws FluvialPreparationRefusedException {
		var enclosed = new PreparationLattice(0, 0, 16, 13, 13, true);
		var cut = new PreparationLattice(0, 0, 16, 13, 13, false);
		float[] base = new float[enclosed.nodes()];
		byte[] candidates = new byte[enclosed.nodes()];
		long[] maps = new long[enclosed.nodes()];
		int interior = index(enclosed, 1, 5);
		int border = index(enclosed, 0, 4);
		base[border] = base[interior] = 90.0F;
		candidates[border] = candidates[interior] = NodeKindBuilder.CANDIDATE;

		var failure = assertThrows(FluvialPreparationRefusedException.class, () -> NodeKindBuilder.build(enclosed, base, candidates.clone(), maps,
			new long[] {pack(1, 5)}, 16, 16, 80, SEA_LEVEL, () -> false, key -> false));
		assertEquals(FluvialPreparationRefusedException.Kind.ISLAND_NOT_ENCLOSED, failure.kind());
		assertEquals(new FluvialPreparationRefusedException.Border(0, 64), failure.border());
		assertEquals("Enclosed REALISTIC island has LAND on the lattice border at 0, 64", failure.getMessage());
		var result = NodeKindBuilder.build(cut, base, candidates, maps, new long[0], 16, 16, 80, SEA_LEVEL, () -> false, key -> false);
		assertEquals(2, result.landNodes());
		assertEquals(HydrologyInput.LAND, result.nodeKind()[border]);
	}

	@Test
	void unitsUseExactTerrainScalerAndFloatingSeaLevel() throws FluvialPreparationRefusedException {
		int[][] cases = {{192, 63, 192}, {256, 63, 256}, {384, 63, 256}, {1024, 63, 256}, {193, 54, 193}};
		var lattice = new PreparationLattice(-3456, 23232, 16, 13, 13, false);
		for (int[] heights : cases) {
			int configuredHeight = heights[0];
			int configuredSea = heights[1];
			int expectedUnits = heights[2];
			GeneratorContext context = context(configuredHeight, configuredSea);
			try {
				assertNull(context.fluvialOverlay());
				var sampled = sample(context, lattice, index(lattice, 6, 6), 1);
				assertEquals(expectedUnits, sampled.unitsPerNormalized(), "world height " + configuredHeight);
				float expectedSea = ((configuredSea - 1) / (float) expectedUnits) * expectedUnits;
				if (configuredHeight == 193) assertNotEquals((float) configuredSea - 1, expectedSea, "the fixture must expose float rounding");
				assertBits(expectedSea, sampled.seaLevel(), "sea level, world height " + configuredHeight);
				Heightmap heightmap = context.generator.getHeightmap();
				Cell cell = new Cell();
				for (int n = 0; n < lattice.nodes(); n++) {
					int x = lattice.blockX(n % lattice.width());
					int z = lattice.blockZ(n / lattice.width());
					heightmap.applyTerrain(cell.reset(), x, z);
					assertBits(cell.height * expectedUnits, sampled.baseElevation()[n], "z0 at " + x + ", " + z + ", world height " + configuredHeight);
				}
			} finally {
				context.close();
			}
		}
	}

	@Test
	void samplingMapsAreBitIdenticalWithOneAndFourWorkers() throws FluvialPreparationRefusedException {
		GeneratorContext context = context(384, 63);
		try {
			int anchor = landAnchor(context, REAL_CUT);
			var one = sample(context, REAL_CUT, anchor, 1);
			var four = sample(context, REAL_CUT, anchor, 4);
			assertTrue(one.landNodes() > 0 && one.landNodes() < REAL_CUT.nodes());
			assertArrayEquals(one.baseElevation(), four.baseElevation(), "base elevation");
			assertArrayEquals(one.nodeKind(), four.nodeKind(), "node kinds");
			assertArrayEquals(one.owned(), four.owned(), "ownership");
			assertArrayEquals(one.erodibility(), four.erodibility(), "erodibility");
			assertArrayEquals(one.rain(), four.rain(), "rain");
			assertArrayEquals(one.riverContinents(), four.riverContinents(), "river continents");
			assertEquals(one.landNodes(), four.landNodes());
			assertEquals(one.unitsPerNormalized(), four.unitsPerNormalized());
			assertBits(one.seaLevel(), four.seaLevel(), "sea level");
		} finally {
			context.close();
		}
	}

	@Test
	void driversMatchDirectNoRiverSamplesAndContinentsMatchRealLand() throws FluvialPreparationRefusedException {
		GeneratorContext context = context(384, 63);
		try {
			var lattice = REAL_CUT;
			var sampled = sample(context, lattice, landAnchor(context, lattice), 4);
			Heightmap heightmap = context.generator.getHeightmap();
			var riverless = FluvialDriverSampler.heightmap(rejectRiverLookups(heightmap));
			var driver = new FluvialDriverSampler.Sample();
			Cell cell = new Cell();
			TreeSet<Long> continents = new TreeSet<>();
			int landNodes = 0;
			int driverWidth = (lattice.maxX() - lattice.originX()) / 64 + 1;
			int driverHeight = (lattice.maxZ() - lattice.originZ()) / 64 + 1;
			float[] erodibility = new float[driverWidth * driverHeight];
			float[] rain = new float[erodibility.length];
			for (int j = 0; j < driverHeight; j++) {
				for (int i = 0; i < driverWidth; i++) {
					int x = lattice.originX() + i * 64;
					int z = lattice.originZ() + j * 64;
					heightmap.applyTerrain(cell.reset(), x, z);
					VolcanoPopulator.modifyVolcanoType(cell, context.levels);
					int terrainClass = cell.terrain.getId();
					heightmap.applyClimate(cell, x, z, true);
					riverless.sample(x, z, driver);
					assertEquals(terrainClass, driver.terrainClass());
					assertBits(cell.moisture, driver.moisture(), "direct moisture");
					assertBits(cell.temperature, driver.temperature(), "direct temperature");
					erodibility[j * driverWidth + i] = Drivers.erodibility(terrainClass);
					rain[j * driverWidth + i] = Drivers.rain(cell.moisture, Drivers.MOISTURE_LOW, Drivers.MOISTURE_HIGH);
				}
			}
			for (int n = 0; n < lattice.nodes(); n++) {
				int x = lattice.blockX(n % lattice.width());
				int z = lattice.blockZ(n / lattice.width());
				int i = Math.round((x - lattice.originX()) / 64.0F);
				int j = Math.round((z - lattice.originZ()) / 64.0F);
				assertBits(erodibility[j * driverWidth + i], sampled.erodibility()[n], "erodibility at " + x + ", " + z);
				assertBits(rain[j * driverWidth + i], sampled.rain()[n], "rain at " + x + ", " + z);
				if (sampled.nodeKind()[n] == HydrologyInput.LAND) {
					heightmap.applyTerrain(cell.reset(), x, z);
					continents.add(pack(cell.continentX, cell.continentZ));
					landNodes++;
				}
			}
			assertFalse(continents.isEmpty());
			assertEquals(landNodes, sampled.landNodes());
			assertArrayEquals(continents.stream().mapToLong(Long::longValue).toArray(), sampled.riverContinents());
		} finally {
			context.close();
		}
	}

	private static GeneratorContext context(int worldHeight, int seaLevel) {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().properties.worldHeight = worldHeight;
		preset.world().properties.seaLevel = seaLevel;
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, 1,
			TestContexts.BATCH_COUNT, null);
	}

	private static LatticeSampler.Sampled sample(GeneratorContext context, PreparationLattice lattice, int anchor, int workers)
		throws FluvialPreparationRefusedException {
		try (var scheduler = HydrologyScheduler.production(workers)) {
			return LatticeSampler.sample(context, lattice, new long[0], 16, lattice.blockX(anchor % lattice.width()),
				lattice.blockZ(anchor / lattice.width()), scheduler, () -> false, progress -> {}, key -> false);
		}
	}

	@Test
	void samplingProgressAdvancesBetweenRowsDuringSlowTerrainSampling() throws Exception {
		PreparationLattice lattice = new PreparationLattice(-256, -256, 16, 33, 33, false);
		var context = context(384, 63);
		try {
			int anchor = lattice.width() * (lattice.height() / 2) + lattice.width() / 2;
			var progress = new java.util.concurrent.CopyOnWriteArrayList<Double>();
			try (var scheduler = HydrologyScheduler.production(1)) {
				LatticeSampler.sample(context, lattice, new long[0], 16, lattice.blockX(anchor % lattice.width()),
					lattice.blockZ(anchor / lattice.width()), scheduler, () -> false, progress::add, key -> false);
			}
			assertTrue(progress.size() >= lattice.height(), "slow runs need regular row-level progress events");
			assertTrue(progress.get(1) > progress.get(0));
			assertEquals(1.0D, progress.getLast());
		} finally {
			context.close();
		}
	}

	private static int landAnchor(GeneratorContext context, PreparationLattice lattice) {
		Heightmap heightmap = context.generator.getHeightmap();
		Cell cell = new Cell();
		for (int j = 1; j < lattice.height() - 1; j++) {
			for (int i = 1; i < lattice.width() - 1; i++) {
				heightmap.applyTerrain(cell.reset(), lattice.blockX(i), lattice.blockZ(j));
				if (cell.continentEdge > heightmap.controlPoints().shallowOcean && cell.height > context.levels.water) {
					return index(lattice, i, j);
				}
			}
		}
		throw new AssertionError("No above-sea land in the real sampling fixture");
	}

	private static Heightmap rejectRiverLookups(Heightmap original) {
		Continent guarded = new Continent() {
			@Override
			public void apply(Cell cell, float x, float z) {
				original.continent().apply(cell, x, z);
			}

			@Override
			public float getEdgeValue(float x, float z) {
				return original.continent().getEdgeValue(x, z);
			}

			@Override
			public long getNearestCenter(float x, float z) {
				return original.continent().getNearestCenter(x, z);
			}

			@Override
			public Rivermap getRivermap(int x, int z) {
				throw new AssertionError("Driver sampling must not touch legacy river maps");
			}
		};
		return new Heightmap(original.terrain(), original.region(), guarded, original.climate(), original.levels(),
			original.controlPoints(), original.terrainFrequency(), original.beachNoise(), original.fakeWaterBiomeResolver());
	}

	private static int index(PreparationLattice lattice, int x, int z) {
		return z * lattice.width() + x;
	}

	private static long blockKey(PreparationLattice lattice, int n) {
		return pack(lattice.blockX(n % lattice.width()), lattice.blockZ(n / lattice.width()));
	}

	private static long pack(int x, int z) {
		return ((long) x << 32) | (z & 0xffff_ffffL);
	}

	private static void assertBits(float expected, float actual, String message) {
		assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual), message);
	}
}
