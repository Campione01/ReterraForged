package raccoonman.reterraforged.world.worldgen.feature.placement;

import java.util.List;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Stream;

import com.google.common.collect.MapMaker;
import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;

public final class DynamicFeaturePlacement {
	static final Plan UNCHANGED = (original, generator) -> original;
	// Weak keys use identity: two equal PlacedFeature records need not have the same registration.
	private final ConcurrentMap<PlacedFeature, Plan> plans = new MapMaker().weakKeys().makeMap();

	public static List<PlacementModifier> modifiers(PlacedFeature feature, List<PlacementModifier> original, PlacementContext context) {
		if (context.topFeature().orElse(null) != feature || original != feature.placement()) return original;
		var level = context.getLevel();
		// Far-view levels need not have a server level.
		if ((level instanceof WorldGenRegion || level instanceof ServerLevel)
				&& (Object) level.getLevel().getChunkSource().randomState() instanceof RTFRandomState state) {
			return modifiers(feature, original, context, state.generatorContext());
		}
		return original;
	}

	static List<PlacementModifier> modifiers(PlacedFeature feature, List<PlacementModifier> original, PlacementContext context,
			GeneratorContext generator) {
		if (generator != null && generator.preset.rulesVersion() >= WorldRules.FEATURE_HEIGHTS) {
			return generator.featurePlacements().apply(feature, original, context, generator);
		}
		return original;
	}

	private List<PlacementModifier> apply(PlacedFeature feature, List<PlacementModifier> original, PlacementContext context,
			GeneratorContext generator) {
		var plan = plans.get(feature);
		if (plan == null) {
			plan = resolve(feature, context, generator);
			var previous = plans.putIfAbsent(feature, plan);
			if (previous != null) plan = previous;
		}
		return plan.apply(original, generator);
	}

	private Plan resolve(PlacedFeature feature, PlacementContext context, GeneratorContext generator) {
		var modifiers = feature.placement();
		for (int i = 0; i < modifiers.size(); i++) {
			if (modifiers.get(i) instanceof HeightRangePlacement) return registeredPlan(feature, context, generator);
		}
		return UNCHANGED;
	}

	private Plan registeredPlan(PlacedFeature feature, PlacementContext context, GeneratorContext generator) {
		var level = context.getLevel();
		int min = context.getMinGenY();
		int max = min + context.getGenDepth() - 1;
		int sea = context.generator().getSeaLevel();
		var properties = generator.preset.world().properties;
		int groundMax = properties.airSections == 0 ? max : Math.min(max, WorldHeight.ground(properties) - 1);
		if (min == -64 && max == 319 && sea == 63 && groundMax == max) return UNCHANGED;
		// A clipped top would change below_top anchors when the two floors differ.
		if (max < min || max >= level.getMaxBuildHeight()
				|| max >= context.generator().getMinY() + context.generator().getGenDepth()) return UNCHANGED;

		var registries = level.registryAccess();
		var registry = registries.registryOrThrow(Registries.PLACED_FEATURE);
		var key = registry.getResourceKey(feature).orElse(null);
		if (key == null || registry.get(key) != feature) return UNCHANGED;
		// Data packs can replace minecraft: entries with narrower bounds.
		boolean vanilla = "minecraft".equals(key.location().getNamespace()) && registry.registrationInfo(key)
			.flatMap(info -> info.knownPackInfo()).map(KnownPack::isVanilla).orElse(false);
		// Keep the same attempts and random draws in the rock, including the last cave band.
		return classify(feature, new Frame(min, groundMax, sea, key.location(), vanilla, groundMax < max), registries, plans);
	}

	static Plan classify(PlacedFeature feature, Frame frame, HolderLookup.Provider registries) {
		return classify(feature, frame, registries, null);
	}

	private static Plan classify(PlacedFeature feature, Frame frame, HolderLookup.Provider registries,
			ConcurrentMap<PlacedFeature, Plan> plans) {
		try {
			var configured = feature.feature().value();
			DynamicOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, registries);
			if (configured.feature() == Feature.ORE || configured.feature() == Feature.SCATTERED_ORE) {
				return configured.config() instanceof OreConfiguration
					? DynamicOrePlacement.plan(feature.placement(), frame, ops) : UNCHANGED;
			}
			return CaveSurfacePlacement.plan(feature.placement(), frame, ops);
		} catch (RuntimeException | LinkageError unsupported) {
			// Concurrent first reads can both reach the codec. Only the publisher reports the failure.
			if (plans == null || plans.putIfAbsent(feature, UNCHANGED) == null) {
				RTFCommon.LOGGER.warn("Keeping the original placement for {} because its height plan failed", frame.id(), unsupported);
			}
			return UNCHANGED;
		}
	}

	record Frame(int min, int max, int sea, ResourceLocation id, boolean vanilla, boolean airAbove) {
		Frame(int min, int max, int sea, ResourceLocation id, boolean vanilla) {
			this(min, max, sea, id, vanilla, false);
		}
	}

	interface Plan {
		List<PlacementModifier> apply(List<PlacementModifier> original, GeneratorContext generator);
	}

	interface Positions {
		Stream<BlockPos> get(PlacementContext context, RandomSource random, BlockPos origin);
	}

	static PlacementModifier adapt(PlacementModifier original, Positions positions) {
		return new PlacementModifier() {
			@Override
			public Stream<BlockPos> getPositions(PlacementContext context, RandomSource random, BlockPos origin) {
				return positions.get(context, random, origin);
			}

			@Override
			public PlacementModifierType<?> type() {
				return original.type();
			}
		};
	}
}
