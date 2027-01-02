package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

/**
 * Something that takes too long for a frame of the game, made in the background from what it was asked for. The last one stays until another
 * one is there. Client thread, but for the making itself.
 */
final class LatestInBackground<K, V> {
	private record Asked<K>(K key) {
	}

	private final Executor background;
	private final Executor client;
	@Nullable
	private K madeFrom;
	@Nullable
	private V made;
	// The one on its way; an older one that arrives after it was asked for is dropped.
	@Nullable
	private Asked<K> asked;
	private Runnable ready = () -> { };
	private Consumer<Throwable> failed = failure -> { };

	LatestInBackground(Executor background, Executor client) {
		this.background = background;
		this.client = client;
	}

	/** Null before the first one has been made. */
	@Nullable
	V get() {
		return this.made;
	}

	boolean isFrom(K key) {
		return key.equals(this.madeFrom);
	}

	/**
	 * Has it made from this key, unless it already is or is on its way.
	 *
	 * @param make runs in the background
	 * @param ready called once {@link #get()} has it, at once where it has. Asked again for the same key before that, only the last one is called.
	 * @param failed gets what {@code make} has thrown, the last one like {@code ready}; the last one made stays, and the next ask tries again
	 */
	void ask(K key, Supplier<V> make, Runnable ready, Consumer<Throwable> failed) {
		if (this.isFrom(key)) {
			this.asked = null;
			ready.run();
			return;
		}
		this.ready = ready;
		this.failed = failed;
		if (this.asked != null && this.asked.key().equals(key)) return;
		var mine = new Asked<>(key);
		this.asked = mine;
		CompletableFuture.supplyAsync(make, this.background).whenComplete((value, failure) -> this.client.execute(() -> {
			if (this.asked != mine) return;
			this.asked = null;
			if (failure != null) {
				this.failed.accept(failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure);
				return;
			}
			this.madeFrom = key;
			this.made = value;
			this.ready.run();
		}));
	}

	/** Nobody waits for the one on its way any more. */
	void forget() {
		this.asked = null;
	}
}
