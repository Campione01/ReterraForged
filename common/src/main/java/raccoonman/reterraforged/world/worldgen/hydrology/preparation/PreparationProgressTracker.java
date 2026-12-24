package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.MemoryDecision;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;

final class PreparationProgressTracker {
	private static final long CHECKPOINT_INTERVAL_MILLIS = 1_000L;
	private static final double FIRST_ISLAND = 0.03;
	private static final double MANIFEST = 0.98;
	private static final double SAMPLING_16 = 0.8925;
	private static final double WRITE = 0.04335;
	private static final double VERIFY = 0.03702;
	private final LongSupplier clock;
	private final long started;
	private final Consumer<FluvialPreparationProgress> sink;
	private final SolveWeights solve;
	private FullModeProgress full;
	private double fullFraction;
	private double total;
	private double completedWork;
	private double totalWork;
	private double currentWork;
	private long samplingStarted;
	private boolean solving;
	private long attemptStarted, rejectedNanos = -1, acceptedNanos = -1;
	private boolean sampling;
	private double sampleFraction;
	private double sampleMicros;
	private boolean hasSamplingRate;
	private boolean workChanged;
	private long earliestDeadline = Long.MAX_VALUE;
	private int index;
	private int count;
	private MemoryDecision memoryDecision = MemoryDecision.UNKNOWN;
	private volatile FluvialPreparationProgress lastProgress;

	PreparationProgressTracker(Consumer<FluvialPreparationProgress> sink, int workers) {
		this(sink, workers, System::nanoTime);
	}

	PreparationProgressTracker(Consumer<FluvialPreparationProgress> sink, int workers, LongSupplier clock) {
		if (workers < 1) throw new IllegalArgumentException("Worker count must be positive");
		this.clock = clock;
		this.started = clock.getAsLong();
		this.sink = sink;
		this.solve = SolveWeights.forWorkers(workers);
		this.sampleMicros = SAMPLING_16 * 16 / Math.min(16, workers);
	}

	synchronized void planned(List<PreparationLattice> lattices) {
		this.count = lattices.size();
		this.totalWork = lattices.stream().mapToDouble(PreparationLattice::nodes).sum();
	}

	synchronized void fullMode(List<FullModePreparationEstimate.Schedule> plans, int budgetSeconds) {
		this.full = new FullModeProgress(plans, budgetSeconds);
	}

	synchronized void island(int index, PreparationLattice lattice) {
		if (this.full != null) this.full.island(index, this.elapsedMillis());
		this.index = index + 1;
		this.currentWork = lattice.nodes();
		this.sampling = false;
		this.solving = false;
		this.rejectedNanos = this.acceptedNanos = -1;
		this.sampleFraction = 0.0;
		this.memoryDecision = MemoryDecision.UNKNOWN;
		this.lastProgress = null;
	}

	/** Publish the decision even if no more work completes before the next long graph pass. */
	synchronized void memoryDecision(MemoryDecision decision) {
		if (decision == this.memoryDecision || this.memoryDecision == MemoryDecision.GUARANTEED) return;
		this.memoryDecision = java.util.Objects.requireNonNull(decision);
		if (this.lastProgress != null) this.publish(this.lastProgress.withMemoryDecision(decision));
	}

	/** Keep the dispatch clock and island numbering while relaying the local solver's decision. */
	synchronized void relay(FluvialPreparationProgress event) {
		if (this.memoryDecision != MemoryDecision.GUARANTEED) this.memoryDecision = event.memoryDecision();
		this.update(event.stage(), event.stageProgress());
	}

	synchronized void finishIsland() {
		this.completedWork += this.currentWork;
	}

	synchronized void grown(PreparationLattice lattice) {
		this.workChanged |= lattice.nodes() != this.currentWork;
		this.totalWork += lattice.nodes() - this.currentWork;
		this.currentWork = lattice.nodes();
	}

	long elapsedMillis() {
		return (this.clock.getAsLong() - this.started) / 1_000_000L;
	}

	/** Closed intervals only. EXCLUSION follows shared sampling and census.
	 * RECALCULATING follows rejection cleanup, immediately before the fresh solve.
	 * The final stored-form callback follows publication checks and optional rills.
	 * These intervals are subsets of solveMillis, never additional service time. */
	synchronized List<Long> attemptNanos() {
		if (this.rejectedNanos < 0) return this.acceptedNanos < 0 ? List.of() : List.of(this.acceptedNanos);
		return this.acceptedNanos < 0 ? List.of(this.rejectedNanos) : List.of(this.rejectedNanos, this.acceptedNanos);
	}

	private void timeAttempt(Stage stage, double fraction, long now) {
		if (stage == Stage.EXCLUSION && fraction == 0 && !this.solving && this.acceptedNanos < 0) {
			this.solving = true;
			this.attemptStarted = now;
		} else if (this.solving && stage == Stage.RECALCULATING && this.rejectedNanos < 0) {
			this.rejectedNanos = now - this.attemptStarted;
			this.attemptStarted = now;
		} else if (this.solving && stage == Stage.STORED_FORM && fraction == 1) {
			this.acceptedNanos = now - this.attemptStarted;
			this.solving = false;
		}
	}

	double erosionFraction() {
		return this.solve.erosionFraction();
	}

	static double defaultErosionFraction() {
		return SolveWeights.forWorkers(16).erosionFraction();
	}

	/** The canonical service relays the progress of LandmassPreparation's one island coordinator. */
	static double islandErosionFraction() {
		return SolveWeights.ONE.erosionFraction();
	}

	boolean checkpoint() {
		var previous = this.lastProgress;
		if (previous == null) return false;
		Stage stage = previous.stage();
		if (stage == Stage.READY || this.full == null && stage != Stage.SAMPLING && stage != Stage.CENSUS
			&& stage != Stage.CONDITIONING && stage != Stage.EVOLUTION && stage != Stage.STORED_FORM) return false;
		long elapsed = this.elapsedMillis();
		if (elapsed - previous.elapsedMillis() < CHECKPOINT_INTERVAL_MILLIS) return false;
		synchronized (this) {
			if (previous != this.lastProgress) return false;
			if (this.full != null) {
				if (stage == Stage.RECALCULATING) emitFull(stage, previous.stageProgress(), elapsed);
				else publishFull(stage, this.fullFraction, elapsed);
				return true;
			}
			long remaining = this.workChanged ? FluvialPreparationProgress.ETA_ESTIMATING : remainingAt(previous, elapsed);
			this.publish(new FluvialPreparationProgress(previous.islandIndex(), previous.islandCount(), stage,
				previous.stageProgress(), previous.totalProgress(), elapsed, remaining, 0L, this.memoryDecision));
			return true;
		}
	}

	synchronized void update(Stage stage, double fraction) {
		long now = this.clock.getAsLong();
		this.timeAttempt(stage, fraction, now);
		long elapsed = (now - this.started) / 1_000_000L;
		if (this.full != null) {
			if (stage == Stage.RECALCULATING) {
				// A relayed memory decision can replay the retry marker.
				if (this.full.retryFraction() >= 0) {
					emitFull(stage, this.full.retryFraction(), elapsed);
					return;
				}
				this.full.restart(elapsed, this.total);
				stage = Stage.EXCLUSION;
				fraction = 0;
			}
			if (stage == Stage.SAMPLING) fraction = this.sampleFraction = Math.max(this.sampleFraction, fraction);
			if (stage == Stage.STORED_FORM) fraction = this.full.storedFraction(fraction);
			publishFull(stage, fraction, elapsed);
			return;
		}
		if (stage == Stage.SAMPLING) {
			if (!this.sampling) {
				this.sampling = true;
				this.samplingStarted = now;
			}
			// A relayed elapsed-only update does not represent additional sampled work.
			if (this.currentWork > 0 && fraction >= 0.10 && fraction > this.sampleFraction) {
				this.sampleMicros = Math.max(0.001, (now - this.samplingStarted) / (1000.0 * this.currentWork * fraction));
				this.hasSamplingRate = true;
			}
			this.sampleFraction = Math.max(this.sampleFraction, fraction);
			fraction = this.sampleFraction;
		}
		double solveMicros = this.solve.total();
		double cost = this.sampleMicros + solveMicros + WRITE + VERIFY;
		double part = switch (stage) {
			case SAMPLING -> this.sampleMicros * fraction;
			case CENSUS -> this.sampleMicros;
			case EXCLUSION, CONDITIONING, EVOLUTION, NETWORK, STORED_FORM ->
				this.sampleMicros + this.solve.progressMicros(stage, fraction);
			case SERIALIZING -> this.sampleMicros + solveMicros + WRITE * fraction;
			case VERIFYING -> this.sampleMicros + solveMicros + WRITE + VERIFY * fraction;
			default -> 0.0;
		};
		double next = switch (stage) {
			case ANCHOR -> 0.005 * fraction;
			case DOMAIN -> 0.005 + 0.015 * fraction;
			case LATTICE -> 0.02 + 0.01 * fraction;
			case MANIFEST -> MANIFEST + 0.01 * fraction;
			case READY -> 1.0;
			default -> this.totalWork <= 0 ? FIRST_ISLAND
				: FIRST_ISLAND + (MANIFEST - FIRST_ISLAND) * (this.completedWork + this.currentWork * part / cost) / this.totalWork;
		};
		double modeledTotal = Math.clamp(next, 0.0, stage == Stage.READY ? 1.0 : 0.99);
		this.total = Math.max(this.total, modeledTotal);
		var previous = this.lastProgress;
		long remaining;
		if (stage == Stage.READY) {
			remaining = 0L;
		} else if (!this.workChanged && previous != null && stage == previous.stage() && fraction == previous.stageProgress()
			&& this.total == previous.totalProgress()) {
			remaining = remainingAt(previous, elapsed);
		} else {
			remaining = this.estimateRemainingMillis(elapsed, modeledTotal);
		}
		this.workChanged = false;
		this.publish(new FluvialPreparationProgress(this.index, this.count, stage, fraction, this.total, elapsed, remaining,
			0L, this.memoryDecision));
	}

	private void publishFull(Stage stage, double fraction, long elapsed) {
		// Checkpoints must replay the solver coordinate, never the displayed estimate.
		this.fullFraction = fraction;
		this.total = Math.max(this.total, this.full.update(stage, fraction, elapsed));
		if (this.full.retryFraction() >= 0 && stage != Stage.MANIFEST && stage != Stage.READY) {
			emitFull(Stage.RECALCULATING, this.full.retryFraction(), elapsed);
		} else {
			emitFull(stage, this.full.stageFraction(stage, fraction, elapsed), elapsed);
		}
	}

	private void emitFull(Stage stage, double fraction, long elapsed) {
		var forecast = this.full.countdown(elapsed);
		this.publish(new FluvialPreparationProgress(this.index, forecast.islands(), stage, fraction, this.total, elapsed,
			forecast.remainingMillis(), forecast.suffixMillis(), this.memoryDecision));
	}

	private static long remainingAt(FluvialPreparationProgress previous, long elapsed) {
		long remaining = previous.estimatedRemainingMillis() - (elapsed - previous.elapsedMillis());
		return remaining > 0L ? remaining : FluvialPreparationProgress.ETA_ESTIMATING;
	}

	private long estimateRemainingMillis(long elapsed, double modeledTotal) {
		if (!this.hasSamplingRate || modeledTotal <= 0.0) return FluvialPreparationProgress.ETA_ESTIMATING;
		long estimate = Math.max(1L, Math.round(elapsed * (1.0 - modeledTotal) / modeledTotal));
		// Keep the earliest published deadline even when the current estimate is unavailable.
		if (estimate > this.earliestDeadline - elapsed) return FluvialPreparationProgress.ETA_ESTIMATING;
		this.earliestDeadline = elapsed + estimate;
		return estimate;
	}

	private void publish(FluvialPreparationProgress progress) {
		this.lastProgress = progress;
		this.sink.accept(progress);
	}

	private record SolveWeights(double exclusion, double conditioning, double erosionSteps, double finalRoutingAndSettle,
		double network, double stored) {
		// Revision 3 owner+default lab microseconds per lattice node, minus statistics and the optional pit check.
		// Final routing is apportioned by pass count, then added to measured settling; there is no callback split.
		// Revision 4's network stage takes 6.42 times revision 3's on the same two islands (lab, 16 threads); the other stages are unchanged.
		private static final SolveWeights ONE = new SolveWeights(0.198, 0.322, 2.405, 0.131, 0.392, 0.089);
		private static final SolveWeights LAB_16 = new SolveWeights(0.180, 0.225, 0.494, 0.028, 0.154, 0.082);
		private static final double SCALE_16 = 1.2355 / LAB_16.total();

		static SolveWeights forWorkers(int workers) {
			double mix = (1.0 - 1.0 / Math.min(16, workers)) / (1.0 - 1.0 / 16);
			return new SolveWeights(blend(ONE.exclusion, LAB_16.exclusion, mix), blend(ONE.conditioning, LAB_16.conditioning, mix),
				blend(ONE.erosionSteps, LAB_16.erosionSteps, mix), blend(ONE.finalRoutingAndSettle, LAB_16.finalRoutingAndSettle, mix),
				blend(ONE.network, LAB_16.network, mix), blend(ONE.stored, LAB_16.stored, mix));
		}

		private static double blend(double one, double lab16, double mix) {
			return one + (lab16 * SCALE_16 - one) * mix;
		}

		double erosionFraction() {
			return this.erosionSteps / (this.erosionSteps + this.finalRoutingAndSettle);
		}

		double total() {
			return this.exclusion + this.conditioning + this.erosionSteps + this.finalRoutingAndSettle + this.network + this.stored;
		}

		double progressMicros(Stage stage, double fraction) {
			double conditioned = this.exclusion + this.conditioning;
			double evolution = this.erosionSteps + this.finalRoutingAndSettle;
			return switch (stage) {
				case EXCLUSION -> this.exclusion * fraction;
				case CONDITIONING -> this.exclusion + this.conditioning * fraction;
				case EVOLUTION -> conditioned + evolution * fraction;
				case NETWORK -> conditioned + evolution + this.network * fraction;
				case STORED_FORM -> conditioned + evolution + this.network + this.stored * fraction;
				default -> throw new IllegalArgumentException("Not a solve stage: " + stage);
			};
		}
	}
}
