package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;

/** The adapter onto the preview hydrology executor: a cancelled job ends only when its blocking run has really stopped. */
class ExecutorFluvialComputationTest {
	static final FluvialDraft DRAFT = new FluvialDraft(1L, "input", "settings", 0, 0);

	@Test
	void aFatalFailureReachesTheJobUnchanged() throws Exception {
		var failure = new OutOfMemoryError("Java heap space");
		try (PreviewHydrologyExecutor executor = new PreviewHydrologyExecutor()) {
			var computation = new ExecutorFluvialComputation(executor, "BALANCED", (request, cancelled, progress) -> {
				throw failure;
			});
			var job = computation.start(DRAFT, ignored -> {});
			var thrown = assertThrows(ExecutionException.class, () -> TestDeadlines.get(job.completion(), 5, TimeUnit.SECONDS));
			assertSame(failure, thrown.getCause());
			var messageOnly = new RuntimeException(thrown.getCause().getMessage());
			assertThrows(AssertionError.class, () -> assertSame(failure, messageOnly));
		}
	}

	@Test
	void aCancelledJobCompletesOnlyAfterItsRunReturned() throws Exception {
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch mayReturn = new CountDownLatch(1);
		CountDownLatch cancellationObserved = new CountDownLatch(1);
		try (PreviewHydrologyExecutor executor = new PreviewHydrologyExecutor()) {
			ExecutorFluvialComputation computation = new ExecutorFluvialComputation(executor, (request, cancelled, progress) -> {
				started.countDown();
				TestDeadlines.await(cancelled, 5, TimeUnit.SECONDS, "cancellation was not delivered to the run");
				cancellationObserved.countDown();
				TestDeadlines.await(mayReturn, 5, TimeUnit.SECONDS);
				if (cancelled.getAsBoolean()) {
					throw new CancellationException("stopped");
				}
				return null;
			});
			FluvialComputation.Job job = computation.start(DRAFT, (snapshot) -> {});
			assertTrue(TestDeadlines.await(started, 5, TimeUnit.SECONDS));
			job.cancel();
			assertTrue(TestDeadlines.await(cancellationObserved, 5, TimeUnit.SECONDS));
			assertFalse(job.completion().isDone(), "the run still holds its memory");
			mayReturn.countDown();
			assertTrue(cancelledWithin(job.completion()), "then the job ends as cancelled");
		}
	}

	@Test
	void aTaskTheExecutorDropsBeforeItStartsEndsItsJob() throws Exception {
		CountDownLatch release = new CountDownLatch(1);
		try (PreviewHydrologyExecutor executor = new PreviewHydrologyExecutor()) {
			CompletableFuture<Integer> blocker = executor.submit(() -> {
				await(release);
				return 0;
			});
			ExecutorFluvialComputation computation = new ExecutorFluvialComputation(executor, (request, cancelled, progress) -> {
				throw new AssertionError("a superseded run must not start");
			});
			FluvialComputation.Job superseded = computation.start(DRAFT, (snapshot) -> {});
			executor.submit(() -> 1);
			assertTrue(cancelledWithin(superseded.completion()));
			release.countDown();
			TestDeadlines.get(blocker, 5, TimeUnit.SECONDS);
		}
	}

	static boolean cancelledWithin(CompletableFuture<FluvialResult> future) throws Exception {
		try {
			TestDeadlines.get(future, 5, TimeUnit.SECONDS);
			return false;
		} catch (CancellationException cancelled) {
			return true;
		} catch (ExecutionException failure) {
			return failure.getCause() instanceof CancellationException;
		}
	}

	static void await(CountDownLatch latch) {
		try {
			TestDeadlines.await(latch, 5, TimeUnit.SECONDS);
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
		}
	}
}
