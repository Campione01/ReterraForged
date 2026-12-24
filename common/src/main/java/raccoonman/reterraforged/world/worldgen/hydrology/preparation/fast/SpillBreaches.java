package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologicalConditioner;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Stream-power drawdown along a dry, descending spillway with a reachable tailwater. */
final class SpillBreaches {
	private static final int TAILWATER_LINKS = 12;
	private static final int CONTOUR_LEVELS = 16;

	private SpillBreaches() {
	}

	static boolean open(ErosionState terrain, FlowRouting flow, LakeRouting.Basins routed,
		LakeWaterBalance.Pool[] pools, ErosionParameters full, double cutCap,
		FastRealistic.Profile profile, HydrologicalConditioner.Report report, boolean connected, SolveControl control) {
		var basins = new Basins(routed.starts(), routed.nodes());
		float[] bed = terrain.bed();
		var path = new SpillPath();
		boolean changed = false;
		for (var pool : pools) {
			control.check();
			// A tributary joining at the sill cannot drive a notch through a closed lake's rim.
			if (pool == null || !(pool.overflow() > 0.0)) continue;
			double area = pool.overflow();
			if (area < full.channelHeadArea || !path.follow(terrain, flow, pool.outlet())) continue;
			double power = path.cutBudget(terrain, full, pool, cutCap);
			if (!(power > 0.0)) continue;
			// Only organised overflow can drive a headcut back through the newly exposed rim.
			// Below channel initiation no such work is available. The perennial-channel
			// drainage scale limits how much of the spill's runoff is concentrated there.
			double focused = connected ? Math.max(0.0, (area - full.channelHeadArea) / (area + full.areaChannel)) : 1.0;
			float level = terrain.lakeLevel[pool.lake()];
			var notch = path.lowestNotch(terrain, cutCap, power, full.epsilon, connected);
			if (notch == null || notch.level >= level - full.epsilon) continue;

			// A compact basin only pays a fraction of the available erosion in one pass. An overlong shoreline can use
			// the remaining budget to reach a compact lower contour, provided the sill can actually discharge there.
			float preferred = (float) (level - power * focused * profile.lakeDrawdownShare());
			double head = connected ? power * focused : full.lakeDrainMax;
			float floor = Math.max(notch.level, (float) (level - head));
			float target = Math.max(floor, preferred);
			if (!basins.compact(terrain, full, bed, pool, target, profile.maximumLakePerimeterRatio())) {
				target = basins.highestCompact(terrain, full, bed, pool, target, floor,
					profile.maximumLakePerimeterRatio());
			}
			if (target >= level - full.epsilon) continue;
			int cuts = path.cut(terrain, target, notch, full.epsilon);
			if (cuts != 0) {
				changed = true;
				report.breaches++;
				report.breachedNodes += cuts;
				report.reshapedLakes++;
			}
		}
		return changed;
	}

	private record Notch(float level, int tailwater) {}

	private static final class SpillPath {
		private final int[] nodes = new int[TAILWATER_LINKS + 1];
		private final double[] distance = new double[nodes.length];
		private int length;

		boolean follow(ErosionState terrain, FlowRouting flow, int sill) {
			if (sill < 0 || !terrain.active(sill) || terrain.lakeId.get(sill) >= 0) return false;
			nodes[0] = sill;
			length = 1;
			int node = sill;
			while (length < nodes.length && terrain.active(node) && terrain.lakeId.get(node) < 0) {
				int next = flow.receiver[node];
				if (next < 0) break;
				distance[length] = distance[length - 1] + terrain.lattice.distance[flow.direction[node]];
				nodes[length++] = next;
				node = next;
			}
			return length > 1;
		}

		double cutBudget(ErosionState terrain, ErosionParameters full, LakeWaterBalance.Pool pool, double cap) {
			int sill = nodes[0];
			double slope = 0.0;
			for (int q = 1; q < length; q++) {
				double fall = pool.sill() - terrain.z[nodes[q]];
				slope = Math.max(slope, fall / distance[q]);
			}
			double rock = terrain.kRock[sill];
			double threshold = full.streamPowerThreshold / Math.pow(rock, full.thresholdRockExponent);
			return Math.min(cap, full.strength * rock * Math.max(0.0, Math.sqrt(pool.overflow()) * slope - threshold));
		}

		Notch lowestNotch(ErosionState terrain, double cap, double power, float grade, boolean connected) {
			double bestLevel = Double.POSITIVE_INFINITY;
			double upstreamFloor = terrain.seaLevel;
			int bestEnd = -1;
			for (int q = 0; q < length; q++) {
				int node = nodes[q];
				double offset = (q + 1) * (double) grade;
				// The anchor is outside the basin. Finding a low cell inside the lake does not pay for an outlet.
				if (q > 0) {
					double required = Math.max(upstreamFloor, terrain.z[node] + offset);
					if (required < bestLevel) {
						bestLevel = required;
						bestEnd = q;
					}
				}
				if (!terrain.active(node) || terrain.lakeId.get(node) >= 0) break;
				double cutFloor = Math.max(terrain.z[node] + terrain.lastDrop.get(node) - power, terrain.z0[node] - cap);
				if (!connected) cutFloor = Math.max(cutFloor, terrain.minElevation.get(node));
				upstreamFloor = Math.max(upstreamFloor, Math.min(cutFloor, terrain.z[node]) + offset);
			}
			return bestEnd < 0 ? null : new Notch(Math.nextUp((float) bestLevel), bestEnd);
		}

		int cut(ErosionState terrain, float level, Notch notch, float grade) {
			int cuts = 0;
			for (int q = 0; q < notch.tailwater; q++) {
				int node = nodes[q];
				float height = (float) (level - (q + 1) * (double) grade);
				if (terrain.z[node] <= height) continue;
				terrain.lastDrop.add(node, terrain.z[node] - height);
				terrain.z[node] = height;
				cuts++;
			}
			return cuts;
		}
	}

	private record Basins(int[] starts, int[] cells) {
		boolean compact(ErosionState terrain, ErosionParameters p, float[] surface, LakeWaterBalance.Pool pool, float level,
			double limit) {
			int lake = pool.lake();
			int count = 0;
			int edge = 0;
			int width = terrain.lattice.width;
			for (int q = starts[lake]; q < starts[lake + 1]; q++) {
				int node = cells[q];
				if (surface[node] >= level) continue;
				count++;
				edge += 4;
				if (wet(terrain, surface, lake, level, node - 1)) edge -= 2;
				if (wet(terrain, surface, lake, level, node - width)) edge -= 2;
			}
			double depth = level - pool.bed();
			return !p.isLakeKept(depth, count, terrain.lattice.cellArea())
				|| (double) edge * edge <= limit * limit * (4.0 * Math.PI * count);
		}

		float highestCompact(ErosionState terrain, ErosionParameters p, float[] surface, LakeWaterBalance.Pool pool, float preferred,
			float floor, double limit) {
			for (int q = 0; q < CONTOUR_LEVELS; q++) {
				float level = preferred - (preferred - floor) * q / CONTOUR_LEVELS;
				if (compact(terrain, p, surface, pool, level, limit)) return level;
			}
			return floor;
		}

		private static boolean wet(ErosionState terrain, float[] surface, int lake, float level, int node) {
			return terrain.lakeId.get(node) == lake && surface[node] < level;
		}
	}
}
