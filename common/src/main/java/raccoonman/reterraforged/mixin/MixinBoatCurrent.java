package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.world.worldgen.hydrology.current.CurrentHooks;

@Mixin(Boat.class)
abstract class MixinBoatCurrent implements raccoonman.reterraforged.world.worldgen.hydrology.edge.DrivenVehicle.Steering {
	@Shadow private float deltaRotation;

	@Override public void reterraforged$cancelTurn() {
		this.deltaRotation = 0.0F;
	}

	@Shadow
	private Boat.Status status;
	@Shadow
	private boolean inputUp;
	@Shadow
	private boolean inputDown;

	// The game reaches this movement only on the side that controls the boat: the player's client, or the server for an empty boat. On
	// land and in the air nothing is asked. OptionalHooks.boatCurrents names it in the log should the game no longer have it.
	@ModifyArg(method = "tick", index = 1, require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/vehicle/Boat;move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V"))
	private Vec3 reterraforged$driftWithTheRiver(Vec3 velocity) {
		if (this.status == null || this.status == Boat.Status.IN_AIR || this.status == Boat.Status.ON_LAND) {
			return velocity;
		}
		return CurrentHooks.moveBoat((Boat) (Object) this, this.status, velocity, this.inputUp, this.inputDown);
	}
}
