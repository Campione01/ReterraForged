package raccoonman.reterraforged.world.worldgen.cell.climate;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

/** The coast question of the placement heights against the whole climate. */
class ClimateCoastTest {
	private static final int RUNS = 20_000, RUN = 16;

	@ParameterizedTest
	@EnumSource(IslandGenerationMode.class)
	void theCoastAloneLeavesTheTerrainOfTheWholeClimate(IslandGenerationMode mode) {
		TestContexts.bootstrapMinecraft();
		compare(TestContexts.preset(), mode);
	}

	@ParameterizedTest
	@EnumSource(IslandGenerationMode.class)
	void theSameWhereTheBiomesAreManaged(IslandGenerationMode mode) {
		TestContexts.bootstrapMinecraft();
		compare(TestContexts.withRules(TestContexts.preset(), WorldRules.BIOME_MANAGEMENT), mode);
	}

	private static void compare(Preset preset, IslandGenerationMode mode) {
		preset.island().enableArchipelago = true;
		preset.island().generationMode = mode;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 1, 1, null);
		try {
			var heightmap = context.generator.getHeightmap();
			var last = new ClimateModule.LastRegion();
			int coast = 0, sunk = 0, mushrooms = 0;
			for (int run = 0; run < RUNS; run++) {
				int x0 = (int) (run * 7919L % 60_013) - 30_000, z = (int) (run * 104_729L % 60_017) - 30_000;
				for (int x = x0; x < x0 + RUN; x++) {
					var whole = new Cell();
					heightmap.applyTerrainForFilters(whole, x, z);
					var alone = new Cell();
					alone.copyFrom(whole);
					var before = whole.terrain;
					heightmap.applyClimate(whole, x, z, true);
					heightmap.climate().applyCoast(alone, x, z, last);
					assertSame(whole.terrain, alone.terrain, "terrain " + before.getName() + " at " + x + ", " + z);
					if (alone.terrain == before) {
						if (before == TerrainType.MUSHROOM_FIELDS) mushrooms++;
					} else if (alone.terrain == TerrainType.COAST) coast++;
					else sunk++;
				}
			}
			String counts = mode + ": " + coast + " to coast, " + sunk + " to shallow ocean, " + mushrooms + " mushroom fields kept";
			assertTrue(coast > 1000 && sunk > 100, counts);
			if (mode == IslandGenerationMode.ENHANCED) assertTrue(mushrooms > 0, counts);
		} finally {
			context.close();
		}
	}
}
