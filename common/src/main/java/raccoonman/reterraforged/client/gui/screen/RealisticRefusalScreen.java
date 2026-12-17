package raccoonman.reterraforged.client.gui.screen;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.LongConsumer;
import java.util.function.ToIntFunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialPanel;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.screen.presetconfig.BalancedWrap;

/**
 * A refused REALISTIC world on a card ({@link RealisticCard}): the refusal band with its title, what happened, and what to do in a
 * well below it, both left-aligned, then the ways back under the card. Each paragraph is wrapped at the language's own line breaks
 * into a column of at most 60% of the screen, balanced so that no line is left with a single word. Escape takes the last choice,
 * which is always the way back.
 */
public final class RealisticRefusalScreen extends Screen {
	private static final int LINE_SPACING = 1;
	private static final int PARAGRAPH_GAP = 8;

	private final Component problem;
	private final Component remedy;
	private final List<Choice> choices;
	private List<String> problemLines = List.of();
	private List<String> remedyLines = List.of();
	private RealisticCard.Box card = new RealisticCard.Box(0, 0, 0, 0, 0);

	public record Choice(Component label, Runnable action) {
	}

	public RealisticRefusalScreen(FluvialWorldPreflight.Refusal refusal, List<Choice> choices) {
		super(refusal.title());
		if (choices.isEmpty()) {
			throw new IllegalArgumentException("A refusal needs a way back");
		}
		this.problem = refusal.problem();
		this.remedy = refusal.remedy();
		this.choices = List.copyOf(choices);
	}

	/**
	 * The buttons of a refusal: Back to where the player came from, and before it the datapack's seed when only the seed differs
	 * and a seed field can take it ({@code useSeed} is null where there is none).
	 */
	public static List<Choice> choices(FluvialWorldPreflight.Refusal refusal, Runnable back, @Nullable LongConsumer useSeed) {
		List<Choice> choices = new ArrayList<>();
		if (useSeed != null && refusal.suggestedSeed().isPresent()) {
			long seed = refusal.suggestedSeed().getAsLong();
			choices.add(new Choice(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_USE_SEED, Long.toString(seed)), () -> useSeed.accept(seed)));
		}
		choices.add(new Choice(CommonComponents.GUI_BACK, back));
		return choices;
	}

	/** The widest a paragraph may run: 60% of the scaled width, and never closer than 25 to either edge. */
	public static int columnCap(int screenWidth) {
		return Math.max(1, Math.min((int) (screenWidth * 0.6F), screenWidth - 50));
	}

	/**
	 * A paragraph at the narrowest width that keeps it on as few lines as the cap allows, but never narrower than its widest
	 * unbreakable run, which a narrower width would cut.
	 */
	public static List<String> paragraph(String text, ToIntFunction<String> width, int cap, Locale locale) {
		int widest = 0;
		for (String segment : LineBreaking.segments(text, locale)) {
			widest = Math.max(widest, width.applyAsInt(segment.strip()));
		}
		int floor = Math.min(cap, widest);
		int balanced = BalancedWrap.width(cap, (candidate) -> candidate < floor ? Integer.MAX_VALUE : LineBreaking.wrap(text, width, candidate, locale).size());
		return LineBreaking.wrap(text, width, balanced, locale);
	}

	public static Locale locale(String languageCode) {
		return Locale.forLanguageTag(languageCode.replace('_', '-'));
	}

	@Override
	protected void init() {
		Locale locale = locale(this.minecraft.getLanguageManager().getSelected());
		int cap = columnCap(this.width);
		this.problemLines = paragraph(this.problem.getString(), this.font::width, cap, locale);
		this.remedyLines = paragraph(this.remedy.getString(), this.font::width, cap - 2 * RealisticCard.WELL_INSET, locale);
		int widest = 0;
		for (String line : this.problemLines) widest = Math.max(widest, this.font.width(line));
		for (String line : this.remedyLines) widest = Math.max(widest, this.font.width(line) + 2 * RealisticCard.WELL_INSET);
		int column = RealisticCard.column(widest, this.font.width(this.title), cap);
		this.card = RealisticCard.place(this.width, this.height, column, bodyHeight(this.problemLines.size(), this.remedyLines.size(), this.font.lineHeight));
		int buttons = this.card.buttonsY();
		int buttonHeight = RealisticCard.BUTTON_HEIGHT;
		if (this.choices.size() == 1) {
			Choice only = this.choices.getFirst();
			this.addRenderableWidget(Button.builder(only.label(), (button) -> only.action().run()).bounds(this.width / 2 - 100, buttons, 200, buttonHeight).build());
		} else {
			int width = 150;
			int gap = 8;
			int left = this.width / 2 - (this.choices.size() * width + (this.choices.size() - 1) * gap) / 2;
			for (Choice choice : this.choices) {
				this.addRenderableWidget(Button.builder(choice.label(), (button) -> choice.action().run()).bounds(left, buttons, width, buttonHeight).build());
				left += width + gap;
			}
		}
	}

	/** The lines on the card: the problem, a gap, then the remedy in its well. */
	static int bodyHeight(int problemLines, int remedyLines, int fontLineHeight) {
		int lineHeight = fontLineHeight + LINE_SPACING;
		return problemLines * lineHeight + PARAGRAPH_GAP + remedyLines * lineHeight + 2 * RealisticCard.WELL_INSET - LINE_SPACING;
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.render(graphics, mouseX, mouseY, partialTick);
		this.draw(FluvialCanvas.of(graphics, this.font), Util.getMillis());
	}

	void draw(FluvialCanvas canvas, long nowMillis) {
		RealisticCard.draw(canvas, this.card, StatusTone.REFUSED, this.title.getString(), nowMillis);
		int x = this.card.bodyLeft();
		int y = this.card.bodyTop();
		int lineHeight = this.font.lineHeight + LINE_SPACING;
		for (String line : this.problemLines) {
			canvas.text(line, x, y, FluvialUiPalette.TEXT_PRIMARY);
			y += lineHeight;
		}
		y += PARAGRAPH_GAP;
		int wellHeight = this.remedyLines.size() * lineHeight + 2 * RealisticCard.WELL_INSET - LINE_SPACING;
		FluvialPanel.drawWell(canvas, x, y, this.card.width() - 2 * RealisticCard.PAD, wellHeight);
		y += RealisticCard.WELL_INSET;
		for (String line : this.remedyLines) {
			canvas.text(line, x + RealisticCard.WELL_INSET, y, FluvialUiPalette.TEXT_SECONDARY);
			y += lineHeight;
		}
	}

	@Override
	public Component getNarrationMessage() {
		return CommonComponents.joinForNarration(this.title, this.problem, this.remedy);
	}

	@Override
	public void onClose() {
		this.choices.getLast().action().run();
	}
}
