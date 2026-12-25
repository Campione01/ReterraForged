package raccoonman.reterraforged.world.worldgen.biome;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

/** RTF's trees need its content in the registries of the game, and its mixins to find the terrain. */
class CustomBiomeFeaturesTest {
	@Test
	void theBiomesOfTheGameGetTreesThatGrow(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, CustomBiomeFeaturesProbe.class, "reterraforged-common.mixins.json");
	}
}
