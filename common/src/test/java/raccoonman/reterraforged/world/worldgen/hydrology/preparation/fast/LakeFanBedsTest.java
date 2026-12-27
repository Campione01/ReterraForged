package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

import static org.junit.jupiter.api.Assertions.*;

class LakeFanBedsTest {
	private static final int WIDTH = 129, RADIUS = 48, CENTRE = 64 * WIDTH + 64;
	private static final int INLET = CENTRE - RADIUS;
	private static final int LEVEL = 100, DEPTH = 24, LOAD = 9000;

	@Test void aLobedFrontFallsFromTheShallowsToTheLakeFloor() {
		float[] floor = lake(INLET);
		assertEquals(LEVEL - 1, floor[INLET]);
		boolean shelf = false;
		for (int i = INLET + 1; i <= CENTRE; i++) {
			double fall = floor[i - 1] - floor[i];
			assertTrue(fall >= 0 && fall <= 8, "fall at " + (i - INLET) + " = " + fall);
			double depth = LEVEL - floor[i];
			if (depth >= 2 && depth <= 4) shelf = true;
		}
		assertTrue(shelf);
		assertEquals(LEVEL - DEPTH, floor[CENTRE]);
		int fronts = 0;
		for (int i = 0; i < floor.length; i++) {
			if (!edge(floor, i)) continue;
			fronts++;
			for (int step : new int[]{1, WIDTH, WIDTH - 1, WIDTH + 1}) {
				int run = 1;
				while (edge(floor, i + run * step)) run++;
				assertTrue(run <= 12, "straight front of " + run + " cells from " + i);
			}
		}
		assertTrue(fronts > 12);
	}

	private static boolean edge(float[] floor, int i) {
		if (floor[i] <= LEVEL - DEPTH || floor[i] >= LEVEL) return false;
		return floor[i - 1] == LEVEL - DEPTH || floor[i + 1] == LEVEL - DEPTH
			|| floor[i - WIDTH] == LEVEL - DEPTH || floor[i + WIDTH] == LEVEL - DEPTH;
	}

	@Test void twoInletsShareOneShelfWithoutAPartingTrench() {
		float[] floor = lake(INLET, CENTRE - 45 + 16 * WIDTH);
		for (int row = 0; row <= 16; row++) {
			int at = INLET + 8 + row * WIDTH;
			assertTrue(floor[at] >= LEVEL - 4, "gap at " + row);
			if (row != 0) assertTrue(Math.abs(floor[at] - floor[at - WIDTH]) <= 1);
		}
	}

	private static float[] lake(int... inlets) {
		var grid = new Lattice(WIDTH, WIDTH, 8);
		float[] bed = new float[grid.size], one = new float[grid.size];
		byte[] land = new byte[grid.size];
		Arrays.fill(bed, LEVEL + 1);
		Arrays.fill(one, 1);
		Arrays.fill(land, (byte) 1);
		int[] members = new int[grid.size];
		int count = 0;
		for (int z = -RADIUS; z <= RADIUS; z++) for (int x = -RADIUS; x <= RADIUS; x++) {
			if (x * x + z * z > RADIUS * RADIUS) continue;
			int i = CENTRE + z * WIDTH + x;
			members[count++] = i;
			bed[i] = LEVEL - DEPTH;
		}
		for (int inlet : inlets) bed[inlet - 1] += LOAD;
		var state = new ErosionState(grid, bed, land, one, one, 0);
		int spill = CENTRE + RADIUS;
		int lake = state.addLake(LEVEL, spill + 1);
		for (int i = 0; i < count; i++) {
			int node = members[i];
			state.z[node] = LEVEL;
			state.flags[node] |= NodeFlags.LAKE;
			state.lakeId.set(node, lake);
		}
		var basins = new LakeRouting.Basins(new int[]{spill}, new int[]{0, count}, Arrays.copyOf(members, count));
		var flow = new FlowRouting(grid);
		Arrays.fill(flow.receiver, -1);
		flow.chunkCount = 1;
		flow.chunkStart[1] = flow.stackSize = inlets.length;
		for (int i = 0; i < inlets.length; i++) {
			int donor = inlets[i] - 1;
			state.z[donor] -= LOAD;
			state.lastDrop.set(donor, LOAD);
			flow.receiver[donor] = inlets[i];
			flow.area[donor] = 100000;
			flow.stack[i] = donor;
		}
		var params = ErosionParameters.builder().set("seed", "42").build();
		double expected = LOAD * grid.cellArea() * inlets.length;
		try (var rows = new RowParallel(1)) {
			var report = LakeDeltas.deposit(state, flow, params, rows, SolveControl.NONE, null, null, false);
			assertEquals(expected, report.inletVolume);
			double paid = report.volume;
			assertEquals(expected, paid, expected * 0.02);
			report.finish(flow, basins, params);
			float[] floor = state.finalElevation();
			double total = 0;
			for (int node : basins.nodes()) {
				assertTrue(floor[node] <= LEVEL - 1 && floor[node] >= LEVEL - DEPTH);
				total += (floor[node] - bed[node]) * grid.cellArea();
			}
			assertEquals(paid, total, paid * 0.02);
			assertEquals(total, report.volume, total * 1e-5);
			assertEquals(LEVEL, state.lakeLevel[lake]);
			assertEquals(spill + 1, state.lakeOutlet[lake]);
			return floor;
		}
	}
}
