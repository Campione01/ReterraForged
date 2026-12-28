package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;

/** One worker's cardinal path requests. A LAND witness uses the pre-shore
 * surface, so its height must never be published as a raw lattice value. */
final class OwnershipRequestBatch {
	private static final int SIZE = 256;
	// A 16 by 16 tile at pitch 12 or 24 fits even with both end margins.
	// Wider or scattered requests split at a path boundary. Each path fits by itself.
	private static final int SHIFT = 6, MASK = Long.SIZE - 1, ACROSS = 8, SIDE = ACROSS * Long.SIZE;
	private final long[] rows = new long[SIDE * SIDE / Long.SIZE], occupied = new long[Long.SIZE];
	private long squares;
	private int left, top;
	private final int[] locations = new int[SIZE], lanes = new int[SIZE], fromX = new int[SIZE], fromZ = new int[SIZE];
	private final int[] toX = new int[SIZE], toZ = new int[SIZE];
	private final boolean[] across = new boolean[SIZE], known = new boolean[SIZE];
	private final Cell[] cells = new Cell[SIZE];
	private final boolean[] dry = new boolean[SIZE];
	private final float[] xs = new float[SIZE], zs = new float[SIZE];
	private final TerrainBatch terrain;
	private int paths;

	OwnershipRequestBatch(Heightmap map, TerrainBatch terrain) {
		this.terrain = terrain;
		Arrays.setAll(this.cells, i -> map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample());
	}

	void path(int lane, int x, int z, int sx, int sz, boolean xFirst, boolean knownEndpoint) {
		if (x == sx && z == sz) return;
		lanes[paths] = lane;
		fromX[paths] = x;
		fromZ[paths] = z;
		toX[paths] = sx;
		toZ[paths] = sz;
		across[paths] = xFirst;
		known[paths++] = knownEndpoint;
	}

	private int window(int first) {
		// Align to the same noise squares for partial strips and complete tiles.
		left = Math.min(fromX[first], toX[first]) & ~MASK;
		top = Math.min(fromZ[first], toZ[first]) & ~MASK;
		int right = Math.max(fromX[first], toX[first]), bottom = Math.max(fromZ[first], toZ[first]);
		for (int p = first + 1; p < paths; p++) {
			int west = Math.min(left, Math.min(fromX[p], toX[p])) & ~MASK;
			int north = Math.min(top, Math.min(fromZ[p], toZ[p])) & ~MASK;
			right = Math.max(right, Math.max(fromX[p], toX[p]));
			bottom = Math.max(bottom, Math.max(fromZ[p], toZ[p]));
			if ((long) right - west >= SIDE || (long) bottom - north >= SIDE) return p;
			left = west;
			top = north;
		}
		return paths;
	}

	// One bit per requested block. Adjacent paths can ask for a whole common leg.
	private boolean walk(int p, boolean checking) {
		int x = fromX[p], z = fromZ[p], sx = toX[p], sz = toZ[p];
		while (x != sx || z != sz) {
			if (x != sx && (across[p] || z == sz)) x += Integer.compare(sx, x);
			else z += Integer.compare(sz, z);
			if (known[p] && x == sx && z == sz) break;
			int dx = x - left, dz = z - top;
			int square = (dz >> SHIFT) * ACROSS + (dx >> SHIFT);
			int row = (square << SHIFT) + (dz & MASK);
			long bit = 1L << (dx & MASK);
			if (checking) {
				if ((rows[row] & bit) != 0) return true;
			} else {
				squares |= 1L << square;
				occupied[square] |= 1L << (dz & MASK);
				rows[row] |= bit;
			}
		}
		return false;
	}

	void resolve(boolean[] wet, BooleanSupplier cancelled) {
		for (int first = 0, end; first < paths; first = end) {
			end = window(first);
			for (int p = first; p < end; p++) walk(p, false);
			if (survey(cancelled)) {
				for (int p = first; p < end; p++) if (walk(p, true)) wet[lanes[p]] = true;
				Arrays.fill(rows, 0L);
			}
		}
		paths = 0;
	}

	// Read in 64-block squares for the terrain noise lanes. A consumed row holds only wet answers.
	private boolean survey(BooleanSupplier cancelled) {
		boolean hit = false;
		int n = 0;
		for (; squares != 0; squares &= squares - 1) {
			int square = Long.numberOfTrailingZeros(squares);
			int west = left + (square % ACROSS << SHIFT);
			int north = top + (square / ACROSS << SHIFT);
			long lines = occupied[square];
			occupied[square] = 0;
			for (; lines != 0; lines &= lines - 1) {
				int z = Long.numberOfTrailingZeros(lines);
				int row = (square << SHIFT) + z;
				long columns = rows[row];
				rows[row] = 0;
				for (; columns != 0; columns &= columns - 1) {
					int x = Long.numberOfTrailingZeros(columns);
					cells[n].reset();
					xs[n] = west + x;
					zs[n] = north + z;
					locations[n++] = (row << SHIFT) + x;
					if (n == SIZE) {
						hit |= flush(n, cancelled);
						n = 0;
					}
				}
			}
		}
		if (n > 0) hit |= flush(n, cancelled);
		return hit;
	}

	private boolean flush(int n, BooleanSupplier cancelled) {
		LatticeSampler.checkCancelled(cancelled);
		terrain.ownership(cells, xs, zs, n, dry);
		boolean hit = false;
		for (int i = 0; i < n; i++) {
			if (dry[i]) continue;
			int at = locations[i];
			rows[at >> SHIFT] |= 1L << (at & MASK);
			hit = true;
		}
		return hit;
	}
}
