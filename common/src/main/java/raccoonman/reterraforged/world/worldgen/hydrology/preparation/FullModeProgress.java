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
	private Stage phase, milestone;
	private long started, lastAdvance;
	private double observed, outstanding, suffix;
	private double unmeasuredRate;
	private boolean inTransition;
	private double restartAt, accounted, reusedSetup;
	private double retryFraction = -1;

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
			if (progress.stage() != Stage.READY) tracker.update(progress.stage(), progress.stageProgress());
		};
	}

	void island(int index, long elapsed) {
		if (index > 0) this.completed += this.current.total();
		this.index = index;
		this.current = this.plans.get(index);
		this.inTransition = false;
		this.unmeasuredRate = this.current.pending() / this.current.total();
		this.phase = null;
		this.milestone = null;
		this.reusedSetup = 0;
		this.retryFraction = -1;
		this.started = index == 0 ? 0 : elapsed;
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
		this.reusedSetup = work(Stage.EXCLUSION, 0);
		this.accounted = this.completed + this.reusedSetup;
		this.retryFraction = 0;
		this.started = elapsed;
		this.phase = null;
		this.milestone = null;
	}

	double retryFraction() { return this.retryFraction; }

	// The solver's erosion callback reserves a fixed routing share. Regular routing can
	// take longer than all the epochs together, with only checkpoints until NETWORK.
	// Estimate that interval for the stage label alone. Ease the last quarter so an
	// overrun keeps moving and only the solver can confirm completion.
	double stageFraction(Stage stage, double fraction, long elapsed) {
		if (stage != Stage.EVOLUTION || this.current.regular() == null || fraction == 1) return fraction;
		double done = this.observed;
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
	// follows the initial shore pass. Most fixed work has drained by MEASURE, whereas
	// RESOLVE and REPLAY still scale with the island. Interpolate both costs together.
	double storedFraction(double raw) {
		var timing = this.current.regular();
		if (timing == null) return publicationFraction(raw);
		double fixed = timing.fixedPublicationShare();
		double previous = 0, from = 0;
		for (var point : StoredStep.values()) {
			double end = point.land + fixed * (point.cold - point.land);
			if (raw <= point.at) {
				return previous + (end - previous) * ((raw - from) / (point.at - from));
			}
			previous = end;
			from = point.at;
		}
		return 1;
	}

	private enum StoredStep {
		PACK(0.5, 0.005, 0.09), JOINS(0.75, 0.125, 0.43), FIRST_SHORE(0.751, 0.23, 0.72),
		GENERATE(0.82, 0.30, 0.75), MEASURE(0.91, 0.41, 0.96), RESOLVE(0.913, 0.495, 0.96),
		COMPOSE(0.96, 0.895, 0.96), DRY_MATERIAL(0.986, 0.90, 0.96),
		MATERIAL(0.994, 0.945, 0.96), SETTLE(0.998, 0.965, 0.97), COMPLETE(1, 1, 1);

		final double at, land, cold;

		StoredStep(double at, double land, double cold) {
			this.at = at;
			this.land = land;
			this.cold = cold;
		}
	}

	double update(Stage stage, double fraction, long elapsed) {
		if (stage == Stage.MANIFEST || stage == Stage.READY) {
			this.phase = stage;
			return stage == Stage.READY ? 1 : 0.98 + 0.01 * fraction;
		}
		double setup = this.current.setup() - this.reusedSetup, evolution = this.current.evolution(), tail = this.current.publication();
		Stage next = switch (stage) {
			case EVOLUTION -> Stage.EVOLUTION;
			case NETWORK, STORED_FORM, SERIALIZING, VERIFYING -> Stage.STORED_FORM;
			default -> Stage.CONDITIONING;
		};
		double skip = next == Stage.CONDITIONING ? this.reusedSetup : 0;
		double done = work(stage, fraction) - skip;
		if (next != this.phase) {
			if (this.phase != null) this.started = elapsed;
			this.phase = next;
			this.observed = -1;
		}
		double cost = next == Stage.CONDITIONING ? setup : next == Stage.EVOLUTION ? evolution : tail;
		double after = next == Stage.CONDITIONING ? evolution + tail : next == Stage.EVOLUTION ? tail : 0;
		if (done > this.observed || done == this.observed && stage != this.milestone) {
			// One modeled epoch tempers the first commit. Use the same measured pace for
			// the group, but only the unfinished part of this particular stage can age.
			double end = work(stage, 1) - skip;
			double paced = cost, future = after;
			this.inTransition = false;
			if (stage == Stage.EVOLUTION && this.current.regular() != null && fraction < 1) {
				double transition = this.current.regular().transition();
				paced = evolution - transition;
				this.inTransition = fraction >= PreparationProgressTracker.islandErosionFraction();
				// Until the final commit the transition belongs to the protected suffix.
				if (!this.inTransition) {
					end = paced;
					future += transition;
				}
			}
			double prior = next == Stage.EVOLUTION ? paced / this.current.estimate().epochs() : cost / 2;
			double pace = done == 0 ? this.unmeasuredRate
				: (prior * this.unmeasuredRate + (elapsed - this.started) / 1000.0) / (prior + done);
			this.observed = done;
			this.milestone = stage;
			this.lastAdvance = elapsed;
			this.outstanding = this.inTransition ? this.current.regular().transition() * this.unmeasuredRate
				: Math.max(0, end - done) * pace;
			this.suffix = future * this.unmeasuredRate + Math.max(0, paced - end) * pace;
			if (stage == Stage.CENSUS && this.unmeasuredRate < 1) {
				// The first bands can take most of a small runtime survey. Count the
				// active setup time already spent, without consuming the solve suffix.
				double left = end * this.unmeasuredRate - (elapsed - this.started) / 1000.0;
				this.outstanding = Math.min(this.outstanding, Math.max(0, left));
			}
			if (stage == Stage.LATTICE) {
				// Planning time has already come out of the setup allowance.
				this.suffix -= Math.min(setup * pace, (elapsed - this.started) / 1000.0);
			}
		}
		double possible = FluvialPreparationService.budgetExpired(this.budgetSeconds, elapsed) ? 0 : this.later;
		double remaining = cost - this.observed + after;
		if (this.retryFraction >= 0) {
			// The retry ends when the new form is packed; writing and verification follow once.
			double solve = setup + evolution + work(Stage.STORED_FORM, 1);
			this.retryFraction = stage == Stage.SERIALIZING || stage == Stage.VERIFYING ? -1
				: Math.clamp((setup + evolution + tail - remaining) / solve, this.retryFraction, 1.0);
		}
		double total = this.completed + this.current.total() + possible - this.accounted;
		return this.restartAt + (0.98 - this.restartAt) * Math.clamp(1 - (remaining + possible) / total, 0.0, 1.0);
	}

	private double work(Stage stage, double fraction) {
		double setup = this.current.setup(), evolution = this.current.evolution(), tail = this.current.publication();
		double sampling = this.current.sampling();
		var regular = this.current.regular();
		double networkEnd = regular == null ? 0.002 : 0.01;
		double writeStart = regular == null ? 0.97 : 0.93;
		double verifyStart = regular == null ? 0.99 : 0.98;
		// The coarse lattice is followed by a complete census of the native bands.
		return switch (stage) {
			case ANCHOR, DOMAIN, LATTICE -> 0;
			case SAMPLING -> sampling * (regular == null ? 0.1 * fraction : 0.15 + 0.20 * fraction);
			// Regular traces include domain resolution before sampling and cold
			// census setup before the first band reports any completed rows.
			case CENSUS -> sampling * (regular == null ? 0.1 + 0.89 * fraction
				: 0.35 + 0.15 * Math.min(1, 100 * fraction) + 0.49 * fraction);
			case EXCLUSION -> sampling * (0.99 + 0.01 * fraction);
			case CONDITIONING -> sampling + (setup - sampling) * fraction;
			case EVOLUTION -> {
				if (fraction == 1) yield evolution;
				double part = Math.min(1, fraction / PreparationProgressTracker.islandErosionFraction());
				yield regular == null ? evolution * (0.99 * part) : regular.committed(part * this.current.estimate().epochs());
			}
			case NETWORK -> tail * networkEnd * fraction;
			case STORED_FORM -> tail * (networkEnd + (writeStart - networkEnd) * fraction);
			case SERIALIZING -> tail * (writeStart + (verifyStart - writeStart) * fraction);
			case VERIFYING -> tail * (verifyStart + (1 - verifyStart) * fraction);
			default -> throw new IllegalArgumentException("Unexpected full-mode stage " + stage);
		};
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
		int count = this.index + 1;
		// Predict the next start from the latest time left, on every report (including
		// elapsed-only checkpoints). An island started before the deadline runs to completion.
		while (count < this.plans.size()) {
			if (this.budgetSeconds > 0 && elapsed / 1000.0 + left + suffix >= this.budgetSeconds) break;
			suffix += this.plans.get(count++).pending();
		}
		return new Countdown(Math.max(1_000, Math.round((suffix + left) * 1000)), Math.round(suffix * 1000), count);
	}
}
