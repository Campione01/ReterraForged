package raccoonman.reterraforged.world.worldgen.feature.placement;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.placement.CavePlacements;
import net.minecraft.data.worldgen.placement.OrePlacements;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
import net.minecraft.world.level.levelgen.placement.*;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles;
import raccoonman.reterraforged.world.worldgen.feature.placement.CaveSurfacePlacement.Band;
import raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement.Frame;

class CaveSurfacePlacementTest {
	private static HolderLookup.Provider registries;
	private static RegistryAccess blockRegistries;
	private static Frame frame;
	private static PlacedFeature lush;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		registries = VanillaRegistries.createLookup();
		// VanillaRegistries wraps existing lookups; the air predicate needs its actual block holder owner.
		blockRegistries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
		lush = registries.lookupOrThrow(Registries.PLACED_FEATURE).getOrThrow(CavePlacements.LUSH_CAVES_VEGETATION).value();
		frame = new Frame(-512, 1023, 63, CavePlacements.LUSH_CAVES_VEGETATION.location(), true);
	}

	@Test
	void onlyCanonicalDownwardAirScansQualifyAndOresCannotFallThrough() {
		var plan = DynamicFeaturePlacement.classify(lush, frame, blockRegistries);
		assertNotSame(DynamicFeaturePlacement.UNCHANGED, plan);
		var adjusted = plan.apply(lush.placement(), null);
		for (int index : List.of(0, 2, 3)) assertNotSame(lush.placement().get(index), adjusted.get(index));
		for (int index : List.of(1, 4, 5)) assertSame(lush.placement().get(index), adjusted.get(index));
		var coal = registries.lookupOrThrow(Registries.PLACED_FEATURE).getOrThrow(OrePlacements.ORE_COAL_UPPER).value();
		assertSame(DynamicFeaturePlacement.UNCHANGED, DynamicFeaturePlacement.classify(
			new PlacedFeature(coal.feature(), lush.placement()), frame, blockRegistries));
		for (var replacement : List.of(HeightRangePlacement.uniform(VerticalAnchor.absolute(-64), VerticalAnchor.absolute(256)),
				EnvironmentScanPlacement.scanningFor(Direction.UP, BlockPredicate.solid(), BlockPredicate.ONLY_IN_AIR_PREDICATE, 12),
				EnvironmentScanPlacement.scanningFor(Direction.DOWN, BlockPredicate.solid(), 12),
				RandomOffsetPlacement.vertical(ConstantInt.of(2)))) {
			var stages = new ArrayList<>(lush.placement());
			stages.set(replacement instanceof HeightRangePlacement ? 2 : replacement instanceof RandomOffsetPlacement ? 4 : 3, replacement);
			assertSame(DynamicFeaturePlacement.UNCHANGED, DynamicFeaturePlacement.classify(
				new PlacedFeature(lush.feature(), stages), frame, blockRegistries));
		}
	}

	@Test
	void vanillaHeightKeepsTheListAndOnlyAStretchedSideGetsBands() {
		var normal = new Frame(-64, 319, 63, frame.id(), true);
		assertTrue(CaveSurfacePlacement.extensions(normal).isEmpty());
		assertSame(lush.placement(), DynamicFeaturePlacement.classify(lush, normal, blockRegistries).apply(lush.placement(), null));
		assertEquals(List.of(new Band(-128, -65)), CaveSurfacePlacement.extensions(new Frame(-128, 319, 63, frame.id(), true)));
		assertEquals(List.of(new Band(257, 577), new Band(578, 898), new Band(899, 1023)),
			CaveSurfacePlacement.extensions(new Frame(-64, 1023, 63, frame.id(), true)));
		assertEquals(List.of(new Band(-128, -65), new Band(257, 577), new Band(578, 639)),
			CaveSurfacePlacement.extensions(new Frame(-128, 639, 63, frame.id(), true)));
	}

	@Test
	void extremeBandsAreDisjointAndPartialBandsDoNotConsumeFeatureRandomness() {
		var extra = CaveSurfacePlacement.extensions(frame);
		assertEquals(List.of(new Band(-385, -65), new Band(-512, -386), new Band(257, 577),
			new Band(578, 898), new Band(899, 1023)), extra);
		var random = RandomSource.create(78);
		var reference = RandomSource.create(78);
		var origin = new BlockPos(-91, 0, 206);
		int partial = 0;
		for (int i = 0; i < 4096; i++) {
			var positions = CaveSurfacePlacement.positions(extra, frame.id(), 1L << 47, random, origin).toList();
			assertEquals(origin.atY(reference.nextInt(321) - 64), positions.getFirst());
			var bands = new HashSet<Band>();
			for (var position : positions) {
				assertEquals(origin, position.atY(0));
				assertTrue(bands.add(CaveSurfacePlacement.band(frame, position.getY())));
			}
			assertTrue(bands.containsAll(List.of(extra.get(0), extra.get(2), extra.get(3))));
			partial += positions.size() - 4;
		}
		assertEquals(reference.nextLong(), random.nextLong());
		assertEquals(4096 * (127 + 125) / 321.0, partial, 160);
	}

	@Test
	void extraBandsOnEachSideAreIndependentOfTheOppositeBoundary() {
		var raised = new Frame(-32, 511, 63, frame.id(), true);
		var extra = CaveSurfacePlacement.extensions(raised);
		assertEquals(List.of(new Band(257, 511)), extra);
		assertNotSame(DynamicFeaturePlacement.UNCHANGED, DynamicFeaturePlacement.classify(lush, raised, blockRegistries));
		var lowest = (RandomSource) Proxy.newProxyInstance(RandomSource.class.getClassLoader(),
			new Class<?>[]{RandomSource.class}, (proxy, method, args) -> {
				assertEquals("nextInt", method.getName());
				assertEquals(321, args[0]);
				return 0;
			});
		var first = CaveSurfacePlacement.positions(extra, raised.id(), 0L, lowest, BlockPos.ZERO).findFirst().orElseThrow();
		assertEquals(-64, first.getY());
		assertEquals(List.of(new Band(-385, -65), new Band(-512, -386)),
			CaveSurfacePlacement.extensions(new Frame(-512, 255, 63, frame.id(), true)));
	}

	@Test
	void failedScanStaysInColumnAndBandAndRechecksCachedFloorsAndClearance() {
		var floors = new HashSet<>(Set.of(-125, 245, 256, 265, 300, 410, 470, 530, 577));
		var context = context(floors);
		var rescue = new CaveSurfaceRescue(frame, BlockPredicate.solid(), List.of(),
			(x, z) -> x == 14 && z == 24 ? 476 : 1000);
		var origin = new BlockPos(10, 500, 20);
		// The top of this band cannot host the +1 offset. 530 is too close to the surface.
		assertEquals(origin.atY(470), rescue.retry(context, origin).findFirst().orElseThrow());
		floors.remove(410);
		assertEquals(origin.atY(300), rescue.retry(context, origin).findFirst().orElseThrow());
		assertEquals(origin.atY(265), rescue.retry(context, origin).findFirst().orElseThrow());
		assertTrue(rescue.retry(context, origin).findAny().isEmpty());
		assertTrue(rescue.retry(context, origin.atY(1024)).findAny().isEmpty());
		assertTrue(rescue.retry(context, origin.atY(-513)).findAny().isEmpty());
		assertTrue(rescue.retry(context, origin.atY(256)).findAny().isEmpty());
		assertTrue(rescue.retry(context, origin.atY(-64)).findAny().isEmpty());
		assertEquals(origin.atY(-125), rescue.retry(context, origin.atY(-65)).findFirst().orElseThrow());
		var veto = BlockPredicateFilter.forPredicate(BlockPredicate.solid());
		var denied = new CaveSurfaceRescue(frame, BlockPredicate.solid(), List.of(veto), (x, z) -> 1000);
		assertTrue(denied.retry(context, origin).findAny().isEmpty());
	}

	@Test
	void successfulVanillaScanWinsAndCountBudgetScalesPerBand() {
		var stages = DynamicFeaturePlacement.classify(lush, frame, blockRegistries).apply(lush.placement(), null);
		var context = context(Set.of(300, 500));
		var random = RandomSource.create(8);
		var origin = new BlockPos(10, 505, 20);
		assertEquals(125, stages.getFirst().getPositions(context, random, origin).count());
		assertEquals(origin.atY(500), stages.get(3).getPositions(context, random, origin).findFirst().orElseThrow());
		for (int[] pair : new int[][] {{1,1}, {8,8}, {35,11}, {50,11}, {200,13}, {250,13}}) {
			var budget = new CaveSurfaceRescue.Budget(pair[0]);
			int attempts = 0;
			for (int i = 0; i < pair[0]; i++) if (budget.allow()) attempts++;
			assertEquals(pair[1], attempts);
		}
	}

	@Test
	void firstScanChecksEachFilterOnceAndLaterCallsRecheckAvailableFloors() {
		var context = context(Set.of(265, 300, 410));
		var calls = new ArrayList<Integer>();
		long firstDraw = RandomSource.create(0L).nextLong();
		var filter = new PlacementFilter() {
			RandomSource source;

			@Override
			protected boolean shouldPlace(PlacementContext context, RandomSource random, BlockPos pos) {
				if (source == null) source = random;
				assertSame(source, random);
				assertEquals(firstDraw, random.nextLong());
				calls.add(pos.getY());
				return true;
			}

			@Override
			public PlacementModifierType<?> type() {
				throw new AssertionError("The filter is never serialized");
			}
		};
		var rescue = new CaveSurfaceRescue(frame, BlockPredicate.solid(), List.of(filter, filter), (x, z) -> 1000);
		var origin = new BlockPos(10, 500, 20);
		assertEquals(origin.atY(265), rescue.retry(context, origin).findFirst().orElseThrow());
		assertEquals(List.of(266, 266, 301, 301, 411, 411), calls);
		calls.clear();
		assertEquals(origin.atY(410), rescue.retry(context, origin).findFirst().orElseThrow());
		assertEquals(List.of(301, 301, 411, 411), calls);
	}

	@Test
	void coldAndResidentNeighbourGiveTheSameFloors() {
		var generator = TestContexts.cached(42);
		try {
			var origin = new BlockPos(2, 500, 20);
			var context = context(Set.of(300, 410), origin.getX());
			TestTiles.edit(generator, tile -> {
				tile.iterate((cell, x, z) -> cell.height = generator.levels.scale(460));
				// The far corner in the neighbouring tile rules out the higher floor.
				if (tile.getX() == -1) tile.lookup(-2, 24).height = generator.levels.scale(360);
			});
			generator.cache.provideAtChunk(0, 1);
			assertNull(generator.cache.provideAtChunkIfPresent(-1, 1));
			var cold = new CaveSurfaceRescue(frame, generator, BlockPredicate.solid(), List.of());
			var result = cold.retry(context, origin).toList();
			assertEquals(List.of(origin.atY(300)), result);
			assertNotNull(generator.cache.provideAtChunkIfPresent(-1, 1));
			var warm = new CaveSurfaceRescue(frame, generator, BlockPredicate.solid(), List.of());
			assertEquals(result, warm.retry(context, origin).toList());
		} finally {
			generator.close();
		}
	}

	private static PlacementContext context(Set<Integer> floors) {
		return context(floors, 10);
	}

	private static PlacementContext context(Set<Integer> floors, int columnX) {
		var level = (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(),
			new Class<?>[]{WorldGenLevel.class}, (proxy, method, args) -> switch (method.getName()) {
				case "getMinBuildHeight" -> frame.min();
				case "getHeight" -> frame.max() + 1 - frame.min();
				case "isOutsideBuildHeight" -> false;
				case "getBlockState" -> {
					BlockPos pos = (BlockPos) args[0];
					assertEquals(columnX, pos.getX());
					assertEquals(20, pos.getZ());
					yield (floors.contains(pos.getY()) ? Blocks.STONE : Blocks.AIR).defaultBlockState();
				}
				default -> throw new AssertionError(method);
			});
		var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(registries.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS)),
			registries.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD));
		return new PlacementContext(level, generator, Optional.of(lush));
	}
}
