package raccoonman.reterraforged.mixin;

import java.util.Iterator;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import raccoonman.reterraforged.world.worldgen.structure.VillageSupport;

@Mixin(targets = "net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer")
abstract class MixinVillagePlacer {
	// MixinPlugin sets this constant on Placer only after checking all three injected calls.
	@Unique private static boolean reterraforged$villageHooks;

	// One shuffled list per socket, including the fallback pool. The other iterators visit rotations and connectors.
	@ModifyExpressionValue(method = "tryPlacingChildren", at = @At(value = "INVOKE",
		target = "Ljava/util/List;iterator()Ljava/util/Iterator;", ordinal = 1, remap = false), require = 0)
	private Iterator<StructurePoolElement> reterraforged$houseChoices(Iterator<StructurePoolElement> choices,
			@Local(argsOnly = true) PoolAliasLookup aliases) {
		return reterraforged$villageHooks && aliases instanceof VillageSupport village ? village.candidates(choices) : choices;
	}

	@ModifyExpressionValue(method = "tryPlacingChildren", at = @At(value = "FIELD",
		target = "Lnet/minecraft/world/level/levelgen/structure/pools/JigsawPlacement$Placer;random:Lnet/minecraft/util/RandomSource;"),
		slice = @Slice(from = @At(value = "INVOKE", target = "Ljava/util/List;iterator()Ljava/util/Iterator;", ordinal = 1, remap = false)),
		require = 0)
	private RandomSource reterraforged$trialOrder(RandomSource original, @Local(argsOnly = true) PoolAliasLookup aliases) {
		return reterraforged$villageHooks && aliases instanceof VillageSupport village ? village.trialOrder(original) : original;
	}

	// The fourth box has the child's final rotation, height and expansion. No space or junction has been committed yet.
	@ModifyExpressionValue(method = "tryPlacingChildren", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/phys/shapes/Shapes;joinIsNotEmpty(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/BooleanOp;)Z"),
		require = 0)
	private boolean reterraforged$fitHouse(boolean occupied, @Local(argsOnly = true) PoolAliasLookup aliases,
			@Local(ordinal = 3) BoundingBox box, @Local(ordinal = 1) Rotation rotation, @Local(ordinal = 1) StructureBlockInfo connector) {
		return occupied || reterraforged$villageHooks && aliases instanceof VillageSupport village && village.defer(box, rotation, connector);
	}
}
