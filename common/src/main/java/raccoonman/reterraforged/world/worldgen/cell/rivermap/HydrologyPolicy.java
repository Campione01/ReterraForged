package raccoonman.reterraforged.world.worldgen.cell.rivermap;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;

/** ENHANCED archipelago islands are not carved by the continent's rivers. */
public final class HydrologyPolicy {
	private HydrologyPolicy() {
	}

	public static boolean skipsIslandRivers(IslandSettings islands) {
		return IslandGenerationPolicy.isEnhanced(islands);
	}
}
