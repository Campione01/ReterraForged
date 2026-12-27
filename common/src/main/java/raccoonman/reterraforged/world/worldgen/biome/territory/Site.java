package raccoonman.reterraforged.world.worldgen.biome.territory;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;

/** The ground beside water. No change of this value changes the climate used to make the river. */
public enum Site {
	NONE, VALLEY_FLOOR, WET_HOLLOW, GREEN_STRIP;

	private static final int FLOOR_RADIUS_BLOCKS = 12;
	private static final int BANK_REACH_BLOCKS = 12, BANK_RISE_BLOCKS = 5;

	/** Surface climate of a completed cell, including the island beach rule. */
	public static LandClimate climate(Cell cell, Heightmap map) {
		var point = FluvialMarks.landClimate(cell, map);
		return LandClimate.of(BiomeHomes.temperatureLevel(point.temperature()), BiomeHomes.humidityLevel(point.humidity()));
	}

	public static Site of(Cell cell, Heightmap map, boolean solved) {
		return of(cell, map, solved, 0, 0, null);
	}

	/** Open ground needs a watered reach. Woods use the original hollow and floodplain witnesses. */
	public static Site of(Cell cell, Heightmap map, boolean solved, int x, int z, @Nullable CellLookup cells) {
		if (!solved || cells == null || !mainland(cell, map)) return NONE;
		Site kind = candidate(cell);
		if (kind == NONE) return NONE;
		if (kind == GREEN_STRIP) {
			BiomePatches.Window window = cells instanceof BiomePatches.Window cached ? cached : new BiomePatches.Window(cells);
			return window.site(map, x, z);
		}
		if (kind == VALLEY_FLOOR && !broad(cells, x, z)) return NONE;
		// A cross is four-connected and spans three quarts in both directions. Keep its arms as well as its centre.
		return cross(cells, x, z, kind) || cross(cells, x - 4, z, kind) || cross(cells, x + 4, z, kind)
			|| cross(cells, x, z - 4, kind) || cross(cells, x, z + 4, kind) ? kind : NONE;
	}

	/** Only for the offline reader of a stored landmass without bands. Distances and width in blocks. */
	public static short measuredClass(byte raw, int kind, double width, double distance, double above) {
		if (raw == BlockSample.WETLAND) return ColumnClass.of(0, ColumnClass.PLACE_BACK_SWAMP, 0, 0);
		if (raw == BlockSample.PALEOCHANNEL || raw == BlockSample.TERRACE || raw == BlockSample.DELTA_ARM
				|| kind == ChannelVectors.KIND_DRY_RIVER || kind == ChannelVectors.KIND_PALEOCHANNEL) {
			return ColumnClass.of(0, ColumnClass.PLACE_DRY_BED, 0, 0);
		}
		if (raw == BlockSample.DEPOSIT) return ColumnClass.of(0, ColumnClass.PLACE_FAN, 0, 0);
		if (raw == BlockSample.DELTA || kind != ChannelVectors.KIND_ACTIVE || !(width > 0)
				|| !(distance <= BANK_REACH_BLOCKS && above <= BANK_RISE_BLOCKS)) return 0;
		int band = distance <= 2 && above == 0 ? ColumnClass.BAND_WET_EDGE
			: distance <= 6 && above <= 2 ? ColumnClass.BAND_FLOODED : ColumnClass.BAND_BANK;
		return ColumnClass.of(0, 0, band, 0);
	}

	/** Preliminary type before the neighbourhood and width checks. A missing cell supplies no evidence. */
	public static Site candidate(@Nullable Cell cell) {
		if (cell == null || !mayChange(cell) || cell.fluvialWetland || cell.fluvialGorgeWall || cell.fluvialTerraceLevel != 0 || cell.fluvialWaterLevel > 0
				|| FluvialLandform.holdsWater(cell.fluvialLandform) || cell.fluvialLandform == FluvialLandform.DELTA
				|| cell.fluvialLandform == FluvialLandform.SEA || cell.terrain.isSubmerged() || cell.terrain.isCoast()) return NONE;
		short column = cell.fluvialClass;
		int place = ColumnClass.place(column);
		if (place == ColumnClass.PLACE_DRY_BED || place == ColumnClass.PLACE_LEVEE || place == ColumnClass.PLACE_FAN) return NONE;
		var material = cell.fluvialBlock == null ? null : cell.fluvialBlock.material();
		int humidity = BiomeHomes.humidityLevel(Climate.quantizeCoord(cell.moisture));
		LandClimate climate = LandClimate.of(BiomeHomes.temperatureLevel(Climate.quantizeCoord(cell.temperature)), humidity);
		if (climate.temperatureLevel() == 0) return NONE;
		if (climate == LandClimate.HOT_AND_DRY || humidity < 2) {
			if (material == Round6Contracts.Material.DRY_PALEOCHANNEL || material == Round6Contracts.Material.ALLUVIAL_PLAIN) return NONE;
			return GREEN_STRIP;
		}
		// Warm H2 is open but falls outside the two strip levels.
		if (!climate.isWooded()) return NONE;
		if (place == ColumnClass.PLACE_BACK_SWAMP || cell.terrain.isWetland() || material == Round6Contracts.Material.OXBOW_WETLAND
				|| material == Round6Contracts.Material.WETLAND_MUD) return WET_HOLLOW;
		return cell.fluvialLandform == FluvialLandform.FLOODPLAIN ? VALLEY_FLOOR : NONE;
	}

	/** What a column shows without its neighbours. Open ground counts only on the bank of a river. */
	static Site seen(Cell cell) {
		Site kind = candidate(cell);
		return kind == GREEN_STRIP && ColumnClass.band(cell.fluvialClass) == ColumnClass.BAND_NONE ? NONE : kind;
	}

	public static boolean mayChange(Cell cell) {
		return cell.temperature >= Temperature.LEVEL_0.max() && (cell.temperature >= Temperature.LEVEL_4.min() || cell.moisture < Humidity.LEVEL_2.min())
			|| groundMark(cell);
	}

	static boolean groundMark(Cell cell) {
		return ColumnClass.place(cell.fluvialClass) == ColumnClass.PLACE_BACK_SWAMP
			|| cell.fluvialLandform == FluvialLandform.FLOODPLAIN
			|| cell.terrain.isWetland() || cell.fluvialBlock != null;
	}

	private static boolean cross(CellLookup cells, int x, int z, Site kind) {
		return candidate(cells.lookup(x, z)) == kind && candidate(cells.lookup(x - 4, z)) == kind
			&& candidate(cells.lookup(x + 4, z)) == kind && candidate(cells.lookup(x, z - 4)) == kind && candidate(cells.lookup(x, z + 4)) == kind;
	}

	private static boolean broad(CellLookup cells, int x, int z) {
		int d = FLOOR_RADIUS_BLOCKS;
		return floodplain(cells, x, z, -d, 0) && floodplain(cells, x, z, d, 0)
			|| floodplain(cells, x, z, 0, -d) && floodplain(cells, x, z, 0, d);
	}

	private static boolean floodplain(CellLookup cells, int x, int z, int dx, int dz) {
		// Tile.lookup masks coordinates, so a step over the edge would otherwise read the opposite side.
		if (cells instanceof Tile tile) {
			int side = tile.getBlockSize().size();
			int localX = x + dx - tile.getBlockX(), localZ = z + dz - tile.getBlockZ();
			if (localX < 0 || localZ < 0 || localX >= side || localZ >= side) return false;
		}
		Cell other = cells.lookup(x + dx, z + dz);
		return other != null && other.fluvialLandform == FluvialLandform.FLOODPLAIN;
	}

	static boolean mainland(Cell cell, Heightmap map) {
		var terrain = cell.terrain;
		return !cell.fluvialWetland && !terrain.isSubmerged() && !terrain.isCoast() && !terrain.isMountain()
			&& terrain.getCategory() != TerrainCategory.HIGHLAND && terrain.getCategory() != TerrainCategory.ISLAND
			&& cell.fluvialLandform != FluvialLandform.SEA && cell.fluvialLandform != FluvialLandform.DELTA
			&& !FluvialLandform.holdsWater(cell.fluvialLandform) && cell.fluvialWaterLevel <= 0 && cell.height > map.levels().water
			&& Climate.quantizeCoord(cell.erosion) >= BiomeHomes.MOUNTAINS && !map.isVolcano(cell);
	}
}
