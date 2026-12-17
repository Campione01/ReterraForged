package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonObject;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialProgressBar;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialPanel;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialStatusBadge;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.fluvialui.RecordingCanvas;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.client.gui.screen.presetconfig.TranslationCoverageTest;
import raccoonman.reterraforged.network.hydrology.FixtureHydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Landmass;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.NeighborReason;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.NeighborState;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Point;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.PreparationNeighbor;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Origin;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.QueueState;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Reason;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.State;

/** The in-game hydrology screen on the fluvial UI kit: the same tones, gauges and panels as the world creation's previews. */
class HydrologyKitLookTest {
	// The status badge names the service's state in the kit's tone: busy is the computing tone, a pause asks for attention.
	@Test
	void everyStatusShowsInItsBadgesTone() {
		Map<HydrologyStatus, StatusTone> expected = Map.of(HydrologyStatus.WAITING, StatusTone.IDLE, HydrologyStatus.PAUSED, StatusTone.STALE,
			HydrologyStatus.COMPUTING, StatusTone.COMPUTING, HydrologyStatus.LOCATING, StatusTone.COMPUTING, HydrologyStatus.EXPLORING,
			StatusTone.COMPUTING, HydrologyStatus.QUEUED, StatusTone.QUEUED, HydrologyStatus.IDLE, StatusTone.IDLE);
		assertEquals(HydrologyStatus.values().length, expected.size(), "every status is covered");
		for (HydrologyStatus status : HydrologyStatus.values()) assertEquals(expected.get(status), status.tone(), status.name());
	}

	// A landmass state's word takes its tone's accent; the map, legend and row stripe keep the state's hue. An outcome line and
	// its notice share one tone: done is ready, a note is the attention tone, a refusal is a refusal and not an error.
	@Test
	void landmassWordsAndOutcomesTakeTheKitsTones() {
		Map<State, StatusTone> expected = Map.of(State.READY, StatusTone.READY, State.QUICK_HYDROLOGY, StatusTone.READY, State.COMPUTING, StatusTone.COMPUTING, State.QUEUED, StatusTone.QUEUED,
			State.UNCOMPUTED, StatusTone.IDLE, State.REFUSED, StatusTone.REFUSED, State.DAMAGED, StatusTone.DAMAGED, State.TEMPORARILY_UNAVAILABLE,
			StatusTone.IDLE);
		for (State state : State.values()) {
			assertEquals(expected.get(state), HydrologyPalette.tone(state), state.name());
			assertEquals(expected.get(state).accent, HydrologyPalette.stateText(state), state.name());
		}
		assertNotEquals(HydrologyPalette.state(State.READY), HydrologyPalette.state(State.QUICK_HYDROLOGY));
		assertNotEquals(HydrologyPalette.state(State.READY), HydrologyPalette.stateText(State.READY), "the map keeps its own hue");
		assertEquals(StatusTone.READY, HydrologyPalette.feedback(HydrologyControls.Tone.DONE));
		assertEquals(StatusTone.STALE, HydrologyPalette.feedback(HydrologyControls.Tone.NOTE));
		assertEquals(StatusTone.REFUSED, HydrologyPalette.feedback(HydrologyControls.Tone.REFUSED));
		assertEquals(FluvialUiPalette.PANEL_SCRIM, HydrologyPalette.PANEL, "the slate panel, not plain black");
		assertEquals(FluvialUiPalette.TEXT_PRIMARY, HydrologyPalette.TEXT);
		assertEquals(FluvialUiPalette.TEXT_SECONDARY, HydrologyPalette.TEXT_DIM);
	}

	// A row's progress is the kit's five-pixel water channel, not a flat three-pixel bar: an ink edge round three rows of water.
	@Test
	void aRowsGaugeIsTheMiniWaterChannel() {
		RecordingCanvas half = new RecordingCanvas();
		HydrologyRows.progressBar(half, 10, 20, 44, 500);
		var frame = half.ops.getFirst();
		assertEquals(List.of(10, 20, 44, FluvialProgressBar.Size.MINI.height, FluvialUiPalette.EDGE_OUTER),
			List.of(frame.x(), frame.y(), frame.width(), frame.height(), frame.color()));
		assertEquals(List.of(0, 3, 6), half.of("region").stream().map(RecordingCanvas.Op::v).distinct().toList(), "surface, main and deep rows");
		int water = half.of("region").stream().filter(op -> op.v() == 0).mapToInt(RecordingCanvas.Op::width).sum();
		assertEquals(FluvialProgressBar.filled(44, FluvialProgressBar.Size.MINI, 0.5D), water, "half the channel");
		RecordingCanvas none = new RecordingCanvas();
		HydrologyRows.progressBar(none, 0, 0, 44, 0);
		assertTrue(none.of("region").isEmpty(), "nothing done, no water");
		RecordingCanvas over = new RecordingCanvas();
		HydrologyRows.progressBar(over, 0, 0, 44, 1400);
		assertEquals(FluvialProgressBar.Size.MINI.inner(44), over.of("region").stream().filter(op -> op.v() == 0).mapToInt(RecordingCanvas.Op::width).sum(),
			"a count past the end fills the channel and no further");
	}

	// "Refused, RTF rivers" took half the row; the row now says "Refused" and its second line keeps what that means, once.
	@Test
	void aRefusedRowSaysSoBrieflyAndKeepsRtfRiversOnItsLine() {
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_STATE_SHORT_REFUSED), keys(HydrologyRows.rowState(State.REFUSED)));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_STATE_PREFIX + "READY"), keys(HydrologyRows.rowState(State.READY)));
		List<String> budget = keys(HydrologyRows.landmassLine(refused(Reason.OVER_NODE_BUDGET), ZoneId.of("UTC")));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX + "OVER_NODE_BUDGET", RTFTranslationKeys.GUI_HYDROLOGY_RTF_RIVERS), budget);
		List<String> world = keys(HydrologyRows.landmassLine(refused(Reason.WORLD_REFUSAL), ZoneId.of("UTC")));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX + "WORLD_REFUSAL"), world, "its reason already says RTF rivers");
		assertFalse(keys(HydrologyRows.landmassLine(damaged(), ZoneId.of("UTC"))).contains(RTFTranslationKeys.GUI_HYDROLOGY_RTF_RIVERS),
			"only a refusal keeps RTF's rivers");
	}

	@Test
	void quickLandmassesLeadWithTheirModeAndGiveAnyCauseItsOwnLine() {
		ZoneId zone = ZoneId.of("UTC");
		String ready = RTFTranslationKeys.GUI_HYDROLOGY_STATE_PREFIX + "READY";
		String name = RTFTranslationKeys.GUI_HYDROLOGY_LANDMASS;
		var heading = List.of(RTFTranslationKeys.GUI_HYDROLOGY_REASON_QUICK_HYDROLOGY, ready, name);
		for (Origin origin : Origin.values()) {
			for (Reason reason : List.of(Reason.QUICK_HYDROLOGY, Reason.FULL_MODE_MEMORY, Reason.ADAPTIVE_SUPPORT_UNCERTIFIED,
				Reason.FULL_MODE_TOO_LARGE, Reason.IO_ERROR, Reason.OVER_NODE_BUDGET)) {
				var row = new Landmass(FixtureHydrologyScreenHook.READY_LANDMASS_ID, new Point(3, 7), null, State.READY, QueueState.NONE,
					null, null, 1000, 0, null, 0, -1, -1, -1, reason, origin);
				assertEquals(heading, keys(HydrologyScreen.detailLine(row, 0, zone)), row.toString());
				int place = 1;
				if (reason != Reason.QUICK_HYDROLOGY) {
					assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX + reason.name()), keys(HydrologyScreen.detailLine(row, 1, zone)));
					place++;
				}
				assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ANCHOR), keys(HydrologyScreen.detailLine(row, place, zone)));
			}
		}
		assertEquals(List.of(name, ready), keys(HydrologyScreen.detailLine(landmass(State.READY), 0, zone)));
		assertEquals(List.of(name, RTFTranslationKeys.GUI_HYDROLOGY_STATE_PREFIX + "REFUSED", RTFTranslationKeys.GUI_HYDROLOGY_REASON_FULL_MODE_TOO_LARGE),
			keys(HydrologyScreen.detailLine(refused(Reason.FULL_MODE_TOO_LARGE), 0, zone)));
	}

	// Text placed after the badge starts where the badge ends, whether the label fits or is cut.
	@Test
	void theBadgesWidthIsTheWidthItDraws() {
		for (int max : new int[] { 200, 50 }) {
			RecordingCanvas canvas = new RecordingCanvas();
			FluvialStatusBadge.draw(canvas, 0, 0, max, StatusTone.COMPUTING, "Computing landmasses", 0L);
			assertEquals(canvas.ops.getFirst().width(), FluvialStatusBadge.width(RecordingCanvas.GAME_WIDTH, "Computing landmasses", max), "max " + max);
		}
	}

	// Seen live at 480x270: the 115 px map cut "Some owners are not…". Every note now wraps inside the frame's inset and shows whole;
	// on the 289 px map of 640x400 it stays one line.
	@Test
	void theMapsNoteShowsWholeOnTheNarrowestMap() throws Exception {
		for (String language : List.of("en_us", "zh_cn")) {
			JsonObject lang = TranslationCoverageTest.lang(language);
			for (String key : List.of(RTFTranslationKeys.GUI_HYDROLOGY_MAP_RIVERS_PARTIAL, RTFTranslationKeys.GUI_HYDROLOGY_MAP_RIVERS_NOT_RESIDENT,
				RTFTranslationKeys.GUI_HYDROLOGY_MAP_OWNERS_INCOMPLETE)) {
				String text = lang.get(key).getAsString();
				List<String> narrow = HydrologyMapWidget.noteLines(RecordingCanvas.GAME_WIDTH, text, 115, RealisticRefusalScreen.locale(language));
				assertTrue(narrow.size() <= HydrologyMapWidget.NOTE_LINES, language + " " + key + " " + narrow);
				assertEquals(text.replace(" ", ""), String.join("", narrow).replace(" ", ""), language + " " + key + ": whole, nothing cut");
				assertFalse(narrow.stream().anyMatch(line -> line.endsWith(FluvialText.ELLIPSIS)), language + " " + key);
				int strip = HydrologyMapWidget.noteWidth(RecordingCanvas.GAME_WIDTH, narrow, 115);
				assertTrue(strip <= 115 - 2 * HydrologyMapWidget.NOTE_INSET, "inside the frame's inset");
				assertTrue(narrow.stream().allMatch(line -> FluvialPanel.STRIP_TEXT_X + RecordingCanvas.GAME_WIDTH.applyAsInt(line) + 5 <= strip),
					language + " " + key + ": every line inside its strip");
				assertEquals(1, HydrologyMapWidget.noteLines(RecordingCanvas.GAME_WIDTH, text, 289, RealisticRefusalScreen.locale(language)).size(),
					language + " " + key + " on the 640x400 map");
			}
		}
	}

	// Seen live at 480x270: the queue tab's hint read "Click to set the pregenera...". It wraps and shows whole; on 640x400 it stays one line.
	@Test
	void theQueueTabsHintShowsWholeOnTheNarrowestMap() throws Exception {
		for (String language : List.of("en_us", "zh_cn")) {
			String text = TranslationCoverageTest.lang(language).get(RTFTranslationKeys.GUI_HYDROLOGY_MAP_HINT_POINT).getAsString();
			// The caption's lines are the map's width less its 4 px margins.
			List<String> narrow = HydrologyScreen.hintLines(RecordingCanvas.GAME_WIDTH, text, 115 - 8, RealisticRefusalScreen.locale(language));
			assertTrue(narrow.size() <= HydrologyScreen.HINT_LINES, language + " " + narrow);
			assertEquals(text.replace(" ", ""), String.join("", narrow).replace(" ", ""), language + ": whole, nothing cut");
			assertTrue(narrow.stream().allMatch(line -> RecordingCanvas.GAME_WIDTH.applyAsInt(line) <= 115 - 8), language + ": inside the map " + narrow);
			assertEquals(1, HydrologyScreen.hintLines(RecordingCanvas.GAME_WIDTH, text, 289 - 8, RealisticRefusalScreen.locale(language)).size(),
				language + " on the 640x400 map");
		}
	}

	// Seen live (c4): white text on the blurred world fell under 4.5:1 before snow or sky. Every colour the screen writes in now
	// reads at least 4.5:1 (WCAG 2) on the ground under it with a white snowfield behind the screen: the solid chassis, the dimmed
	// header, the map's caption strips over its brightest texel, and each badge.
	@Test
	void everyTextReadsAtLeast4p5To1OnItsGroundWithSnowBehindTheScreen() {
		int snow = 0xFFFFFFFF;
		int chassis = FluvialUiPalette.PANEL_SOLID;
		assertEquals(0xFF, chassis >>> 24, "the chassis is solid: nothing behind it shows");
		Map<String, Integer> onChassis = new LinkedHashMap<>();
		onChassis.put("text", HydrologyPalette.TEXT);
		onChassis.put("dim text", HydrologyPalette.TEXT_DIM);
		onChassis.put("note", HydrologyPalette.TEXT_NOTE);
		for (StatusTone tone : StatusTone.values()) onChassis.put("accent " + tone, tone.accent);
		for (State state : State.values()) {
			onChassis.put("state word " + state, HydrologyPalette.stateText(state));
			onChassis.put("detail head " + state, HydrologyScreen.detailHead(landmass(state), null, null));
		}
		List<PreparationNeighbor> neighbors = new ArrayList<>();
		for (NeighborState state : NeighborState.values()) {
			PreparationNeighbor neighbor = new PreparationNeighbor("%02x%030x".formatted(0x40 + state.ordinal(), 1), new Point(0, 0), state,
				state == NeighborState.DEFERRED ? NeighborReason.EXPLORATION : NeighborReason.TIME_BUDGET);
			neighbors.add(neighbor);
			// Its own key: a shared one would hide the landmass row of the same name from the check.
			onChassis.put("detail head of a creation row " + state, HydrologyScreen.detailHead(null, neighbor, null));
		}
		List<HydrologyScreen.NoteLine> notes = HydrologyScreen.creationNotes(false, neighbors);
		for (int i = 0; i < notes.size(); i++) onChassis.put("creation note " + i, notes.get(i).color());
		onChassis.forEach((name, color) -> assertTrue(contrast(color, chassis) >= 4.5D, name + " on the chassis: " + contrast(color, chassis)));
		int dimmedSnow = over(HydrologyPalette.SCRIM, snow);
		assertTrue(contrast(HydrologyPalette.TEXT, dimmedSnow) >= 4.5D, "the title over the dimmed snow: " + contrast(HydrologyPalette.TEXT, dimmedSnow));
		int strip = over(HydrologyPalette.PANEL, snow);
		for (int color : new int[] { HydrologyPalette.TEXT, HydrologyPalette.TEXT_DIM, HydrologyPalette.TEXT_NOTE }) {
			assertTrue(contrast(color, strip) >= 4.5D, Integer.toHexString(color) + " on a caption strip over white: " + contrast(color, strip));
		}
		for (StatusTone tone : StatusTone.values()) {
			assertTrue(contrast(tone.badgeText, tone.badgeBackground) >= 4.5D, tone + " badge: " + contrast(tone.badgeText, tone.badgeBackground));
		}
		assertTrue(contrast(HydrologyPalette.state(State.REFUSED), chassis) < 4.5D, "the check can fail: the map's refused hue would not read");
	}

	// WCAG 2 relative luminance and contrast ratio, of opaque colours.
	static double contrast(int a, int b) {
		double la = luminance(a), lb = luminance(b);
		return (Math.max(la, lb) + 0.05D) / (Math.min(la, lb) + 0.05D);
	}

	static double luminance(int rgb) {
		return 0.2126D * linear(rgb >> 16 & 0xFF) + 0.7152D * linear(rgb >> 8 & 0xFF) + 0.0722D * linear(rgb & 0xFF);
	}

	private static double linear(int channel) {
		double c = channel / 255.0D;
		return c <= 0.04045D ? c / 12.92D : Math.pow((c + 0.055D) / 1.055D, 2.4D);
	}

	// A translucent colour over an opaque ground.
	static int over(int argb, int ground) {
		double a = (argb >>> 24) / 255.0D;
		int out = 0xFF000000;
		for (int shift = 0; shift <= 16; shift += 8) {
			out |= (int) Math.round(a * (argb >> shift & 0xFF) + (1 - a) * (ground >> shift & 0xFF)) << shift;
		}
		return out;
	}

	private static Landmass landmass(State state) {
		return new Landmass(FixtureHydrologyScreenHook.READY_LANDMASS_ID, null, null, state, QueueState.NONE, null, null, -1, 0, null, 0,
			-1, -1, -1, state == State.REFUSED ? Reason.OVER_NODE_BUDGET : Reason.NONE, Origin.COMMITTED_METADATA);
	}

	private static Landmass refused(Reason reason) {
		return new Landmass(FixtureHydrologyScreenHook.READY_LANDMASS_ID, null, null, State.REFUSED, QueueState.NONE, null, null, -1, 0, null, 0,
			-1, -1, -1, reason, Origin.COMMITTED_METADATA);
	}

	private static Landmass damaged() {
		return new Landmass(FixtureHydrologyScreenHook.READY_LANDMASS_ID, null, null, State.DAMAGED, QueueState.NONE, null, null, -1, 0, null, 0,
			-1, -1, -1, Reason.DAMAGED_ENTRY, Origin.COMMITTED_METADATA);
	}

	// Every translation key in a component and its siblings, in reading order.
	private static List<String> keys(Component component) {
		List<String> keys = new ArrayList<>();
		collect(component, keys);
		return keys;
	}

	private static void collect(Component component, List<String> keys) {
		if (component.getContents() instanceof TranslatableContents translatable) keys.add(translatable.getKey());
		for (Component sibling : component.getSiblings()) collect(sibling, keys);
	}
}
