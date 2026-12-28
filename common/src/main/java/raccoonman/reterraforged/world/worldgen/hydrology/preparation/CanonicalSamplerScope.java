package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.lang.management.ManagementFactory;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.SharedCache;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandSamplers;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.DomainCost;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.DomainEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.Timing;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.WorkSample;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkState;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;

/** The discovery coordinator owns the binding on this preparation's private topology.
 * It can give back the entire optional group without giving back the completed field. */
final class CanonicalSamplerScope {
	record Request(WorkKey key, int workerLimit, LiveSolveControl control, String sampleId,
			@Nullable Consumer<DomainCost> metrics) {
		Request {
			if (workerLimit < 1) throw new IllegalArgumentException("No discovery coordinator");
		}

		Request(WorkKey key, int workerLimit, PreparationWork work, String sampleId, @Nullable Consumer<DomainCost> metrics) {
			this(key, workerLimit, new LiveSolveControl() {
				@Override public int checkpoint(boolean await) { return work.checkpoint(await); }
				@Override public int threadPriority() { return work.threadPriority(); }
				@Override public boolean cancelled() { return work.cancelled(); }
				@Override public void progress(String phase, double fraction) {}
				@Override public void violation(String message) {
					LogManager.getLogger("ReTerraForged").warn("REALISTIC hydrology: {}", message);
				}
			}, sampleId, metrics);
		}
	}

	@FunctionalInterface
	interface Discovery<T> {
		T discover(Runnable checkpoint) throws FluvialPreparationRefusedException;
	}

	private final SharedCache topology;
	private final Request request;
	private final Thread coordinator = Thread.currentThread();
	private final @Nullable Trace trace;
	private @Nullable LandSamplers pool;
	private int slots;
	private int priority;

	private CanonicalSamplerScope(SharedCache topology, Request request) {
		this.topology = topology;
		this.request = request;
		this.trace = request.metrics() == null ? null : new Trace();
	}

	static <T> T run(SharedCache topology, Request request, Discovery<T> discovery) throws FluvialPreparationRefusedException {
		if (request.key().identity().terrain().seed() != topology.seed()) {
			throw new IllegalArgumentException("Sampler work belongs to another world");
		}
		var scope = new CanonicalSamplerScope(topology, request);
		T result;
		try {
			if (scope.trace != null) scope.trace.emit(DomainEvent.START, false);
			try {
				result = discovery.discover(scope::checkpoint);
			} finally {
				scope.detach();
			}
			LatticeSampler.checkCancelled(request.control()::cancelled);
		} catch (FluvialPreparationRefusedException | RuntimeException | Error failure) {
			if (scope.trace != null) scope.trace.emit(DomainEvent.FAILED, failure instanceof CancellationException);
			throw failure;
		}
		if (scope.trace != null) scope.trace.emit(DomainEvent.DRAINED, false);
		return result;
	}

	// Called only at outer discovery boundaries. A blocking checkpoint acknowledges
	// quiescence, so never call it while a sampler can still use the context.
	private void checkpoint() {
		var control = this.request.control();
		for (;;) {
			int allowance = Math.min(control.checkpoint(false), this.request.workerLimit());
			var state = state(allowance, control.threadPriority());
			if (allowance == 0) {
				detach();
				state(0, state.threadPriority()).requireAwait(Thread.currentThread() == this.coordinator);
				control.check();
				continue;
			}
			int wanted = state.key().islandCount() == 1 ? Math.min(allowance - 1, HydrologyWorkers.capacity()) : 0;
			if (this.pool != null) {
				if (wanted == this.slots && state.threadPriority() == this.priority) return;
				detach();
				// The grant can change while the old group's callbacks drain.
				continue;
			}
			if (wanted == 0) return;
			String name = state.key().preflight() ? "RTF-Fluvial-Preflight" : "RTF-Fluvial-Domain";
			this.pool = new LandSamplers(wanted, state.threadPriority(), name, this.trace == null ? null : this.trace.counters,
				this::granted);
			this.slots = wanted;
			this.priority = state.threadPriority();
			// Start the next coarse frontier before its first connection asks for an exact sample.
			this.topology.samplingPool(this.pool, this.topology.landBits().heights() == null ? 0 : 1);
			if (this.trace != null) this.trace.attached(wanted);
			return;
		}
	}

	/** Pool workers beside the coordinator under the current allowance. A flood asks between tiles, long before the next outer boundary. */
	private int granted() {
		return Math.min(this.request.control().checkpoint(false), this.request.workerLimit()) - 1;
	}

	private WorkState state(int allowance, int priority) {
		return new WorkState(this.request.key(), allowance, priority, this.pool != null, this.slots == 0);
	}

	private void detach() {
		if (this.pool == null) return;
		long start = this.trace == null ? 0 : System.nanoTime();
		this.topology.samplingPool(null, 0);
		LandSamplers retiring = this.pool;
		this.pool = null;
		retiring.close();
		this.slots = 0;
		state(0, this.priority).requireRelease(this.request.key());
		if (this.trace != null) {
			this.trace.drains++;
			this.trace.drainNanos += System.nanoTime() - start;
		}
	}

	/** One pair per discovery. The terminal event includes every group generation
	 * and the last drain. No timing, counter, or sample allocation on the untraced path. */
	private final class Trace {
		private final LandSamplers.Counters counters = new LandSamplers.Counters();
		private final long startGeo = topology.geodesicStats().samples();
		private final long startGrid = topology.gridTerrainSamples();
		private final long startThread = threadCpu();
		private final long startProcess = processCpu();
		private final long startWall = System.nanoTime();
		private long generation, drains, drainNanos;
		private int peakSlots;

		void attached(int actual) {
			this.generation++;
			this.peakSlots = Math.max(actual, this.peakSlots);
		}

		void emit(DomainEvent event, boolean cancelled) {
			boolean start = event == DomainEvent.START;
			var timing = new Timing(coordinator.threadId(), Thread.currentThread().threadId(),
				start ? 0 : System.nanoTime() - this.startWall,
				start ? -1 : elapsed(this.startProcess, processCpu()),
				start ? -1 : elapsed(this.startThread, threadCpu()), -1);
			var sample = new WorkSample(request.key(), request.sampleId(), this.generation, "DOMAIN",
				request.key().preflight() ? "estimate" : "runCanonical", 0, timing, cancelled, null);
			request.metrics().accept(new DomainCost(sample, event, this.peakSlots,
				this.counters.rejected(), this.counters.rejectedNanos(), this.counters.discarded(), this.counters.discardedNanos(),
				this.drains, this.drainNanos, topology.geodesicStats().samples() - this.startGeo,
				topology.gridTerrainSamples() - this.startGrid));
		}

		private static long threadCpu() {
			var threads = ManagementFactory.getThreadMXBean();
			return threads.isCurrentThreadCpuTimeSupported() ? threads.getCurrentThreadCpuTime() : -1;
		}

		private static long processCpu() {
			return ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os
				? os.getProcessCpuTime() : -1;
		}

		private static long elapsed(long start, long end) {
			return start < 0 || end < start ? -1 : end - start;
		}
	}
}
