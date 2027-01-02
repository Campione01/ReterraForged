package raccoonman.reterraforged.world.worldgen.hydrology.current;

import java.util.Objects;
import java.util.function.BiConsumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;

/** Between the generator, which knows the rivers, and the loader, which keeps their currents with the chunks and moves the boats. */
public final class CurrentHooks {
	/** Full current in blocks per second, converted once for boat and swimmer ticks. */
	private static final double BLOCKS_PER_SECOND = 1.6;
	static final double DRIFT_SPEED = BLOCKS_PER_SECOND / 20;
	// Boat.floatBoat retains 90%. A quarter more than the loss reaches the cap instead of approaching it forever.
	private static final double DRIFT_PUSH = DRIFT_SPEED * (1 - 0.9) * 1.25;
	/** Upward speed that lifts a boat over a step of the river, blocks a tick. */
	private static final double STEP_LIFT = 0.3;

	private static volatile BiConsumer<ChunkAccess, ChunkCurrent> store;
	private static volatile BoatMotion boatMotion;
	private static volatile boolean recording;

	private CurrentHooks() {
	}

	/** The loader's part, once while the mod starts. Without it no chunk and no boat does any work. */
	public static void bind(BiConsumer<ChunkAccess, ChunkCurrent> store, BoatMotion boatMotion) {
		CurrentHooks.store = Objects.requireNonNull(store);
		CurrentHooks.boatMotion = Objects.requireNonNull(boatMotion);
	}

	/** Whether the rivers of a world have currents. */
	public static boolean hasCurrents(@Nullable Preset preset) {
		return preset != null && preset.rulesVersion() >= WorldRules.RIVER_CURRENTS && preset.rivers().hydrologyMode == HydrologyMode.REALISTIC;
	}

	/** Whether new chunks of the running server keep their currents. */
	public static void record(boolean enabled) {
		recording = enabled;
	}

	/** Whether a new chunk of this world is to be given to {@link #store}. */
	public static boolean records(Preset preset) {
		return recording && store != null && hasCurrents(preset);
	}

	/** Keeps a current with its chunk. Nothing is kept for an empty one. */
	public static void store(ChunkAccess chunk, ChunkCurrent current) {
		var sink = store;
		if (sink != null && !current.isEmpty()) {
			sink.accept(chunk, current);
		}
	}

	/**
	 * The movement of a boat in water, before the game moves it. Side that controls the boat.
	 *
	 * @return {@code velocity} itself wherever no river of ours has a say
	 */
	public static Vec3 moveBoat(Boat boat, Boat.Status status, Vec3 velocity, boolean forward, boolean backward) {
		var motion = boatMotion;
		return motion == null ? velocity : motion.apply(boat, status, velocity, forward, backward);
	}

	@FunctionalInterface
	public interface BoatMotion {
		Vec3 apply(Boat boat, Boat.Status status, Vec3 velocity, boolean forward, boolean backward);
	}

	/** Whether this block is still the open top of water that stands or flows, whatever was built since the chunk was made. Plants in it do not close it. */
	public static boolean isOpenWater(BlockGetter level, BlockPos pos) {
		var state = level.getBlockState(pos);
		var fluid = state.getFluidState();
		BlockPos above = pos.above();
		return fluid.getType().isSame(Fluids.WATER) && !(fluid.hasProperty(FlowingFluid.FALLING) && fluid.getValue(FlowingFluid.FALLING))
			&& state.getCollisionShape(level, pos).isEmpty() && level.getFluidState(above).isEmpty() && !level.getBlockState(above).isCollisionShapeFullBlock(level, above);
	}

	/** Whether somebody paddles against a flow. The direction of the paddling may have any length, 0 for none. */
	public static boolean paddlingUpstream(byte flow, double paddleX, double paddleZ) {
		return flow != 0 && ChunkCurrent.x(flow) * paddleX + ChunkCurrent.z(flow) * paddleZ < -1.0e-5;
	}

	/** Least upward speed, blocks a tick, of a boat that a step of the river has pushed under while somebody paddles it upstream. */
	public static double stepLift(byte flow, boolean underwater, boolean paddlingUpstream) {
		return underwater && paddlingUpstream && flow != 0 ? STEP_LIFT : 0;
	}

	/**
	 * What a flow adds to the speed of a boat along its direction, blocks a tick. It never slows a boat and never works against
	 * somebody who paddles upstream.
	 */
	public static double push(byte flow, double speedX, double speedZ, double paddleX, double paddleZ) {
		if (flow == 0 || paddlingUpstream(flow, paddleX, paddleZ)) {
			return 0;
		}
		double strength = ChunkCurrent.strength(flow), along = speedX * ChunkCurrent.x(flow) + speedZ * ChunkCurrent.z(flow);
		return Math.max(0, Math.min(DRIFT_PUSH * strength, DRIFT_SPEED * strength - along));
	}
}
