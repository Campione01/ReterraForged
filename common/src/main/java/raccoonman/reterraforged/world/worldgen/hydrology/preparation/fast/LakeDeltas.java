package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import java.util.Arrays;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.QuickRiverColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SedimentTransport;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SparseColumn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Settles incoming sediment on dry links and delivers the remaining channel load to lake shallows. */
final class LakeDeltas {
	/** What a river lays on its own banks beside its bed, at most. */
	private static final double LEVEE_BLOCKS = 1;

	static final class Report {
		int nodes;
		double volume;
		double inletVolume;
		private LakeFanBeds fans;

		void finish(FlowRouting flow, LakeRouting.Basins basins, ErosionParameters params) {
			if (fans == null) return;
			fans.settle(flow, basins, params, this);
			fans = null;
		}
	}

	private LakeDeltas() {
	}

	static Report deposit(ErosionState terrain, FlowRouting flow, ErosionParameters p, RowParallel rows,
			SolveControl control, @Nullable LakeWaterBalance.Baseline baseline, @Nullable QuickRiverColumns shared, boolean reroute) {
		var report = new Report();
		if (!p.sediment) return report;

		if (reroute) flow.seedArea(terrain, rows, 1.0);
		float[] delivery = deliveredSediment(terrain, flow, p, rows, control, baseline, shared, reroute);
		if (baseline != null) baseline.finish();
		if (terrain.lakeCount == 0 || p.lakeFillShare == 0.0) return report;
		// Only the neighbour lookup spans the lattice. The inlet queue and budgets use lake-sized arrays.
		int[] cellAt = shared == null ? new int[terrain.lattice.size] : shared.lakeCells();
		int count = 0;
		for (int i = 0; i < cellAt.length; i++) {
			if ((i & 0xffff) == 0) control.check();
			cellAt[i] = (terrain.flags[i] & NodeFlags.LAKE) != 0 ? ++count : 0;
		}
		var delta = new Deposition(terrain, p, cellAt, count, delivery, control);
		delta.deposit(report);
		return report;
	}

	/** Rain-weighted routing already determines the cut and the carrying capacity of each dry link. */
	private static float[] deliveredSediment(ErosionState terrain, FlowRouting flow, ErosionParameters p, RowParallel rows,
		SolveControl control, @Nullable LakeWaterBalance.Baseline baseline, @Nullable QuickRiverColumns shared, boolean reroute) {
		float[] load = shared == null ? new float[terrain.lattice.size] : shared.sediment();
		float[] area = flow.area;
		float[] runoff = terrain.runoff;
		byte[] flags = terrain.flags;
		long[] affected = baseline == null ? null : baseline.affected;
		float[] donorSums = baseline == null ? null : baseline.donorSums;
		double cellArea = terrain.lattice.cellArea();
		double perCell = p.transportCoefficient / cellArea;
		rows.forTasks(flow.chunkCount, chunk -> {
			int previousReceiver = -1;
			int[] order = null;
			int count = 0;
			int chunkSize = flow.chunkStart[chunk + 1] - flow.chunkStart[chunk];
			for (int q = flow.chunkStart[chunk + 1] - 1, end = flow.chunkStart[chunk]; q >= end; q--) {
				if ((q & 0xffff) == 0) LakeWaterBalance.checkWorker(control);
				int node = flow.stack[q];
				int next = flow.receiver[node];
				// Quick has whole outlet trees. Pass the local-first sum on before the baseline
				// replaces it with the donor-first sum. Both additions follow reverse DFS.
				if (reroute && next >= 0) area[next] += area[node];
				if (next >= 0 && (flags[node] & NodeFlags.LAKE) == 0) {
					double incoming = load[node];
					float loss = terrain.z0[node] - terrain.z[node];
					double cut = loss <= 0 ? 0.0 : Math.max(0.0, Math.min(terrain.lastDrop.get(node), loss));
					double carried = incoming + cut;
					if (carried > 0.0) {
						double settled = settleDry(terrain, flow, p, perCell, node, next, incoming, carried);
						if ((flags[next] & NodeFlags.BASE) == 0 && ((flags[next] & NodeFlags.LAKE) == 0 || area[node] >= p.channelHeadArea)) {
							load[next] += (float) (carried - settled);
						}
					}
				}
				// Sediment has consumed the original area. Build the donor-first value in this walk.
				if (affected != null) {
					if ((affected[node >>> 6] & (1L << node)) != 0L) {
						if (order == null || count == order.length) {
							order = order == null ? new int[Math.min(16, chunkSize)]
								: Arrays.copyOf(order, (int) Math.min(2L * count, chunkSize));
						}
						order[count++] = node;
					} else if (next >= 0 && previousReceiver != node) {
						// In forward DFS the first donor immediately follows its receiver.
						// A leaf's original area is just its local runoff.
						float original = area[node];
						float discharge = 0f + original;
						donorSums[next] += discharge;
						if (!(original > 0.0f)) area[node] = discharge;
					} else {
						float discharge = donorSums[node];
						if (next >= 0) {
							discharge += (float) (runoff[node] * cellArea);
							donorSums[next] += discharge;
						}
						area[node] = discharge;
					}
					previousReceiver = next;
				}
			}
			if (baseline != null) {
				baseline.ordered[chunk] = order;
				baseline.counts[chunk] = count;
			}
		});
		return load;
	}

	private static double settleDry(ErosionState terrain, FlowRouting flow, ErosionParameters p, double perCell,
		int node, int next, double incoming, double carried) {
		if (incoming <= 0.0 || (terrain.flags[node] & (NodeFlags.FIXED | NodeFlags.LAKE_OUTLET)) != 0
			|| terrain.minElevation != null && terrain.minElevation.get(node) != Float.NEGATIVE_INFINITY) return 0.0;
		double length = terrain.lattice.distance[flow.direction[node]];
		double area = flow.area[node];
		float bed = terrain.z[node];
		double slope = Math.max(0.0, (double) bed - terrain.z[next]) / length;
		double excess = carried - perCell * area * slope;
		if (excess <= 0.0) return 0.0;

		// FULL's adaptation length and its implicit capacity after this raise both limit settlement.
		double rise = Math.min(incoming, Math.min(excess * length / (length + p.depositionLength * Math.sqrt(area)),
			excess / (1.0 + perCell * area / length)));
		float lowestDonor = Float.POSITIVE_INFINITY;
		for (int offset : terrain.lattice.offset) {
			int donor = node + offset;
			if (flow.receiver[donor] == node) lowestDonor = Math.min(lowestDonor, terrain.z[donor]);
		}
		rise = Math.min(rise, (double) lowestDonor - p.epsilon - bed);
		if (rise <= 0.0) return 0.0;
		float raised = (float) (bed + rise);
		if ((double) raised - bed > rise) raised = Math.nextDown(raised);
		if (raised <= bed || raised >= lowestDonor) return 0.0;
		// What would rise over the bank is spread on the land beside. It leaves the river all the same.
		terrain.z[node] = Math.max(bed, Math.min(raised, (float) (bank(terrain, flow, node) + LEVEE_BLOCKS)));
		return (double) raised - bed;
	}

	/**
	 * The lower of the two banks, or the node's own ground before the cuts where that is higher: a cut along a slope fills again.
	 * Over it the water spreads its load on the land beside. Asks for no height that another lane may be writing just now.
	 * A side with water or with the fill of a hollow sets no limit.
	 */
	private static double bank(ErosionState terrain, FlowRouting flow, int node) {
		double bank = Double.POSITIVE_INFINITY;
		for (int side = 2; side <= 6; side += 4) {
			int beside = node + terrain.lattice.offset[flow.direction[node] + side & 7];
			if ((terrain.flags[beside] & (NodeFlags.FIXED | NodeFlags.FILLED)) == 0) bank = Math.min(bank, terrain.z0[beside]);
		}
		return Math.max(bank, terrain.z0[node]);
	}

	private static final class Deposition {
		private final ErosionState terrain;
		private final ErosionParameters params;
		private final SolveControl control;
		private final int[] cellAt;
		private final int[] nodes;
		private final int[] source;
		private final int[] distance;
		private final int[] lakeSize;
		private final double[] supply;
		private final double[] storage;
		private final float[] bed;
		private final double cellArea;

		Deposition(ErosionState terrain, ErosionParameters params, int[] cellAt, int count,
			float[] delivery, SolveControl control) {
			this.terrain = terrain;
			this.params = params;
			this.control = control;
			this.cellAt = cellAt;
			// Zero is the sentinel for dry ground and unassigned lake cells.
			nodes = new int[count + 1];
			source = new int[nodes.length];
			distance = new int[nodes.length];
			supply = new double[nodes.length];
			lakeSize = new int[terrain.lakeCount];
			storage = new double[terrain.lakeCount];
			bed = terrain.bed();
			cellArea = terrain.lattice.cellArea();
			for (int node = 0; node < cellAt.length; node++) {
				if ((node & 0xffff) == 0) control.check();
				int cell = cellAt[node];
				if (cell == 0) continue;
				int lake = terrain.lakeId.get(node);
				nodes[cell] = node;
				supply[cell] = delivery[node];
				lakeSize[lake]++;
				storage[lake] += terrain.lakeLevel[lake] - bed[node];
			}
			for (int lake = 0; lake < storage.length; lake++) {
				storage[lake] = Math.max(0.0, SedimentTransport.lakeCap(params, lakeSize[lake], storage[lake]));
			}
		}

		void deposit(Report report) {
			// Keep the surveyed accommodation and the spill budget independent of
			// the shape of the underwater deposit, including in a retreating lake.
			int[] queue = new int[nodes.length - 1];
			int tail = 0;
			for (int cell = 1; cell < nodes.length; cell++) {
				if (!(supply[cell] > 0.0)) continue;
				source[cell] = cell;
				queue[tail++] = cell;
				report.inletVolume += supply[cell] * cellArea;
			}
			int[] limit = new int[lakeSize.length];
			for (int lake = 0; lake < limit.length; lake++) {
				limit[lake] = Math.max(1, (int) Math.ceil(params.lakeDeltaLength * Math.sqrt(lakeSize[lake])));
			}
			for (int head = 0; head < tail; head++) {
				if ((head & 0xffff) == 0) control.check();
				int cell = queue[head];
				int node = nodes[cell];
				int lake = terrain.lakeId.get(node);
				// A hydraulic drawdown can expose a shore. A single sediment pass only spends
				// its delivered load in the accommodation below FULL's minimum water depth.
				int inlet = source[cell];
				double room = terrain.lakeLevel[lake] - Math.max(params.lakeFillDepth, StoredForm.Z_QUANTUM) - bed[node];
				double available = Math.min(room, Math.min(supply[inlet], storage[lake]));
				if (available > 0.0) {
					float rise = (float) available;
					if (rise > available) rise = Math.nextDown(rise);
					if (terrain.lakeBedFill == null) terrain.lakeBedFill = new SparseColumn(terrain.lattice.size, 0f);
					terrain.lakeBedFill.set(node, rise);
					supply[inlet] -= rise;
					storage[lake] -= rise;
					report.nodes++;
					report.volume += rise * cellArea;
				}
				if (distance[cell] >= limit[lake]) continue;
				for (int k = 0; k < 8; k += 2) {
					int neighbor = node + terrain.lattice.offset[k];
					int next = cellAt[neighbor];
					if (terrain.lakeId.get(neighbor) != lake || source[next] != 0) continue;
					source[next] = source[cell];
					distance[next] = distance[cell] + 1;
					queue[tail++] = next;
				}
			}
			if (report.nodes > 0 && RiverPieces.LAKES.on()) {
				report.fans = new LakeFanBeds(terrain, bed, nodes, source, distance, queue, supply, control);
			}
		}
	}
}
