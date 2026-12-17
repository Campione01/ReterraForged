package raccoonman.reterraforged.world.worldgen.hydrology.scheduler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;

@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class SharedRowBatchesTest {
	private static final ThreadFactory UNEXPECTED_PRIVATE_WORKER = task -> {
		throw new AssertionError("The shared factory requested a private worker");
	};

	@Test
	void sharedAndCallerOwnedWorkersProduceTheSamePlanformSolve() {
		var ordinaryWorkers = new AtomicInteger();
		ThreadFactory ordinaryFactory = task -> Thread.ofPlatform().daemon().name("5c5d-test-worker").unstarted(() -> {
			if (!HydrologyWorkers.isWorker()) ordinaryWorkers.incrementAndGet();
			task.run();
		});
		var ordinaryControl = new SolveProbe();
		var ordinary = HydrologySolver.solveDetailed(island(ordinaryControl, ordinaryFactory), false);
		assertFalse(ordinary.result.empty);
		assertTrue(ordinary.network.params.planform.active());
		assertTrue(ordinary.network.streams.size() > 1, "The fixture must produce multiple planform tasks");
		assertTrue(ordinaryWorkers.get() > 0, "The caller's factory must start real workers");
		assertEquals(0, ordinaryControl.networkLeafProbes.get());

		var sharedControl = new SolveProbe();
		var sharedFactory = SharedRowBatches.factory(sharedControl, UNEXPECTED_PRIVATE_WORKER);
		var shared = HydrologySolver.solveDetailed(island(sharedControl, sharedFactory), false);
		assertFalse(shared.result.empty);
		assertEquals(ordinary.result.contentHash, shared.result.contentHash);
		assertTrue(sharedControl.networkLeafProbes.get() > 0, "Planform ranks must reach shared workers with inherited control");
	}

	@Test
	void twoArgumentBatchesDrainBeforeParkingAndHonorPauseOnTheNextBatch() throws Exception {
		var control = new BatchPause();
		var started = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var batchFinished = new CountDownLatch(1);
		var nextBatch = new CountDownLatch(1);
		var visits = new AtomicIntegerArray(5);
		var computation = new FutureTask<Void>(() -> {
			try (var rows = new RowParallel(2, SharedRowBatches.factory(control, UNEXPECTED_PRIVATE_WORKER))) {
				rows.forTasks(4, index -> {
					control.active.incrementAndGet();
					try {
						assertTrue(HydrologyWorkers.isWorker());
						assertEquals(1, visits.incrementAndGet(index));
						if (index == 0) {
							started.countDown();
							await(release);
						}
					} finally {
						control.active.decrementAndGet();
					}
				});
				batchFinished.countDown();
				await(nextBatch);
				rows.forTasks(1, index -> assertEquals(1, visits.incrementAndGet(4)));
			}
			return null;
		});
		Thread coordinator = Thread.ofPlatform().daemon().name("5c5d-test-coordinator").unstarted(computation);
		control.coordinator = coordinator;
		coordinator.start();
		try {
			control.awaitPark();
			assertEquals(0, visits.get(0));
			control.resume();
			await(started);

			control.pause();
			await(control.withdrawalObserved);
			TestDeadlines.await(() -> coordinator.getState() == Thread.State.TIMED_WAITING
				|| control.parked.getCount() == 0 || computation.isDone(),
				10, TimeUnit.SECONDS, "the coordinator waits for active work to drain");
			if (computation.isDone()) TestDeadlines.get(computation, 10, TimeUnit.SECONDS);
			assertEquals(1L, control.parked.getCount(), "The coordinator acknowledged pause with a running task");
			release.countDown();
			control.awaitPark();
			assertEquals(1, visits.get(0));
			for (int index = 1; index < visits.length(); index++) assertEquals(0, visits.get(index));

			control.resume();
			await(batchFinished);
			control.pause();
			nextBatch.countDown();
			control.awaitPark();
			assertEquals(0, visits.get(4));
			control.resume();

			TestDeadlines.get(computation, 10, TimeUnit.SECONDS);
			for (int index = 0; index < visits.length(); index++) assertEquals(1, visits.get(index));
		} finally {
			release.countDown();
			nextBatch.countDown();
			control.resume();
			if (!computation.isDone()) coordinator.interrupt();
			TestDeadlines.join(coordinator, 10, TimeUnit.SECONDS);
			assertFalse(coordinator.isAlive(), "The batch coordinator survived cleanup");
		}
	}

	private static HydrologyInput island(LiveSolveControl control, ThreadFactory factory) {
		int width = 45, height = 41, size = width * height;
		float[] elevation = new float[size], rock = new float[size], rain = new float[size];
		byte[] kind = new byte[size], owned = new byte[size];
		Arrays.fill(elevation, 55f);
		Arrays.fill(rock, 1f);
		Arrays.fill(rain, 1f);
		Arrays.fill(owned, (byte) 1);
		for (int z = 4; z < height - 4; z++) {
			for (int x = 4; x < width - 4; x++) {
				int index = z * width + x;
				kind[index] = HydrologyInput.LAND;
				elevation[index] = (float) (65.0 + (height - 5 - z) * 0.65 + Math.sin(x * 0.7 + z * 0.2) * 0.25);
			}
		}
		var erosion = ErosionParameters.builder().set("threads", "2").set("steps", "6")
			.set("channelHeadArea", "512").set("areaFloodplain", "2048").build();
		var network = new ChannelNetwork.Parameters().set("areaChannel", "512")
			.set("planform.migration", "1").set("planform.iterations", "16");
		return new HydrologyInput(0, 0, 8, width, height, 63, elevation, kind, owned, rock, rain,
			erosion, network, new ReadParameters(), control, factory);
	}

	private static void await(CountDownLatch latch) {
		try {
			assertTrue(TestDeadlines.await(latch, 10, TimeUnit.SECONDS), "Timed out at the test boundary");
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new CancellationException("Test boundary interrupted");
		}
	}

	private static final class SolveProbe implements LiveSolveControl {
		private final Thread coordinator = Thread.currentThread();
		private final AtomicInteger networkLeafProbes = new AtomicInteger();
		private volatile boolean inNetwork;

		@Override
		public int checkpoint(boolean await) {
			if (await) assertSame(this.coordinator, Thread.currentThread());
			if (this.inNetwork && HydrologyWorkers.isWorker()) this.networkLeafProbes.incrementAndGet();
			return 2;
		}

		@Override
		public void progress(String stage, double fraction) {
			assertSame(this.coordinator, Thread.currentThread());
			this.inNetwork = stage.equals("network") && fraction == 0.0;
		}

		@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
		@Override public boolean cancelled() { return false; }
	}

	private static final class BatchPause implements LiveSolveControl {
		private final AtomicInteger active = new AtomicInteger();
		private volatile CountDownLatch parked = new CountDownLatch(1);
		private final CountDownLatch withdrawalObserved = new CountDownLatch(1);
		private Thread coordinator;
		private volatile boolean paused = true;

		@Override
		public int checkpoint(boolean await) {
			if (!await) {
				boolean withdrawn = this.paused;
				if (withdrawn && Thread.currentThread() == this.coordinator && this.active.get() > 0) {
					this.withdrawalObserved.countDown();
				}
				return withdrawn ? 0 : 1;
			}
			assertSame(this.coordinator, Thread.currentThread(), "Only the coordinator may park");
			assertEquals(0, this.active.get(), "The coordinator parked with active bodies");
			synchronized (this) {
				if (this.paused) this.parked.countDown();
				while (this.paused) {
					try {
						this.wait();
					} catch (InterruptedException interrupted) {
						Thread.currentThread().interrupt();
						throw new CancellationException("Paused batch interrupted");
					}
				}
			}
			return 1;
		}

		void awaitPark() throws InterruptedException {
			assertTrue(TestDeadlines.await(this.parked, 10, TimeUnit.SECONDS), "The coordinator did not acknowledge the pause");
		}

		synchronized void pause() {
			this.parked = new CountDownLatch(1);
			this.paused = true;
		}

		synchronized void resume() {
			this.paused = false;
			this.notifyAll();
		}

		@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
		@Override public boolean cancelled() { return false; }
		@Override public void progress(String stage, double fraction) { }
	}
}
