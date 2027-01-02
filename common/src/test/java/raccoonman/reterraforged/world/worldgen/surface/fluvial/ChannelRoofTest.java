package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;

class ChannelRoofTest {
	@BeforeAll
	static void setUp() {
		FluvialWaterPlacementTest.setUp();
	}

	@Test
	void theStructureKeepsItsFootingWhileTheShellAboveItOpens() {
		var chunk = FluvialWaterPlacementTest.emptyChunk(0, 0);
		var vanilla = VanillaRegistries.createLookup();
		var settings = vanilla.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
		var random = RandomState.create(settings, vanilla.lookupOrThrow(Registries.NOISE), 42);
		var piece = new Beardifier.Rigid(new BoundingBox(0, 101, 3, 3, 106, 5), TerrainAdjustment.BURY, 0);
		var beard = NoiseRowsProbe.beard(List.of(piece), List.of());
		var fluid = new Aquifer.FluidStatus(settings.seaLevel(), Blocks.WATER.defaultBlockState());
		chunk.getOrCreateNoiseChunk(c -> NoiseChunk.forChunk(c, random, beard, settings, (x, y, z) -> fluid, Blender.empty()));
		chunk.setPersistedStatus(ChunkStatus.NOISE);
		var stone = FluvialWaterPlacementTest.STONE;
		var pos = new BlockPos.MutableBlockPos();
		var ground = new ChannelRoof.Ground() {
			@Override public int floor(int x, int z) { return 94; }
			@Override public boolean marked(int x, int z) { return true; }
		};
		long edges = 0;
		for (int z : List.of(4, 12, 14)) {
			edges |= ChannelRoof.edge(-1, z);
			for (int y = 94; y <= 100; y++) chunk.setBlockState(pos.set(0, y, z), stone, false);
			chunk.setBlockState(pos.setY(119), stone, false);
		}
		chunk.setBlockState(pos.set(0, 101, 14), Blocks.OAK_PLANKS.defaultBlockState(), false);
		Heightmap.primeHeightmaps(chunk, EnumSet.of(Heightmap.Types.WORLD_SURFACE_WG));
		ChannelRoof.banks(null, chunk, new WaterPlan(0, 0), ground, edges, settings.seaLevel(), pos, stone);
		for (int y = 95; y <= 100; y++) {
			assertSame(stone, chunk.getBlockState(pos.set(0, y, 4)), "missing footing at " + y);
			assertTrue(chunk.getBlockState(pos.set(0, y, 12)).isAir(), "unrelated roof at " + y);
			assertSame(stone, chunk.getBlockState(pos.set(0, y, 14)), "missing support at " + y);
		}
		assertTrue(chunk.getBlockState(pos.set(0, 119, 4)).isAir());
		assertTrue(chunk.getBlockState(pos.set(0, 101, 14)).is(Blocks.OAK_PLANKS));
	}

	@Test
	void aCutKeepsAClosedFaceAtBuriedWaterAndAcrossAnEmptyChunkPlan() {
		var left = FluvialWaterPlacementTest.emptyChunk(0, 0);
		var right = FluvialWaterPlacementTest.emptyChunk(1, 0);
		var stone = FluvialWaterPlacementTest.STONE;
		var water = Blocks.WATER.defaultBlockState();
		var pos = new BlockPos.MutableBlockPos();
		var ground = new ChannelRoof.Ground() {
			@Override public int floor(int x, int z) { return z == 8 && x >= 9 ? 100 : 94; }
			@Override public boolean marked(int x, int z) { return true; }
		};
		// A channel on the far side starts the longest possible walk. In the
		// second row the same shell goes underground before reaching the border.
		for (int z : List.of(6, 8, 10)) {
			for (int x = 0; x <= 17; x++) {
				var chunk = x < 16 ? left : right;
				chunk.setBlockState(pos.set(x, 98, z), stone, false);
				chunk.setBlockState(pos.setY(99), water, false);
				chunk.setBlockState(pos.setY(100), stone, false);
			}
		}
		for (var chunk : List.of(left, right)) {
			chunk.setPersistedStatus(ChunkStatus.NOISE);
			Heightmap.primeHeightmaps(chunk, EnumSet.of(Heightmap.Types.WORLD_SURFACE_WG));
		}
		long edges = ChannelRoof.edge(-1, 6) | ChannelRoof.edge(-1, 8);
		ChannelRoof.banks(null, left, new WaterPlan(0, 0), ground, edges, 62, pos, stone);
		assertSame(stone, left.getBlockState(pos.set(8, 99, 8)), "open face at the cave");
		assertSame(water, left.getBlockState(pos.set(9, 99, 8)));
		assertTrue(left.getBlockState(pos.set(7, 99, 8)).isAir());
		var empty = new WaterPlan(16, 0);
		// Where the brook itself reaches the edge both chunks remove the shell.
		long touching = ChannelRoof.edge(-1, 10);
		ChannelRoof.banks(null, right, empty, ground, touching, 62, pos, stone);
		ChannelRoof.closeBorder(right, empty, ground, ChannelRoof.facing(-17, 6), touching, 62, pos, stone);
		var brook = new ChannelRoof();
		brook.channel(left, pos, WaterPlan.column(15, 10), 15, 10, 100, 92, stone);
		ChannelRoof.banks(brook, left, new WaterPlan(0, 0), ground, 0, 62, pos, stone);
		for (int y = 98; y <= 100; y++) {
			assertTrue(left.getBlockState(pos.set(15, y, 10)).isAir());
			assertTrue(right.getBlockState(pos.set(16, y, 10)).isAir());
		}
		for (int x = 0; x < 16; x++) {
			for (int y = 98; y <= 100; y++) assertTrue(left.getBlockState(pos.set(x, y, 6)).isAir());
		}
		assertSame(stone, right.getBlockState(pos.set(16, 99, 6)), "open face across two dry banks");
		assertSame(water, right.getBlockState(pos.set(17, 99, 6)));
		assertSame(water, right.getBlockState(pos.set(16, 99, 8)), "buried water away from the cut");
	}

	@Test
	void aNoiseAquiferAboveTheBrookLeavesItsSettledWaterOpen() {
		var chunk = FluvialWaterPlacementTest.emptyChunk(0, 0);
		chunk.setPersistedStatus(ChunkStatus.NOISE);
		var stone = FluvialWaterPlacementTest.STONE;
		var sea = new Levels(256, 63);
		var facts = new FluvialWaterPlacement.BedFacts(chunk.getPos(), FluvialWaterPlacementTest.fixture, sea.waterY);
		var cell = new Cell();
		var plan = FluvialWaterPlanner.plan(sea, (x, z) -> {
			cell.reset();
			if (z != 6 && z != 10) return cell;
			cell.height = 91 / 256F;
			cell.fluvialWaterLevel = 92 / 256F;
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_ROCK, ColumnClass.PLACE_STEP, 0, 0);
			if (z == 6) cell.fluvialClass |= ColumnClass.CHANNEL_FLOOR;
			facts.place(x, z, cell.fluvialClass);
			facts.surface(x, z, cell);
			return cell;
		}, 0, 0);
		var water = Blocks.WATER.defaultBlockState();
		for (int z : List.of(6, 10)) {
			chunk.setBlockState(new BlockPos(7, 90, z), water, false);
			chunk.setBlockState(new BlockPos(7, 91, z), stone, false);
			for (int y = 98; y <= 107; y++) {
				chunk.setBlockState(new BlockPos(7, y, z), y >= 100 && y <= 105 ? water : stone, false);
			}
		}
		Heightmap.primeHeightmaps(chunk, EnumSet.of(Heightmap.Types.WORLD_SURFACE_WG));
		FluvialWaterPlacement.apply(chunk, FluvialWaterPlacementTest.plains, plan, stone, facts);
		assertSame(stone, chunk.getBlockState(new BlockPos(7, 92, 5)));
		for (int y = 93; y <= 107; y++) assertTrue(chunk.getBlockState(new BlockPos(7, y, 6)).isAir(), "roof at " + y);
		assertSame(water, chunk.getBlockState(new BlockPos(7, 92, 6)));
		assertSame(stone, chunk.getBlockState(new BlockPos(7, 91, 6)));
		assertSame(water, chunk.getBlockState(new BlockPos(7, 90, 6)));
		assertSame(stone, chunk.getBlockState(new BlockPos(7, 107, 10)));
		assertSame(water, chunk.getBlockState(new BlockPos(7, 100, 10)));

		// The channel ends on the west side of this chunk. Its shell continues over two dry steps.
		var ground = new ChannelRoof.Ground() {
			@Override public int floor(int x, int z) { return 94 + x; }
			@Override public boolean marked(int x, int z) { return x < 2; }
		};
		for (int x = 0; x <= 2; x++) {
			chunk.setBlockState(new BlockPos(x, 94 + x, 4), stone, false);
			chunk.setBlockState(new BlockPos(x, 98, 4), stone, false);
			chunk.setBlockState(new BlockPos(x, 99, 4), x == 2 ? stone : water, false);
		}
		var other = new BlockPos(1, 100, 4);
		chunk.setBlockState(other, Blocks.OAK_PLANKS.defaultBlockState(), false);
		ChannelRoof.banks(null, chunk, plan, ground, ChannelRoof.edge(-1, 4), sea.waterY, new BlockPos.MutableBlockPos(), stone);
		for (int x = 0; x < 2; x++) {
			assertTrue(chunk.getBlockState(new BlockPos(x, 98, 4)).isAir());
			assertTrue(chunk.getBlockState(new BlockPos(x, 99, 4)).isAir());
			assertSame(stone, chunk.getBlockState(new BlockPos(x, 94 + x, 4)));
		}
		assertSame(stone, chunk.getBlockState(new BlockPos(2, 99, 4)));
		assertTrue(chunk.getBlockState(other).is(Blocks.OAK_PLANKS));
	}
}
