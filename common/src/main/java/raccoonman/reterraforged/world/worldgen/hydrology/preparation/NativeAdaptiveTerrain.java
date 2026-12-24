package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.concurrent.ThreadFactory;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.InlandTerrainBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineDiscoveryLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.RefusedLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeCensusMetrics.Phase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Samples bands using immutable geodesic labels; unresolved ownership stays on the coordinator. */
final class NativeAdaptiveTerrain implements AutoCloseable, NativeAdaptivePasses.Height {
	private static final int FINE = GeodesicLandRegion.FINE_SPACING;
	private static final byte OWNED = 1, FOREIGN = 2, NOT_LAND = 3, UNOWNED = 4;
	static final byte RAW_SEA = 0, RAW_FOREIGN = 1, RAW_LAND = 2;
	private static final byte RAW_OWNED = 3, RAW_GUARD = 4;
	private static final byte RAW_BOUNDED_OWNED = 5, RAW_BOUNDED_FOREIGN = 6, RAW_UNATTACHED = 7;
	private static final long EMPTY_REFUSAL_BYTES = new RefusedLand().retainedBytes();
	private static final int FRAME_SIDE = 256, FRAME_COLUMNS = FRAME_SIDE * FRAME_SIDE;
	private static final int FRAME_BYTES = FRAME_COLUMNS * Float.BYTES;
	private static final int MAX_BAND_COLUMNS = 12 << 20;
	private static final int CENSUS_TILE = NativeCensusTile.SIDE, SEARCH_LANES = 32;

	record Column(double base, Kind kind, boolean unattached) {
		Column(double base, Kind kind) { this(base, kind, false); }
		boolean owned() { return this.kind == Kind.OWNED; }
	}

	record FarWitness(int x, int z, HydrologyDomainId ownerId) {}
	private record Classification(byte raw, @Nullable FarWitness farWitness) {
		static final Classification SEA = new Classification(RAW_SEA, null);
		static final Classification OWNED = new Classification(RAW_OWNED, null);
		static final Classification FOREIGN = new Classification(RAW_FOREIGN, null);
	}

	private final Heightmap heightmap;
	private final HydrologyDomainDescriptor descriptor;
	private final CanonicalLandmassResolver.Scope ownerScope;
	private final SolveControl control;
	private final Cell cell;
	private final int units;
	private final float water;
	private final float shallowOcean;
	private final RowParallel rows;
	private final CensusMode mode;
	private final TerrainFrameCache frames;
	private float[] frame = new float[FRAME_COLUMNS];
	// A seam or a corner can alternate among four disk frames for consecutive exact pass reads.
	private static final int NEIGHBORS = 3;
	static final long NEIGHBOR_BYTES = (long) NEIGHBORS * (FRAME_BYTES + 64L);
	private final RecentFrame[] neighbors = new RecentFrame[NEIGHBORS];
	private int nextNeighbor;
	private int frameX, frameZ;
	private boolean frameLoaded, frameRecalled, frameDirty, remember, wideFrame;
	private @Nullable TerrainSurfaceSampler ownerTerrain;
	private long idleBytes;

	NativeAdaptiveTerrain(Heightmap heightmap, HydrologyDomainDescriptor descriptor,
		CanonicalLandmassResolver.Scope ownerScope, SolveControl control, int workers, @Nullable ThreadFactory factory,
		@Nullable TerrainScratch scratch) {
		this(heightmap, descriptor, ownerScope, control, workers, factory, scratch, CensusMode.ACTIVE);
	}

	NativeAdaptiveTerrain(Heightmap heightmap, HydrologyDomainDescriptor descriptor,
		CanonicalLandmassResolver.Scope ownerScope, SolveControl control, int workers, @Nullable ThreadFactory factory,
		@Nullable TerrainScratch scratch, CensusMode mode) {
		this.mode = mode;
		this.heightmap = Objects.requireNonNull(heightmap);
		this.descriptor = Objects.requireNonNull(descriptor);
		this.ownerScope = Objects.requireNonNull(ownerScope);
		this.control = Objects.requireNonNull(control);
		var cache = ownerScope.cache();
		if (cache.seed() != descriptor.seed() || !cache.presetFingerprint().equals(descriptor.presetFingerprint())) {
			throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "native terrain and owner scope belong to different worlds");
		}
		this.cell = this.newCell();
		this.units = heightmap.levels().worldHeight;
		this.water = heightmap.levels().water;
		this.shallowOcean = heightmap.controlPoints().shallowOcean;
		this.rows = new RowParallel(workers, factory, this.control);
		this.frames = new TerrainFrameCache(scratch, (int) (TerrainScratch.ISLAND_BYTES / FRAME_BYTES));
	}

	String domainKey() { return this.descriptor.id().value(); }

	Heightmap heightmap() { return this.heightmap; }

	RowParallel parallel() { return this.rows; }

	Column sample(int x, int z) {
		this.control.check();
		float height = this.readHeight(this.cell, x, z);
		byte raw = this.classify(this.rawKind(this.cell), x, z).raw();
		return new Column(this.base(height), resolved(raw), raw == RAW_UNATTACHED);
	}

	/** RAW_SEA, RAW_FOREIGN or RAW_LAND of one column, on any thread with its own cell. */
	byte rawKind(Cell scratch, int x, int z) {
		this.readHeight(scratch, x, z);
		return this.rawKind(scratch);
	}

	/** Coordinator only: the ownership answer of {@link #sample} for a column already read as RAW_LAND. */
	boolean ownsLand(int x, int z) {
		this.control.check();
		return resolved(this.classify(RAW_LAND, x, z).raw()) == Kind.OWNED;
	}

	/** The labels around the domain's anchor when no flood is needed for them, else null. */
	@Nullable GeodesicOwnership completedOwnership() {
		int x = this.descriptor.canonicalAnchorX(), z = this.descriptor.canonicalAnchorZ();
		if (!this.regionKnown(x, z)) return null;
		try {
			return this.ownerScope.ownershipAt(x, z).orElse(null);
		} catch (FineDiscoveryLimitException | LandmassLimitException incomplete) {
			// The first column that asks for this region meets the same limit and reports its own coordinates.
			return null;
		}
	}

	/** Whether these completed labels give the 16-aligned column to this very domain. */
	boolean isLocal(GeodesicOwnership labels, int x, int z) {
		var owner = labels.ownerAtFine(x / FINE, z / FINE);
		return owner != null && owner.id().equals(this.descriptor.id()) && owner.contentHash() == this.descriptor.contentHash();
	}

	/** Whether the region of this 16-aligned column is closed. */
	boolean regionKnown(int x, int z) { return this.ownerScope.cachedRegionAt(x, z) != null; }

	/**
	 * Declares the terrain the owner scope samples, safe on any thread. Without it only the coordinator reads for that scope.
	 * idleBytes is the part of the admitted workspace that nobody uses before the first census.
	 */
	void ownerTerrain(TerrainSurfaceSampler sampler, long idleBytes) {
		this.ownerTerrain = Objects.requireNonNull(sampler);
		this.idleBytes = idleBytes;
	}

	/**
	 * A look-ahead over at most so many tiles, inside the idle bytes and only before the first census. Null when only the
	 * coordinator may read, and once any land was refused: a refused region is not flooded again.
	 */
	@Nullable LandBitPrefetch landBits(int tiles) {
		int held = (int) Math.min(tiles, this.idleBytes / LandBitPrefetch.TILE_BYTES);
		return this.ownerTerrain == null || held == 0 || !this.noRefusals() ? null
			: new LandBitPrefetch(this.ownerScope.cache(), this.ownerTerrain, held);
	}

	private boolean noRefusals() {
		return this.ownerScope.cache().refused().retainedBytes() == EMPTY_REFUSAL_BYTES;
	}

	@Nullable FarWitness farWitness(int x, int z) {
		this.control.check();
		this.readHeight(this.cell, x, z);
		return this.classify(this.rawKind(this.cell), x, z).farWitness();
	}

	Census census(Bounds bounds) {
		return this.census(bounds, (PreparationLattice) null, null);
	}

	Census census(Bounds bounds, @Nullable PreparationLattice grid, @Nullable float[] elevations) {
		return this.census(bounds, grid, elevations, null);
	}

	/** F8's final lattice, after the page owner has drained sampling and rebound RAW.
	 * The boundary keeps its original node, ownership and river arrays. Only the
	 * actual elevation array can influence scheduling, never the ownership answer. */
	Census census(Bounds bounds, LatticeSampler.SampledLattice completed, RawHeightPages.Access pages) {
		var grid = completed.lattice();
		var sampled = completed.sampled();
		if (bounds.x0() != grid.originX() || bounds.z0() != grid.originZ()
			|| bounds.x1() - 1 != grid.maxX() || bounds.z1() - 1 != grid.maxZ()
			|| sampled.unitsPerNormalized() != this.units || sampled.baseElevation().length != grid.nodes()
			|| sampled.nodeKind().length != grid.nodes() || sampled.owned().length != grid.nodes()) {
			throw new IllegalArgumentException("Census requires the final sampling lattice");
		}
		return this.census(bounds, grid, sampled.baseElevation(), pages, sampled);
	}

	Census census(Bounds bounds, PreparationLattice grid, float[] elevations, @Nullable RawHeightPages.Access pages) {
		return this.census(bounds, grid, elevations, pages, null);
	}

	private Census census(Bounds bounds, PreparationLattice grid, float[] elevations,
			@Nullable RawHeightPages.Access pages, @Nullable LatticeSampler.Sampled sampled) {
		if (pages != null) {
			pages.requireRaw();
			var terrain = pages.source.revision().identity().terrain();
			if (terrain.seed() != this.descriptor.seed() || terrain.scaleBits() != Double.doubleToRawLongBits(this.units)) {
				throw new IllegalArgumentException("Different census terrain or scale");
			}
			if (this.mode == CensusMode.OFF) pages = null;
		}
		this.wideFrame = bounds.area() > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT;
		if (pages == null && bandRows(bounds) == FRAME_SIDE) {
			// One reservation and attempt file cover the row bands and any later epoch rereads.
			long across = 1L + Math.floorDiv(bounds.x1() - 1, FRAME_SIDE) - Math.floorDiv(bounds.x0(), FRAME_SIDE);
			long down = 1L + Math.floorDiv(bounds.z1() - 1, FRAME_SIDE) - Math.floorDiv(bounds.z0(), FRAME_SIDE);
			// Wide frames need more room for immutable arcs. Share the existing disk quota
			// between the two leases rather than leaving only 1 GiB for the graph.
			long limit = this.wideFrame ? TerrainScratch.ROOT_BYTES / 2 : TerrainScratch.ISLAND_BYTES;
			long bytes = Math.min(limit, across * down * FRAME_BYTES);
			this.remember = this.frames.reservePrefill(bytes) && this.frames.admitBatch(bytes);
		}
		return new Census(bounds, grid, elevations, pages, sampled);
	}

	@Override public float at(int x, int z) { return this.base(x, z); }

	/** A hit has no frame transition or missing column. Misses retain the caller's scalar read and failure order. */
	boolean copyLoadedRow(int x, int z, float[] destination, int offset, int length) {
		int column = x - this.frameX, row = z - this.frameZ;
		if (!this.frameLoaded || column < 0 || column > FRAME_SIDE - length || row < 0 || row >= FRAME_SIDE) return false;
		int start = row * FRAME_SIDE + column;
		for (int i = 0; i < length; i++) {
			if (Float.isNaN(this.frame[start + i])) return false;
		}
		System.arraycopy(this.frame, start, destination, offset, length);
		return true;
	}

	float base(int x, int z) {
		this.loadFrame(x, z);
		int index = (z - this.frameZ) * FRAME_SIDE + x - this.frameX;
		float value = this.frame[index];
		if (Float.isNaN(value)) {
			this.frame[index] = value = (float) this.base(this.readHeight(this.cell, x, z));
			this.frameDirty = this.frameRecalled;
		}
		return value;
	}

	void prefill(Bounds support) {
		if (support.area() < 1024) return;
		this.loadFrame(support.x0(), support.z0());
		if ((long) support.x1() - this.frameX > FRAME_SIDE || (long) support.z1() - this.frameZ > FRAME_SIDE) return;
		int first = (support.z0() - this.frameZ) * FRAME_SIDE + support.x0() - this.frameX;
		int width = support.x1() - support.x0(), depth = support.z1() - support.z0();
		int probe = first;
		for (int row = 0; row < depth; row++, probe += FRAME_SIDE) {
			for (int col = 0; col < width; col++) {
				if (!Float.isNaN(this.frame[probe + col])) continue;
				this.fillSupport(support, first, width, depth);
					this.frameDirty = this.frameRecalled;
				return;
			}
		}
	}

	private void fillSupport(Bounds support, int first, int width, int depth) {
		this.rows.forRows(depth, (from, to) -> {
			Cell scratch = this.newCell();
			for (int row = from; row < to; row++) {
				this.checkBand();
				int start = first + row * FRAME_SIDE;
				for (int col = 0; col < width; col++) {
					if (Float.isNaN(this.frame[start + col])) {
						this.frame[start + col] = (float) this.base(this.readHeight(scratch, support.x0() + col, support.z0() + row));
					}
				}
			}
		});
	}

	private void loadFrame(int x, int z) {
		int ox = Math.floorDiv(x, FRAME_SIDE) * FRAME_SIDE, oz = Math.floorDiv(z, FRAME_SIDE) * FRAME_SIDE;
		if (this.frameLoaded && ox == this.frameX && oz == this.frameZ) return;
		for (RecentFrame cached : this.neighbors) {
			if (cached != null && cached.valid && cached.x == ox && cached.z == oz) {
				boolean dirty = cached.dirty, recalled = cached.recalled;
				this.exchangeFrame(cached);
				this.frameX = ox;
				this.frameZ = oz;
				this.frameDirty = dirty;
				this.frameLoaded = true;
				this.frameRecalled = recalled;
				return;
			}
		}
		// Even beyond the disk prefix, the three admitted neighbor buffers can retain
		// exact heights across seam crossings. Only disk-backed frames are rewritten.
		if (this.frameRecalled || this.wideFrame && this.frameLoaded) {
			int at = this.nextNeighbor;
			this.nextNeighbor = (at + 1) % this.neighbors.length;
			RecentFrame oldest = this.neighbors[at];
			if (oldest == null) this.neighbors[at] = oldest = new RecentFrame();
			if (oldest.dirty) this.frames.rewrite(oldest.x, oldest.z, FRAME_SIDE, FRAME_COLUMNS, oldest.values);
			this.exchangeFrame(oldest);
		}
		this.frameDirty = false;
		this.frameX = ox;
		this.frameZ = oz;
		this.frameLoaded = true;
		this.frameRecalled = this.frames.read(ox, oz, FRAME_SIDE, FRAME_COLUMNS, this.frame);
		if (!this.frameRecalled) Arrays.fill(this.frame, Float.NaN);
	}

	private void exchangeFrame(RecentFrame slot) {
		float[] buffer = slot.values;
		slot.values = this.frame;
		slot.x = this.frameX;
		slot.z = this.frameZ;
		slot.valid = this.frameRecalled || this.wideFrame && this.frameLoaded;
		slot.recalled = this.frameRecalled;
		slot.dirty = this.frameDirty;
		this.frame = buffer;
	}

	private static final class RecentFrame {
		float[] values = new float[FRAME_COLUMNS];
		int x, z;
		boolean valid, dirty, recalled;
	}

	private void releaseNeighbors() {
		for (RecentFrame cached : this.neighbors) {
			if (cached == null) continue;
			if (cached.dirty) this.frames.rewrite(cached.x, cached.z, FRAME_SIDE, FRAME_COLUMNS, cached.values);
			cached.valid = cached.dirty = false;
		}
	}

	@Override public void close() {
		try {
			this.rows.close();
		} finally {
			this.frames.close();
		}
	}

	Cell newCell() {
		return this.heightmap.coastalProfile() == null ? new Cell() : new Cell.GeometrySample();
	}

	private float readHeight(Cell scratch, int x, int z) {
		this.heightmap.applyLatticeTerrain(scratch.reset(), x, z);
		if (!Float.isFinite((float) this.base(scratch.height))) {
			throw new Refusal(Reason.MISSING_SURFACE, "nonfinite native terrain at " + x + ", " + z);
		}
		return scratch.height;
	}

	private double base(float height) { return height * (double) this.units; }

	private byte rawKind(Cell scratch) {
		if (scratch.height <= this.water) return RAW_SEA;
		return scratch.continentEdge > this.shallowOcean ? RAW_LAND : RAW_FOREIGN;
	}

	private Classification classify(byte rawKind, int x, int z) {
		if (rawKind == RAW_SEA) return Classification.SEA;
		if (rawKind == RAW_FOREIGN) return Classification.FOREIGN;
		try {
			// A nearby labelled sample can be across water. Resolve off-grid LAND by its own dry path.
			if (aligned(x) != x || aligned(z) != z) return this.fringe(x, z, null);
			byte label = this.alignedLabel(x, z);
			if (label == NOT_LAND) throw uncertain(x, z, "terrain and owner scope disagree on LAND");
			return label == OWNED ? Classification.OWNED : Classification.FOREIGN;
		} catch (FineDiscoveryLimitException | LandmassLimitException incomplete) {
			throw uncertain(x, z, incomplete.getMessage());
		}
	}

	private Classification fringe(int x, int z, @Nullable NativeCensusMetrics metrics) {
		if (metrics != null) metrics.fullProjections++;
		// The predicate recognizes every island. Only after the original column's search selects
		// an aligned LAND witness do we compare its canonical ID with the observing domain.
		var site = this.ownerScope.witnessForKnownLand(x, z, (bx, bz) -> this.witnessOwner(bx, bz, metrics) != null);
		if (site == null) {
			if (metrics != null) metrics.closedMisses++;
			return Classification.FOREIGN;
		}
		var owner = this.witnessOwner(site.x(), site.z(), metrics);
		boolean local = owner != null && this.isLocal(owner, site.x(), site.z());
		if (site instanceof CanonicalLandmassResolver.UnattachedWitness distant) {
			// Even when the nearest sample is dry, a barrier can put the first reachable owner beyond 64 steps.
			if (owner == null) throw uncertain(site.x(), site.z(), "distant LAND witness lost its canonical owner");
			if (metrics != null) metrics.beyondLimit++;
			var witness = new FarWitness(site.x(), site.z(), owner.id());
			return new Classification(local ? RAW_UNATTACHED : RAW_FOREIGN, witness);
		}
		return local ? Classification.OWNED : Classification.FOREIGN;
	}

	private @Nullable HydrologyDomainDescriptor witnessOwner(int x, int z, @Nullable NativeCensusMetrics metrics) {
		if (metrics != null) metrics.fullOwnerLookups++;
		return switch (this.ownerScope.resolveDetailed(x, z)) {
			case CanonicalLandmassResolver.Owned known -> known.descriptor();
			case CanonicalLandmassResolver.Unowned ignored -> null;
			case CanonicalLandmassResolver.Incomplete incomplete -> throw uncertain(x, z, incomplete.reason().toString());
			case CanonicalLandmassResolver.NotLand ignored -> throw uncertain(x, z, "raw LAND witness changed");
		};
	}

	private byte alignedLabel(int x, int z) {
		return switch (this.ownerScope.resolveDetailed(x, z)) {
			case CanonicalLandmassResolver.Owned known -> this.isLocal(known.descriptor(), x, z) ? OWNED : FOREIGN;
			case CanonicalLandmassResolver.Unowned ignored -> UNOWNED;
			case CanonicalLandmassResolver.Incomplete incomplete -> throw uncertain(x, z, incomplete.reason().toString());
			case CanonicalLandmassResolver.NotLand ignored -> NOT_LAND;
		};
	}

	private boolean isLocal(HydrologyDomainDescriptor owner, int x, int z) {
		if (!this.descriptor.id().equals(owner.id())) return false;
		if (this.descriptor.contentHash() != owner.contentHash()) throw uncertain(x, z, "canonical descriptor changed within the native scope");
		return true;
	}

	static int aligned(int block) {
		int floor = Math.floorDiv(block, FINE) * FINE;
		long ceiling = (long) floor + FINE;
		return block - floor > FINE / 2 && ceiling <= Integer.MAX_VALUE ? (int) ceiling : floor;
	}

	static long censusWorkspace(Bounds bounds) {
		return censusWorkspace(bounds, SEARCH_LANES);
	}

	static long censusWorkspace(Bounds bounds, int workers) {
		int width = bounds.x1() - bounds.x0(), depth = Math.min(bandRows(bounds), bounds.z1() - bounds.z0());
		int across = Math.ceilDiv(width, CENSUS_TILE), tiles = across * Math.ceilDiv(depth, CENSUS_TILE);
		int labels = 1 + (aligned(bounds.x1() - 1) - aligned(bounds.x0())) / FINE;
		long anchorSlots = (long) labels * (2 + Math.ceilDiv(depth, FINE));
		return (long) censusColumns(bounds) * (Float.BYTES + Byte.BYTES) + 4L * across * depth
			+ 128L * tiles + 9L * anchorSlots + Math.min(Math.min(SEARCH_LANES, workers), tiles) * NativeCensusTile.SEARCH_BYTES
			+ NativeAdaptiveCoverage.encodingWorkspace(width, depth) + 4096L + Math.ceilDiv(width, FRAME_SIDE)
			+ (CensusMode.ACTIVE == CensusMode.OFF ? 0L : Math.min(tiles, workers) * CensusProofLane.BYTES);
	}

	static int bandRows(Bounds bounds) {
		// A partial frame cannot be written by rememberBand. censusWorkspace charges
		// the complete 256 rows before allocating them, including widths above 49,152.
		if (bounds.area() > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT) return FRAME_SIDE;
		return Math.clamp(MAX_BAND_COLUMNS / (bounds.x1() - bounds.x0()), 1, FRAME_SIDE);
	}

	private static int censusColumns(Bounds bounds) {
		return (bounds.x1() - bounds.x0()) * Math.min(bounds.z1() - bounds.z0(), bandRows(bounds));
	}

	private static final class Tile {
		static final int HALF = CENSUS_TILE / 2;
		int x0, z0, x1, z1;
		Kind proof;
		int partProofs, oceanQueries, dryQueries;
		int land, missingMask, missingColumns, fringe, boundedHits, settled, visited;

		Tile begin(int x0, int z0, int x1, int z1) {
			this.x0 = x0;
			this.z0 = z0;
			this.x1 = x1;
			this.z1 = z1;
			this.proof = null;
			this.partProofs = this.oceanQueries = this.dryQueries = 0;
			this.land = this.missingMask = this.missingColumns = this.fringe = this.boundedHits = this.settled = this.visited = 0;
			return this;
		}

		int part(int x, int z) { return (x - this.x0) / HALF + 2 * ((z - this.z0) / HALF); }
		int endX(int x) { return x - this.x0 < HALF ? this.x0 + Math.min(HALF, this.x1 - this.x0) : this.x1; }

		void prove(int part, Kind kind) {
			this.partProofs |= (kind == Kind.SEA ? 1 : kind == Kind.OWNED ? 2 : 3) << (part * 2);
		}

		Kind partProof(int part) {
			return switch ((this.partProofs >>> (part * 2)) & 3) {
				case 1 -> Kind.SEA;
				case 2 -> Kind.OWNED;
				case 3 -> Kind.FOREIGN;
				default -> null;
			};
		}
	}

	/** All workers read immutable terrain/ownership inputs for their phase and write disjoint outputs. */
	final class Census implements NativeCensusTile.Field {
		final NativeCensusMetrics metrics = new NativeCensusMetrics();
		private final Bounds bounds;
		private final int width, across, originX, stride, firstFrame;
		private final GeodesicOwnership primary;
		private final float[] heights;
		private final byte[] kinds, labels;
		private final HydrologyDomainDescriptor[] owners;
		private final boolean[] ownedFrames;
		private final int[] landMasks;
		private final NativeCensusTile.Attachment[] searches;
		private Bounds band;
		private int fromZ, toZ, fineZ;
		/** One for each task of the plan. The next plan refills them before anything reads one. */
		private Tile[] tiles = {};

		private final PreparationLattice grid;
		private final float[] elevations;
		private final RawHeightPages.Access pages;
		private final LatticeSampler.Sampled sampled;
		private final int capacityRows;
		/** What the height strip's grant leaves once the classification strips have taken theirs. Zero without RAW pages. */
		private long spareBytes;
		private final @Nullable CensusPinHeights pins;
		private CensusFringeSearch[] fringeSearches;
		private CensusProofLane[] lanes;
		private CensusBandPlan plan;
		private int firstTask, taskLimit;

		private Census(Bounds bounds, PreparationLattice grid, float[] elevations,
				RawHeightPages.Access pages, LatticeSampler.Sampled sampled) {
			this.sampled = sampled;
			this.pages = pages;
			this.grid = grid;
			this.elevations = elevations;
			this.bounds = bounds;
			this.width = bounds.x1() - bounds.x0();
			this.across = Math.ceilDiv(this.width, CENSUS_TILE);
			this.originX = aligned(bounds.x0());
			this.stride = 1 + (aligned(bounds.x1() - 1) - this.originX) / FINE;
			this.primary = ownerScope.ownershipForDescriptor(descriptor);
			int size = censusColumns(bounds), depth = size / this.width;
			this.heights = pages == null ? new float[size] : null;
			long limit = this.stripBytes(depth) + (pages == null ? 0L : 4L * size);
			// Reuse the space for normalized heights as additional classification
			// strips when RAW has a lease. No second height pool or increase in grant.
			if (pages != null && depth == FRAME_SIDE) {
				int available = bounds.z1() - bounds.z0();
				for (int n = CensusBandPlan.BANDS; n > 1; n--) {
					int span = Math.min(available, n * FRAME_SIDE);
					if (this.stripBytes(span) <= limit) {
						depth = span;
						break;
					}
				}
			}
			this.capacityRows = depth;
			this.spareBytes = limit - this.stripBytes(depth);
			this.pins = sampled != null && this.takeSpare(CensusPinHeights.bytes(grid, bandRows(bounds)))
				? new CensusPinHeights(grid, sampled.nodeKind(), bandRows(bounds)) : null;
			this.kinds = new byte[this.width * depth];
			this.landMasks = new int[depth * this.across];
			this.labels = new byte[this.stride * (2 + Math.ceilDiv(depth, FINE))];
			this.owners = new HydrologyDomainDescriptor[this.labels.length];
			this.searches = new NativeCensusTile.Attachment[Math.min(SEARCH_LANES, rows.threads())];
			this.firstFrame = Math.floorDiv(bounds.x0(), FRAME_SIDE);
			this.ownedFrames = new boolean[1 + Math.floorDiv(bounds.x1() - 1, FRAME_SIDE) - this.firstFrame];
		}

		private long stripBytes(int depth) {
			return (long) depth * (this.width + 4L * this.across)
				+ 128L * this.across * Math.ceilDiv(depth, CENSUS_TILE)
				+ 9L * this.stride * (2 + Math.ceilDiv(depth, FINE));
		}

		void sampleBand(int fromZ, int toZ) { this.sampleBand(fromZ, toZ, false); }

		void sampleBand(int fromZ, int toZ, boolean sampledPins) {
			this.sampleBand(fromZ, toZ, sampledPins, (x0, z0, x1, z1) -> InlandTerrainBounds.provesDryLand(heightmap, x0, z0, x1, z1));
		}

		void sampleBandSerial(int fromZ, int toZ, boolean sampledPins) {
			this.sampleBand(fromZ, toZ, sampledPins, (x0, z0, x1, z1) -> InlandTerrainBounds.provesDryLand(heightmap, x0, z0, x1, z1), false);
		}

		void sampleBand(int fromZ, int toZ, boolean sampledPins, NativeCensusTile.DryBox dry) {
			this.sampleBand(fromZ, toZ, sampledPins, dry, sampledPins && mode != CensusMode.OFF);
		}

		private void sampleBand(int fromZ, int toZ, boolean sampledPins, NativeCensusTile.DryBox dry, boolean scheduled) {
			boolean prove = sampledPins && mode != CensusMode.OFF;
			this.fromZ = fromZ;
			int previous = this.toZ;
			this.toZ = toZ;
			Arrays.fill(this.ownedFrames, false);
			if (this.pages != null) this.pages.requireRaw();
			// Only canonical, consecutive sampled bands can consume prepared neighbours.
			boolean grouped = scheduled && this.capacityRows > FRAME_SIDE && Math.floorMod(toZ, FRAME_SIDE) == 0;
			if (!scheduled || this.band == null || previous != fromZ || toZ > this.band.z1()
				|| toZ != fromZ + Math.min(FRAME_SIDE, this.band.z1() - fromZ)) {
				int end = toZ;
				if (grouped) {
					int remaining = this.capacityRows - (toZ - fromZ);
					int extra = Math.min(CensusBandPlan.BANDS - 1, Math.ceilDiv(this.bounds.z1() - toZ, FRAME_SIDE));
					while (extra > 0 && Math.min(this.bounds.z1() - toZ, extra * FRAME_SIDE) > remaining) extra--;
					end += Math.min(this.bounds.z1() - toZ, extra * FRAME_SIDE);
				}
				this.prepare(fromZ, toZ, end, sampledPins, prove, scheduled, dry);
			}
			this.firstTask = this.plan.first(fromZ);
			this.taskLimit = this.plan.first(toZ - 1) + this.across;
			int count = this.taskLimit - this.firstTask;
			// NativeCensusProgress observes exactly one forRows call per retired band.
			this.metrics.measure(Phase.DIRECT_OWNERS, () -> rows.forRows(count, (first, last) -> {
				var paths = new CensusDryPaths();
				for (int i = first; i < last; i++) this.applyKnown(this.firstTask + i, paths, true);
			}));
			this.metrics.measure(Phase.RESOLVE_ANCHORS, () -> this.resolveAnchors(prove));
			this.metrics.measure(Phase.DIRECT_OWNERS, () -> rows.forTasks(count, task -> {
				if (this.tiles[this.firstTask + task].missingMask != 0) this.applyKnown(this.firstTask + task, new CensusDryPaths(), false);
			}));
			this.metrics.measure(Phase.BOUNDED_OWNERS, this::boundedOwners);
			this.metrics.measure(Phase.FULL_OWNERS, this::fullOwners);
			if (sampledPins && this.pins != null) this.metrics.measure(Phase.MERGE_AND_PINS, this::readPins);
		}

		private boolean takeSpare(long bytes) {
			if (bytes > this.spareBytes) return false;
			this.spareBytes -= bytes;
			return true;
		}

		private void readPins() {
			this.pins.read(rows, control, this.lanes, this.fromZ, this.toZ, (x, z) -> {
				Tile tile = this.tile(x, z);
				return (tile.proof != null ? tile.proof : resolved(this.kinds[this.index(x, z)])) == Kind.FOREIGN;
			});
		}

		private void prepare(int fromZ, int firstEnd, int end, boolean sampledPins, boolean prove,
				boolean scheduled, NativeCensusTile.DryBox dry) {
			this.band = new Bounds(this.bounds.x0(), fromZ, this.bounds.x1(), end);
			this.fineZ = aligned(fromZ);
			// Before service handoff the original 256-row frame remains the height
			// owner. Interleave its four 64-row strips without changing frame I/O.
			int strip = scheduled && end == firstEnd && firstEnd - fromZ > FRAME_SIDE / CensusBandPlan.BANDS
				? FRAME_SIDE / CensusBandPlan.BANDS : FRAME_SIDE;
			this.plan = new CensusBandPlan(fromZ, Math.min(firstEnd - fromZ, strip) + fromZ, end, this.across);
			if (this.tiles.length != this.plan.size()) this.tiles = Arrays.copyOf(this.tiles, this.plan.size());
			int fineRows = 1 + (aligned(end - 1) - this.fineZ) / FINE;
			this.metrics.measure(Phase.ANCHORS, () -> rows.forTasks(fineRows, j -> {
				for (int i = 0; i < this.stride; i++) {
					int at = j * this.stride + i;
					var owner = this.primary.ownerAtFine(this.originX / FINE + i, this.fineZ / FINE + j);
					this.owners[at] = owner;
					this.labels[at] = owner == null ? 0 : !owner.id().equals(descriptor.id()) ? FOREIGN
						: owner.contentHash() == descriptor.contentHash() ? OWNED : 0;
				}
			}));
			this.metrics.anchorLookups += (long) fineRows * this.stride;
			var ocean = sampledPins ? InlandTerrainBounds.oceanFor(heightmap) : null;
			this.metrics.measure(Phase.TERRAIN, () -> {
				if (!prove) {
					rows.forTasks(this.tiles.length, task -> this.sampleTile(task, sampledPins, null, ocean, dry));
					return;
				}
				if (this.lanes == null) {
					int count = Math.min(rows.threads(), this.across * Math.ceilDiv(Math.min(this.capacityRows, bandRows(this.bounds)), CENSUS_TILE));
					this.lanes = new CensusProofLane[count];
					for (int i = 0; i < count; i++) this.lanes[i] = new CensusProofLane(heightmap, mode, this.grid, this.elevations, this.pages, this.sampled);
				}
				if (scheduled) {
					this.plan.rank(this.bounds.x0(), this.bounds.x1(), strip, this.lanes[0]);
					CensusBandPlan.dispatch(rows, control, this.lanes.length, this.tiles.length,
						(slot, index) -> this.sampleTile(this.plan.task(index), true, this.lanes[slot], ocean, dry));
				} else {
					rows.forTasks(Math.min(this.lanes.length, this.tiles.length), slot -> {
						for (int i = slot; i < this.tiles.length; i += this.lanes.length) {
							this.sampleTile(i, true, this.lanes[slot], ocean, dry);
						}
					});
				}
				for (var lane : this.lanes) lane.collect(this.metrics);
			});
		}

		private void sampleTile(int task, boolean sampledPins, @Nullable CensusProofLane lane,
				Heightmap.OceanCoverage ocean, NativeCensusTile.DryBox dry) {
			checkBand();
			int i = task % this.across;
			int x0 = this.bounds.x0() + i * CENSUS_TILE, z0 = this.plan.top(task);
			if (this.tiles[task] == null) this.tiles[task] = new Tile();
			Tile tile = this.tiles[task].begin(x0, z0, x0 + Math.min(CENSUS_TILE, this.bounds.x1() - x0), this.plan.bottom(z0));
			if (sampledPins) {
				tile.proof = this.proof(tile, x0, z0, tile.x1, tile.z1, ocean, dry);
				if (tile.proof != null) return;
			}
			for (int z = z0; z < tile.z1; z++) this.landMasks[(z - this.band.z0()) * this.across + i] = 0;
			if (lane != null) {
				lane.begin(x0, z0, tile.x1, tile.z1);
				try {
					this.proveTile(tile, i, ocean, dry, lane);
				} finally {
					lane.releasePages();
				}
				return;
			}
			Cell scratch = newCell();
			if (!sampledPins || tile.x1 - x0 <= Tile.HALF && tile.z1 - z0 <= Tile.HALF) {
				this.samplePart(tile, i, x0, z0, tile.x1, tile.z1, null, scratch);
				return;
			}
			for (int z = z0; z < tile.z1;) {
				int endZ = z + Math.min(Tile.HALF, tile.z1 - z);
				for (int x = x0; x < tile.x1;) {
					int endX = tile.endX(x);
					var proof = this.proof(tile, x, z, endX, endZ, ocean, dry);
					if (proof != null) tile.prove(tile.part(x, z), proof);
					this.samplePart(tile, i, x, z, endX, endZ, proof, scratch);
					x = endX;
				}
				z = endZ;
			}
		}

		private void proveTile(Tile tile, int col, Heightmap.OceanCoverage ocean, NativeCensusTile.DryBox dry,
				CensusProofLane lane) {
			boolean full = tile.x1 - tile.x0 == CENSUS_TILE && tile.z1 - tile.z0 == CENSUS_TILE;
			boolean single = tile.x1 - tile.x0 <= Tile.HALF && tile.z1 - tile.z0 <= Tile.HALF;
			byte parent = lane.parent(tile.x0, tile.z0, full);
			for (int z = tile.z0; z < tile.z1;) {
				int endZ = z + Math.min(Tile.HALF, tile.z1 - z);
				for (int x = tile.x0; x < tile.x1;) {
					int endX = tile.endX(x);
					Kind old = single ? null : this.proof(tile, x, z, endX, endZ, ocean, dry);
					if (old != null) {
						tile.prove(tile.part(x, z), old);
						this.samplePart(tile, col, x, z, endX, endZ, old, null);
					} else {
						lane.resolve(x, z, endX - x, endZ - z, parent);
						for (int row = z; row < endZ; row++) {
							int at = this.index(x, row), start = (row - z) * Tile.HALF, mask = 0;
							if (this.heights != null) System.arraycopy(lane.heights, start, this.heights, at, endX - x);
							System.arraycopy(lane.raw, start, this.kinds, at, endX - x);
							// A positive height alone grants no owner. Only path-eligible
							// LAND enters the immutable masks for native anchor resolution.
							for (int i = x; i < endX; i++) {
								if (lane.raw[start + i - x] == RAW_LAND) mask |= 1 << (i - tile.x0);
							}
							this.landMasks[(row - this.band.z0()) * this.across + col] |= mask;
							tile.land += Integer.bitCount(mask);
						}
					}
					x = endX;
				}
				z = endZ;
			}
		}

		private Kind proof(Tile tile, int x0, int z0, int x1, int z1, Heightmap.OceanCoverage ocean, NativeCensusTile.DryBox dry) {
			if (ocean != null) {
				tile.oceanQueries++;
				if (ocean.submerged(x0, z0, x1, z1)) return Kind.SEA;
			}
			var owner = NativeCensusTile.sameOwner(x0, z0, x1, z1, this.originX, this.fineZ, this.stride, this.owners);
			if (owner == null) return null;
			byte label = this.labels[this.anchor(aligned(x0), aligned(z0))];
			if (label == 0) return null;
			tile.dryQueries++;
			if (!NativeCensusTile.dryPaths(dry, x0, z0, x1, z1)) return null;
			return label == OWNED ? Kind.OWNED : Kind.FOREIGN;
		}

		private void samplePart(Tile tile, int col, int x0, int z0, int x1, int z1, Kind proof, Cell scratch) {
			int partMask = proof == null || proof == Kind.SEA ? 0 : (-1 >>> (32 - (x1 - x0))) << (x0 - tile.x0);
			for (int z = z0; z < z1; z++) {
				int at = this.index(x0, z), mask = partMask;
				if (proof == null) {
					for (int x = x0; x < x1; x++, at++) {
						float value = readHeight(scratch, x, z);
						byte raw = this.kinds[at] = rawKind(scratch);
						if (this.pages == null) this.heights[at] = value;
						else if (Float.floatToRawIntBits(this.pages.raw(x, z, true, (bx, bz) -> value)) != Float.floatToRawIntBits(value)) {
							throw new IllegalStateException("Raw height mismatch at " + x + ", " + z);
						}
						if (raw == RAW_LAND) mask |= 1 << (x - tile.x0);
					}
					tile.land += Integer.bitCount(mask);
				} else {
					Arrays.fill(this.kinds, at, at + (x1 - x0), proof == Kind.SEA ? RAW_SEA : proof == Kind.OWNED ? RAW_OWNED : RAW_FOREIGN);
					if (this.heights != null) Arrays.fill(this.heights, at, at + (x1 - x0), Float.NaN);
				}
				this.landMasks[(z - this.band.z0()) * this.across + col] |= mask;
			}
		}

		/** The first pass gives each LAND column the label of its nearest anchor or marks the anchor as missing.
		 * The second one does the same for the columns of the anchors resolved since. */
		private void applyKnown(int task, CensusDryPaths paths, boolean collect) {
			Tile tile = this.tiles[task];
			if (tile.land == 0) return;
			int col = task % this.across, width = tile.x1 - tile.x0;
			int firstX = aligned(tile.x0), lastX = aligned(tile.x1 - 1), firstZ = aligned(tile.z0);
			boolean traced = false;
			for (int z = tile.z0; z < tile.z1; z++) {
				int land = this.landMasks[(z - this.band.z0()) * this.across + col] & ~this.provenColumns(tile, z);
				if (land == 0) continue;
				int sz = aligned(z), anchorRow = this.anchor(firstX, sz), owned = 0, foreign = 0;
				for (int i = 0, sx = firstX; ; i++, sx += FINE) {
					// The columns whose nearest anchor is this one. Only the end of the world gives an anchor more of them.
					int from = Math.max(0, sx - tile.x0 - FINE / 2 + 1), to = sx == lastX ? width : sx - tile.x0 + FINE / 2 + 1;
					int columns = land & (int) ((1L << to) - (1L << from)), missing = 1 << ((sz - firstZ) / FINE * 4 + i);
					byte label = this.labels[anchorRow + i];
					if (columns != 0 && label == 0) {
						if (!collect) throw new IllegalStateException("Unresolved aligned census label");
						tile.missingMask |= missing;
						tile.missingColumns += Integer.bitCount(columns);
					} else if (columns != 0 && (collect || (tile.missingMask & missing) != 0)) {
						if (!traced) this.trace(task, paths);
						traced = true;
						int known = label == NOT_LAND ? 0 : columns & paths.dry[z - tile.z0];
						for (int rest = columns & ~known; rest != 0; rest &= rest - 1) {
							int x = tile.x0 + Integer.numberOfTrailingZeros(rest);
							if (label != NOT_LAND && this.witnessed(x, z, sx, sz)) known |= Integer.lowestOneBit(rest);
							else if (sx == x && sz == z) throw uncertain(x, z, "terrain and owner scope disagree on LAND");
							else tile.fringe++;
						}
						if (label == OWNED) owned |= known;
						else foreign |= known;
					}
					if (sx == lastX) break;
				}
				int at = this.index(tile.x0, z);
				this.fill(at, owned, RAW_OWNED);
				this.fill(at, foreign, RAW_FOREIGN);
			}
		}

		/** The tile's columns at z whose kind a proof of a quarter has already set. */
		private int provenColumns(Tile tile, int z) {
			int pair = tile.partProofs >>> (z - tile.z0) / Tile.HALF * 4;
			return ((pair & 3) != 0 ? 0xFFFF : 0) | ((pair & 12) != 0 ? 0xFFFF0000 : 0);
		}

		private void fill(int at, int columns, byte raw) {
			while (columns != 0) {
				int from = Integer.numberOfTrailingZeros(columns), to = from + Integer.numberOfTrailingZeros(~(columns >>> from));
				Arrays.fill(this.kinds, at + from, at + to, raw);
				columns = to == CENSUS_TILE ? 0 : columns & -1 << to;
			}
		}

		private void trace(int task, CensusDryPaths paths) {
			Tile tile = this.tiles[task];
			int col = task % this.across, margin = CensusDryPaths.MARGIN;
			for (int j = 0; j < paths.land.length; j++) {
				long z = (long) tile.z0 - margin + j;
				paths.land[j] = z < this.band.z0() || z >= this.band.z1() ? 0
					: this.landColumns(col - 1, (int) z) >>> CENSUS_TILE - margin
						| Integer.toUnsignedLong(this.landColumns(col, (int) z)) << margin
						| (this.landColumns(col + 1, (int) z) & (1L << margin) - 1) << CENSUS_TILE + margin;
			}
			paths.trace(tile.x0, tile.z0, tile.x1, tile.z1);
		}

		/** What {@link #land} says of one tile's columns at z. */
		private int landColumns(int col, int z) {
			if (col < 0 || col >= this.across) return 0;
			Tile tile = this.tiles[this.plan.first(z) + col];
			if (tile.proof == null) return this.landMasks[(z - this.band.z0()) * this.across + col];
			return tile.proof == Kind.SEA ? 0 : -1 >>> CENSUS_TILE - (tile.x1 - tile.x0);
		}

		private boolean witnessed(int x, int z, int sx, int sz) {
			if (this.dryPath(x, z, sx, sz, true) || this.dryPath(x, z, sx, sz, false)) return true;
			// A band edge can clip both paths. Inside a fine cell a path of at most FINE steps
			// can reach only its four corners. If all four have the same owner, any such witness
			// proves the label without guessing which corner wins the resolver's distance tie.
			if (x == sx || z == sz) return false;
			int tx = sx + Integer.compare(x, sx) * FINE, tz = sz + Integer.compare(z, sz) * FINE;
			if (tx < this.originX || tx > aligned(this.bounds.x1() - 1) || tz < this.fineZ || tz > aligned(this.toZ - 1)) return false;
			var owner = this.owners[this.anchor(sx, sz)];
			if (owner == null || this.owners[this.anchor(tx, sz)] != owner || this.owners[this.anchor(sx, tz)] != owner
				|| this.owners[this.anchor(tx, tz)] != owner) return false;
			int dx = Math.abs(x - sx), dz = Math.abs(z - sz);
			return dx >= dz && this.dryPath(x, z, tx, sz, true) || dz >= dx && this.dryPath(x, z, sx, tz, false);
		}

		// Mirror the resolver's cardinal witnesses on immutable band masks. Both endpoints are known LAND.
		private boolean dryPath(int x, int z, int sx, int sz, boolean xFirst) {
			int dx = Integer.compare(sx, x), dz = Integer.compare(sz, z);
			while (x != sx || z != sz) {
				if (x != sx && (xFirst || z == sz)) x += dx;
				else z += dz;
				if (x == sx && z == sz) return true;
				if (!this.band.contains(x, z) || !this.land(x, z)) return false;
			}
			return true;
		}

		private void resolveAnchors(boolean prove) {
			for (int t = this.firstTask; t < this.taskLimit; t++) {
				Tile tile = this.tiles[t];
				int area = (tile.x1 - tile.x0) * (tile.z1 - tile.z0);
				this.metrics.oceanQueries += tile.oceanQueries;
				this.metrics.dryQueries += tile.dryQueries;
				if (tile.proof != null) {
					this.countProof(tile.proof, area, tile.z1 - tile.z0);
					continue;
				}
				for (int p = 0; tile.partProofs != 0 && p < 4; p++) {
					Kind proof = tile.partProof(p);
					if (proof == null) continue;
					int w = Math.min(Tile.HALF, tile.x1 - tile.x0 - (p % 2) * Tile.HALF);
					int h = Math.min(Tile.HALF, tile.z1 - tile.z0 - (p / 2) * Tile.HALF);
					this.countProof(proof, w * h, h);
					area -= w * h;
				}
				if (!prove) {
					this.metrics.heightReads += area;
					this.metrics.exactColumns += area;
				}
				this.metrics.rawLandColumns += tile.land;
				this.metrics.unresolvedAnchorColumns += tile.missingColumns;
				int firstX = aligned(tile.x0), firstZ = aligned(tile.z0);
				for (int bits = tile.missingMask; bits != 0; bits &= bits - 1) {
					int bit = Integer.numberOfTrailingZeros(bits);
					int x = firstX + bit % 4 * FINE, z = firstZ + bit / 4 * FINE;
					int at = this.anchor(x, z);
					if (this.labels[at] != 0) continue;
					try {
						this.metrics.resolvedAnchors++;
						this.labels[at] = alignedLabel(x, z);
					} catch (FineDiscoveryLimitException | LandmassLimitException incomplete) {
						throw uncertain(x, z, incomplete.getMessage());
					}
				}
			}
		}

		private void countProof(Kind proof, int area, int rows) {
			this.metrics.directSegments += rows;
			switch (proof) {
				case SEA -> { this.metrics.seaTiles++; this.metrics.seaColumns += area; }
				case OWNED -> { this.metrics.dryOwnedTiles++; this.metrics.dryOwnedColumns += area; }
				case FOREIGN -> { this.metrics.dryForeignTiles++; this.metrics.dryForeignColumns += area; }
				default -> throw new AssertionError(proof);
			}
		}

		private void boundedOwners() {
			// A cached raw refusal takes precedence over a bounded fringe search. Conservatively send
			// that search back to the scope whenever its shared refusal index contains any patch.
			if (!noRefusals()) return;
			int[] pending = new int[this.taskLimit - this.firstTask];
			int count = 0;
			for (int i = this.firstTask; i < this.taskLimit; i++) if (this.tiles[i].fringe != 0) pending[count++] = i;
			CensusBandPlan.dispatch(rows, control, this.searches.length, count, (slot, i) -> {
				checkBand();
				var search = this.searches[slot];
				if (search == null) this.searches[slot] = search = new NativeCensusTile.Attachment();
				Tile tile = this.tiles[pending[i]];
				if (this.attach(tile, search, NativeCensusTile.FIRST_REACH)) this.attach(tile, search, NativeCensusTile.REACH);
			});
			this.metrics.boundedTiles += count;
		}

		/** True while a column has no nearest donor that this reach certifies. */
		private boolean attach(Tile tile, NativeCensusTile.Attachment search, int reach) {
			tile.visited += search.build(this.band, tile.x0, tile.z0, tile.x1, tile.z1, reach, this);
			boolean open = false;
			for (int z = tile.z0; z < tile.z1; z++) {
				int at = this.index(tile.x0, z);
				for (int x = tile.x0; x < tile.x1; x++, at++) {
					if (this.kinds[at] != RAW_LAND) continue;
					byte result = search.result(x, z);
					if (result == OWNED || result == FOREIGN) {
						this.kinds[at] = result == OWNED ? RAW_BOUNDED_OWNED : RAW_BOUNDED_FOREIGN;
						tile.boundedHits++;
					} else {
						open |= result == 0;
					}
				}
			}
			return open;
		}

		/** The workers settle what complete labels can answer; the coordinator's row-order pass finds the rest still RAW_LAND. */
		private void settleFringe() {
			if (ownerTerrain == null) return;
			if (this.fringeSearches == null) {
				int slots = Math.min(this.searches.length, (int) Math.min(SEARCH_LANES, this.spareBytes / CensusFringeSearch.BYTES));
				if (slots == 0 || !this.takeSpare(slots * CensusFringeSearch.BYTES)) return;
				this.fringeSearches = new CensusFringeSearch[slots];
				Arrays.setAll(this.fringeSearches, i -> new CensusFringeSearch(descriptor, ownerScope, this.primary, ownerTerrain));
			}
			int[] pending = new int[this.taskLimit - this.firstTask];
			int count = 0;
			for (int i = this.firstTask; i < this.taskLimit; i++) if (this.tiles[i].fringe != this.tiles[i].boundedHits) pending[count++] = i;
			var completed = new IdentityHashMap<GeodesicLandRegion, GeodesicOwnership>();
			for (var labels : ownerScope.cache().ownerships()) completed.put(labels.region(), labels);
			for (var search : this.fringeSearches) search.begin(this.band, this, completed);
			CensusBandPlan.dispatch(rows, control, this.fringeSearches.length, count, (slot, i) -> {
				var search = this.fringeSearches[slot];
				Tile tile = this.tiles[pending[i]];
				for (int z = tile.z0; z < tile.z1; z++) {
					checkBand();
					int at = this.index(tile.x0, z);
					for (int x = tile.x0; x < tile.x1; x++, at++) {
						if (this.kinds[at] != RAW_LAND) continue;
						byte owner = search.settle(x, z);
						if (owner == CensusFringeSearch.UNSETTLED) continue;
						this.kinds[at] = owner == CensusFringeSearch.LOCAL ? RAW_OWNED : RAW_FOREIGN;
						tile.settled++;
					}
				}
			});
			for (var search : this.fringeSearches) search.collect(this.metrics);
		}

		private void fullOwners() {
			boolean keepHits = noRefusals();
			boolean pending = false;
			for (int t = this.firstTask; t < this.taskLimit; t++) {
				Tile tile = this.tiles[t];
				this.metrics.fringeColumns += tile.fringe;
				this.metrics.boundedVisited += tile.visited;
				if (!keepHits) tile.boundedHits = 0;
				this.metrics.boundedHits += tile.boundedHits;
				pending |= tile.fringe != tile.boundedHits;
			}
			if (!pending) return;
			if (keepHits) this.settleFringe();
			for (int z = this.fromZ; z < this.toZ; z++) {
				control.check();
				int firstTile = this.plan.first(z);
				for (int i = firstTile; i < firstTile + this.across; i++) {
					Tile tile = this.tiles[i];
					if (tile.fringe == tile.boundedHits + tile.settled) continue;
					int at = this.index(tile.x0, z);
					for (int x = tile.x0; x < tile.x1; x++, at++) {
						byte raw = this.kinds[at];
						if (raw != RAW_LAND && (keepHits || raw != RAW_BOUNDED_OWNED && raw != RAW_BOUNDED_FOREIGN)) continue;
						try {
							this.kinds[at] = fringe(x, z, this.metrics).raw();
						} catch (FineDiscoveryLimitException | LandmassLimitException incomplete) {
							throw uncertain(x, z, incomplete.getMessage());
						}
					}
				}
			}
		}

		@Override public boolean land(int x, int z) {
			int col = x - this.bounds.x0(), row = z - this.band.z0();
			Kind proof = this.tiles[this.plan.first(z) + col / CENSUS_TILE].proof;
			if (proof != null) return proof != Kind.SEA;
			return (this.landMasks[row * this.across + col / CENSUS_TILE] & (1 << (col % CENSUS_TILE))) != 0;
		}

		@Override public byte donor(int x, int z) {
			byte label = this.labels[this.anchor(x, z)];
			// An unresolved neighbouring donor participates in distance and signed
			// tie order. A win by that donor requires the canonical projector.
			if (label == 0 && (z < this.fromZ || z >= this.toZ)) return NativeCensusTile.UNRESOLVED;
			return label == OWNED || label == FOREIGN ? label : 0;
		}

		void encodeRow(int z, NativeAdaptiveCoverage.RowRuns row) {
			int firstTile = this.plan.first(z);
			for (int i = firstTile; i < firstTile + this.across; i++) {
				if ((i & 127) == 0) checkBand();
				Tile tile = this.tiles[i];
				if (tile.proof != null) {
					row.add(tile.x1 - this.bounds.x0(), tile.proof);
					continue;
				}
				for (int x = tile.x0; x < tile.x1;) {
					int end = tile.partProofs == 0 ? tile.x1 : tile.endX(x);
					Kind proof = tile.partProof(tile.part(x, z));
					if (proof != null) {
						row.add(end - this.bounds.x0(), proof);
					} else {
						int at = this.index(x, z);
						byte previous = this.kinds[at++];
						for (int col = x + 1; col < end; col++) {
							byte current = this.kinds[at++];
							if (current != previous) {
								encodeRun(row, col - this.bounds.x0(), previous);
								previous = current;
							}
						}
						encodeRun(row, end - this.bounds.x0(), previous);
					}
					x = end;
				}
			}
		}

		void ownedRun(int x0, int x1) {
			if (this.pages != null || !remember) return;
			int from = Math.floorDiv(x0, FRAME_SIDE) - this.firstFrame;
			int to = Math.floorDiv(x1 - 1, FRAME_SIDE) - this.firstFrame;
			Arrays.fill(this.ownedFrames, from, to + 1, true);
		}

		void rememberBand() {
			if (this.pages != null || !remember) return;
			int fromZ = this.fromZ, toZ = this.toZ;
			int frameZ = Math.floorDiv(fromZ, FRAME_SIDE) * FRAME_SIDE;
			if (fromZ != Math.max(this.bounds.z0(), frameZ) || (long) toZ != Math.min((long) this.bounds.z1(), (long) frameZ + FRAME_SIDE)) return;
			if (frameDirty) frames.rewrite(frameX, NativeAdaptiveTerrain.this.frameZ, FRAME_SIDE, FRAME_COLUMNS, frame);
			releaseNeighbors();
			frameDirty = frameLoaded = frameRecalled = false;
			for (int frameCol = 0; frameCol < this.ownedFrames.length; frameCol++) {
				if (!this.ownedFrames[frameCol]) continue;
				control.check();
				int fx = (this.firstFrame + frameCol) * FRAME_SIDE;
				int left = Math.max(this.bounds.x0(), fx);
				int right = (int) Math.min((long) this.bounds.x1(), (long) fx + FRAME_SIDE);
				Arrays.fill(frame, Float.NaN);
				for (int z = fromZ; z < toZ; z++) {
					for (int x = left; x < right;) {
						Tile tile = this.tile(x, z);
						int end = Math.min(tile.x1, right);
						if (tile.proof == null) {
							int out = (z - frameZ) * FRAME_SIDE + x - fx;
							int in = this.index(x, z);
							for (int n = end - x; n > 0; n--) frame[out++] = (float) base(this.heights[in++]);
						}
						x = end;
					}
				}
				if (!frames.remember(fx, frameZ, FRAME_SIDE, FRAME_COLUMNS, frame)) {
					remember = false;
					break;
				}
			}
		}

		Kind kindAt(int x, int z) {
			Tile tile = this.tile(x, z);
			Kind kind = tile.proof != null ? tile.proof : resolved(this.kinds[this.index(x, z)]);
			if (kind == Kind.OWNED && this.pages == null && remember) this.ownedFrames[Math.floorDiv(x, FRAME_SIDE) - this.firstFrame] = true;
			return kind;
		}

		boolean unattachedAt(int x, int z) {
			return this.tile(x, z).proof == null && this.kinds[this.index(x, z)] == RAW_UNATTACHED;
		}

		void guard(int x, int z) {
			if (this.unattachedAt(x, z)) throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "unattached hillslope cannot be an outlet at " + x + ", " + z);
			this.kinds[this.index(x, z)] = RAW_GUARD;
		}

		float sampledHeight(int x, int z) {
			return this.heights == null || this.tile(x, z).proof != null ? Float.NaN : this.heights[this.index(x, z)];
		}

		double baseAt(int x, int z) {
			if (this.pages != null && this.lanes == null) {
				return base(this.pages.raw(x, z, true, (bx, bz) -> readHeight(cell, bx, bz)));
			}
			if (this.lanes != null) {
				float value = this.sampledHeight(x, z);
				if (!Float.isNaN(value)) return base(value);
				value = this.lanes[0].point(x, z, this.pins == null ? Float.NaN : this.pins.at(x, z), this.metrics);
				if (this.heights != null && this.tile(x, z).proof == null) this.heights[this.index(x, z)] = value;
				return base(value);
			}
			Tile tile = this.tile(x, z);
			if (tile.proof == null) {
				int at = this.index(x, z);
				if (!Float.isNaN(this.heights[at])) return base(this.heights[at]);
				this.metrics.heightReads++;
				this.metrics.fixedPinHeightReads++;
				return base(this.heights[at] = readHeight(cell, x, z));
			}
			this.metrics.heightReads++;
			this.metrics.fixedPinHeightReads++;
			return base(readHeight(cell, x, z));
		}

		private Tile tile(int x, int z) {
			return this.tiles[this.plan.first(z) + (x - this.bounds.x0()) / CENSUS_TILE];
		}

		private int index(int x, int z) { return (z - this.band.z0()) * this.width + (x - this.bounds.x0()); }
		private int anchor(int x, int z) { return (z - this.fineZ) / FINE * this.stride + (x - this.originX) / FINE; }
	}

	private static void encodeRun(NativeAdaptiveCoverage.RowRuns row, int endOffset, byte raw) {
		if (raw == RAW_UNATTACHED) row.addUnattached(endOffset);
		else row.add(endOffset, resolved(raw));
	}

	private static Kind resolved(byte raw) {
		return switch (raw) {
			case RAW_SEA -> Kind.SEA;
			case RAW_OWNED, RAW_BOUNDED_OWNED, RAW_UNATTACHED -> Kind.OWNED;
			case RAW_FOREIGN, RAW_BOUNDED_FOREIGN -> Kind.FOREIGN;
			case RAW_GUARD -> Kind.GUARD;
			default -> throw new IllegalStateException("Unresolved native census column");
		};
	}

	// A leaf may check for cancellation, but it must finish its current band before acknowledging a pause.
	private void checkBand() {
		if (this.control instanceof LiveSolveControl live) live.checkpoint(false);
	}

	private static Refusal uncertain(int x, int z, String detail) {
		return new Refusal(Reason.UNCERTIFIED_COVERAGE, "native ownership at " + x + ", " + z + " is incomplete: " + detail);
	}
}
