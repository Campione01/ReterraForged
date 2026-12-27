package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.registries.Registries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

/** The text below the preview tells the value the view on display is painted from. */
class PreviewValueLineTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void everyViewTellsTheValueItShows() {
		var heights = PreviewHeights.of(new WorldSettings.Properties(SpawnType.WORLD_ORIGIN, 1024, 1024, 63, 0));
		Cell cell = new Cell();
		cell.terrain = TerrainType.HILLS;
		cell.height = heights.levels().scale(-512);
		cell.regionTemperature = 0.125F;
		cell.regionMoisture = 0.375F;
		cell.biomeRegionId = 0.625F;
		cell.macroBiomeId = 0.875F;

		cell.biome = BiomeType.TAIGA;

		Map<RenderMode, String> expected = new EnumMap<>(RenderMode.class);
		for (RenderMode view : RenderMode.values()) expected.put(view, "previewBiome=" + Component.translatable("biome.minecraft.taiga").getString());
		expected.put(RenderMode.TRANSITION_POINTS, "previewZone=");
		expected.put(RenderMode.TEMPERATURE, "previewTemperature=0.125");
		expected.put(RenderMode.MOISTURE, "previewMoisture=0.375");
		expected.put(RenderMode.BIOME, "previewRegion=0.625");
		expected.put(RenderMode.MACRO_NOISE, "previewNoise=0.875");
		expected.put(RenderMode.HYPSOMETRIC, "previewHeight=-512");
		expected.put(RenderMode.TOPOGRAPHIC, "previewHeight=-512");
		for (RenderMode view : RenderMode.values()) {
			String key = PreviewValueLine.key(view);
			assertEquals(expected.get(view), key.substring(key.lastIndexOf('.') + 1) + "=" + PreviewValueLine.value(view, cell, heights), view.name());
		}
	}

	private static String name(Terrain terrain) {
		Cell cell = new Cell();
		cell.terrain = terrain;
		return PreviewValueLine.terrainName(cell);
	}

	@Test
	void aTerrainIsNamedInTheWordsOfTheSettingsOrNotAtAll() throws Exception {
		var previous = Language.getInstance();
		try {
			GameLanguage.use("zh_cn");
			assertEquals("丘陵", name(TerrainType.HILLS));
			assertEquals("平原", name(TerrainType.FLATS));
			assertEquals("山脉", name(TerrainType.MOUNTAINS_2));
			assertEquals("河流", name(TerrainType.RIVER));
			assertEquals("高原 / 丘陵", name(TerrainType.registerComposite(TerrainType.PLATEAU, TerrainType.HILLS)), "two landforms that run into one another");
			assertEquals("潟湖", name(TerrainType.LAGOON));
			assertEquals("", name(TerrainType.NONE), "no text names it");
		} finally {
			Language.inject(previous);
		}
	}

	@Test
	void everyKindOfLandHasAName() throws Exception {
		var unnamed = new TreeSet<String>();
		for (var field : TerrainType.class.getFields()) {
			if (field.getType() != Terrain.class) continue;
			String terrain = ((Terrain) field.get(null)).getName();
			String key = PreviewValueLine.terrainKey(terrain);
			if (key == null) unnamed.add(terrain);
			else if (key.startsWith("reterraforged.")) {
				for (String code : List.of("en_us", "zh_cn")) assertTrue(TranslationCoverageTest.lang(code).has(key), code + " " + key);
			}
		}
		assertEquals(Set.of("none"), unnamed);
	}

	@Test
	void theBiomeHasItsOwnNameWhereItIsKnown() {
		var heights = PreviewHeights.of(new WorldSettings.Properties(SpawnType.WORLD_ORIGIN, 256, 64, 63, 0));
		Cell cell = new Cell();
		cell.terrain = TerrainType.HILLS;
		cell.height = heights.levels().scale(100);
		var known = ResourceKey.create(Registries.BIOME, ResourceLocation.parse("a_mod:maple_forest"));
		var colors = new BiomeMap.Look() {
			@Override
			public BiomeMap.Shade shade(ResourceKey<Biome> biome) {
				return null;
			}

			@Override
			public int ground(Cell at, Levels levels) {
				return 0;
			}

			@Override
			public float brightness(BiomeMap.Shade shade, float height) {
				return shade.brightness();
			}
		};
		BiomeMap map = BiomeMap.of((x, z) -> cell, 2, heights.levels(), (at, x, z) -> x == 0 ? known : null, colors);
		assertEquals("Maple Forest", PreviewValueLine.value(RenderMode.BIOME_TYPE, cell, heights, map, 0, 0));
		String rough = Component.translatable("biome.minecraft.plains").getString();
		assertEquals(rough, PreviewValueLine.value(RenderMode.BIOME_TYPE, cell, heights, map, 1, 0), "nobody knows the biome");
		assertEquals(rough, PreviewValueLine.value(RenderMode.BIOME_TYPE, cell, heights, null, 0, 0), "a frame of another view");
	}
}
