package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GorgeRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverFans;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;

/** Preserve closed lake links and recalculate discharge on the routed ground before extracting the network. */
final class FanRouting {
	private FanRouting() {}

	static void apply(HydrologyInput input, ErosionState terrain, FlowRouting flow, ChannelNetwork.Parameters channels,
		ErosionParameters erosion, LakeRouting.Basins basins, RowParallel rows, StackWorkspace workspace) {
		var report = RiverFans.lay(terrain, flow, channels, erosion, input.originX, input.originZ, input.control);
		if (report.raisedNodes == 0) return;
		flow.routeFans(terrain, erosion, input.control);
		GorgeRouting.keep(terrain, flow);
		flow.buildStack(terrain, rows);
		if (basins.nodes().length == 0) flow.accumulateArea(terrain, rows);
		else discharge(terrain, flow, basins, rows);
		workspace.finishTraversal();
	}

	/** Keep each open spill's settled overflow. Between dry nodes, the receiver gets at least
	 * the donor's discharge, even at a sink. Channel starts handle the exposed endpoints. */
	static void discharge(ErosionState state, FlowRouting flow, LakeRouting.Basins basins, RowParallel rows) {
		double cell = state.lattice.cellArea();
		byte[] flags = state.flags;
		rows.forTasks(flow.chunkCount, chunk -> {
			int first = flow.chunkStart[chunk], end = flow.chunkStart[chunk + 1];
			for (int q = first; q < end; q++) {
				int node = flow.stack[q];
				if ((flags[node] & NodeFlags.LAKE) == 0) flow.area[node] = 0f;
			}
			for (int q = end - 1; q >= first; q--) {
				int node = flow.stack[q], next = flow.receiver[node];
				if (next < 0) continue;
				if ((flags[node] & NodeFlags.LAKE) == 0) flow.area[node] += (float) (cell * state.runoff[node]);
				else if (basins.spills()[state.lakeId.get(node)] != node) continue;
				if ((flags[next] & NodeFlags.LAKE) == 0) flow.area[next] += flow.area[node];
			}
		});
	}
}
