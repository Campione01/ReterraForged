package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Allocation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Exercise the native graph callback without allocating the lattice or its projected workspace. */
public final class GraphAdmissionFixture implements AutoCloseable {
	public static final long PROJECTION = 837_183_917L;
	static final long AFTER = 2_555_170_836L; // projection plus ceil(8 GiB / 5)
	static final long EDITOR_AFTER = 1_696_177_377L; // projection plus ceil(8 GiB / 10)
	static final long HELD = 2L << 20;
	static final long GRAPH = PROJECTION - (32L << 20) + HELD;
	public final AtomicLong clock = new AtomicLong();
	final AtomicLong free = new AtomicLong(AFTER);
	long afterCollection = AFTER;
	long budget;
	public final AdmissionCollector collector = new AdmissionCollector(boundedClock(clock, 256), () -> free.set(afterCollection));
	public final HeapReservations reservations;
	private final LandmassPreparation.HeapAllowance heap;

	// The wait itself must fail even if it stops invoking the callback that advances test time.
	static LongSupplier boundedClock(AtomicLong clock, int maxReads) {
		var reads = new AtomicLong();
		return () -> {
			if (reads.incrementAndGet() > maxReads) throw new AssertionError("Collection clock did not advance past " + clock.get());
			return clock.get();
		};
	}

	public GraphAdmissionFixture() {
		this(AFTER);
	}

	GraphAdmissionFixture(long budget) {
		this(budget, Origin.OTHER);
	}

	GraphAdmissionFixture(long budget, Origin origin) {
		this(budget, origin, null);
	}

	GraphAdmissionFixture(long budget, Origin origin, PreparationLattice lattice) {
		this(budget, origin, lattice, null);
	}

	GraphAdmissionFixture(long budget, Origin origin, PreparationLattice lattice, Consumer<GraphAdmissionFixture> reclaim) {
		reservations = new HeapReservations(collector, clock::get, 8L << 30, free::get, reclaim == null ? null : nanos -> {
			clock.addAndGet(nanos);
			reclaim.accept(this);
		});
		this.budget = budget;
		if (budget > AFTER) free.set(afterCollection = budget);
		if (origin == Origin.EDITOR) this.afterCollection = EDITOR_AFTER;
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), 42L,
			() -> Math.min(this.budget, free.get()), () -> { throw new AssertionError("unexpected sampling"); }, collector, origin);
		var plan = (LandmassPreparation.Plan) preparation.plan(LandmassPreparationTest.descriptor(preset),
			new LandmassPreparation.Budget(500_000));
		collector.reread(free::get, PROJECTION);
		heap = preparation.new HeapAllowance(plan, reservations);
		if (lattice != null) {
			var owner = new LandmassOwnership(plan.descriptor(), (x, z, sample) -> {
				throw new AssertionError("unexpected ownership read");
			}, () -> false);
			heap.sampled(lattice, owner);
		}
		heap.adaptive(HELD);
		free.decrementAndGet();
	}

	NativeAdaptivePreparation.GraphBudget staged(PreparationLattice lattice) throws FluvialPreparationRefusedException {
		return heap.graphAdmission(lattice, () -> false);
	}

	private NativeAdaptivePreparation.GraphBudget graph(boolean wide, BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		var lattice = new PreparationLattice(0, 0, wide ? 16 : 8, 3205, 2629, true);
		return heap.graphAdmission(lattice, cancelled);
	}

	void admit(boolean wide, BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		graph(wide, cancelled).admit(GRAPH, HELD, 0, Allocation.RESUME, 0, Long.MAX_VALUE);
	}

	void allocate(Allocation allocation, BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		graph(false, cancelled).admit(GRAPH, HELD, 0, allocation, 0, Long.MAX_VALUE);
	}

	void resumeWithDeferredScratch(long deferred) throws FluvialPreparationRefusedException {
		graph(false, () -> false).admit(GRAPH, HELD, 0, Allocation.RESUME, deferred, Long.MAX_VALUE);
	}

	PublicationMemory publication() { return heap; }

	public java.util.function.LongConsumer rillGrants(int nodes) { return heap.rillGrants(nodes); }

	FluvialPreparationProgress.MemoryDecision bind(FullModeWorkspace.Bound cost) throws FluvialPreparationRefusedException {
		return bind(cost, false);
	}

	FluvialPreparationProgress.MemoryDecision bind(FullModeWorkspace.Bound cost, boolean wide) throws FluvialPreparationRefusedException {
		var result = new java.util.concurrent.atomic.AtomicReference<FluvialPreparationProgress.MemoryDecision>();
		heap.graphReady(cost, result::set);
		graph(wide, () -> false).admit(cost.first(), cost.held(), 0, Allocation.RESUME, 0, Long.MAX_VALUE);
		return result.get();
	}

	private static final PreparationLattice IDLE_LATTICE = new PreparationLattice(0, 0, 8, 1024, 1024, true);

	public static GraphAdmissionFixture idleEpoch() {
		return new GraphAdmissionFixture(AFTER, Origin.OTHER, IDLE_LATTICE);
	}

	public void admitIdleEpoch(int availableMiB, boolean validation) throws FluvialPreparationRefusedException {
		free.set(1_717_986_919L + ((long) availableMiB << 20));
		// 1,048,576 nodes and 1,024 ports: 28 MiB + 640 KiB masks + 384 KiB port storage.
		staged(IDLE_LATTICE).admit(336L << 20, 16L << 20, 100L << 20, Allocation.RESUME,
			24L << 20, validation ? 29L << 20 : Long.MAX_VALUE);
	}

	static PreparationLattice materialFrame(boolean wide) {
		return new PreparationLattice(0, 0, wide ? 16 : 8, 3073, 3073, true);
	}

	private static final PreparationLattice MATERIAL = materialFrame(false);
	public static GraphAdmissionFixture materialEpoch() { return materialEpoch(false); }

	public void liveWorkspace(int[] exits) { heap.liveWorkspace(exits); }
	public void liveIndex(int[] tail, Object... columns) { heap.liveIndex(tail, columns); }
	public void allocateExits(int[] exits) { free.addAndGet(-4L * exits.length); }

	static final long HEADROOM = 1_717_986_919L;
	static final long PUBLICATION_MATERIAL = 24L * MATERIAL.nodes();

	public void beforePublication() throws FluvialPreparationRefusedException {
		free.set(HEADROOM + 2_875_793_676L);
		staged(MATERIAL).admit(336L << 20, 16L << 20, 28L * MATERIAL.nodes(), Allocation.RESUME,
			24L << 20, Long.MAX_VALUE);
	}

	public void switchPublication(boolean enter, BooleanSupplier cancelled) {
		clock.addAndGet(AdmissionCollector.INTERVAL_NANOS);
		afterCollection = HEADROOM + (enter ? 2_904_129_808L : 2_904_129_808L + PUBLICATION_MATERIAL) + (32L << 20);
		heap.handoff(enter ? PUBLICATION_MATERIAL : 0, cancelled);
	}

	public static GraphAdmissionFixture materialEpoch(boolean wide) {
		return new GraphAdmissionFixture(8L << 30, Origin.OTHER, materialFrame(wide));
	}

	public void admitMaterial(boolean wide) throws FluvialPreparationRefusedException {
		var frame = materialFrame(wide);
		long n = frame.nodes();
		long increment = wide ? Long.MAX_VALUE : 28 * n + 40 * Math.ceilDiv(n, 64) + 384 * 12;
		long pending = wide ? 296L * n + (320L << 20) : ((336L - 16 - 24) << 20) + increment;
		free.set(1_717_986_919L + pending + (34L << 20));
		staged(frame).admit(336L << 20, 16L << 20, 100 * n, Allocation.RESUME, wide ? 0L : 24L << 20, increment);
	}

	public void chargeExits() {
		free.addAndGet(-4L * MATERIAL.nodes());
	}

	public BooleanSupplier retainedColumns() {
		return reservations.snapshot()::hasLiveWorkspace;
	}

	public void corridorWindow(long grant, long tail, long available) throws FluvialPreparationRefusedException {
		free.set(HEADROOM + (329L << 20) + available);
		staged(IDLE_LATTICE).admit((336L << 20) + grant, 16L << 20, 100L << 20, Allocation.RESUME,
			24L << 20, 1L << 20, new raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.IndexCost(grant, tail));
	}

	public void pendingWithoutRetiredIndex() {
		free.set(HEADROOM + (297L << 20) + 1);
	}

	public SolveControl materialControl(PreparationWork work) {
		var control = new SolveControlAdapter(work::cancelled, (stage, progress) -> {}).controlled(work);
		control.workspace = heap::liveWorkspace;
		control.indexWorkspace = heap::liveIndex;
		return control;
	}

	boolean publicationFits() {
		boolean accepted = heap.reserve(1L << 20);
		heap.release();
		return accepted;
	}

	public void admitWideUnderPressure(BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		var graph = graph(true, cancelled);
		free.set(AFTER - (16L << 20));
		// The first projection fits but its pending reservation closes the idle gate.
		graph.admit(PROJECTION - (8L << 20), 64L << 20, 0, Allocation.REQUIRED, 0, Long.MAX_VALUE);
		graph.admit(PROJECTION + (32L << 20), 64L << 20, 0, Allocation.RESUME, 0, Long.MAX_VALUE);
	}

	@Override public void close() { heap.close(); }
}
