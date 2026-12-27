package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.OptionalLong;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;
import java.util.function.ToIntFunction;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;

/**
 * The editor's field for the world seed, a whole number of 64 bits with its sign. Text that is no such number yet is red, reports nothing
 * and gives way to the seed in force when the field is left.
 */
final class WorldSeedField extends EditBox {
	private static final int MAX_LENGTH = Long.toString(Long.MIN_VALUE).length();
	private static final int TEXT = 0xE0E0E0;
	private static final int TEXT_UNFINISHED = 0xFF3F30;

	private static final String HELP = Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_SEED);

	private final LongConsumer changed;
	private long seed;
	private String aboveHelp = "";

	/** @param changed told of every other seed the player enters or rolls, never of {@link #show} */
	WorldSeedField(Font font, long seed, LongConsumer changed) {
		super(font, -1, -1, -1, -1, Component.translatable(RTFTranslationKeys.GUI_BUTTON_SEED));
		this.changed = changed;
		// One more than a seed has: a longer paste is cut to a text that is too long, not to another seed.
		this.setMaxLength(MAX_LENGTH + 1);
		this.setFilter(text -> text.matches("-?[0-9]*"));
		this.setHint(Component.translatable(RTFTranslationKeys.GUI_BUTTON_SEED).withStyle(ChatFormatting.DARK_GRAY));
		this.setTooltip(Tooltips.create(HELP));
		this.setResponder(this::edited);
		this.show(seed);
	}

	static OptionalLong parse(String text) {
		if (text.length() > MAX_LENGTH || !text.matches("-?[0-9]+")) return OptionalLong.empty();
		try {
			return OptionalLong.of(Long.parseLong(text));
		} catch (NumberFormatException beyond64Bits) {
			return OptionalLong.empty();
		}
	}

	void show(long seed) {
		this.seed = seed;
		this.setValue(Long.toString(seed));
		this.moveCursorToStart(false);
	}

	void roll() {
		this.setValue(Long.toString(ThreadLocalRandom.current().nextLong()));
		this.moveCursorToStart(false);
	}

	/** Before every frame: while the field is too narrow for the seed, the whole of it stands above the help. */
	void update(ToIntFunction<String> width) {
		String whole = Long.toString(this.seed);
		String above = width.applyAsInt(whole) <= this.getInnerWidth() ? "" : whole;
		if (above.equals(this.aboveHelp)) return;
		this.aboveHelp = above;
		Component help = Component.translatable(HELP);
		this.setTooltip(Tooltips.create(above.isEmpty() ? help : Component.literal(above).append("\n").append(help)));
	}

	void setLocked(boolean locked) {
		this.active = !locked;
		this.setEditable(!locked);
	}

	@Override
	public void setFocused(boolean focused) {
		super.setFocused(focused);
		if (!focused) this.show(this.seed);
	}

	private void edited(String text) {
		OptionalLong entered = parse(text);
		this.setTextColor(entered.isPresent() ? TEXT : TEXT_UNFINISHED);
		if (entered.isEmpty() || entered.getAsLong() == this.seed) return;
		this.seed = entered.getAsLong();
		this.changed.accept(this.seed);
	}
}
