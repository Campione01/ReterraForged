package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrays;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/** Fixed-grid fine LAND components. One caller owns this sampler-local workspace; it is not thread-safe. */
public final class FineLandComponents {
	public static final int FINE_SPACING = CanonicalLandmassResolver.CONNECTION_SPACING;
	public static final int COARSE_SPACING = CanonicalLandmassResolver.COARSE_SPACING;
	public static final int ATTACHMENT_RADIUS = 768;
	public static final long AREA_THRESHOLD = 400_000L;
	private static final int MEMO_LIMIT = 262_144;
	private static final int COARSE_GRID_STEP = COARSE_SPACING / FINE_SPACING;
	private static final int MIN_GRID = Integer.MIN_VALUE / FINE_SPACING;
	private static final int MAX_GRID = Integer.MAX_VALUE / FINE_SPACING;
	private static final int[][] NEIGHBORS = {{0, -1}, {-1, 0}, {1, 0}, {0, 1}};

	public sealed interface Outcome permits NotLand, ConnectedToCoarse, ClosedIslet, LimitReached {}
	public enum NotLand implements Outcome { INSTANCE }
	/** Positive connectivity evidence only; the first coarse hit is not an owner. */
	public enum ConnectedToCoarse implements Outcome { INSTANCE }
	/** Exploration stopped without a classification. Neither case is a world refusal by itself. */
	public enum LimitReached implements Outcome { CLASSIFIED_NODES, EXTENT }
	public enum Disposition { ATTACHED, UNOWNED, FINE_ONLY }

	/** A packed 256-grid site (not blocks) and its exact minimum squared distance to the islet. */
	public record CoarseMatch(long site, long distanceSquared) {}

	public static final class ClosedIslet implements Outcome {
		private final long[] nodes;
		private final GeodesicLandRegion region;
		private final HydrologyBounds bounds;
		private final int canonicalAnchorX, canonicalAnchorZ;
		private final CoarseMatch nearest;

		private ClosedIslet(long[] nodes, HydrologyBounds bounds, CoarseMatch nearest) {
			this.nodes = nodes;
			this.region = null;
			this.bounds = bounds;
			this.canonicalAnchorX = x(nodes[0]) * FINE_SPACING;
			this.canonicalAnchorZ = z(nodes[0]) * FINE_SPACING;
			this.nearest = nearest;
		}

		private ClosedIslet(GeodesicLandRegion region, CoarseMatch nearest) {
			this.nodes = null;
			this.region = region;
			this.bounds = region.bounds();
			this.canonicalAnchorX = region.anchorBlockX();
			this.canonicalAnchorZ = region.anchorBlockZ();
			this.nearest = nearest;
		}

		/** Reuses a complete source-free field, without retaining another copy of its node mask. */
		public static ClosedIslet fromRegion(GeodesicLandRegion region, CoarseMatch nearest) {
			Objects.requireNonNull(region);
			if (region.coarseSourceCount() != 0 || nearest != null && (nearest.distanceSquared() < 0
				|| nearest.distanceSquared() > (long) ATTACHMENT_RADIUS * ATTACHMENT_RADIUS)) {
				throw new IllegalArgumentException("Invalid closed-islet region or attachment");
			}
			return new ClosedIslet(region, nearest);
		}

		/** Non-null only when backed by a complete geodesic field. */
		public GeodesicLandRegion geodesicRegion() { return this.region; }

		/** Packed 16-grid coordinates, ordered by signed (x,z), not by the packed long. */
		public long[] nodes() {
			if (this.region == null) return this.nodes.clone();
			long[] copy = new long[this.region.nodeCount()];
			for (int i = 0; i < copy.length; i++) copy[i] = this.region.node(i);
			LongArrays.quickSort(copy, NearestCoarseLand::compareSigned);
			return copy;
		}
		public int nodeCount() { return this.region == null ? this.nodes.length : this.region.nodeCount(); }
		public long areaBlocksSquared() { return (long) nodeCount() * FINE_SPACING * FINE_SPACING; }
		public HydrologyBounds bounds() { return this.bounds; }
		public int canonicalAnchorX() { return this.canonicalAnchorX; }
		public int canonicalAnchorZ() { return this.canonicalAnchorZ; }
		/** Empty means no coarse LAND within 768 blocks of any component sample. */
		public Optional<CoarseMatch> nearestMatch() { return Optional.ofNullable(this.nearest); }
		public Disposition disposition() {
			if (this.nearest != null) return Disposition.ATTACHED;
			return this.areaBlocksSquared() >= AREA_THRESHOLD ? Disposition.FINE_ONLY : Disposition.UNOWNED;
		}
	}

	private final TerrainSurfaceSampler sampler;
	private final TerrainSurfaceSampler.Sample sample = new TerrainSurfaceSampler.Sample();
	private final NearestCoarseLand coarse;
	private final BooleanSupplier cancelled;
	private final CanonicalLandmassResolver.Limits limits;
	private final Long2ObjectOpenHashMap<Outcome> memo = new Long2ObjectOpenHashMap<>();
	private final int memoLimit;
	private int memoWeight;

	public FineLandComponents(TerrainSurfaceSampler sampler, BooleanSupplier cancelled) {
		this(sampler, cancelled, CanonicalLandmassResolver.Limits.PRODUCTION);
	}

	public FineLandComponents(TerrainSurfaceSampler sampler, BooleanSupplier cancelled, CanonicalLandmassResolver.Limits limits) {
		this(sampler, cancelled, limits, MEMO_LIMIT);
	}

	FineLandComponents(TerrainSurfaceSampler sampler, BooleanSupplier cancelled, CanonicalLandmassResolver.Limits limits, int memoLimit) {
		if (memoLimit < 0 || memoLimit > MEMO_LIMIT) throw new IllegalArgumentException("Invalid fine component memo limit");
		Objects.requireNonNull(sampler);
		this.sampler = sampler instanceof TerrainSampleMemo ? sampler : new TerrainSampleMemo(sampler, IslandDomainResolver.DEFAULT_MEMO_CAPACITY);
		this.cancelled = Objects.requireNonNull(cancelled);
		this.coarse = new NearestCoarseLand(COARSE_SPACING, this.sampler, this::isCancelled);
		this.limits = Objects.requireNonNull(limits);
		this.memoLimit = memoLimit;
	}

	/** Accepts a block coordinate on the world-aligned 16-grid; this does not attach arbitrary block positions. */
	public Outcome discover(int blockX, int blockZ) {
		if (blockX % FINE_SPACING != 0 || blockZ % FINE_SPACING != 0) throw new IllegalArgumentException("Fine LAND seed is not aligned");
		checkCancelled();
		long start = pack(blockX / FINE_SPACING, blockZ / FINE_SPACING);
		Outcome cached = this.memo.get(start);
		if (cached != null) return cached;
		if (!land(start)) {
			checkCancelled();
			remember(start, NotLand.INSTANCE);
			return NotLand.INSTANCE;
		}
		Outcome outcome = new Search(start).close();
		// Cache only this successful start, never shortcut another start's bounded search through a partial frontier.
		if (outcome == ConnectedToCoarse.INSTANCE) remember(start, outcome);
		return outcome;
	}

	/** Land nodes from which a source-free component is owned whatever its attachment: ceil(AREA_THRESHOLD / 16^2). */
	static final int OWNED_AREA_NODES = (int) Math.ceilDiv(AREA_THRESHOLD, (long) FINE_SPACING * FINE_SPACING);

	/**
	 * Whether a 16-grid LAND sample has an owner under the geodesic and D7 rules, with bounded work and without building its
	 * region: land reaching a coarse-grid node is owned by that region's sources; a source-free component of at least
	 * {@link #OWNED_AREA_NODES} nodes is owned (attached or fine-only); a smaller closed one is owned only when attached. Land
	 * whose identity a fixed limit refuses counts as owned, as it does for a lookup that stops on it. Sea answers false.
	 */
	public boolean hasOwner(int blockX, int blockZ) {
		if (blockX % FINE_SPACING != 0 || blockZ % FINE_SPACING != 0) throw new IllegalArgumentException("Fine LAND sample is not aligned");
		checkCancelled();
		long start = pack(blockX / FINE_SPACING, blockZ / FINE_SPACING);
		Outcome cached = this.memo.get(start);
		if (cached == ConnectedToCoarse.INSTANCE) return true;
		if (cached instanceof ClosedIslet closed) return closed.disposition() != Disposition.UNOWNED;
		if (!land(start)) return false;
		if (onCoarseGrid(start)) return true;
		var seen = new LongOpenHashSet();
		var queue = new LongArrayFIFOQueue();
		var nodes = new it.unimi.dsi.fastutil.longs.LongArrayList();
		seen.add(start);
		queue.enqueue(start);
		nodes.add(start);
		while (!queue.isEmpty()) {
			checkCancelled();
			long from = queue.dequeueLong();
			for (int[] step : NEIGHBORS) {
				int nx = x(from) + step[0], nz = z(from) + step[1];
				if (nx < MIN_GRID || nx > MAX_GRID || nz < MIN_GRID || nz > MAX_GRID) continue;
				long to = pack(nx, nz);
				if (!seen.add(to) || !land(to)) continue;
				if (onCoarseGrid(to) || nodes.size() + 1 >= OWNED_AREA_NODES) return true;
				nodes.add(to);
				queue.enqueue(to);
			}
		}
		return nearest(nodes.toLongArray()) != null;
	}

	private final class Search {
		private final LongOpenHashSet seen = new LongOpenHashSet();
		private final LongOpenHashSet land = new LongOpenHashSet();
		private final LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
		private int minX, minZ, maxX, maxZ;

		Search(long start) {
			this.minX = this.maxX = x(start);
			this.minZ = this.maxZ = z(start);
			this.seen.add(start);
			this.land.add(start);
			this.queue.enqueue(start);
		}

		Outcome close() {
			while (!this.queue.isEmpty()) {
				checkCancelled();
				long from = this.queue.dequeueLong();
				if (onCoarseGrid(from)) return ConnectedToCoarse.INSTANCE;
				for (int[] step : NEIGHBORS) {
					int nx = x(from) + step[0], nz = z(from) + step[1];
					if (nx < MIN_GRID || nx > MAX_GRID || nz < MIN_GRID || nz > MAX_GRID) continue;
					long to = pack(nx, nz);
					if (!this.seen.add(to)) continue;
					if (this.seen.size() > limits.maxFineRegionNodes()) {
						checkCancelled();
						return LimitReached.CLASSIFIED_NODES;
					}
					if (!land(to)) continue;
					this.land.add(to);
					if (onCoarseGrid(to)) {
						checkCancelled();
						return ConnectedToCoarse.INSTANCE;
					}
					this.minX = Math.min(this.minX, nx);
					this.minZ = Math.min(this.minZ, nz);
					this.maxX = Math.max(this.maxX, nx);
					this.maxZ = Math.max(this.maxZ, nz);
					if ((long) (this.maxX - this.minX) * FINE_SPACING > limits.maxExtentBlocks()
						|| (long) (this.maxZ - this.minZ) * FINE_SPACING > limits.maxExtentBlocks()) {
							checkCancelled();
							return LimitReached.EXTENT;
					}
					this.queue.enqueue(to);
				}
			}

			long[] nodes = this.land.toLongArray();
			LongArrays.quickSort(nodes, NearestCoarseLand::compareSigned);
			var bounds = new HydrologyBounds(this.minX * FINE_SPACING, this.minZ * FINE_SPACING,
				this.maxX * FINE_SPACING, this.maxZ * FINE_SPACING);
			var result = new ClosedIslet(nodes, bounds, nearest(nodes));
			checkCancelled();
			// Charge the array and its indexes together; a cached key must not pin an unbudgeted large component.
			if (2L * nodes.length <= memoLimit - memoWeight) {
				for (long node : nodes) memo.put(node, result);
				memoWeight += 2 * nodes.length;
			}
			return result;
		}
	}

	private CoarseMatch nearest(long[] nodes) {
		CoarseMatch best = null;
		for (long node : nodes) {
			checkCancelled();
			int x = x(node) * FINE_SPACING, z = z(node) * FINE_SPACING;
			var candidate = this.coarse.nearestWithin(x, z, ATTACHMENT_RADIUS);
			if (candidate.isEmpty()) continue;
			long site = candidate.getAsLong();
			long dx = (long) x(site) * COARSE_SPACING - x, dz = (long) z(site) * COARSE_SPACING - z;
			long squared = dx * dx + dz * dz;
			if (nearer(site, squared, best)) best = new CoarseMatch(site, squared);
		}
		return best;
	}

	/**
	 * D7's attachment order, the one rule both the islet catalogue and the geodesic ownership use: the smaller squared distance,
	 * then the signed-lower coarse site.
	 */
	static boolean nearer(long site, long squared, CoarseMatch best) {
		return best == null || squared < best.distanceSquared() || squared == best.distanceSquared() && NearestCoarseLand.compareSigned(site, best.site()) < 0;
	}

	private boolean land(long node) {
		checkCancelled();
		Outcome cached = this.memo.get(node);
		if (cached != null) return cached != NotLand.INSTANCE;
		this.sampler.sample(x(node) * FINE_SPACING, z(node) * FINE_SPACING, this.sample);
		return this.sample.land();
	}

	private void remember(long node, Outcome outcome) {
		if (this.memoWeight < this.memoLimit && this.memo.putIfAbsent(node, outcome) == null) this.memoWeight++;
	}

	private boolean isCancelled() { return Thread.currentThread().isInterrupted() || this.cancelled.getAsBoolean(); }
	private void checkCancelled() {
		if (isCancelled()) throw new CancellationException("Fine LAND component discovery cancelled");
	}

	private static boolean onCoarseGrid(long node) { return x(node) % COARSE_GRID_STEP == 0 && z(node) % COARSE_GRID_STEP == 0; }
	private static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	private static int x(long node) { return HydrologyDomainDescriptor.unpackX(node); }
	private static int z(long node) { return HydrologyDomainDescriptor.unpackZ(node); }
}
