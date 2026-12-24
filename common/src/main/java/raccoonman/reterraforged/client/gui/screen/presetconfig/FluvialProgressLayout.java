package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialProgressBar;

/**
 * How much of the computation's status a preview of this size shows. The text stays at full size at every size; smaller previews
 * leave lines out instead and offer the full text on hover.
 */
final class FluvialProgressLayout {
	static final int NORMAL_WIDTH = 160;
	static final int NORMAL_HEIGHT = 156;
	static final int COMPACT_WIDTH = 116;
	static final int COMPACT_HEIGHT = 112;

	private FluvialProgressLayout() {
	}

	enum Tier {
		/** Title band, island, stage, the 12 px gauge with its stage names, the time box and a hint. */
		NORMAL(18, FluvialProgressBar.Size.STANDARD),
		/** Short title, one stage line, the 10 px gauge, the island and the time on short lines. */
		COMPACT(18, FluvialProgressBar.Size.COMPACT),
		/** Short title, the 10 px gauge, the stage, the time left and a pointer to the full text. */
		VERY_NARROW(15, FluvialProgressBar.Size.COMPACT);

		final int band;
		final FluvialProgressBar.Size bar;

		Tier(int band, FluvialProgressBar.Size bar) {
			this.band = band;
			this.bar = bar;
		}
	}

	/** The tier for a preview of this size: normal from 160 x 156, very narrow under 116 wide or 112 high, compact between. */
	static Tier tier(int width, int height) {
		if (width < COMPACT_WIDTH || height < COMPACT_HEIGHT) {
			return Tier.VERY_NARROW;
		}
		return width >= NORMAL_WIDTH && height >= NORMAL_HEIGHT ? Tier.NORMAL : Tier.COMPACT;
	}
}
