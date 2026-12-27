package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;


/** One worker's cardinal path requests. A LAND witness uses the pre-shore
 * surface, so its height must never be published as a raw lattice value. */
final class OwnershipRequestBatch {
	private static final int SIZE = 256;
	// Requests are sorted by squares of this side first, so that the lanes of a batch share most of their noise cells.
	private static final int SQUARE_SHIFT = 6, SQUARE_MASK = (1 << SQUARE_SHIFT) - 1;
	// Near Integer.MAX_VALUE the nearest representable anchor can be 15 blocks away per axis.
	private static final int LIMIT = SIZE * 2 * (CanonicalLandmassResolver.CONNECTION_SPACING - 1);
	private final long[] coordinates = new long[LIMIT];
	private final int[] ends = new int[SIZE], lanes = new int[SIZE], fromX = new int[SIZE], fromZ = new int[SIZE];
	private final int[] toX = new int[SIZE], toZ = new int[SIZE];
	private final boolean[] across = new boolean[SIZE], known = new boolean[SIZE];
	private final Cell[] cells = new Cell[SIZE];
	private final boolean[] dry = new boolean[SIZE];
	private final float[] xs = new float[SIZE], zs = new float[SIZE];
	private final TerrainBatch terrain;
	private int count, paths;

	OwnershipRequestBatch(Heightmap map, TerrainBatch terrain) {
		this.terrain = terrain;
		Arrays.setAll(this.cells, i -> map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample());
	}

	void path(int lane, int x, int z, int sx, int sz, boolean xFirst, boolean knownEndpoint) {
		int before = count;
		walk(x, z, sx, sz, xFirst, knownEndpoint, 0);
		if (count == before) return;
		lanes[paths] = lane;
		fromX[paths] = x;
		fromZ[paths] = z;
		toX[paths] = sx;
		toZ[paths] = sz;
		across[paths] = xFirst;
		known[paths++] = knownEndpoint;
	}

	/** Queue the path, or intersect it with the sorted wet destinations from the same survey. */
	private boolean walk(int x, int z, int sx, int sz, boolean xFirst, boolean knownEndpoint, int hits) {
		while (x != sx || z != sz) {
			if (x != sx && (xFirst || z == sz)) x += Integer.compare(sx, x);
			else z += Integer.compare(sz, z);
			if (knownEndpoint && x == sx && z == sz) break;
			long at = key(x, z);
			if (hits == 0) coordinates[count++] = at;
			else if (at >= coordinates[0] && at <= coordinates[hits - 1] && Arrays.binarySearch(coordinates, 0, hits, at) >= 0) return true;
		}
		return false;
	}

	private static long key(int x, int z) {
		return (long) (z >> SQUARE_SHIFT) << 32 + SQUARE_SHIFT
			| (x >> SQUARE_SHIFT & 0xffffffffL >>> SQUARE_SHIFT) << 2 * SQUARE_SHIFT
			| (z & SQUARE_MASK) << SQUARE_SHIFT | x & SQUARE_MASK;
	}

	private static int blockX(long key) {
		return (int) (key >> 2 * SQUARE_SHIFT) << SQUARE_SHIFT | (int) key & SQUARE_MASK;
	}

	private static int blockZ(long key) {
		return (int) (key >> 32 + SQUARE_SHIFT) << SQUARE_SHIFT | (int) key >> SQUARE_SHIFT & SQUARE_MASK;
	}

	/** Only a witnessed wet point can disprove a queued path. */
	void resolve(boolean[] wet, BooleanSupplier cancelled) {
		if (this.count == 0) return;
		Arrays.sort(this.coordinates, 0, this.count);
		int hits = 0;
		for (int next = 0; next < this.count;) {
			LatticeSampler.checkCancelled(cancelled);
			int n = 0;
			while (n < SIZE && next < this.count) {
				long coordinate = this.coordinates[next++];
				this.cells[n].reset();
				this.xs[n] = blockX(coordinate);
				this.zs[n] = blockZ(coordinate);
				while (next < this.count && this.coordinates[next] == coordinate) next++;
				this.ends[n++] = next - 1;
			}
			this.terrain.ownership(this.cells, this.xs, this.zs, n, this.dry);
			for (int i = 0; i < n; i++) {
				// At most one hit per group. The consumed prefix always has room.
				if (!dry[i]) coordinates[hits++] = coordinates[ends[i]];
			}
		}
		if (hits != 0) {
			for (int p = 0; p < paths; p++) {
				if (walk(fromX[p], fromZ[p], toX[p], toZ[p], across[p], known[p], hits)) wet[lanes[p]] = true;
			}
		}
		this.count = paths = 0;
	}
}
