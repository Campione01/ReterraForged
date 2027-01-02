package raccoonman.reterraforged.mixin;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import com.mojang.datafixers.util.Either;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import raccoonman.reterraforged.world.worldgen.structure.VillageSupport;

@Mixin(SinglePoolElement.class)
abstract class MixinVillageTemplate implements VillageSupport.Template {
	@Shadow @Final protected Either<ResourceLocation, StructureTemplate> template;

	@Override
	public @Nullable ResourceLocation reterraforged$villageTemplate() {
		return this.template.left().orElse(null);
	}
}
