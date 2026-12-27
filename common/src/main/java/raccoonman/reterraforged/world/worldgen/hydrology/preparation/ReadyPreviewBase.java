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
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.PreviewFlowArea;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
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
	private final List<ReadyPreviewStored> islands;
	private final Round6Contracts.Quantizer quantizer;
	private final BooleanSupplier current;
	private final double unitsPerNormalized;
	private final double seaLevel;
	private volatile boolean closed;

	/** Keep the terrain and READY inputs open and unchanged, and supply a thread-safe current predicate. */
	public ReadyPreviewBase(GeneratorContext terrain, FluvialOverlay fixed, BooleanSupplier current) {
		this.current = Objects.requireNonNull(current);
		this.heightmap = terrain.generator.getHeightmap();
		var levels = this.heightmap.levels();
		this.unitsPerNormalized = levels.worldHeight;
		this.seaLevel = levels.water * this.unitsPerNormalized;
		this.islands = fixed instanceof RealisticFluvialOverlay overlay
			? overlay.islands().stream().map(ReadyPreviewStored::new).toList() : List.of();
		this.quantizer = new Round6Contracts.Quantizer() {
			@Override public int solidTopY(double ground) { return levels.scale((float) (ground / levels.worldHeight)); }
			@Override public int waterTopY(double water) {
				return WaterSurfaceResolver.topBlock((float) (water / levels.worldHeight), levels);
			}
		};
		this.base = NativeAdaptivePlacementBase.preview(terrain, fixed,
			new SolveControlAdapter(() -> !current.getAsBoolean(), (stage, fraction) -> {}));
		this.tiles = new ReadyPreviewTiles(this.base, fixed, current);
	}

	public Round6Contracts.Quantizer quantizer() { return this.quantizer; }

	/** Reuse one sample per thread or worker. Heights and widths are in blocks and runoff area is in square blocks. */
	public static final class CoarsePoint {
		private final Cell cell = new Cell();
		private final ReadyPreviewStored.Sample stored = new ReadyPreviewStored.Sample();
		private double height, water, correction, channelWidth;
		private int solidTopY, waterTopY;
		private float runoffArea;
		private WetKind wet;
		private boolean usedLatticeTerrain;

		public double height() { return this.height; }
		public double water() { return this.water; }
		public double correction() { return this.correction; }
		public double channelWidth() { return this.channelWidth; }
		public int solidTopY() { return this.solidTopY; }
		public int waterTopY() { return this.waterTopY; }
		public float runoffArea() { return this.runoffArea; }
		public WetKind wet() { return this.wet; }
		public boolean usedLatticeTerrain() { return this.usedLatticeTerrain; }
		/** Packed class of the composed column. Provisional flow without known ground has no dry band. */
		public short columnClass() { return this.stored.columnClass; }
	}

	/**
	 * Samples provisional ground and water without generating a native tile. The boolean indicates READY ownership.
	 * Outside the result, the point still holds lattice terrain and the ordinary sea level where submerged.
	 * Concurrent calls on the same open preview are safe with a separate {@code out} for each thread.
	 */
	public boolean sampleCoarse(int x, int z, CoarsePoint out) {
		int island = this.sampleStored(x, z, out, true);
		if (!Double.isFinite(out.height)) {
			if (!out.usedLatticeTerrain) this.heightmap.applyLatticeTerrain(out.cell.reset(), x, z);
			out.usedLatticeTerrain = true;
			out.height = out.cell.height * this.unitsPerNormalized + out.correction;
		}
		if (out.solidTopY == Round6Contracts.NO_Y) {
			if (out.wet == WetKind.DRY && out.height < this.seaLevel) {
				out.water = this.seaLevel;
				out.wet = WetKind.SEA;
				out.waterTopY = this.quantizer.waterTopY(out.water);
			}
			if (Double.isFinite(out.water)) out.height = Math.min(out.height, out.water - StoredForm.Z_QUANTUM);
			out.solidTopY = this.quantizer.solidTopY(out.height);
		}
		if (island >= 0) this.applyDelta(island, x, z, out);
		return island >= 0;
	}

	private void applyDelta(int island, int x, int z, CoarsePoint out) {
		if (!this.islands.get(island).applyDelta(x, z, out.height, out.water, out.stored)) return;
		out.height = out.stored.height;
		out.water = out.stored.water;
		out.channelWidth = out.stored.channelWidth;
		out.wet = out.stored.wet;
		out.solidTopY = this.quantizer.solidTopY(out.height);
		out.waterTopY = Double.isFinite(out.water) ? this.quantizer.waterTopY(out.water) : Round6Contracts.NO_Y;
	}

	/**
	 * Samples the READY flow view using stored data alone. The accessor indexes already loaded flow by island order
	 * and may return null for an absent sidecar. Missing runoff area, water, or stored ground is represented by NaN.
	 * Concurrent calls on the same open preview are safe with a separate {@code out} for each thread and a
	 * thread-safe accessor over the published flow areas.
	 */
	public boolean sampleFlow(int x, int z, IntFunction<PreviewFlowArea> flowByIsland, CoarsePoint out) {
		int island = this.sampleStored(x, z, out, false);
		if (island < 0) return false;
		if (out.solidTopY == Round6Contracts.NO_Y && Double.isFinite(out.height)) {
			out.solidTopY = this.quantizer.solidTopY(out.height);
		}
		this.applyDelta(island, x, z, out);
		var flow = flowByIsland.apply(island);
		if (flow != null) out.runoffArea = flow.at(x, z);
		return true;
	}

	private int sampleStored(int x, int z, CoarsePoint out, boolean coarse) {
		out.stored.columnClass = 0;
		double base = Double.NaN;
		out.height = out.water = out.channelWidth = Double.NaN;
		out.correction = 0.0;
		out.runoffArea = Float.NaN;
		out.solidTopY = out.waterTopY = Round6Contracts.NO_Y;
		out.wet = WetKind.DRY;
		out.usedLatticeTerrain = false;
		for (int index = 0; index < this.islands.size(); index++) {
			var stored = this.islands.get(index);
			if (coarse && stored.hasTable() && !Double.isFinite(base) && stored.contains(x, z)) {
				this.heightmap.applyLatticeTerrain(out.cell.reset(), x, z);
				base = out.cell.height * this.unitsPerNormalized;
				out.usedLatticeTerrain = true;
			}
			if (!stored.sample(x, z, out.stored, base)) continue;
			out.height = out.stored.height;
			out.water = out.stored.water;
			out.correction = out.stored.correction;
			out.channelWidth = out.stored.channelWidth;
			out.wet = out.stored.wet;
			if (out.stored.column != null) {
				out.solidTopY = out.stored.column.solidTopY();
				out.waterTopY = out.stored.column.waterTopY();
			}
			if (out.wet == WetKind.DRY && out.stored.column == null
					|| (out.wet == WetKind.DRY || out.wet == WetKind.SEA) && stored.island().rills().usesSteps()) {
				// Approximate terrain can put certified dry ground below sea level.
				var plan = stored.island().rills();
				var rill = plan.isRiverColumnPlan() ? plan.at(x, z) : null;
				if (rill != null && (!rill.isWet() || out.wet == WetKind.DRY && out.stored.column == null)) {
					out.stored.columnClass = 0;
					out.height = out.solidTopY = rill.bedY();
					if (rill.isWet()) {
						out.water = out.waterTopY = rill.waterY();
						out.wet = WetKind.RIVER;
					} else {
						out.water = out.channelWidth = Double.NaN;
						out.waterTopY = Round6Contracts.NO_Y;
						out.wet = WetKind.DRY;
					}
				}
			}
			if (Double.isFinite(out.water) && out.waterTopY == Round6Contracts.NO_Y) {
				out.waterTopY = this.quantizer.waterTopY(out.water);
			}
			return index;
		}
		return -1;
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

	/** World-space pixel grid, with the same pixel-centre rounding as the READY editor. */
	public record Viewport(float originX, float originZ, float step, int columns, int rows) {
		public Viewport {
			if (!Float.isFinite(originX) || !Float.isFinite(originZ) || !Float.isFinite(step) || step <= 0.0F
					|| columns < 1 || rows < 1) throw new IllegalArgumentException("Invalid READY preview viewport");
		}

		public int blockX(int column) { return (int) Math.floor(this.originX + (column + 0.5) * this.step); }
		public int blockZ(int row) { return (int) Math.floor(this.originZ + (row + 0.5) * this.step); }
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
