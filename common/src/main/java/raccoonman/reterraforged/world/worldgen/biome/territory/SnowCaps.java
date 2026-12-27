package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.BitSet;

import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

/** Use the connected area above the contour. A spike alone barely wide enough for a tree is still part of the green slope. */
public final class SnowCaps {
	private static final int COLD_RELIEF = 32, MILD_RELIEF = 214;
	static final int HIGH = 300;
	private static final int MIN_QUARTS = 64;
	private static final SnowCaps CLEAR = new SnowCaps(new BitSet(0), 0);
	private final BitSet small;
	private final int side;

	private SnowCaps(BitSet small, int side) {
		this.small = small;
		this.side = side;
	}

	public boolean small(int x, int z) {
		return this != CLEAR && this.small.get((z & this.side - 1) * this.side + (x & this.side - 1));
	}

	// The climate point carries the belt's midpoint. Only warmth distinguishes places within it.
	static float line(int belt, float warmth) {
		if (belt >= 2) return MILD_RELIEF;
		if (belt == 0) return COLD_RELIEF;
		float w = Math.clamp(warmth, 0, 1);
		return COLD_RELIEF + (MILD_RELIEF - COLD_RELIEF) * w * w;
	}

	static float summit(float y, int waterY, int belt, float warmth) {
		return y - waterY >= line(belt, warmth) ? y : Float.NEGATIVE_INFINITY;
	}

	private static float summit(Cell cell, Levels levels) {
		float y = cell.height * levels.worldHeight;
		float relief = y - levels.waterY;
		if (relief < COLD_RELIEF) return Float.NEGATIVE_INFINITY;
		if (relief >= MILD_RELIEF) return y;
		int belt = BiomeHomes.temperatureLevel(Climate.quantizeCoord(cell.temperature));
		if (belt != 1) return belt == 0 ? y : Float.NEGATIVE_INFINITY;
		return summit(y, levels.waterY, belt, raccoonman.reterraforged.world.worldgen.cell.climate.Climate.placeInBelt(cell));
	}

	public static SnowCaps of(Tile tile, Levels levels) {
		var size = tile.getBlockSize();
		return find(size.size() / 4, size.border() / 4,
			(x, z) -> summit(tile.getCellRaw(size.border() + 4 * x, size.border() + 4 * z), levels));
	}

	@FunctionalInterface
	interface Height {
		float at(int x, int z);
	}

	// Work in quart coordinates. The filter margin supplies the continuation of a cap across a tile edge.
	static SnowCaps find(int side, int border, Height height) {
		int span = side + 2 * border;
		int stride = span + 2;
		byte[] high = null;
		for (int z = 0; z < span; z++) {
			for (int x = 0; x < span; x++) {
				float y = height.at(x - border, z - border);
				if (y == Float.NEGATIVE_INFINITY) continue;
				if (high == null) high = new byte[stride * stride];
				high[(z + 1) * stride + x + 1] = y > HIGH ? (byte) 2 : (byte) 1;
			}
		}
		if (high == null) return CLEAR;
		int[] queue = new int[span * span];
		BitSet small = null;
		for (int start = 0; start < high.length; start++) {
			if (high[start] == 0) continue;
			boolean summit = high[start] == 2;
			high[start] = 0;
			queue[0] = start;
			int count = 1;
			for (int next = 0; next < count; next++) {
				int p = queue[next];
				for (int step = 0; step < 4; step++) {
					int q = p + switch (step) {
						case 0 -> -stride;
						case 1 -> stride;
						case 2 -> -1;
						default -> 1;
					};
					if (high[q] == 0) continue;
					summit |= high[q] == 2;
					high[q] = 0;
					queue[count++] = q;
				}
			}
			if (summit || count >= MIN_QUARTS) continue;
			for (int i = 0; i < count; i++) {
				int x = queue[i] % stride - 1 - border, z = queue[i] / stride - 1 - border;
				if (x < 0 || z < 0 || x >= side || z >= side) continue;
				if (small == null) small = new BitSet(side * side);
				small.set(z * side + x);
			}
		}
		return small == null ? CLEAR : new SnowCaps(small, side);
	}

	/** For an unfiltered question the same pass uses the source terrain. No adjacent tile or hydrology request. */
	public record Direct(int left, int top, SnowCaps caps) {
		public static Direct make(Heightmap map, int left, int top, boolean landOnly) {
			Cell cell = new Cell.BiomeSample();
			SnowCaps caps = find(32, 4, (x, z) -> {
				if (landOnly) map.applyLand(cell.reset(), (left + x) * 4, (top + z) * 4, true);
				else map.apply(cell.reset(), (left + x) * 4, (top + z) * 4, true);
				return summit(cell, map.levels());
			});
			return new Direct(left, top, caps);
		}
	}
}
