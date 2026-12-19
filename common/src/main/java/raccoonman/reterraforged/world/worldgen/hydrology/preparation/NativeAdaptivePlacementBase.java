package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Properties;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.config.PerformanceConfig;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileCost;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/**
 * Coordinator-confined pre-compose height source for the standard world tile. The fixed placement view
 * must reproduce the runtime overlay's prefilter decisions over the padded tile for a bit-identical base.
 * The caller keeps the preparation terrain open and certifies where the resulting heights may be used.
 */
final class NativeAdaptivePlacementBase implements AutoCloseable {
	private static final int CACHE_TILES = 16;
	private static final long CACHE_BYTES = 4L << 20;
	// A READY scanline can touch one distinct native tile per preview sample.
	private static final int PREVIEW_ROW_TILES = 256;
	private static final long PREVIEW_CACHE_BYTES = 16L << 20;
	private static final float[] UNCERTIFIED = new float[0];
	private static final int MAX_UNALIASED_BLOCK = (1 << 24) - 1;
	// Budget the Cell and backing references plus both per-cell radius-four erosion brush arrays.
	private static final int CELL_BYTES = 192;
	private static final int EROSION_BRUSH_BYTES = 512;
	private static final long COASTAL_WORKSPACE = 32L << 20;

	record Layout(int tileSize, int borderChunks, int batchCount) {
		Layout {
			if (tileSize < 1 || tileSize > PerformanceConfig.MAX_TILE_SIZE || borderChunks < 0 || borderChunks > 2
					|| batchCount < 1) {
				throw new IllegalArgumentException("Invalid placement tile layout");
			}
		}

		Size blocks() {
			return Size.blocks(this.tileSize, this.borderChunks);
		}

		int cacheTiles() {
			return this.cacheTiles(CACHE_BYTES, CACHE_TILES);
		}

		private int cacheTiles(long bytes, int limit) {
			int side = this.blocks().size();
			long tileBytes = (long) side * side * Float.BYTES;
			return (int) Math.clamp(bytes / tileBytes, 1L, limit);
		}
	}

	private final FluvialOverlay placement;
	private final SolveControl control;
	private final Predicate<Bounds> admitsPaddedTile;
	private final WorldFilters filters;
	private final double unitsPerNormalized;
	private final int tileSide;
	private final int tileBorderBlocks;
	private final int cacheTiles;
	private final LinkedHashMap<Long, float[]> heights = new LinkedHashMap<>(CACHE_TILES, 0.75F, true);
	private volatile long tileGenerations;
	private ExactDemand demand;
	private final UnitPriceTrace.View prices;

	void observe(ExactDemand demand) { this.demand = demand; }
	private @Nullable TileGenerator generator;

	static NativeAdaptivePlacementBase preview(GeneratorContext terrain, FluvialOverlay placement, SolveControl control) {
		Layout layout = serverLayout(terrain);
		return new NativeAdaptivePlacementBase(terrain, placement, layout, control, bounds -> true,
			layout.cacheTiles(PREVIEW_CACHE_BYTES, PREVIEW_ROW_TILES), null);
	}

	NativeAdaptivePlacementBase(GeneratorContext terrain, FluvialOverlay placement, Layout layout, SolveControl control) {
		this(terrain, placement, layout, control, bounds -> true);
	}

	NativeAdaptivePlacementBase(GeneratorContext terrain, FluvialOverlay placement, Layout layout, SolveControl control,
			Predicate<Bounds> admitsPaddedTile) {
		this(terrain, placement, layout, control, admitsPaddedTile, layout.cacheTiles(), null);
	}

	NativeAdaptivePlacementBase(GeneratorContext terrain, FluvialOverlay placement, Layout layout, SolveControl control,
			Predicate<Bounds> admitsPaddedTile, UnitPriceTrace.View prices) {
		this(terrain, placement, layout, control, admitsPaddedTile, layout.cacheTiles(), prices);
	}

	private NativeAdaptivePlacementBase(GeneratorContext terrain, FluvialOverlay placement, Layout layout, SolveControl control,
			Predicate<Bounds> admitsPaddedTile, int cacheTiles, UnitPriceTrace.View prices) {
		this.prices = prices;
		this.placement = Objects.requireNonNull(placement);
		this.control = Objects.requireNonNull(control);
		this.admitsPaddedTile = Objects.requireNonNull(admitsPaddedTile);
		if (terrain.fluvialOverlay() != null || placement instanceof FluvialOverlay.Lazy) {
			throw new IllegalArgumentException("Placement needs overlay-free terrain and a fixed overlay view");
		}
		var heightmap = terrain.generator.getHeightmap();
		this.unitsPerNormalized = heightmap.levels().worldHeight;
		var blocks = layout.blocks();
		this.tileSide = blocks.size();
		this.tileBorderBlocks = blocks.border();
		this.cacheTiles = cacheTiles;
		this.filters = prices == null ? new WorldFilters(terrain) : prices.filters(terrain);
		this.generator = new TileGenerator(heightmap, this.filters, layout.tileSize(), layout.borderChunks(), layout.batchCount());
	}

	/**
	 * Reads the standard server layout. PerformanceConfig.read also configures the thread pools and writes
	 * defaults, so use its file, defaults and limit constants here without applying the configuration.
	 */
	static Layout serverLayout(GeneratorContext terrain) {
		var defaults = PerformanceConfig.makeDefault();
		int tileSize = defaults.tileSize();
		int batchCount = defaults.batchCount();
		try (var reader = Files.newBufferedReader(PerformanceConfig.DEFAULT_FILE_PATH)) {
			var properties = new Properties();
			properties.load(reader);
			tileSize = Math.clamp(setting(properties, "tileSize", tileSize), 1, PerformanceConfig.MAX_TILE_SIZE);
			batchCount = Math.clamp(setting(properties, "batchCount", 6), 1, PerformanceConfig.MAX_BATCH_COUNT);
		} catch (IOException ignored) {
			// The server also falls back to the defaults if its configuration cannot be read.
			tileSize = defaults.tileSize();
			batchCount = defaults.batchCount();
		}
		int border = Math.clamp(terrain.preset.filters().erosion.dropletLifetime / 16, 1, 2);
		return new Layout(tileSize, border, batchCount);
	}

	private static int setting(Properties properties, String key, int fallback) {
		String value = properties.getProperty(key);
		if (value == null) return fallback;
		try {
			return Integer.parseInt(value.trim());
		} catch (NumberFormatException invalid) {
			return fallback;
		}
	}

	static long workspaceBytes(GeneratorContext terrain) {
		return workspaceBytes(terrain, serverLayout(terrain));
	}

	static long workspaceBytes(GeneratorContext terrain, Layout layout) {
		// The shared heightmap may keep coastal support after a filtered placement view closes.
		long coast = terrain.generator.getHeightmap().coastalProfile() == null ? 0L : COASTAL_WORKSPACE;
		return tileWorkspaceBytes(terrain, layout) + coast;
	}

	static long tileWorkspaceBytes(GeneratorContext terrain, Layout layout) {
		var blocks = layout.blocks();
		int side = blocks.size();
		int brush = terrain.preset.filters().erosion.dropletsPerChunk > 0 ? EROSION_BRUSH_BYTES : 0;
		long cache = (long) layout.cacheTiles() * side * side * Float.BYTES;
		return (long) blocks.arraySize() * (CELL_BYTES + brush) + cache;
	}

	/** Returns the reader's exact base in blocks, or NaN for uncertified tile support. */
	double height(int x, int z) {
		TileGenerator generator = this.generator;
		if (generator == null) throw new IllegalStateException("Placement base is closed");
		this.control.check();
		// RealisticFluvialOverlay receives float coordinates. Aliased blocks cannot have independent facts.
		if (!unaliased(x, z)) return Double.NaN;
		int tileX = Math.floorDiv(x, this.tileSide);
		int tileZ = Math.floorDiv(z, this.tileSide);
		long start = this.demand == null ? 0 : PublicationCounters.cpu();
		long before = this.tileGenerations;
		double value = this.height(this.tile(generator, tileX, tileZ, this.control::check), x, z);
		if (this.prices != null) this.prices.scalarRead(x, z, value);
		if (this.demand != null) this.demand.scalar(x, z, before != this.tileGenerations, Double.isFinite(value), start);
		return value;
	}

	int tileSide() {
		return this.tileSide;
	}

	/** Only READY preview readers share the cache. Writers serialize before generating, never across a cache read. */
	double cachedHeight(int x, int z) {
		if (!unaliased(x, z)) return Double.NaN;
		long key = key(Math.floorDiv(x, this.tileSide), Math.floorDiv(z, this.tileSide));
		synchronized (this.heights) {
			float[] cached = this.heights.get(key);
			return cached == null ? Double.NaN : this.height(cached, x, z);
		}
	}

	void prefetch(int tileX, int tileZ, Runnable checkCancelled) {
		TileGenerator generator = this.generator;
		if (generator == null) throw new IllegalStateException("Placement base is closed");
		this.tile(generator, tileX, tileZ, checkCancelled);
	}

	static boolean unaliased(int x, int z) {
		return Math.abs((long) x) <= MAX_UNALIASED_BLOCK && Math.abs((long) z) <= MAX_UNALIASED_BLOCK;
	}

	private static long key(int tileX, int tileZ) {
		return ((long) tileX << 32) | Integer.toUnsignedLong(tileZ);
	}

	private float[] tile(TileGenerator generator, int tileX, int tileZ, Runnable checkCancelled) {
		long key = key(tileX, tileZ);
		float[] reuse;
		synchronized (this.heights) {
			float[] cached = this.heights.get(key);
			if (cached != null) return cached;
			var evicted = this.heights.size() == this.cacheTiles ? this.heights.pollFirstEntry() : null;
			if (evicted != null && this.prices != null) this.prices.evict(evicted.getKey());
			reuse = evicted == null ? UNCERTIFIED : evicted.getValue();
		}
		float[] loaded = this.load(generator, tileX, tileZ, reuse, checkCancelled);
		synchronized (this.heights) {
			this.heights.put(key, loaded);
		}
		return loaded;
	}

	private double height(float[] heights, int x, int z) {
		if (heights == UNCERTIFIED) return Double.NaN;
		float height = heights[Math.floorMod(z, this.tileSide) * this.tileSide + Math.floorMod(x, this.tileSide)];
		if (!Float.isFinite(height)) {
			throw new Refusal(Reason.MISSING_SURFACE, "Nonfinite filtered native terrain at " + x + ", " + z);
		}
		return height * this.unitsPerNormalized;
	}

	// Admission covers every block read by the filters, including the apron. Cache its refusal with the same LRU bound.
	private float[] load(TileGenerator generator, int tileX, int tileZ, float[] reuse, Runnable checkCancelled) {
		int x = tileX * this.tileSide, z = tileZ * this.tileSide, border = this.tileBorderBlocks;
		var bounds = new Bounds(x - border, z - border, x + this.tileSide + border, z + this.tileSide + border);
		if (bounds.x0() < -MAX_UNALIASED_BLOCK || bounds.z0() < -MAX_UNALIASED_BLOCK
				|| bounds.x1() - 1 > MAX_UNALIASED_BLOCK || bounds.z1() - 1 > MAX_UNALIASED_BLOCK
				|| !this.admitsPaddedTile.test(bounds)) return UNCERTIFIED;

		float[] heights = reuse == UNCERTIFIED ? new float[this.tileSide * this.tileSide] : reuse;
		this.tileGenerations++;
		var image = this.prices == null ? null : this.prices.startScalar(tileX, tileZ);
		var cost = image == null ? null : new TileCost();
		try (var tile = generator.generatePlacementBase(tileX, tileZ, this.placement, checkCancelled, cost)) {
			if (image != null) {
				image.full(cost);
				this.prices.scalar(key(tileX, tileZ), image);
			}
			var size = tile.getBlockSize();
			var cells = tile.getBacking();
			for (int row = 0; row < this.tileSide; row++) {
				checkCancelled.run();
				int input = size.indexOf(border, border + row);
				int output = row * this.tileSide;
				for (int col = 0; col < this.tileSide; col++) {
					heights[output + col] = cells[input + col].height;
				}
			}
		}
		return heights;
	}

	long tileGenerations() { return this.tileGenerations; }

	@Override
	public void close() {
		synchronized (this.heights) {
			this.heights.clear();
		}
		this.generator = null;
		this.filters.close();
		if (this.prices != null) this.prices.close();
	}
}
