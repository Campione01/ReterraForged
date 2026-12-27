package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Objects;
import java.util.function.IntToLongFunction;
import java.util.function.IntUnaryOperator;
import java.util.function.LongConsumer;

/** Immutable closed 16-grid LAND component and its geodesic nearest-source labels. */
public final class GeodesicLandRegion {
	public static final int FINE_SPACING = FineLandComponents.FINE_SPACING;
	public static final int COARSE_SPACING = FineLandComponents.COARSE_SPACING;
	static final int RATIO = COARSE_SPACING / FINE_SPACING;
	static final int MIN_GRID = Integer.MIN_VALUE / FINE_SPACING, MAX_GRID = Integer.MAX_VALUE / FINE_SPACING;
	static final int[][] STEPS = {{-1, 0}, {0, -1}, {0, 1}, {1, 0}};
	private static final long ROW = LandRuns.ROW;
	private static final CanonicalLandmassResolver.Limits LIMITS = CanonicalLandmassResolver.Limits.PRODUCTION;

	private final long[] sources;
	private final LandRuns nodes;
	private final Numbers labels, distances;
	private final HydrologyBounds bounds;
	private final int anchorX, anchorZ;

	/** Takes the tables over: one that cannot be packed stays the given array. */
	GeodesicLandRegion(LandRuns nodes, long[] sources, int[] labels, int[] distances, HydrologyBounds bounds, long anchor) {
		this.nodes = nodes;
		this.sources = sources;
		this.labels = Numbers.of(labels);
		this.distances = Numbers.of(distances);
		this.bounds = bounds;
		this.anchorX = x(anchor) * FINE_SPACING;
		this.anchorZ = z(anchor) * FINE_SPACING;
	}

	LandRuns nodes() { return this.nodes; }
	public int nodeCount() { return this.nodes.nodeCount(); }
	/** Natural signed-long storage order of packed 16-GRID coordinates. */
	public long node(int index) { return this.nodes.node(index); }
	/** How many runs hold the nodes. A run is as many nodes of one x with consecutive z as there are, 0 never following -1. */
	public int runCount() { return this.nodes.count(); }
	/** The first node of a run, packed 16-GRID coordinates. Runs are in storage order. */
	public long runStart(int run) { return this.nodes.start(run); }
	/** The nodes of a run, at least one. */
	public int runNodes(int run) { return this.nodes.first(run + 1) - this.nodes.first(run); }
	public int coarseSourceCount() { return this.sources.length; }
	/** Packed 256-GRID coordinates in signed (x,z) source preference order. */
	public long coarseSource(int ordinal) { return this.sources[ordinal]; }
	public int sourceOrdinalAtNode(int index) { return this.labels.get(index); }
	public int distanceStepsAtNode(int index) { return this.distances.get(index); }
	/** Returns -1 for a node not in this mask. Arguments are 16-grid coordinates, not blocks. */
	public int indexOfFine(int gridX, int gridZ) { return this.nodes.indexOf(pack(gridX, gridZ)); }
	public HydrologyBounds bounds() { return this.bounds; }
	public int anchorBlockX() { return this.anchorX; }
	public int anchorBlockZ() { return this.anchorZ; }
	/** The size with plain tables. The packed ones take a quarter of it, but what a cache accepts and refuses follows this figure. */
	public long retainedBytes() { return bytesFor(nodeCount(), this.sources.length); }
	static long bytesFor(int nodes, int sources) { return 192L + 16L * nodes + 8L * sources; }

	/** Defensively copies restored arrays. Indexed restore below avoids the extra copy for a codec. */
	public static GeodesicLandRegion restore(long[] nodes, long[] sources, int[] labels, int[] distances) {
		Objects.requireNonNull(nodes);
		Objects.requireNonNull(sources);
		if (labels.length != nodes.length || distances.length != nodes.length) throw malformed("inconsistent table lengths");
		return restore(nodes.length, sources.length, i -> nodes[i], i -> sources[i], i -> labels[i], i -> distances[i], ignored -> {});
	}

	/** Reads each indexed table once into private storage, after enforcing fixed counts and reporting peak bytes to the caller. */
	public static GeodesicLandRegion restore(int nodeCount, int sourceCount, IntToLongFunction nodeAt, IntToLongFunction sourceAt,
		IntUnaryOperator labelAt, IntUnaryOperator distanceAt, LongConsumer requireBytes) {
		requireCounts(nodeCount, sourceCount);
		requireBytes.accept(bytesFor(nodeCount, sourceCount) + 64L + 5L * nodeCount);
		var nodes = new LandRuns.Builder(nodeCount, 16);
		int[] labels = new int[nodeCount], distances = new int[nodeCount];
		long anchor = 0, previous = 0;
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		int zeroes = 0;
		long[] sources = readSources(sourceCount, sourceAt);
		for (int i = 0; i < nodeCount; i++) {
			long node = nodeAt.applyAsLong(i);
			if (offGrid(node) || i > 0 && previous >= node) throw malformed("invalid node order, duplicate or coordinate");
			nodes.add(node);
			previous = node;
			int label = labels[i] = labelAt.applyAsInt(i), distance = distances[i] = distanceAt.applyAsInt(i);
			boolean coarse = onCoarseGrid(node);
			if (sourceCount == 0) {
				if (label != -1 || distance != -1 || coarse) throw malformed("source-free component has a source or label");
			} else {
				if (label < 0 || label >= sourceCount || distance < 0 || distance >= nodeCount || (distance == 0) != coarse) {
					throw malformed("invalid source ordinal or distance");
				}
				if (coarse) {
					if (sources[label] != coarseOf(node)) throw malformed("zero-distance node is not its source");
					zeroes++;
				}
			}
			if (i == 0 || NearestCoarseLand.compareSigned(node, anchor) < 0) anchor = node;
			minX = Math.min(minX, x(node)); minZ = Math.min(minZ, z(node));
			maxX = Math.max(maxX, x(node)); maxZ = Math.max(maxZ, z(node));
		}
		if (zeroes != sourceCount) throw missingSource();
		return closed(nodes.build(), sources, labels, distances, blocks(minX, minZ, maxX, maxZ), anchor);
	}

	/**
	 * Restores a region from its mask and its sources, which are checked like those of restored tables. They determine which source is nearest to
	 * each node and how far it is, so both are walked again as when the region was found. Takes at most {@link #restoreMaskBytes}.
	 *
	 * @param runStartAt what {@link #runStart} gives, asked once per run and in order, each time before {@code runNodesAt}
	 * @param runNodesAt what {@link #runNodes} gives, asked likewise
	 */
	public static GeodesicLandRegion restoreMask(int nodeCount, int sourceCount, int runCount, IntToLongFunction sourceAt,
		IntToLongFunction runStartAt, IntUnaryOperator runNodesAt) {
		requireCounts(nodeCount, sourceCount);
		if (runCount < 1 || runCount > nodeCount) throw malformed("invalid run count");
		long[] sources = readSources(sourceCount, sourceAt);
		var runs = new LandRuns.Builder(nodeCount, runCount);
		long anchor = 0, coarse = 0;
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (int run = 0; run < runCount; run++) {
			long start = runStartAt.applyAsLong(run);
			int nodes = runNodesAt.applyAsInt(run);
			long last = start + nodes - 1;
			if (nodes < 1 || nodes > nodeCount - runs.nodes() || offGrid(start) || offGrid(last) || x(last) != x(start) || runs.touches(start)) {
				throw malformed("invalid run order, length or coordinate");
			}
			runs.addRun(start, nodes);
			if (x(start) % RATIO == 0) coarse += Math.floorDiv(z(last), RATIO) - Math.floorDiv(z(start) - 1, RATIO);
			if (run == 0 || NearestCoarseLand.compareSigned(start, anchor) < 0) anchor = start;
			minX = Math.min(minX, x(start)); minZ = Math.min(minZ, z(start));
			maxX = Math.max(maxX, x(start)); maxZ = Math.max(maxZ, z(last));
		}
		if (runs.nodes() != nodeCount) throw malformed("runs hold another number of nodes");
		if (coarse != sourceCount) throw missingSource();
		HydrologyBounds bounds = blocks(minX, minZ, maxX, maxZ);
		LandRuns mask = runs.build();
		for (long source : sources) if (mask.indexOf(fineOf(source)) < 0) throw missingSource();
		if (!connected(mask)) throw malformed("disconnected region mask");
		int[] labels = new int[nodeCount], distances = new int[nodeCount];
		GeodesicLabels.spread(mask, sources, labels, distances, () -> false);
		return new GeodesicLandRegion(mask, sources, labels, distances, bounds, anchor);
	}

	/**
	 * The heap {@link #restoreMask} takes at its peak, the region included: beside the sources three ints a node, which are the two tables and the
	 * queue of the walk or the two tables and their packed copies, and eight ints a run.
	 */
	public static long restoreMaskBytes(int nodes, int sources, int runs) {
		return 1024L + 3L * Integer.BYTES * nodes + (long) Long.BYTES * sources + 8L * Integer.BYTES * runs + (long) Integer.BYTES * Math.ceilDiv(nodes, 64);
	}

	private static void requireCounts(int nodes, int sources) {
		if (nodes < 1 || nodes > LIMITS.maxFineRegionNodes() || sources < 0 || sources > nodes) throw malformed("invalid node/source count");
	}

	private static long[] readSources(int count, IntToLongFunction sourceAt) {
		long[] sources = new long[count];
		for (int i = 0; i < count; i++) {
			long source = sourceAt.applyAsLong(i);
			int min = MIN_GRID / RATIO, max = MAX_GRID / RATIO;
			if (x(source) < min || x(source) > max || z(source) < min || z(source) > max
				|| i > 0 && NearestCoarseLand.compareSigned(sources[i - 1], source) >= 0) throw malformed("invalid source order or coordinate");
			sources[i] = source;
		}
		return sources;
	}

	private static boolean offGrid(long node) { return x(node) < MIN_GRID || x(node) > MAX_GRID || z(node) < MIN_GRID || z(node) > MAX_GRID; }

	private static HydrologyBounds blocks(int minX, int minZ, int maxX, int maxZ) {
		if ((long) (maxX - minX) * FINE_SPACING > LIMITS.maxExtentBlocks() || (long) (maxZ - minZ) * FINE_SPACING > LIMITS.maxExtentBlocks()) {
			throw missingSource();
		}
		return new HydrologyBounds(minX * FINE_SPACING, minZ * FINE_SPACING, maxX * FINE_SPACING, maxZ * FINE_SPACING);
	}

	private static GeodesicLandRegion closed(LandRuns nodes, long[] sources, int[] labels, int[] distances, HydrologyBounds bounds, long anchor) {
		var region = new GeodesicLandRegion(nodes, sources, labels, distances, bounds, anchor);
		region.verifyClosedMask();
		return region;
	}

	/** Verifies the finite certificate without another multi-source BFS or another set of label/distance tables. */
	private void verifyClosedMask() {
		// The search visits the cells in the order that decides which defect is named.
		if (!closedInStorageOrder()) searchClosedMask();
	}

	/**
	 * Accepts exactly the masks that searchClosedMask accepts, in one pass. The wanted x-1 and x+1 neighbours rise with the
	 * storage order, so one cursor each finds them; a row stores z = -1 last and z = 0 first, so that step needs a lookup.
	 */
	private boolean closedInStorageOrder() {
		LandRuns nodes = this.nodes;
		int runs = nodes.count();
		int[] parent = new int[runs];
		for (int run = 0; run < runs; run++) parent[run] = run;
		int components = runs, firstRunOfRow = 0, westRun = 0, eastRun = 0;
		for (int run = 0; run < runs; run++) {
			long start = nodes.start(run);
			int first = nodes.first(run), end = nodes.first(run + 1), joinedWest = -1;
			if (run > 0 && x(nodes.start(run - 1)) != x(start)) firstRunOfRow = run;
			for (int i = first; i < end; i++) {
				long node = start + (i - first);
				int z = z(node);
				while (nodes.last(westRun) < node - ROW) westRun++;
				while (eastRun < runs && nodes.last(eastRun) < node + ROW) eastRun++;
				int fromWest = nodes.indexIn(westRun, node - ROW);
				int fromEast = eastRun < runs ? nodes.indexIn(eastRun, node + ROW) : -1;
				int below = z == 0 ? indexOfFine(x(node), -1) : i > first ? i - 1 : -1;
				int above = z == -1 ? indexOfFine(x(node), 0) : i + 1 < end ? i + 1 : -1;
				int evidence = evidence(i, fromWest) | evidence(i, below) | evidence(i, above) | evidence(i, fromEast);
				if (evidence < 0 || evidence == 0 && this.distances.get(i) > 0) return false;
				if (fromWest >= 0 && joinedWest != westRun) {
					joinedWest = westRun;
					if (join(parent, run, westRun)) components--;
				}
				if (z == -1 && above >= 0 && join(parent, run, firstRunOfRow)) components--;
			}
		}
		return components == 1;
	}

	/** -1 refutes the label/distance of the cell, 1 is its geodesic predecessor, 0 says nothing; a neighbour of -1 is absent. */
	private int evidence(int cell, int neighbour) {
		if (neighbour < 0) return 0;
		int distance = this.distances.get(cell), candidate = this.distances.get(neighbour) + 1;
		if (candidate != distance) return candidate < distance ? -1 : 0;
		int label = this.labels.get(cell), other = this.labels.get(neighbour);
		return other < label ? -1 : other == label ? 1 : 0;
	}

	/** Whether the runs are one 4-connected region. */
	private static boolean connected(LandRuns nodes) {
		int runs = nodes.count(), components = runs;
		int[] parent = new int[runs];
		for (int run = 0; run < runs; run++) parent[run] = run;
		for (int run = 0, west = 0, firstRunOfRow = 0; run < runs; run++) {
			long start = nodes.start(run), last = nodes.last(run);
			if (x(start) != x(nodes.start(firstRunOfRow))) firstRunOfRow = run;
			while (nodes.last(west) < start - ROW) west++;
			for (int beside = west; nodes.start(beside) <= last - ROW; beside++) if (join(parent, run, beside)) components--;
			// A row stores z = -1 last and z = 0 first.
			if (z(last) == -1 && z(nodes.start(firstRunOfRow)) == 0 && join(parent, run, firstRunOfRow)) components--;
		}
		return components == 1;
	}

	private static boolean join(int[] parent, int a, int b) {
		a = root(parent, a);
		b = root(parent, b);
		if (a == b) return false;
		parent[Math.max(a, b)] = Math.min(a, b);
		return true;
	}

	private static int root(int[] parent, int run) {
		while (parent[run] != run) run = parent[run] = parent[parent[run]];
		return run;
	}

	private void searchClosedMask() {
		int[] queue = new int[nodeCount()];
		boolean[] seen = new boolean[nodeCount()];
		int tail = 1;
		seen[0] = true;
		for (int head = 0; head < tail; head++) {
			int i = queue[head];
			long node = node(i);
			int label = this.labels.get(i), dist = this.distances.get(i);
			boolean predecessor = dist <= 0;
			for (int[] step : STEPS) {
				int j = indexOfFine(x(node) + step[0], z(node) + step[1]);
				if (j < 0) continue;
				if (!seen[j]) { seen[j] = true; queue[tail++] = j; }
				if (dist < 0) continue;
				int candidate = this.distances.get(j) + 1;
				if (candidate < dist || candidate == dist && this.labels.get(j) < label) throw malformed("nonwinning label/distance");
				if (candidate == dist && this.labels.get(j) == label) predecessor = true;
			}
			if (!predecessor) throw malformed("label has no geodesic predecessor");
		}
		if (tail != nodeCount()) throw malformed("disconnected region mask");
	}

	static boolean onCoarseGrid(long node) { return x(node) % RATIO == 0 && z(node) % RATIO == 0; }
	static long coarseOf(long node) { return pack(x(node) / RATIO, z(node) / RATIO); }
	static long fineOf(long coarse) { return pack(x(coarse) * RATIO, z(coarse) * RATIO); }
	static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	static int x(long p) { return HydrologyDomainDescriptor.unpackX(p); }
	static int z(long p) { return HydrologyDomainDescriptor.unpackZ(p); }
	private static IllegalArgumentException missingSource() { return malformed("source missing or extent exceeded"); }
	private static IllegalArgumentException malformed(String reason) { return new IllegalArgumentException("Invalid geodesic region: " + reason); }

	/** One number from -1 up for every node, two bytes each unless one of them needs more. */
	private static final class Numbers {
		private static final int PAGE_BITS = 16, PAGE = 1 << PAGE_BITS;
		private static final char NONE = Character.MAX_VALUE;
		private final char[][] narrow;
		private final int[] wide;

		private Numbers(char[][] narrow, int[] wide) {
			this.narrow = narrow;
			this.wide = wide;
		}

		static Numbers of(int[] numbers) {
			for (int number : numbers) if (number < -1 || number >= NONE) return new Numbers(null, numbers);
			var pages = new char[Math.ceilDiv(numbers.length, PAGE)][];
			for (int page = 0; page < pages.length; page++) {
				int from = page * PAGE;
				var copy = new char[Math.min(PAGE, numbers.length - from)];
				for (int i = 0; i < copy.length; i++) copy[i] = (char) numbers[from + i];
				pages[page] = copy;
			}
			return new Numbers(pages, null);
		}

		int get(int index) {
			if (this.narrow == null) return this.wide[index];
			char number = this.narrow[index >>> PAGE_BITS][index & PAGE - 1];
			return number == NONE ? -1 : number;
		}
	}
}
