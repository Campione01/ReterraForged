package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.server.ExplorationHooks;

// An entity in a Nether portal: the far side is known now, the transition comes after the portal delay (80 ticks in survival).
@Mixin(NetherPortalBlock.class)
class MixinNetherPortalBlock {

	@Inject(at = @At("HEAD"), method = "entityInside")
	private void reterraforged$explorePortal(BlockState state, Level level, BlockPos pos, Entity entity, CallbackInfo callback) {
		ExplorationHooks.portal(entity, level);
	}
}
