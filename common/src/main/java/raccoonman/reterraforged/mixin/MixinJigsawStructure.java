package raccoonman.reterraforged.mixin;

import java.util.List;
import java.util.Optional;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasBinding;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import raccoonman.reterraforged.world.worldgen.structure.PresetStructurePlacement;
import raccoonman.reterraforged.world.worldgen.structure.VillageSupport;

@Mixin(JigsawStructure.class)
abstract class MixinJigsawStructure {
	@Shadow @Final private HeightProvider startHeight;
	@Shadow @Final private List<PoolAliasBinding> poolAliases;

	@WrapOperation(method = "findGenerationPoint", at = @At(value = "INVOKE", target =
		"Lnet/minecraft/world/level/levelgen/structure/pools/JigsawPlacement;addPieces(Lnet/minecraft/world/level/levelgen/structure/Structure$GenerationContext;Lnet/minecraft/core/Holder;Ljava/util/Optional;ILnet/minecraft/core/BlockPos;ZLjava/util/Optional;ILnet/minecraft/world/level/levelgen/structure/pools/alias/PoolAliasLookup;Lnet/minecraft/world/level/levelgen/structure/pools/DimensionPadding;Lnet/minecraft/world/level/levelgen/structure/templatesystem/LiquidSettings;)Ljava/util/Optional;"), require = 0)
	private Optional<Structure.GenerationStub> reterraforged$fitStructure(Structure.GenerationContext context,
			Holder<StructureTemplatePool> pool, Optional<ResourceLocation> name, int depth, BlockPos origin,
			boolean expand, Optional<Heightmap.Types> projection, int radius, PoolAliasLookup aliases,
			DimensionPadding padding, LiquidSettings liquids, Operation<Optional<Structure.GenerationStub>> original) {
		Structure structure = (Structure) (Object) this;
		return PresetStructurePlacement.place(structure, context, origin, padding,
			() -> startHeight.sample(context.random(), new WorldGenerationContext(context.chunkGenerator(), context.heightAccessor())),
			pos -> original.call(context, pool, name, depth, pos, expand, projection, radius,
				origin.equals(pos) ? VillageSupport.forStart(structure, context, aliases) : PoolAliasLookup.create(poolAliases, pos, context.seed()),
				padding, liquids));
	}
}
