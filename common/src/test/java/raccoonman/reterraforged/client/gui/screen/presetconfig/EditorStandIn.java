package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.RegistryLayer;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** What a group of settings asks of the editor, without the screen: the preset it edits, and what it has reported. */
final class EditorStandIn implements SettingsHost {
	private final Preset preset;
	private final Folds folds = new Folds();
	final List<Change> changes = new ArrayList<>();
	int rowsAsked;

	/** @param unfolded the names of the folds that are open */
	EditorStandIn(Preset preset, String... unfolded) {
		this.preset = preset;
		for (String name : unfolded) this.folds.set(name, true);
	}

	@Override
	public Folds folds() {
		return this.folds;
	}

	@Override
	public EditorLayout layout() {
		return EditorLayout.of(640, 400);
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
		this.rowsAsked++;
	}

	/** The real screen over this preset, never laid out, for a world with this seed. */
	static PresetConfigScreen screen(FluvialPreviewCoordinator coordinator, PresetEntry entry, long seed) {
		var settings = new WorldCreationContext(new WorldOptions(seed, true, false), null, null, RegistryLayer.createRegistryAccess(), null, WorldDataConfiguration.DEFAULT);
		var screen = new PresetConfigScreen(coordinator, Runnable::run, Runnable::run, entry) {
			@Override
			public WorldCreationContext getSettings() {
				return settings;
			}
		};
		screen.takeSeed(seed);
		return screen;
	}

	/** The rows the groups show with the preset as it is now. */
	static List<AbstractWidget> rows(SettingsGroup... groups) {
		return new SettingsGroup.Rows().of(List.of(groups)).stream().map(WidgetList.Entry::getWidget).toList();
	}

	/** The key of a row's name, which is its whole text for a heading. */
	static String name(AbstractWidget row) {
		if (row instanceof FoldButton fold) return fold.name();
		if (!(row.getMessage().getContents() instanceof TranslatableContents text)) return "";
		return text.getArgs().length > 0 && text.getArgs()[0] instanceof Component label && label.getContents() instanceof TranslatableContents key ? key.getKey() : text.getKey();
	}

	static AbstractWidget row(List<AbstractWidget> rows, String name) {
		return rows.stream().filter(row -> name(row).equals(name)).findFirst().orElseThrow(() -> new AssertionError("no row " + name));
	}
}
