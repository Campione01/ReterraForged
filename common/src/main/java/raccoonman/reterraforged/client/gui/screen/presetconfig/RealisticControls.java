package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor.NumericKind;

/**
 * The controls of the REALISTIC settings, one per descriptor, in the descriptors' order: the quality as an enum cycle, the evolution
 * seed as a random button (its range is every int), the others as sliders over the descriptor's range. Names and tooltips use the
 * descriptor's translation key.
 */
final class RealisticControls {
	private RealisticControls() {
	}

	record Control(FluvialSettingDescriptor descriptor, AbstractWidget widget) {
	}

	static List<Control> build(FluvialErosionSettings settings, ContinentType continentType, Runnable changed) {
		List<Control> controls = new ArrayList<>();
		for (FluvialSettingDescriptor descriptor : FluvialSettingDescriptor.SETTINGS) {
			AbstractWidget widget;
			if (descriptor.kind() == NumericKind.CHOICE) {
				widget = PresetWidgets.createEnumCycle(List.of(FluvialQuality.values()), FluvialQuality.values()[(int) descriptor.get(settings)], descriptor.translationKey(), (button, value) -> {
					descriptor.set(settings, value.ordinal());
					changed.run();
				});
			} else if (descriptor.id().equals("evolutionSeed")) {
				widget = PresetWidgets.createRandomButton(descriptor.translationKey(), (int) descriptor.get(settings), (value) -> {
					descriptor.set(settings, value);
					changed.run();
				});
			} else if (descriptor.kind() == NumericKind.INTEGER) {
				Slider slider = PresetWidgets.createIntSlider((int) Math.round(descriptor.get(settings)), (int) descriptor.minimum(), (int) descriptor.maximum(), descriptor.translationKey(), (moved, value) -> {
					set(descriptor, settings, moved);
					changed.run();
					return value;
				});
				if (descriptor.id().equals("maximumComputedIslands") && continentType == ContinentType.SINGLE) {
					// A single continent has one island; the service computes exactly one whatever the value. The slider shows that
					// one and says why it is fixed. Only a drag applies a slider value, so the stored count stays for a later switch
					// to several continents.
					slider.setValue(slider.getSliderValue(1));
					slider.setMessage(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_SINGLE_CONTINENT, slider.getMessage()));
					slider.active = false;
				}
				widget = slider;
			} else {
				widget = PresetWidgets.createFloatSlider((float) descriptor.get(settings), (float) descriptor.minimum(), (float) descriptor.maximum(), descriptor.translationKey(), (slider, value) -> {
					set(descriptor, settings, slider);
					changed.run();
					return value;
				});
			}
			controls.add(new Control(descriptor, widget));
		}
		return controls;
	}

	// The slider position is mapped onto the descriptor's double range: the slider's own float bounds round 2/3 to 0.6666667.
	private static void set(FluvialSettingDescriptor descriptor, FluvialErosionSettings settings, Slider slider) {
		double position = Math.clamp(slider.getValue(), 0.0D, 1.0D);
		double value = position >= 1.0D ? descriptor.maximum() : descriptor.minimum() + position * (descriptor.maximum() - descriptor.minimum());
		if (descriptor.kind() == NumericKind.INTEGER) {
			// The INT slider shows the truncated value; descriptor.set alone would round it.
			value = Math.floor(value);
		}
		descriptor.set(settings, Math.clamp(value, descriptor.minimum(), descriptor.maximum()));
	}
}
