package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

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
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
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

	@Test
	void unfamiliarClimatesAndMissingIdsStayInTheAtlasPalette() {
		Cell cell = land(0);
		cell.biome = BiomeType.TROPICAL_RAINFOREST;
		assertEquals(AtlasPalette.JUNGLE.abgr, AtlasRelief.ground(cell, 0, 0));
		cell.biome = BiomeType.ALPINE;
		assertEquals(AtlasPalette.MOUNTAIN.abgr, AtlasRelief.ground(cell, 0, 0));
		int forest = colors.atlasColor(key("a_mod:blue_forest"));
		assertTrue(green(forest) > (forest >>> 16 & 255), "a mod's blue leaves cannot make the Atlas forest look like water");
		int salt = colors.atlasColor(key("a_mod:salt_flat"));
		assertTrue((salt & 255) > green(salt) && green(salt) > (salt >>> 16 & 255), "untagged hot dry land uses desert ink");
	}

	@Test
	void theClimateTableInterpolatesAndEveryFamilyStaysWithinTheInkLimits() {
		assertEquals(AtlasPalette.SNOW.rgb, AtlasPalette.climate(-0.8F, -0.75F));
		assertEquals(AtlasPalette.JUNGLE.rgb, AtlasPalette.climate(0.8F, 0.75F));
		assertEquals(AtlasPalette.CONIFERS.rgb, AtlasPalette.climate(-0.3F, 0.35F));
		int dry = AtlasPalette.mix(AtlasPalette.SAVANNA.rgb, AtlasPalette.DESERT.rgb, 0.5F);
		int wet = AtlasPalette.mix(AtlasPalette.GRASSLAND.rgb, AtlasPalette.SAVANNA.rgb, 0.5F);
		assertEquals(AtlasPalette.mix(dry, wet, 0.5F), AtlasPalette.climate(0.6F, -0.1F));
		assertEquals(11, KINDS.values().stream().distinct().count());
		KINDS.forEach((key, kind) -> {
			int ink = colors.atlasColor(key);
			int red = ink & 255, green = green(ink), blue = ink >>> 16 & 255;
			int peak = Math.max(red, Math.max(green, blue));
			float floor = kind == Kind.SNOW || kind == Kind.SNOWY_FOREST ? 0.07F : 0.10F;
			int range = peak - Math.min(red, Math.min(green, blue));
			assertTrue(peak >= 117 && peak <= 220, key.toString());
			assertTrue(range >= floor * peak - 1 && range <= 0.42F * peak + 1, key.toString());
		});
	}

	@Test
	void atlasUsesFinalKeysFromTheCurrentRegistryEvenWithoutHydrology() {
		var available = new MapViews.Offer(false, false, false).views();
		assertTrue(available.containsAll(List.of(RenderMode.ATLAS, RenderMode.BIOME, RenderMode.BIOME_TYPE)));
		assertTrue(RenderMode.ATLAS.needsFrame(RenderMode.BIOME_TYPE));
		assertFalse(RenderMode.ATLAS.needsFrame(RenderMode.ATLAS));
		var forest = key("minecraft:forest");
		Cell cell = land(0);
		var map = BiomeMap.atlas((x, z) -> cell, 3, LEVELS, (at, x, z) -> switch (x) {
			case 0 -> forest;
			case 1 -> key("a_mod:removed");
			default -> null;
		}, colors, () -> true, 2);
		assertEquals(forest, map.biome(0, 0));
		assertEquals(AtlasRelief.land(colors.atlasColor(forest), 0, 0, 0, false), map.color(0, 0));
		assertNull(map.biome(1, 0));
		assertNull(map.biome(2, 0));
		assertEquals(AtlasRelief.land(RenderMode.ATLAS.getColor(cell, LEVELS), 0, 0, 0, false), map.color(1, 0));
		assertEquals(map.color(1, 0), map.color(2, 0));
		var reloaded = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		reloaded.register(forest, BIOMES.getHolderOrThrow(key("minecraft:snowy_plains")).value(), RegistrationInfo.BUILT_IN);
		reloaded.freeze();
		reloaded.bindTags(Map.of());
		assertNotEquals(colors.atlasColor(forest), new BiomeAtlasColors(reloaded).atlasColor(forest));
	}

	@Test
	void sunlightStaysInTheNorthwestThroughPanAndChangesOfScale() {
		var first = slope(0, 4, 1);
		var panned = slope(5, 4, 1);
		for (int z = 2; z < 22; z++) {
			for (int x = 7; x < 22; x++) assertEquals(first.color(x, z), panned.color(x - 5, z));
		}
		int lit = first.color(12, 12);
		assertTrue(green(lit) > green(slope(0, 4, -1).color(12, 12)));
		assertTrue(green(slope(0, 8, 1).color(12, 12)) > green(lit), "sample rise divided by the square root of the spacing");
		assertEquals(first.color(0, 0), slope(-5, 4, 1).color(3, 2), "no wrap to the far side at the corner");
	}

	private static BiomeMap slope(int left, int step, int direction) {
		var biome = key("minecraft:plains");
		return BiomeMap.atlas((x, z) -> {
			Cell cell = land(0);
			cell.height = LEVELS.water + (48 + direction * (x + left + z - 24) * step * 0.25F) * LEVELS.unit;
			return cell;
		}, 24, LEVELS, (at, x, z) -> biome, colors, () -> true, step);
	}

	@Test
	void oceanDepthAndCoastAreContinuousAndInlandWatersStayDistinct() {
		Cell cell = land(0);
		cell.terrain = TerrainType.SHALLOW_OCEAN;
		int shallow = AtlasRelief.ground(cell, -4, 0);
		int shelf = AtlasRelief.ground(cell, -20, 0);
		cell.terrain = TerrainType.DEEP_OCEAN;
		assertEquals(shelf, AtlasRelief.ground(cell, -20, 0));
		assertTrue(green(shallow) > green(shelf) && green(shelf) > green(AtlasRelief.ground(cell, -70, 0)));
		cell.terrain = TerrainType.COAST;
		int plains = colors.atlasColor(key("minecraft:plains"));
		assertEquals(AtlasRelief.ground(cell, 1, plains), AtlasRelief.ground(cell, 5, plains));
		var shore = BiomeMap.atlas((x, z) -> {
			Cell sample = land(0);
			sample.terrain = x == 0 ? TerrainType.SHALLOW_OCEAN : TerrainType.COAST;
			return sample;
		}, 3, LEVELS, (at, x, z) -> key("minecraft:plains"), colors, () -> true, 1);
		assertEquals(AtlasPalette.COAST.tint(shore.color(2, 1), 0.30F), shore.color(1, 1));
		cell.terrain = TerrainType.WETLAND;
		int wetland = AtlasRelief.ground(cell, 1, plains);
		cell.terrain = TerrainType.LAKE;
		int lake = AtlasRelief.ground(cell, 1, plains);
		cell.terrain = TerrainType.RIVER;
		int river = AtlasRelief.ground(cell, 1, plains);
		assertNotEquals(lake, river);
		assertNotEquals(wetland, lake);
		assertNotEquals(wetland, river);
		cell.terrain = TerrainType.HILLS;
		cell.fluvialLandform = FluvialLandform.CREEK;
		assertEquals(river, AtlasRelief.ground(cell, 1, plains));
		cell.fluvialLandform = FluvialLandform.LAKE;
		assertEquals(lake, AtlasRelief.ground(cell, 1, plains));
	}

	@Test
	void oneGoldEdgeOnEachPatchAndNoTerrainReadsForHover() {
		int size = 8;
		var forest = key("minecraft:forest");
		var plains = key("minecraft:plains");
		AtomicInteger reads = new AtomicInteger();
		var map = BiomeMap.atlas((x, z) -> {
			reads.incrementAndGet();
			return land(0);
		}, size, LEVELS, (at, x, z) -> x < 3 || x >= 6 ? forest : x == 4 ? null : plains, colors, () -> true, 4);
		var overlay = new AtlasHighlight(map, size);
		int[] base = new int[size * size];
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				int color = RealisticMarks.blendWater(map.color(x, z), x == 1 ? 0.45F : 0.0F);
				base[z * size + x] = color;
				if (x != 0) overlay.save(x, z, color);
			}
		}
		assertNull(overlay.biome(0, 0), "protected frame");
		assertNull(overlay.biome(4, 0), "unknown");
		int width = size * 2, row = width * 6;
		int[] pixels = overlay.paint(new int[width * width], width, width, 2, forest, 0L, () -> true);
		assertEquals(0, pixels[row]);
		assertEquals(0, pixels[row + 8], "unknown");
		for (int x : new int[] { 2, 5, 12, 15 }) {
			int edge = pixels[row + x];
			assertTrue((edge & 255) > green(edge) && green(edge) > (edge >>> 16 & 255), "gold in ABGR");
		}
		assertNotEquals(pixels[row + 2], pixels[row + 3], "stream visible behind the sheen");
		assertTrue(green(pixels[row + 6]) < green(base[3]), "outer shadow");
		assertEquals(0, pixels[row + 7], "one physical pixel of shadow");
		int[] first = pixels.clone();
		overlay.paint(pixels, width, width, 2, forest, 600L, () -> true);
		assertNotEquals(first[row + 2], pixels[row + 2]);
		overlay.paint(pixels, width, width, 2, plains, 800L, () -> true);
		assertEquals(0, pixels[row + 3]);
		assertNotEquals(0, pixels[row + 7]);
		overlay.paint(pixels, width, width, 2, forest, 2400L, () -> true);
		assertArrayEquals(first, pixels, "the narrow stream and both patches survive a change of selection");
		assertEquals(size * size, reads.get());
	}

	@Test
	void aSupersededAtlasStopsDuringSamplingOrRelief() {
		int size = 5;
		for (int stop : new int[] { 2, size + 1 }) {
			AtomicInteger checks = new AtomicInteger();
			assertThrows(CancellationException.class, () -> BiomeMap.atlas((x, z) -> land(0), size, LEVELS, (at, x, z) -> null, colors,
				() -> checks.getAndIncrement() < stop, 4));
			assertEquals(stop + 1, checks.get());
		}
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
