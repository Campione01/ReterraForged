package raccoonman.reterraforged.client.gui.screen.hydrology;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiSprites;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;

/**
 * The colours of the hydrology screen, ARGB. The frame is neutral charcoal glass over the dimmed world, as in RTF's preset editor,
 * with brass only for the map's corners and the selected tab and row. The map keeps muted cartographic hues, and every state other than
 * plain ground carries a texture as well as a hue, so no two states rest on colour alone.
 */
final class HydrologyPalette {
	static final int SEA = 0xFF1C2F45;
	static final int UNKNOWN = 0xFF121417;
	static final int UNKNOWN_DOT = 0xFF23272E;
	static final int LAND_UNKNOWN_OWNER = 0xFF5E574A;
	static final int SELECTED_EDGE = 0xFFFFFFFF;
	static final int CURSOR = 0xFFFFFFFF;
	/** Over the whole screen, on top of vanilla's blurred world. */
	static final int SCRIM = 0x66000000;
	/** The tab body, the legend and the message panels. */
	static final int PANEL = 0xBF0E1013;
	static final int TAB = 0x8C090B0E;
	static final int TAB_HOVER = 0xA616191E;
	/** The one-pixel edge of every panel, tab and strip. */
	static final int EDGE = 0xE6000000;
	/** A rule inside a panel: between the list and the details, above the settings' notes, under an unselected tab. */
	static final int RULE = 0x38FFFFFF;
	static final int ROW_RULE = 0x16FFFFFF;
	static final int ROW_HOVER = 0x1AFFFFFF;
	static final int ROW_SELECTED = 0x2EFFFFFF;
	static final int ROW_FOCUS = 0x80FFFFFF;
	static final int TAB_FOCUS = 0xCCFFFFFF;
	static final int BAND_HOVER = 0x4DFFFFFF;
	static final int BRASS = FluvialUiPalette.BRASS_HI;
	/** The title and the white section heads. */
	static final int TITLE = 0xFFFFFFFF;
	static final int TEXT = 0xFFF2F2F2;
	static final int TEXT_DIM = 0xFFC4C4C4;
	static final int TEXT_FAINT = 0xFFA6A6A6;
	static final int TEXT_TAB_HOVER = 0xFFE6E6E6;
	/** A count of zero in the totals. */
	static final int TEXT_ZERO = 0xFF9E9E9E;
	/** What the list may lack, and the map's key hints. */
	static final int TEXT_NOTE = FluvialUiPalette.TEXT_SECTION;
	/** The settings' notes, from what is in effect now to where changes are kept. */
	// The last is a step above the design's 8E8E8E, which reads 4.46:1 on the glass over white snow.
	static final int[] NOTES = { 0xFFE6E6E6, 0xFFC4C4C4, 0xFFA6A6A6, 0xFF909090 };
	static final int MAP_NOTE = 0xD0121418;
	static final int MAP_NOTE_TEXT = 0xFFDFDFDF;
	static final int CAPTION = 0xD0101215;

	/** A state band's accent bar, its ground, and the colour of its words in rows and details. */
	record Band(int bar, int ground, int text) {
	}

	static final Band NEUTRAL = new Band(0xFFB8C0C8, 0xD0181B20, 0xFFB0B0B0);
	static final Band READY = new Band(0xFF72B882, 0xD015241B, 0xFF96C4A0);
	static final Band QUICK = new Band(0xFF5FAEB5, 0xD0142428, 0xFF82BFC4);
	static final Band RUNNING = new Band(0xFF7CE0FA, 0xD0122A38, 0xFF7CE0FA);
	static final Band WAITING = new Band(0xFF8AB8F0, 0xD0162436, 0xFF94BEF2);
	static final Band ATTENTION = new Band(0xFFE6C06A, 0xD02E2514, 0xFFE8C87A);
	static final Band REFUSED = new Band(0xFFE08A6C, 0xD0301C16, 0xFFE89B7E);
	static final Band DAMAGED = new Band(0xFFD492E8, 0xD02A1A32, 0xFFDC9EEB);

	private HydrologyPalette() {
	}

	static int state(HydrologySnapshot.State state) {
		return switch (state) {
			case READY -> 0xFF56A35E;
			case QUICK_HYDROLOGY -> 0xFF348594;
			case COMPUTING -> 0xFFE6B345;
			case QUEUED -> 0xFF629EE0;
			case UNCOMPUTED -> 0xFFAA9976;
			case REFUSED -> 0xFFB85442;
			case DAMAGED -> 0xFFB562C7;
			case TEMPORARILY_UNAVAILABLE -> 0xFF787E87;
			case RTF_RIVERS -> 0xFF6F7F73;
		};
	}

	/**
	 * The second texel of a state's texture: the refusal's reversed hatching, the damage's dots, the stripes of land unavailable for now,
	 * the ripples of an islet that keeps RTF's rivers.
	 */
	static int stateMark(HydrologySnapshot.State state) {
		return switch (state) {
			case REFUSED -> 0xFF8C3C2E;
			case DAMAGED -> 0xFFE0A4F0;
			case TEMPORARILY_UNAVAILABLE -> 0xFF666B73;
			case RTF_RIVERS -> 0xFF8E9F92;
			default -> state(state);
		};
	}

	static int river(HydrologyRiverTile.RiverKind kind) {
		return switch (kind) {
			case ACTIVE -> 0xFF96DCFA;
			case OPEN_BRANCH -> 0xFFBCE8FF;
			case OXBOW -> 0xFF6EB0CC;
			case WETLAND -> 0xFF5EA896;
			case PALEOCHANNEL -> 0xFF5B7382;
		};
	}

	/** A creation row: a deferred neighbour in the colour of ground not computed yet, a skipped one in the refusal colour. */
	static int neighbor(HydrologySnapshot.NeighborState state) {
		return switch (state) {
			case DEFERRED -> state(HydrologySnapshot.State.UNCOMPUTED);
			case REFUSED -> state(HydrologySnapshot.State.REFUSED);
		};
	}

	/**
	 * A landmass state's tone. Quick hydrology is finished land and shares the finished mark; an islet that keeps RTF's rivers is
	 * neutral, with an icon of its own.
	 */
	static StatusTone tone(HydrologySnapshot.State state) {
		return switch (state) {
			case READY, QUICK_HYDROLOGY -> StatusTone.READY;
			case COMPUTING -> StatusTone.COMPUTING;
			case QUEUED -> StatusTone.QUEUED;
			case UNCOMPUTED, TEMPORARILY_UNAVAILABLE, RTF_RIVERS -> StatusTone.IDLE;
			case REFUSED -> StatusTone.REFUSED;
			case DAMAGED -> StatusTone.DAMAGED;
		};
	}

	static Band band(HydrologySnapshot.State state) {
		return switch (state) {
			case READY -> READY;
			case QUICK_HYDROLOGY -> QUICK;
			case COMPUTING -> RUNNING;
			case QUEUED -> WAITING;
			case UNCOMPUTED, TEMPORARILY_UNAVAILABLE, RTF_RIVERS -> NEUTRAL;
			case REFUSED -> REFUSED;
			case DAMAGED -> DAMAGED;
		};
	}

	/** A state's own cell of the icon sheet, or -1 where its tone's icon stands for it. */
	static int icon(HydrologySnapshot.State state) {
		return state == HydrologySnapshot.State.RTF_RIVERS ? FluvialUiSprites.RTF_RIVERS_ICON : -1;
	}

	/** The service's band: idle and waiting stay neutral, work is water-blue, a pause asks for attention. */
	static Band band(StatusTone tone) {
		return switch (tone) {
			case IDLE -> NEUTRAL;
			case COMPUTING -> RUNNING;
			case QUEUED -> WAITING;
			case READY -> READY;
			case STALE -> ATTENTION;
			case REFUSED, FAILED -> REFUSED;
			case DAMAGED -> DAMAGED;
		};
	}

	/** The colour of a state's word in rows and details: muted for finished land, light for work, warm for what needs a look. */
	static int stateText(HydrologySnapshot.State state) {
		return band(state).text();
	}

	/** The colour of a creation row's word: the landmass state it stands for. */
	static int neighborText(HydrologySnapshot.NeighborState state) {
		return switch (state) {
			case DEFERRED -> stateText(HydrologySnapshot.State.UNCOMPUTED);
			case REFUSED -> stateText(HydrologySnapshot.State.REFUSED);
		};
	}

	/** A creation row's icon. */
	static StatusTone neighborTone(HydrologySnapshot.NeighborState state) {
		return switch (state) {
			case DEFERRED -> StatusTone.IDLE;
			case REFUSED -> StatusTone.REFUSED;
		};
	}

	/** A pregeneration request's icon and word. */
	static StatusTone requestTone(HydrologySnapshot.RequestState state) {
		return switch (state) {
			case QUEUED -> StatusTone.QUEUED;
			case DISCOVERING, ACTIVE -> StatusTone.COMPUTING;
			case RETRY_PENDING -> StatusTone.STALE;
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
