package raccoonman.reterraforged.world.worldgen.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.SurfaceRuleData;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.placement.CaveSurface;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;

class RockDepthsTest {
	private static WorldGenerationContext heights;
	private static Holder.Reference<Biome> plains, forest, desert;
	private static SurfaceRules.RuleSource block;

	@BeforeAll
	static void setup() {
		TestContexts.bootstrapMinecraft();
		var registry = VanillaRegistries.createLookup();
		var biomes = registry.lookupOrThrow(Registries.BIOME);
		plains = biomes.getOrThrow(Biomes.PLAINS);
		forest = biomes.getOrThrow(Biomes.FOREST);
		desert = biomes.getOrThrow(Biomes.DESERT);
		var settings = registry.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(plains), Holder.direct(settings.value()));
		heights = new WorldGenerationContext(generator, LevelHeightAccessor.create(-64, 384));
		block = SurfaceRules.state(Blocks.CLAY.defaultBlockState());
	}

	@Test
	void nestedSequencesHaveIndependentFloorAndCeilingLimitsPerBiome() throws ReflectiveOperationException {
		var tree = new RockRuleTree(heights, new RockDepths.NoiseBounds(1, 1));
		var face = SurfaceRules.ifTrue(SurfaceRules.stoneDepthCheck(2, false, CaveSurface.FLOOR), block);
		var ceiling = SurfaceRules.ifTrue(SurfaceRules.stoneDepthCheck(1, false, CaveSurface.CEILING), block);
		var mask = tree.rule(SurfaceRules.sequence(SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.PLAINS),
			SurfaceRules.sequence(face, ceiling)), SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.FOREST), block),
			SurfaceRuleData.overworld()));
		assertEquals(8, tree.first);
		var table = new RockDepths(List.of(Biomes.PLAINS, Biomes.FOREST, Biomes.DESERT), mask);
		assertEquals(1, table.always);
		assertEquals(1, table.byDepth);
		assertEquals(1, table.never);
		assertFalse(table.skips(plains, 3, 40));
		assertFalse(table.skips(plains, 40, 2));
		assertTrue(table.skips(plains, 4, 3));
		assertTrue(table.skips(desert, 1, 1));
		assertFalse(table.skips(forest, 130, 130));
		assertFalse(table.skips(Holder.direct(plains.value()), 40, 40));
	}

	@Test
	void noiseRangeIncludesBothExtremesAndTheOneBasedDepth() {
		var noise = new RockDepths.NoiseBounds(2, 3);
		// Surface reaches 8. Both ±5 secondary ranges must allow values beyond the nominal end.
		assertEquals(new RockDepths.Reach(33, 0), noise.stone(CaveSurface.FLOOR, 14, true, 5));
		assertEquals(new RockDepths.Reach(0, 6), noise.stone(CaveSurface.CEILING, 0, false, -5));
		assertEquals(RockDepths.ALWAYS, noise.stone(CaveSurface.FLOOR, Integer.MAX_VALUE, true, 0));
	}

	@Test
	void thinShelvesCanSatisfyBothTests() {
		var both = new RockDepths.Both(new RockDepths.Reach(2, 0), new RockDepths.Reach(0, 3));
		var table = new RockDepths(List.of(Biomes.PLAINS), both);
		assertFalse(table.skips(plains, 2, 3));
		assertTrue(table.skips(plains, 3, 4));
	}

	@Test
	void namespaceAndSharedPrefixBothGetAVote() {
		var branch = new RockDepths.Namespaces(Map.of("minecraft", new RockDepths.Keys(Set.of(Biomes.FOREST), false)));
		var prefix = new RockDepths.Keys(Set.of(Biomes.PLAINS), false);
		var table = new RockDepths(List.of(Biomes.PLAINS, Biomes.FOREST, Biomes.DESERT), new RockDepths.Any(List.of(branch, prefix)));
		assertFalse(table.skips(plains, 42, 42));
		assertFalse(table.skips(forest, 42, 42));
		assertTrue(table.skips(desert, 42, 42));
	}

	@Test
	void anUnknownLeafKeepsItsBiomeEvenBehindNoiseOrHeight() throws ReflectiveOperationException {
		var tree = new RockRuleTree(heights, new RockDepths.NoiseBounds(1, 1));
		var unknown = new SurfaceRules.RuleSource() {
			@Override public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
				return (x, y, z) -> y == 32 ? Blocks.GLASS.defaultBlockState() : null;
			}
			@Override public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
				throw new UnsupportedOperationException();
			}
		};
		for (var condition : List.of(SurfaceRules.noiseCondition(Noises.SURFACE, 0.75),
				SurfaceRules.yBlockCheck(VerticalAnchor.absolute(20), 1), SurfaceRules.not(SurfaceRules.hole()))) {
			var test = SurfaceRules.ifTrue(SurfaceRules.not(SurfaceRules.isBiome(Biomes.PLAINS)), SurfaceRules.ifTrue(condition, unknown));
			assertEquals(RockDepths.NEVER, tree.rule(test).at(Biomes.PLAINS));
			assertEquals(RockDepths.ALWAYS, tree.rule(test).at(Biomes.FOREST));
		}
	}
}
