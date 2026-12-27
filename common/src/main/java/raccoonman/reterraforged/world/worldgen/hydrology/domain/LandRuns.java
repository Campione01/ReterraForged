package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable LAND nodes in storage order, which is the natural signed-long order of their packed 16-grid coordinates, kept as runs of one x
 * with consecutive z. A run is as long as it can be. The key after (x, -1) is (x+1, 0), which is no neighbour of it, so z = 0 always starts
 * a run.
 */
final class LandRuns {
	/** The packed step between (x, z) and (x+1, z). */
	static final long ROW = 1L << Integer.SIZE;
	private static final int STRIDE = 64;

	private final long[] starts;
	/** The index of the first node of each run, and the node count behind the last. */
	private final int[] firsts;
	/** The run of every {@link #STRIDE}th node. */
	private final int[] at;

	private LandRuns(Builder nodes) {
		this.starts = Arrays.copyOf(nodes.starts, nodes.runs);
		this.firsts = Arrays.copyOf(nodes.firsts, nodes.runs + 1);
		this.firsts[nodes.runs] = nodes.count;
		this.at = nodes.at;
	}

	/** @param nodes at least one, ascending */
	static LandRuns of(long[] nodes) {
		var runs = new Builder(nodes.length, 16);
		for (long node : nodes) runs.add(node);
		return runs.build();
	}

	int count() { return this.starts.length; }
	int nodeCount() { return this.firsts[this.starts.length]; }
	/** The first node of a run, packed. */
	long start(int run) { return this.starts[run]; }
	/** The last node of a run, packed. */
	long last(int run) { return this.starts[run] + (this.firsts[run + 1] - this.firsts[run] - 1); }
	/** The index of the first node of a run. Behind the last run it is the node count. */
	int first(int run) { return this.firsts[run]; }

	int runOf(int index) {
		int run = this.at[Objects.checkIndex(index, nodeCount()) / STRIDE];
		while (this.firsts[run + 1] <= index) run++;
		return run;
	}

	long node(int index) {
		int run = runOf(index);
		return this.starts[run] + (index - this.firsts[run]);
	}

	/** The first run that ends at or behind a packed node, or the run count. */
	int runReaching(long node) {
		int low = 0, high = this.starts.length;
		while (low < high) {
			int middle = low + high >>> 1;
			if (last(middle) < node) low = middle + 1;
			else high = middle;
		}
		return low;
	}

	/** The index of a packed node, or -1. */
	int indexOf(long node) { return indexOf(node, 0, this.starts.length - 1); }

	/** The index of a packed node that no run outside the given ones can hold, both inclusive, or -1. */
	int indexOf(long node, int fromRun, int toRun) {
		while (fromRun < toRun) {
			int middle = fromRun + toRun + 1 >>> 1;
			if (this.starts[middle] <= node) fromRun = middle;
			else toRun = middle - 1;
		}
		return indexIn(fromRun, node);
	}

	/** The index of a node that no other run holds, or -1 when this run does not hold it either. */
	int indexIn(int run, long node) {
		long ahead = node - this.starts[run];
		int first = this.firsts[run];
		return ahead >= 0 && ahead < this.firsts[run + 1] - first ? first + (int) ahead : -1;
	}

	/** Collects ascending nodes or runs. */
	static final class Builder {
		private final int[] at;
		private long[] starts;
		private int[] firsts;
		private int runs, count;
		private long next;

		/**
		 * @param nodes how many nodes will be added
		 * @param runs how many runs to make room for, at least one; more may come
		 */
		Builder(int nodes, int runs) {
			this.at = new int[Math.ceilDiv(nodes, STRIDE)];
			this.starts = new long[runs];
			this.firsts = new int[runs];
		}

		void add(long node) {
			if (this.count == 0 || node != this.next || HydrologyDomainDescriptor.unpackZ(node) == 0) begin(node);
			if (this.count % STRIDE == 0) this.at[this.count / STRIDE] = this.runs - 1;
			this.count++;
			this.next = node + 1;
		}

		/** Adds the {@code nodes} nodes from {@code start} on, which must be one whole run. */
		void addRun(long start, int nodes) {
			begin(start);
			for (int mark = Math.ceilDiv(this.count, STRIDE); (long) mark * STRIDE < this.count + (long) nodes; mark++) this.at[mark] = this.runs - 1;
			this.count += nodes;
			this.next = start + nodes;
		}

		int nodes() { return this.count; }

		/** Whether a run from {@code start} on would come before a node that is there already, or continue the last run. */
		boolean touches(long start) {
			return this.count > 0 && (start < this.next || start == this.next && HydrologyDomainDescriptor.unpackZ(start) != 0);
		}

		LandRuns build() { return new LandRuns(this); }

		private void begin(long node) {
			if (this.runs == this.starts.length) {
				this.starts = Arrays.copyOf(this.starts, 2 * this.runs);
				this.firsts = Arrays.copyOf(this.firsts, 2 * this.runs);
			}
			this.starts[this.runs] = node;
			this.firsts[this.runs++] = this.count;
		}
	}
}
