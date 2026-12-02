package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;

class LandmassWorldSettingsIdleTest {
	@Test
	void legacyFileKeepsItsPreferencesAndAdoptsIdleDefaults(@TempDir Path directory) throws IOException {
		Path file = directory.resolve(LandmassWorldSettings.FILE_NAME);
		String kind = "reterraforged-exploration-settings";
		StoreTextFile.Line future = new StoreTextFile.Line("futureOption", "future value");
		StoreTextFile.write(file, kind, 1, List.of(new StoreTextFile.Line("quality", "DRAFT"), new StoreTextFile.Line("paused", "true"),
			new StoreTextFile.Line("startAheadBlocks", "0"), new StoreTextFile.Line("busyWorkers", "3"), new StoreTextFile.Line("idleWorkers", "6"),
			future));
		List<String> warnings = new ArrayList<>();
		LandmassWorldSettings legacy = LandmassWorldSettings.load(directory, warnings::add);
		assertTrue(legacy.idleGenerationEnabled());
		assertEquals(35, legacy.idleTargetMspt());
		assertEquals(25, legacy.idleCpuDutyPercent());
		assertEquals(2, legacy.idleNeighbourCount());

		LandmassWorldSettings changed = legacy.withIdleGeneration(false, 28, 10, 0);
		assertNotEquals(legacy, changed);
		assertEquals(FluvialQuality.DRAFT, changed.quality());
		assertTrue(changed.paused());
		assertEquals(0, changed.startAheadBlocks());
		assertEquals(3, changed.busyWorkers());
		assertEquals(6, changed.idleWorkers());
		changed.save(directory);
		LandmassWorldSettings restored = LandmassWorldSettings.load(directory, warnings::add);
		assertEquals(changed, restored);
		assertEquals(changed.hashCode(), restored.hashCode());
		assertTrue(StoreTextFile.read(file, kind, warnings::add).lines().contains(future));
		assertTrue(warnings.isEmpty());

		LandmassWorldSettings edited = restored.withQuality(null).withPaused(false).withStartAheadBlocks(2048).withWorkers(0, 0);
		assertFalse(edited.idleGenerationEnabled());
		assertEquals(28, edited.idleTargetMspt());
		assertEquals(10, edited.idleCpuDutyPercent());
		assertEquals(0, edited.idleNeighbourCount());
	}

	@Test
	void rejectsOutOfRangeIdleSettings() {
		LandmassWorldSettings defaults = LandmassWorldSettings.defaults();
		assertThrows(IllegalArgumentException.class, () -> defaults.withIdleGeneration(true, 0, 25, 2));
		assertThrows(IllegalArgumentException.class, () -> defaults.withIdleGeneration(true, 35, -1, 2));
		assertThrows(IllegalArgumentException.class, () -> defaults.withIdleGeneration(true, 35, 101, 2));
		assertThrows(IllegalArgumentException.class, () -> defaults.withIdleGeneration(true, 35, 25, -1));
	}
}
