package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;

/** What the view on display shows at a place, or else its biome, in the words of the settings and of the game. What has no such word is empty. */
final class PreviewValueLine {
	private static final String BETWEEN = " / ";
	private static final String BIOME = "biome.minecraft.";
	private static final String RIVER = BIOME + "river";

	private PreviewValueLine() {
	}

	/** The name of what {@link #value} gives in this view. */
	static String key(RenderMode view) {
		return switch (view) {
			case TRANSITION_POINTS -> RTFTranslationKeys.GUI_LABEL_PREVIEW_ZONE;
			case TEMPERATURE -> RTFTranslationKeys.GUI_LABEL_PREVIEW_TEMPERATURE;
			case MOISTURE -> RTFTranslationKeys.GUI_LABEL_PREVIEW_MOISTURE;
			case BIOME -> RTFTranslationKeys.GUI_LABEL_PREVIEW_REGION;
			case MACRO_NOISE -> RTFTranslationKeys.GUI_LABEL_PREVIEW_NOISE;
			case HYPSOMETRIC, TOPOGRAPHIC -> RTFTranslationKeys.GUI_LABEL_PREVIEW_HEIGHT;
			case FLUVIAL_EROSION, FLUVIAL_DEPOSIT -> RTFTranslationKeys.enumValue(view);
			default -> RTFTranslationKeys.GUI_LABEL_PREVIEW_BIOME;
		};
	}

	static String value(RenderMode view, Cell cell, PreviewHeights heights) {
		return switch (view) {
			case TRANSITION_POINTS -> text(zoneKey(cell.terrain.getCategory()));
			case TEMPERATURE -> number(cell.regionTemperature);
			case MOISTURE -> number(cell.regionMoisture);
			case BIOME -> number(cell.biomeRegionId);
			case MACRO_NOISE -> number(cell.macroBiomeId);
			case HYPSOMETRIC, TOPOGRAPHIC -> Integer.toString(Mth.floor(cell.height * heights.levels().worldHeight));
			// The line names the terrain anyway, and a rough biome could contradict the view of the biomes.
			case TERRAIN_REGION -> "";
			default -> text(roughBiomeKey(cell));
		};
	}

	/** The same for a sample of a frame whose biomes this view shows: by its name where the biome is known. */
	static String value(RenderMode view, Cell cell, PreviewHeights heights, @Nullable BiomeMap biomes, int x, int z) {
		return biomes == null || biomes.biome(x, z) == null ? value(view, cell, heights) : biomes.biomeName(x, z).getString();
	}

	/**
	 * The same for a view of the computed rivers: blocks worn away or laid down, the block on top or the landform, the old channel, the water. Empty
	 * where it shows none.
	 */
	static String value(ReadyPreviewFacts.Grid facts, int x, int z) {
		int color = facts.color(x, z, 0);
		return switch (facts.mode()) {
			case FLUVIAL_EROSION, FLUVIAL_DEPOSIT -> {
				float blocks = Float.intBitsToFloat(facts.reading(x, z));
				yield blocks >= 0.05F ? String.format(Locale.ROOT, "%.1f", blocks) : "";
			}
			case FLUVIAL_LANDFORM -> {
				int reading = facts.reading(x, z);
				yield reading > 0 ? BuiltInRegistries.BLOCK.byId(reading).getName().getString() : text(landformKey(-reading));
			}
			case FLUVIAL_PALEOCHANNEL -> color == 0 || color == RenderMode.FLOW_LAND ? "" : text(RTFTranslationKeys.enumValue(facts.mode()));
			case FLUVIAL_FLOW -> text(waterKey(color));
			default -> "";
		};
	}

	/** The landform with this {@link Round6Contracts.Material#code}; null for one that the view does not set apart. */
	@Nullable
	private static String landformKey(int code) {
		if (code == Round6Contracts.Material.ALLUVIAL_PLAIN.code) return RTFTranslationKeys.GUI_LABEL_PREVIEW_VALLEY_FLOOR;
		if (code == Round6Contracts.Material.TERRACE_GRAVEL.code) return RTFTranslationKeys.GUI_LABEL_PREVIEW_TERRACE;
		if (code == Round6Contracts.Material.BEDROCK_GORGE_WALL.code) return RTFTranslationKeys.GUI_LABEL_PREVIEW_ROCK_WALL;
		if (code == Round6Contracts.Material.COLLUVIAL_SLOPE.code || code == Round6Contracts.Material.TALUS.code) return RTFTranslationKeys.GUI_LABEL_PREVIEW_SCREE;
		if (code == Round6Contracts.Material.OXBOW_WETLAND.code || code == Round6Contracts.Material.WETLAND_MUD.code) return RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_WETLAND;
		return code == Round6Contracts.Material.DRY_PALEOCHANNEL.code ? RTFTranslationKeys.enumValue(RenderMode.FLUVIAL_PALEOCHANNEL) : null;
	}

	/** Null for land and sea, which the terrain names. */
	@Nullable
	private static String waterKey(int color) {
		if (color == 0 || color == RenderMode.FLOW_LAND || color == RenderMode.FLOW_SEA) return null;
		if (color == RenderMode.FLOW_LAKE) return RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_LAKE;
		if (color == RenderMode.FLOW_WETLAND) return RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_WETLAND;
		return color == RenderMode.FLOW_OUTLET ? RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_OUTLET : RIVER;
	}

	/** Two names where two landforms run into one another. */
	static String terrainName(Cell cell) {
		if (cell.terrain.isRiver()) return text(RIVER);
		List<String> names = Arrays.stream(cell.terrain.getName().toLowerCase(Locale.ROOT).split("-")).map(PreviewValueLine::terrainKey).map(PreviewValueLine::text)
			.filter(name -> !name.isEmpty()).distinct().toList();
		return String.join(BETWEEN, names);
	}

	/** Null for a terrain no text names, which only another mod could bring. */
	@Nullable
	static String terrainKey(String terrain) {
		return switch (terrain) {
			case "deep_ocean" -> RTFTranslationKeys.GUI_SLIDER_DEEP_OCEAN;
			case "ocean" -> RTFTranslationKeys.GUI_SLIDER_SHALLOW_OCEAN;
			case "coast" -> RTFTranslationKeys.GUI_SLIDER_COAST;
			case "beach", "island_beach" -> RTFTranslationKeys.GUI_SLIDER_BEACH;
			case "river" -> RIVER;
			case "mushroom_fields" -> BIOME + "mushroom_fields";
			case "lake" -> RTFTranslationKeys.GUI_LABEL_LAKES;
			case "wetland" -> RTFTranslationKeys.GUI_LABEL_WETLANDS;
			case "flats" -> RTFTranslationKeys.GUI_LABEL_PLAINS;
			case "badlands" -> RTFTranslationKeys.GUI_LABEL_BADLANDS;
			case "steppe" -> RTFTranslationKeys.GUI_LABEL_STEPPE;
			case "plateau" -> RTFTranslationKeys.GUI_LABEL_PLATEAU;
			case "hills" -> RTFTranslationKeys.GUI_LABEL_HILLS;
			case "mountains_1", "mountains_2", "mountains_3", "mountain_chain", "island_mountains" -> RTFTranslationKeys.GUI_LABEL_MOUNTAINS;
			case "volcano", "volcano_pipe" -> RTFTranslationKeys.GUI_LABEL_VOLCANO;
			case "island" -> RTFTranslationKeys.GUI_TERRAIN_ISLAND;
			case "remote_islands" -> RTFTranslationKeys.GUI_TERRAIN_REMOTE_ISLANDS;
			case "archipelago" -> RTFTranslationKeys.GUI_TERRAIN_ARCHIPELAGO;
			case "mushroom_archipelago" -> RTFTranslationKeys.GUI_TERRAIN_MUSHROOM_ARCHIPELAGO;
			case "lagoon" -> RTFTranslationKeys.GUI_TERRAIN_LAGOON;
			case "deep_lagoon" -> RTFTranslationKeys.GUI_TERRAIN_DEEP_LAGOON;
			default -> null;
		};
	}

	/** Null for land, whose heights have no names. */
	@Nullable
	private static String zoneKey(TerrainCategory zone) {
		return switch (zone) {
			case DEEP_OCEAN -> RTFTranslationKeys.GUI_SLIDER_DEEP_OCEAN;
			case SHALLOW_OCEAN -> RTFTranslationKeys.GUI_SLIDER_SHALLOW_OCEAN;
			case BEACH -> RTFTranslationKeys.GUI_SLIDER_BEACH;
			case COAST -> RTFTranslationKeys.GUI_SLIDER_COAST;
			case RIVER -> RIVER;
			case LAKE -> RTFTranslationKeys.GUI_LABEL_LAKES;
			case WETLAND -> RTFTranslationKeys.GUI_LABEL_WETLANDS;
			default -> null;
		};
	}

	/** The biome of the game that comes closest where the biome of the world is not known; null for land that none of them stands for. */
	@Nullable
	static String roughBiomeKey(Cell cell) {
		String terrain = cell.terrain.getName().toLowerCase(Locale.ROOT);
		if (terrain.contains("ocean")) {
			boolean deep = terrain.contains("deep");
			if (cell.temperature < 0.3F) return BIOME + (deep ? "deep_cold_ocean" : "cold_ocean");
			if (cell.temperature > 0.6F) return BIOME + (deep ? "deep_lukewarm_ocean" : "warm_ocean");
			return BIOME + (deep ? "deep_ocean" : "ocean");
		}
		if (terrain.contains("river")) return RIVER;
		return switch (cell.biome) {
			case SAVANNA -> BIOME + "savanna";
			case DESERT -> BIOME + "desert";
			case TAIGA -> BIOME + "taiga";
			case TEMPERATE_FOREST -> BIOME + "forest";
			case GRASSLAND -> BIOME + "plains";
			case STEPPE -> RTFTranslationKeys.GUI_LABEL_STEPPE;
			default -> null;
		};
	}

	private static String text(@Nullable String key) {
		return key == null ? "" : Component.translatable(key).getString();
	}

	private static String number(float value) {
		return String.format(Locale.ROOT, "%.3f", value);
	}
}
