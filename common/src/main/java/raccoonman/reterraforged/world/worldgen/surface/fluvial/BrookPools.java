package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValueNoise;

/** Classify the level water on both sides of a fall, including its ends outside the chunk. */
final class BrookPools {
	private static final int LENGTH = 24;
	private static final int TIP = LENGTH / 2;
	private static final int FIELD = WaterPlan.CHUNK_SIZE + 2 * TIP;
	private static final double WIDTH_LIMIT = 12.5;
	private static final int MAX_CHORD = 17;
	private static final double OPEN_WIDTH = WIDTH_LIMIT + 4;
	private static final int EDGE_CHORD = 23; // Last diagonal chord below OPEN_WIDTH.
	private static final double OBLIQUE = Math.cos(Math.PI / 8), DIAGONAL = Math.sqrt(0.5);
	private static final int SIDE = 2 * LENGTH + 1;
	private static final int CENTRE = LENGTH * SIDE + LENGTH;
	private static final int[] STEP = {-1, 1, -SIDE, SIDE};
	private static final byte QUIET = 1, RUNNING = 2;

	private final FluvialWaterPlanner.Columns columns;
	private final int minX, minZ;
	private final byte[] answer = new byte[WaterPlan.COLUMNS];
	private final boolean[] seen = new boolean[SIDE * SIDE];
	private final byte[] distance = new byte[FIELD * FIELD];
	// One queue for the distance field and then each level stretch (at most LENGTH squared).
	private final short[] queue = new short[FIELD * FIELD];

	BrookPools(FluvialWaterPlanner.Columns columns, int minX, int minZ) {
		this.columns = columns;
		this.minX = minX;
		this.minZ = minZ;
		this.measureFalls();
	}

	byte cap(int x, int z, FluvialWaterPlanner.Column column, byte settled, boolean shallow) {
		// Cut across the channel on the closer grid axis. Project that chord on the river normal.
		int axis = column.reach() & RiverDeposit.AXIS;
		int dx = axis >= 2 && axis <= 6 ? 1 : 0, dz = 1 - dx;
		double scale = (axis & 1) != 0 ? OBLIQUE : (axis & 2) != 0 ? DIAGONAL : 1.0;
		boolean edge = this.columns.levels.riverIceEdge && !column.smallPool() && this.steps(x, z) == 0;
		int limit = edge && scale == DIAGONAL ? EDGE_CHORD : MAX_CHORD;
		int left = this.across(x, z, -dx, -dz, limit), right = this.across(x, z, dx, dz, limit);
		double width = (left + right + 1) * scale;
		if (width > WIDTH_LIMIT && !column.smallPool()) {
			if (edge && width < OPEN_WIDTH) {
				// Pinch off sub-block changes in the projected width. Open the middle third first,
				// then draw both edges back to the old rims over the next three and a half blocks.
				double spread = Math.max(0, (width - WIDTH_LIMIT - 0.5) / 3.5);
				double tip = Math.clamp((width - WIDTH_LIMIT - 0.25) * 4, 0, 1);
				double opening = width * (1 + 2 * spread) / 3 * tip;
				double swing = (ValueNoise.at(813, x / 6.0, z / 6.0) - 0.5) * (1 - spread);
				if (Math.abs((left - right) * scale + 5 * swing) >= opening) return WaterPlan.ICE;
			}
			return settled;
		}
		if (this.betweenFalls(x, z, column.top())) {
			if (settled != WaterPlan.ICE || FluvialFreezePolicy.keepsChannelIce(false, column.top(), this.columns, x, z)) {
				return settled;
			}
			return shallow ? WaterPlan.SOURCE_OVER_UNCHANGED_BED : WaterPlan.SOURCE;
		}
		if (width > WIDTH_LIMIT) return settled;

		// Pool marks may start or end partway along one flat. The water level defines its quiet middle.
		int steps = this.steps(x, z);
		if (steps == 0) return WaterPlan.ICE;
		// A single source feeding the lip needs liquid under any cap. Never add ice there.
		if (shallow && steps == 2 && settled == WaterPlan.SOURCE) return settled;
		if (width >= 3 && (left == 0 || right == 0)) return WaterPlan.ICE;
		// Bend the tongue off the centreline and bring the second ledge closer to the fall.
		double swing = ValueNoise.at(813, x / 6.0, z / 6.0) - 0.5;
		double offset = Math.abs((left - right) * scale * 0.5 + swing * 1.6);
		double fraction = Math.min(1, offset / Math.max(1, width * 0.5 - 1.5));
		double tip = 9 + Math.min(3, width * 0.25) - 6 * fraction + ValueNoise.at(814, x * 0.25, z * 0.25) - 0.5;
		return steps <= Math.clamp(tip, 4, TIP) ? WaterPlan.SOURCE : WaterPlan.ICE;
	}

	private int steps(int x, int z) {
		return this.distance[(z - this.minZ + TIP) * FIELD + x - this.minX + TIP];
	}

	private int across(int x, int z, int dx, int dz, int limit) {
		// Count through a step, never into a lake.
		for (int i = 1; i <= limit; i++) {
			var next = this.columns.at(x + dx * i, z + dz * i);
			if (next.top() == WaterSurfaceResolver.NO_WATER) return i - 1;
			if (!next.brook() || next.mouthWater()) break;
		}
		return limit + 1;
	}

	private void measureFalls() {
		// Distance one on both sides of a step. Advance only through connected water, never across a spur.
		int count = 0;
		for (int p = 0; p < this.distance.length; p++) {
			int x = this.minX + p % FIELD - TIP, z = this.minZ + p / FIELD - TIP;
			var column = this.columns.at(x, z);
			if (!column.riverSurface()) {
				this.distance[p] = -1;
			} else if (!FluvialFreezePolicy.keepsChannelIce(true, column.top(), this.columns, x, z)) {
				this.distance[p] = 1;
				this.queue[count++] = (short) p;
			}
		}
		for (int i = 0; i < count; i++) {
			int p = this.queue[i];
			if (this.distance[p] >= TIP) continue;
			for (int k = 0; k < 4; k++) {
				int next = p + (k == 0 ? -1 : k == 1 ? 1 : k == 2 ? -FIELD : FIELD);
				if (next < 0 || next >= this.distance.length || k < 2 && p / FIELD != next / FIELD) continue;
				if (this.distance[next] != 0) continue;
				this.distance[next] = (byte) (this.distance[p] + 1);
				this.queue[count++] = (short) next;
			}
		}
	}

	private boolean betweenFalls(int x, int z, int top) {
		byte known = this.answer[WaterPlan.column(x - this.minX, z - this.minZ)];
		if (known != 0) return known == RUNNING;

		int left = 0, right = 0, north = 0, south = 0;
		int minSum = 0, maxSum = 0, minDiff = 0, maxDiff = 0;
		boolean higher = false, lower = false, longReach = false;
		this.seen[CENTRE] = true;
		this.queue[0] = CENTRE;
		int count = 1;
		for (int pos = 0; pos < count && !longReach; pos++) {
			for (int step : STEP) {
				int next = this.queue[pos] + step;
				if (this.seen[next]) continue;
				int dx = next % SIDE - LENGTH, dz = next / SIDE - LENGTH;
				var column = this.columns.at(x + dx, z + dz);
				if (!column.riverSurface()) continue;
				if (column.top() != top) {
					higher |= column.top() > top;
					lower |= column.top() < top;
					continue;
				}
				this.seen[next] = true;
				this.queue[count++] = (short) next;
				left = Math.min(left, dx);
				right = Math.max(right, dx);
				north = Math.min(north, dz);
				south = Math.max(south, dz);
				minSum = Math.min(minSum, dx + dz);
				maxSum = Math.max(maxSum, dx + dz);
				minDiff = Math.min(minDiff, dx - dz);
				maxDiff = Math.max(maxDiff, dx - dz);
				// Project on the diagonals too, so a 45-degree channel gets the same limit.
				int diagonal = Math.max(maxSum - minSum, maxDiff - minDiff);
				longReach = Math.max(right - left, south - north) >= LENGTH - 1
					|| diagonal * diagonal >= 2 * (LENGTH - 1) * (LENGTH - 1);
				if (longReach) break;
			}
		}
		byte result = !longReach && higher && lower ? RUNNING : QUIET;
		for (int i = 0; i < count; i++) {
			int p = this.queue[i];
			this.seen[p] = false;
			int u = x - this.minX + p % SIDE - LENGTH, v = z - this.minZ + p / SIDE - LENGTH;
			if (u >= 0 && u < WaterPlan.CHUNK_SIZE && v >= 0 && v < WaterPlan.CHUNK_SIZE) {
				this.answer[WaterPlan.column(u, v)] = result;
			}
		}
		return result == RUNNING;
	}
}
