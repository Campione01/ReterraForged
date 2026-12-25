package raccoonman.reterraforged.world.worldgen.densityfunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;

import org.junit.jupiter.api.Test;

import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The samplers of a noise chunk remember what they read in its own chunk: every field and column must keep its own value. */
class CacheChunkTest {
	private static final int CHUNK_Z = -7;

	@Test
	void everyColumnBesideTheChunkIsReadAsBySamplersThatRememberNothing() {
		TestContexts.bootstrapMinecraft();
		var context = TestContexts.cached(42);
		try {
			int chunkX = 3, minX = chunkX << 4, minZ = CHUNK_Z << 4;
			var chunk = context.cache.provideAtChunk(chunkX, CHUNK_Z).getChunkReader(chunkX, CHUNK_Z);
			var shared = new CellSampler.Cache2d();
			var fields = Arrays.stream(CellSampler.Field.values()).map(field -> new CellSampler(() -> context.lookup, field)).toList();
			var samplers = fields.stream().map(field -> field.new CacheChunk(chunk, shared, chunkX, CHUNK_Z)).toList();
			var heights = new HashSet<Double>();
			for (int i = 0; i < 34; i++) {
				var column = i < 17 ? new DensityFunction.SinglePointContext(minX + 16, 64, minZ + i) : new DensityFunction.SinglePointContext(minX - 1, 64, minZ + i - 17);
				// Twice in a row, as noise reads one column at several heights.
				for (int time = 1; time <= 2; time++) {
					for (int field = 0; field < fields.size(); field++) {
						assertEquals(fields.get(field).new CacheChunk(chunk, null, chunkX, CHUNK_Z).compute(column), samplers.get(field).compute(column),
							fields.get(field).field() + " at " + column + ", time " + time);
					}
				}
				heights.add(samplers.get(CellSampler.Field.HEIGHT.ordinal()).compute(column));
			}
			assertTrue(heights.size() > 25, "columns that are alike would hide a mix-up: " + heights.size());
		} finally {
			context.close();
		}
	}

	@Test
	void everyFieldOfEveryColumnIsThatOfTheTile() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		// Three fields look at more of the cell then.
		preset.fakeWaterBiomes().enableFakeWaterBiomes = true;
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true);
		try {
			var heightmap = context.generator.getHeightmap();
			var fields = CellSampler.Field.values();
			var shared = new CellSampler.Cache2d();
			for (int chunkX : new int[] { 3, 4, 3 }) {
				var chunk = context.cache.provideAtChunk(chunkX, CHUNK_Z).getChunkReader(chunkX, CHUNK_Z);
				var samplers = Arrays.stream(fields)
					.map(field -> new CellSampler(() -> context.lookup, field).new CacheChunk(chunk, shared, chunkX, CHUNK_Z)).toList();
				var heights = new HashSet<Float>();
				// The second time everything is remembered.
				for (int time = 1; time <= 2; time++) {
					for (int column = 0; column < 256; column++) {
						int x = (chunkX << 4) + (column & 15), z = (CHUNK_Z << 4) + (column >> 4);
						var point = new DensityFunction.SinglePointContext(x, 64, z);
						heights.add(chunk.getHeight(x, z));
						for (int i = 0; i < fields.length; i++) {
							assertEquals((double) fields[i].read(chunk.getCell(x, z), heightmap), samplers.get(i).compute(point),
								fields[i] + " at " + x + "," + z + ", time " + time);
						}
					}
				}
				assertTrue(heights.size() > 200, "columns that are alike would hide a mix-up: " + heights.size());
			}
		} finally {
			context.close();
		}
	}
}
