package raccoonman.reterraforged.world.worldgen.feature.placement;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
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
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;

/** FTF 90555745, #187 and #154. Plan on first use of the actual registered top-level feature. */
public final class DynamicFeaturePlacement {
	// Identity keys, never hold the feature, its modifiers, registry or world in a cached plan.
	private static final ConcurrentMap<PlacedFeature, ConcurrentMap<Frame, Plan>> PLANS = new MapMaker().weakKeys().makeMap();
	static final Plan UNCHANGED = (original, generator) -> original;

	private DynamicFeaturePlacement() {}

	public static List<PlacementModifier> modifiers(PlacedFeature feature, List<PlacementModifier> original, PlacementContext context) {
		if (context.topFeature().orElse(null) != feature || original != feature.placement()
				|| original.stream().noneMatch(HeightRangePlacement.class::isInstance)) {
			return original;
		}
		var level = context.getLevel();
		if (!((Object) level.getLevel().getChunkSource().randomState() instanceof RTFRandomState state)) return original;
		GeneratorContext generator = state.generatorContext();
		if (generator == null) return original;

		var registries = level.registryAccess();
		var registry = registries.registryOrThrow(Registries.PLACED_FEATURE);
		var key = registry.getResourceKey(feature).orElse(null);
		if (key == null || registry.get(key) != feature) return original;
		// A data pack can override a minecraft: ID; only trust the vanilla pack itself to extend literal bounds.
		boolean vanilla = "minecraft".equals(key.location().getNamespace()) && registry.registrationInfo(key)
			.flatMap(info -> info.knownPackInfo()).map(KnownPack::isVanilla).orElse(false);
		int min = context.getMinGenY();
		int max = min + context.getGenDepth() - 1;
		// WorldGenerationContext takes the smaller depth, not the intersection when floors differ.
		// A clipped top would change below_top anchors, so delegate a mismatched frame wholesale.
		if (max < min || max >= level.getMaxBuildHeight()
				|| max >= context.generator().getMinY() + context.generator().getGenDepth()) return original;
		Frame frame = new Frame(min, max, context.generator().getSeaLevel(), key.location(), vanilla);
		Plan plan = PLANS.computeIfAbsent(feature, ignored -> new ConcurrentHashMap<>())
			.computeIfAbsent(frame, f -> classify(feature, f, registries));
		return plan.apply(original, generator);
	}

	static Plan classify(PlacedFeature feature, Frame frame, HolderLookup.Provider registries) {
		try {
			var configured = feature.feature().value();
			DynamicOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, registries);
			if (configured.feature() == Feature.ORE || configured.feature() == Feature.SCATTERED_ORE) {
				// Never let an unsupported ore fall through to the bottom..256 cave rule.
				return configured.config() instanceof OreConfiguration
					? DynamicOrePlacement.plan(feature.placement(), frame, ops) : UNCHANGED;
			}
			return CaveSurfacePlacement.plan(feature.placement(), frame, ops);
		} catch (RuntimeException | LinkageError unsupported) {
			// Custom codecs or unresolved registry references cannot establish a safe placement contract.
			return UNCHANGED;
		}
	}

	record Frame(int min, int max, int sea, ResourceLocation id, boolean vanilla) {}

	interface Plan {
		List<PlacementModifier> apply(List<PlacementModifier> original, GeneratorContext generator);
	}

	interface Positions {
		Stream<BlockPos> get(PlacementContext context, RandomSource random, BlockPos origin);
	}

	// These adapters are invocation-local, never registered or serialized.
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
