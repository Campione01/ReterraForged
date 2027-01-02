package raccoonman.reterraforged.world.worldgen.hydrology.current;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.material.FluidState;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The stored form of a chunk's currents, and what they do to a boat. */
class ChunkCurrentTest {
	private static final byte EAST = ChunkCurrent.pack(1, 0, 1);

	@Test
	void aFlowKeepsItsDirectionAndStrength() {
		byte north = ChunkCurrent.pack(0, -3, 0.4);
		assertEquals(1, ChunkCurrent.x(EAST), 1e-9);
		assertEquals(-1, ChunkCurrent.z(north), 1e-9);
		assertEquals(3.0 / 7, ChunkCurrent.strength(north));
		assertTrue(ChunkCurrent.strength(ChunkCurrent.pack(1, 1, 1.0e-3)) > 0, "a weak flow is still a flow");
		assertEquals(0, ChunkCurrent.pack(0, 0, 1));
		assertEquals(0, ChunkCurrent.pack(1, 0, Double.NaN));
	}

	@Test
	void whatIsStoredComesBackAlsoBelowZero() {
		byte[] flows = new byte[ChunkCurrent.COLUMNS];
		flows[ChunkCurrent.column(-1, -1)] = EAST;
		flows[ChunkCurrent.column(-16, -16)] = EAST;
		ChunkCurrent current = ChunkCurrent.of(flows, column -> column == 255 ? -320 : 1024);
		byte[] stored = current.encode();
		ChunkCurrent read = ChunkCurrent.decode(stored);
		stored[1] = 0;
		assertEquals(EAST, read.flow(0));
		assertEquals(1024, read.surface(0));
		assertEquals(-320, read.surface(255));
		assertEquals(ChunkCurrent.NO_SURFACE, read.surface(1));
		assertArrayEquals(current.encode(), read.encode());
	}

	@Test
	void withoutOpenWaterOrWithBrokenDataNothingFlows() {
		byte[] flows = new byte[ChunkCurrent.COLUMNS];
		flows[255] = EAST;
		assertTrue(ChunkCurrent.of(flows, column -> ChunkCurrent.NO_SURFACE).isEmpty());
		assertTrue(ChunkCurrent.of(new byte[ChunkCurrent.COLUMNS], column -> 42).isEmpty());
		byte[] stored = ChunkCurrent.of(flows, column -> 42).encode();
		assertFalse(ChunkCurrent.decode(stored).isEmpty());
		stored[2] = 1;
		assertTrue(ChunkCurrent.decode(stored).isEmpty(), "a height without a flow");
		stored[2] = 0;
		stored[0]++;
		assertTrue(ChunkCurrent.decode(stored).isEmpty(), "another version");
		assertTrue(ChunkCurrent.decode(new byte[ChunkCurrent.BYTES + 1]).isEmpty());
	}

	@Test
	void aRiverCarriesABoatButNeverWorksAgainstItsPlayer() {
		for (int step = 1; step <= 7; step++) {
			double strength = step / 7.0;
			byte flow = ChunkCurrent.pack(1, 0, strength);
			double speed = 0;
			for (int tick = 1; tick <= 100; tick++) {
				speed *= 0.9F; // Boat.floatBoat, then no paddle input, then the push at Boat.move.
				speed += CurrentHooks.push(flow, speed, 0, 0, 0);
				if (tick == 40 || tick == 100) assertEquals(1.6 * strength, speed * 20, 0.05 * 1.6 * strength, "step " + step);
			}
		}
		assertEquals(0.010, CurrentHooks.push(EAST, 0, 0, 0, 0), 1e-9);
		assertEquals(0.005, CurrentHooks.push(EAST, 0.075, 0, 1, 0), 1e-9);
		assertEquals(0, CurrentHooks.push(EAST, 0.1, 0, 1, 0), "a boat faster than the river is not slowed");
		assertEquals(0, CurrentHooks.push(EAST, 0, 0, -1, 0), "paddling upstream is as in the game");
		assertEquals(0, CurrentHooks.push((byte) 0, 0, 0, 0, 0));
		assertEquals(0.3, CurrentHooks.stepLift(EAST, true, true), 1e-9);
		assertEquals(0, CurrentHooks.stepLift(EAST, false, true));
		assertEquals(0, CurrentHooks.stepLift(EAST, true, false));
		assertEquals(0, CurrentHooks.stepLift((byte) 0, true, true));
	}

	/** Where a river is two blocks deep, the upper half of tall seagrass is its top block. */
	@Test
	void waterIsOpenWithPlantsInItAndClosedByWhatHoldsABoat() {
		TestContexts.bootstrapMinecraft();
		BlockState air = Blocks.AIR.defaultBlockState(), water = Blocks.WATER.defaultBlockState();
		BlockState grass = Blocks.TALL_SEAGRASS.defaultBlockState().setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER);
		for (BlockState open : List.of(water, water.setValue(LiquidBlock.LEVEL, 1), grass, Blocks.SEAGRASS.defaultBlockState(), Blocks.KELP.defaultBlockState())) {
			assertTrue(isOpen(open, air), open.toString());
			assertTrue(isOpen(open, Blocks.LILY_PAD.defaultBlockState()), open + " below a lily pad");
			assertFalse(isOpen(open, water), open + " below water");
			assertFalse(isOpen(open, Blocks.STONE.defaultBlockState()), open + " below a stone");
		}
		BlockState slab = Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
		for (BlockState closed : List.of(air, water.setValue(LiquidBlock.LEVEL, 8), slab, Blocks.ICE.defaultBlockState(), Blocks.LAVA.defaultBlockState())) {
			assertFalse(isOpen(closed, air), closed.toString());
		}
	}

	private static boolean isOpen(BlockState block, BlockState above) {
		return CurrentHooks.isOpenWater(new BlockGetter() {
			@Override
			public BlockEntity getBlockEntity(BlockPos pos) {
				return null;
			}

			@Override
			public BlockState getBlockState(BlockPos pos) {
				return pos.getY() == 0 ? block : above;
			}

			@Override
			public FluidState getFluidState(BlockPos pos) {
				return this.getBlockState(pos).getFluidState();
			}

			@Override
			public int getHeight() {
				return 16;
			}

			@Override
			public int getMinBuildHeight() {
				return 0;
			}
		}, BlockPos.ZERO);
	}
}
