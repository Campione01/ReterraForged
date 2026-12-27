package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.ObjDoubleConsumer;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastRealistic;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NetworkWorkspace;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver.BaseFlowReuse;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionMetrics;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochRollbackPages;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.DrainageJoins;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationProgress;

final class SolveControlAdapter implements SolveControl {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	private final BooleanSupplier cancelled;
	private final ObjDoubleConsumer<Stage> progress;
	private final BooleanSupplier progressCheckpoint;
	private final double erosionFraction;
	private final Consumer<String> warnings;
	private boolean routingPending;

	SolveControlAdapter(BooleanSupplier cancelled, ObjDoubleConsumer<Stage> progress) {
		this(cancelled, progress, PreparationProgressTracker.defaultErosionFraction());
	}

	SolveControlAdapter(BooleanSupplier cancelled, ObjDoubleConsumer<Stage> progress, double erosionFraction) {
		this(cancelled, progress, erosionFraction, () -> false);
	}

	SolveControlAdapter(BooleanSupplier cancelled, ObjDoubleConsumer<Stage> progress, double erosionFraction, BooleanSupplier progressCheckpoint) {
		this(cancelled, progress, erosionFraction, progressCheckpoint, message -> LOGGER.warn("REALISTIC hydrology: {}", message));
	}

	SolveControlAdapter(BooleanSupplier cancelled, ObjDoubleConsumer<Stage> progress, double erosionFraction, Consumer<String> warnings) {
		this(cancelled, progress, erosionFraction, () -> false, warnings);
	}

	private SolveControlAdapter(BooleanSupplier cancelled, ObjDoubleConsumer<Stage> progress, double erosionFraction,
		BooleanSupplier progressCheckpoint, Consumer<String> warnings) {
		if (!(erosionFraction > 0.0 && erosionFraction < 1.0)) throw new IllegalArgumentException("Invalid erosion fraction");
		this.cancelled = cancelled;
		this.progress = progress;
		this.erosionFraction = erosionFraction;
		this.progressCheckpoint = progressCheckpoint;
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
			case "native census" -> Stage.CENSUS;
			case "exclusion" -> Stage.EXCLUSION;
			case "conditioning" -> Stage.CONDITIONING;
			case "erosion" -> Stage.EVOLUTION;
			case "network", "belt planing", "belt outlets" -> Stage.NETWORK;
			case "stored form", "terrace drainage", "drainage joins" -> Stage.STORED_FORM;
			case "statistics", "drivers" -> null;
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

	final class Controlled implements LiveSolveControl, BaseFlowReuse, PublicationProgress, ErosionSolver.MaterialLease,
			FastRealistic.StackOwner, HydrologySolver.ReaderOwner, DrainageJoins.ProofOwner, EpochRollbackPages.Provider,
			NetworkWorkspace.Owner {
		@Override public BlockCompositionAssembly.Lease proofLease() {
			return this.island == null ? BlockCompositionAssembly.Lease.none() : this.island;
		}

		@Override public void spillWorkspace(raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan plan) {
			if (this.island != null) this.island.spillWorkspace(plan);
		}

		@Override public boolean spillWorkspaceIfFree(raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan plan,
				raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan whole) {
			return this.island == null || this.island.spillWorkspaceIfFree(plan, whole);
		}

		@Override public void spillReleased(
				raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan.Retained before,
				raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan.Retained after) {
			if (this.island != null) this.island.spillReleased(before, after);
		}

		@Override public BufferedWriter openSeamTrace() {
			try {
				Path file = Path.of("exact-demand.tsv");
				boolean header = !Files.exists(file);
				var writer = Files.newBufferedWriter(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
				if (header) writer.write("record\tpanel\tx\tz\tedge\treason\tcache_hit\tused\tdependency\tevaluated\tnew_coordinates\tthread_cpu_ns\n");
				return writer;
			} catch (IOException error) {
				throw new UncheckedIOException(error);
			}
		}

		@Override public void networkWindow(NetworkWorkspace window) {
			if (this.island != null) this.island.networkWindow(window);
		}

		java.util.function.LongConsumer fastStack = ignored -> {};
		@Override public void fastStackBytes(long liveAndStack) { this.fastStack.accept(liveAndStack); }

		BlockCompositionAssembly.Lease rivers = BlockCompositionAssembly.Lease.none();
		@Override public BlockCompositionAssembly.Lease riverLease() { return this.rivers; }

		HeapRegions regions = HeapRegions.NONE;
		LandmassPreparation.HeapAllowance island;
		@Override public void observeEvolution(EvolutionMetrics clock) {
			if (this.island != null) this.island.evolutionMetrics = clock;
		}
		@Override public BlockCompositionAssembly.Lease readerLease(StoredForm form) {
			return this.island == null ? BlockCompositionAssembly.Lease.none() : this.island.readerLease(form);
		}
		@Override public void publicationShape(raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork network,
				int lakes, java.util.List<?> receipts) {
			if (this.island != null) this.island.publicationShape(network, lakes, receipts);
		}

		ErosionSolver.MaterialLease material = ErosionSolver.MaterialLease.Unmetered.INSTANCE;
		java.util.function.LongConsumer rills = ignored -> {};
		/** Rill planner capacity in bytes that the admitted workspace holds anyway. Only more than this asks {@link #rills} for room. */
		long rillBytes;
		@Override public FlowRouting.Lease stackLease() {
			var borrower = this.material.stackLease();
			return this.island == null ? borrower : this.island.trackStack(borrower);
		}
		@Override public void reserveTopology(long bytes) {
			if (this.island != null) this.island.topologyOverlap(bytes);
		}
		@Override public void releaseTopology() {
			if (this.island != null) this.island.topologyOverlap(0);
		}
		@Override public EpochRollbackPages.Segment openRollback(long bytes) {
			return this.material instanceof EpochRollbackPages.Provider owner ? owner.openRollback(bytes) : null;
		}
		@Override public EpochDrainage.SaddleLease saddleLease() { return this.material.saddleLease(); }
		@Override public int donorBound(int nodes) { return this.material.donorBound(nodes); }
		@Override public HeapRegions regions() { return this.regions; }
		@Override public void epochCounts(raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochEnvelope.Counts counts) {
			this.material.epochCounts(counts);
		}
		@Override public void reserveRequired(long bytes) { this.material.reserveRequired(bytes); }
		@Override public void allocated(long bytes) { this.material.allocated(bytes); }
		@Override public void retire(long bytes) { this.material.retire(bytes); }
		@Override public void reserveRollback(ErosionSolver.ProposalBudget budget) { this.material.reserveRollback(budget); }
		@Override public void releaseRollback() { this.material.releaseRollback(); }
		@Override public void kernelScratch(long bytes) { this.material.kernelScratch(bytes); }

		BaseFlowReuse baseFlow = (source, solve) -> solve.get();
		java.util.function.BiConsumer<int[], Object[]> workspace = (array, columns) -> {};
		java.util.function.BiConsumer<int[], Object[]> indexWorkspace = (array, columns) -> {};

		@Override public void liveIndex(int[] array, Object... columns) {
			this.indexWorkspace.accept(array, columns);
		}

		@Override public void liveWorkspace(int[] array, Object... columns) {
			this.workspace.accept(array, columns);
		}

		@Override public String fingerprint(AdaptiveDrainage.Source source, Supplier<String> solve) {
			return this.baseFlow.fingerprint(source, solve);
		}

		private final PreparationWork work;
		private final Thread coordinator;
		private boolean storedFormPacked;
		private int publicationPoint;
		private PublicationCounters publicationTimes;

		private Controlled(PreparationWork work) {
			this.work = work;
			this.coordinator = Thread.currentThread();
		}

		@Override public boolean cancelled() { return SolveControlAdapter.this.cancelled() || this.work.cancelled(); }
		@Override public int threadPriority() { return this.work.threadPriority(); }
		boolean reportNativeProgress() { return this.work.reportNativeProgress(); }
		@Override public void violation(String message) { SolveControlAdapter.this.violation(message); }

		@Override public int checkpoint(boolean await) {
			if (this.cancelled()) throw new CancellationException("Fluvial preparation cancelled");
			int workers = this.work.checkpoint(await);
			if (workers < 0 || await && workers == 0) throw new IllegalStateException("Invalid live worker allowance");
			if (this.cancelled()) throw new CancellationException("Fluvial preparation cancelled");
			// The row-batch coordinator probes while workers are busy. Workers never publish progress from probes.
			if (workers > 0 && this.coordinator == Thread.currentThread() && SolveControlAdapter.this.progressCheckpoint.getAsBoolean()
				&& this.cancelled()) throw new CancellationException("Fluvial preparation cancelled");
			return workers;
		}

		@Override public void progress(String stage, double fraction) {
			this.check();
			if ("stored form".equals(stage) && fraction == 0.0 && Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
				this.publicationTimes = new PublicationCounters();
				this.publicationTimes.stage("PACK");
			}
			// Observe the solver's existing start/end callbacks. Packing the edits follows the end callback.
			if (this.publicationTimes != null && "drainage joins".equals(stage)) {
				this.publicationTimes.stage(fraction == 1.0 ? "FINALIZE" : "JOINS");
			}
			if ("stored form".equals(stage)) {
				// The core can still certify and pack joins after its stored form completion callback.
				this.storedFormPacked = fraction == 1.0;
				this.publicationPoint = 0;
				fraction *= 0.5;
			}
			if ("drainage joins".equals(stage) && fraction == 1.0) this.publicationPoint = 750;
			SolveControlAdapter.this.progress(stage, fraction);
			this.check();
		}

		@Override public void publication(Step step, int completed, int total) {
			if (!this.storedFormPacked || !this.reportNativeProgress()) return;
			// Preserve the internal packing (.5) and joins (.75) markers. The full-mode tracker
			// converts these coordinates to the visible share of publication work.
			int point = switch (step) {
				case JOIN_BUILD -> 500 + (int) (150L * completed / total);
				case JOIN_RECOVER -> 650 + (int) (90L * completed / total);
				case SHORE -> 750 + (int) (70L * completed / total);
				case GENERATE -> 820 + (int) (90L * completed / total);
				case MEASURE -> 910;
				case RESOLVE -> 913 + (int) (46L * completed / total);
				case COMPOSE -> 960;
				case SAFETY -> 961;
				case TREADS -> 970;
				case JOINT -> 977;
				case RELICTS -> 985;
				case DRY_MATERIAL -> 986;
				case MATERIAL -> 994;
				case SETTLE -> 998;
			};
			if (point <= this.publicationPoint) return;
			this.publicationPoint = point;
			SolveControlAdapter.this.progress("stored form", point / 1000.0);
		}

		@Override public void recalculating() {
			this.storedFormPacked = false;
			this.publicationPoint = 0;
			SolveControlAdapter.this.routingPending = false;
			SolveControlAdapter.this.progress.accept(Stage.RECALCULATING, 0);
		}

		void finishSolve() {
			if (!this.storedFormPacked) return;
			this.check();
			this.storedFormPacked = false;
			SolveControlAdapter.this.progress("stored form", 1.0);
			if (this.publicationTimes != null) {
				this.publicationTimes.stage(null);
				System.err.println("RTF_PUBLICATION_PARTS " + this.publicationTimes.json());
				this.publicationTimes = null;
			}
			this.check();
		}
	}
}
