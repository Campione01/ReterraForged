package raccoonman.reterraforged.test;

import java.lang.management.ManagementFactory;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

import com.sun.management.OperatingSystemMXBean;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestWatcher;

/** Watchdogs for causal waits in test fixtures. Their limits are not product latency requirements. */
public final class TestDeadlines implements TestWatcher {
	public static final int WATCHDOG_MULTIPLIER = 4;

	public static long nanos(long duration, TimeUnit unit) {
		return unit.toNanos(duration) * WATCHDOG_MULTIPLIER;
	}

	public static boolean await(CountDownLatch latch, long duration, TimeUnit unit) throws InterruptedException {
		long budget = nanos(duration, unit);
		long progressAt = System.nanoTime();
		long pending = latch.getCount();
		while (pending != 0) {
			long remaining = budget - (System.nanoTime() - progressAt);
			if (remaining <= 0) {
				System.err.println("Test latch made no further progress, count=" + pending + "; " + load());
				return false;
			}
			if (latch.await(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS)) return true;
			long count = latch.getCount();
			if (count != pending) {
				progressAt = System.nanoTime();
				pending = count;
			}
		}
		return true;
	}

	public static int await(CyclicBarrier barrier, long duration, TimeUnit unit)
			throws InterruptedException, BrokenBarrierException, TimeoutException {
		try {
			return barrier.await(nanos(duration, unit), TimeUnit.NANOSECONDS);
		} catch (TimeoutException timeout) {
			throw timedOut("Test barrier did not complete", timeout);
		}
	}

	public static void await(BooleanSupplier complete, long duration, TimeUnit unit, String event) throws InterruptedException {
		long start = System.nanoTime();
		while (!complete.getAsBoolean()) {
			if (System.nanoTime() - start >= nanos(duration, unit)) {
				throw new AssertionError(event + "; " + load());
			}
			Thread.sleep(5);
		}
	}

	public static <T> T get(Future<T> future, long duration, TimeUnit unit)
			throws InterruptedException, ExecutionException, TimeoutException {
		try {
			return future.get(nanos(duration, unit), TimeUnit.NANOSECONDS);
		} catch (TimeoutException timeout) {
			throw timedOut("Test future did not complete", timeout);
		}
	}

	public static <T> T poll(BlockingQueue<T> queue, long duration, TimeUnit unit) throws InterruptedException {
		T value = queue.poll(nanos(duration, unit), TimeUnit.NANOSECONDS);
		if (value == null) System.err.println("Test queue did not publish a result; " + load());
		return value;
	}

	public static void join(Thread thread, long duration, TimeUnit unit) throws InterruptedException {
		TimeUnit.NANOSECONDS.timedJoin(thread, nanos(duration, unit));
		if (thread.isAlive()) throw new AssertionError(thread.getName() + " did not exit; " + load());
	}

	public static boolean awaitTermination(ExecutorService executor, long duration, TimeUnit unit) throws InterruptedException {
		boolean stopped = executor.awaitTermination(nanos(duration, unit), TimeUnit.NANOSECONDS);
		if (!stopped) System.err.println("Test executor did not terminate; " + load());
		return stopped;
	}

	public static boolean await(Process process, long duration, TimeUnit unit) throws InterruptedException {
		boolean exited = process.waitFor(nanos(duration, unit), TimeUnit.NANOSECONDS);
		if (!exited) System.err.println(processState(process));
		return exited;
	}

	public static String processState(Process process) {
		return "Child pid=" + process.pid() + " cpu=" + process.info().totalCpuDuration() + "; " + load();
	}

	public static String load() {
		var os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
		var threads = ManagementFactory.getThreadMXBean();
		return "host CPU=" + os.getCpuLoad() + ", JVM CPU=" + os.getProcessCpuLoad()
			+ ", processors=" + os.getAvailableProcessors() + ", JVM threads=" + threads.getThreadCount()
			+ ", free physical MiB=" + (os.getFreeMemorySize() >> 20);
	}

	@Override
	public void testFailed(ExtensionContext context, Throwable cause) {
		if (cause instanceof TimeoutException) {
			cause.addSuppressed(new IllegalStateException(load()));
		}
	}

	private static TimeoutException timedOut(String event, TimeoutException reason) {
		var failure = new TimeoutException(event + "; " + load());
		failure.initCause(reason);
		return failure;
	}
}
