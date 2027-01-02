package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;

/**
 * One view of a READY result, drawn progressively: the coarse levels on the workers, coarsest first, then the exact tiles from the
 * view's centre outward. Every step publishes a new copy of the frame; the first copy completes {@link #first()}. A job owns its
 * pixels, so nothing it computes reaches another view, and a cancelled job publishes nothing more. A plain view of the 3D pane needs
 * only the tops, which the source reads in one batch per level; the fact and flow views colour each point on its own. A view that
 * needs more native tiles than the cap keeps its finest coarse level as its last copy, since its exact tiles would take minutes.
 */
final class ReadyPreviewJob {
	/** The shortest time between two copies published while exact tiles arrive; the last copy is published at once. */
	static final long PUBLISH_NANOS = 100_000_000L;
	/**
	 * The most native tiles a view may need for its exact copy to be computed: a minute of tiles at the slowest rate measured on the
	 * owner's preset in quick hydrology, under load (144 cold tiles in 49 s, 341 ms a tile), so that a view within the cap is exact
	 * within about a minute. Zoom 100 needs 25 to 144 tiles in the editor's panes.
	 */
	static final int EXACT_TILE_CAP = Integer.getInteger("reterraforged.readyPreviewExactTiles", 176);
	private final RenderMode mode;
	private final boolean geometry;
	private final ReadyPreviewBase.Viewport view;
	private final PreviewProjection.Identity identity;
	private final Executor workers;
	private final int parallelism;
	private final BooleanSupplier current;
	private final long publishNanos;
	private final int exactTileCap;
	private final ReadyPreviewLayers layers;
	private final boolean batched;
	// The native tiles the view needs, once its coarse levels are done; -1 before.
	private volatile int nativeTiles = -1;
	private final CompletableFuture<ReadyPreviewFacts.Grid> first = new CompletableFuture<>();
	private final CompletableFuture<Void> finished = new CompletableFuture<>();
	private final AtomicLong versions = new AtomicLong();
	private final long started = System.nanoTime();
	private volatile @Nullable Published latest;
	private volatile boolean cancelled, failed;
	private volatile long firstNanos = -1, completeNanos = -1;
	// The version of the copy that completed first.
	private volatile long firstVersion;
	private @Nullable ReadyPreviewSource source;
	private @Nullable CompletableFuture<? extends CellLookup> climate;
	// Read with the first copy. Copies are made one after another.
	private @Nullable FlowLines lines;
	// The batch of the level in progress.
	private volatile @Nullable ReadyPreviewSource.Batch batch;
	private @Nullable Object tileLock;
	// Guarded by tileLock.
	private @Nullable CompletableFuture<Void> tiles;
	// Used on the tile worker only.
	private final ReadyPreviewSource.Probe exactProbe = new ReadyPreviewSource.Probe();
	private final ReadyPreviewLayers.Point exactPoint = new ReadyPreviewLayers.Point();
	private long lastPublish;

	/**
	 * A frame copy and its order among the job's copies. The complete copy is the last: it holds the exact values of every pixel, or the
	 * finest coarse level of a view beyond the tile cap.
	 */
	record Published(ReadyPreviewFacts.Grid grid, long version, boolean complete) {}

	ReadyPreviewJob(RenderMode mode, boolean geometry, ReadyPreviewBase.Viewport view, PreviewProjection.Identity identity,
		Executor workers, int parallelism, long publishNanos, int exactTileCap, BooleanSupplier current) {
		if (view.columns() != view.rows()) throw new IllegalArgumentException("READY preview views are square");
		this.mode = mode;
		this.geometry = geometry;
		this.view = view;
		this.identity = identity;
		this.workers = workers;
		this.parallelism = Math.max(1, parallelism);
		this.current = current;
		this.publishNanos = publishNanos;
		this.exactTileCap = exactTileCap;
		this.layers = new ReadyPreviewLayers(view.columns());
		this.batched = geometry && !mode.fluvialFacts();
	}

	/** A job with nothing to draw: its first copy is the given grid, or none. */
	static ReadyPreviewJob settled(@Nullable ReadyPreviewFacts.Grid grid) {
		var job = new ReadyPreviewJob();
		if (grid != null) job.latest = new Published(grid, job.versions.incrementAndGet(), true);
		job.firstVersion = job.versions.get();
		job.first.complete(grid);
		job.firstNanos = job.completeNanos = 0;
		job.finished.complete(null);
		return job;
	}

	private ReadyPreviewJob() {
		this.mode = RenderMode.HYPSOMETRIC;
		this.geometry = false;
		this.view = null;
		this.identity = null;
		this.workers = Runnable::run;
		this.parallelism = 1;
		this.current = () -> false;
		this.publishNanos = 0;
		this.exactTileCap = 0;
		this.layers = null;
		this.batched = false;
	}

	/** The first copy of the frame, from the coarsest level; null when the result has no facts to give. */
	CompletableFuture<ReadyPreviewFacts.Grid> first() {
		return this.first;
	}

	CompletableFuture<Void> finished() {
		return this.finished;
	}

	@Nullable Published latest() {
		return this.latest;
	}

	/** The version of the first copy once {@link #first()} has completed; a pane that shows that copy hands on only later ones. */
	long firstVersion() {
		return this.firstVersion;
	}

	/** Whether copies with finer values are still to come. */
	boolean refining() {
		return this.first.isDone() && !this.first.isCompletedExceptionally() && this.completeNanos < 0 && !this.cancelled && !this.failed;
	}

	long started() {
		return this.started;
	}

	/** Nanoseconds from the request to the first copy and to the complete copy, or -1. */
	long firstNanos() {
		return this.firstNanos;
	}

	long completeNanos() {
		return this.completeNanos;
	}

	/** The native tiles the view needs for its exact copy, once its coarse levels are done; -1 before. */
	int nativeTiles() {
		return this.nativeTiles;
	}

	/** Whether the view needs more native tiles than the cap, so that its last copy is its finest coarse level. */
	boolean beyondTileCap() {
		return this.nativeTiles > this.exactTileCap;
	}

	/** Whether the job was stopped: superseded, or its view no longer shows its result. */
	boolean cancelled() {
		return this.cancelled;
	}

	/** Starts on the source of the job's READY result; a null source means the result has no facts to give. */
	void begin(@Nullable ReadyPreviewSource source, Object tileLock) {
		this.begin(source, tileLock, null);
	}

	void begin(@Nullable ReadyPreviewSource source, Object tileLock, @Nullable CompletableFuture<? extends CellLookup> climate) {
		if (source == null) {
			this.settle(null);
			return;
		}
		this.source = source;
		this.climate = climate;
		this.tileLock = tileLock;
		this.runLevel(0);
	}

	/** Publishes a frame computed in one pass as complete. */
	void settle(@Nullable ReadyPreviewFacts.Grid grid) {
		if (!this.live()) {
			this.cancel();
			return;
		}
		if (grid != null) this.latest = new Published(grid, this.versions.incrementAndGet(), true);
		this.completeNanos = System.nanoTime() - this.started;
		this.firstNanos = this.completeNanos;
		this.firstVersion = this.versions.get();
		this.first.complete(grid);
		this.finished.complete(null);
	}

	void fail(Throwable failure) {
		if (this.cancelled) return;
		this.failed = true;
		if (!this.first.completeExceptionally(failure)) {
			RTFCommon.LOGGER.error("Could not refine the READY preview", failure);
		}
		this.cancelBatch();
		this.cancelTiles();
		this.finished.complete(null);
	}

	/** Stops the job: it computes and publishes nothing more. Safe from any thread, any number of times. */
	void cancel() {
		synchronized (this) {
			this.cancelled = true;
		}
		this.first.completeExceptionally(new CancellationException("READY preview superseded"));
		this.cancelBatch();
		this.cancelTiles();
		this.finished.complete(null);
	}

	private void cancelBatch() {
		var batch = this.batch;
		if (batch != null) batch.cancel().run();
	}

	private void cancelTiles() {
		Object lock = this.tileLock;
		if (lock == null) return;
		synchronized (lock) {
			if (this.tiles != null) this.tiles.cancel(false);
		}
	}

	private boolean live() {
		return !this.cancelled && !this.failed && this.current.getAsBoolean();
	}

	// A failure of a view that is gone is only the view going away.
	private void stop(Throwable failure) {
		if (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
		if (failure instanceof CancellationException || !this.live()) {
			if (!this.failed) this.cancel();
		} else {
			this.fail(failure);
		}
	}

	private void runLevel(int level) {
		if (this.batched) {
			this.runBatch(level);
		} else {
			this.runPoints(level);
		}
	}

	// The batch writes into arrays of this level alone, which are read only once it has settled without being cancelled.
	private void runBatch(int level) {
		if (!this.live()) {
			if (!this.failed) this.cancel();
			return;
		}
		int size = this.layers.size(), offset = ReadyPreviewLayers.offset(level, size);
		int samples = ReadyPreviewLayers.lattice(level, size).length;
		samples *= samples;
		var grid = new ReadyPreviewBase.CoarseGrid(new int[samples], new int[samples], new boolean[samples]);
		// The batch samples from the view's first pixel on, so it reads the level's lattice in a view that starts there.
		var batch = this.source.coarseGrid(this.view.from(offset), ReadyPreviewLayers.STRIDES[level], grid, this.workers);
		this.batch = batch;
		if (!this.live()) batch.cancel().run();
		batch.completion().whenComplete((work, failure) -> {
			try {
				if (failure != null) {
					this.stop(failure);
				} else if (this.live()) {
					this.layers.writeGrid(level, grid);
					this.levelDone(level);
				} else if (!this.failed) {
					this.cancel();
				}
			} catch (RuntimeException | Error late) {
				this.stop(late);
			}
		});
	}

	// The level's lattice rows are spread over the workers; the last worker to finish publishes the level.
	private void runPoints(int level) {
		int[] samples = ReadyPreviewLayers.lattice(level, this.layers.size());
		int tasks = Math.min(this.parallelism, samples.length);
		var remaining = new AtomicInteger(tasks);
		for (int task = 0; task < tasks; task++) {
			int offset = task;
			this.workers.execute(() -> {
				try {
					this.sampleRows(samples, offset, tasks);
				} catch (RuntimeException | Error failure) {
					this.stop(failure);
				} finally {
					if (remaining.decrementAndGet() == 0) this.levelDone(level);
				}
			});
		}
	}

	private void sampleRows(int[] samples, int offset, int stride) {
		var probe = new ReadyPreviewSource.Probe();
		var point = new ReadyPreviewLayers.Point();
		int size = this.layers.size();
		for (int i = offset; i < samples.length; i += stride) {
			if (!this.live()) return;
			int row = samples[i];
			int z = this.view.blockZ(row);
			for (int column : samples) {
				int at = row * size + column;
				if (this.layers.sampled(at)) continue;
				point.owned = this.source.coarse(this.mode, this.geometry, this.view.blockX(column), z, probe, point);
				this.layers.write(at, point, false);
			}
		}
	}

	private void levelDone(int level) {
		if (!this.live()) {
			if (!this.failed) this.cancel();
			return;
		}
		boolean last = level == ReadyPreviewLayers.FINEST && !this.withinTileCap();
		var published = this.publish(level, last);
		if (published == null) {
			this.cancel();
			return;
		}
		if (level == 0) {
			this.firstNanos = System.nanoTime() - this.started;
			this.firstVersion = published.version();
			this.first.complete(published.grid());
		}
		if (last) {
			this.completeNanos = System.nanoTime() - this.started;
			this.finished.complete(null);
		} else if (level < ReadyPreviewLayers.FINEST) {
			this.runLevel(level + 1);
		} else if (this.climate == null) {
			this.requestExact(null);
		} else {
			// The first draft releases terrain generation. Only the exact pass needs that frame's climate.
			this.climate.thenAccept(this::requestExact).exceptionally(failure -> {
				this.stop(failure);
				return null;
			});
			this.climate = null;
		}
	}

	// Counts the tiles the exact copy would generate, from the pixels every coarse level has read by now.
	private boolean withinTileCap() {
		this.nativeTiles = this.layers.nativeTiles(this.view, this.source.exactTileSide());
		return this.nativeTiles <= this.exactTileCap;
	}

	// Tile requests of one source are made under its lock, so a job cancelled before its request can never replace a newer job's.
	// The lock covers no call to the job's own test of the view, which may take the editor's locks.
	private void requestExact(@Nullable CellLookup climate) {
		if (!this.live()) {
			if (!this.failed) this.cancel();
			return;
		}
		CompletableFuture<Void> requested;
		synchronized (this.tileLock) {
			if (this.cancelled || this.failed) return;
			this.lastPublish = System.nanoTime();
			try {
				requested = this.source.requestTiles(this.view, tile -> this.tileReady(tile, climate));
			} catch (IllegalStateException closed) {
				this.cancel();
				return;
			}
			this.tiles = requested;
		}
		requested.whenComplete((done, failure) -> {
			try {
				if (failure == null) this.finish(climate);
				else this.stop(failure);
			} catch (RuntimeException | Error late) {
				this.stop(late);
			}
		});
	}

	// On the tile worker. The tile's heights stay cached until the worker loads another tile.
	private void tileReady(ReadyPreviewBase.TileUpdate tile, @Nullable CellLookup climate) {
		if (!this.live()) {
			this.cancel();
			return;
		}
		int size = this.layers.size();
		for (int row = tile.rowFrom(); row < tile.rowTo(); row++) {
			int z = this.view.blockZ(row);
			for (int column = tile.columnFrom(); column < tile.columnTo(); column++) {
				this.exactProbe.climate(climate, column, row);
				this.source.exact(this.mode, this.view.blockX(column), z, this.exactProbe, this.exactPoint);
				this.layers.write(row * size + column, this.exactPoint, true);
			}
		}
		long now = System.nanoTime();
		if (now - this.lastPublish >= this.publishNanos) {
			this.lastPublish = now;
			this.publish(ReadyPreviewLayers.FINEST, false);
		}
	}

	// Pixels of tiles the worker skipped own no ground, so their exact values are none; a cached tile still answers for its own.
	private void finish(@Nullable CellLookup climate) {
		if (!this.live()) {
			this.cancel();
			return;
		}
		int size = this.layers.size();
		for (int row = 0; row < size; row++) {
			int z = this.view.blockZ(row);
			for (int column = 0; column < size; column++) {
				int at = row * size + column;
				if (this.layers.exact(at)) continue;
				this.exactProbe.climate(climate, column, row);
				this.source.exact(this.mode, this.view.blockX(column), z, this.exactProbe, this.exactPoint);
				this.layers.write(at, this.exactPoint, true);
			}
		}
		this.publish(ReadyPreviewLayers.FINEST, true);
		this.completeNanos = System.nanoTime() - this.started;
		this.finished.complete(null);
	}

	private @Nullable Published publish(int level, boolean complete) {
		if (!this.live()) return null;
		if (this.versions.get() == 0 && this.mode == RenderMode.FLUVIAL_FLOW) {
			try {
				this.lines = this.source.flowLines(this.view, () -> {
					if (!this.live()) throw new CancellationException();
				});
			} catch (CancellationException stopped) {
				return null;
			}
			if (!this.live()) return null;
		}
		var grid = this.layers.snapshot(level, this.mode, this.identity, this.lines);
		if (!this.live()) return null;
		// Keep the editor's current-view check outside the lock. Only the handoff competes with cancel().
		synchronized (this) {
			if (this.cancelled || this.failed) return null;
			this.latest = new Published(grid, this.versions.incrementAndGet(), complete);
			return this.latest;
		}
	}
}
