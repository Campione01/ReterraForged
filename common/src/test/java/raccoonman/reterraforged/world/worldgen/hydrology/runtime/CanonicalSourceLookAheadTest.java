package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions.FloodStage;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandGridWorkers;

/**
 * Review 2, mutant N11, which made the first touch twice as long with every test green: the sampling workers look ahead of a
 * flood by the two rings of tiles around each tile it enters. While a first touch is held at its first claimed tile, so that it
 * samples nothing itself, the production workers (the overlay's, at their priority, with a store attached) store every LAND bit
 * of the 5 by 5 tiles around the flood's first tile, including the tiles nothing but the look-ahead asks for.
 * <p>
 * The islet lies between the nodes of the 256-block grid, so the flood starts off that grid and no coarse search runs before its
 * first claim; the cell's coarse checks enter the tiles -2 to 1 each way, the ring reaches tile 2.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 180 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalSourceLookAheadTest {
	private static final String FLOOD = "first-touch";
	private static final int TILE = 32;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		LandGridWorkers.all();
	}

	/** An islet of 96 by 96 blocks around (128, 128), touching no node of the 256-block grid. */
	static boolean land(int x, int z) {
		return Math.abs(x - 128) <= 48 && Math.abs(z - 128) <= 48;
	}

	@Test
	void whileAFirstTouchHoldsItsFirstTileTheWorkersSampleTheTwoRingsOfTilesAroundIt(@TempDir Path directory) throws Exception {
		var holding = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		ExecutorService flood = Executors.newSingleThreadExecutor(task -> new Thread(task, FLOOD));
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceLookAheadTest::land)) {
			world.topology().probeFloods(stage -> {
				if (stage == FloodStage.CLAIMED_FIRST && Thread.currentThread().getName().equals(FLOOD)) {
					holding.countDown();
					try {
						assertTrue(TestDeadlines.await(release, 60, TimeUnit.SECONDS), "the first touch was never released");
					} catch (InterruptedException interrupted) {
						Thread.currentThread().interrupt();
					}
				}
			});
			var touch = flood.submit(() -> world.discover(8, 8));
			try {
				assertTrue(TestDeadlines.await(holding, 60, TimeUnit.SECONDS), "the first touch holds its first tile");
				var bits = world.topology().landBits();
				// The islet's nodes lie in tile (0, 0); the workers fill tiles -2 to 2 each way while the flood is held.
				TestDeadlines.await(() -> unknown(bits) == 0, 60, TimeUnit.SECONDS,
					"the sampling workers fill both rings around the held flood");
				assertFalse(touch.isDone(), "the flood remained held while the workers sampled");
				for (int gz = 0; gz < TILE; gz++) for (int gx = 0; gx < TILE; gx++) {
					assertEquals(land(gx * 16, gz * 16) ? 1 : 0, bits.peek(gx, gz), "the workers stored a wrong bit at " + gx + ", " + gz);
				}
			} finally {
				release.countDown();
			}
			TestDeadlines.get(touch, 60, TimeUnit.SECONDS);
			assertEquals(1, world.source.geodesicBuilds(), "the islet's region was flooded once");
		} finally {
			flood.shutdownNow();
		}
	}

	private static int unknown(raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions.LandBits bits) {
		int unknown = 0;
		for (int gz = -2 * TILE; gz < 3 * TILE; gz++) for (int gx = -2 * TILE; gx < 3 * TILE; gx++) if (bits.peek(gx, gz) < 0) unknown++;
		return unknown;
	}
}
