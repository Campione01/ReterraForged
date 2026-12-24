package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.concurrent.pool.ArrayPool;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;

class TileGenerationFailureTest {

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aFailedWorldTileBatchAllowsAnotherWorkerSampleAndRecyclesItsTile() throws Exception {
		assertWorkerFailureCleanup(false);
	}

	@Test
	void aFailedZoomedTileBatchAllowsAnotherWorkerSampleAndRecyclesItsTile() throws Exception {
		assertWorkerFailureCleanup(true);
	}

	private static void assertWorkerFailureCleanup(boolean zoomed) throws Exception {
		IllegalStateException fault = new IllegalStateException("tile worker failed");
		AtomicReference<Cell> first = new AtomicReference<>();
		FluvialOverlay overlay = new FluvialOverlay() {
			@Override
			public boolean owns(float x, float z) {
				return true;
			}

			@Override
			public void mark(Cell cell, float x, float z) {
				if (first.compareAndSet(null, cell)) {
					cell.height = 100.0F;
					throw fault;
				}
			}

			@Override
			public boolean compose(Cell cell, float x, float z) {
				return false;
			}
		};
		GeneratorContext context = context(1, overlay);
		try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
			context.generator.setExecutor(worker);
			WorldLookup lookup = new WorldLookup(context) {
				@Override
				public boolean applyCell(Cell cell, int x, int z, boolean load, boolean climate) {
					cell.height = first.get() == null ? 0.25F : 0.75F;
					cell.terrain = TerrainType.ISLAND_BEACH;
					return false;
				}
			};
			var sampler = new CellSampler(() -> lookup, CellSampler.Field.HEIGHT);
			assertEquals(0.25D, TestDeadlines.get(worker.submit(() -> sampler.compute(new SinglePointContext(0, 64, 0))), 30, TimeUnit.SECONDS));
			CompletableFuture<Tile> failed = generate(context.generator, zoomed);
			assertSame(fault, assertThrows(CompletionException.class, failed::join).getCause());
			// Another position: the first one keeps its sample.
			assertEquals(0.75D, TestDeadlines.get(worker.submit(() -> sampler.compute(new SinglePointContext(64, 64, 0))), 30, TimeUnit.SECONDS));
			assertEquals(0.0F, first.get().height);
			try (Tile retry = generate(context.generator, zoomed).join()) {
				assertSame(first.get(), retry.getBacking()[0]);
			}
		} finally {
			context.close();
		}
	}

	@Test
	void submissionFailureRecyclesOnlyAfterAnAdmittedBatchSettles() throws Exception {
		GeneratorContext context = context(2, null);
		try {
			TileGenerator generator = context.generator;
			ArrayDeque<Runnable> accepted = new ArrayDeque<>();
			RejectedExecutionException fault = new RejectedExecutionException("second batch rejected");
			generator.setExecutor(command -> {
				if (!accepted.isEmpty()) {
					throw fault;
				}
				accepted.add(command);
			});
			assertSame(fault, assertThrows(RejectedExecutionException.class, () -> generator.generate(1, -1)));
			assertPoolSizes(generator, 0);
			accepted.remove().run();
			assertPoolSizes(generator, 1);
			generator.setExecutor(Runnable::run);
			try (Tile retry = generator.generate(1, -1).join()) {
				assertEquals(1, retry.getX());
				assertEquals(-1, retry.getZ());
				assertPoolSizes(generator, 0);
			}
		} finally {
			context.close();
		}
	}

	@Test
	void filterFailureResetsTheUnpublishedTileForRetry() throws Exception {
		GeneratorContext context = context(2, null);
		IllegalStateException fault = new IllegalStateException("tile filter failed");
		AtomicReference<Cell[]> first = new AtomicReference<>();
		WorldFilters filters = new WorldFilters(context) {
			@Override
			public void apply(Tile tile, boolean optionalFilters, Runnable finishTerrain) {
				if (first.compareAndSet(null, tile.getBacking())) {
					tile.getBacking()[0].height = 100.0F;
					throw fault;
				}
				super.apply(tile, optionalFilters, finishTerrain);
			}
		};
		TileGenerator generator = new TileGenerator(context.generator.getHeightmap(), filters, 1, 1, 2);
		generator.setExecutor(Runnable::run);
		try {
			assertSame(fault, assertThrows(CompletionException.class, () -> generator.generate(1, -1).join()).getCause());
			assertEquals(0.0F, first.get()[0].height);
			assertPoolSizes(generator, 1);
			try (Tile retry = generator.generate(1, -1).join()) {
				assertSame(first.get(), retry.getBacking());
				assertPoolSizes(generator, 0);
			}
		} finally {
			filters.close();
			context.close();
		}
	}

	private static GeneratorContext context(int batches, FluvialOverlay overlay) {
		var preset = TestContexts.preset();
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 1, batches, overlay);
	}

	private static CompletableFuture<Tile> generate(TileGenerator generator, boolean zoomed) {
		return zoomed ? generator.generateZoomed(0.0F, 0.0F, 2.0F, false) : generator.generate(1, -1);
	}

	private static void assertPoolSizes(TileGenerator generator, int expected) throws Exception {
		for (String name : new String[] { "cellPool", "chunkPool" }) {
			Object pool = TileCacheFixtures.field(TileGenerator.class, name).get(generator);
			AtomicInteger size = (AtomicInteger) TileCacheFixtures.field(ArrayPool.class, "poolSize").get(pool);
			assertEquals(expected, size.get(), name);
		}
	}
}
