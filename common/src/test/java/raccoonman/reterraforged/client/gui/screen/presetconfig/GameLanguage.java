package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import com.google.gson.JsonParser;

import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

/** The game's language with this mod's strings, as the client loads it. */
final class GameLanguage {
	private GameLanguage() {
	}

	static Locale locale(String code) {
		return code.startsWith("zh") ? Locale.SIMPLIFIED_CHINESE : Locale.US;
	}

	/** Whoever calls this puts the language of before back. */
	static void use(String code) throws IOException {
		Map<String, String> strings = new HashMap<>();
		try (var in = GameLanguage.class.getResourceAsStream("/assets/reterraforged/lang/" + code + ".json")) {
			assertNotNull(in, code);
			JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject().entrySet()
				.forEach(entry -> strings.put(entry.getKey(), entry.getValue().getAsString()));
		}
		// The game's own words that the editor uses.
		boolean chinese = code.equals("zh_cn");
		strings.put("options.on", chinese ? "\u5F00" : "ON");
		strings.put("options.off", chinese ? "\u5173" : "OFF");
		strings.put("options.generic_value", chinese ? "%s\uFF1A%s" : "%s: %s");
		strings.put("biome.minecraft.river", chinese ? "\u6CB3\u6D41" : "River");
		Language.inject(new Language() {
			@Override
			public String getOrDefault(String key, String fallback) {
				return strings.getOrDefault(key, fallback);
			}

			@Override
			public boolean has(String key) {
				return strings.containsKey(key);
			}

			@Override
			public boolean isDefaultRightToLeft() {
				return false;
			}

			@Override
			public FormattedCharSequence getVisualOrder(FormattedText text) {
				return FormattedCharSequence.forward(text.getString(), Style.EMPTY);
			}
		});
	}
}
