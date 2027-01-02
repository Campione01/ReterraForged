package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongUnaryOperator;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;

/** While the game runs, admissions wait for the game's own collections, and only completed collections of an empty heap prove anything. */
class PlayCollectionTest {
	private static final long MIB = 1L << 20, GIB = 1L << 30;
	private final PlayHeap heap = new PlayHeap(GIB);
	private final AdmissionCollector collector = this.heap.collector;
	private final HeapReservations account = this.heap.account;

	/** A round for a stopping server, which may collect at once and again after five seconds. */
	private MemoryVerdict.@Nullable Round collect(MemoryNeed need) {
		return this.account.makeRoom(need, () -> MemoryWaiter.STOPPING, 0L);
	}

	@Test
	void ordinaryAdmissionsOnlyWaitForANaturalCollection() {
		var ordinary = List.<LongUnaryOperator>of(
			required -> this.collector.reread(this.heap.freeBytes::get, required),
			required -> this.collector.reread(this.heap.freeBytes::get, required, () -> false).available(),
			required -> this.collector.measure(this.heap.freeBytes::get, required, true).available(),
			required -> this.collector.collectNearMiss(this.heap.freeBytes::get, required, () -> false).available(),
			required -> this.collector.collectForAdmission(this.heap.freeBytes::get, required, () -> false).available(),
			required -> this.collector.collectForDiscovery(this.heap.freeBytes::get, required, () -> false));
		for (var admission : ordinary) {
			this.heap.freeBytes.set(GIB);
			this.heap.whileWaiting = () -> {};
			long begun = this.heap.clockNanos.get();
			assertEquals(GIB, admission.applyAsLong(2L * GIB), "the figure that was read, not the one that was hoped for");
			long waited = this.heap.clockNanos.get() - begun;
			assertTrue(waited > 0L && waited <= AdmissionCollector.LONG_NATURAL_WAIT_NANOS, () -> "waited " + waited);

			this.heap.whileWaiting = () -> this.heap.freeBytes.set(3L * GIB);
			begun = this.heap.clockNanos.get();
			assertEquals(3L * GIB, admission.applyAsLong(2L * GIB));
			assertTrue(this.heap.clockNanos.get() - begun < AdmissionCollector.NATURAL_WAIT_NANOS, "a natural collection ends the wait");
		}
		this.heap.freeBytes.set(GIB);
		this.collector.serverThread(Thread.currentThread());
		long begun = this.heap.clockNanos.get();
		for (var admission : ordinary) assertEquals(GIB, admission.applyAsLong(2L * GIB));
		assertEquals(begun, this.heap.clockNanos.get(), "the server thread only reads again");
		assertEquals(0L, this.collector.collections());
	}

	@Test
	void whoWaitsDecidesHowSoonAndHowOftenToCollect() {
		record Rule(MemoryWaiter waiter, long firstAfterSeconds, long againAfterSeconds) {}
		var need = new MemoryNeed(200L * MIB, true, true);
		for (var rule : List.of(new Rule(MemoryWaiter.CHUNK, 20L, 60L), new Rule(MemoryWaiter.ARRIVAL, 3L, 60L), new Rule(MemoryWaiter.REQUEST, 3L, 60L),
				new Rule(MemoryWaiter.SERVER, 3L, 20L), new Rule(MemoryWaiter.STOPPING, 0L, 5L))) {
			var fresh = new PlayHeap(GIB);
			fresh.freeBytes.set(100L * MIB);
			long first = TimeUnit.SECONDS.toNanos(rule.firstAfterSeconds);
			if (first > 0L) assertNull(fresh.account.makeRoom(need, rule::waiter, first - 1L), rule::toString);
			assertNotNull(fresh.account.makeRoom(need, rule::waiter, first), rule::toString);
			fresh.clockNanos.addAndGet(TimeUnit.SECONDS.toNanos(rule.againAfterSeconds) - 1L);
			assertNull(fresh.account.makeRoom(need, rule::waiter, Long.MAX_VALUE), rule::toString);
			fresh.clockNanos.incrementAndGet();
			assertNotNull(fresh.account.makeRoom(need, rule::waiter, Long.MAX_VALUE), rule::toString);
			assertEquals(2L, fresh.collector.collections(), rule::toString);
		}
		this.heap.freeBytes.set(100L * MIB);
		assertNull(this.account.makeRoom(need, () -> MemoryWaiter.NOBODY, Long.MAX_VALUE));
		assertEquals(0L, this.collector.collections(), "background work never asks for one");
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void aLateStepOfALandmassAskedForByHandWaitsForItsRoundUnlessItsPlaceIsWanted(boolean wanted) {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var contexts = new AtomicInteger();
		var preparation = CanonicalWorldFixture.preparation(preset, 42L, this.heap.freeBytes::get, (x, z) -> Math.abs(x) <= 160 && Math.abs(z) <= 160,
			contexts, this.collector);
		var filled = new AtomicBoolean();
		var placeWanted = new AtomicBoolean();
		var work = new PreparationWork() {
			@Override public MemoryWaiter waiter() {
				// Something more urgent comes while the step waits for memory.
				if (wanted && filled.get()) placeWanted.set(true);
				return MemoryWaiter.REQUEST;
			}
			@Override public boolean cancelled() { return false; }
			@Override public int checkpoint(boolean await) {
				if (await) placeWanted.set(false);
				return placeWanted.get() ? 0 : 1;
			}
			@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
		};
		var island = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(BlockPos.ZERO, work)).descriptor();
		var plan = assertInstanceOf(LandmassPreparation.Plan.class, preparation.plan(island, new LandmassPreparation.Named(FluvialQuality.DRAFT)));
		this.heap.collection = () -> this.heap.freeBytes.set(GIB);
		int solves = contexts.get();
		var outcome = preparation.compute(plan, work, progress -> {
			// Garbage fills the heap once the first admission has let the solve begin.
			if (progress.stage() == FluvialPreparationProgress.Stage.SAMPLING && !filled.getAndSet(true)) this.heap.freeBytes.set(100L * MIB);
		}, null, this.account);
		assertTrue(filled.get());
		assertEquals(solves + 1, contexts.get(), "what was computed before the refused step is kept, or given up at once");
		if (wanted) {
			assertEquals(LandmassPreparation.FailureKind.NOT_ENOUGH_MEMORY, assertInstanceOf(LandmassPreparation.Refused.class, outcome).kind());
			assertEquals(0L, this.collector.collections());
		} else {
			assertInstanceOf(LandmassPreparation.Computed.class, outcome);
			assertEquals(1L, this.collector.collections());
		}
	}

	@Test
	void theServerStandsWhenItsThreadAsksOrHasNotTickedForTwoSeconds() {
		assertFalse(this.collector.serverStands(), "there is no server");
		this.collector.serverThread(Thread.currentThread());
		assertTrue(this.collector.serverStands(), "its own thread is the one that waits");
		this.heap.passSeconds(2L);
		assertFalse(CompletableFuture.supplyAsync(this.collector::serverStands).join());
		this.heap.clockNanos.incrementAndGet();
		assertTrue(CompletableFuture.supplyAsync(this.collector::serverStands).join());
		this.collector.serverTicked();
		assertFalse(CompletableFuture.supplyAsync(this.collector::serverStands).join());
	}

	@Test
	void onlyCompletedCollectionsWithNobodyElseThereMakeAShortageCertain() {
		// The reserve leaves 95 MiB of what is free, and 819 MiB of the maximum heap.
		this.heap.freeBytes.set(300L * MIB);
		// The one lacks more than a tenth of the maximum heap, the other less.
		MemoryNeed far = new MemoryNeed(250L * MIB, true, true), slightly = new MemoryNeed(150L * MIB, true, true);
		assertTrue(this.account.certain(new MemoryNeed(820L * MIB, true, false)), "more than the maximum heap less the reserve");
		assertFalse(this.account.certain(far));

		this.heap.completes = false;
		assertFalse(this.collect(far).completed());
		assertFalse(this.account.certain(far), "a collection that did not complete proves nothing");
		assertEquals(1L, this.collector.collections());

		this.heap.completes = true;
		this.heap.passSeconds(60L);
		try (var other = this.account.open()) {
			other.admit(50L * MIB, 50L * MIB, GIB, this.account.snapshot());
			assertNull(this.collect(far), "beside a workspace");
		}
		try (var computation = this.account.compute()) {
			assertNull(CompletableFuture.supplyAsync(() -> this.collect(far)).join(), "beside a computation");
		}
		assertEquals(1L, this.collector.collections(), "no pause while others can still give memory back");

		assertTrue(this.collect(far).completed());
		assertTrue(this.account.certain(far));
		assertFalse(this.account.certain(new MemoryNeed(250L * MIB, true, true, null, true, 0L)), "an estimate decides nothing");
		assertFalse(this.account.certain(slightly), "the game may just hold a little more than usual");
		this.heap.passSeconds(15L);
		assertTrue(this.collect(slightly).completed());
		assertFalse(this.account.certain(slightly), "two readings of nearly the same moment");
		this.heap.passSeconds(5L);
		assertTrue(this.collect(slightly).completed());
		assertTrue(this.account.certain(slightly), "two readings twenty seconds apart");
		this.heap.passSeconds(60L);
		this.heap.clockNanos.incrementAndGet();
		assertFalse(this.account.certain(far), "old readings decide nothing");
	}

	@Test
	void twoCollectionsAreAsFarApartForTheVerdictAsForTheInterval() {
		var need = new MemoryNeed(150L * MIB, true, true);
		this.heap.freeBytes.set(300L * MIB);
		var logger = (Logger) LogManager.getLogger("ReTerraForged");
		// On a busy machine it takes a second to write about the first one.
		var slowOnce = new AbstractAppender("SlowOnce", null, null, true, Property.EMPTY_ARRAY) {
			private boolean slow = true;

			@Override
			public void append(LogEvent event) {
				if (this.slow) PlayCollectionTest.this.heap.passSeconds(1L);
				this.slow = false;
			}
		};
		slowOnce.start();
		Level level = logger.getLevel();
		logger.addAppender(slowOnce);
		logger.setLevel(Level.INFO);
		try {
			assertNotNull(this.account.makeRoom(need, () -> MemoryWaiter.SERVER, Long.MAX_VALUE));
			assertEquals(1L, TimeUnit.NANOSECONDS.toSeconds(this.heap.clockNanos.get()));
			this.heap.passSeconds(19L);
			assertNotNull(this.account.makeRoom(need, () -> MemoryWaiter.SERVER, Long.MAX_VALUE), "twenty seconds after the end of the first");
			assertTrue(this.account.certain(need));
		} finally {
			logger.removeAppender(slowOnce);
			logger.setLevel(level);
			slowOnce.stop();
		}
	}

	@Test
	void collectionsThatNeverCompleteAreProvokedWithinLimits() {
		var need = new MemoryNeed(200L * MIB, true, true);
		var histograms = new AtomicInteger();
		this.heap.histogram = () -> {
			histograms.incrementAndGet();
			return false;
		};
		this.heap.completes = false;
		this.heap.freeBytes.set(100L * MIB);
		assertFalse(this.collect(need).completed());
		assertEquals(1, histograms.get(), "not again on a JVM that does not collect for it");
		assertTrue(this.heap.clockNanos.get() <= TimeUnit.SECONDS.toNanos(12L), () -> this.heap.clockNanos + " ns");
		assertTrue(this.heap.allocatedBytes.get() > GIB / 2L && this.heap.allocatedBytes.get() <= GIB, this.heap.allocatedBytes::toString);

		this.heap.passSeconds(5L);
		this.heap.allocatedBytes.set(0L);
		this.heap.provoked = allocated -> {
			if (allocated >= 64L * MIB) this.heap.freeBytes.set(GIB);
		};
		assertTrue(this.collect(need).missingBytes() <= 0L);
		assertTrue(this.heap.allocatedBytes.get() < 70L * MIB, "it ends as soon as the step fits");

		this.heap.passSeconds(5L);
		this.heap.freeBytes.set(100L * MIB);
		this.heap.allocatedBytes.set(0L);
		var waiter = new AtomicReference<>(MemoryWaiter.STOPPING);
		this.heap.whileWaiting = () -> waiter.set(MemoryWaiter.STOPPED);
		assertNull(this.account.makeRoom(need, waiter::get, 0L));
		assertTrue(this.heap.allocatedBytes.get() < 10L * MIB, "it ends as soon as nobody waits");
	}

	@Test
	void theClassHistogramCollectsWhereTheRequestIsIgnored() {
		var need = new MemoryNeed(200L * MIB, true, true);
		var requests = new AtomicInteger();
		var histogramsAtNanos = new ArrayList<Long>();
		this.heap.completes = false;
		this.heap.collection = requests::incrementAndGet;
		this.heap.freeBytes.set(100L * MIB);
		this.heap.histogram = () -> {
			histogramsAtNanos.add(this.heap.clockNanos.get());
			// The JVM leaves the first collection out, because another thread compresses data.
			if (histogramsAtNanos.size() == 1) return true;
			this.heap.freeBytes.set(300L * MIB);
			this.heap.announce();
			return true;
		};
		var round = this.collect(need);
		assertTrue(round.completed());
		assertEquals(Math.ceilDiv(GIB, 5) - 100L * MIB, round.missingBytes(), "the reserve and 200 MiB, of which 300 MiB are free");
		assertEquals(2, histogramsAtNanos.size());
		assertTrue(histogramsAtNanos.getLast() - histogramsAtNanos.getFirst() >= TimeUnit.SECONDS.toNanos(2L), histogramsAtNanos::toString);
		assertTrue(this.account.certain(need), "it proves as much as a requested collection");

		this.heap.passSeconds(4L);
		assertNull(this.collect(need), "and has the same interval");
		this.heap.passSeconds(1L);
		assertTrue(this.collect(need).completed());
		assertEquals(3, histogramsAtNanos.size());
		assertEquals(1, requests.get(), "a request that this JVM ignores is not repeated");
	}

	/** Such a solve begins with less than its peak. However much a later step lacks, it can be garbage. */
	@Test
	void aSolveThatAPlayerWaitsForCollectsBeforeItGivesUpALargeStep() {
		TestContexts.bootstrapMinecraft();
		long max = 8L * GIB, allowance = 32L * MIB;
		var game = new PlayHeap(max);
		game.freeBytes.set(Origin.OTHER.headroom(max) + GIB);
		game.collection = () -> game.freeBytes.set(max);
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), 42L, game.freeBytes::get,
			() -> { throw new AssertionError("unexpected sampling"); }, game.collector, Origin.OTHER);
		var plan = (LandmassPreparation.Plan) preparation.plan(LandmassPreparationTest.descriptor(preset), new LandmassPreparation.Budget(500_000));
		try (var solve = preparation.new HeapAllowance(plan, game.account)) {
			solve.admit(GIB, GIB - allowance);
			assertThrows(LandmassPreparation.HeapRefusal.class, () -> solve.admit(4L * GIB, 4L * GIB - allowance));
			assertEquals(0L, game.collector.collections(), "background work starts over later");

			solve.waiter = () -> MemoryWaiter.CHUNK;
			solve.admit(4L * GIB, 4L * GIB - allowance);
			assertEquals(4L * GIB - allowance, game.account.reserved());
			assertEquals(1L, game.collector.collections());
		}
	}

	@Test
	void theGamesOwnCollectionsOnlyHurryAWait() {
		var need = new MemoryNeed(200L * MIB, true, true);
		this.heap.freeBytes.set(100L * MIB);
		try (var computation = this.account.compute()) {
			this.heap.marked(900L * MIB);
		}
		this.heap.marked(HeapCeiling.MARKING_PAUSES - 1, 900L * MIB);
		assertNull(this.account.makeRoom(need, () -> MemoryWaiter.ARRIVAL, 0L), "not one whole marking and its sweep since the computation");
		this.heap.marked(1, 900L * MIB);
		assertFalse(this.account.certain(need), "what they leave in use still counts garbage");
		assertNull(this.account.makeRoom(need, () -> MemoryWaiter.CHUNK, 0L), "a chunk of a running server keeps its patience");

		this.heap.collection = () -> this.heap.freeBytes.set(GIB);
		assertTrue(this.account.makeRoom(need, () -> MemoryWaiter.ARRIVAL, 0L).missingBytes() < 0L, "an arrival need not wait for more of them");
		this.heap.freeBytes.set(100L * MIB);
		assertFalse(this.account.hopeless(need), "a completed collection replaces their figure");
	}
}
