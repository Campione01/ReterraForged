package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;

class PhacelleErosionTest {
	private static final long SEED = -2745774270224659895L;
	private static final Levels LEVELS = new Levels(256, 63);

	// PR f7410a004b148aa4ce6706d44bfaad57e88c519d, raw float bits from the original filter before smoothing.
	@Test
	void signedHeightAndDeposit() {
		var map = new Grid(-128);
		filter().apply(map, 0, 0, 1);
		check(map.getCellRaw(21, 70), 0x3f077252, 0xbb0dae1a, 0x3d67d7d9);
		check(map.getCellRaw(52, 70), 0x3f263759, 0xbb48a6ee, 0x3e9012c0);
		check(map.getCellRaw(79, 70), 0x3f427d4d, 0x3afa9988, 0x3ef64565);
		check(map.getCellRaw(116, 70), 0x3f6775ba, 0x3aeb74c3, 0x3f44583c);
		check(map.getCellRaw(143, 70), 0x3f80ef2e, 0xba069175, 0x3f73f204);
	}

	private static void check(Cell cell, int height, int change, int deposit) {
		assertEquals(height, Float.floatToRawIntBits(cell.height));
		assertEquals(change, Float.floatToRawIntBits(cell.heightErosion));
		assertEquals(deposit, Float.floatToRawIntBits(cell.sediment));
	}

	private static PhacelleErosion filter() {
		return new PhacelleErosion(PhacelleErosion.seedForWorld(SEED), 160, LEVELS, new FilterSettings.Phacelle(), null);
	}

	@Test
	void highOctavesKeepLocalDistancesBeyondSignedHashCoordinates() {
		var settings = new FilterSettings.Phacelle();
		settings.scale = settings.phacelleScale = 0.01F;
		settings.lacunarity = 5;
		settings.octaves = 8;
		settings.phacelleNormalization = 1;
		var map = new Grid(1024);
		for (int i = 0; i < map.cells.length; i++) map.cells[i].height = (80 + i % 160 + i / 160 * 0.5F) / 256;
		new PhacelleErosion(PhacelleErosion.seedForWorld(SEED), 160, LEVELS, settings, null).apply(map, 0, 0, 1);
		var centre = map.getCellRaw(16, 70);
		assertTrue(Float.isFinite(centre.heightErosion) && centre.heightErosion != 0, "x=1024 still receives the slope change");

		float[] local = new float[4], far = new float[4];
		PhacelleErosion.samplePhacelleNoise(0.375, -0.125, 1, 0, 0.01F, 0.5F, 1, 42, local);
		PhacelleErosion.samplePhacelleNoise(0x1p32 + 0.375, -0x1p32 - 0.125, 1, 0, 0.01F, 0.5F, 1, 42, far);
		assertArrayEquals(local, far);
	}

	@Test
	void adjacentTilesAgreeAcrossTheirCommonEdge() {
		var left = new Grid(-128);
		var right = new Grid(0);
		var filter = filter();
		var smooth = Smoothing.make(new FilterSettings.Smoothing(2, 1.8F, 0.9F), LEVELS);
		filter.applyTile(right, smooth, 2);
		filter.applyTile(left, smooth, 2);
		for (int z = 16; z < 144; z++) {
			for (int x = 9; x < 23; x++) {
				Cell a = left.getCellRaw(x + 128, z);
				check(right.getCellRaw(x, z), Float.floatToRawIntBits(a.height), Float.floatToRawIntBits(a.heightErosion),
					Float.floatToRawIntBits(a.sediment));
			}
		}
	}

	private static final class Grid implements Filterable {
		final int left;
		final Size size = Size.blocks(3, 1);
		final Cell[] cells = new Cell[size.arraySize()];

		Grid(int left) {
			this.left = left;
			for (int i = 0; i < cells.length; i++) {
				Cell c = cells[i] = new Cell();
				c.terrain = TerrainType.FLATS;
				c.height = (80 + i % 160 + left + 128 + i / 160 * 0.5F) / 256;
			}
		}

		public int getBlockX() { return left; }
		public int getBlockZ() { return 256; }
		public Size getBlockSize() { return size; }
		public Cell[] getBacking() { return cells; }
		public Cell getCellRaw(int x, int z) { return cells[size.indexOf(x, z)]; }
	}
}
