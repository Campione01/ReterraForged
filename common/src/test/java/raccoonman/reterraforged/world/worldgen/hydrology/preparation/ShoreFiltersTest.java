package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static java.lang.Float.floatToRawIntBits;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Erosion;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.PackedErosion;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;

class ShoreFiltersTest {
	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void placementCallbackCancelsBetweenShoreRowsWithoutInterruptingTheWorker() {
		var preset = TestContexts.preset();
		preset.filters().erosion.dropletsPerChunk = 1;
		var context = CanonicalWorldFixture.context(preset, 0, (x, z) -> true, new AtomicInteger());
		var shore = new ShoreFilters(context);
		try {
			var generator = new TileGenerator(context.generator.getHeightmap(), shore, 1, 1, 1);
			var placement = new FluvialOverlay() {
				@Override public boolean owns(float x, float z) { return true; }
				@Override public void mark(Cell cell, float x, float z) {}
				@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
			};
			var cancelled = new CancellationException("cancel during erosion");
			var checks = new AtomicInteger();
			Runnable check = () -> {
				// Start, one terrain batch, filter entry, then three rows in the same iteration.
				if (checks.incrementAndGet() == 6) throw cancelled;
			};
			assertSame(cancelled, assertThrows(CancellationException.class,
				() -> generator.generatePlacementBase(0, 0, placement, check).close()));
		} finally {
			shore.close();
			context.close();
		}
	}

	@Test
	void interruptedWorkerAbandonsErosionBeforeCopyingBack() {
		var preset = TestContexts.preset();
		preset.filters().erosion.dropletsPerChunk = 2;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), -73, 1, 1, 1, null);
		var shore = new ShoreFilters(context);
		try (var map = tile(context.levels, 0, 0, 1, 1)) {
			try {
				Thread.currentThread().interrupt();
				assertThrows(CancellationException.class, () -> shore.apply(map, true));
				assertTrue(Thread.currentThread().isInterrupted());
			} finally {
				Thread.interrupted();
			}
		} finally {
			shore.close();
			context.close();
		}
	}

	@Test
	void cancelledPlacementDiscardsPartialDropsAndClearsTheCallbackForReuse() {
		var preset = TestContexts.preset();
		preset.filters().erosion = new FilterSettings.Erosion(31, 23, 0.73F, 1.07F, 0.34F, 0.19F);
		preset.filters().smoothing.iterations = 0;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), -73, 1, 1, 1, null);
		var shore = new ShoreFilters(context);
		var nativeFilters = new WorldFilters(context);
		try (var reference = tile(context.levels, -3, 4, 1, 1);
				var actual = tile(context.levels, -3, 4, 1, 1)) {
			int side = actual.getBlockSize().total();
			int completed = 15;
			int cancelAt = completed * (side >> 4) + 1;
			var rows = new AtomicInteger();
			var cancelled = new CancellationException("cancel after partial erosion");
			assertSame(cancelled, assertThrows(CancellationException.class, () ->
				shore.applyPlacement(actual, () -> { throw new AssertionError("terrain finished"); }, null, () -> {
					if (rows.incrementAndGet() == cancelAt) throw cancelled;
				})));
			compareCellBits(reference, actual);

			// The completed iterations would already have changed both lanes if copied back.
			Erosion.factory(context).apply(side).apply(reference, -3, 4, completed);
			assertErosionAndDeposition(reference);
			// Same padded side, different input. Ordinary apply must not invoke the old callback.
			compare(nativeFilters, shore, context.levels, 5, -6, 2, 0);
			assertEquals(cancelAt, rows.get());
		} finally {
			shore.close();
			nativeFilters.close();
			context.close();
		}
	}

	@Test
	void overlappingTilesNeverSharePartiallyErodedHeights() {
		var preset = TestContexts.preset();
		preset.filters().erosion = new FilterSettings.Erosion(31, 23, 0.73F, 1.07F, 0.34F, 0.19F);
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), -73, 1, 1, 1, null);
		try (var expected = tile(context.levels, -3, 4, 1, 1);
				var outer = tile(context.levels, -3, 4, 1, 1);
				var inner = tile(context.levels, 5, -6, 2, 0)) {
			int side = outer.getBlockSize().total();
			Erosion.factory(context).apply(side).apply(expected, -3, 4, 31);
			// Force a second borrow after one row, without depending on thread scheduling.
			var rows = new AtomicInteger();
			var pass = new AtomicReference<PackedErosion>();
			pass.set(PackedErosion.factory(context, () -> {
				if (rows.incrementAndGet() == 2) pass.get().apply(inner, 5, -6, 31);
			}).apply(side));
			pass.get().apply(outer, -3, 4, 31);
			assertEquals(2 * 31 * (side >> 4), rows.get());
			compareCells(expected, outer);
		} finally {
			context.close();
		}
	}

	@Test
	void concurrentWorkersIsolatePackedDropsAndLeaveTheFilterReusable() throws Exception {
		var preset = TestContexts.preset();
		preset.filters().erosion = new FilterSettings.Erosion(31, 23, 0.73F, 1.07F, 0.34F, 0.19F);
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), -73, 1, 1, 1, null);
		try (var expectedFirst = tile(context.levels, -3, 4, 1, 1);
				var first = tile(context.levels, -3, 4, 1, 1);
				var expectedSecond = tile(context.levels, 5, -6, 2, 0);
				var second = tile(context.levels, 5, -6, 2, 0);
				var expectedReuse = tile(context.levels, 0, 0, 1, 1);
				var reuse = tile(context.levels, 0, 0, 1, 1)) {
			int side = first.getBlockSize().total();
			var scalar = Erosion.factory(context).apply(side);
			var caller = Thread.currentThread();
			var firstRows = new CountDownLatch(2);
			var packed = PackedErosion.factory(context, () -> {
				if (Thread.currentThread() == caller || firstRows.getCount() == 0) return;
				// Each worker has loaded its own tile before either can start dropping.
				firstRows.countDown();
				try {
					assertTrue(TestDeadlines.await(firstRows, 5, TimeUnit.SECONDS), "both workers must enter erosion");
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError(interrupted);
				}
			}).apply(side);

			// Prime the spare so the overlapping calls exercise an existing workspace.
			packed.apply(reuse, 0, 0, 1);
			scalar.apply(expectedReuse, 0, 0, 1);
			scalar.apply(expectedFirst, -3, 4, 31);
			scalar.apply(expectedSecond, 5, -6, 31);
			try (var workers = Executors.newFixedThreadPool(2)) {
				var a = workers.submit(() -> packed.apply(first, -3, 4, 31));
				var b = workers.submit(() -> packed.apply(second, 5, -6, 31));
				TestDeadlines.get(a, 10, TimeUnit.SECONDS);
				TestDeadlines.get(b, 10, TimeUnit.SECONDS);
			}
			assertEquals(0, firstRows.getCount());
			compareCells(expectedFirst, first);
			compareCells(expectedSecond, second);
			packed.apply(reuse, 0, 0, 31);
			scalar.apply(expectedReuse, 0, 0, 31);
			compareCells(expectedReuse, reuse);
		} finally {
			context.close();
		}
	}

	@Test
	void matchesNativeDropsBitForBitAcrossPaddedTilesAndWorkerReuse() {
		var preset = TestContexts.preset();
		preset.filters().erosion = new FilterSettings.Erosion(31, 23, 0.73F, 1.07F, 0.34F, 0.19F);
		// Inspect the erosion output directly, before any smoothing could hide a difference.
		preset.filters().smoothing.iterations = 0;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), -73, 1, 1, 1, null);
		var nativeFilters = new WorldFilters(context);
		var shore = new ShoreFilters(context);
		try {
			// Equal padded side, different chunk origins and borders. The third tile changes stride.
			compare(nativeFilters, shore, context.levels, -3, 4, 1, 1);
			compare(nativeFilters, shore, context.levels, 5, -6, 2, 0);
			compare(nativeFilters, shore, context.levels, -1, -2, 1, 2);
		} finally {
			shore.close();
			nativeFilters.close();
			context.close();
		}
	}

	private static void compare(WorldFilters nativeFilters, ShoreFilters shore, Levels levels,
			int tileX, int tileZ, int factor, int border) {
		try (var expected = tile(levels, tileX, tileZ, factor, border);
				var actual = tile(levels, tileX, tileZ, factor, border)) {
			nativeFilters.apply(expected, true);
			shore.apply(actual, true);
			compareCells(expected, actual);
		}
	}

	private static void compareCells(Tile expected, Tile actual) {
		compareCellBits(expected, actual);
		assertErosionAndDeposition(expected);
	}

	private static void assertErosionAndDeposition(Tile expected) {
		boolean eroded = false, deposited = false;
		for (int i = 0; i < expected.getBlockSize().arraySize(); i++) {
			Cell a = expected.getBacking()[i];
			eroded |= a.heightErosion < 0;
			deposited |= a.sediment > 0;
		}
		assertTrue(eroded && deposited, "the native filter must exercise both updates");
	}

	private static void compareCellBits(Tile expected, Tile actual) {
		for (int i = 0; i < expected.getBlockSize().arraySize(); i++) {
			Cell a = expected.getBacking()[i], b = actual.getBacking()[i];
			assertEquals(floatToRawIntBits(a.height), floatToRawIntBits(b.height), "height at " + i);
			assertEquals(floatToRawIntBits(a.heightErosion), floatToRawIntBits(b.heightErosion), "erosion at " + i);
			assertEquals(floatToRawIntBits(a.sediment), floatToRawIntBits(b.sediment), "sediment at " + i);
			assertEquals(a.erosionMask, b.erosionMask, "erosion mask at " + i);
			assertEquals(floatToRawIntBits(a.riverMask), floatToRawIntBits(b.riverMask), "river mask at " + i);
		}
	}

	private static Tile tile(Levels levels, int tileX, int tileZ, int factor, int border) {
		var blocks = Size.blocks(factor, border);
		var chunks = Size.chunks(factor, border);
		var cells = new Cell[blocks.arraySize()];
		for (int i = 0; i < cells.length; i++) {
			int x = i % blocks.total() + tileX, z = i / blocks.total() + tileZ;
			int value = Math.floorMod(17 * x + 23 * z + 31 * x * z, 79);
			Cell cell = cells[i] = new Cell();
			cell.height = levels.ground(value % 43 - 7);
			cell.heightErosion = value % 3 == 0 ? 0.001F : -0.0F;
			cell.sediment = value % 5 == 0 ? -0.001F : 0.0F;
			cell.erosionMask = value % 13 == 0;
			cell.terrain = value % 2 == 0 ? TerrainType.BADLANDS : TerrainType.FLATS;
			cell.terrainRegionEdge = value % 19 / 100.0F;
			cell.riverMask = value % 17 / 100.0F;
		}
		return new Tile(tileX, tileZ, factor, border, blocks, chunks, new SimpleResource<>(cells, ignored -> {}),
			new SimpleResource<>(new Tile.Chunk[chunks.arraySize()], ignored -> {}));
	}
}
