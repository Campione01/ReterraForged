package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/**
 * Both height views keep their colour scale when the world gains room above the mountains.
 *
 * @param floorY the lowest block of the world
 * @param colourTop the end of the terrain colour range
 * @param topY the first block above the world
 */
record PreviewHeights(Levels levels, int floorY, int colourTop, int topY) {
	/** Land above the top of the world, ABGR. The world ends below it. */
	static final int CUT_OFF = 0xFFFF00FF;
	/** From one contour line to the next, for each block between two samples. */
	private static final float CONTOUR_BLOCKS = 8.0F;

	static PreviewHeights of(WorldSettings.Properties properties) {
		return new PreviewHeights(new Levels(properties.terrainScaler(), properties.seaLevel), -properties.worldDepth,
			WorldHeight.ground(properties), WorldHeight.get(properties));
	}

	private static boolean shownBy(RenderMode mode) {
		return mode == RenderMode.HYPSOMETRIC || mode == RenderMode.TOPOGRAPHIC;
	}

	boolean cutsOff(RenderMode mode, Cell cell) {
		return shownBy(mode) && cell.height > this.levels.scale(this.topY);
	}

	/** The colour of a cell in this view, ABGR. */
	int color(RenderMode mode, Cell cell) {
		if (!shownBy(mode)) return mode.getColor(cell, this.levels);
		if (this.cutsOff(mode, cell)) return CUT_OFF;
		float aboveWater = cell.height - this.levels.water;
		if (aboveWater < 0) return RenderMode.seaColor(share(-aboveWater, this.levels.water - this.levels.scale(this.floorY)));
		float elevation = share(aboveWater, this.levels.scale(this.colourTop) - this.levels.water);
		return mode == RenderMode.HYPSOMETRIC ? RenderMode.hypsometricColor(elevation) : RenderMode.topographicColor(elevation);
	}

	/**
	 * The same with the contour lines. A line runs where the ground crosses its height before the next sample, so that it neither breaks up on
	 * steep ground nor spreads over flat ground.
	 *
	 * @param blocks from one sample to the next
	 */
	int color(RenderMode mode, Cell cell, Cell east, Cell south, float blocks) {
		if (mode == RenderMode.TOPOGRAPHIC && cell.height >= this.levels.water && !this.cutsOff(mode, cell)) {
			float interval = CONTOUR_BLOCKS * Math.max(1.0F, blocks);
			int line = this.contour(cell, interval);
			if (line != this.contour(east, interval) || line != this.contour(south, interval)) return RenderMode.CONTOUR;
		}
		return this.color(mode, cell);
	}

	/** How many lines lie between the sea and this cell. The shore is none of them. */
	private int contour(Cell cell, float interval) {
		return (int) (Math.max(0.0F, cell.height - this.levels.water) / this.levels.unit / interval);
	}

	/** How far a distance from the sea reaches into its range, from 0 to 1. It rises faster near the sea, where most of the ground is. */
	private static float share(float distance, float range) {
		float part = range <= 0 ? 1.0F : NoiseUtil.clamp(distance / range, 0.0F, 1.0F);
		return part * (2.0F - part);
	}
}
