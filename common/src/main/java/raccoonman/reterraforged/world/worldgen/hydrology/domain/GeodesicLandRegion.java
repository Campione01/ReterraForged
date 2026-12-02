package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;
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
	private static final CanonicalLandmassResolver.Limits LIMITS = CanonicalLandmassResolver.Limits.PRODUCTION;

	private final long[] nodes, sources;
	private final int[] labels, distances;
	private final HydrologyBounds bounds;
	private final int anchorX, anchorZ;

	private GeodesicLandRegion(long[] nodes, long[] sources, int[] labels, int[] distances, HydrologyBounds bounds, long anchor) {
		this.nodes = nodes;
		this.sources = sources;
		this.labels = labels;
		this.distances = distances;
		this.bounds = bounds;
		this.anchorX = x(anchor) * FINE_SPACING;
		this.anchorZ = z(anchor) * FINE_SPACING;
	}

	static GeodesicLandRegion completed(long[] nodes, long[] sources, int[] labels, int[] distances, HydrologyBounds bounds, long anchor) {
		return new GeodesicLandRegion(nodes, sources, labels, distances, bounds, anchor);
	}

	public int nodeCount() { return this.nodes.length; }
	/** Natural signed-long storage order of packed 16-GRID coordinates. */
	public long node(int index) { return this.nodes[index]; }
	public int coarseSourceCount() { return this.sources.length; }
	/** Packed 256-GRID coordinates in signed (x,z) source preference order. */
	public long coarseSource(int ordinal) { return this.sources[ordinal]; }
	public int sourceOrdinalAtNode(int index) { return this.labels[index]; }
	public int distanceStepsAtNode(int index) { return this.distances[index]; }
	/** Returns -1 for a node not in this mask. Arguments are 16-grid coordinates, not blocks. */
	public int indexOfFine(int gridX, int gridZ) {
		return Math.max(-1, Arrays.binarySearch(this.nodes, pack(gridX, gridZ)));
	}
	public HydrologyBounds bounds() { return this.bounds; }
	public int anchorBlockX() { return this.anchorX; }
	public int anchorBlockZ() { return this.anchorZ; }
	public long retainedBytes() { return bytesFor(this.nodes.length, this.sources.length); }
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
		if (nodeCount < 1 || nodeCount > LIMITS.maxFineRegionNodes() || sourceCount < 0 || sourceCount > nodeCount) {
			throw malformed("invalid node/source count");
		}
		requireBytes.accept(bytesFor(nodeCount, sourceCount) + 64L + 5L * nodeCount);
		long[] nodes = new long[nodeCount];
		long[] sources = new long[sourceCount];
		int[] labels = new int[nodeCount], distances = new int[nodeCount];
		long anchor = 0;
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		int zeroes = 0;
		for (int i = 0; i < sourceCount; i++) {
			long source = sourceAt.applyAsLong(i);
			int min = MIN_GRID / RATIO, max = MAX_GRID / RATIO;
			if (x(source) < min || x(source) > max || z(source) < min || z(source) > max
				|| i > 0 && NearestCoarseLand.compareSigned(sources[i - 1], source) >= 0) throw malformed("invalid source order or coordinate");
			sources[i] = source;
		}
		for (int i = 0; i < nodeCount; i++) {
			long node = nodeAt.applyAsLong(i);
			if (x(node) < MIN_GRID || x(node) > MAX_GRID || z(node) < MIN_GRID || z(node) > MAX_GRID
				|| i > 0 && nodes[i - 1] >= node) throw malformed("invalid node order, duplicate or coordinate");
			nodes[i] = node;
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
		if (zeroes != sourceCount || (long) (maxX - minX) * FINE_SPACING > LIMITS.maxExtentBlocks()
			|| (long) (maxZ - minZ) * FINE_SPACING > LIMITS.maxExtentBlocks()) throw malformed("source missing or extent exceeded");
		var region = completed(nodes, sources, labels, distances, new HydrologyBounds(minX * FINE_SPACING, minZ * FINE_SPACING,
			maxX * FINE_SPACING, maxZ * FINE_SPACING), anchor);
		region.verifyClosedMask();
		return region;
	}

	/** Verifies the finite certificate without another multi-source BFS or another set of label/distance tables. */
	private void verifyClosedMask() {
		int[] queue = new int[this.nodes.length];
		boolean[] seen = new boolean[this.nodes.length];
		int tail = 1;
		seen[0] = true;
		for (int head = 0; head < tail; head++) {
			int i = queue[head];
			long node = this.nodes[i];
			int label = this.labels[i], dist = this.distances[i];
			boolean predecessor = dist <= 0;
			for (int[] step : STEPS) {
				int j = indexOfFine(x(node) + step[0], z(node) + step[1]);
				if (j < 0) continue;
				if (!seen[j]) { seen[j] = true; queue[tail++] = j; }
				if (dist < 0) continue;
				int candidate = this.distances[j] + 1;
				if (candidate < dist || candidate == dist && this.labels[j] < label) throw malformed("nonwinning label/distance");
				if (candidate == dist && this.labels[j] == label) predecessor = true;
			}
			if (!predecessor) throw malformed("label has no geodesic predecessor");
		}
		if (tail != this.nodes.length) throw malformed("disconnected region mask");
	}

	static boolean onCoarseGrid(long node) { return x(node) % RATIO == 0 && z(node) % RATIO == 0; }
	static long coarseOf(long node) { return pack(x(node) / RATIO, z(node) / RATIO); }
	static long fineOf(long coarse) { return pack(x(coarse) * RATIO, z(coarse) * RATIO); }
	static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	static int x(long p) { return HydrologyDomainDescriptor.unpackX(p); }
	static int z(long p) { return HydrologyDomainDescriptor.unpackZ(p); }
	private static IllegalArgumentException malformed(String reason) { return new IllegalArgumentException("Invalid geodesic region: " + reason); }
}
