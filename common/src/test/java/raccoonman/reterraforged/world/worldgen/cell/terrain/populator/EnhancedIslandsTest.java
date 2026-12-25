package raccoonman.reterraforged.world.worldgen.cell.terrain.populator;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.IslandBlender;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.gen.GenWarp;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.river.Network;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/** What the ENHANCED archipelago adds, each against LEGACY on the same preset. */
class EnhancedIslandsTest {
	static final int SPACING = 192;
	static final int SIZE = 128;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void filteredShoreTracksFinalWaterlineAndProtectsInlandWater() {
		var points = Presets.makeRTFDefault().world().controlPoints;
		var levels = new Levels(256, 63);
		var cell = new Cell();
		for (Terrain terrain : List.of(TerrainType.ISLAND_BEACH, TerrainType.ISLAND, TerrainType.ISLAND_MOUNTAINS, TerrainType.MUSHROOM_FIELDS)) {
			cell.terrain = terrain;
			cell.height = levels.water;
			cell.continentEdge = points.inland;
			IslandGenerationPolicy.classifyShore(cell, levels, points);
			assertEquals(TerrainType.SHALLOW_OCEAN, cell.terrain);
			assertEquals(points.shallowOcean, cell.continentEdge);
			cell.height = Math.nextUp(levels.water);
			IslandGenerationPolicy.classifyShore(cell, levels, points);
			assertEquals(TerrainType.ISLAND_BEACH, cell.terrain);
			assertEquals(points.beach, cell.continentEdge);
		}
		for (Terrain protectedTerrain : List.of(TerrainType.RIVER, TerrainType.LAKE, TerrainType.WETLAND, TerrainType.FLATS)) {
			cell.terrain = protectedTerrain;
			cell.height = levels.water(-3);
			IslandGenerationPolicy.classifyShore(cell, levels, points);
			assertEquals(protectedTerrain, cell.terrain);
		}
	}

	@Test
	void macroCoverageParticipatesInBothRealisticFingerprints() {
		var original = preset(IslandGenerationMode.ENHANCED, island -> {});
		var reduced = original.copy();
		reduced.island().macroDensityPercentage = 0.4F;
		assertNotEquals(IslandDomainFingerprint.from(original), IslandDomainFingerprint.from(reduced));
		assertNotEquals(FluvialInputFingerprint.from(original), FluvialInputFingerprint.from(reduced));
	}

	@Test
	void macroCoverageReducesEnhancedIslandsAndShelfStaysSubmerged() {
		var preset = preset(IslandGenerationMode.ENHANCED, island -> island.islandDensity = 1.0F);
		var levels = new Levels(256, 63);
		var points = preset.world().controlPoints;
		int[] counts = new int[3];
		for (int i = 0; i < counts.length; ++i) {
			preset.island().macroDensityPercentage = i / 2.0F;
			var islands = new ArchipelagoPopulator(preset.island(), levels, points, 42, true);
			Cell cell = new Cell();
			for (int z = -20000; z < 20000; z += 400) {
				for (int x = -20000; x < 20000; x += 400) {
					cell.reset().height = levels.water(-30);
					cell.terrain = TerrainType.DEEP_OCEAN;
					islands.apply(cell, x, z);
					if (IslandGenerationPolicy.isIslandTerrain(cell.terrain)) counts[i]++;
					assertEquals(cell.height > levels.water, IslandGenerationPolicy.isIslandTerrain(cell.terrain));
				}
			}
		}
		assertEquals(0, counts[0]);
		assertTrue(counts[1] > 0 && counts[1] < counts[2]);
	}

	@Test
	void theSameSeedGivesTheSameCellsTwice() {
		Preset preset = preset(IslandGenerationMode.ENHANCED, island -> island.mushroomIslandChance = 0.3F);
		long[] first = sample(preset, 7);
		long[] second = sample(preset.copy(), 7);
		assertArrayEquals(first, second);
		// Terrain noise still derives the same low 32 bits inside GeneratorContext; the context also carries the full world seed.
		GeneratorContext world = GeneratorContext.makeCached(preset.copy(), TestContexts.noise(preset), 7, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
		try {
			assertArrayEquals(first, sample(world.generator.getHeightmap()));
		} finally {
			world.close();
		}
	}

	@Test
	void theWorldSeedPlacesEnhancedIslandsButNotLegacyOnes() {
		for (IslandGenerationMode mode : IslandGenerationMode.values()) {
			Preset preset = preset(mode, island -> {});
			boolean[] a = oceanIslands(preset, 0);
			boolean[] b = oceanIslands(preset, 123457);
			int islandsA = 0, differing = 0;
			for (int i = 0; i < a.length; i++) {
				if (a[i]) islandsA++;
				if (a[i] != b[i]) differing++;
			}
			assertTrue(islandsA > 200, mode + " places islands in the sampled ocean: " + islandsA);
			if (mode == IslandGenerationMode.LEGACY) {
				assertEquals(0, differing, "LEGACY island layout does not depend on the world seed");
			} else {
				assertTrue(differing > islandsA / 2, "ENHANCED island layout follows the world seed: " + differing + " of " + islandsA + " island cells moved");
			}
		}
	}

	@Test
	void theMushroomChanceDecidesWhichIslandsTurnIntoMushroomFields() {
		int[] none = terrainCounts(preset(IslandGenerationMode.ENHANCED, island -> island.mushroomIslandChance = 0.0F), 0);
		assertEquals(0, none[MUSHROOM], "chance 0: no mushroom islands");
		assertTrue(none[INTERIOR] > 100, "chance 0: ordinary island interiors remain: " + none[INTERIOR]);

		int[] all = terrainCounts(preset(IslandGenerationMode.ENHANCED, island -> island.mushroomIslandChance = 1.0F), 0);
		assertEquals(0, all[INTERIOR], "chance 1: every island interior is mushroom fields");
		assertTrue(all[MUSHROOM] > 100, "chance 1: mushroom fields survive the climate pass: " + all[MUSHROOM]);
		assertEquals(0, all[WRONG_CLIMATE], "mushroom fields get the mushroom climate");

		int[] some = terrainCounts(preset(IslandGenerationMode.ENHANCED, island -> island.mushroomIslandChance = 0.3F), 0);
		assertTrue(some[MUSHROOM] > 0 && some[INTERIOR] > 0, "chance 0.3 mixes both: " + some[MUSHROOM] + " / " + some[INTERIOR]);

		int[] legacy = terrainCounts(preset(IslandGenerationMode.LEGACY, island -> island.mushroomIslandChance = 1.0F), 0);
		assertEquals(0, legacy[MUSHROOM], "LEGACY ignores the mushroom chance");
		assertTrue(legacy[INTERIOR] > 100);
	}

	@Test
	void enhancedIslandReliefCanJoinDryMainlandWithoutLoweringIt() {
		Preset preset = preset(IslandGenerationMode.ENHANCED, island -> island.islandDensity = 1.0F);
		var control = preset.world().controlPoints;
		Levels levels = new Levels(1024, 63);
		ArchipelagoPopulator islands = new ArchipelagoPopulator(preset.island(), levels, control, 42);
		IslandBlender terrain = new IslandBlender((cell, x, z) -> {
			cell.height = levels.ground;
			cell.continentEdge = control.shallowOcean;
			cell.terrain = TerrainType.FLATS;
		}, islands, levels);
		Cell cell = new Cell();
		int raised = 0;
		for (int z = -512; z <= 512; z += 8) {
			for (int x = -512; x <= 512; x += 8) {
				terrain.apply(cell.reset(), x, z);
				assertTrue(cell.height >= levels.ground, "a join cannot cut into dry mainland");
				assertEquals(TerrainType.FLATS, cell.terrain, "existing dry mainland keeps its terrain");
				if (cell.height > levels.ground) raised++;
			}
		}
		assertTrue(raised > 0, "the island shoulder reaches the mainland");
	}

	@Test
	void continentRiversSkipIslandCellsOnlyInEnhanced() {
		List<Terrain> islands = List.of(TerrainType.ISLAND, TerrainType.ISLAND_BEACH, TerrainType.ISLAND_MOUNTAINS, TerrainType.MUSHROOM_FIELDS);
		List<Terrain> others = List.of(TerrainType.FLATS, TerrainType.SHALLOW_OCEAN, TerrainType.COAST, TerrainType.DEEP_OCEAN);
		Preset enhancedOff = preset(IslandGenerationMode.ENHANCED, island -> island.enableArchipelago = false);
		for (Preset preset : List.of(preset(IslandGenerationMode.LEGACY, island -> {}), preset(IslandGenerationMode.ENHANCED, island -> {}), enhancedOff)) {
			boolean skips = preset.island().enableArchipelago && preset.island().generationMode == IslandGenerationMode.ENHANCED;
			GeneratorContext context = context(preset, 0);
			try {
				Heightmap heightmap = context.generator.getHeightmap();
				for (Terrain terrain : islands) {
					assertEquals(skips ? 0 : 1, carves(heightmap, terrain), preset.island().generationMode + " archipelago=" + preset.island().enableArchipelago + " " + terrain.getName());
				}
				for (Terrain terrain : others) {
					assertEquals(1, carves(heightmap, terrain), "rivers still carve " + terrain.getName());
				}
			} finally {
				context.close();
			}
		}
	}

	@Test
	void enhancedCellsAgreeBetweenTheDirectAndTheStagedPath() {
		Preset preset = preset(IslandGenerationMode.ENHANCED, island -> island.mushroomIslandChance = 0.3F);
		GeneratorContext context = context(preset, 1);
		try {
			Heightmap heightmap = context.generator.getHeightmap();
			long center = heightmap.continent().getNearestCenter(0, 0);
			int originX = PosUtil.unpackLeft(center) - SIZE * SPACING / 2;
			int originZ = PosUtil.unpackRight(center) - SIZE * SPACING / 2;
			Cell direct = new Cell();
			Cell staged = new Cell();
			int islands = 0;
			for (int z = 0; z < SIZE; z++) {
				for (int x = 0; x < SIZE; x++) {
					int wx = originX + x * SPACING, wz = originZ + z * SPACING;
					heightmap.apply(direct.reset(), wx, wz, true);
					heightmap.applyTerrainForFilters(staged.reset(), wx, wz);
					heightmap.applyRivers(staged, wx, wz, Rivermap.get(staged, null, heightmap));
					heightmap.finishTerrain(staged, wx, wz);
					heightmap.applyClimate(staged, wx, wz, true);
					assertEquals(fingerprint(direct), fingerprint(staged), "at " + wx + "," + wz);
					if (IslandGenerationPolicy.isIslandTerrain(direct.terrain)) islands++;
				}
			}
			assertTrue(islands > 100, "the window holds islands: " + islands);
		} finally {
			context.close();
			CellSampler.clearThreadLocalCache();
		}
	}

	@Test
	void theContinentFadeReachesTheLandwardJoinAndKeepsTheOffshoreLimit() {
		IslandGenerationMode enhanced = IslandGenerationMode.ENHANCED;
		float deep = 0.337F;
		float islandCoast = 0.169F;
		float joinEnd = 0.4465F;
		float start = deep - IslandGenerationPolicy.MIN_FADE_WIDTH;
		assertEquals(1.0F, IslandGenerationPolicy.continentFade(enhanced, start, deep, islandCoast, joinEnd));
		assertEquals(0.0F, IslandGenerationPolicy.continentFade(enhanced, joinEnd, deep, islandCoast, joinEnd));
		assertEquals(0.5F, IslandGenerationPolicy.continentFade(enhanced, (start + joinEnd) / 2, deep, islandCoast, joinEnd), 1.0E-5F);
		assertTrue(IslandGenerationPolicy.continentFade(enhanced, deep, deep, islandCoast, joinEnd) > 0.0F);
		float previous = 1.0F;
		for (int i = 0; i <= 500; i++) {
			float fade = IslandGenerationPolicy.continentFade(enhanced, i * 0.001F, deep, islandCoast, joinEnd);
			assertTrue(fade <= previous && previous - fade < 0.01F, "smooth fade at " + i * 0.001F);
			previous = fade;
		}
		assertEquals(1.0F, IslandGenerationPolicy.continentFade(IslandGenerationMode.LEGACY, 0.9F, deep, islandCoast, joinEnd));
	}

	@Test
	void theOwnerCoastDoesNotGainSteepSingleBlockSteps() throws Exception {
		Preset enhanced = ownerTerrain(IslandGenerationMode.ENHANCED);
		Preset legacy = ownerTerrain(IslandGenerationMode.LEGACY);
		// D207: prior prototype failures followed by the original shelf-to-deep witnesses.
		int[][] witnesses = {
			{-1371640137, -896, 33152, 1, 0}, {42, -8488, -12335, 0, 1},
			{42, -8353, -12328, 0, 1}, {42, -2432, -9344, 1, 0},
			{42, -8353, -12327, 1, 0}, {-1371640137, -44868, -52056, 1, 0},
			{-39796458, -7435, -12360, 0, 1}
		};
		for (int[] point : witnesses) {
			GeneratorContext ctx = context(enhanced, point[0]);
			try {
				Heightmap heightmap = ctx.generator.getHeightmap();
				Cell cell = new Cell();
				float a = sampleHeight(heightmap, cell, point[1], point[2]);
				float b = sampleHeight(heightmap, cell, point[1] + point[3], point[2] + point[4]);
				assertTrue(Math.abs(a - b) <= 8.0F, witness(point[0], point[1], point[2], a, b));
			} finally {
				ctx.close();
			}
		}

		GeneratorContext oldContext = context(legacy, 42);
		GeneratorContext newContext = context(enhanced, 42);
		try {
			int x = -8488, z = -12464, size = 261;
			float[] before = elevations(oldContext.generator.getHeightmap(), x, z, size);
			Heightmap newHeightmap = newContext.generator.getHeightmap();
			float[] after = elevations(newHeightmap, x, z, size);
			float shore = newHeightmap.levels().waterY - 10;
			for (int row = 0; row < size; row++) {
				for (int col = 0; col < size; col++) {
					int i = row * size + col;
					if (col + 1 < size) assertNoNewSteepStep(before, after, i, i + 1, shore, x + col, z + row);
					if (row + 1 < size) assertNoNewSteepStep(before, after, i, i + size, shore, x + col, z + row);
				}
			}
		} finally {
			oldContext.close();
			newContext.close();
		}
	}

	private static Preset ownerTerrain(IslandGenerationMode mode) throws Exception {
		var json = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, Presets.makeRTFDefault()).getOrThrow().getAsJsonObject();
		try (var input = EnhancedIslandsTest.class.getResourceAsStream("/gates/islands-d207-terrain.json")) {
			var terrain = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
			terrain.entrySet().forEach(field -> json.add(field.getKey(), field.getValue()));
		}
		Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		preset.island().generationMode = mode;
		return preset;
	}

	private static float[] elevations(Heightmap heightmap, int x, int z, int size) {
		float[] values = new float[size * size];
		Cell cell = new Cell();
		for (int row = 0; row < size; row++) {
			for (int col = 0; col < size; col++) {
				values[row * size + col] = sampleHeight(heightmap, cell, x + col, z + row);
			}
		}
		return values;
	}

	private static float sampleHeight(Heightmap heightmap, Cell cell, int x, int z) {
		heightmap.applyTerrain(cell.reset(), x, z);
		return cell.height * heightmap.levels().worldHeight;
	}

	private static void assertNoNewSteepStep(float[] before, float[] after, int i, int j, float shore, int x, int z) {
		if (Math.max(after[i], after[j]) > shore && Math.abs(before[i] - before[j]) <= 8.0F) {
			assertTrue(Math.abs(after[i] - after[j]) <= 8.0F,
				() -> witness(42, x, z, after[i], after[j]) + ", LEGACY had " + before[i] + " and " + before[j]);
		}
	}

	private static String witness(int seed, int x, int z, float a, float b) {
		return "seed " + seed + " at " + x + "," + z + ": " + a + " to " + b;
	}

	static final int MUSHROOM = 0, INTERIOR = 1, WRONG_CLIMATE = 2;

	static Preset preset(IslandGenerationMode mode, Consumer<IslandSettings> change) {
		Preset preset = Presets.makeRTFDefault();
		preset.island().enableArchipelago = true;
		preset.island().generationMode = mode;
		change.accept(preset.island());
		return preset;
	}

	static GeneratorContext context(Preset preset, int seed) {
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
	}

	static long[] sample(Preset preset, int seed) {
		GeneratorContext context = context(preset, seed);
		try {
			return sample(context.generator.getHeightmap());
		} finally {
			context.close();
		}
	}

	static long[] sample(Heightmap heightmap) {
		long[] out = new long[SIZE * SIZE];
		Cell cell = new Cell();
		for (int z = 0; z < SIZE; z++) {
			for (int x = 0; x < SIZE; x++) {
				heightmap.apply(cell.reset(), x * SPACING - 12000, z * SPACING - 12000, true);
				out[z * SIZE + x] = fingerprint(cell);
			}
		}
		return out;
	}

	static long fingerprint(Cell cell) {
		long hash = 1469598103934665603L;
		for (float value : new float[] { cell.height, cell.continentEdge, cell.riverMask, cell.erosion, cell.weirdness, cell.temperature, cell.moisture, cell.regionMoisture, cell.biomeRegionEdge }) {
			hash = (hash ^ Float.floatToRawIntBits(value)) * 1099511628211L;
		}
		hash = (hash ^ cell.terrain.getId()) * 1099511628211L;
		return (hash ^ cell.biome.ordinal()) * 1099511628211L;
	}

	/** Island cells of the archipelago layer alone, on deep-ocean cells away from any continent. */
	static boolean[] oceanIslands(Preset preset, int seed) {
		GeneratorContext context = context(preset, seed);
		try {
			Heightmap heightmap = context.generator.getHeightmap();
			boolean[] out = new boolean[SIZE * SIZE];
			Cell cell = new Cell();
			for (int z = 0; z < SIZE; z++) {
				for (int x = 0; x < SIZE; x++) {
					cell.reset();
					cell.terrain = TerrainType.FLATS;
					cell.continentEdge = preset.world().controlPoints.deepOcean * 0.5F;
					heightmap.terrain().apply(cell, x * SPACING, z * SPACING);
					out[z * SIZE + x] = IslandGenerationPolicy.isIslandTerrain(cell.terrain);
				}
			}
			return out;
		} finally {
			context.close();
		}
	}

	static int[] terrainCounts(Preset preset, int seed) {
		GeneratorContext context = context(preset, seed);
		try {
			Heightmap heightmap = context.generator.getHeightmap();
			long center = heightmap.continent().getNearestCenter(0, 0);
			int originX = PosUtil.unpackLeft(center) - SIZE * SPACING / 2;
			int originZ = PosUtil.unpackRight(center) - SIZE * SPACING / 2;
			int[] counts = new int[3];
			Cell cell = new Cell();
			for (int z = 0; z < SIZE; z++) {
				for (int x = 0; x < SIZE; x++) {
					heightmap.apply(cell.reset(), originX + x * SPACING, originZ + z * SPACING, true);
					if (cell.terrain == TerrainType.MUSHROOM_FIELDS) {
						counts[MUSHROOM]++;
						if (cell.temperature != Temperature.LEVEL_2.mid() || cell.moisture != Humidity.LEVEL_4.mid()) counts[WRONG_CLIMATE]++;
					} else if (cell.terrain == TerrainType.ISLAND || cell.terrain == TerrainType.ISLAND_MOUNTAINS) {
						counts[INTERIOR]++;
					}
				}
			}
			return counts;
		} finally {
			context.close();
			CellSampler.clearThreadLocalCache();
		}
	}


	static int carves(Heightmap heightmap, Terrain terrain) {
		MarkingRivermap rivers = new MarkingRivermap();
		Cell cell = new Cell();
		cell.terrain = terrain;
		heightmap.applyRivers(cell, 0, 0, rivers);
		return rivers.calls;
	}

	static final class MarkingRivermap extends Rivermap {
		int calls;

		MarkingRivermap() {
			super(0, 0, new Network[0], GenWarp.EMPTY);
		}

		@Override
		public void apply(Cell cell, float x, float z) {
			this.calls++;
		}
	}
}
