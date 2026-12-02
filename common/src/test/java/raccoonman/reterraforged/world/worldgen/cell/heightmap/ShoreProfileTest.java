package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

/** The shore slope: monotone, continuous at its depth, and blind to dry land and to the water line itself. */
class ShoreProfileTest {
	private static final float WATER = 62.0F;

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theProfileIsMonotoneContinuousAndLeavesTheWaterLine() {
		for (float depth : new float[] { 1.0F, 8.0F, 16.0F, 32.0F }) {
			float previous = Float.POSITIVE_INFINITY;
			for (int i = 0; i <= 40000; i++) {
				float height = WATER + 2.0F - (depth + 4.0F) * i / 40000.0F;
				float shaped = ShoreProfile.deepen(height, WATER, depth);
				assertTrue(shaped <= previous, "monotone at " + height + " for " + depth);
				previous = shaped;
				if (height >= WATER || height <= WATER - depth) {
					assertEquals(height, shaped, 0.0F, "unchanged outside the band at " + height);
				} else {
					assertTrue(shaped < WATER && shaped <= height, "under water stays under water and never rises at " + height);
				}
			}
			float below = ShoreProfile.deepen(WATER - depth + 1e-3F, WATER, depth);
			assertEquals(WATER - depth, below, 2e-3F, "continuous at the depth " + depth);
			float slope = (ShoreProfile.deepen(WATER - depth + 0.02F, WATER, depth) - ShoreProfile.deepen(WATER - depth + 0.01F, WATER, depth)) / 0.01F;
			assertEquals(1.0F, slope, 0.02F, "slope 1 where the band ends, depth " + depth);
			assertEquals(WATER, ShoreProfile.deepen(WATER, WATER, depth), 0.0F);
		}
		assertTrue(ShoreProfile.deepen(61.9F, WATER, 16.0F) < 61.0F, "a tenth of a block under the water line is more than a block deep at 16");
		assertEquals(61.5F, ShoreProfile.deepen(61.5F, WATER, 0.0F), 0.0F, "depth 0 is off");
	}

	@Test
	void applyTerrainChangesOnlyTheBandUnderTheWaterLine() {
		Preset on = TestContexts.legacyTerrain(TestContexts.preset(), 16);
		Preset off = TestContexts.legacyTerrain(TestContexts.preset(), 0);
		GeneratorContext withShore = GeneratorContext.makeUncached(on, TestContexts.noise(on), 0, TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT);
		GeneratorContext without = GeneratorContext.makeUncached(off, TestContexts.noise(off), 0, TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT);
		try {
			Heightmap a = withShore.generator.getHeightmap();
			Heightmap b = without.generator.getHeightmap();
			float water = a.levels().water;
			float band = a.levels().scale(16);
			Cell ca = new Cell();
			Cell cb = new Cell();
			int changed = 0;
			int oneBlockBefore = 0;
			int oneBlockAfter = 0;
			for (int z = -4864; z < 10752; z += 32) {
				for (int x = -6144; x < 8192; x += 32) {
					a.applyTerrain(ca.reset(), x, z);
					b.applyTerrain(cb.reset(), x, z);
					if (cb.height >= water || cb.height <= water - band) {
						assertEquals(cb.height, ca.height, 0.0F, "outside the band at " + x + "," + z);
					} else {
						assertTrue(ca.height < water && ca.height <= cb.height, "the band only deepens at " + x + "," + z);
						if (ca.height != cb.height) changed++;
					}
					assertEquals(cb.terrain, ca.terrain);
					assertEquals(cb.continentEdge, ca.continentEdge, 0.0F);
					if (oneBlock(cb.height, water, a.levels())) oneBlockBefore++;
					if (oneBlock(ca.height, water, a.levels())) oneBlockAfter++;
				}
			}
			assertTrue(changed > 1000, "the window reaches the shore band: " + changed);
			assertTrue(oneBlockAfter * 4 < oneBlockBefore, "one-block water " + oneBlockBefore + " -> " + oneBlockAfter);
		} finally {
			withShore.close();
			without.close();
		}
	}

	private static boolean oneBlock(float height, float water, Levels levels) {
		return height < water && height >= water - levels.scale(1);
	}
}
