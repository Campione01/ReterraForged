package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValueNoise;

/** Distance from one inlet, in lattice spacings. Each contour of equal distance is a possible fan front. */
final class LakeFanFront {
	private static final double STRETCH = 1.3;
	static final double MAX_REACH = STRETCH * 1.25;
	final int x, z;
	private final int seed, lobes;
	private final double dx, dz, cos, sin, frequency;

	LakeFanFront(ErosionState state, FlowRouting flow, int inlet, int seed, double load) {
		int width = state.lattice.width;
		x = inlet % width;
		z = inlet / width;
		// The last link alone can only give eight bearings. Follow the main stem
		// far enough back to carry the direction of its approach into the lake.
		int head = inlet;
		for (int step = 0; step < 4; step++) {
			int best = -1;
			for (int offset : state.lattice.offset) {
				int donor = head + offset;
				if (flow.receiver[donor] != head || state.lakeId.get(donor) >= 0) continue;
				if (best < 0 || flow.area[donor] > flow.area[best]) best = donor;
			}
			if (best < 0) break;
			head = best;
		}
		double u = x - head % width, v = z - head / width;
		double length = Math.max(1, Math.sqrt(u * u + v * v));
		dx = u / length;
		dz = v / length;
		this.seed = seed + 739 * x + 1973 * z;
		lobes = 3 + (int) (4 * ValueNoise.at(this.seed, 0, 0));
		double turn = 2 * Math.PI * ValueNoise.at(this.seed, 1, 0);
		cos = StrictMath.cos(turn);
		sin = StrictMath.sin(turn);
		frequency = 1 / Math.max(4, 0.24 * Math.sqrt(load));
	}

	double distance(int col, int row) {
		double u = col - x, v = row - z;
		double square = u * u + v * v;
		if (square == 0) return 0;
		double along = Math.max(0, dx * u + dz * v);
		double elliptical = Math.sqrt(square - along * along * (1 - 1 / (STRETCH * STRETCH)));
		// Evaluate cos(lobes * angle) on the unit circle, continuous across the angle seam.
		double axis = (u * cos + v * sin) / Math.sqrt(square);
		double before = 1, wave = axis;
		for (int k = 1; k < lobes; k++) {
			double next = 2 * axis * wave - before;
			before = wave;
			wave = next;
		}
		double slow = 2 * ValueNoise.at(seed + 1, u * frequency, v * frequency) - 1;
		return elliptical / (1 + 0.18 * wave + 0.07 * slow);
	}
}
