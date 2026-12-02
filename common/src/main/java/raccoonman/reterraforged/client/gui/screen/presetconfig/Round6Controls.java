package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Choice;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Control;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Descriptor;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.FieldStatus;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Home;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.IntegerChoices;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.IntegerRange;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Key;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Page;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Pending;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Section;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;

/**
 * The controls F2 places from M6's settings catalog: the Round 6 shaping fields and the fields of the World creation and
 * Preparation sections, each on the page and in the section its descriptor names, labelled and explained by the descriptor's
 * keys. A field the calculation does not read yet is Pending: it keeps its value, is shown inactive and names the delta that
 * delivers it.
 */
final class Round6Controls {
	private Round6Controls() {
	}

	record Round6Control(Key key, AbstractWidget widget, FieldStatus status) {
		boolean pending() {
			return this.status instanceof Pending;
		}
	}

	/** The fields of one page section, with the status the preparation entry points resolve for these settings. */
	static List<Round6Control> page(Page page, Section section, FluvialErosionSettings settings, Runnable changed) {
		EffectiveFluvialSettings effective = EffectiveFluvialSettings.resolve(settings);
		return page(page, section, settings, changed, effective.effective().activeRound6Fields());
	}

	static List<Round6Control> page(Page page, Section section, FluvialErosionSettings settings, Runnable changed, Set<Key> activeFields) {
		List<Round6Control> controls = new ArrayList<>();
		for (Key key : Key.values()) {
			Descriptor descriptor = FluvialSettingCatalog.descriptor(key);
			if (!placedByF2(key) || descriptor.page() != page || descriptor.section() != section) {
				continue;
			}
			Control control = descriptor.control().orElseThrow();
			FieldStatus status = FluvialSettingCatalog.status(key, activeFields);
			Tooltip tooltip = Tooltips.create(help(descriptor.home(), control, status));
			AbstractWidget widget = switch (control.parameter()) {
				case IntegerChoices choices -> choiceCycle(key, control, choices, status, tooltip, settings, changed);
				case IntegerRange range when descriptor.home() == Home.PREPARE_REQUEST -> requestValue(control, range, status);
				case IntegerRange range -> new FactorSlider(key, control, range, status, settings, changed);
				case Choice<?> choice when key == Key.WORLD_POLICY -> policyCycle(control, choice, status, tooltip, settings, changed);
				default -> throw new IllegalStateException("No F2 control for " + key);
			};
			widget.setTooltip(tooltip);
			widget.active = !(status instanceof Pending);
			controls.add(new Round6Control(key, widget, status));
		}
		return controls;
	}

	// The existing REALISTIC controls keep their own builder; F2 adds the Round 6 fields and the sectioned ones.
	private static boolean placedByF2(Key key) {
		Descriptor descriptor = FluvialSettingCatalog.descriptor(key);
		return descriptor.editable()
			&& (FluvialSettingCatalog.ROUND6_FIELDS.contains(key) || descriptor.section() != Section.NONE);
	}

	/** The descriptor's attribution line, then for a Pending field what happens to its value for now; players never see the delta. */
	static Component help(Home home, Control control, FieldStatus status) {
		var help = Component.translatable(control.helpKey());
		if (status instanceof Pending) {
			String note = home == Home.PREPARE_REQUEST ? RTFTranslationKeys.GUI_FLUVIAL_PENDING_REQUEST_HELP : RTFTranslationKeys.GUI_FLUVIAL_PENDING_HELP;
			help.append(CommonComponents.NEW_LINE).append(Component.translatable(note));
		}
		return help;
	}

	/** A time budget in seconds, where zero is no limit. */
	static Component seconds(int seconds) {
		return seconds == 0 ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_TIME_BUDGET_UNLIMITED)
			: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_TIME_BUDGET_SECONDS, Integer.toString(seconds));
	}

	/** A control's name and value, marked as not active yet for a Pending field; its help says what happens meanwhile. */
	static Component message(Control control, Component value, FieldStatus status) {
		Component shown = CommonComponents.optionNameValue(Component.translatable(control.labelKey()), value);
		return status instanceof Pending
			? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PENDING, shown)
			: shown;
	}

	/** A multiplier stored in integer ticks, shown as its factor with step 0.01. */
	static String factor(int ticks) {
		return String.format(Locale.ROOT, "%.2f×", ticks / 100.0D);
	}

	static int get(Key key, FluvialErosionSettings settings) {
		return switch (key) {
			case LANDSCAPE_AGE -> settings.landscapeAge;
			case SEDIMENT -> settings.sedimentTicks;
			case MEANDER_ACTIVITY -> settings.meanderTicks;
			case HISTORY -> settings.historyTicks;
			case DENSITY -> settings.densityTicks;
			default -> throw new IllegalArgumentException("Not a Round 6 field: " + key);
		};
	}

	static void set(Key key, FluvialErosionSettings settings, int value) {
		switch (key) {
			case LANDSCAPE_AGE -> settings.landscapeAge = value;
			case SEDIMENT -> settings.sedimentTicks = value;
			case MEANDER_ACTIVITY -> settings.meanderTicks = value;
			case HISTORY -> settings.historyTicks = value;
			case DENSITY -> settings.densityTicks = value;
			default -> throw new IllegalArgumentException("Not a Round 6 field: " + key);
		}
	}

	// The editor's Prepare request gets its time budget field with the delta that activates this control; until then the
	// control shows the author default.
	private static AbstractWidget requestValue(Control control, IntegerRange range, FieldStatus status) {
		return Button.builder(message(control, seconds(range.defaultValue()), status), (button) -> {}).build();
	}

	// The catalog's choice tokens are the policies' serialized names; the cycle edits the preset's policy itself.
	private static CycleButton<FluvialWorldPolicy> policyCycle(Control control, Choice<?> choice, FieldStatus status, Tooltip tooltip,
		FluvialErosionSettings settings, Runnable changed) {
		var setting = FluvialSettingCatalog.WORLD_POLICY;
		return CycleButton.<FluvialWorldPolicy>builder((value) -> message(control,
				Component.translatable(choice.optionKeyPrefix() + value.getSerializedName()), status))
			.withValues(setting.values())
			.withInitialValue(setting.get(settings))
			.withTooltip((value) -> tooltip)
			.displayOnlyValue()
			.create(0, 0, 150, 20, Component.translatable(control.labelKey()), (button, value) -> {
				setting.set(settings, value);
				changed.run();
			});
	}

	// The cycle sets its tooltip again on every change, so it is given the tooltip for every value.
	private static CycleButton<Integer> choiceCycle(Key key, Control control, IntegerChoices choices, FieldStatus status, Tooltip tooltip,
		FluvialErosionSettings settings, Runnable changed) {
		return CycleButton.<Integer>builder((value) -> message(control, Component.literal(Integer.toString(value)), status))
			.withValues(choices.values())
			.withInitialValue(get(key, settings))
			.withTooltip((value) -> tooltip)
			.displayOnlyValue()
			.create(0, 0, 150, 20, Component.translatable(control.labelKey()), (button, value) -> {
				set(key, settings, value);
				changed.run();
			});
	}

	/** A slider over a range of integer ticks; it stores whole ticks and shows them as a factor. */
	static final class FactorSlider extends AbstractSliderButton {
		private final Key key;
		private final Control control;
		private final IntegerRange range;
		private final FieldStatus status;
		private final FluvialErosionSettings settings;
		private final Runnable changed;

		FactorSlider(Key key, Control control, IntegerRange range, FieldStatus status, FluvialErosionSettings settings, Runnable changed) {
			super(0, 0, 150, 20, CommonComponents.EMPTY, position(range, get(key, settings)));
			this.key = key;
			this.control = control;
			this.range = range;
			this.status = status;
			this.settings = settings;
			this.changed = changed;
			this.updateMessage();
		}

		private static double position(IntegerRange range, int ticks) {
			return (Mth.clamp(ticks, range.minimum(), range.maximum()) - range.minimum()) / (double) (range.maximum() - range.minimum());
		}

		int ticks() {
			return this.range.minimum() + (int) Math.round(this.value * (this.range.maximum() - this.range.minimum()));
		}

		@Override
		protected void updateMessage() {
			if (this.control != null) {
				this.setMessage(message(this.control, Component.literal(factor(this.ticks())), this.status));
			}
		}

		@Override
		protected void applyValue() {
			int ticks = this.ticks();
			if (ticks != get(this.key, this.settings)) {
				set(this.key, this.settings, ticks);
				this.changed.run();
			}
		}
	}
}
