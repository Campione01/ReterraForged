package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import java.lang.management.ManagementFactory;
import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** A submerged deposit grows continuously as its front advances. Distances and heights are in blocks. */
final class LakeFanBeds {
	private static final double FRONT_SLOPE = 0.70;
	private static final double SHELF_DROP = 2.25;
	private final ErosionState state;
	private final float[] bed;
	private final int[] nodes, rank, lakeOf, queue;
	private final double[] supply;
	private final SolveControl control;
	private int count;
	private double ceiling;

	LakeFanBeds(ErosionState state, float[] bed, int[] nodes, int[] source, int[] distance,
			int[] queue, double[] supply, SolveControl control) {
		this.state = state;
		this.bed = bed;
		this.nodes = nodes;
		this.queue = queue;
		this.rank = source;
		this.lakeOf = distance;
		this.supply = supply;
		this.control = control;
	}

	/** Redistribute only submerged fill after the water balance has fixed the shoreline. */
	void settle(FlowRouting flow, LakeRouting.Basins basins, ErosionParameters params, LakeDeltas.Report report) {
		var clock = Boolean.getBoolean("rtf.fluvial.memoryMetrics") ? ManagementFactory.getThreadMXBean() : null;
		long start = clock == null ? 0 : clock.getCurrentThreadCpuTime();
		double paid = report.volume;
		double minimum = Math.max(1, params.lakeFillDepth);
		Arrays.fill(supply, 0);
		// The rank column still holds the paying inlet of each cell. A lake
		// that retreated keeps the exposed part of its original deposit.
		for (int cell = 1; cell < nodes.length; cell++) {
			if ((cell & 0xffff) == 0) control.check();
			int node = nodes[cell];
			int inlet = rank[cell];
			if (inlet == 0 || (state.flags[node] & NodeFlags.LAKE) == 0) continue;
			float cover = state.lakeBedFill.get(node);
			if (cover == 0) continue;
			int lake = state.lakeId.get(node);
			if (cover > state.lakeLevel[lake] - minimum - bed[node]) continue;
			supply[inlet] += cover;
			lakeOf[inlet] = lake;
			state.lakeBedFill.set(node, 0);
			report.nodes--;
			report.volume -= cover * state.lattice.cellArea();
		}
		int fans = 0;
		// Inlets are in raster order, independent of worker and traversal order.
		for (int cell = 1; cell < nodes.length; cell++) {
			if (!(supply[cell] > 0)) continue;
			var front = new LakeFanFront(state, flow, nodes[cell], params.seed, supply[cell]);
			lay(basins, lakeOf[cell], front, supply[cell], minimum, report);
			fans++;
		}
		if (clock != null) {
			long cpu = clock.getCurrentThreadCpuTime() - start;
			System.err.println("RTF_LAKE_FANS inlets=" + fans + " paid=" + paid + " placed=" + report.volume
				+ " cells=" + report.nodes + " cpuNanos=" + cpu);
		}
	}

	// The limiting slope is measured from the lake floor up to the falling shelf.
	// At each distance both bounds increase monotonically with the reach.
	private static double thickness(double room, double distance, double reach) {
		if (distance >= reach) return 0;
		double fraction = distance / reach;
		double shelf = Math.max(0, room - SHELF_DROP * fraction * fraction);
		return Math.min(shelf, FRONT_SLOPE * (reach - distance));
	}

	private void offer(int node, int lake, LakeFanFront front) {
		if ((state.flags[node] & NodeFlags.LAKE) == 0 || state.lakeId.get(node) != lake
			|| ceiling <= bed[node] + (double) state.lakeBedFill.get(node)) return;
		int width = state.lattice.width;
		double distance = front.distance(node % width, node / width) * state.lattice.spacing;
		queue[count] = node;
		rank[count++] = Float.floatToRawIntBits((float) distance);
	}

	// Extend the window only as far as a lobe can reach. When the lake list is
	// cheaper, finish from that list and leave already queued cells in place.
	private boolean extend(LakeRouting.Basins basins, int lake, LakeFanFront front, int old, int radius) {
		var grid = state.lattice;
		int from = basins.starts()[lake], to = basins.starts()[lake + 1];
		if (2L * radius + 1 >= Math.sqrt(to - from)) {
			for (int k = from; k < to; k++) {
				if ((k & 0xffff) == 0) control.check();
				int node = basins.nodes()[k];
				if (Math.abs(node % grid.width - front.x) > old || Math.abs(node / grid.width - front.z) > old) {
					offer(node, lake, front);
				}
			}
			return true;
		}
		int west = Math.max(0, front.x - radius), east = Math.min(grid.width - 1, front.x + radius);
		int south = Math.min(grid.height - 1, front.z + radius);
		for (int z = Math.max(0, front.z - radius); z <= south; z++) {
			if ((z & 127) == 0) control.check();
			for (int x = west; x <= east; x++) {
				if (Math.abs(x - front.x) > old || Math.abs(z - front.z) > old) offer(z * grid.width + x, lake, front);
			}
		}
		return false;
	}

	private double added(int i, double reach) {
		int node = queue[i];
		double room = ceiling - bed[node];
		// Spend the same fraction of the room left by earlier fans. A pair of
		// lobes can overlap without ever switching owners along a bisector.
		double left = room - state.lakeBedFill.get(node);
		return left * (thickness(room, Float.intBitsToFloat(rank[i]), reach) / room);
	}

	private double volume(double reach) {
		double sum = 0;
		for (int i = 0; i < count; i++) sum += added(i, reach);
		return sum;
	}

	/** Fit the reach to the paid volume in node heights. Only the final interpolation writes to the lake. */
	void lay(LakeRouting.Basins basins, int lake, LakeFanFront front, double load, double minimum, LakeDeltas.Report report) {
		count = 0;
		ceiling = state.lakeLevel[lake] - minimum;
		double spacing = state.lattice.spacing;
		double low = 0, high = spacing * Math.max(1, Math.sqrt(load / 8));
		double below = 0, above;
		int radius = -1;
		boolean complete = false;
		while (true) {
			control.check();
			if (!complete) {
				int outer = (int) Math.ceil(high * LakeFanFront.MAX_REACH / spacing);
				complete = extend(basins, lake, front, radius, outer);
				radius = outer;
			}
			above = volume(high);
			if (above >= load) break;
			low = high;
			below = above;
			if (complete && volume(Double.POSITIVE_INFINITY) <= load) {
				high = Double.POSITIVE_INFINITY;
				above = volume(high);
				break;
			}
			high *= 2;
		}
		for (int step = 0; step < 18 && Double.isFinite(high); step++) {
			double mid = (low + high) * 0.5;
			double laid = volume(mid);
			if (laid < load) {
				low = mid;
				below = laid;
			} else {
				high = mid;
				above = laid;
			}
		}
		double share = above <= load ? 1 : (load - below) / (above - below);
		for (int i = 0; i < count; i++) {
			if ((i & 0xffff) == 0) control.check();
			int node = queue[i];
			float old = state.lakeBedFill.get(node);
			double a = added(i, low);
			double target = old + a + share * (added(i, high) - a);
			float fill = (float) target;
			if (fill > target) fill = Math.nextDown(fill);
			if (fill <= old) continue;
			state.lakeBedFill.set(node, fill);
			if (old == 0) report.nodes++;
			report.volume += ((double) fill - old) * state.lattice.cellArea();
		}
	}
}
