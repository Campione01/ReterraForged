package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineDiscoveryLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.RefusedLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;

/** Coordinator-local geometric ownership; it never reads an earlier island's computed result. */
final class LandmassOwnership {
	static final int SEA_REACH_BLOCKS = FineLandComponents.ATTACHMENT_RADIUS;
	private static final int COARSE = FineLandComponents.COARSE_SPACING, FINE = FineLandComponents.FINE_SPACING;
	private static final long SCOPE_ALLOWANCE = 64L * 1024 * 1024;
	private final HydrologyDomainDescriptor descriptor;
	private final LongOpenHashSet own;
	private final long witness;
	private final HydrologyBounds identityBounds;
	private final TerrainSurfaceSampler sampler;
	private final BooleanSupplier cancelled;
	private final LiveSolveControl control;
	private final LandmassKind kind;
	private final CanonicalLandmassResolver.SharedCache cache;
	private final CanonicalLandmassResolver.Scope scope;
	private final NearestCoarseLand coarseSea, fineSea;
	private final FineLandComponents ownerTest;
	private final long[] guardedOutlets;
	private int otherRegionTests;
	private int checks;
	private long discoveryNanos, geodesicNanos, initialCacheBytes;
	private LongConsumer geometryBytes = ignored -> {};
	private int reattachedPoints, maximumAttachmentSteps, unrepresentedMisses, connectedBeyondLimit;
	private final Consumer<CanonicalLandmassResolver.SubgridMiss> missRecorder = this::recordMiss;
	private GeodesicOwnership base;
	private HydrologyBounds seeds;
	private List<GeodesicOwnership> artifacts = List.of();
	private final TerrainSurfaceSampler.Sample probe = new TerrainSurfaceSampler.Sample();

	LandmassOwnership(HydrologyDomainDescriptor descriptor, TerrainSurfaceSampler sampler, BooleanSupplier cancelled) {
		this(descriptor, sampler, cancelled, null);
	}

	LandmassOwnership(HydrologyDomainDescriptor descriptor, TerrainSurfaceSampler sampler, BooleanSupplier cancelled, LiveSolveControl control) {
		this(descriptor, sampler, cancelled, control, new CanonicalLandmassResolver.SharedCache(descriptor.seed(), descriptor.presetFingerprint()));
	}

	LandmassOwnership(HydrologyDomainDescriptor descriptor, TerrainSurfaceSampler sampler, BooleanSupplier cancelled, LiveSolveControl control,
		CanonicalLandmassResolver.SharedCache cache) {
		this.descriptor = Objects.requireNonNull(descriptor);
		this.cache = Objects.requireNonNull(cache);
		this.sampler = Objects.requireNonNull(sampler);
		this.cancelled = Objects.requireNonNull(cancelled);
		this.control = control;
		this.kind = descriptor.canonicalKind().orElseThrow(() -> new IllegalArgumentException("Whole-islet ownership requires a canonical descriptor"));
		long[] nodes = descriptor.coarseLandMask();
		if (nodes.length == 0) throw new IllegalArgumentException("A whole landmass needs its identity mask");
		this.own = new LongOpenHashSet(nodes);
		this.witness = nodes[nodes.length / 2];
		this.identityBounds = boundsOf(nodes, this.kind.spacing());
		// A shared cache miss must finish or cancel, not pause while another admitted caller waits on its build lock.
		this.scope = cache.resolver().scope(new IslandDomainResolver.Request(descriptor.seed(), descriptor.presetFingerprint(),
			descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), sampler, this.cancelled, ignored -> {}), cache, this::checkSharedPeak);
		// Both searches ask for LAND alone on multiples of the fine spacing. Keep their
		// usual memo for misses without opening new tiles in the completed domain.
		var bits = cache.landBits();
		TerrainSurfaceSampler seaSites = (x, z, result) -> {
			int bit = this.base != null && x % COARSE == 0 && z % COARSE == 0
				? this.base.coarseObservations().sample(x / COARSE, z / COARSE) : -1;
			if (bit < 0) bit = bits.peek(x / FINE, z / FINE);
			if (bit < 0) sampler.sample(x, z, result);
			else result.set(bit, bit, 0.5f, 0.5f, 0, 0);
		};
		this.coarseSea = new NearestCoarseLand(COARSE, seaSites, this::discoveryCancelled);
		this.fineSea = this.kind == LandmassKind.FINE_ONLY ? new NearestCoarseLand(FINE, seaSites, this::discoveryCancelled) : null;
		this.ownerTest = new FineLandComponents(sampler, this::discoveryCancelled, cache.limits());
		this.guardedOutlets = this.kind == LandmassKind.FINE_ONLY ? descriptor.outletBoundary() : new long[0];
	}

	void prepare() { prepare(ignored -> {}); }

	CanonicalLandmassResolver.Scope adaptiveScope() { return this.scope; }

	GeodesicLandRegions.LandBits landBits() { return this.cache.landBits(); }

	/** On the coordinator before sampling. Preflight charges local geometry and new cache/scratch, not the already retained cache. */
	void prepare(LongConsumer requireBytes) {
		Objects.requireNonNull(requireBytes);
		check();
		if (this.base != null) return;
		this.initialCacheBytes = this.cache.retainedBytes();
		this.geometryBytes = requireBytes;
		try {
			requireBytes.accept(scopeBytes());
			var before = this.cache.geodesicStats();
			var ownership = this.scope.ownershipForDescriptor(this.descriptor);
			var after = this.cache.geodesicStats();
			long geoNanos = after.discoveryNanos() - before.discoveryNanos() + after.multisourceNanos() - before.multisourceNanos();
			var bounds = geodesicSeedBounds(this.descriptor, this.identityBounds, ownership, this::check);
			var all = new ArrayList<GeodesicOwnership>();
			all.add(ownership);
			long isletNanos = 0;
			check();
			this.seeds = bounds;
			this.artifacts = List.copyOf(all);
			this.geodesicNanos = geoNanos;
			this.discoveryNanos = isletNanos;
			this.base = ownership;
		} finally {
			if (this.base == null) this.geometryBytes = ignored -> {};
		}
	}

	HydrologyBounds seedBounds() {
		if (this.seeds == null) throw new IllegalStateException("Discover geodesic ownership before planning fine coverage");
		return this.seeds;
	}

	List<GeodesicOwnership> geometryArtifacts() { return this.artifacts; }
	long geodesicNanos() { return this.geodesicNanos; }
	long discoveryNanos() { return this.discoveryNanos; }
	void beginSamplingAttempt() { this.reattachedPoints = this.maximumAttachmentSteps = this.unrepresentedMisses = this.connectedBeyondLimit = 0; }
	LandmassPreparation.SubgridStats subgridStats() {
		return new LandmassPreparation.SubgridStats(this.reattachedPoints, this.maximumAttachmentSteps, this.unrepresentedMisses,
			this.connectedBeyondLimit);
	}
	long estimatedRetainedBytes() {
		return scopeBytes() + newCacheBytes();
	}

	private long newCacheBytes() { return Math.max(0L, this.cache.retainedBytes() - this.initialCacheBytes); }
	private long scopeBytes() { return SCOPE_ALLOWANCE + 32L * this.own.size(); }
	private void checkSharedPeak(long peak) {
		this.geometryBytes.accept(scopeBytes() + Math.max(0L, peak - this.initialCacheBytes));
	}

	/** Only call on a node already classified as ground LAND. */
	boolean land(int x, int z) {
		if (discoveryCancelled()) throw new java.util.concurrent.CancellationException("Landmass ownership cancelled");
		if (this.base == null) prepare();
		if (x % FINE == 0 && z % FINE == 0) return representedLand(x, z);
		var site = this.project(x, z, this.missRecorder);
		if (site == null) return false;
		boolean owned = representedLand(site.x(), site.z());
		if (owned && site.steps() > 0) {
			this.reattachedPoints++;
			this.maximumAttachmentSteps = Math.max(this.maximumAttachmentSteps, site.steps());
		}
		return owned;
	}

	/**
	 * Decisions 13 and 17, for an above-sea point this landmass does not own: true only when another landmass owns its land
	 * inside this landmass's own 16-block land region. Land with no owner, and land of another land region (across water by
	 * definition, whatever the solver lattice shows), is not contiguous with this landmass and never forms a divide.
	 */
	boolean foreignInOwnRegion(int x, int z) {
		if (discoveryCancelled()) throw new java.util.concurrent.CancellationException("Landmass ownership cancelled");
		if (this.base == null) prepare();
		this.scope.sample(x, z, this.probe);
		if (!this.probe.land()) return false;
		int sx = x, sz = z;
		if (x % FINE != 0 || z % FINE != 0) {
			var site = this.project(x, z, null);
			if (site == null) return false;
			sx = site.x();
			sz = site.z();
		}
		int i = this.base.region().indexOfFine(sx / FINE, sz / FINE);
		if (i < 0) return false;
		var owner = this.base.ownerAtNode(i);
		return owner != null && !this.descriptor.id().equals(owner.id());
	}

	/**
	 * The canonical projection of raw LAND, asked only about this landmass's own region (review B investigation): an aligned
	 * sample of the base region answers from its labels, any other sample from FineLandComponents' bounded owner test, which
	 * gives the same answer as that region's labels without building it. Raw land that a fixed limit refuses is not ours.
	 */
	private CanonicalLandmassResolver.LandProjection project(int x, int z, Consumer<CanonicalLandmassResolver.SubgridMiss> misses) {
		try {
			return this.scope.projectKnownLand(x, z, this::sampleHasOwner, misses);
		} catch (FineDiscoveryLimitException | LandmassLimitException refused) {
			return null;
		}
	}

	private boolean sampleHasOwner(int x, int z) {
		int i = this.base.region().indexOfFine(x / FINE, z / FINE);
		if (i >= 0) return this.base.ownerAtNode(i) != null;
		this.otherRegionTests++;
		return this.ownerTest.hasOwner(x, z);
	}

	/** Aligned samples outside the base region whose owner the projection asked about. */
	int otherRegionOwnerTests() { return this.otherRegionTests; }

	private void recordMiss(CanonicalLandmassResolver.SubgridMiss miss) {
		this.unrepresentedMisses++;
		if (miss == CanonicalLandmassResolver.SubgridMiss.CONNECTED_BEYOND_LIMIT) this.connectedBeyondLimit++;
	}

	private boolean representedLand(int x, int z) {
		int i = this.base.region().indexOfFine(x / FINE, z / FINE);
		return i >= 0 && owns(this.descriptor, this.base, i);
	}

	/** Only the matching native heightmap is safe to probe from a worker. */
	boolean uses(Heightmap heightmap) {
		return this.sampler instanceof TerrainSurfaceSampler.HeightmapSampler nativeSampler && nativeSampler.heightmap() == heightmap;
	}

	/** Read-only for sampling slots. Zero says nothing about land outside this region. */
	byte label(int alignedX, int alignedZ) {
		var owner = this.base.ownerAtFine(alignedX / FINE, alignedZ / FINE);
		return owner == null ? 0 : this.descriptor.id().equals(owner.id()) ? (byte) 1 : (byte) -1;
	}

	/** Cardinal witnesses precede the refusal lookup. Only bounded BFS answers
	 * come here. A prior full closure may have refused the point since the probe. */
	boolean acceptSearch(int x, int z, int steps, int outsideTests) {
		if (discoveryCancelled()) throw new java.util.concurrent.CancellationException("Landmass ownership cancelled");
		if (this.cache.refused().find(RefusedLand.Grid.RAW, this.cache.limits(), x, z) != null) return false;
		this.otherRegionTests += outsideTests;
		if (steps == 0) recordMiss(CanonicalLandmassResolver.SubgridMiss.CLOSED_UNOWNED);
		if (steps <= 0) return false;
		this.reattachedPoints++;
		this.maximumAttachmentSteps = Math.max(this.maximumAttachmentSteps, steps);
		return true;
	}

	private static boolean owns(HydrologyDomainDescriptor descriptor, GeodesicOwnership ownership, int i) {
		var owner = ownership.ownerAtNode(i);
		return owner != null && descriptor.id().equals(owner.id());
	}

	/** The coarse identity may omit peninsulas. A complete fine region may also contain other owners. */
	static HydrologyBounds geodesicSeedBounds(HydrologyDomainDescriptor descriptor, HydrologyBounds identity,
		GeodesicOwnership ownership, Runnable checkpoint) {
		int minX = identity.minX(), minZ = identity.minZ();
		int maxX = identity.maxX(), maxZ = identity.maxZ();
		var region = ownership.region();
		boolean found = false;
		// A run has one x and increasing z. Only its first and last owned sites can extend the box.
		for (int run = 0, end = 0; run < region.runCount(); run++) {
			if ((run & 255) == 0) checkpoint.run();
			int start = end;
			end += region.runNodes(run);
			int first = start, last = end - 1;
			while (first <= last && !owns(descriptor, ownership, first)) first++;
			if (first > last) continue;
			while (last > first && !owns(descriptor, ownership, last)) last--;
			found = true;
			long node = region.runStart(run);
			int x = unpackX(node) * FINE, z = unpackZ(node);
			minX = Math.min(minX, x); minZ = Math.min(minZ, (z + (first - start)) * FINE);
			maxX = Math.max(maxX, x); maxZ = Math.max(maxZ, (z + (last - start)) * FINE);
		}
		if (!found) throw new IllegalArgumentException("Descriptor has no owned LAND in its geodesic region");
		var limit = CanonicalLandmassResolver.Limits.PRODUCTION;
		if ((long) maxX - minX > limit.maxExtentBlocks() || (long) maxZ - minZ > limit.maxExtentBlocks()) throw new LandmassLimitException(limit);
		return new HydrologyBounds(minX, minZ, maxX, maxZ);
	}

	boolean independentIslet() { return this.kind == LandmassKind.FINE_ONLY; }

	/** A solve-grid wet neighbor can project to a fixed-16 certified wet sample at this resolution. */
	boolean guardedOutlet(int x, int z, int spacing) {
		int reach = spacing / 2 + FINE / 2;
		for (long az = Math.floorDiv((long) z - reach + FINE - 1, FINE) * FINE; az <= (long) z + reach; az += FINE) {
			for (long ax = Math.floorDiv((long) x - reach + FINE - 1, FINE) * FINE; ax <= (long) x + reach; ax += FINE) {
				if (ax >= Integer.MIN_VALUE && ax <= Integer.MAX_VALUE && az >= Integer.MIN_VALUE && az <= Integer.MAX_VALUE
					&& java.util.Arrays.binarySearch(this.guardedOutlets, pack((int) ax, (int) az)) >= 0) return true;
			}
		}
		return false;
	}

	/** Coarse sea keeps its world 256-grid priority. Only then may a fine-only component claim the nearest 16-grid LAND. */
	boolean sea(int x, int z) {
		var coarse = this.coarseSea.nearestWithin(x, z, SEA_REACH_BLOCKS);
		if (coarse.isPresent()) return this.kind == LandmassKind.COARSE && this.own.contains(coarse.getAsLong());
		if (this.fineSea == null) return false;
		var fine = this.fineSea.nearestWithin(x, z, SEA_REACH_BLOCKS);
		return fine.isPresent() && this.own.contains(fine.getAsLong());
	}

	/** Legacy diagnostics can ask for unbounded coarse Voronoi membership even on a SEA point. */
	boolean siteRegionOwns(int x, int z) {
		return this.kind == LandmassKind.COARSE && this.own.contains(this.coarseSea.nearest(x, z, this.witness));
	}

	private boolean discoveryCancelled() {
		if (Thread.currentThread().isInterrupted() || this.cancelled.getAsBoolean()) return true;
		if (this.control != null && (++this.checks & 0xfff) == 0) this.control.check();
		return false;
	}

	private void check() {
		LatticeSampler.checkCancelled(this.cancelled);
		if (this.control != null) this.control.check();
	}

	private static HydrologyBounds boundsOf(long[] nodes, int spacing) {
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (long node : nodes) {
			int x = Math.multiplyExact(unpackX(node), spacing), z = Math.multiplyExact(unpackZ(node), spacing);
			minX = Math.min(minX, x);
			minZ = Math.min(minZ, z);
			maxX = Math.max(maxX, x);
			maxZ = Math.max(maxZ, z);
		}
		return new HydrologyBounds(minX, minZ, maxX, maxZ);
	}
	private static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	private static int unpackX(long node) { return HydrologyDomainDescriptor.unpackX(node); }
	private static int unpackZ(long node) { return HydrologyDomainDescriptor.unpackZ(node); }
}
