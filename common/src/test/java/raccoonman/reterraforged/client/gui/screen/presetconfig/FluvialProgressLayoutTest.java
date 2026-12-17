package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialProgressBar;
import raccoonman.reterraforged.client.gui.screen.presetconfig.FluvialProgressLayout.Tier;

class FluvialProgressLayoutTest {
	@Test
	void tiersFollowTheSpecThresholds() {
		assertEquals(Tier.NORMAL, FluvialProgressLayout.tier(178, 178));
		assertEquals(Tier.NORMAL, FluvialProgressLayout.tier(176, 176), "the 640x400 preview");
		assertEquals(Tier.VERY_NARROW, FluvialProgressLayout.tier(97, 97));
		assertEquals(Tier.VERY_NARROW, FluvialProgressLayout.tier(94, 94), "the 480x270 preview");
		assertEquals(Tier.NORMAL, FluvialProgressLayout.tier(160, 156));
		assertEquals(Tier.COMPACT, FluvialProgressLayout.tier(159, 156));
		assertEquals(Tier.COMPACT, FluvialProgressLayout.tier(160, 155));
		assertEquals(Tier.COMPACT, FluvialProgressLayout.tier(116, 112));
		assertEquals(Tier.COMPACT, FluvialProgressLayout.tier(118, 118));
		assertEquals(Tier.VERY_NARROW, FluvialProgressLayout.tier(115, 112));
		assertEquals(Tier.VERY_NARROW, FluvialProgressLayout.tier(116, 111));
		assertEquals(FluvialProgressBar.Size.STANDARD, Tier.NORMAL.bar, "12 px gauge");
		assertEquals(FluvialProgressBar.Size.COMPACT, Tier.VERY_NARROW.bar, "10 px gauge");
	}
}
