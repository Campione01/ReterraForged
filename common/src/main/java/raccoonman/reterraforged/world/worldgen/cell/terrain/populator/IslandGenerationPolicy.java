package raccoonman.reterraforged.world.worldgen.cell.terrain.populator;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

public final class IslandGenerationPolicy {
	public static final int ENHANCED_LANDSHAPE_REVISION = 3;

	private IslandGenerationPolicy() {
	}

	/** True when the preset builds the ENHANCED archipelago; everything ENHANCED adds is chosen from this once, at construction. */
	public static boolean isEnhanced(IslandSettings islands) {
		return islands.enableArchipelago && islands.generationMode == IslandGenerationMode.ENHANCED;
	}

	public static int seedSalt(IslandGenerationMode mode, long worldSeed) {
		return mode == IslandGenerationMode.ENHANCED ? (int) worldSeed : 0;
	}

	/**
	 * Narrowest band of continent edge values the fade is spread over. The presets put the island coast point at or below the
	 * deep ocean point, which made the fade a step: islands crossing it were cut off in cliffs of up to 80 blocks.
	 */
	public static final float MIN_FADE_WIDTH = 0.075F;

	/** 1 in open ocean, 0 from max(deepOcean, islandCoast) towards the continent, smooth over at least MIN_FADE_WIDTH. */
	public static float continentFade(IslandGenerationMode mode, float continentEdge, float deepOcean, float islandCoast) {
		return continentFade(mode, continentEdge, deepOcean, islandCoast, islandCoast);
	}

	/** Preserve the offshore limit and extend the fade to the landward end of the join. */
	public static float continentFade(IslandGenerationMode mode, float continentEdge, float deepOcean, float islandCoast, float joinEnd) {
		if (mode != IslandGenerationMode.ENHANCED) {
			return 1.0F;
		}
		float oceanEnd = Math.max(deepOcean, islandCoast);
		float start = Math.min(deepOcean, oceanEnd - MIN_FADE_WIDTH);
		float end = Math.max(oceanEnd, joinEnd);
		float alpha = NoiseUtil.clamp((continentEdge - start) / (end - start), 0.0F, 1.0F);
		alpha = alpha * alpha * (3.0F - 2.0F * alpha);
		return 1.0F - alpha;
	}

	public static int mushroomSelectorScale(float islandSize, float horizontalScale) {
		return Math.max(1, Math.round(islandSize * 3.5F / Math.max(0.1F, horizontalScale)));
	}

	public static boolean isMushroomIsland(IslandGenerationMode mode, Terrain terrain, float selection, float chance) {
		if (mode != IslandGenerationMode.ENHANCED || !isMushroomEligible(terrain)) {
			return false;
		}
		chance = NoiseUtil.clamp(chance, 0.0F, 1.0F);
		if (chance <= 0.0F) {
			return false;
		}
		if (chance >= 1.0F) {
			return true;
		}
		return selection > 1.0F - chance;
	}

	/** Reconcile the ENHANCED shore before river carving, never after REALISTIC composition.
	 * Local samplers use increasing mainland control points, not FTF's reversed island axis. */
	public static void classifyShore(Cell cell, Levels levels, ControlPoints points) {
		if (cell.height <= levels.water) {
			if (isIslandTerrain(cell.terrain)) {
				cell.terrain = TerrainType.SHALLOW_OCEAN;
				cell.continentEdge = points.shallowOcean;
			}
		} else if (cell.terrain == TerrainType.ISLAND_BEACH
				|| (cell.terrain == TerrainType.SHALLOW_OCEAN && cell.continentEdge >= points.shallowOcean)) {
			// The inclusive ocean/coast endpoint is ambiguous in the multi-noise search.
			cell.terrain = TerrainType.ISLAND_BEACH;
			cell.continentEdge = Math.max(cell.continentEdge, points.beach);
		}
	}

	public static boolean isIslandTerrain(Terrain terrain) {
		return terrain == TerrainType.ISLAND
			|| terrain == TerrainType.ISLAND_BEACH
			|| terrain == TerrainType.ISLAND_MOUNTAINS
			|| terrain == TerrainType.MUSHROOM_FIELDS;
	}

	private static boolean isMushroomEligible(Terrain terrain) {
		return terrain == TerrainType.ISLAND || terrain == TerrainType.ISLAND_MOUNTAINS;
	}
}
