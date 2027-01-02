package raccoonman.reterraforged.client.gui.screen.presetconfig;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;

/**
 * One picture of a preview: a square of land around a block. A draft has no land yet, only what a READY result knows of the place.
 *
 * @param sampleScale blocks from one sample to the next
 * @param visibleSpan how many blocks the picture shows from one side to the other
 * @param heightScaleFactor how much the 3D preview raises the land
 * @param fitted whether it shows the whole computed island, and {@code realistic} whether it was made with a computed result
 */
record PreviewFrame(@Nullable PreviewTerrain.Land land, int centerX, int centerZ, float sampleScale, int visibleSpan, float heightScaleFactor, PreviewHeights heights,
	boolean fitted, boolean realistic) {
	PreviewFrame with(PreviewTerrain.Land land) {
		return new PreviewFrame(land, this.centerX, this.centerZ, this.sampleScale, this.visibleSpan, this.heightScaleFactor, this.heights, this.fitted, this.realistic);
	}

	@Nullable
	Tile tile() {
		return this.land == null ? null : this.land.tile();
	}

	@Nullable
	BiomeMap biomes(RenderMode view) {
		return this.land == null ? null : this.land.biomes(view);
	}

	/** The final IDs under the colours. The managed placement map shows a different question. */
	@Nullable
	BiomeMap atlas() {
		return this.biomes(RenderMode.ATLAS);
	}

	Levels levels() {
		return this.heights.levels();
	}

	/** Keep the resolved lake, sea and frozen inks. Footprint coverage adds the channels thinner than one sample. */
	static int shadeWater(RenderMode mode, @Nullable Cell cell, Levels levels, int color, float shade) {
		if (mode != RenderMode.ATLAS || cell == null) return RealisticMarks.blendWater(color, shade);
		if (shade <= 0 || AtlasRelief.water(cell, (cell.height - levels.water) * levels.worldHeight)) return color;
		return AtlasRelief.river(color, cell.temperature, shade);
	}

	int size() {
		return this.land == null ? PreviewTerrain.SIZE : this.land.tile().getBlockSize().size();
	}

	/** Where the samples of this picture lie: those of its tile, and those of a READY result, which it reads at the same columns. */
	ReadyPreviewBase.Viewport samples() {
		return ReadyPreviewBase.Viewport.ofTile(this.centerX, this.centerZ, this.sampleScale, PreviewTerrain.SIZE);
	}

	/** Height in blocks of the already displayed surface, including a READY water surface. */
	int heightAt(@Nullable ReadyPreviewFacts.Grid grid, Cell cell, int x, int z) {
		if (grid != null && grid.solid(x, z) != Integer.MIN_VALUE) return Math.max(grid.solid(x, z), grid.fluid(x, z));
		return (int) Math.floor(PreviewSurfaceHeight.top(cell, this.realistic) * this.levels().worldHeight);
	}

	/** The height a column stands at in the 3D view, as it is painted: a READY column at its solid top, else the tile's surface; NaN without either. */
	static float columnHeight(@Nullable ReadyPreviewFacts.Grid grid, @Nullable Cell cell, Levels levels, boolean realistic, int x, int z) {
		if (grid != null && grid.solid(x, z) != Integer.MIN_VALUE) return levels.scale(grid.solid(x, z));
		return cell == null ? Float.NaN : PreviewSurfaceHeight.top(cell, realistic);
	}
}
