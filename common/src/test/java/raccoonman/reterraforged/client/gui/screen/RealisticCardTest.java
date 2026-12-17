package raccoonman.reterraforged.client.gui.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiSprites;
import raccoonman.reterraforged.client.gui.fluvialui.RecordingCanvas;
import raccoonman.reterraforged.client.gui.screen.presetconfig.TranslationCoverageTest;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class RealisticCardTest {
	private static final int FONT_LINE = 9;
	// The owner's 4K screen (GUI 640x400) and a 1080p window at GUI scale 4 (480x270).
	private static final int[][] SCREENS = { { 640, 400 }, { 480, 270 } };

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	// The longest problem and remedy of any refusal, in both languages, on a card that stays inside the screen with its buttons
	// under it; the column is never wider than the refusal screen's cap.
	@Test
	void theLongestRefusalFitsItsCardAndButtonsOnBothScreens() throws Exception {
		for (String lang : List.of("en_us", "zh_cn")) {
			JsonObject texts = TranslationCoverageTest.lang(lang);
			Locale locale = RealisticRefusalScreen.locale(lang);
			List<String> keys = new java.util.ArrayList<>(TranslationCoverageTest.SAVED_REFUSALS);
			keys.addAll(TranslationCoverageTest.CREATE_REFUSALS);
			for (int[] screen : SCREENS) {
				int cap = RealisticRefusalScreen.columnCap(screen[0]);
				int problem = 0;
				int remedy = 0;
				int widest = 0;
				for (String key : keys) {
					String text = texts.get(key).getAsString().replace("%s", "20261126");
					List<String> lines = RealisticRefusalScreen.paragraph(text, RecordingCanvas.GAME_WIDTH, cap - 2 * RealisticCard.WELL_INSET, locale);
					problem = Math.max(problem, RealisticRefusalScreen.paragraph(text, RecordingCanvas.GAME_WIDTH, cap, locale).size());
					remedy = Math.max(remedy, lines.size());
					for (String line : lines) widest = Math.max(widest, RecordingCanvas.GAME_WIDTH.applyAsInt(line) + 2 * RealisticCard.WELL_INSET);
				}
				int column = RealisticCard.column(widest, 200, cap);
				String what = lang + " " + screen[0] + "x" + screen[1];
				assertTrue(column <= cap, what + ": the column keeps to the cap");
				RealisticCard.Box card = RealisticCard.place(screen[0], screen[1], column, RealisticRefusalScreen.bodyHeight(problem, remedy, FONT_LINE));
				assertTrue(card.left() >= 0 && card.right() <= screen[0], what + ": the card is inside the screen " + card);
				assertTrue(card.buttonsY() >= card.bottom() + RealisticCard.BUTTON_GAP, what + ": the buttons are under the card " + card);
				assertTrue(card.buttonsY() + RealisticCard.BUTTON_HEIGHT <= screen[1], what + ": and on the screen " + card);
				assertEquals(screen[0] / 2, card.left() + card.width() / 2, 1, what + ": centred");
			}
		}
	}

	// The check screen's card at its tallest note: the gauge under the two counts, the card and Cancel on the screen.
	@Test
	void theCheckCardKeepsCancelOnTheScreen() {
		for (int[] screen : SCREENS) {
			RealisticCard.Box card = RealisticCard.place(screen[0], screen[1], RealisticRefusalScreen.columnCap(screen[0]),
				RealisticCreateCheckScreen.bodyHeight(4, FONT_LINE));
			assertTrue(card.buttonsY() + RealisticCard.BUTTON_HEIGHT <= screen[1], screen[0] + ": Cancel is on the screen " + card);
		}
	}

	// The card's face: the slate panel and brass frame, the state's tint on its inner edge for a refusal, and the band with the
	// state's icon and the title at full size.
	@Test
	void theCardIsTheSlatePanelWithTheStatesBand() {
		RealisticCard.Box card = RealisticCard.place(640, 400, 300, 60);
		RecordingCanvas canvas = new RecordingCanvas();
		RealisticCard.draw(canvas, card, StatusTone.REFUSED, "Can't open this world", 0L);
		assertEquals(FluvialUiPalette.PANEL_SCRIM, canvas.of("fill").getFirst().color(), "the slate panel");
		assertEquals(FluvialUiSprites.PANEL_FRAME, canvas.of("sprite").getFirst().sprite(), "the brass frame");
		assertTrue(canvas.of("fill").stream().anyMatch(op -> op.color() == StatusTone.REFUSED.frameTint), "a refusal tints the frame");
		assertEquals(StatusTone.REFUSED.iconSlot * FluvialUiSprites.ICON, canvas.of("region").getFirst().u(), "the refusal icon");
		var title = canvas.of("text").getFirst();
		assertEquals("Can't open this world", title.text());
		assertEquals(StatusTone.REFUSED.badgeText, title.color());
		assertTrue(title.x() >= card.bodyLeft() && title.right() <= card.right() - RealisticCard.PAD, "the title inside the card");
		assertTrue(canvas.of("scaled").isEmpty(), "no text is scaled");
	}
}
