package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.BoundaryMode;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class FastPreparationTest {
	private static final int WIDTH = 33;
	// Seventeen eight-row bands let the controlled solve admit sixteen workers.
	private static final int HEIGHT = 129;
	private static final int SPACING = 8;
	private static final int UNOWNED_CLIMATE_NODE = HEIGHT / 2 * WIDTH + WIDTH / 2;

	@Test
	void packsDistinctFastOutputWithTheSameHashAcrossWorkers() {
		var input = slope(4, BoundaryMode.OWNED_DIVIDE, true);
		var fast = FastPreparation.solve(input);
		assertFalse(fast.empty);
		assertTrue(fast.reader().owned(WIDTH / 2 * SPACING, HEIGHT / 2 * SPACING));
		assertTrue(fast.stored.vectors.streamCount > 0);
		for (int workers : new int[] {8, 16}) {
			assertEquals(fast.contentHash, FastPreparation.solve(slope(workers, BoundaryMode.OWNED_DIVIDE, true)).contentHash,
				"stored FAST output at " + workers + " workers");
		}
		var full = HydrologySolver.solve(input, false);
		assertFalse(full.empty);
		assertNotEquals(full.contentHash, fast.contentHash);
	}

	@Test
	void climateRunoffUsesTheCanonicalFieldWithoutChangingMaterialRain() {
		var input = climateSlope(4);
		var bounds = ClimateRunoffControls.ControlBounds.enclosing(input.originX, input.originZ, input.spacing, input.width, input.height);
		var climate = ClimateRunoffControls.build(42L, "0".repeat(64), "fast-test", bounds, (x, z, sample) -> {
			boolean desert = z < 512;
			sample.set(0.8f, desert ? -0.7f : 0.65f, 40.0f, desert
				? ClimateRunoffControls.Biome.DESERT : ClimateRunoffControls.Biome.TROPICAL_RAINFOREST);
		}, SolveControl.NONE);
		var expected = climate.sample(input.originX, input.originZ, input.spacing, input.width, input.height, SolveControl.NONE);
		var climateInput = input.withClimateRunoff(climate);
		var detailed = FastPreparation.solveDetailed(climateInput);
		var terrain = detailed.terrain();
		assertEquals(expected.receipt(), detailed.result().statistics.get("climateRunoff"));
		assertEquals(expected.receipt(), FastPreparation.solve(climateInput).statistics.get("climateRunoff"));
		assertEquals(HydrologyInput.LAND, input.nodeKind[UNOWNED_CLIMATE_NODE]);
		assertTrue(expected.weight(UNOWNED_CLIMATE_NODE) > 0.0f);
		for (int i = 0; i < input.rain.length; i++) {
			float runoff = terrain.active(i) && input.owned[i] != 0 ? expected.weight(i) : 0f;
			assertEquals(Float.floatToRawIntBits(runoff), Float.floatToRawIntBits(terrain.runoff[i]), "runoff at node " + i);
			assertEquals(input.rain[i], terrain.rain[i]);
		}
		assertFalse(terrain.active(UNOWNED_CLIMATE_NODE), "unowned interior land must stay a fixed outlet");
		int dry = 16 * WIDTH + WIDTH / 2, wet = 112 * WIDTH + WIDTH / 2;
		assertTrue(terrain.active(dry) && terrain.runoff[dry] < 0.25f);
		assertTrue(terrain.active(wet) && terrain.runoff[wet] >= input.rain[wet]);
		assertNotEquals(FastPreparation.solve(input).contentHash, detailed.result().contentHash);
		for (int workers : new int[] {8, 16}) {
			var other = FastPreparation.solve(climateSlope(workers).withClimateRunoff(climate));
			assertEquals(detailed.result().contentHash, other.contentHash);
		}
	}

	@Test
	void rejectsLegacyCutsAndOwnedDivideWithoutActiveLand() {
		assertThrows(FastPreparation.UnsupportedDomainException.class,
			() -> FastPreparation.solve(slope(4, BoundaryMode.LEGACY_CUT, true)));
		assertThrows(FastPreparation.UnsupportedDomainException.class,
			() -> FastPreparation.solve(slope(4, BoundaryMode.OWNED_DIVIDE, false)));
	}

	private static HydrologyInput climateSlope(int workers) {
		var input = slope(workers, BoundaryMode.OWNED_DIVIDE, true);
		input.owned[UNOWNED_CLIMATE_NODE] = 0;
		return input;
	}

	private static HydrologyInput slope(int workers, BoundaryMode mode, boolean hasLand) {
		int nodes = WIDTH * HEIGHT;
		float[] base = new float[nodes];
		byte[] kind = new byte[nodes];
		byte[] owned = new byte[nodes];
		float[] erodibility = new float[nodes];
		float[] rain = new float[nodes];
		Arrays.fill(base, 40.0f);
		Arrays.fill(erodibility, 1.0f);
		Arrays.fill(rain, 2.0f);
		if (hasLand) {
			// A descending valley drains to the ocean ring along the edge of the lattice.
			for (int z = 1; z < HEIGHT - 1; z++) {
				for (int x = 1; x < WIDTH - 1; x++) {
					int index = z * WIDTH + x;
					base[index] = 120.0f + 3.0f * x + 0.5f * Math.abs(z - HEIGHT / 2);
					kind[index] = HydrologyInput.LAND;
					owned[index] = 1;
				}
			}
		}
		var erosion = ErosionParameters.builder().set("steps", "2").set("strength", "2")
			.set("dither", "0").set("breachMaxDepth", "0").set("diffusion", "0").set("lakeSettleRounds", "0")
			.set("streamPowerThreshold", "0").set("channelHeadArea", "0").set("areaFloodplain", "1.0e12")
			.set("threads", Integer.toString(workers)).build();
		var network = new ChannelNetwork.Parameters().set("areaChannel", "256");
		return new HydrologyInput(0.0, 0.0, SPACING, WIDTH, HEIGHT, 63.0, base, kind, owned, erodibility, rain,
			erosion, network, new ReadParameters(), SolveControl.NONE, null, mode);
	}
}
