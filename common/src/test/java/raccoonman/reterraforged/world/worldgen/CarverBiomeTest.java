package raccoonman.reterraforged.world.worldgen;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

/** The biome that carvers ask of a chunk, before and after the chunk is full. */
class CarverBiomeTest {
	@Test
	void aFullChunkIsNotAskedAgainWithHydrology(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, CarverBiomeProbe.class, "reterraforged-common.mixins.json");
	}
}
