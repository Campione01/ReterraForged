package raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

class TileTerrainBatchTest {
	@Test
	void zoomedTileWithoutOverlayKeepsPointOrderThroughTheApron() throws ReflectiveOperationException {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 1, 3, null);
		var map = context.generator.getHeightmap();
		float x = -437.25F, z = 129.125F, zoom = 0.8123F;
		var observed = new AtomicInteger();
		WorldFilters filters = new WorldFilters(context) {
			@Override public void apply(Tile tile, boolean optional, Runnable finish) {
				// At this boundary every fill task has completed. Include all four
				// padding strips and the clipped last task along each axis.
				try (var point = originalFill(map, x, z, zoom)) {
					String expected = TileFilterWitness.composed(point);
					assertEquals(expected, TileFilterWitness.composed(tile));
					// Transpose the two output lanes directly on the generated tile.
					// Restore them before letting the normal filters consume this tile.
					var lanes = Arrays.asList(tile.getBacking());
					int south = tile.getBlockSize().total();
					Collections.swap(lanes, 1, south);
					try {
						var mismatch = assertThrows(AssertionError.class,
							() -> assertEquals(expected, TileFilterWitness.composed(tile)));
						System.out.println("TRANSPOSE_LANES " + mismatch.getMessage());
					} finally {
						Collections.swap(lanes, 1, south);
					}
				}
				observed.incrementAndGet();
				super.apply(tile, optional, finish);
			}
		};
		var generator = new TileGenerator(map, filters, 1, 1, 3);
		try (var workers = Executors.newFixedThreadPool(2)) {
			generator.setExecutor(workers);
			try (var tile = generator.generateZoomed(x, z, zoom, false).join()) {
				assertEquals(1, observed.get());
				TileFilterWitness.assertTerrainPath(generator, true);
			}
		} finally {
			filters.close();
			context.close();
		}
	}

	private static Tile originalFill(Heightmap map, float centerX, float centerZ, float zoom) {
		Size blocks = Size.blocks(1, 1), chunks = Size.chunks(1, 1);
		float tx = centerX - blocks.size() * zoom / 2, tz = centerZ - blocks.size() * zoom / 2;
		Cell[] cells = new Cell[blocks.arraySize()];
		Arrays.setAll(cells, i -> new Cell());
		for (int cz = 0; cz < chunks.total(); cz++) {
			for (int cx = 0; cx < chunks.total(); cx++) {
				Rivermap rivers = null;
				for (int dz = 0; dz < 16; dz++) {
					for (int dx = 0; dx < 16; dx++) {
						int col = 16 * cx + dx, row = 16 * cz + dz;
						float wx = (col - blocks.border()) * zoom + tx;
						float wz = (row - blocks.border()) * zoom + tz;
						Cell cell = cells[blocks.indexOf(col, row)];
						map.applyTerrainForFilters(cell, wx, wz);
						rivers = Rivermap.get(cell, rivers, map);
						map.applyRivers(cell, wx, wz, rivers);
						map.applyClimate(cell, wx, wz, true);
					}
				}
			}
		}
		return new Tile(0, 0, 1, 1, blocks, chunks, new SimpleResource<>(cells, ignored -> {}),
			new SimpleResource<>(new Tile.Chunk[chunks.arraySize()], ignored -> {}));
	}
}
