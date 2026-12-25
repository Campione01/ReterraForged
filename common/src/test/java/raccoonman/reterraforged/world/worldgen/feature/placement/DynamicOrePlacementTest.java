package raccoonman.reterraforged.world.worldgen.feature.placement;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.placement.OrePlacements;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.heightproviders.HeightProviderType;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.heightproviders.ConstantHeight;
import net.minecraft.world.level.levelgen.heightproviders.TrapezoidHeight;
import net.minecraft.world.level.levelgen.placement.*;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement.Frame;

class DynamicOrePlacementTest {
	private static HolderLookup.Provider registries;
	private static Frame deep;
	private static HeightRangePlacement belowZero;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		registries = VanillaRegistries.createLookup();
		deep = new Frame(-128, 576, 63, ResourceLocation.withDefaultNamespace("ore_test"), true);
		belowZero = HeightRangePlacement.uniform(VerticalAnchor.bottom(), VerticalAnchor.absolute(-1));
	}

	private static PlacedFeature ore(Feature<OreConfiguration> type, PlacementModifier... modifiers) {
		return new PlacedFeature(Holder.direct(new ConfiguredFeature<>(type, new OreConfiguration(List.of(), 8))), List.of(modifiers));
	}

	private static List<PlacementModifier> plan(PlacedFeature feature, Frame frame) {
		return DynamicFeaturePlacement.classify(feature, frame, registries).apply(feature.placement(), null);
	}

	private static List<BlockPos> run(List<PlacementModifier> modifiers, long seed) {
		var random = RandomSource.create(seed);
		Stream<BlockPos> positions = Stream.of(BlockPos.ZERO);
		for (var modifier : modifiers) positions = positions.flatMap(pos -> modifier.getPositions(null, random, pos));
		return positions.toList();
	}

	@Test
	void vanillaCoalExtendsUpwardButTheReferenceFrameAndGeologyStayAuthored() {
		var coal = registries.lookupOrThrow(Registries.PLACED_FEATURE).getOrThrow(OrePlacements.ORE_COAL_UPPER).value();
		assertSame(coal.placement(), plan(coal, new Frame(-64, 319, 63, deep.id(), true)));
		var adjusted = plan(coal, deep);
		assertSame(coal.placement().getLast(), adjusted.getLast());
		var positions = run(adjusted.subList(0, adjusted.size() - 1), 23);
		assertTrue(positions.stream().anyMatch(pos -> pos.getY() > 319));
		assertTrue(positions.stream().allMatch(pos -> pos.getY() >= 63 && pos.getY() <= 576));
		var fixed = ore(Feature.ORE, HeightRangePlacement.uniform(VerticalAnchor.absolute(0), VerticalAnchor.absolute(8)));
		assertSame(fixed.placement(), plan(fixed, deep));
	}

	@Test
	void countRaritySquareAndHeightSplitOnlyOnceBeforeIndependentSpatialDraws() {
		var square = InSquarePlacement.spread();
		for (var feature : List.of(ore(Feature.ORE, square, belowZero),
				ore(Feature.SCATTERED_ORE, RarityFilter.onAverageOnceEvery(1), square, belowZero),
				ore(Feature.ORE, CountPlacement.of(1), square, belowZero))) {
			var results = run(plan(feature, deep), 6789L);
			assertEquals(2, results.size());
			assertNotEquals(results.getFirst().atY(0), results.getLast().atY(0));
			assertTrue(results.stream().allMatch(p -> p.getY() >= -128 && p.getY() < 0));
		}
		var single = ore(Feature.ORE, belowZero);
		assertEquals(2, run(plan(single, deep), 3L).size());
		var shallow = plan(single, new Frame(-32, 127, 63, deep.id(), true));
		var random = RandomSource.create(137);
		int hits = 0;
		for (int i = 0; i < 2048; i++) {
			var results = shallow.getFirst().getPositions(null, random, BlockPos.ZERO).toList();
			assertTrue(results.size() <= 1);
			assertTrue(results.stream().allMatch(p -> p.getY() >= -32 && p.getY() < 0));
			hits += results.size();
		}
		assertEquals(1024, hits, 90);
	}

	@Test
	void thirdPartyLimitsAreHardEvenWhenOverridingAVanillaIdAndDownstreamFiltersStillRun() {
		var bounded = ore(Feature.ORE, CountPlacement.of(7),
			HeightRangePlacement.uniform(VerticalAnchor.absolute(-50), VerticalAnchor.absolute(-20)));
		for (var id : List.of(deep.id(), ResourceLocation.fromNamespaceAndPath("example", "zinc"))) {
			var external = new Frame(-128, 576, 63, id, false);
			assertSame(bounded.placement(), plan(bounded, external));
			var veto = new PlacementFilter() {
				@Override protected boolean shouldPlace(PlacementContext context, RandomSource random, BlockPos pos) { return false; }
				@Override public PlacementModifierType<?> type() { throw new AssertionError("must not serialize custom filters"); }
			};
			var safe = ore(Feature.ORE, CountPlacement.of(3), belowZero, veto);
			var modifiers = plan(safe, external);
			assertSame(veto, modifiers.getLast());
			assertEquals(6, run(modifiers.subList(0, 2), 8).size());
			assertTrue(run(modifiers, 8).isEmpty());
		}
	}

	@Test
	void trapezoidKeepsItsPeakAndResolvesTheTopAnchor() {
		var trapezoid = HeightRangePlacement.of(TrapezoidHeight.of(VerticalAnchor.absolute(63), VerticalAnchor.top(), 16));
		var feature = ore(Feature.ORE, CountPlacement.of(100), trapezoid);
		var adjusted = plan(feature, new Frame(-128, 576, 63, deep.id(), false));
		int middle = 0;
		for (int seed = 0; seed < 10; seed++) {
			var positions = run(adjusted, seed);
			assertEquals(200, positions.size());
			for (var pos : positions) {
				assertTrue(pos.getY() >= 63 && pos.getY() <= 576);
				if (pos.getY() >= 192 && pos.getY() < 449) middle++;
			}
		}
		assertTrue(middle > 1350 && middle < 1650);
	}

	@Test
	void opaqueThirdPartyProviderIsSampledOnlyByItsOriginalPlacement() {
		var provider = new HeightProvider() {
			int samples;
			@Override public int sample(RandomSource random, WorldGenerationContext context) { samples++; return -23; }
			@Override public HeightProviderType<?> getType() { throw new UnsupportedOperationException("private provider"); }
		};
		var feature = ore(Feature.ORE, CountPlacement.of(3), HeightRangePlacement.of(provider));
		var original = plan(feature, new Frame(-512, 1023, 80, ResourceLocation.fromNamespaceAndPath("example", "ore"), false));
		assertSame(feature.placement(), original);
		assertEquals(0, provider.samples);
		assertEquals(List.of(-23, -23, -23), run(original, 5).stream().map(BlockPos::getY).toList());
		assertEquals(3, provider.samples);
	}

	@Test
	void unknownPipelinesCannotPartiallyChangeCountOrConsumeRandomness() {
		for (var feature : List.of(ore(Feature.ORE, CountPlacement.of(2)),
				ore(Feature.ORE, belowZero, belowZero),
				ore(Feature.ORE, BiomeFilter.biome(), CountPlacement.of(8), belowZero),
				ore(Feature.ORE, CountPlacement.of(1), RandomOffsetPlacement.vertical(ConstantInt.of(1)), belowZero),
				ore(Feature.ORE, CountPlacement.of(4), HeightRangePlacement.of(ConstantHeight.of(VerticalAnchor.absolute(7)))),
				ore(Feature.ORE, HeightRangePlacement.uniform(VerticalAnchor.absolute(12), VerticalAnchor.absolute(5))))) {
			assertSame(feature.placement(), plan(feature, deep));
		}
	}
}
