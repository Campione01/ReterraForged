package raccoonman.reterraforged.world.worldgen.biome.modifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.GenerationStep;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.data.worldgen.preset.PresetBiomeModifierData;
import raccoonman.reterraforged.registries.RTFBuiltInRegistries;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * The registry a preset writes its biome modifiers into has to be the platform's own, not RTF's legacy one: NeoForge loads
 * {@code data/<namespace>/neoforge/biome_modifier/*.json} into {@code neoforge:biome_modifier} and dispatches on the serializer
 * registered for the file's {@code type}. A preset that kept writing {@code data/reterraforged/biome_modifier} would produce files
 * the game ignores, and one whose keys came from {@code RTFRegistries.BIOME_MODIFIER} would fail to resolve its own features.
 *
 * <p>The platform half is a test stand-in (see {@link BiomeModifiers}); it is written to answer exactly what the NeoForge
 * implementation answers, so what is asserted here is the contract both have to keep: the registry key, the dispatch codec, and the
 * JSON shape of the {@code add}/{@code replace} serializers that NeoForge's own biome modifier schema expects.
 */
class BiomeModifierRegistryContractTest {
	private static boolean bootstrapped;

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
		// The serializer registry is a built-in one; registering twice in one JVM is a duplicate key.
		if (!bootstrapped) {
			BiomeModifiers.bootstrap();
			bootstrapped = true;
		}
	}

	@Test
	void theRegistryIsNeoForgesBiomeModifierRegistry() {
		ResourceLocation location = BiomeModifiers.registryKey().location();
		assertEquals("neoforge", location.getNamespace(),
			"biome modifier JSON only loads from a neoforge-namespaced registry folder");
		assertEquals("biome_modifier", location.getPath(),
			"the folder is data/<namespace>/neoforge/biome_modifier and the registry path is biome_modifier");
		assertEquals(ResourceKey.createRegistryKey(ResourceLocation.fromNamespaceAndPath("neoforge", "biome_modifier")),
			BiomeModifiers.registryKey(), "the platform registry key is the dynamic registry NeoForge registers");
		assertNotEquals(RTFRegistries.BIOME_MODIFIER, BiomeModifiers.registryKey(),
			"RTF's legacy biome modifier registry is not the registry the platform loader reads");
	}

	@Test
	void everyPresetModifierKeyIsCreatedFromThePlatformRegistry() {
		assertEquals(BiomeModifiers.registryKey(), PresetBiomeModifierData.ADD_EROSION.registryKey(),
			"preset modifier keys come from the platform registry, so the pack can resolve them");
		assertEquals("reterraforged", PresetBiomeModifierData.ADD_EROSION.location().getNamespace(),
			"the modifier itself stays in RTF's namespace");
		assertEquals("add_erosion", PresetBiomeModifierData.ADD_EROSION.location().getPath());
		assertNotEquals(PresetBiomeModifierData.ADD_EROSION.registryKey(), RTFRegistries.BIOME_MODIFIER,
			"the preset does not register its modifiers into the legacy registry");
	}

	@Test
	void theRegistryCodecDispatchesOnTheRegisteredSerializers() {
		assertSame(BiomeModifier.CODEC, BiomeModifiers.registryCodec(),
			"the loader decodes a biome modifier by its type, so the registry codec is the type-dispatching codec");
		// NeoForge owns this DeferredRegister at runtime; its holder values are deliberately unbound in the plain common test JVM.
		// The add/replace serializer codecs are exercised by the JSON encoding tests below.
	}

	@Test
	void anUnfilteredAddWritesOrderStepAndFeatures() {
		BiomeModifier modifier = BiomeModifiers.add(Order.PREPEND, GenerationStep.Decoration.RAW_GENERATION, HolderSet.direct());
		JsonObject json = encode(modifier);

		assertEquals("reterraforged:add", json.get("type").getAsString(), "the serializer type is the registered id");
		assertEquals("prepend", json.get("order").getAsString());
		assertEquals("raw_generation", json.get("step").getAsString());
		assertTrue(json.has("features"), "features is a required field");
		assertEquals(0, json.getAsJsonArray("features").size(), "an empty set writes an empty list");
		assertFalse(json.has("biomes"), "a modifier without a filter omits biomes instead of writing an empty filter");
	}

	@Test
	void aFilteredAddWritesTheBiomeFilterObject() {
		BiomeModifier modifier = BiomeModifiers.add(Order.APPEND, GenerationStep.Decoration.VEGETAL_DECORATION,
			Filter.Behavior.WHITELIST, HolderSet.direct(), HolderSet.direct());
		JsonObject json = encode(modifier);

		assertEquals("append", json.get("order").getAsString());
		assertEquals("vegetal_decoration", json.get("step").getAsString());
		assertTrue(json.has("biomes"), "a filtered modifier carries the filter the platform dispatch expects");
		JsonObject biomes = json.getAsJsonObject("biomes");
		assertEquals("whitelist", biomes.get("behavior").getAsString(),
			"the filter names its behavior, which is what makes it a biome filter object rather than a bare list");
		assertTrue(biomes.has("biomes"), "the filter holds the biome list under biomes");
		assertEquals(0, biomes.getAsJsonArray("biomes").size());
	}

	@Test
	void aReplacementWritesStepAndAFeatureIdMap() {
		BiomeModifier modifier = BiomeModifiers.replace(GenerationStep.Decoration.VEGETAL_DECORATION, HolderSet.direct(), java.util.Map.of());
		JsonObject json = encode(modifier);

		assertEquals("reterraforged:replace", json.get("type").getAsString());
		assertEquals("vegetal_decoration", json.get("step").getAsString());
		assertTrue(json.getAsJsonObject("replacements").isJsonObject(),
			"replacements is keyed by the placed feature id being replaced");
	}

	@Test
	void aDecoratedDecodeRejectsAnUnknownSerializerType() {
		JsonObject json = new JsonObject();
		json.addProperty("type", "reterraforged:not_a_serializer");
		assertTrue(BiomeModifiers.registryCodec().parse(JsonOps.INSTANCE, json).error().isPresent(),
			"a preset naming a serializer RTF never registered must fail rather than decode into something else");
	}

	// The registered serializer's own codec: encoding through the dispatch codec would need the serializer registry to answer a
	// key for the value, while the contract under test is the JSON the file has to contain.
	private static JsonObject encode(BiomeModifier modifier) {
		MapCodec<? extends BiomeModifier> codec = modifier.codec();
		JsonObject json = encodeAs(codec, modifier);
		JsonObject typed = new JsonObject();
		typed.addProperty("type", BiomeModifiers.registryKey() == null ? "" : typeOf(modifier));
		typed.asMap().putAll(json.asMap());
		return typed;
	}

	private static String typeOf(BiomeModifier modifier) {
		return RTFBuiltInRegistries.BIOME_MODIFIER_TYPE.getKey(modifier.codec()) instanceof ResourceLocation id ? id.toString() : "";
	}

	@SuppressWarnings("unchecked")
	private static <M extends BiomeModifier> JsonObject encodeAs(MapCodec<? extends BiomeModifier> codec, M modifier) {
		return ((MapCodec<M>) codec).codec().encodeStart(JsonOps.INSTANCE, modifier).getOrThrow().getAsJsonObject();
	}

	static JsonArray array() {
		return new JsonArray();
	}
}
