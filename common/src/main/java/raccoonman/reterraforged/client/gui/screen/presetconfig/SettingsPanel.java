package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;

/** The left side of the editor: the list of the open tab. The groups of a preset are made once and keep what is open and typed in them. */
final class SettingsPanel implements SettingsHost {
	private static final int ROWS_THAT_SHOW_A_FOLD = 4;

	private final PresetConfigScreen screen;
	private final EditorHydrology hydrology;
	private final Map<EditorTab, Double> scrolled = new EnumMap<>(EditorTab.class);
	private final Map<EditorTab, List<SettingsGroup>> groups = new EnumMap<>(EditorTab.class);
	private SettingsGroup.Rows rows = new SettingsGroup.Rows();
	@Nullable
	private HydrologyModeGroup hydrologyMode;
	private EditorTab open = EditorTab.PRESETS;
	/** Null before the screen has been laid out. */
	@Nullable
	private WidgetList<AbstractWidget> list;
	/** By how many the rows became more when they were last shown. */
	private int rowsAdded;
	private EditorLayout layout;
	private final Folds folds = new Folds();
	// The controls the lock holds, with the state it found them in.
	private final Map<AbstractWidget, Boolean> wereActive = new IdentityHashMap<>();
	// While the groups of a tab are made, which can already call back.
	private boolean making;
	private boolean closed;

	SettingsPanel(PresetConfigScreen screen, EditorHydrology hydrology) {
		this.screen = screen;
		this.hydrology = hydrology;
	}

	EditorTab open() {
		return this.open;
	}

	/** Lays the list out for this screen, with the rows of the open tab. */
	WidgetList<AbstractWidget> init(Minecraft minecraft, EditorLayout layout) {
		this.rememberScroll();
		this.unlock();
		Held held = layout.equals(this.layout) ? this.held() : null;
		this.layout = layout;
		this.list = new WidgetList<>(minecraft, layout.settingsWidth(), layout.settingsHeight(), layout.settingsY(), layout.rowPitch());
		this.list.setX(layout.settingsX());
		this.list.setRows(layout.settingsRowWidth(), layout.settingsX() + layout.settingsWidth() - layout.settingsBarX());
		this.showOpenTab();
		this.hold(held);
		return this.list;
	}

	/** A row the player has the mouse on. {@code label}: of its control, as another preset has other controls with the same labels. */
	private record Held(WidgetList.Entry<AbstractWidget> row, String label, int top) {
		private boolean is(WidgetList.Entry<AbstractWidget> other) {
			return other == this.row || other.getClass() == this.row.getClass() && other.getWidget().getMessage().getString().equals(this.label);
		}
	}

	@Nullable
	private Held held() {
		if (this.list == null) return null;
		var row = this.list.rowInUse();
		return row == null || !this.list.children().contains(row) ? null : new Held(row, row.getWidget().getMessage().getString(), this.list.topInUse());
	}

	// Rows that come or go above it would put another control under the mouse, for the next click.
	private void hold(@Nullable Held held) {
		if (held == null) return;
		var rows = this.list.children();
		var row = rows.contains(held.row()) ? held.row() : rows.stream().filter(held::is).findFirst().orElse(null);
		if (row != null) this.list.setScrollAmount(this.list.getScrollAmount() + this.list.topOf(row) - held.top());
	}

	/** Something outside the list has the focus. */
	void focusMoved(@Nullable GuiEventListener focused) {
		if (this.list != null && focused != this.list) this.list.letFocusGo();
	}

	/** The list ends at {@code bottom} on the screen, or where the layout has its end if that is higher. */
	void endAt(int bottom) {
		int height = Math.min(this.layout.settingsHeight(), bottom - this.layout.settingsY());
		if (this.list.getHeight() == height) return;
		this.list.setHeight(height);
		this.list.clampScrollAmount();
	}

	void show(EditorTab tab) {
		this.rememberScroll();
		this.open = tab;
		if (this.list == null) return;
		this.list.setFocused(null);
		this.showOpenTab();
	}

	private void rememberScroll() {
		if (this.list != null) this.scrolled.put(this.open, this.list.getScrollAmount());
	}

	private void showOpenTab() {
		this.showRows();
		this.list.setScrollAmount(this.scrolled.getOrDefault(this.open, 0.0D));
	}

	/** Another preset is edited: every group is made anew. */
	void presetChanged() {
		this.groups.clear();
		this.hydrologyMode = null;
		this.rows = new SettingsGroup.Rows();
		this.unlock();
		EditorTab open = this.open;
		this.scrolled.keySet().removeIf(tab -> tab != open);
	}

	/** The list of the presets shows another state than theirs: the preset being edited has another name or place in it. */
	void presetsChanged() {
		this.groups.remove(EditorTab.PRESETS);
		if (this.open == EditorTab.PRESETS && this.list != null) this.showRows();
	}

	private List<SettingsGroup> groups(EditorTab tab) {
		List<SettingsGroup> known = this.groups.get(tab);
		if (known != null) return known;
		this.making = true;
		try {
			List<SettingsGroup> made = this.make(tab);
			this.groups.put(tab, made);
			return made;
		} finally {
			this.making = false;
		}
	}

	private List<SettingsGroup> make(EditorTab tab) {
		List<SettingsGroup> settings = settings(tab, this, this.hydrology, this.hydrologyMode(), this::loadMods);
		if (tab != EditorTab.PRESETS) return settings;
		var presets = new PresetListPage(this, this.screen);
		List<SettingsGroup> all = new ArrayList<>(List.of(presets, presets.actions()));
		all.addAll(settings);
		return all;
	}

	/**
	 * The groups with the settings of a tab, from top to bottom. The list of the presets and what can be done with them belong to no preset
	 * and are not among them.
	 *
	 * @param hydrologyMode the button that stands on two tabs
	 * @param loadMods given the group of the biomes, which waits for {@link BiomeGroup#readMods}
	 */
	static List<SettingsGroup> settings(EditorTab tab, SettingsHost editor, HydrologyGroup.Computation computation, HydrologyModeGroup hydrologyMode,
		Consumer<BiomeGroup> loadMods) {
		return switch (tab) {
			case PRESETS -> List.of(hydrologyMode);
			case WORLD -> List.of(new WorldGroup(editor), new IslandGroup(editor));
			case TERRAIN -> List.of(new TerrainGroup(editor), new FilterGroup(editor));
			case SURFACE -> List.of(new SurfaceGroup(editor));
			case BIOMES -> {
				var biomes = new BiomeGroup(editor);
				loadMods.accept(biomes);
				yield List.of(biomes, new ClimateGroup(editor), new FakeWaterGroup(editor));
			}
			case RIVERS -> List.of(hydrologyMode, new HydrologyGroup(editor, computation), new RiverGroup(editor));
			case CAVES -> List.of(new UndergroundGroup(editor));
		};
	}

	// One button for both tabs that have it, so that they never disagree.
	private HydrologyModeGroup hydrologyMode() {
		if (this.hydrologyMode == null) this.hydrologyMode = new HydrologyModeGroup(this, this.screen::refresh);
		return this.hydrologyMode;
	}

	// The mods come at once or while the editor is open; until then, or for ever, there are the switch and the size.
	private void loadMods(BiomeGroup biomes) {
		Preset asked = this.preset();
		this.screen.biomeOverview().load(this.screen.getSettings().worldgenLoadContext(), overview -> {
			if (!this.closed && this.preset() == asked) biomes.readMods(overview, this.screen.font);
		});
	}

	/** What the map of the biome mods is drawn from; null outside the tab of the biomes. */
	@Nullable
	BiomeModMap.Source biomeMods() {
		if (this.open != EditorTab.BIOMES) return null;
		return this.groups(EditorTab.BIOMES).stream().map(SettingsGroup::biomeMods).filter(Objects::nonNull).findFirst().orElse(null);
	}

	void biomeModsShown(boolean shown) {
		List<SettingsGroup> biomes = this.groups.get(EditorTab.BIOMES);
		if (biomes != null) biomes.forEach(group -> group.biomeModsShown(shown));
	}

	void spawnSelected() {
		this.groups.values().forEach(groups -> groups.forEach(SettingsGroup::spawnSelected));
		this.screen.presetEdited();
	}

	/** Before every frame. {@code locked}: nothing of the list can be changed or left now. */
	void update(boolean locked) {
		if (locked) {
			for (var row : this.list.children()) {
				for (var child : row.children()) {
					if (!(child instanceof AbstractWidget control)) continue;
					this.wereActive.putIfAbsent(control, control.active);
					control.active = false;
				}
			}
			return;
		}
		this.unlock();
		this.groups(this.open).forEach(SettingsGroup::update);
	}

	private void unlock() {
		this.wereActive.forEach((control, active) -> control.active = active);
		this.wereActive.clear();
	}

	void close() {
		this.closed = true;
	}

	@Override
	public Preset preset() {
		return this.screen.editedPreset();
	}

	@Override
	public void changed(Change what) {
		switch (what) {
			case MAP -> {
				// Higher mountains need more air above them, on whichever tab they were raised.
				WorldHeight.refresh(this.preset().world().properties);
				this.screen.mapEdited();
			}
			case COMPUTATION -> this.hydrology.updateDraft();
			case WORLD -> { }
		}
		this.screen.presetEdited();
	}

	@Override
	public void showRows() {
		// The groups that are being made show their rows when all of them are there.
		if (this.list == null || this.making) return;
		List<SettingsGroup> groups = this.groups(this.open);
		double scroll = this.list.getScrollAmount();
		Held held = this.held();
		int before = this.list.children().size();
		this.list.replaceEntries(this.rows.of(groups));
		this.rowsAdded = this.list.children().size() - before;
		this.list.setScrollAmount(scroll);
		this.hold(held);
	}

	@Override
	public void reveal(LandformRow landform) {
		if (this.list != null) this.list.reveal(landform, landform.details().getLast());
	}

	/** Leaves the button where it is as long as the first of its rows are to be seen below it. */
	@Override
	public void reveal(FoldButton fold) {
		if (this.list == null || this.rowsAdded <= 0) return;
		var rows = this.list.children();
		int button = 0;
		while (button < rows.size() && rows.get(button).getWidget() != fold) button++;
		int last = button + this.rowsAdded;
		if (last >= rows.size() || this.list.shows(rows.get(Math.min(last, button + ROWS_THAT_SHOW_A_FOLD)))) return;
		this.list.reveal(rows.get(button), rows.get(last));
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
	public void biomeModsChanged(boolean arrived) {
		// Mods that are known at once are there when the tab opens, which asks for them itself.
		if (this.open == EditorTab.BIOMES && !this.making) this.screen.biomeModsChanged(arrived);
	}
}
