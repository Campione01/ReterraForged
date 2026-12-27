package raccoonman.reterraforged.world.worldgen.cell.climate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.util.Seed;

/**
 * The climate of a preset with the ENHANCED archipelago. Mushroom islands keep their terrain, which the base module would turn
 * into coast away from a continent, and take the mushroom climate. Chosen once in Climate.make, so every other preset runs the
 * base module unchanged.
 */
final class EnhancedIslandClimateModule extends ClimateModule {

	EnhancedIslandClimateModule(Seed seed, Continent continent, ControlPoints controlPoints, ClimateSettings climateSettings, Levels levels, @Nullable ContinentalClimate continental) {
		super(seed, continent, controlPoints, climateSettings, levels, continental);
	}

	@Override
	void applyCoast(Cell cell, float x, float z, LastRegion last) {
		if (cell.terrain != TerrainType.MUSHROOM_FIELDS) super.applyCoast(cell, x, z, last);
	}

	@Override
	public void apply(Cell cell, float x, float z, float originalX, float originalZ, boolean mask) {
		if (cell.terrain != TerrainType.MUSHROOM_FIELDS) {
			super.apply(cell, x, z, originalX, originalZ, mask);
			return;
		}
		// The base module's biome, region and temperature results do not depend on the mushroom terrain; only its coast
		// rewrite and the final climate do.
		super.apply(cell, x, z, originalX, originalZ, mask);
		cell.terrain = TerrainType.MUSHROOM_FIELDS;
		cell.temperature = Temperature.LEVEL_2.mid();
		cell.moisture = Humidity.LEVEL_4.mid();
	}
}
