package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.time.Duration;
import java.util.Objects;

import org.jetbrains.annotations.Nullable;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * The full text of the computation's panel on a preview it covers, after the pointer has rested there. The preview hands it to the
 * screen itself, placed by {@link ScreenEdgeTooltipPositioner}, as the widget's own tooltip would go past the screen's top edge.
 */
final class PreviewDetailsTooltip {
	private final Duration delay;
	@Nullable
	private String text;
	@Nullable
	private Tooltip tooltip;
	private long shownSince = Long.MIN_VALUE;

	PreviewDetailsTooltip(Duration delay) {
		this.delay = delay;
	}

	void set(@Nullable String text) {
		if (Objects.equals(this.text, text)) return;
		this.text = text;
		this.tooltip = text == null ? null : Tooltip.create(Component.literal(text));
	}

	/** Called once a frame after the preview has drawn. */
	void render(AbstractWidget preview) {
		Minecraft minecraft = Minecraft.getInstance();
		boolean pointed = preview.isHovered() || preview.isFocused() && minecraft.getLastInputType().isKeyboard();
		if (this.tooltip == null || !pointed) {
			this.shownSince = Long.MIN_VALUE;
			return;
		}
		long now = Util.getMillis();
		if (this.shownSince == Long.MIN_VALUE) this.shownSince = now;
		if (now - this.shownSince > this.delay.toMillis() && minecraft.screen != null) {
			minecraft.screen.setTooltipForNextRenderPass(this.tooltip, new ScreenEdgeTooltipPositioner(preview.getRectangle()), false);
		}
	}
}
