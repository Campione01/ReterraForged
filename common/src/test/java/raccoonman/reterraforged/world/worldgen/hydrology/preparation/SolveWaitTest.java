package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A running solve keeps its memory while it waits for more. */
class SolveWaitTest {
	private static final long MIB = 1L << 20;
	/** The reserve is 200 MiB of it. */
	private static final long MAX = 1000L * MIB;
	private static final BooleanSupplier YES = () -> true, NO = () -> false;

	private final PlayHeap heap = new PlayHeap(MAX);

	/** One step of a solve that wants to be this large. */
	private static Runnable step(HeapReservations account, HeapReservations.Reservation solve, long mebibytes, long freeBytes) {
		return () -> solve.admitSolve(mebibytes * MIB, mebibytes * MIB, 0L, 0L, freeBytes, account.snapshot());
	}

	private Runnable step(HeapReservations.Reservation solve, long mebibytes) { return step(this.heap.account, solve, mebibytes, MAX); }

	private static HeapReservations.@Nullable Shortage await(HeapReservations account, HeapReservations.Reservation solve, Runnable step,
			BooleanSupplier cancelled, BooleanSupplier playerWaits, BooleanSupplier placeWanted, boolean drained) {
		var refused = assertThrows(HeapReservations.Shortage.class, step::run);
		return new SolveWait(account, solve, cancelled, playerWaits, placeWanted, drained).await(refused, step);
	}

	private HeapReservations.@Nullable Shortage await(HeapReservations.Reservation solve, Runnable step, BooleanSupplier playerWaits) {
		return await(this.heap.account, solve, step, NO, playerWaits, YES, true);
	}

	/** Runs once, after the first look at or behind this second. */
	private void atSecond(long second, Runnable event) {
		this.heap.whileWaiting = () -> {
			if (this.heap.clockNanos.get() < TimeUnit.SECONDS.toNanos(second)) return;
			this.heap.whileWaiting = () -> {};
			event.run();
		};
	}

	private long seconds() { return TimeUnit.NANOSECONDS.toSeconds(this.heap.clockNanos.get()); }

	@Test
	void itGoesOnOnceAPeerGivesSomeBack() {
		var account = this.heap.account;
		try (var peer = account.open(); var solve = account.open()) {
			step(peer, 300L).run();
			step(solve, 400L).run();
			this.atSecond(40L, () -> {
				assertEquals(700L * MIB, account.reserved(), "nobody has lost anything");
				step(peer, 200L).run();
			});
			assertNull(this.await(solve, step(solve, 600L), NO));
			assertEquals(800L * MIB, account.reserved());
			assertEquals(40L, this.seconds());
			assertFalse(peer.blocksAnEarlierWait() || solve.blocksAnEarlierWait());
		}
		assertEquals(0L, this.heap.collector.collections());
	}

	@Test
	void ofTwoThatWaitForEachOtherTheLaterOneStartsOver() {
		var account = this.heap.account;
		try (var earlier = account.open(); var later = account.open()) {
			step(earlier, 400L).run();
			step(later, 300L).run();
			this.atSecond(2L, () -> {
				var refused = this.await(later, step(later, 500L), NO);
				assertNotNull(refused);
				assertEquals(500L * MIB, refused.required());
				later.close();
			});
			assertNull(this.await(earlier, step(earlier, 600L), NO));
			assertEquals(2L, this.seconds(), "neither has waited for a time limit");
			assertEquals(600L * MIB, account.reserved());
		}
	}

	/** Background work whose memory is asked for. */
	private static final class Worker extends Thread implements HeapReservations.Holder {
		private final Runnable opens, asked;
		volatile boolean computes = true;
		private boolean background = true;

		Worker(Runnable opens, Runnable asked) {
			this.opens = opens;
			this.asked = asked;
		}

		@Override public void run() { this.opens.run(); }
		@Override public void giveWay() { this.asked.run(); }
		@Override public boolean goesOn(boolean asked) { return this.computes || asked && this.background; }
	}

	/** Where a solve waits for a peer, what the peer does, and when the wait is over: at 60 seconds the peer has finished if it goes on until then. */
	private enum Slot {
		PEER_COMPUTES(60L, true), PEER_IS_PAUSED(0L, false), PEER_IS_PAUSED_LATER(20L, false), LEFT_FOR_THE_PAUSED_PEER(60L, true), SOMETHING_URGENT(0L, false),
		PLAYER_WAITS(3L, true), PLAYERS_WAIT_FOR_BOTH(0L, false);

		final long atSecond;
		final boolean admitted;

		Slot(long atSecond, boolean admitted) {
			this.atSecond = atSecond;
			this.admitted = admitted;
		}
	}

	@ParameterizedTest
	@EnumSource
	void noSolveWaitsInTheSlotThatThePeerNeeds(Slot slot) throws InterruptedException {
		var account = this.heap.account;
		var opened = new AtomicReference<HeapReservations.Reservation>();
		var peer = new Worker(() -> {
			opened.set(account.open());
			step(opened.get(), 300L).run();
		}, () -> {
			if (slot == Slot.PLAYER_WAITS) opened.get().close();
		});
		peer.start();
		peer.join();
		peer.background = slot != Slot.PLAYERS_WAIT_FOR_BOTH;
		peer.computes = slot == Slot.PEER_COMPUTES || slot == Slot.PEER_IS_PAUSED_LATER || slot == Slot.SOMETHING_URGENT;
		try (var solve = account.open()) {
			step(solve, 400L).run();
			this.heap.whileWaiting = () -> {
				long now = this.seconds();
				if (slot == Slot.PEER_IS_PAUSED_LATER && now >= 20L) peer.computes = false;
				if (now >= 60L) opened.get().close();
			};
			boolean player = slot == Slot.PLAYER_WAITS || slot == Slot.PLAYERS_WAIT_FOR_BOTH;
			var refused = await(account, solve, step(solve, 600L), NO, () -> player, () -> slot == Slot.SOMETHING_URGENT, slot == Slot.LEFT_FOR_THE_PAUSED_PEER);
			assertEquals(slot.admitted, refused == null);
			assertEquals(slot.atSecond, this.seconds());
		} finally {
			opened.get().close();
		}
	}

	@Test
	void garbageIsWaitedForInAPlaceThatAPausedLandmassNeedsForThirtySeconds() throws InterruptedException {
		var account = this.heap.account;
		var opened = new AtomicReference<HeapReservations.Reservation>();
		var peer = new Worker(() -> {
			opened.set(account.open());
			step(opened.get(), 100L).run();
		}, () -> {});
		peer.start();
		peer.join();
		peer.computes = false;
		try (var solve = account.open()) {
			step(solve, 100L).run();
			this.heap.freeBytes.set(400L * MIB);
			var refused = await(account, solve, step(solve, 400L), NO, NO, NO, false);
			assertFalse(refused.othersInTheWay());
			assertEquals(30L, this.seconds());
		} finally {
			opened.get().close();
		}
	}

	@ParameterizedTest
	@EnumSource(value = MemoryWaiter.class, names = {"NOBODY", "CHUNK"})
	void onlyAPlayersSolveMakesTheOthersGiveWay(MemoryWaiter waiter) throws InterruptedException {
		var account = this.heap.account;
		var peer = new AtomicReference<HeapReservations.Reservation>();
		var askedAtSeconds = new ArrayList<Long>();
		var background = new Worker(() -> {
			peer.set(account.open());
			step(peer.get(), 300L).run();
		}, () -> {
			askedAtSeconds.add(this.seconds());
			peer.get().close();
		});
		background.start();
		background.join();
		try (var solve = account.open()) {
			step(solve, 400L).run();
			// It would wait for this solve as well.
			peer.get().waitsFor(solve.refusal(600L * MIB, 0L, account.snapshot()));
			boolean player = waiter != MemoryWaiter.NOBODY;
			var refused = this.await(solve, step(solve, 600L), () -> player);
			if (player) {
				assertNull(refused);
				assertEquals(java.util.List.of(3L), askedAtSeconds);
			} else {
				assertTrue(refused.othersInTheWay());
				assertEquals(java.util.List.of(), askedAtSeconds);
				assertEquals(SolveWait.LONGEST_NANOS, this.heap.clockNanos.get());
			}
		} finally {
			peer.get().close();
		}
	}

	/** What ends the wait of a solve in whose way only garbage is. */
	private enum End {
		COLLECTION(45L), ROOM(50L), PLAYER(7L), LIMIT(300L), SLOT(30L), SILENT_JVM(30L);

		final long atSecond;

		End(long atSecond) { this.atSecond = atSecond; }
	}

	@ParameterizedTest
	@EnumSource
	void garbageIsWaitedForUntilTheGameCollects(End end) {
		var account = end == End.SILENT_JVM ? new HeapReservations(this.heap.collector, this.heap.clockNanos::get, MAX, this.heap.freeBytes::get, nanos -> {
			this.heap.clockNanos.addAndGet(nanos);
		}) : this.heap.account;
		var player = new AtomicBoolean();
		try (var solve = account.open()) {
			step(account, solve, 100L, MAX).run();
			this.heap.marked(500L * MIB);
			this.heap.freeBytes.set(400L * MIB);
			switch (end) {
				case COLLECTION -> this.atSecond(end.atSecond, () -> this.heap.marked(400L * MIB));
				case ROOM -> this.atSecond(end.atSecond, () -> this.heap.freeBytes.set(600L * MIB));
				case PLAYER -> this.atSecond(end.atSecond, () -> player.set(true));
				default -> {}
			}
			var refused = await(account, solve, step(account, solve, 400L, MAX), NO, player::get, YES, end != End.SLOT);
			assertEquals(end.atSecond, this.seconds());
			boolean admitted = end == End.COLLECTION || end == End.ROOM;
			assertEquals(admitted, refused == null);
			assertEquals((admitted ? 400L : 100L) * MIB, account.reserved());
		}
		assertEquals(0L, this.heap.collector.collections());
	}

	/** What a collection shows during the wait of a solve that wants 400 MiB. Beside half of the reserve that much is left when 500 MiB are in use. */
	private enum Growth {
		NONE(10L, 500L, 300L), EARLY(10L, 501L, 30L), LATE(40L, 501L, 40L), HALF_THE_RESERVE_LEFT(5L, 900L, 30L), LESS_THAN_THAT(5L, 901L, 5L);

		final long atSecond, usedMebibytes, givenUpAtSecond;

		Growth(long atSecond, long usedMebibytes, long givenUpAtSecond) {
			this.atSecond = atSecond;
			this.usedMebibytes = usedMebibytes;
			this.givenUpAtSecond = givenUpAtSecond;
		}
	}

	@ParameterizedTest
	@EnumSource
	void aGrowingGameGetsTheMemoryBack(Growth growth) {
		var account = this.heap.account;
		try (var solve = account.open()) {
			step(solve, 100L).run();
			// An earlier collection does not count, whatever it has shown.
			this.heap.marked(950L * MIB);
			this.heap.freeBytes.set(50L * MIB);
			this.atSecond(growth.atSecond, () -> this.heap.marked(growth.usedMebibytes * MIB));
			var refused = this.await(solve, step(solve, 400L), NO);
			assertNotNull(refused);
			assertFalse(refused.othersInTheWay());
			assertEquals(growth.givenUpAtSecond, this.seconds());
		}
		assertEquals(0L, this.heap.collector.collections());
	}

	@ParameterizedTest
	@ValueSource(longs = {900L, 901L})
	void soDoesOneThatOtherSolvesAreInTheWayOf(long usedMebibytes) {
		var account = this.heap.account;
		try (var peer = account.open(); var solve = account.open()) {
			step(peer, 300L).run();
			step(solve, 400L).run();
			this.atSecond(50L, () -> this.heap.marked(usedMebibytes * MIB));
			var refused = this.await(solve, step(solve, 600L), NO);
			assertTrue(refused.othersInTheWay());
			assertEquals(usedMebibytes == 900L ? 300L : 50L, this.seconds());
		}
	}

	@Test
	void thePatienceForGarbageBeginsWhenTheOthersHaveGone() {
		var account = this.heap.account;
		try (var peer = account.open(); var solve = account.open()) {
			step(peer, 300L).run();
			step(solve, 400L).run();
			this.atSecond(20L, () -> {
				// The account has not been told what the peer holds of it.
				this.heap.marked(700L * MIB);
				this.atSecond(40L, () -> {
					peer.close();
					this.heap.freeBytes.set(200L * MIB);
					this.atSecond(50L, () -> {
						this.heap.marked(650L * MIB);
						this.atSecond(65L, () -> this.heap.marked(200L * MIB));
					});
				});
			});
			assertNull(this.await(solve, step(solve, 600L), NO));
			assertEquals(65L, this.seconds());
			assertEquals(600L * MIB, account.reserved());
		}
	}

	@Test
	void theNextCollectionFindsWhatARefusedSolveHolds() {
		var account = this.heap.account;
		try (var solve = account.open()) {
			step(solve, 100L).run();
			this.heap.freeBytes.set(MIB);
			// 400 MiB are the game's, and this solve has filled its 100 since it was admitted.
			this.atSecond(10L, () -> this.heap.marked(500L * MIB));
			assertNull(this.await(solve, () -> solve.admitSolve(400L * MIB, 400L * MIB, 100L * MIB, 0L, MAX, account.snapshot()), NO));
			assertEquals(10L, this.seconds());
		}
	}

	@Test
	void whatNeverFitsIsNotWaitedFor() {
		this.heap.marked(0L);
		this.heap.freeBytes.set(MIB);
		try (var solve = this.heap.account.open()) {
			step(solve, 700L).run();
			assertNotNull(this.await(solve, step(solve, 801L), NO), "more than the maximum heap less the reserve");
			assertEquals(0L, this.seconds());
		}
	}

	@Test
	void aSolveThatIsStoppedOrHasToGiveWayDoesNotWait() {
		var account = this.heap.account;
		var stopped = new AtomicBoolean();
		try (var flood = account.open(); var peer = account.open(); var solve = account.open()) {
			step(peer, 300L).run();
			step(solve, 400L).run();
			this.atSecond(5L, () -> stopped.set(true));
			assertThrows(CancellationException.class, () -> await(account, solve, step(solve, 600L), stopped::get, NO, NO, true));
			assertEquals(5L, this.seconds());
			assertEquals(700L * MIB, account.reserved());
			solve.waitsFor(solve.refusal(600L * MIB, 500L * MIB, account.snapshot()));
			solve.waitsFor(null);
			assertFalse(peer.blocksAnEarlierWait());

			// An earlier flood takes the last of the heap and names those that began after it.
			flood.admit(50L * MIB, 50L * MIB, MAX, account.snapshot());
			var revoked = assertThrows(HeapReservations.Shortage.class, step(solve, 600L)::run);
			assertSame(revoked, new SolveWait(account, solve, NO, NO, NO, true).await(revoked, () -> { throw revoked; }));
		}
	}
}
