package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;

class CraterReserveTest {
	@Test
	void bothModesKeepAnOffGridVentDryAndLetItsDormantTwinFill() {
		var quick = FastPreparation.solveDetailed(twins());
		check(quick.terrain(), quick.routing(), quick.result());
		var full = HydrologySolver.solveDetailed(twins(), false);
		check(full.state, full.solve.routing, full.result);
	}

	// Mirror the wet valley about its high divide. The only live vent is one block wide,
	// halfway between four of the western lattice nodes.
	private static HydrologyInput twins() {
		var bowl = FastLakeWaterTest.bowl(2f, 1);
		int width = 2 * bowl.width - 3, nodes = width * bowl.height;
		float[] ground = new float[nodes], rock = new float[nodes], rain = new float[nodes];
		byte[] kind = new byte[nodes], owned = new byte[nodes];
		for (int i = 0; i < nodes; i++) {
			int x = i % width;
			int from = i / width * bowl.width + Math.min(x, width - 1 - x);
			ground[i] = bowl.baseElevation[from];
			kind[i] = bowl.nodeKind[from];
			owned[i] = bowl.owned[from];
			rock[i] = bowl.erodibility[from];
			rain[i] = bowl.rain[from];
		}
		return new HydrologyInput(0, 0, bowl.spacing, width, bowl.height, 0, ground, kind, owned, rock, rain,
			bowl.erosion, new ChannelNetwork.Parameters().set("areaChannel", "1000000"), bowl.read,
			bowl.control, null, bowl.boundaryMode)
			.withCraters((x, z, padding) -> Math.hypot(x - 44, z - 36) <= padding)
			.withSeaOwner((x, z) -> true);
	}

	private static void check(ErosionState state, FlowRouting routing, HydrologyResult result) {
		int width = state.lattice.width;
		assertFalse(result.empty);
		for (int z = 4; z <= 5; z++) {
			for (int x = 5; x <= 6; x++) {
				int node = z * width + x;
				assertTrue(state.wall(node));
				assertEquals(-1, routing.receiver[node]);
			}
		}
		for (int to : routing.receiver) assertTrue(to < 0 || !state.wall(to));
		try (var reader = result.reader()) {
			var sample = new BlockSample();
			reader.sampleForPlacement(44, 36, 16, sample);
			assertTrue(sample.owned);
			assertTrue(Double.isNaN(sample.water));
			assertEquals(16.0, sample.height);
			int dormantX = (width - 1 - 5) * 8;
			assertTrue(reader.latticeLakeAt(dormantX, 32) >= 0);
			reader.sampleForPlacement(dormantX, 32, 16, sample);
			assertTrue(sample.owned && Double.isFinite(sample.water) && sample.water > sample.height);
		}
	}
}
