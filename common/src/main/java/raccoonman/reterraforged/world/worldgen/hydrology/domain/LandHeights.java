package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * A single preparation's handoff from the discovery pool to its lattice. Only exact LAND
 * heights have their final shore shape. A page keeps just one continent; misses are sampled.
 * Only complete pages are visible. The first lattice reader seals the directory, so neither
 * ongoing world lookups nor workers not yet drained can change it under a reader.
 */
public final class LandHeights {
	// 28 MiB of floats. Directory, headers and in-flight pages fit in the remaining 4 MiB.
	// Beyond the first four million sites favour the wider lattice's even rows and columns.
	private static final int DENSE = 4096, LIMIT = 16384;
	private static final int STEP = GeodesicLandRegion.FINE_SPACING;
	private static final int SPAN = LandGrid.SIDE * STEP;
	private final Long2ObjectOpenHashMap<Page> pages = new Long2ObjectOpenHashMap<>();

	private boolean sealed;
	private int reserved;

	synchronized @Nullable Page page() {
		if (this.sealed || this.reserved == LIMIT) return null;
		return new Page(this.reserved++ < DENSE ? 0 : 1);
	}

	synchronized void publish(int tx, int tz, Page page) {
		if (!this.sealed && page.started) this.pages.put(HydrologyDomainDescriptor.pack(tx, tz), page);
	}

	public synchronized Reader reader() {
		this.sealed = true;
		return new Reader();
	}

	public final class Reader {
		private long key = Long.MIN_VALUE;
		private Page page;

		/** A zero result is a miss. Only a hit establishes a river key. */
		public float height(int x, int z) {
			if (((x | z) & (STEP - 1)) != 0) return 0;
			long tile = HydrologyDomainDescriptor.pack(Math.floorDiv(x, SPAN), Math.floorDiv(z, SPAN));
			if (this.key != tile) {
				this.page = pages.get(tile);
				this.key = tile;
			}
			if (this.page == null || ((x | z) & this.page.skip) != 0) return 0;
			return this.page.values[this.page.index(x, z)];
		}

		public long riverMap() { return this.page.river; }
	}

	static final class Page {
		private final int shift, skip;
		private final float[] values;
		private boolean started;
		private long river;

		Page(int shift) {
			this.shift = shift;
			this.skip = shift * STEP;
			this.values = new float[LandGrid.SIDE * LandGrid.SIDE >> (2 * shift)];
		}

		int index(int x, int z) {
			int row = (z & (SPAN - 1)) / STEP >> this.shift;
			int column = (x & (SPAN - 1)) / STEP >> this.shift;
			return (row << (LandGrid.SHIFT - this.shift)) + column;
		}

		void put(int x, int z, float height, int cx, int cz) {
			if (((x | z) & this.skip) != 0) return;
			long key = HydrologyDomainDescriptor.pack(cx, cz);
			if (!this.started) {
				this.river = key;
				this.started = true;
			}
			if (this.river == key) this.values[index(x, z)] = height;
		}
	}
}
