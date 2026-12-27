package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

import java.util.concurrent.CancellationException;
import java.util.function.IntConsumer;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementChunks;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementHeights;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/**
 * Renders the tiles of one placement view ahead of a read that goes through a box in rows of z: the whole row of tiles when
 * the read first reaches it, with all workers. The last two rows stay, since a water plan reads across the edge between them.
 * A tile outside the box or behind these rows is left to the view, and so is one that the view does not want.
 *
 * <p>The coordinator owns an instance. A tile that failed keeps its failure for the ordered reads.
 */
final class PlacementRows {
	private static final int KEPT = 2;

	/** Whether to render a tile ahead. False for one that the view cannot certify. */
	@FunctionalInterface
	interface Wanted {
		boolean test(int tileX, int tileZ);
	}

	private static final class Row {
		final int z;
		final float[][] cores;
		final RuntimeException[] failures;

		Row(int z, int width) {
			this.z = z;
			this.cores = new float[width][];
			this.failures = new RuntimeException[width];
		}
	}

	private final GeneratorContext terrain;
	private final NativeAdaptivePlacementBase.Layout layout;
	private final SolveControl control;
	private final Wanted wanted;
	private final RowParallel workers;
	private final IntConsumer rendered;
	private final Thread coordinator = Thread.currentThread();
	private final int firstX, firstZ, width, lastZ;
	private final PlacementChunks chunks;
	private final PlacementHeights[] lanes;
	@Nullable private Row older, newer;

	private PlacementRows(GeneratorContext terrain, FluvialOverlay placement, NativeAdaptivePlacementBase.Layout layout,
			SolveControl control, Wanted wanted, RowParallel workers, IntConsumer rendered,
			int firstX, int firstZ, int width, int lastZ, int lanes, int chunks) {
		this.terrain = terrain;
		this.layout = layout;
		this.control = control;
		this.wanted = wanted;
		this.workers = workers;
		this.rendered = rendered;
		this.firstX = firstX;
		this.firstZ = firstZ;
		this.width = width;
		this.lastZ = lastZ;
		this.chunks = new PlacementChunks(terrain.generator.getHeightmap(), placement, chunks);
		this.lanes = new PlacementHeights[lanes];
	}

	/**
	 * The box is given in tiles and inclusive.
	 *
	 * @param placement the fixed overlay of the view
	 * @param bytes heap bytes that the rows, the lanes and their shared chunks may take together
	 * @param rendered receives the number of tiles of each row
	 * @return null if two rows and one lane do not fit
	 */
	@Nullable static PlacementRows over(int firstX, int firstZ, int lastX, int lastZ, GeneratorContext terrain, FluvialOverlay placement,
			NativeAdaptivePlacementBase.Layout layout, long bytes, SolveControl control, Wanted wanted, RowParallel workers,
			IntConsumer rendered) {
		Size blocks = layout.blocks(), padded = Size.chunks(layout.tileSize(), layout.borderChunks());
		int side = blocks.size(), width = lastX - firstX + 1;
		long left = bytes - KEPT * width * arrayBytes((long) Float.BYTES * side * side);
		long lane = PlacementHeights.laneBytes(blocks.total(), terrain.preset.filters().erosion.isPhacelle());
		if (left < lane) return null;
		int lanes = (int) Math.min(Math.min(workers.threads(), width), left / lane);
		// The chunks of two rows of tiles. Fewer mean that some are sampled again.
		long chunks = (long) KEPT * padded.total() * (width * padded.size() + 2 * padded.border());
		return new PlacementRows(terrain, placement, layout, control, wanted, workers, rendered, firstX, firstZ, width, lastZ, lanes,
			(int) Math.min(chunks, (left - lanes * lane) / PlacementChunks.CHUNK_BYTES));
	}

	/** The core of a tile, or null where the view has to render or to refuse it by itself. */
	@Nullable float[] tile(int tileX, int tileZ) {
		int i = tileX - this.firstX;
		if (i < 0 || i >= this.width || tileZ < this.firstZ || tileZ > this.lastZ) return null;
		Row row = this.newer;
		if (row == null || row.z != tileZ) {
			if (this.older != null && this.older.z == tileZ) row = this.older;
			else if (row != null && tileZ < row.z) return null;
			else row = this.render(tileZ);
		}
		if (row.failures[i] != null) throw row.failures[i];
		return row.cores[i];
	}

	private Row render(int tileZ) {
		this.control.check();
		if (this.newer != null) this.older = this.newer;
		this.newer = null;
		var row = new Row(tileZ, this.width);
		var jobs = new int[this.width];
		int count = 0;
		for (int i = 0; i < this.width; i++) if (this.wants(this.firstX + i, tileZ)) jobs[count++] = i;
		if (count > 0) {
			int used = Math.min(this.lanes.length, count), side = this.layout.blocks().size();
			for (int lane = 0; lane < used; lane++) {
				if (this.lanes[lane] == null) {
					this.lanes[lane] = new PlacementHeights(this.terrain, this.chunks, this.layout.tileSize(), this.layout.borderChunks());
				}
			}
			this.workers.forLanes(used, count, (lane, job) -> {
				int i = jobs[job];
				var core = new float[side * side];
				try {
					this.lanes[lane].render(this.firstX + i, tileZ, core, this::check);
					row.cores[i] = core;
				} catch (CancellationException cancelled) {
					throw cancelled;
				} catch (RuntimeException failure) {
					row.failures[i] = failure;
				}
			});
			this.rendered.accept(count);
		}
		this.newer = row;
		return row;
	}

	private boolean wants(int tileX, int tileZ) {
		try {
			return this.wanted.test(tileX, tileZ);
		} catch (CancellationException cancelled) {
			throw cancelled;
		} catch (RuntimeException failure) {
			// The first ordered read of the tile asks again and reports this at its place.
			return false;
		}
	}

	private void check() {
		if (Thread.currentThread().isInterrupted()) throw new CancellationException("Placement generation interrupted");
		// A leaf cannot acknowledge a pause until it finishes the current tile.
		if (this.control instanceof LiveSolveControl live) live.checkpoint(false);
		else if (Thread.currentThread() == this.coordinator) this.control.check();
	}
}
