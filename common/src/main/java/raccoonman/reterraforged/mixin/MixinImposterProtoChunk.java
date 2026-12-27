package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;

/** The chunk that the carvers of other chunks get to see once a chunk is full. */
@Mixin(ImposterProtoChunk.class)
abstract class MixinImposterProtoChunk {
	@Inject(method = "<init>", at = @At("RETURN"))
	private void reterraforged$takeCarverBiome(LevelChunk full, boolean allowWrites, CallbackInfo callback) {
		((CarverBiomeAccessor) this).reterraforged$setCarverBiome(((CarverBiomeAccessor) full).reterraforged$getCarverBiome());
	}
}
