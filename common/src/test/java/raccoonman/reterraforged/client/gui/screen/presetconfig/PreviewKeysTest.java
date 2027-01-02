package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.function.ToIntFunction;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;

/** The strip at the lower left of the map: what it names, how low it stays, and when it stands aside. */
class PreviewKeysTest {
	private static final ToIntFunction<String> WIDTH = text -> text.codePoints().map(c -> c < 128 ? 6 : 9).sum();
	// The editor's map on a screen of 640 by 400 GUI pixels.
	private static final int MAP = 248;
	private static final List<String> CHINESE = List.of("\u6CB3\u9053\uFF08\u8D8A\u4EAE\u6C34\u8D8A\u591A\uFF09", "\u6E56\u6CCA", "\u6E7F\u5730", "\u6CB3\u53E3",
		"\u672A\u8BA1\u7B97\uFF08RTF \u5730\u5F62\uFF09");
	private static final List<String> ENGLISH = List.of("Channels (brighter: more water)", "Lakes", "Wetlands", "River mouths", "Not computed (RTF terrain)");

	@Test
	void theStripNamesOnlyWhatTheViewShows() {
		int[] colors = new int[16];
		Arrays.fill(colors, RenderMode.FLOW_LAND);
		colors[3] = RenderMode.FLOW_SEA;
		assertEquals(0, waters(colors), "land and sea need no key");
		colors[5] = RenderMode.flowChannel(7.0);
		assertEquals(1, waters(colors));
		colors[6] = RenderMode.FLOW_OUTLET;
		assertEquals(1 | 8, waters(colors));
		colors[7] = RenderMode.FLOW_LAKE;
		colors[8] = RenderMode.FLOW_WETLAND;
		assertEquals(15, waters(colors));
		assertEquals(0, PreviewKeys.waters(RenderMode.FLUVIAL_EROSION, grid(colors)), "another view");
		assertEquals(0, PreviewKeys.waters(RenderMode.FLUVIAL_FLOW, null));
	}

	private static int waters(int[] colors) {
		return PreviewKeys.waters(RenderMode.FLUVIAL_FLOW, grid(colors));
	}

	private static ReadyPreviewFacts.Grid grid(int[] colors) {
		int count = colors.length;
		return new ReadyPreviewFacts.Grid(RenderMode.FLUVIAL_FLOW, 4, new PreviewProjection.Identity("key", 1, "key"), colors.clone(), new int[count],
			new int[count], new float[count], new int[count]);
	}

	@Test
	void theStripStaysLowAndInsideTheMap() {
		assertEquals(15, PreviewKeys.strip(CHINESE.subList(0, 2), WIDTH, MAP).height(), "a river and a lake take one line");
		assertEquals(26, PreviewKeys.strip(CHINESE, WIDTH, MAP).height(), "all of them in Chinese take two");
		assertEquals(37, PreviewKeys.strip(ENGLISH, WIDTH, MAP).height(), "and in English three");
		for (var labels : List.of(CHINESE, ENGLISH)) {
			for (int map = 60; map <= 600; map += 7) {
				var strip = PreviewKeys.strip(labels, WIDTH, map);
				assertEquals(labels.size(), strip.entries().size());
				assertTrue(strip.width() <= map - 2 * PreviewKeys.MARGIN, "a map of " + map + ": a strip of " + strip.width());
				var before = strip.entries().getFirst();
				for (var entry : strip.entries().subList(1, labels.size())) {
					assertTrue(entry.line() > before.line() && entry.x() == 0
						|| entry.line() == before.line() && entry.x() > before.x() + WIDTH.applyAsInt(before.label()), "no entry lies over another");
					before = entry;
				}
			}
		}
	}

	@Test
	void theStripStandsAsideForAPointerThatStays() {
		var box = new StepAside.Box(100, 200, 180, 215);
		var step = new StepAside();
		assertFalse(step.aside(box, 140, 207, true, 0));
		assertFalse(step.aside(box, 140, 207, true, 59), "a pointer that passes changes nothing");
		assertFalse(step.aside(box, 60, 207, true, 61));
		assertFalse(step.aside(box, 97, 207, true, 100));
		assertTrue(step.aside(box, 97, 207, true, 160), "close by for a moment: the strip goes");
		assertTrue(step.aside(box, 92, 207, true, 1000), "and does not return at its edge");
		assertTrue(step.aside(box, 87, 207, true, 1100));
		assertTrue(step.aside(box, 87, 207, true, 1249));
		assertFalse(step.aside(box, 87, 207, true, 1250), "well away for a moment: it is back");
		assertFalse(step.aside(box, 140, 207, true, 2000));
		assertTrue(step.aside(box, 140, 207, true, 2060));
		assertTrue(step.aside(box, 140, 207, false, 2100));
		assertFalse(step.aside(box, 140, 207, false, 2250), "off the map it stands");
	}
}
