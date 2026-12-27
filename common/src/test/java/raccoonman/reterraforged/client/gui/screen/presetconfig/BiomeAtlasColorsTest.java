package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import raccoonman.reterraforged.client.gui.screen.presetconfig.BiomeAtlasColors.Kind;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

/** The colours of the view of the biomes: by the kind of land that their tags and their climate tell, for the biomes of any mod. */
class BiomeAtlasColorsTest {
	private static final Levels LEVELS = new Levels(256, 63);
	private static final int NONE = -1;
	private static final MappedRegistry<Biome> BIOMES = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
	private static final Map<TagKey<Biome>, List<Holder<Biome>>> TAGS = new HashMap<>();
	/** What each biome has to be. */
	private static final Map<ResourceKey<Biome>, Kind> KINDS = new HashMap<>();
	private static BiomeAtlasColors colors;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		// Those of the game with its tags, then some that only a mod would have.
		add(Kind.SNOWY_FOREST, "minecraft:snowy_taiga", -0.5F, true, "minecraft:is_taiga", "c:is_snowy");
		add(Kind.SNOWY_FOREST, "minecraft:grove", -0.2F, true, "minecraft:is_mountain", "minecraft:is_forest", "c:is_tree/coniferous", "c:is_snowy");
		add(Kind.SNOW, "minecraft:snowy_plains", 0.0F, true, "c:is_snowy");
		add(Kind.SNOW, "minecraft:ice_spikes", 0.0F, true, "c:is_snowy", "c:is_icy");
		add(Kind.SNOW, "minecraft:frozen_peaks", -0.7F, true, "minecraft:is_mountain", "c:is_icy");
		add(Kind.BADLANDS, "minecraft:badlands", 2.0F, false, "minecraft:is_badlands", "c:is_sandy");
		add(Kind.DESERT, "minecraft:desert", 2.0F, false, "c:is_desert", "c:is_sandy");
		add(Kind.SAVANNA, "minecraft:savanna", 2.0F, false, "minecraft:is_savanna");
		add(Kind.JUNGLE, "minecraft:jungle", 0.95F, true, "minecraft:is_jungle");
		add(Kind.SWAMP, "minecraft:mangrove_swamp", 0.8F, true, "c:is_swamp");
		add(Kind.CONIFERS, "minecraft:taiga", 0.25F, true, "minecraft:is_taiga");
		add(Kind.MOUNTAIN, "minecraft:stony_peaks", 1.0F, true, "minecraft:is_mountain");
		add(Kind.MOUNTAIN, "minecraft:windswept_gravelly_hills", 0.2F, true, "minecraft:is_hill");
		add(Kind.MOUNTAIN, "minecraft:stony_shore", 0.2F, true, "c:is_stony_shores");
		add(Kind.GRASSLAND, "minecraft:meadow", 0.5F, true, "minecraft:is_mountain", "c:is_floral");
		add(Kind.GRASSLAND, "minecraft:sunflower_plains", 0.8F, true, "c:is_plains", "c:is_floral");
		add(Kind.FOREST, "minecraft:flower_forest", 0.7F, true, "minecraft:is_forest", "c:is_floral");
		add(Kind.FOREST, "minecraft:forest", 0.7F, true, "minecraft:is_forest");
		add(Kind.GRASSLAND, "minecraft:plains", 0.8F, true);
		add(Kind.GRASSLAND, "minecraft:mushroom_fields", 0.9F, true, "c:is_mushroom");
		add(Kind.SNOW, "a_mod:white_waste", 0.1F, true);
		add(Kind.DESERT, "a_mod:salt_flat", 1.8F, false);
		add(Kind.DESERT, "a_mod:cold_dunes", 0.6F, true);
		add(Kind.SAVANNA, "a_mod:dry_steppe", 1.2F, false);
		add(Kind.CONIFERS, "a_mod:chilly_heath", 0.3F, true);
		add(Kind.GRASSLAND, "a_mod:nothing_known", 0.8F, true);
		add(Kind.GRASSLAND, "a_mod:warm_hills", 0.8F, true, "minecraft:is_hill");
		add(Kind.FOREST, "a_mod:cold_birches", 0.3F, true, "minecraft:is_forest");
		add(Kind.CONIFERS, "a_mod:maple_taiga", 0.3F, true, 0xE8641E, "minecraft:is_taiga", "minecraft:is_forest");
		add(Kind.FOREST, "a_mod:maple_forest", 0.7F, true, 0xE8641E, "minecraft:is_forest");
		add(Kind.FOREST, "a_mod:blue_forest", 0.7F, true, 0x2060FF, "minecraft:is_forest");
		for (int i = 0; i < 40; i++) add(Kind.FOREST, "a_mod:forest_" + i, 0.7F, true, "minecraft:is_forest");
		BIOMES.freeze();
		BIOMES.bindTags(TAGS);
		colors = new BiomeAtlasColors(BIOMES);
	}

	private static void add(Kind kind, String name, float temperature, boolean rain, String... tags) {
		add(kind, name, temperature, rain, NONE, tags);
	}

	private static void add(Kind kind, String name, float temperature, boolean rain, int leaves, String... tags) {
		var effects = new BiomeSpecialEffects.Builder().fogColor(0).waterColor(0).waterFogColor(0).skyColor(0);
		if (leaves != NONE) effects.foliageColorOverride(leaves);
		var biome = BIOMES.register(key(name), new Biome.BiomeBuilder().hasPrecipitation(rain).temperature(temperature).downfall(0.5F).specialEffects(effects.build())
			.mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build(), RegistrationInfo.BUILT_IN);
		for (String tag : tags) TAGS.computeIfAbsent(TagKey.create(Registries.BIOME, ResourceLocation.parse(tag)), missing -> new ArrayList<>()).add(biome);
		KINDS.put(key(name), kind);
	}

	private static ResourceKey<Biome> key(String name) {
		return ResourceKey.create(Registries.BIOME, ResourceLocation.parse(name));
	}

	private static BiomeMap.Shade shade(String name) {
		return colors.shade(key(name));
	}

	@Test
	void everyBiomeIsOfTheKindThatItsTagsAndItsClimateTell() {
		KINDS.forEach((biome, kind) -> assertEquals(kind, BiomeAtlasColors.kind(BIOMES.getHolderOrThrow(biome)), biome.location().toString()));
		assertEquals(Kind.values().length, KINDS.values().stream().distinct().count(), "each kind is among them");
	}

	@Test
	void biomesOfOneKindDifferALittleAndAlwaysInTheSameWay() {
		var again = new BiomeAtlasColors(BIOMES);
		var different = new ArrayList<BiomeMap.Shade>();
		for (int i = 0; i < 40; i++) {
			var shade = shade("a_mod:forest_" + i);
			assertEquals(shade, again.shade(key("a_mod:forest_" + i)));
			assertEquals(104, shade.hue() * 360, 7.01);
			assertEquals(0.52, shade.saturation(), 0.0401);
			assertEquals(0.56, shade.brightness(), 0.0501);
			if (!different.contains(shade)) different.add(shade);
		}
		assertEquals(40, different.size());
		assertTrue(different.stream().mapToDouble(BiomeMap.Shade::hue).max().orElseThrow() - different.stream().mapToDouble(BiomeMap.Shade::hue).min().orElseThrow() > 10 / 360.0);
	}

	@Test
	void leavesOfItsOwnShowWithoutGlaringAndNeverAsWater() {
		for (String name : List.of("a_mod:maple_forest", "a_mod:maple_taiga")) {
			var maple = shade(name);
			assertTrue(maple.hue() * 360 > 15 && maple.hue() * 360 < 60, name + " is orange: " + maple.hue() * 360);
			assertTrue(maple.saturation() < 0.61, name + " is calmer than its leaves: " + maple.saturation());
		}
		assertEquals(shade("minecraft:forest").group(), shade("a_mod:maple_forest").group());
		var blue = shade("a_mod:blue_forest");
		assertTrue(blue.hue() * 360 < 195 || blue.hue() * 360 > 235, "not the hue of water: " + blue.hue() * 360);
	}

	@Test
	void desertSavannaBadlandsAndSnowAreFarApart() {
		var kinds = List.of("minecraft:desert", "minecraft:savanna", "minecraft:badlands", "minecraft:snowy_plains", "minecraft:snowy_taiga", "minecraft:taiga", "minecraft:plains",
			"minecraft:jungle", "minecraft:mangrove_swamp", "minecraft:stony_peaks", "minecraft:mushroom_fields");
		Cell cell = land(0.0F);
		for (String one : kinds) {
			for (String other : kinds) {
				if (one.equals(other)) continue;
				int a = one(cell, one), b = one(cell, other);
				int apart = 0;
				for (int shift = 0; shift < 24; shift += 8) apart += Math.abs((a >> shift & 0xFF) - (b >> shift & 0xFF));
				assertTrue(apart >= 30, one + " and " + other + ": " + apart);
			}
		}
	}

	@Test
	void theLineBetweenTwoKindsIsDarkerThanThatBetweenTwoBiomesOfOne() {
		Cell cell = land(0.0F);
		int forest = one(cell, "minecraft:forest");
		int toItsKind = beside(cell, "minecraft:forest", "a_mod:forest_1"), toAnother = beside(cell, "minecraft:forest", "minecraft:plains");
		assertTrue(green(toAnother) < green(toItsKind) && green(toItsKind) < green(forest));
	}

	@Test
	void lowLandHasTheColourItselfAndTheHeightAddsToIt() {
		var plains = shade("minecraft:plains");
		assertEquals(RenderMode.rgba(plains.hue(), plains.saturation(), plains.brightness()), one(land(0.0F), "minecraft:plains"));
		assertEquals(RenderMode.rgba(plains.hue(), plains.saturation(), plains.brightness() + 0.1F), one(land(0.5F), "minecraft:plains"));
		var snow = shade("minecraft:snowy_plains");
		assertEquals(RenderMode.rgba(snow.hue(), snow.saturation(), 1.0F), one(land(1.0F), "minecraft:snowy_plains"), "never brighter than white");
	}

	@Test
	void whereNobodyKnowsTheBiomeTheRoughTypeStays() {
		Cell cell = land(0.3F);
		cell.biome = BiomeType.SAVANNA;
		BiomeMap map = BiomeMap.of((x, z) -> cell, 1, LEVELS, (at, x, z) -> null, colors);
		assertEquals(RenderMode.BIOME_TYPE.getColor(cell, LEVELS), map.color(0, 0));
		assertNull(map.biome(0, 0));
		assertEquals("", map.biomeName(0, 0).getString());
	}

	private static int green(int color) {
		return color >> 8 & 0xFF;
	}

	private static int one(Cell cell, String biome) {
		return BiomeMap.of((x, z) -> cell, 1, LEVELS, (at, x, z) -> key(biome), colors).color(0, 0);
	}

	/** The colour of the first of two biomes at their border. */
	private static int beside(Cell cell, String... biomes) {
		var keys = Arrays.stream(biomes).map(BiomeAtlasColorsTest::key).toList();
		return BiomeMap.of((x, z) -> cell, 2, LEVELS, (at, x, z) -> keys.get(x), colors).color(0, 0);
	}

	/** @param elevation from the water, 0, to the top of the world, 1 */
	private static Cell land(float elevation) {
		Cell cell = new Cell();
		cell.terrain = TerrainType.HILLS;
		cell.height = LEVELS.water + elevation * (1.0F - LEVELS.water);
		return cell;
	}
}
