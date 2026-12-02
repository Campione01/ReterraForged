package raccoonman.reterraforged.client.gui.screen;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.LongConsumer;
import java.util.function.ToIntFunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.BalancedWrap;

/**
 * A refused REALISTIC world: its title, what happened in white, what to do in vanilla's lighter secondary grey, and the ways back.
 * Each paragraph is wrapped at the language's own line breaks into a column of at most 60% of the screen, balanced so that no
 * line is left with a single word. Escape takes the last choice, which is always the way back.
 */
public final class RealisticRefusalScreen extends Screen {
	private static final int LINE_SPACING = 1;
	private static final int TITLE_GAP = 12;
	private static final int PARAGRAPH_GAP = 8;
	private static final int BUTTON_GAP = 16;
	private static final int BUTTON_HEIGHT = 20;

	private final Component problem;
	private final Component remedy;
	private final List<Choice> choices;
	private List<String> problemLines = List.of();
	private List<String> remedyLines = List.of();
	private int top;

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
		this.remedyLines = paragraph(this.remedy.getString(), this.font::width, cap, locale);
		int lineHeight = this.font.lineHeight + LINE_SPACING;
		int height = this.font.lineHeight + TITLE_GAP + (this.problemLines.size() + this.remedyLines.size()) * lineHeight + PARAGRAPH_GAP
			+ BUTTON_GAP + BUTTON_HEIGHT;
		this.top = Math.max(8, (this.height - height) / 2);
		int buttons = this.top + height - BUTTON_HEIGHT;
		if (this.choices.size() == 1) {
			Choice only = this.choices.getFirst();
			this.addRenderableWidget(Button.builder(only.label(), (button) -> only.action().run()).bounds(this.width / 2 - 100, buttons, 200, BUTTON_HEIGHT).build());
		} else {
			int width = 150;
			int gap = 8;
			int left = this.width / 2 - (this.choices.size() * width + (this.choices.size() - 1) * gap) / 2;
			for (Choice choice : this.choices) {
				this.addRenderableWidget(Button.builder(choice.label(), (button) -> choice.action().run()).bounds(left, buttons, width, BUTTON_HEIGHT).build());
				left += width + gap;
			}
		}
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.render(graphics, mouseX, mouseY, partialTick);
		int y = this.top;
		graphics.drawCenteredString(this.font, this.title, this.width / 2, y, CommonColors.WHITE);
		y += this.font.lineHeight + TITLE_GAP;
		int lineHeight = this.font.lineHeight + LINE_SPACING;
		for (String line : this.problemLines) {
			graphics.drawCenteredString(this.font, line, this.width / 2, y, CommonColors.WHITE);
			y += lineHeight;
		}
		y += PARAGRAPH_GAP;
		for (String line : this.remedyLines) {
			graphics.drawCenteredString(this.font, line, this.width / 2, y, CommonColors.LIGHT_GRAY);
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
