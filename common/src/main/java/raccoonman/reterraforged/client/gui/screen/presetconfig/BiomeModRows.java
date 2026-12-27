package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeClimate;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings.ModSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings.Bounds;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;

/**
 * The rows of the biome mods: a heading, a search box where there are many, and one row for each mod, with the settings of one of them
 * open below it. The order is made once, from the shares the mods have by default, and stays whatever the player changes.
 */
final class BiomeModRows {
	private static final int MODS_WITHOUT_SEARCH = 8;
	private static final int CLIMATES_IN_A_ROW = 2;
	// Read only.
	private static final ModSettings DEFAULTS = new ModSettings();

	private final BiomeSettings settings;
	private final int rulesVersion;
	private final BiomeOverview overview;
	private final Font font;
	private final Runnable rowsChanged;
	private final Runnable settingsChanged;
	private final List<WidgetList.Entry<AbstractWidget>> heading = new ArrayList<>();
	private final List<ModRows> mods;
	private final BiomeModMap.Source mapSource;
	private final Tooltip lastClimate = Tooltips.create(RTFTranslationKeys.GUI_BIOME_MODS_LAST_CLIMATE);
	@Nullable
	private ModRows open;
	private String search = "";

	/**
	 * @param preset its biome settings are written at every change
	 * @param rowsChanged called when {@link #rows()} has other rows than before
	 * @param settingsChanged called after the settings have changed
	 */
	BiomeModRows(Preset preset, BiomeOverview overview, Font font, Runnable rowsChanged, Runnable settingsChanged) {
		this.settings = preset.biomes();
		this.rulesVersion = preset.rulesVersion();
		this.overview = overview;
		this.font = font;
		this.rowsChanged = rowsChanged;
		this.settingsChanged = settingsChanged;

		Map<String, Double> shares = overview.shares(new BiomeSettings(), this.rulesVersion);
		this.mods = overview.mods().stream()
			.sorted(Comparator.<BiomeOverview.Mod>comparingDouble(mod -> -shares.get(mod.id()))
				.thenComparing(BiomeOverview.Mod::name, String.CASE_INSENSITIVE_ORDER).thenComparing(BiomeOverview.Mod::id))
			.map(ModRows::new).toList();
		this.mapSource = new BiomeModMap.Source(overview, new BiomeModColors(this.mods.stream().map(rows -> rows.mod).toList()));
		this.heading.add(new HeadingRow(RTFTranslationKeys.GUI_LABEL_BIOME_MODS, false));
		if (this.mods.size() > MODS_WITHOUT_SEARCH) {
			this.heading.add(new WidgetList.Entry<>(PresetWidgets.createEditBox(font, text -> {
				this.search = text.toLowerCase(Locale.ROOT);
				this.rowsChanged.run();
			}, Component.translatable(RTFTranslationKeys.GUI_BIOME_MODS_SEARCH).withStyle(ChatFormatting.DARK_GRAY))));
		}
		this.refresh();
	}

	/** A slider in whole percent that writes its setting only when the number it shows becomes another one. */
	static Slider percentSlider(Bounds bounds, String text, IntSupplier setting, IntConsumer change) {
		return PresetWidgets.createPercentSlider(setting.getAsInt(), bounds.min(), bounds.max(), text, (slider, value) -> {
			int percent = (int) slider.scaleValue(value);
			if (percent != setting.getAsInt()) change.accept(percent);
			return value;
		});
	}

	List<WidgetList.Entry<AbstractWidget>> rows() {
		List<WidgetList.Entry<AbstractWidget>> rows = new ArrayList<>(this.heading);
		for (ModRows mod : this.mods) {
			if (!mod.mod.name().toLowerCase(Locale.ROOT).contains(this.search)) continue;
			rows.add(mod.row);
			if (mod == this.open) rows.addAll(mod.details());
		}
		return rows;
	}

	/** The map of these mods, in the colours of their swatches. */
	BiomeModMap.Source mapSource() {
		return this.mapSource;
	}

	/** A swatch beside each name is the key to the map of the mods. */
	void showSwatches(boolean shown) {
		for (ModRows mod : this.mods) mod.row.setSwatch(shown ? this.mapSource.colors().mod(mod.mod.id()) : 0);
	}

	private void openOrClose(ModRows mod) {
		this.open = this.open == mod ? null : mod;
		this.refresh();
		this.rowsChanged.run();
	}

	private void changed() {
		this.refresh();
		this.settingsChanged.run();
	}

	private void refresh() {
		Map<String, Double> shares = this.overview.shares(this.settings, this.rulesVersion);
		long on = this.mods.stream().filter(mod -> mod.settings().enabled).count();
		for (ModRows mod : this.mods) {
			boolean enabled = mod.settings().enabled;
			mod.row.update(enabled, shares.get(mod.mod.id()), mod == this.open, enabled && on == 1);
			mod.refreshClimates();
		}
	}

	private final class ModRows {
		private final BiomeOverview.Mod mod;
		private final ModEntryRow row;
		private final Map<BiomeClimate, Checkbox> climates = new EnumMap<>(BiomeClimate.class);
		private List<WidgetList.Entry<AbstractWidget>> details = List.of();

		private ModRows(BiomeOverview.Mod mod) {
			this.mod = mod;
			this.row = new ModEntryRow(mod.name(), BiomeModRows.this.font, this.settings().enabled, () -> openOrClose(this), (box, enabled) -> this.enable(enabled));
		}

		private ModSettings settings() {
			return BiomeModRows.this.settings.mods.getOrDefault(this.mod.id(), DEFAULTS);
		}

		private ModSettings changedSettings() {
			return BiomeModRows.this.settings.mods.computeIfAbsent(this.mod.id(), id -> new ModSettings());
		}

		private void enable(boolean enabled) {
			this.changedSettings().enabled = enabled;
			if (!enabled && BiomeModRows.this.open == this) {
				BiomeModRows.this.open = null;
				BiomeModRows.this.rowsChanged.run();
			}
			changed();
		}

		private void allow(BiomeClimate climate, boolean allowed) {
			Set<BiomeClimate> climates = this.changedSettings().climates;
			if (allowed) climates.add(climate);
			else climates.remove(climate);
			changed();
		}

		private List<WidgetList.Entry<AbstractWidget>> details() {
			if (this.details.isEmpty()) {
				List<WidgetList.Entry<AbstractWidget>> rows = new ArrayList<>();
				rows.add(new IndentedRow(percentSlider(ModSettings.SHARE_PERCENT, RTFTranslationKeys.GUI_SLIDER_BIOME_MOD_FREQUENCY, () -> this.settings().sharePercent, percent -> {
					this.changedSettings().sharePercent = percent;
					changed();
				})));
				for (BiomeClimate climate : BiomeClimate.values()) {
					boolean selected = this.mod.climates().contains(climate) && this.settings().climates.contains(climate);
					this.climates.put(climate, ClimatePairRow.box(Component.translatable(RTFTranslationKeys.enumValue(climate)), BiomeModRows.this.font, selected,
						(box, allowed) -> this.allow(climate, allowed)));
				}
				List<Checkbox> boxes = List.copyOf(this.climates.values());
				for (int from = 0; from < boxes.size(); from += CLIMATES_IN_A_ROW) {
					rows.add(new ClimatePairRow(boxes.subList(from, Math.min(boxes.size(), from + CLIMATES_IN_A_ROW))));
				}
				this.details = List.copyOf(rows);
				this.refreshClimates();
			}
			return this.details;
		}

		// A climate without biomes of the mod cannot be chosen, and the last one that is on cannot be taken away.
		private void refreshClimates() {
			Set<BiomeClimate> on = this.settings().climates;
			long left = this.mod.climates().stream().filter(on::contains).count();
			this.climates.forEach((climate, box) -> {
				boolean last = left == 1 && box.selected();
				box.active = this.mod.climates().contains(climate) && !last;
				box.setTooltip(last ? BiomeModRows.this.lastClimate : null);
			});
		}
	}
}
