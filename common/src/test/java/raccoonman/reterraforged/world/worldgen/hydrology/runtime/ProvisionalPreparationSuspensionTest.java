package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;

/** The existing real 47,089-node islet fixture, with one real preparation alive at a time under the 512 MiB test heap. */
@Timeout(value = 300 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class ProvisionalPreparationSuspensionTest {
    private static final int JAVA_PRIORITY = 2;

    @Test
    void realSamplingResumesInPlaceAndCancellationCleansUp(@TempDir Path work) throws Exception {
        Preset preset = ProvisionalLandmassSourceTest.preset();
        try (ProvisionalLandmassSource source = new ProvisionalLandmassSource(preset, TestContexts.noise(preset), 0L, work)) {
            assertTrue(source.supportsInPlaceSuspension());
            LandmassSource.Plan plan = source.locate(-14, 31).stream()
                .filter(candidate -> candidate.coarseLand().contains(-14, 31)).findFirst().orElseThrow();
            assertEquals(1, plan.coarseLand().size());
            assertEquals(-3584, plan.startBlockX());
            assertEquals(7936, plan.startBlockZ());
            assertNull(plan.refusal());
            // Match the existing fixture's collection after locating its much larger surrounding cluster. No heap override.
            System.gc();
            resumeTheRealSampling(source, plan, work);
            System.gc();
            closeTheParkedRealSampling(source, plan, work);
        }
    }

    private static void resumeTheRealSampling(ProvisionalLandmassSource source, LandmassSource.Plan plan, Path work) throws Exception {
        try (Probe probe = new Probe(source, plan)) {
            probe.awaitSamplingPause();
            assertSame(LandmassScheduler.State.SUSPENDING, probe.job.state());
            assertEquals(1, probe.scheduler.running());
            assertEquals(0, probe.scheduler.suspended());
            assertTrue(probe.callbackActive.get(), "the real sampling band must still be inside its progress callback");

            AtomicReference<Throwable> urgentFailure = new AtomicReference<>();
            CountDownLatch urgentEntered = new CountDownLatch(1);
            LandmassScheduler.Job urgent = probe.scheduler.submitResumable(LandmassPriority.BLOCKING, JAVA_PRIORITY, run -> {
                assertEquals(4, run.checkpoint(true));
                urgentEntered.countDown();
                while (!probe.urgentFinish.await(20L, TimeUnit.MILLISECONDS)) run.checkpoint(false);
            }, urgentFailure::set);
            assertSame(LandmassScheduler.State.QUEUED, urgent.state(), "urgent work took the undrained sampling slot");
            assertEquals(1L, urgentEntered.getCount());

            probe.releaseCallback.countDown();
            assertTrue(TestDeadlines.await(urgentEntered, 30L, TimeUnit.SECONDS), "the drained sampling did not yield to BLOCKING");
            assertSame(LandmassScheduler.State.SUSPENDED, probe.job.state());
            assertFalse(probe.callbackActive.get());
            assertFalse(probe.job.cancelled());
            assertEquals(1, probe.scheduler.running());
            assertEquals(1, probe.scheduler.suspended());
            assertFalse(probe.scheduler.awaitQuiet(20L * TestDeadlines.WATCHDOG_MULTIPLIER), "a suspended preparation was considered finished");
            assertEquals("SAMPLING", probe.job.stage());
            double fraction = probe.job.fraction();
            assertTrue(fraction > 0.0);
            assertNull(probe.outcome.get());

            probe.scheduler.limits(false, 1, 1);
            assertSame(LandmassScheduler.State.SUSPENDED, probe.job.state(), "the preparation ran beside BLOCKING");
            assertEquals(fraction, probe.job.fraction());
            probe.urgentFinish.countDown();
            assertTrue(TestDeadlines.await(probe.resumed, 30L, TimeUnit.SECONDS), "the original coordinator did not resume");
            assertEquals(1, probe.resumeWorkers.get());
            assertSame(probe.coordinator.get(), probe.resumedOn.get());
            assertTrue(probe.scheduler.awaitQuiet(120000L * TestDeadlines.WATCHDOG_MULTIPLIER), "the resumed real preparation did not finish");
            probe.joinCoordinator();
            assertNull(probe.failure.get(), () -> "real preparation failed: " + probe.failure.get());
            assertNull(urgentFailure.get(), () -> "urgent work failed: " + urgentFailure.get());
            assertEquals(1, probe.bodyCalls.get());
            assertEquals(1, probe.job.runs());
            assertTrue(probe.resumedSamplingBands.get() > 2,
                "resumed sampling must finish real bands with one shared worker");

            LandmassSource.Computed computed = assertInstanceOf(LandmassSource.Computed.class, probe.outcome.get());
            assertTrue(computed.enclosed());
            assertEquals(ContentHash.of(computed.stored()), computed.storedFormHash().value());
            assertTrue((long) computed.stored().header.width * computed.stored().header.height <= 100000L,
                "the bounded islet fixture unexpectedly became a large landmass");
            FluvialReader reader = new FluvialReader(computed.stored().header, computed.stored().source(), computed.stored().vectors);
            assertTrue(reader.owned(-3584, 7936));
            probe.assertSharedLeavesDrained();
            ProvisionalLandmassSourceTest.assertNoScratch(work);
        }
    }

    private static void closeTheParkedRealSampling(ProvisionalLandmassSource source, LandmassSource.Plan plan, Path work) throws Exception {
        try (Probe probe = new Probe(source, plan)) {
            probe.awaitSamplingPause();
            probe.releaseCallback.countDown();
            await(() -> probe.job.state() == LandmassScheduler.State.SUSPENDED, "the real sampling coordinator parks");
            assertFalse(probe.scheduler.awaitQuiet(20L * TestDeadlines.WATCHDOG_MULTIPLIER));
            assertNull(probe.outcome.get());
            probe.scheduler.close();
            assertTrue(probe.scheduler.awaitQuiet(30000L * TestDeadlines.WATCHDOG_MULTIPLIER), "close did not drain and clean up the suspended preparation");
            probe.joinCoordinator();
            assertInstanceOf(LandmassUnavailableException.class, probe.failure.get());
            assertEquals(1, probe.failures.get());
            assertSame(LandmassScheduler.State.DONE, probe.job.state());
            assertEquals(1, probe.bodyCalls.get());
            assertEquals(1, probe.job.runs());
            assertTrue(probe.job.cancelled());
            assertEquals(1L, probe.resumed.getCount(), "close admitted more sampling instead of cancelling");
            assertNull(probe.outcome.get());
            assertEquals(0, probe.scheduler.running());
            assertEquals(0, probe.scheduler.suspended());
            probe.assertSharedLeavesDrained();
            ProvisionalLandmassSourceTest.assertNoScratch(work);
        }
    }

    private static final class Probe implements AutoCloseable {
        final LandmassScheduler scheduler = new LandmassScheduler("test-real-preparation-suspension", 1, 4, 2, 4);
        final CountDownLatch samplingPaused = new CountDownLatch(1), releaseCallback = new CountDownLatch(1);
        final CountDownLatch urgentFinish = new CountDownLatch(1), resumed = new CountDownLatch(1);
        final AtomicBoolean pauseRequested = new AtomicBoolean(), callbackActive = new AtomicBoolean();
        final AtomicInteger bodyCalls = new AtomicInteger(), failures = new AtomicInteger(), resumeWorkers = new AtomicInteger();
        final AtomicInteger resumedSamplingBands = new AtomicInteger();
        final AtomicReference<Thread> coordinator = new AtomicReference<>(), resumedOn = new AtomicReference<>();
        final AtomicReference<LandmassSource.Outcome> outcome = new AtomicReference<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Set<Thread> workers = ConcurrentHashMap.newKeySet();
        final LandmassScheduler.Job job;

        Probe(ProvisionalLandmassSource source, LandmassSource.Plan plan) {
            job = scheduler.submitResumable(LandmassPriority.PREGENERATION, JAVA_PRIORITY, run -> {
                coordinator.set(Thread.currentThread());
                bodyCalls.incrementAndGet();
                assertEquals(JAVA_PRIORITY, Thread.currentThread().getPriority());
                outcome.set(source.compute(plan, watched(run)));
                assertSame(coordinator.get(), Thread.currentThread());
            }, thrown -> {
                failure.set(thrown);
                failures.incrementAndGet();
            });
        }

        private LandmassSource.Work watched(LandmassScheduler.Run run) {
            return new LandmassSource.Work() {
                @Override
                public int nodeBudget() {
                    return FluvialQuality.DRAFT.nodeBudget();
                }

                @Override
                public int workers() {
                    return run.workers();
                }

                @Override
                public int checkpoint(boolean await) {
                    if (await) {
                        assertSame(coordinator.get(), Thread.currentThread(), "preparation replaced the scheduler's coordinator");
                        assertFalse(callbackActive.get(), "a sampling worker had not drained before suspension acknowledgement");
                    } else if (Thread.currentThread() != coordinator.get()) {
                        workers.add(Thread.currentThread());
                    }
                    int allowance = run.checkpoint(await);
                    if (await && pauseRequested.get() && resumedOn.compareAndSet(null, Thread.currentThread())) {
                        resumeWorkers.set(allowance);
                        resumed.countDown();
                    }
                    return allowance;
                }

                @Override
                public int threadPriority() {
                    return run.threadPriority();
                }

                @Override
                public boolean cancelled() {
                    return run.cancelled();
                }

                @Override
                public void progress(String stage, double fraction) {
                    run.progress(stage, fraction);
                    if (!stage.equals("SAMPLING")) return;
                    Thread current = Thread.currentThread();
                    if (current == coordinator.get()) return;
                    workers.add(current);
                    assertTrue(HydrologyWorkers.isWorker(), "sampling must use the shared CPU pool");
                    assertEquals(JAVA_PRIORITY, current.getPriority());
                    assertTrue(current.isDaemon());
                    if (resumed.getCount() == 0L) {
                        assertEquals(1, run.workers(), "resumed sampling must observe the smaller worker allowance");
                        resumedSamplingBands.incrementAndGet();
                    }
                    if (pauseRequested.compareAndSet(false, true)) {
                        boolean samplingStack = StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                            frame.getClassName().equals("raccoonman.reterraforged.world.worldgen.hydrology.preparation.LatticeSampler")));
                        assertTrue(samplingStack, "the pause must originate in actual terrain sampling");
                        callbackActive.set(true);
                        try {
                            scheduler.limits(true, 2, 4);
                            samplingPaused.countDown();
                            // This real band stays admitted until the test has checked that no urgent job took its slot.
                            assertTrue(TestDeadlines.await(releaseCallback, 30L, TimeUnit.SECONDS), "the sampling boundary was not released");
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new CancellationException("sampling callback interrupted");
                        } finally {
                            callbackActive.set(false);
                        }
                    }
                }
            };
        }

        void awaitSamplingPause() throws InterruptedException {
            TestDeadlines.await(() -> samplingPaused.getCount() == 0 || job.state() == LandmassScheduler.State.DONE,
                90, TimeUnit.SECONDS, "the real preparation never reached worker sampling");
            assertEquals(0L, samplingPaused.getCount(),
                () -> "real preparation ended before worker sampling: " + failure.get() + "; outcome=" + outcome.get());
        }

        void joinCoordinator() throws InterruptedException {
            Thread thread = coordinator.get();
            assertNotNull(thread);
            TestDeadlines.join(thread, 10, TimeUnit.SECONDS);
            assertFalse(thread.isAlive(), "the scheduler's preparation body survived completion");
        }

        void assertSharedLeavesDrained() {
            assertFalse(workers.isEmpty(), "the real sampling never used a shared worker");
            assertFalse(callbackActive.get(), "a sampling callback survived cleanup");
            for (Thread worker : workers) assertEquals(Thread.NORM_PRIORITY, worker.getPriority(),
                "the shared worker did not restore its priority after the solve: " + worker.getName());
        }

        @Override
        public void close() throws InterruptedException {
            releaseCallback.countDown();
            urgentFinish.countDown();
            scheduler.close();
            assertTrue(scheduler.awaitQuiet(30000L * TestDeadlines.WATCHDOG_MULTIPLIER), "the test left a real preparation running");
            if (coordinator.get() != null) joinCoordinator();
        }
    }
}
