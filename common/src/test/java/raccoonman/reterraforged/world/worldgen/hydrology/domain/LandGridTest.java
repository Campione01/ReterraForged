package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Limits;

/**
 * The shared 16-grid LAND bits give every flood the region a plain flood over the terrain gives, with or without a sampling pool,
 * and a flood never waits for the pool: not in its queue, not for a pass a worker has started.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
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
				try { assertTrue(TestDeadlines.await(workerInside, 30, TimeUnit.SECONDS), "the worker started the tile's pass"); }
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
	void failingPassesChangeNoAnswerAndLeaveOneLineInTheLog() {
		var failedPasses = new AtomicInteger();
		TerrainSurfaceSampler failing = (x, z, out) -> {
			failedPasses.incrementAndGet();
			throw new IllegalStateException("the look-ahead failed");
		};
		var lines = passLines(() -> {
			var regions = new GeodesicLandRegions();
			regions.samplingPool(Runnable::run, 1);
			assertArrayEquals(reference(), nodes(flood(regions, TERRAIN, failing)));
		});
		assertTrue(failedPasses.get() > 100, "failing passes: " + failedPasses.get());
		assertEquals(1, lines.size(), lines.toString());
		assertEquals("the look-ahead failed", lines.get(0).getThrown().getMessage());

		assertEquals(0, passLines(() -> {
			var regions = new GeodesicLandRegions();
			regions.samplingPool(Runnable::run, 1);
			TerrainSurfaceSampler stopped = (x, z, out) -> { throw new java.util.concurrent.CancellationException("stopped"); };
			assertArrayEquals(reference(), nodes(flood(regions, TERRAIN, stopped)));
		}).size(), "a pass that was withdrawn is no failure");

		// One column the terrain cannot answer for: whoever asks meets the same failure with and without passes ahead of it.
		TerrainSurfaceSampler broken = (x, z, out) -> {
			if (x == 150 * 16 && z == 0) throw new IllegalStateException("no answer at " + x + ", " + z);
			TERRAIN.sample(x, z, out);
		};
		var ahead = new GeodesicLandRegions();
		ahead.samplingPool(Runnable::run, 1);
		for (var regions : java.util.List.of(new GeodesicLandRegions(), ahead)) {
			assertEquals("no answer at 2400, 0", assertThrows(IllegalStateException.class, () -> flood(regions, broken, broken)).getMessage());
		}
	}

	private static GeodesicLandRegion flood(GeodesicLandRegions regions, TerrainSurfaceSampler asking, TerrainSurfaceSampler pooled) {
		return regions.regionAt(0, 0, asking, pooled, () -> false, Limits.PRODUCTION, ignored -> {}, ignored -> {}).orElseThrow();
	}

	/** What is written into the log about passes that failed while the work runs. */
	private static java.util.List<LogEvent> passLines(Runnable work) {
		var logger = (Logger) LogManager.getLogger("ReTerraForged");
		var lines = new java.util.concurrent.CopyOnWriteArrayList<LogEvent>();
		var capture = new AbstractAppender("LandGridTest", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				if (event.getMessage().getFormattedMessage().contains("LAND could not be sampled ahead")) lines.add(event.toImmutable());
			}
		};
		capture.start();
		logger.addAppender(capture);
		try {
			work.run();
		} finally {
			logger.removeAppender(capture);
			capture.stop();
		}
		return lines;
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

	/** A pass reads many columns at once, a flood one by one. Both have to say the same of real terrain, or a region would hang on who came first. */
	@Test
	void aPassReadsRealTerrainAsTheSingleSampleDoesAndLeavesStoredBitsAlone() {
		TestContexts.bootstrapMinecraft();
		for (var preset : java.util.List.of(TestContexts.preset(), TestContexts.legacyTerrain(TestContexts.preset(), 0))) {
			preset.world().continent.continentScale = 600;
			var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 5, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
			try {
				var terrain = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
				var sample = new TerrainSurfaceSampler.Sample();
				var grid = new LandGrid();
				var cursor = new LandGrid.Cursor();
				terrain.sample(5 * 16, 7 * 16, sample);
				boolean stored = !sample.land();
				grid.store(cursor, 5, 7, stored);
				grid.heights = new LandHeights();
				// The passes over the tile and three rings around it run at once, on this thread.
				grid.samplingPool(Runnable::run, 3);
				grid.open(0, 0, terrain);
				assertEquals(7 * 7 * 32 * 32 - 1, grid.terrainSamples());
				var heights = grid.heights.reader();
				assertEquals(0, heights.height(5 * 16, 7 * 16));
				int land = 0, hits = 0;
				for (int gz = -3 * 32; gz < 4 * 32; gz++) for (int gx = -3 * 32; gx < 4 * 32; gx++) {
					terrain.sample(gx * 16, gz * 16, sample);
					boolean expected = gx == 5 && gz == 7 ? stored : sample.land();
					if (expected) land++;
					assertEquals(expected ? 1 : 0, grid.peek(cursor, gx, gz), gx + ", " + gz);
					float saved = heights.height(gx * 16, gz * 16);
					if (saved != 0) {
						assertTrue(sample.land());
						assertEquals(Float.floatToRawIntBits(sample.height()), Float.floatToRawIntBits(saved));
						hits++;
					}
				}
				assertTrue(land > 5_000 && land < 45_000, "land and sea: " + land);
				assertTrue(hits > 0);
			} finally {
				context.close();
			}
		}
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
