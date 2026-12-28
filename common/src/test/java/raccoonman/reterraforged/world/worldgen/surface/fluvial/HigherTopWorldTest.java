package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

class HigherTopWorldTest {
	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_HEIGHT_1216", matches = ".+")
	void addedAirKeepsTheLowerChunksAndRevealsTheSummit(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, HigherTopProbe.class, "reterraforged-common.mixins.json");
		Files.readAllLines(folder.resolve("output.txt")).stream().filter(s -> s.startsWith("HEIGHT_WORLD")).forEach(System.out::println);
	}
}
