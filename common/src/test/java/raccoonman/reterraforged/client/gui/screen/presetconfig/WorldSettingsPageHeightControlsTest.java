package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class WorldSettingsPageHeightControlsTest {

	@Test
	void endpointSlidersRefuseToCollapseTheSpanEvenAfterFloatRounding() {
		assertEquals(false, WorldSettingsPage.positiveSpan(0, 0));
		assertEquals(false, WorldSettingsPage.positiveSpan(1, 1));
		assertEquals(false, WorldSettingsPage.positiveSpan(0.5D, Math.nextUp(0.5D)));
		assertEquals(false, WorldSettingsPage.positiveSpan(0.6D, 0.4D));
		assertEquals(true, WorldSettingsPage.positiveSpan(0, 0.1D));
	}

	@Test
	void seaLevelControlCannotExceedTheDimensionCeiling() {
		assertEquals(16, WorldSettingsPage.maximumSeaLevel(16));
		assertEquals(255, WorldSettingsPage.maximumSeaLevel(384), "keep the established GUI ceiling for taller worlds");
		assertEquals(16, WorldSettingsPage.clampSeaLevel(63, 16));
		assertEquals(63, WorldSettingsPage.clampSeaLevel(63, 384));
		assertEquals(0, WorldSettingsPage.clampSeaLevel(-1, 384));
	}
}
