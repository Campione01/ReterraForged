package io.redspace.ironsspellbooks.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.world.level.levelgen.Beardifier;

/** The fixture supplies the resulting rigid list directly. */
@Mixin(Beardifier.class)
abstract class BeardifierMixin {
	@Inject(method = "forStructuresInChunk", at = @At("HEAD"))
	private static void irons_spellbooks$injectCustomTerrainAdaptation(CallbackInfoReturnable<Beardifier> result) {
	}
}
