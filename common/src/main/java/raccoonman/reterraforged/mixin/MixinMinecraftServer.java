package raccoonman.reterraforged.mixin;

import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.storage.ServerLevelData;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.LocateSearches;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.biome.RTFClimateSampler;
import raccoonman.reterraforged.world.worldgen.cell.biome.spawn.SpawnFinderFix;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.SpawnIsland;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;

@Mixin(MinecraftServer.class)
class MixinMinecraftServer implements LocateTickAccounting.Host, LocateSearches.Host, WorldGenTracker.Host {
	@Unique private final WorldGenTracker reterraforged$generation = new WorldGenTracker();

	@Override
	public WorldGenTracker reterraforged$generation() {
		return this.reterraforged$generation;
	}

	@WrapMethod(method = "prepareLevels", require = 0)
	private void reterraforged$measureSpawn(ChunkProgressListener listener, Operation<Void> original) {
		if (!this.reterraforged$generation.enabled()) {
			original.call(listener);
			return;
		}
		long start = System.nanoTime();
		original.call(listener);
		this.reterraforged$generation.preparedSpawn(System.nanoTime() - start);
	}

	@ModifyExpressionValue(method = "runServer", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;initServer()Z"))
	private boolean reterraforged$serverReady(boolean ready) {
		if (ready) this.reterraforged$generation.serverReady();
		return ready;
	}

	@Unique private @Nullable LocateTickAccounting reterraforged$locateTickAccounting;
	@Unique private @Nullable LocateTickAccounting.ServerTickEvent reterraforged$locateServerTick;
	@Unique private @Nullable LocateSearches reterraforged$locateSearches;

	@Override
	public @Nullable LocateTickAccounting reterraforged$locateTickAccounting(boolean create) {
		if (create && this.reterraforged$locateTickAccounting == null) {
			MinecraftServer server = (MinecraftServer) (Object) this;
			this.reterraforged$locateTickAccounting = new LocateTickAccounting(server.getTickCount());
		}
		return this.reterraforged$locateTickAccounting;
	}

	@Override
	public LocateSearches reterraforged$locateSearches() {
		if (this.reterraforged$locateSearches == null) this.reterraforged$locateSearches = new LocateSearches();
		return this.reterraforged$locateSearches;
	}

	@Inject(method = "tickChildren", at = @At("HEAD"))
	private void reterraforged$serviceStructureLocate(BooleanSupplier haveTime, CallbackInfo callback) {
		MinecraftServer server = (MinecraftServer) (Object) this;
		if (this.reterraforged$locateTickAccounting != null) {
			this.reterraforged$locateTickAccounting.advanceTo(server.getTickCount());
		}
		LevelStructureLocateService.tick(server);
		if (this.reterraforged$locateSearches != null) this.reterraforged$locateSearches.tick();
	}

	@Inject(method = "tickServer", at = @At("HEAD"))
	private void reterraforged$beginLocateServerTick(BooleanSupplier haveTime, CallbackInfo callback) {
		this.reterraforged$locateServerTick = LocateTickAccounting.ServerTickEvent.start();
	}

	@Inject(method = "tickServer", at = @At("RETURN"))
	private void reterraforged$endLocateServerTick(BooleanSupplier haveTime, CallbackInfo callback) {
		if (this.reterraforged$locateServerTick != null) {
			this.reterraforged$locateServerTick.finish(((MinecraftServer) (Object) this).getTickCount());
			this.reterraforged$locateServerTick = null;
		}
	}

	@Inject(method = "stopServer", at = @At("HEAD"))
	private void reterraforged$stopLocateSearches(CallbackInfo callback) {
		if (this.reterraforged$locateSearches != null) this.reterraforged$locateSearches.close();
	}

	// The only wait in stopServer is that of the loop which runs until the levels have no chunk work left. Should another mod have replaced
	// the loop, a stopping server only waits longer for landmasses (LazyFluvialOverlay.serverStopPass).
	@Inject(method = "stopServer", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;waitUntilNextTick()V"))
	private void reterraforged$passStopLoop(CallbackInfo callback) {
		ExplorationHooks.serverStopPass((MinecraftServer) (Object) this);
	}

	@Inject(method = "stopServer", at = @At("RETURN"))
	private void reterraforged$finishLocateTickAccounting(CallbackInfo callback) {
		if (this.reterraforged$locateTickAccounting != null) {
			this.reterraforged$locateTickAccounting.finish();
		}
		String report = this.reterraforged$generation.finish();
		if (report != null) RTFCommon.LOGGER.info("{}", report);
	}

	@Inject(method = "reloadResources", at = @At("RETURN"))
	private void reterraforged$invalidateStructureLocate(Collection<String> packs, CallbackInfoReturnable<CompletableFuture<Void>> callback) {
		LevelStructureLocateService.invalidateAfterReload((MinecraftServer) (Object) this, callback.getReturnValue());
	}

	@WrapMethod(method = "pollTask")
	private boolean reterraforged$suspendSearchWhilePolling(Operation<Boolean> original) {
		try (var suspended = HydrologySearch.suspend()) {
			return original.call();
		}
	}

	@Inject(
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/biome/Climate$Sampler;findSpawnPosition()Lnet/minecraft/core/BlockPos;"
		),
		method = "setInitialSpawn"
	)
    private static void findSpawnPosition(ServerLevel serverLevel, ServerLevelData serverLevelData, boolean bl, boolean bl2, CallbackInfo callback) {
		if(!serverLevel.dimension().equals(Level.OVERWORLD)) {
			return;
		}
		RandomState randomState = serverLevel.getChunkSource().randomState();
		Climate.Sampler sampler = randomState.sampler();
		serverLevel.registryAccess().lookup(RTFRegistries.PRESET).flatMap((registry) -> {
			return registry.get(Preset.KEY);
		}).ifPresent((preset) -> {
			if((Object) randomState instanceof RTFRandomState rtfRandomState && rtfRandomState.generatorContext() != null && (Object) sampler instanceof RTFClimateSampler rtfClimateSampler) {
				BlockPos searchCenter = preset.value().world().properties.spawnType.getSearchCenter(rtfRandomState.generatorContext());
				rtfClimateSampler.setSpawnSearchCenter(searchCenter);
				rtfClimateSampler.setSpawnPenaltyOrigin(SpawnFinderFix.penaltyOrigin(preset.value(), searchCenter));
				rtfClimateSampler.setSpawnLand(SpawnFinderFix.settlesOnLandscape(preset.value())
					? spawnIsland(rtfRandomState.generatorContext(), serverLevel.getSeed(), searchCenter) : null);
			}
		});
    }

	// Only a REALISTIC world reaches this, so with REALISTIC off no hydrology class is loaded.
	@Unique
	private static RTFClimateSampler.SpawnLand spawnIsland(GeneratorContext context, long seed, BlockPos searchCenter) {
		return SpawnIsland.of(context, seed, searchCenter);
	}
}
