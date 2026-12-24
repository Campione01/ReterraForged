package raccoonman.reterraforged.server.hydrology;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import raccoonman.reterraforged.test.TestDeadlines;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Bounds;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.State;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CoarseLandObservations;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PreparedLandmass;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseLandBitmap;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseMask;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.Exploration;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LocalSeaRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class HydrologyMapContractTest {
	private static final long SEED = 4;
	private static final int BUDGET = FluvialQuality.BALANCED.nodeBudget();
	private static final IslandDomainFingerprint PRESET = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("map fixture preset").value());
	private static final HydrologyMapTile.Key ORIGIN = new HydrologyMapTile.Key(0, 0);

	@TempDir Path root;

	@ParameterizedTest
	@CsvSource({
		"ADAPTIVE_SUPPORT_UNCERTIFIED, ADAPTIVE_SUPPORT_UNCERTIFIED",
		"FULL_MODE_TOO_LARGE, FULL_MODE_TOO_LARGE",
		"TOO_LARGE_FOR_BUDGET, OVER_NODE_BUDGET"
	})
	void storedNetworkRefusalKeepsItsSpecificMapReason(String kind, HydrologySnapshot.Reason expected) throws Exception {
		var store = this.store();
		var island = descriptor(0, 0);
		store.commitRefusal(island.id().value(), BUDGET, mask(island),
			new PreparedLandmass.Refusal(kind, false, "fixture refusal"), island);
		var reopened = LandmassStore.open(this.root, storeIdentity(), ignored -> { });
		try (var overlay = idleOverlay(); var index = new HydrologyViewIndex(reopened, overlay)) {
			for (int i = 0; i < 8 && !index.page(null, 64).complete(); i++) index.advance();
			var stored = row(index, island);
			assertEquals(HydrologySnapshot.Origin.COMMITTED_METADATA, stored.origin());
			assertEquals(State.REFUSED, stored.state());
			assertEquals(expected, stored.reason());
			assertEquals(State.REFUSED, index.tile(ORIGIN, false).owners().getFirst().state());
		}
	}

	// An islet whose basins never reach the coast keeps RTF's rivers: its row stays a refusal with its own reason, its map
	// state is the neutral RTF rivers, and it counts apart from the real refusals.
	@Test
	void anIsletKeepsRtfRiversAndCountsApartFromTheRefusals() throws Exception {
		var store = this.store();
		var islet = descriptor(0, 0);
		var refused = descriptor(256, 0);
		store.commitRefusal(islet.id().value(), BUDGET, mask(islet), new PreparedLandmass.Refusal("NO_COASTAL_BASIN", false, "fixture islet"), islet);
		store.commitRefusal(refused.id().value(), BUDGET, mask(refused),
			new PreparedLandmass.Refusal("TOO_LARGE_FOR_BUDGET", false, "fixture refusal"), refused);
		var reopened = LandmassStore.open(this.root, storeIdentity(), ignored -> { });
		try (var overlay = idleOverlay(); var index = new HydrologyViewIndex(reopened, overlay)) {
			for (int i = 0; i < 8 && !index.page(null, 64).complete(); i++) index.advance();
			var row = row(index, islet);
			assertEquals(State.REFUSED, row.state(), "the row stays a refusal");
			assertEquals(HydrologySnapshot.Reason.NO_COASTAL_BASIN, row.reason());
			assertEquals(State.RTF_RIVERS, row.mapState());
			assertEquals(State.REFUSED, row(index, refused).mapState());
			assertEquals(new HydrologyViewIndex.Counts(2, 0, 1, 0, 1, 0), index.counts());
			assertEquals(State.RTF_RIVERS, index.tile(ORIGIN, false).owners().stream()
				.filter(owner -> owner.id().equals(islet.id().value())).findFirst().orElseThrow().state());
		}
	}

	// An entry of a newer format than this build reads is unavailable for now, not damaged: its row says so, and the totals
	// count it on its own, as the status tooltip shows it.
	@Test
	void anEntryOfANewerFormatCountsAsUnavailableForNow() throws Exception {
		LandmassStore store = this.store();
		var ready = descriptor(0, 0);
		var newer = descriptor(256, 0);
		byte[] future = ready(store, newer, StoredFormFiles.PROD_ALGORITHM_VERSION);
		ByteBuffer.wrap(future).putInt(Integer.BYTES, 99);
		int end = future.length - ArtifactFingerprint.BYTE_LENGTH;
		byte[] checksum = MessageDigest.getInstance("SHA-256").digest(Arrays.copyOf(future, end));
		System.arraycopy(checksum, 0, future, end, checksum.length);
		this.write(ready, ready(store, ready, StoredFormFiles.PROD_ALGORITHM_VERSION));
		this.write(newer, future);
		try (var overlay = idleOverlay(); var index = new HydrologyViewIndex(store, overlay)) {
			for (int i = 0; i < 8 && !index.page(null, 64).complete(); i++) index.advance();
			assertEquals(State.TEMPORARILY_UNAVAILABLE, row(index, newer).state());
			assertEquals(HydrologySnapshot.Reason.NOT_AVAILABLE, row(index, newer).reason());
			assertEquals(new HydrologyViewIndex.Counts(2, 1, 0, 0, 0, 1), index.counts());
		}
	}

	@Test
	void historicalStatusAndKnownIdLookupArePassiveEvenForStaleEntries() throws Exception {
		LandmassStore store = this.store();
		var readyDomain = descriptor(0, 0);
		var staleDomain = descriptor(256, 0);
		var unsupportedFormat = descriptor(512, 0);
		var damagedDomain = descriptor(768, 0);
		var lateDomain = descriptor(1024, 0);
		int algorithm = StoredFormFiles.PROD_ALGORITHM_VERSION;
		byte[] ready = ready(store, readyDomain, algorithm);
		// Algorithm 18 is a readable producer of the current stored form. Algorithm 16 requires form 9.
		byte[] stale = ready(store, staleDomain, StoredFormFiles.PREVIOUS_PROD_ALGORITHM_VERSION);
		byte[] oldFormat = ready(store, unsupportedFormat, algorithm);
		ByteBuffer.wrap(oldFormat).putInt(Integer.BYTES, LandmassEntry.VERSION - 1);
		int end = oldFormat.length - ArtifactFingerprint.BYTE_LENGTH;
		byte[] checksum = MessageDigest.getInstance("SHA-256").digest(Arrays.copyOf(oldFormat, end));
		System.arraycopy(checksum, 0, oldFormat, end, checksum.length);
		byte[] damaged = ready(store, damagedDomain, algorithm);
		damaged[damaged.length - 1] ^= 1;
		this.write(readyDomain, ready);
		this.write(staleDomain, stale);
		this.write(unsupportedFormat, oldFormat);
		this.write(damagedDomain, damaged);
		try (var overlay = idleOverlay(); var index = new HydrologyViewIndex(store, overlay)) {
			assertFalse(index.page(null, 64).complete());
			assertEquals(new HydrologySnapshot.Point(0, 0), index.ownedPoint(readyDomain.id().value()));
			assertEquals(new HydrologySnapshot.Point(256, 0), index.ownedPoint(staleDomain.id().value()));
			assertNull(index.ownedPoint(damagedDomain.id().value()));
			assertNull(index.ownedPoint(unsupportedFormat.id().value()));
			for (int i = 0; i < 8 && !index.page(null, 64).complete(); i++) index.advance();
			assertTrue(index.page(null, 64).complete());
			assertEquals(new HydrologyViewIndex.Counts(4, 1, 0, 1, 0, 0), index.counts());
			var firstPage = index.page(null, 2);
			assertNotNull(firstPage.nextAfter());
			var rest = index.page(firstPage.nextAfter(), 100);
			assertEquals(2, rest.entries().size());
			assertNull(rest.nextAfter());
			var restored = row(index, readyDomain);
			assertEquals(State.READY, restored.state());
			assertEquals(HydrologySnapshot.Origin.COMMITTED_METADATA, restored.origin());
			assertEquals(HydrologySnapshot.Quality.BALANCED, restored.appliedQuality());
			assertEquals(BUDGET, restored.nodeBudget());
			assertEquals(-1, restored.startedAtMillis());
			assertEquals(State.UNCOMPUTED, row(index, staleDomain).state());
			assertEquals(HydrologySnapshot.Reason.STALE_ENTRY, row(index, staleDomain).reason());
			assertEquals(HydrologySnapshot.Reason.STALE_ENTRY, row(index, unsupportedFormat).reason());
			assertEquals(State.DAMAGED, row(index, damagedDomain).state());
			var riverDetail = index.rivers(ORIGIN);
			assertEquals(HydrologyRiverTile.Detail.PARTIAL, riverDetail.detail());
			assertTrue(riverDetail.segments().isEmpty());
			HydrologyMapTile tile = index.tile(ORIGIN, false);
			assertEquals(readyDomain.id().value(), tile.owners().getFirst().id());
			assertEquals(State.READY, tile.owners().getFirst().state());
			assertEquals(State.UNCOMPUTED, tile.owners().get(1).state());
			assertEquals(HydrologyMapTile.UNKNOWN, tile.sampleAt(2, 0));
			assertArrayEquals(ready, this.read(readyDomain));
			assertArrayEquals(stale, this.read(staleDomain));
			assertArrayEquals(oldFormat, this.read(unsupportedFormat));
			assertArrayEquals(damaged, this.read(damagedDomain));
			assertEquals(0, store.staleDiscarded());

			store.commitRefusal(lateDomain.id().value(), BUDGET, mask(lateDomain),
				new PreparedLandmass.Refusal("TOO_LARGE_FOR_BUDGET", false, "Fixture refusal"), lateDomain);
			index.advance();
			assertEquals(State.REFUSED, row(index, lateDomain).state());
			assertEquals(HydrologySnapshot.Reason.OVER_NODE_BUDGET, row(index, lateDomain).reason());
			assertEquals(new HydrologyViewIndex.Counts(5, 1, 1, 1, 0, 0), index.counts());
			assertEquals(0, overlay.bitmap().filledPages());
			assertEquals(0, overlay.stats().cellsResolved());
			assertTrue(overlay.stats().located().isEmpty());
			assertTrue(overlay.stats().flights().isEmpty());
		}
	}

	@Test
	void aNegativeTileKeepsUnknownSeaAndLandWithoutOwnerDistinct() {
		var clock = new AtomicLong();
		var samples = new AtomicInteger();
		var map = new HydrologyMapView(new HydrologyMapView.Terrain() {
			@Override public int peek(int x, int z) {
				return x == -64 && z == -64 ? 0 : x == -63 && z == -64 ? 1 : -1;
			}
			@Override public int sample(int x, int z) {
				samples.incrementAndGet();
				assertEquals(0, Math.floorMod(x, HydrologyLimits.GRID_SPACING));
				assertEquals(0, Math.floorMod(z, HydrologyLimits.GRID_SPACING));
				return 0;
			}
		}, clock::get);
		var key = new HydrologyMapTile.Key(-1, -1);
		var ownership = new HydrologyMapView.Ownership(key, true);
		HydrologyMapTile first = project(map, key, false, ownership, State.UNCOMPUTED);
		assertEquals(HydrologyMapTile.SEA, first.sampleAt(0, 0));
		assertEquals(HydrologyMapTile.LAND_UNKNOWN_OWNER, first.sampleAt(1, 0));
		assertEquals(HydrologyMapTile.UNKNOWN, first.sampleAt(2, 0));
		assertFalse(first.ownershipComplete());
		assertEquals(0, samples.get());
		HydrologyMapTile warmed = project(map, key, true, ownership, State.UNCOMPUTED);
		assertEquals(HydrologyMapTile.SEA, warmed.sampleAt(2, 0));
		assertEquals(HydrologyMapTile.UNKNOWN, warmed.sampleAt(4, 4));
		assertEquals(256, samples.get());
		assertNotEquals(first.geometryRevision(), warmed.geometryRevision());
		assertEquals(warmed.geometryRevision(), project(map, key, false, ownership, State.READY).geometryRevision());
	}

	@Test
	void coldSamplingIsLimitedByCountTimeAndWorldRate() {
		var clock = new AtomicLong();
		var samples = new AtomicInteger();
		var map = new HydrologyMapView(terrain(clock, samples, 0), clock::get);
		for (int tile = 0; tile < 5; tile++) {
			var key = new HydrologyMapTile.Key(tile, 0);
			project(map, key, true, new HydrologyMapView.Ownership(key, true), State.UNCOMPUTED);
		}
		assertEquals(4 * 256, samples.get());
		clock.set(1_000_000_000L);
		project(map, ORIGIN, true, new HydrologyMapView.Ownership(ORIGIN, true), State.UNCOMPUTED);
		assertEquals(5 * 256, samples.get());
		var slowClock = new AtomicLong();
		var slowSamples = new AtomicInteger();
		var slow = new HydrologyMapView(terrain(slowClock, slowSamples, 1_000_000), slowClock::get);
		project(slow, ORIGIN, true, new HydrologyMapView.Ownership(ORIGIN, true), State.UNCOMPUTED);
		assertEquals(5, slowSamples.get());
	}

	@Test
	void thePaletteCapsOwnersAndKeepsGeometryStableWhenOnlyStatusChanges() {
		var map = new HydrologyMapView(HydrologyMapView.Terrain.UNAVAILABLE, () -> 0);
		var ownership = new HydrologyMapView.Ownership(ORIGIN, true);
		for (int i = 0; i < 260; i++) {
			int x = i % HydrologyLimits.TILE_SIDE * HydrologyLimits.GRID_SPACING;
			int z = i / HydrologyLimits.TILE_SIDE * HydrologyLimits.GRID_SPACING;
			String id = String.format("%032x", i);
			assertTrue(ownership.add(id, new Bounds(x, z, x, z), HydrologyLimits.GRID_SPACING, (gx, gz) -> true));
		}
		HydrologyMapTile ready = project(map, ORIGIN, false, ownership, State.READY);
		HydrologyMapTile computing = project(map, ORIGIN, false, ownership, State.COMPUTING);
		assertEquals(HydrologyLimits.MAX_TILE_OWNERS, ready.owners().size());
		assertEquals(255, ready.sampleAt(252 % 64, 252 / 64));
		assertEquals(HydrologyMapTile.LAND_UNKNOWN_OWNER, ready.sampleAt(253 % 64, 253 / 64));
		assertFalse(ready.ownershipComplete());
		assertArrayEquals(ready.samples(), computing.samples());
		assertEquals(ready.geometryRevision(), computing.geometryRevision());
		assertEquals(State.COMPUTING, computing.owners().getFirst().state());
	}

	@Test
	void viewportMaskWorkAndTerrainRetentionAreBounded() {
		var clock = new AtomicLong();
		var map = new HydrologyMapView(terrain(clock, new AtomicInteger(), 0), clock::get);
		var ownership = new HydrologyMapView.Ownership(ORIGIN, true);
		var checks = new AtomicInteger();
		var bounds = new Bounds(0, 0, HydrologyLimits.TILE_BLOCKS - 1, HydrologyLimits.TILE_BLOCKS - 1);
		HydrologyMapView.MaskPoints missing = (x, z) -> { checks.incrementAndGet(); return false; };
		for (int i = 0; i < 16; i++) assertTrue(ownership.add("0".repeat(32), bounds, HydrologyLimits.GRID_SPACING, missing));
		assertFalse(ownership.add("0".repeat(32), bounds, HydrologyLimits.GRID_SPACING, missing));
		assertEquals(16 * 64 * 64, checks.get());
		assertEquals(HydrologyMapTile.LAND_UNKNOWN_OWNER, project(map, ORIGIN, true, ownership, State.UNCOMPUTED).sampleAt(0, 0));
		for (int tile = 1; tile <= 32; tile++) {
			var key = new HydrologyMapTile.Key(tile, 0);
			project(map, key, false, new HydrologyMapView.Ownership(key, true), State.UNCOMPUTED);
		}
		assertEquals(HydrologyMapTile.UNKNOWN, project(map, ORIGIN, false, ownership, State.UNCOMPUTED).sampleAt(0, 0));
	}

	@Test
	void existingGeodesicPageIsReadWithoutRebuildingDamagedProjections() throws Exception {
		LandmassStore world = this.store();
		var artifacts = HydrologyArtifactStore.at(world.directory(), LandmassStore.LIMITS, HydrologyArtifactCodecs.production(),
			CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD);
		TerrainSurfaceSampler terrain = (x, z, output) -> {
			int land = x == 0 && z == 0 ? 1 : 0;
			output.set(land, land, .25F, .5F, 0, 0);
		};
		var region = new GeodesicLandRegions(terrain, () -> false).regionAt(0, 0).orElseThrow();
		var observations = CoarseLandObservations.capture(region.bounds(), terrain, () -> false, ignored -> {});
		var owner = descriptor(0, 0);
		var geometry = GeodesicOwnership.restore(SEED, PRESET, region, List.of(owner), ignored -> 0, null, observations, ignored -> {});
		try (var store = geometryStore(artifacts, world)) {
			store.publish(geometry);
		}
		Path page = world.directory().resolve(GeodesicOwnershipStore.INDEX_DIRECTORY).resolve("pages/0_0.page");
		try (var reopened = geometryStore(artifacts, world)) {
			var passive = reopened.screenView();
			var available = passive.page(0, 0);
			assertNotNull(available);
			assertEquals(owner.id().value(), available.owner(0, 0));
			assertEquals(1, available.terrain(0, 0));
			assertEquals(0, available.terrain(1, 0));
			assertEquals(-1, available.terrain(15, 15));
			byte[] damaged = Files.readAllBytes(page);
			damaged[damaged.length - 1] ^= 1;
			Files.write(page, damaged);
			assertNull(passive.page(0, 0));
			assertNull(passive.page(60, 60));
			assertArrayEquals(damaged, Files.readAllBytes(page));
			assertEquals(0, reopened.stats().pageRebuilds());
			assertEquals(0, reopened.stats().catalogRebuilds());
			assertEquals(0, reopened.stats().geometryLoads());
			assertEquals(0, reopened.stats().ownerReads());
		}
	}

	@Test
	void riverDetailDeduplicatesIndexedSegmentsAndFinishesDenseSources() {
		var west = new HydrologyRiverTile.Segment(0, 5, 1, 5, 3, HydrologyRiverTile.RiverKind.ACTIVE);
		var east = new HydrologyRiverTile.Segment(1, 5, 2, 5, 3, HydrologyRiverTile.RiverKind.ACTIVE);
		var indexed = HydrologyRiverDetail.project(ORIGIN, "owner", vectors(1, new int[] {0, 0}));
		assertEquals(List.of(west), indexed.segments().stream().map(HydrologyRiverDetail.Ranked::segment).toList());
		int[] denseIndex = new int[32_769];
		denseIndex[denseIndex.length - 1] = 1;
		var dense = HydrologyRiverDetail.project(ORIGIN, "owner", vectors(2, denseIndex));
		assertEquals(2, dense.segments().size());
		assertEquals(Set.of(west, east), Set.of(dense.segments().get(0).segment(), dense.segments().get(1).segment()));
	}

	@Test
	void storedRiverDetailSettlesAfterIndexAndTransientColdAdmission() throws Exception {
		var owner = descriptor(0, 0);
		commitRiver(this.store(), owner, ComputationProfile.FAST);
		var store = LandmassStore.open(this.root, storeIdentity(), ignored -> {});
		var admissions = new AtomicInteger();
		Thread viewThread = Thread.currentThread();
		store.entryReadHeap(() -> Thread.currentThread() != viewThread && admissions.getAndIncrement() == 0 ? 0 : Long.MAX_VALUE);
		var emptyKey = new HydrologyMapTile.Key(1, 0);
		try (var overlay = idleOverlay(); var index = new HydrologyViewIndex(store, overlay)) {
			assertEquals(HydrologyRiverTile.Detail.PARTIAL, index.rivers(emptyKey).detail());
			assertEquals(HydrologyRiverTile.Detail.PARTIAL, index.rivers(ORIGIN).detail());
			for (int i = 0; i < 8 && !index.page(null, 64).complete(); i++) index.advance();
			assertTrue(index.page(null, 64).complete());
			assertEquals(State.READY, row(index, owner).state());
			assertEquals(HydrologySnapshot.Reason.QUICK_HYDROLOGY, row(index, owner).reason());
			var map = index.tile(ORIGIN, false);
			assertEquals(State.QUICK_HYDROLOGY, map.owners().getFirst().state());
			assertEquals(State.QUICK_HYDROLOGY, index.states(map).states().getFirst());
			assertEquals(HydrologyRiverTile.Detail.NOT_RESIDENT, index.rivers(emptyKey).detail());
			var pending = index.rivers(ORIGIN);
			assertEquals(HydrologyRiverTile.Detail.PARTIAL, pending.detail());
			assertTrue(pending.segments().isEmpty());
			long deadline = System.nanoTime() + TestDeadlines.nanos(5, TimeUnit.SECONDS);
			HydrologyRiverTile settled = pending;
			while (settled.detail() == HydrologyRiverTile.Detail.PARTIAL && System.nanoTime() - deadline < 0) {
				Thread.sleep(5);
				settled = index.rivers(ORIGIN);
			}
			assertEquals(HydrologyRiverTile.Detail.AVAILABLE, settled.detail());
			assertEquals(List.of(new HydrologyRiverTile.Segment(1, 5, 2, 5, 3, HydrologyRiverTile.RiverKind.ACTIVE)), settled.segments());
			assertEquals(2, admissions.get());
			assertNull(store.screenCachedEntry(owner.id().value()));
			assertTrue(overlay.stats().flights().isEmpty());
		}
	}

	@Test
	void shrinkingAndReorderedLiveSnapshotsKeepCommittedStatusAndOwnership() throws Exception {
		var saved = descriptor(0, 0);
		var evicted = descriptor(256, 0);
		var remaining = descriptor(512, 0);
		var domains = List.of(saved, evicted, remaining);
		var store = this.store();
		commitRiver(store, saved, ComputationProfile.STANDARD);
		var bitmap = new CoarseLandBitmap((x, z) -> z == 0 && (x == 0 || x == 256 || x == 512));
		var source = new LandmassSource() {
			@Override public List<Plan> locate(int x, int z) {
				var identity = domains.get(x);
				return List.of(new Plan(identity.id().value(), CoarseMask.pack(x, z),
					CoarseMask.of(identity.coarseSpacing(), identity.coarseLandMask()), null, identity));
			}

			@Override public Outcome compute(Plan plan, Work work) { throw new AssertionError("A view started a solve"); }
		};
		try (var overlay = new LazyFluvialOverlay(bitmap, source, new LocalSeaRules(0, 0), 256,
				Exploration.stored(store, FluvialQuality.BALANCED, 1)); var index = new HydrologyViewIndex(store, overlay, 0)) {
			overlay.resolve(0, 0, 0, 0);
			for (var domain : domains.subList(1, 3)) {
				var scan = overlay.manualScan(new RequestKey(domain.canonicalAnchorX(), 0, 0));
				assertTrue(scan.advance(1, () -> true));
				assertEquals(domain.id().value(), scan.targets().getFirst().id());
			}
			var loaded = overlay.landmasses();
			assertEquals(3, loaded.size());
			index.advanceLive(loaded);
			for (int i = 0; i < 8 && !index.page(null, 64).complete(); i++) index.advance();
			assertTrue(index.page(null, 64).complete());
			assertEquals(State.READY, row(index, saved).state());
			assertEquals(HydrologySnapshot.Origin.LIVE, row(index, saved).origin());

			index.advanceLive(loaded.reversed());
			assertEquals(3, index.counts().known());
			index.advanceLive(loaded.stream().filter(landmass -> landmass.id().equals(remaining.id().value())).toList());
			assertEquals(new HydrologyViewIndex.Counts(2, 1, 0, 0, 0, 0), index.counts());
			assertEquals(HydrologySnapshot.Origin.LIVE, row(index, remaining).origin());
			assertEquals(HydrologySnapshot.Origin.COMMITTED_METADATA, row(index, saved).origin());
			assertEquals(new HydrologySnapshot.Point(0, 0), index.ownedPoint(saved.id().value()));
			var partial = index.tile(ORIGIN, false);
			assertFalse(partial.ownershipComplete());
			assertEquals(List.of(remaining.id().value()), partial.owners().stream().map(HydrologyMapTile.Owner::id).toList());
			assertEquals(Set.of(saved.id().value(), remaining.id().value()), index.tile(ORIGIN, true).owners().stream()
				.map(HydrologyMapTile.Owner::id).collect(Collectors.toSet()));
			assertEquals(partial, index.tile(ORIGIN, false), "The saved mask was larger than the view cache");
			assertEquals(1, overlay.stats().flightCount());
		}
	}

	private static void commitRiver(LandmassStore store, HydrologyDomainDescriptor owner, ComputationProfile profile) throws Exception {
		var details = new PreparedLandmass.Details(owner.id().value(), BUDGET, true, new long[0], mask(owner), owner);
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 16, 2, 2, 62, new ReadParameters());
		var flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
		flags[StoredForm.APRON_LO * (StoredForm.EDGE + 1)] = (byte) StoredForm.OWNED;
		var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
		var channels = ChannelVectors.of(new int[] {0, 2}, new float[] {1, 2}, new float[] {5, 5}, new float[2], new float[2],
			new float[2], new int[] {3}, new int[] {-1}, new byte[] {ChannelVectors.END_OCEAN}, new float[0], new int[0],
			0, 0, 2, 2, new int[] {0, 1, 1, 1, 1}, new int[] {0});
		var form = new StoredForm(header, new StoredForm.Tile[] {tile}, channels);
		store.commit(new PreparedLandmass(details, form, ArtifactFingerprint.parse(ContentHash.of(form)), ArtifactFingerprint.hashUtf8("river fixture"), null, profile));
	}

	private static HydrologyMapTile project(HydrologyMapView map, HydrologyMapTile.Key key, boolean sample,
		HydrologyMapView.Ownership ownership, State state) {
		return map.tile(key, sample, ownership, id -> state, (id, point) -> {});
	}

	private static HydrologyMapView.Terrain terrain(AtomicLong clock, AtomicInteger calls, long nanosPerCall) {
		return new HydrologyMapView.Terrain() {
			@Override public int peek(int x, int z) { return -1; }
			@Override public int sample(int x, int z) {
				calls.incrementAndGet();
				clock.addAndGet(nanosPerCall);
				return 1;
			}
		};
	}

	private static ChannelVectors vectors(int segments, int[] index) {
		int vertices = segments + 1;
		float[] x = new float[vertices], z = new float[vertices];
		for (int i = 0; i < vertices; i++) x[i] = i == 0 ? -1 : i;
		Arrays.fill(z, 5);
		return ChannelVectors.of(new int[] {0, vertices}, x, z, new float[vertices], new float[vertices], new float[vertices], new int[] {3},
			new int[] {-1}, new byte[] {ChannelVectors.END_OCEAN}, new float[0], new int[0], 0, 0, 1, 1, new int[] {0, index.length}, index);
	}

	private LandmassStore store() throws Exception {
		var identity = storeIdentity();
		LandmassStore.create(this.root, identity, BUDGET).finish();
		return LandmassStore.open(this.root, identity, ignored -> {});
	}

	private static FluvialRepository.Identity storeIdentity() {
		return new FluvialRepository.Identity(SEED, ArtifactFingerprint.hashUtf8("map terrain"), ArtifactFingerprint.hashUtf8("map settings"), 256, 62);
	}

	private static LazyFluvialOverlay idleOverlay() {
		var bitmap = new CoarseLandBitmap((x, z) -> { throw new AssertionError("Viewport filled a gameplay bitmap page"); });
		return new LazyFluvialOverlay(bitmap, new LandmassSource() {
			@Override public List<Plan> locate(int x, int z) { throw new AssertionError("Viewport started canonical discovery"); }
			@Override public Outcome compute(Plan plan, Work work) { throw new AssertionError("Viewport started a solver job"); }
		}, LocalSeaRules.PROVISIONAL, 256, 1);
	}

	private static HydrologyDomainDescriptor descriptor(int x, int z) {
		var kind = LandmassKind.COARSE;
		var bounds = new HydrologyBounds(x, z, x, z).expand(kind.spacing());
		var sampling = bounds.expand(2 * kind.spacing());
		long[] land = {HydrologyDomainDescriptor.pack(x / kind.spacing(), z / kind.spacing())};
		long[] empty = {};
		long hash = HydrologyDomainIntegrity.hash(SEED, PRESET.value(), kind.identityVersion(), x, z, bounds, sampling, kind.spacing(), 16, 2, land, empty, empty);
		return new HydrologyDomainDescriptor(HydrologyDomainId.create(SEED, PRESET, x, z, kind.identityVersion()), SEED, PRESET,
			kind.identityVersion(), x, z, bounds, sampling, kind.spacing(), 16, 2, land, empty, empty, hash);
	}

	private static CoarseLand mask(HydrologyDomainDescriptor descriptor) {
		return CoarseLand.of(descriptor.coarseSpacing(), descriptor.coarseLandMask());
	}

	private static byte[] ready(LandmassStore store, HydrologyDomainDescriptor descriptor, int algorithm) {
		var raster = new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION, ArtifactFingerprint.hashUtf8("unopened fixture raster"));
		var vectors = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, ArtifactFingerprint.hashUtf8("unopened fixture vectors"));
		var hash = ArtifactFingerprint.hashUtf8("stored fixture form");
		var refs = new LandmassEntry.StoredFormRef(StoredFormFiles.STORED_FORM_VERSION, algorithm, raster, vectors, hash, 64, hash);
		int x = descriptor.canonicalAnchorX(), z = descriptor.canonicalAnchorZ();
		return LandmassEntry.ready(store.world().identityKey(), descriptor.id().value(), LandmassEntry.Origin.EXPLORED, -1, BUDGET,
			mask(descriptor), refs, new LandmassEntry.Lattice(x, z, 8, 8, 16), new LandmassEntry.OwnedBox(x, z, x + 16, z + 16), true,
			new long[0], descriptor).serialize();
	}

	private void write(HydrologyDomainDescriptor descriptor, byte[] content) throws Exception {
		Files.write(LandmassStore.directory(this.root).resolve(LandmassEntry.fileName(descriptor.id().value())), content);
	}

	private byte[] read(HydrologyDomainDescriptor descriptor) throws Exception {
		return Files.readAllBytes(LandmassStore.directory(this.root).resolve(LandmassEntry.fileName(descriptor.id().value())));
	}

	private static HydrologySnapshot.Landmass row(HydrologyViewIndex index, HydrologyDomainDescriptor descriptor) {
		return index.page(null, 64).entries().stream().filter(found -> found.id().equals(descriptor.id().value())).findFirst().orElseThrow();
	}

	private static GeodesicOwnershipStore geometryStore(HydrologyArtifactStore artifacts, LandmassStore world) {
		return GeodesicOwnershipStore.refusingOnly(artifacts, world.world().identityKey(), SEED, PRESET, () -> Long.MAX_VALUE);
	}
}
