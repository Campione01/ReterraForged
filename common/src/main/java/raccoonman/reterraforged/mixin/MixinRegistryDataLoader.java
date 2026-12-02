package raccoonman.reterraforged.mixin;

import java.util.Map;
import java.util.Optional;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.serialization.Decoder;

import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.WritableRegistry;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.dimension.DimensionType;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights;

@Mixin(RegistryDataLoader.class)
abstract class MixinRegistryDataLoader {

	@Shadow
	static <E> void loadContentsFromManager(ResourceManager resources, RegistryOps.RegistryInfoLookup lookup,
			WritableRegistry<E> registry, Decoder<E> decoder, Map<ResourceKey<?>, Exception> errors) {
		throw new AssertionError();
	}

	@WrapMethod(method = "loadContentsFromManager")
	private static <E> void reterraforged$loadDimensionTypes(ResourceManager resources, RegistryOps.RegistryInfoLookup lookup,
			WritableRegistry<E> registry, Decoder<E> decoder, Map<ResourceKey<?>, Exception> errors, Operation<Void> original) {
		OverworldTerrainHeights.load(resources, lookup, registry, MixinRegistryDataLoader::loadContentsFromManager,
			() -> original.call(resources, lookup, registry, decoder, errors));
	}

	@ModifyExpressionValue(method = "loadElementFromResource", at = @At(value = "INVOKE",
		target = "Lcom/mojang/serialization/DataResult;getOrThrow()Ljava/lang/Object;", remap = false), require = 1)
	private static Object reterraforged$widenDecodedType(Object decoded, @Local(argsOnly = true) WritableRegistry<?> registry,
			@Local(argsOnly = true) ResourceKey<?> key, @Local(argsOnly = true) LocalRef<RegistrationInfo> registration) {
		// NeoForge wraps the result in Optional after evaluating its resource condition.
		Object value = decoded instanceof Optional<?> optional ? optional.orElse(null) : decoded;
		if (value instanceof DimensionType dimensionType) {
			var widened = OverworldTerrainHeights.widen(registry, key, dimensionType);
			if (widened != dimensionType) {
				var info = registration.get();
				if (info.knownPackInfo().isPresent()) {
					// The client must receive this value instead of looking up its unmodified local JSON.
					registration.set(new RegistrationInfo(Optional.empty(), info.lifecycle()));
				}
				return decoded instanceof Optional<?> ? Optional.of(widened) : widened;
			}
		}
		return decoded;
	}
}
