package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateText;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateWrap;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialMessages;
import raccoonman.reterraforged.client.gui.widget.Label;
import raccoonman.reterraforged.client.gui.widget.ParagraphLabel;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;

/**
 * The estimate row of the REALISTIC page: one settings-list row that follows the editor's estimate, up to two lines wide, and says
 * nothing while there is nothing to say. Quick Hydrology has no time to show, only a memory shortage.
 */
final class FluvialEstimateLabel extends Label {
	private static final Duration DETAILS_DELAY = Duration.ofMillis(1500L);

	private final FluvialEstimateSession session;
	private final Tooltip help = Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_TOOLTIP));
	private final Tooltip sizeHelp = Tooltips.create(FluvialMessages.fullModeTooLarge());
	@Nullable
	private FluvialPreparationRefusedException lastAdvice;
	private List<Component> adviceLines = List.of();
	@Nullable
	private Tooltip adviceHelp;
	// The help under the whole text of a row that had to be cut, for the text last cut.
	private String cutText = "";
	@Nullable
	private Tooltip cutHelp;

	FluvialEstimateLabel(FluvialEstimateSession session) {
		super(-1, -1, -1, -1, CommonComponents.EMPTY);
		this.session = session;
		this.setTooltipDelay(DETAILS_DELAY);
	}

	/** Whether the row has something to say now; without it there need be no row. */
	boolean speaks() {
		return this.session.memoryAdvice() != null || !FluvialEstimateText.candidates(this.session.state(), this.session.forecast()).isEmpty();
	}

	/** The lines the row shows, the whole text they come from, and whether they had to be cut to fit. */
	record Fitted(List<String> lines, String whole, boolean cut) {
		static final Fitted NONE = new Fitted(List.of(), "", false);
	}

	/** The row's lines: the first candidate that fits in two lines, else the shortest one, cut with an ellipsis at its second line. */
	static Fitted fit(List<Component> candidates, ToIntFunction<String> width, int maxWidth, Locale locale) {
		int max = Math.max(40, maxWidth);
		List<String> lines = List.of();
		String whole = "";
		for (Component candidate : candidates) {
			whole = candidate.getString();
			lines = FluvialEstimateWrap.wrap(candidate, width, max, locale);
			if (lines.size() <= ParagraphLabel.LINES_PER_ROW) {
				return clip(lines, whole, width, max, false);
			}
		}
		if (lines.isEmpty()) {
			return Fitted.NONE;
		}
		List<String> kept = new ArrayList<>(lines.subList(0, ParagraphLabel.LINES_PER_ROW - 1));
		kept.add(lines.get(ParagraphLabel.LINES_PER_ROW - 1) + FluvialText.ELLIPSIS);
		return clip(kept, whole, width, max, true);
	}

	// No line runs past the row, not even a time value wider than the row on its own.
	private static Fitted clip(List<String> lines, String whole, ToIntFunction<String> width, int max, boolean cut) {
		List<String> fitted = lines.stream().map(line -> FluvialText.fit(width, line, max)).toList();
		return new Fitted(fitted, whole, cut || !fitted.equals(lines));
	}

	private Tooltip cutHelp(String whole) {
		if (this.cutHelp == null || !whole.equals(this.cutText)) {
			this.cutText = whole;
			this.cutHelp = Tooltips.create(Component.literal(whole + "\n").append(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_TOOLTIP)));
		}
		return this.cutHelp;
	}

	@Override
	public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
		var state = this.session.state();
		var forecast = this.session.forecast();
		var advice = this.session.memoryAdvice();
		if (this.lastAdvice != advice) {
			this.lastAdvice = advice;
			this.adviceLines = advice == null ? List.of() : FluvialMessages.estimateRow(advice);
			this.adviceHelp = advice == null ? null : Tooltips.create(this.adviceLines.getFirst());
		}
		List<Component> candidates = advice == null ? FluvialEstimateText.candidates(state, forecast) : this.adviceLines;
		Minecraft minecraft = Minecraft.getInstance();
		Locale locale = RealisticRefusalScreen.locale(minecraft.getLanguageManager().getSelected());
		Fitted fitted = candidates.isEmpty() ? Fitted.NONE : fit(candidates, minecraft.font::width, this.width, locale);
		List<String> lines = fitted.lines();
		this.setMessage(lines.isEmpty() ? CommonComponents.EMPTY : Component.literal(fitted.cut() ? fitted.whole() : String.join(" ", lines)));
		boolean refused = state == FluvialEstimateSession.State.TOO_LARGE;
		this.setTooltip(advice != null ? this.adviceHelp : refused ? this.sizeHelp : lines.isEmpty() ? null : fitted.cut() ? this.cutHelp(fitted.whole()) : this.help);
		int color = refused ? FluvialUiPalette.StatusTone.REFUSED.accent
			: state == FluvialEstimateSession.State.READY ? 0xFFFFFFFF : FluvialUiPalette.TEXT_MUTED;
		for (int i = 0; i < lines.size(); i++) {
			graphics.drawString(minecraft.font, lines.get(i), this.getX(), ParagraphLabel.lineTop(this.getY(), i), color);
		}
	}
}
