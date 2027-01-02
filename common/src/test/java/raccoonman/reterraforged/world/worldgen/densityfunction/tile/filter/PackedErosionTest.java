package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import static java.lang.Float.floatToRawIntBits;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;

class PackedErosionTest {
	@Test
	void aDiagonalOpeningCountsAtTheBrushRim() {
		byte[] mask = new byte[16 * 16];
		Arrays.fill(mask, (byte) 1);
		mask[7 * 16 + 7] = 0;
		LockedDrops.measure(mask, 16);
		assertEquals(0, mask[7 * 16 + 7]);
		assertEquals(1, mask[4 * 16 + 4]);
		assertEquals(1, mask[10 * 16 + 10]);
		assertEquals(2, mask[11 * 16 + 11]);
		assertEquals(2, mask[2 * 16 + 2]);
		assertEquals(3, mask[1 * 16 + 1]);
	}

	/** Drops that are full, hollows that take a load, weak and locked ground, a slope through the whole ramp. In the later cases
	 * one cell keeps the tile from the short ways: an erosion of -0, a height below zero, a height of -0. */
	@ParameterizedTest
	@ValueSource(ints = {0, 1, 2, 3})
	void fullDropsAndDepositsAboveTheRampMatchTheObjectFilter(int odd) {
		TestContexts.bootstrapMinecraft();
		for (var settings : new FilterSettings.Erosion[] {new FilterSettings.Erosion(80, 32, 0.2F, 0.1F, 1.0F, 0.0F),
				new FilterSettings.Erosion(80, 23, 0.73F, 1.07F, 0.34F, 0.19F)}) {
			var preset = TestContexts.preset();
			preset.filters().erosion = settings.copy();
			var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 0, 1, null);
			try {
				var size = Size.blocks(2, 0);
				var expected = new DropletWitness.Copy(size);
				var actual = new DropletWitness.Copy(size);
				for (int i = 0; i < size.arraySize(); i++) {
					int x = i % size.total(), z = i / size.total();
					var cell = expected.getBacking()[i];
					cell.height = context.levels.ground + (78 - 1.2F * x + (17 * x + 29 * z + 3 * x * z) % 71 / 40.0F) / context.levels.worldHeight;
					cell.terrain = z < 24 ? TerrainType.BADLANDS : TerrainType.FLATS;
					cell.terrainRegionEdge = (x + z) % 19 / 100.0F;
					cell.erosionMask = (x - 2 * z & 31) == 0;
				}
				var one = expected.getBacking()[40 * size.total() + 33];
				if (odd == 1) one.heightErosion = -0.0F;
				if (odd == 2) one.height = -0.25F;
				if (odd == 3) one.height = -0.0F;
				actual.load(expected);
				Erosion.factory(context).apply(size.total()).apply(expected, 0, 0, settings.dropletsPerChunk);
				PackedErosion.factory(context, null).apply(size.total()).apply(actual, 0, 0, settings.dropletsPerChunk);
				assertTrue(Arrays.stream(expected.getBacking()).anyMatch(c -> c.sediment > 0));
				for (int i = 0; i < size.arraySize(); i++) {
					var a = expected.getBacking()[i];
					var b = actual.getBacking()[i];
					assertEquals(floatToRawIntBits(a.height), floatToRawIntBits(b.height), "height at " + i);
					assertEquals(floatToRawIntBits(a.heightErosion), floatToRawIntBits(b.heightErosion), "erosion at " + i);
					assertEquals(floatToRawIntBits(a.sediment), floatToRawIntBits(b.sediment), "sediment at " + i);
				}
			} finally {
				context.close();
			}
		}
	}

	@Test
	void dropsStartingOnLockedGroundStillReachTheOpenEdge() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.filters().erosion = new FilterSettings.Erosion(31, 23, 0.73F, 1.07F, 0.34F, 0.0F);
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 0, 1, null);
		try {
			var size = Size.blocks(2, 0);
			var expected = new DropletWitness.Copy(size);
			var actual = new DropletWitness.Copy(size);
			for (int i = 0; i < size.arraySize(); i++) {
				int x = i % size.total();
				var cell = expected.getBacking()[i];
				cell.height = 0.75F - x / 512.0F;
				cell.terrain = TerrainType.FLATS;
				// No start can be on the last column. Only a brush can erode it.
				cell.erosionMask = x != size.total() - 1;
			}
			actual.load(expected);
			Erosion.factory(context).apply(size.total()).apply(expected, 0, 0, 31);
			PackedErosion.factory(context, null).apply(size.total()).apply(actual, 0, 0, 31);
			assertTrue(Arrays.stream(expected.getBacking()).anyMatch(c -> !c.erosionMask && c.heightErosion < 0));
			for (int i = 0; i < size.arraySize(); i++) {
				var a = expected.getBacking()[i];
				var b = actual.getBacking()[i];
				assertEquals(floatToRawIntBits(a.height), floatToRawIntBits(b.height));
				assertEquals(floatToRawIntBits(a.heightErosion), floatToRawIntBits(b.heightErosion));
				assertEquals(floatToRawIntBits(a.sediment), floatToRawIntBits(b.sediment));
			}
		} finally {
			context.close();
		}
	}
}
