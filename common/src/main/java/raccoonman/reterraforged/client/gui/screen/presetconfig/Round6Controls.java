package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntConsumer;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Mth;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Active;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Choice;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Control;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Descriptor;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.FieldStatus;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Home;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Inactive;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.IntegerChoices;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.IntegerRange;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Key;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Page;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Pending;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Section;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;

/**
 * The controls F2 places from M6's settings catalog: the Round 6 shaping fields and the fields of the World creation and
 * Preparation sections, each on the page and in the section its descriptor names, labelled and explained by the descriptor's
 * keys. A field the calculation does not read yet is Pending: it keeps its value, is shown inactive and names the delta that
 * delivers it. A field the profile the preset runs with skips (FAST) or a budget Start does not read is Inactive: shown greyed with
 * the reason in its help, and it follows the settings while the page is open. The Preparation section edits the editor's
 * request, not the preset.
 */
final class Round6Controls {
	private Round6Controls() {
	}

	/** A placed field; one that is not usable stays inactive whatever the calculation does. */
	record Round6Control(Key key, AbstractWidget widget, Shown shown) {
		FieldStatus status() {
			return this.shown.status;
		}

		boolean usable() {
			return this.shown.status instanceof Active;
		}

		boolean pending() {
			return this.shown.status instanceof Pending;
		}
	}

	/** The status a control shows and its help; the label and every tooltip the widget sets again read them from here. */
	static final class Shown {
		private FieldStatus status;
		private Tooltip tooltip;

		private Shown(FieldStatus status, Tooltip tooltip) {
			this.status = status;
			this.tooltip = tooltip;
		}

		FieldStatus status() {
			return this.status;
		}

		Tooltip tooltip() {
			return this.tooltip;
		}
	}

	/**
	 * The editor's request-only values: the neighbour budget the session holds, whether this preset's Start reads it (a fixed set of
	 * more than one island) and where a new value goes.
	 */
	record RequestOptions(int timeBudgetSeconds, boolean budgetUsed, IntConsumer setTimeBudget) {
		/** Outside an editor session: no limit, and nothing reads it. */
		static final RequestOptions NONE = new RequestOptions(FluvialPreparationOptions.DEFAULT_TIME_BUDGET_SECONDS, false, (seconds) -> {});
	}

	/** The neighbour budgets offered, in seconds; zero is no limit. */
	static final List<Integer> TIME_BUDGET_CHOICES = List.of(0, 30, 60, 120, 300, 600);

	/** The fields of one page section, with the status the preparation entry points resolve for these settings. */
	static List<Round6Control> page(Page page, Section section, FluvialErosionSettings settings, Runnable changed) {
		return page(page, section, settings, changed, RequestOptions.NONE);
	}

	static List<Round6Control> page(Page page, Section section, FluvialErosionSettings settings, Runnable changed, RequestOptions request) {
		EffectiveFluvialSettings effective = EffectiveFluvialSettings.resolve(settings);
		return page(page, section, settings, changed, effective.effective().activeRound6Fields(), request);
	}

	static List<Round6Control> page(Page page, Section section, FluvialErosionSettings settings, Runnable changed, Set<Key> activeFields) {
		return page(page, section, settings, changed, activeFields, RequestOptions.NONE);
	}

	static List<Round6Control> page(Page page, Section section, FluvialErosionSettings settings, Runnable changed, Set<Key> activeFields,
		RequestOptions request) {
		List<Round6Control> controls = new ArrayList<>();
		for (Key key : Key.values()) {
			Descriptor descriptor = FluvialSettingCatalog.descriptor(key);
			if (!placedByF2(key) || descriptor.page() != page || descriptor.section() != section) {
				continue;
			}
			Control control = descriptor.control().orElseThrow();
			FieldStatus status = status(key, settings, activeFields, request);
			Shown shown = new Shown(status, Tooltips.create(help(descriptor.home(), control, status)));
			AbstractWidget widget = switch (control.parameter()) {
				case IntegerChoices choices -> choiceCycle(key, control, choices, shown, settings, changed);
				case IntegerRange range when descriptor.home() == Home.PREPARE_REQUEST -> budgetCycle(control, range, shown, request);
				case IntegerRange range -> new FactorSlider(key, control, range, shown, settings, changed);
				case Choice<?> choice when key == Key.WORLD_POLICY -> policyCycle(control, choice, shown, settings, changed);
				default -> throw new IllegalStateException("No F2 control for " + key);
			};
			widget.setTooltip(shown.tooltip);
			widget.active = status instanceof Active;
			controls.add(new Round6Control(key, widget, shown));
		}
		return controls;
	}

	/** The status of a field under these settings: the profile they compute with and whether Start reads the neighbour budget. */
	static FieldStatus status(Key key, FluvialErosionSettings settings, Set<Key> activeFields, RequestOptions request) {
		ComputationProfile profile = settings.fastMode ? ComputationProfile.FAST : ComputationProfile.STANDARD;
		return FluvialSettingCatalog.status(key, activeFields, profile, request.budgetUsed());
	}

	/**
	 * Shows the status the settings now give a placed control: its help, its label and whether it can be used. FAST, the world
	 * policy and the island count change while the page is open, and the page calls this then instead of building it again.
	 */
	static void restate(Round6Control control, FieldStatus status) {
		Shown shown = control.shown();
		if (status.equals(shown.status)) return;
		Descriptor descriptor = FluvialSettingCatalog.descriptor(control.key());
		shown.status = status;
		shown.tooltip = Tooltips.create(help(descriptor.home(), descriptor.control().orElseThrow(), status));
		AbstractWidget widget = control.widget();
		if (widget instanceof CycleButton<?> cycle) {
			refresh(cycle);
		} else if (widget instanceof FactorSlider slider) {
			slider.refresh();
		}
		widget.setTooltip(shown.tooltip);
		widget.active = status instanceof Active;
	}

	// Setting the shown value again redraws the label from the current status; it reports no change.
	private static <T> void refresh(CycleButton<T> cycle) {
		cycle.setValue(cycle.getValue());
	}

	// The existing REALISTIC controls keep their own builder; F2 adds the Round 6 fields and the sectioned ones.
	private static boolean placedByF2(Key key) {
		Descriptor descriptor = FluvialSettingCatalog.descriptor(key);
		return descriptor.editable()
			&& (FluvialSettingCatalog.ROUND6_FIELDS.contains(key) || descriptor.section() != Section.NONE);
	}

	/**
	 * The descriptor's attribution line, then for a Pending field what happens to its value for now (players never see the delta),
	 * or for an Inactive one why it does not apply now.
	 */
	static MutableComponent help(Home home, Control control, FieldStatus status) {
		MutableComponent help = Component.translatable(control.helpKey());
		String note = switch (status) {
			case Pending pending -> home == Home.PREPARE_REQUEST ? RTFTranslationKeys.GUI_FLUVIAL_PENDING_REQUEST_HELP : RTFTranslationKeys.GUI_FLUVIAL_PENDING_HELP;
			case Inactive inactive -> switch (inactive.reason()) {
				case BYPASSED_IN_FAST -> RTFTranslationKeys.GUI_FLUVIAL_INACTIVE_FAST;
				case NO_EAGER_NEIGHBORS -> RTFTranslationKeys.GUI_FLUVIAL_TIME_BUDGET_UNUSED;
			};
			case Active active -> null;
		};
		if (note != null) {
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

	/** The offered budgets within the range, with the session's own value when it is not one of them. */
	static List<Integer> budgetChoices(IntegerRange range, int current) {
		TreeSet<Integer> values = new TreeSet<>();
		for (int seconds : TIME_BUDGET_CHOICES) {
			if (seconds >= range.minimum() && seconds <= range.maximum()) {
				values.add(seconds);
			}
		}
		values.add(Mth.clamp(current, range.minimum(), range.maximum()));
		return List.copyOf(values);
	}

	// The budget belongs to the editor's request: each step hands the value to the session, which updates the draft identity.
	private static CycleButton<Integer> budgetCycle(Control control, IntegerRange range, Shown shown, RequestOptions request) {
		return CycleButton.<Integer>builder((value) -> message(control, seconds(value), shown.status))
			.withValues(budgetChoices(range, request.timeBudgetSeconds()))
			.withInitialValue(Mth.clamp(request.timeBudgetSeconds(), range.minimum(), range.maximum()))
			.withTooltip((value) -> shown.tooltip)
			.displayOnlyValue()
			.create(0, 0, 150, 20, Component.translatable(control.labelKey()), (button, value) -> request.setTimeBudget().accept(value));
	}

	// The catalog's choice tokens are the policies' serialized names; the cycle edits the preset's policy itself.
	private static CycleButton<FluvialWorldPolicy> policyCycle(Control control, Choice<?> choice, Shown shown,
		FluvialErosionSettings settings, Runnable changed) {
		var setting = FluvialSettingCatalog.WORLD_POLICY;
		return CycleButton.<FluvialWorldPolicy>builder((value) -> message(control,
				Component.translatable(choice.optionKeyPrefix() + value.getSerializedName()), shown.status))
			.withValues(setting.values())
			.withInitialValue(setting.get(settings))
			.withTooltip((value) -> shown.tooltip)
			.displayOnlyValue()
			.create(0, 0, 150, 20, Component.translatable(control.labelKey()), (button, value) -> {
				setting.set(settings, value);
				changed.run();
			});
	}

	// The cycle sets its tooltip again on every change, so it is given the tooltip for every value.
	private static CycleButton<Integer> choiceCycle(Key key, Control control, IntegerChoices choices, Shown shown,
		FluvialErosionSettings settings, Runnable changed) {
		return CycleButton.<Integer>builder((value) -> message(control, Component.literal(Integer.toString(value)), shown.status))
			.withValues(choices.values())
			.withInitialValue(get(key, settings))
			.withTooltip((value) -> shown.tooltip)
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
		private final Shown shown;
		private final FluvialErosionSettings settings;
		private final Runnable changed;

		FactorSlider(Key key, Control control, IntegerRange range, Shown shown, FluvialErosionSettings settings, Runnable changed) {
			super(0, 0, 150, 20, CommonComponents.EMPTY, position(range, get(key, settings)));
			this.key = key;
			this.control = control;
			this.range = range;
			this.shown = shown;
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
				this.setMessage(message(this.control, Component.literal(factor(this.ticks())), this.shown.status));
			}
		}

		void refresh() {
			this.updateMessage();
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
