package raccoonman.reterraforged.world.worldgen.heightproviders;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.util.RandomSource;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class LegacyCarverHeightTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void defaultWorldKeepsTheHistoricalSampleRange() {
		LegacyCarverHeight provider = LegacyCarverHeight.of(0, 8, 120);
		RandomSource random = RandomSource.create(1201L);

		for (int i = 0; i < 10_000; i++) {
			int y = provider.sample(random, -64, 384);
			assertTrue(y >= 0 && y <= 126, "legacy sample should remain in its historical interval");
		}
	}

	@Test
	void lowCeilingClipsLegacySamplesToTheDimension() {
		LegacyCarverHeight provider = LegacyCarverHeight.of(0, 8, 120);
		RandomSource random = RandomSource.create(1202L);

		for (int i = 0; i < 10_000; i++) {
			int y = provider.sample(random, -64, 16);
			assertTrue(y >= -64 && y < 16, "legacy sample must stay inside the short dimension");
		}
	}

	@Test
	void emptyDimensionRangeIsRejected() {
		LegacyCarverHeight provider = LegacyCarverHeight.of(0, 8, 120);
		assertThrows(IllegalArgumentException.class, () -> provider.sample(RandomSource.create(1203L), 16, 16));
	}
}
