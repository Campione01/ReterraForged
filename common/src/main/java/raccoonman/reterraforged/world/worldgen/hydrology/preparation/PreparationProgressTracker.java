package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;

final class PreparationProgressTracker {
	private static final double FIRST_ISLAND = 0.03;
	private static final double MANIFEST = 0.98;
	private static final double SAMPLING_16 = 0.8925;
	private static final double WRITE = 0.04335;
	private static final double VERIFY = 0.03702;
	private final LongSupplier clock;
	private final long started;
	private final Consumer<FluvialPreparationProgress> sink;
	private final SolveWeights solve;
	private double total;
	private double completedWork;
	private double totalWork;
	private double currentWork;
	private long samplingStarted;
	private boolean sampling;
	private double sampleFraction;
	private double sampleMicros;
	private long eta = FluvialPreparationProgress.ETA_ESTIMATING;
	private int index;
	private int count;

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

	synchronized void island(int index, PreparationLattice lattice) {
		this.index = index + 1;
		this.currentWork = lattice.nodes();
		this.sampling = false;
		this.sampleFraction = 0.0;
	}

	synchronized void finishIsland() {
		this.completedWork += this.currentWork;
	}

	synchronized void grown(PreparationLattice lattice) {
		this.totalWork += lattice.nodes() - this.currentWork;
		this.currentWork = lattice.nodes();
	}

	long elapsedMillis() {
		return (this.clock.getAsLong() - this.started) / 1_000_000L;
	}

	double erosionFraction() {
		return this.solve.erosionFraction();
	}

	static double defaultErosionFraction() {
		return SolveWeights.forWorkers(16).erosionFraction();
	}

	synchronized void update(Stage stage, double fraction) {
		long now = this.clock.getAsLong();
		if (stage == Stage.SAMPLING) {
			if (!this.sampling) {
				this.sampling = true;
				this.samplingStarted = now;
			}
			if (this.currentWork > 0 && fraction >= 0.10 && fraction >= this.sampleFraction) {
				this.sampleMicros = Math.max(0.001, (now - this.samplingStarted) / (1000.0 * this.currentWork * fraction));
				if (this.eta == FluvialPreparationProgress.ETA_ESTIMATING) this.eta = Long.MAX_VALUE;
			}
			this.sampleFraction = Math.max(this.sampleFraction, fraction);
			fraction = this.sampleFraction;
		}
		double solveMicros = this.solve.total();
		double cost = this.sampleMicros + solveMicros + WRITE + VERIFY;
		double part = switch (stage) {
			case SAMPLING -> this.sampleMicros * fraction;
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
		this.total = Math.max(this.total, Math.clamp(next, 0.0, stage == Stage.READY ? 1.0 : 0.99));
		long elapsed = (now - this.started) / 1_000_000L;
		if (stage == Stage.READY) {
			this.eta = 0;
		} else if (this.eta > 0) {
			// Discovering a growth strip must not move the visible countdown backwards; 0 is reserved for READY.
			long estimate = Math.max(1L, Math.round(elapsed * (1.0 - this.total) / this.total));
			this.eta = Math.min(this.eta, estimate);
		}
		this.sink.accept(new FluvialPreparationProgress(this.index, this.count, stage, fraction, this.total, elapsed, this.eta));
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
