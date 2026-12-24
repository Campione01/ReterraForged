package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The landmass pager's line within its width: its notes shorten before the line is cut. */
class HydrologyPagerTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	// At 640 x 400 the pager text has 264 pixels. Measured in English at six pixels a character, the long notes do not fit together:
	// the indexing note shortens first, then the search note, and the line always ends inside the pager.
	@Test
	void theSearchNoteFitsWhileIndexingRuns() throws Exception {
		JsonObject english = english();
		ToIntFunction<Component> width = component -> text(component, english).length() * 6;
		Component line = HydrologyScreen.pagerLine(1, false, false, width, 264);
		assertTrue(width.applyAsInt(line) <= 264, text(line, english));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_PAGE, RTFTranslationKeys.GUI_HYDROLOGY_LIST_INDEXING_SHORT,
			RTFTranslationKeys.GUI_HYDROLOGY_LIST_SEARCH_STOPPED_SHORT), keys(line), "both notes stay readable: " + text(line, english));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_PAGE, RTFTranslationKeys.GUI_HYDROLOGY_LIST_INDEXING_SHORT,
			RTFTranslationKeys.GUI_HYDROLOGY_LIST_SEARCH_STOPPED), keys(HydrologyScreen.pagerLine(1, false, false, width, 330)),
			"a little wider, the search note keeps its full words");
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_PAGE, RTFTranslationKeys.GUI_HYDROLOGY_LIST_SEARCH_STOPPED),
			keys(HydrologyScreen.pagerLine(1, true, false, width, 264)), "without indexing the long note fits");
		assertEquals(keys(HydrologyScreen.pagerLine(3, false, true)), keys(HydrologyScreen.pagerLine(3, false, true, width, 2000)),
			"with room the pager keeps its long notes");
	}

	private static JsonObject english() throws Exception {
		try (InputStream stream = HydrologyPagerTest.class.getResourceAsStream("/assets/reterraforged/lang/en_us.json")) {
			assertNotNull(stream);
			String text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
			return JsonParser.parseString(text.startsWith("\uFEFF") ? text.substring(1) : text).getAsJsonObject();
		}
	}

	// The English a component reads as, from the shipped language file.
	private static String text(Component component, JsonObject english) {
		StringBuilder out = new StringBuilder();
		if (component.getContents() instanceof TranslatableContents translatable) {
			String template = english.has(translatable.getKey()) ? english.get(translatable.getKey()).getAsString() : translatable.getKey();
			for (Object arg : translatable.getArgs()) {
				String value = arg instanceof Component inner ? text(inner, english) : String.valueOf(arg);
				template = template.replaceFirst("%s", java.util.regex.Matcher.quoteReplacement(value));
			}
			out.append(template);
		} else if (component.getContents() instanceof PlainTextContents plain) {
			out.append(plain.text());
		}
		for (Component sibling : component.getSiblings()) out.append(text(sibling, english));
		return out.toString();
	}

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
