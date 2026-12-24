package raccoonman.reterraforged.compat.hooks;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

/** The hooks into other mods, decided by the class files of those mods in a game that Mixin changes. */
class OptionalHooksTest {
	@Test
	void theClassFilesOfTerraBlenderAndC2meOpenEveryHook(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, OptionalHooksProbe.class, List.of("terrablender", "c2me_base"), "reterraforged-common.mixins.json", "terrablender.mixins.json");
	}
}
