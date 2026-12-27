package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import java.util.Arrays;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelStarts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Steady water balance on the final FAST lake beds. Rates use the solver's normalized runoff units. */
final class LakeWaterBalance {
	private static final double VISIBLE_DEPTH = 1.0;
	private static final double HUMID_EVAPORATION = 0.85;
	private static final double DRY_EVAPORATION = 1.65;
	private static final double INFILTRATION = 0.15;
	private static final double ARID_FLOOR_SHARE = 0.25;

	record Pool(int lake, int spill, int outlet, double bed, double sill, double level, boolean visible,
		double catchment, double exposedRunoff, double rainfall, double evaporation, double infiltration, double overflow) {
		double residual() {
			return catchment + exposedRunoff + rainfall - evaporation - infiltration - overflow;
		}
	}

	private LakeWaterBalance() {}

	// Only the coordinator may wait after the current batch has drained.
	private static void checkWorker(SolveControl control) {
		if (control instanceof LiveSolveControl live) live.checkpoint(false);
		else control.check();
	}

	@Nullable
	static Baseline prepareBaseline(ErosionState state, FlowRouting flow, LakeRouting.Basins basins, SolveControl control) {
		if (basins.nodes().length == 0) return null;
		int size = state.lattice.size;
		// The baseline and sediment load coexist during the sediment traversal.
		long scratchBytes = 2L * Float.BYTES * size;
		int words = Math.ceilDiv(size, Long.SIZE);
		long maskBytes = (long) words * Long.BYTES;
		if (AdmissionCollector.freeHeap() < scratchBytes + maskBytes) return null;
		long[] affected = new long[words];
		int count = 0;
		int[] members = basins.nodes();
		for (int i = 0; i < members.length; i++) {
			if ((i & 0xffff) == 0) control.check();
			if (mark(affected, members[i])) count++;
		}
		int steps = 0;
		for (int spill : basins.spills()) {
			if (spill < 0) continue;
			for (int node = flow.receiver[spill]; node >= 0 && mark(affected, node); node = flow.receiver[node]) {
				if ((steps++ & 0xffff) == 0) control.check();
				count++;
			}
		}
		long orderBytes = (2L * count + 16L * flow.chunkCount) * Integer.BYTES;
		if (AdmissionCollector.freeHeap() < scratchBytes + orderBytes) return null;
		return new Baseline(state, flow, affected);
	}

	private static boolean mark(long[] affected, int node) {
		int word = node >>> 6;
		long bit = 1L << node;
		if ((affected[word] & bit) != 0L) return false;
		affected[word] |= bit;
		return true;
	}

	/** Builds the local-last baseline after sediment reads each node's local-first discharge. */
	static final class Baseline {
		private final ErosionState state;
		private final FlowRouting flow;
		private final double cellArea;
		final int[][] ordered;
		final int[] counts;
		long[] affected;
		float[] donorSums;

		private Baseline(ErosionState state, FlowRouting flow, long[] affected) {
			this.state = state;
			this.flow = flow;
			this.cellArea = state.lattice.cellArea();
			this.ordered = new int[flow.chunkCount][];
			this.counts = new int[flow.chunkCount];
			this.affected = affected;
			this.donorSums = new float[state.lattice.size];
		}

		void finish() {
			donorSums = null;
			affected = null;
		}

		private void settleAffected(LakeRouting.Basins basins, RowParallel rows, float[] bed, Pool[] pools,
			double[] incoming, SolveControl control) {
			rows.forTasks(flow.chunkCount, chunk -> {
				int[] order = ordered[chunk];
				for (int q = 0; q < counts[chunk]; q++) {
					if ((q & 0xffff) == 0) checkWorker(control);
					int node = order[q];
					int receiver = flow.receiver[node];
					float discharge = sumDonors(basins, pools, node, receiver);
					if (receiver >= 0) {
						int lake = state.lakeId.get(node);
						if (lake < 0) {
							discharge += (float) (state.runoff[node] * cellArea);
						} else {
							incoming[lake] += discharge;
							if (node == basins.spills()[lake]) {
								var pool = settle(state, basins, bed, lake, receiver, incoming[lake], cellArea);
								pools[lake] = pool;
								float overflow = (float) pool.overflow();
								if (overflow > 0f) discharge = overflow;
							}
						}
					}
					flow.area[node] = discharge;
				}
			});
			// The planing that follows does not count them.
			Arrays.fill(ordered, null);
		}
		private float sumDonors(LakeRouting.Basins basins, Pool[] pools, int node, int receiver) {
			Lattice lattice = state.lattice;
			boolean edge = receiver < 0 && lattice.onBorder(node);
			int x = edge ? node % lattice.width : 0;
			int z = edge ? node / lattice.width : 0;
			float sum = 0f;
			// Reverse DFS visits a node's donors in the reverse of the lattice's direction order.
			for (int k = 7; k >= 0; k--) {
				if (edge) {
					int nx = x + Lattice.DX[k];
					int nz = z + Lattice.DZ[k];
					if (nx < 0 || nz < 0 || nx >= lattice.width || nz >= lattice.height) continue;
				}
				int donor = node + lattice.offset[k];
				if (flow.receiver[donor] != node) continue;
				int lake = state.lakeId.get(donor);
				if (lake < 0) sum += flow.area[donor];
				else if (donor == basins.spills()[lake]) sum += (float) pools[lake].overflow();
			}
			return sum;
		}
	}

	static Pool[] apply(ErosionState state, FlowRouting flow, LakeRouting.Basins basins, RowParallel rows,
		double channelThreshold, SolveControl control) {
		return apply(state, flow, basins, rows, channelThreshold, control, null, null);
	}

	static Pool[] apply(ErosionState state, FlowRouting flow, LakeRouting.Basins basins, RowParallel rows,
		double channelThreshold, SolveControl control, @Nullable Baseline baseline, @Nullable StackWorkspace workspace) {
		Pool[] pools = budget(state, flow, basins, rows, control, baseline);
		if (basins.nodes().length == 0) return pools;
		float[] bed = state.bed();
		double cellArea = state.lattice.cellArea();

		boolean closed = false;
		for (Pool pool : pools) {
			if (pool == null) continue;
			state.flags[pool.outlet()] &= ~NodeFlags.LAKE_OUTLET;
			closed |= pool.overflow() == 0.0;
		}
		int[] queue = closed ? new int[basins.nodes().length] : null;
		for (Pool pool : pools) {
			if (pool == null) continue;
			control.check();
			if (pool.overflow() > 0.0) {
				if (state.active(pool.outlet())) state.flags[pool.outlet()] |= NodeFlags.LAKE_OUTLET;
			} else {
				retreat(state, flow, basins, bed, pool, queue, cellArea, control);
			}
		}
		if (closed) {
			flow.buildStack(state, rows);
			if (channelThreshold > 0.0) {
				pruneRetreatedChannels(state, flow, basins.nodes(), queue, channelThreshold, control, workspace);
				return pools;
			}
			// A dry sink has no water endpoint for a stored channel. Only reaches with a wet or physical
			// boundary receiver are drawable. The inflows they contributed were already booked above.
			rows.forTasks(flow.chunkCount, chunk -> {
				for (int q = flow.chunkStart[chunk], end = flow.chunkStart[chunk + 1]; q < end; q++) {
					if ((q & 0xffff) == 0) checkWorker(control);
					int node = flow.stack[q];
					if (state.lakeId.get(node) >= 0 || !state.active(node) || flow.area[node] < channelThreshold) continue;
					int next = flow.receiver[node];
					if (next < 0 || state.active(next) && state.lakeId.get(next) < 0 && flow.area[next] < channelThreshold) {
						flow.area[node] = 0f;
					}
				}
			});
		}
		return pools;
	}

	/** Routes only overflow downstream in flow.area, leaving lake beds, outlets and receivers intact. */
	static Pool[] budget(ErosionState state, FlowRouting flow, LakeRouting.Basins basins, RowParallel rows,
		SolveControl control, @Nullable Baseline baseline) {
		Pool[] pools = new Pool[basins.spills().length];
		if (basins.nodes().length == 0) return pools;
		double[] incoming = new double[pools.length];
		if (baseline == null) {
			settleAll(state, flow, basins, rows, state.bed(), pools, incoming, state.lattice.cellArea(), control, false);
		} else {
			baseline.settleAffected(basins, rows, state.bed(), pools, incoming, control);
		}
		return pools;
	}

	/** Preserve FlowRouting's local-first addition order on land outside the lake's drainage path. */
	static void accumulateForIncision(ErosionState state, FlowRouting flow, LakeRouting.Basins basins, RowParallel rows,
		SolveControl control) {
		settleAll(state, flow, basins, rows, state.bed(), null, new double[basins.spills().length],
			state.lattice.cellArea(), control, true);
	}

	private static void settleAll(ErosionState state, FlowRouting flow, LakeRouting.Basins basins, RowParallel rows,
		float[] bed, @Nullable Pool[] pools, double[] incoming, double cellArea, SolveControl control, boolean localFirst) {
		int width = state.lattice.width;
		rows.forRows(state.lattice.height, (from, to) -> {
			if (localFirst) {
				for (int i = from * width; i < to * width; i++) {
					flow.area[i] = NodeFlags.fixed(state.flags[i]) ? 0f : (float) (cellArea * state.runoff[i]);
				}
			} else {
				Arrays.fill(flow.area, from * width, to * width, 0f);
			}
		});
		// Chunks contain whole receiver trees, including every member of each lake. Walk donors before receivers,
		// and send the water budget's overflow across the spill exactly once.
		rows.forTasks(flow.chunkCount, chunk -> {
			int first = flow.chunkStart[chunk];
			for (int q = flow.chunkStart[chunk + 1] - 1; q >= first; q--) {
				if ((q & 0xffff) == 0) checkWorker(control);
				int node = flow.stack[q];
				int receiver = flow.receiver[node];
				if (receiver < 0) continue;
				int lake = state.lakeId.get(node);
				float discharge = flow.area[node];
				if (lake < 0) {
					if (!localFirst) {
						discharge += (float) (state.runoff[node] * cellArea);
						flow.area[node] = discharge;
					}
				} else {
					incoming[lake] += discharge;
					if (node != basins.spills()[lake]) continue;
					var pool = settle(state, basins, bed, lake, receiver, incoming[lake], cellArea);
					if (pools != null) pools[lake] = pool;
					discharge = (float) pool.overflow();
					if (localFirst || discharge > 0f) flow.area[node] = discharge;
				}
				flow.area[receiver] += discharge;
			}
		});
	}

	/** Only cells exposed by a retreat can start a newly dry chain of drawable channels. */
	private static void pruneRetreatedChannels(ErosionState state, FlowRouting flow, int[] lakeNodes, int[] queue,
		double threshold, SolveControl control, @Nullable StackWorkspace workspace) {
		boolean starts = RiverPieces.STARTS.on();
		int tail = 0;
		for (int i = 0; i < lakeNodes.length; i++) {
			if ((i & 0xffff) == 0) control.check();
			int node = lakeNodes[i];
			if (state.active(node) && state.lakeId.get(node) < 0 && flow.area[node] < threshold) queue[tail++] = node;
		}
		// Discharge on unchanged dry links only grows downstream. A dry receiver below the
		// cutoff therefore needs an upstream walk only after exposure or after a channel is removed.
		for (int visited = 0; tail > 0; visited++) {
			if ((visited & 0xffff) == 0) control.check();
			int node = queue[--tail];
			for (int delta : state.lattice.offset) {
				int donor = node + delta;
				if (flow.receiver[donor] != node || !state.active(donor) || state.lakeId.get(donor) >= 0
					|| flow.area[donor] < threshold) continue;
				if (starts) {
					if (state.retreatedDischarge == null) {
						state.retreatedDischarge = workspace == null ? new Int2FloatOpenHashMap() : workspace.retreat(state);
					}
					state.retreatedDischarge.put(donor, flow.area[donor]);
				}
				flow.area[donor] = 0f;
				if (tail == queue.length) queue = Arrays.copyOf(queue, queue.length * 2);
				queue[tail++] = donor;
			}
		}
	}

	/** Leave the erosion and floor inputs alone. Reconsider exposed lake beds with the final channel mask. */
	static void channels(HydrologyInput input, ErosionState state, FlowRouting flow) {
		channels(input, state, flow, null);
	}

	static void channels(HydrologyInput input, ErosionState state, FlowRouting flow, @Nullable StackWorkspace workspace) {
		if (state.retreatedDischarge != null) {
			if (state.fans == null) {
				var entries = state.retreatedDischarge.int2FloatEntrySet().fastIterator();
				while (entries.hasNext()) {
					var entry = entries.next();
					flow.area[entry.getIntKey()] = entry.getFloatValue();
				}
			}
			if (workspace == null) state.retreatedDischarge = null;
			else workspace.releaseRetreat();
		}
		ChannelStarts.prepare(input, state, flow, true);
	}

	private static Pool settle(ErosionState state, LakeRouting.Basins basins, float[] bed, int lake, int outlet,
		double incoming, double cellArea) {
		int start = basins.starts()[lake];
		int end = basins.starts()[lake + 1];
		int[] nodes = basins.nodes();
		double sill = state.lakeLevel[lake];
		double lowest = sill;
		double rainSum = 0.0;
		double runoffSum = 0.0;
		double cellsAtSpill = 0.0;
		for (int q = start; q < end; q++) {
			int node = nodes[q];
			double elevation = floor(state, bed, node);
			lowest = Math.min(lowest, elevation);
			rainSum += state.rain[node];
			runoffSum += state.runoff[node];
			cellsAtSpill += floodedFraction(sill, elevation);
		}

		// The basin uses mean local climate. Exposed floor gives effective runoff, while covered floor
		// receives precipitation directly. A one-block shore band interpolates sub-cell water coverage.
		int cells = end - start;
		double rain = rainSum / cells;
		double runoff = runoffSum / cells;
		double dryness = Math.clamp((2.0 - rain) / 1.75, 0.0, 1.0);
		double evaporation = HUMID_EVAPORATION + dryness * (DRY_EVAPORATION - HUMID_EVAPORATION);
		// At sharp climate boundaries cap direct rain at the loss plus displaced land runoff.
		double losses = evaporation + INFILTRATION + runoff;
		rain = Math.min(rain, losses);
		double demand = losses - rain;
		double supply = incoming + runoffSum * cellArea;
		double floorArea = cells * cellArea;
		// In arid basins a damp exposed floor loses water before a permanent pool can form.
		// Fade out this loss between desert runoff and the ordinary rain floor.
		double aridity = Math.clamp((0.25 - runoff) / 0.15, 0.0, 1.0);
		double floorLoss = demand * ARID_FLOOR_SHARE * aridity;
		double spillArea = cellsAtSpill * cellArea;
		double level = sill;
		double wetArea = spillArea;
		double spillDemand = demand * spillArea + floorLoss * (floorArea - spillArea);
		double overflow = Math.max(0.0, supply - spillDemand);
		if (supply < spillDemand && supply <= floorLoss * floorArea) {
			level = lowest;
			wetArea = 0.0;
		} else if (supply < spillDemand) {
			double lo = lowest;
			double hi = sill;
			double target = (supply - floorLoss * floorArea) / ((demand - floorLoss) * cellArea);
			var curve = Double.isFinite(lo) && Double.isFinite(hi) && Double.isFinite(target)
				? CoverageCurve.build(state, bed, nodes, start, end) : null;
			for (int i = 0; i < 32; i++) {
				double middle = (lo + hi) * 0.5;
				double covered = curve == null ? Double.NaN : curve.coverageAwayFromTarget(middle, target);
				if (!Double.isFinite(covered)) covered = coverage(state, bed, nodes, start, end, middle);
				if (covered < target) lo = middle;
				else hi = middle;
			}
			level = (lo + hi) * 0.5;
			wetArea = cellArea * coverage(state, bed, nodes, start, end, level);
		}
		boolean visible = level - lowest >= VISIBLE_DEPTH || overflow > 0.0;
		double exposedArea = floorArea - wetArea;
		double floorEvaporation = Math.min(supply, exposedArea * floorLoss);
		return new Pool(lake, basins.spills()[lake], outlet, lowest, sill, level, visible, incoming,
			exposedArea * runoff, wetArea * rain, wetArea * evaporation + floorEvaporation,
			wetArea * INFILTRATION, overflow);
	}

	private static double coverage(ErosionState state, float[] bed, int[] nodes, int from, int to, double level) {
		double coverage = 0.0;
		for (int q = from; q < to; q++) coverage += floodedFraction(level, floor(state, bed, nodes[q]));
		return coverage;
	}

	private static double floodedFraction(double level, double bed) {
		return Math.clamp((level - bed) / VISIBLE_DEPTH, 0.0, 1.0);
	}

	private static float floor(ErosionState state, float[] bed, int node) {
		return bed[node] + (state.lakeBedFill == null ? 0f : state.lakeBedFill.get(node));
	}

	/** Prefix elevations for the partially flooded cells in the one-block shore band. */
	private record CoverageCurve(float[] elevations, double[] prefix, double prefixRoundoff) {
		static CoverageCurve build(ErosionState state, float[] bed, int[] nodes, int start, int end) {
			float[] elevations = new float[end - start];
			for (int i = 0; i < elevations.length; i++) {
				float elevation = floor(state, bed, nodes[start + i]);
				if (!Float.isFinite(elevation)) return null;
				elevations[i] = elevation;
			}
			Arrays.sort(elevations);
			double[] prefix = new double[elevations.length + 1];
			double roundoff = 0.0;
			for (int i = 0; i < elevations.length; i++) {
				double sum = prefix[i];
				double elevation = elevations[i];
				double next = sum + elevation;
				// FastTwoSum gives the exact addition error with the larger operand first.
				double lost = Math.abs(sum) >= Math.abs(elevation) ? (sum - next) + elevation : (elevation - next) + sum;
				if (lost != 0.0) roundoff = Math.nextUp(roundoff + Math.abs(lost));
				prefix[i + 1] = next;
			}
			return new CoverageCurve(elevations, prefix, roundoff);
		}

		/** Returns NaN when the comparison still needs the original-order sum. */
		double coverageAwayFromTarget(double level, double target) {
			int wet = 0;
			int end = elevations.length;
			while (wet < end) {
				int middle = (wet + end) >>> 1;
				if (elevations[middle] < level) wet = middle + 1;
				else end = middle;
			}
			int full = 0;
			end = wet;
			while (full < end) {
				int middle = (full + end) >>> 1;
				if (level - elevations[middle] >= VISIBLE_DEPTH) full = middle + 1;
				else end = middle;
			}
			int partial = wet - full;
			if (partial == 0) return full; // The original sum contains only zeros and ones.
			double floorSum = prefix[wet] - prefix[full];
			double shore = Math.fma(partial, level, -floorSum);
			double estimate = full + shore;
			// Earlier prefix errors cancel in the difference. Bound the remaining prefix errors,
			// the three curve operations, the old depth subtractions (at most one block),
			// and the old additions (each partial sum at most the cell count).
			double cells = elevations.length;
			double error = 2.0 * (prefixRoundoff + Math.ulp(floorSum) + Math.ulp(shore) + Math.ulp(estimate)
				+ partial * Math.ulp(1.0) + cells * Math.ulp(cells));
			return Math.abs(estimate - target) > error ? estimate : Double.NaN;
		}
	}

	private static void retreat(ErosionState state, FlowRouting flow, LakeRouting.Basins basins, float[] bed,
		Pool pool, int[] queue, double cellArea, SolveControl control) {
		int lake = pool.lake();
		float level = (float) pool.level();
		state.lakeLevel[lake] = pool.visible() ? level : Float.NaN;
		state.lakeOutlet[lake] = -1;
		int first = basins.starts()[lake];
		int end = basins.starts()[lake + 1];
		int tail = 0;
		for (int q = first; q < end; q++) {
			int node = basins.nodes()[q];
			float height = floor(state, bed, node);
			flow.receiver[node] = -1;
			flow.direction[node] = -1;
			if (pool.visible() && height < level) {
				state.z[node] = level;
				queue[tail++] = node;
			} else {
				state.z[node] = height;
				state.flags[node] &= ~(NodeFlags.LAKE | NodeFlags.FILLED);
			}
		}

		// Continue incoming streams down exposed bed to a surviving pool where there is a downhill path.
		// The old spill and any exposed depressions without such a path stay closed.
		int wet = tail;
		int[] offset = state.lattice.offset;
		for (int head = 0; head < tail; head++) {
			if ((head & 0xffff) == 0) control.check();
			int receiver = queue[head];
			for (int direction = 0; direction < 8; direction++) {
				int donor = receiver + offset[direction];
				if (state.lakeId.get(donor) == lake && (state.flags[donor] & NodeFlags.LAKE) == 0
					&& flow.receiver[donor] < 0 && state.z[donor] >= state.z[receiver]) {
					flow.receiver[donor] = receiver;
					flow.direction[donor] = (byte) ((direction + 4) & 7);
					queue[tail++] = donor;
				}
			}
		}
		for (int i = tail - 1; i >= wet; i--) {
			int node = queue[i];
			flow.area[node] += (float) (cellArea * state.runoff[node]);
			flow.area[flow.receiver[node]] += flow.area[node];
		}
		for (int q = first; q < end; q++) {
			int node = basins.nodes()[q];
			if ((state.flags[node] & NodeFlags.LAKE) != 0) continue;
			state.lakeId.set(node, -1);
			if (flow.receiver[node] < 0) flow.area[node] = 0f;
		}
	}
}
