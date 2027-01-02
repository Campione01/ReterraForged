package raccoonman.reterraforged.world.worldgen.biome.territory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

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
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes.Snapshot;

/** The three cave biomes of the game as its own table has them, and one of a mod for cold land. */
class CaveChoiceTest {
	private static final Parameter ANY = Parameter.span(-1, 1), IN_THE_GROUND = Parameter.span(0.2F, 0.9F);
	private static final String CRYSTALS = "cold_mod:crystals", DEEP_DARK = "minecraft:deep_dark", DRIPSTONE = "minecraft:dripstone_caves", LUSH = "minecraft:lush_caves";
	private static final List<LandBiomes.Cave> CAVES = List.of(
		cave(CRYSTALS, Climate.parameters(Parameter.span(-1, -0.45F), ANY, ANY, ANY, IN_THE_GROUND, ANY, 0)),
		cave(DEEP_DARK, Climate.parameters(ANY, ANY, ANY, Parameter.span(-1, -0.375F), Parameter.point(1.1F), ANY, 0)),
		cave(DRIPSTONE, Climate.parameters(ANY, ANY, Parameter.span(0.8F, 1), ANY, IN_THE_GROUND, ANY, 0)),
		cave(LUSH, Climate.parameters(ANY, Parameter.span(0.7F, 1), ANY, ANY, IN_THE_GROUND, ANY, 0)));
	private static final long SEED = 42;
	private static final int SQUARE = 225, LAYER = 64, SQUARES = 100;
	private static final Snapshot.Caves DEFAULT = new Snapshot.Caves(SQUARE, LAYER, 250, 750, true);
	/** Warm and rather wet mountains. */
	private static final Climate.TargetPoint CLIMATE = Climate.target(0.4F, 0.5F, 0.6F, -0.5F, 0, 0);

	@Test
	void aWorldKeepsItsCaves() {
		// Worked out apart from this code. If one of them changes, caves that are generated later no longer fit those beside them.
		List<String> expected = Arrays.asList(null, null, null, LUSH, DEEP_DARK, DEEP_DARK, null, DRIPSTONE, null, null, DEEP_DARK, null, null, null, LUSH, null,
			DEEP_DARK, DEEP_DARK, null, DRIPSTONE, DRIPSTONE, null, DEEP_DARK, null, null, null, null, DRIPSTONE, DEEP_DARK, DEEP_DARK, null, DRIPSTONE);
		CaveChoice choice = choice(DEFAULT);
		assertEquals(expected, IntStream.range(0, 32).mapToObj(i -> name(choice, i * 225 - 3500, 40 - 30 * (i % 6), 100 - 450 * i, 90, CLIMATE)).toList());
	}

	@Test
	void noneIsNearTheGroundAndFewerAreUnderIt() {
		CaveChoice everywhere = choice(new Snapshot.Caves(SQUARE, LAYER, 1000, 750, true));
		for (int ground : new int[] {-40, 71, 300}) {
			for (int i = 0; i < SQUARES; i++) {
				for (int below = -20; below <= 29; below++) assertNull(name(everywhere, i * SQUARE, ground - below, 0, ground, CLIMATE), below + " blocks below the ground");
				for (int below = 53; below < 200; below++) assertTrue(name(everywhere, i * SQUARE, ground - below, 0, ground, CLIMATE) != null, below + " blocks below the ground");
			}
			assertEquals(0.5, part(everywhere, ground - 41, ground, CLIMATE, biome -> biome != null), 0.02, "half way between");
		}
	}

	@Test
	void theCoverageIsThePartOfTheSquares() {
		for (int coverage : new int[] {0, 250, 600, 1000}) {
			assertEquals(coverage / 1000.0, part(choice(new Snapshot.Caves(SQUARE, LAYER, coverage, 750, true)), 0, 100, CLIMATE, biome -> biome != null), 0.015);
		}
	}

	@Test
	void theDeepDarkHasThreeTimesTheSquaresAtTheBottomUnderMountains() {
		Climate.TargetPoint plains = Climate.target(0.4F, 0.5F, 0.6F, 0.2F, 0, 0);
		int citiesY = -27, ground = citiesY + 141;
		for (int coverage : new int[] {0, 100, 250, 500}) {
			CaveChoice choice = choice(new Snapshot.Caves(SQUARE, LAYER, coverage, 750, true));
			double squares = coverage / 1000.0;
			assertEquals(Math.min(3 * squares, 1), part(choice, citiesY, ground, CLIMATE, DEEP_DARK::equals), 0.015, "of " + coverage);
			assertEquals(squares, part(choice, citiesY, ground, plains, biome -> biome != null), 0.015, "under plains");
			assertEquals(0, part(choice, citiesY, ground - 1, CLIMATE, DEEP_DARK::equals), "too near below the ground");
			assertEquals(squares, part(choice, 0, 300, CLIMATE, biome -> biome != null), 0.015, "above the bottom");
		}
	}

	/** Which part of many squares has one of these biomes at a height, or null for none. */
	private static double part(CaveChoice choice, int blockY, int ground, Climate.TargetPoint climate, Predicate<String> biomes) {
		return IntStream.range(0, SQUARES * SQUARES)
			.filter(i -> biomes.test(name(choice, (i % SQUARES - SQUARES / 2) * SQUARE, blockY, (i / SQUARES - SQUARES / 2) * SQUARE, ground, climate))).count() / (double) (SQUARES * SQUARES);
	}

	@Test
	void aSquareHasOneBiomeInALayerAndAnotherBelow() {
		CaveChoice layered = choice(new Snapshot.Caves(SQUARE, LAYER, 1000, 750, true)), single = choice(new Snapshot.Caves(SQUARE, LAYER, 1000, 750, false));
		// The upper layer ends 53 blocks below the ground. From 141 blocks on the choice is another one, so only the top of the lower layer is looked at.
		int ground = 2 * LAYER + 53, lowest = ground - 140;
		for (int square = -20; square < 20; square++) {
			Set<String> lower = new HashSet<>(), upper = new HashSet<>(), withoutLayers = new HashSet<>();
			for (int blockY = lowest; blockY < 2 * LAYER; blockY++) {
				int blockX = square * SQUARE + blockY, blockZ = -square * SQUARE + SQUARE - 1 - blockY;
				(blockY < LAYER ? lower : upper).add(name(layered, blockX, blockY, blockZ, ground, CLIMATE));
				withoutLayers.add(name(single, blockX, blockY, blockZ, ground, CLIMATE));
			}
			assertEquals(1, lower.size(), lower.toString());
			assertEquals(1, upper.size(), upper.toString());
			assertNotEquals(lower, upper);
			assertEquals(1, withoutLayers.size(), withoutLayers.toString());
		}
	}

	@Test
	void theDeepDarkIsFarBelowTheGroundOnly() {
		CaveChoice choice = choice(new Snapshot.Caves(SQUARE, LAYER, 1000, 0, true));
		assertEquals(Set.of(CRYSTALS, DRIPSTONE, LUSH), found(choice, CLIMATE, 53, 140));
		assertEquals(Set.of(CRYSTALS, DEEP_DARK, DRIPSTONE, LUSH), found(choice, CLIMATE, 141, 400));
	}

	@Test
	void theClimateNarrowsTheChoice() {
		Climate.TargetPoint wet = Climate.target(0.4F, 0.65F, 0.2F, 0.4F, 0, 0), cold = Climate.target(-0.7F, -0.7F, 0.2F, 0.4F, 0, 0);
		assertEquals(Set.of(LUSH), found(choice(new Snapshot.Caves(SQUARE, LAYER, 1000, 1000, true)), wet, 53, 140));
		assertEquals(Set.of(CRYSTALS), found(choice(new Snapshot.Caves(SQUARE, LAYER, 1000, 1000, true)), cold, 53, 140));
		assertEquals(Set.of(LUSH, DRIPSTONE), found(choice(new Snapshot.Caves(SQUARE, LAYER, 1000, 750, true)), wet, 53, 140), "the warm caves");
		assertEquals(Set.of(CRYSTALS, DRIPSTONE), found(choice(new Snapshot.Caves(SQUARE, LAYER, 1000, 750, true)), cold, 53, 140), "the cold one and the next best");
	}

	@Test
	void theHomeRadiusFindsTheSameCentresAsBothRings() {
		for (int x = -64; x < 64; x++) {
			for (int z = -64; z < 64; z++) {
				double u = x / 4.0, v = z / 4.0;
				int a = Math.floorDiv(x, 4), b = Math.floorDiv(z, 4);
				long nearest = 0;
				double best = Double.MAX_VALUE;
				for (int j = b - 2; j <= b + 2; j++) {
					for (int i = a - 2; i <= a + 2; i++) {
						double d = CaveBorders.distance(SEED, u, v, i, j);
						if (d < best) {
							best = d;
							nearest = LandChoice.mixed(LandChoice.mixed(SEED, i), j);
						}
					}
				}
				assertEquals(nearest, CaveBorders.nearest(SEED, u, v));
			}
		}
	}

	@Test
	void theShortBendOnlyTradesPlacesBetweenOccupiedCells() {
		int moved = 0;
		for (int x = -16 * SQUARE; x < 16 * SQUARE; x += 32) {
			for (int z = -16 * SQUARE; z < 16 * SQUARE; z += 32) {
				long first = CaveBorders.cell(SEED, x, z, SQUARE, 0);
				long bent = CaveBorders.cell(SEED, x, z, SQUARE, DEFAULT.coveragePerMille());
				if (first == bent) continue;
				assertTrue(CaveChoice.luckPerMille(first) < DEFAULT.coveragePerMille());
				assertTrue(CaveChoice.luckPerMille(bent) < DEFAULT.coveragePerMille());
				moved++;
			}
		}
		assertTrue(moved > 0);
	}

	@Test
	void layersUndulateIndependentlyButNeverCrossEvenBelowZero() {
		Set<Integer> thicknesses = new HashSet<>();
		for (int x = -600; x <= 600; x += 12) {
			long cell = CaveBorders.cell(SEED, x, -44, SQUARE, 1000);
			double phase = CaveBorders.phase(cell, x, -44, LAYER);
			int last = -512;
			int previous = CaveBorders.layer(cell, x, last, -44, LAYER, phase);
			for (int y = last + 1; y < 128; y++) {
				int layer = CaveBorders.layer(cell, x, y, -44, LAYER, phase);
				if (layer == previous) continue;
				assertEquals(previous + 1, layer);
				if (last != -512) {
					assertTrue(y - last >= Math.floor(LAYER * 0.6) && y - last <= Math.ceil(LAYER * 1.7));
					thicknesses.add(y - last);
				}
				last = y;
				previous = layer;
			}
			assertEquals(5, CaveBorders.turns(cell, 0) - CaveBorders.turns(cell, -6));
		}
		assertTrue(thicknesses.stream().anyMatch(h -> h < LAYER * 0.75));
		assertTrue(thicknesses.stream().anyMatch(h -> h > LAYER * 1.25));
	}

	@Test
	void switchingOffLayersKeepsOneChoiceAcrossTheUpperBands() {
		CaveChoice choice = choice(new Snapshot.Caves(SQUARE, LAYER, 1000, 750, false, 512));
		Climate.TargetPoint plain = Climate.target(0.4F, 0.5F, 0.6F, 0.2F, 0, 0);
		for (int x = -2 * SQUARE; x < 2 * SQUARE; x += 32) {
			String biome = name(choice, x, -80, 0, 64, plain);
			assertTrue(biome != null);
			for (int y = -84; y >= -240; y -= 4) assertEquals(biome, name(choice, x, y, 0, 64, plain));
		}
	}

	@Test
	void theBottomMovesDownButTheCityRollKeepsItsDepthAndFadesOverOneLayer() {
		CaveChoice deep = choice(new Snapshot.Caves(SQUARE, LAYER, 250, 750, true, 512));
		CaveChoice standard = choice(new Snapshot.Caves(SQUARE, LAYER, 250, 750, true, 64));
		assertEquals(0.25, part(standard, -32, 64, CLIMATE, biome -> biome != null), 0.015);
		assertEquals(0.75, part(standard, -27, 114, CLIMATE, DEEP_DARK::equals), 0.02);
		assertEquals(0.75, part(deep, -27, 114, CLIMATE, DEEP_DARK::equals), 0.02);
		assertEquals(0, part(deep, -27, 113, CLIMATE, DEEP_DARK::equals));
		assertEquals(0.75, part(deep, -64, 114, CLIMATE, DEEP_DARK::equals), 0.02);
		assertEquals(0.375, part(deep, -96, 114, CLIMATE, DEEP_DARK::equals), 0.02);
		assertEquals(0, part(deep, -128, 114, CLIMATE, DEEP_DARK::equals));
		// A low plain has no special draw. 1.1 of 1.5 over 576 blocks begins at 423 blocks below its surface.
		Climate.TargetPoint plains = Climate.target(0.4F, 0.5F, 0.6F, 0.2F, 0, 0);
		CaveChoice all = choice(new Snapshot.Caves(SQUARE, LAYER, 1000, 0, true, 512));
		assertEquals(0, part(all, -358, 64, plains, DEEP_DARK::equals));
		assertTrue(part(all, -359, 64, plains, DEEP_DARK::equals) > 0);
	}

	@Test
	void aStructureSearchKnowsEveryBiomeThatCanBeThere() {
		checkSearch(choice(DEFAULT), -64);
		checkSearch(choice(new Snapshot.Caves(SQUARE, LAYER, 250, 750, true, 512)), -512);
	}

	private static void checkSearch(CaveChoice choice, int bottom) {
		int without = 0;
		for (int i = 0; i < SQUARES; i++) {
			int blockX = i * SQUARE + 7, blockZ = -i * SQUARE;
			Set<String> possible = new HashSet<>();
			choice.addPossible(SEED, blockX, blockZ, biome -> possible.add(name(biome)));
			for (int ground = 60; ground < 400; ground += 17) {
				for (int y = bottom; y < ground; y += 4) {
					String found = name(choice, blockX, y, blockZ, ground, CLIMATE);
					assertTrue(found == null || possible.contains(found), () -> found + " in " + possible);
				}
			}
			if (possible.isEmpty()) without++;
		}
		assertNotEquals(0, without, "squares without caves");
	}

	private static Set<String> found(CaveChoice choice, Climate.TargetPoint climate, int from, int to) {
		return IntStream.range(0, SQUARES).boxed().flatMap(i -> IntStream.rangeClosed(from, to).mapToObj(below -> name(choice, i * SQUARE, 300 - below, 0, 300, climate))).collect(Collectors.toSet());
	}

	private static String name(CaveChoice choice, int blockX, int blockY, int blockZ, int ground, Climate.TargetPoint climate) {
		Holder<Biome> biome = choice.biome(SEED, blockX, blockY, blockZ, ground, climate);
		return biome == null ? null : name(biome);
	}

	private static String name(Holder<Biome> biome) {
		return biome.unwrapKey().orElseThrow().location().toString();
	}

	private static CaveChoice choice(Snapshot.Caves rule) {
		return new CaveChoice(CAVES, rule, new Biomes());
	}

	private static LandBiomes.Cave cave(String name, Climate.ParameterPoint range) {
		return new LandBiomes.Cave(ResourceKey.create(Registries.BIOME, ResourceLocation.parse(name)), List.of(range));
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
