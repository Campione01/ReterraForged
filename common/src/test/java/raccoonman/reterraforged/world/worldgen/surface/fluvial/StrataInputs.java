package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static net.minecraft.core.registries.BuiltInRegistries.BLOCK;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.PackOutput;
import net.minecraft.data.tags.VanillaBlockTagsProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagBuilder;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.data.worldgen.preset.PresetSurfaceRuleData;
import raccoonman.reterraforged.data.worldgen.tags.RTFBlockTagsProvider;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.rule.StrataRule;

/** One serial JUnit scope, including the erosion pass. The block registry is global. */
final class StrataInputs implements AutoCloseable {
	final StrataRule rule;
	final Noise selector;
	final List<List<StrataRule.Layer>> layers;
	/** What a world with rock beds has of them. */
	final List<List<StrataRule.Layer>> soils;

	private final Field registryTags;
	private final Map<TagKey<Block>, List<Holder<Block>>> previous = new IdentityHashMap<>();
	private Object previousSets;

	@SuppressWarnings("unchecked")
	StrataInputs(GeneratorContext ctx, RandomState state) {
		boolean ready = false;
		try {
			var makeRule = PresetSurfaceRuleData.class.getDeclaredMethod("makeStrataRule", HolderGetter.class);
			makeRule.setAccessible(true);
			rule = (StrataRule) makeRule.invoke(null, ctx.noiseLookup);
			// MixinRandomState.seed on an owned router and MixinSurfaceSystem.getOrCreateStrata.
			selector = Noises.shiftSeed(rule.selector().value(), ctx.seed.root());
			var random = state.getOrCreateRandomFactory(RTFCommon.location("geology")).fromHashOf(rule.name());
			var generate = StrataRule.class.getDeclaredMethod("generateStrata", RandomSource.class);
			generate.setAccessible(true);

			var generated = generatedTags(ctx);
			registryTags = MappedRegistry.class.getDeclaredField("tags");
			registryTags.setAccessible(true);
			BLOCK.getTags().forEach(pair -> previous.put(pair.getFirst(), pair.getSecond().stream().toList()));
			var bindings = new IdentityHashMap<>(previous);
			bindings.putAll(generated);
			previousSets = registryTags.get(BLOCK);
			BLOCK.bindTags(bindings);
			generated.forEach((tag, members) -> {
				if (!BLOCK.getTag(tag).orElseThrow().stream().toList().equals(members) || members.stream().anyMatch(h -> !h.is(tag))) {
					throw new AssertionError("Incorrect material order or reverse binding for " + tag);
				}
			});
			layers = (List<List<StrataRule.Layer>>) generate.invoke(rule, random);
			var generateSoils = StrataRule.class.getDeclaredMethod("generateSoils", RandomSource.class);
			generateSoils.setAccessible(true);
			soils = (List<List<StrataRule.Layer>>) generateSoils.invoke(rule, state.getOrCreateRandomFactory(RTFCommon.location("geology")).fromHashOf(rule.name()));
			ready = true;
		} catch (ReflectiveOperationException e) {
			throw new AssertionError("Cannot initialize the preset strata rule", e);
		} finally {
			if (!ready) close();
		}
	}

	// Only invoke the providers' builder phase. TagLoader resolves #minecraft:dirt and preserves material order.
	private static Map<TagKey<Block>, List<Holder<Block>>> generatedTags(GeneratorContext ctx) {
		HolderLookup.Provider registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
		var lookup = CompletableFuture.completedFuture(registries);
		var output = new PackOutput(Path.of("."));
		Map<TagKey<Block>, TagBuilder> requested = new LinkedHashMap<>();
		new RTFBlockTagsProvider(ctx.preset, output, lookup) {
			void collect() {
				addTags(registries);
				for (var tag : List.of(RTFBlockTags.SOIL, RTFBlockTags.SEDIMENT, RTFBlockTags.CLAY, RTFBlockTags.ROCK, RTFBlockTags.ERODIBLE)) {
					requested.put(tag, getOrCreateRawBuilder(tag));
				}
			}
		}.collect();
		new VanillaBlockTagsProvider(output, lookup) {
			void collect() {
				addTags(registries);
				for (var tag : List.of(BlockTags.DIRT, BlockTags.BASE_STONE_OVERWORLD)) {
					requested.put(tag, getOrCreateRawBuilder(tag));
				}
			}
		}.collect();

		Map<ResourceLocation, List<TagLoader.EntryWithSource>> entries = new LinkedHashMap<>();
		requested.forEach((tag, builder) -> entries.put(tag.location(), builder.build().stream()
			.map(entry -> new TagLoader.EntryWithSource(entry, tag.location().getNamespace())).toList()));
		var resolved = new TagLoader<Holder<Block>>(BLOCK::getHolder, Registries.tagsDirPath(Registries.BLOCK)).build(entries);
		Map<TagKey<Block>, List<Holder<Block>>> result = new LinkedHashMap<>();
		for (var tag : requested.keySet()) {
			var values = resolved.get(tag.location());
			if (values == null || values.isEmpty()) throw new AssertionError("Missing block tag " + tag);
			result.put(tag, List.copyOf(values));
		}
		return result;
	}

	@Override
	public void close() {
		if (previousSets == null) return;
		try {
			// bindTags alone keeps newly created names. Restore the old named sets first, then their members
			// and all reverse Holder.Reference memberships (also when construction failed after binding).
			registryTags.set(BLOCK, previousSets);
			BLOCK.bindTags(previous);
			if (BLOCK.getTagNames().count() != previous.size() || BLOCK.getTags().anyMatch(pair ->
					!pair.getSecond().stream().toList().equals(previous.get(pair.getFirst())))) {
				throw new AssertionError("Block tag names or members changed across the strata fixture");
			}
			previousSets = null;
		} catch (IllegalAccessException e) {
			throw new AssertionError("Cannot restore block tags", e);
		}
	}
}
