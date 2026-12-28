package raccoonman.reterraforged.world.worldgen.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.SurfaceRuleData;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.LevelHeightAccessor;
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

class DeepRockTest {
	private static WorldGenerationContext heights;
	private static SurfaceRules.RuleSource block;

	@BeforeAll
	static void setup() {
		TestContexts.bootstrapMinecraft();
		var registry = VanillaRegistries.createLookup();
		var plains = registry.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
		var settings = registry.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(plains), Holder.direct(settings.value()));
		heights = new WorldGenerationContext(generator, LevelHeightAccessor.create(-64, 384));
		block = SurfaceRules.state(Blocks.CLAY.defaultBlockState());
	}

	@Test
	void lastGradientEndsTheLowerExclusion() throws ReflectiveOperationException {
		assertEquals(8, DeepRock.threshold(List.of(SurfaceRuleData.overworld()), heights));
		var bedrock = SurfaceRules.verticalGradient("bedrock_floor", VerticalAnchor.bottom(), VerticalAnchor.aboveBottom(5));
		var reversed = SurfaceRules.verticalGradient("reversed", VerticalAnchor.absolute(17), VerticalAnchor.absolute(5));
		assertEquals(-59, DeepRock.threshold(List.of(SurfaceRules.ifTrue(bedrock, block)), heights));
		assertEquals(18, DeepRock.threshold(List.of(SurfaceRules.ifTrue(reversed, block)), heights));
		assertEquals(DeepRock.UNKNOWN, DeepRock.threshold(List.of(SurfaceRules.ifTrue(SurfaceRules.not(bedrock), block)), heights));
	}

	@Test
	void withoutGradientsOnlyThePreliminaryMinimumMatters() throws ReflectiveOperationException {
		var above = SurfaceRules.abovePreliminarySurface();
		var twice = SurfaceRules.not(SurfaceRules.not(above));
		var bands = SurfaceRules.ifTrue(above, SurfaceRules.bandlands());
		assertEquals(Integer.MIN_VALUE, DeepRock.threshold(List.of(SurfaceRules.sequence(bands, SurfaceRules.ifTrue(twice, block))), heights));
		assertEquals(DeepRock.UNKNOWN, DeepRock.threshold(List.of(SurfaceRules.bandlands()), heights));
		assertEquals(DeepRock.UNKNOWN, DeepRock.threshold(List.of(SurfaceRules.ifTrue(SurfaceRules.not(above), block)), heights));
	}

	@Test
	void conditionsThatCanHoldUnderTheMinimumDoNotProveABypass() throws ReflectiveOperationException {
		for (var condition : List.of(
				SurfaceRules.stoneDepthCheck(0, false, CaveSurface.CEILING),
				SurfaceRules.stoneDepthCheck(2, true, 30, CaveSurface.FLOOR),
				SurfaceRules.waterBlockCheck(0, 0), SurfaceRules.waterStartCheck(1, 2),
				SurfaceRules.yBlockCheck(VerticalAnchor.absolute(12), 0),
				SurfaceRules.yStartCheck(VerticalAnchor.aboveBottom(5), -1),
				SurfaceRules.isBiome(Biomes.BADLANDS), SurfaceRules.noiseCondition(Noises.SURFACE, 0.1, 0.9),
				SurfaceRules.steep(), SurfaceRules.hole(), SurfaceRules.temperature(), new ForeignCondition())) {
			var arm = SurfaceRules.ifTrue(condition, block);
			assertEquals(DeepRock.UNKNOWN, DeepRock.threshold(List.of(arm), heights));
			assertEquals(Integer.MIN_VALUE, DeepRock.threshold(List.of(SurfaceRules.ifTrue(SurfaceRules.abovePreliminarySurface(), arm)), heights));
		}
	}

	@Test
	void reachableForeignRuleKeepsTheWalk() throws ReflectiveOperationException {
		var foreign = new SurfaceRules.RuleSource() {
			@Override public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
				return (x, y, z) -> y == 32 ? Blocks.GLASS.defaultBlockState() : null;
			}
			@Override public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
				throw new UnsupportedOperationException();
			}
		};
		assertEquals(DeepRock.UNKNOWN, DeepRock.threshold(List.of(SurfaceRules.sequence(SurfaceRuleData.overworld(), foreign)), heights));
	}

	private static final class ForeignCondition implements SurfaceRules.ConditionSource {
		@Override public SurfaceRules.Condition apply(SurfaceRules.Context context) {
			return () -> true;
		}
		@Override public KeyDispatchDataCodec<? extends SurfaceRules.ConditionSource> codec() {
			throw new UnsupportedOperationException();
		}
	}
}
