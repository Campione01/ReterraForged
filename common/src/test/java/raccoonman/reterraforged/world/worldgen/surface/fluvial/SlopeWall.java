package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion;

/** A bare plane cut through the world's beds. Look into the rising X direction, including the risers under each top. */
final class SlopeWall {
	private static final int DEPTH = 80, WIDTH = 256;
	private final double rise;

	SlopeWall(int angle) {
		this.rise = Math.tan(Math.toRadians(angle));
	}

	private int height(int x) {
		return 80 + (int) Math.round(x * rise);
	}

	String blocks(GeneratorContext world, Tile tile, ChunkPos origin, Holder<Biome> plains) throws NoSuchAlgorithmException {
		int highest = height(DEPTH - 1);
		var face = new Block[(highest - height(-1)) * WIDTH];
		var biomes = new BiomeManager((x, y, z) -> plains, 0);
		var beds = world.rockBeds();
		var p = new BlockPos.MutableBlockPos();
		for (int start = 0; start < DEPTH; start += 16) {
			int left = start;
			tile.iterate((cell, x, z) -> {
				cell.terrain = TerrainType.MOUNTAINS_1;
				cell.height = world.levels.scale(height(left + x));
				cell.gradient = (float) (160 * rise / world.levels.worldHeight);
			});
			for (int startZ = 0; startZ < WIDTH; startZ += 16) {
				var at = new ChunkPos(origin.x + start / 16, origin.z + startZ / 16);
				var chunk = new FreezeTestChunk(at, plains);
				chunk.setPersistedStatus(ChunkStatus.NOISE);
				for (int i = 0; i < 256; i++) {
					int x = at.getBlockX(i & 15), z = at.getBlockZ(i >> 4);
					int top = height(left + (i & 15));
					int shift = beds.shift(x, z);
					for (int y = top - 3; y <= top; y++) {
						chunk.setBlockState(p.set(x, y, z), beds.at(shift + y), false);
					}
				}
				SurfaceErosion.apply(world, chunk, biomes, Blocks.STONE.defaultBlockState());
				for (int i = 0; i < 256; i++) {
					int x = left + (i & 15);
					for (int y = height(x - 1) + 1; y <= height(x); y++) {
						p.set(at.getBlockX(i & 15), y, at.getBlockZ(i >> 4));
						face[(highest - y) * WIDTH + startZ + (i >> 4)] = chunk.getBlockState(p).getBlock();
					}
				}
			}
		}
		// Registry names in descending Y, increasing Z. Numeric registry ids depend on load order.
		var digest = MessageDigest.getInstance("SHA-256");
		for (var block : face) {
			digest.update(BuiltInRegistries.BLOCK.getKey(block).toString().getBytes(StandardCharsets.UTF_8));
			digest.update((byte) '\n');
		}
		return HexFormat.of().formatHex(digest.digest());
	}
}
