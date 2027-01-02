package raccoonman.reterraforged.world.worldgen.cell.terrain.provider;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.JsonOps;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings.Terrain;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Populators;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainDetail;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

/** The scales of the Terrain page that apply from WorldRules.TERRAIN_SCALES and MIXTURE_SCALES on, each from the preset's value to the height of the land. */
class TerrainScalesTest {
	private static final int SEED = 42;
	private static final int SIDE = 96;
	private static final int STRIDE_BLOCKS = 128;
	private static final float OWN_BASE_SCALE = 1.25F;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void horizontalScaleOfHills() {
		stretches((terrain) -> terrain.hills, TerrainScalesTest::isHills);
	}

	@Test
	void horizontalScaleOfDales() {
		stretches((terrain) -> terrain.dales, TerrainScalesTest::isHills);
	}

	@Test
	void horizontalScaleOfPlateau() {
		stretches((terrain) -> terrain.plateau, (recipe) -> recipe instanceof TerrainPopulator land && land.type() == TerrainType.PLATEAU);
	}

	@Test
	void horizontalScaleOfBadlands() {
		stretches((terrain) -> terrain.badlands, (recipe) -> recipe instanceof TerrainPopulator land && land.type() == TerrainType.BADLANDS);
	}

	@Test
	void horizontalScaleOfTorridonian() {
		stretches((terrain) -> terrain.torridonian, TerrainScalesTest::isHills);
	}

	@Test
	void horizontalScaleOfVolcano() {
		stretches((terrain) -> terrain.volcano, (recipe) -> recipe instanceof VolcanoPopulator);
	}

	@Test
	void baseScaleOfVolcano() {
		Preset designed = only((terrain) -> terrain.volcano, (volcano) -> {});
		Preset raised = only((terrain) -> terrain.volcano, (volcano) -> volcano.baseScale = 1.5F);
		float ground = levels(designed).ground;
		CellPopulator before = volcano(designed);
		CellPopulator after = volcano(raised);
		eachPoint((x, z) -> assertEquals(sample(before, x, z).height + ground * 0.5F, sample(after, x, z).height, 1.0E-6F));
		assertLandMoves(designed, raised);
	}

	@Test
	void verticalScaleOfVolcano() {
		Preset designed = only((terrain) -> terrain.volcano, (volcano) -> {});
		Preset taller = only((terrain) -> terrain.volcano, (volcano) -> volcano.verticalScale = 2.0F);
		float ground = levels(designed).ground;
		CellPopulator before = volcano(designed);
		CellPopulator after = volcano(taller);
		eachPoint((x, z) -> assertEquals((sample(before, x, z).height - ground) * 2.0F, sample(after, x, z).height - ground, 1.0E-6F));
		assertLandMoves(designed, taller);
	}

	/** A mixture lies between its two landforms as each stands alone, and where only one of them shows it is that one. */
	@Test
	void baseAndVerticalScaleActInAMixtureAsInItsTwoLandforms() {
		for (float base : new float[] {0.5F, 1.5F}) {
			Preset preset = TestContexts.withRules(plateauAndTorridonian(base, 1.8F, 1.1F, 0.6F), WorldRules.MIXTURE_SCALES);
			TerrainPopulator plateau = land(preset, TerrainType.PLATEAU);
			TerrainPopulator torridonian = land(preset, TerrainType.HILLS);
			TerrainPopulator mixture = mixture(preset);
			int[] seen = new int[3];
			eachPoint((x, z) -> {
				float first = sample(plateau, x, z).height;
				float second = sample(torridonian, x, z).height;
				float height = sample(mixture, x, z).height;
				assertTrue(height > Math.min(first, second) - 1.0E-6F && height < Math.max(first, second) + 1.0E-6F,
					height + " of " + first + " and " + second + " at " + x + ", " + z);
				seen[Math.abs(height - first) < 1.0E-6F ? 0 : Math.abs(height - second) < 1.0E-6F ? 1 : 2]++;
			});
			assertTrue(seen[0] > 100 && seen[1] > 100, "base " + base + ": " + seen[0] + " plateau, " + seen[1] + " torridonian, " + seen[2] + " between");
		}
	}

	@Test
	void aMixtureKeepsItsLandToTheBitBeforeTheRuleAndAtScalesOf1() {
		Preset designed = plateauAndTorridonian(1.0F, 1.0F, 1.0F, 1.0F);
		TerrainPopulator before = mixture(designed);
		TerrainPopulator saved = mixture(plateauAndTorridonian(1.5F, 1.8F, 1.1F, 0.6F));
		TerrainPopulator atOne = mixture(TestContexts.withRules(designed, WorldRules.MIXTURE_SCALES));
		eachPoint((x, z) -> {
			int[] expected = fields(sample(before, x, z));
			assertArrayEquals(expected, fields(sample(saved, x, z)));
			assertArrayEquals(expected, fields(sample(atOne, x, z)));
		});
	}

	/** The land of whole worlds, since it is the heightmap that asks for the rule. */
	@Test
	void theMixturesOfAWorldBeforeTheRuleKeepTheirLandToTheBitWhateverBaseAndVerticalScaleSay() {
		Preset scaled = plateauAndTorridonian(0.5F, 1.8F, 1.6F, 3.0F);
		int[] designed = land(TestContexts.withRules(plateauAndTorridonian(1.0F, 1.0F, 1.0F, 1.0F), WorldRules.MIXTURE_SCALES - 1));
		int[] made = land(TestContexts.withRules(scaled, WorldRules.MIXTURE_SCALES - 1));
		int[] ruled = land(TestContexts.withRules(scaled, WorldRules.MIXTURE_SCALES));
		int mixture = TerrainType.registerComposite(TerrainType.PLATEAU, TerrainType.HILLS).getId();
		int columns = 0;
		int moved = 0;
		for (int i = 0; i < designed.length; i += 5) {
			if (designed[i + 3] != mixture) continue;
			columns++;
			assertArrayEquals(Arrays.copyOfRange(designed, i, i + 5), Arrays.copyOfRange(made, i, i + 5), "column " + i / 5);
			if (ruled[i] != designed[i]) moved++;
		}
		assertTrue(columns > 100 && moved > columns / 2, moved + " of " + columns + " columns of the mixture moved with the rule");
	}

	@Test
	void aWorldBeforeTheRuleKeepsItsLandToTheBitWhateverTheEightScalesSay() {
		Preset designed = TestContexts.preset();
		Preset saved = TestContexts.preset();
		TerrainSettings terrain = saved.terrain();
		terrain.hills.horizontalScale = 7.1F;
		terrain.dales.horizontalScale = 5.2F;
		terrain.plateau.horizontalScale = 4.5F;
		terrain.badlands.horizontalScale = 0.0F;
		terrain.torridonian.horizontalScale = 10.0F;
		terrain.volcano.baseScale = 2.0F;
		terrain.volcano.verticalScale = 9.0F;
		terrain.volcano.horizontalScale = 3.2F;
		int[] land = land(designed);
		assertArrayEquals(land, land(saved));
		assertEquals(7.1F, terrain.hills.horizontalScale, "the world's own preset keeps its values");
		// Compare the release that introduced the eight scales. Later rules also move volcanoes and island coasts.
		assertArrayEquals(land, land(TestContexts.withRules(designed, WorldRules.TERRAIN_SCALES)), "at 1.0 the rule changes nothing");
		assertLandMoves(designed.forNewWorld(), saved.forNewWorld());
	}

	@Test
	void aHorizontalScaleOf0OfSteppePlainsAndMountainsIsTheLeastOneInNewWorlds() {
		List<Function<TerrainSettings, Terrain>> landforms = List.of((terrain) -> terrain.steppe, (terrain) -> terrain.plains, (terrain) -> terrain.mountains);
		for (Function<TerrainSettings, Terrain> landform : landforms) {
			int[] land = land(horizontal(landform, 0.0F));
			for (int i = 0; i < land.length; i += 5) {
				assertTrue(Float.isFinite(Float.intBitsToFloat(land[i])));
			}
			assertArrayEquals(land(horizontal(landform, Terrain.MIN_HORIZONTAL_SCALE)), land);
			Preset old = TestContexts.preset();
			landform.apply(old.terrain()).horizontalScale = 0.0F;
			assertEquals(0.0F, landform.apply(old.landforms()).horizontalScale, "a world before the rule keeps its value");
		}
	}

	@Test
	void zeroGlobalScaleFromAFileKeepsTheArchipelagoFiniteOnTheAxis() {
		var preset = TestContexts.preset().forNewWorld();
		var codec = TerrainSettings.General.CODEC;
		var json = codec.encodeStart(JsonOps.INSTANCE, preset.terrain().general).getOrThrow().getAsJsonObject();
		json.addProperty("globalHorizontalScale", 0);
		preset.terrain().general = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
		preset.island().enableArchipelago = true;
		preset.island().generationMode = IslandGenerationMode.ENHANCED;
		var old = TestContexts.withRules(preset, WorldRules.SUB_OCTAVE_DETAIL - 1);
		var world = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, 3, 2, 2, null);
		var saved = GeneratorContext.makeUncached(old, TestContexts.noise(old), SEED, 3, 2, 2, null);
		try {
			var map = world.generator.getHeightmap();
			assertEquals(100.0F, map.terrainFrequency());
			var sea = new Cell();
			sea.continentEdge = 0.0F;
			map.terrain().apply(sea, 0.0F * map.terrainFrequency(), map.terrainFrequency());
			assertTrue(Float.isFinite(sea.height));
			assertEquals(0.0F, preset.terrain().general.globalHorizontalScale);
			assertEquals(Float.POSITIVE_INFINITY, saved.generator.getHeightmap().terrainFrequency());
		} finally {
			saved.close();
			world.close();
		}
	}

	@Test
	void detailNeedsStretchAndNewRulesButNoRiverOverlay() {
		var enabled = TestContexts.preset().forNewWorld();
		enabled.rivers().hydrologyMode = HydrologyMode.FLAT;
		assertTrue(enabled.subOctaveDetailEnabled());
		var disabled = enabled.copy();
		disabled.terrain().subOctaveDetail = false;
		assertArrayEquals(land(disabled), land(enabled));
		enabled.terrain().general.globalHorizontalScale = 4;
		disabled.terrain().general.globalHorizontalScale = 4;
		int old = WorldRules.SUB_OCTAVE_DETAIL - 1;
		assertArrayEquals(land(TestContexts.withRules(disabled, old)), land(TestContexts.withRules(enabled, old)));
		assertLandMoves(disabled, enabled);
	}

	@Test
	void theOriginalGraphAndSeedOrderSurviveARegionalVariant() {
		var settings = TestContexts.preset().terrain().mountains;
		settings.horizontalScale = 1.35F;
		var ground = Noises.frequency(Noises.perlin(15, 310, 2), 0.5F);
		var nativeSeed = new Seed(SEED);
		var neutralSeed = new Seed(SEED);
		var stretchedSeed = new Seed(SEED);
		var original = Populators.mountainProfiles(nativeSeed, ground, settings, 1, true, false, 0.65F);
		var neutral = Populators.mountainProfiles(neutralSeed, ground, settings, 1, true, false, 0.65F, TerrainDetail.of(true, 1, 1));
		assertArrayEquals(original, neutral);
		var stretched = Populators.mountainProfiles(stretchedSeed, ground, settings, 1, true, false, 0.65F, TerrainDetail.of(true, 4, 1));
		for (var recipe : stretched) assertTrue(ground == recipe.base());
		assertEquals(nativeSeed.get(), neutralSeed.get());
		assertEquals(nativeSeed.get(), stretchedSeed.get());
	}

	@Test
	void detailKeepsThePlateauCutAtTheStretchedScale() {
		var preset = horizontal(terrain -> terrain.plateau, 1.4F);
		preset.terrain().general.globalHorizontalScale = 5;
		Predicate<CellPopulator> plateau = recipe -> recipe instanceof TerrainPopulator p && p.type() == TerrainType.PLATEAU;
		var plain = recipes(preset, plateau, false).getFirst();
		var detailed = recipes(preset, plateau, true).getFirst();
		eachPoint((x, z) -> assertArrayEquals(fields(sample(plain, x, z)), fields(sample(detailed, x, z))));
	}

	@Test
	void abyssDetailStaysUnderTheExistingShelfBound() {
		float sea = 0.25F;
		int depth = 96;
		var plain = Populators.makeDeepOcean(SEED, sea, depth, -1);
		var detailed = Populators.makeDeepOcean(SEED, sea, depth, -1, TerrainDetail.of(true, 4, 1));
		float upper = Populators.deepOceanUpper(sea, depth);
		assertFalse(plain.height().equals(detailed.height()));
		eachPoint((x, z) -> assertTrue(detailed.height().compute(x, z, 0) <= upper));
	}

	/** At 2 the landform has at (2x, 2z) exactly what it has at (x, z) at 1, and 0 is read as the least scale. */
	private static void stretches(Function<TerrainSettings, Terrain> landform, Predicate<CellPopulator> kind) {
		Preset designed = horizontal(landform, 1.0F);
		Preset wide = horizontal(landform, 2.0F);
		Preset least = horizontal(landform, Terrain.MIN_HORIZONTAL_SCALE);
		Preset zero = horizontal(landform, 0.0F);
		var recipes = recipes(designed, kind);
		var stretched = recipes(wide, kind);
		var narrowest = recipes(least, kind);
		var fromZero = recipes(zero, kind);
		assertFalse(recipes.isEmpty());
		assertEquals(recipes.size(), stretched.size());
		for (int i = 0; i < recipes.size(); i++) {
			int recipe = i;
			eachPoint((x, z) -> {
				assertArrayEquals(fields(sample(recipes.get(recipe), x, z)), fields(sample(stretched.get(recipe), 2 * x, 2 * z)), "stretched at " + x + ", " + z);
				Cell narrow = sample(narrowest.get(recipe), x, z);
				assertTrue(Float.isFinite(narrow.height));
				assertArrayEquals(fields(narrow), fields(sample(fromZero.get(recipe), x, z)), "0 at " + x + ", " + z);
			});
		}
		assertLandMoves(designed, wide);
	}

	private static Preset horizontal(Function<TerrainSettings, Terrain> landform, float horizontalScale) {
		return only(landform, (settings) -> {
			settings.baseScale = OWN_BASE_SCALE;
			settings.horizontalScale = horizontalScale;
		});
	}

	/** Without the mixture of the two hills, which has their type but no base scale of its own: where it changes from one to the other follows the region size. */
	private static boolean isHills(CellPopulator recipe) {
		return recipe instanceof TerrainPopulator land && land.type() == TerrainType.HILLS && land.baseScale() == OWN_BASE_SCALE;
	}

	/** A new world whose terrain regions are all this landform. */
	private static Preset only(Function<TerrainSettings, Terrain> landform, Consumer<Terrain> change) {
		Preset preset = TestContexts.preset().forNewWorld();
		TerrainSettings terrain = preset.terrain();
		for (Terrain other : List.of(terrain.steppe, terrain.plains, terrain.hills, terrain.dales, terrain.plateau, terrain.badlands, terrain.torridonian,
			terrain.mountains, terrain.volcano)) {
			other.weight = 0.0F;
		}
		landform.apply(terrain).weight = 1.0F;
		change.accept(landform.apply(terrain));
		return preset;
	}

	private static List<CellPopulator> recipes(Preset preset, Predicate<CellPopulator> kind) {
		return recipes(preset, kind, false);
	}

	private static List<CellPopulator> recipes(Preset preset, Predicate<CellPopulator> kind, boolean detail) {
		var region = new RegionConfig(SEED, preset.terrain().general.terrainRegionSize, Noises.simplex(1, 400, 1), Noises.simplex(2, 400, 1), 200);
		return TerrainProvider.generateTerrain(new Seed(SEED), preset.landforms(), region, levels(preset), TestContexts.noise(preset),
			preset.rulesVersion() >= WorldRules.MIXTURE_SCALES, null, detail).stream().filter(kind).toList();
	}

	/** A world before the rule in which only these two mix, so that each of them and their mixture is there once. */
	private static Preset plateauAndTorridonian(float plateauBase, float plateauVertical, float torridonianBase, float torridonianVertical) {
		Preset preset = TestContexts.preset();
		TerrainSettings terrain = preset.terrain();
		for (Terrain other : List.of(terrain.steppe, terrain.plains, terrain.hills, terrain.dales, terrain.badlands)) {
			other.weight = 0.0F;
		}
		terrain.plateau.baseScale = plateauBase;
		terrain.plateau.verticalScale = plateauVertical;
		terrain.torridonian.baseScale = torridonianBase;
		terrain.torridonian.verticalScale = torridonianVertical;
		return preset;
	}

	private static TerrainPopulator land(Preset preset, raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain type) {
		return (TerrainPopulator) recipes(preset, (recipe) -> recipe instanceof TerrainPopulator land && land.type() == type).getFirst();
	}

	private static TerrainPopulator mixture(Preset preset) {
		return land(preset, TerrainType.registerComposite(TerrainType.PLATEAU, TerrainType.HILLS));
	}

	private static CellPopulator volcano(Preset preset) {
		return recipes(preset, (recipe) -> recipe instanceof VolcanoPopulator).getFirst();
	}

	private static Levels levels(Preset preset) {
		var properties = preset.world().properties;
		return new Levels(properties.terrainScaler(), properties.seaLevel);
	}

	private static Cell sample(CellPopulator recipe, float x, float z) {
		Cell cell = new Cell();
		recipe.apply(cell, x, z);
		return cell;
	}

	private static int[] fields(Cell cell) {
		return new int[] {Float.floatToRawIntBits(cell.height), Float.floatToRawIntBits(cell.erosion), Float.floatToRawIntBits(cell.weirdness)};
	}

	private static void eachPoint(PointCheck check) {
		for (int z = -2000; z <= 2000; z += 97) {
			for (int x = -2000; x <= 2000; x += 89) {
				check.at(x, z);
			}
		}
	}

	private interface PointCheck {
		void at(int x, int z);
	}

	private static void assertLandMoves(Preset first, Preset second) {
		int[] before = land(first);
		int[] after = land(second);
		int moved = 0;
		int inland = 0;
		for (int i = 0; i < before.length; i += 5) {
			if (Float.intBitsToFloat(before[i + 4]) > first.world().controlPoints.inland) {
				inland++;
				if (before[i] != after[i]) moved++;
			}
		}
		assertTrue(inland > 1000, "land in the window: " + inland);
		assertTrue(moved > inland / 2, moved + " of " + inland + " columns moved");
	}

	/** Height, erosion, weirdness, terrain and continent edge of a window of the world, column by column. */
	private static int[] land(Preset preset) {
		GeneratorContext context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, 3, 2, 2, null);
		try {
			var heightmap = context.generator.getHeightmap();
			int[] land = new int[SIDE * SIDE * 5];
			Cell cell = new Cell();
			for (int i = 0; i < SIDE * SIDE; i++) {
				heightmap.applyTerrain(cell.reset(), (i % SIDE - SIDE / 2) * STRIDE_BLOCKS, (i / SIDE - SIDE / 2) * STRIDE_BLOCKS);
				System.arraycopy(fields(cell), 0, land, i * 5, 3);
				land[i * 5 + 3] = cell.terrain.getId();
				land[i * 5 + 4] = Float.floatToRawIntBits(cell.continentEdge);
			}
			return land;
		} finally {
			context.close();
		}
	}
}
