package raccoonman.reterraforged.mixin.roadweaver;

import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverPreview;

@Mixin(ChunkGenerator.class)
abstract class MixinRoadWeaverChunkGenerator {
	@WrapOperation(method = "createReferences", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getAllStarts()Ljava/util/Map;"))
	private Map<Structure, StructureStart> reterraforged$publishPendingBeforeReferences(ChunkAccess neighbor,
			Operation<Map<Structure, StructureStart>> original, WorldGenLevel region, StructureManager manager, ChunkAccess center) {
		RoadWeaverPreview.beforeOrdinaryRead(region.getLevel(), neighbor);
		return original.call(neighbor);
	}
}
