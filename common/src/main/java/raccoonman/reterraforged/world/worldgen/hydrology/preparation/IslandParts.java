package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.HashMap;
import java.util.Map;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;

/** One island, one grant. New and replaced pages overlap until the caller retires the old page. */
final class IslandParts implements BlockCompositionAssembly.Lease {
	@FunctionalInterface
	interface Charge {
		void update(String part, long capacity, long live);
	}

	private static final class Balance {
		long capacity, live;
	}

	private final Map<String, Balance> parts = new HashMap<>();
	private final Charge charge;
	private long total, allocated, peak;

	IslandParts(Charge charge) { this.charge = charge; }

	long bytes() { return this.total; }
	long live() { return this.allocated; }
	long peak() { return this.peak; }

	long bytes(String name) {
		var part = this.parts.get(name);
		return part == null ? 0 : part.capacity;
	}

	@Override public void reserveRequired(String name, long bytes) {
		if (bytes == 0) return;
		var part = this.parts.computeIfAbsent(name, ignored -> new Balance());
		change(name, part, Math.addExact(part.capacity, bytes), part.live);
	}

	@Override public void allocated(String name, long bytes) {
		if (bytes == 0) return;
		var part = this.parts.get(name);
		change(name, part, part.capacity, Math.addExact(part.live, bytes));
	}

	@Override public void retire(String name, long bytes) {
		if (bytes == 0) return;
		var part = this.parts.get(name);
		change(name, part, Math.subtractExact(part.capacity, bytes), Math.subtractExact(part.live, bytes));
	}

	/** An observer supplies an absolute working set, including resize overlap. */
	void window(String name, long bytes) {
		var part = this.parts.computeIfAbsent(name, ignored -> new Balance());
		change(name, part, bytes, 0);
	}

	private void change(String name, Balance part, long capacity, long live) {
		if (live < 0 || capacity < live) throw new IllegalStateException("Unfunded workspace " + name);
		long next = Math.addExact(this.total - part.capacity, capacity);
		long held = Math.addExact(this.allocated - part.live, live);
		if (next == this.total && held == this.allocated) return;
		this.charge.update(name, next, held);
		this.total = next;
		this.allocated = held;
		this.peak = Math.max(this.peak, next);
		part.capacity = capacity;
		part.live = live;
	}

	@Override public void transfer(String from, String to, long bytes) {
		if (bytes == 0) return;
		var old = this.parts.get(from);
		if (bytes < 0 || old == null || bytes > old.live) throw new IllegalStateException("Missing live part " + from);
		var next = this.parts.computeIfAbsent(to, ignored -> new Balance());
		old.capacity -= bytes;
		old.live -= bytes;
		next.capacity += bytes;
		next.live += bytes;
	}

	void clear() {
		this.parts.clear();
		this.total = this.allocated = 0;
	}
}
