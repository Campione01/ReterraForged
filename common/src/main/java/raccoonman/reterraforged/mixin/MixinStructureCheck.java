package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.LevelHeightAccessor;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.StructureProbe;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateChunkPresence;

@Mixin(StructureCheck.class)
abstract class MixinStructureCheck {

	@Shadow @Final private LevelHeightAccessor heightAccessor;

	@Inject(method = "checkStart", at = @At("HEAD"))
	private void reterraforged$checkStructureSearchTime(CallbackInfoReturnable<StructureCheckResult> callback) {
		if (HydrologySearch.active(this.heightAccessor)) HydrologySearch.checkTime();
	}

	// Vanilla has already consulted its loaded starts. Older stored starts may predate the current placement.
	@WrapOperation(method = "checkStart", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/levelgen/structure/StructureCheck;tryLoadFromStorage(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/levelgen/structure/Structure;ZJ)Lnet/minecraft/world/level/levelgen/structure/StructureCheckResult;"))
	private StructureCheckResult reterraforged$skipStructureScan(StructureCheck check, ChunkPos chunk, Structure structure,
			boolean skipReferenced, long packed, Operation<StructureCheckResult> original, ChunkPos origin,
			Structure requested, StructurePlacement placement, boolean skipKnown) {
		if (!HydrologySearch.active(this.heightAccessor)) return original.call(check, chunk, structure, skipReferenced, packed);
		if (this.heightAccessor instanceof ServerLevel level && LocateChunkPresence.rejectsNewCandidate(level, chunk, placement)) {
			return StructureCheckResult.START_NOT_PRESENT;
		}
		return StructureCheckResult.CHUNK_LOAD_NEEDED;
	}

	// The whole check and not only its call of the structure, which another mod may answer itself without passing it on.
	@WrapMethod(method = "canCreateStructure")
	private boolean reterraforged$probeGenerationPoint(ChunkPos chunk, Structure structure, Operation<Boolean> original) {
		StructureProbe.enter();
		try {
			return original.call(chunk, structure);
		} finally {
			StructureProbe.exit();
		}
	}
}
