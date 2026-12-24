package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StageTimer;

class FluvialStageKProfileTest {
	@Test
	void topologyCountsBorderConversionWithoutMutatingInput() {
		byte[] kinds = new byte[25];
		kinds[0] = HydrologyInput.LAND;
		kinds[6] = HydrologyInput.LAND;
		kinds[18] = HydrologyInput.LAND;
		byte[] before = kinds.clone();
		var counts = FluvialStageKProfile.inputTopology(input(kinds));
		assertEquals(1, counts.get("effectiveOutsideNodes").getAsLong());
		assertEquals(1, counts.get("borderLandConvertedToOutsideNodes").getAsLong());
		assertEquals(2, counts.get("effectiveLandNodes").getAsLong());
		assertEquals(1, counts.get("effectiveLand8AdjacentToOutsideNodes").getAsLong());
		assertFalse(counts.get("noEffectiveLandOutside8Contact").getAsBoolean());
		assertArrayEquals(before, kinds);
	}

	@Test
	void topologyIncludesDiagonalAndDirectContact() {
		byte[] kinds = new byte[25];
		kinds[18] = HydrologyInput.OUTSIDE;
		kinds[12] = HydrologyInput.LAND;
		kinds[17] = HydrologyInput.LAND;
		var counts = FluvialStageKProfile.inputTopology(input(kinds));
		assertEquals(1, counts.get("effectiveOutsideNodes").getAsLong());
		assertEquals(0, counts.get("borderLandConvertedToOutsideNodes").getAsLong());
		assertEquals(2, counts.get("effectiveLand8AdjacentToOutsideNodes").getAsLong());
	}

	@Test
	void distanceTwoOutsideIsNotEightNeighborContact() {
		byte[] kinds = new byte[25];
		kinds[0] = HydrologyInput.OUTSIDE;
		kinds[12] = HydrologyInput.LAND;
		var counts = FluvialStageKProfile.inputTopology(input(kinds));
		assertEquals(1, counts.get("effectiveOutsideNodes").getAsLong());
		assertEquals(0, counts.get("effectiveLand8AdjacentToOutsideNodes").getAsLong());
		assertTrue(counts.get("noEffectiveLandOutside8Contact").getAsBoolean());
	}

	@Test
	void noOutsideProducesNoContact() {
		byte[] kinds = new byte[25];
		kinds[12] = HydrologyInput.LAND;
		var counts = FluvialStageKProfile.inputTopology(input(kinds));
		assertEquals(0, counts.get("effectiveOutsideNodes").getAsLong());
		assertEquals(1, counts.get("effectiveLandNodes").getAsLong());
		assertTrue(counts.get("noEffectiveLandOutside8Contact").getAsBoolean());
	}

	@Test
	void argumentsKeepNamedBudgetAndReferenceSeeds() {
		var owner = FluvialStageKProfile.Options.parse(new String[] { "output", "owner.json", "DRAFT", "4", "2" });
		var defaults = FluvialStageKProfile.Options.parse(new String[] { "output", "default", "DETAILED", "16", "3" });
		assertEquals(3_145_728, owner.quality().nodeBudget());
		assertEquals(42, owner.seed());
		assertEquals(0, defaults.seed());
		assertEquals(3, defaults.repetitions());
		assertTrue(owner.expectedHashes().isEmpty());
	}

	@Test
	void argumentsRejectPartialHashesAndMissingWarmRun() {
		assertThrows(IllegalArgumentException.class, () -> FluvialStageKProfile.Options.parse(
			new String[] { "output", "owner.json", "BALANCED", "8", "2", "39a5ad47" }));
		assertThrows(IllegalArgumentException.class, () -> FluvialStageKProfile.Options.parse(
			new String[] { "output", "owner.json", "BALANCED", "8", "1" }));
		assertThrows(IllegalArgumentException.class, () -> FluvialStageKProfile.Options.parse(
			new String[] { "output", "owner.json", "BALANCED", "2", "2" }));
	}

	@Test
	void optionalStageTimerCpuProfileIsConsumptiveWhenPresent() {
		var timer = new StageTimer();
		timer.start("profile-fixture");
		timer.stop();
		var profile = FluvialStageKProfile.consumeCoreCpuProfile();
		if (profile.isJsonNull()) {
			assertThrows(NoSuchMethodException.class, () -> StageTimer.class.getMethod("consumeProfileCpuSeconds"));
		} else {
			assertTrue(profile.getAsJsonObject().has("profile-fixture"));
			double seconds = profile.getAsJsonObject().get("profile-fixture").getAsDouble();
			assertTrue(Double.isFinite(seconds) && seconds >= 0.0);
			assertTrue(FluvialStageKProfile.consumeCoreCpuProfile().getAsJsonObject().entrySet().isEmpty());
		}
	}

	private static HydrologyInput input(byte[] kinds) {
		return new HydrologyInput(0, 0, 16, 5, 5, 64, new float[25], kinds, new byte[25], new float[25], new float[25],
			ErosionParameters.builder().build(), new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE);
	}
}
