package raccoonman.reterraforged.world.worldgen.hydrology.current;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class SwimmerCurrentTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void everyFlowCarriesAnIdleSwimmerFromRestThroughTheGameTick() {
		var failures = new ArrayList<String>();
		for (int strength = 1; strength <= 7; strength++) {
			for (int direction = 0; direction < 32; direction++) {
				double angle = direction * Math.PI / 16;
				byte flow = ChunkCurrent.pack(Math.cos(angle), Math.sin(angle), strength / 7.0);
				Vec3 velocity = Vec3.ZERO, position = Vec3.ZERO, step = Vec3.ZERO;
				for (int tick = 0; tick < 100; tick++) {
					step = movement(flow, velocity);
					position = position.add(step);
					velocity = step.scale(0.8);
				}
				double expected = 1.6 * strength / 7;
				checkDrift(failures, flow, expected, position.scale(20.0 / 100), "from rest");
				checkDrift(failures, flow, expected, step.scale(20), "steady");
			}
		}
		assertTrue(failures.isEmpty(), () -> failures.size() + " failures, first " + failures.getFirst() + ", last " + failures.getLast());
	}

	// EntityTickEvent.Pre precedes the component cutoff in LivingEntity.aiStep, movement and water drag.
	private static Vec3 movement(byte flow, Vec3 velocity) {
		Vec3 v = SwimmerCurrent.carry(flow, velocity, 0, 0, false);
		return new Vec3(Math.abs(v.x) < 0.003 ? 0 : v.x, v.y, Math.abs(v.z) < 0.003 ? 0 : v.z);
	}

	private static void checkDrift(List<String> failures, byte flow, double expected, Vec3 actual, String phase) {
		double speed = actual.horizontalDistance();
		double along = actual.x * ChunkCurrent.x(flow) + actual.z * ChunkCurrent.z(flow);
		// At 1/7 and 11.25 degrees the smallest surviving component makes a 15.22 degree heading.
		if (!(Math.abs(speed - expected) <= expected * 0.05 && along >= speed * Math.cos(Math.toRadians(4)))) {
			failures.add(phase + " flow " + Byte.toUnsignedInt(flow) + " expected " + expected + " blocks/s, got " + actual);
		}
	}

	@Test
	void aWeakCurrentStartsInItsOwnDirectionAndPicksUpTheOtherAxisAtABend() {
		byte south = ChunkCurrent.pack(0, 1, 1.0 / 7);
		byte bend = ChunkCurrent.pack(3, 2, 1.0 / 7);
		var first = SwimmerCurrent.carry(bend, Vec3.ZERO, false);
		assertEquals(0.0045 * ChunkCurrent.x(bend), first.x, 1e-10);
		assertEquals(0.0045 * ChunkCurrent.z(bend), first.z, 1e-10);
		Vec3 v = Vec3.ZERO;
		for (int tick = 0; tick < 100; tick++) {
			v = movement(tick < 50 ? south : bend, v.scale(0.8));
		}
		assertEquals(1.6 / 7 * ChunkCurrent.x(bend), v.x * 20, 1e-5);
		assertEquals(1.6 / 7 * ChunkCurrent.z(bend), v.z * 20, 1e-5);
	}

	@Test
	void driftStopsAtOnePointSixBlocksPerSecondAndLeavesSwimmingAndLiftAlone() {
		byte east = ChunkCurrent.pack(1, 0, 1);
		Vec3 speed = new Vec3(0, 0.15, -0.02);
		assertSame(speed, SwimmerCurrent.carry((byte) 0, speed, false));
		assertEquals(0.016, SwimmerCurrent.carry(east, speed, false).x, 1e-10);
		for (int i = 0; i < 20; i++) speed = SwimmerCurrent.carry(east, speed, false);
		assertEquals(1.6, speed.x * 20, 1e-10);
		assertEquals(0.15, speed.y);
		assertEquals(-0.02, speed.z);
		Vec3 fast = new Vec3(0.11, 0, 0), upstream = new Vec3(-0.04, 0, 0);
		assertSame(fast, SwimmerCurrent.carry(east, fast, true));
		assertEquals(0.08, SwimmerCurrent.carry(east, new Vec3(0.079, 0, 0), 0, 1, false).x, 1e-10);
		assertSame(upstream, SwimmerCurrent.carry(east, upstream, true));
	}

	@Test
	void aWallEastOfStillWaterStopsOnlyThePushIntoIt() {
		var river = river(Blocks.WATER.defaultBlockState(), Blocks.STONE.defaultBlockState());
		assertTrue(SwimmerCurrent.stillRiver(river, BlockPos.ZERO, 2));
		var body = new AABB(0.4, 0, 0.2, 1, 0.6, 0.8);
		var east = BlockPos.ZERO.east();
		var wall = List.of(river.getBlockState(east).getCollisionShape(river, east).move(1, 0, 0));
		Vec3 still = Vec3.ZERO;
		Vec3 pushed = SwimmerCurrent.carry(ChunkCurrent.pack(1, 0, 1), still, false);
		assertEquals(0.016, pushed.x, 1e-10);
		assertSame(still, SwimmerCurrent.slide(body, still, pushed, wall));
		assertSame(pushed, SwimmerCurrent.slide(body, still, pushed, List.of()));

		Vec3 swimming = new Vec3(0, 0.15, 0.01);
		Vec3 diagonal = SwimmerCurrent.carry(ChunkCurrent.pack(1, 1, 1), swimming, false);
		Vec3 along = SwimmerCurrent.slide(body, swimming, diagonal, wall);
		assertEquals(0, along.x);
		assertEquals(swimming.y, along.y);
		assertEquals(swimming.z + 0.016 / Math.sqrt(2), along.z, 1e-10);
		var weak = SwimmerCurrent.carry(ChunkCurrent.pack(1, 1, 1.0 / 7), still, false);
		assertEquals(0.0045 / Math.sqrt(2), SwimmerCurrent.slide(body, still, weak, wall).z, 1e-10);
		Vec3 away = SwimmerCurrent.carry(ChunkCurrent.pack(-1, 0, 1), still, false);
		assertEquals(-0.016, SwimmerCurrent.slide(body, still, away, wall).x, 1e-10);

		var corner = List.of(wall.getFirst(), wall.getFirst().move(-1, 0, 1));
		assertSame(swimming, SwimmerCurrent.slide(body.move(0, 0, 0.2), swimming, diagonal, corner));
	}

	@Test
	void navigationOrMovementInputKeepsASlowMobHeadingUpstream() {
		byte east = ChunkCurrent.pack(1, 0, 1);
		Vec3 west = new Vec3(-0.004, 0, 0);
		assertSame(west, SwimmerCurrent.carry(east, west, 0, 0, true));
		assertSame(west, SwimmerCurrent.carry(east, west, 0, 1, false));
		assertSame(west, SwimmerCurrent.carry(east, west, -1, 0, false));
		assertEquals(0.012, SwimmerCurrent.carry(east, west, 0, 0, false).x, 1e-10);
	}

	@Test
	void onlyAContinuousStillColumnBelowTheRecordedSurfaceCarriesSwimmers() {
		BlockState water = Blocks.WATER.defaultBlockState();
		BlockState moving = water.setValue(LiquidBlock.LEVEL, 1);
		assertTrue(open(water, water));
		assertFalse(open(water, moving));
		assertFalse(open(moving, water));
		assertFalse(open(Blocks.BUBBLE_COLUMN.defaultBlockState(), water));
		assertFalse(open(Blocks.STONE.defaultBlockState(), water));
	}

	private static boolean open(BlockState middle, BlockState east) {
		return SwimmerCurrent.stillRiver(river(middle, east), BlockPos.ZERO, 2);
	}

	private static BlockGetter river(BlockState middle, BlockState east) {
		return new BlockGetter() {
			@Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
			@Override public int getHeight() { return 16; }
			@Override public int getMinBuildHeight() { return 0; }
			@Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
			@Override public BlockState getBlockState(BlockPos pos) {
				if (pos.getY() > 2) return Blocks.AIR.defaultBlockState();
				if (pos.getX() == 1) return east;
				return pos.getY() == 1 ? middle : Blocks.WATER.defaultBlockState();
			}
		};
	}

	@Test
	void bothFlagsStayWithRealisticNewWorldsAndClientsThatCanReadThem() {
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.FLOW_PUSHES_SWIMMERS);
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.rivers().flowPushesSwimmers = true;
		preset.rivers().quietFlowParticles = true;
		int options = CurrentOptions.server(preset, true, true, true);
		assertEquals(CurrentOptions.ALL, options);
		assertEquals(options, CurrentOptions.client(options, true, true));
		assertEquals(CurrentOptions.LEGACY, CurrentOptions.client(options, true, false));
		assertEquals(0, CurrentOptions.client(options, false, false));
		assertEquals(CurrentOptions.SWIMMERS, CurrentOptions.server(preset, false, false, false));
		var old = TestContexts.withRules(preset, WorldRules.FLOW_PUSHES_SWIMMERS - 1);
		assertEquals(CurrentOptions.LEGACY, CurrentOptions.server(old, true, true, true));
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		assertEquals(0, CurrentOptions.server(preset, true, true, true));
	}
}
