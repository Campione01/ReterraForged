package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.OptionalLong;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongArrayList;

/**
 * The 16-grid LAND within one disk, read once from the world's shared LAND bits, for the many nearest-land searches of one lookup inside it.
 * Its answers are those of {@link NearestCoarseLand#nearestWithin} on the 16-grid. A node whose bit nobody had stored is asked for only when it
 * would win over all LAND known so far, the nearest one first, so a search asks for no node that the ring search would not.
 * Confined to one thread; bits that others store meanwhile change what is sampled here, never an answer.
 */
public final class LandDisk {
	private static final int SPACING = GeodesicLandRegion.FINE_SPACING;
	private static final int MIN_GRID = Integer.MIN_VALUE / SPACING, MAX_GRID = Integer.MAX_VALUE / SPACING;
	/** The squares of all distances then fit the upper half of a {@link #key}. */
	private static final int MAX_RADIUS_BLOCKS = 16_384;
	private static final long NONE = Long.MAX_VALUE;

	private final int centerX, centerZ, spread, reach, radius;
	private final int minGridX, minGridZ;
	private final NearestCoarseLand.GridLand terrain;
	private final Runnable check;
	/** Nodes as column << 16 | row from the least node of the disk's box. */
	private final IntArrayList land = new IntArrayList(), unknown = new IntArrayList();
	private boolean narrowed;

	/**
	 * @param spreadBlocks how far from the center a block may lie that is searched from
	 * @param reachBlocks the radius of each search; the disk has both together
	 * @param terrain LAND at a node nobody has stored yet
	 * @param check called often; it throws when the lookup has to stop
	 */
	LandDisk(LandGrid grid, int centerX, int centerZ, int spreadBlocks, int reachBlocks, NearestCoarseLand.GridLand terrain, Runnable check) {
		if (spreadBlocks < 0 || reachBlocks < 0 || (long) spreadBlocks + reachBlocks > MAX_RADIUS_BLOCKS) throw new IllegalArgumentException("Invalid disk");
		this.centerX = centerX;
		this.centerZ = centerZ;
		this.spread = spreadBlocks;
		this.reach = reachBlocks;
		this.radius = spreadBlocks + reachBlocks;
		this.terrain = terrain;
		this.check = check;
		this.minGridX = Math.max(MIN_GRID, (int) Math.ceilDiv((long) centerX - this.radius, SPACING));
		this.minGridZ = Math.max(MIN_GRID, (int) Math.ceilDiv((long) centerZ - this.radius, SPACING));
		this.read(grid);
	}

	private void read(LandGrid grid) {
		int maxGridX = Math.min(MAX_GRID, (int) Math.floorDiv((long) this.centerX + this.radius, SPACING));
		int maxGridZ = Math.min(MAX_GRID, (int) Math.floorDiv((long) this.centerZ + this.radius, SPACING));
		int[] first = new int[LandGrid.SIDE], last = new int[LandGrid.SIDE], known = new int[LandGrid.SIDE], dry = new int[LandGrid.SIDE];
		for (int tz = this.minGridZ >> LandGrid.SHIFT; tz <= maxGridZ >> LandGrid.SHIFT; tz++) {
			int north = tz << LandGrid.SHIFT;
			int from = Math.max(0, this.minGridZ - north), to = Math.min(LandGrid.MASK, maxGridZ - north);
			for (int row = from; row <= to; row++) {
				long dz = (long) (north + row) * SPACING - this.centerZ;
				int half = root((long) this.radius * this.radius - dz * dz);
				first[row] = Math.max(this.minGridX, (int) Math.ceilDiv((long) this.centerX - half, SPACING));
				last[row] = Math.min(maxGridX, (int) Math.floorDiv((long) this.centerX + half, SPACING));
			}
			for (int tx = this.minGridX >> LandGrid.SHIFT; tx <= maxGridX >> LandGrid.SHIFT; tx++) {
				this.check.run();
				boolean stored = grid.rows(tx, tz, known, dry);
				int west = tx << LandGrid.SHIFT;
				for (int row = from; row <= to; row++) {
					int low = Math.max(0, first[row] - west), high = Math.min(LandGrid.MASK, last[row] - west);
					if (low > high) continue;
					int inside = -1 >>> LandGrid.MASK - (high - low) << low;
					int seen = stored ? known[row] : 0;
					add(this.unknown, inside & ~seen, west, north + row);
					if (stored) add(this.land, inside & seen & dry[row], west, north + row);
				}
			}
		}
	}

	private void add(IntArrayList nodes, int bits, int west, int gridZ) {
		for (; bits != 0; bits &= bits - 1) nodes.add(west + Integer.numberOfTrailingZeros(bits) - this.minGridX << 16 | gridZ - this.minGridZ);
	}

	/** Whether the disk holds LAND. Samples only while nothing known answers it. */
	public boolean hasLand() {
		return !this.land.isEmpty() || !this.unknown.isEmpty() && this.search(this.centerX, this.centerZ, this.radius).isPresent();
	}

	/** The nearest LAND node within the reach of the block, packed: the smallest square of the distance, then x, then z. */
	public OptionalLong nearest(int blockX, int blockZ) {
		if (Math.hypot((double) blockX - this.centerX, (double) blockZ - this.centerZ) > this.spread) throw new IllegalArgumentException("The search leaves the disk");
		if (!this.narrowed && !this.land.isEmpty()) this.narrow();
		return this.search(blockX, blockZ, this.reach);
	}

	/**
	 * Leaves out what cannot be the nearest node of any block searched from: such a block has LAND within the spread and the least distance from
	 * the center, so its nearest node is no farther from the center than twice the spread and that distance.
	 */
	private void narrow() {
		long least = NONE;
		for (int i = 0; i < this.land.size(); i++) least = Math.min(least, key(this.land.getInt(i), this.centerX, this.centerZ, Integer.MAX_VALUE));
		long far = root(least >>> 32) + 1 + 2L * this.spread;
		this.land.removeIf((int node) -> key(node, this.centerX, this.centerZ, far * far) == NONE);
		this.unknown.removeIf((int node) -> key(node, this.centerX, this.centerZ, far * far) == NONE);
		this.narrowed = true;
	}

	private OptionalLong search(int blockX, int blockZ, int radiusBlocks) {
		long limit = (long) radiusBlocks * radiusBlocks, best = NONE;
		for (int i = 0; i < this.land.size(); i++) best = Math.min(best, key(this.land.getInt(i), blockX, blockZ, limit));
		LongArrayList asked = null;
		for (int i = 0; i < this.unknown.size(); i++) {
			long key = key(this.unknown.getInt(i), blockX, blockZ, limit);
			if (key >= best) continue;
			if (asked == null) asked = new LongArrayList();
			asked.add(key);
		}
		if (asked != null) {
			asked.sort(null);
			for (int i = 0; i < asked.size(); i++) {
				this.check.run();
				long key = asked.getLong(i);
				boolean dry = this.terrain.land(gridX((int) key), gridZ((int) key));
				if (!dry && i < asked.size() - 1) continue;
				if (dry) this.land.add((int) (best = key));
				// All nodes up to the last one asked are answered now.
				int kept = 0;
				for (int k = 0; k < this.unknown.size(); k++) {
					int node = this.unknown.getInt(k);
					if (key(node, blockX, blockZ, limit) > key) this.unknown.set(kept++, node);
				}
				this.unknown.size(kept);
				break;
			}
		}
		return best == NONE ? OptionalLong.empty() : OptionalLong.of(HydrologyDomainDescriptor.pack(gridX((int) best), gridZ((int) best)));
	}

	/** Orders nodes as the search does, or {@link #NONE} beyond the limit. Its lower half is the node. */
	private long key(int node, int blockX, int blockZ, long limit) {
		long dx = (long) gridX(node) * SPACING - blockX, dz = (long) gridZ(node) * SPACING - blockZ;
		long square = dx * dx + dz * dz;
		return square > limit ? NONE : square << 32 | node;
	}

	private int gridX(int node) { return this.minGridX + (node >>> 16); }
	private int gridZ(int node) { return this.minGridZ + (node & 0xFFFF); }

	/** The largest integer whose square is not above the value. */
	private static int root(long value) {
		int root = (int) Math.sqrt((double) value);
		while ((long) root * root > value) root--;
		while ((long) (root + 1) * (root + 1) <= value) root++;
		return root;
	}
}
