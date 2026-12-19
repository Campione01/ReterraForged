package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.StringJoiner;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;

/** Coordinator-owned census results, including work counts and the sparse ownership needed after encoding. */
final class NativeCensusMetrics {
	BlockFacts exactOwnership = BlockFacts.EMPTY;
	enum Phase {
		ANCHORS, TERRAIN, DIRECT_OWNERS, RESOLVE_ANCHORS, BOUNDED_OWNERS, FULL_OWNERS,
		EXPLICIT_BOUNDARY, ENCODE_ROWS, MERGE_AND_PINS, REMEMBER
	}

	private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
	private static final com.sun.management.OperatingSystemMXBean PROCESS =
		ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean bean ? bean : null;

	long affineSeaColumns, affineLandColumns, exactColumns, contourReads, contourEdges;
	long heightReads, fixedPinHeightReads, rawLandColumns, anchorLookups, unresolvedAnchorColumns, resolvedAnchors;
	long fringeColumns, boundedTiles, boundedHits, boundedVisited, fullProjections, fullOwnerLookups, beyondLimit, closedMisses;
	long oceanQueries, dryQueries, seaTiles, seaColumns, dryOwnedTiles, dryOwnedColumns, dryForeignTiles, dryForeignColumns;
	long encodedRows, rowRuns, directSegments, sampledPinSlots, explicitCalls;
	final long[] wallNanos = new long[Phase.values().length];
	final long[] processCpuNanos = new long[Phase.values().length];
	final long[] coordinatorCpuNanos = new long[Phase.values().length];

	void measure(Phase phase, Runnable work) {
		long start = System.nanoTime(), cpu = coordinatorCpu(), process = processCpu();
		try {
			work.run();
		} finally {
			int at = phase.ordinal();
			this.wallNanos[at] += System.nanoTime() - start;
			this.coordinatorCpuNanos[at] = elapsed(this.coordinatorCpuNanos[at], cpu, coordinatorCpu());
			this.processCpuNanos[at] = elapsed(this.processCpuNanos[at], process, processCpu());
		}
	}

	private static long coordinatorCpu() { return THREADS.isCurrentThreadCpuTimeSupported() ? THREADS.getCurrentThreadCpuTime() : -1; }
	private static long processCpu() { return PROCESS == null ? -1 : PROCESS.getProcessCpuTime(); }
	private static long elapsed(long accumulated, long start, long end) {
		return accumulated < 0 || start < 0 || end < 0 ? -1 : accumulated + end - start;
	}

	String timings() {
		var phases = new StringJoiner(" ");
		for (Phase phase : Phase.values()) {
			int i = phase.ordinal();
			phases.add(phase + "=" + this.wallNanos[i] + "/" + this.processCpuNanos[i] + "/" + this.coordinatorCpuNanos[i]);
		}
		return phases.toString();
	}

	@Override public String toString() {
		return "heightReads=" + this.heightReads + " fixedPinHeightReads=" + this.fixedPinHeightReads
			+ " affineSeaColumns=" + this.affineSeaColumns + " affineLandColumns=" + this.affineLandColumns
			+ " exactColumns=" + this.exactColumns + " contourReads=" + this.contourReads + " contourEdges=" + this.contourEdges
			+ " rawLandColumns=" + this.rawLandColumns + " anchorLookups=" + this.anchorLookups
			+ " unresolvedAnchorColumns=" + this.unresolvedAnchorColumns + " resolvedAnchors=" + this.resolvedAnchors
			+ " ownerColumnChecks=" + (this.rawLandColumns + this.unresolvedAnchorColumns) + " fringeColumns=" + this.fringeColumns
			+ " boundedTiles=" + this.boundedTiles + " boundedHits=" + this.boundedHits + " boundedVisited=" + this.boundedVisited
			+ " fullProjections=" + this.fullProjections + " fullOwnerLookups=" + this.fullOwnerLookups
			+ " beyondLimit=" + this.beyondLimit + " closedMisses=" + this.closedMisses
			+ " oceanQueries=" + this.oceanQueries + " dryQueries=" + this.dryQueries
			+ " seaTiles=" + this.seaTiles + " seaColumns=" + this.seaColumns
			+ " dryOwnedTiles=" + this.dryOwnedTiles + " dryOwnedColumns=" + this.dryOwnedColumns
			+ " dryForeignTiles=" + this.dryForeignTiles + " dryForeignColumns=" + this.dryForeignColumns
			+ " encodedRows=" + this.encodedRows + " rowRuns=" + this.rowRuns + " directSegments=" + this.directSegments
			+ " sampledPinSlots=" + this.sampledPinSlots + " explicitCalls=" + this.explicitCalls;
	}
}
