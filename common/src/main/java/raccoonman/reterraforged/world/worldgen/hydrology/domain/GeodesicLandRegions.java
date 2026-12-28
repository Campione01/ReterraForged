package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.FINE_SPACING;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.MAX_GRID;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.MIN_GRID;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.RATIO;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.STEPS;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.pack;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.x;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.z;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.IncompleteReason;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Limits;

/**
 * A world-scoped 16-grid cache. Unbound instances never retain a per-call generator, token or budget callback.
 * <p>
 * <b>Floods.</b> A region's identity is only known when its flood ends, so floods find each other through claims on the 32 by 32
 * node tiles their LAND nodes lie in. Every flood has an age and one atomic state: searching, searched, or displaced by an older
 * flood. An older flood that meets a tile a younger one holds displaces it, unless that one has finished its search; ending the
 * search and being displaced are the same compare-and-set, so exactly one of them happens. A flood that is displaced, or meets a
 * tile it may not take, stops, gives back its tiles, reports an empty workspace and waits for the other flood before it looks
 * again. A flood gives its tiles back once its region is published; a flood that claims a tile after that finds its start in the
 * index and stops. Two floods of one region both claim every tile of it, so on some tile one of them comes second and one of the
 * above applies: whatever the arrival, exactly one flood completes each region, and floods of separate regions run at the same
 * time. A flood waits only for an older flood or for one that has finished its search, which waits for nobody, so no wait cycle
 * forms. No lock is held while a flood runs; the index is written under a short write lock.
 */
public final class GeodesicLandRegions {
	private static final long BASE_BYTES = 1_024;

	/** Test hook: where a flood is. Told on the flooding thread while it holds no lock, so a test may hold the flood there. */
	public enum FloodStage {
		/** The flood holds its first tile. */
		CLAIMED_FIRST,
		/** The flood holds one more tile. */
		CLAIMED,
		/** The search is over and the flood can no longer be displaced; it labels and publishes next. */
		SEARCHED,
		/** The flood stopped for another, gave back its tiles and reported an empty workspace; it waits next. */
		YIELDED,
		/** The region is in the index; the flood gives back its tiles next. */
		PUBLISHED
	}
	private final Work bound;
	private final RefusedLand refused;
	private final LandGrid grid = new LandGrid();
	private final Object indexLock = new Object();
	/** Guards index writes only (remember, clear); never held while a flood runs. */
	private final ReentrantLock buildLock = new ReentrantLock();
	private final java.util.concurrent.ConcurrentHashMap<Long, Flood> claims = new java.util.concurrent.ConcurrentHashMap<>();
	private final java.util.concurrent.atomic.AtomicLong floodAges = new java.util.concurrent.atomic.AtomicLong();
	private List<GeodesicLandRegion> completed = new ArrayList<>();
	/** The regions of {@link #completed} that a flood published (the others were adopted or restored). */
	private java.util.Set<GeodesicLandRegion> flooded = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
	private Long2ObjectOpenHashMap<List<BucketRegion>> buckets = new Long2ObjectOpenHashMap<>();
	private long regionBytes, bucketReferences;
	/** Counts publications and clears, under the index lock: index entries built outside the locks are published only if unchanged. */
	private long indexVersion;
	private final java.util.concurrent.atomic.LongAdder builds = new java.util.concurrent.atomic.LongAdder(), samples = new java.util.concurrent.atomic.LongAdder(),
		discoveryNanos = new java.util.concurrent.atomic.LongAdder(), multisourceNanos = new java.util.concurrent.atomic.LongAdder(),
		yieldedFloods = new java.util.concurrent.atomic.LongAdder(), duplicateFloods = new java.util.concurrent.atomic.LongAdder(),
		batchSamples = new java.util.concurrent.atomic.LongAdder();
	private volatile @org.jetbrains.annotations.Nullable java.util.function.Consumer<FloodStage> probe;

	/** The caller binds this cache to one stable world; sampler contexts are provided only for active misses. */
	public GeodesicLandRegions() { this(new RefusedLand()); }

	/** The refused-land memo is shared with the owner of this cache, which also records coarse and raw refusals in it. */
	public GeodesicLandRegions(RefusedLand refused) { this.bound = null; this.refused = Objects.requireNonNull(refused); }

	/** Pass an explicit memory preflight when admitting a production workspace. */
	public GeodesicLandRegions(TerrainSurfaceSampler sampler, BooleanSupplier cancelled) {
		this(sampler, cancelled, Limits.PRODUCTION, ignored -> {});
	}

	public GeodesicLandRegions(TerrainSurfaceSampler sampler, BooleanSupplier cancelled, Limits limits, LongConsumer preflight) {
		this.bound = new Work(Objects.requireNonNull(sampler), cancelled, limits, preflight, null, null);
		this.refused = new RefusedLand();
	}

	/**
	 * With a pool, the 16-grid LAND samples of floods and coarse connection checks are taken ahead by its workers, ring tiles of
	 * 32 by 32 nodes around the asking thread; the terrain sampler each caller passes for the pool must be thread-safe. Nobody
	 * waits for the pool; its {@code execute} must not block the caller ({@link LandSamplers} never does).
	 */
	public void samplingPool(@org.jetbrains.annotations.Nullable java.util.concurrent.Executor pool, int ring) { this.grid.samplingPool(pool, ring); }

	/** Terrain samples the shared 16-grid LAND bits have taken (each grid node is sampled once per world while it is kept). */
	public long terrainSamples() { return this.grid.terrainSamples() + this.batchSamples.sum(); }

	/** The pool that takes sampling without blocking, or null. */
	@org.jetbrains.annotations.Nullable java.util.concurrent.Executor samplingPool() { return this.grid.pool(); }

	/** The node's LAND bit through the shared grid; terrain may be null when no pool may look ahead for the caller. */
	boolean gridLand(LandGrid.Cursor cursor, int gx, int gz, TerrainSurfaceSampler local, @org.jetbrains.annotations.Nullable TerrainSurfaceSampler terrain,
		TerrainSurfaceSampler.Sample scratch) {
		return this.grid.land(cursor, gx, gz, local, terrain, scratch);
	}

	/**
	 * One caller's reader of the world's shared 16-grid LAND bits, for searches that are not floods (nearest land, coarse
	 * samples). Confined to one thread at a time; the bits behind it are shared and never wait for anyone.
	 */
	public final class LandBits {
		/** The bits are stored in square tiles of 1 << TILE_SHIFT nodes. */
		public static final int TILE_SHIFT = LandGrid.SHIFT;

		private final LandGrid.Cursor cursor = new LandGrid.Cursor();
		private final TerrainSurfaceSampler.Sample scratch = new TerrainSurfaceSampler.Sample();

		private LandBits() {}

		/** One directory until sampling or the next topology clear. Called under the owner's lookup lock. */
		public void keepHeights() {
			if (GeodesicLandRegions.this.grid.heights == null) GeodesicLandRegions.this.grid.heights = new LandHeights();
		}
		public @org.jetbrains.annotations.Nullable LandHeights heights() { return GeodesicLandRegions.this.grid.heights; }
		public void releaseHeights() { GeodesicLandRegions.this.grid.heights = null; }

		/** 1 LAND, 0 not LAND, -1 when the node's bit is not stored yet; never samples. */
		public int peek(int gridX, int gridZ) { return GeodesicLandRegions.this.grid.peek(this.cursor, gridX, gridZ); }

		/** Stores a bit the caller knows from the same terrain, such as a sample the world's saved index holds. */
		public void store(int gridX, int gridZ, boolean land) { GeodesicLandRegions.this.grid.store(this.cursor, gridX, gridZ, land); }

		/** The node's LAND bit, sampled through {@code sampler} on this thread when nobody has stored it. */
		public boolean land(int gridX, int gridZ, TerrainSurfaceSampler sampler) {
			return GeodesicLandRegions.this.grid.land(this.cursor, gridX, gridZ, sampler, null, this.scratch);
		}

		/**
		 * The LAND around a block, for the searches of one lookup.
		 *
		 * @param spreadBlocks how far from that block another may lie that is searched from
		 * @param reachBlocks the radius of each search
		 * @param terrain LAND at a node whose bit is not stored yet; it stores the bit
		 * @param check called often; it throws when the lookup has to stop
		 */
		public LandDisk disk(int blockX, int blockZ, int spreadBlocks, int reachBlocks, NearestCoarseLand.GridLand terrain, Runnable check) {
			return new LandDisk(GeodesicLandRegions.this.grid, blockX, blockZ, spreadBlocks, reachBlocks, terrain, check);
		}
	}

	public LandBits landBits() { return new LandBits(); }

	/** Tiles of 32 by 32 nodes the shared LAND bits hold now. */
	public int landTiles() { return this.grid.tileCount(); }

	/** Drops the shared LAND bits only; they are sampled again when asked for. */
	public void clearLandBits() { this.grid.clear(); }

	/** Test hook; the consumer runs on the flooding thread, which holds no lock then, and may hold it there. */
	public void probe(@org.jetbrains.annotations.Nullable java.util.function.Consumer<FloodStage> probe) { this.probe = probe; }

	private void at(FloodStage stage) {
		var watching = this.probe;
		if (watching != null) watching.accept(stage);
	}

	public RefusedLand refused() { return this.refused; }

	public record Stats(long buildCount, long samples, long discoveryNanos, long multisourceNanos) {}
	public Stats stats() { return new Stats(this.builds.sum(), this.samples.sum(), this.discoveryNanos.sum(), this.multisourceNanos.sum()); }

	/** Floods that stopped for an older flood of the same tiles and looked again (each looked again at most once per meeting). */
	public long yieldedFloods() { return this.yieldedFloods.sum(); }

	/** Floods that completed a region another flood had already published; the claims make this 0. */
	public long duplicateFloods() { return this.duplicateFloods.sum(); }

	/** Floods running now. */
	public int floodsInFlight() {
		return (int) this.claims.values().stream().filter(flood -> !flood.completed).distinct().count();
	}
	public List<GeodesicLandRegion> regions() {
		synchronized (this.indexLock) { return List.copyOf(this.completed); }
	}
	public long retainedBytes() {
		synchronized (this.indexLock) { return BASE_BYTES + this.regionBytes + indexBytes(this.buckets.size(), this.bucketReferences) + this.refused.bytes() + this.grid.retainedBytes(); }
	}

	/** Drops completed results; refused land stays remembered. Timings/counters remain cumulative so callers can measure deltas. */
	public void clear() {
		this.buildLock.lock();
		try {
			synchronized (this.indexLock) {
				this.completed = new ArrayList<>();
				this.flooded = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
				this.buckets = new Long2ObjectOpenHashMap<>();
				this.regionBytes = 0;
				this.bucketReferences = 0;
				this.indexVersion++;
			}
			this.claims.values().removeIf(flood -> flood.completed);
			this.grid.clear();
		} finally { this.buildLock.unlock(); }
	}

	/** Input is aligned BLOCK coordinates. SEA is empty; cancellation or incomplete discovery publishes nothing. */
	public Optional<GeodesicLandRegion> regionAt(int blockX, int blockZ) {
		if (this.bound == null) throw new IllegalStateException("Supply a sampler for an unbound geodesic cache");
		return regionAt(blockX, blockZ, this.bound);
	}

	public Optional<GeodesicLandRegion> regionAt(int blockX, int blockZ, LongConsumer nearestCoarseGuard) {
		if (this.bound == null) throw new IllegalStateException("Supply a sampler for an unbound geodesic cache");
		return regionAt(blockX, blockZ, new Work(this.bound.sampler, this.bound.cancelled, this.bound.limits,
			this.bound.preflight, Objects.requireNonNull(nearestCoarseGuard), null));
	}

	public Optional<GeodesicLandRegion> regionAt(int blockX, int blockZ, TerrainSurfaceSampler sampler, BooleanSupplier cancelled,
		Limits limits, LongConsumer preflight) {
		return regionAt(blockX, blockZ, new Work(Objects.requireNonNull(sampler), cancelled, limits, preflight, null, null));
	}

	/** The optional raw coarse guard receives the nearest packed 256-grid site; it must not reenter this cache. */
	public Optional<GeodesicLandRegion> regionAt(int blockX, int blockZ, TerrainSurfaceSampler sampler, BooleanSupplier cancelled,
		Limits limits, LongConsumer preflight, LongConsumer nearestCoarseGuard) {
		return regionAt(blockX, blockZ, new Work(Objects.requireNonNull(sampler), cancelled, limits, preflight,
			Objects.requireNonNull(nearestCoarseGuard), null));
	}

	/** As above; terrain is the thread-safe sampler of the same terrain a sampling pool may use, or null. */
	public Optional<GeodesicLandRegion> regionAt(int blockX, int blockZ, TerrainSurfaceSampler sampler,
		@org.jetbrains.annotations.Nullable TerrainSurfaceSampler terrain, BooleanSupplier cancelled, Limits limits, LongConsumer preflight,
		LongConsumer nearestCoarseGuard) {
		return regionAt(blockX, blockZ, new Work(Objects.requireNonNull(sampler), cancelled, limits, preflight,
			Objects.requireNonNull(nearestCoarseGuard), terrain));
	}

	Optional<GeodesicLandRegion> regionAt(int blockX, int blockZ, TerrainSurfaceSampler sampler,
		@org.jetbrains.annotations.Nullable TerrainSurfaceSampler terrain, BooleanSupplier cancelled, Limits limits,
		LongConsumer preflight, LongConsumer nearestCoarseGuard, Runnable onClosure) {
		return regionAt(blockX, blockZ, new Work(sampler, cancelled, limits, preflight, nearestCoarseGuard, terrain), onClosure);
	}

	GeodesicLandRegion cachedRegionAt(int blockX, int blockZ) {
		return find(blockX / FINE_SPACING, blockZ / FINE_SPACING);
	}

	private Optional<GeodesicLandRegion> regionAt(int blockX, int blockZ, Work work) {
		return regionAt(blockX, blockZ, work, () -> {});
	}

	private Optional<GeodesicLandRegion> regionAt(int blockX, int blockZ, Work work, Runnable onClosure) {
		if (blockX % FINE_SPACING != 0 || blockZ % FINE_SPACING != 0) throw new IllegalArgumentException("Geodesic seed is not 16-grid aligned");
		check(work.cancelled);
		int gx = blockX / FINE_SPACING, gz = blockZ / FINE_SPACING;
		var cached = find(gx, gz);
		if (cached != null) return guardedHit(cached, gx, gz, work);
		var refusal = this.refused.find(RefusedLand.Grid.FINE, work.limits, blockX, blockZ);
		if (refusal != null) throw refusal.failure(blockX, blockZ);
		onClosure.run();
		var flood = new Flood(this.floodAges.incrementAndGet(), gx, gz);
		try {
			for (;;) {
				Flood older;
				try {
					GeodesicLandRegion result = build(gx, gz, work, flood);
					if (result == null) return Optional.empty();
					GeodesicLandRegion held = publish(result, work, true);
					this.builds.increment();
					if (held != result && floodPublished(held)) this.duplicateFloods.increment();
					at(FloodStage.PUBLISHED);
					flood.complete(this.claims);
					return Optional.of(held);
				} catch (FloodYield yielded) {
					older = yielded.older;
				}
				this.yieldedFloods.increment();
				flood.giveBack(this.claims);
				// The discarded flood's workspace is reported back before the wait: a waiting flood holds no heap.
				need(work, 0);
				at(FloodStage.YIELDED);
				if (older != null) older.await(work.cancelled);
				check(work.cancelled);
				cached = find(gx, gz);
				if (cached != null) return guardedHit(cached, gx, gz, work);
				refusal = this.refused.find(RefusedLand.Grid.FINE, work.limits, blockX, blockZ);
				if (refusal != null) throw refusal.failure(blockX, blockZ);
				flood.restart();
			}
		} finally {
			flood.close(this.claims);
		}
	}

	/** Thrown inside a flood that must stop for an older one (null: the region holding its start was published meanwhile). */
	private static final class FloodYield extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final transient @org.jetbrains.annotations.Nullable Flood older;

		FloodYield(@org.jetbrains.annotations.Nullable Flood older) {
			super(null, null, false, false);
			this.older = older;
		}
	}

	/** One request's flood; its age is kept across restarts, so it is never overtaken by a flood that asked later. */
	private final class Flood {
		private static final Object SEARCHING = new Object(), SEARCHED = new Object();
		private final long age;
		private final int seedX, seedZ;
		private final java.util.concurrent.CompletableFuture<Void> done = new java.util.concurrent.CompletableFuture<>();
		/**
		 * SEARCHING, SEARCHED (the region is being labelled and published, so nobody takes this flood's tiles any more), or the
		 * older flood that displaced this one. Displacing and ending the search both leave SEARCHING by compare-and-set.
		 */
		private final java.util.concurrent.atomic.AtomicReference<Object> state = new java.util.concurrent.atomic.AtomicReference<>(SEARCHING);
		private volatile boolean completed;
		private LongOpenHashSet held = new LongOpenHashSet();
		private long lastTile = Long.MIN_VALUE;

		Flood(long age, int seedX, int seedZ) { this.age = age; this.seedX = seedX; this.seedZ = seedZ; }

		/**
		 * Claims the LAND node's tile, or stops this flood: an older flood or one that has finished its search holds it, an older
		 * flood displaced us, or the region holding our start was published (by a flood whose tiles we reach only after it
		 * gave them back).
		 */
		void claim(int gx, int gz) {
			stopIfDisplaced();
			long key = it.unimi.dsi.fastutil.HashCommon.mix(pack(gx >> LandGrid.SHIFT, gz >> LandGrid.SHIFT));
			if (key == this.lastTile) return;
			this.lastTile = key;
			if (this.held.contains(key)) return;
			Flood owner = GeodesicLandRegions.this.claims.compute(key, (ignored, current) -> {
				if (current == null || current == this || current.completed) return this;
				return current.age > this.age && current.displacedBy(this) ? this : current;
			});
			if (owner != this) throw new FloodYield(owner);
			this.held.add(key);
			if (find(this.seedX, this.seedZ) != null) throw new FloodYield(null);
			at(this.held.size() == 1 ? FloodStage.CLAIMED_FIRST : FloodStage.CLAIMED);
		}

		void stopIfDisplaced() {
			if (this.state.get() instanceof Flood taker) throw new FloodYield(taker);
		}

		/** True when this flood now yields to the older one: it was still searching, or another older flood had displaced it already. */
		private boolean displacedBy(Flood older) {
			for (;;) {
				Object now = this.state.get();
				if (now == SEARCHED) return false;
				if (now != SEARCHING || this.state.compareAndSet(SEARCHING, older)) return true;
			}
		}

		/** The search is over, unless an older flood displaced this one first: then this flood stops for it. */
		void searched() {
			if (!this.state.compareAndSet(SEARCHING, SEARCHED)) throw new FloodYield((Flood) this.state.get());
		}

		/** Published: the tiles go back, and whoever waits looks in the index. */
		void complete(java.util.concurrent.ConcurrentHashMap<Long, Flood> claims) {
			this.completed = true;
			giveBack(claims);
			this.done.complete(null);
		}

		void giveBack(java.util.concurrent.ConcurrentHashMap<Long, Flood> claims) {
			var keys = this.held;
			if (keys != null) for (long key : keys) claims.remove(key, this);
			this.held = new LongOpenHashSet();
			this.lastTile = Long.MIN_VALUE;
		}

		/** After the wait: the displacement is over (the displacer may have completed another region, or failed). */
		void restart() { this.state.set(SEARCHING); }

		/** Every way out: a flood that did not complete gives back its tiles and releases whoever waits for it. */
		void close(java.util.concurrent.ConcurrentHashMap<Long, Flood> claims) {
			if (!this.completed) {
				giveBack(claims);
				this.done.complete(null);
			}
		}

		void await(BooleanSupplier cancelled) {
			try {
				for (;;) {
					check(cancelled);
					try {
						this.done.get(25, TimeUnit.MILLISECONDS);
						return;
					} catch (java.util.concurrent.TimeoutException waiting) {
						// Check cancellation again.
					} catch (java.util.concurrent.ExecutionException impossible) {
						return;
					}
				}
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new CancellationException("Waiting for another geodesic LAND flood was interrupted");
			}
		}
	}

	private static Optional<GeodesicLandRegion> guardedHit(GeodesicLandRegion cached, int gx, int gz, Work work) {
		if (work.nearestCoarseGuard != null && cached.coarseSourceCount() > 0) {
			int index = cached.indexOfFine(gx, gz);
			work.nearestCoarseGuard.accept(cached.coarseSource(cached.sourceOrdinalAtNode(index)));
			check(work.cancelled);
		}
		return Optional.of(cached);
	}

	/** Installs an already complete region for the same sampler. A duplicate region reuses the earlier object. */
	public GeodesicLandRegion remember(GeodesicLandRegion region) {
		return remember(region, this.bound == null ? new Work(null, () -> false, Limits.PRODUCTION, ignored -> {}, null, null) : this.bound);
	}

	public GeodesicLandRegion remember(GeodesicLandRegion region, BooleanSupplier cancelled, LongConsumer preflight) {
		return remember(region, new Work(null, cancelled, Limits.PRODUCTION, preflight, null, null));
	}

	private GeodesicLandRegion remember(GeodesicLandRegion region, Work work) {
		Objects.requireNonNull(region);
		return publish(region, work, false);
	}

	private boolean floodPublished(GeodesicLandRegion region) {
		synchronized (this.indexLock) { return this.flooded.contains(region); }
	}

	private record IndexEntries(@org.jetbrains.annotations.Nullable GeodesicLandRegion cached, @org.jetbrains.annotations.Nullable LongOpenHashSet buckets,
		@org.jetbrains.annotations.Nullable Long2ObjectOpenHashMap<long[]> masks) {
		/** The index changed while the entries were built and showed an overlap: build them again against the new index. */
		static final IndexEntries AGAIN = new IndexEntries(null, null, null);
	}

	/**
	 * The region's index entries are built and checked against the index outside every lock (4 M nodes take about 100 ms); the
	 * build lock and the index lock are then held only to publish them, provided nothing was published or cleared meanwhile.
	 */
	private GeodesicLandRegion publish(GeodesicLandRegion region, Work work, boolean flood) {
		for (;;) {
			long version;
			synchronized (this.indexLock) { version = this.indexVersion; }
			var entries = indexEntries(region, work, version);
			if (entries == IndexEntries.AGAIN) continue;
			if (entries.cached() != null) return entries.cached();
			lock(work.cancelled);
			try {
				synchronized (this.indexLock) {
					if (this.indexVersion != version) continue;
					for (long bucket : entries.buckets()) {
						var candidates = this.buckets.get(bucket);
						if (candidates == null) {
							candidates = new ArrayList<>(1);
							this.buckets.put(bucket, candidates);
						}
						candidates.add(new BucketRegion(region, entries.masks().get(bucket)));
					}
					this.completed.add(region);
					if (flood) this.flooded.add(region);
					this.regionBytes += region.retainedBytes();
					this.bucketReferences += entries.buckets().size();
					this.indexVersion++;
				}
				return region;
			} finally { this.buildLock.unlock(); }
		}
	}

	private IndexEntries indexEntries(GeodesicLandRegion region, Work work, long version) {
		check(work.cancelled);
		var cached = find(region.anchorBlockX() / FINE_SPACING, region.anchorBlockZ() / FINE_SPACING);
		if (cached != null) {
			if (!sameRegion(cached, region, work.cancelled)) throw new IllegalArgumentException("Conflicting geodesic region at canonical anchor");
			return new IndexEntries(cached, null, null);
		}
		if (region.nodeCount() > work.limits.maxFineRegionNodes() || (long) region.bounds().maxX() - region.bounds().minX() > work.limits.maxExtentBlocks()
			|| (long) region.bounds().maxZ() - region.bounds().minZ() > work.limits.maxExtentBlocks()) {
			throw new IllegalArgumentException("Complete region exceeds this workspace's bounds");
		}
		var keys = new Points(region.retainedBytes(), bytes -> need(work, bytes));
		boolean empty;
		synchronized (this.indexLock) { empty = this.buckets.isEmpty(); }
		for (int run = 0, visits = 0; run < region.runCount(); run++) {
			long first = region.runStart(run);
			int gx = x(first), gz = z(first), end = gz + region.runNodes(run);
			for (; gz < end; gz = (gz | (RATIO - 1)) + 1) {
				if ((visits++ & 127) == 0) check(work.cancelled);
				long key = bucket(gx, gz);
				if (!empty && indexed(key, gx, gz, end)) {
					// The same region may have been published after the anchor check.
					synchronized (this.indexLock) { if (this.indexVersion != version) return IndexEntries.AGAIN; }
					throw new IllegalArgumentException("Overlapping geodesic regions");
				}
				keys.add(key, 0);
			}
		}
		int unique = keys.size(), addedBuckets = 0;
		long indexedBuckets, references;
		synchronized (this.indexLock) {
			for (long bucket : keys.set) if (!this.buckets.containsKey(bucket)) addedBuckets++;
			indexedBuckets = this.buckets.size();
			references = this.bucketReferences;
		}
		// Both index tables/list backings can coexist during growth; admit them before mutating any cache entry.
		need(work, region.retainedBytes() + keys.bytes() + 64L * unique + indexBytes(indexedBuckets + addedBuckets, references + unique));
		var masks = new Long2ObjectOpenHashMap<long[]>(unique);
		for (long bucket : keys.set) masks.put(bucket, new long[RATIO * RATIO / Long.SIZE]);
		for (int run = 0, visits = 0; run < region.runCount(); run++) {
			long first = region.runStart(run);
			int gx = x(first), gz = z(first), end = gz + region.runNodes(run);
			for (; gz < end; gz = (gz | (RATIO - 1)) + 1) {
				if ((visits++ & 127) == 0) check(work.cancelled);
				long[] mask = masks.get(bucket(gx, gz));
				int at = bucketIndex(gx, gz);
				mask[at / Long.SIZE] |= column(at, end - gz);
			}
		}
		check(work.cancelled);
		return new IndexEntries(null, keys.set, masks);
	}

	/** In the in-memory index a column of 16 consecutive z positions never straddles a word. */
	private static long column(int at, int remaining) {
		int count = Math.min(remaining, RATIO - at % RATIO);
		return ((1L << count) - 1) << (at % Long.SIZE);
	}

	/** Whether the index holds any node of one bucket run. */
	private boolean indexed(long key, int gx, int gz, int end) {
		synchronized (this.indexLock) {
			var candidates = this.buckets.get(key);
			if (candidates == null) return false;
			int at = bucketIndex(gx, gz);
			long bits = column(at, end - gz);
			for (var candidate : candidates) if ((candidate.mask[at / Long.SIZE] & bits) != 0) return true;
			return false;
		}
	}

	private GeodesicLandRegion build(int gx, int gz, Work work, Flood flood) {
		Search search = null;
		long seedGuardNanos = 0;
		long start = System.nanoTime();
		try {
			var sample = new TerrainSurfaceSampler.Sample();
			if (!land(gx, gz, work, sample, new LandGrid.Cursor())) { check(work.cancelled); return null; }
			boolean notified = false;
			long seed = pack(gx, gz);
			if (work.nearestCoarseGuard != null && GeodesicLandRegion.onCoarseGrid(seed)) {
				check(work.cancelled);
				long guardStart = System.nanoTime();
				try { work.nearestCoarseGuard.accept(GeodesicLandRegion.coarseOf(seed)); }
				finally { seedGuardNanos = System.nanoTime() - guardStart; }
				check(work.cancelled);
				notified = true;
			}
			search = new Search(gx, gz, work, sample, notified, flood);
			search.close();
			flood.searched();
			at(FloodStage.SEARCHED);
		} catch (FineDiscoveryLimitException | LandmassLimitException limit) {
			// The land reached so far all belongs to the over-limit region: remember it so no lookup floods it again. Its masks
			// are far smaller than the flood workspace that has just been released, so no separate preflight is taken.
			long[] reached = search == null ? new long[] {pack(gx, gz)} : search.reached();
			this.refused.add(RefusedLand.Patch.of(RefusedLand.Grid.FINE, work.limits,
				limit instanceof FineDiscoveryLimitException fine ? fine.reason() : null, reached));
			throw limit;
		} finally {
			this.discoveryNanos.add(System.nanoTime() - start - seedGuardNanos - (search == null ? 0L : search.guardNanos));
		}
		start = System.nanoTime();
		try {
			return search.label();
		} finally {
			this.multisourceNanos.add(System.nanoTime() - start);
		}
	}

	/**
	 * One region's search, node by node. With a thread-safe terrain or the player's checkpointed heightmap we close it by tiles before
	 * the coarse guard reads LAND across the region. A region over a limit is searched node by node to the end, so
	 * its refusal and the land remembered with it are always that search's.
	 */
	private final class Search implements LandTileFlood.Owner {
		private static final int FIRST_LAND = 64;
		private static final long TILE_STEP_BYTES = 128L * 1024;
		private final Work work;
		private final TerrainSurfaceSampler.Sample sample;
		private final LandGrid.Cursor cursor = new LandGrid.Cursor();
		private final Flood flood;
		private Points seen;
		private long[] land;
		/** The closed region, when tiles closed it; {@link #land} then holds only what was found node by node before. */
		private @org.jetbrains.annotations.Nullable LandTileFlood closed;
		private long reported;
		private int count, sources;
		private final int seedX, seedZ;
		private int minX, maxX, minZ, maxZ;
		private long guardNanos;
		private boolean guarded;
		private @org.jetbrains.annotations.Nullable RuntimeException heapRefusal;

		Search(int gx, int gz, Work work, TerrainSurfaceSampler.Sample sample, boolean guarded, Flood flood) {
			this.work = work;
			this.flood = flood;
			flood.claim(gx, gz);
			this.sample = sample;
			this.guarded = guarded || work.nearestCoarseGuard == null;
			this.seedX = this.minX = this.maxX = gx;
			this.seedZ = this.minZ = this.maxZ = gz;
			long seed = pack(gx, gz);
			this.seen = new Points(0, this::report);
			report(this.seen.bytes() + landBytes(FIRST_LAND));
			this.land = new long[FIRST_LAND];
			this.seen.add(seed, landBytes(FIRST_LAND));
			accept(seed);
		}

		void close() {
			boolean byTiles = this.work.terrain != null || FloodSamples.checked(this.work.sampler);
			for (int head = 0; head < this.count;) {
				// Every node at this distance has been discovered before any node in the layer is expanded.
				int layerEnd = this.count;
				boolean guardNow = !this.guarded && this.sources != 0;
				long nearest = guardNow ? nearestSource(head, layerEnd) : 0;
				long before = this.reported;
				RuntimeException noHeap = null;
				if (byTiles && (this.guarded || guardNow)) {
					byTiles = false;
					if (!guardNow || !coarseRefused(nearest)) noHeap = closeByTiles();
				}
				if (guardNow) guard(nearest, before);
				if (noHeap != null) throw noHeap;
				if (this.closed != null) {
					adopt(this.closed);
					return;
				}
				while (head < layerEnd) {
					check(this.work.cancelled);
					long node = this.land[head++];
					for (int[] step : STEPS) {
						int nx = x(node) + step[0], nz = z(node) + step[1];
						if (nx < MIN_GRID || nx > MAX_GRID || nz < MIN_GRID || nz > MAX_GRID) continue;
						long next = pack(nx, nz);
						if (this.seen.set.contains(next)) continue;
						if (this.seen.size() == this.work.limits.maxFineRegionNodes()) throw limit(IncompleteReason.CLASSIFIED_NODES);
						this.seen.add(next, landBytes(this.land.length));
						if (!land(nx, nz, this.work, this.sample, this.cursor)) continue;
						this.flood.claim(nx, nz);
						accept(next);
					}
				}
			}
			check(this.work.cancelled);
			this.seen = null;
		}

		/**
		 * Leaves {@link #closed} null when the region exceeds a limit. A heap refusal is returned while the guard is due, for the caller to throw
		 * after the guard: land that is too large has to be refused as such, and remembered, however little heap there is.
		 */
		private @org.jetbrains.annotations.Nullable RuntimeException closeByTiles() {
			long before = this.reported;
			var tiles = new LandTileFlood(GeodesicLandRegions.this.grid, this.work.sampler, this.work.terrain, this.work.limits, this);
			RuntimeException noHeap = null;
			try {
				if (tiles.close(this.seedX, this.seedZ)) {
					// A small flood can finish below the first reporting step. Refusal here still lets the guard run.
					if (!this.guarded) {
						long held = before + LandTileFlood.workspaceBytes(tiles.tiles());
						if (held > this.reported) report(held);
					}
					this.closed = tiles;
					return null;
				}
			} catch (RuntimeException failure) {
				if (this.guarded || failure != this.heapRefusal) throw failure;
				noHeap = failure;
			} finally {
				GeodesicLandRegions.this.batchSamples.add(tiles.releaseSamples());
			}
			report(before);
			return noHeap;
		}

		private void adopt(LandTileFlood tiles) {
			check(this.work.cancelled);
			// Each classified node counts as one LAND test, as it does when it is reached node by node.
			GeodesicLandRegions.this.samples.add(tiles.classified() - this.seen.size());
			this.seen = null;
			this.count = tiles.land();
			this.sources = tiles.coarseNodes();
			this.minX = tiles.minX(); this.minZ = tiles.minZ();
			this.maxX = tiles.maxX(); this.maxZ = tiles.maxZ();
		}

		@Override
		public void stopIfAsked() {
			check(this.work.cancelled);
			this.flood.stopIfDisplaced();
		}

		@Override public void claim(int gridX, int gridZ) { this.flood.claim(gridX, gridZ); }

		/**
		 * The tiles take little: what the flood needs is room for the region of the LAND it has found, as {@link #label} will ask for it.
		 * It asks as it goes along, so a flood that cannot end stops early and an older one sees its need in time. It asks in fixed steps of at most
		 * a quarter: tiles come in the order the pool samples them, and that must not change what a flood holds once it has found this much.
		 */
		@Override
		public void grown(int land, int tiles) {
			long bytes = labelBytes(this.seen.bytes() + landBytes(this.land.length) + LandTileFlood.workspaceBytes(tiles), land, 1);
			bytes -= bytes % Math.max(TILE_STEP_BYTES, Long.highestOneBit(bytes) / 4);
			if (bytes > this.reported) report(bytes);
		}

		private void report(long bytes) {
			this.reported = bytes;
			try {
				need(this.work, bytes);
			} catch (CancellationException stopped) {
				throw stopped;
			} catch (RuntimeException refusal) {
				this.heapRefusal = refusal;
				throw refusal;
			}
		}

		private boolean coarseRefused(long site) {
			return GeodesicLandRegions.this.refused.find(RefusedLand.Grid.COARSE, this.work.limits, x(site) * GeodesicLandRegion.COARSE_SPACING,
				z(site) * GeodesicLandRegion.COARSE_SPACING) != null;
		}

		private long nearestSource(int from, int to) {
			long nearest = 0;
			boolean found = false;
			for (int i = from; i < to; i++) {
				if ((i & 1023) == 0) check(this.work.cancelled);
				long point = this.land[i];
				if (!GeodesicLandRegion.onCoarseGrid(point)) continue;
				long site = GeodesicLandRegion.coarseOf(point);
				if (!found || NearestCoarseLand.compareSigned(site, nearest) < 0) {
					nearest = site;
					found = true;
				}
			}
			if (!found) throw new IllegalStateException("First geodesic source layer is missing its source");
			return nearest;
		}

		/** The guard can borrow the future label space. Both the node search and the closed tiles are still live. */
		private void guard(long nearest, long before) {
			long searched = this.reported;
			long held = before + (this.closed == null ? 0L : LandTileFlood.workspaceBytes(this.closed.tiles()));
			if (searched != held) report(held);
			check(this.work.cancelled);
			long start = System.nanoTime();
			try { this.work.nearestCoarseGuard.accept(nearest); }
			finally { this.guardNanos = System.nanoTime() - start; }
			this.guarded = true;
			check(this.work.cancelled);
			if (searched != held) report(searched);
		}

		private void accept(long point) {
			this.minX = Math.min(this.minX, x(point)); this.minZ = Math.min(this.minZ, z(point));
			this.maxX = Math.max(this.maxX, x(point)); this.maxZ = Math.max(this.maxZ, z(point));
			if ((long) (this.maxX - this.minX) * FINE_SPACING > this.work.limits.maxExtentBlocks()
				|| (long) (this.maxZ - this.minZ) * FINE_SPACING > this.work.limits.maxExtentBlocks()) throw limit(IncompleteReason.EXTENT);
			if (GeodesicLandRegion.onCoarseGrid(point)) this.sources++;
			if (this.count == this.land.length) {
				int size = Math.min(this.work.limits.maxFineRegionNodes(), this.land.length * 2);
				report(landBytes(this.land.length) + this.seen.bytes() + landBytes(size));
				this.land = Arrays.copyOf(this.land, size);
			}
			this.land[this.count++] = point;
		}

		GeodesicLandRegion label() {
			long held = landBytes(this.land.length) + (this.closed == null ? 0L : LandTileFlood.workspaceBytes(this.closed.tiles()));
			need(this.work, labelBytes(held, this.count, this.sources));
			long[] nodes = nodes();
			this.land = null;
			this.closed = null;
			var region = GeodesicLabels.label(nodes, this.sources, new HydrologyBounds(this.minX * FINE_SPACING, this.minZ * FINE_SPACING,
				this.maxX * FINE_SPACING, this.maxZ * FINE_SPACING), anchor(nodes), this.work.cancelled);
			check(this.work.cancelled);
			return region;
		}

		/** In storage order. */
		private long[] nodes() {
			if (this.closed != null) return this.closed.nodes();
			long[] nodes = this.count == this.land.length ? this.land : Arrays.copyOf(this.land, this.count);
			Arrays.sort(nodes);
			return nodes;
		}

		/** The signed-minimum node: in the first column, which stores its negative z last. */
		private static long anchor(long[] nodes) {
			long anchor = nodes[0];
			for (int i = 1; i < nodes.length && x(nodes[i]) == x(anchor); i++) if (z(nodes[i]) < z(anchor)) anchor = nodes[i];
			return anchor;
		}

		/** Listing the nodes beside what the search still holds, then labelling them, when that is gone. */
		private static long labelBytes(long held, int land, int sources) {
			return GeodesicLandRegion.bytesFor(land, sources) + Math.max(held, sources == 0 ? 0L : GeodesicLabels.workspaceBytes(land));
		}

		private static long landBytes(int capacity) { return 32L + 8L * capacity; }
		long[] reached() { return Arrays.copyOf(this.land, this.count); }
		private FineDiscoveryLimitException limit(IncompleteReason reason) {
			check(this.work.cancelled);
			return new FineDiscoveryLimitException(reason, this.work.limits, this.seedX * FINE_SPACING, this.seedZ * FINE_SPACING);
		}
	}

	/** Outstanding temporary payload is included when growing a primitive hash table. */
	private static final class Points {
		private final long baseline;
		private final LongConsumer need;
		private LongOpenHashSet set;
		private int expected = 64;

		Points(long baseline, LongConsumer need) {
			this.baseline = baseline;
			this.need = need;
			this.need.accept(this.baseline + bytes());
			this.set = new LongOpenHashSet(this.expected);
		}

		void add(long key, long otherTemporary) {
			if (this.set.contains(key)) return;
			if (this.set.size() == this.expected) {
				int next = this.expected * 2;
				this.need.accept(this.baseline + otherTemporary + bytes() + setBytes(next));
				var grown = new LongOpenHashSet(next);
				grown.addAll(this.set);
				this.set = grown;
				this.expected = next;
			}
			this.set.add(key);
		}

		int size() { return this.set.size(); }
		long bytes() { return setBytes(this.expected); }
		private static long setBytes(int expected) { return 128L + 24L * expected; }
	}

	private boolean land(int gx, int gz, Work work, TerrainSurfaceSampler.Sample sample, LandGrid.Cursor cursor) {
		check(work.cancelled);
		this.samples.increment();
		return this.grid.land(cursor, gx, gz, work.sampler, work.terrain, sample);
	}

	private GeodesicLandRegion find(int gx, int gz) {
		synchronized (this.indexLock) {
			var candidates = this.buckets.get(bucket(gx, gz));
			if (candidates != null) {
				int at = bucketIndex(gx, gz);
				for (var candidate : candidates) if (candidate.contains(at)) return candidate.region;
			}
			return null;
		}
	}

	private boolean sameRegion(GeodesicLandRegion a, GeodesicLandRegion b, BooleanSupplier cancelled) {
		if (a == b) return true;
		if (!a.bounds().equals(b.bounds()) || a.nodeCount() != b.nodeCount() || a.coarseSourceCount() != b.coarseSourceCount()) return false;
		for (int i = 0; i < a.coarseSourceCount(); i++) if (a.coarseSource(i) != b.coarseSource(i)) return false;
		for (int i = 0; i < a.nodeCount(); i++) {
			if ((i & 1023) == 0) check(cancelled);
			if (a.node(i) != b.node(i) || a.sourceOrdinalAtNode(i) != b.sourceOrdinalAtNode(i) || a.distanceStepsAtNode(i) != b.distanceStepsAtNode(i)) return false;
		}
		return true;
	}

	private void need(Work work, long temporary) { work.preflight.accept(this.retainedBytes() + temporary); }
	private static void check(BooleanSupplier cancelled) {
		if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new CancellationException("Geodesic LAND region discovery cancelled");
	}
	private void lock(BooleanSupplier cancelled) {
		try {
			for (;;) {
				check(cancelled);
				if (this.buildLock.tryLock(25, TimeUnit.MILLISECONDS)) return;
			}
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new CancellationException("Waiting for geodesic LAND discovery was interrupted");
		}
	}

	private record Work(TerrainSurfaceSampler sampler, BooleanSupplier cancelled, Limits limits, LongConsumer preflight,
		LongConsumer nearestCoarseGuard, @org.jetbrains.annotations.Nullable TerrainSurfaceSampler terrain) {
		Work {
			Objects.requireNonNull(cancelled);
			Objects.requireNonNull(limits);
			Objects.requireNonNull(preflight);
			if (limits.maxClassifiedNodes() > Limits.PRODUCTION.maxClassifiedNodes() || limits.maxFineRegionNodes() > Limits.PRODUCTION.maxFineRegionNodes()
				|| limits.maxExtentBlocks() > Limits.PRODUCTION.maxExtentBlocks()) throw new IllegalArgumentException("Region limits exceed the fixed maximum");
		}
	}
	private record BucketRegion(GeodesicLandRegion region, long[] mask) {
		boolean contains(int index) { return (this.mask[index / Long.SIZE] & 1L << (index % Long.SIZE)) != 0; }
	}

	private static long indexBytes(long buckets, long references) { return 128L * buckets + 104L * references; }
	private static long bucket(int gx, int gz) { return pack(Math.floorDiv(gx, RATIO), Math.floorDiv(gz, RATIO)); }
	private static int bucketIndex(int gx, int gz) { return Math.floorMod(gx, RATIO) * RATIO + Math.floorMod(gz, RATIO); }
}
