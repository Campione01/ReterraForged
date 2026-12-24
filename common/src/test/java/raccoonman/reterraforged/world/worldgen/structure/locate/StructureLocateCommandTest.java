package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.WovenGame;

/** {@code /locate structure} through the mixins of this mod and those of another one that has its say in the same search. */
class StructureLocateCommandTest {
	@Test
	void whatAnotherModLooksForInsteadIsFoundBesideTheServerThread(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, StructureLocateCommandProbe.class, "reterraforged-common.mixins.json", "reterraforged-other-mod-test.mixins.json");
	}

	@Test
	void withoutHydrologyTheGameChecksAPlaceWithoutItsTile(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, StructureCheckProbe.class, "reterraforged-common.mixins.json", "reterraforged-other-mod-test.mixins.json");
	}
}
