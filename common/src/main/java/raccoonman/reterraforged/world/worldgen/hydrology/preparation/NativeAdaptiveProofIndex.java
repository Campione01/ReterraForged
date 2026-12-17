package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;

/** Bounded facts from completed local floods, addressed by the whole world-aligned support and its root. */
final class NativeAdaptiveProofIndex {
	private static final int SHIFT = 10, PAGE = 1 << SHIFT;
	private final Grid[] grids;
	private final boolean heights;
	private final long directories, capacity;
	private long bytes;

	/** A base index stores the certified root only. An epoch index also stores its exact working elevation. */
	NativeAdaptiveProofIndex(Bounds frame, Profile profile, long budget, boolean heights) {
		this.heights = heights;
		this.grids = new Grid[]{new Grid(frame, profile.thalweg(), heights), new Grid(frame, profile.middle(), heights),
			new Grid(frame, profile.coarse(), heights)};
		long directories = 256, full = 0;
		for (Grid grid : this.grids) {
			directories += 32L + 8L * grid.pageCount();
			full += grid.size * (long) grid.stride + 40L * grid.pageCount();
		}
		if (full == 0 || directories >= budget) {
			this.capacity = this.directories = 0;
			return;
		}
		this.bytes = this.directories = directories;
		this.capacity = Math.min(budget, directories + full);
		for (Grid grid : this.grids) grid.pages = new byte[grid.pageCount()][];
	}

	long capacity() { return this.capacity; }

	Sample workingSample(Leaf leaf) {
		float height = this.get(leaf.bounds(), leaf.site().x(), leaf.site().z());
		return Float.isNaN(height) ? null : new Sample(height, leaf.site().base().runoff());
	}

	/** The immutable leaf can supply the aggregate only when this complete epoch proof reproduced its exact bits. */
	void rememberSample(Leaf leaf, Sample proven) {
		if (Double.doubleToRawLongBits(proven.runoff()) == Double.doubleToRawLongBits(leaf.site().base().runoff())) {
			this.put(leaf.bounds(), leaf.site().x(), leaf.site().z(), proven.elevation());
		}
	}

	void clear() {
		if (this.capacity == 0) return;
		for (Grid grid : this.grids) Arrays.fill(grid.pages, null);
		this.bytes = this.directories;
	}

	/** NaN is absent. A present base certificate returns zero, and a working certificate returns its elevation. */
	float get(Bounds bounds, int x, int z) {
		Grid grid = this.grid(bounds);
		if (grid == null || !bounds.contains(x, z)) return Float.NaN;
		int slot = grid.slot(bounds);
		if (slot < 0) return Float.NaN;
		byte[] page = grid.pages[slot >>> SHIFT];
		if (page == null) return Float.NaN;
		int at = (slot & (PAGE - 1)) * grid.stride;
		int token = read(page, at, grid.rootBytes);
		if (!grid.matches(token, bounds, x, z)) return Float.NaN;
		return this.heights ? Float.intBitsToFloat(read(page, at + grid.rootBytes, Float.BYTES)) : 0f;
	}

	int grade(Bounds bounds, int x, int z) {
		Grid grid = this.grid(bounds);
		if (grid == null || this.heights || !bounds.contains(x, z)) return 0;
		int slot = grid.slot(bounds);
		if (slot < 0) return 0;
		byte[] page = grid.pages[slot >>> SHIFT];
		if (page == null) return 0;
		int token = read(page, (slot & (PAGE - 1)) * grid.stride, grid.rootBytes);
		return grid.matches(token, bounds, x, z) ? (token - 1) / (grid.side * grid.side) : 0;
	}

	void putRaw(Bounds bounds, NativeAdaptivePasses.Proof proof) {
		this.put(bounds, proof.x(), proof.z(), 0f, proof.grade());
	}

	void put(Bounds bounds, int x, int z, float elevation) {
		this.put(bounds, x, z, elevation, 0);
	}

	private void put(Bounds bounds, int x, int z, float elevation, int grade) {
		Grid grid = this.grid(bounds);
		if (grid == null || !bounds.contains(x, z)) return;
		int slot = grid.slot(bounds);
		if (slot < 0) return;
		int number = slot >>> SHIFT;
		byte[] page = grid.pages[number];
		if (page == null) {
			int length = Math.min(PAGE, grid.size - (number << SHIFT)) * grid.stride;
			long cost = 32L + ((length + 7) & ~7);
			if (this.bytes + cost > this.capacity) return;
			this.bytes += cost;
			page = grid.pages[number] = new byte[length];
		}
		int at = (slot & (PAGE - 1)) * grid.stride;
		// Unused token values carry the certificate without displacing one root, page or proof-cache byte.
		int cells = grid.side * grid.side;
		int maxGrade = ((1 << (8 * grid.rootBytes)) - 1) / cells - 1;
		write(page, at, grid.rootBytes, grid.root(bounds, x, z) + Math.min(grade, maxGrade) * cells);
		if (this.heights) write(page, at + grid.rootBytes, Float.BYTES, Float.floatToRawIntBits(elevation));
	}

	private Grid grid(Bounds bounds) {
		if (this.capacity == 0) return null;
		int width = bounds.x1() - bounds.x0();
		if (bounds.z1() - bounds.z0() != width) return null;
		for (Grid grid : this.grids) if (grid.side == width) return grid;
		return null;
	}

	private static int read(byte[] page, int at, int count) {
		int value = 0;
		for (int i = 0; i < count; i++) value |= (page[at + i] & 0xff) << (8 * i);
		return value;
	}

	private static void write(byte[] page, int at, int count, int value) {
		for (int i = 0; i < count; i++) page[at + i] = (byte) (value >>> (8 * i));
	}

	private static final class Grid {
		final int side, rootBytes, stride, firstX, firstZ, across, down, size;
		byte[][] pages;

		Grid(Bounds frame, int side, boolean heights) {
			this.side = side;
			this.rootBytes = side <= 8 ? 1 : side <= 128 ? 2 : 3;
			this.stride = this.rootBytes + (heights ? Float.BYTES : 0);
			this.firstX = Math.ceilDiv(frame.x0(), side);
			this.firstZ = Math.ceilDiv(frame.z0(), side);
			this.across = Math.max(0, Math.floorDiv(frame.x1(), side) - this.firstX);
			this.down = Math.max(0, Math.floorDiv(frame.z1(), side) - this.firstZ);
			this.size = Math.multiplyExact(this.across, this.down);
		}

		int pageCount() { return Math.ceilDiv(this.size, PAGE); }

		int slot(Bounds bounds) {
			if (bounds.x0() % this.side != 0 || bounds.z0() % this.side != 0) return -1;
			int col = bounds.x0() / this.side - this.firstX, row = bounds.z0() / this.side - this.firstZ;
			return col < 0 || col >= this.across || row < 0 || row >= this.down ? -1 : row * this.across + col;
		}

		int root(Bounds bounds, int x, int z) { return 1 + (z - bounds.z0()) * this.side + x - bounds.x0(); }
		boolean matches(int token, Bounds bounds, int x, int z) {
			return token != 0 && (token - 1) % (this.side * this.side) == root(bounds, x, z) - 1;
		}
	}
}
