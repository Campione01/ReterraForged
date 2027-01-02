package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** One octave's moving 5 by 5 square. Only the numeric sites are kept, never the source graph. */
final class RollingErosion {
	private static final int SIDE = 5, STRIDE = 3;
	private final float[] sites = new float[SIDE * SIDE * STRIDE];
	private long definition;
	private int x, z;
	private boolean valid;

	void align(int cx, int cz, float grid, int seed, Noise source, float[] endpoints) {
		long key = ((long) seed << 32) | Integer.toUnsignedLong(Float.floatToRawIntBits(grid));
		boolean same = this.valid && this.definition == key;
		if (same && this.x == cx && this.z == cz) return;
		int dx = cx - this.x, dz = cz - this.z;
		boolean overlap = same && dx > -SIDE && dx < SIDE && dz > -SIDE && dz < SIDE;
		this.valid = false;
		if (overlap) {
			// One move preserves the rectangle. Entries that crossed a row end lie in the strips filled below.
			int shift = (dz * SIDE + dx) * STRIDE;
			System.arraycopy(this.sites, Math.max(0, shift), this.sites, Math.max(0, -shift), this.sites.length - Math.abs(shift));
		}
		for (int row = 0; row < SIDE; row++) {
			boolean keep = overlap && row + dz >= 0 && row + dz < SIDE;
			int start = keep && dx >= 0 ? SIDE - dx : 0;
			int end = keep && dx < 0 ? -dx : SIDE;
			for (int column = start; column < end; column++) {
				int px = cx + column - 2, pz = cz + row - 2;
				var offset = NoiseUtil.cell(seed, px, pz);
				float sx = (px + offset.x()) * grid, sz = (pz + offset.y()) * grid;
				int i = (row * SIDE + column) * STRIDE;
				this.sites[i] = sx;
				this.sites[i + 1] = sz;
				this.sites[i + 2] = source.compute(sx, sz, 0);
			}
		}
		this.connect(endpoints);
		this.definition = key;
		this.x = cx;
		this.z = cz;
		this.valid = true;
	}

	private void connect(float[] endpoints) {
		int next = 0;
		for (int row = 1; row <= 3; row++) {
			for (int column = 1; column <= 3; column++) {
				int a = (row * SIDE + column) * STRIDE;
				int b = a;
				float lowest = Float.MAX_VALUE;
				// The first minimum in row order wins, including the centre itself.
				for (int dz = -1; dz <= 1; dz++) {
					for (int dx = -1; dx <= 1; dx++) {
						int p = a + (dz * SIDE + dx) * STRIDE;
						if (this.sites[p + 2] < lowest) {
							lowest = this.sites[p + 2];
							b = p;
						}
					}
				}
				endpoints[next++] = this.sites[a];
				endpoints[next++] = this.sites[a + 1];
				endpoints[next++] = this.sites[b];
				endpoints[next++] = this.sites[b + 1];
			}
		}
	}
}
