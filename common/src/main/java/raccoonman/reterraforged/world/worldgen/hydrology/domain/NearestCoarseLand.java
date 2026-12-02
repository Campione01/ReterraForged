package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;

/**
 * Exact nearest coarse LAND queries. One resolve/coordinator owns an instance; it is not thread-safe or reentrant. An instance
 * either keeps its own memo of the terrain it sampled, or asks a {@link GridLand} that keeps one for it (the world's shared LAND
 * bits), and then retains nothing itself.
 */
public final class NearestCoarseLand {
	/** LAND at a node of the instance's grid; the implementation owns whatever memo it reads. */
	@FunctionalInterface
	public interface GridLand { boolean land(int gridX, int gridZ); }

	private static final int CACHE_LIMIT = 262_144;
	private static final byte SEA = 1, LAND = 2;
	private final int spacing;
	private final int minGrid, maxGrid;
	private final @org.jetbrains.annotations.Nullable TerrainSurfaceSampler sampler;
	private final @org.jetbrains.annotations.Nullable GridLand land;
	private final BooleanSupplier cancelled;
	private final TerrainSurfaceSampler.Sample scratch = new TerrainSurfaceSampler.Sample();
	private final @org.jetbrains.annotations.Nullable Long2ByteOpenHashMap terrain;
	private int queryX, queryZ, bestX, bestZ, bestCarry;
	private long bestSquare;
	private boolean bounded, found;

	public NearestCoarseLand(int spacing, TerrainSurfaceSampler sampler, BooleanSupplier cancelled) {
		this(spacing, Objects.requireNonNull(sampler), null, cancelled);
	}

	/** Searches that read LAND through {@code land} and keep no memo of their own. */
	public static NearestCoarseLand over(int spacing, GridLand land, BooleanSupplier cancelled) {
		return new NearestCoarseLand(spacing, null, Objects.requireNonNull(land), cancelled);
	}

	private NearestCoarseLand(int spacing, @org.jetbrains.annotations.Nullable TerrainSurfaceSampler sampler, @org.jetbrains.annotations.Nullable GridLand land,
		BooleanSupplier cancelled) {
		if (spacing <= 0) throw new IllegalArgumentException("Coarse spacing must be positive");
		this.spacing = spacing;
		this.minGrid = (int) Math.ceilDiv((long) Integer.MIN_VALUE, spacing);
		this.maxGrid = Math.floorDiv(Integer.MAX_VALUE, spacing);
		this.sampler = sampler;
		this.land = land;
		this.terrain = land == null ? new Long2ByteOpenHashMap(64) : null;
		this.cancelled = Objects.requireNonNull(cancelled);
	}

	/** Nodes outside the representable int block coordinates are not sampled and return false. */
	public boolean isLand(int gridX, int gridZ) {
		checkCancelled();
		if (gridX < this.minGrid || gridX > this.maxGrid || gridZ < this.minGrid || gridZ > this.maxGrid) return false;
		if (this.land != null) return this.land.land(gridX, gridZ);
		long key = HydrologyDomainDescriptor.pack(gridX, gridZ);
		byte kind = this.terrain.get(key);
		if (kind == 0) {
			this.sampler.sample((int) ((long) gridX * this.spacing), (int) ((long) gridZ * this.spacing), this.scratch);
			kind = this.scratch.land() ? LAND : SEA;
			// Review B M3: a full cache starts over instead of ceasing to cache, so a long session never loses its memo.
			if (this.terrain.size() >= CACHE_LIMIT) this.terrain.clear();
			this.terrain.put(key, kind);
		}
		return kind == LAND;
	}

	/**
	 * Returns packed coarse-grid coordinates, with no distance cap.
	 * @throws NoSuchElementException if the entire representable coarse grid has no LAND
	 */
	public long nearest(int blockX, int blockZ) {
		begin(blockX, blockZ, false, 0);
		search();
		if (!this.found) throw new NoSuchElementException("No coarse LAND within representable block coordinates");
		return HydrologyDomainDescriptor.pack(this.bestX, this.bestZ);
	}

	/** A valid coarse LAND witness bounds the search but cannot change its answer. */
	public long nearest(int blockX, int blockZ, long knownLand) {
		begin(blockX, blockZ, false, 0);
		int x = HydrologyDomainDescriptor.unpackX(knownLand), z = HydrologyDomainDescriptor.unpackZ(knownLand);
		if (!isLand(x, z)) throw new IllegalArgumentException("The nearest-land witness must be a representable coarse LAND node");
		long xSquare = squareDifference((int) ((long) x * this.spacing), blockX);
		long square = xSquare + squareDifference((int) ((long) z * this.spacing), blockZ);
		accept(x, z, square, Long.compareUnsigned(square, xSquare) < 0 ? 1 : 0);
		search();
		return HydrologyDomainDescriptor.pack(this.bestX, this.bestZ);
	}

	/** The disk includes its exact radius; an empty disk has no sentinel node. */
	public OptionalLong nearestWithin(int blockX, int blockZ, int radiusBlocks) {
		if (radiusBlocks < 0) throw new IllegalArgumentException("Search radius must not be negative");
		begin(blockX, blockZ, true, radiusBlocks);
		search();
		return this.found ? OptionalLong.of(HydrologyDomainDescriptor.pack(this.bestX, this.bestZ)) : OptionalLong.empty();
	}

	public static int compareSigned(long a, long b) {
		int x = Integer.compare(HydrologyDomainDescriptor.unpackX(a), HydrologyDomainDescriptor.unpackX(b));
		return x != 0 ? x : Integer.compare(HydrologyDomainDescriptor.unpackZ(a), HydrologyDomainDescriptor.unpackZ(b));
	}

	/** Tests distance only, not terrain. Unrepresentable coarse nodes are outside every supported disk. */
	public static boolean within(long gridNode, int spacing, int blockX, int blockZ, int radiusBlocks) {
		if (spacing <= 0 || radiusBlocks < 0) throw new IllegalArgumentException("Invalid coarse spacing or radius");
		long x = (long) HydrologyDomainDescriptor.unpackX(gridNode) * spacing;
		long z = (long) HydrologyDomainDescriptor.unpackZ(gridNode) * spacing;
		if (x < Integer.MIN_VALUE || x > Integer.MAX_VALUE || z < Integer.MIN_VALUE || z > Integer.MAX_VALUE) return false;
		long xSquare = squareDifference((int) x, blockX);
		long square = xSquare + squareDifference((int) z, blockZ);
		return Long.compareUnsigned(square, xSquare) >= 0 && Long.compareUnsigned(square, (long) radiusBlocks * radiusBlocks) <= 0;
	}

	private void begin(int blockX, int blockZ, boolean bounded, int radius) {
		checkCancelled();
		this.queryX = blockX;
		this.queryZ = blockZ;
		this.bounded = bounded;
		this.found = false;
		this.bestCarry = 0;
		this.bestSquare = (long) radius * radius;
	}

	private void search() {
		long centerX = nearestGrid(this.queryX), centerZ = nearestGrid(this.queryZ);
		consider(centerX, centerZ);
		for (long ring = 1;; ring++) {
			checkCancelled();
			long west = centerX - ring, east = centerX + ring;
			long north = centerZ - ring, south = centerZ + ring;
			// Each omitted side's axis distance bounds that side and all farther rings; equality must retain signed-order ties.
			boolean scanWest = west >= this.minGrid && axisCanWin(west, this.queryX);
			boolean scanEast = east <= this.maxGrid && axisCanWin(east, this.queryX);
			boolean scanNorth = north >= this.minGrid && axisCanWin(north, this.queryZ);
			boolean scanSouth = south <= this.maxGrid && axisCanWin(south, this.queryZ);
			if (!scanWest && !scanEast && !scanNorth && !scanSouth) return;
			if (scanNorth || scanSouth) {
				for (long x = Math.max(west, this.minGrid); x <= Math.min(east, this.maxGrid); x++) {
					if (scanNorth) consider(x, north);
					if (scanSouth) consider(x, south);
				}
			}
			if (scanWest || scanEast) {
				for (long z = Math.max(north + 1, this.minGrid); z <= Math.min(south - 1, this.maxGrid); z++) {
					if (scanWest) consider(west, z);
					if (scanEast) consider(east, z);
				}
			}
		}
	}

	private long nearestGrid(int block) {
		return Math.clamp(Math.floorDiv((long) block + this.spacing / 2, this.spacing), this.minGrid, this.maxGrid);
	}

	private boolean axisCanWin(long grid, int block) {
		return !this.bounded && !this.found || this.bestCarry != 0
			|| Long.compareUnsigned(squareDifference((int) (grid * this.spacing), block), this.bestSquare) <= 0;
	}

	private void consider(long gridX, long gridZ) {
		checkCancelled();
		int x = (int) gridX, z = (int) gridZ;
		long xSquare = squareDifference((int) (gridX * this.spacing), this.queryX);
		long square = xSquare + squareDifference((int) (gridZ * this.spacing), this.queryZ);
		// Each square fits unsigned 64 bits; their sum needs one additional carry bit.
		int carry = Long.compareUnsigned(square, xSquare) < 0 ? 1 : 0;
		if (this.bounded || this.found) {
			int compared = carry == this.bestCarry ? Long.compareUnsigned(square, this.bestSquare) : Integer.compare(carry, this.bestCarry);
			if (compared > 0 || compared == 0 && this.found && (x > this.bestX || x == this.bestX && z >= this.bestZ)) return;
		}
		if (isLand(x, z)) accept(x, z, square, carry);
	}

	private void accept(int x, int z, long square, int carry) {
		this.bestX = x;
		this.bestZ = z;
		this.bestSquare = square;
		this.bestCarry = carry;
		this.found = true;
	}

	private static long squareDifference(int a, int b) {
		long difference = (long) a - b;
		return difference * difference;
	}

	private void checkCancelled() {
		if (Thread.currentThread().isInterrupted() || this.cancelled.getAsBoolean()) {
			throw new CancellationException("Nearest coarse LAND search was cancelled");
		}
	}
}
