package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

/** The sections held for a column, in the surface step of the game itself. */
class SurfaceSectionsTest {
	@Test
	void aChunkGetsTheSameGroundAsBlockByBlock(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, SurfaceSectionsProbe.class, "reterraforged-common.mixins.json");
		try (var output = Files.lines(folder.resolve("output.txt"))) {
			output.filter(line -> line.contains("[surface]")).forEach(System.out::println);
		}
	}
}
