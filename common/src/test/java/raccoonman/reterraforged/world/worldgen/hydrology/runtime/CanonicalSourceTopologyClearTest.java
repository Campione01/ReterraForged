package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions.FloodStage;

/**
 * Review M3 and review 2, minor 1: with a store attached, the in-memory topology (regions, ownerships, the shared LAND bits) is
 * dropped when a computation ends, because the store answers from then on. A computation that ends while a lookup is inside the
 * topology (flooding, waiting for a flood) drops nothing: the clear waits until the last of them has left, and until the store
 * holds what they completed meanwhile; then it runs, with no further computation needed.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 180 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalSourceTopologyClearTest {
	private static final String FLOOD = "flood-of-A";

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	/** Island S around the origin, island A 40,000 blocks east and island B 40,000 blocks south. */
	static boolean land(int x, int z) {
		return Math.abs(x) <= 320 && Math.abs(z) <= 320 || Math.abs(x - 40_000) <= 1600 && Math.abs(z) <= 1600 || Math.abs(x) <= 320 && Math.abs(z - 40_000) <= 320;
	}

	/** A computation that is stopped as soon as it looks: it ends at once, as a superseded one does. */
	private static final LandmassSource.Work STOPPED = new LandmassSource.Work() {
		@Override public int nodeBudget() { return FluvialQuality.DRAFT.nodeBudget(); }
		@Override public int workers() { return 1; }
		@Override public boolean cancelled() { return true; }
		@Override public void progress(String stage, double fraction) { }
	};

	/**
	 * Review 3, item 3 (P08): the publisher's "nothing pending" signal is one of the moments the clear is looked at, and it comes
	 * from the publisher's thread whatever the lookups do. A computation has ended and asked for the clear; B's region is being
	 * written; A's flood is inside the topology. When B's write ends, nothing is cleared under A; when A has left and the
	 * store holds its region, the clear runs.
	 */
	@Test
	void thePublishersLastWriteEndingWhileAFloodIsInsideClearsNothing(@TempDir Path directory) throws Exception {
		var holding = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var holdPublisher = new java.util.concurrent.atomic.AtomicBoolean();
		var publisherHeld = new CountDownLatch(1);
		var releasePublisher = new CountDownLatch(1);
		java.util.function.LongSupplier storeHeap = () -> {
			if (holdPublisher.get() && StoredFloodWorld.onPublisher() && publisherHeld.getCount() > 0) {
				publisherHeld.countDown();
				try { TestDeadlines.await(releasePublisher, 60, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			}
			return StoredFloodWorld.AMPLE;
		};
		ExecutorService pool = Executors.newSingleThreadExecutor(task -> new Thread(task, FLOOD));
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceTopologyClearTest::land, () -> StoredFloodWorld.AMPLE, new java.util.concurrent.atomic.AtomicInteger(),
			storeHeap, () -> {})) {
			var plan = world.discover(0, 0).plans().getFirst();
			world.awaitPublications();
			world.topology().probeFloods(stage -> {
				if (stage == FloodStage.CLAIMED_FIRST && Thread.currentThread().getName().equals(FLOOD)) {
					holding.countDown();
					try { TestDeadlines.await(release, 60, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
				}
			});
			var flood = pool.submit(() -> world.discover(40_000 / 16, 0));
			assertTrue(TestDeadlines.await(holding, 60, TimeUnit.SECONDS), "A's flood holds its first tile");
			holdPublisher.set(true);
			assertEquals(1, world.discover(0, 40_000 / 16).plans().size());
			assertTrue(TestDeadlines.await(publisherHeld, 60, TimeUnit.SECONDS), "B's region is being written");
			assertThrows(CancellationException.class, () -> world.source.compute(plan, STOPPED));
			assertEquals(0, world.source.topologyClears());

			releasePublisher.countDown();
			world.awaitPublications();
			assertEquals(0, world.source.topologyClears(), "the publisher's last write cleared the topology under a running flood");
			assertEquals(2, world.topology().ownerships().size(), "S and B stay in memory while A's flood is inside");

			release.countDown();
			assertEquals(1, TestDeadlines.get(flood, 60, TimeUnit.SECONDS).plans().size());
			world.awaitPublications();
			assertEquals(1, world.source.topologyClears(), "the clear the computation asked for never ran");
			assertEquals(0, world.topology().ownerships().size());
		} finally {
			release.countDown();
			releasePublisher.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void aComputationEndingDuringAFloodClearsNothingUntilTheFloodHasLeftAndTheStoreHoldsItsRegion(@TempDir Path directory) throws Exception {
		var holding = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		// The publisher is held in the middle of writing A's region, where the store reads the free heap to verify it.
		var holdPublisher = new java.util.concurrent.atomic.AtomicBoolean();
		var publisherHeld = new CountDownLatch(1);
		var releasePublisher = new CountDownLatch(1);
		java.util.function.LongSupplier storeHeap = () -> {
			if (holdPublisher.get() && StoredFloodWorld.onPublisher() && publisherHeld.getCount() > 0) {
				publisherHeld.countDown();
				try { TestDeadlines.await(releasePublisher, 60, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			}
			return StoredFloodWorld.AMPLE;
		};
		ExecutorService pool = Executors.newSingleThreadExecutor(task -> new Thread(task, FLOOD));
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceTopologyClearTest::land, () -> StoredFloodWorld.AMPLE, new java.util.concurrent.atomic.AtomicInteger(),
			storeHeap, () -> {})) {
			// Any shared LAND bit is over the bound: the bits are dropped whenever the last lookup leaves the topology.
			world.source.idleLandTiles(0);
			var plan = world.discover(0, 0).plans().getFirst();
			world.awaitPublications();
			assertEquals(0, world.topology().landTiles());
			world.topology().probeFloods(stage -> {
				if (stage == FloodStage.CLAIMED_FIRST && Thread.currentThread().getName().equals(FLOOD)) {
					holding.countDown();
					try { TestDeadlines.await(release, 60, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
				}
			});
			var flood = pool.submit(() -> world.discover(40_000 / 16, 0));
			assertTrue(TestDeadlines.await(holding, 60, TimeUnit.SECONDS), "A's flood holds its first tile");
			int held = world.topology().landTiles();
			assertTrue(held > 0);

			// Another lookup floods B and leaves the topology while A's flood is inside it: the bits stay.
			assertEquals(1, world.discover(0, 40_000 / 16).plans().size());
			int tiles = world.topology().landTiles();
			assertTrue(tiles > held, "the LAND bits were dropped while a flood was reading them");

			assertThrows(CancellationException.class, () -> world.source.compute(plan, STOPPED));
			assertEquals(0, world.source.topologyClears(), "the topology was cleared under a running flood");
			assertTrue(world.topology().landTiles() >= tiles, "the LAND bits the flood reads were dropped");
			assertEquals(2, world.topology().ownerships().size(), "S and B stay in memory while a lookup is inside");

			holdPublisher.set(true);
			release.countDown();
			assertEquals(1, TestDeadlines.get(flood, 60, TimeUnit.SECONDS).plans().size());
			assertTrue(TestDeadlines.await(publisherHeld, 60, TimeUnit.SECONDS), "A's region is being written");
			assertEquals(3, world.source.geodesicBuilds(), "S, B and A were each flooded once");
			assertEquals(0, world.source.topologyClears(), "the topology was cleared before the store held A");
			assertEquals(3, world.topology().ownerships().size());
			assertEquals(0, world.topology().landTiles(), "the last lookup left: the LAND bits over the bound are dropped");

			// The store holds A now: the clear the computation asked for runs, and no other computation is needed for it.
			releasePublisher.countDown();
			world.awaitPublications();
			assertEquals(1, world.source.topologyClears(), "the clear asked for during the flood never ran");
			assertEquals(0, world.topology().ownerships().size());
			assertTrue(world.topology().retainedBytes() < (1L << 20), "the topology still holds " + world.topology().retainedBytes() + " bytes");
			assertEquals(1, world.discover(40_000 / 16 + 5, 3).plans().size());
			assertEquals(1, world.discover(4, 4).plans().size());
			assertEquals(3, world.source.geodesicBuilds(), "the store answers: nothing is flooded again");
		} finally {
			release.countDown();
			releasePublisher.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void aClearAskedForDuringALookupIsDoneWhenThatLookupLeavesWithoutANewRegion(@TempDir Path directory) throws Exception {
		var holding = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor(task -> new Thread(task, FLOOD));
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceTopologyClearTest::land)) {
			var plan = world.discover(0, 0).plans().getFirst();
			world.awaitPublications();
			world.topology().probeFloods(stage -> {
				if (stage == FloodStage.CLAIMED_FIRST && Thread.currentThread().getName().equals(FLOOD)) {
					holding.countDown();
					try { TestDeadlines.await(release, 60, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
				}
			});
			var flood = pool.submit(() -> world.discover(40_000 / 16, 0));
			assertTrue(TestDeadlines.await(holding, 60, TimeUnit.SECONDS));
			assertThrows(CancellationException.class, () -> world.source.compute(plan, STOPPED));
			assertEquals(0, world.source.topologyClears());

			// The flood is stopped (its thread is interrupted, as a chunk task is when the server stops it) and publishes nothing.
			flood.cancel(true);
			pool.shutdown();
			assertTrue(TestDeadlines.awaitTermination(pool, 60, TimeUnit.SECONDS));
			assertEquals(1, world.source.geodesicBuilds());
			assertEquals(1, world.source.topologyClears(), "the last lookup left: the clear a computation's end asked for is done");
			assertEquals(0, world.topology().ownerships().size());
		} finally {
			release.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void aClearAskedForIsNotDoneWhileAnotherComputationRuns(@TempDir Path directory) throws Exception {
		var holding = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var computing = new CountDownLatch(1);
		var endComputation = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor(task -> new Thread(task, FLOOD));
		ExecutorService computer = Executors.newSingleThreadExecutor();
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceTopologyClearTest::land)) {
			var plan = world.discover(0, 0).plans().getFirst();
			world.awaitPublications();
			world.topology().probeFloods(stage -> {
				if (stage == FloodStage.CLAIMED_FIRST && Thread.currentThread().getName().equals(FLOOD)) {
					holding.countDown();
					try { TestDeadlines.await(release, 60, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
				}
			});
			var flood = pool.submit(() -> world.discover(40_000 / 16, 0));
			assertTrue(TestDeadlines.await(holding, 60, TimeUnit.SECONDS));
			assertThrows(CancellationException.class, () -> world.source.compute(plan, STOPPED));

			// A second computation of S, held where it first asks whether it was stopped.
			var first = new java.util.concurrent.atomic.AtomicBoolean(true);
			LandmassSource.Work held = new LandmassSource.Work() {
				@Override public int nodeBudget() { return FluvialQuality.DRAFT.nodeBudget(); }
				@Override public int workers() { return 1; }
				@Override public void progress(String stage, double fraction) { }
				@Override public boolean cancelled() {
					if (first.compareAndSet(true, false)) {
						computing.countDown();
						try { TestDeadlines.await(endComputation, 60, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
					}
					return true;
				}
			};
			var computation = computer.submit(() -> world.source.compute(plan, held));
			assertTrue(TestDeadlines.await(computing, 60, TimeUnit.SECONDS), "the second computation runs");

			// The flood is stopped and its lookup leaves the topology while that computation uses it.
			flood.cancel(true);
			pool.shutdown();
			assertTrue(TestDeadlines.awaitTermination(pool, 60, TimeUnit.SECONDS));
			assertEquals(0, world.source.topologyClears(), "the topology was cleared under a running computation");
			assertEquals(1, world.topology().ownerships().size());

			endComputation.countDown();
			var ended = assertThrows(java.util.concurrent.ExecutionException.class, () -> TestDeadlines.get(computation, 60, TimeUnit.SECONDS));
			assertTrue(ended.getCause() instanceof CancellationException, String.valueOf(ended.getCause()));
			assertEquals(1, world.source.topologyClears(), "the end of the last computation clears");
			assertEquals(0, world.topology().ownerships().size());
		} finally {
			release.countDown();
			endComputation.countDown();
			pool.shutdownNow();
			computer.shutdownNow();
		}
	}
}
