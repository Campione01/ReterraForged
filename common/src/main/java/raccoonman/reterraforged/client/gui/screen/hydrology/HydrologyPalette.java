package raccoonman.reterraforged.client.gui.screen.hydrology;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;

/**
 * The colours of the hydrology screen, ARGB. Each landmass state has its own hue, readable on the dark map and told apart by
 * lightness too; ground that is not computed keeps the editor's mark for it, a darker hatched shade. Panels, text and the words
 * that name a state come from the fluvial UI kit, so this screen reads like the world creation's previews.
 */
final class HydrologyPalette {
	static final int SEA = 0xFF1C3350;
	static final int UNKNOWN = 0xFF101114;
	static final int UNKNOWN_DOT = 0xFF1D1F24;
	static final int LAND_UNKNOWN_OWNER = 0xFF6A6450;
	static final int SELECTED_EDGE = 0xFFFFFFFF;
	static final int CURSOR = 0xFFFFFFFF;
	static final int PANEL = FluvialUiPalette.PANEL_SCRIM;
	/** Over the whole screen, under the chassis that carry its text. */
	static final int SCRIM = FluvialUiPalette.SCREEN_SCRIM;
	static final int PANEL_EDGE = FluvialUiPalette.RULE;
	static final int TEXT = FluvialUiPalette.TEXT_PRIMARY;
	static final int TEXT_DIM = FluvialUiPalette.TEXT_SECONDARY;
	static final int TEXT_DONE = StatusTone.READY.accent;
	static final int TEXT_NOTE = StatusTone.STALE.accent;
	static final int TEXT_REFUSED = StatusTone.REFUSED.accent;

	private HydrologyPalette() {
	}

	static int state(HydrologySnapshot.State state) {
		return switch (state) {
			case READY -> 0xFF4FB548;
			case QUICK_HYDROLOGY -> 0xFF29B7A5;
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

	/** A creation row: a deferred neighbour in the colour of ground not computed yet, a skipped one in the refusal colour. */
	static int neighbor(HydrologySnapshot.NeighborState state) {
		return switch (state) {
			case DEFERRED -> state(HydrologySnapshot.State.UNCOMPUTED);
			case REFUSED -> state(HydrologySnapshot.State.REFUSED);
		};
	}

	/** A landmass state's tone: its word and icon. The map, its legend and a row's stripe keep the state's own hue. */
	static StatusTone tone(HydrologySnapshot.State state) {
		return switch (state) {
			case READY, QUICK_HYDROLOGY -> StatusTone.READY;
			case COMPUTING -> StatusTone.COMPUTING;
			case QUEUED -> StatusTone.QUEUED;
			case UNCOMPUTED, TEMPORARILY_UNAVAILABLE -> StatusTone.IDLE;
			case REFUSED -> StatusTone.REFUSED;
			case DAMAGED -> StatusTone.DAMAGED;
		};
	}

	/** The colour of a state's word: its tone's accent, which reads on the slate panels and the dark list. */
	static int stateText(HydrologySnapshot.State state) {
		return tone(state).accent;
	}

	/** The colour of a creation row's text: the word of the landmass state it stands for, as {@link #neighbor} is its hue. */
	static int neighborText(HydrologySnapshot.NeighborState state) {
		return switch (state) {
			case DEFERRED -> stateText(HydrologySnapshot.State.UNCOMPUTED);
			case REFUSED -> stateText(HydrologySnapshot.State.REFUSED);
		};
	}

	/** The tone of an outcome line, on the screen and in its notice. */
	static StatusTone feedback(HydrologyControls.Tone tone) {
		return switch (tone) {
			case DONE -> StatusTone.READY;
			case NOTE -> StatusTone.STALE;
			case REFUSED -> StatusTone.REFUSED;
		};
	}
}
