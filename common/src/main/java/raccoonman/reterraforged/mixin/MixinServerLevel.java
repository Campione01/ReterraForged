package raccoonman.reterraforged.mixin;

import java.util.function.Predicate;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.datafixers.util.Pair;

import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.storage.LevelStorageSource;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateChunkPresence;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;

@Mixin(ServerLevel.class)
class MixinServerLevel implements StructureLocateService.Host, LocateChunkPresence.Host {
	@Unique private LevelStructureLocateService reterraforged$locateService;
	@Unique private boolean reterraforged$locateClosing;
	@Unique private volatile LocateChunkPresence reterraforged$locatePresence;

	@Inject(method = "<init>", at = @At("RETURN"))
	private void reterraforged$openLocatePresence(CallbackInfo callback,
			@Local(argsOnly = true) LevelStorageSource.LevelStorageAccess storage) {
		ServerLevel level = (ServerLevel) (Object) this;
		if (!HydrologySearch.enabled(level)) return;
		Class<?> scanner = level.getChunkSource().chunkScanner().getClass();
		// Both vanilla and C2ME's Anvil adapter read the same dimension region location table.
		if (scanner == IOWorker.class || scanner.getName().equals("com.ishland.c2me.rewrites.chunkio.common.C2MEStorageVanillaInterface")) {
			try (var accounting = LevelStructureLocateService.enabled(level) ? LocateTickAccounting.open(level) : null) {
				this.reterraforged$locatePresence = LocateChunkPresence.open(
					storage.getDimensionPath(level.dimension()).resolve("region"), Util.ioPool());
			}
		}
	}

	@Inject(method = "addNewPlayer", at = @At("RETURN"), require = 0)
	private void reterraforged$playerJoined(CallbackInfo callback) {
		var server = ((ServerLevel) (Object) this).getServer();
		((WorldGenTracker.Host) server).reterraforged$generation().playerJoined();
	}

	@Override
	public LocateChunkPresence reterraforged$locateChunkPresence() {
		return this.reterraforged$locatePresence;
	}

	@Inject(method = "onStructureStartsAvailable", at = @At("HEAD"))
	private void reterraforged$recordLocatePresence(ChunkAccess chunk, CallbackInfo callback) {
		LocateChunkPresence presence = this.reterraforged$locatePresence;
		if (presence != null) {
			ServerLevel level = (ServerLevel) (Object) this;
			try (var accounting = LevelStructureLocateService.enabled(level) ? LocateTickAccounting.open(level) : null) {
				presence.onStartsAvailable(chunk.getPos());
			}
		}
	}

	@Override
	public StructureLocateService reterraforged$structureLocateService() {
		if (!LevelStructureLocateService.asyncEnabled()) return null;
		return this.reterraforged$locateEngine(true);
	}

	@Override
	public LevelStructureLocateService reterraforged$mapRecovery(boolean create) {
		if (LevelStructureLocateService.asyncEnabled()) return null;
		return this.reterraforged$locateEngine(create);
	}

	@Unique
	private LevelStructureLocateService reterraforged$locateEngine(boolean create) {
		if (create && this.reterraforged$locateService == null && !this.reterraforged$locateClosing) {
			this.reterraforged$locateService = LevelStructureLocateService.create((ServerLevel) (Object) this);
		}
		return this.reterraforged$locateService;
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void reterraforged$closeLocateService(CallbackInfo callback) {
		this.reterraforged$locateClosing = true;
		if (this.reterraforged$locateService != null) this.reterraforged$locateService.close();
	}

	@Inject(method = "close", at = @At("RETURN"))
	private void reterraforged$finishClosingLocateService(CallbackInfo callback) {
		if (this.reterraforged$locateService != null) this.reterraforged$locateService.finishClose();
		this.reterraforged$locateService = null;
	}

	@WrapMethod(method = "findClosestBiome3d")
	private Pair<BlockPos, Holder<Biome>> reterraforged$limitBiomeSearch(Predicate<Holder<Biome>> predicate, BlockPos origin,
			int radius, int horizontalStep, int verticalStep, Operation<Pair<BlockPos, Holder<Biome>>> original) {
		if (!HydrologySearch.enabled((ServerLevel) (Object) this)) {
			return original.call(predicate, origin, radius, horizontalStep, verticalStep);
		}
		try (HydrologySearch.Scope scope = HydrologySearch.openSearch((ServerLevel) (Object) this)) {
			HydrologySearch.checkTime();
			Pair<BlockPos, Holder<Biome>> found = original.call(predicate, origin, radius, horizontalStep, verticalStep);
			HydrologySearch.checkTime();
			return found;
		} catch (HydrologySearch.Limit | HydrologySearch.Unavailable incomplete) {
			return null;
		}
	}
}
