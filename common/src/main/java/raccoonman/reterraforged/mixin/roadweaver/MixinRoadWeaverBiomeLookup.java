package raccoonman.reterraforged.mixin.roadweaver;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import raccoonman.reterraforged.world.worldgen.HydrologySearch;

/** Both the host and its optional shared-cache adapter call this lookup. Only the level cache samples terrain. */
@Pseudo
@Mixin(targets = "net.shiroha233.roadweaver.pathfinding.cache.BiomeLookupCache", remap = false)
abstract class MixinRoadWeaverBiomeLookup {
	@WrapMethod(method = "get(II)Ljava/lang/Object;", remap = false, require = 0)
	private Object reterraforged$lookupBiome(int x, int z, Operation<Object> original) {
		if (!getClass().getName().equals("net.shiroha233.roadweaver.pathfinding.cache.TerrainSamplingCache$LevelBiomeCache")) {
			return original.call(x, z);
		}
		return HydrologySearch.roadCost(() -> original.call(x, z));
	}
}
