package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

import static org.junit.jupiter.api.Assertions.*;

class DryDepositTest {
	private static final int WIDTH = 41, ROW = 20, FOOT = 20;

	/** A river leaves its gorge over a plain of 90: each node of it on the plain, by how much its bed has risen. */
	private static float[] risen(float cut) { return risen(cut, 0); }

	/** As above, the plain rises by so much a node toward one side. */
	private static float[] risen(float cut, float tilt) {
		var grid = new Lattice(WIDTH, WIDTH, 12);
		float[] base = new float[grid.size], one = new float[grid.size];
		byte[] land = new byte[grid.size];
		Arrays.fill(one, 1);
		Arrays.fill(land, (byte) 1);
		for (int i = 0; i < grid.size; i++) base[i] = i % WIDTH < FOOT ? 120 + 12 * (FOOT - i % WIDTH) : 90 - 0.01F * (i % WIDTH - FOOT);
		for (int i = 0; i < grid.size; i++) base[i] += tilt * (i / WIDTH - ROW);
		var state = new ErosionState(grid, base.clone(), land, one, one, 0);
		var flow = new FlowRouting(grid);
		Arrays.fill(flow.receiver, -1);
		int outlet = ROW * WIDTH + WIDTH - 3;
		state.makeFixedOutlet(outlet, base[outlet]);
		flow.chunkCount = 1;
		flow.stack[flow.stackSize++] = outlet;
		for (int i = outlet - 1; i >= ROW * WIDTH + 2; i--) {
			flow.receiver[i] = i + 1;
			flow.area[i] = 3000;
			flow.stack[flow.stackSize++] = i;
			int x = i % WIDTH;
			state.z[i] -= x < FOOT ? 30 : cut;
			state.lastDrop.set(i, x < FOOT ? 30 : 0);
		}
		flow.chunkStart[1] = flow.stackSize;
		float[] before = state.z.clone(), rise = new float[WIDTH];
		try (var rows = new RowParallel(1)) {
			LakeDeltas.deposit(state, flow, ErosionParameters.builder().set("seed", "42").build(), rows, SolveControl.NONE, null, null, false);
		}
		for (int x = FOOT; x < WIDTH - 3; x++) rise[x] = state.z[ROW * WIDTH + x] - before[ROW * WIDTH + x];
		return rise;
	}

	@Test void aRiverOnAPlainBuildsNoPillar() {
		float[] rise = risen(0);
		float most = 0;
		for (float r : rise) most = Math.max(most, r);
		assertTrue(most > 0.5F, "nothing is laid down: " + most);
		assertTrue(most <= 1.01F, "a bed " + most + " over the plain beside it");
	}

	@Test void alongAHillsideTheBedFillsToItsOldGroundAndNotToTheUpperBank() {
		for (float cut : new float[] {0, 5}) {
			float most = 0;
			for (float r : risen(cut, 4)) most = Math.max(most, r);
			assertTrue(most > cut - 1 && most > 0.5F, "cut by " + cut + ", filled by " + most);
			assertTrue(most <= cut + 1.01F, "a bed " + (most - cut) + " over the hillside");
		}
	}

	@Test void aTrenchFillsUpToItsBanks() {
		float[] rise = risen(5);
		float most = 0;
		for (float r : rise) most = Math.max(most, r);
		assertTrue(most > 4, "the trench keeps " + (5 - most));
		assertTrue(most <= 6.01F, "a bed " + (most - 5) + " over the plain beside it");
	}
}
