package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.function.Consumer;
import java.util.function.LongConsumer;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochEnvelope;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochRollbackPages;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;

/** Separate counters inside the admitted coarse bank. The stack and saddle callbacks
 * may come from a band worker; the dispatcher owns the transaction window. */
final class EpochWorkspace implements ErosionSolver.MaterialLease, EpochRollbackPages.Provider, AutoCloseable {
	private final TerrainScratch scratch;
	private final IslandParts pages;
	private final SaddleStorage saddles;
	private final int nodes;
	private final Consumer<ErosionSolver.ProposalBudget> reserve;
	private final Runnable release;
	private volatile LongConsumer growth;
	private int donors;
	private EpochEnvelope.Counts counts;
	private long kernels, kernelPeak;
	private final FlowRouting.Lease traversal = new FlowRouting.Lease() {
		@Override public void reserveRequired(long bytes) { pages.reserveRequired("stack", bytes); }
		@Override public void cancelReservation(long bytes) { pages.reserveRequired("stack", -bytes); }
		@Override public void allocated(long bytes) { pages.allocated("stack", bytes); }
		@Override public void retire(long bytes) { pages.retire("stack", bytes); }
	};

	EpochWorkspace(TerrainScratch scratch, int nodes, Consumer<ErosionSolver.ProposalBudget> reserve,
		Runnable release, LongConsumer growth) {
		this.scratch = scratch;
		this.nodes = this.donors = nodes;
		this.counts = EpochEnvelope.Counts.of(nodes);
		this.reserve = reserve;
		this.release = release;
		this.growth = growth;
		this.pages = new IslandParts((name, bytes, live) -> {
			var observer = this.growth;
			if (observer != null) observer.accept(bytes);
		});
		this.saddles = new SaddleStorage(scratch, bytes -> {
			this.pages.reserveRequired("saddles", bytes);
			this.pages.allocated("saddles", bytes);
		}, bytes -> this.pages.retire("saddles", bytes), this.pages::clear);
	}

	void bind(int donors) {
		this.donors = donors;
		this.saddles.bind(this.nodes);
	}

	@Override public void epochCounts(EpochEnvelope.Counts counts) { this.counts = counts; }

	/** What the fixed epochs hold at most, for the donors and the saddle storage of {@link #bind}. */
	EpochEnvelope envelope() { return EpochEnvelope.of(this.counts, this.donors, this.saddles.inMemoryPages()); }

	/** Only a complete segment held by this workspace can reduce the resident saddle bound. */
	long bootstrap() {
		return Math.addExact(this.saddleBound(), AdaptiveMemoryProjection.floodBytes(this.nodes));
	}

	long saddleBound() { return this.saddles.heapBound(this.nodes); }
	long providerBytes() {
		return saddleBound() - EpochDrainage.saddlePeakBytes(this.nodes, this.saddles.inMemoryPages());
	}
	long saddleReservation() { return this.saddles.reservedBytes(); }
	long live() { return this.pages.live(); }

	@Override public EpochRollbackPages.Segment openRollback(long bytes) {
		return RollbackStorage.open(this.scratch, bytes);
	}

	@Override public FlowRouting.Lease stackLease() { return this.traversal; }
	@Override public EpochDrainage.SaddleLease saddleLease() { return this.saddles; }
	@Override public int donorBound(int nodes) { return this.donors; }
	@Override public void reserveRequired(long bytes) { this.pages.reserveRequired("material", bytes); }
	@Override public void allocated(long bytes) { this.pages.allocated("material", bytes); }
	@Override public void retire(long bytes) { this.pages.retire("material", bytes); }
	@Override public void reserveRollback(ErosionSolver.ProposalBudget budget) { this.reserve.accept(budget); }

	@Override public synchronized void kernelScratch(long bytes) {
		long next = Math.addExact(this.kernels, bytes);
		this.pages.window("kernels", next);
		this.kernels = next;
		this.kernelPeak = Math.max(this.kernelPeak, next);
	}

	@Override public void releaseRollback() {
		// Also after a step that failed between a list and its release.
		kernelScratch(-this.kernels);
		this.release.run();
	}

	@Override public void close() {
		if (Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
			System.err.println("RTF_EPOCH_MEMORY n=" + this.nodes + " donors=" + this.donors
				+ " segment=" + this.saddles.reservedBytes() + " read=" + this.saddles.readBytes()
				+ " written=" + this.saddles.writtenBytes() + " saddlePeak=" + this.saddles.peakBytes()
				+ " combinedPeak=" + this.pages.peak() + " live=" + this.pages.live() + " kernelPeak=" + this.kernelPeak);
		}
		synchronized (this.saddles) {
			try {
				this.saddles.close();
			} finally {
				// Late run and row refunds still balance pages, but the outer lease can now retire.
				this.growth = null;
			}
		}
	}
}
