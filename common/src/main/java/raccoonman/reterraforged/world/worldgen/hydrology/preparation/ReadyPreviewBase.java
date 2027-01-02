package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntFunction;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.PreviewFlowArea;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FilterMark;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/** Preview queries for one READY result. Keep this open across view changes for the lifetime of that result. */
public final class ReadyPreviewBase implements PreviewProjection.RawBase, AutoCloseable {
	private static final int GRID_WORKERS = Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 8);
	private final NativeAdaptivePlacementBase base;
	private final ReadyPreviewTiles tiles;
	private final Heightmap heightmap;
	private final FilterMark.Divides divides;
	private final List<ReadyPreviewStored> islands;
	private final RealisticFluvialOverlay.IslandOwners owners;
	private final Round6Contracts.Quantizer quantizer, legacy;
	private final BooleanSupplier current;
	private final double unitsPerNormalized;
	private final double seaLevel;
	private volatile boolean closed;

	/** Keep the terrain and READY inputs open and unchanged, and supply a thread-safe current predicate. */
	public ReadyPreviewBase(GeneratorContext terrain, FluvialOverlay fixed, BooleanSupplier current) {
		this.current = Objects.requireNonNull(current);
		this.heightmap = terrain.generator.getHeightmap();
		this.divides = FluvialMarks.lakeDivides(this.heightmap);
		var levels = this.heightmap.levels();
		this.unitsPerNormalized = levels.worldHeight;
		this.seaLevel = levels.water * this.unitsPerNormalized;
		List<RealisticFluvialOverlay.Island> islands = fixed instanceof RealisticFluvialOverlay overlay ? overlay.islands() : List.of();
		this.owners = new RealisticFluvialOverlay.IslandOwners(islands);
		this.islands = islands.stream().map(ReadyPreviewStored::new).toList();
		this.quantizer = new PreviewQuantizer(levels, true);
		this.legacy = new PreviewQuantizer(levels, false);
		this.base = NativeAdaptivePlacementBase.preview(terrain, fixed,
			new SolveControlAdapter(() -> !current.getAsBoolean(), (stage, fraction) -> {}));
		this.tiles = new ReadyPreviewTiles(this.base, fixed, current);
	}

	public Round6Contracts.Quantizer quantizer() { return this.quantizer; }

	public Round6Contracts.Quantizer quantizer(int island) {
		return this.islands.get(island).gradedFills() ? this.quantizer : this.legacy;
	}

	private record PreviewQuantizer(Levels levels, boolean graded) implements Round6Contracts.Quantizer {
		@Override public int solidTopY(double ground) { return levels.scale((float) (ground / levels.worldHeight)); }
		@Override public int waterTopY(double water) { return WaterSurfaceResolver.storedTop(water, levels, graded); }
	}

	/** Reuse one sample per thread or worker. Heights and widths are in blocks and runoff area is in square blocks. */
	public static final class CoarsePoint {
		private final Cell cell = new Cell();
		private final ReadyPreviewStored.Sample stored = new ReadyPreviewStored.Sample();
		private double height, water, correction, channelWidth, incoming;
		private int solidTopY, waterTopY;
		private float runoffArea;
		private WetKind wet;
		private boolean usedLatticeTerrain;

		public double height() { return this.height; }
		public double water() { return this.water; }
		/** Before placement, including under absolute beds and banks. Old rasters may store only the corrected top. */
		public double baseHeight() { return this.usedLatticeTerrain ? this.incoming : this.height - this.correction; }
		public double channelWidth() { return this.channelWidth; }
		public int solidTopY() { return this.solidTopY; }
		public int waterTopY() { return this.waterTopY; }
		public float runoffArea() { return this.runoffArea; }
		public WetKind wet() { return this.wet; }
		public boolean usedLatticeTerrain() { return this.usedLatticeTerrain; }
		/** Packed class of the composed column. Provisional flow without known ground has no dry band. */
		public short columnClass() { return this.stored.columnClass; }
		/** The same packed ice column as the overlay, including debris. Zero outside a glacier. */
		public long glacier() { return this.stored.glacier; }
	}

	/**
	 * Samples provisional ground and water without generating a native tile. The boolean indicates READY ownership.
	 * Outside the result, the point still holds lattice terrain and the ordinary sea level where submerged.
	 * Concurrent calls on the same open preview are safe with a separate {@code out} for each thread.
	 */
	public boolean sampleCoarse(int x, int z, CoarsePoint out) {
		return this.sampleOwned(this.islandAt(x, z), x, z, out, true);
	}

	/** Exact hillslope runs take precedence over every raster. Returns -1 outside the result. */
	public int islandAt(int x, int z) {
		return this.owners.indexAt(x, z);
	}

	/** Use the island selected by islandAt for both flow and geometry, including where coastal rasters overlap. */
	public boolean sampleOwned(int island, int x, int z, CoarsePoint out, boolean geometry) {
		boolean owned = this.sampleStored(island, x, z, out, geometry);
		if (geometry) {
			this.geometry(island, x, z, out);
		} else if (out.solidTopY == Round6Contracts.NO_Y && Double.isFinite(out.height)) {
			out.solidTopY = this.solidTop(island, out);
		}
		if (owned) this.applyDelta(island, x, z, out);
		return owned;
	}

	private int solidTop(int island, CoarsePoint out) {
		int terrain = this.quantizer.solidTopY(out.height);
		return out.wet != WetKind.DRY && out.wet != WetKind.SEA && this.islands.get(island).gradedFills()
			? WaterSurfaceResolver.bedBlock(out.height, out.water, terrain) : terrain;
	}

	private void geometry(int island, int x, int z, CoarsePoint out) {
		if (!Double.isFinite(out.height)) {
			if (!out.usedLatticeTerrain) this.heightmap.applyLatticeTerrain(out.cell.reset(), x, z);
			out.usedLatticeTerrain = true;
			out.incoming = out.cell.height * this.unitsPerNormalized;
			out.height = out.incoming + out.correction;
		}
		if (out.solidTopY == Round6Contracts.NO_Y) {
			if (out.wet == WetKind.DRY && out.height < this.seaLevel) {
				out.water = this.seaLevel;
				out.wet = WetKind.SEA;
				out.waterTopY = this.quantizer.waterTopY(out.water);
			}
			if (Double.isFinite(out.water)) out.height = Math.min(out.height, out.water - StoredForm.Z_QUANTUM);
			out.solidTopY = this.solidTop(island, out);
		}
	}

	private void applyDelta(int island, int x, int z, CoarsePoint out) {
		if (!this.islands.get(island).applyDelta(x, z, out.height, out.water, out.stored)) return;
		out.height = out.stored.height;
		out.water = out.stored.water;
		out.channelWidth = out.stored.channelWidth;
		out.wet = out.stored.wet;
		out.solidTopY = this.solidTop(island, out);
		out.waterTopY = Double.isFinite(out.water) ? this.quantizer(island).waterTopY(out.water) : Round6Contracts.NO_Y;
	}

	/**
	 * Reads stored flow, asking for incoming terrain only at conditional lake tips. The accessor indexes loaded flow by island order
	 * and may return null for an absent sidecar. Missing runoff area, water, or stored ground is represented by NaN.
	 * Concurrent calls on the same open preview are safe with a separate {@code out} for each thread and a
	 * thread-safe accessor over the published flow areas.
	 */
	public boolean sampleFlow(int x, int z, IntFunction<PreviewFlowArea> flowByIsland, CoarsePoint out) {
		int island = this.islandAt(x, z);
		if (!this.sampleOwned(island, x, z, out, false)) return false;
		var flow = flowByIsland.apply(island);
		if (flow != null) out.runoffArea = flow.at(x, z);
		return true;
	}

	private boolean sampleStored(int index, int x, int z, CoarsePoint out, boolean coarse) {
		out.stored.columnClass = 0;
		out.stored.glacier = 0;
		double base = Double.NaN;
		out.height = out.water = out.channelWidth = Double.NaN;
		out.correction = 0.0;
		out.runoffArea = Float.NaN;
		out.solidTopY = out.waterTopY = Round6Contracts.NO_Y;
		out.wet = WetKind.DRY;
		out.usedLatticeTerrain = false;
		if (index < 0) return false;
		var stored = this.islands.get(index);
		if (coarse && stored.readsColumn(x, z)) {
			this.heightmap.applyLatticeTerrain(out.cell.reset(), x, z);
			base = out.incoming = out.cell.height * this.unitsPerNormalized;
			out.usedLatticeTerrain = true;
		}
		if (!stored.sample(x, z, out.stored, base, this.divides)) return false;
		out.height = out.stored.height;
		out.water = out.stored.water;
		out.correction = out.stored.correction;
		out.channelWidth = out.stored.channelWidth;
		out.wet = out.stored.wet;
		if (out.stored.column != null) {
			out.solidTopY = out.stored.column.solidTopY();
			out.waterTopY = out.stored.column.waterTopY();
		} else if (out.stored.glacier != 0) {
			out.solidTopY = (int) out.stored.height;
		}
		var rill = stored.placedRill(x, z, out.stored);
		if (rill != null) {
			out.stored.columnClass = 0;
			out.stored.glacier = 0;
			out.channelWidth = Double.NaN;
			out.height = out.solidTopY = rill.bedY();
			out.water = rill.isWet() ? rill.waterY() : Double.NaN;
			out.waterTopY = rill.isWet() ? rill.waterY() : Round6Contracts.NO_Y;
			out.wet = rill.isWet() ? WetKind.RIVER : WetKind.DRY;
		}
		if (Double.isFinite(out.water) && out.waterTopY == Round6Contracts.NO_Y) {
			out.waterTopY = this.quantizer(index).waterTopY(out.water);
		}
		return true;
	}

	/** Caller-supplied, distinct arrays of quantized ground, water and READY ownership in row-major order. */
	public record CoarseGrid(int[] solidTopY, int[] waterTopY, boolean[] owned) {}

	/** Work done for one completed coarse grid. */
	public record GridWork(int samples, int latticeCalls, int storedHeightHits) {}

	public static final class CoarseGridJob {
		private final CompletableFuture<GridWork> done = new CompletableFuture<>();
		private volatile boolean cancelled;
		private volatile Throwable failure;
		private int remaining;
		private int samples;
		private int latticeCalls;

		private CoarseGridJob(int workers) { this.remaining = workers; }

		/** Requests cancellation immediately. A running point lookup may finish before its worker stops. */
		public void cancel() { this.cancelled = true; }

		/** Settles after all writes stop, including on cancellation or failure. */
		public CompletionStage<GridWork> completion() { return this.done.minimalCompletionStage(); }

		private void finish(int samples, int latticeCalls, Throwable error) {
			synchronized (this) {
				if (error != null && this.failure == null) this.failure = error;
				this.samples += samples;
				this.latticeCalls += latticeCalls;
				if (--this.remaining != 0) return;
			}
			if (this.failure != null) this.done.completeExceptionally(this.failure);
			else if (this.cancelled) this.done.cancel(false);
			else this.done.complete(new GridWork(this.samples, this.latticeCalls, this.samples - this.latticeCalls));
		}
	}

	/**
	 * Samples viewport pixels (column * stride, row * stride). Each array needs ceil(columns / stride) times
	 * ceil(rows / stride) entries. Up to eight row workers use the supplied executor, with their own point scratch.
	 * Give concurrent jobs disjoint output buffers. Cancel the old job when changing the viewport and wait for its
	 * completion before reusing its arrays. A direct executor runs on the calling thread.
	 */
	public CoarseGridJob sampleCoarseGrid(Viewport view, int stride, CoarseGrid out, Executor executor) {
		Objects.requireNonNull(executor);
		if (stride < 1) throw new IllegalArgumentException("Preview grid stride must be positive");
		int columns = Math.ceilDiv(view.columns(), stride), rows = Math.ceilDiv(view.rows(), stride);
		int samples = Math.multiplyExact(columns, rows);
		if (out.solidTopY() == out.waterTopY() || out.solidTopY().length < samples || out.waterTopY().length < samples
				|| out.owned().length < samples) throw new IllegalArgumentException("Invalid preview grid buffers");
		int workers = Math.min(rows, GRID_WORKERS);
		var job = new CoarseGridJob(workers);
		for (int worker = 0; worker < workers; worker++) {
			int firstRow = (int) ((long) worker * rows / workers);
			int lastRow = (int) ((long) (worker + 1) * rows / workers);
			try {
				executor.execute(() -> this.sampleRows(view, stride, columns, firstRow, lastRow, out, job));
			} catch (RuntimeException rejected) {
				job.finish(0, 0, rejected);
			}
		}
		return job;
	}

	private void sampleRows(Viewport view, int stride, int columns, int firstRow, int lastRow, CoarseGrid out, CoarseGridJob job) {
		int samples = 0, latticeCalls = 0;
		Throwable failure = null;
		try {
			var point = new CoarsePoint();
			for (int row = firstRow; row < lastRow; row++) {
				int z = view.blockZ(row * stride);
				for (int column = 0; column < columns; column++) {
					if (this.stopGrid(job)) return;
					boolean owned = this.sampleCoarse(view.blockX(column * stride), z, point);
					if (this.stopGrid(job)) return;
					int index = row * columns + column;
					out.solidTopY()[index] = point.solidTopY();
					out.waterTopY()[index] = point.waterTopY();
					out.owned()[index] = owned;
					samples++;
					if (point.usedLatticeTerrain()) latticeCalls++;
				}
			}
		} catch (RuntimeException | Error thrown) {
			failure = thrown;
		} finally {
			job.finish(samples, latticeCalls, failure);
		}
	}

	private boolean stopGrid(CoarseGridJob job) {
		if (this.closed || !this.current.getAsBoolean() || Thread.currentThread().isInterrupted()) job.cancel();
		return job.cancelled || job.failure != null;
	}

	/** Legacy blocking exact input. Progressive callers use {@link #exactHeightIfReady} and {@link #requestTiles}. */
	@Override
	public double at(int x, int z) {
		synchronized (this.base) {
			return this.base.height(x, z);
		}
	}

	/** The same filtered block height as {@link #at}, or NaN if unavailable. A miss never loads a tile. */
	public double exactHeightIfReady(int x, int z) {
		return this.base.cachedHeight(x, z);
	}

	/** Number of native filtered tile generation attempts over the lifetime of this preview. */
	public long nativeTileGenerations() { return this.base.tileGenerations(); }

	/** Side of a native filtered tile in blocks. {@link #requestTiles} generates each tile that holds an owned viewport pixel. */
	public int nativeTileSide() { return this.base.tileSide(); }

	/**
	 * The places in the world of the samples of a picture, and the only one who works them out for it: in float and in the order of the zoomed
	 * tile ({@code TileGenerator.generateZoomed}), so that a sample of the picture and the cell of the tile are the same column of the world.
	 *
	 * @param firstX where the sample of column 0 lies, in blocks, and {@code firstZ} that of row 0
	 * @param step blocks from one sample to the next
	 * @param skipped samples of that grid before column 0 and before row 0, 0 for a whole picture
	 */
	public record Viewport(float firstX, float firstZ, float step, int skipped, int columns, int rows) {
		public Viewport {
			if (!Float.isFinite(firstX) || !Float.isFinite(firstZ) || !Float.isFinite(step) || step <= 0.0F || skipped < 0
					|| columns < 1 || rows < 1) throw new IllegalArgumentException("Invalid READY preview viewport");
		}

		public Viewport(float firstX, float firstZ, float step, int columns, int rows) {
			this(firstX, firstZ, step, 0, columns, rows);
		}

		/** The samples of a zoomed tile of {@code size} by {@code size} round a block. */
		public static Viewport ofTile(float centerX, float centerZ, float step, int size) {
			return new Viewport(centerX - size * step / 2.0F, centerZ - size * step / 2.0F, step, size, size);
		}

		/** The same samples from this column and this row on. */
		public Viewport from(int offset) {
			return new Viewport(this.firstX, this.firstZ, this.step, this.skipped + offset, this.columns - offset, this.rows - offset);
		}

		/** Where the tile asks for the land of this column, not rounded to a block. */
		public float sampleX(int column) { return (this.skipped + column) * this.step + this.firstX; }
		public float sampleZ(int row) { return (this.skipped + row) * this.step + this.firstZ; }

		public int blockX(int column) { return (int) Math.floor(this.sampleX(column)); }
		public int blockZ(int row) { return (int) Math.floor(this.sampleZ(row)); }

		/** The column that shows this block, or the one next to it where none does. Can lie beside the picture. */
		public int columnOf(int blockX) {
			int near = (int) Math.round(this.columnAt(blockX + 0.5));
			return this.blockX(near) != blockX && this.blockX(near - 1) == blockX ? near - 1 : near;
		}

		public int rowOf(int blockZ) {
			int near = (int) Math.round(this.rowAt(blockZ + 0.5));
			return this.blockZ(near) != blockZ && this.blockZ(near - 1) == blockZ ? near - 1 : near;
		}

		/** Where a point of the world lies between the samples, which are the whole numbers. */
		public double columnAt(double x) { return (x - this.firstX) / this.step - this.skipped; }
		public double rowAt(double z) { return (z - this.firstZ) / this.step - this.skipped; }
	}

	/** Bounds of the native tile and half-open ranges of the viewport pixels it covers. */
	public record TileUpdate(int minX, int minZ, int side, int columnFrom, int columnTo, int rowFrom, int rowTo) {}

	public CompletableFuture<Void> requestTiles(Viewport viewport, Consumer<TileUpdate> tileReady) {
		return this.requestTiles(viewport, viewport.blockX((viewport.columns() - 1) / 2),
			viewport.blockZ((viewport.rows() - 1) / 2), tileReady);
	}

	/**
	 * Replaces the pending viewport. Each tile is announced on the worker, including cache hits, while its heights are available.
	 * Copy the needed pixels in the callback and forward those pixels to the UI. A callback already in progress can finish
	 * after replacement, so the UI must apply it only to the view that requested it. The future finishes after the callbacks.
	 */
	public CompletableFuture<Void> requestTiles(Viewport viewport, int priorityX, int priorityZ, Consumer<TileUpdate> tileReady) {
		return this.tiles.request(viewport, priorityX, priorityZ, tileReady);
	}

	public void cancelTiles() { this.tiles.cancel(); }

	/** Cancels refinement and releases the exact cache before the caller closes the terrain context. */
	@Override public void close() {
		this.closed = true;
		this.tiles.close();
	}
}
