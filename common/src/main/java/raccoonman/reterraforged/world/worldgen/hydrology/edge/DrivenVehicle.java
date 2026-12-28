package raccoonman.reterraforged.world.worldgen.hydrology.edge;

import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

/** Only the driver of a boat or a living mount owns its movement. */
public final class DrivenVehicle {
	/** A boat whose turn itself would carry a seat across the held edge. */
	public interface Steering {
		void reterraforged$cancelTurn();
	}

	private DrivenVehicle() {}

	public static boolean eligible(Entity root) {
		return root instanceof Boat || root instanceof LivingEntity;
	}

	public static boolean controlled(Entity root, Player player) {
		return eligible(root) && root != player
			&& root.getControllingPassenger() == player && player.getRootVehicle() == root && root.isAlive();
	}

	static void collect(Entity root, double dx, double dz, float yaw, Predicate<ChunkPos> needed, Set<ChunkPos> hits) {
		EdgeSweep.collect(root.getBoundingBox(), dx, dz, needed, hits);
		if (root instanceof LivingEntity living && root.onGround()) {
			var boots = living.getItemBySlot(EquipmentSlot.FEET).getEnchantments();
			for (var enchantment : boots.keySet()) {
				if (enchantment.is(Enchantments.FROST_WALKER)) {
					int radius = Math.min(16, 2 + boots.getLevel(enchantment));
					EdgeSweep.frost(root.getX(), root.getZ(), dx, dz, radius, needed, hits);
				}
			}
		}
		if (!root.isVehicle()) return;
		for (var rider : root.getPassengers()) {
			Vec3 offset = root.getPassengerRidingPosition(rider).subtract(root.position());
			Vec3 next = seat(root.position(), dx, dz, offset, yaw - root.getYRot()).subtract(rider.getVehicleAttachmentPoint(root));
			collect(rider, next.x - rider.getX(), next.z - rider.getZ(), rider.getYRot(), needed, hits);
		}
	}

	static Vec3 seat(Vec3 pivot, double dx, double dz, Vec3 offset, float turn) {
		return pivot.add(dx, 0, dz).add(offset.yRot(-turn * Mth.DEG_TO_RAD));
	}

	public static void settle(Entity root) {
		for (var rider : root.getPassengers()) {
			root.positionRider(rider);
			settle(rider);
		}
	}
}
