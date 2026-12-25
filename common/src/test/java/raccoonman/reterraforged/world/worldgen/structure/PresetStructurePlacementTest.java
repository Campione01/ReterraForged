package raccoonman.reterraforged.world.worldgen.structure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationStub;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces.MonumentBuilding;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.structure.PresetStructurePlacement.Range;

class PresetStructurePlacementTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void undergroundStartsUseTheFloorRangeAndRefuseImpossibleColumns() {
		assertEquals(-850, PresetStructurePlacement.undergroundTarget(-32, -1016, 1024, new Range(-840, -630)).orElseThrow());
		assertEquals(-26, PresetStructurePlacement.undergroundTarget(-99, -56, 320, new Range(5, 14)).orElseThrow());
		assertTrue(PresetStructurePlacement.undergroundTarget(20, -8, 320, new Range(-7, 1)).isEmpty());
	}

	@Test
	void realFootprintRejectsAnExposedCornerEvenWithASafeOrigin() {
		var box = new BoundingBox(-6, -55, 10, 6, 10, 22);
		assertTrue(PresetStructurePlacement.fits(box, -56, 320, (x, z) -> 21));
		assertFalse(PresetStructurePlacement.fits(box, -55, 320, (x, z) -> 80));
		assertFalse(PresetStructurePlacement.fits(box, -56, 10, (x, z) -> 80));
		assertFalse(PresetStructurePlacement.fits(box, -56, 320, (x, z) -> x == 6 && z == 22 ? 20 : 80));
	}

	@Test
	void trailSupportChecksTheFullRigidPlaneAndRoundedPerimeter() {
		var box = new BoundingBox(14, 50, -3, 18, 68, 3);
		assertTrue(PresetStructurePlacement.supported(box, 2, (x, z) -> x == 23 && z == 8 ? 0 : 52));
		assertFalse(PresetStructurePlacement.supported(box, 2, (x, z) -> x == 23 && z == 3 ? 51 : 52));
		assertFalse(PresetStructurePlacement.supported(box, 2, (x, z) -> x == 16 && z == 0 ? Integer.MIN_VALUE : 52));
	}

	@Test
	void trailAttemptsAreBoundedAndStopAtFirstSuccess() {
		var origin = new BlockPos(-32, 10, 16);
		var attempts = new ArrayList<BlockPos>();
		assertTrue(PresetStructurePlacement.retryTrail(origin, RandomSource.create(8), () -> 22, pos -> {
			attempts.add(pos);
			return Optional.empty();
		}).isEmpty());
		assertEquals(16, attempts.size());
		assertEquals(origin, attempts.getFirst());
		for (var pos : attempts.subList(1, 16)) {
			assertEquals(22, pos.getY());
			assertTrue(Math.abs(pos.getX() + 32) <= 32 && Math.abs(pos.getZ() - 16) <= 32);
		}
		var result = PresetStructurePlacement.retryTrail(origin, RandomSource.create(8), () -> 22,
			pos -> pos.equals(origin) ? Optional.empty() : Optional.of(new GenerationStub(pos, builder -> {})));
		assertEquals(attempts.get(1), result.orElseThrow().position());
	}

	@Test
	void vanillaWaterBoxUsesExclusiveWorldSeaLevelEvenWhenMovedBelowZero() {
		var properties = TestContexts.preset().world().properties;
		properties.seaLevel = -17;
		int sea = MonumentPlacement.seaLevel(properties, 64);
		assertEquals(-17, sea);
		assertEquals(64, MonumentPlacement.seaLevel((WorldSettings.Properties) null, 64));
		var world = (WorldGenLevel) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
			new Class<?>[]{WorldGenLevel.class}, (proxy, method, args) -> {
				if (method.getName().equals("getSeaLevel")) return sea;
				throw new AssertionError(method);
			});
		var blocks = new ArrayList<BlockState>();
		var piece = new MonumentBuilding(RandomSource.create(19), 0, 0, Direction.NORTH) {
			@Override
			protected BlockState getBlock(BlockGetter level, int x, int y, int z, BoundingBox box) {
				return Blocks.STONE.defaultBlockState();
			}

			@Override
			protected void placeBlock(WorldGenLevel level, BlockState block, int x, int y, int z, BoundingBox box) {
				blocks.add(block);
			}

			void fill() {
				move(0, sea - 1 - getBoundingBox().minY(), 0);
				generateWaterBox(world, getBoundingBox(), 0, 0, 0, 0, 2, 0);
			}
		};
		piece.fill();
		assertEquals(List.of(Blocks.WATER.defaultBlockState(), Blocks.AIR.defaultBlockState(), Blocks.AIR.defaultBlockState()), blocks);
	}

	@Test
	void monumentFollowsHighestFloorAndPreservesChildOffsetWithoutDoubleMoving() {
		var main = new MonumentBuilding(RandomSource.create(7), -30, 20, Direction.NORTH);
		var child = new MonumentBuilding(RandomSource.create(8), -20, 33, Direction.NORTH);
		child.move(0, 7, 0);
		var box = main.getBoundingBox();
		var range = PresetStructurePlacement.sample(box, 4, (x, z) -> x == box.maxX() && z == box.minZ() ? -700 : -815);
		assertEquals(new Range(-815, -700), range);
		for (int i = 0; i < 2; i++) MonumentPlacement.move(main, List.of(child), range.high());
		assertEquals(-700, main.getBoundingBox().minY());
		assertEquals(-693, child.getBoundingBox().minY());
	}
}
