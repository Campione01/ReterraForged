package raccoonman.reterraforged.world.worldgen.hydrology.current;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Drift in the still parts of an open river. Swimmers retain control against the current. */
public final class SwimmerCurrent {
	// LivingEntity.travel sheds this fraction of horizontal speed after moving in water.
	private static final double SPEED = CurrentHooks.DRIFT_SPEED, WATER_DRAG = 0.2, PUSH = WATER_DRAG * SPEED;
	private static final double COMPONENT_CUTOFF = 0.003, STILL_PUSH = 0.0045;

	private SwimmerCurrent() {}

	public static Vec3 carry(byte flow, Vec3 velocity, float sideways, float forward, boolean navigating) {
		return carry(flow, velocity, navigating || sideways != 0 || forward != 0);
	}

	public static Vec3 carry(byte flow, Vec3 velocity, boolean steering) {
		if (flow == 0) return velocity;
		double x = ChunkCurrent.x(flow), z = ChunkCurrent.z(flow);
		double along = velocity.x * x + velocity.z * z;
		if (steering && along < 0) return velocity;
		double strength = ChunkCurrent.strength(flow);
		double limit = SPEED * strength;
		if (along >= limit) return velocity;
		// Match Entity.updateFluidHeightAndDoFluidPushing when starting from rest.
		boolean still = Math.abs(velocity.x) < COMPONENT_CUTOFF && Math.abs(velocity.z) < COMPONENT_CUTOFF;
		double push = PUSH * strength;
		if (still) push = Math.max(push, STILL_PUSH);
		push = Math.min(push, limit - along);

		double vx = velocity.x + x * push, vz = velocity.z + z * push;
		// aiStep clears each small component separately, even after a bend. For idle
		// drift, keep the proposed speed and use the nearer of zero and the cutoff
		// for an axis that would otherwise never start moving.
		if (!steering && !still && (Math.abs(vx) < COMPONENT_CUTOFF || Math.abs(vz) < COMPONENT_CUTOFF)) {
			boolean smallX = Math.abs(vx) < Math.abs(vz);
			double direction = smallX ? x : z;
			double speedSquared = vx * vx + vz * vz;
			double minimumSquared = COMPONENT_CUTOFF * COMPONENT_CUTOFF;
			if (Math.abs(direction) * (along + push) >= COMPONENT_CUTOFF / 2
					&& speedSquared >= 2 * minimumSquared && speedSquared <= limit * limit) {
				double small = Math.copySign(COMPONENT_CUTOFF, direction);
				double large = Math.copySign(Math.sqrt(speedSquared - minimumSquared), smallX ? vz : vx);
				return smallX ? new Vec3(small, velocity.y, large) : new Vec3(large, velocity.y, small);
			}
		}
		return new Vec3(vx, velocity.y, vz);
	}

	/** Clip only the river's push against each face, preserving the swimmer's own movement. */
	public static Vec3 slide(AABB body, Vec3 velocity, Vec3 moved, Iterable<VoxelShape> obstacles) {
		double dx = moved.x - velocity.x, dz = moved.z - velocity.z;
		for (var shape : obstacles) {
			if (shape.collide(Direction.Axis.X, body, dx) != dx) dx = 0;
			if (shape.collide(Direction.Axis.Z, body, dz) != dz) dz = 0;
			if (dx == 0 && dz == 0) return velocity;
		}
		return dx == moved.x - velocity.x && dz == moved.z - velocity.z ? moved : velocity.add(dx, 0, dz);
	}

	/** A flooded cave under a river does not share its current. Vanilla flow and bubble columns take precedence. */
	public static boolean stillRiver(BlockGetter level, BlockPos feet, int surface) {
		if (feet.getY() > surface || !CurrentHooks.isOpenWater(level, feet.atY(surface))) return false;
		var pos = feet.mutable();
		for (int y = feet.getY(); y <= surface; y++) {
			pos.setY(y);
			var state = level.getBlockState(pos);
			var fluid = state.getFluidState();
			if (state.is(Blocks.BUBBLE_COLUMN) || !fluid.is(Fluids.WATER) || !fluid.isSource()
					|| !state.getCollisionShape(level, pos).isEmpty()) return false;
		}
		return level.getFluidState(feet).getFlow(level, feet).lengthSqr() == 0;
	}
}
