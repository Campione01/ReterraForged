package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;

/**
 * Stores the 16-grid LAND bits that serial region floods are about to read. A flood reads each LAND node of its region and
 * their four neighbours; the workers read the same nodes first, one 32 by 32 tile per task, in rounds that follow the land
 * across tile edges. Nothing is decided here: the regions, their owners, a refusal and their order still come from the flood,
 * which samples whatever is missing.
 */
final class LandBitPrefetch {
	private static final int FINE = CanonicalLandmassResolver.CONNECTION_SPACING;
	private static final int SHIFT = GeodesicLandRegions.LandBits.TILE_SHIFT, SIDE = 1 << SHIFT, MASK = SIDE - 1, WORDS = SIDE * SIDE / Long.SIZE;
	private static final int MIN_NODE = Integer.MIN_VALUE / FINE, MAX_NODE = Integer.MAX_VALUE / FINE;
	/** Tiles read for all unknown regions together. Their bits count in the admission of whichever region is flooded first. */
	static final int SHARED_TILES = 1024;
	/** Tiles read for the region that is flooded next: the largest one a flood may close, twice over for coasts that fill a tile in part. */
	static final int REGION_TILES = 2 * CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes() / (SIDE * SIDE);
	/** Two bit sets with their headers, the tile, its map and round entries. */
	static final long TILE_BYTES = 512;

	private static final class Tile {
		final int x, z;
		final long[] pending = new long[WORDS], seen = new long[WORDS];
		/** Nodes entered across the west, east, north and south edge, by row or column. */
		int west, east, north, south;
		boolean queued;

		Tile(int x, int z) {
			this.x = x;
			this.z = z;
		}

		void enter(int bit) { this.pending[bit >>> 6] |= 1L << bit; }

		boolean hasWork() {
			for (int i = 0; i < WORDS; i++) if ((this.pending[i] & ~this.seen[i]) != 0) return true;
			return false;
		}
	}

	private final CanonicalLandmassResolver.SharedCache cache;
	private final TerrainSurfaceSampler terrain;
	private final int maxTiles;
	private final Long2ObjectOpenHashMap<Tile> tiles = new Long2ObjectOpenHashMap<>();
	private List<Tile> round = new ArrayList<>();
	private boolean cut;

	/** The terrain is the owner scope's own and safe on any thread. Land beyond maxTiles is left to its flood. */
	LandBitPrefetch(CanonicalLandmassResolver.SharedCache cache, TerrainSurfaceSampler terrain, int maxTiles) {
		this.cache = cache;
		this.terrain = terrain;
		this.maxTiles = maxTiles;
	}

	/** A LAND block on the 16-grid whose region is not known yet. */
	void start(int blockX, int blockZ) {
		int gx = blockX / FINE, gz = blockZ / FINE;
		this.enter(gx >> SHIFT, gz >> SHIFT, (gz & MASK) << SHIFT | gx & MASK);
	}

	/** False when land was left out for want of a tile. */
	boolean run(RowParallel rows) {
		while (!this.round.isEmpty()) {
			var work = this.round;
			this.round = new ArrayList<>();
			for (Tile tile : work) tile.queued = false;
			rows.forTasks(work.size(), i -> this.fill(work.get(i)));
			for (Tile tile : work) this.leave(tile);
		}
		return !this.cut;
	}

	private void enter(int tx, int tz, int bit) {
		long key = (long) tx << 32 | tz & 0xffffffffL;
		Tile tile = this.tiles.get(key);
		if (tile == null) {
			if (this.tiles.size() == this.maxTiles) {
				this.cut = true;
				return;
			}
			this.tiles.put(key, tile = new Tile(tx, tz));
		}
		tile.enter(bit);
		if (!tile.queued && tile.hasWork()) {
			tile.queued = true;
			this.round.add(tile);
		}
	}

	private void leave(Tile tile) {
		for (int i = 0; i < SIDE; i++) {
			if ((tile.west >>> i & 1) != 0) this.enter(tile.x - 1, tile.z, i << SHIFT | MASK);
			if ((tile.east >>> i & 1) != 0) this.enter(tile.x + 1, tile.z, i << SHIFT);
			if ((tile.north >>> i & 1) != 0) this.enter(tile.x, tile.z - 1, MASK << SHIFT | i);
			if ((tile.south >>> i & 1) != 0) this.enter(tile.x, tile.z + 1, i);
		}
		tile.west = tile.east = tile.north = tile.south = 0;
	}

	private void fill(Tile tile) {
		var bits = this.cache.landBits();
		short[] queue = new short[SIDE * SIDE];
		int tail = 0;
		for (int word = 0; word < WORDS; word++) {
			for (long left = tile.pending[word] & ~tile.seen[word]; left != 0; left &= left - 1) {
				queue[tail++] = (short) (word << 6 | Long.numberOfTrailingZeros(left));
			}
			tile.seen[word] |= tile.pending[word];
			tile.pending[word] = 0;
		}
		try {
			for (int head = 0; head < tail; head++) {
				int bit = queue[head], x = bit & MASK, z = bit >>> SHIFT;
				int gx = (tile.x << SHIFT) + x, gz = (tile.z << SHIFT) + z;
				if (gx < MIN_NODE || gx > MAX_NODE || gz < MIN_NODE || gz > MAX_NODE || !bits.land(gx, gz, this.terrain)) continue;
				if (x > 0) tail = visit(tile, queue, tail, bit - 1);
				else tile.west |= 1 << z;
				if (x < MASK) tail = visit(tile, queue, tail, bit + 1);
				else tile.east |= 1 << z;
				if (z > 0) tail = visit(tile, queue, tail, bit - SIDE);
				else tile.north |= 1 << x;
				if (z < MASK) tail = visit(tile, queue, tail, bit + SIDE);
				else tile.south |= 1 << x;
			}
		} catch (RuntimeException failed) {
			// Look-ahead only. The flood samples the node itself and reports the failure in its own order.
		}
	}

	private static int visit(Tile tile, short[] queue, int tail, int bit) {
		if ((tile.seen[bit >>> 6] >>> bit & 1) != 0) return tail;
		tile.seen[bit >>> 6] |= 1L << bit;
		queue[tail] = (short) bit;
		return tail + 1;
	}
}
