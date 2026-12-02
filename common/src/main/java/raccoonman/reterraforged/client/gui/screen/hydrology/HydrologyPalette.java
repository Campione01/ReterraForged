package raccoonman.reterraforged.client.gui.screen.hydrology;

import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;

/**
 * The colours of the hydrology screen, ARGB. Each landmass state has its own hue, readable on the dark map and told apart by
 * lightness too; ground that is not computed keeps the editor's mark for it, a darker hatched shade.
 */
final class HydrologyPalette {
	static final int SEA = 0xFF1C3350;
	static final int UNKNOWN = 0xFF101114;
	static final int UNKNOWN_DOT = 0xFF1D1F24;
	static final int LAND_UNKNOWN_OWNER = 0xFF6A6450;
	static final int SELECTED_EDGE = 0xFFFFFFFF;
	static final int CURSOR = 0xFFFFFFFF;
	static final int PANEL = 0x99000000;
	static final int PANEL_EDGE = 0x40FFFFFF;
	static final int TEXT = 0xFFFFFFFF;
	static final int TEXT_DIM = 0xFFA0A0A0;
	static final int TEXT_DONE = 0xFF7FD37F;
	static final int TEXT_NOTE = 0xFFE8C55A;
	static final int TEXT_REFUSED = 0xFFFF7A6B;
	static final int BAR_TRACK = 0xFF2A2A2A;

	private HydrologyPalette() {
	}

	static int state(HydrologySnapshot.State state) {
		return switch (state) {
			case READY -> 0xFF4FB548;
			case COMPUTING -> 0xFFF0B03A;
			case QUEUED -> 0xFF5DA9E8;
			case UNCOMPUTED -> 0xFFB7A57C;
			case REFUSED -> 0xFFC4583F;
			case DAMAGED -> 0xFFB45DC8;
			case TEMPORARILY_UNAVAILABLE -> 0xFF8A8A8A;
		};
	}

	static int river(HydrologyRiverTile.RiverKind kind) {
		return switch (kind) {
			case ACTIVE -> 0xFF8FD8FF;
			case OPEN_BRANCH -> 0xFFB8E6FF;
			case OXBOW -> 0xFF6FB6D8;
			case WETLAND -> 0xFF63C2A8;
			case PALEOCHANNEL -> 0xFF5E7A8A;
		};
	}

	/** The colour of a state's text and badges: the map colour itself, which already reads on the dark panels. */
	static int stateText(HydrologySnapshot.State state) {
		return state(state);
	}
}
