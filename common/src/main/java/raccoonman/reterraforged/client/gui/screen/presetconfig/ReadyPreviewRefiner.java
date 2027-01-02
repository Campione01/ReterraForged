package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;

/**
 * The READY facts of one preview pane, drawn progressively. The pane starts a job for each frame it requests and installs it with the
 * frame; each render pass then takes the newest copy of the installed job, at most once per interval. The pane's READY result stays
 * open between frames, and is closed off the client thread when the result changes or the pane closes. Client thread only.
 */
final class ReadyPreviewRefiner implements AutoCloseable {
	/** Workers shared by the panes' coarse levels. Their number stays small next to the pools that generate the preview tiles. */
	static final int PARALLELISM = Math.max(1, Math.min(8, ThreadPools.availableProcessors() / 2));
	private static final Executor WORKERS = workers();
	// Logs each job's first image and exact completion when set.
	private static final boolean TIMING = Boolean.getBoolean("reterraforged.readyPreviewTiming");
	private final String pane;
	private final long intervalNanos;
	private final Executor workers;
	private final int parallelism;
	private final long publishNanos;
	private final int exactTileCap;
	private @Nullable Opened opened;
	private @Nullable ReadyPreviewJob pending, shown;
	private long shownVersion;
	private long lastApplied;
	private boolean timedComplete;
	private long lastPoll, longestPass;

	ReadyPreviewRefiner(String pane, long intervalMillis) {
		this(pane, intervalMillis, WORKERS, PARALLELISM, ReadyPreviewJob.PUBLISH_NANOS, ReadyPreviewJob.EXACT_TILE_CAP);
	}

	ReadyPreviewRefiner(String pane, long intervalMillis, Executor workers, int parallelism, long publishNanos, int exactTileCap) {
		this.pane = pane;
		this.intervalNanos = TimeUnit.MILLISECONDS.toNanos(intervalMillis);
		this.workers = workers;
		this.parallelism = parallelism;
		this.publishNanos = publishNanos;
		this.exactTileCap = exactTileCap;
	}

	/**
	 * Starts the frame of a view: the job's first copy is ready once its coarsest level is. Any earlier job stops at once, the one on
	 * display included, which keeps its last copy. Without a READY result the first copy is null at once.
	 *
	 * @param firstX where the first sample lies, see {@link ReadyPreviewBase.Viewport}
	 */
	ReadyPreviewJob start(@Nullable FluvialPreviewCoordinator.ReadyFacts ready, RenderMode mode, boolean geometry, float firstX,
		float firstZ, float step, int size, BooleanSupplier current) {
		return this.start(ready, mode, geometry, new ReadyPreviewBase.Viewport(firstX, firstZ, step, size, size), current, null);
	}

	ReadyPreviewJob start(@Nullable FluvialPreviewCoordinator.ReadyFacts ready, RenderMode mode, boolean geometry, ReadyPreviewBase.Viewport view,
		BooleanSupplier current, @Nullable CompletableFuture<? extends CellLookup> climate) {
		this.stop();
		if (ready == null || !current.getAsBoolean()) {
			this.pending = ReadyPreviewJob.settled(null);
			return this.pending;
		}
		var job = new ReadyPreviewJob(mode, geometry, view, ready.identity(), this.workers, this.parallelism, this.publishNanos,
			this.exactTileCap, current);
		this.pending = job;
		var opened = this.open(ready);
		opened.source.whenCompleteAsync((source, failure) -> {
			if (failure != null) {
				job.fail(failure);
			} else if (source.blocking()) {
				job.settle(ReadyPreviewFacts.render(ready, mode, view.firstX(), view.firstZ(), view.step(), view.columns(), current));
			} else {
				job.begin(source.source(), opened, climate);
			}
		}, this.workers).exceptionally(failure -> {
			job.fail(failure);
			return null;
		});
		return job;
	}

	/** The frame of the latest started job is now on display, with the job's first copy; any later copy is still to come. */
	void install() {
		this.shown = this.pending;
		var latest = this.shown == null ? null : this.shown.latest();
		this.shownVersion = this.shown == null ? 0 : this.shown.firstVersion();
		this.lastApplied = System.nanoTime();
		this.timedComplete = false;
		this.longestPass = 0;
		if (TIMING && latest != null && this.shown.firstNanos() >= 0) {
			RTFCommon.LOGGER.info("READY preview {}: first image {} ms after the request (coarse {} ms)", this.pane,
				millis(System.nanoTime() - this.shown.started()), millis(this.shown.firstNanos()));
		}
	}

	/**
	 * A newer copy of the frame on display, or null. The view still shows {@code ready}, and {@code wanted} says whether it still
	 * shows the job's facts; a job that is no longer wanted stops.
	 */
	@Nullable ReadyPreviewFacts.Grid poll(@Nullable FluvialPreviewCoordinator.ReadyFacts ready, boolean wanted) {
		long now = System.nanoTime();
		if (this.lastPoll != 0 && this.shown != null && this.shown.refining()) this.longestPass = Math.max(this.longestPass, now - this.lastPoll);
		this.lastPoll = now;
		if (this.opened != null && !this.opened.ready.equals(ready)) {
			this.stop();
			this.release();
		}
		if (!wanted && this.shown != null) this.shown.cancel();
		var job = this.shown;
		var latest = job == null ? null : job.latest();
		if (latest == null || latest.version() <= this.shownVersion) return null;
		if (!latest.complete() && now - this.lastApplied < this.intervalNanos) return null;
		this.shownVersion = latest.version();
		this.lastApplied = now;
		if (TIMING && latest.complete() && !this.timedComplete) {
			if (job.beyondTileCap()) {
				RTFCommon.LOGGER.info("READY preview {}: coarse image final {} ms after the request (worker {} ms, longest render pass {} ms, "
					+ "{} native tiles over the cap of {})", this.pane, millis(now - job.started()), millis(job.completeNanos()),
					millis(this.longestPass), job.nativeTiles(), this.exactTileCap);
			} else {
				RTFCommon.LOGGER.info("READY preview {}: exact image complete {} ms after the request (worker {} ms, longest render pass {} ms, "
					+ "{} native tiles)", this.pane, millis(now - job.started()), millis(job.completeNanos()), millis(this.longestPass),
					job.nativeTiles());
			}
			this.timedComplete = true;
		}
		return latest.grid();
	}

	/** Whether the frame on display is still being refined. */
	boolean refining() {
		return this.shown != null && this.shown.refining();
	}

	/** Whether the frame on display stays coarse: its view needs more native tiles than the cap, so no exact copy follows. */
	boolean coarse() {
		var job = this.shown;
		var latest = job == null ? null : job.latest();
		return latest != null && latest.complete() && job.beyondTileCap() && !job.cancelled();
	}

	/** Whether the frame on display holds its exact values. */
	boolean complete() {
		var latest = this.shown == null ? null : this.shown.latest();
		return latest != null && latest.complete() && latest.version() == this.shownVersion;
	}

	private void stop() {
		if (this.pending != null) this.pending.cancel();
		if (this.shown != null) this.shown.cancel();
	}

	@Override
	public void close() {
		this.stop();
		this.pending = this.shown = null;
		this.release();
	}

	private Opened open(FluvialPreviewCoordinator.ReadyFacts ready) {
		if (this.opened != null && (!this.opened.ready.equals(ready) || this.opened.source.isCompletedExceptionally())) this.release();
		if (this.opened == null) {
			var live = new AtomicBoolean(true);
			var source = CompletableFuture.supplyAsync(() -> Source.open(ready, live::get), this.workers);
			this.opened = new Opened(ready, live, source);
		}
		return this.opened;
	}

	// The result's source stops at once and closes on a worker, where it may wait for the tile worker to let go of it. Its jobs
	// have been stopped first.
	private void release() {
		var opened = this.opened;
		this.opened = null;
		if (opened == null) return;
		opened.live.set(false);
		opened.source.thenAcceptAsync(Source::close, this.workers);
	}

	private static long millis(long nanos) {
		return TimeUnit.NANOSECONDS.toMillis(nanos);
	}

	private static Executor workers() {
		var count = new AtomicInteger();
		var pool = new ThreadPoolExecutor(PARALLELISM, PARALLELISM, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
			Thread thread = new Thread(ThreadPools.RTF_GROUP, task, "RTF READY preview worker #" + count.getAndIncrement());
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		});
		pool.allowCoreThreadTimeOut(true);
		return pool;
	}

	/** The open READY result of a pane, and the lock its jobs request tiles under. */
	private record Opened(FluvialPreviewCoordinator.ReadyFacts ready, AtomicBoolean live, CompletableFuture<Source> source) {
		Opened {
			Objects.requireNonNull(ready);
		}
	}

	/** A READY result opened for progressive frames; a result that only gives blocking frames is drawn in one pass. */
	record Source(@Nullable ReadyPreviewSource source, boolean blocking) {
		static Source open(FluvialPreviewCoordinator.ReadyFacts ready, BooleanSupplier live) {
			PreviewProjection.Frame frame = ready.result().previewFacts(ready.identity(), live);
			if (frame instanceof ReadyPreviewSource source) return new Source(source, false);
			if (frame != null) {
				try {
					frame.close();
				} catch (Exception failure) {
					RTFCommon.LOGGER.error("Could not release a READY preview frame", failure);
				}
				return new Source(null, true);
			}
			return new Source(null, false);
		}

		void close() {
			if (this.source != null) this.source.close();
		}
	}
}
