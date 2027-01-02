package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.google.common.base.Suppliers;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.DeltaShore;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.PendingTile;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;

/**
 * The REALISTIC state machine of PIPELINE-SPEC 4.2. It holds at most one published result and, while a run publishes, the new one;
 * a result is drawn only while it is current (READY) or being published, never while STALE.
 *
 * Events from the editor come on the client thread; completion and progress of a run are handed to {@code callbacks} (the client
 * executor in the game) and dropped when they belong to an older run. Only one run exists at a time: Start is refused while busy,
 * and CANCELLING is busy until the run's future completes, so a second run never starts while the first holds its memory.
 */
public final class FluvialPreviewCoordinator implements AutoCloseable {
	public static final String NO_OVERLAY = "none";
	public static final long PUBLICATION_TIMEOUT_MILLIS = 30_000L;

	private final Executor callbacks;
	private final LongSupplier clock;
	private final Consumer<String> failureLog, refusalLog;
	private volatile BooleanSupplier startsHeld = () -> false;
	private String preset = "";
	// Since the last draft; what the state says is still about the preset before.
	private boolean anotherPreset;
	private String startedPreset = "";
	private String startedQuality = "UNKNOWN";
	private FluvialPreviewState state = FluvialPreviewState.NO_RESULT;
	private long stateRevision;
	private boolean realisticEnabled;
	@Nullable
	private FluvialDraft draft;
	@Nullable
	private FluvialEstimateSession.Placement placement;
	@Nullable
	private FluvialDraft startedDraft;
	@Nullable
	private FluvialEstimateSession.Placement startedPlacement;
	@Nullable
	private Held result;
	@Nullable
	private Held pending;
	@Nullable
	private FluvialComputation.Job job;
	private long generation;
	private FluvialProgressSnapshot progress = FluvialProgressSnapshot.idle();
	private FluvialProgressSnapshot timedProgress = this.progress;
	private long startedAt;
	private long reportedAt;
	private long initialEstimate;
	private int initialIslands;
	private String error = "";
	@Nullable
	private Throwable failure;
	@Nullable
	private Runnable drawnChanged;
	private long publishingSince;
	// The previews a new result waits for.
	private boolean awaits2D = true, awaits3D = true;
	private boolean closed;

	public FluvialPreviewCoordinator(Executor callbacks, LongSupplier clock) {
		this(callbacks, clock, line -> org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").error(line),
			line -> org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").warn(line));
	}

	FluvialPreviewCoordinator(Executor callbacks, LongSupplier clock, Consumer<String> failureLog) {
		this(callbacks, clock, failureLog, failureLog);
	}

	/** {@code refusalLog} gets the refusals the panel explains to the player; they are no defects. */
	private FluvialPreviewCoordinator(Executor callbacks, LongSupplier clock, Consumer<String> failureLog, Consumer<String> refusalLog) {
		this.callbacks = callbacks;
		this.clock = clock;
		this.failureLog = failureLog;
		this.refusalLog = refusalLog;
	}

	/**
	 * Called (through the callback executor) whenever an asynchronous event changed what previews must generate with: a run reached
	 * PUBLISHING, a cancelled or failed run fell back to the previous result, or a publication failed. Draft changes do not call
	 * it; the editor regenerates after them anyway.
	 */
	public synchronized void setDrawnChangedListener(@Nullable Runnable listener) {
		this.drawnChanged = listener;
	}

	/**
	 * Which preset the drafts from now on belong to, by a name that stays while it is edited. A result that was computed for another one is
	 * no old result of this preset: where it does not fit, there is none.
	 */
	public synchronized void editing(String preset) {
		if (preset.equals(this.preset)) return;
		this.preset = preset;
		this.anotherPreset = true;
	}

	/** A preset has another name now, with its first file or a new one. What was computed for it stays its own, and none of whichever gets the old name. */
	public synchronized void renamed(String from, String to) {
		if (this.preset.equals(from)) this.preset = to;
		if (this.startedPreset.equals(from)) this.startedPreset = to;
		if (this.result != null && this.result.preset.equals(from)) this.result.preset = to;
		if (this.pending != null && this.pending.preset.equals(from)) this.pending.preset = to;
	}

	/** Called on every setting change and preview regeneration with the current hydrology mode and draft. */
	public void updateDraft(boolean realistic, @Nullable FluvialDraft draft) {
		this.updateDraft(realistic, draft, null);
	}

	public synchronized void updateDraft(boolean realistic, @Nullable FluvialDraft draft, @Nullable FluvialEstimateSession.Placement placement) {
		if (this.closed) {
			return;
		}
		boolean wasEnabled = this.realisticEnabled;
		this.realisticEnabled = realistic;
		this.draft = draft;
		this.placement = placement;
		if (this.state.busy() || !realistic) {
			return;
		}
		boolean another = this.anotherPreset;
		this.anotherPreset = false;
		if (!wasEnabled || another || this.state == FluvialPreviewState.READY || this.state == FluvialPreviewState.STALE
			|| this.state == FluvialPreviewState.NO_RESULT && this.result != null
			// The picture of a newer result has failed. Its reason stays while its settings do.
			|| this.state == FluvialPreviewState.FAILED && this.hasResult() && !this.failedWithThisDraft()) {
			this.setState(this.evaluate());
		}
	}

	public synchronized boolean needsSpawnConfirmation() {
		return this.realisticEnabled && this.state == FluvialPreviewState.STALE && this.result != null
			&& this.draft != null && !this.draft.selectedSpawn() && this.draft.sameIdentity(this.result.result.identity());
	}

	/** An unproved automatic change is stale for both Done and Export while planning runs off the client thread. */
	public synchronized @Nullable Consumer<String> spawnConfirmation(FluvialDraft request) {
		if (!this.needsSpawnConfirmation() || !request.equals(this.draft)) return null;
		Held held = this.result;
		return primary -> this.callbacks.execute(() -> this.confirmSpawn(held, request, primary));
	}

	/** Runs on the thread the editor changes drafts and keys on, which is where a report must be checked against them. */
	public void executeOnClient(Runnable task) {
		this.callbacks.execute(task);
	}

	/** The same check for the draft now shown, for a primary island that arrives after the draft changed. */
	public synchronized void confirmCurrentSpawn(String primary) {
		var confirmation = this.draft == null ? null : this.spawnConfirmation(this.draft);
		if (confirmation != null) confirmation.accept(primary);
	}

	private synchronized void confirmSpawn(Held held, FluvialDraft request, String primary) {
		if (this.closed || !this.realisticEnabled || this.state != FluvialPreviewState.STALE
			|| this.result != held || !request.equals(this.draft)) return;
		String before = this.drawnIdentity();
		held.result.confirmAutomaticSpawn(request, primary);
		this.setState(this.evaluate());
		this.notifyIfDrawnChanged(before);
	}

	/** @param startsHeld whether no run may start now, as while a result is written into a datapack; client thread. A run that is under way can still be cancelled */
	public void holdStarts(BooleanSupplier startsHeld) {
		this.startsHeld = startsHeld;
	}

	public boolean canStart() {
		// Asked before this object is locked, as what holds the starts has a lock of its own.
		return !this.startsHeld.getAsBoolean() && this.startable();
	}

	private synchronized boolean startable() {
		return !this.closed && this.realisticEnabled && this.draft != null && !this.state.busy();
	}

	/** Start (or Recompute): freezes the current draft. The current result stays held as the previous one but is not drawn. */
	public boolean start(FluvialComputation computation) {
		return start(computation, null);
	}

	public boolean start(FluvialComputation computation, @Nullable FluvialEstimateSession.Forecast forecast) {
		return !this.startsHeld.getAsBoolean() && this.begin(computation, forecast);
	}

	private synchronized boolean begin(FluvialComputation computation, @Nullable FluvialEstimateSession.Forecast forecast) {
		if (!this.startable() || computation == null) {
			return false;
		}
		long run = ++this.generation;
		FluvialDraft frozen = this.draft;
		this.startedDraft = frozen;
		this.startedPreset = this.preset;
		this.startedQuality = computation.quality();
		this.startedPlacement = this.placement;
		this.setState(FluvialPreviewState.COMPUTING);
		this.error = "";
		this.failure = null;
		this.progress = FluvialProgressSnapshot.idle();
		this.timedProgress = this.progress;
		this.startedAt = this.clock.getAsLong();
		this.reportedAt = this.startedAt;
		this.initialEstimate = forecast == null ? 0L : Math.round(forecast.seconds().unmeasuredSeconds() * 1000);
		this.initialIslands = forecast == null ? 0 : forecast.islands();
		FluvialComputation.Job started;
		try {
			started = computation.start(frozen, (snapshot) -> this.callbacks.execute(() -> this.progressed(run, snapshot)));
		} catch (RuntimeException | OutOfMemoryError failure) {
			this.failComputation("START", failure);
			return false;
		}
		this.job = started;
		started.completion().whenComplete((value, failure) -> this.callbacks.execute(() -> this.completed(run, value, failure)));
		return true;
	}

	/**
	 * A Start the editor's own memory admission already refuses: nothing is submitted. The refusal is shown and logged as a refused
	 * run would be, and a previous result stays as it was.
	 */
	public boolean refuse(String quality, FluvialPreparationRefusedException refusal) {
		return !this.startsHeld.getAsBoolean() && this.refused(quality, refusal);
	}

	private synchronized boolean refused(String quality, FluvialPreparationRefusedException refusal) {
		if (!this.startable()) {
			return false;
		}
		++this.generation;
		this.startedDraft = this.draft;
		this.startedQuality = quality;
		this.startedPlacement = this.placement;
		this.progress = FluvialProgressSnapshot.idle();
		this.timedProgress = this.progress;
		this.failComputation("START", refusal);
		return true;
	}

	/** The draft a Start would freeze now. */
	@Nullable
	public synchronized FluvialDraft draft() {
		return this.draft;
	}

	public synchronized void cancel() {
		org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").debug("REALISTIC cancel requested in {}", this.state);
		if (this.state != FluvialPreviewState.COMPUTING) {
			return;
		}
		this.setState(FluvialPreviewState.CANCELLING);
		FluvialComputation.Job running = this.job;
		if (running != null) {
			running.cancel();
		}
	}

	/** A preview frame was drawn with the overlay of this identity ({@link #drawnIdentity()} when its context was built). */
	public synchronized void frameShown(boolean threeDimensional, String identity) {
		if (this.pending == null && !this.awaitingFrames()) return;
		Held held = this.pending != null ? this.pending : this.result;
		boolean current = held.result.identity().contentHash().equals(identity);
		if (threeDimensional) held.shown3D = current;
		else held.shown2D = current;
		this.settleFrames(held);
	}

	/**
	 * Which previews are on display, both to begin with. A new result is published as soon as these have drawn it: one that is not on display
	 * draws nothing, and would hold the result back until the time limit. Client thread.
	 */
	public synchronized void setPreviewsOnDisplay(boolean twoDimensional, boolean threeDimensional) {
		if (!twoDimensional && !threeDimensional) throw new IllegalArgumentException("One preview has to be on display");
		this.awaits2D = twoDimensional;
		this.awaits3D = threeDimensional;
		if (this.pending != null || this.awaitingFrames()) this.settleFrames(this.pending != null ? this.pending : this.result);
	}

	private void settleFrames(Held held) {
		if (this.awaits2D && !held.shown2D || this.awaits3D && !held.shown3D) return;
		if (this.pending != null) this.publish(null);
		else held.notice = null;
	}

	private void publish(@Nullable Throwable notice) {
		Held previous = this.result;
		this.result = this.pending;
		this.pending = null;
		this.result.notice = notice;
		if (previous != null) previous.release();
		this.setState(this.evaluate());
	}

	public synchronized boolean awaitingFrames() {
		return this.state == FluvialPreviewState.READY && this.result != null && this.result.notice != null;
	}

	/** A preview frame could not be built with the new overlay, or the overlay could not be opened. */
	public synchronized void frameFailed(Throwable cause) {
		boolean late = this.awaitingFrames() && this.result.notice instanceof PreviewTimeout;
		if (this.pending == null && !late) return;
		String before = this.drawnIdentity();
		boolean verified = late || this.pending.result.verifiedForPublication();
		var failure = new PreviewFailure(cause, verified);
		if (verified && FluvialMessages.previewMemory(cause)) {
			this.logFailure("PUBLISHING", this.startedDraft.fastMode(), this.startedQuality, failure);
			if (late) this.result.notice = failure;
			else this.publish(failure);
		} else {
			if (late) {
				this.result.release();
				this.result = null;
			}
			this.failPublication(failure);
		}
		this.notifyIfDrawnChanged(before);
	}

	/** A slow preview cannot invalidate files the service has already verified. */
	public synchronized void tick() {
		if (this.pending != null && this.clock.getAsLong() - this.publishingSince > PUBLICATION_TIMEOUT_MILLIS) {
			String before = this.drawnIdentity();
			var timeout = new PreviewTimeout(this.awaits2D && !this.pending.shown2D, this.awaits3D && !this.pending.shown3D);
			if (this.pending.result.verifiedForPublication()) {
				org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").info("REALISTIC preview pending: mode={} quality={} {}",
					this.startedDraft.fastMode() ? "QUICK" : "FULL", this.startedQuality, timeout.getMessage());
				this.publish(timeout);
			} else {
				this.failPublication(timeout);
			}
			this.notifyIfDrawnChanged(before);
		}
	}

	/** The overlay previews must generate with now; null unless the result is current or being published. */
	@Nullable
	public synchronized FluvialOverlay drawnOverlay() {
		Held drawn = this.drawn();
		return drawn == null ? null : drawn.overlay;
	}

	/**
	 * The same for one frame that shows biomes: its lakes lie in the land of the world to be made, which decides which of them freeze.
	 *
	 * @param land asked once at most, on one of the threads that make the frame; may give null
	 */
	@Nullable
	public synchronized FluvialOverlay drawnOverlay(Supplier<LandTemperature> land) {
		FluvialOverlay overlay = this.drawnOverlay();
		return overlay == null ? null : new RetainedOverlay(overlay, Suppliers.memoize(land::get));
	}

	/** The identity of {@link #drawnOverlay()}, which a frame reports back through {@link #frameShown}. */
	public synchronized String drawnIdentity() {
		Held drawn = this.drawn();
		return drawn == null || drawn.overlay == null ? NO_OVERLAY : drawn.result.identity().contentHash();
	}

	/** Whether Done may publish this draft: READY with a result computed for exactly it (4.7). */
	public synchronized boolean readyFor(@Nullable FluvialDraft draft) {
		return this.readyResult(draft) != null;
	}

	@Nullable
	public synchronized FluvialResult readyResult(@Nullable FluvialDraft draft) {
		if (this.closed || !this.realisticEnabled || this.state != FluvialPreviewState.READY || this.result == null || draft == null || !matches(this.result.result, draft)) {
			return null;
		}
		return this.result.result;
	}

	/**
	 * The held result when it was computed for exactly this draft, whatever the editor shows now. Export on the preset list asks
	 * for a saved preset, which the editor's current draft need not be, and the list has no REALISTIC page to make it current.
	 */
	@Nullable
	public synchronized FluvialResult resultFor(@Nullable FluvialDraft draft) {
		if (this.closed || this.result == null || draft == null || !matches(this.result.result, draft)) {
			return null;
		}
		return this.result.result;
	}

	public synchronized FluvialPreviewState state() {
		return this.state;
	}

	/** Changes only when the coordinator enters another state, including transitions between frames. */
	public synchronized long stateRevision() {
		return this.stateRevision;
	}

	private void setState(FluvialPreviewState next) {
		if (this.state != next) {
			this.state = next;
			this.stateRevision++;
		}
	}

	public synchronized boolean realisticEnabled() {
		return this.realisticEnabled;
	}

	public synchronized FluvialProgressSnapshot progress() {
		return this.progress;
	}

	/**
	 * Start with the editor forecast during discovery. A new measured pace replaces the previous
	 * forecast even when it predicts a later finish. Only the displayed clock advances between reports.
	 */
	public synchronized FluvialProgressSnapshot liveProgress() {
		FluvialProgressSnapshot reported = this.progress;
		if (!this.state.busy()) {
			return reported;
		}
		long now = this.clock.getAsLong();
		int islands = reported.islandCount();
		long remaining = this.timedProgress.estimatedRemainingMillis();
		long suffix = this.timedProgress.suffixMillis();
		if (remaining == FluvialProgressSnapshot.ETA_ESTIMATING && this.initialEstimate > 0L) {
			remaining = this.initialEstimate;
			if (islands == 0) islands = this.initialIslands;
		}
		if (remaining >= 0L) {
			// Only the active phase can spend its estimate between reports.
			long current = remaining - suffix;
			long age = Math.max(0L, now - this.reportedAt);
			long left = this.initialEstimate > 0L && age > current / 2
				? Math.round(0.25 * current * current / age) : Math.max(0L, current - age);
			remaining = Math.max(1_000L, suffix + left);
		}
		return new FluvialProgressSnapshot(reported.islandIndex(), islands, reported.stage(), reported.stageProgress(),
			reported.totalProgress(), Math.max(reported.elapsedMillis(), now - this.startedAt), remaining, suffix, reported.memoryDecision());
	}

	/** The message of the last failed run or publication; empty when there is none. */
	public synchronized String error() {
		return this.error;
	}

	/** The failure behind {@link #error()}, including a failed preview publication. */
	@Nullable
	public synchronized Throwable failure() {
		return this.failure;
	}

	/**
	 * One reading for what is drawn over the preview. The diagnostic accessors retain the original failure.
	 * {@code draftBound} marks a memory refusal, with or without a forecast: it explains only the draft and workspace it was
	 * started for.
	 */
	public record Display(FluvialPreviewState state, String error, @Nullable Throwable failure, boolean draftBound,
			@Nullable Throwable previewNotice) {
		public Display(FluvialPreviewState state, String error, @Nullable Throwable failure, boolean draftBound) {
			this(state, error, failure, draftBound, null);
		}

		/** Whether {@link #failure} is that of a picture and the computation behind it has succeeded. Not whether it belongs to the settings as they are now. */
		public boolean previewFailed() {
			return this.failure instanceof PreviewFailure frame && frame.verified;
		}
	}

	public synchronized Display display() {
		var refusal = FluvialPreparationRefusedException.find(this.failure);
		boolean draftBound = refusal != null && refusal.kind() == FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY
			|| FluvialMessages.memoryFailure(this.failure);
		if (draftBound && (this.closed || !this.realisticEnabled || !Objects.equals(this.startedDraft, this.draft)
			|| !Objects.equals(this.startedPlacement, this.placement))) {
			return new Display(this.state == FluvialPreviewState.FAILED ? FluvialPreviewState.NO_RESULT : this.state, "", null, false);
		}
		return new Display(this.state, this.error, this.failure, draftBound, this.awaitingFrames() ? this.result.notice : null);
	}

	/** Whether the last failure is that of a Start with the settings as they are now. Another Start or another setting may well succeed. */
	public synchronized boolean failedWithThisDraft() {
		return this.realisticEnabled && !this.state.busy() && !this.error.isEmpty() && Objects.equals(this.startedDraft, this.draft)
			&& Objects.equals(this.startedPlacement, this.placement);
	}

	/** The result previews draw now (READY or being published), for queries beyond the overlay; null otherwise. */
	@Nullable
	public synchronized FluvialResult drawnResult() {
		Held drawn = this.drawn();
		return drawn == null ? null : drawn.result;
	}

	/** Both preview panes bind to the generation that produced the held READY result. */
	@Nullable
	public synchronized ReadyFacts readyFacts() {
		if (this.closed || !this.realisticEnabled || this.state != FluvialPreviewState.READY || this.result == null) return null;
		var identity = this.result.result.identity();
		return new ReadyFacts(this.result.result,
			new PreviewProjection.Identity(identity.contentHash(), this.result.generation, identity.manifestKey()));
	}

	/**
	 * The READY result a picture may be made of. None while the pictures of its publication are still awaited: those were asked for before it was
	 * READY, and one with its facts would take their place.
	 */
	@Nullable
	public synchronized ReadyFacts pictureFacts() {
		return this.awaitingFrames() ? null : this.readyFacts();
	}

	public synchronized boolean isReady(ReadyFacts facts) {
		return !this.closed && this.realisticEnabled && this.state == FluvialPreviewState.READY && this.result != null
			&& this.result.result == facts.result() && this.result.generation == facts.identity().generation();
	}

	public record ReadyFacts(FluvialResult result, PreviewProjection.Identity identity) {}

	/** A scan can outlast the editor. Pin the exact generation it was asked about until its last tile has closed. */
	public void readForAudit(ReadyFacts ready, Supplier<LandTemperature> land, Consumer<FluvialOverlay> scan) {
		Held held;
		FluvialOverlay overlay;
		synchronized (this) {
			if (!this.isReady(ready)) throw new CancellationException();
			held = this.result;
			overlay = this.drawnOverlay(land);
			held.readers++;
		}
		try {
			scan.accept(overlay);
		} finally {
			synchronized (this) {
				if (--held.readers == 0 && held.released) held.result.release();
			}
		}
	}

	/** Whether a result is held that was computed for this preset, or for exactly the same land. */
	public synchronized boolean hasResult() {
		return this.result != null && (this.result.preset.equals(this.preset) || this.draft != null && this.draft.sameIdentity(this.result.result.identity()));
	}

	@Override
	public synchronized void close() {
		if (this.closed) {
			return;
		}
		this.closed = true;
		this.generation++;
		FluvialComputation.Job running = this.job;
		this.job = null;
		if (running != null) {
			running.cancel();
		}
		if (this.pending != null) {
			this.pending.release();
			this.pending = null;
		}
		if (this.result != null) {
			this.result.release();
			this.result = null;
		}
	}

	private synchronized void progressed(long run, FluvialProgressSnapshot snapshot) {
		if (this.closed || run != this.generation || this.state != FluvialPreviewState.COMPUTING || snapshot == null) {
			return;
		}
		this.progress = snapshot.monotonicAfter(this.progress);
		// An untimed progress event does not restart or discard the last measured countdown.
		if (snapshot.estimatedRemainingMillis() != FluvialProgressSnapshot.ETA_ESTIMATING) {
			this.timedProgress = this.progress;
			this.reportedAt = this.clock.getAsLong();
		}
	}

	private synchronized void completed(long run, @Nullable FluvialResult value, @Nullable Throwable failure) {
		if (this.closed || run != this.generation) {
			if (value != null) {
				value.release();
			}
			return;
		}
		String before = this.drawnIdentity();
		this.complete(value, failure);
		this.notifyIfDrawnChanged(before);
	}

	private void complete(@Nullable FluvialResult value, @Nullable Throwable failure) {
		this.job = null;
		Throwable cause = unwrap(failure);
		if (this.state == FluvialPreviewState.CANCELLING || cause instanceof CancellationException) {
			if (value != null) {
				value.release();
			}
			this.finishWithoutResult(FluvialPreviewState.CANCELLED, "");
		} else if (this.state != FluvialPreviewState.COMPUTING) {
			if (value != null) {
				value.release();
			}
		} else if (cause != null || value == null) {
			if (value != null) {
				value.release();
			}
			String stage = switch (this.progress.stage()) {
				case IDLE -> "START";
				case READY -> "OPEN_PREVIEW";
				default -> this.progress.stage().name();
			};
			this.failComputation(stage, failure == null
				? new IllegalStateException("The computation returned no result") : failure);
		} else {
			this.pending = new Held(value, this.generation, this.startedPreset);
			this.publishingSince = this.clock.getAsLong();
			this.setState(FluvialPreviewState.PUBLISHING);
		}
	}

	// A run that ends without a new result falls back to the previous result when there is one.
	private void finishWithoutResult(FluvialPreviewState withoutPrevious, String message) {
		this.job = null;
		this.error = message;
		FluvialPreviewState previous = this.evaluate();
		this.setState(previous == FluvialPreviewState.NO_RESULT ? withoutPrevious : previous);
	}

	private void notifyIfDrawnChanged(String before) {
		Runnable listener = this.drawnChanged;
		if (listener != null && !before.equals(this.drawnIdentity())) {
			this.callbacks.execute(listener);
		}
	}

	private void failComputation(String stage, Throwable failure) {
		this.reportFailure(stage, failure);
		this.finishWithoutResult(FluvialPreviewState.FAILED, messageOf(this.failure));
	}

	private void failPublication(Throwable failure) {
		if (this.pending != null) {
			this.pending.release();
			this.pending = null;
		}
		this.reportFailure("PUBLISHING", failure);
		this.error = messageOf(failure);
		this.setState(FluvialPreviewState.FAILED);
	}

	private void reportFailure(String stage, Throwable original) {
		this.failure = unwrap(original);
		this.logFailure(stage, this.startedDraft.fastMode(), this.startedQuality, original);
	}

	/** A preview outside a publication has no Start to fail. */
	public void logFrameFailure(boolean quick, String quality, Throwable cause) {
		this.logFailure("PREVIEW", quick, quality, cause);
	}

	private void logFailure(String stage, boolean quick, String quality, Throwable original) {
		StringBuilder line = new StringBuilder("REALISTIC editor failure: stage=").append(stage)
			.append(" mode=").append(quick ? "QUICK" : "FULL").append(" quality=").append(quality).append(" cause=");
		for (Throwable cause = original; cause != null; cause = cause.getCause()) {
			if (cause != original) line.append(" <- ");
			line.append(cause.toString().replace('\n', ' ').replace('\r', ' '));
		}
		(FluvialPreparationRefusedException.find(original) == null ? this.failureLog : this.refusalLog).accept(line.toString());
	}

	static final class PreviewFailure extends RuntimeException {
		final boolean verified;

		PreviewFailure(Throwable cause) {
			this(cause, false);
		}

		PreviewFailure(Throwable cause, boolean verified) {
			super(messageOf(unwrap(cause)), cause);
			this.verified = verified;
		}
	}

	static final class PreviewTimeout extends RuntimeException {
		PreviewTimeout(boolean missing2D, boolean missing3D) {
			super("Preview timeout after " + PUBLICATION_TIMEOUT_MILLIS / 1000 + " s missingFrames="
				+ (missing2D && missing3D ? "2D,3D" : missing2D ? "2D" : "3D"));
		}
	}

	// What the held result is to the preset and the draft of now.
	private FluvialPreviewState evaluate() {
		if (!this.hasResult()) return FluvialPreviewState.NO_RESULT;
		return this.draft != null && matches(this.result.result, this.draft) ? FluvialPreviewState.READY : FluvialPreviewState.STALE;
	}

	@Nullable
	private Held drawn() {
		if (this.closed || !this.realisticEnabled) {
			return null;
		}
		if (this.state == FluvialPreviewState.READY) {
			return this.result;
		}
		if (this.state == FluvialPreviewState.PUBLISHING) {
			return this.pending;
		}
		return null;
	}

	private static boolean matches(FluvialResult result, FluvialDraft draft) {
		return draft.sameIdentity(result.identity()) && result.acceptsSpawn(draft);
	}

	private static Throwable unwrap(@Nullable Throwable failure) {
		Throwable cause = failure;
		while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
			cause = cause.getCause();
		}
		return cause;
	}

	private static String messageOf(Throwable failure) {
		return failure.getMessage() == null || failure.getMessage().isBlank() ? failure.toString() : failure.getMessage();
	}

	// A result with the overlay previews get: closing a preview context releases its overlay, which must not empty the result's
	// caches on every pan, so the contexts get a delegate that ignores release; the real release comes with the result's.
	private static final class Held {
		final FluvialResult result;
		final long generation;
		private String preset;
		@Nullable
		final FluvialOverlay overlay;
		private boolean shown2D;
		private boolean shown3D;
		@Nullable
		private Throwable notice;
		private boolean released;
		private int readers;

		Held(FluvialResult result, long generation, String preset) {
			this.result = result;
			this.generation = generation;
			this.preset = preset;
			FluvialOverlay overlay = result.overlay();
			this.overlay = overlay == null ? null : new RetainedOverlay(overlay);
		}

		void release() {
			if (!this.released) {
				this.released = true;
				if (this.readers == 0) this.result.release();
			}
		}
	}

	static final class RetainedOverlay implements FluvialOverlay {
		private final FluvialOverlay delegate;
		private final Supplier<LandTemperature> land;

		RetainedOverlay(FluvialOverlay delegate) {
			this(delegate, delegate::landTemperature);
		}

		RetainedOverlay(FluvialOverlay delegate, Supplier<LandTemperature> land) {
			this.delegate = delegate;
			this.land = land;
		}

		@Override
		public ReadLease retain(float minX, float minZ, float maxX, float maxZ) {
			return this.delegate.retain(minX, minZ, maxX, maxZ);
		}

		@Override
		public ReadLease retainRange(int minX, int minZ, int maxX, int maxZ) {
			return this.delegate.retainRange(minX, minZ, maxX, maxZ);
		}

		@Override
		public RangeStatus classifyRange(int minX, int minZ, int maxX, int maxZ) {
			return this.delegate.classifyRange(minX, minZ, maxX, maxZ);
		}

		@Override
		public FluvialOverlay searchOwner() {
			return this.delegate.searchOwner();
		}

		@Override
		public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
			return this.delegate.intersects(minX, minZ, maxX, maxZ);
		}

		@Override
		public boolean intersects(float minX, float minZ, float maxX, float maxZ, @Nullable PendingTile request) {
			return this.delegate.intersects(minX, minZ, maxX, maxZ, request);
		}

		@Override
		public boolean mayWetRiver(int minX, int minZ, int maxX, int maxZ) {
			return this.delegate.mayWetRiver(minX, minZ, maxX, maxZ);
		}

		@Override
		public long glacier(int x, int z) {
			return this.delegate.glacier(x, z);
		}

		@Override
		public boolean iceLake(int x, int z, Heightmap map) {
			return this.delegate.iceLake(x, z, map);
		}

		@Override
		public boolean owns(float x, float z) {
			return this.delegate.owns(x, z);
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			this.delegate.mark(cell, x, z);
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			return this.delegate.compose(cell, x, z);
		}

		@Override
		public boolean suppressesLegacyRivers(Cell cell, float x, float z) {
			return this.delegate.suppressesLegacyRivers(cell, x, z);
		}

		@Override
		public Object newScratch() {
			return this.delegate.newScratch();
		}

		@Override
		public void mark(Cell cell, float x, float z, Object scratch) {
			this.delegate.mark(cell, x, z, scratch);
		}

		@Override
		public boolean wetsFootprint(Cell cell, int x, int z, Object scratch, @Nullable CellPopulator incoming) {
			return this.delegate.wetsFootprint(cell, x, z, scratch, incoming);
		}

		@Override
		public void lock(Cell cell, float x, float z, Object scratch) {
			this.delegate.lock(cell, x, z, scratch);
		}

		@Override
		public boolean compose(Cell cell, float x, float z, Object scratch) {
			return this.delegate.compose(cell, x, z, scratch);
		}

		@Override
		public boolean composeWithShores(Cell cell, float x, float z, Object scratch) {
			return this.delegate.composeWithShores(cell, x, z, scratch);
		}

		@Override
		@Nullable
		public IntPredicate hardFaceLayers(int x, int z, boolean gorge) {
			return this.delegate.hardFaceLayers(x, z, gorge);
		}

		@Override
		@Nullable
		public DeltaShore deltaShore(float x, float z) {
			return this.delegate.deltaShore(x, z);
		}

		@Override
		public boolean biomeRiverBeds(int x, int z) {
			return this.delegate.biomeRiverBeds(x, z);
		}

		@Override public boolean riverSurface(int x, int z) { return this.delegate.riverSurface(x, z); }
		@Override public boolean nearMouth(int x, int z) { return this.delegate.nearMouth(x, z); }

		@Override
		public byte riverFlow(int x, int z, Object scratch) {
			return this.delegate.riverFlow(x, z, scratch);
		}

		@Override
		public byte plannedRiverFlow(int x, int z, int waterY, int place, Object scratch) {
			return this.delegate.plannedRiverFlow(x, z, waterY, place, scratch);
		}

		@Override
		public boolean keepsSurface(int x, int z, Object scratch) {
			return this.delegate.keepsSurface(x, z, scratch);
		}

		@Override
		public LandTemperature landTemperature() {
			return this.land.get();
		}

		@Override
		public void bindLandTemperature(LandTemperature land) {
			this.delegate.bindLandTemperature(land);
		}

		// Every other method must reach the delegate, or a preview would differ from the world: RetainedOverlayTest checks that.
		@Override
		public void release() {
		}
	}
}
