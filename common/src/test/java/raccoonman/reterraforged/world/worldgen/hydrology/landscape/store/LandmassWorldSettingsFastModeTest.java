package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings.FastMode;

class LandmassWorldSettingsFastModeTest {
	private static final String KIND = "reterraforged-exploration-settings";

	@Test
	void defaultSettingsKeepTheLegacyBytesAndFollowThePreset(@TempDir Path root) throws Exception {
		StoreLandmasses.createEmptyStore(root);
		Path file = LandmassStore.directory(root).resolve(LandmassWorldSettings.FILE_NAME);
		Path legacy = root.resolve("legacy.settings");
		StoreTextFile.write(legacy, KIND, 1, List.of(
			new StoreTextFile.Line("quality", "PRESET"),
			new StoreTextFile.Line("paused", "false"),
			new StoreTextFile.Line("startAheadBlocks", "2048"),
			new StoreTextFile.Line("busyWorkers", "0"),
			new StoreTextFile.Line("idleWorkers", "0"),
			new StoreTextFile.Line("idleGenerationEnabled", "true"),
			new StoreTextFile.Line("idleTargetMspt", "35"),
			new StoreTextFile.Line("idleCpuDutyPercent", "25"),
			new StoreTextFile.Line("idleNeighbourCount", "2")));
		byte[] legacyBytes = Files.readAllBytes(legacy);
		assertArrayEquals(legacyBytes, Files.readAllBytes(file));

		List<String> warnings = new ArrayList<>();
		LandmassStore store = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		LandmassWorldSettings settings = store.settings();
		assertEquals(FastMode.PRESET, settings.fastMode());
		assertFalse(settings.effectiveFastMode(false));
		assertTrue(settings.effectiveFastMode(true));
		store.saveSettings(settings.withFastMode(FastMode.PRESET));
		assertArrayEquals(legacyBytes, Files.readAllBytes(file));
		assertTrue(warnings.isEmpty(), warnings.toString());
	}

	@Test
	void overridesSurviveSettingsEditsAndReopeningTheStore(@TempDir Path root) throws Exception {
		StoreLandmasses.createEmptyStore(root);
		Path file = LandmassStore.directory(root).resolve(LandmassWorldSettings.FILE_NAME);
		StoreTextFile.Line future = new StoreTextFile.Line("futureOption", "future value");
		StoreTextFile.write(file, KIND, 1, List.of(new StoreTextFile.Line("fastMode", "PRESET"), future));
		List<String> warnings = new ArrayList<>();
		LandmassStore store = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		LandmassWorldSettings preset = store.settings();
		assertEquals(FastMode.PRESET, preset.fastMode());

		LandmassWorldSettings fast = preset.withFastMode(FastMode.FAST)
			.withQuality(FluvialQuality.DRAFT).withPaused(true).withStartAheadBlocks(768).withWorkers(1, 6)
			.withIdleGeneration(false, 28, 10, 0);
		store.saveSettings(fast);
		assertEquals(fast, store.settings());
		assertTrue(StoreTextFile.read(file, KIND, warnings::add).lines().contains(new StoreTextFile.Line("fastMode", "FAST")));
		LandmassStore reopened = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		LandmassWorldSettings restored = reopened.settings();
		assertEquals(FastMode.FAST, restored.fastMode());
		assertTrue(restored.effectiveFastMode(false));
		assertEquals(fast, restored);
		assertEquals(fast.hashCode(), restored.hashCode());

		LandmassWorldSettings standard = restored.withFastMode(FastMode.STANDARD);
		assertNotEquals(fast, standard);
		assertEquals(fast, standard.withFastMode(FastMode.FAST));
		reopened.saveSettings(standard);
		assertTrue(StoreTextFile.read(file, KIND, warnings::add).lines().contains(new StoreTextFile.Line("fastMode", "STANDARD")));
		LandmassStore later = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		assertEquals(standard, later.settings());
		assertEquals(FastMode.STANDARD, later.settings().fastMode());
		assertFalse(later.settings().effectiveFastMode(true));

		LandmassWorldSettings cleared = later.settings().withFastMode(FastMode.PRESET);
		later.saveSettings(cleared);
		List<StoreTextFile.Line> lines = StoreTextFile.read(file, KIND, warnings::add).lines();
		assertFalse(lines.stream().anyMatch(line -> line.key().equals("fastMode")));
		assertTrue(lines.contains(future));
		LandmassWorldSettings inherited = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add).settings();
		assertEquals(cleared, inherited);
		assertEquals(FastMode.PRESET, inherited.fastMode());
		assertTrue(warnings.isEmpty(), warnings.toString());
	}
}
