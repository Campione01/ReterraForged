package com.moepus.byepregen.mixin.surface.biome;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.world.level.levelgen.SurfaceSystem;

/** Only the mark of a mixin in this package is needed. */
@Mixin(SurfaceSystem.class)
abstract class MixinCacheMark {
	@Inject(method = "buildSurface", at = @At("HEAD"))
	private void test$mark(CallbackInfo callback) {
	}
}
