package raccoonman.reterraforged.world.worldgen.biome.territory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;

public class BankGridsTest {
	private static final Size SIZE = Size.make(128, 32);
	private static final Heightmap MAP = BiomeSiteTest.MAP;
	private static final FluvialOverlay OVERLAY = new FluvialOverlay() {
		@Override public boolean owns(float x, float z) { return true; }
		@Override public void mark(Cell c, float x, float z) {}
		@Override public boolean compose(Cell c, float x, float z) { return false; }
	};

	private static Cell ground(boolean river) {
		Cell cell = new Cell();
		cell.height = MAP.levels().water(river ? 3 : 7);
		cell.terrain = river ? TerrainType.RIVER : TerrainType.HILLS;
		cell.continentEdge = .7F;
		cell.erosion = .2F;
		cell.moisture = -.6F;
		if (river) {
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialWaterLevel = MAP.levels().water(6);
		}
		return cell;
	}

	/** Both callers use the same owner. Only the first patch has a slow point. */
	public static Callable<Site> sharedGrid(FluvialOverlay overlay, Runnable firstPoint) {
		var land = ground(false);
		var window = new BiomePatches.Window((x, z) -> {
			if (x == -32 && z == -32) firstPoint.run();
			return land;
		}, SIZE, overlay, new BankGrids(SIZE, overlay));
		return () -> window.site(MAP, 0, 0);
	}

	@Test
	void twoWorkersReadEachPointOnceAndVoteAsOne() throws Exception {
		Cell wet = ground(true), land = ground(false);
		CellLookup river = (x, z) -> x >= -44 && x <= -24 ? wet : land;
		var reference = BiomePatches.read(MAP, river, -32, -32, 48, 8, null);
		assertEquals(Site.GREEN_STRIP, reference.site(8, 8));
		var first = new CountDownLatch(1);
		var second = new CountDownLatch(1);
		var reads = new AtomicInteger();
		var window = new BiomePatches.Window((x, z) -> {
			int n = reads.incrementAndGet();
			if (n == 1) {
				first.countDown();
				try {
					assertTrue(TestDeadlines.await(second, 5, TimeUnit.SECONDS));
				} catch (InterruptedException e) {
					throw new AssertionError(e);
				}
			} else if (n == 2) second.countDown();
			return river.lookup(x, z);
		}, SIZE, OVERLAY, new BankGrids(SIZE, OVERLAY));
		try (var workers = Executors.newFixedThreadPool(2)) {
			var left = workers.submit(() -> window.site(MAP, 0, 0));
			assertTrue(TestDeadlines.await(first, 5, TimeUnit.SECONDS));
			var right = workers.submit(() -> window.site(MAP, 124, 124));
			assertEquals(Site.GREEN_STRIP, TestDeadlines.get(left, 5, TimeUnit.SECONDS));
			assertEquals(Site.NONE, TestDeadlines.get(right, 5, TimeUnit.SECONDS));
		}
		for (int z = 0; z < 32; z++) {
			for (int x = 0; x < 32; x++) assertEquals(reference.site(x + 8, z + 8), window.site(MAP, x * 4, z * 4));
		}
		assertEquals(48 * 48, reads.get());
	}

	@Test
	void aDifferentLandscapeOwnerOriginOrQuartPhaseGetsItsOwnVote() {
		var other = new Heightmap(null, null, null, null, MAP.levels(), MAP.controlPoints(), 1, null, MAP.fakeWaterBiomeResolver());
		var grids = new BankGrids(SIZE, OVERLAY);
		Cell wet = ground(true), land = ground(false);
		var reads = new AtomicInteger();
		var window = new BiomePatches.Window((x, z) -> {
			reads.incrementAndGet();
			return x >= -44 && x <= -24 && (x & 3) == 0 && (z & 3) == 0 ? wet : land;
		}, SIZE, OVERLAY, grids);
		assertEquals(Site.GREEN_STRIP, window.site(MAP, 0, 0));
		assertEquals(Site.NONE, window.site(MAP, 1, 0));
		assertEquals(Site.NONE, window.site(MAP, 0, 1));
		assertEquals(Site.NONE, window.site(MAP, 128, 0));
		assertEquals(Site.GREEN_STRIP, window.site(other, 0, 0));
		assertEquals(5 * 48 * 48, reads.get());
		var dry = new BiomePatches.Window((x, z) -> land, SIZE, OVERLAY, grids);
		assertEquals(Site.NONE, dry.site(other, 0, 0));
	}

	@Test
	void closingTheContextDropsTheTileAndBankCachesEvenForALateReader() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset().forNewWorld();
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 3, 2, false, OVERLAY);
		Cell land = ground(false);
		var reads = new AtomicInteger();
		var window = context.generator.bankWindow((x, z) -> {
			reads.incrementAndGet();
			return land;
		});
		int first;
		try {
			window.site(MAP, 0, 0);
			first = reads.get();
			assertTrue(first > 0);
			window.site(MAP, 4, 0);
			assertEquals(first, reads.get());
		} finally {
			context.close();
		}
		window.site(MAP, 0, 0);
		window.site(MAP, 4, 0);
		assertEquals(3 * first, reads.get());
	}
}
