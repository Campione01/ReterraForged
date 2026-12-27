package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

/** What the page for the biome mods shows of mods that place their biomes through real libraries. */
class BiomeSettingsOfModsTest {
	@Test
	void thePageShowsWhatTheWorldWillHave(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, BiomeSettingsOfModsProbe.class, List.of("terrablender", "lithostitched", "biolith"), "reterraforged-common.mixins.json",
			"terrablender.mixins.json");
	}
}
