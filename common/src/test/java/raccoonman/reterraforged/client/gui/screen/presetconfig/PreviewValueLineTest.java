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

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;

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
		expected.put(RenderMode.TERRAIN_REGION, "previewBiome=");
		for (RenderMode view : RenderMode.values()) {
			// These have no value of a cell, see below.
			if (view.fluvialFacts()) continue;
			String key = PreviewValueLine.key(view);
			assertEquals(expected.get(view), key.substring(key.lastIndexOf('.') + 1) + "=" + PreviewValueLine.value(view, cell, heights), view.name());
		}
	}

	@Test
	void theViewsOfTheRiversTellWhatTheComputationHasThere() throws Exception {
		var previous = Language.getInstance();
		try {
			GameLanguage.use("zh_cn");
			assertEquals("平原 · 河流侵蚀 3.3 · (5, 7)", line(RenderMode.FLUVIAL_EROSION, 1, Float.floatToIntBits(3.26F)));
			assertEquals("平原 · 河流沉积 0.5 · (5, 7)", line(RenderMode.FLUVIAL_DEPOSIT, 1, Float.floatToIntBits(0.5F)));
			assertEquals("平原 · " + Blocks.GRAVEL.getName().getString() + " · (5, 7)", line(RenderMode.FLUVIAL_LANDFORM, 1, BuiltInRegistries.BLOCK.getId(Blocks.GRAVEL)));
			assertEquals("平原 · (5, 7)", line(RenderMode.FLUVIAL_EROSION, 1, Float.floatToIntBits(0.04F)), "less than the line can show");
			assertEquals("平原 · 谷底 · (5, 7)", line(RenderMode.FLUVIAL_LANDFORM, 1, -Material.ALLUVIAL_PLAIN.code));
			assertEquals("平原 · 阶地 · (5, 7)", line(RenderMode.FLUVIAL_LANDFORM, 1, -Material.TERRACE_GRAVEL.code));
			assertEquals("平原 · 岩壁 · (5, 7)", line(RenderMode.FLUVIAL_LANDFORM, 1, -Material.BEDROCK_GORGE_WALL.code));
			assertEquals("平原 · 碎石坡 · (5, 7)", line(RenderMode.FLUVIAL_LANDFORM, 1, -Material.COLLUVIAL_SLOPE.code));
			assertEquals("平原 · 碎石坡 · (5, 7)", line(RenderMode.FLUVIAL_LANDFORM, 1, -Material.TALUS.code));
			assertEquals("平原 · 湿地 · (5, 7)", line(RenderMode.FLUVIAL_LANDFORM, 1, -Material.WETLAND_MUD.code));
			assertEquals("平原 · 古河道 · (5, 7)", line(RenderMode.FLUVIAL_LANDFORM, 1, -Material.DRY_PALEOCHANNEL.code));
			assertEquals("平原 · 古河道 · (5, 7)", line(RenderMode.FLUVIAL_PALEOCHANNEL, 1, 1));
			assertEquals(line(RenderMode.FLUVIAL_PALEOCHANNEL, 0, 0), line(RenderMode.FLUVIAL_PALEOCHANNEL, 1, 0), "a neighbouring sample paints this block");
			int river = RenderMode.flowChannel(4);
			assertEquals(line(RenderMode.FLUVIAL_FLOW, river, river), line(RenderMode.FLUVIAL_FLOW, RenderMode.FLOW_OUTLET, river));
			assertEquals(line(RenderMode.FLUVIAL_FLOW, RenderMode.FLOW_OUTLET, RenderMode.FLOW_OUTLET), line(RenderMode.FLUVIAL_FLOW, river, RenderMode.FLOW_OUTLET));
			assertEquals("平原 · 河流 · (5, 7)", line(RenderMode.FLUVIAL_FLOW, river, river));
			assertEquals("平原 · 湖泊 · (5, 7)", line(RenderMode.FLUVIAL_FLOW, RenderMode.FLOW_LAKE, RenderMode.FLOW_LAKE));
			assertEquals("平原 · 湿地 · (5, 7)", line(RenderMode.FLUVIAL_FLOW, RenderMode.FLOW_WETLAND, RenderMode.FLOW_WETLAND));
			assertEquals("平原 · 河口 · (5, 7)", line(RenderMode.FLUVIAL_FLOW, RenderMode.FLOW_OUTLET, RenderMode.FLOW_OUTLET));
			assertEquals("平原 · (5, 7)", line(RenderMode.FLUVIAL_FLOW, river, RenderMode.FLOW_LAND), "a line drawn over dry ground");
			assertEquals("平原 · 河流 · (5, 7)", line(RenderMode.FLUVIAL_FLOW, RenderMode.FLOW_LAND, river), "a river too narrow for this scale");
			for (RenderMode view : RenderMode.values()) {
				if (!view.fluvialFacts()) continue;
				assertEquals("平原 · (5, 7)", line(view, RenderMode.FLOW_LAND, 0), view + " where there is nothing");
				assertEquals("平原 · (5, 7)", line(view, 0, 0), view + " outside the computed land");
			}
		} finally {
			Language.inject(previous);
		}
	}

	private static String line(RenderMode view, int color, int reading) {
		var facts = new ReadyPreviewFacts.Grid(view, 1, new PreviewProjection.Identity("hash", 1L, "hash"), new int[] { color }, new int[1], new int[1], new float[1],
			new int[] { reading });
		return PreviewInfo.place(view, new PreviewCanvas.Place(5, 7, name(TerrainType.FLATS), PreviewValueLine.value(facts, 0, 0), ""), 400, GameFontWidth.INSTANCE).text();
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
