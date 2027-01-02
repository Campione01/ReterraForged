package raccoonman.reterraforged.world.worldgen.biome.territory;

import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;

/**
 * What the land of a column belongs to where not all rules of the mainland hold, as one number that a climate function can carry. All
 * columns of one regional volcano have the same number, at the coast and round its lakes as well: 1 and more, with the climate at its middle in the
 * whole part. Another volcano far away can have it too, because terrain regions share their random numbers. Rivers, wetlands and mountain
 * chains that cross a volcano are no part of it.
 */
public final class Formation {
	/** The mainland. */
	public static final float NONE = 0.0F;
	/** An island that rises from the sea for itself, not a small continent. */
	public static final float ISLAND = -1.0F;
	/** The new land of a river's delta, with its arms that are too narrow for the river's own biome. */
	public static final float DELTA = -2.0F;
	static final float GLACIER = -1.5F;
	static final float CROWN = -0.5F;
	private static final float FIRST_VOLCANO = 1.0F;
	private static final LandClimate[] CLIMATES = LandClimate.values();
	public static final float MAX = FIRST_VOLCANO + (CLIMATES.length - 1) + 0.5F;

	private Formation() {
	}

	public static float of(Cell cell, Heightmap heightmap) {
		// Includes the debris on ice. The first dry neighbour keeps its own climate.
		if (cell.fluvialLandform == FluvialLandform.GLACIER) return GLACIER;
		if (IslandGenerationPolicy.isIslandTerrain(cell.terrain)) {
			return ISLAND;
		}
		if (cell.fluvialWetland) {
			return DELTA;
		}
		if (cell.terrain instanceof ConeTerrain cone) {
			if (cell.fluvialLandform != FluvialLandform.NONE || cone.foot()) return NONE;
			if (cone.aboveTrees(cell.temperature)) return CROWN;
			// The interval [0.5, 1) carries the same 23-bit draw across terrain regions.
			return Float.intBitsToFloat(Float.floatToIntBits(0.5F) | (cone.seed() & 0x7FFFFF));
		}
		if (!heightmap.isVolcano(cell)) {
			return NONE;
		}
		var middle = new Cell();
		heightmap.climate().applyMiddleOfRegion(middle, cell);
		return volcano(LandClimate.of(BiomeHomes.temperatureLevel(Climate.quantizeCoord(middle.temperature)), BiomeHomes.humidityLevel(Climate.quantizeCoord(middle.moisture))),
			cell.terrainRegionId);
	}

	/** @param region the random number of its terrain region, from 0 to 1 */
	static float volcano(LandClimate climate, float region) {
		// Half of it, so that a 1 does not run into the next climate.
		return FIRST_VOLCANO + climate.ordinal() + region / 2;
	}

	static boolean isVolcano(float formation) {
		return formation >= FIRST_VOLCANO;
	}

	static boolean flank(float formation) {
		return formation >= 0.5F && formation < FIRST_VOLCANO;
	}

	/** @param volcano a number with {@link #isVolcano} */
	static LandClimate climate(float volcano) {
		return CLIMATES[(int) (volcano - FIRST_VOLCANO)];
	}
}
