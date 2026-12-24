package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.function.LongSupplier;

import net.minecraft.server.MinecraftServer;

/** A shared scheduling allowance and the work counters for one locate tick. */
public final class LocateBudget {
	private static final int MAX_STEPS_PER_TICK = 384;

	final long deadline;
	private final LongSupplier clock;
	int steps = MAX_STEPS_PER_TICK;
	int active;
	int prefetchActive;
	boolean requested;
	int candidates;
	int tickets;
	int hydrology;
	int callbacks;
	int references;
	int previewSamples;

	LocateBudget(MinecraftServer server) {
		this(LocateTickAccounting.current(server), System::nanoTime);
	}

	LocateBudget(LocateTickAccounting accounting, LongSupplier clock) {
		this.deadline = LocateTickAccounting.deadlineNanos(accounting, clock.getAsLong());
		this.clock = clock;
	}

	/** Resolve the scheduler type during mod loading, before the first server tick. */
	public static void bootstrap() { }

	boolean hasTime() {
		return this.clock.getAsLong() < this.deadline;
	}

	boolean step() {
		return this.steps-- > 0 && this.hasTime();
	}
}
