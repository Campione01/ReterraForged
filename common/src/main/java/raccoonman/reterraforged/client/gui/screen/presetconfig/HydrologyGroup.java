package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToIntFunction;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.screen.LineBreaking;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.widget.ParagraphLabel;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.RiverSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor.SettingGroup;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;

/** The settings of the computed rivers, valleys and lakes, which are there only while the preset uses them. */
final class HydrologyGroup extends SettingsGroup {
	/** The part of the editor that computes. */
	interface Computation {
		FluvialEstimateSession estimateSession();

		FluvialPreparationOptions fluvialPreparationOptions();

		void setFluvialPreparationOptions(FluvialPreparationOptions options);

		PreviewCacheClearing previewCacheClearing();
	}

	private static final String ISLANDS = "maximumComputedIslands";

	private final Preset preset;
	private final Computation computation;
	/** The controls of the descriptors, by their id. */
	private final Map<String, AbstractWidget> controls = new HashMap<>();
	private final CycleButton<Boolean> precomputedIslands;
	private final CycleButton<NewIslands> newIslands;
	private final CycleButton<Boolean> rills;
	private final CycleButton<Boolean> waterfalls;
	private final CycleButton<Boolean> tallFalls;
	private final CycleButton<Boolean> flowPushesSwimmers;
	private final CycleButton<Boolean> quietFlowParticles;
	private final GlacierGroup glaciers;
	private final FluvialEstimateLabel estimate;
	private boolean estimateSpeaks;
	private final List<Round6Controls.Round6Control> age;
	private final List<Round6Controls.Round6Control> evolution;
	private final List<Round6Controls.Round6Control> preparation;
	private final Button clearCache;
	private final FoldButton advanced;
	// What the statuses of the catalog's fields were last worked out from.
	private List<Object> statusInputs = List.of();
	// What the control of the number of islands was made for: a single continent fixes it.
	private ContinentType continentType;

	HydrologyGroup(SettingsHost editor, Computation computation) {
		super(editor);
		this.preset = editor.preset();
		this.computation = computation;
		this.advanced = new FoldButton(editor, RTFTranslationKeys.GUI_SECTION_FLUVIAL_ADVANCED);
		FluvialErosionSettings settings = this.preset.fluvialErosion();
		Runnable changed = () -> editor.changed(Change.MAP);
		this.continentType = this.preset.world().continent.continentType;
		RealisticControls.build(settings, this.continentType, changed).forEach(control -> this.controls.put(control.descriptor().id(), control.widget()));
		this.precomputedIslands = PresetWidgets.createNamedCycle(List.of(false, true), settings.fastMode, RTFTranslationKeys.GUI_BUTTON_PRECOMPUTED_ISLANDS,
			quick -> Component.translatable(quick ? RTFTranslationKeys.GUI_FLUVIAL_MODE_QUICK : RTFTranslationKeys.GUI_FLUVIAL_MODE_FULL), (button, quick) -> {
				settings.fastMode = quick;
				changed.run();
			});
		this.newIslands = PresetWidgets.createNamedCycle(List.of(NewIslands.values()), NewIslands.of(settings), RTFTranslationKeys.GUI_BUTTON_NEW_ISLANDS, NewIslands::label,
			(button, value) -> editor.changed(value.choose(settings) ? Change.MAP : Change.WORLD));
		this.rills = this.toggle(this.preset.rivers().rillsEnabled, RTFTranslationKeys.GUI_BUTTON_RILLS, Change.MAP, value -> this.preset.rivers().rillsEnabled = value);
		RiverSettings rivers = this.preset.rivers();
		this.waterfalls = this.toggle(rivers.waterfalls.enabled, RTFTranslationKeys.GUI_RIVERS_WATERFALLS, Change.COMPUTATION, value -> {
			rivers.waterfalls.enabled = value;
			this.useTallFalls();
		});
		this.tallFalls = this.toggle(rivers.waterfalls.tallFalls, RTFTranslationKeys.GUI_RIVERS_TALL_FALLS, Change.COMPUTATION, value -> rivers.waterfalls.tallFalls = value);
		this.useTallFalls();
		// The running world reads these two, no computation does.
		this.flowPushesSwimmers = this.toggle(rivers.flowPushesSwimmers, RTFTranslationKeys.GUI_RIVERS_FLOW_PUSHES_SWIMMERS, Change.WORLD, value -> rivers.flowPushesSwimmers = value);
		this.quietFlowParticles = this.toggle(rivers.quietFlowParticles, RTFTranslationKeys.GUI_RIVERS_QUIET_FLOW_PARTICLES, Change.WORLD, value -> rivers.quietFlowParticles = value);
		this.glaciers = new GlacierGroup(editor);
		// Quick Hydrology has no time to show, but the row still says when memory is short.
		this.estimate = new FluvialEstimateLabel(computation.estimateSession());
		var request = this.request();
		this.age = Round6Controls.page(FluvialSettingCatalog.Page.MAIN, FluvialSettingCatalog.Section.NONE, settings, changed, request);
		this.evolution = Round6Controls.page(FluvialSettingCatalog.Page.ADVANCED, FluvialSettingCatalog.Section.NONE, settings, changed, request);
		this.preparation = Round6Controls.page(FluvialSettingCatalog.Page.ADVANCED, FluvialSettingCatalog.Section.PREPARATION, settings, changed, request);
		this.clearCache = Button.builder(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEAR), button -> {
			button.active = false;
			computation.previewCacheClearing().start(editor::showRows);
		}).tooltip(Tooltips.create(Tooltips.translationKey(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEAR))).build();
	}

	private void useTallFalls() {
		this.tallFalls.active = this.preset.rivers().waterfalls.enabled;
	}

	@Override
	void show(Rows rows) {
		if (this.preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) return;
		this.estimateSpeaks = this.estimate.speaks();
		if (this.estimateSpeaks) rows.add(this.estimate);
		rows.heading(name(SettingGroup.BASICS)).add(this.controls.get("quality"), this.precomputedIslands, this.newIslands).add(widgets(this.age)).add(this.controls.get("evolutionSeed"));
		rows.heading(name(SettingGroup.SHAPE)).add(this.controls.get("erosionStrength"), this.controls.get("valleyWidth"), this.rills);
		rows.heading(name(SettingGroup.LAKES)).add(this.controls.get("lakeAmount"));
		rows.heading(RTFTranslationKeys.GUI_SECTION_WATERFALLS_AND_FLOW).add(this.waterfalls, this.tallFalls, this.flowPushesSwimmers, this.quietFlowParticles);
		this.glaciers.show(rows);
		if (!rows.unfolded(this.advanced)) return;
		rows.heading(RTFTranslationKeys.GUI_LABEL_FLUVIAL_EVOLUTION).add(widgets(this.evolution));
		rows.heading(RTFTranslationKeys.GUI_LABEL_FLUVIAL_PREPARATION).add(this.controls.get(ISLANDS)).add(widgets(this.preparation)).add(this.clearCache);
		Component freed = this.computation.previewCacheClearing().status();
		if (freed != null) rows.add(paragraph(freed, this.editor.layout().settingsRowWidth()));
	}

	@Override
	void update() {
		if (this.preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) return;
		if (this.estimate.speaks() != this.estimateSpeaks) this.editor.showRows();
		this.clearCache.active = this.computation.previewCacheClearing().available(false);
		FluvialErosionSettings settings = this.preset.fluvialErosion();
		ContinentType type = this.preset.world().continent.continentType;
		if (type != this.continentType) {
			this.continentType = type;
			RealisticControls.build(settings, type, () -> this.editor.changed(Change.MAP)).stream().filter(control -> control.descriptor().id().equals(ISLANDS))
				.forEach(control -> this.controls.put(ISLANDS, control.widget()));
			this.editor.showRows();
		}
		List<Object> inputs = Arrays.asList(settings.fastMode, settings.worldPolicy, RealisticPreparation.islands(this.preset));
		if (inputs.equals(this.statusInputs)) return;
		this.statusInputs = inputs;
		var request = this.request();
		var active = EffectiveFluvialSettings.resolve(settings).effective().activeRound6Fields();
		for (var fields : List.of(this.age, this.evolution, this.preparation)) {
			fields.forEach(control -> Round6Controls.restate(control, Round6Controls.status(control.key(), settings, active, request)));
		}
	}

	private Round6Controls.RequestOptions request() {
		return new Round6Controls.RequestOptions(this.computation.fluvialPreparationOptions().timeBudgetSeconds(), budgetUsed(this.preset),
			seconds -> this.computation.setFluvialPreparationOptions(new FluvialPreparationOptions(seconds)));
	}

	/** Whether Start reads the neighbour budget: only a fixed set of more than one island stops for time; exploration computes the rest in the world. */
	static boolean budgetUsed(Preset preset) {
		return preset.fluvialErosion().worldPolicy == FluvialWorldPolicy.PRECOMPUTED_SET_ONLY && RealisticPreparation.islands(preset) > 1;
	}

	private static String name(SettingGroup group) {
		return RTFTranslationKeys.GUI_LABEL_FLUVIAL_GROUP_PREFIX + group.name().toLowerCase(Locale.ROOT);
	}

	private static AbstractWidget[] widgets(List<Round6Controls.Round6Control> controls) {
		return controls.stream().map(Round6Controls.Round6Control::widget).toArray(AbstractWidget[]::new);
	}

	private static AbstractWidget[] paragraph(Component text, int width) {
		Minecraft minecraft = Minecraft.getInstance();
		Locale locale = RealisticRefusalScreen.locale(minecraft.getLanguageManager().getSelected());
		return paragraphRows(text.getString(), minecraft.font::width, width, locale).stream().map(ParagraphLabel::new).toArray(AbstractWidget[]::new);
	}

	/** A paragraph wrapped at the language's line breaks, in rows of up to {@link ParagraphLabel#LINES_PER_ROW} lines. */
	static List<List<Component>> paragraphRows(String text, ToIntFunction<String> width, int maxWidth, Locale locale) {
		List<String> lines = LineBreaking.wrap(text, width, Math.max(40, maxWidth), locale);
		List<List<Component>> rows = new ArrayList<>();
		for (int start = 0; start < lines.size(); start += ParagraphLabel.LINES_PER_ROW) {
			List<Component> row = new ArrayList<>();
			for (String line : lines.subList(start, Math.min(lines.size(), start + ParagraphLabel.LINES_PER_ROW))) {
				row.add(Component.literal(line));
			}
			rows.add(row);
		}
		return rows;
	}
}
