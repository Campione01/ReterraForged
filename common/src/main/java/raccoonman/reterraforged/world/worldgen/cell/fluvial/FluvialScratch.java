package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** The frame or lookup owns the samples. No worker keeps the world alive. */
public final class FluvialScratch {
	private static final int SLOTS = 32;
	private final AtomicReferenceArray<Entry> samples = new AtomicReferenceArray<>(SLOTS);

	public Object get(FluvialOverlay overlay) {
		Thread current = Thread.currentThread();
		int first = (int) current.threadId() & (SLOTS - 1);
		for (int i = 0; i < SLOTS; i++) {
			int slot = (first + i) & (SLOTS - 1);
			Entry entry = this.samples.getAcquire(slot);
			if (entry != null && entry.refersTo(current)) return entry.scratch;
			if (entry == null || entry.refersTo(null)) {
				Object scratch = overlay.newScratch();
				this.samples.setRelease(slot, new Entry(current, scratch));
				return scratch;
			}
		}
		// Eviction drops a reference only. Each sample stays exclusive to its original thread.
		Object scratch = overlay.newScratch();
		this.samples.setRelease(first, new Entry(current, scratch));
		return scratch;
	}

	private static final class Entry extends WeakReference<Thread> {
		final Object scratch;

		Entry(Thread owner, Object scratch) {
			super(owner);
			this.scratch = scratch;
		}
	}
}
