package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Schedule;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationProgress.Step;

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
	private double unmeasuredRate, rate;
	private boolean routing;
	private double restartAt, accounted, reusedSetup;
	private double retryFraction = -1;
	private static final double REGULAR_PRIOR_EPOCHS = 4;
	/** The part of an island's forecast that the first guess of its rate weighs beside the work that is done. */
	private static final double PRIOR_SHARE = 0.5;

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
		this.unmeasuredRate = this.rate = this.current.pending() / this.current.total();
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
		this.reusedSetup = this.current.work(Stage.EXCLUSION, 0);
		this.accounted = this.completed + this.reusedSetup;
		this.retryFraction = 0;
		this.islandStarted = elapsed;
		this.phase = null;
	}

	double retryFraction() { return this.retryFraction; }

	// The solver's erosion callback reserves a fixed share for the routing after the last epoch.
	// The label shows the share of the time instead, and only the solver can confirm completion.
	double stageFraction(Stage stage, double fraction) {
		if (stage != Stage.EVOLUTION || this.current.regular() == null || fraction == 1) return fraction;
		return Math.min(0.99, (this.observed - this.current.setup()) / this.current.evolution());
	}

	// Packing the coarse form takes very little time. The first pass of join certification
	// and exact surveys still follow. Keep the original callback coordinates
	// for non-editor consumers, but give the bar and clock the same weighted fraction.
	static double publicationFraction(double fraction) {
		if (fraction <= 0.5) return 0.01 * fraction;
		if (fraction <= 0.75) return 0.005 + 0.115 * (fraction - 0.5) / 0.25;
		return 0.12 + 0.88 * (fraction - 0.75) / 0.25;
	}

	// Stored-form milestones from SolveSteps, each ending where the next one begins. The packing with the joins and what follows
	// them grow unlike with the land (RegularTiming.packShare); inside each of the two a step has its mean share of five solves, seeds
	// 42, 14 and 29 on 5dc0db9b and seed 29 and the standard preset on 81c7dc74. The interval ending at each step grows by its
	// worker share times 16 / workers - 1 (the packing by its CPU time, the others measured on seed 42 at 8 and 4).
	double storedFraction(double raw) {
		var timing = this.current.regular();
		if (timing == null) return publicationFraction(raw);
		// Rescale each step's interval by its own worker share, then normalise to the whole form.
		var steps = StoredStep.values();
		double[] ends = new double[steps.length];
		double sixteen = 0, total = 0;
		for (int i = 0; i < steps.length; i++) {
			double end = steps[i].at <= SolveSteps.JOINED ? timing.packShare() * steps[i].share
				: timing.packShare() + (1 - timing.packShare()) * steps[i].share;
			total += (end - sixteen) * (1 + steps[i].workers * timing.workerExtra());
			sixteen = end;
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
		PACK(SolveSteps.PACKED, 0.991, 0.42), JOINS(SolveSteps.JOINED, 1, 0.105),
		MEASURE(SolveSteps.begins(Step.MEASURE), 0.187, 0.386), RESOLVE(SolveSteps.begins(Step.RESOLVE), 0.376, 0.150),
		COMPOSE(SolveSteps.begins(Step.COMPOSE), 0.474, 0.338), DRY_MATERIAL(SolveSteps.begins(Step.DRY_MATERIAL), 0.488, 0),
		MATERIAL(SolveSteps.begins(Step.MATERIAL), 0.755, 0), SETTLE(SolveSteps.begins(Step.SETTLE), 0.798, 0.161),
		COMPLETE(1, 1, 0.016);

		/** The fraction of SolveSteps that ends the step, its share up to there of the packing or of what follows, and its worker share. */
		final double at, share, workers;

		StoredStep(double at, double share, double workers) {
			this.at = at;
			this.share = share;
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

	// The pace of a stage is learned only between two callbacks in the same stage of the same attempt: a slow exact survey
	// cannot change the cost of a write, nor the epochs the one of the routing that follows them in the same stage.
	// What is common to all stages of one attempt, the machine and its company and how rough the land is, shows in the time
	// of everything done so far. The regular stages still to come follow that rate, held by the first guess.
	private void observe(Stage stage, double fraction, double done, long elapsed) {
		boolean regularEvolution = stage == Stage.EVOLUTION && this.current.regular() != null;
		boolean routing = regularEvolution && fraction >= PreparationProgressTracker.islandErosionFraction();
		if (stage != this.phase || routing != this.routing) {
			this.started = elapsed;
			this.baseline = done;
			this.phase = stage;
			this.routing = routing;
		}
		this.observed = done;
		this.lastAdvance = elapsed;
		if (stage == Stage.ANCHOR || stage == Stage.DOMAIN || stage == Stage.LATTICE) {
			double allowance = this.current.planningAllowance();
			this.outstanding = Math.max(0, allowance * this.unmeasuredRate - (elapsed - this.islandStarted) / 1000.0);
			this.suffix = (this.current.total() - allowance) * this.unmeasuredRate;
			return;
		}

		double begin = this.current.work(stage, 0), end = this.current.work(stage, 1);
		if (routing) begin = end - this.current.regular().transition();
		else if (regularEvolution) end -= this.current.regular().transition();
		// A runtime forecast below the editor's rests on one measured solve that divided its time in another way: there the guess stays.
		if (this.current.regular() != null && this.unmeasuredRate >= 1) {
			double guess = PRIOR_SHARE * this.current.total();
			double seconds = (elapsed - this.islandStarted) / 1000.0;
			this.rate = Math.min(FullModePreparationEstimate.MOST_CROWDED,
				(guess * this.unmeasuredRate + seconds) / (guess + done - this.reusedSetup));
		}
		double pace = this.rate;
		if (done > this.baseline) {
			double cost = end - begin;
			// Regular epochs are about a second each, and the second and third take about twice the mean:
			// weigh the prior as four of them, so one slow early epoch does not double the forecast.
			double priorEpochs = this.current.regular() == null ? 1 : REGULAR_PRIOR_EPOCHS;
			double prior = cost / (stage == Stage.EVOLUTION && !routing ? this.current.estimate().epochs() / priorEpochs : 2);
			pace = (prior * pace + (elapsed - this.started) / 1000.0) / (prior + (done - this.baseline));
		}
		this.outstanding = Math.max(0, end - done) * pace;
		this.suffix = Math.max(0, this.current.total() - end) * this.rate;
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
		double left = age <= half ? this.outstanding - age : half * half / age;
		// Before the first island starts, spend only the planning allowance of the editor's
		// forecast. Once work starts the live clock can move the deadline prediction.
		var initial = this.current.initial();
		if (initial != null && this.phase == Stage.LATTICE) {
			double suffix = initial.totalWallSeconds().unmeasuredSeconds() - this.current.planningAllowance() * this.unmeasuredRate;
			return new Countdown(Math.round((suffix + left) * 1000), Math.round(suffix * 1000), initial.islands().size());
		}
		double suffix = this.suffix;
		double manifest = this.current.manifest() * this.rate;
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
