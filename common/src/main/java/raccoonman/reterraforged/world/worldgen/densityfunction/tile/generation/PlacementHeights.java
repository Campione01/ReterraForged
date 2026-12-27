package raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation;

import java.util.concurrent.CancellationException;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.HeightErosion;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.PhacelleErosion;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Smoothing;

/**
 * The heights of {@link TileGenerator#generatePlacementBase} without the tile: the same bits for a caller that reads nothing
 * else. Steepness, beaches and the noise correction never change a height, so they do not run. One lane owns an instance.
 */
public final class PlacementHeights {
	private final PlacementChunks chunks;
	private final PlacementChunks.Sampler sampler;
	private final Heightmap heightmap;
	private final Size blocks, padded;
	private final HeightErosion erosion;
	private final PhacelleErosion phacelle;
	private final Smoothing smoothing;
	private final float erosionStart, water;
	private final int dropsPerChunk, smoothingIterations;
	private final float[] height, strength;
	private final boolean[] masked;
	private final float[] filtered = new float[PlacementChunks.COLUMNS];
	private final int[] wet = new int[PlacementChunks.COLUMNS];
	/** Chunks of the current tile that another lane was sampling. */
	private final int[] late;

	/**
	 * Upper bound of the heap bytes of one instance without the shared chunks: its planes and those of {@link HeightErosion},
	 * with room for the brushes, the cells of the sampler and its terrain batch. The fixed allowance includes
	 * 4 KiB for the placement view and its one chunk of shore offsets. All raster and vector tables are shared.
	 * @param side columns along one side of the padded tile
	 */
	public static long laneBytes(int side) {
		return laneBytes(side, false);
	}

	/** Padded lane budget in bytes. Phacelle needs six scratch floats plus height, strength, mask and chunk indices. */
	public static long laneBytes(int side, boolean phacelle) {
		return (phacelle ? 34L : 15L) * side * side + (256L << 10);
	}

	/**
	 * @param tileChunks power of two of the chunks along a tile
	 * @param tileBorder chunks of border on each side
	 */
	public PlacementHeights(GeneratorContext context, PlacementChunks chunks, int tileChunks, int tileBorder) {
		var filters = context.preset.filters();
		this.chunks = chunks;
		this.sampler = chunks.sampler();
		this.heightmap = context.generator.getHeightmap();
		this.blocks = Size.blocks(tileChunks, tileBorder);
		this.padded = Size.chunks(tileChunks, tileBorder);
		this.phacelle = filters.erosion.isPhacelle() ? PhacelleErosion.factory(context, null).apply(this.blocks.total()) : null;
		this.erosion = this.phacelle == null ? new HeightErosion(context, this.blocks.total()) : null;
		this.smoothing = Smoothing.make(filters.smoothing, context.levels);
		this.erosionStart = context.levels.ground;
		this.water = this.heightmap.levels().water;
		this.dropsPerChunk = filters.erosion.dropletsPerChunk;
		this.smoothingIterations = filters.smoothing.iterations;
		this.height = new float[this.blocks.arraySize()];
		this.strength = new float[this.height.length];
		this.masked = new boolean[this.height.length];
		this.late = new int[this.padded.arraySize()];
	}

	/**
	 * @param core receives the normalized heights of the tile without its border, in row order; undefined after a failure
	 * @param check the cancellation probe of the caller, at least once per row of chunks and per row of an erosion pass
	 * @return whether all of them are finite
	 */
	public boolean render(int tileX, int tileZ, float[] core, Runnable check) {
		int side = this.blocks.total(), border = this.blocks.border(), size = this.blocks.size();
		int chunkX = tileX * this.padded.size() - this.padded.border(), chunkZ = tileZ * this.padded.size() - this.padded.border();
		check.run();
		try {
			this.gather(chunkX, chunkZ, check);
			check.run();
			if (this.phacelle != null) {
				this.phacelle.applyHeights(chunkX << 4, chunkZ << 4, this.height, this.strength, this.masked,
					this.smoothing, this.smoothingIterations, check);
			} else {
				if (this.dropsPerChunk > 0 && this.erodes()) {
					this.erosion.apply(this.height, this.strength, this.masked, chunkX, chunkZ, this.dropsPerChunk, check);
				}
				check.run();
				this.smoothing.apply(this.height, this.strength, this.masked, side, this.smoothingIterations);
			}
			check.run();
			for (int z = 0; z < size; z++) {
				System.arraycopy(this.height, (border + z) * side + border, core, z * size, size);
			}
			if (this.heightmap.needsTerrainFinish()) this.finish(tileX * size, tileZ * size, core, check);
		} finally {
			this.sampler.reset();
		}
		boolean finite = true;
		for (int i = 0; i < size * size; i++) finite &= Float.isFinite(core[i]);
		return finite;
	}

	/** Neighbouring tiles are rendered at the same time. A chunk that another lane is sampling comes last, when it is done. */
	private void gather(int chunkX, int chunkZ, Runnable check) {
		int side = this.padded.total(), late = 0;
		try {
			for (int i = 0; i < side * side; i++) {
				if (i % side == 0) check.run();
				if (!this.place(i, chunkX, chunkZ, false)) this.late[late++] = i;
			}
		} catch (CancellationException cancelled) {
			throw cancelled;
		} catch (RuntimeException failure) {
			// A caller keeps the failure of the first chunk in row order, whichever lanes were at work.
			for (int k = 0; k < late; k++) this.place(this.late[k], chunkX, chunkZ, true);
			throw failure;
		}
		for (int k = 0; k < late; k++) {
			check.run();
			this.place(this.late[k], chunkX, chunkZ, true);
		}
	}

	private boolean place(int i, int chunkX, int chunkZ, boolean wait) {
		int x = i % this.padded.total(), z = i / this.padded.total();
		var columns = this.chunks.get(chunkX + x, chunkZ + z, this.sampler, wait);
		if (columns != null) this.place(columns, x << 4, z << 4);
		return columns != null;
	}

	private void place(PlacementChunks.Columns columns, int left, int top) {
		int side = this.blocks.total();
		for (int z = 0; z < 16; z++) {
			int at = (top + z) * side + left;
			System.arraycopy(columns.height, z << 4, this.height, at, 16);
			System.arraycopy(columns.strength, z << 4, this.strength, at, 16);
			long row = columns.masked[z >>> 2] >>> ((z & 3) << 4);
			for (int x = 0; x < 16; x++) this.masked[at + x] = (row >>> x & 1) != 0;
		}
	}

	// The height modifier of a drop is 0 below the ground level.
	private boolean erodes() {
		for (float height : this.height) if (!(height < this.erosionStart)) return true;
		return false;
	}

	/** The seabed and the shore profile change submerged columns only. Few tiles have any, so those are sampled a second time
	 * instead of keeping the inputs of every column. */
	private void finish(int blockX, int blockZ, float[] core, Runnable check) {
		int size = this.blocks.size(), n = 0;
		for (int i = 0; i < size * size; i++) {
			// A height that is not a number takes the profile's own way.
			if (core[i] >= this.water && core[i] > 0.0F) continue;
			this.sampler.column(n, blockX + i % size, blockZ + i / size);
			this.filtered[n] = core[i];
			this.wet[n++] = i;
			if (n == this.wet.length) {
				this.finish(core, n, check);
				n = 0;
			}
		}
		if (n > 0) this.finish(core, n, check);
	}

	private void finish(float[] core, int n, Runnable check) {
		check.run();
		this.sampler.finish(this.filtered, n);
		for (int i = 0; i < n; i++) core[this.wet[i]] = this.sampler.height(i);
	}
}
