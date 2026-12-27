package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValueNoise;

/** Sediment patches in block coordinates. A change of stream changes the stretch, never the origin of the pattern. */
final class RiverPatches {
	private static final double[] X = new double[8], Z = new double[8];
	static {
		for (int i = 0; i < X.length; i++) {
			X[i] = StrictMath.cos(i * Math.PI / X.length);
			Z[i] = StrictMath.sin(i * Math.PI / X.length);
		}
	}

	private RiverPatches() {}

	// Keep the same field across changes of bank direction and width. The shorter wave roughens the edges.
	static int soil(int seed, int x, int z) {
		double u = x / 5.5, v = z / 5.5;
		double jitter = ValueNoise.at(seed + 317, x / 2.5, z / 2.5);
		double a = ValueNoise.at(seed + 863, u + 0.42 * jitter, v - 0.35 * jitter);
		return (int) (256 * a * a * (3 - 2 * a));
	}

	static int margin(int seed, int x, int z) {
		return (int) (256 * ValueNoise.at(seed + 577, x / 5.5, z / 5.5));
	}

	// Tilt the lattice in river coordinates. The distance metric, not the lattice, follows the current.
	static int along(int seed, int x, int z, int reach) {
		int axis = reach & RiverDeposit.AXIS;
		double scale = (reach & RiverDeposit.LARGE) != 0 ? 1.0 / 11 : (reach & RiverDeposit.MEDIUM) != 0 ? 1.0 / 7 : 0.25;
		double u = (x * X[axis] + z * Z[axis]) * scale;
		double v = (z * X[axis] - x * Z[axis]) * scale * 2.5;
		double wave = ValueNoise.at(seed + 59, 2.1 * u, 1.6 * v) - 0.5;
		double a = X[1] * u - Z[1] * v + 0.38 * wave;
		double b = Z[1] * u + X[1] * v - 0.31 * wave;
		int i = (int) Math.floor(a), j = (int) Math.floor(b);
		double nearest = Double.POSITIVE_INFINITY;
		int chosen = 0;
		for (int dz = 0; dz <= 1; dz++) {
			for (int dx = 0; dx <= 1; dx++) {
				int key = mix(seed + (i + dx) * 0x1f1f1f1f + (j + dz) * 0x6d2b79f5);
				double du = a - (i + dx) - ((key & 255) - 127.5) * (0.36 / 255);
				double dv = b - (j + dz) - ((key >>> 8 & 255) - 127.5) * (0.36 / 255);
				double distance = du * du + dv * dv;
				if (distance < nearest) {
					nearest = distance;
					chosen = key >>> 16;
				}
			}
		}
		return chosen;
	}

	private static int mix(int key) {
		key ^= key >>> 16;
		key *= 0x7feb352d;
		key ^= key >>> 15;
		key *= 0x846ca68b;
		return key ^ key >>> 16;
	}

	/** The colour of the nearest grain deposit, using a distorted field of centres and an elliptical distance. */
	static int patch(int seed, int x, int z, int reach) {
		double scale = (reach & RiverDeposit.LARGE) != 0 ? 11.5 : (reach & RiverDeposit.MEDIUM) != 0 ? 7.2 : 4.0;
		double u = x / scale, v = z / scale;
		double dx = X[reach & RiverDeposit.AXIS], dz = Z[reach & RiverDeposit.AXIS];
		// Keep the long patches on a wide flat from pinching off into small flecks.
		int wideMouth = RiverDeposit.LARGE | RiverDeposit.COAST;
		double warp = (reach & wideMouth) == wideMouth ? 0.22 : 0.4;
		double a = u + warp * ValueNoise.at(seed + 137, u * 1.65, v * 1.65);
		double b = v + warp * ValueNoise.at(seed - 317, u * 1.65, v * 1.65);
		int ix = (int) Math.floor(a), iz = (int) Math.floor(b);
		double nearest = Double.POSITIVE_INFINITY;
		int chosen = 0;
		for (int j = iz - 2; j <= iz + 2; j++) {
			for (int i = ix - 2; i <= ix + 2; i++) {
				int key = mix(seed + i * 0x1f1f1f1f + j * 0x6d2b79f5);
				double px = a - i - 0.15 - (key & 255) * (0.70 / 255);
				double pz = b - j - 0.15 - ((key >>> 8) & 255) * (0.70 / 255);
				double along = px * dx + pz * dz, across = pz * dx - px * dz;
				double score = along * along * 0.30 + across * across;
				if (score < nearest) {
					nearest = score;
					chosen = key >>> 16;
				}
			}
		}
		return chosen;
	}
}
