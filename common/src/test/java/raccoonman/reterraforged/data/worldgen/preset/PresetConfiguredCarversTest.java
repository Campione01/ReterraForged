package raccoonman.reterraforged.data.worldgen.preset;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.PresetConfiguredCarvers.CarverYRange;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.Properties;

class PresetConfiguredCarversTest {
	@Test
	void defaultDimensionRetainsExistingCarverBands() {
		Properties properties = properties(384, 64);

		assertEquals(new CarverYRange(-56, 180), PresetConfiguredCarvers.caveRange(properties));
		assertEquals(new CarverYRange(-56, 47), PresetConfiguredCarvers.deepCaveRange(properties));
		assertEquals(new CarverYRange(10, 67), PresetConfiguredCarvers.ravineRange(properties));
	}

	@Test
	void shortDimensionClipsEveryModernCarverBandToItsCeiling() {
		Properties properties = properties(16, 64);

		assertEquals(new CarverYRange(-56, 15), PresetConfiguredCarvers.caveRange(properties));
		assertEquals(new CarverYRange(-56, 15), PresetConfiguredCarvers.deepCaveRange(properties));
		assertEquals(new CarverYRange(10, 15), PresetConfiguredCarvers.ravineRange(properties));
	}

	@Test
	void tallDimensionPreservesLegacyAbsoluteUpperBandsAndMovesCaveFloorWithDimension() {
		Properties properties = properties(1024, 512);

		assertEquals(new CarverYRange(-504, 180), PresetConfiguredCarvers.caveRange(properties));
		assertEquals(new CarverYRange(-504, 47), PresetConfiguredCarvers.deepCaveRange(properties));
		assertEquals(new CarverYRange(10, 67), PresetConfiguredCarvers.ravineRange(properties));
	}

	@Test
	void minimumHeightDimensionProducesNonEmptyRanges() {
		Properties properties = properties(16, 0);

		assertEquals(new CarverYRange(8, 15), PresetConfiguredCarvers.caveRange(properties));
		assertEquals(new CarverYRange(8, 15), PresetConfiguredCarvers.deepCaveRange(properties));
		assertEquals(new CarverYRange(10, 15), PresetConfiguredCarvers.ravineRange(properties));
	}

	private static Properties properties(int worldHeight, int worldDepth) {
		return new Properties(SpawnType.WORLD_ORIGIN, worldHeight, worldDepth, 0, 64, -54);
	}
}
