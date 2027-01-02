package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Arrays;
import java.util.function.IntUnaryOperator;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;

/**
 * The pixel layers of one progressive READY frame. Each coarse level samples a lattice twice as dense as the one before; a published
 * copy gives every pixel the values of the sample that stands for it at that level, and the exact tiles later replace pixels one by
 * one. Workers write disjoint pixels; a level's writes are complete before its copy is taken.
 */
final class ReadyPreviewLayers {
	/** Sample spacing of the coarse levels in pixels, coarsest first; the last level samples every pixel. */
	static final int[] STRIDES = { 8, 4, 2, 1 };
	// Where a level's sample sits in its block: at most half a pixel from the block's centre, so a finer copy moves nothing. The
	// coarse levels of a large view sample disjoint pixels.
	private static final int[] OFFSETS = { 4, 2, 1, 0 };
	/** The level that samples every pixel, which the exact tiles then refine. */
	static final int FINEST = STRIDES.length - 1;

	private final int size;
	private final int[] colors, solid, fluid, reading;
	private final float[] runoff;
	// Owned: whether the coarse read of the pixel found ground the result owns.
	private final boolean[] sampled, exact, owned;

	ReadyPreviewLayers(int size) {
		if (size < 1 || size > PreviewScale.MAP_SAMPLE_RESOLUTION) throw new IllegalArgumentException("Invalid READY layer size");
		this.size = size;
		int count = size * size;
		this.colors = new int[count];
		this.solid = new int[count];
		this.fluid = new int[count];
		this.reading = new int[count];
		this.runoff = new float[count];
		Arrays.fill(this.solid, Round6Contracts.NO_Y);
		Arrays.fill(this.fluid, Round6Contracts.NO_Y);
		Arrays.fill(this.runoff, Float.NaN);
		this.sampled = new boolean[count];
		this.exact = new boolean[count];
		this.owned = new boolean[count];
	}

	int size() {
		return this.size;
	}

	/**
	 * Caller-owned values of one point: its colour in the view (0 for none), its {@link ReadyPreviewFacts.Grid#reading}, its READY tops, its
	 * runoff area and, for a coarse read, whether the result owns its ground.
	 */
	static final class Point {
		int color, reading;
		int solid, fluid;
		float runoff;
		boolean owned;

		Point() {
			this.clear();
		}

		void clear() {
			this.color = this.reading = 0;
			this.solid = this.fluid = Round6Contracts.NO_Y;
			this.runoff = Float.NaN;
			this.owned = false;
		}
	}

	/** The first pixel a level samples along each axis; it samples every {@code STRIDES[level]}th pixel from there on. */
	static int offset(int level, int size) {
		return Math.min(OFFSETS[level], size - 1);
	}

	private static int last(int level, int size) {
		int offset = offset(level, size), stride = STRIDES[level];
		return offset + (size - 1 - offset) / stride * stride;
	}

	/** The pixel whose sample fills {@code pixel} at this level; a block cut short by the view's edge takes the sample before it. */
	static int representative(int pixel, int level, int size) {
		return Math.min(last(level, size), pixel - pixel % STRIDES[level] + offset(level, size));
	}

	/** The pixels a level samples along one axis, in increasing order. */
	static int[] lattice(int level, int size) {
		int offset = offset(level, size), stride = STRIDES[level];
		int[] pixels = new int[(last(level, size) - offset) / stride + 1];
		for (int i = 0; i < pixels.length; i++) pixels[i] = offset + i * stride;
		return pixels;
	}

	boolean sampled(int at) {
		return this.sampled[at];
	}

	boolean exact(int at) {
		return this.exact[at];
	}

	void write(int at, Point point, boolean exact) {
		this.colors[at] = point.color;
		this.reading[at] = point.reading;
		this.solid[at] = point.solid;
		this.fluid[at] = point.fluid;
		this.runoff[at] = point.runoff;
		this.sampled[at] = true;
		this.exact[at] = exact;
		if (!exact) this.owned[at] = point.owned;
	}

	/**
	 * How many native tiles of this side hold a pixel the coarse levels found owned: the tiles the view's exact copy would generate.
	 * Read once every pixel has been sampled.
	 */
	int nativeTiles(ReadyPreviewBase.Viewport view, int side) {
		int[] columns = tiles(view::blockX, side, this.size), rows = tiles(view::blockZ, side, this.size);
		int across = columns[this.size - 1] + 1;
		boolean[] seen = new boolean[across * (rows[this.size - 1] + 1)];
		int count = 0;
		for (int z = 0; z < this.size; z++) {
			for (int x = 0; x < this.size; x++) {
				int tile = rows[z] * across + columns[x];
				if (this.owned[z * this.size + x] && !seen[tile]) {
					seen[tile] = true;
					count++;
				}
			}
		}
		return count;
	}

	// The tile of each pixel along one axis, numbered in order from 0. Blocks never decrease along an axis, so a tile, once left, does
	// not come back.
	private static int[] tiles(IntUnaryOperator block, int side, int size) {
		int[] tiles = new int[size];
		int index = 0, last = Math.floorDiv(block.applyAsInt(0), side);
		for (int i = 0; i < size; i++) {
			int tile = Math.floorDiv(block.applyAsInt(i), side);
			if (tile != last) {
				index++;
				last = tile;
			}
			tiles[i] = index;
		}
		return tiles;
	}

	/**
	 * Writes a level's lattice from a batch of the source, row by row along {@link #lattice}. A sample the result does not own holds
	 * no tops, as a point read leaves it.
	 */
	void writeGrid(int level, ReadyPreviewBase.CoarseGrid grid) {
		int[] lattice = lattice(level, this.size);
		var point = new Point();
		for (int row = 0; row < lattice.length; row++) {
			for (int column = 0; column < lattice.length; column++) {
				int index = row * lattice.length + column;
				point.clear();
				if (grid.owned()[index]) {
					point.solid = grid.solidTopY()[index];
					point.fluid = grid.waterTopY()[index];
					point.owned = true;
				}
				this.write(lattice[row] * this.size + lattice[column], point, false);
			}
		}
	}

	/**
	 * A copy for the screen at this level. The flow view draws its lines on the copy and marks its river mouths, from the channels it
	 * shows.
	 */
	ReadyPreviewFacts.Grid snapshot(int level, RenderMode mode, PreviewProjection.Identity identity, @Nullable FlowLines lines) {
		int count = this.size * this.size;
		// A coarse sample can paint a whole square. Only the sampled blocks have a reading of their own.
		int[] colors = new int[count], solid = new int[count], fluid = new int[count], reading = this.reading.clone();
		float[] runoff = new float[count];
		if (level == FINEST) {
			System.arraycopy(this.colors, 0, colors, 0, count);
			System.arraycopy(this.solid, 0, solid, 0, count);
			System.arraycopy(this.fluid, 0, fluid, 0, count);
			System.arraycopy(this.runoff, 0, runoff, 0, count);
		} else {
			int[] across = new int[this.size];
			for (int x = 0; x < this.size; x++) across[x] = representative(x, level, this.size);
			for (int z = 0; z < this.size; z++) {
				int row = representative(z, level, this.size) * this.size;
				for (int x = 0; x < this.size; x++) {
					int from = row + across[x], to = z * this.size + x;
					colors[to] = this.colors[from];
					solid[to] = this.solid[from];
					fluid[to] = this.fluid[from];
					runoff[to] = this.runoff[from];
				}
			}
		}
		if (mode == RenderMode.FLUVIAL_FLOW) ReadyPreviewFacts.finishFlow(colors, this.size, lines, level == FINEST);
		return new ReadyPreviewFacts.Grid(mode, this.size, identity, colors, solid, fluid, runoff, reading);
	}
}
