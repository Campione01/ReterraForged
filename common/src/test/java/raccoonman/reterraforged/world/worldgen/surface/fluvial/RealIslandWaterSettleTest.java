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
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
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
 * The settle on the real island: every chunk around its water, planned and placed on its own, is a fixed point of the game's fluid
 * rules ({@link FluidFixedPoint}) in a warm and in an all-freezing climate, and each chunk's plan is the same with twice the
 * settle halo.
 */
class RealIslandWaterSettleTest {

	@Test
	void theRealIslandsWaterIsAFixedPointAndTheHaloIsWideEnough() {
		RealIslandFixture f = RealIslandFixture.get();
		BlockState stone = Blocks.STONE.defaultBlockState();
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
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
		Cell scratch = new Cell();
		FluvialWaterPlanner.ColumnSampler sampler = (x, z) -> {
			context.lookup.applyCell(scratch.reset(), x, z, true, false);
			return scratch;
		};
		try {
			int differing = 0;
			String first = null;
			for (long key : wanted) {
				ChunkPos pos = new ChunkPos(key);
				WaterPlan normal = FluvialWaterPlanner.plan(f.levels, sampler, pos.getMinBlockX(), pos.getMinBlockZ(), FluvialWaterPlanner.Freezer.NEVER,
					FluvialWaterPlanner.SETTLE_RADIUS);
				WaterPlan wide = FluvialWaterPlanner.plan(f.levels, sampler, pos.getMinBlockX(), pos.getMinBlockZ(), FluvialWaterPlanner.Freezer.NEVER,
					2 * FluvialWaterPlanner.SETTLE_RADIUS);
				if (!normal.equals(wide)) {
					differing++;
					first = first == null ? FluvialWaterPlacementTest.difference(normal, wide) : first;
				}
			}
			System.out.println("[settle] real island: " + differing + " of " + wanted.size() + " chunks differ between halo " + FluvialWaterPlanner.SETTLE_RADIUS
				+ " and " + 2 * FluvialWaterPlanner.SETTLE_RADIUS);
			assertEquals(0, differing, first);

			for (FluvialWaterPlanner.Freezer freezer : new FluvialWaterPlanner.Freezer[] { FluvialWaterPlanner.Freezer.NEVER, (x, y, z) -> true }) {
				Map<Long, ProtoChunk> chunks = new HashMap<>();
				for (long key : wanted) {
					ChunkPos pos = new ChunkPos(key);
					ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, LevelHeightAccessor.create(0, 256), biomes, null);
					BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();
					Cell cell = new Cell();
					for (int column = 0; column < WaterPlan.COLUMNS; column++) {
						int x = pos.getMinBlockX() + column % 16, z = pos.getMinBlockZ() + column / 16;
						context.lookup.applyCell(cell.reset(), x, z, true, false);
						int floor = f.levels.scale(cell.height);
						for (int y = 0; y < Math.max(floor + 1, f.levels.waterLevel); y++) {
							chunk.setBlockState(block.set(x, y, z), y <= floor ? stone : Blocks.WATER.defaultBlockState(), false);
						}
					}
					chunks.put(key, chunk);
				}
				int[] counts = new int[3];
				for (ProtoChunk chunk : chunks.values()) {
					WaterPlan plan = FluvialWaterPlanner.plan(f.levels, sampler, chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ(), freezer);
					FluvialWaterPlacement.apply(chunk, null, plan, stone);
					for (int column = 0; column < WaterPlan.COLUMNS; column++) {
						if (plan.hasWater(column)) {
							counts[0]++;
							counts[1] += plan.waterTop(column) > plan.surface(column) ? 1 : 0;
							counts[2] += plan.waterTop(column) < plan.surface(column) ? 1 : 0;
						}
					}
				}
				List<String> problems = new ArrayList<>();
				FluidFixedPoint.World world = (x, y, z) -> {
					ProtoChunk chunk = chunks.get(ChunkPos.asLong(x >> 4, z >> 4));
					return chunk == null || y < 0 || y > 255 ? null : chunk.getBlockState(new BlockPos(x, y, z));
				};
				for (ProtoChunk chunk : chunks.values()) {
					for (int column = 0; column < WaterPlan.COLUMNS; column++) {
						// Below sea level the noise stage's sea is not planned; it is checked where it touches planned water.
						problems.addAll(FluidFixedPoint.check(world, chunk.getPos().getMinBlockX() + column % 16, chunk.getPos().getMinBlockZ() + column / 16,
							f.levels.waterLevel, 254, freezer));
					}
				}
				System.out.printf("[settle] real island (%s): %d water columns, %d above their planned top (falls, overflow), %d below it (drained); %d blocks the game would change%n",
					freezer == FluvialWaterPlanner.Freezer.NEVER ? "warm" : "all freezing", counts[0], counts[1], counts[2], problems.size());
				assertTrue(problems.isEmpty(), problems.size() + " blocks the game would change, first: " + problems.subList(0, Math.min(10, problems.size())));
			}
		} finally {
			context.close();
		}
	}
}
