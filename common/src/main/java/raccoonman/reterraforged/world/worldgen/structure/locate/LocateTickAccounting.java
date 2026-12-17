package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.function.LongSupplier;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Threshold;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/** Elapsed main-thread time shared by all asynchronous locate work on one server. */
public final class LocateTickAccounting {
	private static final Logger LOGGER = LogUtils.getLogger();
	private static final Scope NO_SCOPE = () -> { };
	private static final long TICK_BUDGET_NANOS = 5_000_000L;
	static final boolean TRACE_TICKS = Boolean.getBoolean("reterraforged.asyncLocate.traceTicks");

	public interface Host {
		@Nullable LocateTickAccounting reterraforged$locateTickAccounting(boolean create);
	}

	public interface Scope extends AutoCloseable {
		@Override
		void close();
	}

	/** The current total, last completed total, and maximum since accounting began. */
	public record Snapshot(int tick, long nanos, int completedTick, long completedNanos, long maxNanos) { }

	private final LongSupplier clock;
	private int tick;
	private long nanos;
	private int completedTick = -1;
	private long completedNanos;
	private long maxCompletedNanos;
	private int activeScopes;
	private long intervalStart;
	private LocateTrace waiting;
	private @Nullable MainScopeEvent intervalEvent;
	private @Nullable TickEvent workEvent;
	private String intervalPhase = "entry";
	private int scopeCount;
	private int pixelsWritten;
	private int componentsMerged;
	private int mapsDelivered;
	private boolean finished;

	@Name("reterraforged.LocateMainScope")
	@Label("RTF locate main-thread interval")
	@Category("ReTerraForged")
	@StackTrace(false)
	@Threshold("0 ns")
	private static final class MainScopeEvent extends Event {
		int tick;
		String phase;
	}

	@Name("reterraforged.LocateTick")
	@Label("RTF locate tick accounting")
	@Category("ReTerraForged")
	@StackTrace(false)
	private static final class TickEvent extends Event {
		int tick;
		long mainNanos;
		int scopeCount;
		int managedBlocks;
		int coldSyncReads;
		boolean workRecorded;
		int candidates;
		int tickets;
		int hydrologyRequests;
		int callbacks;
		int references;
		int previewSamples;
		long mainCpuNs;
		int pixelsWritten;
		int componentsMerged;
		int mapsDelivered;
	}

	@Name("reterraforged.LocateServerTick")
	@Label("Server tick CPU and elapsed time for locate diagnostics")
	@Category("ReTerraForged")
	@StackTrace(false)
	@Threshold("0 ns")
	public static final class ServerTickEvent extends Event {
		int tick;
		long cpuStartNanos;
		long cpuEndNanos;

		public static @Nullable ServerTickEvent start() {
			if (!LocateTrace.ENABLED) return null;
			var event = new ServerTickEvent();
			if (!event.isEnabled()) return null;
			event.cpuStartNanos = CpuClock.THREADS.getCurrentThreadCpuTime();
			event.begin();
			return event;
		}

		public void finish(int tick) {
			this.end();
			this.cpuEndNanos = CpuClock.THREADS.getCurrentThreadCpuTime();
			this.tick = tick;
			this.commit();
		}
	}

	private static final class CpuClock {
		private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
	}

	public LocateTickAccounting(int tick) {
		this(tick, System::nanoTime);
	}

	LocateTickAccounting(int tick, LongSupplier clock) {
		this.tick = tick;
		this.clock = clock;
		if (LocateTrace.ENABLED) {
			// Register both event types before measuring the first product interval.
			new MainScopeEvent().isEnabled();
			new TickEvent().isEnabled();
		}
	}

	/** Open on an active asynchronous locate path. Close on the same server thread. */
	public static Scope open(ServerLevel level) {
		return open(level.getServer());
	}

	public static Scope open(ServerLevel level, String phase) {
		return open(level.getServer(), phase);
	}

	/** Open on an active asynchronous locate path. Close on the same server thread. */
	public static Scope open(MinecraftServer server) {
		return open(server, null);
	}

	/** Label an accounting interval or a nested phase for flight-recording attribution. */
	public static Scope open(MinecraftServer server, @Nullable String phase) {
		if (server.isSameThread() && server instanceof Host host) {
			LocateTickAccounting accounting = host.reterraforged$locateTickAccounting(true);
			if (accounting != null) {
				accounting.advanceTo(server.getTickCount());
				return accounting.openScope(phase);
			}
		}
		return NO_SCOPE;
	}

	/** Read on the server thread. Returns null before this server begins accounting. */
	public static @Nullable Snapshot snapshot(MinecraftServer server) {
		LocateTickAccounting accounting = current(server);
		return accounting == null ? null : accounting.snapshot();
	}

	/** Stop dispatching additional units when the shared server-tick allowance is spent. */
	public static boolean canWork(ServerLevel level) {
		return canWork(level.getServer());
	}

	public static boolean canWork(MinecraftServer server) {
		LocateTickAccounting accounting = current(server);
		return accounting == null || accounting.remainingNanos(accounting.clock.getAsLong()) != 0L;
	}

	/** Use the same wall-clock allowance for a resumable stage that checks before each unit. */
	public static long deadlineNanos(ServerLevel level) {
		return deadlineNanos(level.getServer());
	}

	public static long deadlineNanos(MinecraftServer server) {
		return deadlineNanos(current(server), System.nanoTime());
	}

	static long deadlineNanos(@Nullable LocateTickAccounting accounting, long now) {
		return now + (accounting == null ? TICK_BUDGET_NANOS : accounting.remainingNanos(now));
	}

	/** Use the recording directly for high-frequency diagnostics instead of formatting a log on the server. */
	static boolean recordTickWork(MinecraftServer server, int candidates, int tickets, int hydrologyRequests,
			int callbacks, int references, int previewSamples, long mainCpuNs) {
		LocateTickAccounting accounting = current(server);
		if (accounting == null) return false;
		var event = new TickEvent();
		if (!event.isEnabled()) return false;
		event.workRecorded = true;
		event.candidates = candidates;
		event.tickets = tickets;
		event.hydrologyRequests = hydrologyRequests;
		event.callbacks = callbacks;
		event.references = references;
		event.previewSamples = previewSamples;
		event.mainCpuNs = mainCpuNs;
		accounting.workEvent = event;
		return true;
	}

	/** Count completed map work for the same tick as its enclosing main-thread interval. */
	public static void recordMapWork(ServerLevel level, int pixelsWritten, int componentsMerged, int mapsDelivered) {
		if (!LocateTrace.ENABLED) return;
		var accounting = current(level.getServer());
		if (accounting != null) {
			accounting.pixelsWritten += pixelsWritten;
			accounting.componentsMerged += componentsMerged;
			accounting.mapsDelivered += mapsDelivered;
		}
	}

	static @Nullable LocateTickAccounting current(MinecraftServer server) {
		if (!server.isSameThread() || !(server instanceof Host host)) return null;
		LocateTickAccounting accounting = host.reterraforged$locateTickAccounting(false);
		if (accounting != null) accounting.advanceTo(server.getTickCount());
		return accounting;
	}

	Scope open() {
		return this.openScope(null);
	}

	private Scope openScope(@Nullable String phase) {
		if (this.finished) return NO_SCOPE;
		String previous = null;
		if (this.activeScopes++ == 0) {
			this.intervalPhase = phase == null ? "entry" : phase;
			this.startInterval(this.clock.getAsLong());
		} else if (this.intervalEvent != null && phase != null && !phase.equals(this.intervalPhase)) {
			previous = this.intervalPhase;
			this.changePhase(phase);
		}
		return new OpenScope(this, previous);
	}

	private void startInterval(long start) {
		this.intervalStart = start;
		if (LocateTrace.ENABLED) {
			if (this.waiting == null) this.waiting = new LocateTrace();
			this.waiting.enter();
			this.beginPhaseEvent();
		}
	}

	private void beginPhaseEvent() {
		var event = new MainScopeEvent();
		if (event.isEnabled()) {
			event.tick = this.tick;
			event.phase = this.intervalPhase;
			event.begin();
			this.intervalEvent = event;
		}
	}

	private void changePhase(String phase) {
		this.endPhaseEvent();
		this.intervalPhase = phase;
		this.beginPhaseEvent();
	}

	private void endPhaseEvent() {
		if (this.intervalEvent != null) {
			this.intervalEvent.end();
			if (this.intervalEvent.shouldCommit()) {
				this.intervalEvent.commit();
				this.scopeCount++;
			}
			this.intervalEvent = null;
		}
	}

	private void endInterval() {
		this.endPhaseEvent();
		if (this.waiting != null) this.waiting.close();
	}

	/** Seal the preceding tick after its between-tick tasks have run. */
	public void advanceTo(int nextTick) {
		if (this.tick == nextTick || this.finished) return;
		long elapsed = this.nanos;
		long boundary = 0L;
		if (this.activeScopes != 0) {
			boundary = this.clock.getAsLong();
			elapsed += boundary - this.intervalStart;
			this.endInterval();
		}
		this.completeTick(elapsed);
		this.tick = nextTick;
		this.nanos = 0;
		if (this.activeScopes != 0) this.startInterval(boundary);
	}

	/** Seal the final tick when the server stops. */
	public void finish() {
		if (this.finished) return;
		this.nanos = this.elapsedNanos();
		if (this.activeScopes != 0) this.endInterval();
		this.finished = true;
		this.completeTick(this.nanos);
	}

	Snapshot snapshot() {
		long elapsed = this.elapsedNanos();
		return new Snapshot(this.tick, elapsed, this.completedTick, this.completedNanos,
			Math.max(this.maxCompletedNanos, elapsed));
	}

	private long elapsedNanos() {
		return this.elapsedNanos(this.clock.getAsLong());
	}

	private long elapsedNanos(long now) {
		return this.activeScopes == 0 || this.finished ? this.nanos : this.nanos + now - this.intervalStart;
	}

	long remainingNanos(long now) {
		return Math.max(0L, TICK_BUDGET_NANOS - this.elapsedNanos(now));
	}

	private void completeTick(long elapsed) {
		this.completedTick = this.tick;
		this.completedNanos = elapsed;
		this.maxCompletedNanos = Math.max(this.maxCompletedNanos, elapsed);
		if (LocateTrace.ENABLED) {
			int managed = this.waiting == null ? 0 : this.waiting.managedBlocks();
			int cold = this.waiting == null ? 0 : this.waiting.coldSyncReads();
			var event = this.workEvent == null ? new TickEvent() : this.workEvent;
			boolean recording = event.isEnabled();
			if (recording) {
				event.tick = this.tick;
				event.mainNanos = elapsed;
				event.scopeCount = this.scopeCount;
				event.managedBlocks = managed;
				event.coldSyncReads = cold;
				event.pixelsWritten = this.pixelsWritten;
				event.componentsMerged = this.componentsMerged;
				event.mapsDelivered = this.mapsDelivered;
				event.commit();
			}
			if (!recording || TRACE_TICKS) {
				LOGGER.info("RTF_LOCATE_ACCOUNTING tick={} mainNs={} maxMainNs={}", this.tick, elapsed, this.maxCompletedNanos);
				LOGGER.info("RTF_LOCATE_WAIT tick={} managedBlock={} coldSyncReads={}", this.tick, managed, cold);
			}
			this.workEvent = null;
			this.waiting = null;
			this.scopeCount = 0;
			this.pixelsWritten = 0;
			this.componentsMerged = 0;
			this.mapsDelivered = 0;
		}
	}

	private static final class OpenScope implements Scope {
		private @Nullable LocateTickAccounting accounting;
		private final @Nullable String previousPhase;

		private OpenScope(LocateTickAccounting accounting, @Nullable String previousPhase) {
			this.accounting = accounting;
			this.previousPhase = previousPhase;
		}

		@Override
		public void close() {
			LocateTickAccounting current = this.accounting;
			if (current == null) return;
			this.accounting = null;
			int remaining = --current.activeScopes;
			if (current.finished) return;
			if (remaining == 0) {
				current.nanos += current.clock.getAsLong() - current.intervalStart;
				current.endInterval();
			} else if (this.previousPhase != null) {
				current.changePhase(this.previousPhase);
			}
		}
	}
}
