package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.concurrent.Resource;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/** The editor renders a single quick terrain frame and does not build a filtered follow-up frame. */
class PreviewTerrainGeneratorTest {
	private static final long SEED = 42L;

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void quickPreviewGeneratesOneUnfilteredFrame() {
		GeneratorContext context = context();
		try {
			int[] center = continentCenter(context);
			Tile tile = PreviewTerrainGenerator.generateRaw(context, 1, 0, center[0], center[1], 1.0F,
				Runnable::run, () -> true).join();
			try {
				assertEquals(0, context.generator.getHeightmap().filteredTerrain().cachedTiles(),
					"the quick preview does not build Phacelle or smoothing tiles");
				assertTrue(Float.isFinite(tile.lookup(16, 16).height), "the quick preview contains terrain");
			} finally {
				tile.close();
			}
		} finally {
			context.close();
		}
	}

	@Test
	void supersededGenerationStopsAndFailsWithCancellation() {
		GeneratorContext context = context();
		try {
			AtomicBoolean current = new AtomicBoolean(false);
			CompletableFuture<Tile> raw = PreviewTerrainGenerator.generateRaw(context, 1, 0, 0, 0, 1.0F, Runnable::run, current::get);
			RuntimeException failure = assertThrows(RuntimeException.class, raw::join);
			assertTrue(failure instanceof CancellationException || failure.getCause() instanceof CancellationException,
				"a superseded quick preview fails with cancellation: " + failure);
		} finally {
			context.close();
		}
	}

	@Test
	void cancelledMarksReleaseTheGeneratedTile() {
		Size blocks = Size.blocks(1, 0);
		Size chunks = Size.chunks(1, 0);
		Cell[] cells = new Cell[blocks.arraySize()];
		for (int i = 0; i < cells.length; i++) cells[i] = new Cell();
		Tile.Chunk[] chunkArray = new Tile.Chunk[chunks.arraySize()];
		AtomicBoolean cellsClosed = new AtomicBoolean();
		AtomicBoolean chunksClosed = new AtomicBoolean();
		Tile tile = new Tile(0, 0, 1, 0, blocks, chunks, tracked(cells, cellsClosed), tracked(chunkArray, chunksClosed));
		assertThrows(CancellationException.class,
			() -> PreviewTerrainGenerator.marked(tile, null, 0.0F, 0.0F, 1.0F, 4, () -> false));
		assertTrue(cellsClosed.get(), "a superseded mark step returns the tile's cells to the pool");
		assertTrue(chunksClosed.get(), "a superseded mark step returns the tile's chunks to the pool");
	}

	private static <T> Resource<T> tracked(T value, AtomicBoolean closed) {
		return new Resource<>() {
			@Override public T get() { return value; }
			@Override public boolean isOpen() { return !closed.get(); }
			@Override public void close() { closed.set(true); }
		};
	}

	private static GeneratorContext context() {
		Preset preset = TestContexts.preset();
		return PresetEditorPage.makePreviewContext(preset, TestContexts.noise(preset), SEED, 1, 2, Runnable::run, null);
	}

	private static int[] continentCenter(GeneratorContext context) {
		long center = context.generator.getHeightmap().continent().getNearestCenter(0.0F, 0.0F);
		return new int[] { PosUtil.unpackLeft(center), PosUtil.unpackRight(center) };
	}
}
