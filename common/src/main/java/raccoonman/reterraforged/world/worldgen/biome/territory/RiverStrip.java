package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;
import raccoonman.reterraforged.world.worldgen.noise.module.Simplex;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/** A distance field on the finished tile. Only wet river columns can supply a bank. */
final class RiverStrip {
	static final int MAX_REACH = 48;
	private static final float SHORT_WAVE = 1.0F / 160, LONG_WAVE = 1.0F / 560;
	private static final int RADIUS = 6;
	// One quart costs ten along an axis and fourteen diagonally. The edge is half a quart inside the first step.
	private static final int LIMIT = 125;
	private static final int EAST = 0x5A49371D, WEST = 0x237CA953, SOUTH = 0x3162AB47, NORTH = 0x78D12293;

	private final int side, stride, padding, size;
	private final int[] nearest;
	private final short[] height;
	private final byte[] distance, width;
	private final int[] water;
	private boolean[] guest;

	RiverStrip(int side, int stride, int padding) {
		this.side = side;
		this.stride = stride;
		this.padding = padding;
		this.size = side - 2 * padding;
		int n = stride * stride;
		this.nearest = new int[n];
		this.height = new short[n];
		this.distance = new byte[n];
		Arrays.fill(this.distance, Byte.MAX_VALUE);
		this.width = new byte[n];
		this.water = new int[n];
	}

	static boolean possible(FluvialOverlay overlay, int x, int z, int size) {
		// Include the reach of every centre in this window. The overlay reads floats.
		int x0 = (int) (float) (x - MAX_REACH), z0 = (int) (float) (z - MAX_REACH);
		int x1 = (int) (float) (x + size - 1 + MAX_REACH), z1 = (int) (float) (z + size - 1 + MAX_REACH);
		return overlay.mayWetRiver(x0, z0, x1, z1);
	}

	static boolean wetted(Cell cell) {
		if (cell.fluvialWetland || ColumnClass.place(cell.fluvialClass) == ColumnClass.PLACE_DRY_BED) return false;
		return cell.fluvialLandform == FluvialLandform.CHANNEL && cell.fluvialWaterLevel > cell.height
			|| FluvialLandform.isRill(cell.fluvialLandform) && WaterSurfaceResolver.hasPublishedLevel(cell);
	}

	void seed(int p, Cell cell, Heightmap map) {
		this.nearest[p] = p;
		this.distance[p] = 0;
		this.height[p] = (short) WaterSurfaceResolver.publishedTop(cell, map.levels().worldHeight);
		this.width[p] = (byte) (cell.terrain.isRiver() && cell.fluvialLandform == FluvialLandform.CHANNEL ? 96 : 4);
		if (map.levels().riverFaceCover && RiverDeposit.guest(cell.fluvialReach) && (cell.fluvialGrowth & RiverGrowth.GORGE) == 0) {
			if (this.guest == null) this.guest = new boolean[this.width.length];
			this.guest[p] = true;
		}
	}

	void ground(int p, int y) {
		this.height[p] = (short) y;
		this.distance[p] = LIMIT + 1;
	}

	/** Measure water chords and spread the nearest water level in two ordered sweeps. */
	void spread() {
		int s = this.stride;
		for (int i = 2; i < this.side + 2; i++) {
			this.chords(i * s + 2, 1);
			this.chords(2 * s + i, s);
		}
		for (int z = 2; z < this.side + 2; z++) {
			int sum = 0;
			for (int p = z * s + 2, end = p + this.side; p < end; p++) {
				if (this.width[p] > 0) sum++;
				this.water[p] = this.water[p - s] + sum;
				if (this.distance[p] == LIMIT + 1) this.spread(p, -1, -s);
			}
		}
		for (int z = this.side + 1; z >= 2; z--) {
			for (int p = z * s + this.side + 1; p >= z * s + 2; p--) {
				if (this.distance[p] > 0 && this.distance[p] <= LIMIT + 1) this.spread(p, 1, s);
			}
		}
	}

	private void chords(int start, int step) {
		int n = 0;
		for (int i = 0, p = start; i <= this.side; i++, p += step) {
			if (i < this.side && this.width[p] != 0) {
				n++;
			} else if (n > 0) {
				// A chord cut by the filter margin has no observed far bank. Keep the other
				// chord and a six-quart estimate rather than treating the cut as a narrow stream.
				int blocks = Math.max(i == n || i == this.side ? 24 : 8, n * 4);
				for (int k = p - n * step; k < p; k += step) this.width[k] = (byte) Math.min(this.width[k], blocks);
				n = 0;
			}
		}
	}

	private void spread(int p, int dx, int dz) {
		this.take(p, p + dx, 10);
		this.take(p, p + dz, 10);
		this.take(p, p + dz + dx, 14);
		this.take(p, p + dz - dx, 14);
	}

	private void take(int p, int q, int step) {
		int d = this.distance[q] + step;
		if (d > LIMIT || d > this.distance[p]) return;
		int source = this.nearest[q];
		if (this.height[p] - this.height[source] >= 4 || d == this.distance[p] && source >= this.nearest[p]) return;
		this.distance[p] = (byte) d;
		this.nearest[p] = source;
	}

	private int count(int x0, int z0, int x1, int z1) {
		int s = this.stride;
		return this.water[z1 * s + x1] - this.water[(z0 - 1) * s + x1]
			- this.water[z1 * s + x0 - 1] + this.water[(z0 - 1) * s + x0 - 1];
	}

	/** The imbalance of water on either side of the shore gives a smoothed outward normal.
	 * More water than a straight reach of this width encloses the inside of a bend or a join. */
	boolean includes(int p, int x, int z, int seed) {
		int q = this.nearest[p];
		if (q == 0 || q == p) return false;
		float distance = this.distance[p] * .4F - 2;
		if (this.guest != null && this.guest[q]) {
			// Taper from the actual wet edge, before the end of the overlap. Keep one field across tile boundaries.
			float wet = Simplex.sample((3 * x + 4 * z) / 410F, (4 * x - 3 * z) / 410F, seed ^ EAST);
			float edge = Simplex.sample((4 * x - 3 * z) / 153F, (3 * x + 4 * z) / 153F, seed ^ SOUTH);
			int rise = Math.max(0, this.height[p] - this.height[q]);
			float reach = 18 + 9 * wet + 4 * edge - 2 * rise;
			return distance <= Math.min(this.padding * 4 - 4, Math.max(6, reach));
		}
		boolean small = this.width[q] < 8;
		if (small && distance > 12) return false;
		int sx = q % this.stride, sz = q / this.stride;
		int radius = Math.min(RADIUS, Math.min(Math.min(sx, sz) - 2, this.side + 1 - Math.max(sx, sz)));
		int left = sx - radius, right = sx + radius;
		int top = sz - radius, bottom = sz + radius;
		int count = this.count(left, top, right, bottom);
		int nx = this.count(left, top, sx - 1, bottom) - this.count(sx + 1, top, right, bottom);
		int nz = this.count(left, top, right, sz - 1) - this.count(left, sz + 1, right, bottom);
		int dx = p % this.stride - sx, dz = p / this.stride - sz;
		if (small || nx * dx + nz * dz <= 0) {
			nx = dx;
			nz = dz;
		}
		float length = (float) Math.sqrt(nx * nx + nz * nz);
		float ax = Math.abs(nx) / length, az = Math.abs(nz) / length;
		float channel = small ? 4 : Math.max(8, this.width[q] * Math.max(ax, az));
		float fullness = (float) count / ((right - left + 1) * (bottom - top + 1));
		float straight = Math.min((radius + 1F) / (2 * radius + 1), channel / (8 * radius + 4));
		float bend = Math.clamp(5 * (fullness - straight), 0, 1);
		int a = seed ^ (nx > 0 ? EAST : WEST), b = seed ^ (nz > 0 ? SOUTH : NORTH);
		float wood = wave(x - 4 * dx, z - 4 * dz, LONG_WAVE, a, b, ax, az);
		if (!wooded(wood, small, bend)) return false;
		float edge = wave(x, z, SHORT_WAVE, a ^ 0x17620C35, b ^ 0x17620C35, ax, az);
		if (distance > width(channel, edge, wood, bend)) return false;
		return this.shared(sx, dx, edge) && this.shared(sz, dz, edge);
	}

	// At the limit of the overlap only one tile can see this water. Let the shoulder
	// recede before that happens. Sources deeper in the overlap support the full reach.
	private boolean shared(int source, int step, float edge) {
		if (Math.abs(step) < this.padding - 2 || step == 0) return true;
		int position = Math.floorMod(source - 2 - this.padding, this.size);
		int toEdge = step < 0 ? position : this.size - 1 - position;
		int gap = toEdge - this.padding;
		float reach = this.padding - 1.5F + Math.clamp(edge, -1, 1) + (gap < 0 ? -2 * gap : gap);
		return Math.abs(step) <= reach;
	}

	private static float wave(int x, int z, float frequency, int a, int b, float ax, float az) {
		float u = x * frequency, v = z * frequency;
		return (ax == 0 ? 0 : ax * Simplex.sample(u, v, a)) + (az == 0 ? 0 : az * Simplex.sample(u, v, b));
	}

	static boolean wooded(float wood, boolean small, float bend) {
		return wood + .20F * bend >= (small ? .16F : -.20F);
	}

	static float width(float channel, float edge, float wood, float bend) {
		if (channel < 8) return Math.clamp(7 + 5 * edge + 3 * bend, 4, 12);
		float multiple = Math.clamp(1.21F + edge + .25F * wood + .85F * bend, .5F, 2);
		return Math.clamp(channel * multiple, 8, MAX_REACH);
	}
}
