package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collections;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeStrata;

class LandmassStrataIdentityTest {
	private static final long SEED = 42;

	@BeforeAll static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test void suppliedSnapshotCannotBeRelabelledByTheLiveRegistry() throws ReflectiveOperationException {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var groups = new ArrayList<>(FluvialPreparationRequest.freezeStrata(preset, SEED).tags());
		var rock = new ArrayList<>(groups.getLast());
		Collections.reverse(rock);
		groups.set(groups.size() - 1, rock);
		// Inject the earlier ordering at the constructor boundary, without mutating global tags.
		var frozen = new NativeStrata.Input(SEED, preset.miscellaneous().strataRegionSize, groups, false);
		var expected = FluvialInputFingerprint.from(preset, frozen);
		assertNotEquals(FluvialInputFingerprint.from(preset), expected);
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, () -> 1L << 30,
			() -> fail("stale inputs must be refused before sampling"), ErosionForcing.PRODUCTION,
			ErosionOverrides.PRODUCTION, false, FluvialPreparationRequest.Origin.OTHER, frozen);
		var identity = LandmassPreparation.class.getDeclaredField("inputFingerprint");
		identity.setAccessible(true);
		assertEquals(expected, identity.get(preparation));
		var descriptor = LandmassPreparationTest.descriptor(preset);
		assertThrows(IllegalStateException.class, () -> preparation.plan(descriptor, new LandmassPreparation.Budget(500_000)));
	}

	@Test void controlPlanUsesTheRequestsDefaultLayersEvenAtAnotherPresetScale() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.miscellaneous().strataRegionSize = 419;
		var noises = TestContexts.noise(preset);
		var request = FluvialPreparationRequest.control(preset, noises, SEED, null, ErosionForcing.A);
		assertNotEquals(FluvialInputFingerprint.from(preset), request.inputFingerprint());
		var explicit = new LandmassPreparation(preset, noises, SEED, () -> 1L << 30, () -> fail(),
			ErosionForcing.A, ErosionOverrides.PRODUCTION, false, FluvialPreparationRequest.Origin.OTHER, request.strata());
		var plan = assertInstanceOf(LandmassPreparation.Plan.class,
			explicit.plan(LandmassPreparationTest.descriptor(preset), new LandmassPreparation.Budget(500_000)));
		var direct = new LandmassPreparation(preset, noises, SEED, () -> 1L << 30, () -> fail(), ErosionForcing.A);
		// Plan identity validation precedes the cancellation check.
		assertInstanceOf(LandmassPreparation.Cancelled.class,
			direct.compute(plan, PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> true)));
	}
}
