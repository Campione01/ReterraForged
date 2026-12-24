package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions.FloodStage;

/**
 * Closing the source while a first touch floods a region outside every lock, with a store attached and the sampling workers
 * busy: close waits for the flood to stop, then stops the workers and waits for them, and only then releases the probe; the next
 * session floods the region once and answers as a session that was never closed.
 * <p>
 * Nothing here depends on timing. The flood is held at its first claimed tile by the flood stage hook, the workers inside their
 * first sample by a latch, and the test moves on when the closing thread is seen waiting where it should.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 180 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalSourceCloseDuringFloodTest {
	private static final String FLOODING = "first-touch-flood";
	private static final AtomicInteger SAMPLERS_INSIDE = new AtomicInteger();
	private static final AtomicBoolean SAMPLERS_INTERRUPTED = new AtomicBoolean();
	private static volatile boolean holdSamplers;
	private static volatile CountDownLatch samplerInside = new CountDownLatch(0), samplersMayEnd = new CountDownLatch(0);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	static boolean land(int x, int z) {
		if (holdSamplers && StoredFloodWorld.onSampler()) {
			SAMPLERS_INSIDE.incrementAndGet();
			try {
				samplerInside.countDown();
				try {
					samplersMayEnd.await();
				} catch (InterruptedException stopped) {
					// Close interrupted this worker inside a sample; the sample goes on until the test lets it end.
					SAMPLERS_INTERRUPTED.set(true);
					awaitUninterruptibly(samplersMayEnd);
					Thread.currentThread().interrupt();
				}
			} finally {
				SAMPLERS_INSIDE.decrementAndGet();
			}
		}
		return Math.abs(x) <= 1600 && Math.abs(z) <= 1600;
	}

	private static void awaitUninterruptibly(CountDownLatch latch) {
		for (;;) {
			try {
				latch.await();
				return;
			} catch (InterruptedException again) {
				// Keep waiting; the caller restores the interrupt.
			}
		}
	}

	@Test
	void closeDuringAFloodWaitsForItAndForTheWorkersAndTheNextSessionFloodsOnce(@TempDir Path directory) throws Exception {
		String expected;
		try (var reference = StoredFloodWorld.open(directory.resolve("reference"), CanonicalSourceCloseDuringFloodTest::land)) {
			expected = StoredFloodWorld.describe(reference.discover(5, 7));
			assertEquals(1, reference.source.geodesicBuilds());
		}

		holdSamplers = true;
		samplerInside = new CountDownLatch(1);
		samplersMayEnd = new CountDownLatch(1);
		var floodHolding = new CountDownLatch(1);
		var floodMayGo = new CountDownLatch(1);
		var opened = new AtomicReference<CanonicalLandmassSource>();
		var samplersInsideAtProbeClose = new AtomicInteger(-1);
		var lookupsAtProbeClose = new AtomicInteger(-1);
		var probeCloses = new AtomicInteger();
		// What is still running at the moment the probe context is released.
		var closed = StoredFloodWorld.open(directory.resolve("closed"), CanonicalSourceCloseDuringFloodTest::land, () -> StoredFloodWorld.AMPLE, probeCloses, null, () -> {
			samplersInsideAtProbeClose.set(SAMPLERS_INSIDE.get());
			lookupsAtProbeClose.set(opened.get().activeLookups());
		});
		opened.set(closed.source);
		closed.topology().probeFloods(stage -> {
			if (stage == FloodStage.CLAIMED_FIRST && Thread.currentThread().getName().equals(FLOODING)) {
				floodHolding.countDown();
				awaitUninterruptibly(floodMayGo);
			}
		});
		ExecutorService flood = Executors.newSingleThreadExecutor(task -> new Thread(task, FLOODING));
		List<Thread> samplers = List.of();
		try {
			var touch = flood.submit(() -> closed.source.discoverCell(5, 7, LocalSeaRules.PROVISIONAL.trigger()));
			assertTrue(TestDeadlines.await(floodHolding, 60, TimeUnit.SECONDS), "the first touch is flooding and holds a tile");
			assertTrue(TestDeadlines.await(samplerInside, 60, TimeUnit.SECONDS), "a sampling worker is inside a sample");
			samplers = StoredFloodWorld.samplers();
			assertFalse(samplers.isEmpty());
			for (Thread sampler : samplers) {
				assertEquals(Thread.NORM_PRIORITY, sampler.getPriority(), "a sampling worker below the priority of the threads that wait for the flood starves when they are busy");
				assertTrue(sampler.isDaemon());
			}
			var closer = new Thread(closed.source::close, "closer");
			closer.start();
			// Close waits for the lookup in flight (were it wrong, it would go on to the workers, and then release the probe).
			assertEquals("lookups", awaitCloser(closer, probeCloses, false), "close did not wait for the lookup that is flooding");
			floodMayGo.countDown();
			var failure = assertThrows(ExecutionException.class, () -> TestDeadlines.get(touch, 60, TimeUnit.SECONDS));
			assertTrue(failure.getCause() instanceof CancellationException || failure.getCause() instanceof LandmassUnavailableException, "the flood stopped: " + failure.getCause());
			// Close now stops the workers and waits for them; their samples end only when the test says so.
			assertEquals("workers", awaitCloser(closer, probeCloses, true), "close did not wait for the sampling workers");
			samplersMayEnd.countDown();
			TestDeadlines.join(closer, 60, TimeUnit.SECONDS);
			assertEquals(1, probeCloses.get(), "close released the probe");
			assertEquals(0, lookupsAtProbeClose.get(), "the probe was released while a lookup was still inside");
			assertEquals(0, samplersInsideAtProbeClose.get(), "the probe was released while a sampling worker was still inside a sample");
			assertTrue(SAMPLERS_INTERRUPTED.get(), "close stopped the sampling workers");
			assertEquals(0, closed.source.activeLookups());
			for (Thread sampler : samplers) {
				assertTrue(sampler.isAlive(), "closing the source stopped a shared CPU worker");
				assertTrue(sampler.getName().startsWith("RTF-Hydrology-Leaf-"), "a shared worker still owns source work");
			}
		} finally {
			holdSamplers = false;
			floodMayGo.countDown();
			samplersMayEnd.countDown();
			flood.shutdownNow();
			closed.close();
		}

		try (var next = StoredFloodWorld.open(directory.resolve("closed"), CanonicalSourceCloseDuringFloodTest::land)) {
			assertEquals(expected, StoredFloodWorld.describe(next.discover(5, 7)));
			assertEquals(1, next.source.geodesicBuilds(), "the next session floods the region once");
		}
	}

	@Test
	void interruptedCloseStillWaitsForAnActiveLookup(@TempDir Path directory) throws Exception {
		var floodHolding = new CountDownLatch(1);
		var floodMayGo = new CountDownLatch(1);
		var opened = new AtomicReference<CanonicalLandmassSource>();
		var lookupsAtProbeClose = new AtomicInteger(-1);
		var probeCloses = new AtomicInteger();
		var preservedInterrupt = new AtomicBoolean();
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceCloseDuringFloodTest::land,
			() -> StoredFloodWorld.AMPLE, probeCloses, null, () -> lookupsAtProbeClose.set(opened.get().activeLookups()))) {
			opened.set(world.source);
			world.source.samplingWorkers(0);
			world.topology().probeFloods(stage -> {
				if (stage == FloodStage.CLAIMED_FIRST) {
					floodHolding.countDown();
					awaitUninterruptibly(floodMayGo);
				}
			});
			var stoppedLookup = new AtomicReference<Throwable>();
			var flood = new Thread(() -> {
				try {
					world.source.discoverCell(5, 7, LocalSeaRules.PROVISIONAL.trigger());
				} catch (Throwable failure) {
					stoppedLookup.set(failure);
				}
			}, FLOODING);
			var threads = ManagementFactory.getThreadMXBean();
			var waitsBeforeClose = new AtomicLong();
			var closer = new Thread(() -> {
				waitsBeforeClose.set(threads.getThreadInfo(Thread.currentThread().threadId()).getWaitedCount());
				// The first active-lookup wait throws immediately, while the lookup still holds a tile.
				Thread.currentThread().interrupt();
				world.source.close();
				preservedInterrupt.set(Thread.currentThread().isInterrupted());
			}, "interrupted closer");
			try {
				flood.start();
				assertTrue(TestDeadlines.await(floodHolding, 30, TimeUnit.SECONDS));
				closer.start();
				// Hold the lookup until close reaches a later wait on the active count, or releases the probe.
				TestDeadlines.await(() -> {
					if (!closer.isAlive() || lookupsAtProbeClose.get() >= 0) return true;
					var info = threads.getThreadInfo(closer.threadId());
					return info != null && info.getWaitedCount() > waitsBeforeClose.get() + 1
						&& info.getThreadState() == Thread.State.WAITING && info.getLockInfo() != null
						&& info.getLockInfo().getClassName().equals(AtomicInteger.class.getName());
				}, 25, TimeUnit.SECONDS, "close neither resumed waiting nor released the probe");
			} finally {
				floodMayGo.countDown();
				TestDeadlines.join(flood, 30, TimeUnit.SECONDS);
				TestDeadlines.join(closer, 30, TimeUnit.SECONDS);
			}
			assertInstanceOf(CancellationException.class, stoppedLookup.get());
			assertEquals(0, lookupsAtProbeClose.get(), "the probe closed while a lookup was active");
			assertTrue(preservedInterrupt.get(), "close lost the interrupt");
		}
	}

	/**
	 * What the closing thread waits for inside the source's close: "lookups" (the lookups in flight), "workers" (the sampling
	 * workers); or "released" once it has released the probe, "ended" when it is gone. Each is a state the thread stays in until
	 * the test acts, so the loop only looks, it does not time anything. Once the test has let the lookups end, the wait for them
	 * is a state the thread is about to leave: {@code lookupsOver} looks past it.
	 */
	private static String awaitCloser(Thread closer, AtomicInteger probeCloses, boolean lookupsOver) throws InterruptedException {
		var phase = new AtomicReference<String>();
		TestDeadlines.await(() -> {
			if (probeCloses.get() != 0) {
				phase.set("released");
				return true;
			}
			if (!closer.isAlive()) {
				phase.set("ended");
				return true;
			}
			var state = closer.getState();
			if (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING) {
				var frames = closer.getStackTrace();
				boolean fromClose = Arrays.stream(frames).anyMatch(frame -> frame.getClassName().endsWith("CanonicalLandmassSource") && frame.getMethodName().equals("close"));
				boolean inWorkers = Arrays.stream(frames).anyMatch(frame -> frame.getClassName().endsWith("domain.LandSamplers") && frame.getMethodName().equals("close"));
				if (fromClose && inWorkers) phase.set("workers");
				else if (fromClose && !lookupsOver) phase.set("lookups");
			}
			return phase.get() != null;
		}, 60, TimeUnit.SECONDS, "close did not reach the expected shutdown phase");
		return phase.get();
	}
}
