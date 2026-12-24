package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class TarnTerrainTest {
	@Test
	void theOwnedLakeFootprintClassifiesClosedLakesAndIgnoresOutletTerrain() {
		var lattice = new Lattice(7, 5, 12);
		byte[] land = new byte[lattice.size];
		byte[] owned = new byte[lattice.size];
		float[] height = new float[lattice.size];
		float[] drivers = new float[lattice.size];
		float[] rain = new float[lattice.size];
		Arrays.fill(land, HydrologyInput.LAND);
		Arrays.fill(owned, (byte) 1);
		Arrays.fill(drivers, Drivers.erodibility(8)); // flats
		Arrays.fill(rain, 1);
		var state = new ErosionState(lattice, height, land, drivers, rain, 62);
		int tarn = state.addLake(65, -1);
		int lowland = state.addLake(180, 8);
		int empty = state.addLake(200, -1);
		for (int node : new int[] {8, 9, 10, 11, 12, 15}) state.lakeId.set(node, tarn);
		drivers[8] = Drivers.erodibility(13); // mountain
		drivers[9] = Drivers.erodibility(27); // island mountains
		owned[12] = 0;
		state.makeWall(15);
		for (int node : new int[] {16, 17, 18}) state.lakeId.set(node, lowland);
		drivers[16] = Drivers.erodibility(11); // plateau
		var input = new HydrologyInput(0, 0, lattice.spacing, lattice.width, lattice.height, 62,
			height, land, owned, drivers, rain, null, null, null, null);
		var terrain = TarnTerrain.classify(input, state);
		assertEquals(4, terrain.lakeNodes(tarn));
		assertEquals(2, terrain.highlandNodes(tarn));
		assertTrue(terrain.isTarn(tarn), "Half of the lake lies in mountain terrain, even without an outlet");
		assertFalse(terrain.isTarn(lowland), "A high lake with a mountain outlet can still occupy flat country");
		assertFalse(terrain.isTarn(empty));
		assertFalse(terrain.isTarn(-1));
	}

	@Test
	void denseInterleavedLakeVotesAreVisibleAtTheOriginalCancellationBoundary() {
		var grid = new Lattice(258, 258, 4);
		float[] heights = new float[grid.size], drivers = new float[grid.size];
		byte[] land = new byte[grid.size];
		Arrays.fill(land, HydrologyInput.LAND);
		Arrays.fill(heights, 90);
		Arrays.fill(drivers, 1.0f);
		int[] checks = {0}, cancelAt = {2};
		var input = new HydrologyInput(0, 0, grid.spacing, grid.width, grid.height, 62,
			heights, land, land, drivers, drivers, null, null, null, new SolveControl() {
				@Override public boolean cancelled() { return ++checks[0] == cancelAt[0]; }
				@Override public void progress(String stage, double fraction) {}
			});
		var state = new ErosionState(grid, heights, land, drivers, drivers, 62);
		for (int lake = 0; lake < 256; lake++) {
			state.addLake(100, -1);
			for (int row = 1; row <= 256; row++) {
				int node = row * grid.width + lake + 1;
				state.lakeId.set(node, lake);
				drivers[node] = switch (lake & 3) {
					case 0 -> Drivers.MOUNTAIN;
					case 2 -> row > 128 ? Drivers.CLIFF_ROCK : 1.0f;
					case 3 -> row <= 127 ? Drivers.MOUNTAIN : 1.0f;
					default -> 1.0f;
				};
			}
		}
		int[] work = new int[grid.size];
		long[] bits = new long[Math.ceilDiv(grid.size, 64)];
		assertThrows(CancellationException.class, () -> TarnTerrain.classify(input, state, work, bits));
		// Node 65,536 is column 4 of row 254. Earlier votes were already counted
		// and classified when cancelled, without a separate sort or marking pass.
		assertEquals(254, work[0]);
		assertEquals(-254, work[1]);
		assertEquals(1L, bits[0] & 3L);
		Arrays.fill(work, 0);
		Arrays.fill(bits, 0);
		checks[0] = cancelAt[0] = 0;
		assertEquals(65_536, TarnTerrain.classify(input, state, work, bits));
		assertEquals(2, checks[0]);
		var snapshot = TarnTerrain.classify(input, state);
		assertEquals(4, checks[0]);
		for (int lake = 0; lake < 256; lake++) {
			boolean expected = (lake & 1) == 0;
			assertEquals(expected, (bits[lake >>> 6] & (1L << lake)) != 0);
			assertEquals(expected, snapshot.isTarn(lake));
			assertEquals(256, snapshot.lakeNodes(lake));
		}
		assertEquals(128, snapshot.highlandNodes(2));
		assertEquals(127, snapshot.highlandNodes(3));
	}

	@Test
	void sparseLakesReplayInIdOrderThenUseAllDistanceBitsBeforeTheIdTieBreak() {
		var grid = new Lattice(8, 15, 4);
		float[] heights = new float[grid.size], drivers = new float[grid.size];
		byte[] land = new byte[grid.size];
		Arrays.fill(land, HydrologyInput.LAND);
		Arrays.fill(heights, 90);
		Arrays.fill(drivers, Drivers.MOUNTAIN);
		int[] checks = {0};
		var input = new HydrologyInput(0, 0, grid.spacing, grid.width, grid.height, 62,
			heights, land, land, drivers, drivers, null, null, null, new SolveControl() {
				@Override public boolean cancelled() { checks[0]++; return false; }
				@Override public void progress(String stage, double fraction) {}
			});
		var state = new ErosionState(grid, heights, land, drivers, drivers, 62);
		var routing = new FlowRouting(grid);
		Arrays.fill(routing.receiver, -1);
		for (int i = 0; i < grid.size + 17; i++) state.addLake(80, -1);
		// D,D,E is one ulp longer than D,E,D. The equal pair then has donor node order opposite to lake ID order.
		for (int row : new int[] {2, 11, 6}) {
			int donor = row * grid.width + 2, outlet = donor + grid.width + 1;
			int middle = outlet + 1 + (row == 2 ? grid.width : 0), sink = donor + 2 * grid.width + 3;
			state.lakeId.set(donor, state.addLake(100, outlet));
			state.lakeId.set(sink, state.addLake(94, -1));
			state.flags[donor] |= NodeFlags.LAKE;
			state.flags[sink] |= NodeFlags.LAKE;
			state.flags[outlet] |= NodeFlags.LAKE_OUTLET;
			routing.receiver[donor] = outlet;
			routing.receiver[outlet] = middle;
			routing.receiver[middle] = sink;
		}
		var network = ChannelNetwork.extract(state, routing, new ChannelNetwork.Parameters(), 0, 0);
		var terrain = TarnTerrain.classify(input, state);
		assertEquals(48L + RillPlanner.arrayBytes(4L * grid.size), terrain.bytes());
		assertTrue(terrain.isTarn(state.lakeCount - 1));
		assertFalse(terrain.isTarn(grid.size));
		assertEquals(0, terrain.highlandNodes(grid.size));
		checks[0] = 0;
		var probes = new ArrayList<Integer>();
		var grants = new ArrayList<Long>();
		var result = RillPlanner.planForPreparation(input, state, routing, network, (x, z) -> {
			assertEquals(8, x);
			probes.add(z);
			return null;
		}, grants::add);
		assertEquals(List.of(8, 44, 24, 8, 44, 24, 44, 24, 8), probes);
		assertEquals(2 * state.lakeCount + 8, checks[0]);
		assertEquals(9, result.metrics().surveyedColumns());
		assertEquals(3, result.metrics().candidateChains());
		assertEquals(RillPlanner.coarseBytes(grid.size, grid.spacing), grants.getFirst().longValue());
		assertEquals(grants.getFirst(), grants.getLast());
	}

	@Test
	void detailedConnectionPagesKeepWitnessesContactsAndColumnsAcrossDirectoryBoundaries() {
		var links = new RillPlanner.Connections();
		long[] granted = {links.bytes()};
		var donor = new RillPlanner.WetContact(-3, -4, 95, 100, 17, -1);
		var support = new RillPlanner.WetContact(-4, -4, 94, 100, 17, -1);
		var receiver = new RillPlanner.WetContact(253, -4, 88, 89, -1, 32);
		var bank = new RillPlanner.WetContact(254, -4, 87, 89, -1, 32);
		var path = new ArrayList<RillPlan.Column>();
		for (int x = -2; x < 253; x++) path.add(new RillPlan.Column(x, -4, 97, 98, RillPlan.Role.TARN_CREEK));
		var sides = List.of(new RillPlan.Column(0, -5, 94, 98, RillPlan.Role.PLUNGE));
		var geometry = new RillPlanner.Geometry(donor, support, receiver, bank, -2, -4, Math.nextUp(1.0), path, sides, 4, 3, false);
		var witness = new RillPlanner.Witness(-3, -4, 100, 253, -4, 88, 89, 17, -1, 32, 5);
		for (int i = 0; i < 129; i++) {
			var link = new RillPlanner.LakeConnection(witness, Math.nextDown(256.0 - i), path.size() + 1, false, geometry);
			links.append(link, bytes -> granted[0] += bytes);
			assertEquals(links.bytes(), granted[0]);
			assertEquals(link, links.get(i));
		}
		var face = new RillPlanner.LakeConnection(witness, 1.5, 1, true);
		links.append(face, bytes -> granted[0] += bytes);
		assertEquals(face, links.getLast());
		assertEquals(RillPlanner.connectionBytes(130, 129, 129 * 256), granted[0]);
		path.clear();
		assertEquals(255, links.getFirst().geometry().channel().size());
		assertEquals(sides, links.get(128).geometry().poolSides());
		assertThrows(UnsupportedOperationException.class, () -> links.get(127).geometry().channel().removeFirst());
	}

	@Test
	void routedSpillLengthAndMeanGradeUseFixedBlockScaleBoundaries() {
		assertTrue(TarnTerrain.shortPair(256, 17), "A steep 256-block routed spill qualifies");
		assertFalse(TarnTerrain.shortPair(Math.nextUp(256.0), 100));
		assertTrue(TarnTerrain.shortPair(127.5, 1));
		assertFalse(TarnTerrain.shortPair(128, 8), "A long one-in-sixteen bench is outside the waterfall scope");
		assertTrue(TarnTerrain.shortPair(128, Math.nextUp(8.0)));
		assertFalse(TarnTerrain.shortPair(4, 0));
		assertFalse(TarnTerrain.shortPair(Double.NaN, 8));
	}
}
