package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import it.unimi.dsi.fastutil.longs.LongArrays;

/** Gives every node of a closed region its nearest source over 4-connected LAND. Among equally near sources the lowest ordinal wins. */
final class GeodesicLabels {
	/** One step in x between packed nodes. */
	private static final long COLUMN = 1L << 32;
	private static final long Z_BITS = COLUMN - 1;

	private GeodesicLabels() {}

	/** Workspace beside a region with sources: three ints a node. */
	static long workspaceBytes(int nodes) { return 3 * (16L + (long) Integer.BYTES * nodes); }

	/**
	 * Takes {@link #workspaceBytes} beside the region it returns.
	 *
	 * @param nodes the closed region in storage order, kept by the result
	 * @param sources how many of the nodes lie on the 256-block grid
	 * @param anchor the signed-minimum node, packed
	 */
	static GeodesicLandRegion label(long[] nodes, int sources, HydrologyBounds bounds, long anchor, BooleanSupplier cancelled) {
		long[] source = new long[sources];
		int[] label = new int[nodes.length], distance = new int[nodes.length];
		Arrays.fill(label, -1);
		Arrays.fill(distance, -1);
		if (sources > 0) spread(nodes, source, label, distance, cancelled);
		return GeodesicLandRegion.completed(nodes, source, label, distance, bounds, anchor);
	}

	private static void spread(long[] nodes, long[] source, int[] label, int[] distance, BooleanSupplier cancelled) {
		int[] west = new int[nodes.length], east = new int[nodes.length];
		Arrays.fill(west, -1);
		Arrays.fill(east, -1);
		int found = 0;
		for (int i = 0, behind = 0; i < nodes.length; i++) {
			if ((i & 1023) == 0) check(cancelled);
			long node = nodes[i];
			if (GeodesicLandRegion.onCoarseGrid(node)) source[found++] = GeodesicLandRegion.coarseOf(node);
			// Both columns are in the same order, so the western neighbour only moves forward.
			while (nodes[behind] < node - COLUMN) behind++;
			if (nodes[behind] == node - COLUMN) {
				west[i] = behind;
				east[behind] = i;
			}
		}
		LongArrays.quickSort(source, NearestCoarseLand::compareSigned);
		int[] queue = new int[nodes.length];
		int tail = source.length;
		for (int ordinal = 0; ordinal < source.length; ordinal++) {
			int i = Arrays.binarySearch(nodes, GeodesicLandRegion.fineOf(source[ordinal]));
			queue[ordinal] = i;
			label[i] = ordinal;
			distance[i] = 0;
		}
		// FIFO tracks increasing distance. Within any layer, lower source ordinals enqueue their next layer first.
		for (int head = 0; head < tail; head++) {
			if ((head & 1023) == 0) check(cancelled);
			int from = queue[head], owner = label[from], reach = distance[from] + 1;
			for (int step = 0; step < 4; step++) {
				int to = switch (step) {
					case 0 -> west[from];
					case 1 -> north(nodes, from);
					case 2 -> south(nodes, from);
					default -> east[from];
				};
				if (to < 0 || label[to] >= 0) continue;
				label[to] = owner;
				distance[to] = reach;
				queue[tail++] = to;
			}
		}
		if (tail != nodes.length) throw new IllegalStateException("Closed geodesic region was not connected");
	}

	/** The index of the node one smaller in z, or negative. z is stored unsigned, so -1 is not next to 0. */
	private static int north(long[] nodes, int i) {
		long node = nodes[i];
		if ((int) node == 0) return Arrays.binarySearch(nodes, node | Z_BITS);
		return i > 0 && nodes[i - 1] == node - 1 ? i - 1 : -1;
	}

	private static int south(long[] nodes, int i) {
		long node = nodes[i];
		if ((int) node == -1) return Arrays.binarySearch(nodes, node & ~Z_BITS);
		return i + 1 < nodes.length && nodes[i + 1] == node + 1 ? i + 1 : -1;
	}

	private static void check(BooleanSupplier cancelled) {
		if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new CancellationException("Geodesic LAND region discovery cancelled");
	}
}
