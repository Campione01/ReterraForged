package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.LinkedHashMap;

import raccoonman.reterraforged.config.PerformanceConfig;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.FilterBorders;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementChunks;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementHeights;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeRims;

/**
 * The ground after the height filters, tile by tile as it is asked for. The size of the tiles is the one the world has by default and
 * never the setting of this installation, so a landmass does not depend on it. The caller keeps the terrain context open.
 */
final class WornTiles implements LakeRims.TiledGround {
	private static final int KEPT_TILES = 6;
	private static final int BUDGET_TILES = 16;
	// A tile without a claim would carve the rivers of the older terrain.
	private static final FluvialOverlay DRY = new FluvialOverlay() {
		@Override public boolean owns(float x, float z) { return true; }
		@Override public void mark(Cell cell, float x, float z) {}
		@Override public boolean compose(Cell cell, float x, float z) { return false; }
	};

	private final GeneratorContext terrain;
	private final int factor, border, side, chunks, units;
	private final long laneBudget;

	WornTiles(GeneratorContext terrain) {
		this.terrain = terrain;
		this.factor = PerformanceConfig.makeDefault().tileSize();
		this.border = FilterBorders.chunks(terrain.preset.filters());
		this.side = Size.blocks(this.factor, this.border).size();
		var padded = Size.chunks(this.factor, this.border);
		// One padded tile and the rows shared with its neighbour.
		this.chunks = padded.arraySize() + 2 * this.border * padded.total();
		this.laneBudget = this.bytes(2 * padded.arraySize(), BUDGET_TILES);
		this.units = terrain.generator.getHeightmap().levels().worldHeight;
	}

	private long bytes(int chunks, int tiles) {
		return PlacementHeights.laneBytes(Size.blocks(this.factor, this.border).total(), this.terrain.preset.filters().erosion.isPhacelle())
			+ (long) chunks * PlacementChunks.CHUNK_BYTES + (long) tiles * this.side * this.side * Float.BYTES;
	}

	@Override public long laneBytes() { return this.laneBudget; }
	@Override public long workingBytes() { return this.bytes(this.chunks, KEPT_TILES); }
	@Override public int tileSide() { return this.side; }

	@Override public Lane lane(Runnable check) {
		return new Tiles(check, new Cache(BUDGET_TILES - 1));
	}

	@Override public java.util.function.Function<Runnable, Lane> lanes(int count) {
		if (count == 1) return this::lane;
		// One extra plane per lane may still be in use after eviction.
		var cache = new Cache(count * (KEPT_TILES - 1));
		return check -> new Tiles(check, cache);
	}

	private static final class Plane {
		float[] heights;
	}

	// A large rim can revisit many tiles between two advances of the flood.
	// Pool the retained planes for this pass only. Distinct tiles render independently.
	private static final class Cache {
		private final int capacity;
		private final LinkedHashMap<Long, Plane> kept = new LinkedHashMap<>(KEPT_TILES, 0.75F, true);

		Cache(int capacity) { this.capacity = capacity; }

		synchronized Plane plane(long key) {
			Plane plane = this.kept.get(key);
			if (plane == null) {
				if (this.kept.size() == this.capacity) this.kept.pollFirstEntry();
				plane = new Plane();
				this.kept.put(key, plane);
			}
			return plane;
		}
	}

	private final class Tiles implements Lane {
		private final Runnable check;
		private final Cache cache;
		private PlacementHeights heights;
		private long last;
		private float[] tile;

		Tiles(Runnable check, Cache cache) {
			this.check = check;
			this.cache = cache;
		}

		@Override public double height(int x, int z) {
			int side = WornTiles.this.side, tileX = Math.floorDiv(x, side), tileZ = Math.floorDiv(z, side);
			long key = (long) tileX << 32 | Integer.toUnsignedLong(tileZ);
			if (this.tile == null || this.last != key) {
				this.tile = null;
				var plane = this.cache.plane(key);
				synchronized (plane) {
					if (plane.heights == null) {
						if (this.heights == null) {
							var heightmap = WornTiles.this.terrain.generator.getHeightmap();
							this.heights = new PlacementHeights(WornTiles.this.terrain, new PlacementChunks(heightmap, DRY, WornTiles.this.chunks),
								WornTiles.this.factor, WornTiles.this.border);
						}
						float[] core = new float[side * side];
						this.heights.render(tileX, tileZ, core, this.check);
						plane.heights = core;
					}
					this.tile = plane.heights;
				}
				this.last = key;
			}
			return (double) this.tile[Math.floorMod(z, side) * side + Math.floorMod(x, side)] * WornTiles.this.units;
		}
	}
}
