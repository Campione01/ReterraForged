package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import it.unimi.dsi.fastutil.longs.LongArrays;

/** Gives every node of a closed region its nearest source over 4-connected LAND. Among equally near sources the lowest ordinal wins. */
final class GeodesicLabels {
	private GeodesicLabels() {}

	/** Workspace beside a region with sources: one int a node and two a run, so at most three ints a node. */
	static long workspaceBytes(int nodes) { return 3 * (16L + (long) Integer.BYTES * nodes); }

	/**
	 * Takes {@link #workspaceBytes} beside the region it returns.
	 *
	 * @param nodes the closed region in storage order
	 * @param sources how many of the nodes lie on the 256-block grid
	 * @param anchor the signed-minimum node, packed
	 */
	static GeodesicLandRegion label(long[] nodes, int sources, HydrologyBounds bounds, long anchor, BooleanSupplier cancelled) {
		long[] source = new long[sources];
		int[] label = new int[nodes.length], distance = new int[nodes.length];
		int found = 0;
		for (int i = 0; sources > 0 && i < nodes.length; i++) {
			if ((i & 1023) == 0) check(cancelled);
			if (GeodesicLandRegion.onCoarseGrid(nodes[i])) source[found++] = GeodesicLandRegion.coarseOf(nodes[i]);
		}
		LongArrays.quickSort(source, NearestCoarseLand::compareSigned);
		var runs = LandRuns.of(nodes);
		if (!spread(runs, source, label, distance, cancelled) && sources > 0) throw new IllegalStateException("Closed geodesic region was not connected");
		return new GeodesicLandRegion(runs, source, label, distance, bounds, anchor);
	}

	/**
	 * Fills both tables, with -1 where no source reaches.
	 *
	 * @param sources nodes of the region on the 256-block grid, packed as such, in signed order
	 * @return whether every node is reached
	 */
	static boolean spread(LandRuns nodes, long[] sources, int[] label, int[] distance, BooleanSupplier cancelled) {
		Arrays.fill(label, -1);
		if (sources.length == 0) {
			Arrays.fill(distance, -1);
			return false;
		}
		// A distance is needed only once its node leaves the FIFO. Until then the same
		// word points straight at its run, even where many short runs meet.
		for (int run = 0; run < nodes.count(); run++) {
			Arrays.fill(distance, nodes.first(run), nodes.first(run + 1), run);
		}
		int[] west = beside(nodes, -LandRuns.ROW), east = beside(nodes, LandRuns.ROW);
		int[] queue = new int[label.length];
		int tail = 0;
		for (long source : sources) {
			int i = nodes.indexOf(GeodesicLandRegion.fineOf(source));
			label[i] = tail;
			queue[tail++] = i;
		}
		// FIFO tracks increasing distance. Within any layer, lower source ordinals enqueue their next layer first.
		int layer = 0, end = tail;
		for (int head = 0; head < tail; head++) {
			if ((head & 1023) == 0) check(cancelled);
			if (head == end) {
				layer++;
				end = tail;
			}
			int from = queue[head], owner = label[from], run = distance[from];
			distance[from] = layer;
			long node = nodes.start(run) + (from - nodes.first(run));
			tail = visit(beside(nodes, west, run, node - LandRuns.ROW), owner, label, queue, tail);
			tail = visit(north(nodes, run, from, node), owner, label, queue, tail);
			tail = visit(south(nodes, run, from, node), owner, label, queue, tail);
			tail = visit(beside(nodes, east, run, node + LandRuns.ROW), owner, label, queue, tail);
		}
		if (tail != label.length) for (int i = 0; i < label.length; i++) if (label[i] < 0) distance[i] = -1;
		return tail == label.length;
	}

	private static int visit(int to, int owner, int[] label, int[] queue, int tail) {
		if (to >= 0 && label[to] < 0) {
			label[to] = owner;
			queue[tail++] = to;
		}
		return tail;
	}

	private static int beside(LandRuns nodes, int[] side, int run, long node) {
		int first = side[run];
		// Usually the same neighbouring run covers this whole stretch.
		if (node <= nodes.last(first)) return nodes.indexIn(first, node);
		int last = side[run + 1];
		return first == last ? -1 : nodes.indexOf(node, first + 1, last);
	}

	/**
	 * For every run the first run that ends at or behind its first node moved by a step in x, and behind them the last run. Both rows are in the
	 * same order, so whatever lies beside a run is in the runs from its own number here to that of the next one.
	 */
	private static int[] beside(LandRuns nodes, long step) {
		int last = nodes.count() - 1;
		int[] beside = new int[last + 2];
		for (int run = 0, at = 0; run <= last; run++) {
			while (at < last && nodes.last(at) < nodes.start(run) + step) at++;
			beside[run] = at;
		}
		beside[last + 1] = last;
		return beside;
	}

	/** The index of the node one smaller in z, or negative. z is stored unsigned, so -1 is not next to 0. */
	private static int north(LandRuns nodes, int run, int i, long node) {
		if ((int) node == 0) return nodes.indexOf(node + LandRuns.ROW - 1);
		return i > nodes.first(run) ? i - 1 : -1;
	}

	private static int south(LandRuns nodes, int run, int i, long node) {
		if ((int) node == -1) return nodes.indexOf(node - LandRuns.ROW + 1);
		return i + 1 < nodes.first(run + 1) ? i + 1 : -1;
	}

	private static void check(BooleanSupplier cancelled) {
		if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new CancellationException("Geodesic LAND region discovery cancelled");
	}
}
