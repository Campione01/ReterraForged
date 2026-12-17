package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.ToIntFunction;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.screen.LineBreaking;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.FooterAction;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateText;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialMessages;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.widget.ParagraphLabel;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor.SettingGroup;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;

/**
 * The REALISTIC page between the river and filter pages: the hydrology mode and, with REALISTIC on, the six settings of the
 * computation. Its footer action starts, recomputes or cancels the computation; while it runs, the editor cannot be left and the
 * settings cannot change.
 */
class RealisticHydrologySettingsPage extends PresetEditorPage {
	private static final Component START = Component.translatable(RTFTranslationKeys.GUI_BUTTON_START_FLUVIAL);
	private static final Component RECALCULATE = Component.translatable(RTFTranslationKeys.GUI_BUTTON_RECALCULATE_FLUVIAL);
	private static final Component CANCEL = Component.translatable(RTFTranslationKeys.GUI_BUTTON_CANCEL_FLUVIAL);
	private static final Component CANCELLING = Component.translatable(RTFTranslationKeys.GUI_BUTTON_CANCELLING_FLUVIAL);
	// What each label of the footer action does, shown as its tooltip.
	private static final Map<Component, Component> HELP = Map.of(
		START, help(RTFTranslationKeys.GUI_BUTTON_START_FLUVIAL),
		RECALCULATE, help(RTFTranslationKeys.GUI_BUTTON_RECALCULATE_FLUVIAL),
		CANCEL, help(RTFTranslationKeys.GUI_BUTTON_CANCEL_FLUVIAL),
		CANCELLING, help(RTFTranslationKeys.GUI_BUTTON_CANCELLING_FLUVIAL));

	private final List<AbstractWidget> inputControls = new ArrayList<>();
	// Fields that stay inactive whatever the calculation does: those it does not read yet, and the neighbour budget where this
	// preset's Start does not read it.
	private final Set<AbstractWidget> fixedControls = new HashSet<>();
	// The placed catalog fields, and the settings their statuses were last worked out from.
	private final List<Round6Controls.Round6Control> round6 = new ArrayList<>();
	private List<Object> round6Inputs = List.of();
	private AbstractWidget islandCount;
	private AbstractWidget clearCache;
	private boolean singleContinent;

	RealisticHydrologySettingsPage(PresetConfigScreen screen, PresetEntry preset) {
		super(screen, preset);
	}

	@Override
	public Component title() {
		return Component.translatable(RTFTranslationKeys.GUI_REALISTIC_SETTINGS_TITLE);
	}

	@Override
	public void init() {
		super.init();
		Preset preset = this.preset.getPreset();
		this.inputControls.clear();
		this.fixedControls.clear();
		this.round6.clear();
		this.round6Inputs = List.of();
		this.islandCount = null;
		this.clearCache = null;
		this.singleContinent = preset.world().continent.continentType == ContinentType.SINGLE;

		CycleButton<HydrologyMode> mode = PresetWidgets.createEnumCycle(List.of(HydrologyMode.values()), preset.rivers().hydrologyMode, RTFTranslationKeys.GUI_BUTTON_HYDROLOGY_MODE, (button, value) -> {
			preset.rivers().hydrologyMode = value;
			// The settings below appear or disappear with the mode.
			this.screen.refreshPage();
		});
		this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_REALISTIC));
		this.left.addWidget(mode);
		this.inputControls.add(mode);

		if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) {
			this.addParagraph(Component.translatable(RTFTranslationKeys.GUI_LABEL_REALISTIC_OFF));
			return;
		}
		if (!preset.fluvialErosion().fastMode) {
			this.left.addWidget(new FluvialEstimateLabel(this.screen.estimateSession()));
		}
		this.addSettings(preset);
	}

	/** The settings below the mode switch while REALISTIC is on. */
	protected void addSettings(Preset preset) {
		List<RealisticControls.Control> controls = RealisticControls.build(preset.fluvialErosion(), preset.world().continent.continentType, this::regenerate);
		// The descriptors list the evolution seed last although it belongs to the first group.
		for (SettingGroup group : SettingGroup.values()) {
			this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_FLUVIAL_GROUP_PREFIX + group.name().toLowerCase(Locale.ROOT)));
			for (RealisticControls.Control control : controls) {
				if (control.descriptor().group() != group) {
					continue;
				}
				this.left.addWidget(control.widget());
				this.inputControls.add(control.widget());
				if (control.descriptor().id().equals("maximumComputedIslands")) {
					this.islandCount = control.widget();
				}
			}
			if (group == SettingGroup.BASICS) {
				// Landscape Age is the one Round 6 shaping field of the main page; FAST closes the computation group.
				this.addRound6(FluvialSettingCatalog.Page.MAIN, FluvialSettingCatalog.Section.NONE, preset);
				this.addInput(PresetWidgets.createToggle(preset.fluvialErosion().fastMode, RTFTranslationKeys.GUI_BUTTON_FAST_HYDROLOGY, (button, value) -> {
					preset.fluvialErosion().fastMode = value;
					this.regenerate();
					this.restateEstimateRow();
				}));
			} else if (group == SettingGroup.SHAPE) {
				// Only the REALISTIC computation authors rills, so their switch sits with the valleys.
				this.addInput(PresetWidgets.createToggle(preset.rivers().rillsEnabled, RTFTranslationKeys.GUI_BUTTON_RILLS, (button, value) -> {
					preset.rivers().rillsEnabled = value;
					this.regenerate();
				}));
			}
		}
		// The world policy belongs to World creation, outside the shaping groups.
		this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_FLUVIAL_WORLD_CREATION));
		this.addRound6(FluvialSettingCatalog.Page.MAIN, FluvialSettingCatalog.Section.WORLD_CREATION, preset);
		this.addPreviewCacheRows();
	}

	// The estimate row exists only in the full mode; the rebuilt list returns to where the player was reading.
	private void restateEstimateRow() {
		double scroll = this.left.getScrollAmount();
		this.screen.refreshPage();
		this.left.setScrollAmount(scroll);
	}

	/**
	 * The F2 fields the catalog places in this page section; a Pending one, one FAST skips, or a budget this preset does not use
	 * stays inactive.
	 */
	protected final void addRound6(FluvialSettingCatalog.Page page, FluvialSettingCatalog.Section section, Preset preset) {
		for (Round6Controls.Round6Control control : Round6Controls.page(page, section, preset.fluvialErosion(), this::regenerate, this.request(preset))) {
			this.addInput(control.widget());
			this.round6.add(control);
			if (!control.usable()) {
				this.fixedControls.add(control.widget());
			}
		}
	}

	private Round6Controls.RequestOptions request(Preset preset) {
		return new Round6Controls.RequestOptions(this.screen.fluvialPreparationOptions().timeBudgetSeconds(), budgetUsed(preset),
			(seconds) -> this.screen.setFluvialPreparationOptions(new FluvialPreparationOptions(seconds)));
	}

	// FAST, the world policy and the island count change on this page; the catalog fields follow them without a rebuild, which
	// would move the list back to its top.
	private void restateRound6() {
		if (this.round6.isEmpty()) return;
		Preset preset = this.preset.getPreset();
		FluvialErosionSettings settings = preset.fluvialErosion();
		List<Object> inputs = java.util.Arrays.asList(settings.fastMode, settings.worldPolicy, RealisticPreparation.islands(preset));
		if (inputs.equals(this.round6Inputs)) return;
		this.round6Inputs = inputs;
		var request = this.request(preset);
		var active = EffectiveFluvialSettings.resolve(settings).effective().activeRound6Fields();
		for (Round6Controls.Round6Control control : this.round6) {
			Round6Controls.restate(control, Round6Controls.status(control.key(), settings, active, request));
			if (control.usable()) {
				this.fixedControls.remove(control.widget());
			} else {
				this.fixedControls.add(control.widget());
			}
		}
	}

	/** Whether Start reads the neighbour budget: only a fixed set of more than one island stops for time; exploration computes the rest in the world. */
	static boolean budgetUsed(Preset preset) {
		return preset.fluvialErosion().worldPolicy == FluvialWorldPolicy.PRECOMPUTED_SET_ONLY && RealisticPreparation.islands(preset) > 1;
	}

	private void addInput(AbstractWidget widget) {
		this.left.addWidget(widget);
		this.inputControls.add(widget);
	}

	// Clear Preview Cache, then the line of what the last Clear freed.
	private void addPreviewCacheRows() {
		PreviewCacheClearing clearing = this.screen.previewCacheClearing();
		Button clear = Button.builder(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEAR), (button) -> {
			button.active = false;
			clearing.start(this::showPreviewCacheLine);
		}).tooltip(Tooltips.create(Tooltips.translationKey(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEAR))).build();
		clear.active = clearing.available(this.calculating());
		this.clearCache = clear;
		this.left.addWidget(clear);
		Component status = clearing.status();
		if (status != null) {
			this.addParagraph(status);
		}
	}

	// The rebuilt page starts at its top; Clear and its line are its last rows, so the list shows its end again.
	private void showPreviewCacheLine() {
		this.screen.refreshPage();
		this.left.setScrollAmount(this.left.getMaxScroll());
	}

	// A running calculation holds pins on what it is writing; a shown result's pinned files survive Clear and are reported.
	private boolean calculating() {
		return this.fluvialCoordinator().state().busy();
	}

	private void addParagraph(Component text) {
		Minecraft minecraft = Minecraft.getInstance();
		Locale locale = RealisticRefusalScreen.locale(minecraft.getLanguageManager().getSelected());
		// A row's widget is at most 450 wide; see WidgetList.Entry.
		int width = Math.min(450, this.left.getRowWidth());
		for (List<Component> row : paragraphRows(text.getString(), minecraft.font::width, width, locale)) {
			this.left.addWidget(new ParagraphLabel(row));
		}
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

	@Override
	public boolean navigationLocked() {
		boolean busy = this.fluvialCoordinator().state().busy();
		this.setSeedInputLocked(busy);
		this.restateRound6();
		for (AbstractWidget control : this.inputControls) {
			control.active = !busy && !this.fixedControls.contains(control) && (control != this.islandCount || !this.singleContinent);
		}
		if (this.clearCache != null) {
			this.clearCache.active = this.screen.previewCacheClearing().available(this.calculating());
		}
		return busy;
	}

	@Override
	protected boolean showsFluvialMask() {
		return true;
	}

	@Override
	public Optional<FooterAction> footerAction() {
		if (!this.realisticPreset()) {
			return Optional.empty();
		}
		return Optional.of(new FooterAction(this::footerMessage, (button) -> {
			var before = this.fluvialCoordinator().state();
			if (this.fluvialCoordinator().state().cancellable()) {
				this.fluvialCoordinator().cancel();
			} else if (this.fluvialCoordinator().canStart()) {
				this.startFluvial();
			}
			RTFCommon.LOGGER.debug("REALISTIC footer pressed: {} -> {}", before, this.fluvialCoordinator().state());
		}, () -> this.fluvialCoordinator().state().cancellable()
			|| this.fluvialCoordinator().canStart() && this.screen.estimateSession().allowsStart(), this::currentFooterHelp));
	}

	private Component currentFooterHelp() {
		if (!this.fluvialCoordinator().state().busy()) {
			var state = this.screen.estimateSession().state();
			if (state == FluvialEstimateSession.State.TOO_LARGE) return FluvialMessages.fullModeTooLarge();
			if (state == FluvialEstimateSession.State.ESTIMATING) return FluvialEstimateText.pending();
		}
		return footerHelp(this.footerMessage());
	}

	/** The help the footer action's tooltip shows while it carries this label. */
	static Component footerHelp(Component label) {
		return HELP.get(label);
	}

	private static Component help(String button) {
		return Component.translatable(Tooltips.translationKey(button));
	}

	@Override
	public List<Component> footerActionLabels() {
		return this.realisticPreset() ? List.of(START, RECALCULATE, CANCEL, CANCELLING) : List.of();
	}

	private Component footerMessage() {
		FluvialPreviewState state = this.fluvialCoordinator().state();
		return switch (state) {
			case COMPUTING -> CANCEL;
			case CANCELLING -> CANCELLING;
			case READY, PUBLISHING -> RECALCULATE;
			default -> this.fluvialCoordinator().hasResult() ? RECALCULATE : START;
		};
	}

	@Override
	public Optional<Page> previous() {
		return this.previous(PresetEditorRoute.REALISTIC);
	}

	@Override
	public Optional<Page> next() {
		return this.next(PresetEditorRoute.REALISTIC);
	}
}
