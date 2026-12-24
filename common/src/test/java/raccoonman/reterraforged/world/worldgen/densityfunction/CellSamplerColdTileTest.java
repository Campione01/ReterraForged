package raccoonman.reterraforged.world.worldgen.densityfunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.world.level.biome.OverworldBiomeBuilder;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlacement;

/** The cold-search regression from SamplerBlockMatrixTest, without an external island or report directory. */
class CellSamplerColdTileTest {
	@Test
	void neighbouringChunksAgreeAtAnOffGridAquiferCentre() {
		TestContexts.bootstrapMinecraft();
		var context = TestContexts.cached(42);
		try {
			// Put the two cells on opposite sides of vanilla's deep-dark threshold.
			TestTiles.edit(context, edited -> {
				if (edited.getX() != 0 || edited.getZ() != 0) return;
				edited.lookup(16, 4).terrain = TerrainType.MOUNTAINS_1;
				edited.lookup(16, 4).erosion = -0.20F;
				edited.lookup(17, 5).terrain = TerrainType.MOUNTAINS_1;
				edited.lookup(17, 5).erosion = -0.25F;
			});
			var tile = context.cache.provideAtChunk(0, 0);
			var erosion = new CellSampler(() -> context.lookup, CellSampler.Field.EROSION);
			var owner = erosion.new CacheChunk(tile.getChunkReader(1, 0), null, 1, 0);
			var neighbour = erosion.new CacheChunk(tile.getChunkReader(0, 0), null, 0, 0);
			var climate = erosion.new CacheChunk(null, FluvialWaterPlacement.tileCells(), 0, 0);
			var depth = DensityFunctions.constant(1.0D);
			var quart = new DensityFunction.SinglePointContext(16, -36, 4);
			var centre = new DensityFunction.SinglePointContext(17, -36, 5);

			assertTrue(OverworldBiomeBuilder.isDeepDarkRegion(owner, depth, centre));
			assertFalse(OverworldBiomeBuilder.isDeepDarkRegion(neighbour, depth, quart));
			assertTrue(OverworldBiomeBuilder.isDeepDarkRegion(neighbour, depth, centre));
			assertFalse(OverworldBiomeBuilder.isDeepDarkRegion(climate, depth, centre));
		} finally {
			context.close();
		}
	}

	@Test
	void generationAfterSearchAcquiresTheFilteredTile() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		// No hydrology overrides. Both paths still use the real seeded terrain and tile filters.
		var overlay = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return false; }
			@Override public void mark(Cell cell, float x, float z) {}
			@Override public boolean compose(Cell cell, float x, float z) { return false; }
		};
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42,
			TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		try {
			var local = context.cache.provideAtChunk(-1, -1).getChunkReader(-1, -1);
			var direct = new CellSampler(() -> context.lookup, CellSampler.Field.HEIGHT);
			var wrapped = direct.new CacheChunk(local, new CellSampler.Cache2d(), -1, -1);
			// The +16 corners lie in two different missing tiles. Neither call can warm the other.
			checkColdRead(context, wrapped, -16, 0);
			checkColdRead(context, direct, 0, -16);
		} finally {
			context.close();
		}
	}

	private static void checkColdRead(GeneratorContext context, DensityFunction sampler, int x, int z) {
		int cx = x >> 4, cz = z >> 4;
		var point = new DensityFunction.SinglePointContext(x, 64, z);
		assertNull(context.cache.provideAtChunkIfPresent(cx, cz));
		try (var search = HydrologySearch.open(context.fluvialOverlay(), true)) {
			sampler.compute(point);
		}
		assertNull(context.cache.provideAtChunkIfPresent(cx, cz), "search must not generate a tile");
		double cold = sampler.compute(point);
		// Inspect without loading. A raw fallback must fail even where both heights happen to agree.
		var tile = context.cache.provideAtChunkIfPresent(cx, cz);
		assertNotNull(tile, "generation must acquire the neighbour after a cold search");
		assertEquals((double) tile.lookup(x, z).height, cold);
	}
}
