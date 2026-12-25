package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;

/**
 * One step of a fixed sequence whose owner takes the steps in order. A worker may run it early. If none has done it by then,
 * take() runs it on the owner, so neither the result nor the order depends on the number of workers.
 */
final class EarlyJob {
	@FunctionalInterface
	interface Body {
		/** A long body asks the supplier between short steps and throws GaveWay on false. It can be run again after that. */
		void run(BooleanSupplier goesOn) throws IOException;
	}

	/** The worker is needed elsewhere. What it has done is dropped and the step is still to do. */
	static final class GaveWay extends RuntimeException {
		GaveWay() {
			super("The worker gave way", null, false, false);
		}
	}

	private final AtomicReference<Body> body;
	private final CountDownLatch finished = new CountDownLatch(1);
	// Written before the latch opens and only used by the owner behind it.
	private Body undone;
	private Throwable failure;

	private EarlyJob(Body body) {
		this.body = new AtomicReference<>(body);
	}

	static EarlyJob start(HydrologyParallelism workers, Body body) {
		var job = new EarlyJob(body);
		job.offer(workers);
		return job;
	}

	/** A step that nobody has been asked to run yet. */
	static EarlyJob waiting(Body body) {
		return new EarlyJob(body);
	}

	/** Hands the step to a worker, once. False means that none is free and the owner can ask again. */
	boolean offer(HydrologyParallelism workers) {
		return workers.tryStart(() -> this.runEarly(workers::mayGoOn));
	}

	/** Whether take() returns without waiting and without running the step. */
	boolean done() {
		return this.finished.getCount() == 0 && this.undone == null;
	}

	private void runEarly(BooleanSupplier goesOn) {
		Body claimed = this.body.getAndSet(null);
		if (claimed == null) return;
		try {
			this.attempt(claimed, goesOn);
		} finally {
			this.finished.countDown();
		}
	}

	private void attempt(Body step, BooleanSupplier goesOn) {
		try {
			step.run(goesOn);
		} catch (GaveWay yielded) {
			this.undone = step;
		} catch (Throwable thrown) {
			this.failure = thrown;
		}
	}

	/** Returns when no worker is at the step any more. None begins it afterwards; if it is not done, take() does it. */
	void settle() {
		Body unclaimed = this.body.getAndSet(null);
		if (unclaimed != null) {
			this.undone = unclaimed;
			this.finished.countDown();
		}
		this.await();
	}

	/** Returns after the step is done or throws its failure. An interrupt stays pending, as during the owner's own work. */
	void take() throws IOException {
		this.settle();
		Body own = this.undone;
		if (own != null) {
			this.undone = null;
			this.attempt(own, () -> true);
		}
		if (this.failure instanceof IOException thrown) throw thrown;
		if (this.failure instanceof RuntimeException thrown) throw thrown;
		if (this.failure instanceof Error thrown) throw thrown;
	}

	/**
	 * Withdraws the step, or waits until its worker has left it, so its buffers are free afterwards. A failure of it is dropped:
	 * the owner has given up at an earlier step, or repeats this one.
	 */
	void abandon() {
		this.settle();
		if (this.undone != null) {
			this.undone = null;
			this.failure = new CancellationException("The step was withdrawn");
		}
	}

	private void await() {
		boolean interrupted = false;
		while (true) {
			try {
				this.finished.await();
				break;
			} catch (InterruptedException requested) {
				interrupted = true;
			}
		}
		if (interrupted) Thread.currentThread().interrupt();
	}

	/** Hands every write on unchanged and gives way in front of a block when the worker is needed elsewhere. */
	static final class Watched extends OutputStream {
		private final OutputStream output;
		private final BooleanSupplier goesOn;

		Watched(OutputStream output, BooleanSupplier goesOn) {
			this.output = output;
			this.goesOn = goesOn;
		}

		@Override public void write(int value) throws IOException {
			this.output.write(value);
		}

		@Override public void write(byte[] bytes, int offset, int length) throws IOException {
			if (!this.goesOn.getAsBoolean()) throw new GaveWay();
			this.output.write(bytes, offset, length);
		}

		@Override public void flush() throws IOException {
			this.output.flush();
		}
	}
}
