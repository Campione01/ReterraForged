package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay.ReadLease;

/**
 * World-aligned pages addressed by two ints, created on demand. A read takes no lock and allocates nothing:
 * the table is an open-addressing array of immutable slots, written under the monitor and published by a volatile write; a
 * reader that misses a slot written a moment ago finds it under the monitor. Bounded tables retire the oldest unpinned pages.
 */
final class SparsePages<P> {
	@FunctionalInterface
	interface Factory<P> {
		P create(int pageX, int pageZ);
	}

	private record Slot<P>(int x, int z, P page) {
	}

	private volatile Slot<P>[] table = newTable(64);
	private int size;
	private final int limit;
	private final @Nullable ArrayDeque<Slot<P>> order;
	private final Map<Long, Integer> pins = new HashMap<>();

	SparsePages() {
		this(Integer.MAX_VALUE);
	}

	SparsePages(int limit) {
		if (limit < 1) throw new IllegalArgumentException("At least one page must remain resident");
		this.limit = limit;
		this.order = limit < Integer.MAX_VALUE ? new ArrayDeque<>() : null;
	}

	@SuppressWarnings("unchecked")
	private static <P> Slot<P>[] newTable(int length) {
		return (Slot<P>[]) new Slot<?>[length];
	}

	private static int hash(int x, int z) {
		int h = x * 0x9E3779B1 + z * 0x85EBCA77;
		return h ^ (h >>> 15);
	}

	@Nullable
	P get(int pageX, int pageZ) {
		Slot<P>[] table = this.table;
		int mask = table.length - 1;
		for (int i = hash(pageX, pageZ) & mask;; i = (i + 1) & mask) {
			Slot<P> slot = table[i];
			if (slot == null) {
				return null;
			}
			if (slot.x == pageX && slot.z == pageZ) {
				return slot.page;
			}
		}
	}

	/** The page, created by the factory when absent; the factory runs under the monitor and must be cheap. */
	P getOrCreate(int pageX, int pageZ, Factory<P> factory) {
		P found = this.get(pageX, pageZ);
		if (found != null) {
			return found;
		}
		synchronized (this) {
			found = this.get(pageX, pageZ);
			if (found != null) {
				return found;
			}
			P created = factory.create(pageX, pageZ);
			Slot<P>[] table = this.table;
			if ((this.size + 1) * 2 > table.length) {
				Slot<P>[] grown = newTable(table.length * 2);
				for (Slot<P> slot : table) {
					if (slot != null) {
						insert(grown, slot);
					}
				}
				table = grown;
			}
			var slot = new Slot<>(pageX, pageZ, created);
			insert(table, slot);
			this.size++;
			this.table = table;
			if (this.order != null) {
				this.order.addLast(slot);
				this.trim();
			}
			return created;
		}
	}

	/** Retain the named range, including pages which are created after acquisition. */
	synchronized ReadLease retain(int minPageX, int minPageZ, int maxPageX, int maxPageZ) {
		if (this.order == null) return ReadLease.NONE;
		for (int z = minPageZ; z <= maxPageZ; z++) {
			for (int x = minPageX; x <= maxPageX; x++) this.pins.merge(key(x, z), 1, Integer::sum);
		}
		return new ReadLease() {
			private boolean released;

			@Override
			public void close() {
				synchronized (SparsePages.this) {
					if (this.released) return;
					this.released = true;
					for (int z = minPageZ; z <= maxPageZ; z++) {
						for (int x = minPageX; x <= maxPageX; x++) {
							pins.computeIfPresent(key(x, z), (ignored, count) -> count == 1 ? null : count - 1);
						}
					}
					trim();
				}
			}
		};
	}

	private static long key(int x, int z) {
		return (long) x << 32 | z & 0xffffffffL;
	}

	private void trim() {
		if (this.order == null || this.size <= this.limit) return;
		int remaining = this.size;
		var iterator = this.order.iterator();
		while (remaining > this.limit && iterator.hasNext()) {
			var old = iterator.next();
			if (!this.pins.containsKey(key(old.x, old.z))) {
				iterator.remove();
				remaining--;
			}
		}
		if (remaining == this.size) return;
		int capacity = 64;
		while (remaining * 2 > capacity) capacity *= 2;
		Slot<P>[] replacement = newTable(capacity);
		for (var kept : this.order) insert(replacement, kept);
		this.size = remaining;
		this.table = replacement;
	}

	synchronized int size() {
		return this.size;
	}

	private static <P> void insert(Slot<P>[] table, Slot<P> slot) {
		int mask = table.length - 1;
		int i = hash(slot.x, slot.z) & mask;
		while (table[i] != null) {
			i = (i + 1) & mask;
		}
		table[i] = slot;
	}
}
