package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;

/**
 * The resolver's two cardinal paths from every column of a census tile to its nearest fine anchor, a row of columns at a time.
 * Both ends of a path are LAND by other knowledge; only the columns between them are looked at.
 */
final class CensusDryPaths {
	/** No path to a nearest anchor leaves its tile by more columns or rows. */
	static final int MARGIN = GeodesicLandRegion.FINE_SPACING / 2;
	private static final int FINE = GeodesicLandRegion.FINE_SPACING, SIDE = NativeCensusTile.SIDE;

	/** Entry j is the row z0 - MARGIN + j, bit k its column x0 - MARGIN + k: set for LAND, clear for everything else. */
	final long[] land = new long[SIDE + 2 * MARGIN];
	/** Entry j is the tile's row z0 + j, bit i its column x0 + i: set when one of the two paths crosses only LAND. */
	final int[] dry = new int[SIDE];

	/** Beside the last anchor before the end of the world, columns farther than half a spacing can stay clear. */
	void trace(int x0, int z0, int x1, int z1) {
		int west = NativeAdaptiveTerrain.aligned(x0) - x0 + MARGIN, east = NativeAdaptiveTerrain.aligned(x1 - 1) - x0 + MARGIN;
		int north = NativeAdaptiveTerrain.aligned(z0) - z0 + MARGIN, south = NativeAdaptiveTerrain.aligned(z1 - 1) - z0 + MARGIN;
		int end = MARGIN + z1 - z0;
		int left = Math.min(west, MARGIN), right = Math.max(east, MARGIN + x1 - x0 - 1);
		long open = -1L;
		for (int row = Math.min(north, MARGIN); row <= Math.max(south, end - 1); row++) open &= this.land[row];
		long hull = -1L >>> 63 - (right - left) << left;
		if ((open & hull) == hull) {
			Arrays.fill(this.dry, -1);
			return;
		}
		Arrays.fill(this.dry, 0);
		long anchors = 0;
		for (int x = west; x <= east; x += FINE) anchors |= 1L << x;
		for (int anchor = north; anchor <= south; anchor += FINE) {
			long level = reach(this.land[anchor], anchors);
			if (anchor >= MARGIN && anchor < end) this.dry[anchor - MARGIN] = (int) (level >>> MARGIN);
			this.leave(anchor, -1, Math.max(MARGIN, anchor - MARGIN + 1), level, anchors);
			this.leave(anchor, 1, Math.min(end - 1, anchor + MARGIN), level, anchors);
		}
	}

	private void leave(int anchor, int step, int last, long level, long anchors) {
		// The columns that are LAND in every row between the anchor's and this one.
		long between = -1L;
		for (int row = anchor + step; (last - row) * step >= 0; row += step) {
			long here = this.land[row];
			if (row >= MARGIN && row < MARGIN + SIDE) {
				this.dry[row - MARGIN] = (int) ((level & between | reach(here, anchors & between & here)) >>> MARGIN);
			}
			between &= here;
		}
	}

	/** The columns that an anchor owns and reaches over open ones: seven to its west and eight to its east. */
	private static long reach(long open, long from) {
		long east = from, west = from, path = open;
		east |= path & east << 1;
		path &= path << 1;
		east |= path & east << 2;
		path &= path << 2;
		east |= path & east << 4;
		east |= open & east << 1;
		path = open;
		west |= path & west >>> 1;
		path &= path >>> 1;
		west |= path & west >>> 2;
		path &= path >>> 2;
		west |= path & west >>> 4;
		return east | west;
	}
}
