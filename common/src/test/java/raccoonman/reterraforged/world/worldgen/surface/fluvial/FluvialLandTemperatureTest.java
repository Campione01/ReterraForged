package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

/** What a lake takes for the climate of its land, in a game that Mixin changes. */
class FluvialLandTemperatureTest {
	@Test
	void aLakeKeepsItsLandClimateWhenAnotherModWrapsTheBiomeSource(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, WrappedBiomeSourceProbe.class, "reterraforged-common.mixins.json");
	}
}
