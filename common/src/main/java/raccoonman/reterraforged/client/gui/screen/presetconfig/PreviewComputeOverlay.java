package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.screen.LineBreaking;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreparationStage;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.MemoryDecision;

/**
 * What the computation says in the middle of the preview, over a dark cloth through which the land is still seen: how far it is, with the
 * bar the game has for a boss, or why there is no result.
 *
 * @param bar null for a computation that has stopped
 * @param cut whether not all of the text has found room
 */
record PreviewComputeOverlay(List<Line> lines, @Nullable Bar bar, boolean cut) {
	static final int CLOTH = 0x9C000000;
	static final int TEXT = 0xFFD8D8D8;
	static final int WARNING = 0xFFF7D26A;
	private static final int TITLE = 0xFFFFFFFF;
	private static final String BETWEEN = " \u00B7 ";
	private static final String NO_BREAK = "\u00A0";
	/** Between the text or the bar and either side of the preview. */
	private static final int MARGIN = 12;
	private static final int LINE = 11;
	private static final int GLYPH = 9;
	private static final int ABOVE_BAR = 9;
	private static final int BELOW_BAR = 9;
	private static final int BELOW_TITLE = 6;
	private static final int BAR_WIDTH = 182;
	private static final int BAR_HEIGHT = 5;
	// The end of the bar's picture, which a shorter bar keeps.
	private static final int BAR_END = 3;

	/** One line of text, in the middle of the preview. */
	record Line(String text, int x, int y, int color) {
	}

	enum BarColor {
		BLUE, GREEN, YELLOW;

		private final ResourceLocation ground = sprite(this.name().toLowerCase(Locale.ROOT) + "_background");
		private final ResourceLocation progress = sprite(this.name().toLowerCase(Locale.ROOT) + "_progress");
	}

	private static final ResourceLocation NOTCHES = sprite("notched_6_background");
	private static final ResourceLocation NOTCHES_PASSED = sprite("notched_6_progress");

	/** @param filled how much of the width the progress takes */
	record Bar(BarColor color, int x, int y, int width, int filled) {
	}

	private static ResourceLocation sprite(String name) {
		return ResourceLocation.withDefaultNamespace("boss_bar/" + name);
	}

	/** Whether the computation goes on without the rest of its memory reserved, and so may stop. */
	static boolean unsure(FluvialPreviewState state, FluvialProgressSnapshot progress) {
		return state == FluvialPreviewState.COMPUTING && progress.stage() != FluvialPreparationStage.READY && progress.memoryDecision() == MemoryDecision.ON_DEMAND;
	}

	/** A computation that runs, ends or is being cancelled. {@code over}: the preview, or both of a pair with what is between them. */
	static PreviewComputeOverlay running(FluvialPreviewState state, FluvialProgressSnapshot progress, ScreenRectangle over, ToIntFunction<String> width, Locale locale) {
		// The service has finished, but the editor still has to open the result and draw it.
		boolean finished = state == FluvialPreviewState.PUBLISHING || progress.stage() == FluvialPreparationStage.READY;
		if (state == FluvialPreviewState.COMPUTING && finished) state = FluvialPreviewState.PUBLISHING;
		var text = FluvialProgressText.of(progress, finished);
		int room = over.width() - 2 * MARGIN;

		List<String> title = LineBreaking.wrap(Component.translatable(RTFTranslationKeys.fluvialStatus(state)).getString() + text.island(), width, room, locale);
		List<String> details = new ArrayList<>();
		// The share stands beside the stage, or else with the time below it; without a time the last word of the stage stays with it.
		String stageAndShare = text.stage().isEmpty() ? text.share() : text.stage() + " " + text.share();
		if (state != FluvialPreviewState.COMPUTING) {
			String kept = text.stage().isEmpty() ? text.share() : text.stage() + NO_BREAK + text.share();
			for (String line : LineBreaking.wrap(kept, part -> width.applyAsInt(part.replace(NO_BREAK, " ")), room, locale)) details.add(line.replace(NO_BREAK, " "));
		} else if (width.applyAsInt(stageAndShare + BETWEEN + text.remaining()) <= room) {
			details.add(stageAndShare + BETWEEN + text.remaining());
		} else {
			details.addAll(LineBreaking.wrap(text.stage(), width, room, locale));
			details.addAll(LineBreaking.wrap(text.share() + BETWEEN + text.remaining(), width, room, locale));
		}
		List<String> warning = unsure(state, progress) ? LineBreaking.wrap(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_MEMORY_MAY_STOP).getString(), width, room, locale) : List.of();

		int height = height(title) + ABOVE_BAR + BAR_HEIGHT + BELOW_BAR + (details.size() + warning.size()) * LINE - LINE + GLYPH;
		int top = over.top() + (over.height() - height) / 2;
		var lines = new ArrayList<Line>();
		int barY = write(lines, title, TITLE, over, top, width) - LINE + GLYPH + ABOVE_BAR;
		int below = write(lines, details, TEXT, over, barY + BAR_HEIGHT + BELOW_BAR, width);
		write(lines, warning, WARNING, over, below, width);
		int barWidth = Math.min(BAR_WIDTH, room);
		var color = switch (state) {
			case PUBLISHING -> BarColor.GREEN;
			case CANCELLING -> BarColor.YELLOW;
			default -> BarColor.BLUE;
		};
		return new PreviewComputeOverlay(lines, new Bar(color, over.left() + (over.width() - barWidth) / 2, barY, barWidth, (int) (barWidth * progress.totalProgress())), false);
	}

	/** A computation that did not come to a result, or a result without a picture. */
	static PreviewComputeOverlay stopped(String title, String reason, ScreenRectangle over, ToIntFunction<String> width, Locale locale) {
		int room = over.width() - 2 * MARGIN;
		List<String> titles = LineBreaking.wrap(title, width, room, locale);
		int most = Math.max(1, (over.height() - 2 * MARGIN - height(titles) - BELOW_TITLE) / LINE);
		var reasons = FluvialText.wrap(width, reason, room, most, locale);
		int top = over.top() + (over.height() - height(titles) - BELOW_TITLE - height(reasons.lines())) / 2;
		var lines = new ArrayList<Line>();
		int below = write(lines, titles, TITLE, over, top, width) - LINE + GLYPH + BELOW_TITLE;
		write(lines, reasons.lines(), TEXT, over, below, width);
		return new PreviewComputeOverlay(lines, null, reasons.truncated());
	}

	private static int height(List<String> lines) {
		return lines.size() * LINE - LINE + GLYPH;
	}

	// Returns where a line after these ones would stand.
	private static int write(List<Line> lines, List<String> texts, int color, ScreenRectangle over, int y, ToIntFunction<String> width) {
		for (String text : texts) {
			lines.add(new Line(text, over.left() + (over.width() - width.applyAsInt(text)) / 2, y, color));
			y += LINE;
		}
		return y;
	}

	void draw(GuiGraphics graphics, Font font, ScreenRectangle over) {
		graphics.fill(over.left(), over.top(), over.right(), over.bottom(), CLOTH);
		for (Line line : this.lines) graphics.drawString(font, line.text(), line.x(), line.y(), line.color());
		if (this.bar == null) return;
		RenderSystem.enableBlend();
		drawBar(graphics, this.bar.color().ground, this.bar, this.bar.width());
		drawBar(graphics, NOTCHES, this.bar, this.bar.width());
		if (this.bar.filled() > 0) {
			drawBar(graphics, this.bar.color().progress, this.bar, this.bar.filled());
			drawBar(graphics, NOTCHES_PASSED, this.bar, this.bar.filled());
		}
		RenderSystem.disableBlend();
	}

	/** The same bar without notches, for a line of text. */
	static void drawPlain(GuiGraphics graphics, Bar bar) {
		RenderSystem.enableBlend();
		drawBar(graphics, bar.color().ground, bar, bar.width());
		if (bar.filled() > 0) drawBar(graphics, bar.color().progress, bar, bar.filled());
		RenderSystem.disableBlend();
	}

	private static void drawBar(GuiGraphics graphics, ResourceLocation picture, Bar bar, int filled) {
		int body = Math.min(filled, bar.width() - BAR_END);
		graphics.blitSprite(picture, BAR_WIDTH, BAR_HEIGHT, 0, 0, bar.x(), bar.y(), body, BAR_HEIGHT);
		if (filled > body) graphics.blitSprite(picture, BAR_WIDTH, BAR_HEIGHT, BAR_WIDTH - BAR_END, 0, bar.x() + body, bar.y(), filled - body, BAR_HEIGHT);
	}
}
