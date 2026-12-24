package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Schedule;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

/** A serial dispatch. Only completed work advances the overall bar. */
public final class FullModeProgress {
	private final List<Schedule> plans;
	private final int budgetSeconds;
	private Schedule current;
	private double completed, later;
	private int index;
	private Stage phase;
	private long islandStarted, started, lastAdvance;
	private double baseline, observed, outstanding, suffix;
	private double unmeasuredRate;
	private boolean inTransition;
	private double restartAt, accounted, reusedSetup;
	private double retryFraction = -1;
	private static final double REGULAR_PRIOR_EPOCHS = 4;

	FullModeProgress(List<Schedule> plans, int budgetSeconds) {
		this.plans = plans;
		this.budgetSeconds = budgetSeconds;
		island(0, 0);
	}

	/** Exploration and manual/arrival requests use the editor's work weights with a runtime timing prior.
	 * The keeper, not the solver, decides when the runtime island is READY. */
	public static Consumer<FluvialPreparationProgress> forLandmass(LandmassPreparation.Plan plan,
		EffectiveFluvialSettings.Tuple settings, int workers, Consumer<FluvialPreparationProgress> sink) {
		return forLandmass(plan, settings, workers, System::nanoTime, sink);
	}

	public static Consumer<FluvialPreparationProgress> forLandmass(LandmassPreparation.Plan plan,
		EffectiveFluvialSettings.Tuple settings, int workers, LongSupplier activeNanos, Consumer<FluvialPreparationProgress> sink) {
		int available = Math.max(1, Math.min(workers, HydrologyWorkers.capacity()));
		var quality = settings.namedQuality().orElse(settings.nodeBudget() >= FluvialQuality.DETAILED.nodeBudget()
			? FluvialQuality.DETAILED : FluvialQuality.BALANCED);
		var schedule = FullModePreparationEstimate.schedule(plan,
			settings.round6().landscapeAge(), settings.runoffProfile(), available, quality);
		return forLandmass(schedule, available, activeNanos, sink);
	}

	static Consumer<FluvialPreparationProgress> forLandmass(Schedule schedule, int available, LongSupplier activeNanos,
			Consumer<FluvialPreparationProgress> sink) {
		var tracker = new PreparationProgressTracker(sink, available, activeNanos);
		tracker.fullMode(List.of(schedule.forRuntime(available)), 0);
		tracker.island(0, schedule.estimate().workload().lattice());
		return progress -> {
			if (progress.stage() != Stage.READY) tracker.relay(progress);
		};
	}

	void island(int index, long elapsed) {
		if (index > 0) this.completed += this.current.total();
		this.index = index;
		this.current = this.plans.get(index);
		this.inTransition = false;
		this.unmeasuredRate = this.current.pending() / this.current.total();
		this.phase = null;
		this.reusedSetup = 0;
		this.retryFraction = -1;
		this.islandStarted = index == 0 ? 0 : elapsed;
		this.later = 0;
		// All undispatched islands can still start early (including cache hits). Keep
		// their work in the bar until the budget really expires or dispatch ends.
		for (int i = index + 1; i < this.plans.size(); i++) {
			this.later += this.plans.get(i).total();
		}
	}

	/** The global bar keeps its last value. Only the outstanding solve and dispatch share
	 * its remaining span. The retry also has a full 0..100% readout of its own. */
	void restart(long elapsed, double total) {
		this.restartAt = total;
		this.inTransition = false;
		this.reusedSetup = this.current.work(Stage.EXCLUSION, 0);
		this.accounted = this.completed + this.reusedSetup;
		this.retryFraction = 0;
		this.islandStarted = elapsed;
		this.phase = null;
	}

	double retryFraction() { return this.retryFraction; }

	// The solver's erosion callback reserves a fixed routing share. Regular routing can
	// take longer than all the epochs together, with only checkpoints until NETWORK.
	// Estimate that interval for the stage label alone. Ease the last quarter so an
	// overrun keeps moving and only the solver can confirm completion.
	double stageFraction(Stage stage, double fraction, long elapsed) {
		if (stage != Stage.EVOLUTION || this.current.regular() == null || fraction == 1) return fraction;
		double done = this.observed - this.current.setup();
		if (this.inTransition) {
			double age = (elapsed - this.lastAdvance) / 1000.0;
			double quarter = this.outstanding / 4;
			double spent = age <= 3 * quarter ? age : this.outstanding - quarter * quarter / (age - 2 * quarter);
			done += spent / this.unmeasuredRate;
		}
		return Math.min(0.99, done / this.current.evolution());
	}

	// Packing the coarse form takes very little time. The first pass of join certification,
	// shore recovery and exact surveys still follow. Keep the original callback coordinates
	// for non-editor consumers, but give the bar and clock the same weighted fraction.
	static double publicationFraction(double fraction) {
		if (fraction <= 0.5) return 0.01 * fraction;
		if (fraction <= 0.75) return 0.005 + 0.115 * (fraction - 0.5) / 0.25;
		return 0.12 + 0.88 * (fraction - 0.75) / 0.25;
	}

	// Stored-form milestones from SolveControlAdapter. The first shore report (.751)
	// follows the initial shore pass. Shares of NETWORK through the complete stored form
	// in the quiet 0.0.9 runs (14, 42, 29), each a land part plus a fixed part; the fixed
	// part is the share of the cold intercept in this island's stored form. The interval
	// ending at each step grows by its worker share times 16 / workers - 1 (seed 42 at 8, 4).
	double storedFraction(double raw) {
		var timing = this.current.regular();
		if (timing == null) return publicationFraction(raw);
		double fixed = timing.fixedPublicationShare();
		// Rescale each step's interval by its own worker share, then normalise to the whole form.
		var steps = StoredStep.values();
		double[] ends = new double[steps.length];
		double sixteen = 0, total = 0;
		for (int i = 0; i < steps.length; i++) {
			double share = steps[i].land + fixed * (steps[i].cold - steps[i].land);
			total += (share - sixteen) * (1 + steps[i].workers * timing.workerExtra());
			sixteen = share;
			ends[i] = total;
		}
		double previous = 0, from = 0;
		for (int i = 0; i < steps.length; i++) {
			double end = ends[i] / total;
			if (raw <= steps[i].at) {
				return previous + (end - previous) * ((raw - from) / (steps[i].at - from));
			}
			previous = end;
			from = steps[i].at;
		}
		return 1;
	}

	private enum StoredStep {
		PACK(0.5, 0.018, 0.214, 0.238), JOINS(0.75, 0.023, 0.236, 0.105), FIRST_SHORE(0.751, 0.296, 0.417, 0.742),
		GENERATE(0.82, 0.312, 0.461, 0.055), MEASURE(0.91, 0.471, 0.628, 0.386), RESOLVE(0.913, 0.614, 0.683, 0.150),
		COMPOSE(0.96, 0.713, 0.821, 0.338), DRY_MATERIAL(0.986, 0.722, 0.849, 0),
		MATERIAL(0.994, 0.813, 0.872, 0), SETTLE(0.998, 0.899, 0.921, 0.161), COMPLETE(1, 1, 1, 0.016);

		final double at, land, cold, workers;

		StoredStep(double at, double land, double cold, double workers) {
			this.at = at;
			this.land = land;
			this.cold = cold;
			this.workers = workers;
		}
	}

	double update(Stage stage, double fraction, long elapsed) {
		if (stage == Stage.MANIFEST || stage == Stage.READY) {
			this.phase = stage;
			return stage == Stage.READY ? 1 : 0.98 + 0.01 * fraction;
		}
		double done = this.current.work(stage, fraction);
		if (stage != this.phase || done > this.observed) observe(stage, fraction, done, elapsed);
		double possible = FluvialPreparationService.budgetExpired(this.budgetSeconds, elapsed) ? 0 : this.later;
		double remaining = Math.max(0, this.current.total() - this.observed);
		if (this.retryFraction >= 0) {
			// The retry ends when the new form is packed; writing and verification follow once.
			double solve = this.current.work(Stage.STORED_FORM, 1) - this.reusedSetup;
			this.retryFraction = stage == Stage.SERIALIZING || stage == Stage.VERIFYING ? -1
				: Math.clamp((this.observed - this.reusedSetup) / solve, this.retryFraction, 1.0);
		}
		double total = this.completed + this.current.total() + possible - this.accounted;
		return this.restartAt + (0.98 - this.restartAt) * Math.clamp(1 - (remaining + possible) / total, 0.0, 1.0);
	}

	// Learn only between two callbacks in the same stage of the same attempt.
	// A slow census or packed rejection says nothing about the speed of a
	// fresh solve, and a slow exact survey cannot change the cost of a write.
	private void observe(Stage stage, double fraction, double done, long elapsed) {
		if (stage != this.phase) {
			this.started = elapsed;
			this.baseline = done;
			this.phase = stage;
		}
		this.observed = done;
		this.lastAdvance = elapsed;
		this.inTransition = false;
		if (stage == Stage.ANCHOR || stage == Stage.DOMAIN || stage == Stage.LATTICE) {
			double allowance = this.current.planningAllowance();
			this.outstanding = Math.max(0, allowance * this.unmeasuredRate - (elapsed - this.islandStarted) / 1000.0);
			this.suffix = (this.current.total() - allowance) * this.unmeasuredRate;
			return;
		}

		double end = this.current.work(stage, 1);
		if (stage == Stage.EVOLUTION && this.current.regular() != null && fraction < 1) {
			this.inTransition = fraction >= PreparationProgressTracker.islandErosionFraction();
			if (!this.inTransition) end -= this.current.regular().transition();
		}
		double pace = this.unmeasuredRate;
		if (!this.inTransition && done > this.baseline) {
			double cost = end - this.current.work(stage, 0);
			// Regular epochs are about a second each, and the second and third take about twice the mean:
			// weigh the prior as four of them, so one slow early epoch does not double the forecast.
			double priorEpochs = this.current.regular() == null ? 1 : REGULAR_PRIOR_EPOCHS;
			double prior = cost / (stage == Stage.EVOLUTION ? this.current.estimate().epochs() / priorEpochs : 2);
			pace = (prior * pace + (elapsed - this.started) / 1000.0) / (prior + (done - this.baseline));
		}
		this.outstanding = Math.max(0, end - done) * pace;
		this.suffix = Math.max(0, this.current.total() - end) * this.unmeasuredRate;
		if (stage == Stage.CENSUS && this.unmeasuredRate < 1) {
			// The first bands can take most of a small runtime survey. Count the
			// active setup time already spent, without consuming the solve suffix.
			double left = end * this.unmeasuredRate - (elapsed - this.islandStarted) / 1000.0;
			this.outstanding = Math.min(this.outstanding, Math.max(0, left));
		}
	}

	record Countdown(long remainingMillis, long suffixMillis, int islands) {}

	long remaining(long elapsed) {
		return countdown(elapsed).remainingMillis();
	}

	Countdown countdown(long elapsed) {
		if (this.phase == Stage.READY) return new Countdown(0, 0, this.index + 1);
		if (this.phase == Stage.MANIFEST) return new Countdown(1_000, 0, this.index + 1);
		// A long gap can spend time in the current phase, never in later islands or phases.
		// Ease the countdown after half the projected time until another work sample arrives.
		double age = (elapsed - this.lastAdvance) / 1000.0;
		double half = this.outstanding / 2;
		// There is no intermediate work sample between the last commit and NETWORK.
		// Spend just that interval at wall rate, never the reserved publication time.
		double left = this.inTransition ? Math.max(0, this.outstanding - age)
			: age <= half ? this.outstanding - age : half * half / age;
		double suffix = this.suffix;
		double manifest = this.current.manifest() * this.unmeasuredRate;
		int count = this.index + 1;
		// Predict the next start from the latest time left, on every report (including
		// elapsed-only checkpoints). An island started before the deadline runs to completion.
		// The manifest follows the last island only and cannot delay another start.
		while (count < this.plans.size()) {
			if (this.budgetSeconds > 0 && elapsed / 1000.0 + left + suffix - manifest >= this.budgetSeconds) break;
			var next = this.plans.get(count++);
			suffix += next.pending() - manifest;
			manifest = next.manifest() * (next.pending() / next.total());
		}
		return new Countdown(Math.max(1_000, Math.round((suffix + left) * 1000)), Math.round(suffix * 1000), count);
	}
}
