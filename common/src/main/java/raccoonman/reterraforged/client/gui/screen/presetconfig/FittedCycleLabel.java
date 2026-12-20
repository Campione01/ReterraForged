package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.Function;
import java.util.function.ToIntFunction;

import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;

/**
 * A cycle button's label on a narrow button: its name and value while both fit, else the value alone, else the value cut with an
 * ellipsis. A shortened label puts the full one above the button's help in its tooltip. The game's own label would scroll instead.
 */
final class FittedCycleLabel {
	/** The game's buttons keep this much clear on each side of their label. */
	static final int MARGIN = 2;

	private FittedCycleLabel() {
	}

	record Fit(String shown, boolean shortened) {
	}

	static Fit fit(String full, String value, int buttonWidth, ToIntFunction<String> width) {
		int room = buttonWidth - 2 * MARGIN;
		if (width.applyAsInt(full) <= room) return new Fit(full, false);
		if (width.applyAsInt(value) <= room) return new Fit(value, true);
		return new Fit(FluvialText.fit(width, value, room), true);
	}

	/**
	 * Labels the button for its value and width. A cycle button sets its label and tooltip again on every click, before its callback,
	 * so the callback calls this after each change too.
	 */
	static <T> void apply(CycleButton<T> button, Component name, Function<T, Component> valueName, Component help, ToIntFunction<String> width) {
		Component value = valueName.apply(button.getValue());
		Component full = CommonComponents.optionNameValue(name, value);
		Fit fit = fit(full.getString(), value.getString(), button.getWidth(), width);
		button.setMessage(fit.shortened() ? Component.literal(fit.shown()) : full);
		button.setTooltip(Tooltips.create(fit.shortened() ? Component.empty().append(full).append("\n").append(help) : help));
	}
}
