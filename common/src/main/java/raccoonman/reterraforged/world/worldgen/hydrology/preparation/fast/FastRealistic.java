package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import java.util.function.IntPredicate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologicalConditioner;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeEvolution;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeFillReturn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeltas;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StreamPowerIncision;

/** Single-pass preparation prototype, before versioned stored-form packing. */
public final class FastRealistic {
	private static final Profile DEFAULT = new Profile(0.45, 72.0, 2.55, 0.375);

	private FastRealistic() {
	}

	/** Absolute FAST coarse columns plus the requested traversal pages. A
	 * refused increase throws before allocation. Zero ends the borrowing. */
	@FunctionalInterface
	public interface StackOwner {
		void fastStackBytes(long liveAndStack);
	}

	public record Profile(double exposureShare, double maxIncision, double maximumLakePerimeterRatio,
		double lakeDrawdownShare) {
		public Profile {
			if (!(exposureShare > 0.0 && exposureShare <= 1.0)
				|| !(maxIncision > 0.0 && Double.isFinite(maxIncision))
				|| !(maximumLakePerimeterRatio >= 1.0 && Double.isFinite(maximumLakePerimeterRatio))
				|| !(lakeDrawdownShare >= 0.0 && lakeDrawdownShare <= 1.0)) {
				throw new IllegalArgumentException("Invalid FAST erosion profile");
			}
		}
	}

	public record Result(ErosionState terrain, ChannelNetwork network, float[] surface, float[] correction,
		byte[] flags, short[] lakes, byte[] rock, HydrologicalConditioner.Report conditioning,
		StreamPowerIncision.Report incision, int initialReshapedLakes, int initialDrainedLakes,
		int deltaNodes, double deltaVolume, int dryShoreNodes, double deltaInletVolume,
		long conditioningNanos, long routingNanos, long incisionNanos, long networkNanos) {
	}

	/** @param rivers what the rivers have brought to the sea, or null in a solve without deltas */
	record Routed(Result result, FlowRouting routing, ClimateRunoffControls.Receipt runoffReceipt, @Nullable RiverDeltas.Rivers rivers) {}

	public static Result solve(HydrologyInput input) {
		return solve(input, DEFAULT);
	}

	public static Result solve(HydrologyInput input, Profile profile) {
		return solve(input, profile, false).result();
	}

	static Routed solveForPreparation(HydrologyInput input, boolean retainRouting) {
		return solve(input, DEFAULT, retainRouting);
	}

	private static Routed solve(HydrologyInput input, Profile profile, boolean retainRouting) {
		var control = input.control;
		control.check();
		long start = System.nanoTime();
		control.progress("conditioning", 0.0);
		var lattice = new Lattice(input.width, input.height, input.spacing);
		var boundary = Boundary.create(input, lattice);
		var runoff = input.climateRunoff == null ? null
			: input.climateRunoff.sample(input.originX, input.originZ, input.spacing, input.width, input.height, control);
		var terrain = boundary.state(input, lattice, runoff);
		var erosion = input.erosion.toBuilder()
			.set("steps", "1")
			.set("upliftSteps", "0")
			.set("strength", Double.toString(input.erosion.strength * profile.exposureShare))
			.set("maxIncision", Double.toString(Math.min(input.erosion.maxIncision, profile.maxIncision)))
			.set("terraces", "false")
			.build();
		terrain.initSlopeLimits(erosion);
		var conditioning = HydrologicalConditioner.condition(terrain, erosion, control);
		int initialReshaped = conditioning.reshapedLakes;
		int initialDrained = conditioning.drainedLakes;
		LakeEvolution.initFloors(terrain, erosion);
		control.check();
		control.progress("conditioning", 1.0);
		long conditioned = System.nanoTime();

		var workspace = new StackWorkspace(input, terrain);
		var flow = workspace.flow();
		var incision = new StreamPowerIncision.Report();
		long routed, incised;
		byte[] rock = new byte[lattice.size];
		var basins = LakeRouting.Basins.EMPTY;
		LakeDeltas.Report deltas;
		try (workspace; var rows = new RowParallel(erosion.threads, input.threadFactory, control)) {
			rows.forRows(lattice.height, (from, to) -> flow.computeReceivers(terrain, erosion, null, from, to));
			if (terrain.lakeCount == 0) {
				workspace.initial(terrain, basins);
				flow.buildStack(terrain, rows);
				workspace.finishTraversal();
				flow.accumulateArea(terrain, rows);
			} else {
				// Keep dry tributaries on their original links. Only the lake's overflow crosses its sill.
				var initial = LakeRouting.connect(terrain, flow, control, false);
				workspace.initial(terrain, initial);
				flow.buildStack(terrain, rows);
				workspace.beforeIncision(terrain, initial);
				LakeWaterBalance.accumulateForIncision(terrain, flow, initial, rows, control);
			}
			control.check();
			routed = System.nanoTime();

			control.progress("erosion", 0.0);
			StreamPowerIncision.apply(terrain, flow, erosion, incision, rows);
			if (terrain.lakeCount > 0) {
				workspace.beforeUpdate(terrain, conditioning.lakeNodes);
				var lakes = new LakeEvolution(lattice);
				// Connect each incised basin before testing its sill. A cut can expose new internal sills.
				workspace.rebuilding(terrain, lakes.update(terrain, erosion) != 0);
				basins = LakeRouting.rebuild(terrain, flow, erosion, rows, control);
				if (erosion.breachMaxDepth > 0.0 && erosion.lakeDrainMax > 0.0) {
					LakeWaterBalance.Pool[] pools = null;
					for (int pass = 0; pass < 2 && basins.nodes().length > 0; pass++) {
						if (pools == null) {
							workspace.beforeSpill(terrain, basins);
							pools = LakeWaterBalance.budget(terrain, flow, basins, rows, control, null);
						}
						if (SpillBreaches.open(terrain, flow, basins, pools, input.erosion, erosion.maxIncision,
							profile, conditioning, pass == 1, control)) {
							int members = basins.nodes().length;
							pools = null;
							basins = LakeRouting.Basins.EMPTY;
							workspace.beforeUpdate(terrain, members);
							workspace.rebuilding(terrain, lakes.update(terrain, erosion) != 0);
							basins = LakeRouting.rebuild(terrain, flow, erosion, rows, control);
						}
					}
				}
				if (basins.nodes().length != 0) {
					// The shores ask where rivers run. A lake upstream may leave too little water for one.
					workspace.beforeSpill(terrain, basins);
					LakeWaterBalance.budget(terrain, flow, basins, rows, control, null);
					var before = basins;
					var after = new LakeRouting.Basins[] {basins};
					LakeFillReturn.applyQuick(terrain, flow, input.network.areaChannel, lakes, joined -> {
						workspace.regained(terrain, before, joined);
						after[0] = LakeRouting.rebuild(terrain, flow, erosion, rows, control);
					});
					basins = after[0];
				}
				// Only the final routing feeds sediment. Without a surviving lake the final budget is a no-op.
				if (erosion.sediment || basins.nodes().length == 0) flow.accumulateArea(terrain, rows);
			}
			workspace.beforeDeposit(terrain, basins, input.erosion.sediment);
			var discharge = input.erosion.sediment ? LakeWaterBalance.prepareBaseline(terrain, flow, basins, control) : null;
			deltas = LakeDeltas.deposit(terrain, flow, input.erosion, rows, control, discharge);
			workspace.settling(terrain, basins, discharge);
			LakeWaterBalance.apply(terrain, flow, basins, rows, input.network.areaChannel, control, discharge);
			workspace.finishTraversal();
			ValleyFloors.plane(terrain, flow, basins, input.erosion, profile, rows, workspace);
			control.progress("erosion", 1.0);
			incised = System.nanoTime();

			rows.forRows(lattice.height, (from, to) -> {
				for (int i = from * lattice.width, end = to * lattice.width; i < end; i++) {
					rock[i] = (byte) Drivers.rockValue(input.baseElevation, input.erodibility, input.rain,
						lattice.width, lattice.height, lattice.spacing, i);
				}
			});
		}

		var channels = new ChannelNetwork.Parameters();
		input.network.asMap().forEach((key, value) -> channels.set(key, value.toString()));
		// The existing C4 draw uses slope, width and valley room to place bends.
		channels.planform = null;
		channels.entrenched = false;
		channels.naturalCourses = CourseRules.enabled();
		control.progress("network", 0.0);
		var network = ChannelNetwork.extract(terrain, flow, channels, input.originX, input.originZ,
			erosion.threads, input.threadFactory);
		float[] surface = terrain.finalElevation();
		for (int i = 0; i < lattice.size; i++) if (!terrain.active(i)) surface[i] = input.baseElevation[i];
		if (channels.naturalCourses) {
			LakeRouting.addOutlets(terrain, flow, network, input, basins.spills());
			try (var rows = new RowParallel(erosion.threads, input.threadFactory, control)) {
				network.drawCourses(terrain, surface, input.owned, input.originX, input.originZ, rows, control,
					StackWorkspace.courses(input, terrain, network));
			}
			LakeRouting.holdOutflows(terrain, network, input.read.lakeStrip);
		} else {
			LakeRouting.holdOutflows(terrain, network, input.read.lakeStrip);
			LakeRouting.addOutlets(terrain, flow, network, input, basins.spills());
		}
		control.progress("network", 1.0);
		long networkBuilt = System.nanoTime();

		FlowRouting routing = retainRouting ? flow : null;
		float[] correction = new float[lattice.size];
		byte[] flags = new byte[lattice.size];
		short[] lakes = new short[lattice.size];
		if (terrain.lakeCount > Short.MAX_VALUE) throw new IllegalStateException("Fast lake IDs exceed stored-form range");
		IntPredicate ocean = node -> boundary.kind[node] == HydrologyInput.OCEAN;
		for (int i = 0; i < lattice.size; i++) {
			if ((i & 0xffff) == 0) control.check();
			byte kind = boundary.kind[i];
			byte f = 0;
			if (input.owned[i] != 0 && (kind == HydrologyInput.LAND || kind == HydrologyInput.OCEAN)) f |= StoredForm.OWNED;
			if (ocean.test(i)) f |= StoredForm.OCEAN;
			else if (!terrain.active(i)) f |= (byte) StoredForm.OUTSIDE;
			if (terrain.active(i)) {
				correction[i] = surface[i] - input.baseElevation[i];
				if (terrain.lakeId.get(i) >= 0) {
					f |= StoredForm.LAKE;
					lakes[i] = (short) (terrain.lakeId.get(i) + 1);
				}
				if ((terrain.flags[i] & NodeFlags.FILLED) != 0) f |= StoredForm.FILLED;
				if (StoredForm.keepsFloor(terrain.flags[i], lattice, ocean, i)) f |= StoredForm.FLOODPLAIN;
				if (network.nodeOrder[i] != 0) f |= StoredForm.CHANNEL;
			}
			flags[i] = f;
		}
		var result = new Result(terrain, network, surface, correction, flags, lakes, rock, conditioning, incision,
			initialReshaped, initialDrained, deltas.nodes, deltas.volume, 0,
			deltas.inletVolume,
			conditioned - start, routed - conditioned, incised - routed, networkBuilt - incised);
		// The columns of the river network have gone. The one that this takes fits in their place.
		var rivers = channels.naturalCourses && RiverDeltas.enabled()
			? RiverDeltas.rivers(input, terrain, network, flow, correction, new float[lattice.size]) : null;
		return new Routed(result, routing, runoff == null ? null : runoff.receipt(), rivers);
	}

	private record Boundary(byte[] kind, boolean[] cut, byte[] divide) {
		static Boundary create(HydrologyInput input, Lattice lattice) {
			byte[] kind = input.nodeKind.clone();
			boolean ownedDivide = input.boundaryMode == HydrologyInput.BoundaryMode.OWNED_DIVIDE;
			boolean[] cut = new boolean[lattice.size];
			byte[] divide = new byte[lattice.size];
			int[] queue = new int[lattice.size];
			int tail = 0;
			int w = lattice.width;
			int h = lattice.height;
			int band = HydrologySolver.FROZEN_BAND;
			for (int i = 0; i < lattice.size; i++) {
				if (kind[i] == HydrologyInput.LAND && input.owned[i] == 0) kind[i] = HydrologyInput.UNOWNED_LAND;
				if (!ownedDivide && kind[i] == HydrologyInput.LAND && lattice.onBorder(i)) kind[i] = HydrologyInput.OUTSIDE;
			}
			for (int i = 0; i < lattice.size; i++) {
				if ((i & 0xffff) == 0) input.control.check();
				if (kind[i] == HydrologyInput.OUTSIDE) {
					int x = i % w;
					int z = i / w;
					for (int zz = Math.max(0, z - band); zz < Math.min(h, z + band + 1); zz++) {
						for (int xx = Math.max(0, x - band); xx < Math.min(w, x + band + 1); xx++) {
							int j = zz * w + xx;
							if (kind[j] == HydrologyInput.LAND) cut[j] = true;
						}
					}
				}
				if (kind[i] == HydrologyInput.FOREIGN_LAND || ownedDivide && lattice.onBorder(i) && !stopsBand(kind[i])) {
					divide[i] = 1;
					queue[tail++] = i;
				}
			}
			for (int head = 0; head < tail; head++) {
				int i = queue[head];
				if (divide[i] > band) continue;
				int x = i % w;
				int z = i / w;
				for (int dir = 0; dir < 8; dir++) {
					int nx = x + Lattice.DX[dir];
					int nz = z + Lattice.DZ[dir];
					if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
					int j = nz * w + nx;
					if (divide[j] != 0 || stopsBand(kind[j])) continue;
					if (nx != x && nz != z && stopsBand(kind[z * w + nx]) && stopsBand(kind[nz * w + x])) continue;
					divide[j] = (byte) (divide[i] + 1);
					queue[tail++] = j;
				}
			}
			return new Boundary(kind, cut, divide);
		}

		private static boolean stopsBand(byte kind) {
			return kind == HydrologyInput.OCEAN || kind == HydrologyInput.UNOWNED_LAND;
		}

		ErosionState state(HydrologyInput input, Lattice lattice, ClimateRunoffControls.Sampled climate) {
			byte[] active = new byte[lattice.size];
			float[] runoff = climate == null ? input.rain : new float[lattice.size];
			for (int i = 0; i < lattice.size; i++) {
				if (this.kind[i] == HydrologyInput.LAND && !this.cut[i] && this.divide[i] == 0) {
					active[i] = 1;
					// Boundary.create already relabels unowned LAND.
					if (climate != null) runoff[i] = climate.weight(i);
				}
			}
			var state = new ErosionState(lattice, input.baseElevation, active, input.erodibility, input.rain, runoff, input.seaLevel);
			for (int i = 0; i < lattice.size; i++) {
				if (this.cut[i] || this.kind[i] == HydrologyInput.OUTSIDE) state.makeWall(i);
				else if (!state.active(i)) state.makeFixedOutlet(i,
					this.kind[i] == HydrologyInput.OCEAN ? (float) input.seaLevel : input.baseElevation[i]);
			}
			if (state.activeCount == 0) {
				throw new FastPreparation.UnsupportedDomainException("Fast preparation requires a solvable owned lattice");
			}
			return state;
		}
	}
}
