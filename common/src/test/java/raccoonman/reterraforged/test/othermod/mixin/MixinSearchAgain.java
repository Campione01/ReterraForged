package raccoonman.reterraforged.test.othermod.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.mojang.datafixers.util.Pair;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import raccoonman.reterraforged.test.othermod.OtherMod;

@Mixin(ChunkGenerator.class)
abstract class MixinSearchAgain {
	@Shadow
	public abstract Pair<BlockPos, Holder<Structure>> findNearestMapStructure(ServerLevel level, HolderSet<Structure> wanted, BlockPos origin,
		int radius, boolean skipKnown);

	@Inject(method = "findNearestMapStructure", at = @At("HEAD"), cancellable = true)
	private void otherMod$searchAgain(ServerLevel level, HolderSet<Structure> wanted, BlockPos origin, int radius, boolean skipKnown,
			CallbackInfoReturnable<Pair<BlockPos, Holder<Structure>>> callback) {
		for (Holder<Structure> structure : wanted) {
			var searches = OtherMod.SEARCHED.get(structure);
			if (searches == null) continue;
			Pair<BlockPos, Holder<Structure>> found = null;
			for (int i = 0; found == null && i < searches.size(); i++) {
				var own = searches.get(i);
				found = this.findNearestMapStructure(level, HolderSet.direct(own.structure()), own.origin(), own.radius(), skipKnown);
			}
			callback.setReturnValue(found);
			return;
		}
	}
}
