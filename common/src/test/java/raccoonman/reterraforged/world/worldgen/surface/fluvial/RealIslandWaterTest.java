package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;

/**
 * The surface water chain on the real island (package B part 1): every chunk that holds wetted cells, built from the tile heights
 * and placed on its own, leaks nowhere; the banks the sealing rule still raises are counted and printed.
 */
class RealIslandWaterTest {

	@Test
	void realChannelsPlaceWithoutLeaks() {
		RealIslandFixture f = RealIslandFixture.get();
		BlockState stone = Blocks.STONE.defaultBlockState();
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		Holder<Biome> plains = biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
		BiomeManager manager = new BiomeManager((x, y, z) -> plains, 0L);
		BlockSample sample = new BlockSample();
		Set<Long> wanted = new LinkedHashSet<>();
		for (int z = f.box[1]; z <= f.box[3]; z += 4) {
			for (int x = f.box[0]; x <= f.box[2]; x += 4) {
				f.reader.sample(x, z, 200.0, sample);
				if (sample.owned && (sample.landform == BlockSample.CHANNEL || sample.landform == BlockSample.LAKE)) {
					for (int dz = -1; dz <= 1; dz++) {
						for (int dx = -1; dx <= 1; dx++) {
							wanted.add(ChunkPos.asLong((x >> 4) + dx, (z >> 4) + dz));
						}
					}
				}
			}
		}
		GeneratorContext context = f.context();
		Map<Long, ProtoChunk> chunks = new HashMap<>();
		Map<Long, WaterPlan> plans = new HashMap<>();
		Map<Long, int[]> floors = new HashMap<>();
		Map<Long, byte[]> landforms = new HashMap<>();
		try {
			for (long key : wanted) {
				ChunkPos pos = new ChunkPos(key);
				ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, LevelHeightAccessor.create(0, 256), biomes, null);
				BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();
				Cell cell = new Cell();
				int[] floor = new int[WaterPlan.COLUMNS];
				byte[] landform = new byte[WaterPlan.COLUMNS];
				for (int column = 0; column < WaterPlan.COLUMNS; column++) {
					int x = pos.getMinBlockX() + column % 16, z = pos.getMinBlockZ() + column / 16;
					context.lookup.applyCell(cell.reset(), x, z, true, false);
					floor[column] = f.levels.scale(cell.height);
					landform[column] = cell.fluvialLandform;
					for (int y = 0; y < Math.max(floor[column] + 1, f.levels.waterLevel); y++) {
						chunk.setBlockState(block.set(x, y, z), y <= floor[column] ? stone : Blocks.WATER.defaultBlockState(), false);
					}
				}
				chunks.put(key, chunk);
				floors.put(key, floor);
				landforms.put(key, landform);
				plans.put(key, FluvialWaterPlacement.plan(context, pos.getMinBlockX(), pos.getMinBlockZ()));
			}
			for (ProtoChunk chunk : chunks.values()) {
				FluvialWaterPlacement.place(chunk, manager, context, stone);
			}
		} finally {
			context.close();
		}
		int[] types = new int[4];
		int[] raisedByLandform = new int[8];
		int waterBlocks = 0, leaks = 0, raised = 0, raisedBlocks = 0, maxRaise = 0;
		List<String> problems = new ArrayList<>();
		for (Map.Entry<Long, ProtoChunk> entry : chunks.entrySet()) {
			ProtoChunk chunk = entry.getValue();
			WaterPlan plan = plans.get(entry.getKey());
			int[] floor = floors.get(entry.getKey());
			for (int column = 0; column < WaterPlan.COLUMNS; column++) {
				int x = plan.minBlockX() + column % 16, z = plan.minBlockZ() + column / 16;
				types[plan.type(column).ordinal()]++;
				int top = floor[column];
				for (int y = floor[column] + 1; y < 256; y++) {
					BlockState state = chunk.getBlockState(new BlockPos(x, y, z));
					if (state.is(Blocks.WATER) && y >= f.levels.waterLevel) {
						waterBlocks++;
						leaks += FluvialWaterPlacementTest.countLeaks(chunks, plans, x, y, z, problems);
					}
					if (state == stone) {
						top = y;
					}
				}
				if (!plan.hasWater(column) && top > floor[column]) {
					raised++;
					raisedByLandform[landforms.get(entry.getKey())[column]]++;
					raisedBlocks += top - floor[column];
					maxRaise = Math.max(maxRaise, top - floor[column]);
				}
			}
		}
		System.out.printf("[water] real island: %d chunks; columns still %d, edge %d, waterfall %d; water blocks above sea level %d; leaks %d; dry columns the sealing rule raised %d (%d blocks, highest %d)%n",
			chunks.size(), types[1], types[2], types[3], waterBlocks, leaks, raised, raisedBlocks, maxRaise);
		System.out.println("[water] raised columns by cell landform (NONE, WALL, FLOODPLAIN, CHANNEL, LAKE, FILLED_BASIN, BANK, SEA): " + java.util.Arrays.toString(raisedByLandform));
		assertEquals(0, leaks, "leaks, first: " + problems.subList(0, Math.min(10, problems.size())));
		assertTrue(types[1] + types[2] + types[3] > 0, "no water planned on the real island");
	}
}
