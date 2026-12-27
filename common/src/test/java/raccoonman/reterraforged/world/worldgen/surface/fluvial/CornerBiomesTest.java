package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

class CornerBiomesTest {
	private static final String COMMON = "reterraforged-common.mixins.json";
	private static final String CHANGED = "BiomeManager has been changed: ";

	@Test
	void everyBlockAndBiomeAgreesWithTheGame(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, CornerBiomesProbe.class, COMMON);
		assertEquals(List.of(), changes(folder));
	}

	@Test
	void anotherModsBiomeReachesTheSurface(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, CornerBiomesProbe.Changed.class, COMMON, "reterraforged-other-biome-test.mixins.json");
		assertEquals(List.of("raccoonman.reterraforged.test.othermod.mixin.MixinDesert"), changes(folder));
	}

	@Test
	void anExistingSurfaceCacheKeepsTheOriginalManager(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, CornerBiomesProbe.Cached.class, COMMON, "reterraforged-surface-cache-test.mixins.json");
		assertEquals(List.of(), changes(folder));
	}

	private static List<String> changes(Path folder) throws Exception {
		var lines = Files.readAllLines(folder.resolve("output.txt"));
		lines.stream().filter(line -> line.contains("[corners]")).forEach(System.out::println);
		return lines.stream().filter(line -> line.contains(CHANGED)).map(line -> line.substring(line.indexOf(CHANGED) + CHANGED.length())).toList();
	}
}
