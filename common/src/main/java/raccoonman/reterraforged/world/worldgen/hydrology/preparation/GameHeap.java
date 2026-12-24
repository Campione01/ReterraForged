package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;

import org.jetbrains.annotations.Nullable;

/**
 * The most that the running game holds in the heap beside the workspaces of an account. The free heap of a moment counts garbage as used, so a full
 * heap does not show what fits. After each of its collections the JVM tells what is left. What the open workspaces certainly held of that is taken
 * off, and all the rest counts as the game's, with the garbage that the collection has not found. For that moment the figure is therefore never too
 * low. What the game has come to hold since is missing: the reserve beside every workspace is there for it.
 * <p>
 * It keeps its own monitor and calls nothing that waits: it is asked under the monitor of the account and under the lock of the scheduler.
 */
final class GameHeap {
	/** No collection has ended yet, or none since {@link #forget}. */
	static final long UNKNOWN = Long.MAX_VALUE;

	private static final class Share {
		/** What a workspace certainly holds, and the least of it since the last collection: its owner can have let go of the rest before that. */
		long now, then;
	}

	private record Found(HeapCeiling.Left left, boolean freesNewObjects) {}

	private final HeapCeiling.Collections collections;
	/** The number of the last run of each collector that has been looked at. */
	private final long[] seen;
	private final Map<Object, Share> shares = new IdentityHashMap<>();
	/** The heap in use right after the collection that counts; negative when there is none. */
	private long usedBytes = -1L;
	/** How many collections have ended, and the number of the one that counts. */
	private long ended, counted;

	GameHeap(HeapCeiling.Collections collections) {
		this.collections = Objects.requireNonNull(collections);
		this.seen = new long[collections.completed().length];
	}

	/** Whether the JVM tells of its collections at all. */
	boolean observed() { return this.seen.length > 0; }

	/** Grows with each collection that has ended. */
	synchronized long collections() {
		look();
		return this.ended;
	}

	/** The number of the collection that counts, among those of {@link #collections}. */
	synchronized long counted() {
		look();
		return this.counted;
	}

	/** The heap in use right after that collection, whoever held it, in bytes; {@link #UNKNOWN} when there is none. */
	synchronized long usedBytes() {
		look();
		return this.usedBytes < 0L ? UNKNOWN : this.usedBytes;
	}

	/** The owner of a workspace certainly holds this many bytes from now on; 0 when it has closed the workspace. */
	synchronized void holds(Object workspace, long bytes) {
		look();
		if (bytes == 0L) {
			this.shares.remove(workspace);
			return;
		}
		var share = this.shares.computeIfAbsent(workspace, opened -> new Share());
		share.now = bytes;
		share.then = Math.min(share.then, bytes);
	}

	/**
	 * @param workspace whose owner asks; null for a request that holds nothing
	 * @param heldBytes what that owner certainly holds at this moment, which it may not have told yet
	 * @return bytes of the last collection, {@link #UNKNOWN} when nothing is known
	 */
	synchronized long mostBytes(@Nullable Object workspace, long heldBytes) {
		look();
		if (this.usedBytes < 0L) return UNKNOWN;
		long held = 0L;
		for (var share : this.shares.entrySet()) held += share.getKey() == workspace ? Math.min(share.getValue().then, heldBytes) : share.getValue().then;
		return Math.max(0L, this.usedBytes - held);
	}

	/** Another world opens, or the last one has closed: what the game held until now says nothing about the next. */
	synchronized void forget() {
		look();
		this.usedBytes = -1L;
	}

	private void look() {
		long[] completed = this.collections.completed();
		Found[] found = null;
		for (int i = 0; i < completed.length; i++) {
			if (completed[i] <= this.seen[i]) continue;
			var left = this.collections.last(i);
			if (left == null) this.seen[i] = completed[i];
			// The count can be ahead of the report by a moment. The next look finds it then.
			if (left == null || left.run() <= this.seen[i]) continue;
			this.seen[i] = left.run();
			if (found == null) found = new Found[completed.length];
			found[i] = new Found(left, this.collections.freesNewObjects(i));
		}
		if (found == null) return;
		Arrays.stream(found).filter(Objects::nonNull).sorted(Comparator.comparingLong(one -> one.left.endMillis())).forEach(this::take);
	}

	private void take(Found found) {
		this.ended++;
		long now = 0L, then = 0L;
		for (var share : this.shares.values()) {
			now += share.now;
			then += share.then;
		}
		// The pause of a marking counts new garbage as well. It shows something only when the figure falls all the same.
		if (!found.freesNewObjects && this.usedBytes >= 0L && found.left.usedBytes() - now >= this.usedBytes - then) return;
		this.usedBytes = found.left.usedBytes();
		this.counted = this.ended;
		for (var share : this.shares.values()) share.then = share.now;
	}
}
