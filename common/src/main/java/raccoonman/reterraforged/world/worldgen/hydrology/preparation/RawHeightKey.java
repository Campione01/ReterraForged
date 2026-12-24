package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeightColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

/** Content identity, separate from the borrower's epoch and the resident slot generation.
 * A 256-square world frame contains eight by eight of these 32-square pages. */
record RawHeightKey(ChangeSet.Terrain terrain, @Nullable SurfaceView.Key derived, long address) {
	static final int EDGE = HeightColumns.PAGE;
	static final int COLUMNS = EDGE * EDGE;

	// Signed Z, then signed X. An address is never a sentinel, including at the origin.
	static long address(int x, int z) {
		return ((long) Math.floorDiv(z, EDGE) << 32)
			| Integer.toUnsignedLong(Math.floorDiv(x, EDGE) ^ Integer.MIN_VALUE);
	}

	// Long.hashCode alone folds two nearby axes by XOR (every diagonal
	// page would collide). These odd multiplies and xor shifts permute all
	// 64 bits, so the measured history can also use the result as a key.
	static long mixed(long address) {
		long x = (address ^ (address >>> 30)) * 0xbf58476d1ce4e5b9L;
		x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
		return x ^ (x >>> 31);
	}

	@Override public int hashCode() {
		// One raw recipe per pool. Equality still checks the complete identity.
		int hash = Long.hashCode(mixed(this.address));
		return this.raw() ? hash : 31 * hash + this.derived.hashCode();
	}

	static int index(int x, int z) {
		return Math.floorMod(z, EDGE) * EDGE + Math.floorMod(x, EDGE);
	}

	static Bounds bounds(long address) {
		int x = Math.multiplyExact((int) address ^ Integer.MIN_VALUE, EDGE);
		int z = Math.multiplyExact((int) (address >> 32), EDGE);
		return new Bounds(x, z, Math.addExact(x, EDGE), Math.addExact(z, EDGE));
	}

	static RawHeightKey of(SurfaceView.Key source, long address) {
		var layer = source.layer();
		if (layer != SurfaceView.Layer.RAW && layer != SurfaceView.Layer.FILTERED
				&& layer != SurfaceView.Layer.PUBLICATION_BASE) {
			throw new IllegalArgumentException("Not a retained height layer");
		}
		return new RawHeightKey(source.revision().identity().terrain(),
			layer == SurfaceView.Layer.RAW ? null : source, address);
	}

	boolean raw() { return this.derived == null; }
	boolean wide() { return !this.raw() && this.derived.unit() == SurfaceView.Unit.BLOCKS_DOUBLE; }
}
