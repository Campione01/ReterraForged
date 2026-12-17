package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.IncompleteReason;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Limits;

class GeodesicLandRegionTest {
	@Test
	void detourCanMakeTheFartherEuclideanSiteWin() {
		var mask = new HashSet<Long>();
		for (int x = 0; x <= 14; x++) mask.add(pack(x, 0));
		for (int z = 0; z <= 13; z++) { mask.add(pack(1, z)); mask.add(pack(16, z)); }
		for (int x = 1; x <= 16; x++) mask.add(pack(x, 13));
		var region = region(mask, 14, 0);
		assertEquals(2, region.coarseSourceCount());
		int query = region.indexOfFine(14, 0);
		assertEquals(pack(0, 0), region.coarseSource(region.sourceOrdinalAtNode(query)));
		assertEquals(14, region.distanceStepsAtNode(query));
		assertReferenceBfs(mask, region);
		var otherStart = region(mask, 16, 0);
		compareRegions(region, otherStart);
	}

	@Test
	void signedNegativeZBreaksTheTieEvenThoughPackedStorageOrdersItLater() {
		var mask = new HashSet<Long>();
		for (int z = -16; z <= 16; z++) mask.add(pack(1, z));
		mask.add(pack(0, -16)); mask.add(pack(0, 16));
		var region = region(mask, 0, 16);
		assertEquals(pack(0, 16), region.node(0));
		assertEquals(-256, region.anchorBlockZ());
		assertEquals(pack(0, -1), region.coarseSource(0));
		assertEquals(pack(0, 1), region.coarseSource(1));
		int tie = region.indexOfFine(1, 0);
		assertEquals(0, region.sourceOrdinalAtNode(tie));
		assertEquals(17, region.distanceStepsAtNode(tie));
		assertReferenceBfs(mask, region);
	}

	@Test
	void disconnectedNearbyCoarseDoesNotEnterTheRegionOrCompete() {
		var mask = new HashSet<Long>();
		for (int x = 0; x <= 14; x++) mask.add(pack(x, 0));
		mask.add(pack(16, 0));
		var cache = new GeodesicLandRegions(terrain(mask), () -> false);
		var main = cache.regionAt(14 * 16, 0).orElseThrow();
		var neighbor = cache.regionAt(256, 0).orElseThrow();
		assertEquals(15, main.nodeCount());
		assertEquals(1, main.coarseSourceCount());
		assertEquals(pack(0, 0), main.coarseSource(0));
		assertEquals(-1, main.indexOfFine(16, 0));
		assertEquals(pack(1, 0), neighbor.coarseSource(0));
		assertTrue(cache.regionAt(240, 0).isEmpty());
	}

	@Test
	void unboundCacheReusesNoSourceAndSourceRegionsAcrossContextsWithoutSampling() {
		var mask = Set.of(pack(0, 0), pack(1, 0), pack(1, 2), pack(2, 2));
		var cache = new GeodesicLandRegions();
		var islet = cache.regionAt(16, 32, terrain(mask), () -> false, Limits.PRODUCTION, ignored -> {}).orElseThrow();
		var seeded = cache.regionAt(0, 0, terrain(mask), () -> false, Limits.PRODUCTION, ignored -> {}).orElseThrow();
		assertEquals(0, islet.coarseSourceCount());
		assertEquals(-1, islet.sourceOrdinalAtNode(0));
		assertEquals(-1, islet.distanceStepsAtNode(1));
		assertEquals(2, cache.regions().size());
		var stats = cache.stats();
		assertEquals(2, stats.buildCount());
		TerrainSurfaceSampler forbidden = (x, z, out) -> { throw new AssertionError("Completed region hit resampled the terrain"); };
		assertSame(islet, cache.regionAt(32, 32, forbidden, () -> false, Limits.PRODUCTION, ignored -> {}).orElseThrow());
		assertSame(seeded, cache.regionAt(16, 0, forbidden, () -> false, Limits.PRODUCTION, ignored -> {}).orElseThrow());
		assertEquals(stats, cache.stats());
		var original = cache.regions();
		cache.clear();
		assertEquals(2, original.size());
		assertTrue(cache.regions().isEmpty());
		assertEquals(stats, cache.stats());
	}

	@Test
	void restoreCopiesInputsRejectsInvalidCertificatesAndCanBeRememberedWithoutTerrain() {
		long[] nodes = {pack(0, 0), pack(1, 0), pack(2, 0)};
		long[] sources = {pack(0, 0)};
		int[] labels = {0, 0, 0}, distances = {0, 1, 2};
		var restored = GeodesicLandRegion.restore(nodes, sources, labels, distances);
		var indexed = GeodesicLandRegion.restore(3, 1, i -> nodes[i], i -> sources[i], i -> labels[i], i -> distances[i],
			bytes -> assertTrue(bytes >= restored.retainedBytes()));
		compareRegions(restored, indexed);
		nodes[0] = 4; sources[0] = 7; distances[2] = 0;
		assertEquals(pack(0, 0), restored.node(0));
		assertEquals(pack(0, 0), restored.coarseSource(0));
		assertEquals(2, restored.distanceStepsAtNode(2));
		assertThrows(IllegalArgumentException.class, () -> GeodesicLandRegion.restore(new long[] {pack(1, 1), pack(3, 1)}, new long[0],
			new int[] {-1, -1}, new int[] {-1, -1}));
		assertThrows(IllegalArgumentException.class, () -> GeodesicLandRegion.restore(new long[] {pack(0, 0), pack(1, 0), pack(2, 0)},
			new long[] {pack(0, 0)}, labels, new int[] {0, 2, 1}));
		var cache = new GeodesicLandRegions();
		assertSame(restored, cache.remember(restored));
		assertSame(restored, cache.remember(indexed));
		TerrainSurfaceSampler forbidden = (x, z, out) -> { throw new AssertionError("Remembered region was rebuilt"); };
		assertSame(restored, cache.regionAt(32, 0, forbidden, () -> false, Limits.PRODUCTION, ignored -> {}).orElseThrow());
		assertEquals(0, cache.stats().buildCount());
	}

	@Test
	void limitsCancellationAndMemoryRefusalPublishNoPartialRegion() {
		var mask = new HashSet<Long>();
		for (int x = 0; x <= 24; x++) mask.add(pack(x, 0));
		var terrain = terrain(mask);
		var cache = new GeodesicLandRegions();
		assertEquals(IncompleteReason.CLASSIFIED_NODES, assertThrows(FineDiscoveryLimitException.class,
			() -> cache.regionAt(0, 0, terrain, () -> false, new Limits(5, 256), ignored -> {})).reason());
		assertEquals(IncompleteReason.EXTENT, assertThrows(FineDiscoveryLimitException.class,
			() -> cache.regionAt(0, 0, terrain, () -> false, new Limits(1000, 256), ignored -> {})).reason());
		var calls = new AtomicInteger();
		assertThrows(CancellationException.class, () -> cache.regionAt(0, 0, (x, z, out) -> {
			calls.incrementAndGet(); terrain.sample(x, z, out);
		}, () -> calls.get() >= 4, Limits.PRODUCTION, ignored -> {}));
		assertThrows(IllegalStateException.class, () -> cache.regionAt(0, 0, terrain, () -> false, Limits.PRODUCTION,
			bytes -> { throw new IllegalStateException("fixture budget refusal"); }));
		assertTrue(cache.regions().isEmpty());
		assertEquals(0, cache.stats().buildCount());
		assertEquals(25, cache.regionAt(0, 0, terrain, () -> false, Limits.PRODUCTION, ignored -> {}).orElseThrow().nodeCount());
		assertEquals(1, cache.stats().buildCount());
	}

	/** Review B B1: the land a failed flood reached refuses at once, for the same limits only, and never floods again. */
	@Test
	void aFailedFloodIsRememberedForItsLimitsAndNeverRepeated() {
		var mask = new HashSet<Long>();
		for (int x = 0; x <= 24; x++) mask.add(pack(x, 0));
		var terrain = terrain(mask);
		var samples = new AtomicInteger();
		TerrainSurfaceSampler counted = (x, z, out) -> { samples.incrementAndGet(); terrain.sample(x, z, out); };
		var cache = new GeodesicLandRegions();
		var limits = new Limits(1000, 256);
		assertEquals(IncompleteReason.EXTENT, assertThrows(FineDiscoveryLimitException.class,
			() -> cache.regionAt(0, 0, counted, () -> false, limits, ignored -> {})).reason());
		int flooded = samples.get();
		assertEquals(1, cache.refused().patches().size());
		var again = assertThrows(FineDiscoveryLimitException.class, () -> cache.regionAt(64, 0, counted, () -> false, limits, ignored -> {}));
		assertEquals(IncompleteReason.EXTENT, again.reason());
		assertEquals(64, again.x(), "the refusal is located at the query, whatever lookup failed first");
		assertEquals(flooded, samples.get(), "land the failed flood reached refuses without sampling");
		assertTrue(cache.regions().isEmpty());
		assertEquals(25, cache.regionAt(64, 0, terrain, () -> false, Limits.PRODUCTION, ignored -> {}).orElseThrow().nodeCount(),
			"another limit is not refused by it");
	}

	/** Review B m2: one region flood is bounded by the fine-region ceiling (decision 15), not by the coarse identity limit. */
	@Test
	void theFineRegionCeilingIsSeparateFromTheIdentityLimit() {
		var mask = new HashSet<Long>();
		for (int z = 1; z <= 45; z++) for (int x = 1; x <= 45; x++) mask.add(pack(x, z));
		var terrain = terrain(mask);
		var flood = new GeodesicLandRegions().regionAt(16, 16, terrain, () -> false, new Limits(1000, 160_529, 5000), ignored -> {});
		assertEquals(2025, flood.orElseThrow().nodeCount(), "2,025 nodes: over the identity limit of 1,000, under the ceiling of 5,000");
		assertEquals(IncompleteReason.CLASSIFIED_NODES, assertThrows(FineDiscoveryLimitException.class,
			() -> new GeodesicLandRegions().regionAt(16, 16, terrain, () -> false, new Limits(1000, 160_529, 2000), ignored -> {})).reason());
	}

	@Test
	void coarseGuardRunsAtDistanceZeroAndBeforeExpandingTheFirstCompleteSourceLayer() {
		var mask = new HashSet<Long>();
		for (int x = 0; x <= 16; x++) mask.add(pack(x, 0));
		var terrain = terrain(mask);
		var cache = new GeodesicLandRegions();
		var observed = new AtomicInteger();
		var sentinel = new IllegalArgumentException("synthetic raw coarse limit");
		assertSame(sentinel, assertThrows(IllegalArgumentException.class,
			() -> cache.regionAt(0, 0, terrain, () -> false, new Limits(1, 256), bytes -> {
				throw new AssertionError("Allocated the discovery buffers before checking the aligned coarse seed");
			}, site -> {
				assertEquals(pack(0, 0), site);
				observed.incrementAndGet();
				throw sentinel;
			})));
		assertSame(sentinel, assertThrows(IllegalArgumentException.class,
			() -> cache.regionAt(128, 0, terrain, () -> false, new Limits(47, 256), ignored -> {}, site -> {
				assertEquals(pack(0, 0), site);
				observed.incrementAndGet();
				throw sentinel;
			})));
		assertEquals(2, observed.get());
		assertTrue(cache.regions().isEmpty());
		assertEquals(IncompleteReason.CLASSIFIED_NODES, assertThrows(FineDiscoveryLimitException.class,
			() -> cache.regionAt(128, 0, terrain, () -> false, new Limits(47, 256), ignored -> {})).reason());
	}

	@Test
	void coarseGuardUsesSignedWinnerAfterTheWholeTieLayerAndOnCachedHits() {
		var mask = new HashSet<Long>();
		mask.add(pack(2, 0));
		mask.add(pack(1, 0));
		for (int x = -1; x <= 1; x++) mask.add(pack(x, 1));
		for (int z = 1; z <= 16; z++) mask.add(pack(-1, z));
		mask.add(pack(0, 16));
		for (int z = -16; z <= 0; z++) mask.add(pack(3, z));
		for (int x = 0; x <= 3; x++) mask.add(pack(x, -16));
		var cache = new GeodesicLandRegions(terrain(mask), () -> false);
		var guardCalls = new AtomicInteger();
		java.util.function.LongConsumer guard = site -> {
			assertEquals(pack(0, -1), site, "signed negative-Z site wins although the other arm was discovered first");
			guardCalls.incrementAndGet();
		};
		var result = cache.regionAt(32, 0, guard).orElseThrow();
		assertSame(result, cache.regionAt(32, 0, guard).orElseThrow());
		assertEquals(2, guardCalls.get());
		assertEquals(20, result.distanceStepsAtNode(result.indexOfFine(2, 0)));
		assertReferenceBfs(mask, result);
	}

	@Test
	void waitingMissCanCancelWithoutRestartingTheActiveBuild() throws Exception {
		var cache = new GeodesicLandRegions();
		var active = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var cancelWaiting = new AtomicBoolean();
		var terrain = terrain(Set.of(pack(0, 0), pack(1, 0)));
		var pool = Executors.newFixedThreadPool(2);
		try {
			var first = pool.submit(() -> cache.regionAt(0, 0, (x, z, out) -> {
				if (x == 0 && z == 0) {
					active.countDown();
					await(release);
				}
				terrain.sample(x, z, out);
			}, () -> false, Limits.PRODUCTION, ignored -> {}).orElseThrow());
			assertTrue(TestDeadlines.await(active, 5, TimeUnit.SECONDS));
			var waiting = new CountDownLatch(1);
			var second = pool.submit(() -> assertThrows(CancellationException.class,
				() -> cache.regionAt(16, 0, terrain, () -> { waiting.countDown(); return cancelWaiting.get(); }, Limits.PRODUCTION, ignored -> {})));
			assertTrue(TestDeadlines.await(waiting, 5, TimeUnit.SECONDS));
			cancelWaiting.set(true);
			TestDeadlines.get(second, 5, TimeUnit.SECONDS);
			release.countDown();
			assertEquals(2, TestDeadlines.get(first, 5, TimeUnit.SECONDS).nodeCount());
			assertEquals(1, cache.stats().buildCount());
		} finally {
			release.countDown();
			pool.shutdownNow();
			assertTrue(TestDeadlines.awaitTermination(pool, 5, TimeUnit.SECONDS));
		}
	}

	private static void await(CountDownLatch gate) {
		try {
			if (!TestDeadlines.await(gate, 5, TimeUnit.SECONDS)) throw new AssertionError("fixture gate timed out");
		} catch (InterruptedException stopped) {
			Thread.currentThread().interrupt();
			throw new CancellationException("fixture interrupted");
		}
	}

	private static GeodesicLandRegion region(Set<Long> mask, int gx, int gz) {
		return new GeodesicLandRegions(terrain(mask), () -> false).regionAt(gx * 16, gz * 16).orElseThrow();
	}

	private static TerrainSurfaceSampler terrain(Set<Long> mask) {
		return (x, z, out) -> {
			boolean land = mask.contains(pack(x / 16, z / 16));
			out.set(land ? 1 : 0, land ? .75f : .25f, .25f, .5f, 0, 0);
		};
	}

	private static void compareRegions(GeodesicLandRegion a, GeodesicLandRegion b) {
		assertEquals(a.bounds(), b.bounds());
		assertEquals(a.anchorBlockX(), b.anchorBlockX());
		assertEquals(a.anchorBlockZ(), b.anchorBlockZ());
		assertEquals(a.nodeCount(), b.nodeCount());
		assertEquals(a.coarseSourceCount(), b.coarseSourceCount());
		for (int i = 0; i < a.coarseSourceCount(); i++) assertEquals(a.coarseSource(i), b.coarseSource(i));
		for (int i = 0; i < a.nodeCount(); i++) {
			assertEquals(a.node(i), b.node(i));
			assertEquals(a.sourceOrdinalAtNode(i), b.sourceOrdinalAtNode(i));
			assertEquals(a.distanceStepsAtNode(i), b.distanceStepsAtNode(i));
		}
	}

	private static void assertReferenceBfs(Set<Long> mask, GeodesicLandRegion region) {
		var expectedDist = new HashMap<Long, Integer>();
		var expectedSource = new HashMap<Long, Integer>();
		for (int ordinal = 0; ordinal < region.coarseSourceCount(); ordinal++) {
			long coarse = region.coarseSource(ordinal);
			long start = pack(x(coarse) * 16, z(coarse) * 16);
			var settled = new HashMap<Long, Integer>();
			var from = new ArrayDeque<Long>();
			settled.put(start, 0);
			from.add(start);
			while (!from.isEmpty()) {
				long p = from.remove();
				int distance = settled.get(p);
				if (distance < expectedDist.getOrDefault(p, Integer.MAX_VALUE)) {
					expectedDist.put(p, distance);
					expectedSource.put(p, ordinal);
				}
				for (long q : new long[] {pack(x(p) + 1, z(p)), pack(x(p) - 1, z(p)), pack(x(p), z(p) + 1), pack(x(p), z(p) - 1)}) {
					if (mask.contains(q) && settled.putIfAbsent(q, distance + 1) == null) from.add(q);
				}
			}
		}
		assertEquals(mask.size(), region.nodeCount());
		for (int i = 0; i < region.nodeCount(); i++) {
			long p = region.node(i);
			assertEquals(expectedSource.get(p).intValue(), region.sourceOrdinalAtNode(i));
			assertEquals(expectedDist.get(p).intValue(), region.distanceStepsAtNode(i));
		}
	}

	private static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	private static int x(long p) { return HydrologyDomainDescriptor.unpackX(p); }
	private static int z(long p) { return HydrologyDomainDescriptor.unpackZ(p); }
}
