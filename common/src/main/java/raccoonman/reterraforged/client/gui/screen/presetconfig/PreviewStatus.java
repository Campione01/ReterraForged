package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialMessages;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;

/** What the computation has to say over the preview: its progress or its failure in the middle, and the notices of a result across the top. */
final class PreviewStatus {
	private static final Duration DETAILS_DELAY = Duration.ofMillis(1500L);
	private static final int FAILURE = 0xFFFF5555;

	private final PresetConfigScreen screen;
	private final PreviewRevealLatch reveal = new PreviewRevealLatch();
	private final PreviewDetailsTooltip details = new PreviewDetailsTooltip(DETAILS_DELAY);
	@Nullable
	private ScreenRectangle both;

	PreviewStatus(PresetConfigScreen screen) {
		this.screen = screen;
	}

	/** At the start of a render pass: a frame that waits is painted, then the state is read once for everything that is drawn. */
	void beginPass(Runnable pendingUploads) {
		this.reveal.beginPass(pendingUploads, this.screen.fluvialCoordinator());
		if (!this.reveal.state().busy()) this.screen.estimateSession().startFinished(this.reveal.display().failure());
	}

	/** The line that says the settings are no longer those of the result, in this much room; null while they are, or while something else says so. */
	@Nullable
	Component outdated(ToIntFunction<String> width, int room) {
		return this.reveal.outdated() ? outdatedLine(width, room) : null;
	}

	static Component outdatedLine(ToIntFunction<String> width, int room) {
		Component whole = Component.translatable(RTFTranslationKeys.fluvialStatus(FluvialPreviewState.STALE));
		return width.applyAsInt(whole.getString()) <= room ? whole : Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_STALE_SHORT);
	}

	/** @param both the previews of a pair with what is between them, over which everything is said once; null for a single one */
	void pair(@Nullable ScreenRectangle both) {
		this.both = both;
	}

	/** Draws over a preview; returns whether it is covered. Over one of a pair {@link #renderOverBoth} draws. */
	boolean render(GuiGraphics graphics, AbstractWidget preview) {
		if (this.both == null) this.render(graphics, preview.getRectangle(), preview);
		return this.covered();
	}

	/** After the previews of a pair have been drawn. {@code pointed}: the one that shows the details while the mouse rests on it. */
	void renderOverBoth(GuiGraphics graphics, AbstractWidget pointed) {
		this.render(graphics, this.both, pointed);
	}

	boolean covered() {
		return this.reveal.cover() != PreviewRevealLatch.Cover.NONE;
	}

	private void render(GuiGraphics graphics, ScreenRectangle over, AbstractWidget pointed) {
		var cover = this.reveal.cover();
		var display = this.reveal.display();
		Throwable failure = this.reveal.failed() ? display.failure() : display.previewNotice();
		String detail = FluvialMessages.hasDetail(failure) && !this.reveal.state().busy() ? FluvialMessages.detail(failure).getString() : null;
		Font font = Minecraft.getInstance().font;
		switch (cover) {
			case PROGRESS -> {
				var overlay = PreviewComputeOverlay.running(this.reveal.state(), this.reveal.progress(), over, font::width, locale());
				overlay.draw(graphics, font, over);
				if (PreviewComputeOverlay.unsure(this.reveal.state(), this.reveal.progress())) detail = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_MEMORY_NOT_RESERVED).getString();
			}
			case FAILURE -> {
				boolean broken = this.reveal.state() == FluvialPreviewState.READY;
				String reason = (broken ? FluvialMessages.previewNotice(display.previewNotice()) : FluvialMessages.describe(failure, display.error())).getString();
				String title = Component.translatable(titleKey(broken || display.previewFailed(), FluvialMessages.refused(failure))).getString();
				var overlay = PreviewComputeOverlay.stopped(title, reason, over, font::width, locale());
				overlay.draw(graphics, font, over);
				if (detail == null && overlay.cut()) detail = reason;
			}
			case NONE -> { }
		}
		this.details.set(detail);
		this.details.render(pointed);
	}

	/** @param refused whether the computation is not possible like this, which is no error */
	static String titleKey(boolean previewFailed, boolean refused) {
		if (previewFailed) return RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_PREVIEW_FAILED;
		return refused ? RTFTranslationKeys.GUI_FLUVIAL_PANEL_REFUSED : RTFTranslationKeys.fluvialStatus(FluvialPreviewState.FAILED);
	}

	private static Locale locale() {
		return RealisticRefusalScreen.locale(Minecraft.getInstance().getLanguageManager().getSelected());
	}

	/**
	 * The strip at the top of the preview: why a newer computation failed, or else the islands a result left to RTF's own terrain, or else the
	 * islands its Start left out; either way followed by a neighbour search that stopped at its limit. Returns its bottom, {@code y} without one.
	 * Of a pair the left preview alone has it.
	 */
	int renderNotice(GuiGraphics graphics, int x, int y, int width) {
		if (this.both != null && x != this.both.left()) return y;
		if (!this.reveal.realistic() || this.reveal.state() != FluvialPreviewState.READY) return y;
		var display = this.reveal.display();
		if (this.reveal.failed()) {
			return drawStrip(graphics, FluvialMessages.describe(display.failure(), display.error()), FAILURE, x, y, width);
		}
		if (display.previewNotice() != null) {
			return drawStrip(graphics, FluvialMessages.previewNotice(display.previewNotice()), PreviewComputeOverlay.TEXT, x, y, width);
		}
		var drawn = this.screen.fluvialCoordinator().drawnResult();
		Component summary = FluvialNotices.summaryNotice(drawn);
		if (summary == null) return y;
		// A skipped island is the stronger news.
		return drawStrip(graphics, summary, FluvialNotices.skippedNotice(drawn) == null ? PreviewComputeOverlay.TEXT : PreviewComputeOverlay.WARNING, x, y, width);
	}

	// Up to three lines at the language's breaks; a last line that still does not fit scrolls. Returns the strip's bottom.
	private static int drawStrip(GuiGraphics graphics, Component text, int color, int x, int y, int width) {
		Font font = Minecraft.getInstance().font;
		int left = x + PreviewStrip.MARGIN;
		int right = left + PreviewStrip.textWidth(width);
		List<String> lines = PreviewStrip.lines(text.getString(), font::width, right - left, locale());
		int bottom = y + PreviewStrip.height(lines.size());
		graphics.fill(x, y, x + width, bottom, PreviewComputeOverlay.CLOTH);
		for (int i = 0; i < lines.size(); i++) {
			int lineY = y + PreviewStrip.MARGIN + i * PreviewStrip.LINE_HEIGHT;
			String line = lines.get(i);
			if (font.width(line) <= right - left) graphics.drawString(font, line, left, lineY, color);
			else ScrollingText.draw(graphics, font, Component.literal(line), left, lineY - 1, right, lineY + 9, color);
		}
		return bottom;
	}

	/** The game's scrolling label, which only its widgets can call. */
	private abstract static class ScrollingText extends AbstractWidget {
		private ScrollingText() {
			super(0, 0, 0, 0, Component.empty());
		}

		private static void draw(GuiGraphics graphics, Font font, Component text, int left, int top, int right, int bottom, int color) {
			renderScrollingString(graphics, font, text, left, top, right, bottom, color);
		}
	}
}
