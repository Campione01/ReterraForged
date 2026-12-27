package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** A chunk can catch one bearing. The choice must agree even when neighbours have not generated yet. */
final class Driftwood {
	// Distinct bearings in every three by three chunks. Equal bearings are at least 33 blocks apart, end to end.
	private static final int[] BEARINGS = {0, 4, 2, 6, 1, 3, 5, -1, 7};
	private static final int[] X = {1, 2, 1, 1, 0, -1, -1, -2};
	private static final int[] Z = {0, 1, 1, 2, 1, 2, 1, 1};

	private Driftwood() {}

	static int bearing(int seed, int cx, int cz) {
		return BEARINGS[Math.floorMod(cx + 3 * cz + Math.floorMod(seed, 9), 9)];
	}

	// Three of nine bearings follow the current. Keep two fifths of those on ordinary reaches.
	static boolean ordinary(int seed, int cx, int cz) {
		return Math.floorMod(NoiseUtil.hash2D(seed + 233, cx, cz), 5) < 2;
	}

	static boolean accepts(Cell c, int bearing, boolean ordinary, boolean bar, boolean swamp, boolean wooded) {
		if (bearing < 0) return false;
		int turn = Math.abs(bearing - (c.fluvialReach & RiverDeposit.AXIS));
		if (Math.min(turn, 8 - turn) > (bar ? 2 : 1)) return false;
		boolean desert = c.biome == BiomeType.DESERT || (c.fluvialReach & RiverDeposit.DESERT) != 0;
		int growth = WetBed.growth(c);
		if (desert) return ordinary && (growth & RiverGrowth.WIDE) != 0;
		if (swamp) return true;
		if (!wooded && (growth & (RiverGrowth.WIDE | RiverGrowth.UPSTREAM_WOOD)) == 0) return false;
		return ordinary || wooded && (growth & RiverGrowth.RAPID) != 0;
	}

	// A whole number of steps keeps the endpoint bearing exact, including the two-to-one slants.
	static int length(int bearing, boolean narrow, int roll) {
		if ((bearing & 1) != 0) return narrow ? 4 : 7;
		if ((bearing & 2) != 0) return narrow ? 5 : 5 + 2 * (roll >>> 4 & 1);
		return narrow ? 4 + (roll >>> 4) % 3 : 5 + (roll >>> 4 & 3);
	}

	static int x(int bearing, int step) {
		int dx = X[bearing], span = Math.abs(dx) + Z[bearing];
		return (dx * step + Integer.signum(dx) * (span / 2)) / span;
	}

	static int z(int bearing, int step) {
		return step - Math.abs(x(bearing, step));
	}
}
