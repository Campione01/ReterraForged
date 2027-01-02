package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;

/**
 * A landmass is the closure of checked eight-neighbour candidates between 256-block LAND samples. Every edge requires
 * four-neighbour connectivity on the world-aligned 16-block grid inside the intersection of its endpoints' 768-block windows. Continent keys, solve
 * quality, request order and previously resolved landmasses play no part. Connected fine land uses its geodesic nearest coarse
 * source. Each closed source-free 16-grid component has its own identity. Off-grid LAND reaches a represented owner
 * only over a witnessed cardinal LAND path, without changing the fixed-grid identity.
 */
public final class CanonicalLandmassResolver {
	public static final int ALGORITHM_VERSION = 6;
	public static final int COARSE_SPACING = 256;
	public static final int CONNECTION_SPACING = 16;
	public static final int OCEAN_GUARD_CELLS = 2;
	private static final int WINDOW_RADIUS = 768;
	/**
	 * A scope's allowance, included in every requirement it reports. With 262,144 entries, the six-word
	 * terrain snapshots and the primitive tables even through rehash fit in 16 MiB, the coarse memo in 7.
	 * The last MiB covers the subgrid search, one caller's {@link FloodSamples} batch and its discovery cell batch.
	 */
	public static final long SCOPE_MEMO_BYTES = 24L << 20;
	private static final int[][] COARSE_NEIGHBORS = {{0, -1}, {-1, 0}, {1, 0}, {0, 1}, {-1, -1}, {1, -1}, {-1, 1}, {1, 1}};
	private static final int[][] FINE_NEIGHBORS = {{0, -1}, {-1, 0}, {1, 0}, {0, 1}};
	private final Limits limits;

	/**
	 * maxClassifiedNodes bounds the coarse identity graph ("too large"); maxFineRegionNodes bounds one 16-grid region flood,
	 * a session limit (decision 15). The two-value form uses one bound for both.
	 */
	public record Limits(int maxClassifiedNodes, int maxExtentBlocks, int maxFineRegionNodes) {
		public static final Limits PRODUCTION = new Limits(4_000_000, 160_529, 1 << 25);
		public static final Limits BEFORE_LARGE_LANDMASSES = new Limits(PRODUCTION.maxClassifiedNodes, PRODUCTION.maxExtentBlocks, 1 << 23);

		/** A stored refusal covers only the reached part. A flood from the other end must stop at the same limit. */
		public static Limits forWorld(int rulesVersion) {
			return rulesVersion >= WorldRules.LARGE_LANDMASSES ? PRODUCTION : BEFORE_LARGE_LANDMASSES;
		}

		public boolean fixed() { return equals(PRODUCTION) || equals(BEFORE_LARGE_LANDMASSES); }

		public Limits {
			if (maxClassifiedNodes < 1 || maxExtentBlocks < COARSE_SPACING || maxFineRegionNodes < 1) throw new IllegalArgumentException("Invalid identity limits");
		}

		public Limits(int maxClassifiedNodes, int maxExtentBlocks) {
			this(maxClassifiedNodes, maxExtentBlocks, maxClassifiedNodes);
		}
	}

	public CanonicalLandmassResolver() { this(Limits.PRODUCTION); }

	/** The player lookup's sampling checkpoint travels with the terrain, including in a flood without helpers. */
	public record CheckedTerrain(TerrainSurfaceSampler terrain, Runnable beforeSample) implements TerrainSurfaceSampler {
		@Override public void sample(int x, int z, Sample output) {
			this.beforeSample.run();
			this.terrain.sample(x, z, output);
		}
	}

	public CanonicalLandmassResolver(Limits limits) {
		this.limits = Objects.requireNonNull(limits);
	}

	public sealed interface Classification permits CoarseOwned, FineOwned, Unowned, Incomplete {}
	public record CoarseOwned(long coarseSite, @Nullable FineLandComponents.ClosedIslet attachedClosedIslet) implements Classification {}
	public record FineOwned(FineLandComponents.ClosedIslet closed) implements Classification {
		public FineOwned { Objects.requireNonNull(closed); }
	}
	public sealed interface DetailedResult permits Owned, Unowned, NotLand, Incomplete {}
	public record Owned(HydrologyDomainDescriptor descriptor) implements DetailedResult {}
	/** Null identifies raw sub-16 LAND with no represented LAND corner; it has no certified 16-grid path. */
	public record Unowned(@Nullable FineLandComponents.ClosedIslet closed) implements Classification, DetailedResult {}
	public enum NotLand implements DetailedResult { INSTANCE }
	public enum IncompleteReason { CLASSIFIED_NODES, EXTENT, SAMPLING_BOUNDS, RAW_ISLET_WITHOUT_FIXED_ANCHOR }
	/**
	 * Identity could not be completed within these limits. At the fixed production limits every reason is a property of the
	 * world (review B M1), and the land reached is remembered as refused (B1).
	 */
	public record Incomplete(IncompleteReason reason) implements Classification, DetailedResult {}

	/** Cancellation tokens and memory callbacks must not park while a shared field is being built. */
	public Scope scope(IslandDomainResolver.Request request) { return scope(request, new SharedCache(request.seed(), request.presetFingerprint())); }
	public Scope scope(IslandDomainResolver.Request request, SharedCache cache) { return scope(request, cache, ignored -> {}); }
	public Scope scope(IslandDomainResolver.Request request, SharedCache cache, LongConsumer memory) {
		return this.scope(request, cache, memory, true);
	}
	/** A caller with its own sampling budget can leave the shared pool out of this lookup. */
	public Scope scope(IslandDomainResolver.Request request, SharedCache cache, LongConsumer memory, boolean prefetch) {
		return new Scope(request, cache, memory, prefetch);
	}

	public DetailedResult resolveDetailed(IslandDomainResolver.Request request) {
		return this.scope(request).resolveDetailed(request.anchorX(), request.anchorZ());
	}

	/** Empty means exact sea or deliberately unowned LAND. Incomplete fine discovery remains an explicit session failure. */
	public Optional<HydrologyDomainDescriptor> resolveContaining(IslandDomainResolver.Request request) {
		return this.scope(request).resolveContaining(request.anchorX(), request.anchorZ());
	}

	/** Completed, world-bound values only. The region engine is deliberately unbound to any per-call sampler. */
	public static final class SharedCache {
		private final long seed;
		private final IslandDomainFingerprint fingerprint;
		private final Limits limits;
		private final RefusedLand refused = new RefusedLand();
		private final GeodesicLandRegions regions = new GeodesicLandRegions(this.refused);
		private final ReentrantLock ownershipLock = new ReentrantLock();
		/** One ownership build per region in flight; others asking for that region wait for it. The lock above guards index writes. */
		private final java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.CompletableFuture<GeodesicOwnership>> ownershipFutures =
			new java.util.concurrent.ConcurrentHashMap<>();
		private final Object indexLock = new Object();
		private Long2ObjectOpenHashMap<GeodesicOwnership> ownerships = new Long2ObjectOpenHashMap<>();
		private Long2ObjectOpenHashMap<HydrologyDomainDescriptor> coarse = new Long2ObjectOpenHashMap<>();
		private Map<String, HydrologyDomainDescriptor> descriptors = new HashMap<>();
		private long bindingBytes, descriptorBytes, ownershipBuilds, ownershipNanos;

		public SharedCache(long seed, IslandDomainFingerprint fingerprint) { this(seed, fingerprint, WorldRules.CURRENT); }
		public SharedCache(long seed, IslandDomainFingerprint fingerprint, int rulesVersion) {
			this.seed = seed;
			this.fingerprint = Objects.requireNonNull(fingerprint);
			this.limits = Limits.forWorld(rulesVersion);
		}
		public Limits limits() { return this.limits; }
		public CanonicalLandmassResolver resolver() { return new CanonicalLandmassResolver(this.limits); }
		public long seed() { return this.seed; }
		public IslandDomainFingerprint presetFingerprint() { return this.fingerprint; }
		public GeodesicLandRegions.Stats geodesicStats() { return this.regions.stats(); }
		/** See {@link GeodesicLandRegions#samplingPool}; the callers' terrain samplers must then be thread-safe. */
		public void samplingPool(@Nullable java.util.concurrent.Executor pool, int ring) { this.regions.samplingPool(pool, ring); }
		/** See {@link GeodesicLandRegions#landBits}. */
		public GeodesicLandRegions.LandBits landBits() { return this.regions.landBits(); }
		public int landTiles() { return this.regions.landTiles(); }
		public void clearLandBits() { this.regions.clearLandBits(); }
		/** Test hook, see {@link GeodesicLandRegions#probe}. */
		public void probeFloods(@Nullable java.util.function.Consumer<GeodesicLandRegions.FloodStage> probe) { this.regions.probe(probe); }
		public long yieldedFloods() { return this.regions.yieldedFloods(); }
		public long duplicateFloods() { return this.regions.duplicateFloods(); }
		public int floodsInFlight() { return this.regions.floodsInFlight(); }
		/** Terrain samples behind the shared 16-grid LAND bits. */
		public long gridTerrainSamples() { return this.regions.terrainSamples(); }
		/** Land refused by a fixed limit on any grid; {@link #clear()} keeps it, since a world's refusals never change. */
		public RefusedLand refused() { return this.refused; }
		/** The completed region at this aligned anchor, or null if discovery still has to supply it. */
		public @Nullable GeodesicLandRegion cachedRegionAt(int blockX, int blockZ) {
			return this.regions.cachedRegionAt(blockX, blockZ);
		}
		/** Engine counters plus inclusive binding-assembly time; nested dependent-region work must not be added to it again. */
		public record Stats(long buildCount, long samples, long discoveryNanos, long multisourceNanos, long ownershipBuildCount, long ownershipNanos) {}
		public Stats stats() {
			var geo = this.regions.stats();
			synchronized (this.indexLock) { return new Stats(geo.buildCount(), geo.samples(), geo.discoveryNanos(), geo.multisourceNanos(), this.ownershipBuilds, this.ownershipNanos); }
		}
		public List<GeodesicOwnership> ownerships() {
			synchronized (this.indexLock) {
				return this.ownerships.values().stream().sorted((a, b) -> NearestCoarseLand.compareSigned(anchor(a.region()), anchor(b.region()))).toList();
			}
		}
		public long retainedBytes() { return this.regions.retainedBytes() + nonRegionBytes(); }
		private long nonRegionBytes() {
			synchronized (this.indexLock) { return 1024L + this.bindingBytes + this.descriptorBytes + indexBytes(this.ownerships.size(), this.coarse.size(), this.descriptors.size()); }
		}
		private GeodesicOwnership ownership(GeodesicLandRegion region) {
			synchronized (this.indexLock) { return this.ownerships.get(anchor(region)); }
		}
		private int ownershipCount() { synchronized (this.indexLock) { return this.ownerships.size(); } }
		private int coarseCount() { synchronized (this.indexLock) { return this.coarse.size(); } }
		private HydrologyDomainDescriptor coarse(long site) {
			synchronized (this.indexLock) { return this.coarse.get(site); }
		}

		public GeodesicOwnership remember(GeodesicOwnership ownership) { return remember(ownership, () -> false, ignored -> {}); }
		/** The memory callback receives the cache's complete accounted retention plus any publication workspace. */
		public GeodesicOwnership remember(GeodesicOwnership ownership, BooleanSupplier cancelled, LongConsumer memory) {
			Objects.requireNonNull(ownership); Objects.requireNonNull(cancelled); Objects.requireNonNull(memory);
			if (ownership.seed() != this.seed || !ownership.presetFingerprint().equals(this.fingerprint)) throw new IllegalArgumentException("Ownership belongs to another world");
			lock(this.ownershipLock, cancelled);
			try {
				var old = ownership(ownership.region());
				if (old != null) {
					if (!old.key().equals(ownership.key())) throw new IllegalArgumentException("Conflicting completed ownership field");
					return old;
				}
				var shared = this.regions.remember(ownership.region(), cancelled, bytes -> memory.accept(nonRegionBytes() + ownership.bindingBytes() + bytes));
				GeodesicOwnership value = ownership.withRegion(shared);
				memory.accept(retainedBytes() + value.bindingBytes() + 256L * (ownershipCount() + 1));
				check(cancelled);
				synchronized (this.indexLock) {
					this.ownerships.put(anchor(shared), value);
					this.bindingBytes += value.bindingBytes();
				}
				return value;
			} finally { this.ownershipLock.unlock(); }
		}

		private HydrologyDomainDescriptor rememberDescriptor(HydrologyDomainDescriptor descriptor, BooleanSupplier cancelled, LongConsumer memory) {
			check(cancelled);
			synchronized (this.indexLock) {
				var old = this.descriptors.get(descriptor.id().value());
				if (old != null) {
					if (old.contentHash() != descriptor.contentHash()) throw new IllegalArgumentException("Conflicting completed coarse descriptor");
					return old;
				}
			}
			memory.accept(retainedBytes() + 8L * Limits.PRODUCTION.maxClassifiedNodes());
			long[] nodes = descriptor.coarseLandMask();
			memory.accept(retainedBytes() + 512L + 16L * nodes.length + 128L * (coarseCount() + (long) nodes.length));
			check(cancelled);
			synchronized (this.indexLock) {
				var old = this.descriptors.get(descriptor.id().value());
				if (old != null) {
					if (old.contentHash() != descriptor.contentHash()) throw new IllegalArgumentException("Conflicting completed coarse descriptor");
					return old;
				}
				for (long node : nodes) {
					var present = this.coarse.get(node);
					if (present != null && (!present.id().equals(descriptor.id()) || present.contentHash() != descriptor.contentHash())) {
						throw new IllegalArgumentException("Overlapping completed coarse identities");
					}
				}
				this.descriptors.put(descriptor.id().value(), descriptor);
				for (long node : nodes) this.coarse.put(node, descriptor);
				this.descriptorBytes += 512L + 8L * nodes.length;
				return descriptor;
			}
		}

		public void clear() {
			this.ownershipLock.lock();
			try {
				this.regions.clear();
				synchronized (this.indexLock) {
					this.ownerships = new Long2ObjectOpenHashMap<>(); this.coarse = new Long2ObjectOpenHashMap<>(); this.descriptors = new HashMap<>();
					this.bindingBytes = this.descriptorBytes = 0;
				}
			} finally { this.ownershipLock.unlock(); }
		}
		private static long indexBytes(int ownerships, int sites, int descriptors) { return 128L * ownerships + 64L * sites + 128L * descriptors; }
		private static long anchor(GeodesicLandRegion region) { return HydrologyDomainDescriptor.pack(region.anchorBlockX() / CONNECTION_SPACING, region.anchorBlockZ() / CONNECTION_SPACING); }
	}

	public final class Scope {
		private final IslandDomainResolver.Request request;
		private final TerrainSampleMemo memo;
		private int coastlineSamples;
		private final @Nullable TerrainSurfaceSampler prefetchTerrain;
		private final TerrainSurfaceSampler.Sample sample = new TerrainSurfaceSampler.Sample();
		private final NearestCoarseLand coarse;
		private final SharedCache cache;
		private final LongConsumer memory;
		private SubgridLandSearch subgrid;
		private long pendingOwnershipBytes, regionWorkspace;

		private Scope(IslandDomainResolver.Request request, SharedCache cache, LongConsumer memory, boolean prefetch) {
			Objects.requireNonNull(request);
			this.cache = Objects.requireNonNull(cache); this.memory = Objects.requireNonNull(memory);
			if (request.seed() != cache.seed || !request.presetFingerprint().equals(cache.fingerprint)) throw new IllegalArgumentException("Geodesic cache belongs to another seed or preset");
			// The memo starts small. Charge the full workspace only when a LAND search needs it.
			this.memo = request.sampler() instanceof TerrainSampleMemo memo ? memo
				: new TerrainSampleMemo(request.sampler(), IslandDomainResolver.DEFAULT_MEMO_CAPACITY);
			this.prefetchTerrain = prefetch ? this.memo.delegate() : null;
			this.request = new IslandDomainResolver.Request(request.seed(), request.presetFingerprint(), request.anchorX(), request.anchorZ(),
				this.memo, request.cancelled(), request.progress());
			this.coarse = new NearestCoarseLand(COARSE_SPACING, this.memo, request.cancelled());
		}

		public SharedCache cache() { return this.cache; }
		public int coastlineSamples() { return this.coastlineSamples; }

		/** Caller-confined terrain queries share the resolver's existing bounded snapshot memo. */
		public void sample(int x, int z, TerrainSurfaceSampler.Sample output) {
			check(this.request);
			this.memo.sample(x, z, output);
			check(this.request);
		}

		/** The caller has already established exact LAND. Labels come only from a completed geodesic field. */
		public Classification classifyKnownLand(int x, int z) {
			check(this.request);
			try {
				var site = this.projectKnownLand(x, z);
				if (site == null) return new Unowned(null);
				var binding = ownershipAt(site.x(), site.z())
					.orElseThrow(() -> new IllegalArgumentException("classifyKnownLand requires stable LAND samples"));
				return classification(binding, site.x() / CONNECTION_SPACING, site.z() / CONNECTION_SPACING);
			} catch (FineDiscoveryLimitException incomplete) { return new Incomplete(incomplete.reason()); }
		}

		public DetailedResult resolveDetailed(int x, int z) {
			check(this.request);
			if (x % CONNECTION_SPACING == 0 && z % CONNECTION_SPACING == 0) {
				try {
					var binding = ownershipAt(x, z);
					if (binding.isEmpty()) return NotLand.INSTANCE;
					var owner = binding.get().ownerAtFine(x / CONNECTION_SPACING, z / CONNECTION_SPACING);
					return owner == null ? new Unowned(binding.get().islet()) : new Owned(owner);
				} catch (FineDiscoveryLimitException incomplete) { return new Incomplete(incomplete.reason()); }
			}
			this.memo.sample(x, z, this.sample);
			check(this.request);
			if (!this.sample.land()) return NotLand.INSTANCE;
			return switch (this.classifyKnownLand(x, z)) {
				case CoarseOwned owned -> {
					int ax = blockX(owned.coarseSite()), az = blockZ(owned.coarseSite());
					yield new Owned(Objects.requireNonNull(ownershipAt(ax, az).orElseThrow()
						.ownerAtFine(ax / CONNECTION_SPACING, az / CONNECTION_SPACING)));
				}
				case FineOwned owned -> new Owned(Objects.requireNonNull(this.ownershipOfClosedIslet(owned.closed()).isolatedOwner()));
				case Unowned unowned -> unowned;
				case Incomplete incomplete -> incomplete;
			};
		}

		public Optional<HydrologyDomainDescriptor> resolveContaining(int x, int z) {
			return switch (this.resolveDetailed(x, z)) {
				case Owned owned -> Optional.of(owned.descriptor());
				case Unowned ignored -> Optional.empty();
				case NotLand ignored -> Optional.empty();
				case Incomplete incomplete -> throw new FineDiscoveryLimitException(incomplete.reason(), limits, x, z);
			};
		}

		/** The represented or path-reached 16-grid sample for known raw LAND, packed in BLOCK coordinates. */
		public @Nullable Long fineSampleForKnownLand(int x, int z) {
			var site = this.projectKnownLand(x, z);
			return site == null ? null : HydrologyDomainDescriptor.pack(site.x(), site.z());
		}

		public @Nullable LandProjection projectKnownLand(int x, int z) {
			return projectKnownLand(x, z, this::hasOwnedSample, null);
		}

		public @Nullable LandProjection projectKnownLand(int x, int z, Consumer<SubgridMiss> misses) {
			return projectKnownLand(x, z, this::hasOwnedSample, misses);
		}

		/** The callback must observe the same complete canonical labels (which may come from a world's saved index). */
		public @Nullable LandProjection projectKnownLand(int x, int z, SubgridLandSearch.OwnedSite owned) {
			return projectKnownLand(x, z, owned, null);
		}

		/** The callback decides ownership of the aligned samples the search reaches; misses may be null. */
		public @Nullable LandProjection projectKnownLand(int x, int z, SubgridLandSearch.OwnedSite owned,
			@Nullable Consumer<SubgridMiss> misses) {
			var witness = this.witnessForKnownLand(x, z, owned, true, this.memo);
			if (witness instanceof LandProjection projection) return projection;
			if (misses != null) misses.accept(witness == null ? SubgridMiss.CLOSED_UNOWNED : SubgridMiss.CONNECTED_BEYOND_LIMIT);
			return null;
		}

		/** The predicate recognizes every canonical owner. A distant witness identifies the terrain's island after a bounded miss. */
		public @Nullable LandWitness witnessForKnownLand(int x, int z, SubgridLandSearch.OwnedSite owned) {
			return this.witnessForKnownLand(x, z, owned, false, this.memo);
		}

		/** The cell and its attachment paths need only LAND. The topology keeps its independent, full terrain memo. */
		public @Nullable LandWitness witnessForKnownLand(int x, int z, SubgridLandSearch.OwnedSite owned, TerrainSurfaceSampler land) {
			return this.witnessForKnownLand(x, z, owned, false, land);
		}

		private @Nullable LandWitness witnessForKnownLand(int x, int z, SubgridLandSearch.OwnedSite owned,
			boolean legacyProjection, TerrainSurfaceSampler terrain) {
			check(this.request);
			int sx = nearestFine(x), sz = nearestFine(z);
			if (sx == x && sz == z) return new LandProjection(sx, sz, 0);
			terrain.sample(sx, sz, this.sample);
			boolean nearestIsLand = this.sample.land();
			if (nearestIsLand && (cardinalWitness(terrain, x, z, sx, sz, true) || cardinalWitness(terrain, x, z, sx, sz, false))) {
				return new LandProjection(sx, sz, 0);
			}
			var refusal = this.cache.refused.find(RefusedLand.Grid.RAW, limits, x, z);
			// An incomplete flood from a different column can overlap this column before reaching
			// an anchor. Only a closed anchorless component proves the same miss from every origin.
			if (refusal != null && (legacyProjection || refusal.reason() == IncompleteReason.RAW_ISLET_WITHOUT_FIXED_ANCHOR)) {
				throw refusal.failure(x, z);
			}
			if (this.subgrid == null) this.subgrid = new SubgridLandSearch();
			var searched = this.subgrid.findDetailed(x, z, terrain, owned, this.request.cancelled());
			var hit = searched.hit();
			if (hit != null) return new LandProjection(hit.x(), hit.z(), hit.steps());
			// A naturally exhausted search has already closed a small raw component. A capped search has not.
			if (searched.completedSteps() == SubgridLandSearch.MAX_STEPS) {
				return SubgridLandComponent.close(x, z, nearestIsLand, terrain, owned, this.request.cancelled(), limits, this::need, this.cache.refused);
			}
			return null;
		}

		private boolean cardinalWitness(TerrainSurfaceSampler terrain, int x, int z, int sx, int sz, boolean xFirst) {
			int xStep = Integer.compare(sx, x), zStep = Integer.compare(sz, z);
			while (x != sx || z != sz) {
				if (x != sx && (xFirst || z == sz)) x += xStep;
				else z += zStep;
				if (x == sx && z == sz) return true;
				terrain.sample(x, z, this.sample);
				if (!this.sample.land()) return false;
			}
			return true;
		}

		private boolean hasOwnedSample(int x, int z) {
			var binding = this.ownershipAt(x, z).orElseThrow(() -> new IllegalStateException("An aligned LAND sample changed during projection"));
			return binding.ownerAtFine(x / CONNECTION_SPACING, z / CONNECTION_SPACING) != null;
		}

		/** The returned site is the represented sample's geodesic source, never the straight-line nearest coarse node. */
		public long nearestCoarseSiteForConnectedLand(int x, int z) {
			var point = projectKnownLand(x, z);
			if (point == null) throw new IllegalArgumentException("No represented LAND path");
			var value = ownershipAt(point.x(), point.z()).orElseThrow();
			int index = value.region().indexOfFine(point.x() / CONNECTION_SPACING, point.z() / CONNECTION_SPACING);
			int source = value.region().sourceOrdinalAtNode(index);
			if (source < 0) throw new IllegalArgumentException("This islet has no geodesic coarse source");
			return value.region().coarseSource(source);
		}

		public @Nullable GeodesicLandRegion cachedRegionAt(int alignedBlockX, int alignedBlockZ) {
			return this.cache.cachedRegionAt(alignedBlockX, alignedBlockZ);
		}

		public Optional<GeodesicOwnership> ownershipAt(int alignedBlockX, int alignedBlockZ) {
			return ownershipAt(alignedBlockX, alignedBlockZ, () -> {});
		}

		/** The closure hook runs after the cached/refused checks and before starting a new region flood. */
		public Optional<GeodesicOwnership> ownershipAt(int alignedBlockX, int alignedBlockZ, Runnable onClosure) {
			check(this.request);
			long before = this.regionWorkspace;
			Optional<GeodesicLandRegion> region;
			try {
				this.regionWorkspace = 0;
				region = this.cache.regions.regionAt(alignedBlockX, alignedBlockZ, this.memo, this.prefetchTerrain, this.request.cancelled(), limits, bytes -> {
					this.regionWorkspace = Math.max(0, bytes - this.cache.regions.retainedBytes());
					this.memory.accept(SCOPE_MEMO_BYTES + this.pendingOwnershipBytes + this.cache.nonRegionBytes() + bytes);
				}, this::guardCoarse, onClosure);
			} finally { this.regionWorkspace = before; }
			return region.map(this::ownership);
		}

		public GeodesicOwnership ownershipForDescriptor(HydrologyDomainDescriptor descriptor) {
			if (descriptor.seed() != this.cache.seed || !descriptor.presetFingerprint().equals(this.cache.fingerprint) || descriptor.canonicalKind().isEmpty()) {
				throw new IllegalArgumentException("Descriptor belongs to another canonical world");
			}
			var result = ownershipAt(descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ()).orElseThrow(() -> new IllegalArgumentException("Descriptor anchor is not LAND"));
			if (result.owners().stream().noneMatch(owner -> owner.id().equals(descriptor.id()) && owner.contentHash() == descriptor.contentHash())) {
				throw new IllegalArgumentException("Descriptor differs from its complete geodesic ownership");
			}
			return result;
		}

		/** Adopts an already closed no-source mask without another terrain flood. */
		public GeodesicOwnership ownershipOfClosedIslet(FineLandComponents.ClosedIslet closed) {
			Objects.requireNonNull(closed); check(this.request);
			long saved = this.pendingOwnershipBytes;
			try {
				GeodesicLandRegion region = closed.geodesicRegion();
				if (region == null) {
					this.pendingOwnershipBytes += 32L + 8L * closed.nodeCount();
					need(32L + 8L * closed.nodeCount());
					long[] nodes = closed.nodes();
					Arrays.sort(nodes);
					region = GeodesicLandRegion.restore(nodes.length, 0, i -> nodes[i], i -> { throw new AssertionError(); },
						i -> -1, i -> -1, bytes -> need(8L * nodes.length + bytes));
				}
				if (region.coarseSourceCount() != 0) throw new IllegalArgumentException("An islet must have no coarse sources");
				region = this.cache.regions.remember(region, this.request.cancelled(), bytes -> this.memory.accept(SCOPE_MEMO_BYTES + this.pendingOwnershipBytes + this.cache.nonRegionBytes() + bytes));
				return ownership(region);
			} finally { this.pendingOwnershipBytes = saved; }
		}

		private Classification classification(GeodesicOwnership binding, int gx, int gz) {
			int index = binding.region().indexOfFine(gx, gz), source = binding.region().sourceOrdinalAtNode(index);
			if (source >= 0) return new CoarseOwned(binding.region().coarseSource(source), null);
			return new FineOwned(Objects.requireNonNull(binding.islet()));
		}

		private GeodesicOwnership ownership(GeodesicLandRegion region) {
			long key = SharedCache.anchor(region);
			for (;;) {
				var existing = this.cache.ownership(region);
				if (existing != null) return existing;
				var mine = new java.util.concurrent.CompletableFuture<GeodesicOwnership>();
				var running = this.cache.ownershipFutures.putIfAbsent(key, mine);
				if (running != null) {
					var built = awaitOwnership(running);
					if (built != null) return built;
					continue;
				}
				long started = System.nanoTime();
				try {
					existing = this.cache.ownership(region);
					if (existing != null) {
						mine.complete(existing);
						return existing;
					}
					var built = buildOwnership(region);
					var result = this.cache.remember(built, this.request.cancelled(), this::cacheNeed);
					synchronized (this.cache.indexLock) { this.cache.ownershipBuilds++; this.cache.ownershipNanos += System.nanoTime() - started; }
					mine.complete(result);
					return result;
				} catch (RuntimeException | Error failure) {
					mine.completeExceptionally(failure);
					throw failure;
				} finally {
					this.cache.ownershipFutures.remove(key, mine);
				}
			}
		}

		/** The other build's ownership, or null when it failed (this caller then builds it itself). */
		private @Nullable GeodesicOwnership awaitOwnership(java.util.concurrent.CompletableFuture<GeodesicOwnership> running) {
			try {
				for (;;) {
					check(this.request);
					try {
						return running.get(25, TimeUnit.MILLISECONDS);
					} catch (java.util.concurrent.TimeoutException waiting) {
						// Check cancellation again.
					} catch (java.util.concurrent.ExecutionException | CancellationException failed) {
						// A cancelled builder lost its own admission. Only this request can cancel the retry.
						check(this.request);
						return null;
					}
				}
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new CancellationException("Waiting for canonical ownership was interrupted");
			}
		}

		private GeodesicOwnership buildOwnership(GeodesicLandRegion region) {
			long saved = this.pendingOwnershipBytes;
			try {
				var observations = observations(region);
				this.pendingOwnershipBytes += observations.retainedBytes();
				int sources = region.coarseSourceCount();
				need(32L + 4L * sources);
				int[] sourceOwners = new int[sources]; Arrays.fill(sourceOwners, -1);
				this.pendingOwnershipBytes += 32L + 4L * sources;
				var owners = new ArrayList<HydrologyDomainDescriptor>();
				if (sources > 0) {
					TerrainSurfaceSampler mask = (bx, bz, value) -> {
						boolean land = bx % CONNECTION_SPACING == 0 && bz % CONNECTION_SPACING == 0 && region.indexOfFine(bx / CONNECTION_SPACING, bz / CONNECTION_SPACING) >= 0;
						value.set(land ? 1 : 0, land ? 1 : 0, .25F, .5F, 0, 0);
					};
					var maskedCoarse = new NearestCoarseLand(COARSE_SPACING, mask, this.request.cancelled());
					var local = new IslandDomainResolver.Request(this.cache.seed, this.cache.fingerprint, region.anchorBlockX(), region.anchorBlockZ(), mask,
						this.request.cancelled(), this.request.progress());
					need(8L << 20);
					this.pendingOwnershipBytes += 8L << 20;
					for (int i = 0; i < sources; i++) {
						check(this.request);
						if (sourceOwners[i] >= 0) continue;
						long source = region.coarseSource(i);
						var descriptor = this.cache.coarse(source);
						if (descriptor == null) {
							descriptor = resolveCoarse(local, maskedCoarse, source, sampledLand(local), false);
							descriptor = this.cache.rememberDescriptor(descriptor, this.request.cancelled(), this::cacheNeed);
						} else requireCachedLimit(descriptor);
						need(8L * sources + 512L * (owners.size() + 1));
						for (long node : descriptor.coarseLandMask()) {
							int index = GeodesicOwnership.sourceIndex(region, node);
							if (index < 0 || sourceOwners[index] >= 0) throw new IllegalStateException("Coarse closure does not partition the complete fine region");
							sourceOwners[index] = owners.size();
						}
						owners.add(descriptor);
					}
				} else {
					owners.add(fineDescriptor(region));
				}
				var sample = new TerrainSurfaceSampler.Sample();
				CanonicalCoast.Shore shore = this.prefetchTerrain == null ? (x, z) -> CanonicalCoast.observe(this.memo, x, z, sample)
					: CanonicalCoast.sampled(region, this.cache.regions.samplingPool(), this.memo, this.prefetchTerrain, this.request.cancelled());
				CanonicalCoast.describe(region, owners, i -> sources == 0 ? 0 : sourceOwners[region.sourceOrdinalAtNode(i)], (x, z) -> {
					this.coastlineSamples++;
					return shore.at(x, z);
				}, this.request.cancelled(), this::need);
				var isolated = sources == 0 ? owners.getFirst() : null;
				return GeodesicOwnership.completed(this.cache.seed, this.cache.fingerprint, region, owners, sourceOwners, isolated, observations,
					this.request.cancelled(), bytes -> need(Math.max(0, bytes - region.retainedBytes() - observations.retainedBytes())));
			} finally { this.pendingOwnershipBytes = saved; }
		}

		/** A caller that meters its samples takes every one through the memo; otherwise the shared LAND bits answer what they hold. */
		private CoarseLandObservations observations(GeodesicLandRegion region) {
			if (this.prefetchTerrain == null) return CoarseLandObservations.capture(region.bounds(), this.memo, this.request.cancelled(), this::need);
			return CoarseLandObservations.capture(region.bounds(), this.cache.regions.samplingPool(), () -> storedOrSampled(this.memo),
				() -> storedOrSampled(this.prefetchTerrain), this.request.cancelled(), this::need);
		}

		/** LAND of the 256-block grid, for one thread; stores nothing. */
		private NearestCoarseLand.GridLand storedOrSampled(TerrainSurfaceSampler terrain) {
			var bits = this.cache.regions.landBits();
			var sample = new TerrainSurfaceSampler.Sample();
			return (gridX, gridZ) -> {
				int stored = bits.peek(gridX * GeodesicLandRegion.RATIO, gridZ * GeodesicLandRegion.RATIO);
				if (stored >= 0) return stored == 1;
				terrain.sample(gridX * COARSE_SPACING, gridZ * COARSE_SPACING, sample);
				return sample.land();
			};
		}

		/** Called by the region engine only after the nearest-source distance layer is proved; never reenters regionAt. */
		private void guardCoarse(long start) {
			check(this.request);
			var cached = this.cache.coarse(start);
			if (cached == null) {
				int x = blockX(start), z = blockZ(start);
				var region = this.cache.regions.cachedRegionAt(x, z);
				var binding = region == null ? null : this.cache.ownership(region);
				if (binding != null) cached = binding.ownerAtFine(x / CONNECTION_SPACING, z / CONNECTION_SPACING);
			}
			if (cached != null) {
				requireCachedLimit(cached);
				return;
			}
			var scratch = new TerrainSurfaceSampler.Sample();
			var cursor = new LandGrid.Cursor();
			boolean metered = this.prefetchTerrain == null;
			var coarseLand = metered ? this.coarse : NearestCoarseLand.over(COARSE_SPACING, storedOrSampled(this.memo), this.request.cancelled());
			var descriptor = resolveCoarse(this.request, coarseLand, start, (x, z) -> this.cache.regions.gridLand(cursor, x / CONNECTION_SPACING,
				z / CONNECTION_SPACING, this.memo, this.prefetchTerrain, scratch), metered);
			this.cache.rememberDescriptor(descriptor, this.request.cancelled(), this::cacheNeed);
		}



		/**
		 * A coarse component over the fixed limits is remembered by the sites it reached; none of them is flooded again. {@code metered}: the
		 * samples behind {@code land} are counted against a budget, so exactly those of the plain rule are taken.
		 */
		private HydrologyDomainDescriptor resolveCoarse(IslandDomainResolver.Request request, NearestCoarseLand coarse, long start, GridLand land,
			boolean metered) {
			var refusal = this.cache.refused.find(RefusedLand.Grid.COARSE, limits, blockX(start), blockZ(start));
			if (refusal != null) throw refusal.failure(blockX(start), blockZ(start));
			var component = new Component(request, coarse, start, this::need, land, metered);
			try {
				return component.resolve();
			} catch (LandmassLimitException tooLarge) {
				this.cache.refused.add(RefusedLand.Patch.of(RefusedLand.Grid.COARSE, limits, null, component.land.toLongArray()));
				throw tooLarge;
			}
		}

		private void requireCachedLimit(HydrologyDomainDescriptor descriptor) {
			if (limits.fixed()) return;
			need(8L * Limits.PRODUCTION.maxClassifiedNodes());
			long[] nodes = descriptor.coarseLandMask();
			var classified = new LongOpenHashSet();
			int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
			for (long node : nodes) {
				check(this.request);
				int x = blockX(node), z = blockZ(node);
				minX = Math.min(minX, x); minZ = Math.min(minZ, z); maxX = Math.max(maxX, x); maxZ = Math.max(maxZ, z);
				if ((long) maxX - minX > limits.maxExtentBlocks() || (long) maxZ - minZ > limits.maxExtentBlocks()) throw limit();
				need(8L * nodes.length + 256L * 1024 + 64L * (classified.size() + 9));
				classified.add(node);
				for (int[] step : COARSE_NEIGHBORS) {
					long gx = (long) HydrologyDomainDescriptor.unpackX(node) + step[0], gz = (long) HydrologyDomainDescriptor.unpackZ(node) + step[1];
					if (representable(gx) && representable(gz)) classified.add(HydrologyDomainDescriptor.pack((int) gx, (int) gz));
				}
				if (classified.size() > limits.maxClassifiedNodes()) throw limit();
			}
		}

		private HydrologyDomainDescriptor fineDescriptor(GeodesicLandRegion region) {
			check(this.request);
			HydrologyBounds samplingBounds;
			try {
				samplingBounds = region.bounds().expand(CONNECTION_SPACING * OCEAN_GUARD_CELLS);
			} catch (ArithmeticException overflow) {
				throw new FineDiscoveryLimitException(IncompleteReason.SAMPLING_BOUNDS, limits, region.anchorBlockX(), region.anchorBlockZ());
			}
			need(64L + 16L * region.nodeCount());
			long[] mask = new long[region.nodeCount()];
			for (int i = 0; i < mask.length; i++) {
				if ((i & 1023) == 0) check(this.request);
				mask[i] = region.node(i);
			}
			long[] empty = new long[0];
			int version = LandmassKind.FINE_ONLY.identityVersion();
			int x = region.anchorBlockX(), z = region.anchorBlockZ();
			long content = HydrologyDomainIntegrity.hash(this.request.seed(), this.request.presetFingerprint().value(), version,
				x, z, region.bounds(), samplingBounds, CONNECTION_SPACING, CONNECTION_SPACING, OCEAN_GUARD_CELLS, mask, empty, empty);
			var id = HydrologyDomainId.create(this.request.seed(), this.request.presetFingerprint(), x, z, version);
			return new HydrologyDomainDescriptor(id, this.request.seed(), this.request.presetFingerprint(), version, x, z,
				region.bounds(), samplingBounds, CONNECTION_SPACING, CONNECTION_SPACING, OCEAN_GUARD_CELLS, mask, empty, empty, content);
		}

		private void need(long temporary) { this.memory.accept(SCOPE_MEMO_BYTES + this.cache.retainedBytes() + this.pendingOwnershipBytes + this.regionWorkspace + temporary); }
		private void cacheNeed(long absoluteCacheWorkspace) { this.memory.accept(SCOPE_MEMO_BYTES + this.pendingOwnershipBytes + this.regionWorkspace + absoluteCacheWorkspace); }
	}

	/** LAND at a 16-aligned block of the connection check's terrain. */
	@FunctionalInterface
	private interface GridLand { boolean land(int alignedX, int alignedZ); }

	private static GridLand sampledLand(IslandDomainResolver.Request request) {
		var sample = new TerrainSurfaceSampler.Sample();
		return (x, z) -> {
			request.sampler().sample(x, z, sample);
			return sample.land();
		};
	}

	public sealed interface LandWitness permits LandProjection, UnattachedWitness {
		int x();
		int z();
	}
	/** Coordinates are aligned blocks; zero steps means the original fixed-grid representative needed no repair. */
	public record LandProjection(int x, int z, int steps) implements LandWitness {}
	/** First owned aligned block in the finite raw closure. A wet nearest representative selects the native terrain fringe. */
	public record UnattachedWitness(int x, int z, boolean nearestIsLand) implements LandWitness {}
	public enum SubgridMiss { CLOSED_UNOWNED, CONNECTED_BEYOND_LIMIT }

	private static int nearestFine(int block) {
		int floor = Math.floorDiv(block, CONNECTION_SPACING) * CONNECTION_SPACING;
		long ceiling = (long) floor + CONNECTION_SPACING;
		return block - floor > CONNECTION_SPACING / 2 && ceiling <= Integer.MAX_VALUE ? (int) ceiling : floor;
	}

	private static final long ADMISSION_STEP_BYTES = 64L * 1024;

	private final class Component {
		private final IslandDomainResolver.Request request;
		private final NearestCoarseLand coarse;
		private final LongOpenHashSet land = new LongOpenHashSet();
		private final LongOpenHashSet classified = new LongOpenHashSet();
		private final ArrayDeque<Long> queue = new ArrayDeque<>();
		private final Connection connection;
		private final LongConsumer memory;
		/** The workspace the heap account has granted so far, and whether it grants steps ahead of the need. */
		private long granted;
		private boolean ahead = true;
		private long canonical;
		private int minX, minZ, maxX, maxZ;

		Component(IslandDomainResolver.Request request, NearestCoarseLand coarse, long start, LongConsumer memory, GridLand land, boolean metered) {
			this.request = request;
			this.coarse = coarse;
			this.memory = memory;
			memory.accept(256L * 1024);
			this.connection = new Connection(request, land, metered);
			this.canonical = start;
			this.minX = this.maxX = blockX(start);
			this.minZ = this.maxZ = blockZ(start);
			this.classified.add(start);
			add(start);
		}

		HydrologyDomainDescriptor resolve() {
			while (!this.queue.isEmpty()) {
				check(this.request);
				long from = this.queue.removeFirst();
				int gx = HydrologyDomainDescriptor.unpackX(from), gz = HydrologyDomainDescriptor.unpackZ(from);
				for (int[] step : COARSE_NEIGHBORS) {
					check(this.request);
					long nx = (long) gx + step[0], nz = (long) gz + step[1];
					if (!representable(nx) || !representable(nz)) continue;
					long to = HydrologyDomainDescriptor.pack((int) nx, (int) nz);
					if (this.land.contains(to)) continue;
					need(256L * 1024 + 64L * (this.classified.size() + 1) + 96L * (this.land.size() + 1));
					this.classified.add(to);
					// At the production limits the extent binds first: 160,529 blocks span at most 628 coarse nodes a side, so the
					// classified set stays near 400,000, far below 4,000,000 (review B m4). The count bounds smaller test limits.
					if (this.classified.size() > limits.maxClassifiedNodes()) throw limit();
					if (this.coarse.isLand((int) nx, (int) nz) && this.connection.connected(from, to)) add(to);
				}
			}
			this.request.progress().accept(new IslandDomainResolver.Progress(IslandDomainResolver.Phase.COARSE_SCAN,
				this.land.size(), this.classified.size()));
			this.memory.accept(256L * 1024 + 64L * this.classified.size() + 112L * this.land.size());
			long[] mask = this.land.toLongArray();
			Arrays.sort(mask);
			HydrologyBounds landBounds, samplingBounds;
			try {
				landBounds = new HydrologyBounds(this.minX, this.minZ, this.maxX, this.maxZ).expand(COARSE_SPACING);
				samplingBounds = landBounds.expand(COARSE_SPACING * OCEAN_GUARD_CELLS);
			} catch (ArithmeticException overflow) {
				throw limit();
			}
			int x = blockX(this.canonical), z = blockZ(this.canonical);
			long[] empty = new long[0];
			long content = HydrologyDomainIntegrity.hash(this.request.seed(), this.request.presetFingerprint().value(), ALGORITHM_VERSION,
				x, z, landBounds, samplingBounds, COARSE_SPACING, CONNECTION_SPACING, OCEAN_GUARD_CELLS, mask, empty, empty);
			var id = HydrologyDomainId.create(this.request.seed(), this.request.presetFingerprint(), x, z, ALGORITHM_VERSION);
			this.request.progress().accept(new IslandDomainResolver.Progress(IslandDomainResolver.Phase.COMPLETE,
				this.land.size(), this.classified.size()));
			return new HydrologyDomainDescriptor(id, this.request.seed(), this.request.presetFingerprint(), ALGORITHM_VERSION, x, z,
				landBounds, samplingBounds, COARSE_SPACING, CONNECTION_SPACING, OCEAN_GUARD_CELLS, mask, empty, empty, content);
		}

		/** Asks the heap account in steps ahead of the need. Where a step does not fit, the exact need decides, as if it had always been asked. */
		private void need(long bytes) {
			if (bytes <= this.granted) return;
			if (this.ahead) {
				try {
					this.memory.accept(bytes + ADMISSION_STEP_BYTES);
					this.granted = bytes + ADMISSION_STEP_BYTES;
					return;
				} catch (CancellationException stopped) {
					throw stopped;
				} catch (RuntimeException noRoomForTheStep) {
					this.ahead = false;
				}
			}
			this.memory.accept(bytes);
			this.granted = bytes;
		}

		private void add(long node) {
			int x = blockX(node), z = blockZ(node);
			this.minX = Math.min(this.minX, x);
			this.maxX = Math.max(this.maxX, x);
			this.minZ = Math.min(this.minZ, z);
			this.maxZ = Math.max(this.maxZ, z);
			if ((long) this.maxX - this.minX > limits.maxExtentBlocks() || (long) this.maxZ - this.minZ > limits.maxExtentBlocks()) throw limit();
			if (NearestCoarseLand.compareSigned(node, this.canonical) < 0) this.canonical = node;
			this.land.add(node);
			this.queue.addLast(node);
		}
	}

	private static final class Connection {
		private final IslandDomainResolver.Request request;
		private final GridLand grid;
		private final boolean metered;
		private byte[] state = new byte[0];
		private int[] queue = new int[0];
		private int originX, originZ, width, height, length;

		Connection(IslandDomainResolver.Request request, GridLand grid, boolean metered) {
			this.request = request;
			this.grid = grid;
			this.metered = metered;
		}

		/** The same rule over the request's own sampler, as the corpus probe calls it. */
		Connection(IslandDomainResolver.Request request) { this(request, sampledLand(request), true); }

		boolean connected(long a, long b) {
			if (NearestCoarseLand.compareSigned(a, b) > 0) { long swap = a; a = b; b = swap; }
			int ax = blockX(a), az = blockZ(a), bx = blockX(b), bz = blockZ(b);
			int dx = Integer.signum(bx - ax) * CONNECTION_SPACING, dz = Integer.signum(bz - az) * CONNECTION_SPACING;
			// A diagonal chain alone does not prove four-neighbour LAND connectivity.
			boolean straight = dx == 0 || dz == 0;
			if (straight) for (int step = 1; step < COARSE_SPACING / CONNECTION_SPACING; step++) {
				if (!land(ax + step * dx, az + step * dz)) { straight = false; break; }
			}
			if (straight) return true;
			// Two rays that meet at a corner are a witness inside the window, so the search would find the connection too.
			if (!this.metered && dx != 0 && dz != 0 && (corner(ax, az, dx, 0, 0, dz) || corner(ax, az, 0, dz, dx, 0))) return true;

			long lower = Math.ceilDiv((long) Integer.MIN_VALUE, CONNECTION_SPACING) * CONNECTION_SPACING;
			long upper = Math.floorDiv((long) Integer.MAX_VALUE, CONNECTION_SPACING) * CONNECTION_SPACING;
			this.originX = (int) Math.max(lower, Math.max(ax, bx) - (long) WINDOW_RADIUS);
			this.originZ = (int) Math.max(lower, Math.max(az, bz) - (long) WINDOW_RADIUS);
			int maxX = (int) Math.min(upper, Math.min(ax, bx) + (long) WINDOW_RADIUS);
			int maxZ = (int) Math.min(upper, Math.min(az, bz) + (long) WINDOW_RADIUS);
			this.width = (maxX - this.originX) / CONNECTION_SPACING + 1;
			this.height = (maxZ - this.originZ) / CONNECTION_SPACING + 1;
			int size = this.width * this.height;
			if (this.state.length < size) { this.state = new byte[size]; this.queue = new int[size]; }
			else Arrays.fill(this.state, 0, size, (byte) 0);
			this.length = 0;
			int start = index(ax, az), end = index(bx, bz);
			this.state[start] = 2;
			this.queue[this.length++] = start;
			for (int head = 0; head < this.length; head++) {
				check(this.request);
				int node = this.queue[head];
				if (node == end) return true;
				int x = node % this.width, z = node / this.width;
				for (int[] step : FINE_NEIGHBORS) {
					int nx = x + step[0], nz = z + step[1];
					if (nx >= 0 && nx < this.width && nz >= 0 && nz < this.height) visit(nx, nz);
				}
			}
			return false;
		}

		/** LAND along one side of the coarse cell and then along the next, from (x, z) up to the node before the far corner. */
		private boolean corner(int x, int z, int firstX, int firstZ, int thenX, int thenZ) {
			int steps = COARSE_SPACING / CONNECTION_SPACING;
			for (int step = 1; step < 2 * steps; step++) {
				if (step <= steps) { x += firstX; z += firstZ; } else { x += thenX; z += thenZ; }
				if (!land(x, z)) return false;
			}
			return true;
		}

		private void visit(int x, int z) {
			int n = z * this.width + x;
			if (this.state[n] != 0) return;
			this.state[n] = 1;
			if (land(this.originX + x * CONNECTION_SPACING, this.originZ + z * CONNECTION_SPACING)) {
				this.state[n] = 2;
				this.queue[this.length++] = n;
			}
		}

		private int index(int x, int z) { return (z - this.originZ) / CONNECTION_SPACING * this.width + (x - this.originX) / CONNECTION_SPACING; }
		private boolean land(int x, int z) {
			check(this.request);
			return this.grid.land(x, z);
		}
	}

	private LandmassLimitException limit() { return new LandmassLimitException(this.limits); }
	private static int blockX(long node) { return Math.multiplyExact(HydrologyDomainDescriptor.unpackX(node), COARSE_SPACING); }
	private static int blockZ(long node) { return Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(node), COARSE_SPACING); }
	private static boolean representable(long grid) { long block = grid * COARSE_SPACING; return block >= Integer.MIN_VALUE && block <= Integer.MAX_VALUE; }
	private static void check(IslandDomainResolver.Request request) {
		check(request.cancelled());
	}
	private static void check(BooleanSupplier cancelled) {
		if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new CancellationException("Landmass resolution cancelled");
	}
	private static void lock(ReentrantLock lock, BooleanSupplier cancelled) {
		try {
			for (;;) {
				check(cancelled);
				if (lock.tryLock(25, TimeUnit.MILLISECONDS)) return;
			}
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new CancellationException("Waiting for canonical ownership was interrupted");
		}
	}
}
