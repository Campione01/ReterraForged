package raccoonman.reterraforged.client.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.ToIntFunction;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.Unit;
import raccoonman.reterraforged.client.gui.screen.LineBreaking;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;

public final class Tooltips {
	/** The width vanilla splits a tooltip to (Tooltip.MAX_WIDTH). */
	public static final int WIDTH = 170;

	public static String translationKey(String key) {
		return key + ".tooltip";
	}

	public static String failTranslationKey(String key) {
		return translationKey(key) + ".fail";
	}

	public static Tooltip create(String key) {
		return create(Component.translatable(key));
	}

	/**
	 * A tooltip wrapped at the game language's line breaks: vanilla splits at spaces, so a Chinese help text breaks at any character
	 * and a line can start with 「。」. Each line is no wider than vanilla's own split, so it only follows the line ends. A styled
	 * message, or one built where no client is running, is left to vanilla. The narration keeps the message itself.
	 */
	public static Tooltip create(Component message) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft == null || minecraft.font == null || styled(message)) {
			return Tooltip.create(message);
		}
		Locale locale = RealisticRefusalScreen.locale(minecraft.getLanguageManager().getSelected());
		return Tooltip.create(Component.literal(String.join("\n", lines(message.getString(), minecraft.font::width, WIDTH, locale))), message);
	}

	/** The tooltip's lines: each paragraph wrapped on its own at the language's breaks. */
	public static List<String> lines(String text, ToIntFunction<String> width, int maxWidth, Locale locale) {
		List<String> lines = new ArrayList<>();
		for (String paragraph : text.split("\n", -1)) {
			lines.addAll(paragraph.isEmpty() ? List.of("") : LineBreaking.wrap(paragraph, width, maxWidth, locale));
		}
		return lines;
	}

	private static boolean styled(Component message) {
		return message.visit((style, text) -> style.isEmpty() || text.isEmpty() ? Optional.empty() : Optional.of(Unit.INSTANCE), Style.EMPTY).isPresent();
	}
}
