package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import raccoonman.reterraforged.config.WorldgenOptions;
import raccoonman.reterraforged.world.worldgen.util.RegionChunkMemo;

@Mixin(WorldGenRegion.class)
abstract class MixinWorldGenRegionCache {
    @Unique private volatile RegionChunkMemo<ChunkAccess> reterraforged$last;

    @WrapMethod(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;", require = 1)
    private ChunkAccess reterraforged$lookup(int x, int z, ChunkStatus status, boolean required, Operation<ChunkAccess> original) {
        if (!WorldgenOptions.regionCache()) return original.call(x, z, status, required);
        var entry = this.reterraforged$last;
        ChunkAccess hit = entry == null ? null : entry.find(x, z, status, required);
        if (hit != null && hit.getPersistedStatus() == status) return hit;
        ChunkAccess result = original.call(x, z, status, required);
        if (result != null && result.getPersistedStatus() == status) {
            this.reterraforged$last = new RegionChunkMemo<>(x, z, status, required, result);
        }
        return result;
    }
}
