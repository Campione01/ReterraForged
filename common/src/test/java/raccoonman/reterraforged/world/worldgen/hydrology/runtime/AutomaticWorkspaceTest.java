package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassPriority.IDLE;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassPriority.START_AHEAD;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassScheduler.Job;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassScheduler.State;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.StartAhead.Player;

class AutomaticWorkspaceTest {
	private static final long GIB = 1L << 30;
	private static final long HALF_GIB = GIB / 2;
	private static final int VIEW = 12 * 16;
	private final AtomicLong clock = new AtomicLong(TimeUnit.SECONDS.toNanos(100));
	private final LandmassScheduler scheduler = new LandmassScheduler("workspace", 1, 4, 2, 2, this.clock::get);
	private final HeapReservations account = new HeapReservations(new AdmissionCollector(this.clock::get, () -> {}));
	private final CountDownLatch drain = new CountDownLatch(1);
	private final AtomicInteger completed = new AtomicInteger();
	private final AtomicReference<Throwable> failure = new AtomicReference<>();

	@BeforeEach
	void approach() {
		this.scheduler.idleAdmission(() -> 2, () -> false);
		this.scheduler.approach(List.of(new Player(0, 0, 10, 0, VIEW)));
	}

	@AfterEach
	void close() {
		this.drain.countDown();
		this.scheduler.close();
		assertTrue(this.scheduler.awaitQuiet(3000));
		assertEquals(0L, this.account.reserved());
		assertEquals(0, this.account.live());
	}

	private void await(BooleanSupplier event, String what) throws InterruptedException {
		TestDeadlines.await(() -> this.failure.get() != null || event.getAsBoolean(), 3, TimeUnit.SECONDS, what);
		if (this.failure.get() != null) throw new AssertionError(this.failure.get());
	}

	@FunctionalInterface
	private interface Work {
		void run(LandmassScheduler.Run run, HeapReservations.Reservation workspace) throws Exception;
	}

	private Job submit(LandmassPriority priority, AheadBudget budget, long bytes, Work work) {
		return this.scheduler.submitAhead(priority, true, budget, run -> {
			try (var workspace = this.account.open()) {
				this.admit(workspace, bytes);
				work.run(run, workspace);
			}
			this.completed.incrementAndGet();
		}, error -> this.failure.compareAndSet(null, error));
	}

	private void admit(HeapReservations.Reservation workspace, long bytes) {
		workspace.admit(bytes, bytes, 32 * GIB, this.account.snapshot());
		assertEquals(bytes, workspace.bytes());
	}

	private static AheadBudget island(int eta, int secondsLeft, long forecast) {
		int x = VIEW + AheadBudget.SEA_MARGIN + 10 * eta;
		var mask = CoarseMask.of(1, new long[] { CoarseMask.pack(x, 0) });
		return new AheadBudget(mask, () -> false, now -> secondsLeft <= 10, forecast);
	}

	private Job hold(LandmassPriority priority, AheadBudget budget, long bytes) throws InterruptedException {
		long total = this.account.reserved() + bytes;
		var owner = this.submit(priority, budget, bytes, (run, workspace) -> {
			this.drain.await();
			run.checkpoint(true);
		});
		this.await(() -> this.account.reserved() == total, "the owner holds its grant");
		return owner;
	}

	private Job start(int eta, long bytes) {
		return this.submit(START_AHEAD, island(eta, 90, bytes), bytes, (run, workspace) -> run.beginCommit());
	}

	private void finish(int count, Job... uninterrupted) throws InterruptedException {
		this.drain.countDown();
		this.await(() -> this.completed.get() == count, "all bodies finish");
		for (Job job : uninterrupted) assertEquals(1, job.runs());
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void aSuspendedIdleOwnerAtNinetyFivePercentGivesWayEvenWithTenSecondsLeft(boolean bothInfinite) throws Exception {
		if (bothInfinite) this.scheduler.approach(List.of());
		var far = this.hold(IDLE, island(120, 10, 2 * GIB), 2 * GIB);
		far.progress("BAND", 0.95);
		this.scheduler.idleAdmission(() -> 0, () -> false);
		this.scheduler.refreshIdle();
		this.drain.countDown();
		this.await(() -> far.state() == State.SUSPENDED, "idle computing is off");
		var near = this.start(40, 4 * GIB);
		if (bothInfinite) {
			assertEquals(Double.POSITIVE_INFINITY, far.budget().seconds());
			assertEquals(Double.POSITIVE_INFINITY, near.budget().seconds());
		}
		this.await(() -> this.completed.get() == 1 && far.state() == State.QUEUED, "the nearer island finishes alone");
		assertEquals(4 * GIB, this.account.peakReserved());
		this.scheduler.idleAdmission(() -> 2, () -> false);
		this.scheduler.refreshIdle();
		this.finish(2, near);
		assertEquals(2, far.runs());
	}

	@Test
	void onlyTheLastOfThreeArrivalsGivesWayBeforeTheNewStart() throws Exception {
		this.scheduler.concurrency(3);
		var middle = this.hold(START_AHEAD, island(70, 90, GIB), GIB);
		var far = this.hold(START_AHEAD, island(120, 90, GIB), GIB);
		var near = this.start(40, 2 * GIB);
		assertTrue(far.cancelled());
		assertFalse(middle.cancelled());
		assertEquals(0, near.runs());
		this.finish(3, middle, near);
		assertEquals(2, far.runs());
	}

	@ParameterizedTest
	@CsvSource({ "40, 90, 120, 1", "120, 10, 40, 2", "40, 90, 40, 2" })
	void aNearerTiedOrAlmostFinishedRunningOwnerKeepsItsGrant(int eta, int secondsLeft, int nextEta, int slots) throws Exception {
		this.scheduler.concurrency(slots);
		var owner = this.hold(IDLE, island(eta, secondsLeft, 2 * GIB), 2 * GIB);
		var next = this.start(nextEta, GIB + 1);
		assertEquals(State.RUNNING, owner.state());
		assertEquals(0, next.runs());
		this.finish(2, owner, next);
		assertEquals(2 * GIB, this.account.peakReserved());
	}

	@Test
	void aWorkerCanGrowPastTheLimitAfterAnExactFitAgainstHeldBytes() throws Exception {
		this.scheduler.concurrency(2);
		var far = this.hold(START_AHEAD, island(120, 90, 4 * GIB), 2 * GIB);
		var near = this.submit(START_AHEAD, island(40, 90, GIB), GIB, (run, workspace) -> {
			assertEquals(3 * GIB, this.account.reserved());
			CompletableFuture.runAsync(() -> this.admit(workspace, GIB + 1)).get(3, TimeUnit.SECONDS);
			run.beginCommit();
		});
		this.await(() -> this.completed.get() == 1, "the worker grows while the other grant is still held");
		assertEquals(3 * GIB + 1, this.account.peakReserved());
		this.finish(2, far, near);
	}

	@Test
	void arrivalWithdrawalKeepsAllThreeOwnersAndChunkDemandBypassesTheLimit() throws Exception {
		this.scheduler.concurrency(4);
		var near = this.hold(START_AHEAD, island(40, 90, 2 * GIB), 2 * GIB);
		this.scheduler.promote(near, LandmassPriority.ARRIVAL);
		var far = this.hold(START_AHEAD, island(120, 90, GIB), GIB);
		var middle = this.hold(START_AHEAD, island(70, 90, GIB), GIB);
		this.scheduler.releaseArrival(near, START_AHEAD);
		assertFalse(near.cancelled() || far.cancelled() || middle.cancelled());
		var chunk = this.start(160, 2 * GIB);
		assertEquals(0, chunk.runs());
		this.scheduler.promote(chunk, LandmassPriority.BLOCKING);
		this.await(() -> this.completed.get() == 1, "the chunk gets its grant");
		assertEquals(6 * GIB, this.account.peakReserved());
		this.finish(4, near, far, middle, chunk);
	}

	private static Stream<Arguments> pausedGrants() {
		return Stream.of(Arguments.of(HALF_GIB + 1, 2.0 / 3.0, true),
			Arguments.of(HALF_GIB, 0.5, false), Arguments.of(GIB, 0.75, false));
	}

	@ParameterizedTest
	@MethodSource("pausedGrants")
	void aMinutePausedReleasesOnlyLargeGrantsThroughTwoThirds(long bytes, double progress, boolean restart) throws Exception {
		long left = CoarseMask.pack(-1, 0), right = CoarseMask.pack(1, 0);
		var result = new AtomicReference<long[]>();
		var job = this.submit(IDLE, island(40, 90, bytes), bytes, (run, workspace) -> {
			var mask = CoarseMask.of(1, new long[] { right, left });
			long first = mask.nearestSite(-1, 0);
			run.progress("BAND", progress);
			this.drain.await();
			run.checkpoint(true);
			result.set(new long[] { first, mask.nearestSite(0, 0), mask.nearestSite(1, 0) });
		});
		this.await(() -> job.fraction() == progress, "the first site is computed");
		this.scheduler.limits(true, 2, 2);
		this.drain.countDown();
		this.await(() -> this.scheduler.suspended() == 1, "the coordinator drains under pause");
		this.clock.addAndGet(TimeUnit.MINUTES.toNanos(1) - 1);
		this.scheduler.refreshIdle();
		assertEquals(State.SUSPENDED, job.state());
		assertFalse(job.cancelled());
		assertEquals(bytes, this.account.reserved());
		this.clock.incrementAndGet();
		this.scheduler.refreshIdle();
		if (restart) this.await(() -> job.state() == State.QUEUED && !job.cancelled(), "the paused body unwinds");
		else assertEquals(State.SUSPENDED, job.state());
		assertFalse(job.cancelled());
		assertEquals(restart ? 0 : bytes, this.account.reserved());
		assertEquals(restart ? 0 : 1, this.account.live());
		this.scheduler.limits(false, 2, 2);
		this.finish(1);
		assertEquals(restart ? 2 : 1, job.runs());
		assertArrayEquals(new long[] { left, left, right }, result.get());
	}
}
