package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicIntegerArray;

import org.jetbrains.annotations.Nullable;

/**
 * The identity land of one landmass: an immutable world-aligned grid, normally 256 blocks for coarse land and 16 for a fine-only
 * component. All local sea distances are in blocks regardless of the spacing.
 * <p>
 * A node is packed as {@code (gridX << 32) | (gridZ & 0xFFFFFFFF)}, the packing of the domain resolver's coarse land mask; the
 * natural order of the packed longs is the order "smallest coarse land node" refers to.
 */
public final class CoarseMask {
	private static final int CELL_SIZE = CoarseLandBitmap.SPACING;
	private static final int MAX_DENSE_AREA = 1 << 22;

	private final long[] nodes;
	private final int spacing, minX, minZ, maxX, maxZ, width;
	private final @Nullable long[] bits;

	private CoarseMask(int spacing, long[] nodes) {
		this.spacing = spacing;
		this.nodes = nodes;
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (long node : nodes) {
			minX = Math.min(minX, unpackX(node));
			maxX = Math.max(maxX, unpackX(node));
			minZ = Math.min(minZ, unpackZ(node));
			maxZ = Math.max(maxZ, unpackZ(node));
		}
		this.minX = minX;
		this.minZ = minZ;
		this.maxX = maxX;
		this.maxZ = maxZ;
		long width = (long) maxX - minX + 1, height = (long) maxZ - minZ + 1;
		if (width > MAX_DENSE_AREA / height) {
			this.width = 0;
			this.bits = null;
		} else {
			this.width = (int) width;
			this.bits = new long[(int) ((width * height + 63) >>> 6)];
			for (long node : nodes) {
				long bit = (long) (unpackZ(node) - minZ) * this.width + (unpackX(node) - minX);
				this.bits[(int) (bit >>> 6)] |= 1L << bit;
			}
		}
	}

	/** The mask of the given packed nodes (at least one); the array is copied, sorted and freed of duplicates. */
	public static CoarseMask of(long[] packedNodes) {
		return of(CELL_SIZE, packedNodes);
	}

	public static CoarseMask of(int spacing, long[] packedNodes) {
		if (spacing < 1) throw new IllegalArgumentException("Identity spacing must be positive");
		if (packedNodes.length == 0) {
			throw new IllegalArgumentException("A landmass has at least one coarse land node");
		}
		long[] sorted = packedNodes.clone();
		Arrays.sort(sorted);
		int count = 1;
		for (int i = 1; i < sorted.length; i++) {
			if (sorted[i] != sorted[count - 1]) {
				sorted[count++] = sorted[i];
			}
		}
		return new CoarseMask(spacing, count == sorted.length ? sorted : Arrays.copyOf(sorted, count));
	}

	public static long pack(int gridX, int gridZ) {
		return ((long) gridX << 32) | (gridZ & 0xFFFFFFFFL);
	}

	public static int unpackX(long packed) {
		return (int) (packed >> 32);
	}

	public static int unpackZ(long packed) {
		return (int) packed;
	}

	public int size() {
		return this.nodes.length;
	}

	public int spacing() {
		return this.spacing;
	}

	/** Node {@code index} in ascending packed order. */
	public long node(int index) {
		return this.nodes[index];
	}

	/** Every node, packed, ascending; a copy. */
	public long[] nodes() {
		return this.nodes.clone();
	}

	public int minX() {
		return this.minX;
	}

	public int minZ() {
		return this.minZ;
	}

	public int maxX() {
		return this.maxX;
	}

	public int maxZ() {
		return this.maxZ;
	}

	public boolean contains(int gridX, int gridZ) {
		if (gridX < this.minX || gridX > this.maxX || gridZ < this.minZ || gridZ > this.maxZ) {
			return false;
		}
		if (this.bits == null) return Arrays.binarySearch(this.nodes, pack(gridX, gridZ)) >= 0;
		long bit = (long) (gridZ - this.minZ) * this.width + (gridX - this.minX);
		return present(this.bits, bit);
	}

	/**
	 * The squared distance in blocks from block (blockX, blockZ) to the nearest node no farther than {@code limit} blocks, or
	 * {@link Long#MAX_VALUE} when there is none.
	 */
	public long nearestSq(int blockX, int blockZ, int limit) {
		if (limit < 0) throw new IllegalArgumentException("A distance bound cannot be negative");
		long i0 = Math.max(this.minX, Math.ceilDiv((long) blockX - limit, this.spacing));
		long i1 = Math.min(this.maxX, Math.floorDiv((long) blockX + limit, this.spacing));
		long j0 = Math.max(this.minZ, Math.ceilDiv((long) blockZ - limit, this.spacing));
		long j1 = Math.min(this.maxZ, Math.floorDiv((long) blockZ + limit, this.spacing));
		if (i0 > i1 || j0 > j1) return Long.MAX_VALUE;
		long best = Long.MAX_VALUE;
		long limitSq = (long) limit * limit;
		if (this.bits == null) {
			for (int index = this.firstColumn((int) i0); index < this.nodes.length; index++) {
				long node = this.nodes[index];
				int x = unpackX(node), z = unpackZ(node);
				if (x > i1) break;
				if (z < j0 || z > j1) continue;
				long dx = blockX - (long) x * this.spacing, dz = blockZ - (long) z * this.spacing;
				long distance = dx * dx + dz * dz;
				if (distance <= limitSq && distance < best) best = distance;
			}
			return best;
		}
		for (long j = j0; j <= j1; j++) {
			long dz = blockZ - j * this.spacing;
			long row = (j - this.minZ) * this.width - this.minX;
			for (long i = i0; i <= i1; i++) {
				if (!present(this.bits, row + i)) continue;
				long dx = blockX - i * this.spacing;
				long distance = dx * dx + dz * dz;
				if (distance <= limitSq && distance < best) best = distance;
			}
		}
		return best;
	}

	/** Only for contested coverage beyond the local clip. Squared block distances are exact within Minecraft's border. */
	double nearestSq(int blockX, int blockZ) {
		double best = Double.POSITIVE_INFINITY;
		for (long node : this.nodes) {
			double dx = blockX - (long) unpackX(node) * this.spacing, dz = blockZ - (long) unpackZ(node) * this.spacing;
			best = Math.min(best, dx * dx + dz * dz);
		}
		return best;
	}

	/** The nearest packed grid site; exact distance ties use signed site (x,z), not the landmass's canonical anchor. */
	long nearestSite(int blockX, int blockZ) {
		long nearest = this.nodes[0];
		double best = Double.POSITIVE_INFINITY;
		for (long node : this.nodes) {
			double dx = blockX - (long) unpackX(node) * this.spacing, dz = blockZ - (long) unpackZ(node) * this.spacing;
			double distance = dx * dx + dz * dz;
			if (distance < best || distance == best && compareSigned(node, nearest) < 0) {
				nearest = node;
				best = distance;
			}
		}
		return nearest;
	}

	private static int compareSigned(long a, long b) {
		int x = Integer.compare(unpackX(a), unpackX(b));
		return x != 0 ? x : Integer.compare(unpackZ(a), unpackZ(b));
	}

	private int firstColumn(int gridX) {
		int found = Arrays.binarySearch(this.nodes, pack(gridX, 0));
		return found < 0 ? -found - 1 : found;
	}

	private static boolean present(long[] bits, long bit) {
		return (bits[(int) (bit >>> 6)] >>> bit & 1L) != 0L;
	}

	/** The blocks within {@code radius} blocks of this mask, answered per block. */
	public Field field(int radius) {
		return new Field(this, radius);
	}

	/**
	 * "Within {@code radius} blocks of the mask", with every 256-block cell classed once: wholly inside, wholly outside, or
	 * mixed. Only blocks of mixed cells measure their distance.
	 */
	public static final class Field {
		private static final int UNKNOWN = 0, OUT = 1, IN = 2, MIXED = 3;
		private static final int PAGE_SHIFT = 5, PAGE_SIDE = 1 << PAGE_SHIFT;
		private final CoarseMask mask;
		private final int radius;
		private final int cellMinX, cellMinZ, cellsX, cellsZ;
		private final @Nullable byte[] classes;
		private final @Nullable SparsePages<AtomicIntegerArray> sparse;

		private Field(CoarseMask mask, int radius) {
			if (radius < 0) {
				throw new IllegalArgumentException("A distance bound cannot be negative");
			}
			this.mask = mask;
			this.radius = radius;
			this.cellMinX = cell((long) mask.minX * mask.spacing - radius);
			this.cellMinZ = cell((long) mask.minZ * mask.spacing - radius);
			this.cellsX = cell((long) mask.maxX * mask.spacing + radius) - this.cellMinX + 1;
			this.cellsZ = cell((long) mask.maxZ * mask.spacing + radius) - this.cellMinZ + 1;
			if (this.cellsX > MAX_DENSE_AREA / this.cellsZ) {
				this.classes = null;
				this.sparse = new SparsePages<>();
			} else {
				this.sparse = null;
				this.classes = new byte[this.cellsX * this.cellsZ];
				for (long node : mask.nodes) {
					long x = (long) unpackX(node) * mask.spacing, z = (long) unpackZ(node) * mask.spacing;
					for (int cz = cell(z - radius); cz <= cell(z + radius); cz++) {
						for (int cx = cell(x - radius); cx <= cell(x + radius); cx++) {
							int at = (cz - this.cellMinZ) * this.cellsX + cx - this.cellMinX;
							if (this.classes[at] == IN) continue;
							int found = this.classifySite(x, z, cx, cz);
							if (found != OUT) this.classes[at] = (byte) found;
						}
					}
				}
			}
		}

		private static int cell(long block) {
			return Math.clamp(block, Integer.MIN_VALUE, Integer.MAX_VALUE) >> 8;
		}

		private int classifySite(long x, long z, int cellX, int cellZ) {
			long lowX = (long) cellX * CELL_SIZE, highX = lowX + CELL_SIZE - 1;
			long lowZ = (long) cellZ * CELL_SIZE, highZ = lowZ + CELL_SIZE - 1;
			long nearX = Math.abs(x - Math.clamp(x, lowX, highX)), nearZ = Math.abs(z - Math.clamp(z, lowZ, highZ));
			long radiusSq = (long) this.radius * this.radius;
			if (nearX > this.radius || nearZ > this.radius || nearX * nearX + nearZ * nearZ > radiusSq) return OUT;
			long farX = Math.max(Math.abs(x - lowX), Math.abs(x - highX));
			long farZ = Math.max(Math.abs(z - lowZ), Math.abs(z - highZ));
			return farX <= this.radius && farZ <= this.radius && farX * farX + farZ * farZ <= radiusSq ? IN : MIXED;
		}

		private int sparseClass(int cellX, int cellZ) {
			var page = this.sparse.getOrCreate(cellX >> PAGE_SHIFT, cellZ >> PAGE_SHIFT, (x, z) -> new AtomicIntegerArray(PAGE_SIDE * PAGE_SIDE));
			int at = (cellZ & (PAGE_SIDE - 1)) * PAGE_SIDE + (cellX & (PAGE_SIDE - 1));
			int known = page.get(at);
			if (known != UNKNOWN) return known;
			long lowX = (long) cellX * CELL_SIZE - this.radius, highX = lowX + CELL_SIZE - 1 + 2L * this.radius;
			long lowZ = (long) cellZ * CELL_SIZE - this.radius, highZ = lowZ + CELL_SIZE - 1 + 2L * this.radius;
			long startX = Math.max(this.mask.minX, Math.ceilDiv(lowX, this.mask.spacing));
			int found = OUT;
			if (startX <= this.mask.maxX) {
				for (int index = this.mask.firstColumn((int) startX); index < this.mask.nodes.length; index++) {
					long node = this.mask.nodes[index];
					long x = (long) unpackX(node) * this.mask.spacing, z = (long) unpackZ(node) * this.mask.spacing;
					if (x > highX) break;
					if (z < lowZ || z > highZ) continue;
					int relation = this.classifySite(x, z, cellX, cellZ);
					if (relation == IN) { found = IN; break; }
					if (relation == MIXED) found = MIXED;
				}
			}
			page.set(at, found);
			return found;
		}

		public int radius() {
			return this.radius;
		}

		/** Whether block (blockX, blockZ) lies within the radius of the mask. */
		public boolean within(int blockX, int blockZ) {
			int cx = (blockX >> 8) - this.cellMinX, cz = (blockZ >> 8) - this.cellMinZ;
			if (cx < 0 || cz < 0 || cx >= this.cellsX || cz >= this.cellsZ) {
				return false;
			}
			int found = this.classes != null ? this.classes[cz * this.cellsX + cx] : this.sparseClass(blockX >> 8, blockZ >> 8);
			return found == IN || found == MIXED && this.mask.nearestSq(blockX, blockZ, this.radius) != Long.MAX_VALUE;
		}
	}
}
