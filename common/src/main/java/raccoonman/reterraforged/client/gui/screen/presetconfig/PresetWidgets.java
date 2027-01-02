package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.google.common.collect.ImmutableList;

import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Toasts;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.widget.Label;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.Slider.Format;
import raccoonman.reterraforged.client.gui.widget.ValueButton;

@Deprecated
final class PresetWidgets {
	static final Set<String> NEEDS_NO_HELP = Set.of(
		RTFTranslationKeys.GUI_GLACIERS_ENABLED, RTFTranslationKeys.GUI_GLACIERS_REACH, RTFTranslationKeys.GUI_GLACIERS_THICKNESS, RTFTranslationKeys.GUI_GLACIERS_CREVASSES,
		RTFTranslationKeys.GUI_GLACIERS_TUNNELS, RTFTranslationKeys.GUI_GLACIERS_MELTWATER,
		RTFTranslationKeys.GUI_STRATOVOLCANO_ENABLED, RTFTranslationKeys.GUI_STRATOVOLCANO_CHANCE, RTFTranslationKeys.GUI_STRATOVOLCANO_OCEANIC_CHANCE,
		RTFTranslationKeys.GUI_STRATOVOLCANO_RADIAL_EROSION, RTFTranslationKeys.GUI_STRATOVOLCANO_PARASITIC_CONES, RTFTranslationKeys.GUI_STRATOVOLCANO_FOOTPRINT_SCALE,
		RTFTranslationKeys.GUI_STRATOVOLCANO_HEIGHT_SCALE,
		RTFTranslationKeys.GUI_RIVERS_WATERFALLS, RTFTranslationKeys.GUI_RIVERS_TALL_FALLS, RTFTranslationKeys.GUI_RIVERS_FLOW_PUSHES_SWIMMERS,
		RTFTranslationKeys.GUI_RIVERS_QUIET_FLOW_PARTICLES);

	public static EditBox createEditBox(Font font, Consumer<String> responder, Component prompt) {
		EditBox box = new EditBox(font, -1, -1, -1, -1, CommonComponents.EMPTY);
		box.setResponder(responder);
		box.setHint(prompt);
		return box;
	}
	
	public static Label createLabel(String text) {
		return createLabel(Component.translatable(text));
	}
	
	public static Label createLabel(Component text) {
		return new Label(-1, -1, -1, -1, text);
	}

	private static Slider createSlider(float initial, float min, float max, String text, Slider.Format format, Slider.Callback callback) {
		Slider slider = new Slider(-1, -1, -1, -1, initial, min, max, Component.translatable(text), format, callback);
		slider.setTooltip(help(text));
		return slider;
	}

	/** Null for a setting whose name says all there is to say. */
	@Nullable
	private static Tooltip help(String text) {
		return NEEDS_NO_HELP.contains(text) ? null : Tooltips.create(Tooltips.translationKey(text));
	}

	public static Slider createFloatSlider(float initial, float min, float max, String text, Slider.Callback callback) {
		return createSlider(initial, min, max, text, Format.FLOAT, callback);
	}

	static Slider createHundredthsSlider(float initial, float min, float max, String text, Slider.Callback callback) {
		return createSlider(initial, min, max, text, Format.HUNDREDTHS, callback);
	}
	
	public static Slider createIntSlider(int initial, int min, int max, String text, Slider.Callback callback) {
		return createSlider(initial, min, max, text, Format.INT, callback);
	}

	public static Slider createPercentSlider(int initial, int min, int max, String text, Slider.Callback callback) {
		return createSlider(initial, min, max, text, Format.PERCENT, callback);
	}
	
	public static <T extends Enum<T>> CycleButton<T> createCycle(T[] values, T initial, String text, CycleButton.OnValueChange<T> callback) {
		return createEnumCycle(ImmutableList.copyOf(values), initial, Optional.of(text), callback);
	}

	public static <T extends Enum<T>> CycleButton<T> createEnumCycle(Collection<T> values, T initial, String text, CycleButton.OnValueChange<T> callback) {
		return createEnumCycle(values, initial, Optional.of(text), callback);
	}

	public static <T extends Enum<T>> CycleButton<T> createEnumCycle(Collection<T> values, T initial, Optional<String> text, CycleButton.OnValueChange<T> callback) {
		return createEnumCycle(CycleButton.ValueListSupplier.create(values), initial, text, callback);
	}

	/** @param values what the button goes through, asked at every click */
	public static <T extends Enum<T>> CycleButton<T> createEnumCycle(Supplier<List<T>> values, T initial, String text, CycleButton.OnValueChange<T> callback) {
		return createEnumCycle(new CycleButton.ValueListSupplier<T>() {
			@Override
			public List<T> getSelectedList() {
				return values.get();
			}

			@Override
			public List<T> getDefaultList() {
				return values.get();
			}
		}, initial, Optional.of(text), callback);
	}

	private static <T extends Enum<T>> CycleButton<T> createEnumCycle(CycleButton.ValueListSupplier<T> values, T initial, Optional<String> text, CycleButton.OnValueChange<T> callback) {
		CycleButton.Builder<T> builder = CycleButton.<T>builder((value) -> Component.translatable(RTFTranslationKeys.enumValue(value))).withValues(values).withInitialValue(initial);
		if (text.isEmpty()) {
			builder = builder.displayOnlyValue();
		}
		return builder.withTooltip(tooltip(text)).create(-1, -1, -1, -1, text.map(Component::translatable).orElse(null), callback);
	}

	public static <T> CycleButton<T> createCycle(Collection<T> values, T initial, String text, CycleButton.OnValueChange<T> callback, Function<T, String> name) {
		return createCycle(values, initial, Optional.of(text), callback, name);
	}
	
	public static <T> CycleButton<T> createCycle(Collection<T> values, T initial, Optional<String> text, CycleButton.OnValueChange<T> callback, Function<T, String> name) {
		CycleButton.Builder<T> builder = CycleButton.<T>builder((e) -> {
			return Component.literal(name.apply(e));
		}).withValues(values).withInitialValue(initial);
		if(text.isEmpty()) {
			builder = builder.displayOnlyValue();
		}
		return builder.withTooltip(tooltip(text)).create(-1, -1, -1, -1, text.map(Component::translatable).orElse(null), callback);
	}
	
	/** A choice whose values bring their own names. */
	static <T> CycleButton<T> createNamedCycle(Collection<T> values, T initial, String text, Function<T, Component> name, CycleButton.OnValueChange<T> callback) {
		return CycleButton.builder(name).withValues(values).withInitialValue(initial).withTooltip(tooltip(Optional.of(text))).create(-1, -1, -1, -1, Component.translatable(text), callback);
	}

	// The game's own On and Off, in every language, as vanilla options show them.
	public static CycleButton<Boolean> createToggle(boolean initial, String text, CycleButton.OnValueChange<Boolean> callback) {
		return CycleButton.booleanBuilder(CommonComponents.OPTION_ON, CommonComponents.OPTION_OFF).withInitialValue(initial).withTooltip(tooltip(Optional.of(text))).create(-1, -1, -1, -1, Component.translatable(text), callback);
	}
	
	// A cycle button replaces its tooltip with the supplier's on every click, so a tooltip set after create would vanish.
	private static <T> OptionInstance.TooltipSupplier<T> tooltip(Optional<String> text) {
		Tooltip tooltip = text.map(PresetWidgets::help).orElse(null);
		return (value) -> tooltip;
	}

	public static Button createThrowingButton(String text, Toasts.ThrowingRunnable run) {
		return Button.builder(Component.translatable(text), (b) -> {
			Toasts.tryOrToast(Tooltips.failTranslationKey(text), run);
		}).build();
	}
	
	public static <T> ValueButton<T> createValueButton(String text, Button.OnPress onPress, T initial) {
		ValueButton<T> button = new ValueButton<>(-1, -1, -1, -1, Component.translatable(text), onPress, initial);
		button.setTooltip(Tooltips.create(Tooltips.translationKey(text)));
		return button;
	}
	
	@SuppressWarnings("unchecked")
	public static ValueButton<Integer> createRandomButton(String text, int initial, Consumer<Integer> onPress) {
		return createValueButton(text, (button) -> {
			if(button instanceof ValueButton valueButton) {
				valueButton.setValue(ThreadLocalRandom.current().nextInt());
				onPress.accept((Integer) valueButton.getValue());
			}
		}, initial);
	}
}
