package raccoonman.reterraforged.client.gui.screen.hydrology;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.client.gui.screen.presetconfig.UncomputedShade;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;

/**
 * The picture of one map tile, ARGB, sixteen texels to a 256-block sample so that sample edges stay crisp at every zoom and rivers
 * can be drawn finer than the samples. Painted once per change of the tile, its owners' states, its rivers or the selection, and
 * while it holds the selection, of the tiles beside it.
 */
final class HydrologyMapRaster {
	static final int TEXELS_PER_SAMPLE = 16;
	static final int SIZE = HydrologyLimits.TILE_SIDE * TEXELS_PER_SAMPLE;
	static final int BLOCKS_PER_TEXEL = HydrologyLimits.GRID_SPACING / TEXELS_PER_SAMPLE;
	// Width in texels of the line that rings the selected landmass.
	static final int SELECTION_EDGE = 2;
	// Unexplored ground shows a faint dot every fourth texel, so it does not read as sea or a hole.
	static final int UNKNOWN_DOT_PERIOD = 4;
	// The refusal's hatching and the damage's dots repeat every fourth texel, as the uncomputed hatching does.
	static final int MARK_PERIOD = 4;

	private HydrologyMapRaster() {
	}

	/** The loaded tiles beside one, null where none is: a landmass may run on into them across the seam. */
	record Around(@Nullable HydrologyMapTile west, @Nullable HydrologyMapTile east, @Nullable HydrologyMapTile north, @Nullable HydrologyMapTile south) {
		static final Around NONE = new Around(null, null, null, null);
	}

	static int[] paint(HydrologyMapTile tile, @Nullable HydrologyRiverTile river, @Nullable String selectedId) {
		return paint(tile, river, selectedId, Around.NONE);
	}

	static int[] paint(HydrologyMapTile tile, @Nullable HydrologyRiverTile river, @Nullable String selectedId, Around around) {
		int[] pixels = new int[SIZE * SIZE];
		int selected = FIRST_NONE;
		if (selectedId != null) {
			for (int i = 0; i < tile.owners().size(); i++) {
				if (tile.owners().get(i).id().equals(selectedId)) {
					selected = HydrologyMapTile.FIRST_OWNER + i;
				}
			}
		}
		int side = HydrologyLimits.TILE_SIDE;
		for (int sz = 0; sz < side; sz++) {
			for (int sx = 0; sx < side; sx++) {
				int sample = tile.sampleAt(sx, sz);
				for (int tz = sz * TEXELS_PER_SAMPLE; tz < (sz + 1) * TEXELS_PER_SAMPLE; tz++) {
					for (int tx = sx * TEXELS_PER_SAMPLE; tx < (sx + 1) * TEXELS_PER_SAMPLE; tx++) {
						pixels[tz * SIZE + tx] = texel(tile, sample, tx, tz);
					}
				}
			}
		}
		edges(tile, pixels, selected, selectedId, around);
		if (river != null) {
			for (HydrologyRiverTile.Segment segment : river.segments()) {
				line(pixels, segment);
			}
		}
		return pixels;
	}

	private static final int FIRST_NONE = -1;

	static int texel(HydrologyMapTile tile, int sample, int tx, int tz) {
		return switch (sample) {
			case HydrologyMapTile.UNKNOWN -> unknownTexel(tx, tz);
			case HydrologyMapTile.SEA -> HydrologyPalette.SEA;
			case HydrologyMapTile.LAND_UNKNOWN_OWNER -> HydrologyPalette.LAND_UNKNOWN_OWNER;
			default -> stateTexel(tile.owners().get(sample - HydrologyMapTile.FIRST_OWNER).state(), tx, tz);
		};
	}

	/**
	 * A landmass texel of a state; the legend draws its swatches with the same rule. Ground not computed keeps the editor's hatching,
	 * a refusal hatches the other way, damage is dotted, land unavailable for now is striped and an islet that keeps RTF's rivers
	 * has staggered ripples, so a state reads without its hue.
	 */
	static int stateTexel(HydrologySnapshot.State state, int tx, int tz) {
		int color = HydrologyPalette.state(state);
		boolean mark = switch (state) {
			case REFUSED -> Math.floorMod(tx - tz, MARK_PERIOD) == 0;
			case DAMAGED -> Math.floorMod(tx, MARK_PERIOD) == 0 && Math.floorMod(tz, MARK_PERIOD) == 0;
			case TEMPORARILY_UNAVAILABLE -> Math.floorMod(tz, 2) == 0;
			case RTF_RIVERS -> Math.floorMod(tz, MARK_PERIOD) == 1 && Math.floorMod(tx + Math.floorDiv(tz, MARK_PERIOD) * 2, MARK_PERIOD) < 2;
			default -> false;
		};
		if (state == HydrologySnapshot.State.UNCOMPUTED) {
			return UncomputedShade.apply(color, tx, tz);
		}
		return mark ? HydrologyPalette.stateMark(state) : color;
	}

	/** Unexplored ground, dotted on the map and in its legend swatch alike. */
	static int unknownTexel(int tx, int tz) {
		return Math.floorMod(tx, UNKNOWN_DOT_PERIOD) == 0 && Math.floorMod(tz, UNKNOWN_DOT_PERIOD) == 0 ? HydrologyPalette.UNKNOWN_DOT : HydrologyPalette.UNKNOWN;
	}

	// Darkens the texel row along a border between two different pieces of land, so that neighbours of the same state stay apart,
	// and rings the selected landmass. The ring follows the landmass on into a loaded tile beside this one, so it never cuts
	// across it at the seam; where nothing is loaded beyond the seam, it closes there.
	private static void edges(HydrologyMapTile tile, int[] pixels, int selected, @Nullable String selectedId, Around around) {
		int side = HydrologyLimits.TILE_SIDE;
		for (int sz = 0; sz < side; sz++) {
			for (int sx = 0; sx < side; sx++) {
				int sample = tile.sampleAt(sx, sz);
				if (sample < HydrologyMapTile.LAND_UNKNOWN_OWNER) {
					continue;
				}
				boolean west = sx > 0 && differs(sample, tile.sampleAt(sx - 1, sz));
				boolean east = sx + 1 < side && differs(sample, tile.sampleAt(sx + 1, sz));
				boolean north = sz > 0 && differs(sample, tile.sampleAt(sx, sz - 1));
				boolean south = sz + 1 < side && differs(sample, tile.sampleAt(sx, sz + 1));
				int x0 = sx * TEXELS_PER_SAMPLE, z0 = sz * TEXELS_PER_SAMPLE, x1 = x0 + TEXELS_PER_SAMPLE - 1, z1 = z0 + TEXELS_PER_SAMPLE - 1;
				if (west) darkenColumn(pixels, x0, z0, z1);
				if (east) darkenColumn(pixels, x1, z0, z1);
				if (north) darkenRow(pixels, z0, x0, x1);
				if (south) darkenRow(pixels, z1, x0, x1);
				if (sample != selected) {
					continue;
				}
				boolean ringWest = sx == 0 ? !owns(around.west(), side - 1, sz, selectedId) : tile.sampleAt(sx - 1, sz) != selected;
				boolean ringEast = sx + 1 == side ? !owns(around.east(), 0, sz, selectedId) : tile.sampleAt(sx + 1, sz) != selected;
				boolean ringNorth = sz == 0 ? !owns(around.north(), sx, side - 1, selectedId) : tile.sampleAt(sx, sz - 1) != selected;
				boolean ringSouth = sz + 1 == side ? !owns(around.south(), sx, 0, selectedId) : tile.sampleAt(sx, sz + 1) != selected;
				for (int i = 0; i < SELECTION_EDGE; i++) {
					if (ringWest) fillColumn(pixels, x0 + i, z0, z1, HydrologyPalette.SELECTED_EDGE);
					if (ringEast) fillColumn(pixels, x1 - i, z0, z1, HydrologyPalette.SELECTED_EDGE);
					if (ringNorth) fillRow(pixels, z0 + i, x0, x1, HydrologyPalette.SELECTED_EDGE);
					if (ringSouth) fillRow(pixels, z1 - i, x0, x1, HydrologyPalette.SELECTED_EDGE);
				}
			}
		}
	}

	// Whether a sample of another tile belongs to the landmass of this id; owner indices are the tile's own, so ids are compared.
	private static boolean owns(@Nullable HydrologyMapTile tile, int sx, int sz, @Nullable String id) {
		if (tile == null || id == null) {
			return false;
		}
		int owner = tile.sampleAt(sx, sz) - HydrologyMapTile.FIRST_OWNER;
		return owner >= 0 && owner < tile.owners().size() && tile.owners().get(owner).id().equals(id);
	}

	private static boolean differs(int sample, int neighbour) {
		return neighbour >= HydrologyMapTile.LAND_UNKNOWN_OWNER && neighbour != sample;
	}

	private static void darkenColumn(int[] pixels, int x, int z0, int z1) {
		for (int z = z0; z <= z1; z++) pixels[z * SIZE + x] = darker(pixels[z * SIZE + x]);
	}

	private static void darkenRow(int[] pixels, int z, int x0, int x1) {
		for (int x = x0; x <= x1; x++) pixels[z * SIZE + x] = darker(pixels[z * SIZE + x]);
	}

	private static void fillColumn(int[] pixels, int x, int z0, int z1, int color) {
		for (int z = z0; z <= z1; z++) pixels[z * SIZE + x] = color;
	}

	private static void fillRow(int[] pixels, int z, int x0, int x1, int color) {
		for (int x = x0; x <= x1; x++) pixels[z * SIZE + x] = color;
	}

	/** A texel as NativeImage stores it: red and blue swapped. */
	static int abgr(int argb) {
		return argb & 0xFF00FF00 | (argb & 0xFF) << 16 | argb >> 16 & 0xFF;
	}

	static int darker(int color) {
		int r = (color >> 16 & 0xFF) * 5 / 8, g = (color >> 8 & 0xFF) * 5 / 8, b = (color & 0xFF) * 5 / 8;
		return color & 0xFF000000 | r << 16 | g << 8 | b;
	}

	/** Texels across a river of this order: the main stems read thicker than their branches. */
	static int width(int order) {
		return order >= 3 ? 3 : order == 2 ? 2 : 1;
	}

	// A straight run of square brushes from one end to the other, in texels; the segment's ends are tile-local blocks.
	private static void line(int[] pixels, HydrologyRiverTile.Segment segment) {
		int color = HydrologyPalette.river(segment.kind());
		int brush = width(segment.order());
		double x0 = segment.x0() / (double) BLOCKS_PER_TEXEL, z0 = segment.z0() / (double) BLOCKS_PER_TEXEL;
		double x1 = segment.x1() / (double) BLOCKS_PER_TEXEL, z1 = segment.z1() / (double) BLOCKS_PER_TEXEL;
		int steps = (int) Math.ceil(Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0))) + 1;
		for (int i = 0; i <= steps; i++) {
			double t = i / (double) steps;
			int cx = (int) Math.floor(x0 + (x1 - x0) * t - (brush - 1) / 2.0D);
			int cz = (int) Math.floor(z0 + (z1 - z0) * t - (brush - 1) / 2.0D);
			for (int dz = 0; dz < brush; dz++) {
				for (int dx = 0; dx < brush; dx++) {
					int x = cx + dx, z = cz + dz;
					if (x >= 0 && z >= 0 && x < SIZE && z < SIZE) {
						pixels[z * SIZE + x] = color;
					}
				}
			}
		}
	}
}
