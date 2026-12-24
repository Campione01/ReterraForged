package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

import org.jetbrains.annotations.Nullable;

/**
 * The heap of a running game as a test wants it, under the real account and the real collector. Time passes by hand, and when the code under
 * test waits.
 */
public final class PlayHeap {
	/** What the JVM reports as free. Garbage counts as used until something collects it. */
	public final AtomicLong freeBytes;
	public final AtomicLong clockNanos = new AtomicLong();
	/** What a requested collection does, and whether its end is announced. */
	public volatile Runnable collection = () -> {};
	public volatile boolean completes = true;
	/** Answers the request for the class histogram: false on a JVM that never collects for it. One that collects now also calls {@link #announce}. */
	volatile BooleanSupplier histogram = () -> false;
	/** Runs while short-lived arrays provoke the game's own collections, with all bytes they have had so far. */
	public volatile LongConsumer provoked = allocatedBytes -> {};
	/** Runs after each short wait of the code under test. */
	volatile Runnable whileWaiting = () -> {};
	final AtomicLong allocatedBytes = new AtomicLong();
	private volatile boolean announced;
	private final AtomicLong markingPauses = new AtomicLong();
	private volatile long usedAfterMarkingBytes;
	public final AdmissionCollector collector;
	public final HeapReservations account;

	public PlayHeap(long maxBytes) { this(maxBytes, 0L); }

	/** @param regionBytes how this heap stores large arrays, see {@link HeapCeiling.Collections#regionBytes} */
	PlayHeap(long maxBytes, long regionBytes) {
		this.freeBytes = new AtomicLong(maxBytes);
		this.collector = new AdmissionCollector(this.clockNanos::get, () -> {
			this.collection.run();
			if (this.completes) this.announce();
		}, () -> {
			this.announced = false;
			return () -> this.announced;
		}, this::park, () -> this.histogram.getAsBoolean(), bytes -> this.provoked.accept(this.allocatedBytes.addAndGet(bytes)));
		this.account = new HeapReservations(this.collector, this.clockNanos::get, maxBytes, this.freeBytes::get, this::park, new HeapCeiling.Collections() {
			@Override public long[] completed() { return new long[] {PlayHeap.this.markingPauses.get()}; }
			@Override public boolean whole(int collector) { return true; }
			@Override public boolean freesNewObjects(int collector) { return true; }
			@Override public long regionBytes() { return regionBytes; }
			@Override public HeapCeiling.@Nullable Left last(int collector) {
				long runs = PlayHeap.this.markingPauses.get();
				return runs == 0L ? null : new HeapCeiling.Left(runs, TimeUnit.NANOSECONDS.toMillis(PlayHeap.this.clockNanos.get()),
					PlayHeap.this.usedAfterMarkingBytes);
			}
		});
	}

	private void park(long nanos) {
		this.clockNanos.addAndGet(nanos);
		this.whileWaiting.run();
	}

	/** Tells the round that runs now that a full collection has ended. */
	void announce() { this.announced = true; }

	public void passSeconds(long seconds) { this.clockNanos.addAndGet(TimeUnit.SECONDS.toNanos(seconds)); }

	/** The game's own collections have marked the whole heap and swept it, and still count this much as used. */
	public void marked(long usedBytes) { marked(HeapCeiling.MARKING_PAUSES, usedBytes); }

	void marked(int pauses, long usedBytes) {
		this.usedAfterMarkingBytes = usedBytes;
		this.markingPauses.addAndGet(pauses);
	}

	/**
	 * The step of a running solve that wants to be so large in all, made by its coordinator.
	 *
	 * @param graph whether no lane of the solve works then
	 * @return whether it was admitted, at once or in the end
	 */
	public boolean step(HeapReservations.Reservation solve, long bytes, BooleanSupplier cancelled, BooleanSupplier placeWanted, boolean graph) {
		Runnable step = () -> solve.admitSolve(bytes, bytes, 0L, 0L, this.freeBytes.get(), this.account.snapshot());
		try {
			step.run();
			return true;
		} catch (HeapReservations.Shortage refused) {
			return new SolveWait(this.account, solve, cancelled, () -> false, placeWanted, graph).await(refused, step) == null;
		}
	}

	/** Lets a millisecond pass for the other threads with each short wait of the code under test. */
	public void waitForReal() { this.whileWaiting = () -> java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1L)); }

	/** How long a wait that has lasted for ever still has to go on before the next round of collections; 0 while none has ended. */
	public long secondsUntilRound(MemoryWaiter waiter) {
		return TimeUnit.NANOSECONDS.toSeconds(this.collector.untilRoundNanos(waiter, Long.MAX_VALUE, false));
	}
}
