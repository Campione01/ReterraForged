package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;

/** The rule of the natural receivers on its way to a solve; it is on unless a developer switches it off. */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class ReceiversSwitchTest {
	private static final String SWITCH = "rtf.fluvial.receivers";

	@Test
	void theRuleReachesTheEpochsOfAProductionSolveAndNoOther() {
		String given = System.getProperty(SWITCH);
		try {
			System.setProperty(SWITCH, "false");
			assertFalse(natural(ErosionForcing.PRODUCTION, true));
			System.clearProperty(SWITCH);
			assertTrue(natural(ErosionForcing.PRODUCTION, true));
			assertFalse(natural(ErosionForcing.PRODUCTION, false), "a solve without epochs");
			assertFalse(natural(ErosionForcing.A, true), "the control does not know the rule");
		} finally {
			if (given == null) System.clearProperty(SWITCH);
			else System.setProperty(SWITCH, given);
		}
	}

	private static boolean natural(ErosionForcing forcing, boolean epochs) {
		var settings = EffectiveFluvialSettings.resolve(TestContexts.preset().fluvialErosion()).effective();
		return SolveBackends.erosion(settings, forcing, ErosionOverrides.PRODUCTION, 42, 63.0, 1, epochs).naturalReceivers;
	}
}
