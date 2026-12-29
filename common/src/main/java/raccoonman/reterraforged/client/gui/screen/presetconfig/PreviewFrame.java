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

	Levels levels() {
		return this.heights.levels();
	}

	int size() {
		return this.land == null ? PreviewTerrain.SIZE : this.land.tile().getBlockSize().size();
	}

	/** The world coordinate of the first sample on either axis lies this far before that of the middle. */
	float origin() {
		return PreviewTerrain.SIZE * this.sampleScale / 2.0F;
	}

	/** Where the READY facts of this picture are read. */
	ReadyPreviewBase.Viewport readyView() {
		return new ReadyPreviewBase.Viewport(this.centerX - this.origin(), this.centerZ - this.origin(), this.sampleScale, PreviewTerrain.SIZE, PreviewTerrain.SIZE);
	}

	/** The height a column stands at in the 3D view, as it is painted: a READY column at its solid top, else the tile's surface; NaN without either. */
	static float columnHeight(@Nullable ReadyPreviewFacts.Grid grid, @Nullable Cell cell, Levels levels, boolean realistic, int x, int z) {
		if (grid != null && grid.solid(x, z) != Integer.MIN_VALUE) return levels.scale(grid.solid(x, z));
		return cell == null ? Float.NaN : PreviewSurfaceHeight.top(cell, realistic);
	}
}
