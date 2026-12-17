package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;

// The estimate row is one list row: two lines at most, and the short wording when the long one will not fit.
class FluvialEstimateLabelTest {
	private static final ToIntFunction<String> WIDTH = (text) -> text.codePointCount(0, text.length()) * 6;
	private static final Component LONG = Component.literal("Full mode estimate: about 1 h 20 min (1-3 h)");
	private static final Component SHORT = Component.literal("Full mode estimate: about 1 h 20 min");

	@Test
	void aWideColumnKeepsTheLongLineInOneRow() {
		var fitted = FluvialEstimateLabel.fit(List.of(LONG, SHORT), WIDTH, 400, Locale.ENGLISH);
		assertEquals(List.of(LONG.getString()), fitted.lines());
		assertFalse(fitted.cut());
	}

	@Test
	void theLongLineMayUseBothLines() {
		List<String> lines = FluvialEstimateLabel.fit(List.of(LONG, SHORT), WIDTH, 150, Locale.ENGLISH).lines();
		assertEquals(2, lines.size());
		assertEquals(LONG.getString(), String.join(" ", lines));
	}

	@Test
	void aNarrowColumnFallsBackToTheLineWithoutItsRange() {
		List<String> lines = FluvialEstimateLabel.fit(List.of(LONG, SHORT), WIDTH, 120, Locale.ENGLISH).lines();
		assertEquals(2, lines.size());
		assertEquals(SHORT.getString(), String.join(" ", lines));
	}

	@Test
	void whenNothingFitsTheShortestIsCutAtItsSecondLine() {
		var fitted = FluvialEstimateLabel.fit(List.of(LONG, SHORT), WIDTH, 60, Locale.ENGLISH);
		assertEquals(List.of("Full mode", "estimate:…"), fitted.lines(), "two lines, the second ending in an ellipsis");
		assertTrue(fitted.cut());
		assertEquals(SHORT.getString(), fitted.whole(), "the whole text stays for the tooltip and the narration");
	}

	@Test
	void noLineRunsPastTheRow() {
		for (int width = 40; width <= 160; width++) {
			var fitted = FluvialEstimateLabel.fit(List.of(LONG, SHORT), WIDTH, width, Locale.ENGLISH);
			assertTrue(fitted.lines().size() <= 2, width + ": " + fitted.lines());
			for (String line : fitted.lines()) {
				assertTrue(WIDTH.applyAsInt(line) <= width, width + ": " + line);
			}
		}
	}

	@Test
	void noCandidateMeansNoLines() {
		assertEquals(List.of(), FluvialEstimateLabel.fit(List.of(), WIDTH, 400, Locale.ENGLISH).lines());
	}
}
