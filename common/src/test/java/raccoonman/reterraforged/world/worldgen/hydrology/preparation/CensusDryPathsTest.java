package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;

import org.junit.jupiter.api.Test;

class CensusDryPathsTest {
	private static final int MARGIN = CensusDryPaths.MARGIN;

	@Test
	void everyColumnAnswersAsItsTwoWalkedPaths() {
		var random = new Random(41);
		var paths = new CensusDryPaths();
		int dry = 0, wet = 0, anchors = 0;
		for (int round = 0; round < 1_500; round++) {
			int x0 = random.nextInt(-80, 80), z0 = random.nextInt(-80, 80);
			int x1 = x0 + 1 + random.nextInt(32), z1 = z0 + 1 + random.nextInt(32);
			if (round % 3 == 0) { x1 = x0 + 32; z1 = z0 + 32; }
			// From no hole at all to one column in ten, and now and then an end of the observed band.
			for (int j = 0; j < paths.land.length; j++) paths.land[j] = (1L << 48) - 1;
			for (int hole = random.nextInt(4) * random.nextInt(60); hole > 0; hole--) {
				paths.land[random.nextInt(48)] &= ~(1L << random.nextInt(48));
			}
			if (round % 5 == 0) for (int j = round % 12; j >= 0; j--) paths.land[j] = 0;
			if (round % 7 == 0) for (int j = 0; j < 48; j++) paths.land[j] &= -1L << 9;
			paths.trace(x0, z0, x1, z1);
			for (int z = z0; z < z1; z++) {
				for (int x = x0; x < x1; x++) {
					if (!land(paths, x - x0, z - z0)) continue;
					int sx = NativeAdaptiveTerrain.aligned(x) - x0, sz = NativeAdaptiveTerrain.aligned(z) - z0;
					boolean expected = walk(paths, x - x0, z - z0, sx, sz, true) || walk(paths, x - x0, z - z0, sx, sz, false);
					assertEquals(expected, (paths.dry[z - z0] >>> (x - x0) & 1) != 0,
						"round " + round + ", column " + (x - x0) + ", " + (z - z0) + " to " + sx + ", " + sz);
					if (expected) dry++;
					else wet++;
					if (sx == x - x0 && sz == z - z0) anchors++;
				}
			}
		}
		assertTrue(dry > 100_000 && wet > 10_000 && anchors > 1_000, dry + " dry, " + wet + " wet, " + anchors + " anchors");
	}

	@Test
	void columnsBeyondTheLastAnchorOfTheWorldStayOpen() {
		var paths = new CensusDryPaths();
		int x1 = Integer.MAX_VALUE, x0 = x1 - 31, last = NativeAdaptiveTerrain.aligned(x1 - 1);
		assertTrue(x1 - 1 - last > MARGIN, "no anchor within half a spacing");
		for (int j = 0; j < paths.land.length; j++) paths.land[j] = -1L;
		paths.land[MARGIN + 20] &= ~(1L << MARGIN + 3);
		paths.trace(x0, 0, x1, 32);
		assertNotEquals(0, paths.dry[0] >>> (last + MARGIN - x0) & 1);
		for (int x = last + MARGIN + 1; x < x1; x++) assertEquals(0, paths.dry[0] >>> (x - x0) & 1, "column " + x);
	}

	private static boolean land(CensusDryPaths paths, int col, int row) {
		return (paths.land[row + MARGIN] >>> (col + MARGIN) & 1) != 0;
	}

	/** Neither end is looked at. */
	private static boolean walk(CensusDryPaths paths, int x, int z, int sx, int sz, boolean xFirst) {
		while (x != sx || z != sz) {
			if (x != sx && (xFirst || z == sz)) x += Integer.compare(sx, x);
			else z += Integer.compare(sz, z);
			if ((x != sx || z != sz) && !land(paths, x, z)) return false;
		}
		return true;
	}
}
