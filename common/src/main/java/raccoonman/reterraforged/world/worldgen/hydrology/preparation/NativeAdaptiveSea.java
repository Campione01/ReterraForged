package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.function.IntBinaryOperator;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Finds registered sea pins for actual coast contacts, using only cardinal submerged paths. */
final class NativeAdaptiveSea {
	private static final int PAGE = 64, CACHE_PAGES = 32, MAX_HALO = 256;
	private static final int MAX_WIDTH = PAGE + 2 * MAX_HALO;

	private final Bounds frame;
	private final NativeAdaptiveCoverage coverage;
	private final IntBinaryOperator pins;
	private final SolveControl control;
	private final int firstHalo;
	private final LinkedHashMap<Long, Page> pages = new LinkedHashMap<>(16, 0.75f, true);
	private int[] labels, distance, escape, queue;
	private int tail;

	static long estimatedBytes() {
		return 16L * MAX_WIDTH * MAX_WIDTH + (CACHE_PAGES + 1L) * (4L * PAGE * PAGE + 160L);
	}

	NativeAdaptiveSea(Bounds frame, NativeAdaptiveCoverage coverage, IntBinaryOperator pins, SolveControl control, int spacing) {
		this.frame = frame;
		this.coverage = coverage;
		this.pins = pins;
		this.control = control;
		this.firstHalo = Math.min(MAX_HALO, Math.max(16, 2 * spacing));
	}

	int pinAt(int x, int z) {
		if (!this.coverage.touchesOwned(x, z)) return 0;
		int direct = this.pins.applyAsInt(x, z);
		if (direct != 0) return direct;
		int px = Math.floorDiv(x, PAGE) * PAGE, pz = Math.floorDiv(z, PAGE) * PAGE;
		long key = (long) px << 32 | Integer.toUnsignedLong(pz);
		Page page = this.pages.get(key);
		if (page == null) {
			page = new Page(new Bounds(Math.max(this.frame.x0(), px), Math.max(this.frame.z0(), pz),
				(int) Math.min(this.frame.x1(), (long) px + PAGE), (int) Math.min(this.frame.z1(), (long) pz + PAGE)));
			if (!this.find(page, this.firstHalo) && (this.firstHalo == MAX_HALO || !this.find(page, MAX_HALO))) {
				int at = page.unresolved();
				throw new Refusal(Reason.UNCERTIFIED_TERMINAL,
					"sea pin reach is uncertified at " + page.x(at) + ", " + page.z(at) + " within " + MAX_HALO + " blocks");
			}
			if (this.pages.size() == CACHE_PAGES) this.pages.pollFirstEntry();
			this.pages.put(key, page);
		}
		return page.registrations[page.at(x, z)];
	}

	private boolean find(Page page, int halo) {
		this.control.check();
		Bounds inner = page.bounds;
		Bounds outer = new Bounds(
			(int) Math.max(this.frame.x0(), (long) inner.x0() - halo),
			(int) Math.max(this.frame.z0(), (long) inner.z0() - halo),
			(int) Math.min(this.frame.x1(), (long) inner.x1() + halo),
			(int) Math.min(this.frame.z1(), (long) inner.z1() + halo));
		int width = outer.x1() - outer.x0(), size = Math.toIntExact(outer.area());
		if (this.queue == null) {
			int capacity = MAX_WIDTH * MAX_WIDTH;
			this.labels = new int[capacity];
			this.distance = new int[capacity];
			this.escape = new int[capacity];
			this.queue = new int[capacity];
		}
		this.tail = 0;
		for (int z = outer.z0(); z < outer.z1(); z++) {
			this.control.check();
			int row = (z - outer.z0()) * width;
			this.coverage.fillSeaRow(outer.x0(), outer.x1(), z, this.labels, row);
			for (int col = 0; col < width; col++) {
				int at = row + col;
				if (this.labels[at] != 0) continue;
				int pin = this.pins.applyAsInt(outer.x0() + col, z);
				if (pin == 0) continue;
				this.labels[at] = pin;
				this.distance[at] = 0;
				this.queue[this.tail++] = at;
			}
		}
		// Equal cardinal distances retain the signed row-major order of the real pins.
		this.flood(width, size, false);

		boolean escapes = false;
		for (int i = 0; i < page.registrations.length; i++) {
			int x = page.x(i), z = page.z(i);
			int at = (z - outer.z0()) * width + x - outer.x0();
			if (this.labels[at] < 0 || !this.touchesOther(at, width, size) || !this.coverage.touchesOwned(x, z)) continue;
			int unobserved = this.firstStepOutside(outer, x, z);
			if (this.labels[at] > 0 && this.distance[at] < unobserved) {
				page.registrations[i] = this.labels[at];
			} else {
				page.registrations[i] = -1;
				escapes = true;
			}
		}
		if (!escapes) return true;

		this.tail = 0;
		Arrays.fill(this.escape, 0, size, 0);
		// Optimistic escape: even an unseen column immediately beyond the window could contain a legal pin.
		for (int col = 0; col < width; col++) {
			if (outer.z0() != this.frame.z0()) this.seedEscape(col);
			if (outer.z1() != this.frame.z1()) this.seedEscape(size - width + col);
		}
		for (int row = 0; row < size; row += width) {
			if (outer.x0() != this.frame.x0()) this.seedEscape(row);
			if (outer.x1() != this.frame.x1()) this.seedEscape(row + width - 1);
		}
		this.flood(width, size, true);
		boolean complete = true;
		for (int i = 0; i < page.registrations.length; i++) {
			if (page.registrations[i] >= 0) continue;
			int at = (page.z(i) - outer.z0()) * width + page.x(i) - outer.x0();
			if (this.escape[at] == 0 || this.labels[at] > 0 && this.distance[at] < this.escape[at]) {
				page.registrations[i] = this.labels[at];
			} else {
				complete = false;
			}
		}
		return complete;
	}

	/** Whether a column that is not sea lies around this one. The window ends beside a page only where the frame does. */
	private boolean touchesOther(int at, int width, int size) {
		int col = at % width, first = Math.max(0, col - 1), last = Math.min(width - 1, col + 1);
		for (int row = Math.max(0, at - col - width); row <= Math.min(size - width, at - col + width); row += width) {
			for (int i = first; i <= last; i++) if (this.labels[row + i] < 0) return true;
		}
		return false;
	}

	private int firstStepOutside(Bounds window, int x, int z) {
		int steps = Integer.MAX_VALUE;
		if (window.x0() != this.frame.x0()) steps = Math.min(steps, x - window.x0() + 1);
		if (window.z0() != this.frame.z0()) steps = Math.min(steps, z - window.z0() + 1);
		if (window.x1() != this.frame.x1()) steps = Math.min(steps, window.x1() - x);
		if (window.z1() != this.frame.z1()) steps = Math.min(steps, window.z1() - z);
		return steps;
	}

	private void seedEscape(int at) {
		if (this.labels[at] < 0 || this.escape[at] != 0) return;
		this.escape[at] = 1;
		this.queue[this.tail++] = at;
	}

	private void flood(int width, int size, boolean escaping) {
		for (int head = 0; head < this.tail; head++) {
			if ((head & 0xfff) == 0) this.control.check();
			int at = this.queue[head], col = at % width;
			if (col > 0) this.visit(at, at - 1, escaping);
			if (col < width - 1) this.visit(at, at + 1, escaping);
			if (at >= width) this.visit(at, at - width, escaping);
			if (at < size - width) this.visit(at, at + width, escaping);
		}
	}

	private void visit(int from, int to, boolean escaping) {
		if (escaping) {
			if (this.labels[to] < 0 || this.escape[to] != 0) return;
			this.escape[to] = this.escape[from] + 1;
		} else {
			if (this.labels[to] != 0) return;
			this.labels[to] = this.labels[from];
			this.distance[to] = this.distance[from] + 1;
		}
		this.queue[this.tail++] = to;
	}

	private static final class Page {
		private final Bounds bounds;
		private final int width;
		private final int[] registrations;

		Page(Bounds bounds) {
			this.bounds = bounds;
			this.width = bounds.x1() - bounds.x0();
			this.registrations = new int[Math.toIntExact(bounds.area())];
		}

		int at(int x, int z) { return (z - this.bounds.z0()) * this.width + x - this.bounds.x0(); }
		int x(int at) { return this.bounds.x0() + at % this.width; }
		int z(int at) { return this.bounds.z0() + at / this.width; }

		int unresolved() {
			for (int i = 0; i < this.registrations.length; i++) if (this.registrations[i] < 0) return i;
			throw new IllegalStateException("missing unresolved coastal contact");
		}
	}
}
