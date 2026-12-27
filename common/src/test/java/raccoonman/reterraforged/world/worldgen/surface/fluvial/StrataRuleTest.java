package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

/** The strata rule as the game calls it: which layers a world of older and of new rules gets, and where the rule reads the ground's height. */
class StrataRuleTest {
	@Test
	void aWorldGetsTheLayersOfItsRules(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, StrataRuleProbe.class, "reterraforged-common.mixins.json");
	}
}
