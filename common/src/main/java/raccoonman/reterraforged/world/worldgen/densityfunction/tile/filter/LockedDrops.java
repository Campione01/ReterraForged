package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

/** The mask byte is zero on open ground, otherwise one plus the number of steps known to stay on locked cells. */
final class LockedDrops {
	private LockedDrops() {}

	static void measure(byte[] mask, int side) {
		// Distance in the longer axis to the nearest open cell. Outside the tile a drop stops.
		for (int z = 0; z < side; z++) {
			for (int x = 0, i = z * side; x < side; x++, i++) {
				if (mask[i] == 0) continue;
				int near = x > 0 ? mask[i - 1] : Byte.MAX_VALUE;
				if (z > 0) {
					near = Math.min(near, mask[i - side]);
					if (x > 0) near = Math.min(near, mask[i - side - 1]);
					if (x + 1 < side) near = Math.min(near, mask[i - side + 1]);
				}
				mask[i] = (byte) Math.min(Byte.MAX_VALUE, near + 1);
			}
		}
		for (int z = side - 1; z >= 0; z--) {
			for (int x = side - 1, i = (z + 1) * side - 1; x >= 0; x--, i--) {
				if (mask[i] == 0) continue;
				int near = mask[i] - 1;
				if (x + 1 < side) near = Math.min(near, mask[i + 1]);
				if (z + 1 < side) {
					near = Math.min(near, mask[i + side]);
					if (x > 0) near = Math.min(near, mask[i + side - 1]);
					if (x + 1 < side) near = Math.min(near, mask[i + side + 1]);
				}
				mask[i] = (byte) (near + 1);
			}
		}
		// Even a square rounded down to the smallest subnormal loses at most a factor of 1.5.
		// sqrt(1.5) plus division and position rounding is below 5/4 cells per axis. The last
		// step's next interpolation (two cells plus one) also fits within the brush reach.
		for (int i = 0; i < mask.length; i++) {
			int margin = mask[i] - 1 - PackedErosion.REACH;
			if (mask[i] != 0) mask[i] = (byte) (margin < 0 ? 1 : 2 + margin * 4 / 5);
		}
	}
}
