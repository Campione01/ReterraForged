package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Limits;

/**
 * The shared 16-grid LAND bits give every flood the region a plain flood over the terrain gives, with or without a sampling pool,
 * and a flood never waits for the pool: not in its queue, not for a pass a worker has started.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LandGridTest {
	/** An island of about 20,000 grid nodes with sea holes and a long peninsula, crossing many 32-node tiles. */
	static boolean land(int gx, int gz) {
		boolean island = gx * gx + gz * gz < 80 * 80 || gz >= -2 && gz <= 2 && gx >= 0 && gx <= 200;
		return island && (Math.floorMod(gx * 31 + gz * 17, 11) != 0 || gx == 0 && gz == 0);
	}

	static final TerrainSurfaceSampler TERRAIN = (x, z, out) -> {
		boolean dry = land(Math.floorDiv(x, 16), Math.floorDiv(z, 16));
		out.set(dry ? 1 : 0, dry ? .75F : .25F, .25F, .5F, 0, 0);
	};

	@Test
	void projectionUsesPrefetchedLandBitsBeforeSamplingTheFilteredFieldAgain() {
		var cache = new CanonicalLandmassResolver.SharedCache(42L, new IslandDomainFingerprint("1".repeat(64)));
		cache.landBits().store(0, 0, true);
		var samples = new AtomicInteger();
		TerrainSurfaceSampler terrain = (x, z, output) -> {
			samples.incrementAndGet();
			output.set(1.0F, 0.75F, 0.25F, 0.5F, 0, 0);
		};
		var request = IslandDomainResolver.Request.create(42L, new IslandDomainFingerprint("1".repeat(64)), 8, 8, terrain);
		var scope = new CanonicalLandmassResolver().scope(request, cache);

		assertEquals(new CanonicalLandmassResolver.LandProjection(0, 0, 0), scope.projectKnownLand(8, 8));
		assertEquals(0, samples.get(), "the shared LAND grid avoids a duplicate filtered terrain sample");
	}

	@Test
	void lookAheadSamplesAndPublishesAnEntireLandTileOnAWorker() throws Exception {
		var sampledOnWorker = new CountDownLatch(1);
		var tileCompleted = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor(task -> {
			var thread = new Thread(task, "land-grid-prefetch-test");
			thread.setDaemon(true);
			return thread;
		});
		TerrainSurfaceSampler small = (x, z, out) -> {
			boolean worker = Thread.currentThread().getName().equals("land-grid-prefetch-test");
			if (worker) {
				sampledOnWorker.countDown();
				if (Math.floorDiv(x, 16) == LandGrid.MASK && Math.floorDiv(z, 16) == LandGrid.MASK) tileCompleted.countDown();
			}
			int gx = Math.floorDiv(x, 16), gz = Math.floorDiv(z, 16);
			boolean dry = gx >= 2 && gx <= 6 && gz >= 2 && gz <= 6;
			out.set(dry ? 1.0F : 0.0F, dry ? 0.75F : 0.25F, 0.25F, 0.5F, 0, 0);
		};
		try {
			var regions = new GeodesicLandRegions();
			regions.samplingPool(pool, 0);
			var region = regions.regionAt(4 * 16, 4 * 16, small, small, () -> false,
				Limits.PRODUCTION, ignored -> {}, ignored -> {}).orElseThrow();

			assertEquals(25, region.nodeCount());
			assertTrue(sampledOnWorker.await(10, TimeUnit.SECONDS), "the look-ahead invokes the terrain sampler on its worker");
			assertTrue(tileCompleted.await(10, TimeUnit.SECONDS), "the worker reaches the last cell in the requested tile");
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (regions.terrainSamples() < LandGrid.SIDE * LandGrid.SIDE && System.nanoTime() < deadline) Thread.sleep(1L);
			assertTrue(regions.terrainSamples() >= LandGrid.SIDE * LandGrid.SIDE,
				"the worker publishes every bit in the requested tile");
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void aRegionFloodedThroughTheSharedGridEqualsAPlainFloodWithAndWithoutAPool() {
		long[] expected = reference();
		ExecutorService pool = Executors.newFixedThreadPool(4, task -> {
			var thread = new Thread(task, "grid-test-sampler");
			thread.setDaemon(true);
			return thread;
		});
		try {
			for (boolean pooled : new boolean[] {false, true}) {
				var regions = new GeodesicLandRegions();
				if (pooled) regions.samplingPool(pool, 1);
				var region = regions.regionAt(0, 0, TERRAIN, TERRAIN, () -> false, Limits.PRODUCTION, ignored -> {}, ignored -> {}).orElseThrow();
				assertArrayEquals(expected, nodes(region), pooled ? "with a sampling pool" : "on the asking thread");
				assertTrue(regions.terrainSamples() > 0);
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void aFloodNeverWaitsInThePoolsQueue() {
		var regions = new GeodesicLandRegions();
		// A pool whose workers are all busy elsewhere: nothing handed to it ever starts.
		regions.samplingPool(task -> { }, 1);
		var region = regions.regionAt(0, 0, TERRAIN, TERRAIN, () -> false, Limits.PRODUCTION, ignored -> {}, ignored -> {}).orElseThrow();
		assertArrayEquals(reference(), nodes(region));
	}

	/**
	 * Review B1: a worker that started a tile's pass and then gets no CPU (here: it never returns from its first sample) must not
	 * hold up the flood that needs the tile. The flood samples what it needs itself and finishes while the worker is still stuck.
	 */
	@Test
	void aFloodNeverWaitsForAPassAWorkerHasStarted() throws Exception {
		var workerInside = new CountDownLatch(1);
		var releaseWorker = new CountDownLatch(1);
		var stuck = new AtomicBoolean();
		TerrainSurfaceSampler starved = (x, z, out) -> {
			if (stuck.compareAndSet(false, true)) {
				workerInside.countDown();
				try { releaseWorker.await(); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			}
			TERRAIN.sample(x, z, out);
		};
		var first = new AtomicBoolean(true);
		TerrainSurfaceSampler asking = (x, z, out) -> {
			// The flood's first own sample waits until the worker is inside the pass of the start's tile.
			if (first.getAndSet(false)) {
				try { assertTrue(workerInside.await(30, TimeUnit.SECONDS), "the worker started the tile's pass"); }
				catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			}
			TERRAIN.sample(x, z, out);
		};
		ExecutorService pool = Executors.newSingleThreadExecutor(task -> {
			var thread = new Thread(task, "grid-test-starved-sampler");
			thread.setDaemon(true);
			return thread;
		});
		try {
			var regions = new GeodesicLandRegions();
			regions.samplingPool(pool, 1);
			var region = regions.regionAt(0, 0, asking, starved, () -> false, Limits.PRODUCTION, ignored -> {}, ignored -> {}).orElseThrow();
			assertEquals(1, releaseWorker.getCount(), "the flood finished while the worker was still inside its first sample");
			assertArrayEquals(reference(), nodes(region));
		} finally {
			releaseWorker.countDown();
			pool.shutdownNow();
		}
	}

	/**
	 * A pass that fails is forgotten: the flood that needed the tile samples for itself, and the next caller to enter the tile
	 * hands it to the pool again (reviewer mutant R07).
	 */
	@Test
	void aFailedPassIsForgottenAndTheTileIsHandedToThePoolAgain() {
		// Two islets in the tile of nodes (0..31, 0..31).
		java.util.function.IntBinaryOperator islets = (gx, gz) -> gx >= 2 && gx <= 5 && gz >= 2 && gz <= 5 || gx >= 20 && gx <= 22 && gz >= 10 && gz <= 12 ? 1 : 0;
		TerrainSurfaceSampler plain = (x, z, out) -> {
			int dry = islets.applyAsInt(Math.floorDiv(x, 16), Math.floorDiv(z, 16));
			out.set(dry, dry, .25F, .5F, 0, 0);
		};
		var failing = new AtomicBoolean(true);
		var poolSamples = new AtomicInteger();
		TerrainSurfaceSampler pooled = (x, z, out) -> {
			if (failing.get()) throw new IllegalStateException("the pool's sampler failed");
			poolSamples.incrementAndGet();
			plain.sample(x, z, out);
		};
		var regions = new GeodesicLandRegions();
		// The pass runs at once, on the asking thread: the test needs no second thread.
		regions.samplingPool(Runnable::run, 0);
		var first = regions.regionAt(2 * 16, 2 * 16, plain, pooled, () -> false, Limits.PRODUCTION, ignored -> {}, ignored -> {}).orElseThrow();
		assertEquals(16, first.nodeCount(), "the flood sampled for itself when the pass failed");
		assertEquals(0, poolSamples.get());
		var bits = regions.landBits();
		assertEquals(-1, bits.peek(31, 31), "nobody sampled the far corner of the tile yet");
		failing.set(false);
		var second = regions.regionAt(20 * 16, 10 * 16, plain, pooled, () -> false, Limits.PRODUCTION, ignored -> {}, ignored -> {}).orElseThrow();
		assertEquals(9, second.nodeCount());
		assertTrue(poolSamples.get() > 0, "the tile was handed to the pool again");
		for (int gz = 0; gz < 32; gz++) for (int gx = 0; gx < 32; gx++) {
			assertEquals(islets.applyAsInt(gx, gz), bits.peek(gx, gz), "the second pass stored every bit of the tile: " + gx + ", " + gz);
		}
	}

	@Test
	void aPassDroppedByStoppedWorkersIsHandedToTheNextPool() {
		// Two islets in the tile of nodes (0..31, 0..31).
		java.util.function.IntBinaryOperator islets = (gx, gz) -> gx >= 2 && gx <= 5 && gz >= 2 && gz <= 5 || gx >= 20 && gx <= 22 && gz >= 10 && gz <= 12 ? 1 : 0;
		TerrainSurfaceSampler plain = (x, z, out) -> {
			int dry = islets.applyAsInt(Math.floorDiv(x, 16), Math.floorDiv(z, 16));
			out.set(dry, dry, .25F, .5F, 0, 0);
		};
		var regions = new GeodesicLandRegions();
		// Workers that are stopped before they run anything: every pass handed to them is dropped.
		java.util.List<Runnable> handed = new java.util.ArrayList<>();
		regions.samplingPool(handed::add, 0);
		assertEquals(16, regions.regionAt(2 * 16, 2 * 16, plain, plain, () -> false, Limits.PRODUCTION, ignored -> {}, ignored -> {}).orElseThrow().nodeCount());
		assertEquals(1, handed.size(), "the flood's tile was handed over once");
		((LandSamplers.Task) handed.get(0)).dropped();
		var ran = new AtomicInteger();
		regions.samplingPool(task -> {
			ran.incrementAndGet();
			task.run();
		}, 0);
		var bits = regions.landBits();
		assertEquals(-1, bits.peek(31, 31));
		// The other islet's flood enters the tile again.
		assertEquals(9, regions.regionAt(20 * 16, 10 * 16, plain, plain, () -> false, Limits.PRODUCTION, ignored -> {}, ignored -> {}).orElseThrow().nodeCount());
		assertEquals(1, ran.get(), "the dropped pass was handed to the new workers");
		assertEquals(0, bits.peek(31, 31), "and they stored the whole tile");
	}

	/**
	 * Review 2, mutant N03: a stored bit's LAND value is written before the bit is marked known, so a reader on another thread that
	 * sees it known sees its value (the jitter oracle found 2,530 wrong answers with the order the other way round). The test hook
	 * runs on the storing thread between the two writes, and the bit is read there: it is unknown, then known with its value.
	 */
	@Test
	void aBitIsKnownOnlyOnceItsLandValueIsStored() {
		var regions = new GeodesicLandRegions();
		var bits = regions.landBits();
		Thread self = Thread.currentThread();
		java.util.List<Integer> stored = new java.util.ArrayList<>(), sampled = new java.util.ArrayList<>(), sea = new java.util.ArrayList<>();
		var watching = new java.util.concurrent.atomic.AtomicReference<java.util.List<Integer>>();
		var at = new java.util.concurrent.atomic.AtomicReference<int[]>();
		LandGrid.afterWordStored = () -> {
			if (Thread.currentThread() == self && watching.get() != null) watching.get().add(bits.peek(at.get()[0], at.get()[1]));
		};
		try {
			watching.set(stored);
			at.set(new int[] {7, 9});
			bits.store(7, 9, true);
			watching.set(sampled);
			at.set(new int[] {0, 0});
			assertTrue(bits.land(0, 0, TERRAIN), "the origin is land");
			watching.set(sea);
			at.set(new int[] {1000, 1000});
			assertEquals(false, bits.land(1000, 1000, TERRAIN));
		} finally {
			LandGrid.afterWordStored = null;
		}
		assertEquals(java.util.List.of(-1, 1), stored, "a stored LAND bit was known before its value was");
		assertEquals(java.util.List.of(-1, 1), sampled, "a sampled LAND bit was known before its value was");
		assertEquals(java.util.List.of(0), sea, "a SEA bit is one write");
	}

	@Test
	void storedBitsAnswerWithoutSamplingAndUnknownBitsAreSampledOnce() {
		var regions = new GeodesicLandRegions();
		var samples = new AtomicInteger();
		TerrainSurfaceSampler counting = (x, z, out) -> {
			samples.incrementAndGet();
			TERRAIN.sample(x, z, out);
		};
		var bits = regions.landBits();
		assertEquals(-1, bits.peek(7, 9));
		bits.store(7, 9, true);
		assertEquals(1, bits.peek(7, 9));
		assertTrue(bits.land(7, 9, counting), "a stored bit is the answer");
		assertEquals(0, samples.get());
		assertEquals(land(1000, 3), bits.land(1000, 3, counting));
		assertEquals(land(1000, 3), regions.landBits().land(1000, 3, counting), "another reader shares the bit");
		assertEquals(1, samples.get());
		assertEquals(1, regions.terrainSamples());
	}

	private static long[] nodes(GeodesicLandRegion region) {
		long[] nodes = new long[region.nodeCount()];
		for (int i = 0; i < nodes.length; i++) nodes[i] = region.node(i);
		return nodes;
	}

	static long[] reference() {
		Set<Long> seen = new HashSet<>();
		var queue = new ArrayDeque<long[]>();
		seen.add(GeodesicLandRegion.pack(0, 0));
		queue.add(new long[] {0, 0});
		var land = new java.util.ArrayList<Long>();
		while (!queue.isEmpty()) {
			long[] at = queue.removeFirst();
			land.add(GeodesicLandRegion.pack((int) at[0], (int) at[1]));
			for (int[] step : GeodesicLandRegion.STEPS) {
				int nx = (int) at[0] + step[0], nz = (int) at[1] + step[1];
				if (land(nx, nz) && seen.add(GeodesicLandRegion.pack(nx, nz))) queue.add(new long[] {nx, nz});
			}
		}
		long[] nodes = land.stream().mapToLong(Long::longValue).toArray();
		Arrays.sort(nodes);
		return nodes;
	}
}
