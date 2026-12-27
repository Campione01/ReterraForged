package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.IntUnaryOperator;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.QuickSolveMemoryTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
class ValleyFloorsTest {
	private static final int SIDE = 300;

	private static HydrologyInput land(int workers, boolean floors) {
		var in = QuickSolveMemoryTest.hollows(SIDE, true, workers, SolveControl.NONE);
		// So small a land has brooks only, whose floors are narrow. The solver's own width does not ask for this one.
		in.network.widthCoefficient *= 3.0;
		return floors ? in : with(in, "areaFloodplain", "1.0e12");
	}

	private static HydrologyInput with(HydrologyInput in, String key, String value) {
		var erosion = in.erosion.toBuilder().set(key, value).build();
		return new HydrologyInput(in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel, in.baseElevation, in.nodeKind,
			in.owned, in.erodibility, in.rain, erosion, in.network, in.read, in.control, null, in.boundaryMode);
	}

	/** Once with floors of the solver's own width, once with those that have sides of their own. */
	private static void withEachFloor(Runnable check) {
		check.run();
		FastCoursesTest.with(RiverPieces.FLOORS, () -> {
			check.run();
			return null;
		});
	}

	@Test
	void largeRiversGetFloorsThatDrainAndLakesKeepTheirWater() { withEachFloor(ValleyFloorsTest::checkFloorsAndLakes); }

	private static void checkFloorsAndLakes() {
		var solved = FastRealistic.solveForPreparation(land(4, true), true);
		var planed = solved.result().terrain();
		var flow = solved.routing();
		var plain = FastRealistic.solve(land(4, false)).terrain();
		assertTrue(planed.lakeCount > 10, () -> "only " + planed.lakeCount + " lakes");
		assertEquals(plain.lakeCount, planed.lakeCount);
		assertArrayEquals(plain.lakeLevel, planed.lakeLevel);
		assertArrayEquals(plain.lakeOutlet, planed.lakeOutlet);

		int floors = 0, shores = 0;
		for (int node = 0; node < planed.lattice.size; node++) {
			assertEquals(0, plain.flags[node] & NodeFlags.FLOODPLAIN);
			assertEquals(plain.lakeId.get(node), planed.lakeId.get(node));
			if (!planed.active(node) || planed.lakeId.get(node) >= 0) {
				assertEquals(plain.z[node], planed.z[node]);
				continue;
			}
			if ((planed.flags[node] & NodeFlags.FLOODPLAIN) != 0) floors++;
			int receiver = flow.receiver[node];
			if (receiver >= 0) assertTrue(planed.z[node] > planed.z[receiver], "node " + node + " does not drain");
			for (int offset : planed.lattice.offset) {
				int lake = planed.lakeId.get(node + offset);
				if (lake < 0 || !Float.isFinite(planed.lakeLevel[lake])) continue;
				shores++;
				assertTrue(planed.z[node] >= Math.min(plain.z[node], planed.lakeLevel[lake]), "shore " + node + " of lake " + lake);
			}
		}
		int found = floors, held = shores;
		assertTrue(found > 200, () -> "only " + found + " nodes of floor");
		assertTrue(held > 200, () -> "only " + held + " shores");
	}

	@Test
	void noStoredFloorShapesABlockOfTheSea() {
		withEachFloor(() -> {
			var input = land(4, true);
			var quick = FastRealistic.solve(input);
			checkFloorsAtTheSea("quick", input, quick.terrain(), node -> quick.flags()[node]);
			var full = HydrologySolver.solveDetailed(with(input, "epochFlow", "true"));
			checkFloorsAtTheSea("full", input, full.solve.state, node -> storedFlags(full.result.stored, node));
		});
	}

	private static void checkFloorsAtTheSea(String mode, HydrologyInput input, ErosionState solved, IntUnaryOperator stored) {
		int inland = 0, beside = 0;
		for (int node = 0; node < SIDE * SIDE; node++) {
			if ((solved.flags[node] & NodeFlags.FLOODPLAIN) == 0) continue;
			boolean sea = false;
			for (int z = -2; z <= 2; z++) {
				for (int x = -2; x <= 2; x++) sea |= input.nodeKind[node + z * SIDE + x] == HydrologyInput.OCEAN;
			}
			assertEquals(!sea, (stored.applyAsInt(node) & StoredForm.FLOODPLAIN) != 0, mode + " node " + node);
			if (sea) beside++;
			else inland++;
		}
		assertTrue(inland > 200 && beside > 10, mode + ": " + inland + " nodes of floor inland and " + beside + " beside the sea");
	}

	private static int storedFlags(StoredForm stored, int node) {
		int x = node % SIDE, z = node / SIDE;
		var tile = stored.tiles[z / StoredForm.TILE * stored.header.tilesX + x / StoredForm.TILE];
		return tile.flags[(z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + x % StoredForm.TILE + StoredForm.APRON_LO];
	}

	@Test
	void theFloorsDoNotDependOnTheNumberOfWorkers() {
		withEachFloor(() -> {
			var one = FastPreparation.solve(land(1, true)).contentHash;
			for (int workers : new int[] {4, 16}) assertEquals(one, FastPreparation.solve(land(workers, true)).contentHash, workers + " workers");
		});
	}
}
