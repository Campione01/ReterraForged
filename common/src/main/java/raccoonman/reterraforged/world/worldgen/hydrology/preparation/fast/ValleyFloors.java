package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FloorShape;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LateralPlanation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.QuickRiverColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;

/** The valley floors of the settled FAST terrain. One pass of the FULL solve's lateral planation stands for all its steps. */
final class ValleyFloors {
	private ValleyFloors() {
	}

	/** Rivers and lakes keep their links, levels and discharge. What the pass takes leaves the landmass, like the load that no lake holds. */
	static void plane(ErosionState terrain, FlowRouting flow, LakeRouting.Basins basins, ErosionParameters full,
		FastRealistic.Profile profile, RowParallel rows, StackWorkspace workspace, QuickRiverColumns shared) {
		workspace.beforePlaning(terrain, basins);
		float[] before = shared == null ? terrain.z.clone() : shared.beforePlaning(terrain.z);
		holdShores(terrain, basins);
		var planation = shared == null ? LateralPlanation.ofOneStep(terrain.lattice, workspace::planing) : shared.planation(workspace::planing);
		planation.apply(terrain, flow, ofOneStep(full, profile), new LateralPlanation.Report(), rows);
		rows.forTasks(flow.chunkCount, chunk -> settle(terrain, flow, full, before, chunk));
		workspace.planed();
	}

	static ErosionParameters ofOneStep(ErosionParameters full, FastRealistic.Profile profile) {
		return full.toBuilder()
			// The amounts of a step, for the one step that makes the whole cut.
			.set("gradedDrop", Double.toString(full.gradedDrop * full.steps))
			.set("lateralPerStep", Double.toString(full.lateralPerStep * full.steps))
			// A graded river is steeper by as much as its erosion is weaker.
			.set("alluvialSlope", Double.toString(full.alluvialSlope / profile.exposureShare()))
			.build();
	}

	/** No later flood lowers a lake behind a shore that falls below its water. */
	private static void holdShores(ErosionState terrain, LakeRouting.Basins basins) {
		for (int node : basins.nodes()) {
			if ((terrain.flags[node] & NodeFlags.LAKE) == 0) continue;
			float level = terrain.lakeLevel[terrain.lakeId.get(node)];
			for (int offset : terrain.lattice.offset) {
				int shore = node + offset;
				if (terrain.active(shore) && (terrain.flags[shore] & NodeFlags.LAKE) == 0 && terrain.minElevation.get(shore) < level) {
					terrain.minElevation.set(shore, level);
				}
			}
		}
	}

	/**
	 * Downstream first, as FULL's next step would. Ground over a cut falls back to the slope that its rock can hold, or to the side
	 * slope of a floor of its own shape, or keeps the one it had, and planed ground falls to its receiver.
	 */
	private static void settle(ErosionState terrain, FlowRouting flow, ErosionParameters full, float[] before, int chunk) {
		float[] z = terrain.z;
		for (int q = flow.chunkStart[chunk], end = flow.chunkStart[chunk + 1]; q < end; q++) {
			int node = flow.stack[q], receiver = flow.receiver[node];
			// A closed lake has no receiver.
			if (receiver < 0 || NodeFlags.fixed(terrain.flags[node])) continue;
			if (z[receiver] < before[receiver]) {
				double run = terrain.lattice.distance[flow.direction[node]];
				double side = terrain.floorRule == null ? terrain.slopeLimit(node, receiver, run, full)
					: FloorShape.sideSlope(terrain.kRock[node], full);
				double rise = Math.max(side * run, before[node] - before[receiver]);
				float wall = (float) (z[receiver] + rise);
				if (z[node] > wall) z[node] = terrain.floorAt(node, wall, z[node]);
			}
			if (z[node] > z[receiver]) continue;
			float planed = z[node];
			z[node] = z[receiver] + full.epsilon;
			// Ground that drains out of the valley stands over its floor.
			if (z[node] - planed > LateralPlanation.FLOOR_TOLERANCE_BLOCKS) terrain.flags[node] &= ~NodeFlags.FLOODPLAIN;
		}
	}
}
