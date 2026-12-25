package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Locale;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

/** The third hover line in both panes, using the layer and samples actually on display. */
record PreviewDetails(Component label, String value) {
	static PreviewDetails forCell(RenderMode mode, Cell cell, PreviewLevels levels, @Nullable String biomeId) {
		Component label = Component.translatable(RTFTranslationKeys.enumValue(mode));
		String value = switch (mode) {
			case BIOME_TYPE -> PresetEditorPage.Preview.getBiomeName(cell);
			case GAME_BIOME -> biomeId != null ? biomeId : PresetEditorPage.Preview.getBiomeName(cell);
			case TRANSITION_POINTS -> cell.terrain.getCategory().name();
			case TEMPERATURE -> number(cell.regionTemperature);
			case MOISTURE -> number(cell.regionMoisture);
			case BIOME -> number(cell.biomeRegionId);
			case MACRO_NOISE -> number(cell.macroBiomeId);
			case TERRAIN_REGION -> cell.terrain.getName();
			case HYPSOMETRIC, TOPOGRAPHIC -> "Y=" + levels.scale(cell.height);
		};
		return new PreviewDetails(label, value);
	}

	private static String number(float value) {
		return String.format(Locale.ROOT, "%.4f", value);
	}
}
