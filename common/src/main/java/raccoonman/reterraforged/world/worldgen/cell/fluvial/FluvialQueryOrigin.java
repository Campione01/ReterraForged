package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import java.util.concurrent.CancellationException;

/** Marks cancellable overlay queries for the duration of their synchronous work on this thread. */
public final class FluvialQueryOrigin {

	private static final ThreadLocal<Origin> CURRENT = new ThreadLocal<>();
	// A removed entry would be allocated anew by the next query of the thread.
	private static final Scope RESET = () -> CURRENT.set(null);
	private static final Scope NESTED = () -> { };
	private enum Origin { FAR_VIEW, ARRIVAL }

	private FluvialQueryOrigin() {
	}

	@FunctionalInterface
	public interface Scope extends AutoCloseable {
		@Override
		void close();
	}

	public static Scope farView() {
		return enter(Origin.FAR_VIEW);
	}

	public static Scope arrival() {
		return enter(Origin.ARRIVAL);
	}

	private static Scope enter(Origin origin) {
		Origin previous = CURRENT.get();
		if (previous == origin) return NESTED;
		CURRENT.set(origin);
		return previous == null ? RESET : () -> CURRENT.set(previous);
	}

	public static boolean isFarView() {
		return CURRENT.get() == Origin.FAR_VIEW;
	}

	public static boolean isArrival() {
		return CURRENT.get() == Origin.ARRIVAL;
	}

	/** A cancelled query must unwind before any incomplete terrain can be returned. */
	public static void checkInterrupted() {
		if (!Thread.currentThread().isInterrupted()) return;
		Origin origin = CURRENT.get();
		if (origin == Origin.FAR_VIEW) throw new CancellationException("Far-view terrain query interrupted");
		if (origin == Origin.ARRIVAL) throw new CancellationException("Arrival hydrology preparation interrupted");
	}
}
