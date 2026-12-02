package raccoonman.reterraforged.server;

import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

/**
 * What a dedicated server's watchdog leaves out of a tick: the time the server thread spent in that tick waiting for a REALISTIC
 * landmass, including sampled chunk waits while this save is doing landmass work, at most {@link #MAX_NANOS}.
 * <p>
 * A tick is known by the time its successor is due ({@code MinecraftServer.getNextTickTime()}), which is what the watchdog measures
 * from. The server thread is the only writer; the watchdog reads one immutable state, which also keeps the tick before the current
 * one, for a watchdog that read the due time just before the server thread moved on. The watchdog keeps its own consecutive chunk-wait samples.
 */
public final class LandmassWaitGrace {
	/** The most waiting a single tick may leave out of the watchdog's count. */
	public static final long MAX_NANOS = 5L * 60L * 1_000_000_000L;
	static final long CHUNK_POLL_MILLIS = 250L;
	private static final long CHUNK_POLL_NANOS = CHUNK_POLL_MILLIS * 1_000_000L;

	private record Tick(long key, long waited, boolean waiting, long since, @Nullable Tick previous) {
		long total(long now) {
			return this.waited + (this.waiting ? Math.max(0L, now - this.since) : 0L);
		}
	}

	private volatile Tick tick = new Tick(Long.MIN_VALUE, 0L, false, 0L, null);
	private volatile long reported = Long.MIN_VALUE;
	private long sampledTick = Long.MIN_VALUE;
	private long sampledAt, sampledDirect, chunkCredit;
	private boolean sampledWait;

	/** On the server thread: a wait for a landmass begins, in the tick known by {@code key}. A wait already running keeps its start. */
	public void begin(long key, long now) {
		Tick current = this.tick;
		if (current.key != key) {
			Tick previous = current.waited > 0L ? new Tick(current.key, current.waited, false, 0L, null) : null;
			this.tick = new Tick(key, 0L, true, now, previous);
		} else if (!current.waiting) {
			this.tick = new Tick(key, current.waited, true, now, current.previous);
		}
	}

	/** On the server thread: the running wait is over. */
	public void end(long now) {
		Tick current = this.tick;
		if (current.waiting) {
			this.tick = new Tick(current.key, current.total(now), false, 0L, current.previous);
		}
	}

	/** On any thread: how much of the tick known by {@code key} was spent waiting until {@code now}, at most {@link #MAX_NANOS}. */
	public long grace(long key, long now) {
		Tick current = this.tick;
		Tick of = current.key == key ? current : current.previous != null && current.previous.key == key ? current.previous : null;
		return of == null ? 0L : Math.min(MAX_NANOS, of.total(now));
	}

	/** On the watchdog thread. Two consecutive matching samples can credit one bounded interval in the same tick. */
	public long sampleChunkWait(long tick, long now, boolean landmassWorkActive, BooleanSupplier chunkBlocked) {
		long direct = this.grace(tick, now);
		boolean waiting = landmassWorkActive && chunkBlocked.getAsBoolean();
		if (this.sampledTick != tick) {
			this.sampledTick = tick;
			this.chunkCredit = 0L;
		} else if (this.sampledWait && waiting) {
			long elapsed = now - this.sampledAt;
			if (elapsed > 0L && elapsed <= 2 * CHUNK_POLL_NANOS) {
				long overlap = Math.max(0L, direct - this.sampledDirect);
				long credit = Math.max(0L, Math.min(elapsed, CHUNK_POLL_NANOS) - overlap);
				this.chunkCredit = Math.min(MAX_NANOS, this.chunkCredit + credit);
			}
		}
		this.sampledWait = waiting;
		this.sampledAt = now;
		this.sampledDirect = direct;
		return Math.min(MAX_NANOS, direct + this.chunkCredit);
	}

	/** True once per tick: the first time the grace kept the tick within the watchdog's limit; the caller logs it. */
	public boolean firstSave(long key) {
		if (this.reported == key) {
			return false;
		}
		this.reported = key;
		return true;
	}
}
