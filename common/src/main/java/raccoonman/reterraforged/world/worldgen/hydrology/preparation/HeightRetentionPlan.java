package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.HashMap;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

/** Union of future interests. A set bit requests retention, never permission to read a value. */
final class HeightRetentionPlan {
	private final Map<RawHeightKey, long[]> wanted = new HashMap<>();
	private final int limit;
	private boolean frozen;

	HeightRetentionPlan(int pageLimit) {
		this.limit = pageLimit;
	}

	boolean requireRaw(SurfaceView.Key source, int x, int z) {
		return this.require(SurfaceView.Layer.RAW, source, x, z);
	}

	boolean requireFiltered(SurfaceView.Key source, int x, int z) {
		return this.require(SurfaceView.Layer.FILTERED, source, x, z);
	}

	boolean requirePublicationBase(SurfaceView.Key source, int x, int z) {
		return this.require(SurfaceView.Layer.PUBLICATION_BASE, source, x, z);
	}

	private boolean require(SurfaceView.Layer layer, SurfaceView.Key source, int x, int z) {
		if (this.frozen) throw new IllegalStateException("Height demand already frozen");
		if (source.layer() != layer) throw new IllegalArgumentException("Different retention layer");
		var key = RawHeightKey.of(source, RawHeightKey.address(x, z));
		long[] mask = this.wanted.get(key);
		if (mask == null) {
			if (this.wanted.size() >= this.limit) return false;
			mask = new long[RawHeightKey.COLUMNS / Long.SIZE];
			this.wanted.put(key, mask);
		}
		int i = RawHeightKey.index(x, z);
		mask[i >>> 6] |= 1L << i;
		return true;
	}

	HeightRetentionPlan freeze() {
		this.frozen = true;
		return this;
	}

	/** The columns wanted of one page, a bit per {@link RawHeightKey#index}, or null when nobody asked for it. Lent: read it only. */
	@Nullable long[] page(SurfaceView.Key source, long address) {
		if (!this.frozen) throw new IllegalStateException("Incomplete height demand");
		return this.wanted.get(RawHeightKey.of(source, address));
	}

	boolean wants(SurfaceView.Key source, int x, int z) {
		long[] mask = this.page(source, RawHeightKey.address(x, z));
		int i = RawHeightKey.index(x, z);
		return mask != null && (mask[i >>> 6] & (1L << i)) != 0;
	}

	// One 128-byte bitmap plus aligned array, immutable key, hash entry and table share.
	long retainedBytes() { return 512L + 384L * this.wanted.size(); }
}
