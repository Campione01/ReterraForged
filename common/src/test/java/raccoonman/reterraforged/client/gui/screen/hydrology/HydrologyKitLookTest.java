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
import raccoonman.reterraforged.client.gui.fluvialui.FluvialStatusBadge;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiSprites;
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

	// A landmass state's icon is its tone's; its word takes the design's quiet text colour, so 34 finished rows do not glow. The
	// map keeps its own hue. An outcome and its notice share one tone: done is ready, a note asks for attention, a refusal is a
	// refusal and not an error.
	@Test
	void landmassWordsAndOutcomesTakeTheDesignsQuietTones() {
		Map<State, StatusTone> expected = Map.of(State.READY, StatusTone.READY, State.QUICK_HYDROLOGY, StatusTone.READY, State.COMPUTING, StatusTone.COMPUTING, State.QUEUED, StatusTone.QUEUED,
			State.UNCOMPUTED, StatusTone.IDLE, State.REFUSED, StatusTone.REFUSED, State.DAMAGED, StatusTone.DAMAGED, State.TEMPORARILY_UNAVAILABLE,
			StatusTone.IDLE, State.RTF_RIVERS, StatusTone.IDLE);
		Map<State, Integer> words = Map.of(State.READY, 0xFF96C4A0, State.QUICK_HYDROLOGY, 0xFF82BFC4, State.COMPUTING, 0xFF7CE0FA, State.QUEUED, 0xFF94BEF2,
			State.UNCOMPUTED, 0xFFB0B0B0, State.REFUSED, 0xFFE89B7E, State.DAMAGED, 0xFFDC9EEB, State.TEMPORARILY_UNAVAILABLE, 0xFFB0B0B0, State.RTF_RIVERS,
			0xFFB0B0B0);
		for (State state : State.values()) {
			assertEquals(expected.get(state), HydrologyPalette.tone(state), state.name());
			assertEquals(words.get(state), HydrologyPalette.stateText(state), state.name());
		}
		assertNotEquals(HydrologyPalette.state(State.READY), HydrologyPalette.state(State.QUICK_HYDROLOGY));
		assertNotEquals(HydrologyPalette.state(State.READY), HydrologyPalette.stateText(State.READY), "the map keeps its own hue");
		assertEquals(StatusTone.READY, HydrologyPalette.feedback(HydrologyControls.Tone.DONE));
		assertEquals(StatusTone.STALE, HydrologyPalette.feedback(HydrologyControls.Tone.NOTE));
		assertEquals(StatusTone.REFUSED, HydrologyPalette.feedback(HydrologyControls.Tone.REFUSED));
		assertEquals(0x66000000, HydrologyPalette.SCRIM, "the world shows through, dimmed");
		assertEquals(0xBF0E1013, HydrologyPalette.PANEL, "neutral charcoal glass, not the navy chassis");
		assertEquals(0xE6000000, HydrologyPalette.EDGE);
		assertEquals(FluvialUiPalette.BRASS_HI, HydrologyPalette.BRASS);
		assertEquals(0xFFC49E5A, HydrologyPalette.BRASS);
		assertEquals(0xFFF2F2F2, HydrologyPalette.TEXT);
		assertEquals(0xFFC4C4C4, HydrologyPalette.TEXT_DIM);
		assertEquals(0xFFA6A6A6, HydrologyPalette.TEXT_FAINT);
		assertEquals(FluvialUiPalette.TEXT_SECTION, HydrologyPalette.TEXT_NOTE);
	}

	// The status band takes the editor's state strip: an accent bar and a dark ground per tone, the word white over it.
	@Test
	void theStatusBandsColoursFollowTheDesign() {
		Map<StatusTone, int[]> bands = Map.of(StatusTone.IDLE, new int[] { 0xFFB8C0C8, 0xD0181B20 }, StatusTone.READY, new int[] { 0xFF72B882, 0xD015241B },
			StatusTone.COMPUTING, new int[] { 0xFF7CE0FA, 0xD0122A38 }, StatusTone.QUEUED, new int[] { 0xFF8AB8F0, 0xD0162436 }, StatusTone.STALE,
			new int[] { 0xFFE6C06A, 0xD02E2514 }, StatusTone.REFUSED, new int[] { 0xFFE08A6C, 0xD0301C16 }, StatusTone.DAMAGED,
			new int[] { 0xFFD492E8, 0xD02A1A32 });
		bands.forEach((tone, colours) -> {
			assertEquals(colours[0], HydrologyPalette.band(tone).bar(), tone + " bar");
			assertEquals(colours[1], HydrologyPalette.band(tone).ground(), tone + " ground");
		});
		for (HydrologyStatus status : HydrologyStatus.values()) {
			assertTrue(bands.containsKey(status.tone()), status + " has a band");
		}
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

	// 35 of 103 landmasses of an 8 GiB world read Refused: islets with no drainage basin of their own that reaches the coast,
	// which keep RTF's rivers by design. They now read RTF rivers in the neutral word with a wave of their own, and their line
	// says, once, that the islet is too small for a river system of its own. A real refusal keeps its word, icon and line.
	@Test
	void anIsletReadsRtfRiversCalmlyAndARealRefusalStaysARefusal() {
		ZoneId zone = ZoneId.of("UTC");
		Landmass islet = refused(Reason.NO_COASTAL_BASIN);
		assertEquals(State.RTF_RIVERS, islet.mapState());
		assertEquals(State.REFUSED, refused(Reason.OVER_NODE_BUDGET).mapState());
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_STATE_PREFIX + "RTF_RIVERS"), keys(HydrologyRows.rowState(islet.mapState())));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_REASON_NO_COASTAL_BASIN), keys(HydrologyRows.landmassLine(islet, zone)),
			"its word already says RTF rivers");
		assertEquals(StatusTone.IDLE, HydrologyPalette.tone(State.RTF_RIVERS));
		assertEquals(HydrologyPalette.NEUTRAL, HydrologyPalette.band(State.RTF_RIVERS));
		assertEquals(FluvialUiSprites.RTF_RIVERS_ICON, HydrologyPalette.icon(State.RTF_RIVERS));
		for (State state : State.values()) {
			if (state != State.RTF_RIVERS) assertEquals(-1, HydrologyPalette.icon(state), state + " keeps its tone's icon");
		}
		HydrologyScreen.Detail detail = HydrologyScreen.detail(islet, null, null, zone);
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_STATE_PREFIX + "RTF_RIVERS"), keys(detail.word()));
		assertEquals(HydrologyPalette.stateText(State.RTF_RIVERS), detail.wordColor());
		assertEquals(StatusTone.IDLE, detail.tone());
		assertEquals(FluvialUiSprites.RTF_RIVERS_ICON, detail.icon());
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_REASON_NO_COASTAL_BASIN), keys(detail.lines().getFirst().text()));
		HydrologyScreen.Detail refusal = HydrologyScreen.detail(refused(Reason.OVER_NODE_BUDGET), null, null, zone);
		assertEquals(StatusTone.REFUSED, refusal.tone());
		assertEquals(-1, refusal.icon());
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_STATE_SHORT_REFUSED), keys(refusal.word()));
		RecordingCanvas drawn = new RecordingCanvas();
		HydrologyRows.icon(drawn, StatusTone.IDLE, detail.icon(), 4, 5);
		var cell = drawn.of("region").getFirst();
		assertEquals(List.of(FluvialUiSprites.RTF_RIVERS_ICON % 8 * FluvialUiSprites.ICON, FluvialUiSprites.RTF_RIVERS_ICON / 8 * FluvialUiSprites.ICON),
			List.of(cell.u(), cell.v()), "the wave's own cell of the sheet");
	}

	// The details' head names the landmass with its state word; a quick fallback's word says Quick Hydrology and its cause leads the
	// lines, before where it is; then the budget or why, then the times. Lines a landmass lacks close up.
	@Test
	void quickLandmassesNameTheirModeAndGiveAnyCauseTheFirstLine() {
		ZoneId zone = ZoneId.of("UTC");
		String name = RTFTranslationKeys.GUI_HYDROLOGY_LANDMASS;
		for (Origin origin : Origin.values()) {
			for (Reason reason : List.of(Reason.QUICK_HYDROLOGY, Reason.FULL_MODE_MEMORY, Reason.ADAPTIVE_SUPPORT_UNCERTIFIED,
				Reason.FULL_MODE_TOO_LARGE, Reason.IO_ERROR, Reason.OVER_NODE_BUDGET)) {
				var row = new Landmass(FixtureHydrologyScreenHook.READY_LANDMASS_ID, new Point(3, 7), null, State.READY, QueueState.NONE,
					null, null, 1000, 0, null, 0, -1, -1, -1, reason, origin);
				HydrologyScreen.Detail detail = HydrologyScreen.detail(row, null, null, zone);
				assertEquals(List.of(name), keys(detail.name()), row.toString());
				assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_STATE_PREFIX + "QUICK_HYDROLOGY"), keys(detail.word()), row.toString());
				assertEquals(HydrologyPalette.stateText(State.QUICK_HYDROLOGY), detail.wordColor());
				List<List<String>> lines = detail.lines().stream().map(line -> keys(line.text())).toList();
				List<List<String>> expected = new ArrayList<>();
				if (reason != Reason.QUICK_HYDROLOGY) expected.add(List.of(RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX + reason.name()));
				expected.add(List.of(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ANCHOR));
				if (origin == Origin.COMMITTED_METADATA) expected.add(List.of(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_SAVED));
				assertEquals(expected, lines, row.toString());
				assertEquals(HydrologyPalette.TEXT_DIM, detail.lines().getFirst().color(), "the second line reads a step brighter");
				detail.lines().stream().skip(1).forEach(line -> assertEquals(HydrologyPalette.TEXT_FAINT, line.color()));
			}
		}
		HydrologyScreen.Detail ready = HydrologyScreen.detail(landmass(State.READY), null, null, zone);
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_STATE_PREFIX + "READY"), keys(ready.word()));
		assertEquals(List.of(List.of(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_SAVED)), ready.lines().stream().map(line -> keys(line.text())).toList());
		HydrologyScreen.Detail refused = HydrologyScreen.detail(refused(Reason.FULL_MODE_TOO_LARGE), null, null, zone);
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_STATE_SHORT_REFUSED), keys(refused.word()), "a refusal in one word");
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_REASON_FULL_MODE_TOO_LARGE, RTFTranslationKeys.GUI_HYDROLOGY_RTF_RIVERS),
			keys(refused.lines().getFirst().text()), "why, and that it keeps RTF's rivers");
		HydrologyScreen.Detail world = HydrologyScreen.detail(refused(Reason.WORLD_REFUSAL), null, null, zone);
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX + "WORLD_REFUSAL"), keys(world.lines().getFirst().text()),
			"its reason already says RTF rivers");
		var computed = new Landmass(FixtureHydrologyScreenHook.READY_LANDMASS_ID, new Point(1280, -512), new HydrologySnapshot.Bounds(1280, -512, 3327, 1535),
			State.READY, QueueState.NONE, null, null, 1000, 0, HydrologySnapshot.Quality.BALANCED, 16_000_000, 1_000, 5_000, 4_000, Reason.NONE, Origin.LIVE);
		assertEquals(List.of(List.of(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ANCHOR, RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_SIZE),
			List.of(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_BUDGET),
			List.of(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_STARTED, RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ELAPSED)),
			HydrologyScreen.detail(computed, null, null, zone).lines().stream().map(line -> keys(line.text())).toList(), "place, budget, times: four lines with the head");
	}

	// A landmass known only from the map says where its row is; a creation row says why it was left out and where it is.
	@Test
	void detailsOfAnotherPagesLandmassAndOfACreationRow() {
		var owner = new raccoonman.reterraforged.network.hydrology.HydrologyMapTile.Owner(FixtureHydrologyScreenHook.READY_LANDMASS_ID, State.UNCOMPUTED);
		HydrologyScreen.Detail other = HydrologyScreen.detail(null, null, owner, ZoneId.of("UTC"));
		assertEquals(List.of(List.of(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_OTHER_PAGE)), other.lines().stream().map(line -> keys(line.text())).toList());
		assertEquals(StatusTone.IDLE, other.tone());
		var neighbor = new PreparationNeighbor(FixtureHydrologyScreenHook.READY_LANDMASS_ID, new Point(4, 5), NeighborState.REFUSED, NeighborReason.TIME_BUDGET);
		HydrologyScreen.Detail creation = HydrologyScreen.detail(null, neighbor, null, ZoneId.of("UTC"));
		assertEquals(List.of(List.of(RTFTranslationKeys.GUI_HYDROLOGY_NEIGHBOR_REASON_PREFIX + "TIME_BUDGET"), List.of(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ANCHOR)),
			creation.lines().stream().map(line -> keys(line.text())).toList());
		assertEquals(HydrologyPalette.neighborText(NeighborState.REFUSED), creation.wordColor());
		assertEquals(null, HydrologyScreen.detail(null, null, null, ZoneId.of("UTC")), "nothing selected, no details");
		assertEquals(1 + creation.lines().size(), HydrologyScreen.detailTooltip(creation).size(), "the tooltip holds the head and every line");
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
				assertTrue(narrow.stream().allMatch(line -> HydrologyMapWidget.NOTE_TEXT_X + RecordingCanvas.GAME_WIDTH.applyAsInt(line)
					+ HydrologyMapWidget.NOTE_TEXT_RIGHT <= strip), language + " " + key + ": every line inside its strip");
				assertEquals(1, HydrologyMapWidget.noteLines(RecordingCanvas.GAME_WIDTH, text, 280, RealisticRefusalScreen.locale(language)).size(),
					language + " " + key + " on the 640x400 map");
			}
		}
	}

	// Seen live at 480x270: the queue tab's hint read "Click to set the pregenera...". It wraps and shows whole; on 640x400 it stays one line.
	@Test
	void theQueueTabsHintShowsWholeOnTheNarrowestMap() throws Exception {
		for (String language : List.of("en_us", "zh_cn")) {
			String text = TranslationCoverageTest.lang(language).get(RTFTranslationKeys.GUI_HYDROLOGY_MAP_HINT_POINT).getAsString();
			// The caption's lines are the map's width less its 4 px margin and its edge.
			List<String> narrow = HydrologyScreen.hintLines(RecordingCanvas.GAME_WIDTH, text, 115 - 9, RealisticRefusalScreen.locale(language));
			assertTrue(narrow.size() <= HydrologyScreen.HINT_LINES, language + " " + narrow);
			assertEquals(text.replace(" ", ""), String.join("", narrow).replace(" ", ""), language + ": whole, nothing cut");
			assertTrue(narrow.stream().allMatch(line -> RecordingCanvas.GAME_WIDTH.applyAsInt(line) <= 115 - 9), language + ": inside the map " + narrow);
			assertEquals(1, HydrologyScreen.hintLines(RecordingCanvas.GAME_WIDTH, text, 280 - 9, RealisticRefusalScreen.locale(language)).size(),
				language + " on the 640x400 map");
		}
	}

	// Seen live (c4): white text on the blurred world fell under 4.5:1 before snow or sky. The panels are glass now, so the check
	// takes the worst world behind them: white snow under vanilla's in-world shade (a quarter black) and the screen's scrim. Every
	// colour the screen writes reads at least 4.5:1 (WCAG 2) on the ground under it there: the glass panel, a lit row, an unselected
	// tab, the status band, the map's caption and note strips over white texels, and the title over the dimmed world.
	@Test
	void everyTextReadsAtLeast4p5To1OnItsGroundWithSnowBehindTheScreen() {
		int snow = 0xFFFFFFFF;
		int world = over(HydrologyPalette.SCRIM, over(0x40000000, snow));
		int glass = over(HydrologyPalette.PANEL, world);
		Map<String, Integer> onGlass = new LinkedHashMap<>();
		onGlass.put("title", HydrologyPalette.TITLE);
		onGlass.put("text", HydrologyPalette.TEXT);
		onGlass.put("dim text", HydrologyPalette.TEXT_DIM);
		onGlass.put("faint text", HydrologyPalette.TEXT_FAINT);
		onGlass.put("zero", HydrologyPalette.TEXT_ZERO);
		onGlass.put("note", HydrologyPalette.TEXT_NOTE);
		for (int i = 0; i < HydrologyPalette.NOTES.length; i++) onGlass.put("settings note " + i, HydrologyPalette.NOTES[i]);
		for (State state : State.values()) onGlass.put("state word " + state, HydrologyPalette.stateText(state));
		List<PreparationNeighbor> neighbors = new ArrayList<>();
		for (NeighborState state : NeighborState.values()) {
			PreparationNeighbor neighbor = new PreparationNeighbor("%02x%030x".formatted(0x40 + state.ordinal(), 1), new Point(0, 0), state,
				state == NeighborState.DEFERRED ? NeighborReason.EXPLORATION : NeighborReason.TIME_BUDGET);
			neighbors.add(neighbor);
			onGlass.put("creation row word " + state, HydrologyPalette.neighborText(state));
		}
		List<HydrologyScreen.NoteLine> notes = HydrologyScreen.creationNotes(false, neighbors);
		for (int i = 0; i < notes.size(); i++) onGlass.put("creation note " + i, notes.get(i).color());
		onGlass.forEach((name, color) -> assertTrue(contrast(color, glass) >= 4.5D, name + " on the glass: " + contrast(color, glass)));
		for (int ground : new int[] { over(HydrologyPalette.ROW_HOVER, glass), over(HydrologyPalette.ROW_SELECTED, glass) }) {
			for (int color : new int[] { HydrologyPalette.TEXT, HydrologyRows.secondLineColor(true) }) {
				assertTrue(contrast(color, ground) >= 4.5D, Integer.toHexString(color) + " on a lit row: " + contrast(color, ground));
			}
		}
		assertTrue(contrast(HydrologyRows.secondLineColor(false), over(HydrologyPalette.ROW_SELECTED, glass)) < 4.5D,
			"the check can fail: a lit row's second line needs the brighter colour");
		assertTrue(contrast(HydrologyPalette.TEXT_FAINT, over(HydrologyPalette.TAB, world)) >= 4.5D, "an unselected tab's label");
		assertTrue(contrast(HydrologyPalette.TEXT_TAB_HOVER, over(HydrologyPalette.TAB_HOVER, world)) >= 4.5D, "a hovered tab's label");
		assertTrue(contrast(HydrologyPalette.TITLE, world) >= 4.5D, "the title over the dimmed snow: " + contrast(HydrologyPalette.TITLE, world));
		for (StatusTone tone : StatusTone.values()) {
			int band = over(HydrologyPalette.band(tone).ground(), world);
			for (int color : new int[] { HydrologyPalette.TITLE, HydrologyPalette.TEXT_DIM, HydrologyPalette.ATTENTION.text(), HydrologyPalette.DAMAGED.text(),
				HydrologyPalette.WAITING.text() }) {
				assertTrue(contrast(color, band) >= 4.5D, tone + " band, " + Integer.toHexString(color) + ": " + contrast(color, band));
			}
			assertTrue(contrast(tone.badgeText, tone.badgeBackground) >= 4.5D, tone + " notice: " + contrast(tone.badgeText, tone.badgeBackground));
		}
		int caption = over(HydrologyPalette.CAPTION, snow);
		for (int color : new int[] { HydrologyPalette.TEXT, HydrologyPalette.TEXT_DIM, HydrologyPalette.TEXT_NOTE }) {
			assertTrue(contrast(color, caption) >= 4.5D, Integer.toHexString(color) + " on a caption strip over white: " + contrast(color, caption));
		}
		assertTrue(contrast(HydrologyPalette.MAP_NOTE_TEXT, over(HydrologyPalette.MAP_NOTE, snow)) >= 4.5D, "the map's note over white");
		assertTrue(contrast(HydrologyPalette.state(State.REFUSED), glass) < 4.5D, "the check can fail: the map's refused hue would not read");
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
