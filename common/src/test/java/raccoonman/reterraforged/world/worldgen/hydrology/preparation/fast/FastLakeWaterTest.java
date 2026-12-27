package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologicalConditioner;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeEvolution;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeFillReturn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class FastLakeWaterTest {
	@Test
	void fanDrainagePreservesSpillWaterAndDeliversDryRunoffToTheSink() {
		var grid = new Lattice(7, 5, 1);
		int head = 2 * grid.width + 1, spill = head + 1, river = spill + 1, sink = river + 1;
		byte[] land = new byte[grid.size];
		float[] ones = new float[grid.size];
		Arrays.fill(land, head, sink + 1, HydrologyInput.LAND);
		Arrays.fill(ones, 1);
		var state = new ErosionState(grid, new float[grid.size], land, ones, ones, 0);
		state.lakeId.set(spill, state.addLake(10, river));
		state.flags[spill] |= NodeFlags.LAKE;
		var basins = new LakeRouting.Basins(new int[]{spill}, new int[]{0, 1}, new int[]{spill});
		var flow = new FlowRouting(grid);
		flow.chunkCount = 1;
		flow.chunkStart[1] = flow.stackSize = 4;
		for (int i = 0; i < 4; i++) {
			flow.stack[i] = sink - i;
			flow.receiver[sink - i] = i == 0 ? -1 : sink - i + 1;
			flow.area[sink - i] = 50;
		}
		try (var rows = new RowParallel(1)) {
			FanRouting.discharge(state, flow, basins, rows);
		}
		assertArrayEquals(new float[]{1, 50, 51, 51}, Arrays.copyOfRange(flow.area, head, sink + 1));
	}

	@Test
	void aWetBasinFillsToItsSill() {
		var full = FastPreparation.solveDetailed(bowl(2f, 1));
		var state = full.terrain();
		assertEquals(1, state.lakeCount);
		assertEquals(30.0, state.lakeLevel[0], 0.01);
		assertTrue(state.lakeOutlet[0] >= 0);
		assertTrue(full.result().stored.vectors.lakeNodes[0] > 0);
		assertEquals(full.result().contentHash, FastPreparation.solve(bowl(2f, 4)).contentHash);
	}

	@Test
	void tooLittleSupplyLeavesDryBedAndNoOutlet() {
		var dry = FastPreparation.solveDetailed(bowl(0.001f, 1));
		var state = dry.terrain();
		assertEquals(1, state.lakeCount);
		assertTrue(Float.isNaN(state.lakeLevel[0]), "the same shallow-water budget must dry the lake");
		assertEquals(-1, state.lakeOutlet[0]);
		assertEquals(0, dry.result().stored.vectors.lakeNodes[0]);
		assertTrue(dry.network().reaches.stream().noneMatch(reach -> reach.fromLake >= 0));
		int center = 4 * 13 + 5;
		assertEquals(16f, state.finalElevation()[center]);
		var sample = new BlockSample();
		dry.result().reader().sample(5 * 8, 4 * 8, 16, sample);
		assertFalse(Double.isFinite(sample.water));
	}

	@Test
	void climateRunoffSuppliesLakesAcrossWorkerWidths() {
		var input = bowl(0.001f, 4);
		var bounds = ClimateRunoffControls.ControlBounds.enclosing(input.originX, input.originZ, input.spacing, input.width, input.height);
		var wet = ClimateRunoffControls.build(42L, "0".repeat(64), "fast-lake-test", bounds,
			(x, z, sample) -> sample.set(0.8f, 0.65f, 40f, ClimateRunoffControls.Biome.TROPICAL_RAINFOREST), SolveControl.NONE);
		var climate = FastPreparation.solveDetailed(input.withClimateRunoff(wet));
		assertEquals(1, climate.terrain().lakeCount);
		assertTrue(Float.isFinite(climate.terrain().lakeLevel[0]), "wet runoff must feed the previously dry lake");
		assertTrue(climate.result().stored.vectors.lakeNodes[0] > 0);
		for (int i = 0; i < input.rain.length; i++) assertEquals(input.rain[i], climate.terrain().rain[i]);
		for (int workers : new int[] {8, 16}) {
			assertEquals(climate.result().contentHash, FastPreparation.solve(bowl(0.001f, workers).withClimateRunoff(wet)).contentHash);
		}
	}

	@Test
	void overflowAloneFeedsTheNextLakeAndDownstream() {
		var chain = chain(5f);
		var first = chain.pools[0];
		var second = chain.pools[1];
		assertEquals(first.sill(), first.level());
		assertEquals(second.sill(), second.level());
		assertEquals(3.45, first.overflow(), 1e-6);
		assertEquals(first.overflow(), second.catchment(), 1e-6);
		assertEquals(0.35, second.overflow(), 1e-6);
		assertEquals(second.overflow(), chain.flow.area[second.outlet()], 1e-6);
		assertEquals(0, first.residual(), 1e-6);
		assertEquals(0, second.residual(), 1e-6);
	}

	@Test
	void aRetreatedPoolStillReceivesWaterAndClosesItsSpill() {
		var chain = chain(3.8f);
		var upper = chain.pools[0];
		var lower = chain.pools[1];
		assertEquals(upper.overflow(), lower.catchment(), 1e-6);
		assertTrue(lower.visible());
		assertTrue(lower.level() > 7.0 && lower.level() < lower.sill());
		assertEquals(0.0, lower.overflow());
		assertEquals(-1, chain.state.lakeOutlet[1]);
		assertEquals(-1, chain.flow.receiver[lower.spill()]);
		assertEquals(0.0, chain.flow.area[lower.outlet()]);
		assertEquals(0, lower.residual(), 1e-6);
	}

	@Test
	void aDryLakeInAChainConsumesTheInflowWithoutFeedingTheOldOutlet() {
		var chain = chain(2f);
		var upper = chain.pools[0];
		var lower = chain.pools[1];
		assertEquals(upper.overflow(), lower.catchment(), 1e-6);
		assertFalse(lower.visible());
		assertEquals(0.0, lower.overflow());
		assertEquals(-1, chain.state.lakeId.get(lower.spill()));
		assertEquals(-1, chain.state.lakeOutlet[1]);
		assertEquals(0.0, chain.flow.area[lower.outlet()]);
		assertEquals(0, lower.residual(), 1e-6);
	}

	@Test
	void exposedDesertFloorDriesMarginalPoolsButKeepsWellFedOnes() {
		var climate = ClimateRunoffControls.build(42L, "0".repeat(64), "desert",
			new ClimateRunoffControls.ControlBounds(0, 0, 1, 1),
			(x, z, sample) -> sample.set(0.8f, -0.7f, 40f, ClimateRunoffControls.Biome.DESERT), SolveControl.NONE);
		int dry = 0;
		for (float inflow : new float[] {3.1f, 3.2f, 4f, 5f}) {
			var valley = valley(inflow);
			valley.lowerClimate(0.25f, climate.weightAt(0, 0));
			var pool = valley.apply().pools[1];
			assertEquals(0.0, pool.residual(), 1e-6);
			if (!pool.visible()) {
				dry++;
				assertEquals(-1, valley.state.lakeOutlet[1]);
				assertEquals(0f, valley.flow.area[valley.state.lakeOutlet[0]]);
			}
			assertEquals(inflow >= 4f, pool.visible());
		}
		assertEquals(2, dry);
	}

	@Test
	void directRainCannotMakeNetDemandNegativeAtAClimateBoundary() {
		var valley = valley(5f);
		valley.lowerClimate(2f, 0.025f);
		var pool = valley.apply().pools[1];
		assertEquals(pool.catchment() + 2 * 0.025, pool.overflow(), 1e-6);
		assertEquals(0.0, pool.residual(), 1e-6);
	}

	@Test
	void incisionUsesOnlyOverflowAndDirectOutletTributaries() {
		var bowl = bowl(0.001f, 1);
		var erosion = bowl.erosion.toBuilder().set("channelHeadArea", "50").set("streamPowerThreshold", "1").build();
		int outlet = 4 * bowl.width + 3;
		int inlet = 4 * bowl.width + 7;
		int tributary = outlet - bowl.width;
		var input = new HydrologyInput(0, 0, bowl.spacing, bowl.width, bowl.height, 0, bowl.baseElevation, bowl.nodeKind,
			bowl.owned, bowl.erodibility, bowl.rain, erosion, bowl.network, bowl.read, SolveControl.NONE, null, bowl.boundaryMode);
		// One upstream cell alone exceeds channel initiation, but the dry bed consumes its inflow.
		input.rain[inlet] = 1f;
		var closed = FastRealistic.solve(input).terrain();
		assertEquals(-1, closed.lakeOutlet[0]);
		assertEquals(0f, closed.lastDrop.get(outlet));

		input.rain[tributary] = 1f;
		assertTrue(FastRealistic.solve(input).terrain().lastDrop.get(outlet) > 0f);
		input.rain[tributary] = 0.001f;
		input.rain[inlet] = 8f;
		var open = FastRealistic.solve(input).terrain();
		assertTrue(open.lastDrop.get(outlet) > 0f);
		assertEquals(outlet, open.lakeOutlet[0]);
	}

	@Test
	void finalRoutingKeepsLandRunoffWhenIncisionDrainsTheLastLake() {
		var bowl = bowl(2f, 1);
		var erosion = bowl.erosion.toBuilder().set("channelHeadArea", "50").set("streamPowerThreshold", "1")
			.set("lakeMinDepth", "12").set("lakeKeepMargin", "0").set("shallowLakeAreaFactor", "0").build();
		var input = new HydrologyInput(0, 0, bowl.spacing, bowl.width, bowl.height, 0, bowl.baseElevation, bowl.nodeKind,
			bowl.owned, bowl.erodibility, bowl.rain, erosion, bowl.network, bowl.read, SolveControl.NONE, null, bowl.boundaryMode);
		var solved = FastRealistic.solveForPreparation(input, true);
		assertEquals(1, solved.result().conditioning().lakes);
		var state = solved.result().terrain();
		assertTrue(IntStream.range(0, state.lakeId.size()).allMatch(node -> state.lakeId.get(node) < 0));
		var flow = solved.routing();
		var actual = flow.area.clone();
		try (var rows = new RowParallel(1, null, SolveControl.NONE)) {
			flow.accumulateArea(state, rows);
		}
		assertArrayEquals(flow.area, actual);
	}

	@Test
	void bothBreachPassesRequireChannelFormingOverflowBeforeCutting() {
		var params = ErosionParameters.builder().set("channelHeadArea", "1").set("areaChannel", "2")
			.set("streamPowerThreshold", "0").build();
		var profile = new FastRealistic.Profile(0.45, 72, 2.55, 0.375);
		for (boolean connected : new boolean[] {false, true}) {
			for (float inflow : new float[] {3.8f, 5f, 6f}) {
				var valley = valley(inflow);
				var state = valley.state;
				int outlet = state.lakeOutlet[1];
				state.runoff[outlet] = 40f; // Strong local discharge cannot pay for a notch.
				LakeEvolution.initFloors(state, params);
				try (var rows = new RowParallel(1, null, SolveControl.NONE)) {
					valley.flow.buildStack(state, rows);
					var pools = LakeWaterBalance.budget(state, valley.flow, valley.basins, rows, SolveControl.NONE, null);
					assertEquals(pools[0].overflow(), pools[1].catchment(), 1e-6);
					assertEquals(outlet, state.lakeOutlet[1], "defer retreat until after sediment");
					assertTrue(valley.flow.area[outlet] >= 40f);
					float before = state.z[outlet];
					SpillBreaches.open(state, valley.flow, valley.basins, pools, params, 72, profile,
						new HydrologicalConditioner.Report(), connected, SolveControl.NONE);
					assertEquals(inflow == 6f, state.z[outlet] < before);
				}
			}
		}
	}

	@Test
	void anAmbiguousCurveComparisonKeepsTheOriginalBisectionBranch() {
		float extent = 0x1.0p54f;
		var chain = valley(3.8f, new float[] {22, 10, 18, -extent, -0.5f, 12}, extent).apply();
		var pool = chain.pools[1];
		// At the first midpoint (0), the original coverage is 1.5. The sorted prefix loses the -0.5
		// elevation and estimates 1.0. The supply requires between 1 and 1.5 cells, so that midpoint must lower hi.
		assertEquals(-0x1.0p22, pool.level());
		assertEquals(0.25, pool.rainfall());
	}

	@Test
	void sedimentBaselineAddsDryDonorsBeforeLocalRunoff() {
		var lattice = new Lattice(9, 5, 1.0);
		int junction = 2 * lattice.width + 2;
		int westDonor = junction - 1;
		int northDonor = junction - lattice.width;
		int dryOutlet = junction + 1;
		int spill = 2 * lattice.width + 7;
		int lakeOutlet = spill + 1;
		float[] ground = new float[lattice.size];
		float[] rock = new float[lattice.size];
		float[] rain = new float[lattice.size];
		float[] runoff = new float[lattice.size];
		byte[] land = new byte[lattice.size];
		Arrays.fill(rock, 1f);
		Arrays.fill(rain, 2f);
		for (int node : new int[] {westDonor, northDonor, junction, spill}) land[node] = 1;
		ground[westDonor] = ground[northDonor] = 30f;
		ground[junction] = 20f;
		ground[spill] = 10f;
		runoff[westDonor] = runoff[northDonor] = 1f;
		float localRunoff = 0x1.0p24f;
		runoff[junction] = localRunoff;
		var state = new ErosionState(lattice, ground, land, rock, rain, runoff, 0);
		state.lakeId.set(spill, state.addLake(16f, lakeOutlet));
		state.flags[spill] |= NodeFlags.LAKE;
		state.z[spill] = 16f;
		var basins = new LakeRouting.Basins(new int[] {spill}, new int[] {0, 1}, new int[] {spill});
		var flow = new FlowRouting(lattice);
		Arrays.fill(flow.receiver, -1);
		Arrays.fill(flow.direction, (byte) -1);
		flow.receiver[westDonor] = flow.receiver[northDonor] = junction;
		flow.receiver[junction] = dryOutlet;
		flow.receiver[spill] = lakeOutlet;
		flow.direction[westDonor] = flow.direction[junction] = flow.direction[spill] = 0;
		flow.direction[northDonor] = 2;
		var params = ErosionParameters.builder().set("sediment", "true").build();
		try (var rows = new RowParallel(1, null, SolveControl.NONE)) {
			flow.buildStack(state, rows);
			flow.accumulateArea(state, rows);
			// Each unit donor rounds away when added separately to 2^24.
			assertEquals(localRunoff, flow.area[junction]);
			var baseline = LakeWaterBalance.prepareBaseline(state, flow, basins, SolveControl.NONE);
			assertNotNull(baseline);
			// The final drainage can differ from the incision drainage. Its local terms must replace stale areas.
			Arrays.fill(flow.area, Float.NaN);
			LakeDeltas.deposit(state, flow, params, rows, SolveControl.NONE, baseline, null, true);
			assertEquals(localRunoff + 2f, flow.area[junction]);
			assertEquals(1f, flow.area[westDonor]);
			LakeWaterBalance.budget(state, flow, basins, rows, SolveControl.NONE, baseline);
			assertTrue(Arrays.stream(baseline.ordered).allMatch(Objects::isNull), "nothing counts these lists after the last budget");
		}
	}

	/** The rule of the shores leaves no pit behind, so the test digs one into the ground that has joined. */
	@Test
	void theWorkersThatFindAPitInANewShoreDrainTheOldOne() {
		String[] rows = {
			"######.######",
			"######o######",
			"#~~~~~~~~~~~#",
			"#fffffffffff#",
			"#############"};
		var lattice = new Lattice(rows[0].length() + 2, rows.length + 2, 1.0);
		float[] ground = new float[lattice.size];
		float[] height = new float[lattice.size];
		float[] one = new float[lattice.size];
		byte[] land = new byte[lattice.size];
		Arrays.fill(one, 1f);
		for (int z = 0; z < rows.length; z++) {
			for (int x = 0; x < rows[z].length(); x++) {
				int node = (z + 1) * lattice.width + x + 1;
				land[node] = 1;
				// A flooded lake rises a little from its outlet. Its shore was filled when it stood three blocks higher.
				switch (rows[z].charAt(x)) {
					case '~' -> {
						ground[node] = 15f;
						height[node] = 20f + 0.001f * Math.max(1, Math.abs(x - 6));
					}
					case 'f' -> {
						ground[node] = 12f;
						height[node] = 23f;
					}
					case 'o' -> ground[node] = height[node] = 19.99f;
					case '.' -> ground[node] = height[node] = 10f;
					default -> ground[node] = height[node] = 30f;
				}
			}
		}
		var state = new ErosionState(lattice, ground, land, one, one, 0);
		int lake = state.addLake(20f, 2 * lattice.width + 7);
		int pit = 4 * lattice.width + 7;
		for (int node = 0; node < lattice.size; node++) {
			if (!state.active(node)) continue;
			state.z[node] = height[node];
			if (ground[node] != 15f) continue;
			state.lakeId.set(node, lake);
			state.flags[node] |= NodeFlags.LAKE;
		}
		var flow = new FlowRouting(lattice);
		var params = ErosionParameters.builder().set("dither", "0").build();
		var drained = new ArrayList<Integer>();
		try (var workers = new RowParallel(4, null, SolveControl.NONE)) {
			LakeRouting.rebuild(state, flow, params, workers, SolveControl.NONE);
			int[] receivers = flow.receiver.clone();
			byte[] flags = state.flags.clone();
			assertEquals(0, LakeFillReturn.applyQuick(state, flow, 20, new LakeEvolution(lattice), joined -> {
				drained.add(joined);
				if (joined != 0) state.z[pit] = 0f;
				LakeRouting.rebuild(state, flow, params, workers, SolveControl.NONE);
			}));
			assertEquals(List.of(11, 0), drained);
			assertArrayEquals(receivers, flow.receiver);
			assertArrayEquals(flags, state.flags);
		}
		for (int node = 0; node < lattice.size; node++) {
			if (state.active(node)) assertEquals(height[node], state.z[node]);
			assertEquals(ground[node] == 15f ? lake : -1, state.lakeId.get(node));
		}
	}

	record Chain(ErosionState state, FlowRouting flow, LakeWaterBalance.Pool[] pools) {}

	private record Valley(ErosionState state, FlowRouting flow, LakeRouting.Basins basins) {
		void lowerClimate(float rain, float runoff) {
			for (int i = basins.starts()[1]; i < basins.starts()[2]; i++) {
				int node = basins.nodes()[i];
				state.rain[node] = rain;
				state.runoff[node] = runoff;
			}
		}

		Chain apply() {
			try (var rows = new RowParallel(1, null, SolveControl.NONE)) {
				flow.buildStack(state, rows);
				var pools = LakeWaterBalance.apply(state, flow, basins, rows, 0.01, SolveControl.NONE);
				return new Chain(state, flow, pools);
			}
		}
	}

	static Chain chain(float suppliedRunoff) {
		return valley(suppliedRunoff).apply();
	}

	private static Valley valley(float suppliedRunoff) {
		return valley(suppliedRunoff, new float[] {22, 10, 18, 5, 7, 12}, 12);
	}

	private static Valley valley(float suppliedRunoff, float[] valley, float lowerSill) {
		var lattice = new Lattice(9, 5, 1.0);
		int source = 2 * lattice.width + 1;
		float[] ground = new float[lattice.size];
		float[] rock = new float[lattice.size];
		float[] rain = new float[lattice.size];
		float[] runoff = new float[lattice.size];
		byte[] land = new byte[lattice.size];
		Arrays.fill(rock, 1f);
		Arrays.fill(rain, 0.25f);
		for (int i = 0; i < valley.length; i++) {
			ground[source + i] = valley[i];
			land[source + i] = 1;
		}
		runoff[source] = suppliedRunoff;
		rain[source] = 2f;
		var state = new ErosionState(lattice, ground, land, rock, rain, runoff, 0);
		var flow = new FlowRouting(lattice);
		Arrays.fill(flow.receiver, -1);
		Arrays.fill(flow.direction, (byte) -1);
		for (int i = source; i < source + valley.length; i++) {
			flow.receiver[i] = i + 1;
			flow.direction[i] = 0;
		}
		int upper = state.addLake(18, source + 2);
		int lower = state.addLake(lowerSill, source + 5);
		for (int node : new int[]{source + 1, source + 3, source + 4}) {
			state.lakeId.set(node, node == source + 1 ? upper : lower);
			state.flags[node] |= NodeFlags.LAKE;
			state.z[node] = state.lakeLevel[state.lakeId.get(node)];
		}
		var basins = new LakeRouting.Basins(new int[]{source + 1, source + 4}, new int[]{0, 1, 3},
			new int[]{source + 1, source + 4, source + 3});
		return new Valley(state, flow, basins);
	}

	static HydrologyInput bowl(float rainRate, int workers) {
		int width = 13;
		int height = 9;
		int count = width * height;
		float[] base = new float[count];
		byte[] kind = new byte[count];
		byte[] owned = new byte[count];
		float[] erodibility = new float[count];
		float[] rain = new float[count];
		Arrays.fill(erodibility, 1f);
		Arrays.fill(rain, rainRate);
		float[] valley = {0, 8, 20, 30, 18, 16, 20, 34, 38, 42, 46, 50, 0};
		for (int z = 1; z < height - 1; z++) {
			for (int x = 1; x < width - 1; x++) {
				int node = z * width + x;
				base[node] = z == height / 2 && x < 10 ? valley[x] : 80f;
				kind[node] = HydrologyInput.LAND;
				owned[node] = 1;
			}
		}
		var erosion = ErosionParameters.builder().set("threads", Integer.toString(workers))
			.set("steps", "1").set("upliftSteps", "0").set("dither", "0").set("sediment", "false")
			.set("seaLevel", "0")
			.set("lakeMinArea", "1").set("lakeMinDepth", "2").set("breachMaxDepth", "0")
			.set("streamPowerThreshold", "1.0e12").build();
		var network = new ChannelNetwork.Parameters().set("areaChannel", "50").set("seed", "0");
		return new HydrologyInput(0, 0, 8, width, height, 0, base, kind, owned, erodibility, rain,
			erosion, network, new ReadParameters(), SolveControl.NONE, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
	}
}
