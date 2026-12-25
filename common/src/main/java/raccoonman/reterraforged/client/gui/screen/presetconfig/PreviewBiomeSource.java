package raccoonman.reterraforged.client.gui.screen.presetconfig;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.dimension.LevelStem;

/**
 * The overworld biome source of the preset being edited, as the world would be created with it.
 *
 * <p>The preset's own registry patch builds the same {@link LevelStem} the created world gets (see {@code PresetLevelStems}), so the
 * biome source read here is the one the game's noise router will point at; the preview resolves the final biome through it rather
 * than through a private re-derivation of the biome table.
 */
final class PreviewBiomeSource {
	private PreviewBiomeSource() {
	}

	/**
	 * The overworld biome source of a preset patch, or null when the patch exposes no readable overworld stem (for example a preset
	 * whose dimension stem could not be built). A preview then paints the intermediate {@code BiomeType} colours instead.
	 */
	@Nullable
	static BiomeSource of(@Nullable HolderLookup.Provider patch) {
		if (patch == null) {
			return null;
		}
		return patch.lookup(Registries.LEVEL_STEM)
			.flatMap(stems -> stems.get(LevelStem.OVERWORLD))
			.map(stem -> stem.value().generator().getBiomeSource())
			.orElse(null);
	}
}
