package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

/** Which biomes RTF finds beside three libraries through which other mods place theirs. */
class LandBiomesTest {
	@Test
	void everyModsLandBiomesAreFoundWithTheClimatesTheyBelongTo(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, LandBiomesProbe.class, List.of("terrablender", "lithostitched", "biolith"), "reterraforged-common.mixins.json", "terrablender.mixins.json");
	}
}
