package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import java.util.function.LongConsumer;

import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeFillReturn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;

/** FAST traversals borrow private pages. The published downstream-first stack
 * is a permanent routing column and remains valid after the pages return. */
final class StackWorkspace implements FlowRouting.Lease, AutoCloseable {
	/** At valley width 1, where the rings of large islands take 4. */
	private static final long RINGS_BYTES_PER_LAND_NODE = 8;
	/** Map object and references, separate from the two primitive arrays. */
	static final long RETREAT_MAP_BYTES = 128;

	private FastRealistic.StackOwner owner;
	private final Sizes sizes;
	private final FlowRouting flow;
	private final long fixed;
	private final boolean sharing;
	private long columns, stack, pending, planing, retreat;
	private ErosionState retreatState;
	/** Lake nodes before the update at hand, and the most that an update has flooded again. Its lists keep their size. */
	private int members, flooded;

	StackWorkspace(HydrologyInput input, ErosionState state) {
		this.owner = input.control instanceof FastRealistic.StackOwner account ? account : null;
		this.sharing = RiverPieces.TYPES.on();
		this.sizes = new Sizes(ErosionSolver.regions(input.control));
		this.flow = new FlowRouting(state.lattice, this.owner == null ? FlowRouting.Lease.NONE : this);
		this.fixed = this.owner == null ? 0 : this.sizes.fixed(input, state);
		this.columns = this.fixed;
	}

	FlowRouting flow() { return this.flow; }

	private long lakeColumns(ErosionState state) { return Math.addExact(this.fixed, this.sizes.lakes(state)); }

	private void publish(long columns, long scratch, long retained) {
		long borrowed = Math.addExact(scratch, retained);
		this.owner.fastStackBytes(borrowed == 0 ? 0L : Math.addExact(columns, borrowed));
	}

	private void transition(long columns) {
		if ((this.stack != 0 || this.retreat != 0) && columns != this.columns) publish(columns, this.stack, this.retreat);
		this.columns = columns;
	}

	void initial(ErosionState state, LakeRouting.Basins basins) {
		if (this.owner == null) return;
		long initial = basins == LakeRouting.Basins.EMPTY ? 0 : this.sizes.basins(basins.spills().length, basins.nodes().length);
		transition(lakeColumns(state) + initial);
	}

	void beforeIncision(ErosionState state, LakeRouting.Basins basins) {
		if (this.owner == null) return;
		int chunks = this.flow.chunkCount;
		long incision = 2 * this.sizes.longs(chunks) + this.sizes.words(chunks);
		transition(lakeColumns(state) + Math.max(incision, this.sizes.basins(state.lakeCount, basins.nodes().length)
			+ this.sizes.longs(state.lakeCount) + Sizes.curves(basins.nodes().length, chunks)));
	}

	void beforeUpdate(ErosionState state, int members) {
		if (this.owner == null) return;
		this.members = members;
		transition(this.fixed + this.sizes.evolution(state.lattice.size, Math.max(this.flooded, members))
			+ this.sizes.update(state.lattice.size, state.lakeCount, state.lakeLevel.length, members));
	}

	void rebuilding(ErosionState state, boolean changed) {
		if (this.owner == null) return;
		if (changed) this.flooded = Math.max(this.flooded, this.members);
		// LakeRouting builds the member list internally. It visits each
		// lake member once, and an update adds none. The previous basins and pools have been dropped.
		transition(lakeColumns(state) + this.sizes.basins(state.lakeCount, this.members)
			+ this.sizes.evolution(state.lattice.size, this.flooded) + this.sizes.shores(state.lattice.size));
	}

	/** Only one cut search lives at a time. Verification then keeps all original joins, even while trying one shore. */
	LakeFillReturn.QuickWorkspace shores(ErosionState state, LakeRouting.Basins before) {
		if (this.owner == null) return (original, isolating) -> {};
		int lakes = state.lakeCount, members = before.nodes().length;
		long held = this.sizes.evolution(state.lattice.size, this.flooded) + this.sizes.basins(lakes, members);
		return new LakeFillReturn.QuickWorkspace() {
			@Override public void search(int joins, int wet, int capacity) {
				transition(lakeColumns(state) + held + sizes.search(lakes, joins, wet, capacity));
			}

			@Override public void reserve(int original, boolean isolating) {
				transition(lakeColumns(state) + held + sizes.regained(state.lattice.size, lakes, members, original, isolating));
			}
		};
	}

	void beforeSpill(ErosionState state, LakeRouting.Basins basins) {
		if (this.owner == null) return;
		int members = basins.nodes().length;
		transition(lakeColumns(state) + this.sizes.evolution(state.lattice.size, this.flooded)
			+ this.sizes.basins(state.lakeCount, members) + this.sizes.pools(state.lakeCount, members, this.flow.chunkCount));
	}

	void beforeDeposit(ErosionState state, LakeRouting.Basins basins, boolean sediment) {
		if (this.owner == null || this.stack == 0) return;
		int members = basins.nodes().length;
		if (members == 0) {
			finishTraversal();
			return;
		}
		if (!sediment) return;
		transition(lakeColumns(state) + this.sizes.basins(state.lakeCount, members)
			+ this.sizes.deposit(state.lattice.size, this.flow.stackSize, this.flow.chunkCount, state.lakeCount, members));
	}

	void settling(ErosionState state, LakeRouting.Basins basins, LakeWaterBalance.Baseline baseline) {
		if (this.owner == null || basins.nodes().length == 0) return;
		// A closed lake can cause a final traversal inside LakeWaterBalance.
		// Its retreat queue and pool directory survive the stack rebuild.
		int lakes = basins.spills().length;
		int members = basins.nodes().length;
		long live = lakeColumns(state) + this.sizes.basins(lakes, members) + this.sizes.settling(lakes, members, this.flow.chunkCount);
		if (state.lakeBedFill != null && RiverPieces.LAKES.on()) live += this.sizes.fanColumns(members);
		// The flood's parent survives as the next node list. The float and mark reuse fixed slope and rock.
		if (this.sharing) live += this.sizes.words(state.lattice.size);
		if (baseline != null) {
			// finish() has released affected and donorSums. There are at most
			// FlowRouting.CHUNKS order arrays, independent of lattice area.
			live += this.sizes.longs(baseline.ordered.length) + this.sizes.words(baseline.counts.length);
			for (int[] order : baseline.ordered) if (order != null) live += this.sizes.words(order.length);
		}
		transition(live);
	}

	/** Discharge survives the traversal pages, planing and any fan reroute. */
	Int2FloatOpenHashMap retreat(ErosionState state) {
		this.retreatState = state;
		if (this.owner == null) return new Int2FloatOpenHashMap();
		resizeRetreat(RETREAT_MAP_BYTES + this.sizes.discharge(Retreat.INITIAL_SLOTS));
		return new Retreat(this);
	}

	private void resizeRetreat(long bytes) {
		publish(this.columns, Math.addExact(this.stack, this.planing), bytes);
		this.retreat = bytes;
	}

	void releaseRetreat() {
		if (this.retreatState == null) return;
		this.retreatState.retreatedDischarge = null;
		this.retreatState = null;
		if (this.retreat != 0) resizeRetreat(0);
	}

	private static final class Retreat extends Int2FloatOpenHashMap {
		private static final long serialVersionUID = 1L;
		private static final int INITIAL_SLOTS = HashCommon.arraySize(Hash.DEFAULT_INITIAL_SIZE, Hash.DEFAULT_LOAD_FACTOR);
		private final transient StackWorkspace workspace;

		Retreat(StackWorkspace workspace) {
			super(Hash.DEFAULT_INITIAL_SIZE, Hash.DEFAULT_LOAD_FACTOR);
			this.workspace = workspace;
		}

		@Override protected void rehash(int capacity) {
			// The old keys and values remain live until both replacements are installed.
			this.workspace.resizeRetreat(Math.addExact(this.workspace.retreat, this.workspace.sizes.discharge(capacity)));
			try {
				super.rehash(capacity);
			} finally {
				this.workspace.resizeRetreat(RETREAT_MAP_BYTES + this.workspace.sizes.discharge(this.n));
			}
		}
	}

	/** Once the pages of the traversals have gone. */
	void beforePlaning(ErosionState state, LakeRouting.Basins basins) {
		if (this.owner == null) return;
		this.columns = lakeColumns(state) + this.sizes.basins(state.lakeCount, basins.nodes().length);
		long scratch = this.sizes.planing(state.lattice.size);
		if (this.sharing) scratch -= this.sizes.words(state.lattice.size) + this.sizes.flags(state.lattice.size);
		planing(scratch);
	}

	/** What the lists of the pass take, or give back with a minus sign. Its workers ask for it. */
	synchronized void planing(long bytes) {
		if (this.owner == null) return;
		long next = Math.addExact(this.planing, bytes);
		publish(this.columns, next, this.retreat);
		this.planing = next;
	}

	void planed() { planing(-this.planing); }

	@Override public void reserveRequired(long bytes) {
		if (this.owner == null) return;
		if (this.pending != 0) throw new IllegalStateException("FAST stack reservation still pending");
		publish(this.columns, Math.addExact(this.stack, bytes), this.retreat);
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
		publish(this.columns, this.stack, this.retreat);
	}

	void finishTraversal() {
		if (this.stack != 0) this.flow.releaseStackScratch();
	}

	@Override public void close() {
		finishTraversal();
		if (this.planing != 0) planed();
		releaseRetreat();
		// Retained preview routing must not hold the preparation owner.
		this.owner = null;
	}

	/**
	 * The account for {@link ChannelNetwork#drawCourses}, after the traversals: what the courses need comes on top of the columns, the
	 * surface and the network, and with 0 bytes the borrowing ends. A landmass without a river borrows nothing.
	 */
	static LongConsumer courses(HydrologyInput input, ErosionState state, ChannelNetwork network) {
		if (!(input.control instanceof FastRealistic.StackOwner owner)) return bytes -> {};
		var sizes = new Sizes(ErosionSolver.regions(input.control));
		long columns = sizes.fixed(input, state) + sizes.lakes(state) + sizes.words(state.lattice.size) + sizes.flags(state.lattice.size);
		// The start mask is made after the traversals and survives while the courses borrow above the coarse grant.
		columns += FastPreparation.startBytes(state.lattice.size, sizes.regions());
		for (var stream : network.streams) {
			columns += sizes.words(stream.nodes.length);
			for (double[] row : ChannelNetwork.profile(stream)) columns += sizes.longs(row.length);
		}
		long held = columns;
		return new LongConsumer() {
			private long borrowed;

			@Override public void accept(long bytes) {
				if (bytes == this.borrowed) return;
				owner.fastStackBytes(bytes == 0 ? 0L : Math.addExact(held, bytes));
				this.borrowed = bytes;
			}
		};
	}

	/**
	 * The most that the owner is asked for on a lattice of {@code n} nodes.
	 *
	 * @param land nodes that a traversal reaches
	 * @param lakeNodes nodes in lakes, as many of which are counted as there can be: each is a lake of its own
	 * @param valleyWidth the player's setting, 1 for the usual width
	 */
	static long most(int n, int land, int lakeNodes, double valleyWidth, HeapRegions regions) {
		var sizes = new Sizes(regions);
		int chunks = FlowRouting.CHUNKS;
		// Three columns of the input, the runoff and the floors of the lakes. Both input masks.
		long fixed = sizes.fixed(n, 5, 2);
		long lakes = 2 * sizes.words(Sizes.doubled(8, lakeNodes)) + sizes.basins(lakeNodes, lakeNodes);
		long evolution = sizes.evolution(n, lakeNodes);
		long shores = sizes.regained(n, lakeNodes, 0, lakeNodes, true);
		if (lakeNodes > 0) shores = Math.max(shores, sizes.search(lakeNodes, lakeNodes, lakeNodes,
			Sizes.doubled(LakeFillReturn.QuickWorkspace.FIRST_CUT, lakeNodes)));
		long rebuilding = lakes + evolution + Math.max(shores, sizes.pools(lakeNodes, lakeNodes, chunks));
		long deposit = lakes + sizes.deposit(n, land, chunks, lakeNodes, lakeNodes);
		long traversal = Math.max(evolution + sizes.update(n, lakeNodes, 0, lakeNodes), Math.max(rebuilding, deposit));
		long planing = lakes + sizes.planing(n) + rings(land, valleyWidth);
		long settling = lakes + sizes.settling(lakeNodes, lakeNodes, chunks) + sizes.words(n) + sizes.orders(land, chunks);
		if (lakeNodes > 0 && RiverPieces.LAKES.on()) {
			settling += sizes.fanColumns(lakeNodes);
			traversal = Math.max(traversal, settling);
		}
		if (lakeNodes > 0 && land > 0 && RiverPieces.STARTS.on()) {
			// Each donor is zeroed on its first visit. Only the last resize can hold two tables of this size.
			int slots = Retreat.INITIAL_SLOTS;
			while (slots < (1 << 30) && land > HashCommon.maxFill(slots, Hash.DEFAULT_LOAD_FACTOR)) slots *= 2;
			long retained = RETREAT_MAP_BYTES + sizes.discharge(slots);
			long overlap = slots == Retreat.INITIAL_SLOTS ? 0 : sizes.discharge(slots / 2);
			traversal = Math.max(traversal, settling + retained + overlap);
			planing += retained;
		}
		return fixed + Math.max(traversal + FlowRouting.stackGrowthBytes(n, land), planing);
	}

	/** Forecast of the lists of a planing pass. A ring grows with the square of its radius, but its margin beyond the floor never narrows. */
	static long rings(int land, double valleyWidth) {
		return (long) Math.ceil(RINGS_BYTES_PER_LAND_NODE * Math.max(1.0, valleyWidth * valleyWidth) * land);
	}

	/** Heap bytes of what the steps hold, with what the regions leave empty behind their arrays. */
	private record Sizes(HeapRegions regions) {
		long flags(long count) { return this.regions.array(count); }
		long words(long count) { return this.regions.array(Math.multiplyExact(count, 4L)); }
		long longs(long count) { return this.regions.array(Math.multiplyExact(count, 8L)); }

		/** Slots of a list that starts with {@code first} and doubles when it is full. */
		static long doubled(long first, long entries) {
			long slots = first;
			while (slots < entries) slots = Math.multiplyExact(2L, slots);
			return slots;
		}

		/** The lattice, the routing and the state, with so many further columns. */
		long fixed(int n, int words, int flags) {
			// Boundary kind/cut/divide, packed rock, state flags, elevation, base
			// slope, lake IDs and last drop. The BFS queue and active mask are gone.
			return FlowRouting.columnBytes(n, this.regions) + (4 + words) * words(n) + (5 + flags) * flags(n) + words(8) + 2 * longs(8);
		}

		long fixed(HydrologyInput input, ErosionState state) {
			// The state borrows baseElevation, erodibility and rain. Controls and
			// sampled weights have a climate grant. The masked runoff copy is local.
			int words = 1, flags = 1;
			if (input.nodeKind != input.owned) flags++;
			if (input.erodibility != input.baseElevation) words++;
			if (input.rain != input.erodibility && input.rain != input.baseElevation) words++;
			if (state.runoff != input.rain) words++;
			if (state.minElevation != null) words++;
			return fixed(state.lattice.size, words, flags);
		}

		/** Level and outlet of every lake, and the sediment on their beds. */
		long lakes(ErosionState state) {
			long arrays = words(state.lakeLevel.length) + words(state.lakeOutlet.length);
			return state.lakeBedFill == null ? arrays : arrays + words(state.lakeBedFill.size());
		}

		long basins(int lakes, int members) { return words(lakes) + words(lakes + 1L) + words(members); }

		// Both primitive arrays have an extra slot for the zero key.
		long discharge(int slots) { return 2 * words(slots + 1L); }

		long settling(int lakes, int members, int chunks) {
			return longs(lakes) + Math.max(words(members), longs(lakes) + curves(members, chunks));
		}

		// The same lake-sized columns and queue pass from deposition to the final bed.
		private long fanColumns(int members) {
			return 3 * words(members + 1L) + longs(members + 1L) + words(members);
		}

		/** Entries of the flood's queue: lake nodes and the dry ones around them, each at most once. */
		private static long queued(int n, int nodes) { return Math.min(n, 9L * nodes); }

		/** @param nodes lake nodes that an update has flooded again at most */
		long evolution(int n, int nodes) {
			// LakeEvolution retains fill/parent/mark. Region and rim double, pit
			// and component grow to the region size. Flood marks each node once.
			long columns = 2 * words(n) + flags(n);
			long lists = words(doubled(1024, nodes)) + words(doubled(1024, Math.min(n, 8L * nodes))) + 2 * words(Math.max(1024, nodes))
				+ 2 * words(doubled(4096, queued(n, nodes)));
			// The shape of a lake: a bit for each node of the lattice, a queue, and where each distance starts in it.
			long shape = nodes == 0 ? 0 : longs(Math.ceilDiv(n, Long.SIZE)) + words(doubled(256, nodes)) + words(doubled(64, nodes));
			return columns + lists + shape;
		}

		/** What an update has beside those. {@code directory} is the length of the two columns with an entry for each lake. */
		long update(int n, int lakes, int directory, int members) {
			// Each new component consumes a wet cell. The two lake directories
			// double one column at a time, leaving at most one old column live.
			long limit = lakes + (long) members;
			long capacity = directory;
			while (capacity < limit) capacity = Math.max(8L, Math.multiplyExact(2L, capacity));
			long directories = 2 * words(capacity) + words(capacity / 2);
			long update = 2 * flags(lakes) + words(members);
			// Region, rim and heap grow serially. The arm lists partition the
			// reached nodes, with at most one array and one list slot per cell.
			long old = words(Math.max(4096, queued(n, members)));
			long arms = words(members) + members * words(1) + 2 * longs(Math.max(10L, 2L * members));
			return directories + update + Math.max(old, arms);
		}

		/** The ground before a planing pass, the columns of the pass and its three first lists of knobs. Its rings report themselves. */
		long planing(int n) { return 4 * words(n) + flags(n) + 3 * words(1024); }

		/** The bits of the nodes beside a lake. */
		long shores(int n) { return longs(2L * Math.ceilDiv(n, Long.SIZE)); }

		/** Dry records and list, growth flags, original outlets, cut decisions and levels. */
		long joins(int lakes, int count) { return 50L * count + 2 * flags(lakes) + 2 * words(lakes); }

		long search(int lakes, int count, int wet, long capacity) {
			long live = joins(lakes, count) + words(lakes) + words(wet); // first and next shore
			if (capacity == 0) return live;
			// Powers of two at the default load factor give twice as many hash slots, plus the zero key.
			// Grow the set first, then nodes and parents, one array at a time.
			long current = words(2 * capacity + 1) + 2 * words(capacity);
			if (capacity > LakeFillReturn.QuickWorkspace.FIRST_CUT) {
				long half = words(capacity / 2);
				current = Math.max(current + half, words(2 * capacity + 1) + words(capacity + 1) + 2 * half);
			}
			return live + 256 + current;
		}

		/** All joins survive the routing scratch, new basin lists and the snapshot of this rebuild. */
		long regained(int n, int lakes, int members, int original, boolean isolating) {
			long live = shores(n) + basins(lakes, members + original) + joins(lakes, original) + words(lakes);
			// LakeFillReturn.Deferred holds references and grades, plus one outlet, level and flag per lake.
			return isolating ? live + 64 + longs(original) + words(original) + 2 * words(lakes) + flags(lakes) : live;
		}

		// Each chunk can fit a coverage curve for one member range at a time.
		// Those disjoint ranges contain at most the complete basin membership.
		static long curves(int members, int chunks) {
			return 12L * members + Math.min(members, chunks) * (2 * 48L + 8);
		}

		long pools(int lakes, int members, int chunks) { return 2 * longs(lakes) + curves(members, chunks) + words(13) + longs(13); }

		long orders(int stackSize, int chunks) {
			// Chunk order lists grow up to their own stack length. Across workers,
			// even the old and new lists together have at most twice that payload.
			return longs(chunks) + words(chunks) + 2L * (4L * stackSize + 48L * chunks);
		}

		long deposit(int n, int stackSize, int chunks, int lakes, int members) {
			long delivery = words(n) + longs(Math.ceilDiv(n, Long.SIZE));
			long delta = 2 * words(n) + fanColumns(members) + 2 * words(lakes) + longs(lakes);
			return orders(stackSize, chunks) + words(n) + Math.max(delivery, delta);
		}
	}
}
