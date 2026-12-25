package raccoonman.reterraforged.mixin.current;

import net.minecraft.world.entity.vehicle.Boat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import raccoonman.reterraforged.world.worldgen.hydrology.current.CurrentHooks;

@Mixin(Boat.class)
abstract class MixinBoatCurrent {
    @Shadow private Boat.Status status;
    @Shadow private boolean inputUp;
    @Shadow private boolean inputDown;

    // Vanilla only reaches this move on the side controlling the boat (client for a player rider, server for an empty boat).
    // Leave full submersion, falling-water buoyancy and vanilla ejection alone; this is strictly a surface current.
    @ModifyArg(method = "tick", index = 1, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/vehicle/Boat;move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V"))
    private Vec3 reterraforged$applySurfaceCurrent(Vec3 velocity) {
        return this.status != Boat.Status.IN_AIR && this.status != Boat.Status.ON_LAND
            ? CurrentHooks.moveBoat((Boat) (Object) this, this.status, velocity, this.inputUp, this.inputDown) : velocity;
    }
}
