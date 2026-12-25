package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * How an overlay ends with its server. A server that stops withdraws its chunk tickets, repeats one last loop until no chunk step runs any
 * more, and only then saves the world. So a chunk step that waits for a landmass holds the whole server up, and one that fails keeps it from
 * saving at all. From then on a shortage of memory decides nothing for good, because the player may come back with more of it. Only a need
 * beyond the maximum heap still does, as in play.
 * <p>
 * When the stop begins, all lookups and computations end at once, except for a landmass that is being written into the world's store already
 * and one that will be finished within {@link #LANDMASS_WAIT_NANOS} by its own estimate. Those that have not been finished by then end too. A
 * step whose landmass has ended goes on without it. That answer is provisional: nothing is decided about the landmass, nothing made of the
 * answer is published, and the chunk is not stored but generated again next time.
 * The answer is only given once {@link #LAST_STEPS_PASS} passes of the loop are over. By then every ticket is gone, so no other step follows
 * the running ones, and no neighbour has written into a chunk that is not stored. Should the loop not come that far, because another mod
 * holds it up or replaces it, the answer is given after {@link #LONGEST_WAIT_NANOS} all the same: the world has to be saved.
 */
final class ServerStop {
	static final long LANDMASS_WAIT_NANOS = TimeUnit.SECONDS.toNanos(10);
	private static final long LONGEST_WAIT_NANOS = FlightMemory.LONGEST_STANDSTILL_NANOS;
	/** The last tickets to go are those that expire five passes after the others. */
	static final int LAST_STEPS_PASS = 20;

	private final LongSupplier nanoClock;
	private final CountDownLatch lastSteps = new CountDownLatch(1);
	private volatile boolean begun, waitsOver, wentWithout, closed;
	/** Written once, before {@link #begun}. */
	private long begunAt;
	private int passes;

	ServerStop(LongSupplier nanoClock) {
		this.nanoClock = Objects.requireNonNull(nanoClock);
	}

	/** Returns true the first time only. */
	synchronized boolean begin() {
		if (this.begun) return false;
		this.begunAt = this.nanoClock.getAsLong();
		this.begun = true;
		return true;
	}

	/** After each pass of the last loop. Returns true once: from then on nobody waits for a landmass that is not being stored, or for its memory. */
	synchronized boolean pass() {
		if (this.passes < LAST_STEPS_PASS && ++this.passes == LAST_STEPS_PASS) this.lastSteps.countDown();
		if (this.waitsOver || this.passes < LAST_STEPS_PASS || this.nanoClock.getAsLong() - this.begunAt < LANDMASS_WAIT_NANOS) return false;
		this.waitsOver = true;
		return true;
	}

	boolean begun() {
		return this.begun;
	}

	boolean waitsOver() {
		return this.waitsOver || this.begun && this.longestWaitLeftNanos() <= 0L;
	}

	private long longestWaitLeftNanos() {
		return LONGEST_WAIT_NANOS - (this.nanoClock.getAsLong() - this.begunAt);
	}

	/**
	 * Whether a chunk step goes on without what it asked for after a refusal for memory or the end of the computation. The refusal can come
	 * before the last steps are the only ones left; then this waits for that. False while the server runs, and when the overlay is closed first.
	 */
	boolean goWithout() {
		if (!this.begun) return false;
		boolean interrupted = false;
		for (;;) {
			try {
				this.lastSteps.await(this.longestWaitLeftNanos(), TimeUnit.NANOSECONDS);
				break;
			} catch (InterruptedException requested) {
				interrupted = true;
			}
		}
		if (interrupted) Thread.currentThread().interrupt();
		if (this.closed) return false;
		this.wentWithout = true;
		return true;
	}

	/** Whether any chunk step has gone on without a landmass. */
	boolean wentWithout() {
		return this.wentWithout;
	}

	/** Releases whoever waits for the last steps. */
	void close() {
		this.closed = true;
		this.lastSteps.countDown();
	}
}
