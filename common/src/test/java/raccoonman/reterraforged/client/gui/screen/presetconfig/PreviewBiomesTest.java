package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

/** The biomes of the previews in a game that Mixin changes, as it does beside TerraBlender. */
class PreviewBiomesTest {
	@Test
	void aPreviewShowsTheBiomesThatTheWorldWillHave(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, PreviewBiomesProbe.class, List.of("terrablender", "biolith"), "reterraforged-common.mixins.json", "terrablender.mixins.json");
	}
}
