package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;

/**
 * Review 2, MAJOR 1: no request writes to the world's store, and no request waits for a write or fails with one. Completed
 * regions are written by the source's publisher on its own thread, one after another, while the requests answer from memory: a
 * request that completes a region while another region is being written returns at once, and its region is written after the one
 * in hand. A write that fails is tried again once the requests in flight have left, and given up after its tries; a region given
 * up is written when it is flooded again after the next clear. Close writes what is queued.
 * <p>
 * A publication is held in the middle, after its geometry file and before its catalog entry, where the store reads the free heap
 * for its verification read; the hook holds whichever thread gets there first, so a request that wrote would be held itself.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 180 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalSourceStorePublicationTest {
	private static final int W = 40_000 / 16, N = 40_000 / 16;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	/** Island S around the origin, island W (the one being written) 40,000 blocks east, island N 40,000 blocks south. */
	static boolean land(int x, int z) {
		return Math.abs(x) <= 320 && Math.abs(z) <= 320 || Math.abs(x - 40_000) <= 800 && Math.abs(z) <= 800 || Math.abs(x) <= 320 && Math.abs(z - 40_000) <= 320;
	}

	private static final LandmassSource.Work COMPUTE = new LandmassSource.Work() {
		@Override public int nodeBudget() { return FluvialQuality.DRAFT.nodeBudget(); }
		@Override public int workers() { return 1; }
		@Override public boolean cancelled() { return false; }
		@Override public void progress(String stage, double fraction) { }
	};

	private static final LandmassSource.Work STOPPED = new LandmassSource.Work() {
		@Override public int nodeBudget() { return FluvialQuality.DRAFT.nodeBudget(); }
		@Override public int workers() { return 1; }
		@Override public boolean cancelled() { return true; }
		@Override public void progress(String stage, double fraction) { }
	};

	/** Holds the first thread that reads the store's free heap while {@code hold} is set, until {@code finish}. */
	private static final class Hold {
		final AtomicBoolean on = new AtomicBoolean();
		final AtomicReference<String> held = new AtomicReference<>();
		final CountDownLatch inside = new CountDownLatch(1), finish = new CountDownLatch(1);

		LongSupplier heap() {
			return () -> {
				if (this.on.get() && this.held.compareAndSet(null, Thread.currentThread().getName())) {
					this.inside.countDown();
					try { TestDeadlines.await(this.finish, 120, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
				}
				return StoredFloodWorld.AMPLE;
			};
		}
	}

	private static StoredFloodWorld open(Path directory, LongSupplier storeHeap) throws Exception {
		return open(directory, storeHeap, System::nanoTime);
	}

	private static StoredFloodWorld open(Path directory, LongSupplier storeHeap, LongSupplier publisherClock) throws Exception {
		return StoredFloodWorld.open(directory, CanonicalSourceStorePublicationTest::land, () -> StoredFloodWorld.AMPLE, new AtomicInteger(), storeHeap, () -> {}, publisherClock);
	}

	/** Whether the request answered while the write stayed held. */
	private static boolean answered(Future<?> request) throws Exception {
		try {
			TestDeadlines.get(request, 60, TimeUnit.SECONDS);
			return true;
		} catch (TimeoutException waited) {
			return false;
		}
	}

	@Test
	void noRequestWritesToTheStoreAndNoneWaitsForAWrite(@TempDir Path directory) throws Exception {
		var hold = new Hold();
		Set<String> writers = ConcurrentHashMap.newKeySet();
		ExecutorService requests = Executors.newFixedThreadPool(4, task -> new Thread(task, "request"));
		String storedS, memoryW, firstTouchN;
		var world = open(directory, hold.heap());
		try {
			world.onStoreWrite(writers::add);
			storedS = StoredFloodWorld.describe(world.discover(0, 0));
			world.awaitPublications();
			assertEquals(1, world.source.publications().written());
			hold.on.set(true);
			// The first touch of W hands its region over and answers; the publisher is held in the middle of writing it.
			var touchW = requests.submit(() -> StoredFloodWorld.describe(world.discover(W, 0)));
			assertTrue(answered(touchW), "the first touch of W waited for its region to be written");
			assertTrue(TestDeadlines.await(hold.inside, 60, TimeUnit.SECONDS), "W's region is being written");
			assertEquals(CanonicalLandmassSource.PUBLISHER_THREAD, hold.held.get(), "a request wrote W's region");

			// While W is written: a cell the store holds, another cell of W, and the first touch of N, whose region queues behind W's.
			var stored = requests.submit(() -> StoredFloodWorld.describe(world.discover(3, 2)));
			var sameRegion = requests.submit(() -> StoredFloodWorld.describe(world.discover(W + 9, 4)));
			var touchN = requests.submit(() -> StoredFloodWorld.describe(world.discover(0, N)));
			assertTrue(answered(stored) && answered(sameRegion), "a request waited for W's publication");
			assertTrue(answered(touchN), "the first touch of N waited for the publication of another region");
			assertEquals(storedS, stored.get());
			memoryW = touchW.get();
			assertEquals(memoryW.substring(0, memoryW.indexOf(' ')), sameRegion.get().substring(0, memoryW.indexOf(' ')), "one landmass for both cells of W");
			firstTouchN = touchN.get();
			assertEquals(1, hold.finish.getCount(), "the publication of W was still held while every request answered");
			assertEquals(1, world.source.publications().written(), "only S was written");
			assertEquals(3, world.source.geodesicBuilds(), "S, W and N were each flooded once");

			hold.finish.countDown();
			world.awaitPublications();
			assertEquals(new StorePublisher.Counts(3, 0, 0, 0), world.source.publications());
			assertEquals(Set.of(CanonicalLandmassSource.PUBLISHER_THREAD), writers, "who wrote to the store");
		} finally {
			hold.finish.countDown();
			requests.shutdownNow();
			world.close();
		}

		// The next session finds all three regions in the store: nothing is flooded again, and the answers are the same.
		try (var next = StoredFloodWorld.open(directory, CanonicalSourceStorePublicationTest::land)) {
			assertEquals(storedS, StoredFloodWorld.describe(next.discover(3, 2)));
			assertEquals(memoryW, StoredFloodWorld.describe(next.discover(W, 0)));
			assertEquals(firstTouchN, StoredFloodWorld.describe(next.discover(0, N)));
			assertEquals(0, next.source.geodesicBuilds(), "every region came from the store");
		}
	}

	@Test
	void aWriteThatFailsFailsNoRequestAndIsTriedAgainOnceItsWaitIsOverAndTheRequestsHaveLeft(@TempDir Path directory) throws Exception {
		// The publisher's first verification read finds the heap short: the store refuses that write.
		var refusals = new AtomicInteger(1);
		var clock = new AtomicLong();
		LongSupplier storeHeap = () -> StoredFloodWorld.onPublisher() && refusals.getAndDecrement() > 0 ? 1L : StoredFloodWorld.AMPLE;
		String answer;
		try (var world = open(directory, storeHeap, clock::get)) {
			answer = StoredFloodWorld.describe(world.discover(0, 0));
			world.awaitPublications();
			assertEquals(new StorePublisher.Counts(0, 1, 0, 0), world.source.publications(), "the store refused the write; the request answered");
			// S is not in the store, so a request about it goes inside the topology and leaves it; before the wait is over, nothing is tried.
			assertEquals(answer, StoredFloodWorld.describe(world.discover(0, 0)));
			world.awaitPublications();
			assertEquals(new StorePublisher.Counts(0, 1, 0, 0), world.source.publications(), "tried again before its wait was over");
			clock.addAndGet(StorePublisher.RETRY_DELAY_NANOS);
			assertEquals(answer, StoredFloodWorld.describe(world.discover(0, 0)));
			world.awaitPublications();
			assertEquals(new StorePublisher.Counts(1, 1, 0, 0), world.source.publications(), "the write was tried again once the request had left, and the store holds S");
			assertEquals(1, world.source.geodesicBuilds());
		}
		try (var next = StoredFloodWorld.open(directory, CanonicalSourceStorePublicationTest::land)) {
			assertEquals(answer, StoredFloodWorld.describe(next.discover(0, 0)));
			assertEquals(0, next.source.geodesicBuilds(), "the region the second try wrote came from the store");
		}
	}

	@Test
	void aWriteThatKeepsFailingIsGivenUpAndItsRegionIsWrittenWhenItIsFloodedAgainAfterTheClear(@TempDir Path directory) throws Exception {
		var refusing = new AtomicBoolean(true);
		var clock = new AtomicLong();
		LongSupplier storeHeap = () -> StoredFloodWorld.onPublisher() && refusing.get() ? 1L : StoredFloodWorld.AMPLE;
		String answer;
		try (var world = open(directory, storeHeap, clock::get)) {
			var first = world.discover(0, 0);
			answer = StoredFloodWorld.describe(first);
			world.awaitPublications();
			// Each time its wait is over and a request has left the topology, the write gets its next try; the third is its last.
			for (int tries = 2; tries <= StorePublisher.MAX_TRIES; tries++) {
				clock.addAndGet(StorePublisher.RETRY_DELAY_NANOS);
				assertEquals(answer, StoredFloodWorld.describe(world.discover(0, 0)));
				world.awaitPublications();
				assertEquals(tries, world.source.publications().failedTries());
			}
			assertEquals(new StorePublisher.Counts(0, 3, 1, 0), world.source.publications(), "given up after its tries");
			clock.addAndGet(StorePublisher.RETRY_DELAY_NANOS);
			assertEquals(answer, StoredFloodWorld.describe(world.discover(0, 0)), "the region is still answered from memory");
			world.awaitPublications();
			assertEquals(new StorePublisher.Counts(0, 3, 1, 0), world.source.publications(), "a region given up is not handed over again before the clear");

			// A computation ends: the write that was given up does not hold the clear.
			var plan = first.plans().getFirst();
			org.junit.jupiter.api.Assertions.assertThrows(java.util.concurrent.CancellationException.class, () -> world.source.compute(plan, STOPPED));
			assertEquals(1, world.source.topologyClears());
			assertEquals(0, world.topology().ownerships().size());

			// The store has room again: the region is flooded again, handed over again, and written.
			refusing.set(false);
			assertEquals(answer, StoredFloodWorld.describe(world.discover(0, 0)));
			assertEquals(2, world.source.geodesicBuilds());
			world.awaitPublications();
			assertEquals(1, world.source.publications().written());
		}
		try (var next = StoredFloodWorld.open(directory, CanonicalSourceStorePublicationTest::land)) {
			assertEquals(answer, StoredFloodWorld.describe(next.discover(0, 0)));
			assertEquals(0, next.source.geodesicBuilds());
		}
	}

	@Test
	void theClearGivesAWriteThatFailedItsLastTryAndWaitsForIt(@TempDir Path directory) throws Exception {
		var refusals = new AtomicInteger(1);
		LongSupplier storeHeap = () -> StoredFloodWorld.onPublisher() && refusals.getAndDecrement() > 0 ? 1L : StoredFloodWorld.AMPLE;
		// The publisher's clock never moves: no retry is due, only the clear's last try.
		try (var world = open(directory, storeHeap, () -> 0L)) {
			var first = world.discover(0, 0);
			world.awaitPublications();
			assertEquals(new StorePublisher.Counts(0, 1, 0, 0), world.source.publications());
			var plan = first.plans().getFirst();
			org.junit.jupiter.api.Assertions.assertThrows(java.util.concurrent.CancellationException.class, () -> world.source.compute(plan, STOPPED));
			world.awaitPublications();
			assertEquals(new StorePublisher.Counts(1, 1, 0, 0), world.source.publications(), "the clear dropped S from memory without trying to store it once more");
			assertEquals(1, world.source.topologyClears(), "the clear ran once the last try had written S");
			assertEquals(0, world.topology().ownerships().size());
			assertEquals(StoredFloodWorld.describe(first), StoredFloodWorld.describe(world.discover(0, 0)));
			assertEquals(1, world.source.geodesicBuilds(), "the store answers: S is not flooded again");
		}
	}

	/**
	 * A computation's own regions go to the store through the publisher too: a computation that runs while another region is
	 * being written does not wait for it. A region a computation restores from the store is not written back.
	 */
	@Test
	void aComputationWaitsForNoPublicationAndARegionRestoredFromTheStoreIsNotWrittenBack(@TempDir Path directory) throws Exception {
		var hold = new Hold();
		ExecutorService computations = Executors.newSingleThreadExecutor(task -> new Thread(task, "computation"));
		var world = open(directory, hold.heap());
		try {
			var plan = world.discover(0, 0).plans().getFirst();
			world.awaitPublications();
			hold.on.set(true);
			world.discover(W, 0);
			assertTrue(TestDeadlines.await(hold.inside, 60, TimeUnit.SECONDS), "W's region is being written");
			var computation = computations.submit(() -> world.source.compute(plan, COMPUTE));
			assertTrue(answered(computation), "a computation waited for the publication of another region");
			assertTrue(computation.get() != null);
			assertEquals(1, world.source.publications().written(), "only S was written while W was held");
			hold.finish.countDown();
			world.awaitPublications();
			assertEquals(2, world.source.publications().written());
		} finally {
			hold.finish.countDown();
			computations.shutdownNow();
			world.close();
		}
		try (var next = StoredFloodWorld.open(directory, CanonicalSourceStorePublicationTest::land)) {
			var plan = next.discover(0, 0).plans().getFirst();
			assertTrue(next.source.compute(plan, COMPUTE) != null);
			next.awaitPublications();
			assertEquals(0, next.source.geodesicBuilds(), "the computation restored S from the store");
			assertEquals(new StorePublisher.Counts(0, 0, 0, 0), next.source.publications(), "a region restored from the store was written back");
		}
	}

	@Test
	void closeKeepsAcceptedWriteAndDiscardsQueuedGeometry(@TempDir Path directory) throws Exception {
		var writing = new CountDownLatch(1);
		var finishWrite = new CountDownLatch(1);
		var finishUnexpectedWrite = new CountDownLatch(1);
		var admitted = new AtomicInteger();
		String memoryW, firstTouchN;
		var world = open(directory, () -> StoredFloodWorld.AMPLE);
		Thread closer = new Thread(world::close, "closer");
		try {
			world.discover(0, 0);
			world.awaitPublications();
			world.onStoreWrite(writer -> {
				if (admitted.getAndIncrement() == 0) writing.countDown();
				try {
					var released = admitted.get() == 1 ? finishWrite : finishUnexpectedWrite;
					assertTrue(TestDeadlines.await(released, 60, TimeUnit.SECONDS), "the test did not release the geometry write");
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError(interrupted);
				}
			});
			memoryW = StoredFloodWorld.describe(world.discover(W, 0));
			assertTrue(TestDeadlines.await(writing, 60, TimeUnit.SECONDS), "W's region is being written");
			firstTouchN = StoredFloodWorld.describe(world.discover(0, N));
			assertEquals(1, world.source.publications().written(), "N's region queues behind W's");
			// A close that drains queued work will start N's blocked write instead of ending after W.
			closer.start();
			TestDeadlines.await(() -> world.source.publications().dropped() != 0 || !closer.isAlive(),
				1, TimeUnit.SECONDS, "close discarded the queued geometry");
			assertEquals(1L, world.source.publications().dropped(), "close kept the queued geometry waiting behind the admitted write");
			long released = System.nanoTime();
			finishWrite.countDown();
			TestDeadlines.join(closer, 1, TimeUnit.SECONDS);
			System.out.println("RTF close after releasing accepted geometry write: " + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - released) + " ms");
			assertEquals(1, admitted.get(), "close started a queued write");
			assertEquals(new StorePublisher.Counts(2, 0, 0, 1), world.source.publications());
		} finally {
			finishWrite.countDown();
			finishUnexpectedWrite.countDown();
			TestDeadlines.join(closer, 30, TimeUnit.SECONDS);
			world.close();
		}
		try (var next = StoredFloodWorld.open(directory, CanonicalSourceStorePublicationTest::land)) {
			assertEquals(memoryW, StoredFloodWorld.describe(next.discover(W, 0)));
			assertEquals(0, next.source.geodesicBuilds(), "the accepted write was committed");
			assertEquals(firstTouchN, StoredFloodWorld.describe(next.discover(0, N)));
			assertEquals(1, next.source.geodesicBuilds(), "the discarded geometry is rediscovered on demand");
		}
	}

	@Test
	void interruptedCloseKeepsTheInterruptEvenWithAnAdmittedWrite(@TempDir Path directory) throws Exception {
		var beforeStoreCheck = new CountDownLatch(1);
		var finishWrite = new CountDownLatch(1);
		var interruptedOnReturn = new AtomicBoolean();
		try (var world = open(directory, () -> StoredFloodWorld.AMPLE, () -> 0L)) {
			world.source.samplingWorkers(0);
			world.onStoreWrite(writer -> {
				assertEquals(CanonicalLandmassSource.PUBLISHER_THREAD, writer);
				beforeStoreCheck.countDown();
				try {
					assertTrue(TestDeadlines.await(finishWrite, 30, TimeUnit.SECONDS), "the test did not release the accepted write");
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError(interrupted);
				}
			});
			var closer = new Thread(() -> {
				Thread.currentThread().interrupt();
				world.source.close();
				interruptedOnReturn.set(Thread.currentThread().isInterrupted());
			}, "interrupted publisher closer");
			closer.setDaemon(true);
			try {
				world.discover(0, 0);
				assertTrue(TestDeadlines.await(beforeStoreCheck, 30, TimeUnit.SECONDS), "the accepted write never reached its checkpoint");
				closer.start();
				// Check the real close budget while the accepted write is still held.
				closer.join(2_000);
				assertFalse(closer.isAlive(), () -> "the interrupted source close waited beyond its deadline; " + TestDeadlines.load());
				assertTrue(interruptedOnReturn.get(), "close lost the caller's interrupt");
			} finally {
				finishWrite.countDown();
				TestDeadlines.join(closer, 10, TimeUnit.SECONDS);
			}
			world.awaitPublications();
			assertEquals(0, world.source.publications().written(), "the admitted checkpoint published after close");
		}
	}

	@Test
	void stuckCheckpointCannotExtendSourceCloseOrPublishACatalogAfterIt(@TempDir Path directory) throws Exception {
		var checkpoint = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		try (var world = open(directory, () -> StoredFloodWorld.AMPLE)) {
			world.discover(0, 0);
			world.awaitPublications();
			Path catalog = world.store.directory().resolve(GeodesicOwnershipStore.INDEX_DIRECTORY).resolve("catalog.bin");
			byte[] previous = Files.readAllBytes(catalog);
			world.onStoreWrite(writer -> {
				checkpoint.countDown();
				try {
					assertTrue(TestDeadlines.await(release, 30, TimeUnit.SECONDS), "the test did not release the geometry checkpoint");
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError(interrupted);
				}
			});
			world.discover(W, 0);
			assertTrue(TestDeadlines.await(checkpoint, 30, TimeUnit.SECONDS));
			Thread closer = new Thread(world.source::close, "blocked geometry close");
			closer.setDaemon(true);
			try {
				closer.start();
				// A blocked checkpoint cannot make close exceed its real drain budget.
				closer.join(2_000);
				assertFalse(closer.isAlive(), () -> "the source joined the geometry writer after the publisher timed out; " + TestDeadlines.load());
				assertArrayEquals(previous, Files.readAllBytes(catalog));
			} finally {
				release.countDown();
				TestDeadlines.join(closer, 10, TimeUnit.SECONDS);
			}
			world.awaitPublications();
			assertArrayEquals(previous, Files.readAllBytes(catalog), "the old writer published after close");
		}
	}
}
