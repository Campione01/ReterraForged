package raccoonman.reterraforged.client.gui.screen.page;

import java.util.List;
import java.util.function.ToIntFunction;

import net.minecraft.network.chat.Component;

public record FooterActionLayout(int actionX, int previousX, int buttonWidth, int padding) {
	// AbstractButton gives its label two pixels of inset on each side.
	private static final int LABEL_INSETS = 4;

	public static FooterActionLayout centered(int screenWidth, int buttonWidth, int padding) {
		return centered(screenWidth, buttonWidth, padding, buttonWidth);
	}

	static FooterActionLayout centered(int screenWidth, int buttonWidth, int padding, int naturalActionWidth) {
		int center = screenWidth / 2;
		int previousX = center - (buttonWidth * 2 + padding * 3);
		// When the full label cannot fit, the vanilla button scrolls its text within the remaining space.
		int actionWidth = Math.max(buttonWidth, Math.min(naturalActionWidth, previousX - padding));
		return new FooterActionLayout(previousX - padding - actionWidth, previousX, actionWidth, padding);
	}

	static int naturalWidth(int buttonWidth, List<Component> labels, ToIntFunction<Component> textWidth) {
		int width = buttonWidth;
		for (Component label : labels) width = Math.max(width, textWidth.applyAsInt(label) + LABEL_INSETS);
		return width;
	}

	public FooterActionLayout {
		if (buttonWidth <= 0 || padding < 0 || actionX + buttonWidth + padding != previousX) {
			throw new IllegalArgumentException("Footer action must sit immediately left of the previous-page button");
		}
	}
}
