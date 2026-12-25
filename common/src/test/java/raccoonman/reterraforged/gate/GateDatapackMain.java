package raccoonman.reterraforged.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import com.mojang.serialization.Codec;
import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.CachedOutput;
import net.minecraft.data.DataProvider;
import net.minecraft.data.PackOutput;
import net.minecraft.data.metadata.PackMetadataGenerator;
import net.minecraft.data.worldgen.placement.PlacementUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.PresetPlacedFeatures;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.tags.RTFBlockTagsProvider;
import raccoonman.reterraforged.data.worldgen.tags.RTFDensityFunctionTagsProvider;
import raccoonman.reterraforged.registries.RTFBuiltInRegistries;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.feature.placement.RTFPlacementModifiers;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.structure.rule.StructureRule;

/**
 * Child-JVM half of gate G1's datapack check. It registers RTF's content types the way the mod loader does (into the vanilla
 * built-in registries, which a test JVM has already frozen), so it runs in its own JVM and never changes the registries other
 * tests see. Writes one "path sha256 bytes" line per datapack file to the file named by its argument.
 */
@SuppressWarnings({ "removal", "deprecation" })
public final class GateDatapackMain {
	private GateDatapackMain() {}

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		bootstrapRtfContent();
		Map<String, String> entries = new TreeMap<>();
		Path export = args.length > 1 ? Path.of(args[1]) : null;
		try (CloseableResourceManager resources = vanillaData()) {
			RegistryAccess.Frozen registries = registries(resources);
			for (CellTileGateTest.Fixture fixture : CellTileGateTest.PRESETS) {
				datapack(fixture.name(), fixture.preset().get(), registries, entries,
						fixture.name().equals("rtf_default") ? export : null);
			}
		}
		StringBuilder text = new StringBuilder();
		entries.forEach((key, value) -> text.append(key).append(' ').append(value).append('\n'));
		Files.writeString(Path.of(args[0]), text, StandardCharsets.UTF_8);
		System.exit(0);
	}

	/** The data of the game alone. The caller closes it. */
	public static CloseableResourceManager vanillaData() {
		PackRepository packs = ServerPacksSource.createVanillaTrustedRepository();
		packs.reload();
		packs.setSelected(List.of("vanilla"));
		return new MultiPackResourceManager(PackType.SERVER_DATA, packs.openAllSelected());
	}

	/** The view CreateWorldScreen hands to the preset editor: static and worldgen layers. */
	public static RegistryAccess.Frozen registries(ResourceManager resources) {
		LayeredRegistryAccess<RegistryLayer> layers = RegistryLayer.createRegistryAccess();
		RegistryAccess.Frozen loaded = RegistryDataLoader.load(resources, layers.getAccessForLoading(RegistryLayer.WORLDGEN), RegistryDataLoader.WORLDGEN_REGISTRIES);
		// The mod loader adds RTF's data registries to the worldgen layer, empty in the vanilla pack. Vanilla code would
		// read them from the vanilla folders (no namespace prefix without NeoForge), so they are added empty here.
		List<Registry<?>> all = new ArrayList<>();
		loaded.registries().forEach(entry -> all.add(entry.value()));
		for (ResourceKey<? extends Registry<?>> key : List.of(RTFRegistries.NOISE, RTFRegistries.PRESET, RTFRegistries.STRUCTURE_RULE)) {
			all.add(emptyFrozen(key));
		}
		RegistryAccess.Frozen worldgen = new RegistryAccess.ImmutableRegistryAccess(all).freeze();
		return layers.replaceFrom(RegistryLayer.WORLDGEN, worldgen).getAccessForLoading(RegistryLayer.DIMENSIONS);
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private static Registry<?> emptyFrozen(ResourceKey<? extends Registry<?>> key) {
		MappedRegistry registry = new MappedRegistry((ResourceKey) key, Lifecycle.stable());
		return registry.freeze();
	}

	/** After the game's own bootstrap, once in a JVM. */
	public static void bootstrapRtfContent() throws ReflectiveOperationException {
		Field frozen = MappedRegistry.class.getDeclaredField("frozen");
		frozen.setAccessible(true);
		List<MappedRegistry<?>> reopened = new ArrayList<>();
		for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
			if (registry instanceof MappedRegistry<?> mapped && frozen.getBoolean(mapped)) {
				frozen.setBoolean(mapped, false);
				reopened.add(mapped);
			}
		}
		RTFCommon.bootstrap();
		for (MappedRegistry<?> registry : reopened) {
			registry.freeze();
		}
		for (Registry<?> registry : List.of(RTFBuiltInRegistries.NOISE_TYPE, RTFBuiltInRegistries.DOMAIN_TYPE, RTFBuiltInRegistries.CURVE_FUNCTION_TYPE,
				RTFBuiltInRegistries.CHANCE_MODIFIER_TYPE, RTFBuiltInRegistries.TEMPLATE_PLACEMENT_TYPE, RTFBuiltInRegistries.TEMPLATE_DECORATOR_TYPE,
				RTFBuiltInRegistries.STRUCTURE_RULE_TYPE)) {
			registry.freeze();
		}
	}

	static void datapack(String name, Preset preset, RegistryAccess registries, Map<String, String> entries, Path export) {
		Path root = export == null ? Path.of("rtf-gate-datapack") : export;
		PackOutput output = new PackOutput(root);
		Map<String, String> files = new ConcurrentHashMap<>();
		CachedOutput capture = (path, bytes, hash) -> {
			files.put(root.relativize(path).toString().replace('\\', '/'), "sha256=" + sha256(bytes) + " bytes=" + bytes.length);
			if (export != null) {
				Files.createDirectories(path.getParent());
				Files.write(path, bytes);
			}
		};
		HolderLookup.Provider patch = preset.buildPatch(registries);
	assertSwampTreePlacement(name, preset, patch);
		assertStableOverworld(registries, patch);
		CompletableFuture<HolderLookup.Provider> lookup = CompletableFuture.completedFuture(patch);

		Map<ResourceKey<? extends Registry<?>>, Codec<?>> codecs = new ConcurrentHashMap<>();
		RegistryDataLoader.WORLDGEN_REGISTRIES.forEach(data -> codecs.put(data.key(), data.elementCodec()));
		RegistryDataLoader.DIMENSION_REGISTRIES.forEach(data -> codecs.put(data.key(), data.elementCodec()));
		codecs.put(RTFRegistries.NOISE, Noise.DIRECT_CODEC);
		codecs.put(RTFRegistries.STRUCTURE_RULE, StructureRule.DIRECT_CODEC);
		codecs.put(RTFRegistries.PRESET, Preset.DIRECT_CODEC);

		List<CompletableFuture<?>> writes = new ArrayList<>();
		// As the platform registry provider: only the datapack registries (vanilla worldgen plus RTF's) are written.
		codecs.forEach((key, codec) -> writes.add(writeRegistry(capture, output, patch, key, codec)));
		writes.add(new RTFDensityFunctionTagsProvider(output, lookup).run(capture));
		writes.add(new RTFBlockTagsProvider(preset, output, lookup).run(capture));
		writes.add(PackMetadataGenerator.forFeaturePack(output, Component.translatable(RTFTranslationKeys.PRESET_METADATA_DESCRIPTION)).run(capture));
		CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)).join();
		files.forEach((path, value) -> entries.put("datapack/" + name + "/" + path, value));
		entries.put("datapack/" + name + "/#files", "count=" + files.size());
	}

	private static void assertStableOverworld(RegistryAccess registries, HolderLookup.Provider patch) {
		var overworld = patch.lookupOrThrow(Registries.LEVEL_STEM).getOrThrow(LevelStem.OVERWORLD).value();
		var dimensions = new LinkedHashMap<>(WorldPresets.createNormalWorldDimensions(registries).dimensions());
		dimensions.put(LevelStem.OVERWORLD, overworld);
		var empty = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable()).freeze();
		assertSame(Lifecycle.stable(), new WorldDimensions(dimensions).bake(empty).lifecycle(),
				"three-stem bake lifecycle must be stable");
		var generator = assertInstanceOf(NoiseBasedChunkGenerator.class, overworld.generator());
		assertTrue(generator.generatorSettings().is(NoiseGeneratorSettings.OVERWORLD), "the Overworld uses the vanilla noise settings key");
	}

	private static void assertSwampTreePlacement(String name, Preset preset, HolderLookup.Provider patch) {
		var feature = patch.lookupOrThrow(Registries.PLACED_FEATURE).get(PresetPlacedFeatures.SWAMP_TREES);
		if (!preset.miscellaneous().customBiomeFeatures) {
			assertFalse(feature.isPresent(), "swamp trees require custom biome features");
			System.out.println("Swamp placement " + name + ": absent as configured");
			return;
		}
		var placement = feature.orElseThrow().value().placement();
		assertEquals(4, placement.size(), "swamp tree placement chain length");
		assertSame(RTFPlacementModifiers.LEGACY_COUNT_EXTRA, placement.getFirst().type(), "swamp tree count first");
		var count = PlacementModifier.CODEC.encodeStart(JsonOps.INSTANCE, placement.getFirst()).getOrThrow().getAsJsonObject();
		assertEquals(5, count.get("count").getAsInt(), "swamp tree base count");
		assertEquals(0.25F, count.get("extra_chance").getAsFloat(), "swamp tree extra chance");
		assertEquals(1, count.get("extra_count").getAsInt(), "swamp tree extra count");
		assertEquals(List.of(InSquarePlacement.spread(), PlacementUtils.HEIGHTMAP, BiomeFilter.biome()),
				placement.subList(1, 4), "swamp tree scatter before heightmap and biome filter");
		System.out.println("Swamp placement " + name + ": four modifiers verified");
	}

	/** Writes what the preset has in this registry as files of a data pack. */
	@SuppressWarnings("unchecked")
	public static <T> CompletableFuture<?> writeRegistry(CachedOutput capture, PackOutput output, HolderLookup.Provider patch, ResourceKey<? extends Registry<?>> key, Codec<?> codec) {
		ResourceKey<? extends Registry<T>> typed = (ResourceKey<? extends Registry<T>>) key;
		List<HolderLookup.RegistryLookup<T>> lookups = patch.lookup(typed).stream().toList();
		if (lookups.isEmpty() || lookups.get(0).listElements().findAny().isEmpty()) {
			return CompletableFuture.completedFuture(null);
		}
		if (codec == null) {
			throw new IllegalStateException("The preset patch has entries in registry " + key.location() + " without an element codec in this gate");
		}
		PackOutput.PathProvider paths = output.createRegistryElementsPathProvider(typed);
		List<CompletableFuture<?>> writes = new ArrayList<>();
		lookups.get(0).listElements().forEach(holder ->
			writes.add(DataProvider.saveStable(capture, patch, (Codec<T>) codec, holder.value(), paths.json(holder.key().location()))));
		return CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new));
	}

	static String sha256(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
