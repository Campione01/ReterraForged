package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.server.WorldLoader;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights;

@Mixin(WorldLoader.class)
abstract class MixinWorldLoader {

	@WrapOperation(method = "load", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/WorldLoader$WorldDataSupplier;"
		+ "get(Lnet/minecraft/server/WorldLoader$DataLoadContext;)Lnet/minecraft/server/WorldLoader$DataLoadOutput;"), require = 1)
	private static <D> WorldLoader.DataLoadOutput<D> reterraforged$captureDimensionCensus(WorldLoader.WorldDataSupplier<D> supplier,
			WorldLoader.DataLoadContext context, Operation<WorldLoader.DataLoadOutput<D>> original) {
		var output = original.call(supplier, context);
		OverworldTerrainHeights.capture(context.datapackWorldgen(), context.datapackDimensions(), output.finalDimensions());
		return output;
	}
}
