package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.FINE_SPACING;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.MAX_GRID;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.MIN_GRID;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Limits;

/**
 * Closes one LAND region of the 16-block grid tile by tile, on rows of 32 bits. It finds the nodes a search node by node finds and samples no
 * other node: its LAND nodes and the nodes beside them. The flooding thread owns all of its state; a sampling pool only stores LAND bits
 * ahead of it ({@link LandGrid}), which changes neither the region nor the counts, and the flood never waits for it.
 */
final class LandTileFlood {
	/** What the flood asks its owner, always on the flooding thread. */
	interface Owner {
		/** Before each tile and each sample: throws when the flood has to stop. */
		void stopIfAsked();
		/** The region reaches LAND in the tile of this node, once per tile. */
		void claim(int gridX, int gridZ);
		/** The LAND nodes found so far and the tiles opened for them; neither ever shrinks. */
		void grown(int land, int tiles);
	}

	private static final int SIDE = LandGrid.SIDE, SHIFT = LandGrid.SHIFT;
	private static final int MIN_TILE = MIN_GRID >> SHIFT, MAX_TILE = MAX_GRID >> SHIFT;
	/** The columns of a row that lie on the 256-block grid; its rows are the multiples of the same ratio. */
	private static final int COARSE_COLUMNS = 1 | 1 << GeodesicLandRegion.RATIO;

	/** Samples the flooding thread takes in one tile before it looks at the tiles the pool has finished. */
	private static final int OWN_SAMPLES = 256;

	/** A cell with its rows, its places in the map (which doubles), the queue and the storage order, and its columns while nodes are listed. */
	private static final long CELL_BYTES = 400;

	static final class Cell {
		final int tx, tz;
		final LandGrid.Tile tile;
		// One bit per eight-by-eight square. Proofs are local to the flood, only touched sites reach the grid.
		int surveyed, dry, submerged;
		/** The region's nodes: row z of the tile, bit x. */
		private final int[] reached = new int[SIDE];
		/** The nodes the region touches from the tiles around: rows z = 0 and 31 by x, columns x = 0 and 31 by z. */
		private int north, south, west, east;
		private int land, classified;
		private boolean waiting, claimed;

		Cell(int tx, int tz, LandGrid.Tile tile) { this.tx = tx; this.tz = tz; this.tile = tile; }

		int entered(int z) {
			return (z == 0 ? this.north : 0) | (z == SIDE - 1 ? this.south : 0) | this.west >>> z & 1 | (this.east >>> z & 1) << SIDE - 1;
		}
	}

	private final LandGrid grid;
	private final TerrainSurfaceSampler local;
	private final @Nullable TerrainSurfaceSampler terrain;
	private final Limits limits;
	private final Owner owner;
	private final Long2ObjectOpenHashMap<Cell> cells = new Long2ObjectOpenHashMap<>();
	private final ArrayDeque<Cell> waiting = new ArrayDeque<>();
	private final TerrainSurfaceSampler.Sample scratch = new TerrainSurfaceSampler.Sample();
	private final int[] known = new int[SIDE], open = new int[SIDE], missing = new int[SIDE];
	private @Nullable FloodSamples batch;
	private int land, classified;
	private int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

	/** A player lookup with its own checkpoint supplies only the local sampler, never a sampler for the pool. */
	LandTileFlood(LandGrid grid, TerrainSurfaceSampler local, @Nullable TerrainSurfaceSampler terrain, Limits limits, Owner owner) {
		this.grid = grid;
		this.local = local;
		this.terrain = terrain;
		this.limits = limits;
		this.owner = owner;
	}

	/** Floods from a LAND node. False when the region exceeds a limit: the flood is then unfinished and good for nothing. */
	boolean close(int seedX, int seedZ) {
		var seed = cell(seedX >> SHIFT, seedZ >> SHIFT);
		int x = seedX & SIDE - 1, z = seedZ & SIDE - 1;
		seed.reached[z] = 1 << x;
		enqueue(seed);
		this.batch = FloodSamples.of(this.local, this.terrain);
		while (!this.waiting.isEmpty()) {
			this.owner.stopIfAsked();
			boolean byRows = this.batch != null && (this.terrain == null || this.grid.pool() == null);
			boolean moved = false;
			for (int left = this.waiting.size(); left > 0; left--) {
				var cell = this.waiting.removeFirst();
				cell.waiting = false;
				boolean blocked = advance(cell);
				if (exceeded()) return false;
				if (blocked) {
					enqueue(cell);
					if (byRows) this.batch.read(cell, this.missing, this.owner);
				} else moved = true;
			}
			// Without a sampling pool, gather the exposed rows across the whole frontier before advancing again.
			if (byRows) {
				this.batch.flush();
				continue;
			}
			offerWaiting();
			if (!moved && !sampleOne()) return false;
		}
		return true;
	}

	long releaseSamples() {
		long count = this.batch == null ? 0 : this.batch.samples;
		this.batch = null;
		return count;
	}

	/** Workspace of a flood over so many tiles, without the tiles' LAND bits, which the grid keeps. */
	static long workspaceBytes(int tiles) { return 1024L + CELL_BYTES * tiles; }

	int tiles() { return this.cells.size(); }
	int land() { return this.land; }
	/** The region's LAND nodes and every representable node beside one. */
	int classified() { return this.classified; }
	int minX() { return this.minX; }
	int minZ() { return this.minZ; }
	int maxX() { return this.maxX; }
	int maxZ() { return this.maxZ; }

	int coarseNodes() {
		int count = 0;
		for (var cell : this.cells.values()) {
			for (int z = 0; z < SIDE; z += GeodesicLandRegion.RATIO) count += Integer.bitCount(cell.reached[z] & COARSE_COLUMNS);
		}
		return count;
	}

	/** The LAND nodes in the order a region stores them: x ascending, then z in unsigned order. */
	long[] nodes() {
		List<Cell> order = new ArrayList<>(this.cells.size());
		for (var cell : this.cells.values()) if (cell.land > 0) order.add(cell);
		order.sort((a, b) -> a.tx != b.tx ? Integer.compare(a.tx, b.tx) : Integer.compareUnsigned(a.tz, b.tz));
		long[] nodes = new long[this.land];
		int count = 0;
		int[] columns = new int[SIDE];
		for (int from = 0, to; from < order.size(); from = to) {
			int tx = order.get(from).tx;
			for (to = from + 1; to < order.size() && order.get(to).tx == tx;) to++;
			this.owner.stopIfAsked();
			if (columns.length < (to - from) * SIDE) columns = new int[(to - from) * SIDE];
			for (int i = from; i < to; i++) transpose(order.get(i).reached, columns, (i - from) * SIDE);
			for (int x = 0; x < SIDE; x++) for (int i = from; i < to; i++) {
				long first = GeodesicLandRegion.pack(tx * SIDE + x, order.get(i).tz * SIDE);
				for (int bits = columns[(i - from) * SIDE + x]; bits != 0; bits &= bits - 1) nodes[count++] = first + Integer.numberOfTrailingZeros(bits);
			}
		}
		return nodes;
	}

	/** Bit x of row z becomes bit z of {@code to[at + x]}. */
	static void transpose(int[] rows, int[] to, int at) {
		System.arraycopy(rows, 0, to, at, SIDE);
		for (int half = SIDE / 2, mask = 0x0000_FFFF; half != 0; half >>= 1, mask ^= mask << half) {
			for (int row = 0; row < SIDE; row = row + half + 1 & ~half) {
				int swap = (to[at + row] >>> half ^ to[at + row + half]) & mask;
				to[at + row] ^= swap << half;
				to[at + row + half] ^= swap;
			}
		}
	}

	private boolean exceeded() {
		int extent = this.limits.maxExtentBlocks();
		return this.classified > this.limits.maxFineRegionNodes()
			|| this.land > 0 && ((long) (this.maxX - this.minX) * FINE_SPACING > extent || (long) (this.maxZ - this.minZ) * FINE_SPACING > extent);
	}

	private void enqueue(Cell cell) {
		if (cell.waiting) return;
		cell.waiting = true;
		this.waiting.addLast(cell);
	}

	private Cell cell(int tx, int tz) {
		long key = GeodesicLandRegion.pack(tx, tz);
		var cell = this.cells.get(key);
		if (cell == null) this.cells.put(key, cell = new Cell(tx, tz, this.grid.open(tx, tz, this.terrain)));
		return cell;
	}

	/** Gives the pool the waiting tiles it has not taken yet, oldest first, while it has room. */
	private void offerWaiting() {
		for (var cell : this.waiting) if (!this.grid.offer(cell.tile, this.terrain)) return;
	}

	/** Samples on this thread: in a tile no worker is in, or else a little of one, from the other end than the worker's. */
	private boolean sampleOne() {
		// Without a pool nothing changes meanwhile, so the tile is finished; with one, tiles that became ready are not left lying for long.
		int most = this.grid.pool() == null ? Integer.MAX_VALUE : OWN_SAMPLES;
		for (var cell : this.waiting) {
			if (!cell.tile.takeOver()) continue;
			// It stays among the waiting: the next round looks at it again.
			for (int taken = 0; taken < most && advance(cell);) {
				if (exceeded()) return false;
				taken += sampleMissing(cell, false);
			}
			return !exceeded();
		}
		var cell = this.waiting.getFirst();
		if (advance(cell)) sampleMissing(cell, true);
		return !exceeded();
	}

	private int sampleMissing(Cell cell, boolean backwards) {
		if (this.batch != null && !backwards) {
			int taken = this.batch.read(cell, this.missing, this.owner);
			this.batch.flush();
			return taken;
		}
		int taken = 0;
		for (int i = 0; i < SIDE; i++) {
			int z = backwards ? SIDE - 1 - i : i;
			for (int bits = this.missing[z]; bits != 0;) {
				int x = backwards ? SIDE - 1 - Integer.numberOfLeadingZeros(bits) : Integer.numberOfTrailingZeros(bits);
				bits &= ~(1 << x);
				if (cell.tile.known(z << SHIFT | x)) continue;
				this.owner.stopIfAsked();
				this.grid.sample(cell.tile, z << SHIFT | x, this.local, this.scratch);
				taken++;
			}
		}
		return taken;
	}

	/**
	 * Takes the region as far through the tile as the stored bits allow and hands what it reaches at the border to the tiles around. True while
	 * the region touches nodes nobody has sampled; {@link #missing} then holds them.
	 */
	private boolean advance(Cell cell) {
		cell.tile.rows(this.known, this.open);
		int[] reached = cell.reached;
		for (int z = 0; z < SIDE; z++) {
			this.open[z] &= this.known[z];
			reached[z] |= cell.entered(z) & this.open[z];
		}
		fill(reached, this.open);
		int land = 0, classified = 0, west = 0, east = 0, union = 0, unsampled = 0, first = -1, last = -1;
		for (int z = 0; z < SIDE; z++) {
			int row = reached[z];
			int touched = row | row << 1 | row >>> 1 | (z == 0 ? 0 : reached[z - 1]) | (z == SIDE - 1 ? 0 : reached[z + 1]) | cell.entered(z);
			this.missing[z] = touched & ~this.known[z];
			unsampled |= this.missing[z];
			classified += Integer.bitCount(touched);
			if (row == 0) continue;
			land += Integer.bitCount(row);
			union |= row;
			west |= (row & 1) << z;
			east |= (row >>> SIDE - 1) << z;
			if (first < 0) first = z;
			last = z;
		}
		if (land > 0 && !cell.claimed) {
			this.owner.claim(cell.tx * SIDE, cell.tz * SIDE);
			cell.claimed = true;
		}
		if (land != cell.land) {
			this.minX = Math.min(this.minX, cell.tx * SIDE + Integer.numberOfTrailingZeros(union));
			this.maxX = Math.max(this.maxX, cell.tx * SIDE + SIDE - 1 - Integer.numberOfLeadingZeros(union));
			this.minZ = Math.min(this.minZ, cell.tz * SIDE + first);
			this.maxZ = Math.max(this.maxZ, cell.tz * SIDE + last);
		}
		if (land != cell.land || classified != cell.classified) {
			this.land += land - cell.land;
			this.classified += classified - cell.classified;
			cell.land = land;
			cell.classified = classified;
			this.owner.grown(this.land, this.cells.size());
		}
		if (reached[0] != 0 && cell.tz > MIN_TILE) {
			var next = cell(cell.tx, cell.tz - 1);
			if ((reached[0] & ~next.south) != 0) { next.south |= reached[0]; enqueue(next); }
		}
		if (reached[SIDE - 1] != 0 && cell.tz < MAX_TILE) {
			var next = cell(cell.tx, cell.tz + 1);
			if ((reached[SIDE - 1] & ~next.north) != 0) { next.north |= reached[SIDE - 1]; enqueue(next); }
		}
		if (west != 0 && cell.tx > MIN_TILE) {
			var next = cell(cell.tx - 1, cell.tz);
			if ((west & ~next.east) != 0) { next.east |= west; enqueue(next); }
		}
		if (east != 0 && cell.tx < MAX_TILE) {
			var next = cell(cell.tx + 1, cell.tz);
			if ((east & ~next.west) != 0) { next.west |= east; enqueue(next); }
		}
		return unsampled != 0;
	}

	/** Extends the reached bits through the open ones, 4-connected, until nothing changes. */
	private static void fill(int[] reached, int[] open) {
		boolean again;
		do {
			again = false;
			for (int z = 0, above = 0; z < SIDE; z++) above = reached[z] = along(reached[z] | above & open[z], open[z]);
			for (int z = SIDE - 1, below = 0; z >= 0; z--) {
				int row = along(reached[z] | below & open[z], open[z]);
				again |= row != reached[z];
				below = reached[z] = row;
			}
		} while (again);
	}

	/** Every open bit whose run of open bits holds a reached one. */
	private static int along(int reached, int open) {
		if (reached == 0 || reached == open) return reached;
		int up = reached, down = reached, through = open;
		for (int step = 1; step < SIDE; step <<= 1) {
			up |= through & up << step;
			through &= through << step;
		}
		through = open;
		for (int step = 1; step < SIDE; step <<= 1) {
			down |= through & down >>> step;
			through &= through >>> step;
		}
		return up | down;
	}
}
