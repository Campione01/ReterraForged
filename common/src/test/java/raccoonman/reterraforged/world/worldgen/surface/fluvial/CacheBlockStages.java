package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.data.worldgen.SurfaceRuleData;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.SurfaceRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;
import raccoonman.reterraforged.world.worldgen.surface.StrataBiomeExclusions;
import raccoonman.reterraforged.world.worldgen.surface.rule.StrataRule;

/** The surface hooks and RTF decorators for an independently generated center chunk. */
final class CacheBlockStages {
	@FunctionalInterface
	private interface FixtureRule extends SurfaceRules.RuleSource {
		@Override
		default KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
			throw new UnsupportedOperationException("Test-only rule binding");
		}
	}

	private final GeneratorContext context;
	private final StrataTerrainFixture terrain;
	private final FixtureRule rules;

	CacheBlockStages(GeneratorContext context, StrataTerrainFixture terrain, StrataInputs inputs) {
		this.context = context;
		this.terrain = terrain;
		// StrataRule.apply asks the same before it makes its source.
		FixtureRule strata = sc -> StrataRule.isOn(context.preset) ? strata(inputs, sc, context.rockBeds()) : (x, y, z) -> null;
		var sequence = SurfaceRules.sequence(SurfaceRuleData.overworld(), strata);
		rules = sc -> FluvialSurfaceRule.wrap(sequence.apply(sc), context, sc.chunk, terrain.settings.defaultBlock(), sc.biomeGetter);
	}

	// JUnit has neither the mixed-in RandomState nor SurfaceSystem. Bind the real per-chunk Source
	// to the seeded preset layers. The vanilla-only biome registry contains no strata exclusions.
	private static SurfaceRules.SurfaceRule strata(StrataInputs inputs, SurfaceRules.Context sc, @Nullable RockBeds beds) {
		try {
			if (beds != null) {
				var ctor = Class.forName(StrataRule.class.getName() + "$BedSource").getDeclaredConstructor(StrataRule.class,
					SurfaceRules.Context.class, Noise.class, List.class, StrataBiomeExclusions.class, RockBeds.class);
				ctor.setAccessible(true);
				return (SurfaceRules.SurfaceRule) ctor.newInstance(inputs.rule, sc, inputs.selector, inputs.soils, null, beds);
			}
			var ctor = Class.forName(StrataRule.class.getName() + "$Source").getDeclaredConstructor(StrataRule.class,
				SurfaceRules.Context.class, Noise.class, List.class, StrataBiomeExclusions.class);
			ctor.setAccessible(true);
			return (SurfaceRules.SurfaceRule) ctor.newInstance(inputs.rule, sc, inputs.selector, inputs.layers, null);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError("Cannot bind the preset strata source", e);
		}
	}

	void surface(ProtoChunk chunk) {
		if (chunk.getPersistedStatus() != ChunkStatus.NOISE) throw new IllegalArgumentException("Expected NOISE");
		var stone = terrain.settings.defaultBlock();
		var state = terrain.randomState;
		var slot = (FluvialPlanSlot) chunk;
		WaterPlan seals;
		try {
			FluvialWaterPlacement.fillToFloors(chunk, context, stone);
			// Same production overload as MixinSurfaceSystem, with the missing RTFRandomState biome
			// source supplied explicitly. It gathers exact bed facts and retains plans with seals.
			FluvialWaterPlacement.place(chunk, terrain.biomeManager(chunk), context, stone, terrain.generator.getBiomeSource(),
				state.router(), state.sampler(), FluvialWaterPlacement.SamplerRegion.TERRABLENDER);
			terrain.surface(chunk, rules);
			seals = (WaterPlan) slot.reterraforged$waterPlan();
		} finally {
			slot.reterraforged$setWaterPlan(null);
		}
		if (seals != null) FluvialWaterPlacement.closeSeals(chunk, seals, stone);
		SurfaceErosion.apply(context, chunk, terrain.biomeManager(chunk), stone);
		chunk.setPersistedStatus(ChunkStatus.SURFACE);
	}

	void features(ProtoChunk chunk, StrataDecorators.Changed changed) {
		if (chunk.getPersistedStatus() != ChunkStatus.SURFACE) throw new IllegalArgumentException("Expected SURFACE");
		StrataDecorators.apply(context, chunk, terrain.biomeManager(chunk), terrain.generator, changed);
	}
}
