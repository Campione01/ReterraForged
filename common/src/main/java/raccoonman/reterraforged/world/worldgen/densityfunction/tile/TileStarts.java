package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import java.util.concurrent.ConcurrentHashMap;

import org.jetbrains.annotations.Nullable;

/** Pass one request through a synchronous companion hook whose descriptor must stay fixed. */
public final class TileStarts<T> {
	public interface Scope extends AutoCloseable {
		@Override void close();
	}

	// A replacement at the same coordinates can start concurrently on another caller.
	private record Start(int x, int z, Thread caller) {}

	private final ConcurrentHashMap<Start, T> pending = new ConcurrentHashMap<>();

	public Scope offer(int x, int z, T value) {
		Start start = new Start(x, z, Thread.currentThread());
		T previous = this.pending.put(start, value);
		return () -> {
			// An override can answer or throw before the request is claimed.
			if (previous == null) this.pending.remove(start);
			else this.pending.put(start, previous);
		};
	}

	public @Nullable T claim(int x, int z) {
		return this.pending.remove(new Start(x, z, Thread.currentThread()));
	}
}
