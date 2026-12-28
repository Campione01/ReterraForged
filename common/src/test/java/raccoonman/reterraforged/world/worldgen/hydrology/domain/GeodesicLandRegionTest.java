package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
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
	void theFloodLimitIncludesTheFringeOnceAcrossTheZeroSeam() {
		var corner = region(Set.of(pack(0, -1), pack(0, 0), pack(1, 0)), 0, 0);
		// Three land nodes, seven distinct neighbours. The inside corner touches two land nodes.
		assertTrue(CanonicalCoast.exceedsFloodLimit(corner, 9, () -> false));
		assertFalse(CanonicalCoast.exceedsFloodLimit(corner, 10, () -> false));
	}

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

	/** Rows on both sides of z = 0, more than one page of numbers, and one number that needs more than two bytes in either table. */
	@Test
	void packedTablesAnswerLikePlainArrays() {
		var random = new Random(20261222L);
		var land = new TreeSet<Long>();
		for (int x = -300; x <= 300; x++) for (int z = -120; z <= 120; z++) if (random.nextInt(5) < 3) land.add(pack(x, z));
		land.add(pack(5, -1));
		land.add(pack(6, 0));
		long[] nodes = land.stream().mapToLong(Long::longValue).toArray();
		assertTrue(nodes.length > 1 << 16);
		for (boolean wideLabels : new boolean[] {false, true}) {
			int[] labels = random.ints(nodes.length, -1, 65_535).toArray(), distances = random.ints(nodes.length, -1, 65_535).toArray();
			labels[0] = distances[0] = 65_534;
			labels[1] = distances[1] = -1;
			(wideLabels ? labels : distances)[nodes.length / 2] = 65_535;
			var region = new GeodesicLandRegion(LandRuns.of(nodes), new long[0], labels.clone(), distances.clone(), new HydrologyBounds(0, 0, 16, 16), nodes[0]);
			assertEquals(nodes.length, region.nodeCount());
			for (int i = 0; i < nodes.length; i++) {
				assertEquals(nodes[i], region.node(i));
				assertEquals(labels[i], region.sourceOrdinalAtNode(i));
				assertEquals(distances[i], region.distanceStepsAtNode(i));
			}
			for (int x = -302; x <= 302; x++) for (int z = -122; z <= 122; z++) assertIndex(nodes, region, x, z);
			int[] far = {Integer.MIN_VALUE, -1, 0, Integer.MAX_VALUE};
			for (int x : far) for (int z : far) assertIndex(nodes, region, x, z);
			assertThrows(IndexOutOfBoundsException.class, () -> region.node(-1));
			assertThrows(IndexOutOfBoundsException.class, () -> region.node(nodes.length));
		}
	}

	private static void assertIndex(long[] nodes, GeodesicLandRegion region, int x, int z) {
		assertEquals(Math.max(-1, Arrays.binarySearch(nodes, pack(x, z))), region.indexOfFine(x, z));
	}

	/** The closure proof against the plain search over random masks around the origin: same verdict, same named defect. */
	@Test
	void closureProofNamesTheSameDefectAsTheSearch() {
		var random = new Random(20261222L);
		var verdicts = new HashMap<String, Integer>();
		for (int round = 0; round < 3000; round++) {
			int minX = -random.nextInt(20), minZ = -random.nextInt(20), width = 1 + random.nextInt(24), height = 1 + random.nextInt(24);
			double density = .45 + .55 * random.nextDouble();
			var land = new TreeSet<Long>();
			for (int x = minX; x < minX + width; x++) for (int z = minZ; z < minZ + height; z++) if (random.nextDouble() < density) land.add(pack(x, z));
			if (land.isEmpty()) continue;
			var mask = random.nextInt(4) == 0 ? land : component(land, land.first());
			if (random.nextInt(3) == 0) mask.removeIf(GeodesicLandRegion::onCoarseGrid);
			if (mask.isEmpty()) continue;
			long[] nodes = mask.stream().mapToLong(Long::longValue).toArray();
			long[] sources = mask.stream().filter(GeodesicLandRegion::onCoarseGrid).map(GeodesicLandRegion::coarseOf)
				.sorted(NearestCoarseLand::compareSigned).mapToLong(Long::longValue).toArray();
			int[] labels = new int[nodes.length], distances = new int[nodes.length];
			label(nodes, sources, labels, distances);
			if (sources.length > 0) {
				var inland = java.util.stream.IntStream.range(0, nodes.length).filter(i -> !GeodesicLandRegion.onCoarseGrid(nodes[i])).toArray();
				for (int damage = random.nextInt(3); damage > 0 && inland.length > 0; damage--) {
					int cell = inland[random.nextInt(inland.length)];
					if (random.nextBoolean()) labels[cell] = random.nextInt(sources.length);
					else distances[cell] = Math.clamp(distances[cell] + random.nextInt(5) - 2, 1, nodes.length - 1);
				}
			}
			String expected = searched(nodes, labels, distances), actual = "closed";
			try {
				var restored = GeodesicLandRegion.restore(nodes, sources, labels, distances);
				assertEquals(nodes.length, restored.nodeCount());
			} catch (IllegalArgumentException refused) {
				actual = refused.getMessage();
			}
			assertEquals(expected, actual, "round " + round);
			verdicts.merge(expected, 1, Integer::sum);
		}
		assertEquals(Set.of("closed", "Invalid geodesic region: nonwinning label/distance", "Invalid geodesic region: label has no geodesic predecessor",
			"Invalid geodesic region: disconnected region mask"), verdicts.keySet());
	}

	/** The runs of a mask and its sources are enough: the nearest source and the way to it come back as the plain search finds them. */
	@Test
	void runsAndSourcesRestoreTheWholeRegion() {
		var random = new Random(20261224L);
		int restored = 0, sourceFree = 0, parted = 0;
		for (int round = 0; round < 1500; round++) {
			int minX = -random.nextInt(30), minZ = -random.nextInt(30), width = 1 + random.nextInt(40), height = 1 + random.nextInt(40);
			double density = .45 + .55 * random.nextDouble();
			var land = new TreeSet<Long>();
			for (int x = minX; x < minX + width; x++) for (int z = minZ; z < minZ + height; z++) if (random.nextDouble() < density) land.add(pack(x, z));
			if (random.nextInt(3) == 0) land.removeIf(GeodesicLandRegion::onCoarseGrid);
			if (land.isEmpty()) continue;
			var mask = random.nextInt(4) == 0 ? land : component(land, land.first());
			long[] nodes = mask.stream().mapToLong(Long::longValue).toArray();
			long[] sources = mask.stream().filter(GeodesicLandRegion::onCoarseGrid).map(GeodesicLandRegion::coarseOf)
				.sorted(NearestCoarseLand::compareSigned).mapToLong(Long::longValue).toArray();
			var runs = runs(nodes);
			if (component(mask, mask.first()).size() < mask.size()) {
				assertMaskRefused("disconnected region mask", nodes.length, sources, runs);
				parted++;
				continue;
			}
			int[] labels = new int[nodes.length], distances = new int[nodes.length];
			label(nodes, sources, labels, distances);
			var region = restoreMask(nodes.length, sources, runs);
			compareRegions(GeodesicLandRegion.restore(nodes, sources, labels, distances), region);
			assertEquals(runs.size(), region.runCount());
			for (int run = 0; run < runs.size(); run++) {
				assertEquals(runs.get(run)[0], region.runStart(run));
				assertEquals(runs.get(run)[1], region.runNodes(run));
			}
			restored++;
			if (sources.length == 0) sourceFree++;
		}
		assertTrue(restored > 500 && sourceFree > 100 && parted > 100, restored + " restored, " + sourceFree + " without a source, " + parted + " in parts");
	}

	@Test
	void runsThatAreNotThoseOfTheMaskAreRefused() {
		long[] north = {pack(0, 0), 5}, south = {pack(0, -3), 3}, east = {pack(1, 0), 3}, source = {pack(0, 0)};
		assertEquals(11, restoreMask(11, source, List.of(north, south, east)).nodeCount());
		String run = "invalid run order, length or coordinate";
		assertMaskRefused(run, 11, source, List.of(south, north, east));
		assertMaskRefused(run, 11, source, List.of(new long[] {pack(0, 0), 2}, new long[] {pack(0, 2), 3}, south, east));
		assertMaskRefused(run, 11, source, List.of(north, new long[] {pack(0, 4), 3}, east));
		assertMaskRefused(run, 11, source, List.of(north, south, new long[] {pack(1, 0), 0}));
		assertMaskRefused(run, 11, source, List.of(north, south, new long[] {pack(1, 0), -3}));
		assertMaskRefused(run, 11, source, List.of(north, new long[] {pack(0, -3), 6}));
		assertMaskRefused(run, 10, source, List.of(north, south, east));
		assertMaskRefused(run, 2, new long[0], List.of(new long[] {pack(1, GeodesicLandRegion.MAX_GRID), 2}));
		assertMaskRefused("runs hold another number of nodes", 12, source, List.of(north, south, east));
		assertMaskRefused("invalid run count", 11, source, List.of());
		assertMaskRefused("source missing or extent exceeded", 11, new long[0], List.of(north, south, east));
		assertMaskRefused("source missing or extent exceeded", 11, new long[] {pack(1, 0)}, List.of(north, south, east));
	}

	/** Every run as its first node and its number of nodes. */
	private static List<long[]> runs(long[] nodes) {
		var runs = new ArrayList<long[]>();
		for (long node : nodes) {
			if (runs.isEmpty() || node != runs.getLast()[0] + runs.getLast()[1] || z(node) == 0) runs.add(new long[] {node, 1});
			else runs.getLast()[1]++;
		}
		return runs;
	}

	private static GeodesicLandRegion restoreMask(int nodes, long[] sources, List<long[]> runs) {
		return GeodesicLandRegion.restoreMask(nodes, sources.length, runs.size(), i -> sources[i], i -> runs.get(i)[0], i -> (int) runs.get(i)[1]);
	}

	private static void assertMaskRefused(String reason, int nodes, long[] sources, List<long[]> runs) {
		var refused = assertThrows(IllegalArgumentException.class, () -> restoreMask(nodes, sources, runs), reason);
		assertEquals("Invalid geodesic region: " + reason, refused.getMessage());
	}

	private static TreeSet<Long> component(Set<Long> land, long start) {
		var reached = new TreeSet<Long>(Set.of(start));
		var queue = new ArrayDeque<Long>(reached);
		while (!queue.isEmpty()) {
			long p = queue.remove();
			for (int[] step : GeodesicLandRegion.STEPS) {
				long q = pack(x(p) + step[0], z(p) + step[1]);
				if (land.contains(q) && reached.add(q)) queue.add(q);
			}
		}
		return reached;
	}

	/** Nearest source by steps, lowest ordinal on a tie. A cell no source reaches gets a value the table checks still accept. */
	private static void label(long[] nodes, long[] sources, int[] labels, int[] distances) {
		Arrays.fill(labels, sources.length == 0 ? -1 : 0);
		Arrays.fill(distances, sources.length == 0 ? -1 : Integer.MAX_VALUE);
		for (int ordinal = 0; ordinal < sources.length; ordinal++) {
			int start = Arrays.binarySearch(nodes, GeodesicLandRegion.fineOf(sources[ordinal]));
			var queue = new ArrayDeque<Integer>();
			distances[start] = 0;
			labels[start] = ordinal;
			queue.add(start);
			while (!queue.isEmpty()) {
				int i = queue.remove();
				for (int[] step : GeodesicLandRegion.STEPS) {
					int j = Arrays.binarySearch(nodes, pack(x(nodes[i]) + step[0], z(nodes[i]) + step[1]));
					if (j < 0 || distances[j] <= distances[i] + 1) continue;
					distances[j] = distances[i] + 1;
					labels[j] = ordinal;
					queue.add(j);
				}
			}
		}
		for (int i = 0; i < nodes.length; i++) if (distances[i] == Integer.MAX_VALUE) distances[i] = nodes.length - 1;
	}

	/** The breadth-first proof as it was before the ordered pass. */
	private static String searched(long[] nodes, int[] labels, int[] distances) {
		String prefix = "Invalid geodesic region: ";
		int[] queue = new int[nodes.length];
		boolean[] seen = new boolean[nodes.length];
		int tail = 1;
		seen[0] = true;
		for (int head = 0; head < tail; head++) {
			int i = queue[head], dist = distances[i];
			boolean predecessor = dist <= 0;
			for (int[] step : GeodesicLandRegion.STEPS) {
				int j = Arrays.binarySearch(nodes, pack(x(nodes[i]) + step[0], z(nodes[i]) + step[1]));
				if (j < 0) continue;
				if (!seen[j]) { seen[j] = true; queue[tail++] = j; }
				if (dist < 0) continue;
				int candidate = distances[j] + 1;
				if (candidate < dist || candidate == dist && labels[j] < labels[i]) return prefix + "nonwinning label/distance";
				if (candidate == dist && labels[j] == labels[i]) predecessor = true;
			}
			if (!predecessor) return prefix + "label has no geodesic predecessor";
		}
		return tail == nodes.length ? "closed" : prefix + "disconnected region mask";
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
