package raccoonman.reterraforged.mixin.roadweaver;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverHooks;
import raccoonman.reterraforged.world.worldgen.RoadPrediction;

/** A predicted structure's biome test, never the placement or a height request. */
@Pseudo
@Mixin(targets = "net.shiroha233.roadweaver.search.StructurePredictor", remap = false)
abstract class MixinRoadWeaverStructureBiome {
	@WrapMethod(method = "predictOverworldStructuresInRect(Lnet/minecraft/server/level/ServerLevel;IIIIZLjava/util/List;Ljava/util/List;)Ljava/util/List;",
		remap = false, require = 0)
	private static List<Object> reterraforged$checkPredictions(ServerLevel level, int left, int top, int right, int bottom,
			boolean filter, List<String> allowed, List<String> denied, Operation<List<Object>> original) {
		if (!filter) return original.call(level, left, top, right, bottom, false, allowed, denied);
		return RoadWeaverHooks.predict(level, () -> original.call(level, left, top, right, bottom, true, allowed, denied));
	}

	@WrapOperation(method = "predictOverworldStructuresInRect(Lnet/minecraft/server/level/ServerLevel;IIIIZLjava/util/List;Ljava/util/List;)Ljava/util/List;",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/biome/BiomeSource;getNoiseBiome(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;"),
		remap = false, require = 0)
	private static Holder<Biome> reterraforged$predictBiome(BiomeSource source, int x, int y, int z, Climate.Sampler sampler, Operation<Holder<Biome>> original) {
		return RoadPrediction.biome(source, x, y, z, sampler, () -> original.call(source, x, y, z, sampler));
	}
}
