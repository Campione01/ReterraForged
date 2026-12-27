package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

/** The biomes of a dimension whose land RTF shares out, in a game that Mixin changes. */
class SurfaceBiomesTest {
	@Test
	void theLandHasTheBiomesOfRtfAndEverythingElseThoseOfTheBiomeSource(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, SurfaceBiomesProbe.class, List.of("lithostitched", "biolith"), "reterraforged-common.mixins.json");
	}
}
