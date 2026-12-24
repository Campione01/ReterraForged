package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.util.Arrays;

import it.unimi.dsi.fastutil.ints.IntArrays;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;

/** Classifies the lake footprint on RTF's terrain-class grid before examining any spill or fitting a channel. */
public final class TarnTerrain {
	public static final int MAX_SPILL_LENGTH = 256;
	private static final int LONG_SPILL_LENGTH = 128;
	// Drivers.erodibility maps plateau, island mountains and the plateau blends to this exact code.
	private static final float HIGHLAND = Drivers.CLIFF_ROCK;
	private final int[] members;
	private final int count;
	private final boolean dense;

	private TarnTerrain(int[] members, int count, boolean dense) {
		this.members = members;
		this.count = count;
		this.dense = dense;
	}

	public static TarnTerrain classify(HydrologyInput input, ErosionState state) {
		// The standalone snapshot needs both counts. Never spend more than one word per node.
		boolean dense = state.lakeCount <= state.lakeId.size() / 2;
		int[] members = new int[dense ? 2 * state.lakeCount : state.lakeId.size()];
		return new TarnTerrain(members, classify(input, state, members, null), dense);
	}

	/** The planner borrows its cleared head-order buffer. Bits are indexed by lake when
	 * its IDs fit the buffer, otherwise by wet node for sparse historical IDs. */
	static int classify(HydrologyInput input, ErosionState state, int[] work, long[] tarn) {
		if (state.lakeCount == 0) return 0;
		boolean dense = state.lakeCount <= (tarn == null ? work.length / 2 : work.length);
		int count = 0;
		for (int node = 0; node < state.lakeId.size(); node++) {
			if ((node & 0xffff) == 0) input.control.check();
			int lake = state.lakeId.get(node);
			if (lake < 0 || input.owned[node] == 0 || (state.flags[node] & (NodeFlags.BASE | NodeFlags.WALL)) != 0) continue;
			if (!dense) {
				work[count++] = node;
				continue;
			}
			count++;
			float driver = input.erodibility[node];
			boolean high = driver == Drivers.MOUNTAIN || driver == HIGHLAND;
			if (tarn == null) {
				work[2 * lake]++;
				if (high) work[2 * lake + 1]++;
			} else {
				// Maintain high minus low and the current verdict in the original checked pass.
				// An empty lake never sets its bit. A nonempty tie is highland.
				work[lake] += high ? 1 : -1;
				if (work[lake] >= 0) tarn[lake >>> 6] |= 1L << lake;
				else tarn[lake >>> 6] &= ~(1L << lake);
			}
		}
		if (dense) return count;
		IntArrays.quickSort(work, 0, count, (a, b) -> Integer.compare(state.lakeId.get(a), state.lakeId.get(b)));
		for (int from = 0, end; from < count; from = end) {
			int lake = state.lakeId.get(work[from]), high = 0;
			end = from;
			do {
				float driver = input.erodibility[work[end++]];
				if (driver == Drivers.MOUNTAIN || driver == HIGHLAND) high++;
			} while (end < count && state.lakeId.get(work[end]) == lake);
			if (tarn == null) {
				// Sorted unsigned (lake, highland) pairs snapshot even sparse, 31-bit historical lake IDs.
				Arrays.fill(work, from, end - high, lake << 1);
				Arrays.fill(work, end - high, end, (lake << 1) | 1);
			} else if (high >= end - from - high) {
				for (int i = from; i < end; i++) tarn[work[i] >>> 6] |= 1L << work[i];
			}
		}
		return count;
	}

	public boolean isTarn(int lake) {
		int nodes = this.lakeNodes(lake);
		return nodes != 0 && this.highlandNodes(lake) >= nodes - this.highlandNodes(lake);
	}

	int lakeNodes(int lake) {
		if (this.dense) return lake < 0 || lake >= this.members.length / 2 ? 0 : this.members[2 * lake];
		return this.lowerBound(2L * lake + 2) - this.lowerBound(2L * lake);
	}

	int highlandNodes(int lake) {
		if (this.dense) return lake < 0 || lake >= this.members.length / 2 ? 0 : this.members[2 * lake + 1];
		return this.lowerBound(2L * lake + 2) - this.lowerBound(2L * lake + 1);
	}

	private int lowerBound(long key) {
		int low = 0, high = this.count;
		while (low < high) {
			int middle = (low + high) >>> 1;
			if (Integer.toUnsignedLong(this.members[middle]) < key) low = middle + 1;
			else high = middle;
		}
		return low;
	}

	long bytes() {
		return 48L + RillPlanner.arrayBytes(4L * this.members.length);
	}

	/** A long, low-gradient lake link would require carrying water across an extended bench. */
	public static boolean longFlat(double routedBlocks, double lakeDrop) {
		return routedBlocks >= LONG_SPILL_LENGTH && lakeDrop <= routedBlocks / 16.0;
	}

	/** Distance is the sum of horizontal spill-path segments, including both wet endpoints. */
	public static boolean shortPair(double routedBlocks, double lakeDrop) {
		return routedBlocks > 0 && routedBlocks <= MAX_SPILL_LENGTH && lakeDrop > 0
			&& !longFlat(routedBlocks, lakeDrop);
	}
}
