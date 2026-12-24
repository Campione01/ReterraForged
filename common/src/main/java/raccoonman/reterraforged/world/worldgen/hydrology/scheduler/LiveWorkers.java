package raccoonman.reterraforged.world.worldgen.hydrology.scheduler;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * The workers of one computation, whose allowance can fall or pause while it runs. The coordinator works beside the leaves of
 * tryStart, so it counts as one of the allowed threads. Ranges of forEach are short and keep the fixed workers.
 */
public final class LiveWorkers implements HydrologyParallelism {
	/** The live allowance of the computation, with the contract of PreparationWork.checkpoint. */
	@FunctionalInterface
	public interface Allowance {
		int checkpoint(boolean await);
	}

	private final HydrologyParallelism workers;
	private final Allowance live;
	private int admitted, running;
	private boolean paused;

	public LiveWorkers(HydrologyParallelism workers, Allowance live) {
		this.workers = Objects.requireNonNull(workers);
		this.live = Objects.requireNonNull(live);
	}

	@Override
	public int workers() {
		return this.workers.workers();
	}

	@Override
	public void forEach(int fromInclusive, int toExclusive, BooleanSupplier cancelled, RangeTask task) {
		this.workers.forEach(fromInclusive, toExclusive, cancelled, task);
	}

	@Override
	public boolean tryStart(Runnable leaf) {
		int allowance = this.allowance();
		synchronized (this) {
			if (this.admitted + 1 >= allowance) return false;
			this.admitted++;
		}
		boolean started = false;
		try {
			started = this.workers.tryStart(() -> this.run(leaf));
			return started;
		} finally {
			if (!started) this.leave(false);
		}
	}

	private void run(Runnable leaf) {
		boolean begun = false;
		try {
			// The allowance may have fallen while the leaf was queued. Its owner finds it undone.
			if (!this.mayGoOn()) return;
			synchronized (this) {
				if (this.paused) return;
				this.running++;
				begun = true;
			}
			leaf.run();
		} finally {
			this.leave(begun);
		}
	}

	private synchronized void leave(boolean begun) {
		this.admitted--;
		if (begun && --this.running == 0) this.notifyAll();
	}

	@Override
	public boolean mayGoOn() {
		int allowance = this.allowance();
		synchronized (this) {
			return !this.paused && this.admitted < allowance;
		}
	}

	@Override
	public void pausePoint() {
		if (!this.pauseRequested()) return;
		synchronized (this) {
			this.paused = true;
		}
		try {
			this.awaitRunning();
			this.live.checkpoint(true);
		} finally {
			synchronized (this) {
				this.paused = false;
			}
		}
	}

	/** An interrupt stays pending for the checkpoint, which only a coordinator without running leaves may call. */
	private synchronized void awaitRunning() {
		boolean interrupted = false;
		while (this.running != 0) {
			try {
				this.wait();
			} catch (InterruptedException requested) {
				interrupted = true;
			}
		}
		if (interrupted) Thread.currentThread().interrupt();
	}

	private boolean pauseRequested() {
		try {
			return this.live.checkpoint(false) == 0;
		} catch (CancellationException stopped) {
			return false; // The caller's own cancellation points report it.
		}
	}

	private int allowance() {
		try {
			return this.live.checkpoint(false);
		} catch (CancellationException stopped) {
			return 0; // No helpers for work that ends at the next cancellation point of its owner.
		}
	}
}
