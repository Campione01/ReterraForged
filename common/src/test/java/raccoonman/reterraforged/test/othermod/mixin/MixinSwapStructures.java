package raccoonman.reterraforged.test.othermod.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import net.minecraft.core.HolderSet;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import raccoonman.reterraforged.test.othermod.OtherMod;

@Mixin(ChunkGenerator.class)
abstract class MixinSwapStructures {
	@ModifyVariable(method = "findNearestMapStructure", at = @At("HEAD"), argsOnly = true)
	private HolderSet<Structure> otherMod$swap(HolderSet<Structure> wanted) {
		if (OtherMod.SWAPPED.isEmpty()) return wanted;
		return HolderSet.direct(wanted.stream().map(structure -> OtherMod.SWAPPED.getOrDefault(structure, structure)).toList());
	}
}
