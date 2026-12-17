package raccoonman.reterraforged.mixin.roadweaver;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverPreview;

@Pseudo
@Mixin(targets = "net.shiroha233.roadweaver.structures.precompute.StructureInjector", remap = false)
abstract class MixinRoadWeaverStructureInjector {
	@WrapMethod(method = "injectPendingStructures", remap = false)
	private static void reterraforged$deferRoadWeaverStarts(ServerLevel level, ChunkAccess chunk, Operation<Void> original) {
		RoadWeaverPreview.onStructureStarts(level, chunk, () -> original.call(level, chunk));
	}
}
