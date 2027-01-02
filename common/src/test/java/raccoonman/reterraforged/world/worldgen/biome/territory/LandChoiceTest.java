package raccoonman.reterraforged.world.worldgen.biome.territory;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.Climate.Parameter;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeClimate;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings.ModSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

/** The game with one biome for open temperate land, a small mod with a common and a rare one, and a large mod with five common ones and a rare one. */
class LandChoiceTest {
	private static final Parameter ANY = Parameter.span(-1, 1), COAST = Parameter.span(-0.19F, -0.11F), INLAND = Parameter.span(-0.11F, 1);
	private static final Parameter DRY = Parameter.span(-1, -0.1F), WET = Parameter.span(-0.1F, 1);
	private static final Parameter PEAKS = Parameter.span(-1, -0.375F), RIDGES = Parameter.span(0.45F, 0.55F), LOWLAND = Parameter.span(0.55F, 1);
	private static final int TERRITORIES = 20_000;
	private static final float HIGH = 40, MIDDLE = 0.5F;
	/** What the three mods want of the open temperate land is cut at this height. */
	private static final double COMMON = 0.92 / 7;
	private static final Set<String> COMMON_ONES = Set.of("minecraft:plains", "small:meadow", "large:a", "large:b", "large:c", "large:d", "large:e");

	private static final LandBiomes LAND = land(List.of(
		biome("bogs:ice", 0, LandClimate.SNOW_WOODED, new LandBiome.Ground(INLAND, LOWLAND, ANY, parts(LandClimate.SNOW_WOODED, 1))),
		biome("large:a", 2, LandClimate.TEMPERATE_OPEN, 0.18),
		biome("large:b", 2, LandClimate.TEMPERATE_OPEN, 0.18),
		biome("large:c", 2, LandClimate.TEMPERATE_OPEN, 0.18),
		biome("large:d", 2, LandClimate.TEMPERATE_OPEN, 0.18),
		biome("large:e", 2, LandClimate.TEMPERATE_OPEN, 0.18),
		biome("large:rare", 2, LandClimate.TEMPERATE_OPEN, 0.03),
		biome("large:ridge", 2, LandClimate.TEMPERATE_OPEN, new LandBiome.Ground(INLAND, RIDGES, ANY, parts(LandClimate.TEMPERATE_OPEN, 0.2))),
		biome("minecraft:forest", 2, LandClimate.TEMPERATE_WOODED, 0.8),
		biome("minecraft:jungle", 3, LandClimate.WARM_WOODED, 0.8),
		biome("minecraft:mangrove_swamp", 3, LandClimate.WARM_WOODED, new LandBiome.Ground(INLAND, LOWLAND, ANY, parts(LandClimate.WARM_WOODED, 1))),
		biome("minecraft:plains", 2, LandClimate.TEMPERATE_OPEN, 0.9),
		biome("minecraft:snowy_taiga", 0, LandClimate.SNOW_WOODED, 0.8),
		biome("minecraft:swamp", 2, LandClimate.TEMPERATE_WOODED, new LandBiome.Ground(INLAND, LOWLAND, ANY, parts(LandClimate.TEMPERATE_WOODED, 1))),
		biome("small:meadow", 2, LandClimate.TEMPERATE_OPEN, 0.9),
		biome("small:peak", 2, LandClimate.TEMPERATE_OPEN, new LandBiome.Ground(INLAND, PEAKS, Parameter.span(0.4F, 1), parts(LandClimate.TEMPERATE_OPEN, 0.3))),
		biome("small:rare", 2, LandClimate.TEMPERATE_OPEN, 0.05)
	), List.of(
		biome("large:cinders", 0, LandClimate.TEMPERATE_OPEN, 0),
		biome("small:ash", 0, LandClimate.TEMPERATE_OPEN, 0)
	));

	@Test
	void aWorldKeepsItsBiomes() {
		LandChoice choice = choice(land(List.of(
			biome("cool:bell", 1.5, LandClimate.TEMPERATE_OPEN, 0.05),
			biome("cool:heath", 1.8, LandClimate.TEMPERATE_OPEN, 0.3),
			biome("cool:moor", 1.5, LandClimate.TEMPERATE_OPEN, 0.5),
			biome("mild:grass", 2, LandClimate.TEMPERATE_OPEN, 0.6),
			biome("mild:poppy", 2, LandClimate.TEMPERATE_OPEN, 0.06),
			biome("warm:bloom", 2.3, LandClimate.TEMPERATE_OPEN, 0.04),
			biome("warm:steppe", 2.4, LandClimate.TEMPERATE_OPEN, 0.5)
		), List.of()), new BiomeSettings(), 1000, 0);
		// Worked out apart from this code. If one of them changes, land that is generated later no longer fits the land beside it.
		List<String> expected = List.of("mild:grass", "cool:heath", "cool:moor", "cool:bell", "cool:heath", "cool:heath", "cool:moor", "mild:grass",
			"cool:heath", "mild:grass", "mild:grass", "mild:grass", "cool:moor", "warm:bloom", "cool:moor", "mild:grass",
			"mild:grass", "cool:moor", "warm:steppe", "cool:moor", "cool:heath", "mild:grass", "cool:moor", "warm:steppe",
			"cool:moor", "mild:grass", "warm:steppe", "mild:grass", "cool:moor", "warm:steppe", "mild:grass", "cool:heath");
		assertEquals(expected, IntStream.range(0, 32).mapToObj(i -> name(choice, open(), (i + 0.5F) / 32, (i * 5 % 32 + 0.25F) / 32, Formation.NONE,
			(i * 3 % BiomeDraw.STEPS + 0.5F) / BiomeDraw.STEPS)).toList());
	}

	@Test
	void theOrderAndTheThreadsDoNotMatter() {
		int count = 1 << 16;
		IntFunction<Climate.TargetPoint> points = i -> Climate.target((i & 7) / 4.0F - 0.9F, (i >> 3 & 7) / 4.0F - 0.9F, (i >> 6 & 7) / 4.0F - 0.7F, (i >> 9 & 7) / 4.0F - 0.9F, 0,
			(i >> 12 & 15) / 8.0F - 0.95F);
		LandChoice one = choice(new BiomeSettings()), other = choice(new BiomeSettings());
		String[] expected = new String[count], found = new String[count];
		for (int i = 0; i < count; i++) {
			expected[i] = name(one, points.apply(i), i % 300 / 300.0F, i % 70 / 70.0F, Formation.NONE, i % 97 / 97.0F);
		}
		// The factor is odd: each place is met once, and neighbours at different times.
		IntStream.range(0, count).parallel().map(i -> i * 7_919 & count - 1)
			.forEach(i -> found[i] = name(other, points.apply(i), i % 300 / 300.0F, i % 70 / 70.0F, Formation.NONE, i % 97 / 97.0F));
		assertArrayEquals(expected, found);
	}

	@Test
	void aTerritoryHasOneLeadingBiomeAndARareOneNeverLeads() {
		LandChoice choice = choice(new BiomeSettings());
		int territories = 3_000, areas = 1_000;
		Map<String, Integer> leads = new HashMap<>(), all = new HashMap<>();
		for (int territory = 0; territory < territories; territory++) {
			Map<String, Integer> found = new HashMap<>();
			for (int area = 0; area < areas; area++) {
				found.merge(name(choice, open(), territory / (float) territories, area / (float) areas, Formation.NONE, warmth(territory)), 1, Integer::sum);
			}
			assertTrue(found.size() <= 3, "biomes in one territory: " + found);
			var first = found.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow();
			assertTrue(first.getValue() >= 0.89 * areas, "the leading biome's part: " + found);
			leads.merge(first.getKey(), 1, Integer::sum);
			found.forEach((biome, count) -> all.merge(biome, count, Integer::sum));
		}
		assertEquals(COMMON_ONES, leads.keySet());
		// The other areas are as many as the two rare ones are owed. A quarter of them stays with the common ones, so that a territory has various neighbours.
		assertParts(Map.of("large:rare", 0.75 * 0.03, "small:rare", 0.75 * 0.05), all);
	}

	/** Of all that was found. */
	private static void assertParts(Map<String, Double> expected, Map<String, Integer> found) {
		double all = found.values().stream().mapToInt(Integer::intValue).sum();
		expected.forEach((biome, part) -> assertEquals(part, found.getOrDefault(biome, 0) / all, 0.012, biome));
	}

	/** One of five common biomes gets the same as the only one of another mod, so the large mod gets five times as much with its common ones. */
	@Test
	void aCommonBiomeWeighsTheSameInASmallAndInALargeMod() {
		Map<String, Integer> found = draws(choice(new BiomeSettings()), LandChoiceTest::open);
		Map<String, Double> expected = new HashMap<>();
		COMMON_ONES.forEach(biome -> expected.put(biome, 0.94 / 7));
		assertParts(expected, found);
		assertEquals(5, share(found, biome -> biome.startsWith("large:") && !biome.endsWith("rare")) / share(found, "small:meadow"::equals), 0.4);
	}

	/** Neither the number of mods nor the size of its own brings a rare biome more of a climate than it has in the world of its own mod. */
	@Test
	void aRareBiomeStaysRareInEveryClimate() {
		for (int mods : new int[] {1, 2, 12}) {
			for (LandClimate climate : LandClimate.values()) {
				double level = climate.temperatureLevel();
				LandBiomes land = land(Stream.concat(Stream.of(biome("rare:rare", level, climate, 0.02), biome("rare:common", level, climate, 0.96)),
					IntStream.range(1, mods).mapToObj(mod -> biome("mod" + mod + ":common", level, climate, 0.96))).toList(), List.of());
				Map<String, Integer> found = draws(choice(land, new BiomeSettings(), 1000, 0), () -> point(climate));
				double part = share(found, "rare:rare"::equals);
				assertTrue(part > 0.012 && part < 0.025, "a rare biome in " + climate + " beside " + (mods - 1) + " mods: " + part);
			}
		}
	}

	@Test
	void theShareOfAModCountsForEachOfItsBiomes() {
		LandChoice plain = choice(new BiomeSettings());
		var settings = new BiomeSettings();
		settings.mods.put("small", new ModSettings(true, 300, EnumSet.allOf(BiomeClimate.class)));
		LandChoice larger = choice(settings);
		Map<String, Integer> found = draws(larger, LandChoiceTest::open);
		double common = COMMON * 6 + 0.03, small = 3 * (COMMON + 0.05);
		assertEquals(small / (small + common), share(found, biome -> biome.startsWith("small:")), 0.03);
		for (int i = 0; i < TERRITORIES; i++) {
			// Of the areas with the leading biome.
			String first = name(plain, open(), i / (float) TERRITORIES, leadingArea()), second = name(larger, open(), i / (float) TERRITORIES, leadingArea());
			assertTrue(first.equals(second) || second.equals("small:meadow"), "a larger share only takes land for its own mod: " + first + ", " + second);
		}
	}

	/** Two biomes of the same belt that are equally common: over the whole belt each has its half, but the cooler one stands towards the cold. */
	@Test
	void theCoolerBiomesOfABeltStandTowardsTheCold() {
		LandChoice choice = choice(land(List.of(biome("cool:grass", 1.6, LandClimate.TEMPERATE_OPEN, 0.8), biome("warm:grass", 2.4, LandClimate.TEMPERATE_OPEN, 0.8)), List.of()),
			new BiomeSettings(), 1000, 0);
		double before = 1, all = 0;
		for (int step = 0; step < BiomeDraw.STEPS; step++) {
			float warmth = (step + 0.5F) / BiomeDraw.STEPS;
			double cool = IntStream.range(0, TERRITORIES).filter(i -> name(choice, open(), i / (float) TERRITORIES, leadingArea(), Formation.NONE, warmth).equals("cool:grass")).count()
				/ (double) TERRITORIES;
			assertTrue(cool < before, "the cooler biome's part at step " + step + ": " + cool + " after " + before);
			before = cool;
			all += cool / BiomeDraw.STEPS;
			if (step == 0) assertEquals(0.875, cool, 0.02);
		}
		assertEquals(0.5, all, 0.01);
	}

	@Test
	void rareMarshesLeaveTheRestOfEachBeltToItsValleyCompanion() {
		List<LandBiome> biomes = Stream.of(LandClimate.values()).flatMap(climate -> {
			String suffix = climate.name().toLowerCase(Locale.ROOT);
			return Stream.of(biome("all:land_" + suffix, climate.temperatureLevel(), climate, 0.95),
				biome("all:rare_" + suffix, climate.temperatureLevel(), climate, 0.02),
				biome("marsh:rare_" + suffix, climate.temperatureLevel(), climate, new LandBiome.Ground(INLAND, LOWLAND, ANY, parts(climate, 0.02))));
		}).toList();
		var choice = choice(land(biomes, List.of()), new BiomeSettings(), 1000, 0);
		for (LandClimate climate : LandClimate.values()) {
			var point = point(climate);
			var base = choice.site(point, HIGH, Formation.NONE);
			var ground = new BiomeGround(Site.WET_HOLLOW, false, null);
			LandClimate valley = climate == LandClimate.HOT_AND_DRY ? LandClimate.WARM_OPEN : LandClimate.of(climate.temperatureLevel(), 4);
			String expected = "all:land_" + valley.name().toLowerCase(Locale.ROOT);
			String rare = "marsh:rare_" + LandClimate.of(climate.temperatureLevel(), 4).name().toLowerCase(Locale.ROOT);
			int count = 0;
			for (int i = 0; i < TERRITORIES; i++) {
				var got = GroundChoice.choose(choice, base, point, i / (float) TERRITORIES, area(i), Formation.NONE, warmth(i), ground);
				String name = got.unwrapKey().orElseThrow().location().toString();
				if (rare.equals(name)) count++;
				else assertEquals(expected, name, climate.name());
			}
			assertEquals(0.02, count / (double) TERRITORIES, 0.006, climate.name());
		}
	}

	@Test
	void bothBanksHaveOneCompanionInEitherOrderOnEightThreads() throws Exception {
		var point = Climate.target(0, -0.225F, 0.4F, 0.2F, 0, -0.3F);
		var ground = new BiomeGround(Site.VALLEY_FLOOR, false, null);
		var choice = choice(new BiomeSettings());
		var base = choice.site(point, HIGH, Formation.NONE);
		try (var workers = Executors.newFixedThreadPool(8)) {
			List<Callable<Void>> tasks = IntStream.range(0, 8).mapToObj(thread -> (Callable<Void>) () -> {
				for (int j = 0; j < 1024; j++) {
					int i = (thread & 1) == 0 ? j : 1023 - j;
					float region = i / 1024.0F;
					var left = GroundChoice.choose(choice, base, point, region, area(i), Formation.NONE, warmth(i), ground);
					var right = GroundChoice.choose(choice, base, point, region, area(1023 - i), Formation.NONE, warmth(i), ground);
					assertEquals(key("minecraft:forest"), left.unwrapKey().orElseThrow());
					assertEquals(left, right);
				}
				return null;
			}).toList();
			for (var answer : workers.invokeAll(tasks)) answer.get();
		}
	}

	@Test
	void openStripsAndTheDesertUseOnlyTheDestinationBelt() {
		var biomes = Stream.of(LandClimate.values()).map(climate -> biome("belt:" + climate.name().toLowerCase(Locale.ROOT),
			climate.temperatureLevel(), climate, 1)).toList();
		var choice = choice(land(biomes, List.of()), new BiomeSettings(), 1000, 0);
		for (LandClimate climate : LandClimate.values()) {
			int level = climate.temperatureLevel();
			boolean desert = climate == LandClimate.HOT_AND_DRY;
			var ground = new BiomeGround(desert ? Site.GREEN_STRIP : Site.VALLEY_FLOOR, false, null);
			Climate.TargetPoint point = Climate.target(Climate.unquantizeCoord(point(climate).temperature()),
				climate.isWooded() ? 0.65F : level == 3 ? 0F : -0.225F, 0.4F, 0.2F, 0, -0.3F);
			var drawn = GroundChoice.choose(choice, choice.site(point, HIGH, Formation.NONE), point, 0.2F, 0.4F, Formation.NONE, MIDDLE, ground);
			LandClimate expected = desert ? LandClimate.WARM_OPEN : LandClimate.of(level, 4);
			assertEquals(key("belt:" + expected.name().toLowerCase(Locale.ROOT)), drawn.unwrapKey().orElseThrow());
		}
	}

	@Test
	void aBiomeNeverStandsOutsideTheClimatesOfItsLevel() {
		List<LandBiome> biomes = Stream.of(LandClimate.values()).flatMap(climate -> Stream.of("one", "two")
			.map(mod -> biome(mod + ":" + climate.name().toLowerCase(Locale.ROOT), climate.temperatureLevel(), climate, 0.6))).toList();
		LandChoice choice = choice(land(biomes, List.of()), new BiomeSettings(), 1000, 0);
		for (LandClimate climate : LandClimate.values()) {
			String here = climate.name().toLowerCase(Locale.ROOT);
			assertEquals(Set.of("one:" + here, "two:" + here), draws(choice, () -> point(climate)).keySet());
		}
	}

	/** Cold open land where the only biome at home is a rare one, as in the game's own table: the plains of the temperate belt come in. */
	@Test
	void whereHardlyAnybodyIsAtHomeTheNeighboursComeIn() {
		var plains = new LandBiome(key("minecraft:plains"), "minecraft", level(1.8), List.of(LandClimate.TEMPERATE_OPEN), sum(parts(LandClimate.TEMPERATE_OPEN, 0.6), parts(LandClimate.COLD_OPEN, 0.8)),
			parts(LandClimate.TEMPERATE_OPEN, 0), List.of());
		LandBiome meadow = biome("minecraft:meadow", 1.5, LandClimate.COLD_OPEN, 0.03), steppe = biome("steppes:steppe", 1, LandClimate.COLD_OPEN, 0.6);
		Climate.TargetPoint cold = point(LandClimate.COLD_OPEN);
		assertEquals(0.8 / 0.83, share(draws(choice(land(List.of(meadow, plains), List.of()), new BiomeSettings(), 1000, 0), () -> cold), "minecraft:plains"::equals), 0.02);
		LandChoice steppes = choice(land(List.of(meadow, plains, steppe), List.of()), new BiomeSettings(), 1000, 0);
		assertEquals(Set.of("minecraft:meadow", "steppes:steppe"), draws(steppes, () -> cold).keySet());

		var settings = new BiomeSettings();
		settings.mods.put("steppes", new ModSettings(false, 100, EnumSet.allOf(BiomeClimate.class)));
		assertEquals(Set.of("minecraft:meadow", "minecraft:plains"), draws(choice(land(List.of(meadow, plains, steppe), List.of()), settings, 1000, 0), () -> cold).keySet(), "without the mod");
	}

	@Test
	void aModThatIsOffHasNoLandAndTheGameFillsWhatNobodyMayHave() {
		var settings = new BiomeSettings();
		settings.mods.put("large", new ModSettings(false, 100, EnumSet.allOf(BiomeClimate.class)));
		settings.mods.put("small", new ModSettings(true, 100, EnumSet.complementOf(EnumSet.of(BiomeClimate.TEMPERATE))));
		assertEquals(Set.of("minecraft:plains"), draws(choice(settings), LandChoiceTest::open).keySet());
		assertEquals("minecraft:plains", name(choice(settings), peak(), 0.3F, 0.3F));

		settings.mods.put("minecraft", new ModSettings(false, 100, EnumSet.allOf(BiomeClimate.class)));
		assertEquals("minecraft:plains", name(choice(settings), open(), 0.3F, 0.3F));
		assertEquals("minecraft:plains", name(choice(settings), peak(), 0.3F, 0.3F));
		// No mod has a biome for open cold land.
		assertEquals("minecraft:plains", name(choice(new BiomeSettings()), point(LandClimate.COLD_OPEN), 0.3F, 0.3F));
	}

	@Test
	void snowUsesTheSameMildContourAcrossTheRidgeAndDoesNotDisplaceAnyOtherSpecialist() {
		var cold = LandClimate.SNOW_OPEN;
		var mild = LandClimate.TEMPERATE_OPEN;
		var choice = choice(land(List.of(
			biome("minecraft:plains", 2, mild, 1),
			biome("minecraft:snowy_slopes", 0, mild, new LandBiome.Ground(INLAND, PEAKS, ANY, parts(mild, 1))),
			biome("minecraft:frozen_peaks", 0, cold, new LandBiome.Ground(INLAND, PEAKS, ANY, parts(cold, 1)))
		), List.of()), new BiomeSettings(), 1000, 0);
		for (float erosion : new float[] {-0.9F, -0.4F}) {
			var slope = Climate.target(0, -0.6F, 0.4F, erosion, 0, -0.7F);
			assertEquals("minecraft:plains", name(choice, slope, 213));
			assertEquals("minecraft:snowy_slopes", name(choice, slope, 214));
			assertEquals("minecraft:frozen_peaks", name(choice, Climate.target(-0.7F, -0.6F, 0.4F, erosion, 0, -0.7F), 5));
			assertEquals("small:peak", name(choice(new BiomeSettings()), slope, 20));
		}
	}

	@Test
	void theColdBeltHasNoStepAtEitherEdgeAndItsOwnContourAlsoMeasuresTheCap() {
		assertEquals(32, SnowCaps.line(1, 0));
		assertEquals(77.5F, SnowCaps.line(1, .5F));
		assertEquals(214, SnowCaps.line(1, 1));
		assertEquals(SnowCaps.line(1, 1), SnowCaps.line(2, 0));
		var home = LandClimate.COLD_OPEN;
		var choice = choice(land(List.of(
			biome("minecraft:plains", 1, home, 1),
			biome("minecraft:snowy_slopes", 0, home, new LandBiome.Ground(INLAND, PEAKS, ANY, parts(home, 1)))
		), List.of()), new BiomeSettings(), 1000, 0);
		var point = Climate.target(-0.3F, -0.6F, 0.4F, -0.7F, 0, -0.7F);
		assertEquals("minecraft:plains", name(choice, choice.site(point, 77, Formation.NONE, .5F)));
		assertEquals("minecraft:snowy_slopes", name(choice, choice.site(point, 77.5F, Formation.NONE, .5F)));
		assertEquals("minecraft:snowy_slopes", name(choice, choice.site(point, 100, Formation.NONE, .25F)));
		assertEquals("minecraft:plains", name(choice, choice.site(point, 100, Formation.NONE, .75F)));
		var mass = SnowCaps.find(32, 4, (x, z) -> SnowCaps.summit(140, 62, 1, x >= 0 && x < 8 && z >= 0 && z < 8 ? .5F : .75F));
		assertFalse(mass.small(4, 4));
		var spur = SnowCaps.find(32, 4, (x, z) -> SnowCaps.summit(140, 62, 1, x >= 0 && x < 7 && z >= 0 && z < 8 ? .5F : .75F));
		assertTrue(spur.small(4, 4));
	}

	@Test
	void aShallowSaddleKeepsTheLowerShoulderWithTheSummit() {
		var joined = SnowCaps.find(32, 4, (x, z) -> {
			if (z < 0 || z >= 4 || x < 0 || x > 12) return Float.NEGATIVE_INFINITY;
			if (x < 5) return 310;
			return x < 8 ? 278 : 292;
		});
		assertFalse(joined.small(12, 0));
	}

	@Test
	void aSmallOutcropNeedsAContiguousShoulderOrAHighSummit() {
		var isolated = SnowCaps.find(32, 4, (x, z) -> x >= 0 && x < 7 && z >= 0 && z < 8 ? 290 : Float.NEGATIVE_INFINITY);
		assertTrue(isolated.small(0, 0));
		assertFalse(isolated.small(8, 8));
		var broad = SnowCaps.find(32, 4, (x, z) -> x >= -4 && x < 4 && z >= 0 && z < 8 ? 290 : Float.NEGATIVE_INFINITY);
		assertFalse(broad.small(0, 0));
		var high = SnowCaps.find(32, 4, (x, z) -> z == 0 && x == 0 ? 303 : z == 0 && x == 1 ? 290 : Float.NEGATIVE_INFINITY);
		assertFalse(high.small(1, 0));
	}

	@Test
	void groundThatSomeBiomesAreMadeForIsTheirs() {
		LandChoice choice = choice(new BiomeSettings());
		for (int i = 0; i < 50; i++) {
			assertEquals("small:peak", name(choice, peak(), i / 50.0F, i / 50.0F), "mountains wholly");
		}
		assertEquals("minecraft:forest", name(choice, wooded(0.4F), HIGH));
		assertEquals("minecraft:swamp", name(choice, wooded(0.4F), 3));
		assertEquals("minecraft:forest", name(choice, wooded(0.4F), 3.5F));
		assertEquals("minecraft:forest", name(choice, wooded(0.4F), 0));
		assertEquals(name(choice, open(), HIGH), name(choice, open(), 2), "open land is not wet");
	}

	/** It has a fifth of it in its own mod's world, and no more here. */
	@Test
	void whatTheBiomesOfAGroundLeaveStaysWithTheOthers() {
		LandChoice choice = choice(new BiomeSettings());
		Climate.TargetPoint ridge = Climate.target(0, -0.6F, 0.4F, 0.5F, 0, -0.3F);
		assertEquals(0.2, share(draws(choice, () -> ridge), "large:ridge"::equals), 0.012);
		for (int i = 0; i < 2_000; i++) {
			String there = name(choice, ridge, i / 2_000.0F, area(i));
			assertTrue(there.equals("large:ridge") || there.equals(name(choice, open(), i / 2_000.0F, area(i))), "otherwise the same as beside it: " + there);
		}
	}

	@Test
	void theLowGroundOfAnIslandIsWetOnlyInWarmLand() {
		LandChoice choice = choice(new BiomeSettings());
		Climate.TargetPoint warm = point(LandClimate.WARM_WOODED);
		assertEquals("minecraft:jungle", name(choice, warm, HIGH));
		for (Terrain terrain : List.of(TerrainType.ISLAND, TerrainType.ISLAND_BEACH, TerrainType.ISLAND_MOUNTAINS)) {
			var cell = new Cell();
			cell.terrain = terrain;
			float island = Formation.of(cell, null);
			assertEquals("minecraft:forest", name(choice, choice.site(wooded(0.4F), 2, island)));
			assertEquals("minecraft:mangrove_swamp", name(choice, choice.site(warm, 2, island)));
		}
	}

	@Test
	void theNewLandOfADeltaIsDryInTheSnowOnly() {
		LandChoice choice = choice(new BiomeSettings());
		var cell = new Cell();
		cell.terrain = TerrainType.WETLAND;
		cell.fluvialWetland = true;
		float delta = Formation.of(cell, null);
		assertEquals("bogs:ice", name(choice, point(LandClimate.SNOW_WOODED), 2), "other low ground");
		assertEquals("minecraft:snowy_taiga", name(choice, choice.site(point(LandClimate.SNOW_WOODED), 2, delta)));
		assertEquals("minecraft:swamp", name(choice, choice.site(wooded(0.4F), 2, delta)));
		assertEquals("minecraft:mangrove_swamp", name(choice, choice.site(point(LandClimate.WARM_WOODED), 2, delta)));
	}

	@Test
	void theMountainUsageIsTheShareOfTheAreas() {
		var settings = new BiomeSettings();
		LandChoice never = choice(settings, 0, 0), half = choice(settings, 500, 0);
		int areas = 20_000, peaks = 0;
		for (int i = 0; i < areas; i++) {
			float area = i / (float) areas;
			String beside = name(never, peak(), 0.3F, area);
			assertEquals("minecraft:plains", beside, "nobody else goes up there");
			String found = name(half, peak(), 0.3F, area);
			if (found.equals("small:peak")) peaks++;
			else assertEquals(beside, found);
			assertEquals(found, name(half, peak(), 0.3F, area, volcano(0.3F), MIDDLE), "no volcanic biomes");
		}
		assertEquals(0.5, peaks / (double) areas, 0.02);
	}

	@Test
	void theVentDrawCrossesRegionsButNeverChangesTheClimateOfItsAshBiome() {
		var ash = biome("small:ash", 2, LandClimate.TEMPERATE_OPEN, .4);
		var cold = biome("small:ash", 1, LandClimate.COLD_OPEN, .4);
		var homes = land(List.of(ash), List.of(ash));
		var draw = choice(homes, new BiomeSettings(), 1000, 1000);
		var palette = new ConeTerrain.Palette(-1, 800);
		Cell cell = new Cell();
		cell.terrain = palette.at(.35F, .5F, 0, ConeTerrain.Surface.ASH);
		float vent = Formation.of(cell, null);
		assertTrue(Formation.flank(vent));
		cell.terrainRegionId = 1;
		cell.terrain = palette.at(.32F, .5F, 0, ConeTerrain.Surface.FRESH_FLOW);
		assertEquals(vent, Formation.of(cell, null));
		assertTrue(draw.special(vent, open()).is(ash.biome()));
		assertNull(draw.special(vent, point(LandClimate.COLD_OPEN)));
		assertNull(choice(land(List.of(cold), List.of(ash)), new BiomeSettings(), 1000, 1000).special(vent, open()));
		assertNull(choice(homes, new BiomeSettings(), 1000, 0).special(vent, open()));
		cell.temperature = -.3F;
		assertEquals(Formation.CROWN, Formation.of(cell, null));
		assertTrue(draw.site(open(), 300, Formation.CROWN).mountains());
		assertFalse(draw.site(open(), 300, vent).mountains());
	}

	@Test
	void aPublishedGlacierCanOnlyUsePeaksOrSlopesTheSourceOffers() {
		var cell = new Cell();
		cell.fluvialLandform = FluvialLandform.GLACIER;
		assertEquals(Formation.GLACIER, Formation.of(cell, null));
		cell.fluvialLandform = FluvialLandform.NONE;
		cell.terrain = ConeTerrain.FOOT;
		assertEquals(Formation.NONE, Formation.of(cell, null));
		var slopes = row("minecraft:snowy_slopes", ANY, INLAND, PEAKS, ANY, true);
		var peaks = row("minecraft:frozen_peaks", ANY, INLAND, PEAKS, ANY, true);
		var ordinary = choice(new BiomeSettings());
		assertEquals(name(ordinary, open(), .3F, .3F), name(ordinary, open(), .3F, .3F, Formation.GLACIER, MIDDLE));
		for (var available : List.of(List.of(slopes), List.of(slopes, peaks))) {
			var land = new LandBiomes(List.of(), List.of(), available, List.of(), List.of(), List.of());
			var draw = choice(land, new BiomeSettings(), 1000, 0);
			assertTrue(draw.biome(draw.site(peak(), 300, Formation.GLACIER), .3F, .3F, Formation.GLACIER, MIDDLE).is(available.getLast().biome()));
		}
	}

	@Test
	void aVolcanoIsOneAndTheUsageIsTheShareOfTheVolcanoes() {
		LandChoice third = choice(new BiomeSettings(), 1000, 300), always = choice(new BiomeSettings(), 1000, 1000);
		int volcanoes = 20_000, volcanic = 0;
		Map<String, Integer> ashes = new HashMap<>();
		for (int i = 0; i < volcanoes; i++) {
			float volcano = volcano(i / (float) volcanoes);
			String ash = name(always, open(), 0.3F, 0.3F, volcano, MIDDLE), found = name(third, open(), 0.3F, 0.3F, volcano, MIDDLE);
			ashes.merge(ash, 1, Integer::sum);
			for (float territory = 0; territory < 1; territory += 0.09F) {
				float area = 1 - territory;
				for (Climate.TargetPoint point : List.of(open(), peak(), wooded(0.4F))) {
					assertEquals(ash, name(always, point, territory, area, volcano, territory), "one biome over all territories, areas, climates and steps of warmth");
					assertEquals(found.equals(ash) ? ash : name(third, point, territory, area, Formation.NONE, territory), name(third, point, territory, area, volcano, territory),
						"all of the volcano or none");
				}
			}
			if (found.equals(ash)) volcanic++;
		}
		assertParts(Map.of("large:cinders", 0.5, "small:ash", 0.5), ashes);
		assertEquals(0.3, volcanic / (double) volcanoes, 0.02);
		assertEquals(name(always, open(), 0.3F, 0.3F), name(always, open(), 0.3F, 0.3F, Formation.volcano(LandClimate.TEMPERATE_WOODED, 0.3F), MIDDLE),
			"nobody is volcanic in the climate at its middle");

		var settings = new BiomeSettings();
		settings.mods.put("large", new ModSettings(false, 100, EnumSet.allOf(BiomeClimate.class)));
		settings.mods.put("small", new ModSettings(false, 100, EnumSet.allOf(BiomeClimate.class)));
		assertEquals("minecraft:plains", name(choice(settings, 1000, 1000), open(), 0.3F, 0.3F, volcano(0.3F), MIDDLE), "the mods are off");
	}

	/** On open land, on mountains and ridges that go to their own biomes in part, in a wood of one mod, where nobody has a biome, and on volcanoes. */
	@Test
	void theExpectedPartOfAModIsWhatTheDrawsGiveIt() {
		var settings = new BiomeSettings();
		settings.mods.put("small", new ModSettings(true, 150, EnumSet.allOf(BiomeClimate.class)));
		LandChoice choice = choice(settings, 400, 300);
		assertExpected(choice, LandClimate.TEMPERATE_OPEN, open());
		assertExpected(choice, LandClimate.TEMPERATE_OPEN, peak());
		assertExpected(choice, LandClimate.TEMPERATE_OPEN, Climate.target(0, -0.6F, 0.4F, 0.5F, 0, -0.3F));
		assertExpected(choice, LandClimate.TEMPERATE_WOODED, wooded(0.4F));
		assertExpected(choice, LandClimate.COLD_OPEN, point(LandClimate.COLD_OPEN));

		Map<String, Double> expected = new HashMap<>();
		double left = choice.addVolcanicParts(LandClimate.TEMPERATE_OPEN, 1, expected);
		choice.addParts(LandClimate.TEMPERATE_OPEN, open().continentalness(), open().erosion(), open().weirdness(), left, expected);
		assertDrawn(expected, i -> name(choice, open(), i / (float) TERRITORIES, area(i), volcano((i * 6_133 % TERRITORIES) / (float) TERRITORIES), warmth(i)));
	}

	private static void assertExpected(LandChoice choice, LandClimate climate, Climate.TargetPoint point) {
		Map<String, Double> expected = new HashMap<>();
		choice.addParts(climate, point.continentalness(), point.erosion(), point.weirdness(), 1, expected);
		assertDrawn(expected, i -> name(choice, point, i / (float) TERRITORIES, area(i), Formation.NONE, warmth(i)));
	}

	private static void assertDrawn(Map<String, Double> expected, IntFunction<String> draws) {
		Map<String, Integer> found = new HashMap<>();
		for (int i = 0; i < TERRITORIES; i++) found.merge(mod(draws.apply(i)), 1, Integer::sum);
		assertEquals(expected.keySet(), found.keySet());
		expected.forEach((mod, part) -> assertEquals(part, found.get(mod) / (double) TERRITORIES, 0.015, mod));
	}

	@Test
	void seaBeachAndRiverStayWithTheGame() {
		LandChoice choice = choice(new BiomeSettings());
		assertFalse(choice.site(Climate.target(0, -0.6F, -0.4F, 0.2F, 0, -0.3F), HIGH, Formation.NONE).land());
		assertFalse(choice.site(Climate.target(0, -0.6F, -0.15F, 0.2F, 0, -0.3F), 2, Formation.NONE).land());
		assertTrue(choice.site(Climate.target(0, -0.6F, -0.15F, 0.2F, 0, 0.3F), 2, Formation.NONE).land(), "the sign of the weirdness tells beach and land apart");
		assertFalse(choice.site(Climate.target(0, 0.6F, 0.4F, 0.2F, 0, 0), 2, Formation.NONE).land(), "a river just above the sea is no swamp");
	}

	/** Who has each of many territories, each asked in one of its areas and at another warmth of the belt. */
	private static Map<String, Integer> draws(LandChoice choice, Supplier<Climate.TargetPoint> point) {
		return IntStream.range(0, TERRITORIES).mapToObj(i -> name(choice, point.get(), i / (float) TERRITORIES, area(i), Formation.NONE, warmth(i)))
			.collect(Collectors.toMap(biome -> biome, biome -> 1, Integer::sum));
	}

	private static float area(int i) {
		return (i * 7_919 % TERRITORIES) / (float) TERRITORIES;
	}

	/** Each step of the belt equally often. */
	private static float warmth(int i) {
		return (i % BiomeDraw.STEPS + 0.5F) / BiomeDraw.STEPS;
	}

	/** An area that takes the leading biome of its territory, however large the part of the others is. */
	private static float leadingArea() {
		return 0.6F;
	}

	private static double share(Map<String, Integer> found, Predicate<String> biomes) {
		return found.entrySet().stream().filter(entry -> biomes.test(entry.getKey())).mapToInt(Map.Entry::getValue).sum() / (double) found.values().stream().mapToInt(Integer::intValue).sum();
	}

	private static float volcano(float region) {
		return Formation.volcano(LandClimate.TEMPERATE_OPEN, region);
	}

	private static Climate.TargetPoint open() {
		return Climate.target(0, -0.6F, 0.4F, 0.2F, 0, -0.3F);
	}

	private static Climate.TargetPoint peak() {
		return Climate.target(0, -0.6F, 0.4F, -0.9F, 0, -0.7F);
	}

	private static Climate.TargetPoint wooded(float continentalness) {
		return Climate.target(0, 0.6F, continentalness, 0.2F, 0, -0.3F);
	}

	/** Plains far from the coast in the middle of a climate. */
	private static Climate.TargetPoint point(LandClimate climate) {
		return Climate.target(List.of(-0.7F, -0.3F, 0.0F, 0.4F, 0.8F).get(climate.temperatureLevel()), climate.isWooded() ? 0.6F : -0.6F, 0.4F, 0.2F, 0, -0.3F);
	}

	private static String mod(String biome) {
		return biome.substring(0, biome.indexOf(':'));
	}

	private static String name(LandChoice choice, Climate.TargetPoint point, float blocksAboveSea) {
		return name(choice, choice.site(point, blocksAboveSea, Formation.NONE));
	}

	private static String name(LandChoice choice, LandChoice.Site site) {
		return choice.biome(site, 0.3F, 0.3F, Formation.NONE, MIDDLE).unwrapKey().orElseThrow().location().toString();
	}

	private static String name(LandChoice choice, Climate.TargetPoint point, float territory, float area) {
		return name(choice, point, territory, area, Formation.NONE, MIDDLE);
	}

	private static String name(LandChoice choice, Climate.TargetPoint point, float territory, float area, float formation, float warmth) {
		LandChoice.Site site = choice.site(point, HIGH, formation);
		Holder<Biome> biome = site.land() ? choice.biome(site, territory, area, formation, warmth) : site.game();
		return biome.unwrapKey().orElseThrow().location().toString();
	}

	private static LandChoice choice(BiomeSettings settings) {
		return choice(settings, 1000, 0);
	}

	private static LandChoice choice(BiomeSettings settings, int mountainUsagePerMille, int volcanoUsagePerMille) {
		return choice(LAND, settings, mountainUsagePerMille, volcanoUsagePerMille);
	}

	private static LandChoice choice(LandBiomes land, BiomeSettings settings, int mountainUsagePerMille, int volcanoUsagePerMille) {
		return new LandChoice(land, settings, mountainUsagePerMille, volcanoUsagePerMille, new Biomes());
	}

	static LandBiomes forestAndSwamp() {
		return land(LAND.biomes().stream().filter(biome -> biome.isAtHomeIn(LandClimate.TEMPERATE_WOODED)).toList(), List.of());
	}

	/** On the ground of the game's own table: sea, beach, a river, and the land of the plains, the forest and the swamp. */
	private static LandBiomes land(List<LandBiome> biomes, List<LandBiome> volcanic) {
		return new LandBiomes(biomes, volcanic, List.of(
			row("minecraft:ocean", ANY, Parameter.span(-1.2F, -0.19F), ANY, ANY, false),
			row("minecraft:beach", ANY, COAST, ANY, Parameter.span(-1, 0), false),
			row("minecraft:plains", ANY, COAST, ANY, Parameter.span(0, 1), true),
			row("minecraft:plains", DRY, INLAND, ANY, ANY, true),
			row("minecraft:river", WET, INLAND, ANY, Parameter.span(-0.05F, 0.05F), false),
			row("minecraft:forest", WET, INLAND, Parameter.span(-1, 0.55F), ANY, true),
			row("minecraft:swamp", WET, INLAND, LOWLAND, ANY, true)
		), List.of(), List.of(), List.of());
	}

	/** One of any ground, at home in one climate; {@code part} is the one that it has there in its own mod's world. The plains of the game also go up high. */
	private static LandBiome biome(String name, double level, LandClimate home, double part) {
		return new LandBiome(key(name), mod(name), level(level), List.of(home), parts(home, part), parts(home, name.equals("minecraft:plains") ? part : 0), List.of());
	}

	private static LandBiome biome(String name, double level, LandClimate home, LandBiome.Ground ground) {
		return new LandBiome(key(name), mod(name), level(level), List.of(home), parts(home, 0), parts(home, 0), List.of(ground));
	}

	private static int level(double level) {
		return (int) Math.round(level * LandBiome.MILLIONTHS);
	}

	private static List<Integer> parts(LandClimate home, double part) {
		return Stream.of(LandClimate.values()).map(climate -> climate == home ? (int) Math.round(part * LandBiome.MILLIONTHS) : 0).toList();
	}

	private static List<Integer> sum(List<Integer> one, List<Integer> other) {
		return IntStream.range(0, one.size()).mapToObj(i -> one.get(i) + other.get(i)).toList();
	}

	private static LandBiomes.GameRow row(String biome, Parameter humidity, Parameter continentalness, Parameter erosion, Parameter weirdness, boolean land) {
		return new LandBiomes.GameRow(Climate.parameters(ANY, humidity, continentalness, erosion, Parameter.point(0), weirdness, 0), key(biome), land);
	}

	private static ResourceKey<Biome> key(String name) {
		return ResourceKey.create(Registries.BIOME, ResourceLocation.parse(name));
	}

	/** Knows every name; the choice never looks into a biome. */
	private static final class Biomes implements HolderGetter<Biome>, HolderOwner<Biome> {
		@Override
		public Optional<Holder.Reference<Biome>> get(ResourceKey<Biome> key) {
			return Optional.of(Holder.Reference.createStandAlone(this, key));
		}

		@Override
		public Optional<HolderSet.Named<Biome>> get(TagKey<Biome> tag) {
			return Optional.empty();
		}
	}
}
