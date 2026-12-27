package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelStarts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;

/** One possible spring in each complete group of eight river heads in lattice order. */
final class CreekSprings {
	private static final int GROUP = 8;
	private int used = -1;

	boolean available(int index, int heads) {
		return index / GROUP < heads / GROUP && index / GROUP != this.used;
	}

	void placed(int index) {
		this.used = index / GROUP;
	}

	/** Test the upstream end of the fitted creek, not the downstream river that it joins. */
	static boolean site(ChannelStarts terrain, ErosionState state, int node, int downhill) {
		var grid = state.lattice;
		if (!state.active(node) || state.lakeId.get(node) >= 0 || grid.onBorder(node)) return false;
		boolean leaking = terrain.leaking(state, node);
		double rise = 0;
		for (int k = 0; k < grid.offset.length; k++) {
			int other = node + grid.offset[k];
			if (!state.active(other) || state.lakeId.get(other) >= 0) continue;
			if (terrain.leaking(state, other) != leaking) return true;
			rise = Math.max(rise, (state.z[other] - state.z[node]) * grid.inverseDistance[k]);
		}
		if (downhill < 0) return false;
		// The hillside steepens behind the spring and flattens at its outflow.
		double run = grid.spacing * (node % grid.width != downhill % grid.width && node / grid.width != downhill / grid.width
			? Math.sqrt(2) : 1);
		double fall = (state.z[node] - state.z[downhill]) / run;
		return rise >= 0.14 && fall >= 0 && fall <= 0.08 && rise >= 2 * fall;
	}
}
