package raccoonman.reterraforged.client.gui;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

/** A font of {@link #CHAR} pixels a character that splits text into lines of whole characters, without the game's font files. */
public final class TestFonts {
	public static final int CHAR = 6;

	private TestFonts() {
	}

	public static Font fixedWidth() {
		return new Font(id -> null, false) {
			@Override
			public int width(String text) {
				return text.length() * CHAR;
			}

			@Override
			public int width(FormattedText text) {
				return text.getString().length() * CHAR;
			}

			@Override
			public int width(FormattedCharSequence text) {
				return text(text).length() * CHAR;
			}

			@Override
			public String plainSubstrByWidth(String text, int maxWidth) {
				return this.plainSubstrByWidth(text, maxWidth, false);
			}

			@Override
			public String plainSubstrByWidth(String text, int maxWidth, boolean fromEnd) {
				int fits = Math.clamp(maxWidth / CHAR, 0, text.length());
				return fromEnd ? text.substring(text.length() - fits) : text.substring(0, fits);
			}

			@Override
			public List<FormattedCharSequence> split(FormattedText text, int maxWidth) {
				String all = text.getString();
				int each = Math.max(1, maxWidth / CHAR);
				List<FormattedCharSequence> lines = new ArrayList<>();
				for (int start = 0; start < all.length(); start += each) {
					lines.add(FormattedCharSequence.forward(all.substring(start, Math.min(all.length(), start + each)), Style.EMPTY));
				}
				return lines;
			}
		};
	}

	public static String text(FormattedCharSequence line) {
		StringBuilder out = new StringBuilder();
		line.accept((index, style, codePoint) -> {
			out.appendCodePoint(codePoint);
			return true;
		});
		return out.toString();
	}
}
