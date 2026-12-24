package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions.FloodStage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;

/**
 * The shared heap account in the source, with a store attached and the sampling pool running: two floods of separate islands
 * under a heap that fits one are never admitted together (the younger is refused for the older one's workspace, waits outside
 * every lock until it has ended, then floods), and requests that wait for a flood hold no heap, so they never get the running
 * flood refused.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 180 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalSourceFloodHeapTest {
	private static final String FLOOD_A = "flood-A";

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	/** Two islands of equal size and shape (about 90,000 grid nodes each), 40,000 blocks apart. */
	static boolean land(int x, int z) {
		return Math.abs(x) <= 2400 && Math.abs(z) <= 2400 || Math.abs(x - 40_000) <= 2400 && Math.abs(z) <= 2400;
	}

	@Test
	void discardingAColdLookupUnwindsItsFloodAndItsTerrainCheckpointOnlyRunsOnTheLocator(@TempDir Path directory) throws Exception {
		Thread locator = Thread.currentThread();
		var discarded = new AtomicBoolean();
		var checkpoints = new AtomicInteger();
		var prefetches = new AtomicInteger();
		try (var world = StoredFloodWorld.open(directory, (x, z) -> Math.abs(x) <= 640 && Math.abs(z) <= 640)) {
			world.topology().samplingPool(ignored -> prefetches.incrementAndGet(), 0);
			world.topology().probeFloods(stage -> {
				if (stage == FloodStage.CLAIMED_FIRST) discarded.set(true);
			});
			assertThrows(CancellationException.class, () -> world.source.discoverCell(0, 0, LocalSeaRules.PROVISIONAL.trigger(),
				discarded::get, () -> {
					assertSame(locator, Thread.currentThread());
					checkpoints.incrementAndGet();
				}));
			assertTrue(discarded.get());
			assertTrue(checkpoints.get() > 0);
			assertEquals(0, prefetches.get(), "the metered lookup is the only sampler");
			assertEquals(0, world.reservations.live());
			world.topology().probeFloods(null);
			assertEquals(1, world.discover(0, 0).plans().size());
			assertTrue(prefetches.get() > 0, "the ordinary lookup still requests look-ahead");
		}
	}

	@Test
	void aSecondFloodUnderAHeapThatFitsOneWaitsForTheFirstInsteadOfBothBeingAdmitted(@TempDir Path directory) throws Exception {
		long workspace, requirement;
		try (var alone = StoredFloodWorld.open(directory.resolve("alone"), CanonicalSourceFloodHeapTest::land)) {
			assertEquals(1, alone.discover(40_000 / 16, 0).plans().size());
			workspace = alone.reservations.peakReserved();
			requirement = alone.source.peakFloodRequirementForTest();
		}
		assertTrue(workspace > HeapReservations.FLOOR_BYTES, "the island's flood reserved its workspace: " + workspace);

		var heap = new AtomicLong(StoredFloodWorld.AMPLE);
		var searchedA = new CountDownLatch(1);
		var bTried = new CountDownLatch(1);
		var retrying = new AtomicBoolean();
		var ranksOfTheRetry = new java.util.concurrent.atomic.AtomicReference<java.util.List<Long>>();
		Thread self = Thread.currentThread();
		ExecutorService pool = Executors.newSingleThreadExecutor(task -> new Thread(task, FLOOD_A));
		try (var world = StoredFloodWorld.open(directory.resolve("both"), CanonicalSourceFloodHeapTest::land, heap::get, new AtomicInteger())) {
			// A's flood is held at the end of its search, with its whole search workspace reserved.
			world.topology().probeFloods(stage -> {
				if (stage == FloodStage.SEARCHED && Thread.currentThread().getName().equals(FLOOD_A)) {
					searchedA.countDown();
					try { TestDeadlines.await(bTried, 60, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
				}
				// B's retry at the end of its search, with its whole workspace reserved.
				if (stage == FloodStage.SEARCHED && Thread.currentThread() == self && retrying.get()) ranksOfTheRetry.set(world.reservations.ranks());
			});
			var a = pool.submit(() -> world.source.discoverCell(0, 0, LocalSeaRules.PROVISIONAL.trigger()));
			assertTrue(TestDeadlines.await(searchedA, 60, TimeUnit.SECONDS));
			long heldByA = world.reservations.reserved();
			assertTrue(heldByA > HeapReservations.FLOOR_BYTES, "the first flood holds a reservation: " + heldByA);
			// A heap that fits one flood with a mebibyte to spare: B reads what A's allocated workspace has left of it.
			heap.set(requirement + (1L << 20) - world.reservations.settled());
			var refused = assertThrows(LandmassUnavailableException.class, () -> world.source.discoverCell(40_000 / 16, 0, LocalSeaRules.PROVISIONAL.trigger()));
			assertTrue(refused.memoryRefusal());
			var shortage = assertInstanceOf(HeapReservations.Shortage.class, refused.getCause(), "refused for the other flood's workspace");
			assertTrue(shortage.othersInTheWay());
			assertTrue(world.source.waitsForOtherFloods(refused));
			assertEquals(heldByA, world.reservations.reserved(), "the refused flood holds nothing");
			bTried.countDown();
			heap.set(requirement + (1L << 20));
			assertTrue(world.source.admitAgain(refused), "room once the first flood is done");
			retrying.set(true);
			assertEquals(1, world.source.retry(refused, () -> world.source.discoverCell(40_000 / 16, 0, LocalSeaRules.PROVISIONAL.trigger())).plans().size());
			// Review 2, minor 2: the retry keeps the place of the lookup that was refused; a lookup begun since would not be its senior.
			assertEquals(java.util.List.of(shortage.seniority()), ranksOfTheRetry.get(), "the retry's reservation took a new place");
			assertEquals(1, TestDeadlines.get(a, 60, TimeUnit.SECONDS).plans().size());
			assertTrue(world.reservations.peakReserved() < 2 * workspace, "both workspaces were admitted together: " + world.reservations.peakReserved());
			assertEquals(0, world.reservations.live());
		} finally {
			bTried.countDown();
			pool.shutdownNow();
		}
	}

	private static final String FLOOD_B = "flood-B";
	/**
	 * The tile claim at which B's flood is held. Its island's body lies in 24 by 24 tiles of 32 nodes; the peninsula adds a tile
	 * every 32 nodes, in order. At this claim the body is searched and more than 1,024 nodes of the peninsula are left.
	 */
	private static final int HOLD_AT_CLAIM = 24 * 24 + 17;

	/**
	 * Two islands 40,000 blocks apart, 6,000 blocks each way from their middles (about 560,000 grid nodes each; a flood's search
	 * workspace is about 15 MB). The eastern one has a peninsula one node wide and 1,800 nodes long: a flood from its middle searches
	 * the body and then walks the peninsula node by node, hardly growing, for more than a thousand nodes.
	 */
	static boolean landWithPeninsula(int x, int z) {
		return Math.abs(x) <= 6000 && Math.abs(z) <= 6000 || Math.abs(x - 40_000) <= 6000 && Math.abs(z) <= 6000
			|| z == 0 && x > 40_000 + 6000 && x <= 40_000 + 6000 + 16 * 1800;
	}

	/**
	 * Review M2: an admitted flood is not discarded for its own growth. A is the older flood, held at its first tile, where it
	 * holds nothing yet; B, on the other island, floods beside it and is held on its peninsula with its whole search workspace.
	 * The heap fits A's whole search beside what B holds, with about one more workspace of A to spare, and nothing more: as A
	 * grows, B is asked to give way before A needs its heap. B sees that at its next cancellation check, within 1,024 nodes
	 * and so before its search ends, unwinds with the refusal that names A, waits for A and floods afterwards. A is never refused.
	 */
	@Test
	void aYoungerFloodGivesWayToAnOlderOneThatGrowsAndFloodsAfterIt(@TempDir Path directory) throws Exception {
		long heapOfA, heldByB;
		// Alone: what A's flood is admitted with and what it holds at the end of its search, and what B's holds on its peninsula.
		{
			var heldByA = new AtomicLong();
			var admittedWith = new AtomicLong();
			var claims = new AtomicInteger();
			var holding = new CountDownLatch(1);
			var release = new CountDownLatch(1);
			ExecutorService pool = Executors.newSingleThreadExecutor(task -> new Thread(task, FLOOD_B));
			try (var alone = StoredFloodWorld.open(directory.resolve("alone"), CanonicalSourceFloodHeapTest::landWithPeninsula)) {
				alone.topology().probeFloods(stage -> {
					boolean b = Thread.currentThread().getName().equals(FLOOD_B);
					if (stage == FloodStage.CLAIMED_FIRST && !b) admittedWith.set(alone.source.peakFloodRequirementForTest());
					if (stage == FloodStage.SEARCHED && !b) heldByA.set(alone.reservations.reserved());
					if (b && (stage == FloodStage.CLAIMED_FIRST || stage == FloodStage.CLAIMED) && claims.incrementAndGet() == HOLD_AT_CLAIM) {
						holding.countDown();
						try { TestDeadlines.await(release, 60, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
					}
				});
				assertEquals(1, alone.discover(0, 0).plans().size());
				assertTrue(heldByA.get() > HeapReservations.FLOOR_BYTES, "A's flood holds its search workspace: " + heldByA.get());
				// A requirement is a workspace and a fixed part (headroom, the scope's allowance): the largest of each came together.
				long fixed = alone.source.peakFloodRequirementForTest() - alone.reservations.peakReserved();
				long searchOfA = fixed + heldByA.get();
				var b = pool.submit(() -> alone.source.discoverCell(40_000 / 16, 0, LocalSeaRules.PROVISIONAL.trigger()));
				assertTrue(TestDeadlines.await(holding, 60, TimeUnit.SECONDS), "B's flood claimed its " + HOLD_AT_CLAIM + "th tile (it claimed " + claims.get() + ")");
				heldByB = alone.reservations.reserved();
				release.countDown();
				assertEquals(1, TestDeadlines.get(b, 60, TimeUnit.SECONDS).plans().size());
				assertTrue(claims.get() >= HOLD_AT_CLAIM + 32, "more than 1,024 nodes of the peninsula were left: " + claims.get() + " claims");
				// A's search beside B, with one more workspace of A to spare. A flood is admitted with 32 MB for the coarse land before it, which
				// is free again when it searches: on a small island that alone is room for both, and B has no reason to give way.
				heapOfA = searchOfA + heldByA.get() + heldByB;
				assertTrue(heapOfA > admittedWith.get() + (1L << 20), "the islands are too small: " + heapOfA + " bytes hold both floods, " + admittedWith.get() + " admit one");
			} finally {
				release.countDown();
				pool.shutdownNow();
			}
		}
		assertTrue(heldByB > HeapReservations.FLOOR_BYTES, "B's flood holds its search workspace on the peninsula: " + heldByB);

		var aHolding = new CountDownLatch(1);
		var aGrown = new CountDownLatch(1);
		var bHolding = new CountDownLatch(1);
		var releaseA = new CountDownLatch(1);
		var releaseB = new CountDownLatch(1);
		var finishA = new CountDownLatch(1);
		var aRefused = new AtomicBoolean();
		var bSearched = new AtomicBoolean();
		var claims = new AtomicInteger();
		ExecutorService floods = Executors.newFixedThreadPool(2, new java.util.concurrent.ThreadFactory() {
			private final AtomicInteger next = new AtomicInteger();
			@Override public Thread newThread(Runnable task) { return new Thread(task, this.next.getAndIncrement() == 0 ? FLOOD_A : FLOOD_B); }
		});
		// Each lookup reads the free heap once, when it first needs heap: A reads the tight one, B plenty.
		java.util.function.LongSupplier heap = () -> Thread.currentThread().getName().equals(FLOOD_A) ? heapOfA : StoredFloodWorld.AMPLE;
		try (var world = StoredFloodWorld.open(directory.resolve("both"), CanonicalSourceFloodHeapTest::landWithPeninsula, heap, new AtomicInteger())) {
			world.topology().probeFloods(stage -> {
				String thread = Thread.currentThread().getName();
				try {
					if (stage == FloodStage.CLAIMED_FIRST && thread.equals(FLOOD_A)) {
						aHolding.countDown();
						TestDeadlines.await(releaseA, 60, TimeUnit.SECONDS);
					} else if (stage == FloodStage.SEARCHED && thread.equals(FLOOD_A)) {
						// A's search is over: it has grown to its whole workspace, and still holds it.
						aGrown.countDown();
						TestDeadlines.await(finishA, 60, TimeUnit.SECONDS);
					} else if (thread.equals(FLOOD_B) && (stage == FloodStage.CLAIMED_FIRST || stage == FloodStage.CLAIMED) && claims.incrementAndGet() == HOLD_AT_CLAIM) {
						bHolding.countDown();
						TestDeadlines.await(releaseB, 60, TimeUnit.SECONDS);
					} else if (stage == FloodStage.SEARCHED && thread.equals(FLOOD_B)) {
						bSearched.set(true);
					}
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
				}
			});
			var a = floods.submit(() -> {
				try {
					return world.source.discoverCell(0, 0, LocalSeaRules.PROVISIONAL.trigger());
				} catch (LandmassUnavailableException refused) {
					aRefused.set(true);
					throw refused;
				}
			});
			assertTrue(TestDeadlines.await(aHolding, 60, TimeUnit.SECONDS), "A, the older flood, holds its first tile");
			var b = floods.submit(() -> {
				try {
					world.source.discoverCell(40_000 / 16, 0, LocalSeaRules.PROVISIONAL.trigger());
					return null;
				} catch (LandmassUnavailableException refused) {
					return refused;
				}
			});
			assertTrue(TestDeadlines.await(bHolding, 60, TimeUnit.SECONDS), "B was admitted beside A and has searched the body of its island");
			assertTrue(world.reservations.reserved() >= heldByB, "B holds its workspace: " + world.reservations.reserved());
			releaseA.countDown();
			assertTrue(TestDeadlines.await(aGrown, 60, TimeUnit.SECONDS), "A grew to the end of its search beside B");
			releaseB.countDown();
			LandmassUnavailableException gaveWay = TestDeadlines.get(b, 60, TimeUnit.SECONDS);
			assertTrue(gaveWay != null, "B went on although the older flood needs its heap");
			assertTrue(gaveWay.memoryRefusal() && gaveWay.getMessage().contains("gives way to an older flood"), gaveWay.getMessage());
			assertInstanceOf(HeapReservations.Shortage.class, gaveWay.getCause());
			assertTrue(world.source.waitsForOtherFloods(gaveWay));
			assertTrue(!bSearched.get(), "B searched to the end of its peninsula before it gave way: its cancellation checks did not see the older flood's need");
			finishA.countDown();
			assertEquals(1, TestDeadlines.get(a, 60, TimeUnit.SECONDS).plans().size());
			assertTrue(!aRefused.get(), "the older flood was refused");
			assertTrue(world.source.admitAgain(gaveWay), "B waited for A");
			assertEquals(1, world.source.discoverCell(40_000 / 16, 0, LocalSeaRules.PROVISIONAL.trigger()).plans().size());
			assertEquals(2, world.source.geodesicBuilds());
			assertEquals(0, world.reservations.live());
		} finally {
			releaseA.countDown();
			releaseB.countDown();
			finishA.countDown();
			floods.shutdownNow();
		}
	}

	/**
	 * Reviewer mutant R05 and review m3: the wait for other floods to end is bounded by what the dedicated server's watchdog
	 * leaves out of a tick. The account's clock here jumps 30 seconds a reading, so five minutes are ten readings and no sleep.
	 */
	@Test
	void theWaitForOtherFloodsToEndIsBoundedByTheWatchdogsGrace() {
		var clock = new AtomicLong();
		var readings = new AtomicInteger();
		var collector = new raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector(System::nanoTime, () -> {});
		var reservations = new HeapReservations(collector, () -> {
			readings.incrementAndGet();
			return clock.addAndGet(TimeUnit.SECONDS.toNanos(30));
		});
		var other = reservations.open();
		other.admit(648L << 20, 600L << 20, 1000L << 20, reservations.snapshot());
		var shortage = assertThrows(HeapReservations.Shortage.class, () -> reservations.open().admit(648L << 20, 600L << 20, 1000L << 20, reservations.snapshot()));
		var preset = StoredFloodWorld.preset();
		var source = new CanonicalLandmassSource(preset, StoredFloodWorld.SEED,
			raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture.context(preset, StoredFloodWorld.SEED, CanonicalSourceFloodHeapTest::land, new AtomicInteger()),
			raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture.preparation(preset, StoredFloodWorld.SEED, () -> StoredFloodWorld.AMPLE,
				CanonicalSourceFloodHeapTest::land, new AtomicInteger()), () -> StoredFloodWorld.AMPLE, collector, reservations);
		try {
			var refused = LandmassUnavailableException.memory("refused for another flood's heap", 648L << 20, shortage);
			assertTrue(source.waitsForOtherFloods(refused));
			readings.set(0);
			assertTrue(!source.admitAgain(refused), "the other flood never ended");
			assertTrue(readings.get() >= 10 && readings.get() <= 12, "five minutes of the clock: " + readings.get() + " readings");
			assertTrue(CanonicalLandmassSource.FLOOD_ROOM_WAIT_NANOS <= raccoonman.reterraforged.server.LandmassWaitGrace.MAX_NANOS,
				"the wait is no longer than what the watchdog leaves out of a tick");
		} finally {
			other.close();
			source.close();
		}
	}

	/**
	 * Review 2, minor 7: a lookup reads the heap account before free heap. Another flood that allocates a workspace step between
	 * the two readings has that step missing from the free-heap reading, so the account must not credit it as already in the
	 * reading: the lookup's room is understated, never overstated. Here the step is taken inside the free-heap reading itself,
	 * and the requirement fits only if the step is counted as room.
	 */
	@Test
	void aWorkspaceStepTakenBetweenALookupsReadingsIsNotTakenForRoom() {
		long mib = 1L << 20;
		var collector = new raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector(System::nanoTime, () -> {});
		var reservations = new HeapReservations(collector);
		var other = reservations.open();
		// Another flood holds 10 MiB, all of it allocated.
		other.admit(58 * mib, 10 * mib, StoredFloodWorld.AMPLE, reservations.snapshot());
		other.admit(58 * mib, 10 * mib, StoredFloodWorld.AMPLE, reservations.snapshot());
		var stepped = new AtomicBoolean();
		java.util.function.LongSupplier heap = () -> {
			// While this lookup reads free heap, the other flood grows to 100 MiB and allocates all of it.
			if (stepped.compareAndSet(false, true)) {
				other.admit(148 * mib, 100 * mib, StoredFloodWorld.AMPLE, reservations.snapshot());
				other.admit(148 * mib, 100 * mib, StoredFloodWorld.AMPLE, reservations.snapshot());
			}
			return 10 * mib;
		};
		var preset = StoredFloodWorld.preset();
		var source = new CanonicalLandmassSource(preset, StoredFloodWorld.SEED,
			raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture.context(preset, StoredFloodWorld.SEED, CanonicalSourceFloodHeapTest::land, new AtomicInteger()),
			raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture.preparation(preset, StoredFloodWorld.SEED, () -> StoredFloodWorld.AMPLE,
				CanonicalSourceFloodHeapTest::land, new AtomicInteger()), heap, collector, reservations);
		try {
			var refused = assertThrows(LandmassUnavailableException.class, () -> source.discoverCell(0, 0, LocalSeaRules.PROVISIONAL.trigger()));
			assertTrue(stepped.get());
			assertTrue(refused.memoryRefusal(), refused.getMessage());
			// 10 MiB free plus the 10 MiB the other flood had allocated before the reading: the requirement does not fit, whoever ends.
			assertTrue(!source.waitsForOtherFloods(refused), "the step taken during the readings was counted as room: " + refused.getMessage());
		} finally {
			other.close();
			source.close();
		}
	}

	/**
	 * Review M2: 24 requests at other points of the region being flooded wait for the flood; none of them holds a reservation
	 * while it waits, so the flood, which fits the heap alone with little to spare, is never refused.
	 */
	@Test
	void requestsWaitingForAFloodReserveNothingSoTheFloodIsNotRefused(@TempDir Path directory) throws Exception {
		long requirement;
		try (var alone = StoredFloodWorld.open(directory.resolve("alone"), CanonicalSourceFloodHeapTest::land)) {
			alone.discover(0, 0);
			requirement = alone.source.peakFloodRequirementForTest();
		}
		int waiters = 24;
		var floodHolding = new CountDownLatch(1);
		var allWaiting = new CountDownLatch(waiters);
		var reservedWhileAllWait = new AtomicLong(-1);
		var refusals = new AtomicInteger();
		var gaveUp = new AtomicBoolean();
		ExecutorService flood = Executors.newSingleThreadExecutor(task -> new Thread(task, FLOOD_A));
		ExecutorService waiting = Executors.newFixedThreadPool(waiters);
		// The heap fits the flood with one mebibyte to spare: any reservation held by a waiter would get it refused.
		try (var world = StoredFloodWorld.open(directory.resolve("waiters"), CanonicalSourceFloodHeapTest::land, () -> requirement + (1L << 20), new AtomicInteger())) {
			world.topology().probeFloods(stage -> {
				if (stage == FloodStage.CLAIMED_FIRST && Thread.currentThread().getName().equals(FLOOD_A)) {
					floodHolding.countDown();
					try { if (!TestDeadlines.await(allWaiting, 60, TimeUnit.SECONDS)) gaveUp.set(true); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
					reservedWhileAllWait.set(world.reservations.reserved());
				}
				if (stage == FloodStage.YIELDED && !Thread.currentThread().getName().equals(FLOOD_A)) allWaiting.countDown();
			});
			var first = flood.submit(() -> {
				try {
					return world.source.discoverCell(0, 0, LocalSeaRules.PROVISIONAL.trigger());
				} catch (LandmassUnavailableException refused) {
					refusals.incrementAndGet();
					throw refused;
				}
			});
			assertTrue(TestDeadlines.await(floodHolding, 60, TimeUnit.SECONDS));
			var others = new java.util.ArrayList<java.util.concurrent.Future<LandmassSource.CellDiscovery>>();
			for (int i = 0; i < waiters; i++) {
				// Other cells of the same island, each in another 32-node tile.
				int cellX = -120 + 40 * (i % 6), cellZ = -120 + 40 * (i / 6);
				others.add(waiting.submit(() -> {
					try {
						return world.source.discoverCell(cellX, cellZ, LocalSeaRules.PROVISIONAL.trigger());
					} catch (LandmassUnavailableException refused) {
						refusals.incrementAndGet();
						throw refused;
					}
				}));
			}
			assertEquals(1, TestDeadlines.get(first, 120, TimeUnit.SECONDS).plans().size());
			for (var other : others) assertEquals(1, TestDeadlines.get(other, 120, TimeUnit.SECONDS).plans().size());
			assertTrue(!gaveUp.get(), "every other request met the flood and waited for it");
			assertEquals(0, refusals.get(), "nobody was refused");
			assertTrue(reservedWhileAllWait.get() < HeapReservations.FLOOR_BYTES, "heap reserved while 24 requests only waited: " + reservedWhileAllWait.get());
			assertEquals(1, world.source.geodesicBuilds());
			assertEquals(0, world.topology().duplicateFloods());
		} finally {
			flood.shutdownNow();
			waiting.shutdownNow();
		}
	}
}
