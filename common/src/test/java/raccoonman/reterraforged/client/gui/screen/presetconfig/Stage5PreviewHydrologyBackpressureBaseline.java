package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.test.TestDeadlines;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class Stage5PreviewHydrologyBackpressureBaseline {
	private Stage5PreviewHydrologyBackpressureBaseline() {
	}

	public static void main(String[] args) throws Exception {
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger executions = new AtomicInteger();
		try (PreviewHydrologyExecutor executor = new PreviewHydrologyExecutor()) {
			CompletableFuture<Integer> active = executor.submit(() -> {
				executions.incrementAndGet();
				started.countDown();
				await(release);
				return 0;
			});
			require(TestDeadlines.await(started, 5, TimeUnit.SECONDS), "Preview hydrology task did not start");
			active.cancel(false);

			List<CompletableFuture<Integer>> superseded = new ArrayList<>();
			CompletableFuture<Integer> latest = null;
			for (int value = 1; value <= 100; value++) {
				int result = value;
				CompletableFuture<Integer> submitted = executor.submit(() -> {
					executions.incrementAndGet();
					return result;
				});
				if (latest != null) superseded.add(latest);
				latest = submitted;
			}
			require(latest != null, "Preview hydrology latest request was not retained");
			release.countDown();
			require(TestDeadlines.get(latest, 5, TimeUnit.SECONDS) == 100, "Preview hydrology did not execute the latest slider value");
			require(executions.get() == 2, "Preview hydrology executed superseded slider requests: " + executions.get());
			for (CompletableFuture<Integer> future : superseded) {
				require(future.isCompletedExceptionally(), "Superseded preview hydrology request remained pending");
			}
		}
		System.out.println("Stage 5 preview hydrology backpressure baseline passed");
	}

	private static void await(CountDownLatch latch) {
		try {
			latch.await();
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Preview hydrology test was interrupted", interrupted);
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}