package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import raccoonman.reterraforged.client.gui.TestFonts;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyPreviewCache;

/** The settings of one tab over a preset of their own, without the screen, with everything that folds unfolded through its button. */
final class EditorTabStandIn implements SettingsHost, HydrologyGroup.Computation {
	/** The states between them that show every row and let every control be used. */
	static final List<Consumer<Preset>> STATES = List.of(
		preset -> { },
		preset -> preset.world().continent.continentType = ContinentType.MULTI,
		preset -> {
			preset.biomes().enabled = false;
			preset.world().continent.continentType = ContinentType.MULTI_IMPROVED;
			preset.world().properties.shoreProfile = ShoreProfileMode.LEGACY_DEPTH;
			preset.island().enableArchipelago = true;
			preset.island().generationMode = IslandGenerationMode.ENHANCED;
			preset.miscellaneous().snowLayers.enabled = true;
			preset.miscellaneous().erosionDecorator = true;
			preset.fakeWaterBiomes().enableFakeWaterBiomes = true;
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			preset.fluvialErosion().fastMode = false;
			preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
			preset.fluvialErosion().maximumComputedIslands = 3;
			preset.rivers().waterfalls.enabled = true;
			preset.glaciers().enabled = true;
			preset.terrain().stratovolcano.enabled = true;
		},
		preset -> {
			preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
			preset.fluvialErosion().exploreInFull = false;
		});

	final Preset preset;
	final List<Change> changes = new ArrayList<>();
	/** What the editor keeps beside the preset. */
	int timeBudgetSeconds;
	private final EditorLayout layout;
	private final Folds folds = new Folds();
	private final List<SettingsGroup> groups = new ArrayList<>();
	private final SettingsGroup.Rows shown = new SettingsGroup.Rows();
	private final FluvialEstimateSession estimate = new FluvialEstimateSession(() -> 0L, 0L, failure -> { });
	private final PreviewCacheClearing clearing = new PreviewCacheClearing(() -> new HydrologyPreviewCache.ClearResult(0L, 0, 0L, List.of()), Runnable::run, Runnable::run);

	EditorTabStandIn(EditorTab tab, Consumer<Preset> state, EditorLayout layout) {
		this(tab, in(state), layout);
	}

	private static Preset in(Consumer<Preset> state) {
		Preset preset = TestContexts.withRules(TestContexts.preset(), WorldRules.CURRENT).copy();
		state.accept(preset);
		return preset;
	}

	EditorTabStandIn(EditorTab tab, Preset preset, EditorLayout layout) {
		this.preset = preset;
		this.layout = layout;
		this.groups.addAll(SettingsPanel.settings(tab, this, this, new HydrologyModeGroup(this, () -> { }),
			biomes -> biomes.readMods(SixBiomeMods.all(), TestFonts.fixedWidth())));
		this.groups.forEach(SettingsGroup::update);
		for (var row : this.rows()) {
			if (row.getWidget() instanceof FoldButton fold) fold.onPress();
		}
	}

	/** Opens the landform or the mod of this name; none for an empty one. */
	EditorTabStandIn open(String name) {
		if (name.isEmpty()) return this;
		((AbstractButton) this.rows().stream().filter(row -> row instanceof ModEntryRow mod && mod.getWidget().getMessage().getString().equals(name)
			|| row instanceof LandformRow landform && landform.name().equals(name))
			.findFirst().orElseThrow(() -> new AssertionError("no row " + name)).getWidget()).onPress();
		return this;
	}

	List<WidgetList.Entry<AbstractWidget>> rows() {
		return this.shown.of(this.groups);
	}

	List<AbstractWidget> controls(int row) {
		return this.rows().get(row).children().stream().map(AbstractWidget.class::cast).toList();
	}

	@Override
	public Folds folds() {
		return this.folds;
	}

	@Override
	public EditorLayout layout() {
		return this.layout;
	}

	@Override
	public Preset preset() {
		return this.preset;
	}

	@Override
	public void changed(Change what) {
		this.changes.add(what);
	}

	@Override
	public void showRows() {
	}

	@Override
	public FluvialEstimateSession estimateSession() {
		return this.estimate;
	}

	@Override
	public FluvialPreparationOptions fluvialPreparationOptions() {
		return new FluvialPreparationOptions(this.timeBudgetSeconds);
	}

	@Override
	public void setFluvialPreparationOptions(FluvialPreparationOptions options) {
		this.timeBudgetSeconds = options.timeBudgetSeconds();
	}

	@Override
	public PreviewCacheClearing previewCacheClearing() {
		return this.clearing;
	}
}
