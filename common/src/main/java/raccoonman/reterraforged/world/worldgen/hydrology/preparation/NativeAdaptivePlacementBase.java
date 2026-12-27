package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

import java.io.IOException;
import java.nio.file.Files;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import raccoonman.reterraforged.config.PerformanceConfig;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.FilterBorders;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.PhacelleErosion;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementChunks;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementHeights;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileCost;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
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
	static final int CELL_BYTES = 192;
	private static final int EROSION_BRUSH_BYTES = 512;
	private static final long COASTAL_WORKSPACE = 32L << 20;

	record Layout(int tileSize, int borderChunks, int batchCount, int filterRadius) {
		Layout(int tileSize, int borderChunks, int batchCount) {
			this(tileSize, borderChunks, batchCount, 0);
		}

		Layout {
			if (tileSize < 1 || tileSize > PerformanceConfig.MAX_TILE_SIZE || borderChunks < 0
					|| borderChunks > (filterRadius > 0 ? 3 : 2)
					|| batchCount < 1) {
				throw new IllegalArgumentException("Invalid placement tile layout");
			}
		}

		// Layout text is part of SurfaceView and of the finite-proof fingerprint.
		@Override public String toString() {
			return "Layout[tileSize=" + tileSize + ", borderChunks=" + borderChunks + ", batchCount=" + batchCount
				+ (filterRadius == 0 ? "" : ", filterRadius=" + filterRadius) + "]";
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

		/** Only the first lane funds the shared chunks. Sparse pages need a whole core beside the padded planes. */
		int sharedChunks(GeneratorContext terrain, long laneBytes, int tiles) {
			Size blocks = this.blocks();
			long planes = PlacementHeights.laneBytes(blocks.total(), terrain.preset.filters().erosion.isPhacelle());
			long core = arrayBytes((long) Float.BYTES * blocks.size() * blocks.size());
			long cells = (long) blocks.arraySize() * CELL_BYTES;
			long cache = Math.clamp(laneBytes - planes - core, 0L, cells);
			long demand = (long) tiles * Size.chunks(this.tileSize, this.borderChunks).arraySize();
			return (int) Math.min(demand, cache / PlacementChunks.CHUNK_BYTES);
		}
	}

	private final FluvialOverlay placement;
	private final SolveControl control;
	private final Predicate<Bounds> admitsPaddedTile;
	private final double unitsPerNormalized;
	private final int tileSide;
	private final int tileBorderBlocks;
	private final int cacheTiles;
	private final LinkedHashMap<Long, float[]> heights = new LinkedHashMap<>(CACHE_TILES, 0.75F, true);
	private volatile long tileGenerations;
	private ExactDemand demand;
	private final UnitPriceTrace.View prices;
	@Nullable private final PublicationHeightCache shorePages;

	private Long2ObjectMap<NativePublicationSurvey.Page> ahead = Long2ObjectMaps.emptyMap();

	void observe(ExactDemand demand) { this.demand = demand; }

	/** Complete cores, or their failures, that a pool rendered ahead for the ordered reads of this view. A tile still
	 * counts as generated by the read that loads it. The caller accounts for the pages. */
	void ahead(Long2ObjectMap<NativePublicationSurvey.Page> pages) {
		if (this.prices != null) throw new IllegalStateException("A priced view renders its own tiles");
		this.ahead = pages;
	}
	private @Nullable Tiles tiles;
	private @Nullable PlacementRows rows;

	/** Renders the heights of whole tiles for this one owner. */
	private interface Tiles extends AutoCloseable {
		void render(int tileX, int tileZ, float[] core, Runnable checkCancelled);
		@Override default void close() {}
	}

	static NativeAdaptivePlacementBase preview(GeneratorContext terrain, FluvialOverlay placement, SolveControl control) {
		Layout layout = serverLayout(terrain);
		return new NativeAdaptivePlacementBase(terrain, placement, layout, control, bounds -> true,
			layout.cacheTiles(PREVIEW_CACHE_BYTES, PREVIEW_ROW_TILES), null, null);
	}

	NativeAdaptivePlacementBase(GeneratorContext terrain, FluvialOverlay placement, Layout layout, SolveControl control) {
		this(terrain, placement, layout, control, bounds -> true);
	}

	NativeAdaptivePlacementBase(GeneratorContext terrain, FluvialOverlay placement, Layout layout, SolveControl control,
			Predicate<Bounds> admitsPaddedTile) {
		this(terrain, placement, layout, control, admitsPaddedTile, null);
	}

	NativeAdaptivePlacementBase(GeneratorContext terrain, FluvialOverlay placement, Layout layout, SolveControl control,
			Predicate<Bounds> admitsPaddedTile, UnitPriceTrace.View prices) {
		this(terrain, placement, layout, control, admitsPaddedTile, layout.cacheTiles(), prices, null);
	}

	/** A scalar shore expansion can receive the same filtered pages as the admitted seed renderer. */
	static NativeAdaptivePlacementBase shore(GeneratorContext terrain, FluvialOverlay placement, Layout layout,
			SolveControl control, Predicate<Bounds> admitsPaddedTile, PublicationHeightCache pages) {
		pages.require(placement, layout, terrain.generator.getHeightmap().levels().worldHeight);
		return new NativeAdaptivePlacementBase(terrain, placement, layout, control, admitsPaddedTile,
			layout.cacheTiles(), null, pages);
	}

	private NativeAdaptivePlacementBase(GeneratorContext terrain, FluvialOverlay placement, Layout layout, SolveControl control,
			Predicate<Bounds> admitsPaddedTile, int cacheTiles, UnitPriceTrace.View prices, @Nullable PublicationHeightCache shorePages) {
		this.shorePages = shorePages;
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
		this.tiles = prices == null ? new HeightTiles(terrain, layout) : new PricedTiles(terrain, layout);
	}

	private final class HeightTiles implements Tiles {
		private final GeneratorContext terrain;
		private final Layout layout;
		// Many views never read a tile of their own, so its planes wait for the first one.
		private PlacementHeights heights;

		HeightTiles(GeneratorContext terrain, Layout layout) {
			this.terrain = terrain;
			this.layout = layout;
		}

		// The next tile of a walk mostly borders on one of the last two.
		private int chunks() {
			return 2 * Size.chunks(this.layout.tileSize(), this.layout.borderChunks()).arraySize();
		}

		/** What {@link #tileWorkspaceBytes} grants beyond the cached tiles and this renderer. The cells it counts are never allocated. */
		private long spareBytes() {
			long cache = (long) this.layout.cacheTiles() * this.layout.blocks().size() * this.layout.blocks().size() * Float.BYTES;
			return tileWorkspaceBytes(this.terrain, this.layout) - cache
				- PlacementHeights.laneBytes(this.layout.blocks().total(), this.terrain.preset.filters().erosion.isPhacelle())
				- (long) this.chunks() * PlacementChunks.CHUNK_BYTES;
		}

		@Override public void render(int tileX, int tileZ, float[] core, Runnable checkCancelled) {
			if (this.heights == null) {
				this.heights = new PlacementHeights(this.terrain, new PlacementChunks(this.terrain.generator.getHeightmap(),
					NativeAdaptivePlacementBase.this.placement, this.chunks()), this.layout.tileSize(), this.layout.borderChunks());
			}
			this.heights.render(tileX, tileZ, core, NativeAdaptivePlacementBase.this.shorePages == null ? checkCancelled : () -> {
				if (Thread.currentThread().isInterrupted()) throw new CancellationException("Shore erosion interrupted");
				checkCancelled.run();
			});
		}
	}

	/** The price trace hashes every field of a tile, so it needs the tile itself. */
	private final class PricedTiles implements Tiles {
		private final WorldFilters filters;
		private final TileGenerator generator;

		PricedTiles(GeneratorContext terrain, Layout layout) {
			this.filters = NativeAdaptivePlacementBase.this.prices.filters(terrain);
			this.generator = new TileGenerator(terrain.generator.getHeightmap(), this.filters, layout.tileSize(), layout.borderChunks(),
				layout.batchCount());
		}

		@Override public void render(int tileX, int tileZ, float[] core, Runnable checkCancelled) {
			var base = NativeAdaptivePlacementBase.this;
			var image = base.prices.startScalar(tileX, tileZ);
			var cost = image == null ? null : new TileCost();
			try (var tile = this.generator.generatePlacementBase(tileX, tileZ, base.placement, checkCancelled, cost)) {
				if (image != null) {
					image.full(cost);
					base.prices.scalar(key(tileX, tileZ), image);
				}
				var size = tile.getBlockSize();
				var cells = tile.getBacking();
				for (int row = 0; row < base.tileSide; row++) {
					checkCancelled.run();
					int input = size.indexOf(size.border(), size.border() + row);
					int output = row * base.tileSide;
					for (int col = 0; col < base.tileSide; col++) core[output + col] = cells[input + col].height;
				}
			}
		}

		@Override public void close() {
			this.filters.close();
		}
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
		var filters = terrain.preset.filters();
		return new Layout(tileSize, FilterBorders.chunks(filters), batchCount,
			filters.erosion.isPhacelle() ? PhacelleErosion.requiredRadius(filters) : 0);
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

	/** Heap bytes that the shared heightmap keeps of the coast for all views over it, also when they have closed. */
	static long coastalWorkspaceBytes(GeneratorContext terrain) {
		return terrain.generator.getHeightmap().coastalProfile() == null ? 0L : COASTAL_WORKSPACE;
	}

	/** Heap bytes of one open view, without {@link #coastalWorkspaceBytes}. */
	static long tileWorkspaceBytes(GeneratorContext terrain, Layout layout) {
		var blocks = layout.blocks();
		int side = blocks.size();
		var erosion = terrain.preset.filters().erosion;
		int brush = erosion.isPhacelle() ? 6 * Float.BYTES : erosion.dropletsPerChunk > 0 ? EROSION_BRUSH_BYTES : 0;
		long cache = (long) layout.cacheTiles() * side * side * Float.BYTES;
		return (long) blocks.arraySize() * (CELL_BYTES + brush) + cache;
	}

	/** Returns the reader's exact base in blocks, or NaN for uncertified tile support. */
	double height(int x, int z) {
		Tiles tiles = this.tiles;
		if (tiles == null) throw new IllegalStateException("Placement base is closed");
		this.control.check();
		// RealisticFluvialOverlay receives float coordinates. Aliased blocks cannot have independent facts.
		if (!unaliased(x, z)) return Double.NaN;
		int tileX = Math.floorDiv(x, this.tileSide);
		int tileZ = Math.floorDiv(z, this.tileSide);
		boolean certified = false;
		if (this.shorePages != null) {
			this.shorePages.check();
			// Never let a shared value override an existing local refusal or
			// the current owner's certification of the full filter footprint.
			if (!this.heights.containsKey(key(tileX, tileZ)) && this.shorePages.wants(x, z)) {
				if (!this.admitted(tileX, tileZ)) return Double.NaN;
				certified = true;
				float retained = this.shorePages.lookup(x, z);
				if (Float.isFinite(retained)) return retained * this.unitsPerNormalized;
			}
		}
		long start = this.demand == null ? 0 : PublicationCounters.cpu();
		long before = this.tileGenerations;
		double value = this.height(this.tile(tiles, tileX, tileZ, this.control::check, certified), x, z);
		if (this.prices != null) this.prices.scalarRead(x, z, value);
		if (this.demand != null) this.demand.scalar(x, z, before != this.tileGenerations, Double.isFinite(value), start);
		return value;
	}

	/** Whether every tile that the inclusive box of blocks meets is certified. Renders nothing. */
	boolean covers(int minX, int minZ, int maxX, int maxZ) {
		int lastX = Math.floorDiv(maxX, this.tileSide), lastZ = Math.floorDiv(maxZ, this.tileSide);
		for (int tileZ = Math.floorDiv(minZ, this.tileSide); tileZ <= lastZ; tileZ++) {
			this.control.check();
			for (int tileX = Math.floorDiv(minX, this.tileSide); tileX <= lastX; tileX++) if (!this.admitted(tileX, tileZ)) return false;
		}
		return true;
	}

	/** The next reads go through the inclusive box of blocks in rows of z, until the next call. The heights are the same without it. */
	void scan(int minX, int minZ, int maxX, int maxZ, RowParallel workers) {
		this.rows = this.rows(Math.floorDiv(minX, this.tileSide), Math.floorDiv(minZ, this.tileSide),
			Math.floorDiv(maxX, this.tileSide), Math.floorDiv(maxZ, this.tileSide), null, workers);
	}

	/** As above for the columns in rows of z, each with the blocks up to {@code reach} around it. */
	void scan(Set<Q4PlacementGate.Column> columns, int reach, RowParallel workers) {
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (var column : columns) {
			minX = Math.min(minX, column.x() - reach);
			minZ = Math.min(minZ, column.z() - reach);
			maxX = Math.max(maxX, column.x() + reach);
			maxZ = Math.max(maxZ, column.z() + reach);
		}
		this.rows = null;
		if (columns.isEmpty()) return;
		int firstX = Math.floorDiv(minX, this.tileSide), firstZ = Math.floorDiv(minZ, this.tileSide);
		int lastX = Math.floorDiv(maxX, this.tileSide), lastZ = Math.floorDiv(maxZ, this.tileSide), width = lastX - firstX + 1;
		var wanted = new BitSet();
		for (var column : columns) {
			int left = Math.floorDiv(column.x() - reach, this.tileSide) - firstX, right = Math.floorDiv(column.x() + reach, this.tileSide) - firstX;
			int bottom = Math.floorDiv(column.z() + reach, this.tileSide) - firstZ;
			for (int row = Math.floorDiv(column.z() - reach, this.tileSide) - firstZ; row <= bottom; row++) {
				wanted.set(row * width + left, row * width + right + 1);
			}
		}
		this.rows = this.rows(firstX, firstZ, lastX, lastZ, wanted, workers);
	}

	/** Null if the cache already holds what a scan of these tiles needs, or if the price trace has to attribute every tile to its read. */
	private @Nullable PlacementRows rows(int firstX, int firstZ, int lastX, int lastZ, @Nullable BitSet wanted, RowParallel workers) {
		int width = lastX - firstX + 1;
		long tiles = wanted == null ? (long) width * (lastZ - firstZ + 1) : wanted.cardinality();
		if (tiles <= this.cacheTiles || !(this.tiles instanceof HeightTiles own)) return null;
		return PlacementRows.over(firstX, firstZ, lastX, lastZ, own.terrain, this.placement, own.layout, own.spareBytes(), this.control,
			(x, z) -> (wanted == null || wanted.get((z - firstZ) * width + x - firstX)) && !this.heights.containsKey(key(x, z)) && this.admitted(x, z),
			workers, count -> this.tileGenerations += count);
	}

	int tileSide() {
		return this.tileSide;
	}

	/** Only READY preview readers share the cache. Writers serialize before generating, never across a cache read. */
	double cachedHeight(int x, int z) {
		if (this.shorePages != null) this.shorePages.check();
		if (!unaliased(x, z)) return Double.NaN;
		long key = key(Math.floorDiv(x, this.tileSide), Math.floorDiv(z, this.tileSide));
		synchronized (this.heights) {
			float[] cached = this.heights.get(key);
			return cached == null ? Double.NaN : this.height(cached, x, z);
		}
	}

	void prefetch(int tileX, int tileZ, Runnable checkCancelled) {
		if (this.shorePages != null) this.shorePages.check();
		Tiles tiles = this.tiles;
		if (tiles == null) throw new IllegalStateException("Placement base is closed");
		this.tile(tiles, tileX, tileZ, checkCancelled, false);
	}

	static boolean unaliased(int x, int z) {
		return Math.abs((long) x) <= MAX_UNALIASED_BLOCK && Math.abs((long) z) <= MAX_UNALIASED_BLOCK;
	}

	private static long key(int tileX, int tileZ) {
		return ((long) tileX << 32) | Integer.toUnsignedLong(tileZ);
	}

	private float[] tile(Tiles tiles, int tileX, int tileZ, Runnable checkCancelled, boolean certified) {
		if (this.rows != null) {
			float[] core = this.rows.tile(tileX, tileZ);
			if (core != null) return core;
		}
		long key = key(tileX, tileZ);
		float[] reuse;
		synchronized (this.heights) {
			float[] cached = this.heights.get(key);
			if (cached != null) return cached;
			var evicted = this.heights.size() == this.cacheTiles ? this.heights.pollFirstEntry() : null;
			if (evicted != null && this.prices != null) this.prices.evict(evicted.getKey());
			reuse = evicted == null ? UNCERTIFIED : evicted.getValue();
		}
		float[] loaded = certified || this.admitted(tileX, tileZ)
			? this.load(tiles, tileX, tileZ, reuse, checkCancelled) : UNCERTIFIED;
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

	// Certification covers every block read by the filters, including the apron.
	private boolean admitted(int tileX, int tileZ) {
		int x = tileX * this.tileSide, z = tileZ * this.tileSide, border = this.tileBorderBlocks;
		var bounds = new Bounds(x - border, z - border, x + this.tileSide + border, z + this.tileSide + border);
		return bounds.x0() >= -MAX_UNALIASED_BLOCK && bounds.z0() >= -MAX_UNALIASED_BLOCK
			&& bounds.x1() - 1 <= MAX_UNALIASED_BLOCK && bounds.z1() - 1 <= MAX_UNALIASED_BLOCK
			&& this.admitsPaddedTile.test(bounds);
	}

	private float[] load(Tiles tiles, int tileX, int tileZ, float[] reuse, Runnable checkCancelled) {
		float[] heights = reuse == UNCERTIFIED ? new float[this.tileSide * this.tileSide] : reuse;
		this.tileGenerations++;
		var page = this.ahead.get(key(tileX, tileZ));
		if (page != null) {
			if (page.failure != null) throw page.failure;
			System.arraycopy(page.values, 0, heights, 0, heights.length);
			return this.completed(tileX, tileZ, heights, checkCancelled);
		}
		tiles.render(tileX, tileZ, heights, checkCancelled);
		return this.completed(tileX, tileZ, heights, checkCancelled);
	}

	private float[] completed(int tileX, int tileZ, float[] heights, Runnable checkCancelled) {
		if (this.shorePages != null) {
			checkCancelled.run();
			this.shorePages.completedCore(tileX, tileZ, heights);
		}
		return heights;
	}

	long tileGenerations() { return this.tileGenerations; }

	@Override
	public void close() {
		synchronized (this.heights) {
			this.heights.clear();
		}
		this.ahead = Long2ObjectMaps.emptyMap();
		this.rows = null;
		Tiles tiles = this.tiles;
		this.tiles = null;
		if (tiles != null) tiles.close();
		if (this.prices != null) this.prices.close();
	}
}
