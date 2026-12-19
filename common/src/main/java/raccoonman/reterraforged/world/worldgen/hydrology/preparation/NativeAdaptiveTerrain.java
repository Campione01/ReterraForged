package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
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

	@Nullable FarWitness farWitness(int x, int z) {
		this.control.check();
		this.readHeight(this.cell, x, z);
		return this.classify(this.rawKind(this.cell), x, z).farWitness();
	}

	Census census(Bounds bounds) {
		return this.census(bounds, null, null);
	}

	Census census(Bounds bounds, @Nullable PreparationLattice grid, @Nullable float[] elevations) {
		this.wideFrame = bounds.area() > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT;
		if (bandRows(bounds) == FRAME_SIDE) {
			// One reservation and attempt file cover the row bands and any later epoch rereads.
			long across = 1L + Math.floorDiv(bounds.x1() - 1, FRAME_SIDE) - Math.floorDiv(bounds.x0(), FRAME_SIDE);
			long down = 1L + Math.floorDiv(bounds.z1() - 1, FRAME_SIDE) - Math.floorDiv(bounds.z0(), FRAME_SIDE);
			// Wide frames need more room for immutable arcs. Share the existing disk quota
			// between the two leases rather than leaving only 1 GiB for the graph.
			long limit = this.wideFrame ? TerrainScratch.ROOT_BYTES / 2 : TerrainScratch.ISLAND_BYTES;
			long bytes = Math.min(limit, across * down * FRAME_BYTES);
			this.remember = this.frames.reservePrefill(bytes) && this.frames.admitBatch(bytes);
		}
		return new Census(bounds, grid, elevations);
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

	private Cell newCell() {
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
		final int x0, z0, x1, z1;
		Kind proof;
		int partProofs, oceanQueries, dryQueries;
		int land, missingMask, missingColumns, fringe, boundedHits, visited;

		Tile(int x0, int z0, int x1, int z1) {
			this.x0 = x0;
			this.z0 = z0;
			this.x1 = x1;
			this.z1 = z1;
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
		private Tile[] tiles;

		private final PreparationLattice grid;
		private final float[] elevations;
		private CensusProofLane[] lanes;

		private Census(Bounds bounds, PreparationLattice grid, float[] elevations) {
			this.grid = grid;
			this.elevations = elevations;
			this.bounds = bounds;
			this.width = bounds.x1() - bounds.x0();
			this.across = Math.ceilDiv(this.width, CENSUS_TILE);
			this.originX = aligned(bounds.x0());
			this.stride = 1 + (aligned(bounds.x1() - 1) - this.originX) / FINE;
			this.primary = ownerScope.ownershipForDescriptor(descriptor);
			int size = censusColumns(bounds), depth = size / this.width;
			this.heights = new float[size];
			this.kinds = new byte[size];
			this.landMasks = new int[depth * this.across];
			this.labels = new byte[this.stride * (2 + Math.ceilDiv(depth, FINE))];
			this.owners = new HydrologyDomainDescriptor[this.labels.length];
			this.searches = new NativeCensusTile.Attachment[Math.min(SEARCH_LANES, rows.threads())];
			this.firstFrame = Math.floorDiv(bounds.x0(), FRAME_SIDE);
			this.ownedFrames = new boolean[1 + Math.floorDiv(bounds.x1() - 1, FRAME_SIDE) - this.firstFrame];
		}

		void sampleBand(int fromZ, int toZ) { this.sampleBand(fromZ, toZ, false); }

		void sampleBand(int fromZ, int toZ, boolean sampledPins) {
			this.sampleBand(fromZ, toZ, sampledPins, (x0, z0, x1, z1) -> InlandTerrainBounds.provesDryLand(heightmap, x0, z0, x1, z1));
		}

		void sampleBand(int fromZ, int toZ, boolean sampledPins, NativeCensusTile.DryBox dry) {
			this.fromZ = fromZ;
			this.toZ = toZ;
			this.band = new Bounds(this.bounds.x0(), fromZ, this.bounds.x1(), toZ);
			this.fineZ = aligned(fromZ);
			this.tiles = new Tile[this.across * Math.ceilDiv(toZ - fromZ, CENSUS_TILE)];
			Arrays.fill(this.ownedFrames, false);
			int fineRows = 1 + (aligned(toZ - 1) - this.fineZ) / FINE;
			this.metrics.measure(Phase.ANCHORS, () -> rows.forRows(fineRows, (first, last) -> {
				for (int j = first; j < last; j++) {
					for (int i = 0; i < this.stride; i++) {
						int at = j * this.stride + i;
						var owner = this.primary.ownerAtFine(this.originX / FINE + i, this.fineZ / FINE + j);
						this.owners[at] = owner;
						this.labels[at] = owner == null ? 0 : !owner.id().equals(descriptor.id()) ? FOREIGN
							: owner.contentHash() == descriptor.contentHash() ? OWNED : 0;
					}
				}
			}));
			this.metrics.anchorLookups += (long) fineRows * this.stride;
			var ocean = sampledPins ? InlandTerrainBounds.oceanFor(heightmap) : null;
			boolean prove = sampledPins && mode != CensusMode.OFF;
			this.metrics.measure(Phase.TERRAIN, () -> {
				if (prove) {
					this.proofTerrain(ocean, dry);
				} else {
					rows.forTasks(this.tiles.length, task -> this.sampleTile(task, sampledPins, null, ocean, dry));
				}
			});
			this.metrics.measure(Phase.DIRECT_OWNERS, () -> rows.forTasks(this.tiles.length, task -> this.applyKnown(this.tiles[task], true)));
			this.metrics.measure(Phase.RESOLVE_ANCHORS, () -> this.resolveAnchors(prove));
			this.metrics.measure(Phase.DIRECT_OWNERS, () -> rows.forTasks(this.tiles.length, task -> {
				Tile tile = this.tiles[task];
				if (tile.missingMask != 0) this.applyKnown(tile, false);
			}));
			this.metrics.measure(Phase.BOUNDED_OWNERS, this::boundedOwners);
			this.metrics.measure(Phase.FULL_OWNERS, this::fullOwners);
		}

		private void proofTerrain(Heightmap.OceanCoverage ocean, NativeCensusTile.DryBox dry) {
			if (this.lanes == null) {
				int count = Math.min(rows.threads(), this.across * Math.ceilDiv(this.heights.length / this.width, CENSUS_TILE));
				this.lanes = new CensusProofLane[count];
				for (int i = 0; i < count; i++) this.lanes[i] = new CensusProofLane(heightmap, mode, this.grid, this.elevations);
			}
			// A live promotion can admit more workers than the initial workspace covers.
			// As in boundedOwners, each numbered task owns its slot until the batch drains.
			// Short batches also let a reduced allowance take effect between dispatches.
			int slots = this.lanes.length;
			for (int first = 0; first < this.tiles.length;) {
				int base = first, count = Math.min(slots * 8, this.tiles.length - first);
				rows.forTasks(Math.min(slots, count), slot -> {
					for (int offset = slot; offset < count; offset += slots) {
						this.sampleTile(base + offset, true, this.lanes[slot], ocean, dry);
					}
				});
				first += count;
			}
			for (var lane : this.lanes) lane.collect(this.metrics);
		}

		private void sampleTile(int task, boolean sampledPins, @Nullable CensusProofLane lane,
				Heightmap.OceanCoverage ocean, NativeCensusTile.DryBox dry) {
			checkBand();
			int i = task % this.across, j = task / this.across;
			int x0 = this.bounds.x0() + i * CENSUS_TILE, z0 = this.fromZ + j * CENSUS_TILE;
			Tile tile = new Tile(x0, z0, x0 + Math.min(CENSUS_TILE, this.bounds.x1() - x0),
				z0 + Math.min(CENSUS_TILE, this.toZ - z0));
			this.tiles[task] = tile;
			if (sampledPins) {
				tile.proof = this.proof(tile, x0, z0, tile.x1, tile.z1, ocean, dry);
				if (tile.proof != null) return;
			}
			for (int z = z0; z < tile.z1; z++) this.landMasks[(z - this.fromZ) * this.across + i] = 0;
			if (lane != null) {
				this.proveTile(tile, i, ocean, dry, lane);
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
							System.arraycopy(lane.heights, start, this.heights, at, endX - x);
							System.arraycopy(lane.raw, start, this.kinds, at, endX - x);
							// A positive height alone grants no owner. Only path-eligible
							// LAND enters the immutable masks for native anchor resolution.
							for (int i = x; i < endX; i++) {
								if (lane.raw[start + i - x] == RAW_LAND) mask |= 1 << (i - tile.x0);
							}
							this.landMasks[(row - this.fromZ) * this.across + col] |= mask;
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
						this.heights[at] = readHeight(scratch, x, z);
						byte raw = this.kinds[at] = rawKind(scratch);
						if (raw == RAW_LAND) mask |= 1 << (x - tile.x0);
					}
					tile.land += Integer.bitCount(mask);
				} else {
					Arrays.fill(this.kinds, at, at + (x1 - x0), proof == Kind.SEA ? RAW_SEA : proof == Kind.OWNED ? RAW_OWNED : RAW_FOREIGN);
					Arrays.fill(this.heights, at, at + (x1 - x0), Float.NaN);
				}
				this.landMasks[(z - this.fromZ) * this.across + col] |= mask;
			}
		}

		private void applyKnown(Tile tile, boolean collect) {
			if (tile.land == 0) return;
			// A second pass revisits all unresolved columns, including earlier path misses.
			tile.fringe = 0;
			int firstX = aligned(tile.x0), firstZ = aligned(tile.z0);
			for (int z = tile.z0; z < tile.z1; z++) {
				int at = this.index(tile.x0, z), sz = aligned(z);
				int anchorRow = (sz - this.fineZ) / FINE * this.stride;
				for (int x = tile.x0; x < tile.x1; x++, at++) {
					if (this.kinds[at] != RAW_LAND) continue;
					int sx = aligned(x);
					byte label = this.labels[anchorRow + (sx - this.originX) / FINE];
					if (label == 0) {
						if (!collect) throw new IllegalStateException("Unresolved aligned census label");
						tile.missingMask |= 1 << (((sz - firstZ) / FINE) * 4 + (sx - firstX) / FINE);
						tile.missingColumns++;
					} else if (label == NOT_LAND || !this.witnessed(x, z, sx, sz)) {
						if (sx == x && sz == z) throw uncertain(x, z, "terrain and owner scope disagree on LAND");
						tile.fringe++;
					} else {
						this.kinds[at] = label == OWNED ? RAW_OWNED : RAW_FOREIGN;
					}
				}
			}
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
			for (Tile tile : this.tiles) {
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

		private boolean noRefusals() {
			// A cached raw refusal takes precedence over a bounded fringe search. Conservatively send
			// that search back to the scope whenever its shared refusal index contains any patch.
			return ownerScope.cache().refused().retainedBytes() == EMPTY_REFUSAL_BYTES;
		}

		private void boundedOwners() {
			if (!this.noRefusals()) return;
			int[] pending = new int[this.tiles.length];
			int count = 0;
			for (int i = 0; i < this.tiles.length; i++) if (this.tiles[i].fringe != 0) pending[count++] = i;
			int lanes = this.searches.length;
			for (int first = 0; first < count;) {
				int base = first, n = Math.min(lanes * 8, count - first);
				rows.forTasks(Math.min(lanes, n), lane -> {
					var search = this.searches[lane];
					if (search == null) this.searches[lane] = search = new NativeCensusTile.Attachment();
					for (int i = lane; i < n; i += lanes) {
						checkBand();
						Tile tile = this.tiles[pending[base + i]];
						tile.visited = search.build(this.band, tile.x0, tile.z0, tile.x1, tile.z1, this);
						for (int z = tile.z0; z < tile.z1; z++) {
							int at = this.index(tile.x0, z);
							for (int x = tile.x0; x < tile.x1; x++, at++) {
								if (this.kinds[at] != RAW_LAND) continue;
								byte result = search.result(x, z);
								if (result == 0) continue;
								this.kinds[at] = result == OWNED ? RAW_BOUNDED_OWNED : RAW_BOUNDED_FOREIGN;
								tile.boundedHits++;
							}
						}
					}
				});
				first += n;
			}
			this.metrics.boundedTiles += count;
		}

		private void fullOwners() {
			boolean keepHits = this.noRefusals();
			boolean pending = false;
			for (Tile tile : this.tiles) {
				this.metrics.fringeColumns += tile.fringe;
				this.metrics.boundedVisited += tile.visited;
				if (!keepHits) tile.boundedHits = 0;
				this.metrics.boundedHits += tile.boundedHits;
				pending |= tile.fringe != tile.boundedHits;
			}
			if (!pending) return;
			for (int z = this.fromZ; z < this.toZ; z++) {
				control.check();
				int firstTile = (z - this.fromZ) / CENSUS_TILE * this.across;
				for (int i = firstTile; i < firstTile + this.across; i++) {
					Tile tile = this.tiles[i];
					if (tile.fringe == tile.boundedHits) continue;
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
			int col = x - this.bounds.x0(), row = z - this.fromZ;
			Kind proof = this.tiles[row / CENSUS_TILE * this.across + col / CENSUS_TILE].proof;
			if (proof != null) return proof != Kind.SEA;
			return (this.landMasks[row * this.across + col / CENSUS_TILE] & (1 << (col % CENSUS_TILE))) != 0;
		}

		@Override public byte donor(int x, int z) {
			byte label = this.labels[this.anchor(x, z)];
			return label == OWNED || label == FOREIGN ? label : 0;
		}

		void encodeRow(int z, NativeAdaptiveCoverage.RowRuns row) {
			int firstTile = (z - this.fromZ) / CENSUS_TILE * this.across;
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
			if (!remember) return;
			int from = Math.floorDiv(x0, FRAME_SIDE) - this.firstFrame;
			int to = Math.floorDiv(x1 - 1, FRAME_SIDE) - this.firstFrame;
			Arrays.fill(this.ownedFrames, from, to + 1, true);
		}

		void rememberBand() {
			if (!remember) return;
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
			if (kind == Kind.OWNED && remember) this.ownedFrames[Math.floorDiv(x, FRAME_SIDE) - this.firstFrame] = true;
			return kind;
		}

		boolean unattachedAt(int x, int z) {
			return this.tile(x, z).proof == null && this.kinds[this.index(x, z)] == RAW_UNATTACHED;
		}

		void guard(int x, int z) {
			if (this.unattachedAt(x, z)) throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "unattached hillslope cannot be an outlet at " + x + ", " + z);
			this.kinds[this.index(x, z)] = RAW_GUARD;
		}

		double baseAt(int x, int z) {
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
			return this.tiles[(z - this.fromZ) / CENSUS_TILE * this.across + (x - this.bounds.x0()) / CENSUS_TILE];
		}

		private int index(int x, int z) { return (z - this.fromZ) * this.width + (x - this.bounds.x0()); }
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
