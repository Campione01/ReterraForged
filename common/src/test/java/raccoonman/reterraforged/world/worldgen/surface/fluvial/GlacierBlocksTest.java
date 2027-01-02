package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;

class GlacierBlocksTest {
	private static long column(int y, int material, int flags) {
		// Inclusive upper surface at 119 and rock at 100.
		return 100L | (long) y << 16 | 119L << 32 | (long) material << 48 | (long) flags << 56;
	}

	@Test void theFirstBlockPastAnIceRunLeavesTheCaveAtZeroOpen() {
		TestContexts.bootstrapMinecraft();
		int end = 1 << 24;
		assertEquals((float) end, (float) (end + 1));
		var plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
		var chunk = new FreezeTestChunk(new ChunkPos(end >> 4, 0), plains);
		var pos = new BlockPos.MutableBlockPos();
		var stone = Blocks.STONE.defaultBlockState();
		GlacierBlocks.place(chunk, pos, stone, column(101, GlacierIce.PACKED, 0), end, 0);
		assertTrue(chunk.getBlockState(new BlockPos(end, 100, 0)).is(Blocks.STONE));
		assertTrue(chunk.getBlockState(new BlockPos(end, 119, 0)).is(Blocks.PACKED_ICE));
		var last = pos.immutable();
		GlacierBlocks.place(chunk, pos, stone, 0L, end + 1, 0);
		assertTrue(chunk.getBlockState(new BlockPos(end + 1, 0, 0)).isAir());
		assertEquals(last, pos);
	}

	@Test void theSurveyedFloorClosesAnAquiferEvenBelowASolidRoof() {
		TestContexts.bootstrapMinecraft();
		var plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
		var chunk = new FreezeTestChunk(new ChunkPos(0, 0), plains);
		var pos = new BlockPos.MutableBlockPos();
		var stone = Blocks.STONE.defaultBlockState();
		for (int x = 0; x < 2; ++x) {
			chunk.setBlockState(pos.set(x, 99, 0), Blocks.WATER.defaultBlockState(), false);
			chunk.setBlockState(pos.set(x, 100, 0), Blocks.WATER.defaultBlockState(), false);
			chunk.setBlockState(pos.set(x, 105, 0), stone, false);
			long ice = x == 0 ? column(101, GlacierIce.PACKED, 0) : column(106, GlacierIce.PACKED, GlacierIce.TUNNEL);
			GlacierBlocks.place(chunk, pos, stone, ice, x, 0);
			assertTrue(chunk.getBlockState(pos.set(x, 99, 0)).is(Blocks.WATER));
			assertSame(stone, chunk.getBlockState(pos.set(x, 100, 0)));
			assertEquals(x == 1, chunk.getBlockState(pos.set(x, 101, 0)).isAir());
			assertTrue(chunk.getBlockState(pos.set(x, 106, 0)).blocksMotion());
		}
	}

	@Test void floorsArchesAndBridgesHaveTheStoredAirGapsAndSupport() {
		TestContexts.bootstrapMinecraft();
		long arch = column(106, GlacierIce.PACKED, GlacierIce.TUNNEL);
		long crack = column(101, GlacierIce.SNOW, GlacierIce.BRIDGE | GlacierIce.CRACK);
		long foot = column(101, GlacierIce.GRAVEL, GlacierIce.DEBRIS);
		for (int y = 101; y <= 119; ++y) {
			assertEquals(y < 106, GlacierBlocks.layer(arch, y, 8, 0.5).isAir());
			assertEquals(y >= 115 && y < 118, GlacierBlocks.layer(crack, y, 8, 0.5).isAir());
			assertFalse(GlacierBlocks.layer(foot, y, 8, 0.5).isAir());
		}
		assertTrue(GlacierBlocks.top(crack).is(Blocks.SNOW_BLOCK));
		assertTrue(GlacierBlocks.top(foot).is(Blocks.GRAVEL));
		assertTrue(GlacierBlocks.top(column(101, GlacierIce.GRIT, 0)).is(Blocks.TUFF));
		assertTrue(GlacierBlocks.layer(foot, 118, 8, 0.5).is(Blocks.ANDESITE));
		assertTrue(GlacierBlocks.layer(arch, 111, 8, 0.5).is(Blocks.BLUE_ICE));
	}
}
