package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.saveddata.maps.MapDecorationType;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService;

@Mixin(ExplorationMapFunction.class)
abstract class MixinExplorationMapFunction {
	@Shadow @Final private byte zoom;
	@Shadow @Final private Holder<MapDecorationType> mapDecoration;

	@WrapMethod(method = "run")
	private ItemStack reterraforged$measureExplorationMap(ItemStack input, LootContext context, Operation<ItemStack> original) {
		if (!HydrologySearch.enabled(context.getLevel())) return original.call(input, context);
		try (var scope = LocateTickAccounting.open(context.getLevel())) {
			return original.call(input, context);
		}
	}

	@WrapOperation(method = "run", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/item/MapItem;create(Lnet/minecraft/world/level/Level;IIBZZ)Lnet/minecraft/world/item/ItemStack;"))
	private ItemStack reterraforged$installWarmMap(Level level, int x, int z, byte scale, boolean tracking, boolean unlimited,
			Operation<ItemStack> original, @Share("opening") LocalRef<PendingExplorerMaps.Opening> opening) {
		if (opening.get() == null || !(level instanceof ServerLevel server)) {
			return original.call(level, x, z, scale, tracking, unlimited);
		}
		try (var scope = LocateTickAccounting.open(server)) {
			return original.call(level, x, z, scale, tracking, unlimited);
		}
	}

	@WrapOperation(method = "run", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/saveddata/maps/MapItemSavedData;addTargetDecoration(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/BlockPos;Ljava/lang/String;Lnet/minecraft/core/Holder;)V"))
	private void reterraforged$decorateWarmMap(ItemStack map, BlockPos target, String key, Holder<MapDecorationType> decoration,
			Operation<Void> original, ItemStack input, LootContext context,
			@Share("opening") LocalRef<PendingExplorerMaps.Opening> opening) {
		if (opening.get() == null) {
			original.call(map, target, key, decoration);
			return;
		}
		try (var scope = LocateTickAccounting.open(context.getLevel())) {
			original.call(map, target, key, decoration);
		}
	}

	// The invocation has already applied the loot conditions and read the actual ORIGIN.
	@WrapOperation(method = "run", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerLevel;findNearestMapStructure(Lnet/minecraft/tags/TagKey;Lnet/minecraft/core/BlockPos;IZ)Lnet/minecraft/core/BlockPos;"))
	private BlockPos reterraforged$openExplorationMap(ServerLevel level, TagKey<Structure> destination, BlockPos origin,
			int radius, boolean skipKnown, Operation<BlockPos> original, ItemStack input, LootContext context,
			@Share("opening") LocalRef<PendingExplorerMaps.Opening> opening) {
		if (!HydrologySearch.enabled(level)) return original.call(level, destination, origin, radius, skipKnown);
		var service = StructureLocateService.get(level);
		if (service == null) return original.call(level, destination, origin, radius, skipKnown);
		var result = PendingExplorerMaps.open(level, service, new StructureLocateService.Query(destination, origin, radius, skipKnown),
			this.zoom, this.mapDecoration, input);
		opening.set(result);
		return result.target();
	}

	@WrapOperation(method = "run", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/item/MapItem;renderBiomePreviewMap(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/ItemStack;)V"))
	private void reterraforged$deferPreview(ServerLevel level, ItemStack map, Operation<Void> original,
			@Share("opening") LocalRef<PendingExplorerMaps.Opening> opening) {
		var result = opening.get();
		if (result == null || result.target() == null) original.call(level, map);
		else PendingExplorerMaps.deferWarmPreview(level, map, result.target(), this.zoom, this.mapDecoration);
	}

	@ModifyReturnValue(method = "run", at = @At("RETURN"))
	private ItemStack reterraforged$givePendingMap(ItemStack vanilla, @Share("opening") LocalRef<PendingExplorerMaps.Opening> opening) {
		var result = opening.get();
		return result == null || result.pending() == null ? vanilla : result.pending();
	}
}
