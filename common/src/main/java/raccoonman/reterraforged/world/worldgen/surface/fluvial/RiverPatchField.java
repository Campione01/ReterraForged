package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.block.Block;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValueNoise;

/** One surface rule owns one chunk. Neighbour samples use only the material field in world coordinates. */
final class RiverPatchField {
	static final int SOIL = 32, MEADOW = 33, SHORE = 64;
	private static final int[] DX = {0, -1, 1, 0}, DZ = {-1, 0, 0, 1};
	private final boolean cache;
	private short[] values;
	private RiverMix mix;
	private int seed, field;
	private short marks;

	RiverPatchField(boolean cache) {
		this.cache = cache;
	}

	@Nullable
	Block paint(RiverMix mix, short marks, int seed, int x, int z, int field) {
		return this.paint(mix, marks, seed, x, z, field, -1);
	}

	@Nullable
	Block paint(RiverMix mix, short marks, int seed, int x, int z, int field, int coast) {
		this.mix = mix;
		this.marks = marks;
		this.seed = seed;
		this.field = field;
		if (this.cache && this.values == null) this.values = new short[32 * 32];
		// At a mouth the same draw supplied the fade towards the sea.
		Block here = coast < 0 ? at(x, z) : mix.pick(coast, marks);
		if (supported(x, z, here)) return here;
		// Use the nearest surviving patch. Break ties in world order so a pair spanning a seam
		// sees the same donors from either chunk. Null (the biome's own soil) participates too.
		for (int d = 1; d <= 3; d++) {
			for (int dz = -d; dz <= d; dz++) {
				int dx = d - Math.abs(dz);
				Block west = at(x - dx, z + dz);
				if (supported(x - dx, z + dz, west)) return west;
				if (dx > 0) {
					Block east = at(x + dx, z + dz);
					if (supported(x + dx, z + dz, east)) return east;
				}
			}
		}
		Block north = at(x, z - 1);
		Block west = at(x - 1, z);
		Block east = at(x + 1, z);
		Block south = at(x, z + 1);
		if (west == east || west == south) return west;
		if (east == south) return east;
		return north;
	}

	// Three connected columns are either a centre with two neighbours or the end of such a line or elbow.
	private boolean supported(int x, int z, Block material) {
		int other = -1;
		for (int i = 0; i < 4; i++) {
			if (at(x + DX[i], z + DZ[i]) != material) continue;
			if (other >= 0) return true;
			other = i;
		}
		if (other < 0) return false;
		int u = x + DX[other], v = z + DZ[other];
		for (int i = 0; i < 4; i++) {
			if (i != 3 - other && at(u + DX[i], v + DZ[i]) == material) return true;
		}
		return false;
	}

	@Nullable
	private Block at(int x, int z) {
		// The 16-block chunk plus five on either side fits in a 32-block period. Keep the
		// raw draw so adjacent pools and riffles can sort the same deposit differently.
		int index = (z & 31) << 5 | (x & 31);
		int tag = this.field + 1;
		int stored = this.values == null ? 0 : this.values[index] & 65535;
		if (stored >>> 8 != tag) {
			int draw = switch (this.field) {
				case SOIL -> RiverPatches.soil(this.seed, x, z);
				case MEADOW -> ValueNoise.at(this.seed + 863, x / 5.0, z / 5.0) < 0.7 ? 0 : 255;
				default -> this.field >= SHORE ? RiverPatches.patch(this.seed, x, z, (this.field & 31)
						| (this.field >= SHORE + 32 ? RiverDeposit.COAST : 0))
					: RiverPatches.along(this.seed, x, z, this.field);
			};
			stored = tag << 8 | (draw & 255);
			if (this.values != null) this.values[index] = (short) stored;
		}
		return this.mix.pick(stored, this.marks);
	}

	static int water(short reach, boolean river) {
		int axis = reach & (RiverDeposit.AXIS | RiverDeposit.MEDIUM | RiverDeposit.LARGE);
		if ((reach & RiverDeposit.COAST) != 0) return SHORE + axis + 32;
		return river ? axis : SHORE + axis;
	}
}
