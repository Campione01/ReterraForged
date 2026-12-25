package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/**
 * How a landform shows in a cell, for every overlay alike: overlays call these from {@link FluvialOverlay#mark}, and the generator
 * calls {@link #afterClimate} on owned cells. Only wide channels and lakes change the terrain type; floodplains, walls and filled
 * basins keep the terrain and climate RTF gave them. Nothing here writes riverMask.
 */
public final class FluvialMarks {
	/**
	 * Channels at least this wide (blocks) take the river terrain and with it the river biome. Biomes are sampled every 4 blocks and
	 * then fuzzed, so a narrower channel would show the river biome as specks; a strip needs about 4 * sqrt(2) blocks to hold a
	 * 4-connected row of samples at any angle, and the fuzz takes the rest of the margin.
	 */
	public static final float RIVER_BIOME_MIN_WIDTH = 8.0F;
	/**
	 * A lake cell takes the river climate (and with it the river or frozen river biome) when the lake reaches at least this far from
	 * it in each of the four directions: half of {@link #RIVER_BIOME_MIN_WIDTH}, so a lake shows the river biome where a channel as
	 * wide would, and its shore keeps the land's biome instead of river specks.
	 */
	public static final int LAKE_RIVER_CLIMATE_MARGIN = 4;
	/** The game's height above which a biome's temperature falls (Biome.getHeightAdjustedTemperature, 1.21.1: a constant 80). */
	public static final int SNOW_ALTITUDE = 80;
	/** Below this temperature the game snows and freezes water (Biome.warmEnoughToRain). */
	public static final float FREEZING_TEMPERATURE = 0.15F;
	// Heightmap.applyClimate gives terrain that isRiver() these values. A legacy river keeps them because its low riverMask skips
	// the macro-biome weirdness flip; owned cells keep riverMask at 1, so the flip has to be undone.
	public static final float RIVER_EROSION = -0.05F;
	public static final float RIVER_WEIRDNESS = -0.03F;

	private FluvialMarks() {
	}

	/** The climate point of the land before the lake can take a river biome, at depth 0 (the surface). */
	private static Climate.TargetPoint landClimate(Cell cell, Heightmap heightmap) {
		return Climate.target(CellSampler.Field.TEMPERATURE.read(cell, heightmap), CellSampler.Field.MOISTURE.read(cell, heightmap),
			CellSampler.Field.CONTINENT.read(cell, heightmap), CellSampler.Field.EROSION.read(cell, heightmap), 0.0F, CellSampler.Field.WEIRDNESS.read(cell, heightmap));
	}

	/**
	 * The game's freezing temperature test at height y for a biome of this base temperature, without its position noise: the game
	 * adds TEMPERATURE_NOISE(x / 8, z / 8) x 8 blocks to the height above {@link #SNOW_ALTITUDE}, which differs from block to block,
	 * so with it one lake under one land biome would take the river biome in some quarts and the land's in others, speckling the biome
	 * map along the snow line. Without it a lake and its land biome get one answer. The ice itself is still planned block by block
	 * with the game's exact test (the planner's freezer), so near the snow line a river-biome lake can freeze in part, or a land-biome
	 * lake stay open in part. The temperature modifier (frozen oceans only) is left out as well.
	 */
	public static boolean freezes(float baseTemperature, int y) {
		float temperature = y > SNOW_ALTITUDE ? baseTemperature - ((float) y - SNOW_ALTITUDE) * 0.05F / 40.0F : baseTemperature;
		return temperature < FREEZING_TEMPERATURE;
	}

	/** A cell of a wetted channel of the given width; its bed height is set absolutely by compose. */
	public static void channel(Cell cell, float width) {
		cell.fluvialLandform = FluvialLandform.CHANNEL;
		cell.erosionMask = true;
		if (width >= RIVER_BIOME_MIN_WIDTH) {
			cell.terrain = TerrainType.RIVER;
		}
	}

	/** New land of a river delta: RTF's wetland, so its climate gives the swamp or the mangrove. */
	public static void delta(Cell cell) {
		cell.fluvialLandform = FluvialLandform.DELTA;
		cell.erosionMask = true;
		wetland(cell);
	}

	/** An arm of a delta. One too narrow for the river biome takes that of the land beside it, not that of the sea it was. */
	public static void deltaArm(Cell cell, float width) {
		channel(cell, width);
		if (width < RIVER_BIOME_MIN_WIDTH) {
			wetland(cell);
		}
	}

	private static void wetland(Cell cell) {
		cell.terrain = TerrainType.WETLAND;
		cell.fluvialWetland = true;
	}

	/** A narrow wetted column. Its authored bed leaves the input to climate, erosion and noise interpolation alone. */
	public static void rill(Cell cell, RillPlan.Column column, float waterLevel) {
		cell.fluvialLandform = FluvialLandform.RILL;
		cell.fluvialRill = column;
		cell.fluvialWaterLevel = waterLevel;
	}

	/** A cell of a lake inside its lake (see {@link #lake(Cell, boolean, float)}), its water level unknown. */
	public static void lake(Cell cell) {
		lake(cell, true, 0.0F);
	}

	/**
	 * A cell of a lake; its bed height is set absolutely by compose. An interior cell (the lake reaches
	 * {@link #LAKE_RIVER_CLIMATE_MARGIN} blocks from it in every direction) may take the river climate after climate (see
	 * {@link #afterClimate}); a shore cell keeps the land's. The water level (in height units, as compose sets it again) is what
	 * the rule reads for the lake's top water block.
	 */
	public static void lake(Cell cell, boolean interior, float waterLevel) {
		cell.fluvialLandform = FluvialLandform.LAKE;
		cell.erosionMask = true;
		cell.terrain = TerrainType.LAKE;
		cell.fluvialRiverClimate = interior;
		cell.fluvialWaterLevel = waterLevel;
	}

	public static void floodplain(Cell cell) {
		cell.fluvialLandform = FluvialLandform.FLOODPLAIN;
	}

	public static void wall(Cell cell) {
		cell.fluvialLandform = FluvialLandform.WALL;
	}

	public static void filledBasin(Cell cell) {
		cell.fluvialLandform = FluvialLandform.FILLED_BASIN;
	}

	/** A dry landform: the class only, terrain and climate stay. */
	public static void dry(Cell cell, byte landform) {
		if (FluvialLandform.holdsWater(landform)) {
			throw new IllegalArgumentException("landform " + landform + " holds water");
		}
		cell.fluvialLandform = landform;
	}

	/**
	 * How both cell paths mark an owned cell whose height is still its filters' input (Heightmap.applyTerrainForFilters): the
	 * overlay sees the height Heightmap.applyTerrain gives the cell, the base its landmass was prepared from and compose reads,
	 * and the cell keeps its filters' input. Without the floor or shore finish the two heights are the same.
	 */
	public static void mark(FluvialOverlay overlay, Heightmap heightmap, Cell cell, float x, float z, Object scratch) {
		if (!heightmap.needsTerrainFinish()) {
			overlay.mark(cell, x, z, scratch);
			return;
		}
		float filterInput = cell.height;
		// The finish writes the height alone, and mark never writes it.
		heightmap.finishTerrain(cell, x, z);
		overlay.mark(cell, x, z, scratch);
		cell.height = filterInput;
	}

	/** {@link #mark(FluvialOverlay, Heightmap, Cell, float, float, Object)} with {@link FluvialOverlay#lock}. */
	public static void lock(FluvialOverlay overlay, Heightmap heightmap, Cell cell, float x, float z, Object scratch) {
		float filterInput = cell.height;
		if (heightmap.needsTerrainFinish()) heightmap.finishTerrain(cell, x, z);
		overlay.lock(cell, x, z, scratch);
		cell.height = filterInput;
	}

	/**
	 * Runs on owned cells right after climate in both cell paths: a river channel gets the climate of a legacy river, and so does the
	 * interior of a lake unless the land biome it has without this rule is cold enough to freeze water at the lake's top block
	 * ({@link #freezes}); such a lake keeps the land's biome and its flag is cleared. The land biome is recorded for the ice
	 * policy, including at the shore where biome zoom can select river climate from a neighboring quart. A lake cell's climate
	 * fields do not depend on its height (lake terrain is never fake
	 * water or beach), so both cell paths ask with the same point. With land null every interior takes the river climate.
	 * The wetland of a delta gets its terrain back: climate still sees the bed of the sea there, and in a region that lies at the
	 * coast it makes ocean of it. Erosion and weirdness are those of the wetland already.
	 */
	public static void afterClimate(Cell cell, Heightmap heightmap, LandTemperature land) {
		if (cell.fluvialWetland) {
			cell.terrain = TerrainType.WETLAND;
		}
		if (cell.fluvialLandform == FluvialLandform.LAKE && land != null) {
			Climate.TargetPoint target = landClimate(cell, heightmap);
			cell.fluvialLakeLandBiome = land.biome(target);
			if (cell.fluvialRiverClimate) {
				float baseTemperature = cell.fluvialLakeLandBiome == null ? land.baseTemperature(target) : cell.fluvialLakeLandBiome.getBaseTemperature();
				if (freezes(baseTemperature, WaterSurfaceResolver.topBlock(cell.fluvialWaterLevel, heightmap.levels()))) {
					cell.fluvialRiverClimate = false;
					return;
				}
			}
		}
		if (cell.fluvialLandform == FluvialLandform.CHANNEL && cell.terrain.isRiver() || cell.fluvialLandform == FluvialLandform.LAKE && cell.fluvialRiverClimate) {
			cell.erosion = RIVER_EROSION;
			cell.weirdness = RIVER_WEIRDNESS;
		}
	}
}
