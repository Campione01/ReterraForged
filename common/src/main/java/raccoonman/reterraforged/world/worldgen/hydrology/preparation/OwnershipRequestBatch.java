package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

import it.unimi.dsi.fastutil.longs.LongArrays;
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
	private final long[] coordinates = new long[LIMIT], lanes = new long[LIMIT];
	private final int[] ends = new int[SIZE];
	private final Cell[] cells = new Cell[SIZE];
	private final float[] xs = new float[SIZE], zs = new float[SIZE];
	private final Heightmap map;
	private final TerrainBatch terrain;
	private int count;

	OwnershipRequestBatch(Heightmap map, TerrainBatch terrain) {
		this.map = map;
		this.terrain = terrain;
		Arrays.setAll(this.cells, i -> map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample());
	}

	void path(int lane, int x, int z, int sx, int sz, boolean xFirst, boolean knownEndpoint) {
		while (x != sx || z != sz) {
			if (x != sx && (xFirst || z == sz)) x += Integer.compare(sx, x);
			else z += Integer.compare(sz, z);
			if (knownEndpoint && x == sx && z == sz) break;
			// Keep every destination even when paths overlap.
			this.coordinates[this.count] = key(x, z);
			this.lanes[this.count++] = lane;
		}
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
		LongArrays.quickSort(this.coordinates, this.lanes, 0, this.count);
		for (int start = 0; start < this.count;) {
			LatticeSampler.checkCancelled(cancelled);
			int n = 0, next = start;
			while (n < SIZE && next < this.count) {
				long coordinate = this.coordinates[next++];
				this.cells[n].reset();
				this.xs[n] = blockX(coordinate);
				this.zs[n] = blockZ(coordinate);
				while (next < this.count && this.coordinates[next] == coordinate) next++;
				this.ends[n++] = next;
			}
			this.terrain.surface(this.cells, this.xs, this.zs, n);
			this.map.finishSeabed(this.cells, n);
			for (int i = 0; i < n; i++) {
				Cell cell = this.cells[i];
				if (!(cell.continentEdge > this.map.controlPoints().shallowOcean && cell.height > this.map.levels().water)) {
					for (int j = start; j < this.ends[i]; j++) wet[(int) this.lanes[j]] = true;
				}
				start = this.ends[i];
			}
		}
		this.count = 0;
	}
}
