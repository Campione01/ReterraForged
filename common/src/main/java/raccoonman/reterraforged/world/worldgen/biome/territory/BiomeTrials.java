package raccoonman.reterraforged.world.worldgen.biome.territory;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;

/** The ground rules of one generator, fixed for the lifetime of its tiles and samples. */
public record BiomeTrials(boolean sites, boolean borders) {
	public static final BiomeTrials NONE = new BiomeTrials(false, false);

	public static BiomeTrials of(Preset preset) {
		if (!preset.managesBiomes()) return NONE;
		return new BiomeTrials(preset.rulesVersion() >= WorldRules.BIOME_SITES, preset.rulesVersion() >= WorldRules.BIOME_GROUND_BORDERS);
	}

	public boolean active() {
		return this.sites || this.borders;
	}
}
