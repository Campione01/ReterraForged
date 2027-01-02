package raccoonman.reterraforged.world.worldgen.biome.territory;

import static raccoonman.reterraforged.world.worldgen.biome.territory.LandChoice.fraction;
import static raccoonman.reterraforged.world.worldgen.biome.territory.LandChoice.mixed;

/** Warped cells with their own sequence of tilted layers. Coordinates are world blocks, including at a tile edge. */
final class CaveBorders {
	private static final long CENTRE = 0x21E5A0C94F7DE35BL, SHORT = 0xD63971286ADC5E13L, ABOVE = 0x935C4E874BD06AF1L, REPEAT = 0xAB54DB1D9CCF9CF1L;
	private static final long STEP = 0x9E3779B97F4A7C15L, ROW = 0xD1B54A32D192ED03L;
	private static final long CONTACT = 0x4F642F87BB73B235L;

	private CaveBorders() {}

	/** One centre per square of the requested area. Jitter and coverage use separate draws. */
	static long cell(long seed, int x, int z, int side, int coverage) {
		double a = (double) x / side, b = (double) z / side;
		long wide = warp(seed, a / 1.25, b / 1.25);
		long fine = warp(seed ^ SHORT, b / 0.32, -a / 0.32);
		double u = 0.8 * a + 0.6 * b + first(wide) / 3 + first(fine) * 0.10;
		double v = 0.8 * b - 0.6 * a + second(wide) / 3 + second(fine) * 0.10;
		long cell = nearest(seed, u, v);
		if (CaveChoice.luckPerMille(cell) >= coverage) return cell;
		// Where two occupied cells meet, bend the divide across the other waves. Never move it across an empty cell.
		long bend = warp(seed ^ CONTACT, (0.6 * a + 0.8 * b) / 0.28, (0.8 * a - 0.6 * b) / 0.28);
		long ripple = warp(seed ^ ~CONTACT, (0.96 * a - 0.28 * b) / 0.12, (0.28 * a + 0.96 * b) / 0.12);
		long across = nearest(seed, u + 0.12 * first(bend) + 0.012 * first(ripple), v + 0.12 * second(bend) + 0.012 * second(ripple));
		return across != cell && CaveChoice.luckPerMille(across) < coverage ? across : cell;
	}

	static long nearest(long seed, double u, double v) {
		int homeX = (int) Math.floor(u), homeZ = (int) Math.floor(v);
		int bestX = homeX, bestZ = homeZ;
		double best = distance(seed, u, v, homeX, homeZ);
		// A point outside the home point's radius cannot win. This includes the second ring when a corner needs it.
		double radius = Math.sqrt(best);
		int maxX = (int) Math.floor(u + radius), maxZ = (int) Math.floor(v + radius);
		for (int j = (int) Math.floor(v - radius); j <= maxZ; j++) {
			for (int i = (int) Math.floor(u - radius); i <= maxX; i++) {
				if (i == homeX && j == homeZ) continue;
				double d = distance(seed, u, v, i, j);
				if (d < best) {
					best = d;
					bestX = i;
					bestZ = j;
				}
			}
		}
		return mixed(mixed(seed, bestX), bestZ);
	}

	static double distance(long seed, double u, double v, int i, int j) {
		long point = draw((seed ^ CENTRE) + i * STEP + j * ROW);
		double dx = u - i - 0.5 - 0.45 * first(point), dz = v - j - 0.5 - 0.45 * second(point);
		return dx * dx + dz * dz;
	}

	/** Two independent components from the same four corners, returned together without a vector allocation. */
	private static long warp(long seed, double x, double z) {
		int i = (int) Math.floor(x), j = (int) Math.floor(z);
		long base = seed + i * STEP + j * ROW;
		long a = draw(base), b = draw(base + STEP), c = draw(base + ROW), d = draw(base + STEP + ROW);
		double u = smooth(x - i), v = smooth(z - j);
		double dx = mix(mix(first(a), first(b), u), mix(first(c), first(d), u), v);
		double dz = mix(mix(second(a), second(b), u), mix(second(c), second(d), u), v);
		return (long) (int) (dx * 0x1.0p31) << 32 | Integer.toUnsignedLong((int) (dz * 0x1.0p31));
	}

	/** Both waves move the whole stack. The shorter one only roughens the broad undulations across the tilt. */
	static double phase(long cell, int x, int z, int height) {
		long tilt = draw(cell ^ CENTRE);
		double broad = first(warp(tilt, (0.8 * x + 0.6 * z) / 60, (0.8 * z - 0.6 * x) / 60));
		double shortWave = first(warp(~tilt, (0.96 * x - 0.28 * z) / 27, (0.28 * x + 0.96 * z) / 27));
		return fraction(cell) + 0.19 * broad + 0.025 * shortWave + (first(tilt) * x - second(tilt) * z) * 0.16 / height;
	}

	/**
	 * In layer units boundary n lies at n + max(rise(n), rise(n - 1) - 0.4). The rise stays in [0, 0.7].
	 * Its fall from the preceding boundary is at most 0.4, so thickness is 0.6 to 1.7 and averages one.
	 */
	static int layer(long cell, int x, int y, int z, int height, double phase) {
		double at = (double) y / height - phase;
		int edge = (int) Math.floor(at);
		double above = at - edge;
		if (above >= 0.7) return edge;
		if (above < rise(cell, x, z, edge) || above < 0.3 && above + 0.4 < rise(cell, x, z, edge - 1)) return edge - 1;
		return edge;
	}

	private static double rise(long cell, int x, int z, int edge) {
		long key = draw((cell ^ ABOVE) + edge * STEP);
		double span = 62.5 + 17.5 * first(key);
		double wave = first(warp(key, (0.96 * x + 0.28 * z) / span, (0.96 * z - 0.28 * x) / span));
		return 0.7 * smooth(0.5 + 0.27 * second(key) + 0.23 * wave);
	}

	/** One boundary per six keeps the same rank on either side. */
	static int turns(long cell, int layer) {
		int group = Math.floorDiv(layer, 6);
		int hold = 1 + Math.floorMod(mixed(cell ^ REPEAT, group), 5);
		return layer - group - (Math.floorMod(layer, 6) >= hold ? 1 : 0);
	}

	private static long draw(long key) {
		return mixed(key, 0) * 0x94D049BB133111EBL;
	}

	private static double first(long key) {
		return (key >> 32) * 0x1.0p-31;
	}

	private static double second(long key) {
		return (int) key * 0x1.0p-31;
	}

	private static double smooth(double t) {
		return t * t * (3 - 2 * t);
	}

	private static double mix(double a, double b, double t) {
		return a + (b - a) * t;
	}
}
