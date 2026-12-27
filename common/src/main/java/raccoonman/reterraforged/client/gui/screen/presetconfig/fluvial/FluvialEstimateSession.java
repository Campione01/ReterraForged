package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.FilterBorders;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.WallSeconds;

/**
 * The full-mode time estimate of one editor. The editor names what the estimate is for (a key that changes with the seed, the
 * preset and the options) and how to run it; a change of key cancels the run and, once the input has been still for the debounce
 * time, starts a new one. Nothing here touches the client or the service: the run is whatever the launcher returns, so the
 * cancel and restart rules can be tested alone.
 */
public final class FluvialEstimateSession implements AutoCloseable {
	public enum State {
		/** Nothing to show: no full-mode request, or the model has no estimate for it. */
		HIDDEN,
		ESTIMATING,
		READY,
		TOO_LARGE,
		UNAVAILABLE
	}

	/** Starts one estimate. The run must stop soon after {@code cancelled} turns true. */
	@FunctionalInterface
	public interface Launch {
		CompletableFuture<Optional<Forecast>> start(BooleanSupplier cancelled);
	}

	/** The active filter determines the scratch planes even when both methods need the same border. */
	public record Placement(int borderChunks, boolean erosionBrush, boolean phacelle) {
		public Placement(int borderChunks, boolean erosionBrush) {
			this(borderChunks, erosionBrush, false);
		}

		public static Placement of(FilterSettings filters) {
			boolean phacelle = filters.erosion.isPhacelle();
			return new Placement(FilterBorders.chunks(filters), phacelle || filters.erosion.dropletsPerChunk > 0, phacelle);
		}

		/** @deprecated Only droplets have a border independent of smoothing. Use {@link #of(FilterSettings)}. */
		@Deprecated
		public static Placement of(FilterSettings.Erosion erosion) {
			if (erosion.isPhacelle()) throw new IllegalArgumentException("Phacelle placement requires the smoothing settings");
			return new Placement(FilterBorders.dropletChunks(erosion.dropletLifetime), erosion.dropletsPerChunk > 0);
		}
	}

	/** Even the Quick memory check offers full-mode alternatives with their own placement costs. */
	public record QuickInputs(FluvialDraft draft, Placement placement) {
		public QuickInputs {
			draft = draft.forEstimate();
		}
	}

	/** The same time estimate can need a different working set, in particular when rills are toggled. */
	public record Inputs(FluvialEstimateKey timing, String settingsFingerprint, boolean rillsEnabled, Placement placement) {
		public static Inputs of(FluvialDraft draft, FluvialErosionSettings settings, SpawnType spawnType, Placement placement,
			@Nullable Object previous, FluvialEstimateKey.SameIsland sameIsland) {
			var timing = FluvialEstimateKey.of(draft, settings, spawnType, previous instanceof Inputs old ? old.timing : null, sameIsland);
			return new Inputs(timing, draft.settingsFingerprint(), draft.rillsEnabled(), placement);
		}
	}

	/** The time all planned islands take together, and how many islands that is. */
	public record Forecast(WallSeconds seconds, int islands, @Nullable FluvialPreparationRefusedException advice) {
		public Forecast(WallSeconds seconds, int islands) { this(seconds, islands, null); }

		public Forecast {
			Objects.requireNonNull(seconds, "seconds");
			if (islands < 1) throw new IllegalArgumentException("A forecast covers at least one island");
		}
	}

	private final LongSupplier clock;
	private final long debounceMillis;
	private final Consumer<Throwable> failureLog;
	@Nullable
	private Object key;
	@Nullable
	private Launch launch;
	private State state = State.HIDDEN;
	@Nullable
	private Forecast forecast;
	@Nullable
	private FluvialPreparationRefusedException memoryAdvice;
	/** The time estimate a Start refusal displaced, kept for the same key so the next Start brings it back. */
	@Nullable
	private Forecast displaced;
	private boolean awaitingStartResult;
	@Nullable
	private String primary;
	private long due;
	private boolean paused;
	private boolean closed;
	@Nullable
	private Run active;
	private int starts;

	public FluvialEstimateSession(LongSupplier clock, long debounceMillis, Consumer<Throwable> failureLog) {
		this.clock = clock;
		this.debounceMillis = debounceMillis;
		this.failureLog = failureLog;
	}

	/**
	 * Names what the editor now shows. A null key means there is no full-mode request. The same key keeps the current run or
	 * answer; a new one cancels the run and waits for the input to settle.
	 */
	public synchronized void update(@Nullable Object key, @Nullable Launch launch) {
		if (this.closed) {
			return;
		}
		if (key == null || launch == null) {
			this.cancelActive();
			this.key = null;
			this.launch = null;
			this.clearAnswer();
			this.state = State.HIDDEN;
			return;
		}
		if (key.equals(this.key)) {
			this.launch = launch;
			return;
		}
		this.cancelActive();
		String knownPrimary = this.samePrimaryKey(key) ? this.primary : null;
		this.key = key;
		this.launch = launch;
		this.clearAnswer();
		this.primary = knownPrimary;
		this.state = State.ESTIMATING;
		this.due = this.clock.getAsLong() + this.debounceMillis;
	}

	/**
	 * Once per frame. While {@code paused} (another run owns the executor, or the estimate is not on screen) nothing runs and a run
	 * in progress is cancelled; it starts again afterwards.
	 */
	public synchronized void tick(boolean paused) {
		if (this.closed) {
			return;
		}
		this.paused = paused;
		if (paused) {
			this.cancelActive();
			return;
		}
		if (this.state == State.ESTIMATING && this.active == null && this.launch != null && this.clock.getAsLong() >= this.due) {
			this.begin(this.launch);
		}
	}

	/** Stops a run in progress now, so it releases the executor before another job is queued; the estimate starts again later. */
	public synchronized void suspend() {
		this.cancelActive();
	}

	/** What the editor shows: an estimate that is not running because it is paused shows nothing, unless it has an answer. */
	public synchronized State state() {
		if (this.checkingQuickSpawn() || this.paused && this.state == State.ESTIMATING) {
			return State.HIDDEN;
		}
		return this.state;
	}

	@Nullable
	public synchronized Forecast forecast() {
		return this.state == State.READY ? this.forecast : null;
	}

	/** What the current estimate is for, as last named; null without a full-mode request. */
	@Nullable
	public synchronized Object key() {
		return this.key;
	}

	// Memory-only edits change the estimate but cannot move the spawn island.
	private boolean samePrimaryKey(Object key) {
		return key.equals(this.key)
			|| key instanceof Inputs input && this.key instanceof Inputs current && input.timing.equals(current.timing)
			|| key instanceof QuickInputs quick && this.key instanceof QuickInputs shown && quick.draft.equals(shown.draft);
	}

	/**
	 * Keeps the canonical primary island a run of this key found, so a confirmation asked for later, after the draft changed without
	 * changing the key, can use it instead of waiting for a run that will not start. Returns false for a key that is no longer shown.
	 */
	public synchronized boolean recordPrimary(Object key, String primary) {
		if (this.closed || key == null || !this.samePrimaryKey(key)) {
			return false;
		}
		this.primary = primary;
		return true;
	}

	/** The primary island of the current key, once a run found it. */
	@Nullable
	public synchronized String primary() {
		return this.primary;
	}

	private boolean checkingQuickSpawn() {
		return this.key instanceof QuickInputs || this.key instanceof FluvialDraft draft && draft.fastMode();
	}

	/** Memory estimates are advisory unless they prove the heap too small (see {@link #certainRefusal}). Start checks the current budget for the work that still needs to run; Quick Hydrology never waits for its estimate. */
	public synchronized boolean allowsStart() {
		return !this.closed && (this.checkingQuickSpawn() || this.state != State.ESTIMATING && this.state != State.TOO_LARGE);
	}

	/** Keep the explanation available for the estimate row and its tooltip until the next check. */
	@Nullable
	public synchronized FluvialPreparationRefusedException memoryAdvice() {
		return this.memoryAdvice;
	}

	/** The estimate a Start of the draft shown counts down from: the shown one, or the one a refusal displaced and this Start brings back. */
	@Nullable
	private synchronized Forecast startForecast() {
		return this.restorable() ? this.displaced : this.forecast();
	}

	private boolean restorable() {
		return this.memoryAdvice != null && this.displaced != null && this.state == State.UNAVAILABLE;
	}

	/**
	 * Starts a run for the draft shown: the coordinator gets the estimate to count down from, then this session learns it was accepted.
	 * A Start the shown admission already proves cannot fit submits nothing and is refused at once, with the same explanation.
	 */
	public boolean start(FluvialPreviewCoordinator coordinator, FluvialComputation computation) {
		var certain = this.certainRefusal(coordinator.draft());
		if (certain != null) {
			if (!coordinator.refuse(computation.quality(), certain)) {
				return false;
			}
			this.startAccepted();
			this.startFinished(certain);
			return true;
		}
		if (!coordinator.start(computation, this.startForecast())) {
			return false;
		}
		this.startAccepted();
		return true;
	}

	/**
	 * The memory refusal a Start of {@code draft} cannot avoid: the admission behind the row needs more than the configured heap can
	 * ever hold. Only a one-island request counts, since a Start of several islands may admit just the primary.
	 */
	@Nullable
	public synchronized FluvialPreparationRefusedException certainRefusal(@Nullable FluvialDraft draft) {
		var advice = this.memoryAdvice;
		if (this.closed || advice == null || draft == null
			|| draft.islands() != 1 && draft.policy() != FluvialWorldPolicy.FOLLOWS_EXPLORATION) {
			return null;
		}
		var report = advice.editorMemory();
		return report != null && report.selected().quick() == draft.fastMode() && report.selectedNeverFits() ? advice : null;
	}

	/** The coordinator accepted a fresh Start. Its live check supersedes any earlier memory advice. */
	public synchronized void startAccepted() {
		this.awaitingStartResult = this.key != null;
		if (this.restorable()) {
			// Same step as clearing the advice, so no frame shows the refusal's leftover "unavailable".
			this.forecast = this.displaced;
			this.state = State.READY;
		}
		this.memoryAdvice = null;
		if (this.forecast != null && this.forecast.advice() != null) {
			this.forecast = new Forecast(this.forecast.seconds(), this.forecast.islands());
		}
	}

	/** Only the first settled frame of this Start can replace its estimate. A draft change drops the pending update. */
	public synchronized void startFinished(@Nullable Throwable failure) {
		if (!this.awaitingStartResult) return;
		this.awaitingStartResult = false;
		this.recordMemoryAdvice(FluvialPreparationRefusedException.find(failure));
	}

	public synchronized boolean running() {
		return this.active != null;
	}

	/** How many runs have been started, for tests and logs. */
	public synchronized int starts() {
		return this.starts;
	}

	@Override
	public synchronized void close() {
		if (this.closed) {
			return;
		}
		this.closed = true;
		this.cancelActive();
		this.key = null;
		this.launch = null;
		this.clearAnswer();
		this.state = State.HIDDEN;
	}

	private void clearAnswer() {
		this.primary = null;
		this.forecast = null;
		this.displaced = null;
		this.memoryAdvice = null;
		this.awaitingStartResult = false;
	}

	private void begin(Launch launch) {
		Run run = new Run();
		this.active = run;
		this.starts++;
		CompletableFuture<Optional<Forecast>> future;
		try {
			future = launch.start(run.cancelled::get);
		} catch (Throwable failure) {
			this.active = null;
			this.fail(failure);
			return;
		}
		run.future = future;
		future.whenComplete((answer, failure) -> this.finish(run, answer, failure));
	}

	private synchronized void finish(Run run, @Nullable Optional<Forecast> answer, @Nullable Throwable failure) {
		if (this.active != run) {
			return;
		}
		this.active = null;
		if (failure != null) {
			Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
			if (cause instanceof CancellationException) {
				// Cancelled by the executor, not by this session: nothing ran, and asking again would only be refused again.
				this.state = State.HIDDEN;
			} else {
				this.fail(cause);
			}
			return;
		}
		if (answer == null || answer.isEmpty()) {
			this.state = State.HIDDEN;
			return;
		}
		this.forecast = answer.get();
		this.memoryAdvice = this.forecast.advice();
		this.state = State.READY;
	}

	private void fail(Throwable failure) {
		var refusal = FluvialPreparationRefusedException.find(failure);
		if (refusal != null && refusal.kind() == FluvialPreparationRefusedException.Kind.FULL_MODE_TOO_LARGE) {
			this.state = State.TOO_LARGE;
			return;
		}
		if (this.recordMemoryAdvice(refusal)) return;
		this.failureLog.accept(failure);
		this.state = State.UNAVAILABLE;
	}

	private boolean recordMemoryAdvice(@Nullable FluvialPreparationRefusedException refusal) {
		if (refusal == null || refusal.kind() != FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY) return false;
		if (this.forecast != null) {
			this.displaced = this.forecast.advice() == null ? this.forecast : new Forecast(this.forecast.seconds(), this.forecast.islands());
		}
		this.forecast = null;
		this.memoryAdvice = refusal;
		this.state = State.UNAVAILABLE;
		return true;
	}

	private void cancelActive() {
		Run run = this.active;
		if (run == null) {
			return;
		}
		this.active = null;
		run.cancelled.set(true);
		if (run.future != null) {
			run.future.cancel(false);
		}
	}

	private static final class Run {
		private final AtomicBoolean cancelled = new AtomicBoolean();
		@Nullable
		private volatile CompletableFuture<Optional<Forecast>> future;
	}
}
