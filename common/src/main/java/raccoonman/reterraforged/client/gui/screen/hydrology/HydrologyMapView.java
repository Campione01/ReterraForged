package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.LinkedHashSet;
import java.util.Set;

import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;

/**
 * The square of the world the map shows: a centre and a span in blocks. A span never exceeds one tile, so the view always lies in at
 * most two by two tiles, the most one request may name.
 */
final class HydrologyMapView {
	/** Blocks across the map at each zoom step, widest first. */
	static final int[] SPANS = { HydrologyLimits.TILE_BLOCKS, HydrologyLimits.TILE_BLOCKS / 2, HydrologyLimits.TILE_BLOCKS / 4 };

	private double centerX;
	private double centerZ;
	private int zoom;

	HydrologyMapView(double centerX, double centerZ) {
		this.moveTo(centerX, centerZ);
	}

	double centerX() {
		return this.centerX;
	}

	double centerZ() {
		return this.centerZ;
	}

	int zoom() {
		return this.zoom;
	}

	int span() {
		return SPANS[this.zoom];
	}

	double minX() {
		return this.centerX - this.span() / 2.0D;
	}

	double minZ() {
		return this.centerZ - this.span() / 2.0D;
	}

	void moveTo(double x, double z) {
		double limit = HydrologyLimits.WORLD_LIMIT - this.span() / 2.0D;
		this.centerX = Math.max(-limit, Math.min(limit, x));
		this.centerZ = Math.max(-limit, Math.min(limit, z));
	}

	/** Moves by a share of the span, as arrow keys and drags do. */
	void pan(double shareX, double shareZ) {
		this.moveTo(this.centerX + shareX * this.span(), this.centerZ + shareZ * this.span());
	}

	/** Zooms by steps towards a block, keeping that block under the same point of the map; returns whether the zoom changed. */
	boolean zoom(int steps, double focusX, double focusZ) {
		int next = Math.max(0, Math.min(SPANS.length - 1, this.zoom + steps));
		if (next == this.zoom) {
			return false;
		}
		double shareX = (focusX - this.minX()) / this.span();
		double shareZ = (focusZ - this.minZ()) / this.span();
		this.zoom = next;
		this.moveTo(focusX - (shareX - 0.5D) * this.span(), focusZ - (shareZ - 0.5D) * this.span());
		return true;
	}

	/** The block under a point of the map, given as a share of its side from the top left. */
	double blockX(double shareX) {
		return this.minX() + shareX * this.span();
	}

	double blockZ(double shareZ) {
		return this.minZ() + shareZ * this.span();
	}

	/** The share of the map's side from its left edge to a block's west side. */
	double shareX(double blockX) {
		return (blockX - this.minX()) / this.span();
	}

	double shareZ(double blockZ) {
		return (blockZ - this.minZ()) / this.span();
	}

	/** The tiles the view touches, in row order: at most four. */
	Set<HydrologyMapTile.Key> visibleTiles() {
		int minX = (int) Math.floor(this.minX());
		int minZ = (int) Math.floor(this.minZ());
		int maxX = (int) Math.ceil(this.minX() + this.span()) - 1;
		int maxZ = (int) Math.ceil(this.minZ() + this.span()) - 1;
		Set<HydrologyMapTile.Key> keys = new LinkedHashSet<>();
		for (int z = Math.floorDiv(minZ, HydrologyLimits.TILE_BLOCKS); z <= Math.floorDiv(maxZ, HydrologyLimits.TILE_BLOCKS); z++) {
			for (int x = Math.floorDiv(minX, HydrologyLimits.TILE_BLOCKS); x <= Math.floorDiv(maxX, HydrologyLimits.TILE_BLOCKS); x++) {
				keys.add(new HydrologyMapTile.Key(x, z));
			}
		}
		return keys;
	}

	static HydrologyMapTile.Key tileAt(int blockX, int blockZ) {
		return new HydrologyMapTile.Key(Math.floorDiv(blockX, HydrologyLimits.TILE_BLOCKS), Math.floorDiv(blockZ, HydrologyLimits.TILE_BLOCKS));
	}

	/** The sample row or column of a block offset inside its tile. */
	static int sampleIndex(int offsetInTile) {
		return Math.min(HydrologyLimits.TILE_SIDE - 1, Math.max(0, offsetInTile / HydrologyLimits.GRID_SPACING));
	}
}
