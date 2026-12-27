package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveSamplingRows;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/**
 * The columns of a tile at the coast that have an exact local placement although the tile as a whole is not certified. The height
 * of such a column depends on the native heights and marks within the active filter radius only. So it is exact if
 * all of these columns belong to the island or to the sea and the stored reader decides those of the island. Coordinator only:
 * the last tiles are kept, any other is certified again.
 */
final class CoastColumns {
	private static final int SLOTS = 64;
	private final int halo;
	private static final byte LAND = 1, SEA = 2;

	interface Reader {
		/** Whether the stored overlay decides this block column. */
		boolean owned(int x, int z);
	}

	private final AdaptiveSamplingRows census;
	private final Reader reader;
	/** The stored lattice. The census covers at least this. */
	private final Bounds frame;
	private final SolveControl control;
	private final int side, words;
	private final long[] keys = new long[SLOTS];
	/** Two masks of the tile's columns in row-major order, island and sea, or none for a tile without a certified column. */
	private final long[][] masks = new long[SLOTS][];
	private final boolean[] decided = new boolean[SLOTS];
	private final byte[] kinds;

	CoastColumns(AdaptiveSamplingRows census, Reader reader, Bounds frame, int side, SolveControl control) {
		this(census, reader, frame, side, control, LightPublicationBase.HALO);
	}

	CoastColumns(AdaptiveSamplingRows census, Reader reader, Bounds frame, int side, SolveControl control, int halo) {
		this.halo = halo;
		this.census = census;
		this.reader = reader;
		this.frame = frame;
		this.side = side;
		this.words = Math.ceilDiv(side * side, Long.SIZE);
		this.control = control;
		this.kinds = new byte[(side + 2 * halo) * (side + 2 * halo)];
	}

	static long bytes(int side) {
		return bytes(side, LightPublicationBase.HALO);
	}

	static long bytes(int side, int halo) {
		long wide = side + 2L * halo, masks = Lease.array(2L * Long.BYTES * Math.ceilDiv((long) side * side, Long.SIZE));
		// The last term is the scratch row of a tile while it is certified.
		return 256L + 2 * Lease.array(8L * SLOTS) + Lease.array(SLOTS) + Lease.array(wide * wide) + SLOTS * masks + Lease.array(4L * wide);
	}

	/** Whether any column of the tile can be read. */
	boolean any(int tileX, int tileZ) { return this.masks(tileX, tileZ) != null; }

	/** Whether the column belongs to the island and its placement is exact. */
	boolean land(int x, int z) { return this.holds(x, z, 0); }

	/** Whether the column is sea and its height is that of the ordinary placement. It never is a column of the publication. */
	boolean sea(int x, int z) { return this.holds(x, z, this.words); }

	private boolean holds(int x, int z, int first) {
		long[] masks = this.masks(Math.floorDiv(x, this.side), Math.floorDiv(z, this.side));
		int i = Math.floorMod(z, this.side) * this.side + Math.floorMod(x, this.side);
		return masks != null && (masks[first + (i >>> 6)] & 1L << i) != 0;
	}

	private long[] masks(int tileX, int tileZ) {
		long key = (long) tileX << 32 | Integer.toUnsignedLong(tileZ);
		int i = Long.hashCode(key) & (SLOTS - 1);
		if (!this.decided[i] || this.keys[i] != key) {
			this.decided[i] = false;
			this.masks[i] = null;
			this.masks[i] = this.certify(tileX * this.side, tileZ * this.side);
			this.keys[i] = key;
			this.decided[i] = true;
		}
		return this.masks[i];
	}

	private long[] certify(int left, int top) {
		int wide = this.side + 2 * halo, x0 = left - halo, z0 = top - halo;
		Arrays.fill(this.kinds, (byte) 0);
		int fromX = Math.max(x0, this.frame.x0()), toX = Math.min(x0 + wide, this.frame.x1());
		int fromZ = Math.max(z0, this.frame.z0()), toZ = Math.min(z0 + wide, this.frame.z1());
		if (fromX >= toX || fromZ >= toZ) return null;
		this.census.samplingRuns(new Bounds(fromX, fromZ, toX, toZ), (z, from, to, kind) -> {
			if (kind == Kind.OWNED) this.control.check();
			for (int x = from; x < to; x++) {
				this.kinds[(z - z0) * wide + x - x0] = kind == Kind.SEA ? SEA
					: kind == Kind.OWNED && this.reader.owned(x, z) ? LAND : 0;
			}
		});
		long[] masks = new long[2 * this.words];
		boolean any = false;
		int[] open = new int[wide];
		for (int z = 0; z < wide; z++) {
			int run = 0;
			for (int x = 0; x < wide; x++) {
				// Rows above that are known in this column, then such columns to the left.
				open[x] = this.kinds[z * wide + x] == 0 ? 0 : open[x] + 1;
				run = open[x] > 2 * halo ? run + 1 : 0;
				if (run <= 2 * halo) continue;
				int cx = x - 2 * halo, cz = z - 2 * halo, i = cz * this.side + cx;
				boolean land = this.kinds[(z - halo) * wide + x - halo] == LAND;
				if (!land && !this.reader.owned(left + cx, top + cz)) continue;
				masks[(land ? 0 : this.words) + (i >>> 6)] |= 1L << i;
				any = true;
			}
		}
		return any ? masks : null;
	}
}
