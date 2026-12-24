package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;

/** FAST traversals borrow private pages. The published downstream-first stack
 * is a permanent routing column and remains valid after the pages return. */
final class StackWorkspace implements FlowRouting.Lease, AutoCloseable {
	private FastRealistic.StackOwner owner;
	private final FlowRouting flow;
	private final long fixed;
	private long columns, stack, pending;
	private boolean flooded;

	StackWorkspace(HydrologyInput input, ErosionState state) {
		this.owner = input.control instanceof FastRealistic.StackOwner account ? account : null;
		this.flow = new FlowRouting(state.lattice, this.owner == null ? FlowRouting.Lease.NONE : this);
		this.fixed = this.owner == null ? 0 : Math.addExact(this.flow.bytes(), fixedColumns(input, state));
		this.columns = this.fixed;
	}

	FlowRouting flow() { return this.flow; }

	private static long array(long count, int width) {
		long payload = Math.multiplyExact(count, width);
		return Math.addExact(32L, Math.addExact(payload, 15L) & ~15L);
	}

	private static long fixedColumns(HydrologyInput input, ErosionState state) {
		int n = state.lattice.size;
		long word = array(n, 4);
		long flag = array(n, 1);
		// The state borrows baseElevation, erodibility and rain. Controls and
		// sampled weights have a climate grant. The masked runoff copy is local.
		long inputBytes = word + flag;
		if (input.nodeKind != input.owned) inputBytes += flag;
		if (input.erodibility != input.baseElevation) inputBytes += word;
		if (input.rain != input.erodibility && input.rain != input.baseElevation) inputBytes += word;
		if (state.runoff != input.rain) inputBytes += word;
		// Boundary kind/cut/divide, packed rock, state flags, elevation, both
		// slopes, lake IDs and last drop. The BFS queue and active mask are gone.
		long stateBytes = 5 * flag + 5 * word;
		if (state.minElevation != null) stateBytes += word;
		long lattice = array(8, 4) + 2 * array(8, 8);
		return Math.addExact(inputBytes + stateBytes, lattice);
	}

	private long lakeColumns(ErosionState state) {
		long arrays = array(state.lakeLevel.length, 4) + array(state.lakeOutlet.length, 4);
		if (state.lakeBedFill != null) arrays += array(state.lakeBedFill.size(), 4);
		return Math.addExact(this.fixed, arrays);
	}

	private static long basinColumns(int lakes, int members) {
		return array(lakes, 4) + array(lakes + 1L, 4) + array(members, 4);
	}

	private void transition(long columns) {
		if (this.stack != 0 && columns != this.columns) this.owner.fastStackBytes(Math.addExact(columns, this.stack));
		this.columns = columns;
	}

	void initial(ErosionState state, LakeRouting.Basins basins) {
		if (this.owner == null) return;
		long initial = basins == LakeRouting.Basins.EMPTY ? 0 : basinColumns(basins.spills().length, basins.nodes().length);
		transition(lakeColumns(state) + initial);
	}

	void beforeIncision(ErosionState state, LakeRouting.Basins basins) {
		if (this.owner == null) return;
		int chunks = this.flow.chunkCount;
		long incision = 2 * array(chunks, 8) + array(chunks, 4);
		transition(lakeColumns(state) + Math.max(incision, basinColumns(state.lakeCount, basins.nodes().length)
			+ array(state.lakeCount, 8) + curves(basins.nodes().length, chunks)));
	}

	void beforeUpdate(ErosionState state, int members) {
		if (this.owner == null) return;
		// Each new component consumes a wet cell. The two lake directories
		// double one column at a time, leaving at most one old column live.
		long limit = state.lakeCount + (long) members;
		long capacity = state.lakeLevel.length;
		while (capacity < limit) capacity = Math.max(8L, Math.multiplyExact(2L, capacity));
		long directories = 2 * array(capacity, 4) + array(capacity / 2, 4);
		long update = 2 * array(state.lakeCount, 1) + array(members, 4);
		// Region, rim and heap grow serially. The arm lists partition the
		// reached nodes, with at most one array and one list slot per cell.
		long old = array(Math.max(4096, state.lattice.size), 4);
		long arms = array(members, 4) + members * array(1, 4) + 2 * array(Math.max(10L, 2L * members), 8);
		transition(this.fixed + evolutionColumns(state.lattice.size, true) + directories + update + Math.max(old, arms));
	}

	void rebuilding(ErosionState state, boolean changed) {
		if (this.owner == null) return;
		this.flooded |= changed;
		// LakeRouting builds the member list internally. It visits each active
		// lake member once. The previous basins and pools have been dropped.
		long nearLake = array(2L * Math.ceilDiv(state.lattice.size, Long.SIZE), 8);
		transition(lakeColumns(state) + basinColumns(state.lakeCount, state.activeCount)
			+ evolutionColumns(state.lattice.size, this.flooded) + nearLake);
	}

	private static long evolutionColumns(int n, boolean flooded) {
		// LakeEvolution retains fill/parent/mark. Region and rim double, pit
		// and component grow to the region size. Flood marks each node once.
		long base = 2 * array(n, 4) + array(n, 1);
		long expanded = flooded ? 2L * Integer.highestOneBit(n - 1) : 0L;
		long region = Math.max(1024L, expanded);
		long heap = Math.max(4096L, expanded);
		long exact = flooded ? Math.max(1024, n) : 1024;
		long shape = flooded ? 3 * array(n, 4) : 0;
		return base + 2 * array(region, 4) + 2 * array(exact, 4) + 2 * array(heap, 4) + shape;
	}

	// Each chunk can fit a coverage curve for one member range at a time.
	// Those disjoint ranges contain at most the complete basin membership.
	private static long curves(int members, int chunks) {
		return 12L * members + Math.min(members, chunks) * (2 * 48L + 8);
	}

	void beforeSpill(ErosionState state, LakeRouting.Basins basins) {
		if (this.owner == null) return;
		int members = basins.nodes().length;
		long pools = 2 * array(state.lakeCount, 8) + curves(members, this.flow.chunkCount);
		transition(lakeColumns(state) + evolutionColumns(state.lattice.size, this.flooded)
			+ basinColumns(state.lakeCount, members) + pools + array(13, 4) + array(13, 8));
	}

	void beforeDeposit(ErosionState state, LakeRouting.Basins basins, boolean sediment) {
		if (this.owner == null || this.stack == 0) return;
		int members = basins.nodes().length;
		if (members == 0) {
			finishTraversal();
			return;
		}
		if (!sediment) return;
		int n = state.lattice.size;
		int chunks = this.flow.chunkCount;
		// Chunk order lists grow up to their own stack length. Across workers,
		// even the old and new lists together have at most twice that payload.
		long orders = array(chunks, 8) + array(chunks, 4) + 2L * (4L * this.flow.stackSize + 48L * chunks);
		long delivery = array(n, 4) + array(Math.ceilDiv(n, Long.SIZE), 8);
		long delta = 2 * array(n, 4) + 3 * array(members + 1L, 4) + array(members + 1L, 8)
			+ array(members, 4) + 2 * array(state.lakeCount, 4) + array(state.lakeCount, 8);
		transition(lakeColumns(state) + basinColumns(state.lakeCount, members)
			+ orders + array(n, 4) + Math.max(delivery, delta));
	}

	void settling(ErosionState state, LakeRouting.Basins basins, LakeWaterBalance.Baseline baseline) {
		if (this.owner == null || basins.nodes().length == 0) return;
		// A closed lake can cause a final traversal inside LakeWaterBalance.
		// Its retreat queue and pool directory survive the stack rebuild.
		int lakes = basins.spills().length;
		int members = basins.nodes().length;
		long scratch = Math.max(array(members, 4), array(lakes, 8) + curves(members, this.flow.chunkCount));
		long live = lakeColumns(state) + basinColumns(lakes, members) + scratch + array(lakes, 8);
		if (baseline != null) {
			// finish() has released affected and donorSums. There are at most
			// FlowRouting.CHUNKS order arrays, independent of lattice area.
			live += array(baseline.ordered.length, 8) + array(baseline.counts.length, 4);
			for (int[] order : baseline.ordered) if (order != null) live += array(order.length, 4);
		}
		transition(live);
	}

	@Override public void reserveRequired(long bytes) {
		if (this.owner == null) return;
		if (this.pending != 0) throw new IllegalStateException("FAST stack reservation still pending");
		this.owner.fastStackBytes(Math.addExact(this.columns, Math.addExact(this.stack, bytes)));
		this.pending = bytes;
	}

	@Override public void allocated(long bytes) {
		if (this.owner == null) return;
		if (this.pending != bytes) throw new IllegalStateException("Unreserved FAST stack allocation");
		this.stack = Math.addExact(this.stack, bytes);
		this.pending = 0;
	}

	@Override public void cancelReservation(long bytes) {
		if (this.owner == null) return;
		if (this.pending != bytes) throw new IllegalStateException("Unknown FAST stack reservation");
		this.pending = 0;
		publishRemaining();
	}

	@Override public void retire(long bytes) {
		if (this.owner == null) return;
		if (bytes > this.stack) throw new IllegalStateException("Unknown FAST stack allocation");
		this.stack -= bytes;
		publishRemaining();
	}

	private void publishRemaining() {
		this.owner.fastStackBytes(this.stack == 0 ? 0L : Math.addExact(this.columns, this.stack));
	}

	void finishTraversal() {
		if (this.stack != 0) this.flow.releaseStackScratch();
	}

	@Override public void close() {
		finishTraversal();
		// Retained preview routing must not hold the preparation owner.
		this.owner = null;
	}
}
