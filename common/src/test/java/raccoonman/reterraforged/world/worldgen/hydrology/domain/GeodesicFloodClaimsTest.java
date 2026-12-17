package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Limits;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions.FloodStage;

/**
 * The region flood's claims: requests from different points of one unbuilt region complete exactly one flood between them, the
 * older flood wins a meeting unless the younger one has finished its search, floods of separate regions run at the same time, a
 * waiting flood holds no workspace, and a cancelled flood hands its region to whoever waits for it. Threads are ordered by the
 * flood's stage hook and by latches; a bounded wait only ends a test that has already failed.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class GeodesicFloodClaimsTest {
	private static final long WAIT_SECONDS = 30;

	/** LandGridTest's island around (0, 0) and a second island around grid (1000, 0). */
	static boolean land(int gx, int gz) {
		return LandGridTest.land(gx, gz) || LandGridTest.land(gx - 1000, gz);
	}

	private static TerrainSurfaceSampler terrain(Runnable eachSample) {
		return (x, z, out) -> {
			eachSample.run();
			boolean dry = land(Math.floorDiv(x, 16), Math.floorDiv(z, 16));
			out.set(dry ? 1 : 0, dry ? .75F : .25F, .25F, .5F, 0, 0);
		};
	}

	private static TerrainSurfaceSampler sampler(java.util.function.IntBinaryOperator land, java.util.function.IntBinaryOperator eachNode) {
		return (x, z, out) -> {
			int gx = Math.floorDiv(x, 16), gz = Math.floorDiv(z, 16);
			eachNode.applyAsInt(gx, gz);
			int dry = land.applyAsInt(gx, gz);
			out.set(dry, dry == 1 ? .75F : .25F, .25F, .5F, 0, 0);
		};
	}

	private static void await(CountDownLatch latch) {
		try {
			assertTrue(TestDeadlines.await(latch, WAIT_SECONDS, TimeUnit.SECONDS), "the flood fixture gate opened");
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
		}
	}

	private static GeodesicLandRegion flood(GeodesicLandRegions regions, int gx, int gz, TerrainSurfaceSampler sampler) {
		return flood(regions, gx, gz, sampler, () -> false, ignored -> {});
	}

	private static GeodesicLandRegion flood(GeodesicLandRegions regions, int gx, int gz, TerrainSurfaceSampler sampler, BooleanSupplier cancelled, LongConsumer preflight) {
		return regions.regionAt(gx * 16, gz * 16, sampler, sampler, cancelled, Limits.PRODUCTION, preflight, ignored -> {}).orElseThrow();
	}

	private static ExecutorService threads(String... names) {
		var next = new AtomicInteger();
		return Executors.newFixedThreadPool(names.length, task -> new Thread(task, names[next.getAndIncrement()]));
	}

	private static boolean on(String thread) { return Thread.currentThread().getName().equals(thread); }

	@Test
	void requestsFromTwoAndFromEightPointsOfOneUnbuiltRegionCompleteExactlyOneFlood() throws Exception {
		// Eight points in eight different tiles: every flood holds a tile before any of them goes on, so they meet inside the region.
		int[][] points = {{0, 0}, {40, 10}, {-30, -30}, {150, 0}, {10, -60}, {-70, 5}, {60, 40}, {190, 2}};
		for (int requests : new int[] {2, 8}) {
			var regions = new GeodesicLandRegions();
			var holding = new CountDownLatch(requests);
			regions.probe(stage -> {
				if (stage != FloodStage.CLAIMED_FIRST) return;
				holding.countDown();
				await(holding);
			});
			var sampler = terrain(() -> {});
			ExecutorService pool = Executors.newFixedThreadPool(requests);
			try {
				List<Future<GeodesicLandRegion>> results = new ArrayList<>();
				for (int i = 0; i < requests; i++) {
					int gx = points[i][0], gz = points[i][1];
					results.add(pool.submit(() -> flood(regions, gx, gz, sampler)));
				}
				var first = TestDeadlines.get(results.getFirst(), WAIT_SECONDS, TimeUnit.SECONDS);
				for (var result : results) assertSame(first, TestDeadlines.get(result, WAIT_SECONDS, TimeUnit.SECONDS), requests + " requests");
				assertEquals(0, holding.getCount(), "every flood held a tile at the same time");
				assertEquals(1, regions.stats().buildCount(), requests + " requests built the region once");
				assertEquals(0, regions.duplicateFloods());
				assertTrue(regions.yieldedFloods() >= requests - 1, "every flood but one stopped for another");
				assertEquals(0, regions.floodsInFlight());
				assertArrayEquals(LandGridTest.reference(), nodes(first));
			} finally {
				pool.shutdownNow();
			}
		}
	}

	/**
	 * Reviewer mutant R01, and the review's m1: an older flood that reaches a tile of a younger one after that one's last claim.
	 * The younger has finished its search, so the older one stops for it and one flood publishes.
	 */
	@Test
	void anOlderFloodStopsForAYoungerOneThatHasFinishedItsSearch() throws Exception {
		var regions = new GeodesicLandRegions();
		var olderAsked = new CountDownLatch(1);
		var youngerSearched = new CountDownLatch(1);
		var olderStoppedOrDone = new CountDownLatch(1);
		var olderYields = new AtomicInteger();
		regions.probe(stage -> {
			if (stage == FloodStage.SEARCHED && on("younger")) {
				youngerSearched.countDown();
				await(olderStoppedOrDone);
			}
			if (stage == FloodStage.YIELDED && on("older")) {
				olderYields.incrementAndGet();
				olderStoppedOrDone.countDown();
			}
		});
		var first = new AtomicBoolean(true);
		// The older request is held at its start's sample: it has its age and no tile yet.
		var held = terrain(() -> {
			if (on("older") && first.getAndSet(false)) {
				olderAsked.countDown();
				await(youngerSearched);
			}
		});
		ExecutorService pool = threads("older", "younger");
		try {
			var older = pool.submit(() -> {
				try { return flood(regions, 0, 0, held); } finally { olderStoppedOrDone.countDown(); }
			});
			assertTrue(TestDeadlines.await(olderAsked, WAIT_SECONDS, TimeUnit.SECONDS));
			var younger = pool.submit(() -> flood(regions, 40, 10, held));
			var region = TestDeadlines.get(younger, WAIT_SECONDS, TimeUnit.SECONDS);
			assertSame(region, TestDeadlines.get(older, WAIT_SECONDS, TimeUnit.SECONDS));
			assertEquals(1, olderYields.get(), "the older flood stopped for the one that had finished its search");
			assertEquals(1, regions.stats().buildCount());
			assertEquals(0, regions.duplicateFloods());
			assertEquals(0, regions.floodsInFlight());
		} finally {
			youngerSearched.countDown();
			olderStoppedOrDone.countDown();
			pool.shutdownNow();
		}
	}

	/**
	 * The review's m1: a flood whose tiles an older flood takes after its last claim. The younger flood has no claim left to
	 * notice it at; ending its search fails instead, so it stops and the older flood, already past its own search, publishes alone.
	 */
	@Test
	void aFloodDisplacedAfterItsLastClaimStopsAtTheEndOfItsSearch() throws Exception {
		var regions = new GeodesicLandRegions();
		// A line of 41 nodes. Flooded from its east end, the last node accepted is (0, 0) and the last sample is the SEA node (0, 1).
		java.util.function.IntBinaryOperator line = (gx, gz) -> gz == 0 && gx >= 0 && gx <= 40 ? 1 : 0;
		var olderAsked = new CountDownLatch(1);
		var youngerAtLastSample = new CountDownLatch(1);
		var olderSearchedOrDone = new CountDownLatch(1);
		var youngerStoppedOrDone = new CountDownLatch(1);
		var yielded = new ConcurrentLinkedQueue<String>();
		regions.probe(stage -> {
			if (stage == FloodStage.SEARCHED && on("older")) {
				olderSearchedOrDone.countDown();
				await(youngerStoppedOrDone);
			}
			if (stage == FloodStage.YIELDED) {
				yielded.add(Thread.currentThread().getName());
				if (on("younger")) youngerStoppedOrDone.countDown();
			}
		});
		var olderFirst = new AtomicBoolean(true);
		var sampler = sampler(line, (gx, gz) -> {
			if (on("older") && olderFirst.getAndSet(false)) {
				olderAsked.countDown();
				await(youngerAtLastSample);
			}
			if (on("younger") && gx == 0 && gz == 1) {
				youngerAtLastSample.countDown();
				await(olderSearchedOrDone);
			}
			return 0;
		});
		ExecutorService pool = threads("older", "younger");
		try {
			var older = pool.submit(() -> {
				try { return flood(regions, 0, 0, sampler); } finally { olderSearchedOrDone.countDown(); }
			});
			assertTrue(TestDeadlines.await(olderAsked, WAIT_SECONDS, TimeUnit.SECONDS));
			var younger = pool.submit(() -> {
				try { return flood(regions, 40, 0, sampler); } finally { youngerStoppedOrDone.countDown(); }
			});
			var region = TestDeadlines.get(older, WAIT_SECONDS, TimeUnit.SECONDS);
			assertSame(region, TestDeadlines.get(younger, WAIT_SECONDS, TimeUnit.SECONDS));
			assertEquals(41, region.nodeCount());
			assertEquals(List.of("younger"), List.copyOf(yielded), "the displaced flood stopped at the end of its search");
			assertEquals(1, regions.stats().buildCount(), "one flood published the region");
			assertEquals(0, regions.duplicateFloods());
		} finally {
			youngerAtLastSample.countDown();
			olderSearchedOrDone.countDown();
			youngerStoppedOrDone.countDown();
			pool.shutdownNow();
		}
	}

	/**
	 * The age order (reviewer mutant R03) and the empty workspace of a waiting flood (R11): a younger flood that reaches a tile
	 * of an older one that is still searching stops, reports an empty workspace and waits; the older one is not disturbed.
	 */
	@Test
	void aYoungerFloodStopsForAnOlderOneAndWaitsWithAnEmptyWorkspace() throws Exception {
		var regions = new GeodesicLandRegions();
		var olderHolding = new CountDownLatch(1);
		var youngerStoppedOrDone = new CountDownLatch(1);
		var yielded = new ConcurrentLinkedQueue<String>();
		var youngerPreflight = new AtomicLong(-1);
		var youngerWaitsEmpty = new AtomicBoolean();
		regions.probe(stage -> {
			if (stage == FloodStage.CLAIMED_FIRST && on("older")) {
				olderHolding.countDown();
				await(youngerStoppedOrDone);
			}
			if (stage == FloodStage.YIELDED) {
				yielded.add(Thread.currentThread().getName());
				if (on("younger")) {
					youngerWaitsEmpty.set(youngerPreflight.get() == regions.retainedBytes());
					youngerStoppedOrDone.countDown();
				}
			}
		});
		var plain = terrain(() -> {});
		ExecutorService pool = threads("older", "younger");
		try {
			var older = pool.submit(() -> flood(regions, 0, 0, plain));
			assertTrue(TestDeadlines.await(olderHolding, WAIT_SECONDS, TimeUnit.SECONDS));
			var younger = pool.submit(() -> {
				try { return flood(regions, 40, 10, plain, () -> false, youngerPreflight::set); } finally { youngerStoppedOrDone.countDown(); }
			});
			var region = TestDeadlines.get(older, WAIT_SECONDS, TimeUnit.SECONDS);
			assertSame(region, TestDeadlines.get(younger, WAIT_SECONDS, TimeUnit.SECONDS));
			assertEquals(List.of("younger"), List.copyOf(yielded), "the younger flood stopped, the older one did not");
			assertTrue(youngerWaitsEmpty.get(), "the waiting flood reported an empty workspace: " + youngerPreflight.get());
			assertEquals(1, regions.stats().buildCount());
			assertEquals(0, regions.duplicateFloods());
		} finally {
			youngerStoppedOrDone.countDown();
			pool.shutdownNow();
		}
	}

	/** LandGridTest's island and a 3 by 3 islet six nodes off its coast, in a 32 by 32 tile the island's flood also covers. */
	static boolean withIslet(int gx, int gz) {
		return LandGridTest.land(gx, gz) || gx >= 75 && gx <= 77 && gz >= 40 && gz <= 42;
	}

	/**
	 * Reviewer mutant R02: a flood displaced by the older flood of ANOTHER region (they share a tile) waits for it, finds its own
	 * start still unpublished, and floods again; it must not go on yielding to a flood that is long done.
	 */
	@Test
	void aFloodDisplacedByAnotherRegionsOlderFloodFloodsAgainAfterIt() throws Exception {
		var regions = new GeodesicLandRegions();
		var isletAsked = new CountDownLatch(1);
		var islandHoldsSharedTile = new CountDownLatch(1);
		var isletDone = new CountDownLatch(1);
		var islandYields = new AtomicInteger();
		var giveUp = new AtomicBoolean();
		var displaced = new AtomicBoolean();
		var sampledWhileDisplaced = new AtomicInteger();
		var sampledBeforeStopping = new AtomicInteger(-1);
		regions.probe(stage -> {
			if (stage == FloodStage.YIELDED && on("island")) {
				sampledBeforeStopping.compareAndSet(-1, sampledWhileDisplaced.get());
				if (islandYields.incrementAndGet() > 3) giveUp.set(true);
			}
		});
		var isletFirst = new AtomicBoolean(true);
		var sampler = sampler((gx, gz) -> withIslet(gx, gz) ? 1 : 0, (gx, gz) -> {
			// The islet's request is the older one; it is held at its start's sample, before it claims anything.
			if (on("islet") && isletFirst.getAndSet(false)) {
				isletAsked.countDown();
				await(islandHoldsSharedTile);
			}
			if (on("island") && displaced.get()) sampledWhileDisplaced.incrementAndGet();
			// The island's flood reaches the far end of its peninsula long after the tile it shares with the islet.
			if (on("island") && gx == 150 && gz == 0) {
				islandHoldsSharedTile.countDown();
				await(isletDone);
				displaced.set(true);
			}
			return 0;
		});
		ExecutorService pool = threads("islet", "island");
		try {
			var islet = pool.submit(() -> {
				try { return flood(regions, 75, 40, sampler); } finally { isletDone.countDown(); }
			});
			assertTrue(TestDeadlines.await(isletAsked, WAIT_SECONDS, TimeUnit.SECONDS));
			var island = pool.submit(() -> flood(regions, 0, 0, sampler, giveUp::get, ignored -> {}));
			assertEquals(9, TestDeadlines.get(islet, WAIT_SECONDS, TimeUnit.SECONDS).nodeCount());
			var region = TestDeadlines.get(island, WAIT_SECONDS, TimeUnit.SECONDS);
			assertTrue(region.indexOfFine(69, 40) >= 0, "the island reaches the islet's tile");
			assertArrayEquals(LandGridTest.reference(), nodes(region));
			assertEquals(1, islandYields.get(), "displaced once, by the islet's older flood");
			assertEquals(0, sampledBeforeStopping.get(), "the displaced flood went on sampling before it stopped (reviewer mutant R08)");
			assertEquals(2, regions.stats().buildCount(), "the islet once and the island once");
			assertEquals(0, regions.duplicateFloods());
			assertEquals(0, regions.floodsInFlight());
		} finally {
			islandHoldsSharedTile.countDown();
			isletDone.countDown();
			pool.shutdownNow();
		}
	}

	/**
	 * Reviewer mutant R12: a flood claims the tiles of its LAND nodes only. A square island that fills one tile classifies SEA
	 * nodes in the neighbouring tiles; an islet in one of those tiles is flooded meanwhile without meeting it.
	 */
	@Test
	void seaNodesClaimNoTileSoANeighbouringRegionFloodsMeanwhile() throws Exception {
		var regions = new GeodesicLandRegions();
		java.util.function.IntBinaryOperator land = (gx, gz) -> gx >= 0 && gx <= 31 && gz >= 0 && gz <= 31 || gx >= 40 && gx <= 42 && gz >= 10 && gz <= 12 ? 1 : 0;
		var sampler = sampler(land, (gx, gz) -> 0);
		var squareSearched = new CountDownLatch(1);
		var isletStoppedOrDone = new CountDownLatch(1);
		regions.probe(stage -> {
			if (stage == FloodStage.SEARCHED && on("square")) {
				squareSearched.countDown();
				await(isletStoppedOrDone);
			}
			if (stage == FloodStage.YIELDED && on("islet")) isletStoppedOrDone.countDown();
		});
		ExecutorService pool = threads("square", "islet");
		try {
			var square = pool.submit(() -> flood(regions, 0, 0, sampler));
			assertTrue(TestDeadlines.await(squareSearched, WAIT_SECONDS, TimeUnit.SECONDS));
			var islet = pool.submit(() -> {
				try { return flood(regions, 40, 10, sampler); } finally { isletStoppedOrDone.countDown(); }
			});
			assertEquals(9, TestDeadlines.get(islet, WAIT_SECONDS, TimeUnit.SECONDS).nodeCount());
			assertEquals(1024, TestDeadlines.get(square, WAIT_SECONDS, TimeUnit.SECONDS).nodeCount());
			assertEquals(0, regions.yieldedFloods(), "the islet's flood met the square's claim on a tile the square has only SEA in");
			assertEquals(2, regions.stats().buildCount());
		} finally {
			isletStoppedOrDone.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void twoFloodsOfAnIsletInAFinishedRegionsTilesMeetAndFloodOnce() throws Exception {
		var regions = new GeodesicLandRegions();
		var plain = sampler((gx, gz) -> withIslet(gx, gz) ? 1 : 0, (gx, gz) -> 0);
		var island = flood(regions, 0, 0, plain);
		assertTrue(island.indexOfFine(69, 40) >= 0, "the island reaches the islet's tile");
		var started = new CountDownLatch(2);
		var firstSample = ThreadLocal.withInitial(() -> Boolean.TRUE);
		// Both requests are at their start's sample, neither holding a tile, before either goes on.
		var meeting = sampler((gx, gz) -> withIslet(gx, gz) ? 1 : 0, (gx, gz) -> {
			if (firstSample.get()) {
				firstSample.set(Boolean.FALSE);
				started.countDown();
				await(started);
			}
			return 0;
		});
		// Fresh bits, so that both requests sample their start.
		regions.clearLandBits();
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			var a = pool.submit(() -> flood(regions, 75, 40, meeting));
			var b = pool.submit(() -> flood(regions, 77, 42, meeting));
			var islet = TestDeadlines.get(a, WAIT_SECONDS, TimeUnit.SECONDS);
			assertSame(islet, TestDeadlines.get(b, WAIT_SECONDS, TimeUnit.SECONDS));
			assertEquals(9, islet.nodeCount());
			assertEquals(2, regions.stats().buildCount(), "the island once and the islet once");
			assertEquals(0, regions.duplicateFloods());
			assertEquals(0, regions.floodsInFlight());
		} finally {
			pool.shutdownNow();
		}
	}

	/**
	 * A request held up before its flood claimed anything, while a later request floods and publishes the region and gives its
	 * tiles back: the first request's flood claims a free tile, finds its start published, and stops.
	 */
	@Test
	void aFloodThatClaimsItsFirstTileAfterItsRegionWasPublishedStops() throws Exception {
		var regions = new GeodesicLandRegions();
		var heldUp = new CountDownLatch(1);
		var published = new CountDownLatch(1);
		var first = new AtomicBoolean(true);
		TerrainSurfaceSampler slow = terrain(() -> {
			if (!first.getAndSet(false)) return;
			heldUp.countDown();
			await(published);
		});
		var plain = terrain(() -> {});
		ExecutorService pool = Executors.newFixedThreadPool(1);
		try {
			// The held-up request's first sample is its start, before its flood's first claim.
			var early = pool.submit(() -> flood(regions, 0, 0, slow));
			assertTrue(TestDeadlines.await(heldUp, WAIT_SECONDS, TimeUnit.SECONDS));
			var region = flood(regions, 40, 10, plain);
			published.countDown();
			assertSame(region, TestDeadlines.get(early, WAIT_SECONDS, TimeUnit.SECONDS));
			assertEquals(1, regions.stats().buildCount(), "the held-up request did not flood the region again");
			assertEquals(0, regions.duplicateFloods());
		} finally {
			published.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void floodsOfSeparateRegionsRunAtTheSameTime() throws Exception {
		var regions = new GeodesicLandRegions();
		var firstHolding = new CountDownLatch(1);
		var secondDone = new CountDownLatch(1);
		var waitedInVain = new AtomicBoolean();
		// The first island's flood holds its first tile until the second island's flood has finished: one lock for every flood never ends.
		regions.probe(stage -> {
			if (stage == FloodStage.CLAIMED_FIRST && on("first")) {
				firstHolding.countDown();
				try { if (!TestDeadlines.await(secondDone, WAIT_SECONDS, TimeUnit.SECONDS)) waitedInVain.set(true); }
				catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			}
		});
		var plain = terrain(() -> {});
		ExecutorService pool = threads("first");
		try {
			var a = pool.submit(() -> flood(regions, 0, 0, plain));
			assertTrue(TestDeadlines.await(firstHolding, WAIT_SECONDS, TimeUnit.SECONDS));
			var b = flood(regions, 1000, 0, plain);
			secondDone.countDown();
			var regionA = TestDeadlines.get(a, WAIT_SECONDS, TimeUnit.SECONDS);
			assertFalse(waitedInVain.get(), "the second flood did not finish while the first ran");
			assertEquals(2, regions.stats().buildCount());
			assertEquals(0, regions.yieldedFloods());
			assertTrue(regionA.indexOfFine(0, 0) >= 0 && b.indexOfFine(1000, 0) >= 0);
		} finally {
			secondDone.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void aCancelledFloodHandsItsRegionToTheRequestWaitingForIt() throws Exception {
		var regions = new GeodesicLandRegions();
		var cancel = new AtomicBoolean();
		var olderHolding = new CountDownLatch(1);
		var youngerWaits = new CountDownLatch(1);
		// The older flood holds its first tile until the younger one has met it and waits; then the older one is cancelled.
		regions.probe(stage -> {
			if (stage == FloodStage.CLAIMED_FIRST && on("older")) {
				olderHolding.countDown();
				await(youngerWaits);
				cancel.set(true);
			}
			if (stage == FloodStage.YIELDED && !on("older")) youngerWaits.countDown();
		});
		var plain = terrain(() -> {});
		ExecutorService pool = threads("older");
		try {
			var a = pool.submit(() -> flood(regions, 0, 0, plain, cancel::get, ignored -> {}));
			assertTrue(TestDeadlines.await(olderHolding, WAIT_SECONDS, TimeUnit.SECONDS));
			var region = flood(regions, 1, 0, plain);
			var failure = assertInstanceOf(java.util.concurrent.ExecutionException.class, org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
				() -> TestDeadlines.get(a, WAIT_SECONDS, TimeUnit.SECONDS)));
			assertInstanceOf(CancellationException.class, failure.getCause());
			assertTrue(region.indexOfFine(0, 0) >= 0);
			assertEquals(1, regions.stats().buildCount());
			assertTrue(regions.yieldedFloods() >= 1, "the younger request waited for the older flood");
			assertEquals(0, regions.floodsInFlight(), "no claim outlives its flood");
		} finally {
			youngerWaits.countDown();
			cancel.set(true);
			pool.shutdownNow();
		}
	}

	private static long[] nodes(GeodesicLandRegion region) {
		long[] nodes = new long[region.nodeCount()];
		for (int i = 0; i < nodes.length; i++) nodes[i] = region.node(i);
		return nodes;
	}
}
