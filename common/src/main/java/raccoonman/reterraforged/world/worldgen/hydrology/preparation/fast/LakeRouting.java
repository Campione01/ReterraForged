package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ConcurrentSkipListMap;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GorgeRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Routes each connected lake through one spill, with a graded join to its outflow. */
final class LakeRouting {
	private LakeRouting() {
	}

	record Basins(int[] spills, int[] starts, int[] nodes) {
		static final Basins EMPTY = new Basins(new int[0], new int[]{0}, new int[0]);
	}

	/**
	 * Rebuild links only. Spill budgets compute their own discharge on this stack. Ground without a way out is refused on the calling
	 * thread, and the workers can drain other ground after that: a failure of their own would close them.
	 */
	static Basins rebuild(ErosionState terrain, FlowRouting flow, ErosionParameters erosion, RowParallel rows, SolveControl control) {
		var pits = new ConcurrentSkipListMap<Integer, EpochDrainage.InvalidDrainage>();
		rows.forRows(terrain.lattice.height, (from, to) -> {
			try {
				flow.computeReceivers(terrain, erosion, null, from, to);
			} catch (EpochDrainage.InvalidDrainage pit) {
				pits.put(from, pit);
			}
		});
		if (!pits.isEmpty()) throw pits.firstEntry().getValue();
		Basins basins = connect(terrain, flow, control, true);
		GorgeRouting.keep(terrain, flow);
		flow.buildStack(terrain, rows);
		return basins;
	}

	static Basins connect(ErosionState terrain, FlowRouting flow, SolveControl control, boolean joinShore) {
		int[] spill = new int[terrain.lakeCount];
		if (spill.length == 0) return Basins.EMPTY;
		Arrays.fill(spill, -1);
		int[] starts = new int[spill.length + 1];
		int[] offset = terrain.lattice.offset;
		var nearLake = new BitSet();
		for (int i = 0; i < terrain.lattice.size; i++) {
			if ((i & 0xffff) == 0) control.check();
			terrain.flags[i] &= ~NodeFlags.LAKE_OUTLET;
			int lake = terrain.lakeId.get(i);
			if (lake < 0) continue;
			starts[lake + 1]++;
			int root = spill[lake];
			if (root < 0 || terrain.z[i] < terrain.z[root]) {
				if (root >= 0) flow.receiver[root] = flow.direction[root] = -1;
				spill[lake] = i;
			} else {
				flow.receiver[i] = flow.direction[i] = -1;
			}
			if (joinShore) {
				for (int delta : offset) nearLake.set(i + delta);
			}
		}
		for (int lake = 1; lake < starts.length; lake++) starts[lake] += starts[lake - 1];
		int[] members = new int[starts[spill.length]];

		// A dry run tracking the same shore on two successive links can join it at the first downhill inlet.
		// The spill lies below the lake's minimum routing height, so this cannot turn the outflow into a cycle.
		// The inlet test only has candidates when both dry nodes touch a lake.
		for (int i = nearLake.nextSetBit(0), visited = 0; i >= 0; i = nearLake.nextSetBit(i + 1)) {
			if ((visited++ & 0xffff) == 0) control.check();
			if (terrain.lakeId.get(i) >= 0) continue;
			int next = flow.receiver[i];
			if (next < 0 || !nearLake.get(next) || !terrain.active(next) || terrain.lakeId.get(next) >= 0) continue;
			int inlet = -1;
			double bestSlope = 0.0;
			for (int k = 0; k < 8; k++) {
				int wet = i + offset[k];
				int shore = terrain.lakeId.get(wet);
				if (shore < 0) continue;
				double slope = (terrain.z[i] - terrain.z[wet]) * terrain.lattice.inverseDistance[k];
				if (slope > bestSlope && touchesLake(terrain, next, shore)) {
					inlet = k;
					bestSlope = slope;
				}
			}
			if (inlet >= 0) {
				flow.receiver[i] = i + offset[inlet];
				flow.direction[i] = (byte) inlet;
			}
		}

		// A lake is one hydraulic body. Connect its nodes to the minimum by a fixed-order breadth-first walk.
		// The routing surface only orders dry links and spill links. Within a lake the water level is shared.
		int[] queue = flow.stack;
		for (int lake = 0; lake < spill.length; lake++) {
			int root = spill[lake];
			if (root < 0) continue; // A drained basin retains its ID in LakeEvolution.
			int outlet = flow.receiver[root];
			if (outlet < 0 || terrain.lakeId.get(outlet) == lake) throw new EpochDrainage.InvalidDrainage("Lake has no spill");
			terrain.lakeOutlet[lake] = outlet;
			if (terrain.active(outlet)) terrain.flags[outlet] |= NodeFlags.LAKE_OUTLET;
			queue[0] = root;
			int tail = 1;
			for (int q = 0; q < tail; q++) {
				if ((q & 0xffff) == 0) control.check();
				int node = queue[q];
				for (int k = 0; k < 8; k++) {
					int neighbor = node + offset[k];
					if (terrain.lakeId.get(neighbor) != lake || flow.receiver[neighbor] >= 0) continue;
					flow.receiver[neighbor] = node;
					flow.direction[neighbor] = (byte) ((k + 4) & 7);
					queue[tail++] = neighbor;
				}
			}
			System.arraycopy(queue, 0, members, starts[lake], tail);
		}
		return new Basins(spill, starts, members);
	}

	private static boolean touchesLake(ErosionState terrain, int node, int lake) {
		for (int dz : terrain.lattice.offset) {
			if (terrain.lakeId.get(node + dz) == lake) return true;
		}
		return false;
	}

	/**
	 * Keep the initial water band at spill level where it touches the lake. The mouth flares on
	 * entry, while the outflow holds its level to the first shore crossing before it starts to fall.
	 * The level at its mouth can reach up a short river as far as this lake.
	 * With natural courses it is held after they are drawn, and starts to fall no later than at its
	 * first tributary, which has its level from there. An outlet of {@link #addOutlets} falls in its
	 * own second half.
	 */
	static void holdOutflows(ErosionState terrain, ChannelNetwork network, double lakeStrip) {
		int[] first = new int[network.streams.size()];
		Arrays.fill(first, Integer.MAX_VALUE);
		if (network.params.naturalCourses) {
			for (var stream : network.streams) {
				if (stream.receivingStream < 0 || stream.joinStation < 0) continue;
				first[stream.receivingStream] = Math.min(first[stream.receivingStream], stream.joinStation);
			}
		}
		for (int s = 0; s < first.length; s++) {
			var stream = network.streams.get(s);
			int lake = network.reaches.get(stream.reaches[0]).fromLake;
			if (lake < 0 || stream.nodes.length == 0) continue;
			double level = terrain.lakeLevel[lake];
			double startX = stream.x[0];
			double startZ = stream.z[0];
			double reach = Math.max(terrain.lattice.spacing, 0.5 * stream.width[0] + lakeStrip);
			for (int i = 0, end = Math.min(first[s], stream.x.length - 1); i < end; i++) {
				if (Math.hypot(stream.x[i] - startX, stream.z[i] - startZ) > reach) break;
				stream.bed[i] += level - stream.water[i];
				stream.water[i] = level;
			}
		}
	}

	/** The standard builder prepends the lake vertex at a reach head. Where the sill is inside a
	 * receiving reach, join that reach from the spill instead of leaving a branch of dry shore. */
	static void addOutlets(ErosionState terrain, FlowRouting flow, ChannelNetwork network, HydrologyInput input,
		int[] spills) {
		if (spills.length == 0) return;
		boolean[] drawn = new boolean[spills.length];
		for (var stream : network.streams) {
			int lake = network.reaches.get(stream.reaches[0]).fromLake;
			if (lake >= 0) drawn[lake] = true;
		}
		var pending = new HashMap<Integer, List<Integer>>();
		for (int lake = 0; lake < spills.length; lake++) {
			if (spills[lake] < 0 || terrain.lakeOutlet[lake] < 0) continue;
			int outlet = flow.receiver[spills[lake]];
			if (!drawn[lake] && terrain.active(outlet) && terrain.lakeId.get(outlet) < 0) {
				pending.computeIfAbsent(outlet, unused -> new ArrayList<>()).add(lake);
			}
		}
		if (pending.isEmpty()) return;
		Join[] joins = new Join[spills.length];
		for (int s = 0; s < network.streams.size() && !pending.isEmpty(); s++) {
			var stream = network.streams.get(s);
			int index = 0;
			for (int reach : stream.reaches) {
				for (int node : network.reaches.get(reach).nodes) {
					int i = index++;
					if ((i & 0xffff) == 0) input.control.check();
					var lakes = pending.remove(node);
					if (lakes == null) continue;
					for (int lake : lakes) {
						int vertex = joinVertex(stream, i, terrain.lakeLevel[lake]);
						if (vertex >= 0) joins[lake] = new Join(s, reach, vertex, node);
					}
				}
			}
		}
		for (int lake = 0; lake < joins.length; lake++) {
			if (joins[lake] != null) addJoin(terrain, network, input, lake, spills[lake], joins[lake]);
		}
	}

	private record Join(int stream, int reach, int vertex, int node) {}

	private static int joinVertex(ChannelNetwork.Stream stream, int target, double lakeLevel) {
		int at = Arrays.binarySearch(stream.param, target);
		if (at < 0) at = -at - 1;
		for (int i = at; i < stream.param.length && stream.param[i] <= target + 1.0; i++) {
			if (stream.water[i] <= lakeLevel) return i;
		}
		return -1;
	}

	private static void addJoin(ErosionState terrain, ChannelNetwork network, HydrologyInput input, int lake, int spill,
		Join join) {
		var receiving = network.streams.get(join.stream);
		int q = join.vertex;
		double spacing = terrain.lattice.spacing;
		double x = input.originX + (spill % terrain.lattice.width) * spacing;
		double z = input.originZ + (spill / terrain.lattice.width) * spacing;
		double dx = receiving.x[q] - x;
		double dz = receiving.z[q] - z;
		double length = Math.hypot(dx, dz);
		if (length == 0.0) return;
		double level = terrain.lakeLevel[lake];
		double width = Math.min(receiving.width[q], network.params.minWidth);
		double depth = receiving.water[q] - receiving.bed[q];
		var reach = new ChannelNetwork.Reach();
		reach.nodes = new int[0];
		reach.endNode = join.node;
		reach.fromLake = lake;
		reach.downstreamReach = join.reach;
		reach.order = 1;
		reach.stream = network.streams.size();
		reach.length = length;
		var stream = new ChannelNetwork.Stream();
		stream.reaches = new int[]{network.reaches.size()};
		stream.nodes = reach.nodes;
		stream.endNode = join.node;
		stream.receivingStream = join.stream;
		stream.joinWater = receiving.water[q];
		stream.joinStation = q;
		stream.order = reach.order;
		stream.length = length;
		stream.slope = (level - receiving.water[q]) / length;
		stream.mouthVertex = 2;
		stream.x = new double[]{x, x + 0.5 * dx, receiving.x[q]};
		stream.z = new double[]{z, z + 0.5 * dz, receiving.z[q]};
		stream.water = new double[]{level, level, receiving.water[q]};
		stream.bed = new double[]{level - depth, level - depth, receiving.bed[q]};
		stream.width = new double[]{width, width, width};
		stream.baseWidth = stream.width;
		stream.param = new double[]{0.0, 0.5, 1.0};
		network.reaches.add(reach);
		network.streams.add(stream);
	}
}
