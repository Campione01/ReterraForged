package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.ObjDoubleConsumer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;

final class SolveControlAdapter implements SolveControl {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	private final BooleanSupplier cancelled;
	private final ObjDoubleConsumer<Stage> progress;
	private final double erosionFraction;
	private final Consumer<String> warnings;
	private boolean routingPending;

	SolveControlAdapter(BooleanSupplier cancelled, ObjDoubleConsumer<Stage> progress) {
		this(cancelled, progress, PreparationProgressTracker.defaultErosionFraction());
	}

	SolveControlAdapter(BooleanSupplier cancelled, ObjDoubleConsumer<Stage> progress, double erosionFraction) {
		this(cancelled, progress, erosionFraction, message -> LOGGER.warn("REALISTIC hydrology: {}", message));
	}

	SolveControlAdapter(BooleanSupplier cancelled, ObjDoubleConsumer<Stage> progress, double erosionFraction, Consumer<String> warnings) {
		if (!(erosionFraction > 0.0 && erosionFraction < 1.0)) throw new IllegalArgumentException("Invalid erosion fraction");
		this.cancelled = cancelled;
		this.progress = progress;
		this.erosionFraction = erosionFraction;
		this.warnings = warnings;
	}

	@Override
	public boolean cancelled() {
		return Thread.currentThread().isInterrupted() || this.cancelled.getAsBoolean();
	}

	// The core's default throws; a finishing stage that could not keep its guarantee must not fail the preparation.
	@Override
	public void violation(String message) {
		this.warnings.accept(message);
	}

	Controlled controlled(PreparationWork work) {
		return new Controlled(work);
	}

	@Override
	public void progress(String stage, double fraction) {
		check();
		Stage mapped = switch (stage) {
			case "exclusion" -> Stage.EXCLUSION;
			case "conditioning" -> Stage.CONDITIONING;
			case "erosion" -> Stage.EVOLUTION;
			case "network", "belt planing", "belt outlets" -> Stage.NETWORK;
			case "stored form", "terrace drainage", "drainage joins" -> Stage.STORED_FORM;
			case "statistics" -> null;
			default -> throw new IllegalArgumentException("Unknown core solve stage: " + stage);
		};
		if (mapped == Stage.EVOLUTION) {
			this.routingPending = fraction == 1.0;
			this.progress.accept(mapped, fraction * this.erosionFraction);
		} else if (mapped != null) {
			double phaseProgress = switch (stage) {
				case "belt planing" -> 0.25 + 0.5 * fraction;
				// The outlet rounds run after planing, before the network finishes its belt relicts.
				case "belt outlets" -> 0.75 + 0.125 * fraction;
				case "terrace drainage" -> 0.25 + 0.125 * fraction;
				// Joins may finish before packing has released the raw block source.
				case "drainage joins" -> 0.5 + 0.25 * fraction;
				default -> fraction;
			};
			// Only the actual network start confirms that final routing and settling finished.
			if (mapped == Stage.NETWORK && phaseProgress == 0.0 && this.routingPending) {
				this.routingPending = false;
				this.progress.accept(Stage.EVOLUTION, 1.0);
				check();
			}
			this.progress.accept(mapped, phaseProgress);
		}
		check();
	}

	final class Controlled implements LiveSolveControl {
		private final PreparationWork work;
		private boolean storedFormPacked;

		private Controlled(PreparationWork work) {
			this.work = work;
		}

		@Override public boolean cancelled() { return SolveControlAdapter.this.cancelled() || this.work.cancelled(); }
		@Override public int threadPriority() { return this.work.threadPriority(); }
		@Override public void violation(String message) { SolveControlAdapter.this.violation(message); }

		@Override public int checkpoint(boolean await) {
			if (this.cancelled()) throw new java.util.concurrent.CancellationException("Fluvial preparation cancelled");
			int workers = this.work.checkpoint(await);
			if (workers < 0 || await && workers == 0) throw new IllegalStateException("Invalid live worker allowance");
			if (this.cancelled()) throw new java.util.concurrent.CancellationException("Fluvial preparation cancelled");
			return workers;
		}

		@Override public void progress(String stage, double fraction) {
			this.check();
			if ("stored form".equals(stage)) {
				// The core can still certify and pack joins after its stored form completion callback.
				this.storedFormPacked = fraction == 1.0;
				fraction *= 0.5;
			}
			SolveControlAdapter.this.progress(stage, fraction);
			this.check();
		}

		void finishSolve() {
			if (!this.storedFormPacked) return;
			this.check();
			this.storedFormPacked = false;
			SolveControlAdapter.this.progress("stored form", 1.0);
			this.check();
		}
	}
}
