package raccoonman.reterraforged.world.worldgen.surface;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

// Follows surface/VolcanoCalderaBuilder.java at fc15ee3b86, MIT, FreeTerraForged Contributors.
/** A crooked active lead splits the raft field. Cooling fragments collect on the down-drift shore. */
final class LavaCrust {
	static final int BINS = 512;
	private final int seed;
	private final double radius, east, south;

	LavaCrust(int seed, int count) {
		this.seed = seed;
		this.radius = Math.sqrt(count / Math.PI);
		double angle = (seed & 65535) * (2 * Math.PI / 65536);
		this.east = StrictMath.cos(angle);
		this.south = StrictMath.sin(angle);
	}

	// Distance from the upwelling and lead. The same heat budget covers long and round pools.
	int cooling(int dx, int dz) {
		if (dx == 0 && dz == 0) return 0;
		double x = (dx * this.east + dz * this.south) / this.radius;
		double z = (dz * this.east - dx * this.south) / this.radius;
		double tear = field(this.seed, dx / 5.0, dz / 5.0);
		double bend = field(this.seed + 1, z * 3.2, .7);
		double lead = Math.abs(x + .19 * bend - .15 * z + .058 * tear);
		double mouth = Math.hypot(x + .20, z - .18) - .24
			+ .145 * field(this.seed + 2, x * 4, z * 4) + .075 * tear;
		double heat = Math.min(lead + .045 * field(this.seed + 3, x * 7, z * 6), mouth);
		return Math.clamp(1 + (int) ((heat + .5) * 256), 1, BINS - 1);
	}

	int front(int[] histogram, int wet) {
		int open = (int) (wet * (.25 + .15 * ((this.seed >>> 16) & 255) / 255));
		int i = 0;
		while (i < BINS - 1 && open > histogram[i]) open -= histogram[i++];
		return i;
	}

	int rise(CalderaPool pool, int dx, int dz) {
		if (cooling(dx, dz) <= pool.front) return -1;
		double x = dx * this.east + dz * this.south;
		double z = dz * this.east - dx * this.south;
		double joint = field(this.seed + 10, dx / 7.0, dz / 7.0);
		double grit = field(this.seed + 11, dx / 2.6, dz / 2.6);
		double u = x + 1.8 * joint + .76 * grit;
		double v = z + 1.9 * field(this.seed + 12, dx / 6.0, dz / 6.0) - .58 * grit;
		// Each fracture splits one slab. The two edges therefore fit, even at a three-way junction.
		int key = this.seed + 13;
		double span = Math.min(70, 1.42 * this.radius);
		double seam = u - .24 * v - .32 * this.radius;
		if (Math.abs(seam) < .56) return 0;
		boolean crushed = seam > 0;
		int cuts = crushed ? 6 : 3;
		u += crushed ? -.61 * this.radius : .28 * this.radius;
		if (crushed) span *= .64;
		for (int i = 0; i < cuts; i++) {
			int h = NoiseUtil.hash2D(key, i, crushed ? 1 : 0);
			double slope = .86 * ((h & 255) / 255.0 - .5);
			double shift = span * .29 * (((h >>> 8) & 255) / 255.0 - .5);
			double edge = v + slope * u + shift;
			if (Math.abs(edge) < .54) return 0;
			v = u;
			u = edge - Math.copySign(span * .36, edge);
			span *= .715;
			key = edge > 0 ? h : ~h;
		}
		int height = 1 + (key & 1);
		if (crushed && joint + .42 * grit > .35) height++;
		return Math.min(pool.spill - pool.level - 1, height);
	}

	static double field(int seed, double x, double z) {
		int i = (int) Math.floor(x), j = (int) Math.floor(z);
		double a = x - i, b = z - j;
		a = a * a * (3 - 2 * a);
		b = b * b * (3 - 2 * b);
		double first = (NoiseUtil.hash2D(seed, i, j) & 65535) * (1 - a) + (NoiseUtil.hash2D(seed, i + 1, j) & 65535) * a;
		double last = (NoiseUtil.hash2D(seed, i, j + 1) & 65535) * (1 - a) + (NoiseUtil.hash2D(seed, i + 1, j + 1) & 65535) * a;
		return (first + b * (last - first)) / 32767.5 - 1;
	}
}
