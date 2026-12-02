package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezeProtection;

@Mixin(ChunkSerializer.class)
abstract class MixinChunkSerializer {
	@Inject(method = "read", at = @At("RETURN"))
	private static void reterraforged$loadFluvialFreezeProtection(ServerLevel level, PoiManager poi, RegionStorageInfo storage,
		ChunkPos pos, CompoundTag root, CallbackInfoReturnable<ProtoChunk> cir) {
		FluvialFreezeProtection.read(cir.getReturnValue(), root);
	}

	@Inject(method = "write", at = @At("RETURN"))
	private static void reterraforged$saveFluvialFreezeProtection(ServerLevel level, ChunkAccess chunk, CallbackInfoReturnable<CompoundTag> cir) {
		FluvialFreezeProtection.write(chunk, cir.getReturnValue());
	}
}
