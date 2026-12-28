package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyPreviewCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.GraphAdmissionFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PlayHeap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationWork;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFlowStorageTest;

@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LandmassSchedulerSuspensionTest {
	final LandmassScheduler scheduler = new LandmassScheduler("test-suspended-landmass", 1, 12, 4, 8);
	final Map<String, Throwable> failures = new ConcurrentHashMap<>();

	@AfterEach
	void close() {
		this.scheduler.close();
		assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER), "a started body survived close");
	}

	LandmassScheduler.Job submit(String name, LandmassPriority priority, LandmassScheduler.Body body) {
		return this.scheduler.submitResumable(priority, body, failure -> this.failures.put(name, failure));
	}

	static void gate(LandmassScheduler.Run run, CountDownLatch gate) throws InterruptedException {
		while (!gate.await(2L, TimeUnit.MILLISECONDS)) {
			run.checkpoint(false);
		}
	}

	private static Preset fastPreset() {
		FluvialTransportTestBootstrap.bootstrap();
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().fastMode = true;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		return preset;
	}

	// A deep crater with a wide rim survives conditioning and reaches the lake budget.
	private static CanonicalWorldFixture.Surface crater(Preset preset) {
		return (x, z, cell, water) -> {
			double radius = Math.hypot(x, z);
			double height = Math.min(24 + radius * 0.5, (384 - radius) * 0.5);
			cell.height = water + (float) (height / preset.world().properties.worldHeight);
			return height > 0;
		};
	}

	@Test
	void resumableFastLakeSolveKeepsWaitingCheckpointsOnTheCoordinator() throws Exception {
		var preset = fastPreset();
		var preparation = CanonicalWorldFixture.preparation(preset, 42L, () -> 2L << 30, crater(preset), new AtomicInteger());
		var workers = ConcurrentHashMap.<Thread>newKeySet();
		var result = new CompletableFuture<LandmassPreparation.Computation>();
		this.scheduler.submitResumable(LandmassPriority.PREGENERATION, run -> {
			var work = new PreparationWork() {
				@Override public boolean cancelled() { return run.cancelled(); }
				@Override public int threadPriority() { return run.threadPriority(); }
				@Override public int checkpoint(boolean await) {
					if (HydrologyWorkers.isWorker()) workers.add(Thread.currentThread());
					return run.checkpoint(await);
				}
			};
			var resolved = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(BlockPos.ZERO, work));
			var plan = assertInstanceOf(LandmassPreparation.Plan.class, preparation.plan(resolved.descriptor(),
				new LandmassPreparation.Named(FluvialQuality.DRAFT), ComputationProfile.FAST));
			result.complete(preparation.compute(plan, work));
		}, result::completeExceptionally);
		var computed = assertInstanceOf(LandmassPreparation.Computed.class, result.get());
		assertTrue(computed.vectors().lakeCount > 0);
		assertTrue(workers.size() >= Math.min(2, HydrologyWorkers.capacity()));
	}

	@ParameterizedTest(name = "FAST lake balance: workers={0}, cancel={1}")
	@CsvSource({"1,false", "4,false", "1,true", "4,true"})
	void pauseDuringFastLakeBalance(int requestedWorkers, boolean cancel, @TempDir Path directory) throws Exception {
		var preset = fastPreset();
		preset.world().properties.spawnType = SpawnType.USER_SELECTED;
		preset.world().properties.spawnX = preset.world().properties.spawnZ = 0;
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), 42L);
		var store = HydrologyPreviewCache.open(directory).artifacts();
		var service = CanonicalWorldFixture.service(store, requestedWorkers, () -> 2L << 30, crater(preset), new AtomicInteger());
		var pause = new LakePause();
		var result = new CompletableFuture<FluvialPreparationResult>();
		this.scheduler.limits(false, requestedWorkers, requestedWorkers);
		var job = this.scheduler.submitResumable(LandmassPriority.PREGENERATION, run -> {
			assertEquals(requestedWorkers, run.workers(), "scheduler allowance");
			try (var scope = HydrologyWorkers.observeCpu(ignored -> pause.taskFinished())) {
				result.complete(service.prepare(request, pause.watch(run), event -> run.progress(event.stage().name(), event.totalProgress())));
			}
		}, result::completeExceptionally);

		try {
			await(() -> pause.draining.get() || result.isDone(), "coordinator observes zero allowance with a lake task in flight");
			if (result.isDone()) result.get();
			assertSame(LandmassScheduler.State.SUSPENDING, job.state());
			assertEquals(1, this.scheduler.running());
			assertTrue(pause.inFlight.contains(pause.leaf.get()), "the held lake task must still be in flight");
		} finally {
			pause.release.countDown();
		}
		await(() -> job.state() == LandmassScheduler.State.SUSPENDED || result.isDone(), "lake solve parks after draining");
		if (result.isDone()) result.get();
		assertSame(LandmassScheduler.State.SUSPENDED, job.state());
		assertEquals(0, pause.active.get(), "a shared task survived suspension");
		int capacity = Math.min(requestedWorkers, HydrologyWorkers.capacity());
		assertTrue(pause.participants.size() >= Math.min(2, capacity), "too few participating workers");
		int peak = pause.peak.get();
		assertTrue(peak >= 1 && peak <= capacity, () -> "peak tasks=" + peak + ", capacity=" + capacity);
		assertEquals(0, this.scheduler.running());
		assertEquals(1, this.scheduler.suspended());
		try (var files = Files.walk(directory)) {
			assertTrue(files.anyMatch(p -> p.toString().endsWith(ArtifactKey.suffix(ArtifactKind.PREPARED_INPUT))),
				"the solve must have real staged input to discard on cancellation");
		}

		if (cancel) {
			this.scheduler.close();
			var failure = assertThrows(ExecutionException.class, result::get);
			assertInstanceOf(LandmassUnavailableException.class, failure.getCause());
			assertTrue(job.cancelled());
			try (var files = Files.walk(directory)) {
				assertFalse(files.anyMatch(p -> Files.isRegularFile(p) || p.getFileName().toString().startsWith(".staging-")),
					"cancelled preparation left published or staged data");
			}
		} else {
			this.scheduler.limits(false, requestedWorkers, requestedWorkers);
			var resumed = result.get();
			var fresh = HydrologyPreviewCache.open(directory.resolve("uninterrupted")).artifacts();
			var reference = CanonicalWorldFixture.service(fresh, requestedWorkers, () -> 2L << 30, crater(preset), new AtomicInteger())
				.prepare(request, () -> false, ignored -> {});
			assertEquals(reference.islands().getFirst().storedFormHash(), resumed.islands().getFirst().storedFormHash());
			assertEquals(reference.manifestKey(), resumed.manifestKey());
			assertTrue(Files.isRegularFile(store.directory().resolve(resumed.manifestKey().fileName())));
		}
		assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
		assertEquals(1, job.runs());
		assertFalse(service.isRunning());
	}

	private final class LakePause {
		final Set<Thread> participants = ConcurrentHashMap.newKeySet();
		final Set<Thread> inFlight = ConcurrentHashMap.newKeySet();
		final AtomicInteger active = new AtomicInteger();
		final AtomicInteger peak = new AtomicInteger();
		final AtomicReference<Thread> leaf = new AtomicReference<>();
		final CountDownLatch release = new CountDownLatch(1);
		final AtomicBoolean draining = new AtomicBoolean();

		// SharedRowBatches.runLane reads the priority after claiming each task and charges CPU on return.
		void taskStarted() {
			var worker = Thread.currentThread();
			this.participants.add(worker);
			assertTrue(this.inFlight.add(worker), "a worker claimed another task before returning");
			this.peak.accumulateAndGet(this.active.incrementAndGet(), Math::max);
		}

		void taskFinished() {
			// The worker also reports once on exit from the lane.
			if (this.inFlight.remove(Thread.currentThread())) this.active.decrementAndGet();
		}

		PreparationWork watch(LandmassScheduler.Run run) {
			var coordinator = Thread.currentThread();
			return new PreparationWork() {
				@Override public boolean cancelled() { return run.cancelled(); }
				@Override public int threadPriority() {
					if (HydrologyWorkers.isWorker()) taskStarted();
					return run.threadPriority();
				}
				@Override public int checkpoint(boolean wait) {
					var current = Thread.currentThread();
					if (current != coordinator && leaf.get() == null && StackWalker.getInstance().walk(frames ->
						frames.anyMatch(frame -> frame.getClassName().endsWith(".fast.LakeWaterBalance")
							&& frame.getMethodName().equals("checkWorker"))) && leaf.compareAndSet(null, current)) {
						assertTrue(HydrologyWorkers.isWorker());
						scheduler.limits(true, run.workers(), run.workers());
						try {
							assertTrue(TestDeadlines.await(release, 20, TimeUnit.SECONDS));
						} catch (InterruptedException interrupted) {
							Thread.currentThread().interrupt();
							throw new CancellationException();
						}
					}
					if (wait) {
						assertSame(coordinator, current, "a worker attempted a waiting checkpoint");
						assertEquals(0, active.get(), "coordinator waited before all shared tasks returned");
					}
					int allowance = run.checkpoint(wait);
					if (current == coordinator && allowance == 0) draining.set(true);
					return allowance;
				}
			};
		}
	}

	@Test
	void pauseRetainsTheBodyThreadArraysProgressAndLiveAllowance() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), drained = new CountDownLatch(1), resumed = new CountDownLatch(1), finish = new CountDownLatch(1);
		AtomicReference<Thread> before = new AtomicReference<>(), after = new AtomicReference<>();
		AtomicReference<int[]> retained = new AtomicReference<>();
		AtomicInteger allowance = new AtomicInteger();
		LandmassScheduler.Job job = this.submit("retained", LandmassPriority.PREGENERATION, run -> {
			int[] values = { 2, 3, 5, 7 };
			retained.set(values);
			before.set(Thread.currentThread());
			run.progress("BAND", 0.375);
			entered.countDown();
			gate(run, drained);
			allowance.set(run.checkpoint(true));
			after.set(Thread.currentThread());
			assertSame(values, retained.get());
			values[2] += values[0];
			resumed.countDown();
			gate(run, finish);
		});
		assertTrue(TestDeadlines.await(entered, 20, TimeUnit.SECONDS));
		this.scheduler.limits(true, 4, 8);
		assertSame(LandmassScheduler.State.SUSPENDING, job.state());
		assertTrue(this.scheduler.hasRunningSolves(), "an undrained solve is still working");
		assertEquals(0, job.checkpoint(false));
		assertEquals(1, this.scheduler.running());
		assertEquals(0, this.scheduler.suspended());
		assertFalse(job.cancelled());
		drained.countDown();
		await(() -> job.state() == LandmassScheduler.State.SUSPENDED, "the drained body parks");
		assertFalse(this.scheduler.hasRunningSolves(), "a suspended solve does not count as active work");
		assertEquals(0, this.scheduler.running());
		assertEquals(1, this.scheduler.suspended());
		assertEquals(1, this.scheduler.queued());
		assertFalse(this.scheduler.awaitQuiet(20L), "a parked body was considered finished");
		assertEquals("BAND", job.stage());
		assertEquals(0.375, job.fraction());
		this.scheduler.limits(true, 2, 6);
		this.scheduler.idle(true);
		assertEquals(0, job.checkpoint(false));
		this.scheduler.limits(false, 2, 6);
		assertTrue(TestDeadlines.await(resumed, 20, TimeUnit.SECONDS));
		assertTrue(this.scheduler.hasRunningSolves(), "a resumed body counts again");
		assertSame(before.get(), after.get());
		assertArrayEquals(new int[] { 2, 3, 7, 7 }, retained.get());
		assertEquals(6, allowance.get());
		assertEquals(6, job.checkpoint(false));
		assertEquals(1, job.runs());
		assertEquals("BAND", job.stage());
		assertEquals(0.375, job.fraction());
		finish.countDown();
		assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
		assertFalse(this.scheduler.hasRunningSolves(), "a completed solve no longer counts");
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void idleValidationCanReachTheNextAdmissionUnderItsOwnReservation() throws Exception {
		TestContexts.bootstrapMinecraft();
		try (var fixture = GraphAdmissionFixture.idleEpoch()) {
			var account = fixture.reservations;
			this.scheduler.idleAdmission(() -> account.underPressureFor(this.scheduler.idleCoordinator()) ? 0 : 1,
				account::underPressure);
			var passed = new CountDownLatch(1);
			var observer = Thread.currentThread();
			var idle = this.submit("idle validation", LandmassPriority.IDLE, run -> {
				fixture.admitIdleEpoch(440, true);
				assertTrue(account.underPressure());
				assertTrue(account.underPressureFor(observer));
				assertEquals(494L << 20, account.reserved());
				assertEquals(14L << 20, account.settled());
				assertEquals(1, run.checkpoint(true));
				fixture.admitIdleEpoch(440, false);
				assertTrue(account.underPressure());
				assertEquals(1, run.checkpoint(true));
				passed.countDown();
			});
			assertTrue(TestDeadlines.await(passed, 2, TimeUnit.SECONDS), "idle owner stalled: " + this.failures);
			assertEquals(1, idle.runs());
		}
	}

	@ParameterizedTest
	@CsvSource({"false", "true"})
	void suspendedIdleReclaimsItsReservationAfterArrivalWithdrawal(boolean occupied) throws Exception {
		TestContexts.bootstrapMinecraft();
		try (var fixture = GraphAdmissionFixture.idleEpoch()) {
			var account = fixture.reservations;
			this.scheduler.idleAdmission(() -> account.underPressureFor(this.scheduler.idleCoordinator()) ? 0 : 1,
				account::underPressure);
			var entered = new CountDownLatch(1);
			var drain = new CountDownLatch(1);
			var resumed = new CountDownLatch(1);
			var idle = this.submit("idle", LandmassPriority.IDLE, run -> {
				fixture.admitIdleEpoch(440, true);
				entered.countDown();
				gate(run, drain);
				assertEquals(1, run.checkpoint(true));
				assertSame(Thread.currentThread(), this.scheduler.idleCoordinator());
				resumed.countDown();
			});
			assertTrue(TestDeadlines.await(entered, 2, TimeUnit.SECONDS), this.failures::toString);
			assertEquals(494L << 20, account.reserved());
			assertTrue(account.underPressure());
			assertFalse(account.underPressureFor(this.scheduler.idleCoordinator()));
			this.scheduler.promote(idle, LandmassPriority.ARRIVAL);
			this.scheduler.limits(true, 4, 8);
			drain.countDown();
			await(() -> idle.state() == LandmassScheduler.State.SUSPENDED, "the promoted solve drains under pause");
			assertTrue(account.underPressureFor(this.scheduler.idleCoordinator()));

			var other = new LandmassScheduler("other-idle", 1, 1, 1, 1);
			var release = new CountDownLatch(1);
			try {
				if (occupied) {
					var peer = other.submitResumable(LandmassPriority.ARRIVAL, run -> gate(run, release),
						failure -> this.failures.put("peer", failure));
					other.releaseArrival(peer, LandmassPriority.IDLE);
					assertTrue(other.idleCoordinator() != null);
				}
				this.scheduler.releaseArrival(idle, LandmassPriority.IDLE);
				this.scheduler.limits(false, 4, 8);
				if (occupied) {
					assertSame(LandmassScheduler.State.SUSPENDED, idle.state());
					assertEquals(0, this.scheduler.admittedIdleWorkers());
					release.countDown();
					assertTrue(other.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
					assertTrue(account.underPressure());
					this.scheduler.refreshIdle();
				}
				assertTrue(TestDeadlines.await(resumed, 2, TimeUnit.SECONDS), this.failures::toString);
				assertEquals(1, idle.runs());
				assertTrue(this.failures.isEmpty(), this.failures::toString);
			} finally {
				release.countDown();
				other.close();
				assertTrue(other.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
			}
		}
	}

	@Test
	void idleCanEnterAndExitPublicationBeforeWaitingAtACheckpoint() throws Exception {
		TestContexts.bootstrapMinecraft();
		try (var fixture = GraphAdmissionFixture.materialEpoch()) {
			var account = fixture.reservations;
			this.scheduler.idleAdmission(() -> account.underPressureFor(this.scheduler.idleCoordinator()) ? 0 : 1,
				account::underPressure);
			var passed = new CountDownLatch(1);
			this.submit("publication", LandmassPriority.IDLE, run -> {
				fixture.beforePublication();
				fixture.switchPublication(true, run::cancelled);
				assertEquals(1, run.checkpoint(true));
				fixture.switchPublication(false, run::cancelled);
				assertEquals(1, run.checkpoint(true));
				assertEquals(3, fixture.collector.collections());
				passed.countDown();
			});
			assertTrue(TestDeadlines.await(passed, 2, TimeUnit.SECONDS), "idle publication stalled: " + this.failures);
		}
	}

	@ParameterizedTest
	@CsvSource({"false", "true"})
	void onlyTheOwnerCanAccountForItsLiveExitArray(boolean wide) throws Exception {
		TestContexts.bootstrapMinecraft();
		try (var fixture = GraphAdmissionFixture.materialEpoch(wide)) {
			var project = AdaptiveFlowStorageTest.materialProjection(3073);
			var account = fixture.reservations;
			this.scheduler.idleAdmission(() -> account.underPressureFor(this.scheduler.idleCoordinator()) ? 0 : 1,
				account::underPressure);
			var passed = new CountDownLatch(1);
			var other = new LandmassScheduler("other-idle", 1, 1, 1, 1);
			try {
				this.submit("material", LandmassPriority.IDLE, run -> {
					fixture.admitMaterial(wide);
					var owner = Thread.currentThread();
					assertFalse(account.underPressureFor(owner));
					// Debit the heap independently of the notification. Without the real
					// project() callback, its first control.check() will stall this IDLE job.
					fixture.chargeExits();
					assertTrue(account.underPressureFor(owner), "an unexplained heap drop gives no credit");
					var checks = new AtomicInteger();
					project.accept(fixture.materialControl(new PreparationWork() {
						@Override public boolean cancelled() { return run.cancelled(); }
						@Override public int threadPriority() { return run.threadPriority(); }
						@Override public int checkpoint(boolean await) {
							assertTrue(account.underPressureFor(other.idleCoordinator()));
							assertTrue(account.underPressure());
							assertEquals(14L * 3073 * 3073, account.settled());
							assertEquals(1, run.checkpoint(await));
							checks.incrementAndGet();
							return 1;
						}
					}));
					assertEquals(13, checks.get());
					assertTrue(account.underPressureFor(owner));
					passed.countDown();
				});
				assertTrue(TestDeadlines.await(passed, 2, TimeUnit.SECONDS), "idle checkpoint stalled: " + this.failures);
			} finally {
				other.close();
			}
		}
	}

	@Test
	void blockingIslandTakesTheSlotDuringTheWideGraphWait() throws Exception {
		TestContexts.bootstrapMinecraft();
		try (var fixture = new GraphAdmissionFixture()) {
			var waiting = new CountDownLatch(1);
			var admitted = new CountDownLatch(1);
			var latency = new CompletableFuture<Long>();
			var background = this.submit("A", LandmassPriority.PREGENERATION, run -> {
				long start = System.nanoTime();
				fixture.admitWideUnderPressure(() -> {
					fixture.clock.accumulateAndGet(System.nanoTime() - start, Math::max);
					waiting.countDown();
					return run.cancelled();
				});
				admitted.countDown();
			});
			assertTrue(TestDeadlines.await(waiting, 1, TimeUnit.SECONDS));
			long requested = System.nanoTime();
			this.submit("B", LandmassPriority.BLOCKING, run -> {
				long elapsed = System.nanoTime() - requested;
				System.out.println("BLOCKING slot latency (ns) = " + elapsed);
				latency.complete(elapsed);
				assertSame(LandmassScheduler.State.SUSPENDED, background.state());
				assertEquals(1, fixture.collector.collections());
				assertEquals(GraphAdmissionFixture.PROJECTION - (8L << 20), fixture.reservations.reserved());
				fixture.clock.set(AdmissionCollector.FLOOR_NANOS);
			});
			long elapsed = TestDeadlines.get(latency, 2, TimeUnit.SECONDS);
			assertTrue(elapsed < TimeUnit.SECONDS.toNanos(1), () -> "B waited " + elapsed + " ns for the solve slot");
			assertTrue(TestDeadlines.await(admitted, 2, TimeUnit.SECONDS), this.failures::toString);
			assertEquals(2, fixture.collector.collections());
			assertEquals(1, background.runs());
			assertTrue(this.failures.isEmpty(), this.failures::toString);
		}
	}

	@Test
	void aRestoreSeesTheShrinkOnlyAfterAChunkJoins() throws Exception {
		var heap = new PlayHeap(1000L << 20);
		try (var solve = heap.account.open()) {
			assertTrue(heap.step(solve, 700L << 20, () -> false, () -> false, false));
			var shortage = heap.account.refusal(0, 300L << 20, 800L << 20, heap.account.snapshot());
			var polled = new CountDownLatch(2);
			var result = new CompletableFuture<Boolean>();
			var job = this.scheduler.submitResumable(LandmassPriority.PREGENERATION, run -> {
				boolean room = LandmassScheduler.awaitRestoreRoom(heap.account, shortage, 300L << 20, heap.freeBytes::get, () -> {
					if (heap.account.reserved() == 500L << 20) polled.countDown();
					return run.cancelled();
				});
				assertEquals(12, run.checkpoint(false));
				result.complete(room);
			}, result::completeExceptionally);
			await(() -> job.state() == LandmassScheduler.State.SUSPENDED, "restore yielded its slot");
			assertTrue(heap.step(solve, 500L << 20, () -> false, () -> false, false));
			assertTrue(TestDeadlines.await(polled, 2, TimeUnit.SECONDS));
			assertFalse(result.isDone(), "a background restore still waits for close");
			this.scheduler.promote(job, LandmassPriority.BLOCKING);
			assertTrue(TestDeadlines.get(result, 2, TimeUnit.SECONDS));
			assertEquals(1, job.runs());
			assertEquals(500L << 20, solve.bytes());
		}
	}

	@Test
	void twoBlockingRestoresCanWakeTogetherButOnlyOneGetsTheRoom() throws Exception {
		this.scheduler.concurrency(2);
		long max = 1000L << 20, required = 300L << 20;
		var heap = new PlayHeap(max);
		var account = heap.account;
		var awake = new CountDownLatch(2);
		var tried = new CountDownLatch(2);
		var admitted = new AtomicInteger();
		var refused = new AtomicInteger();
		try (var solve = account.open()) {
			assertTrue(heap.step(solve, 700L << 20, () -> false, () -> false, false));
			for (String name : List.of("first", "second")) {
				var shortage = account.refusal(account.stamp(), required, 800L << 20, account.snapshot());
				this.submit(name, LandmassPriority.BLOCKING, run -> {
					assertTrue(LandmassScheduler.awaitRestoreRoom(account, shortage, required, heap.freeBytes::get, run::cancelled));
					awake.countDown();
					gate(run, awake);
					try (var retry = account.open(shortage.seniority())) {
						try {
							retry.admit(required, required, max, account.snapshot());
							admitted.incrementAndGet();
						} catch (HeapReservations.Shortage denied) {
							assertTrue(denied.othersInTheWay());
							refused.incrementAndGet();
						}
						tried.countDown();
						gate(run, tried);
					}
				});
			}
			await(() -> this.scheduler.suspended() == 2, "both restores wait for the solve");
			assertTrue(heap.step(solve, 500L << 20, () -> false, () -> false, false));
			assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
			assertTrue(this.failures.isEmpty(), this.failures::toString);
			assertEquals(1, admitted.get());
			assertEquals(1, refused.get());
			assertEquals(800L << 20, account.peakReserved());
			assertEquals(500L << 20, account.reserved());
		}
		assertEquals(0, account.live());
		assertEquals(0L, account.reserved());
	}

	@Test
	void restoreLogsOnlyAnActualWaitAndNamesEveryOpenBlocker() throws Exception {
		this.scheduler.concurrency(2);
		var heap = new PlayHeap(1000L << 20);
		var account = heap.account;
		var holding = new CompletableFuture<HeapReservations.Reservation>();
		var finish = new CountDownLatch(1);
		var lines = new CopyOnWriteArrayList<String>();
		var keeper = new WaitKeeper(account, lines);
		var mask = CoarseMask.of(new long[] {0L});
		var far = new LandmassSource.Plan("a".repeat(32), 0L, mask, null);
		var near = new LandmassSource.Plan("b".repeat(32), 0L, mask, null);
		this.scheduler.submitResumable(LandmassPriority.PREGENERATION, run -> {
			LandmassLog.begin(far, false, 1, 0, heap.clockNanos::get, keeper);
			try (var solve = account.open()) {
				assertTrue(heap.step(solve, 700L << 20, run::cancelled, () -> false, false));
				holding.complete(solve);
				gate(run, finish);
			} finally {
				LandmassLog.end("READY");
			}
		}, holding::completeExceptionally);
		try {
			var owner = TestDeadlines.get(holding, 2, TimeUnit.SECONDS);
			try (var other = account.open()) {
				assertTrue(heap.step(other, 50L << 20, () -> false, () -> false, false));
				long required = 300L << 20;
				var shortage = account.refusal(0, required, 800L << 20, account.snapshot());
				var done = new CompletableFuture<Boolean>();
				this.scheduler.submitResumable(LandmassPriority.BLOCKING, run -> {
					LandmassLog.begin(near, false, 3, 0, heap.clockNanos::get, keeper);
					try {
						assertTrue(LandmassScheduler.awaitRestoreRoom(account, shortage, required, heap.freeBytes::get, run::cancelled));
						// This time the same two blockers are still open, but there is room on entry.
						done.complete(LandmassScheduler.awaitRestoreRoom(account, shortage, required, heap.freeBytes::get, run::cancelled));
					} finally {
						LandmassLog.end("READY");
					}
				}, done::completeExceptionally);
				await(() -> !lines.isEmpty() || done.isDone(), "restore starts waiting");
				assertEquals(List.of("REALISTIC landmass bbbbbbbb (0.0655 km²) restore waiting for memory attempt=3 for=blocking "
					+ "needMiB=300 blockers=[aaaaaaaa heldMiB=700, rank=2 heldMiB=50]"), lines);
				heap.passSeconds(2);
				assertTrue(heap.step(owner, 450L << 20, () -> false, () -> false, false));
				assertTrue(TestDeadlines.get(done, 2, TimeUnit.SECONDS));
				var waits = lines.stream().filter(line -> line.contains(" restore ")).toList();
				assertEquals(2, waits.size());
				assertEquals("REALISTIC landmass bbbbbbbb (0.0655 km²) restore wait ended attempt=3 elapsedMs=2000 reason=room", waits.getLast());
			}
		} finally {
			finish.countDown();
		}
	}

	private record WaitKeeper(HeapReservations account, List<String> lines) implements LandmassKeeper, LandmassLog.Sink {
		@Override public void computationInfo(String line) {
			assertFalse(Thread.holdsLock(account));
			lines.add(line);
		}
		@Override public Kept recall(LandmassSource.Plan plan) { throw new AssertionError(); }
		@Override public Kept refuse(LandmassSource.Plan plan, int budget, LandmassSource.Refused refusal) { throw new AssertionError(); }
		@Override public Kept keep(LandmassSource.Plan plan, int budget, LandmassSource.Computed computed, int workers) { throw new AssertionError(); }
	}

	@Test
	void restoreRoomKeepsTheOriginalDeadlineAcrossDispatch() {
		long timeout = CanonicalLandmassSource.FLOOD_ROOM_WAIT_NANOS;
		var clock = new AtomicLong();
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), () -> clock.getAndAdd(timeout));
		HeapReservations.Shortage shortage;
		try (var owner = account.open()) {
			owner.admit(848L << 20, 800L << 20, 1000L << 20, account.snapshot());
			shortage = account.refusal(0L, 64L << 20, 840L << 20, account.snapshot());
			assertTrue(shortage.othersInTheWay());
			assertFalse(account.awaitRoom(shortage, () -> false, timeout, wait -> {
				assertFalse(Thread.holdsLock(account), "dispatch must run outside the reservation monitor");
				assertEquals(timeout, clock.get(), "the deadline was set before dispatch");
				return wait.getAsBoolean();
			}));
			assertEquals(2 * timeout, clock.get(), "dispatch consumed the original deadline");
		}
		assertTrue(account.awaitRoom(shortage, () -> false, timeout, wait -> {
			throw new AssertionError("a blocker already gone must not cost the solve slot");
		}));
	}

	@ParameterizedTest
	@CsvSource({"false", "true"})
	void geometryRestoreYieldsTheOnlySlotToItsBlocker(boolean cancel, @TempDir Path directory) throws Exception {
		TestContexts.bootstrapMinecraft();
		CanonicalWorldFixture.Land island = (x, z) -> Math.abs(x) <= 160 && Math.abs(z) <= 160;
		LandmassSource.Plan plan;
		try (var initial = StoredFloodWorld.open(directory, island)) {
			plan = initial.discover(0, 0).plans().getFirst();
			initial.awaitPublications();
			assertEquals(1, initial.source.publications().written());
		}
		var free = new AtomicLong(40L << 20);
		try (var world = StoredFloodWorld.open(directory, island, free::get, new AtomicInteger())) {
			var waiting = new CountDownLatch(1);
			var floor = new CountDownLatch(1);
			var cancelled = new AtomicBoolean();
			var result = new CompletableFuture<LandmassSource.Outcome>();
			try {
				var owner = this.submit("wide", LandmassPriority.PREGENERATION, run -> {
					try (var held = world.reservations.open()) {
						held.admit(648L << 20, 600L << 20, StoredFloodWorld.AMPLE, world.reservations.snapshot());
						held.admit(848L << 20, 800L << 20, StoredFloodWorld.AMPLE, world.reservations.snapshot());
						var coordinator = assertInstanceOf(AdmissionCollector.GraphCoordinator.class, Thread.currentThread());
						coordinator.awaitCollection(() -> {
							waiting.countDown();
							try {
								assertTrue(TestDeadlines.await(floor, 10, TimeUnit.SECONDS));
							} catch (InterruptedException interrupted) {
								Thread.currentThread().interrupt();
								throw new CancellationException();
							}
						});
						free.set(StoredFloodWorld.AMPLE);
					}
				});
				assertTrue(TestDeadlines.await(waiting, 2, TimeUnit.SECONDS), this.failures::toString);
				assertEquals(800L << 20, world.reservations.reserved());
				assertEquals(600L << 20, world.reservations.settled());
				var restore = this.scheduler.submitResumable(LandmassPriority.ARRIVAL, run -> {
					var work = new LandmassSource.Work() {
						@Override public int nodeBudget() {
							assertFalse(world.topology().ownerships().isEmpty(), "the retry restored the stored geometry");
							assertEquals(0, world.reservations.live());
							assertEquals(12, run.checkpoint(false), "the restore reclaimed the solve slot");
							return FluvialQuality.DRAFT.nodeBudget();
						}
						@Override public int workers() { return run.workers(); }
						@Override public int checkpoint(boolean await) { return run.checkpoint(await); }
						@Override public boolean cancelled() { return cancelled.get() || run.cancelled(); }
						@Override public void progress(String stage, double fraction) {}
					};
					result.complete(world.source.compute(plan, work));
				}, result::completeExceptionally);
				TestDeadlines.await(() -> restore.state() == LandmassScheduler.State.SUSPENDED || result.isDone(),
					2, TimeUnit.SECONDS, "a restore waiting for the wide reservation must give up the sole slot");
				assertSame(LandmassScheduler.State.SUSPENDED, restore.state());
				assertEquals(0, this.scheduler.running());
				assertEquals(1, world.reservations.live(), "the failed restore released its workspace");
				if (cancel) {
					this.scheduler.limits(true, 4, 8);
					cancelled.set(true);
					assertThrows(CancellationException.class, () -> TestDeadlines.get(result, 2, TimeUnit.SECONDS));
					assertEquals(1, world.reservations.live(), "cancellation unwinds without the blocker or a slot");
					this.scheduler.limits(false, 4, 8);
				}
				floor.countDown();
				if (!cancel) assertTrue(TestDeadlines.get(result, 20, TimeUnit.SECONDS) != null);
				assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
				assertEquals(0, world.reservations.live());
				assertEquals(1, owner.runs());
				assertEquals(1, restore.runs());
				assertTrue(this.failures.isEmpty(), this.failures::toString);
			} finally {
				cancelled.set(true);
				floor.countDown();
				this.scheduler.close();
			}
		}
	}

	/** A landmass ahead of the player holds half of the room and has been paused for a nearer one, which wants more than the other half. */
	@ParameterizedTest
	@CsvSource({"false", "true"})
	void aPausedLandmassInTheWayGetsTheOnlySlotBack(boolean graph) throws Exception {
		var heap = new PlayHeap(1000L << 20);
		heap.waitForReal();
		var events = new CopyOnWriteArrayList<String>();
		var held = new CountDownLatch(1);
		var asks = new AtomicBoolean();
		var ended = new CountDownLatch(2);
		var far = this.submit("far", LandmassPriority.PREGENERATION, run -> {
			try (var solve = heap.account.open()) {
				assertTrue(heap.step(solve, 400L << 20, run::cancelled, () -> run.checkpoint(false) == 0, false));
				held.countDown();
				while (!asks.get()) {
					run.checkpoint(true);
					Thread.sleep(1L);
				}
				run.checkpoint(true);
				events.add("far ends");
			}
			ended.countDown();
		});
		assertTrue(TestDeadlines.await(held, 10, TimeUnit.SECONDS), this.failures::toString);
		var near = this.submit("near", LandmassPriority.START_AHEAD, run -> {
			try (var solve = heap.account.open()) {
				assertTrue(heap.step(solve, 300L << 20, run::cancelled, () -> run.checkpoint(false) == 0, false));
				asks.set(true);
				boolean admitted = heap.step(solve, 500L << 20, run::cancelled, () -> run.checkpoint(false) == 0, graph);
				events.add(admitted ? "near has its memory" : "near is refused");
				if (!graph) assertEquals(0L, heap.clockNanos.get(), "it has not waited in the slot that the other needs");
			}
			ended.countDown();
		});
		assertTrue(TestDeadlines.await(ended, 30, TimeUnit.SECONDS), this.failures::toString);
		assertEquals(graph ? List.of("far ends", "near has its memory") : List.of("near is refused", "far ends"), events);
		assertEquals(Map.of(), this.failures);
		assertEquals(List.of(1, 1), List.of(far.runs(), near.runs()));
		assertEquals(0L, heap.account.reserved());
	}

	@Test
	void idleGraphCollectsUnderItsOwnPressureWithAnotherIslandQueued() throws Exception {
		TestContexts.bootstrapMinecraft();
		try (var fixture = new GraphAdmissionFixture()) {
			this.scheduler.idleAdmission(() -> fixture.reservations.underPressure() ? 0 : 1, fixture.reservations::underPressure);
			var waiting = new CountDownLatch(1);
			var admitted = new CountDownLatch(1);
			long floor = AdmissionCollector.FLOOR_NANOS;
			var idle = this.submit("idle", LandmassPriority.IDLE, run -> {
				fixture.admitWideUnderPressure(() -> {
					waiting.countDown();
					return run.cancelled();
				});
				assertEquals(1, run.checkpoint(true), "ordinary idle admission resumes after collection");
				admitted.countDown();
			});

			assertTrue(TestDeadlines.await(waiting, 1, TimeUnit.SECONDS));
			assertEquals(GraphAdmissionFixture.PROJECTION - (8L << 20), fixture.reservations.reserved());
			assertTrue(fixture.reservations.underPressure());
			this.scheduler.refreshIdle();
			assertEquals(0, idle.workers());
			// PREGENERATION can request the slot without evicting the idle reservation.
			this.submit("other island", LandmassPriority.PREGENERATION, run -> {
				assertSame(LandmassScheduler.State.SUSPENDED, idle.state());
				assertTrue(fixture.reservations.underPressure());
				fixture.clock.set(floor);
			});
			assertTrue(TestDeadlines.await(admitted, 1, TimeUnit.SECONDS), "idle graph parked before collection and readmission");
			assertEquals(floor, fixture.clock.get());
			assertEquals(2, fixture.collector.collections());
			assertEquals(GraphAdmissionFixture.PROJECTION + (32L << 20), fixture.reservations.reserved());
			assertFalse(fixture.reservations.underPressure());
			assertEquals(1, idle.runs());
		}
	}

	@Test
	void evictionCancelsWideGraphWaitBeforeTheFloor() throws Exception {
		TestContexts.bootstrapMinecraft();
		try (var fixture = new GraphAdmissionFixture()) {
			this.scheduler.idleAdmission(() -> fixture.reservations.underPressure() ? 0 : 1, fixture.reservations::underPressure);
			var waiting = new CountDownLatch(1);
			var stopped = new CompletableFuture<Throwable>();
			var idle = this.scheduler.submitResumable(LandmassPriority.IDLE, run -> {
				fixture.admitWideUnderPressure(() -> {
					waiting.countDown();
					return run.cancelled();
				});
			}, stopped::complete);
			assertTrue(TestDeadlines.await(waiting, 1, TimeUnit.SECONDS));
			this.scheduler.foregroundLocation(true);
			try {
				assertInstanceOf(LandmassScheduler.SpeculationEvicted.class, TestDeadlines.get(stopped, 1, TimeUnit.SECONDS));
				assertTrue(idle.cancelled());
				assertEquals(0L, fixture.clock.get());
				assertEquals(1, fixture.collector.collections());
			} finally {
				this.scheduler.foregroundLocation(false);
			}
		}
	}

	@Test
	void aHigherPriorityCannotUseTheSlotBeforeDrainAcknowledgement() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), drained = new CountDownLatch(1), urgentEntered = new CountDownLatch(1), urgentFinish = new CountDownLatch(1);
		List<String> order = new CopyOnWriteArrayList<>();
		LandmassScheduler.Job low = this.submit("low", LandmassPriority.PREGENERATION, run -> {
			Thread original = Thread.currentThread();
			int[] values = { 19 };
			order.add("low start");
			entered.countDown();
			gate(run, drained);
			run.checkpoint(true);
			assertSame(original, Thread.currentThread());
			assertEquals(19, values[0]);
			order.add("low resume");
		});
		assertTrue(TestDeadlines.await(entered, 20, TimeUnit.SECONDS));
		this.submit("urgent", LandmassPriority.BLOCKING, run -> {
			order.add("urgent");
			urgentEntered.countDown();
			gate(run, urgentFinish);
		});
		assertSame(LandmassScheduler.State.SUSPENDING, low.state());
		assertEquals(0, low.checkpoint(false));
		assertEquals(1L, urgentEntered.getCount(), "pre-emption released an undrained slot");
		assertEquals(1, this.scheduler.running());
		assertEquals(List.of("low start"), order);
		drained.countDown();
		assertTrue(TestDeadlines.await(urgentEntered, 20, TimeUnit.SECONDS));
		assertSame(LandmassScheduler.State.SUSPENDED, low.state());
		assertEquals(1, this.scheduler.running());
		assertEquals(1, this.scheduler.suspended());
		assertFalse(low.cancelled());
		urgentFinish.countDown();
		assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
		assertEquals(List.of("low start", "urgent", "low resume"), order);
		assertEquals(1, low.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void concurrentPreemptionsReserveEachDrainingSlotOnlyOnce() throws Exception {
		this.scheduler.concurrency(2);
		CountDownLatch entered = new CountDownLatch(2), drainLow = new CountDownLatch(1), drainMiddle = new CountDownLatch(1);
		CountDownLatch blockingEntered = new CountDownLatch(1), arrivalEntered = new CountDownLatch(1), urgentFinish = new CountDownLatch(1);
		AtomicInteger active = new AtomicInteger(), mostActive = new AtomicInteger();
		LandmassScheduler.Job low = this.submit("low", LandmassPriority.PREGENERATION,
			run -> countedBody(run, entered, drainLow, active, mostActive));
		LandmassScheduler.Job middle = this.submit("middle", LandmassPriority.FAR_VIEW,
			run -> countedBody(run, entered, drainMiddle, active, mostActive));
		assertTrue(TestDeadlines.await(entered, 20, TimeUnit.SECONDS));
		this.submit("arrival", LandmassPriority.ARRIVAL, run -> {
			mostActive.accumulateAndGet(active.incrementAndGet(), Math::max);
			try {
				arrivalEntered.countDown();
				gate(run, urgentFinish);
			} finally {
				active.decrementAndGet();
			}
		});
		assertSame(LandmassScheduler.State.SUSPENDING, low.state());
		assertSame(LandmassScheduler.State.RUNNING, middle.state());
		this.submit("blocking", LandmassPriority.BLOCKING, run -> {
			mostActive.accumulateAndGet(active.incrementAndGet(), Math::max);
			try {
				blockingEntered.countDown();
				gate(run, urgentFinish);
			} finally {
				active.decrementAndGet();
			}
		});
		assertSame(LandmassScheduler.State.SUSPENDING, middle.state());
		assertEquals(2, this.scheduler.running());
		drainLow.countDown();
		assertTrue(TestDeadlines.await(blockingEntered, 20, TimeUnit.SECONDS));
		assertEquals(1L, arrivalEntered.getCount(), "one drained slot admitted two jobs");
		assertSame(LandmassScheduler.State.SUSPENDING, middle.state());
		assertEquals(2, this.scheduler.running());
		drainMiddle.countDown();
		assertTrue(TestDeadlines.await(arrivalEntered, 20, TimeUnit.SECONDS));
		assertEquals(2, this.scheduler.suspended());
		assertEquals(2, this.scheduler.running());
		urgentFinish.countDown();
		assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
		assertEquals(2, mostActive.get());
		assertEquals(0, active.get());
		assertEquals(1, low.runs());
		assertEquals(1, middle.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	private static void countedBody(LandmassScheduler.Run run, CountDownLatch entered, CountDownLatch drained, AtomicInteger active,
		AtomicInteger mostActive) throws InterruptedException {
		mostActive.accumulateAndGet(active.incrementAndGet(), Math::max);
		try {
			entered.countDown();
			gate(run, drained);
		} finally {
			active.decrementAndGet();
		}
		run.checkpoint(true);
		mostActive.accumulateAndGet(active.incrementAndGet(), Math::max);
		active.decrementAndGet();
	}

	@Test
	void everyStrictlyHigherPriorityPreemptsButEqualPriorityDoesNot() throws Exception {
		this.scheduler.idleAdmission(() -> 1, () -> false);
		LandmassPriority[] priorities = LandmassPriority.values();
		for (int i = 1; i < priorities.length; i++) {
			CountDownLatch entered = new CountDownLatch(1), drained = new CountDownLatch(1);
			List<String> order = new CopyOnWriteArrayList<>();
			LandmassScheduler.Job first = this.submit("first " + i, priorities[i], run -> {
				order.add("first start");
				entered.countDown();
				gate(run, drained);
				run.checkpoint(true);
				order.add("first resume");
			});
			assertTrue(TestDeadlines.await(entered, 20, TimeUnit.SECONDS));
			this.submit("equal " + i, priorities[i], run -> order.add("equal"));
			assertSame(LandmassScheduler.State.RUNNING, first.state(), "an equal priority pre-empted " + priorities[i]);
			assertTrue(first.checkpoint(false) > 0);
			this.submit("higher " + i, priorities[i - 1], run -> order.add("higher"));
			assertSame(LandmassScheduler.State.SUSPENDING, first.state(), "a higher priority did not pre-empt " + priorities[i]);
			drained.countDown();
			await(() -> order.size() == 4, "all priorities finish");
			assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
			assertEquals(List.of("first start", "higher", "first resume", "equal"), order);
			assertEquals(1, first.runs());
		}
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void blockingIsNeverPausedAndArrivalOptInIsNotPauseImmune() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), finish = new CountDownLatch(1);
		LandmassScheduler.Job blocking = this.submit("blocking", LandmassPriority.BLOCKING, run -> {
			entered.countDown();
			while (!finish.await(2L, TimeUnit.MILLISECONDS)) {
				assertEquals(12, run.checkpoint(true));
			}
		});
		assertTrue(TestDeadlines.await(entered, 20, TimeUnit.SECONDS));
		this.scheduler.limits(true, 2, 6);
		LandmassScheduler.Job arrival = this.submit("arrival", LandmassPriority.ARRIVAL, run -> assertEquals(12, run.checkpoint(true)));
		assertSame(LandmassScheduler.State.RUNNING, blocking.state());
		assertEquals(12, blocking.checkpoint(false));
		assertFalse(blocking.cancelled());
		finish.countDown();
		assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
		assertSame(LandmassScheduler.State.QUEUED, arrival.state());
		assertEquals(0, arrival.runs());
		this.scheduler.promote(arrival, LandmassPriority.BLOCKING);
		await(() -> arrival.state() == LandmassScheduler.State.DONE, "a promoted blocking job runs during the pause");
		assertEquals(1, arrival.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void promotionWithdrawsAnUnacknowledgedSuspension() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), drained = new CountDownLatch(1);
		List<String> order = new CopyOnWriteArrayList<>();
		LandmassScheduler.Job first = this.submit("first", LandmassPriority.PREGENERATION, run -> {
			entered.countDown();
			gate(run, drained);
			assertEquals(12, run.checkpoint(true));
			order.add("first");
		});
		assertTrue(TestDeadlines.await(entered, 20, TimeUnit.SECONDS));
		this.submit("arrival", LandmassPriority.ARRIVAL, run -> order.add("arrival"));
		assertSame(LandmassScheduler.State.SUSPENDING, first.state());
		this.scheduler.promote(first, LandmassPriority.BLOCKING);
		assertSame(LandmassScheduler.State.RUNNING, first.state());
		assertEquals(12, first.checkpoint(false));
		drained.countDown();
		await(() -> order.size() == 2, "both jobs finish");
		assertEquals(List.of("first", "arrival"), order);
		assertEquals(1, first.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void promotingAParkedBodyToBlockingResumesItDuringPause() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), drained = new CountDownLatch(1);
		AtomicReference<Thread> original = new AtomicReference<>();
		LandmassScheduler.Job job = this.submit("promoted", LandmassPriority.ARRIVAL, run -> {
			original.set(Thread.currentThread());
			entered.countDown();
			gate(run, drained);
			assertEquals(12, run.checkpoint(true));
			assertSame(original.get(), Thread.currentThread());
		});
		assertTrue(TestDeadlines.await(entered, 20, TimeUnit.SECONDS));
		this.scheduler.limits(true, 2, 6);
		assertSame(LandmassScheduler.State.SUSPENDING, job.state());
		drained.countDown();
		await(() -> job.state() == LandmassScheduler.State.SUSPENDED, "arrival suspends in cooperative mode");
		this.scheduler.promote(job, LandmassPriority.BLOCKING);
		assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
		assertSame(LandmassScheduler.State.DONE, job.state());
		assertEquals(1, job.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void resumptionsAndNewJobsSharePriorityThenSubmissionOrder() throws Exception {
		this.scheduler.concurrency(2);
		CountDownLatch entered = new CountDownLatch(2), drained = new CountDownLatch(1);
		List<String> order = new CopyOnWriteArrayList<>();
		LandmassScheduler.Job earlierLow = this.submit("earlier low", LandmassPriority.PREGENERATION, run -> {
			entered.countDown();
			gate(run, drained);
			run.checkpoint(true);
			order.add("earlier low");
		});
		LandmassScheduler.Job earlierHigh = this.submit("earlier high", LandmassPriority.FAR_VIEW, run -> {
			entered.countDown();
			gate(run, drained);
			run.checkpoint(true);
			order.add("earlier high");
		});
		assertTrue(TestDeadlines.await(entered, 20, TimeUnit.SECONDS));
		this.scheduler.limits(true, 4, 8);
		drained.countDown();
		await(() -> this.scheduler.suspended() == 2, "both existing bodies park");
		this.scheduler.concurrency(1);
		this.submit("later low", LandmassPriority.PREGENERATION, run -> order.add("later low"));
		this.submit("later high", LandmassPriority.FAR_VIEW, run -> order.add("later high"));
		this.submit("most urgent", LandmassPriority.START_AHEAD, run -> order.add("most urgent"));
		assertEquals(5, this.scheduler.queued());
		this.scheduler.limits(false, 4, 8);
		await(() -> order.size() == 5, "every queued or suspended job finishes");
		assertEquals(List.of("most urgent", "earlier high", "later high", "earlier low", "later low"), order);
		assertEquals(1, earlierLow.runs());
		assertEquals(1, earlierHigh.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void aWorkerMayPollButCannotAcknowledgeTheCoordinatorsDrain() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), finish = new CountDownLatch(1);
		LandmassScheduler.Job job = this.submit("coordinator", LandmassPriority.PREGENERATION, run -> {
			entered.countDown();
			gate(run, finish);
		});
		assertTrue(TestDeadlines.await(entered, 20, TimeUnit.SECONDS));
		this.scheduler.limits(true, 4, 8);
		assertEquals(0, job.checkpoint(false));
		assertThrows(IllegalStateException.class, () -> job.checkpoint(true));
		assertEquals(1, this.scheduler.running());
		assertEquals(0, this.scheduler.suspended());
		finish.countDown();
		assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
		assertEquals(1, job.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void closeWakesAllStartedBodiesAndQuietWaitsForTheirCleanup() throws Exception {
		this.scheduler.concurrency(2);
		CountDownLatch entered = new CountDownLatch(2), drained = new CountDownLatch(1), cleaning = new CountDownLatch(2), cleanup = new CountDownLatch(1);
		LandmassScheduler.Job parked = this.submit("parked", LandmassPriority.PREGENERATION, run -> {
			entered.countDown();
			try {
				gate(run, drained);
				run.checkpoint(true);
			} finally {
				cleaning.countDown();
				assertTrue(TestDeadlines.await(cleanup, 20, TimeUnit.SECONDS));
			}
		});
		LandmassScheduler.Job running = this.submit("running", LandmassPriority.BLOCKING, run -> {
			entered.countDown();
			try {
				gate(run, new CountDownLatch(1));
			} finally {
				cleaning.countDown();
				assertTrue(TestDeadlines.await(cleanup, 20, TimeUnit.SECONDS));
			}
		});
		try {
			assertTrue(TestDeadlines.await(entered, 20, TimeUnit.SECONDS));
			this.scheduler.limits(true, 4, 8);
			drained.countDown();
			await(() -> parked.state() == LandmassScheduler.State.SUSPENDED, "the first body parks");
			LandmassScheduler.Job queued = this.submit("queued", LandmassPriority.ARRIVAL, run -> { });
			this.scheduler.close();
			assertTrue(TestDeadlines.await(cleaning, 20, TimeUnit.SECONDS), "close did not wake the parked coordinator");
			assertTrue(parked.cancelled());
			assertTrue(running.cancelled());
			assertThrows(CancellationException.class, () -> parked.checkpoint(false));
			assertFalse(this.scheduler.awaitQuiet(20L), "quiet ignored cleanup of a started body");
			assertSame(LandmassScheduler.State.DONE, queued.state());
			assertEquals(0, queued.runs());
			LandmassScheduler.Job late = this.submit("late", LandmassPriority.BLOCKING, run -> { });
			assertEquals(0, late.runs());
		} finally {
			cleanup.countDown();
		}
		assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
		await(() -> this.failures.size() == 4, "each closed job is failed");
		this.failures.values().forEach(failure -> assertInstanceOf(LandmassUnavailableException.class, failure));
		assertEquals(0, this.scheduler.running());
		assertEquals(0, this.scheduler.suspended());
		assertEquals(1, parked.runs());
		assertEquals(1, running.runs());
	}

	@Test
	void unsolicitedCancellationFailsTheResumableBodyOnce() throws Exception {
		AtomicInteger told = new AtomicInteger();
		LandmassScheduler.Job job = this.scheduler.submitResumable(LandmassPriority.PREGENERATION, run -> {
			throw new CancellationException("unsolicited");
		}, failure -> {
			this.failures.put("cancelled", failure);
			told.incrementAndGet();
		});
		await(() -> told.get() == 1, "the cancellation is reported");
		assertInstanceOf(CancellationException.class, this.failures.get("cancelled"));
		assertSame(LandmassScheduler.State.DONE, job.state());
		assertEquals(1, job.runs());
		assertEquals(0, this.scheduler.queued());
	}

	@Test
	void javaThreadPriorityIsExplicitOrFourAndNotTheLandmassPriority() throws Exception {
		AtomicInteger explicit = new AtomicInteger(), standard = new AtomicInteger();
		LandmassScheduler.Job lowThreadPriority = this.scheduler.submitResumable(LandmassPriority.BLOCKING, 2, run -> {
			assertEquals(2, run.threadPriority());
			assertEquals(12, run.checkpoint(true));
			explicit.set(Thread.currentThread().getPriority());
		}, failure -> this.failures.put("explicit", failure));
		LandmassScheduler.Job defaultThreadPriority = this.submit("default", LandmassPriority.PREGENERATION, run -> {
			assertEquals(4, run.threadPriority());
			standard.set(Thread.currentThread().getPriority());
		});
		await(() -> defaultThreadPriority.state() == LandmassScheduler.State.DONE, "both priority checks finish");
		assertEquals(2, explicit.get());
		assertEquals(4, standard.get());
		assertSame(LandmassPriority.BLOCKING, lowThreadPriority.priority());
		assertThrows(IllegalArgumentException.class,
			() -> this.scheduler.submitResumable(LandmassPriority.BLOCKING, 0, run -> { }, failure -> { }));
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}
}
