package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.component.MapPostProcessing;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.locate.ExplorerMapMarker;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(MapItem.class)
class MixinMapItem {
	@WrapMethod(method = "renderBiomePreviewMap")
	private static void reterraforged$limitBiomePreview(ServerLevel level, ItemStack map, Operation<Void> original) {
		if (!HydrologySearch.enabled(level)) {
			original.call(level, map);
			return;
		}
		try (HydrologySearch.Scope scope = HydrologySearch.open(level, false)) {
			original.call(level, map);
		} catch (HydrologySearch.Limit | HydrologySearch.Unavailable incomplete) {
			// Vanilla samples the entire preview before painting any pixels. The caller can still add the target marker.
		}
	}

	@WrapOperation(method = "renderBiomePreviewMap", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerLevel;getBiome(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/Holder;"))
	private static Holder<Biome> reterraforged$sampleReadyPreviewBiome(ServerLevel level, BlockPos position,
			Operation<Holder<Biome>> original) {
		if (HydrologySearch.active(level)) HydrologySearch.checkTime();
		return original.call(level, position);
	}

	@WrapMethod(method = "lockMap")
	private static void reterraforged$lockWithPendingPreview(Level level, ItemStack stack, Operation<Void> original) {
		if (!reterraforged$canDefer(level, stack) || !PendingExplorerMaps.deferOperation(level, stack, MapPostProcessing.LOCK)) {
			original.call(level, stack);
		}
	}

	@WrapMethod(method = "scaleMap")
	private static void reterraforged$scaleWithPendingTarget(ItemStack stack, Level level, Operation<Void> original) {
		if (!reterraforged$canDefer(level, stack) || !PendingExplorerMaps.deferOperation(level, stack, MapPostProcessing.SCALE)) {
			original.call(stack, level);
		}
	}

	@Unique
	private static boolean reterraforged$canDefer(Level level, ItemStack stack) {
		return level instanceof ServerLevel server && (HydrologySearch.enabled(server) || ExplorerMapMarker.isPending(stack));
	}

	@WrapMethod(method = "getUpdatePacket")
	private Packet<?> reterraforged$sendMapMetadata(ItemStack stack, Level level, Player player, Operation<Packet<?>> original) {
		if (player instanceof ServerPlayer viewer && ExplorerMapMarker.isPending(stack) && PendingExplorerMaps.enabled(viewer.serverLevel())) {
			return PendingExplorerMaps.pendingPacket(viewer, stack);
		}
		return original.call(stack, level, player);
	}

	@WrapMethod(method = "getSavedData(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/Level;)Lnet/minecraft/world/level/saveddata/maps/MapItemSavedData;")
	private static MapItemSavedData reterraforged$avoidPlaceholderMapData(ItemStack stack, Level level, Operation<MapItemSavedData> original) {
		if (level instanceof ServerLevel server && ExplorerMapMarker.isPending(stack) && PendingExplorerMaps.enabled(server)) return null;
		return original.call(stack, level);
	}

	@WrapOperation(method = "inventoryTick", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/item/MapItem;update(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/saveddata/maps/MapItemSavedData;)V"))
	private void reterraforged$preservePreview(MapItem item, Level level, Entity holder, MapItemSavedData data,
			Operation<Void> original, ItemStack stack) {
		if (level instanceof ServerLevel server && HydrologySearch.enabled(server)) {
			try (var scope = LocateTickAccounting.open(server)) {
				if (PendingExplorerMaps.painting(server, stack)) return;
				PendingExplorerMaps.trackTerrainMap(server, stack, data);
				if (PendingExplorerMaps.usesLoadedTerrain(server, data)) {
					original.call(item, level, holder, data);
					return;
				}
			}
		}
		original.call(item, level, holder, data);
	}

	@WrapMethod(method = "inventoryTick")
	private void reterraforged$avoidPendingMapLookup(ItemStack stack, Level level, Entity entity, int slot, boolean selected,
			Operation<Void> original) {
		if (!(level instanceof ServerLevel server) || !ExplorerMapMarker.isPending(stack) || !PendingExplorerMaps.enabled(server)) {
			original.call(stack, level, entity, slot, selected);
		} else if (entity instanceof ServerPlayer player) {
			ItemStack resolved = player.getInventory().getItem(slot);
			if (resolved.is(stack.getItem()) && !ExplorerMapMarker.isPending(resolved)) {
				original.call(resolved, server, entity, slot, selected);
			}
		}
	}

	@Inject(method = "update", at = @At("HEAD"))
	private void reterraforged$useLoadedTerrain(Level level, Entity holder, MapItemSavedData data, CallbackInfo ci,
			@Share("loadedTerrain") LocalBooleanRef loadedTerrain) {
		loadedTerrain.set(level instanceof ServerLevel server && HydrologySearch.enabled(server)
			&& PendingExplorerMaps.usesLoadedTerrain(server, data));
	}

	@WrapOperation(method = "update", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/Level;getChunk(II)Lnet/minecraft/world/level/chunk/LevelChunk;"))
	private LevelChunk reterraforged$skipUnloadedTerrain(Level level, int x, int z, Operation<LevelChunk> original,
			@Share("loadedTerrain") LocalBooleanRef loadedTerrain, @Share("emptyTerrain") LocalRef<LevelChunk> emptyTerrain) {
		if (!loadedTerrain.get()) return original.call(level, x, z);
		LevelChunk loaded = ((ServerLevel) level).getChunkSource().getChunkNow(x, z);
		if (loaded != null) return loaded;
		if (emptyTerrain.get() == null) {
			emptyTerrain.set(new EmptyLevelChunk(level, new ChunkPos(x, z), level.registryAccess()
				.registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.PLAINS)));
		}
		return emptyTerrain.get();
	}
}
