package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import net.minecraft.world.level.ChunkPos;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;

/** Cells of finished tiles in tests: a reader gets a cell of its own, so tests compare values, and they choose them before a tile is published. */
public final class TestTiles {
	static final List<Field> CELL_FIELDS = Arrays.stream(Cell.class.getDeclaredFields()).filter(field -> !Modifier.isStatic(field.getModifiers())).toList();

	private TestTiles() {}

	/** Replaces the still unused tile cache of a context without an overlay by one that changes each tile after its filters. */
	public static void edit(GeneratorContext context, Consumer<Tile> change) {
		context.cache.close();
		context.cache = new TileCache(TestContexts.TILE_SIZE, true, new TileGenerator(context.generator.getHeightmap(), new WorldFilters(context),
				TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT) {
			@Override
			public CompletableFuture<Tile> generate(int tileX, int tileZ) {
				return super.generate(tileX, tileZ).thenApply(tile -> {
					change.accept(tile);
					return tile;
				});
			}
		});
		context.lookup = new WorldLookup(context);
	}

	/** The chunks that may read a tile, the one in its middle last: that chunk reads no other tile. */
	public static List<ChunkPos> readers(int tileX, int tileZ) {
		int side = 1 << TestContexts.TILE_SIZE, firstX = tileX * side, firstZ = tileZ * side;
		var middle = new ChunkPos(firstX + TileCache.READS_WEST_CHUNKS, firstZ + TileCache.READS_NORTH_SOUTH_CHUNKS);
		List<ChunkPos> readers = new ArrayList<>();
		for (int z = firstZ - TileCache.READS_NORTH_SOUTH_CHUNKS; z < firstZ + side + TileCache.READS_NORTH_SOUTH_CHUNKS; z++) {
			for (int x = firstX - TileCache.READS_EAST_CHUNKS; x < firstX + side + TileCache.READS_WEST_CHUNKS; x++) {
				if (x != middle.x || z != middle.z) readers.add(new ChunkPos(x, z));
			}
		}
		readers.add(middle);
		return readers;
	}

	/** Reports all chunks that may read a tile as done, so that the tile leaves the cache as it does in a world. */
	public static void finishReaders(TileCache cache, int tileX, int tileZ) {
		for (ChunkPos chunk : readers(tileX, tileZ)) cache.dropAtChunk(chunk.x, chunk.z);
	}

	/** The same numbers bit for bit and the same objects in every field. */
	public static void assertSameValues(Cell expected, Cell actual, String where) {
		try {
			for (Field field : CELL_FIELDS) {
				Object a = field.get(expected), b = field.get(actual);
				if (field.getType() == float.class) assertSameBits((float) a, (float) b, where + " " + field.getName());
				else if (field.getType().isPrimitive()) assertEquals(a, b, where + " " + field.getName());
				else assertSame(a, b, where + " " + field.getName());
			}
		} catch (IllegalAccessException impossible) {
			throw new AssertionError(impossible);
		}
	}

	static void assertSameBits(float expected, float actual, String where) {
		assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual), where);
	}
}
