package raccoonman.reterraforged.server.hydrology;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Bounds;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Landmass;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Point;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Reason;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.State;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore.ScreenPage;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.ScreenEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.ScreenEntryState;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CanonicalLandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.ExplorationStatus;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;

/** One active store's view. The view worker owns it, except for passive lookups of a known owned point. */
public final class HydrologyViewIndex implements AutoCloseable {
	private static final int ENTRY_BATCH = 16;
	private static final long ENTRY_SLICE_NANOS = 8_000_000L;
	private static final int MASK_READS_PER_SLICE = 2;
	private static final long MAX_SAVED_MASK_BYTES = 32L << 20;
	private static final int MAX_TILE_CANDIDATES = HydrologyLimits.MAX_RIVER_SEGMENTS;
	private static final int MAX_LEVEL = Integer.SIZE - Integer.numberOfLeadingZeros(2 * HydrologyLimits.WORLD_LIMIT / HydrologyLimits.TILE_BLOCKS + 1);

	public record Page(List<Landmass> entries, @Nullable String nextAfter, boolean complete) {
		public Page { entries = List.copyOf(entries); }
	}

	/** Refused leaves out the islets, which are counted on their own. Unavailable counts the rows unavailable for now. */
	public record Counts(int known, int ready, int refused, int damaged, int islets, int unavailable) {
	}

	private final LandmassStore store;
	private final LazyFluvialOverlay overlay;
	private final HydrologyMapView map;
	private final ColdRiverDetails coldRivers;
	private final long savedMaskLimit;
	private final LinkedHashMap<String, CachedMask> savedMasks = new LinkedHashMap<>(16, 0.75f, true);
	private final TreeMap<String, Row> rows = new TreeMap<>();
	private final Map<Bucket, LinkedHashSet<Row>> spatial = new HashMap<>();
	private final Map<String, Point> ownedPoints = new ConcurrentHashMap<>();
	private Set<String> liveIds = Set.of();
	private @Nullable LandmassStore.ScreenScan historical;
	private long screenRevision = -1;
	private long savedMaskBytes;
	private int maskReadsRemaining = MASK_READS_PER_SLICE;
	private int seededOffset;
	private int ready, refused, damaged, islets, unavailable;
	private boolean historicalComplete, liveComplete;
	private volatile boolean closed;

	public HydrologyViewIndex(LandmassStore store, LazyFluvialOverlay overlay) {
		this(store, overlay, MAX_SAVED_MASK_BYTES);
	}

	HydrologyViewIndex(LandmassStore store, LazyFluvialOverlay overlay, long savedMaskLimit) {
		this.store = Objects.requireNonNull(store);
		this.overlay = Objects.requireNonNull(overlay);
		this.map = new HydrologyMapView(terrain(overlay.screenSource()), System::nanoTime);
		this.savedMaskLimit = savedMaskLimit;
		this.coldRivers = new ColdRiverDetails(store::readScreenVectors, this::residentVectors);
	}

	private static HydrologyMapView.Terrain terrain(LandmassSource source) {
		if (!(source instanceof CanonicalLandmassSource canonical)) return HydrologyMapView.Terrain.UNAVAILABLE;
		var geometry = canonical.screenGeometry();
		return new HydrologyMapView.Terrain() {
			@Override public int peek(int x, int z) { return canonical.bitmap().peek(x, z); }
			@Override public int sample(int x, int z) { return canonical.screenLand(x, z) ? 1 : 0; }
			@Override public boolean hasProjections() { return geometry != null; }
			@Override public @Nullable ScreenPage projection(int x, int z) {
				return geometry == null ? null : geometry.page(x, z);
			}
		};
	}

	public void advance() {
		if (this.closed) return;
		this.maskReadsRemaining = MASK_READS_PER_SLICE;
		if (this.screenRevision < 0) this.screenRevision = this.store.screenRevision();
		this.advanceChanges();
		this.advanceHistory();
		this.advanceLive(this.overlay.landmasses());
	}

	private void advanceChanges() {
		var changes = this.store.screenChanges(this.screenRevision, ENTRY_BATCH);
		if (changes.rescan()) {
			this.closeHistory();
			this.seededOffset = 0;
			this.historicalComplete = false;
		}
		try {
			for (String id : changes.ids()) {
				ScreenEntry entry = this.store.screenEntry(id);
				if (entry != null) this.accept(entry);
			}
			this.screenRevision = changes.revision();
		} catch (LandmassStore.MemoryRefusedException deferred) {
			// Retry the batch when a later view slice can read the metadata.
		}
	}

	void advanceLive(List<LazyFluvialOverlay.Landmass> live) {
		Set<String> present = new HashSet<>();
		for (LazyFluvialOverlay.Landmass landmass : live) {
			present.add(landmass.id());
			this.refreshLive(this.rows.computeIfAbsent(landmass.id(), Row::new), landmass);
		}
		for (String id : this.liveIds) {
			if (present.contains(id)) continue;
			Row row = this.rows.get(id);
			State before = row.statusState();
			row.liveStatus = null;
			row.liveMask = null;
			row.liveRiverBounds = null;
			row.liveFormHash = null;
			this.reindex(row, before);
			if (row.saved == null) this.rows.remove(id);
		}
		this.liveIds = present;
		this.liveComplete = true;
	}

	private void advanceHistory() {
		if (this.historicalComplete) return;
		List<LandmassEntry> seeded = this.store.seeded();
		long start = System.nanoTime();
		try {
			for (int i = 0; i < ENTRY_BATCH && (i == 0 || System.nanoTime() - start < ENTRY_SLICE_NANOS); i++) {
				if (this.seededOffset < seeded.size()) {
					LandmassEntry entry = seeded.get(this.seededOffset++);
					this.accept(new ScreenEntry(entry.domainId(), entry, ScreenEntryState.CURRENT));
					continue;
				}
				if (this.historical == null) this.historical = this.store.screenScan();
				if (!this.historical.step(this::accept)) {
					this.closeHistory();
					this.historicalComplete = true;
					break;
				}
			}
		} catch (LandmassStore.MemoryRefusedException deferred) {
			// The cursor keeps its place. The view stays partial while gameplay uses the available heap.
		} catch (IOException unavailable) {
			this.closeHistory();
		}
	}

	private void closeHistory() {
		var scan = this.historical;
		this.historical = null;
		if (scan != null) {
			try { scan.close(); }
			catch (IOException ignored) { /* The next view slice may reopen the cursor. */ }
		}
	}

	public Page page(@Nullable String after, int limit) {
		boolean complete = this.historicalComplete && this.liveComplete;
		int count = Math.min(limit, HydrologyLimits.MAX_STATUS_ROWS);
		if (count <= 0) return new Page(List.of(), null, complete);
		var from = after == null ? this.rows : this.rows.tailMap(after, false);
		var iterator = from.values().iterator();
		List<Landmass> result = new ArrayList<>(count);
		while (result.size() < count && iterator.hasNext()) result.add(this.current(iterator.next()));
		return new Page(result, iterator.hasNext() ? result.getLast().id() : null, complete);
	}

	public Counts counts() {
		return new Counts(this.rows.size(), this.ready, this.refused, this.damaged, this.islets, this.unavailable);
	}

	public @Nullable Point ownedPoint(String id) {
		if (this.closed || !HydrologyLimits.isLandmassId(id)) return null;
		Point indexed = this.ownedPoints.get(id);
		if (indexed != null) return indexed;
		var live = this.overlay.screenKnownLandmass(id);
		Point livePoint = live == null ? null : provenAnchor(live.plan().identity());
		if (livePoint != null) return livePoint;
		try {
			ScreenEntry saved = this.store.screenEntry(id);
			return saved == null || saved.entry() == null ? null : provenAnchor(saved.entry().descriptor());
		} catch (LandmassStore.MemoryRefusedException deferred) {
			return null;
		}
	}

	public HydrologyMapTile tile(HydrologyMapTile.Key key, boolean sampleCold) {
		Candidates candidates = this.candidates(key);
		var ownership = new HydrologyMapView.Ownership(key, candidates.complete());
		for (Row row : candidates.rows()) {
			if (row.liveMask != null) {
				Mask mask = row.liveMask;
				if (!ownership.add(row.id, mask.bounds(), mask.spacing(), mask.points())) break;
			} else if (intersects(row.savedMaskBounds, key)) {
				CoarseLand mask = this.savedMask(row, sampleCold);
				if (mask == null) ownership.markPartial();
				else if (!ownership.add(row.id, row.savedMaskBounds, row.savedMaskSpacing, mask::contains)) break;
			}
		}
		return this.map.tile(key, sampleCold, ownership, this::state, this.ownedPoints::putIfAbsent);
	}

	private @Nullable CoarseLand savedMask(Row row, boolean sampleCold) {
		CachedMask cached = this.savedMasks.get(row.id);
		if (cached != null) return cached.mask();
		if (!sampleCold || this.maskReadsRemaining == 0) return null;
		this.maskReadsRemaining--;
		try {
			ScreenEntry found = this.store.screenEntry(row.id);
			LandmassEntry entry = found == null ? null : found.entry();
			if (entry == null || found.state() != row.savedState || !entry.hash().equals(row.savedHash)) return null;
			CoarseLand mask = entry.coarseLand();
			if (mask != null) this.cacheMask(row.id, mask);
			return mask;
		} catch (LandmassStore.MemoryRefusedException deferred) {
			return null;
		}
	}

	private void cacheMask(String id, CoarseLand mask) {
		// Charge enough for either its sparse coordinates or its dense bitmap, with room for the cache entry.
		long bitmapBytes = Math.min(1L << 19, ((long) mask.width() * mask.height() + 7) / Byte.SIZE);
		long bytes = 192 + Math.max(bitmapBytes, (long) mask.count() * Long.BYTES);
		if (bytes > this.savedMaskLimit) return;
		while (this.savedMaskBytes + bytes > this.savedMaskLimit) {
			this.savedMaskBytes -= this.savedMasks.pollFirstEntry().getValue().bytes();
		}
		this.savedMasks.put(id, new CachedMask(mask, bytes));
		this.savedMaskBytes += bytes;
	}

	private void discardMask(String id) {
		CachedMask old = this.savedMasks.remove(id);
		if (old != null) this.savedMaskBytes -= old.bytes();
	}

	public HydrologyMapTile.States states(HydrologyMapTile tile) {
		return new HydrologyMapTile.States(tile.key(), tile.geometryRevision(), tile.owners().stream().map(owner -> this.state(owner.id())).toList());
	}

	public HydrologyRiverTile rivers(HydrologyMapTile.Key key) {
		Candidates candidates = this.candidates(key);
		boolean fullCoverage = candidates.complete() && this.historicalComplete && this.liveComplete;
		List<ColdRiverDetails.Source> sources = new ArrayList<>();
		Set<String> residentIds = new HashSet<>();
		for (Row row : candidates.rows()) {
			if (this.current(row).state() != State.READY || !intersects(row.riverBounds(), key)) continue;
			String formHash = row.liveFormHash == null ? row.savedFormHash : row.liveFormHash;
			if (formHash == null) continue;
			ArtifactFingerprint entryHash = formHash.equals(row.savedFormHash) ? row.savedHash : null;
			sources.add(new ColdRiverDetails.Source(row.id, entryHash, formHash));
			if (row.liveFormHash != null) residentIds.add(row.id);
		}
		sources.sort(Comparator.comparing(ColdRiverDetails.Source::id));
		return this.coldRivers.tile(key, sources, fullCoverage, residentIds);
	}

	private @Nullable ChannelVectors residentVectors(String id, String formHash) {
		var live = this.overlay.screenKnownLandmass(id);
		var kept = live == null ? null : live.kept();
		if (kept == null || kept.island() == null || !formHash.equals(kept.storedFormHash())) return null;
		return kept.island().reader().vectors();
	}

	boolean hasWorkOrOutcome(String id) { return this.state(id) != State.UNCOMPUTED; }

	private State state(String id) {
		Row row = this.rows.get(id);
		return row == null ? State.UNCOMPUTED : this.current(row).mapState();
	}

	/** Visible rows report current flight progress even while the history scan is on another page. */
	private Landmass current(Row row) {
		if (this.liveIds.contains(row.id)) {
			var live = this.overlay.screenKnownLandmass(row.id);
			if (live != null) this.refreshLive(row, live);
		}
		return row.status();
	}

	private void accept(ScreenEntry found) {
		LandmassEntry entry = found.entry();
		ArtifactFingerprint hash = entry == null ? null : entry.hash();
		Row row = this.rows.computeIfAbsent(found.id(), Row::new);
		if (row.savedState == found.state() && Objects.equals(row.savedHash, hash)) return;
		State before = row.statusState();
		row.savedHash = hash;
		row.savedState = found.state();
		HydrologyDomainDescriptor identity = entry == null ? null : entry.descriptor();
		var positive = entry == null ? null : entry.coarseLand();
		Bounds bounds = identity == null ? null : bounds(identity);
		Point anchor = provenAnchor(identity);
		if (anchor != null) this.ownedPoints.putIfAbsent(found.id(), anchor);
		this.discardMask(row.id);
		row.savedMaskBounds = positive == null ? null : bounds;
		row.savedMaskSpacing = positive == null ? 0 : positive.spacing();
		if (row.savedMaskBounds != null) this.cacheMask(row.id, positive);
		State state = switch (found.state()) {
			case CURRENT -> entry.ready() ? State.READY : State.REFUSED;
			case STALE -> State.UNCOMPUTED;
			case DAMAGED -> State.DAMAGED;
			case UNAVAILABLE -> State.TEMPORARILY_UNAVAILABLE;
		};
		Reason reason = switch (state) {
			case UNCOMPUTED -> Reason.STALE_ENTRY;
			case DAMAGED -> Reason.DAMAGED_ENTRY;
			case TEMPORARILY_UNAVAILABLE -> Reason.NOT_AVAILABLE;
			case REFUSED -> refusal(entry.refusalKind());
			case READY -> entry.profile().isFast() ? Reason.QUICK_HYDROLOGY : Reason.NONE;
			default -> Reason.NONE;
		};
		row.savedRiverBounds = state == State.READY ? bounds(entry.lattice()) : null;
		row.savedFormHash = state == State.READY ? entry.storedForm().storedFormHash().value() : null;
		int budget = entry == null ? 0 : entry.nodeBudget();
		var quality = ExplorationStatus.quality(budget);
		var stage = state == State.READY ? HydrologySnapshot.Stage.READY : null;
		row.saved = new Landmass(found.id(), anchor, bounds, state, HydrologySnapshot.QueueState.NONE, null, stage, state == State.READY ? 1000 : -1, 0,
			quality == null ? null : HydrologySnapshot.Quality.valueOf(quality.name()), budget, -1, -1, -1, reason, HydrologySnapshot.Origin.COMMITTED_METADATA);
		this.reindex(row, before);
	}

	private void refreshLive(Row row, LazyFluvialOverlay.Landmass live) {
		State before = row.statusState();
		if (row.liveStatus == null) {
			var identity = live.plan().identity();
			Point anchor = provenAnchor(identity);
			if (anchor != null) this.ownedPoints.putIfAbsent(live.id(), anchor);
			Bounds bounds = identity == null ? null : bounds(identity);
			if (bounds != null) {
				var mask = live.coarseLand();
				row.liveMask = new Mask(bounds, mask.spacing(), mask::contains);
			}
		}
		row.liveStatus = this.overlay.screenStatus(live);
		var kept = live.kept();
		var island = kept == null ? null : kept.island();
		row.liveFormHash = island == null ? null : kept.storedFormHash();
		row.liveRiverBounds = island == null ? null : bounds(island.reader().vectors());
		this.reindex(row, before);
	}

	private void reindex(Row row, @Nullable State before) {
		State after = row.statusState();
		if (before != after) {
			this.count(before, -1);
			this.count(after, 1);
		}
		Bounds maskBounds = row.liveMask == null ? row.savedMaskBounds : row.liveMask.bounds();
		Bounds indexed = union(maskBounds, row.riverBounds());
		if (Objects.equals(indexed, row.indexedBounds)) return;
		for (Bucket bucket : row.buckets) {
			var group = this.spatial.get(bucket);
			group.remove(row);
			if (group.isEmpty()) this.spatial.remove(bucket);
		}
		row.indexedBounds = indexed;
		row.buckets = buckets(indexed);
		for (Bucket bucket : row.buckets) this.spatial.computeIfAbsent(bucket, unused -> new LinkedHashSet<>()).add(row);
	}

	private void count(@Nullable State state, int change) {
		if (state == State.READY) this.ready += change;
		else if (state == State.REFUSED) this.refused += change;
		else if (state == State.RTF_RIVERS) this.islets += change;
		else if (state == State.DAMAGED) this.damaged += change;
		else if (state == State.TEMPORARILY_UNAVAILABLE) this.unavailable += change;
	}

	private record Bucket(int x, int z, int level) {
	}

	private record Candidates(List<Row> rows, boolean complete) {
	}

	private Candidates candidates(HydrologyMapTile.Key key) {
		List<Row> found = new ArrayList<>();
		int visited = 0;
		for (int level = 0; level <= MAX_LEVEL; level++) {
			var group = this.spatial.get(new Bucket(key.x() >> level, key.z() >> level, level));
			if (group == null) continue;
			for (Row row : group) {
				if (visited++ == MAX_TILE_CANDIDATES) return new Candidates(found, false);
				if (intersects(row.indexedBounds, key)) found.add(row);
			}
		}
		return new Candidates(found, true);
	}

	private static List<Bucket> buckets(@Nullable Bounds box) {
		if (box == null) return List.of();
		int minX = Math.floorDiv(box.minX(), HydrologyLimits.TILE_BLOCKS), maxX = Math.floorDiv(box.maxX(), HydrologyLimits.TILE_BLOCKS);
		int minZ = Math.floorDiv(box.minZ(), HydrologyLimits.TILE_BLOCKS), maxZ = Math.floorDiv(box.maxZ(), HydrologyLimits.TILE_BLOCKS);
		int span = Math.max(maxX - minX, maxZ - minZ);
		int level = Integer.SIZE - Integer.numberOfLeadingZeros(span);
		List<Bucket> buckets = new ArrayList<>(4);
		for (int z = minZ >> level; z <= maxZ >> level; z++) {
			for (int x = minX >> level; x <= maxX >> level; x++) buckets.add(new Bucket(x, z, level));
		}
		return buckets;
	}

	private static boolean intersects(@Nullable Bounds bounds, HydrologyMapTile.Key key) {
		return bounds != null && bounds.minX() <= key.originX() + HydrologyLimits.TILE_BLOCKS && bounds.maxX() >= key.originX()
			&& bounds.minZ() <= key.originZ() + HydrologyLimits.TILE_BLOCKS && bounds.maxZ() >= key.originZ();
	}

	private static @Nullable Bounds union(@Nullable Bounds a, @Nullable Bounds b) {
		if (a == null) return b;
		if (b == null) return a;
		return new Bounds(Math.min(a.minX(), b.minX()), Math.min(a.minZ(), b.minZ()), Math.max(a.maxX(), b.maxX()), Math.max(a.maxZ(), b.maxZ()));
	}

	private static @Nullable Bounds bounds(HydrologyDomainDescriptor identity) {
		var bound = identity.landBounds();
		return bounds(bound.minX(), bound.minZ(), bound.maxX(), bound.maxZ());
	}

	private static @Nullable Bounds bounds(LandmassEntry.Lattice lattice) {
		int cell = ChannelVectors.INDEX_CELL;
		long spanX = (long) (lattice.width() - 1) * lattice.spacing(), spanZ = (long) (lattice.height() - 1) * lattice.spacing();
		return bounds(lattice.originX(), lattice.originZ(), lattice.originX() + (Math.ceilDiv(spanX, cell) + 1) * cell,
			lattice.originZ() + (Math.ceilDiv(spanZ, cell) + 1) * cell);
	}

	private static @Nullable Bounds bounds(ChannelVectors vectors) {
		if (vectors.cellsX == 0 || vectors.cellsZ == 0) return null;
		return bounds((long) Math.floor(vectors.indexOriginX), (long) Math.floor(vectors.indexOriginZ),
			(long) Math.ceil(vectors.indexOriginX + (double) vectors.cellsX * ChannelVectors.INDEX_CELL),
			(long) Math.ceil(vectors.indexOriginZ + (double) vectors.cellsZ * ChannelVectors.INDEX_CELL));
	}

	private static @Nullable Bounds bounds(long minX, long minZ, long maxX, long maxZ) {
		int border = HydrologyLimits.WORLD_LIMIT;
		minX = Math.max(minX, -border);
		minZ = Math.max(minZ, -border);
		maxX = Math.min(maxX, border);
		maxZ = Math.min(maxZ, border);
		return minX <= maxX && minZ <= maxZ ? new Bounds((int) minX, (int) minZ, (int) maxX, (int) maxZ) : null;
	}

	private static @Nullable Point provenAnchor(@Nullable HydrologyDomainDescriptor identity) {
		if (identity == null || identity.canonicalKind().isEmpty()) return null;
		int x = identity.canonicalAnchorX(), z = identity.canonicalAnchorZ(), spacing = identity.coarseSpacing();
		return HydrologyMapView.withinWorld(x, z) && x % spacing == 0 && z % spacing == 0 && identity.containsCoarseLand(x, z) ? new Point(x, z) : null;
	}

	private static Reason refusal(String kind) {
		return switch (kind) {
			case "ADAPTIVE_SUPPORT_UNCERTIFIED" -> Reason.ADAPTIVE_SUPPORT_UNCERTIFIED;
			case "NO_COASTAL_BASIN" -> Reason.NO_COASTAL_BASIN;
			case "FULL_MODE_TOO_LARGE" -> Reason.FULL_MODE_TOO_LARGE;
			case "TOO_LARGE_FOR_BUDGET" -> Reason.OVER_NODE_BUDGET;
			case "NOT_ENOUGH_MEMORY" -> Reason.NOT_ENOUGH_MEMORY;
			case "IO_ERROR" -> Reason.IO_ERROR;
			case "ISLAND_NOT_ENCLOSED", "OCEAN_GUARD_BAND_UNPROVED", "DOMAIN_UNRESOLVED" -> Reason.OPEN_DOMAIN;
			case null, default -> Reason.WORLD_REFUSAL;
		};
	}

	private record Mask(Bounds bounds, int spacing, HydrologyMapView.MaskPoints points) {
	}

	private record CachedMask(CoarseLand mask, long bytes) {
	}

	private static final class Row {
		private final String id;
		private @Nullable ScreenEntryState savedState;
		private @Nullable ArtifactFingerprint savedHash;
		private @Nullable String savedFormHash, liveFormHash;
		private @Nullable Landmass saved, liveStatus;
		private @Nullable Mask liveMask;
		private @Nullable Bounds savedMaskBounds;
		private int savedMaskSpacing;
		private @Nullable Bounds savedRiverBounds, liveRiverBounds, indexedBounds;
		private List<Bucket> buckets = List.of();

		private Row(String id) { this.id = id; }
		private @Nullable Bounds riverBounds() { return this.liveRiverBounds == null ? this.savedRiverBounds : this.liveRiverBounds; }
		// The state a row is counted under: an islet apart from the refusals.
		private @Nullable State statusState() {
			if (this.saved == null && this.liveStatus == null) return null;
			Landmass status = this.status();
			return status.mapState() == State.RTF_RIVERS ? State.RTF_RIVERS : status.state();
		}
		private Landmass status() {
			if (this.liveStatus == null || this.liveStatus.state() == State.UNCOMPUTED && this.saved != null) return Objects.requireNonNull(this.saved);
			return this.liveStatus;
		}
	}

	@Override
	public void close() {
		this.closed = true;
		this.coldRivers.close();
		this.closeHistory();
		this.rows.clear();
		this.ownedPoints.clear();
		this.spatial.clear();
		this.map.clear();
		this.savedMasks.clear();
		this.savedMaskBytes = 0;
		this.liveIds = Set.of();
		this.ready = 0;
		this.refused = 0;
		this.damaged = 0;
		this.islets = 0;
		this.unavailable = 0;
	}
}
