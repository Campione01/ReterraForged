package raccoonman.reterraforged.client.gui.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.registries.Registries;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities.RegistryDirectories;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;

/**
 * Done's export reads the preset datapack where the loader's datagen wrote it. On NeoForge and Fabric that is under RTF's
 * namespace twice, as the datapack of a world made by the client before the V4 transport shows.
 */
class PresetPackLayoutTest {
	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void theStagedPresetIsReadFromTheLoadersRegistryDirectories(@TempDir Path directory) throws IOException {
		Preset preset = RealIslandFixture.get().preset;
		long seed = RealIslandFixture.SEED;
		Path pack = directory.resolve("loader");
		List<String> written = PresetPackFixture.write(pack, preset, PresetPackFixture.LOADER);
		assertEquals(List.of("pack.mcmeta", "data/reterraforged/reterraforged/worldgen/preset/preset.json",
			"data/reterraforged/reterraforged/worldgen/noise/terrain/ground.json",
			"data/reterraforged/reterraforged/worldgen/noise/climate/biome_edge_shape.json"), written,
			"the paths of the datapack a NeoForge client wrote for the world 新的世界");

		var staged = FluvialTransportIdentities.staged(pack, seed, WorldFluvialBinding.DIMENSION_ID, PresetPackFixture.LOADER);
		var expected = FluvialTransportIdentities.active(new FluvialOverlayRequest(null, null, WorldFluvialBinding.DIMENSION_ID, seed, preset));
		assertEquals(expected, staged.identity(), "the loader's layout stages the same transport identity");
		assertEquals(RTFRegistries.PRESET.location().getPath(), RegistryDirectories.RUNNING.of(RTFRegistries.PRESET), "this test JVM runs vanilla");
		assertThrows(NoSuchFileException.class, () -> FluvialTransportIdentities.staged(pack, seed, WorldFluvialBinding.DIMENSION_ID, registry -> registry.location().getPath()),
			"vanilla directories do not find the loader's files");
	}

	@Test
	void theRunningDirectoriesAreTheOnesTheRegistriesReport() {
		for (var registry : List.of(RTFRegistries.PRESET, RTFRegistries.NOISE)) {
			assertEquals(Registries.elementsDirPath(registry), RegistryDirectories.RUNNING.of(registry));
		}
	}
}
