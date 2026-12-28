package raccoonman.reterraforged.mixin;

import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.RiverWaits;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateChunkAccess;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTrace;

@Mixin(ServerChunkCache.class)
abstract class MixinServerChunkCache implements LocateChunkAccess, RiverWaits.Visible {
	@Unique
	private static final TicketType<Long> reterraforged$locateTicket = TicketType.create("rtf_structure_locate", Long::compare);

	@Shadow @Final private DistanceManager distanceManager;

	@Invoker("getChunkFutureMainThread")
	protected abstract CompletableFuture<ChunkResult<ChunkAccess>> reterraforged$invokeChunkFutureMainThread(
		int x, int z, ChunkStatus status, boolean load);

	@Override
	public void reterraforged$addLocateTicket(ChunkPos chunk, long id) {
		this.distanceManager.addTicket(reterraforged$locateTicket, chunk, ChunkLevel.byStatus(ChunkStatus.STRUCTURE_STARTS), id);
	}

	@Override
	public void reterraforged$removeLocateTicket(ChunkPos chunk, long id) {
		this.distanceManager.removeTicket(reterraforged$locateTicket, chunk, ChunkLevel.byStatus(ChunkStatus.STRUCTURE_STARTS), id);
	}

	@Override
	public CompletableFuture<ChunkResult<ChunkAccess>> reterraforged$locateStarts(ChunkPos chunk) {
		try (var suspended = HydrologySearch.suspend()) {
			return this.reterraforged$invokeChunkFutureMainThread(chunk.x, chunk.z, ChunkStatus.STRUCTURE_STARTS, false);
		}
	}

	@Override
	public ChunkAccess reterraforged$readyLocateStarts(ChunkPos chunk) {
		ChunkHolder holder = this.getVisibleChunkIfPresent(chunk.toLong());
		return holder == null ? null : holder.getChunkIfPresent(ChunkStatus.STRUCTURE_STARTS);
	}

	@Override
	public ChunkAccess reterraforged$readyPreviewBiomes(int x, int z) {
		// The visible holder map is published as a clone. This does not add a ticket or ask the main thread.
		ChunkHolder holder = this.getVisibleChunkIfPresent(ChunkPos.asLong(x, z));
		return holder == null ? null : holder.getChunkIfPresent(ChunkStatus.BIOMES);
	}

	@WrapMethod(method = "runDistanceManagerUpdates")
	private boolean reterraforged$suspendSearchDuringChunkUpdates(Operation<Boolean> original) {
		try (var suspended = HydrologySearch.suspend()) {
			return original.call();
		}
	}

	@Shadow
	@Final
	ServerLevel level;

	@Shadow
	@Final
	Thread mainThread;

	@Shadow
	private ChunkHolder getVisibleChunkIfPresent(long position) {
		throw new AssertionError();
	}

	@Override
	public GenerationChunkHolder reterraforged$visible(long position) {
		return this.getVisibleChunkIfPresent(position);
	}

	@Inject(method = "getChunk", at = @At("HEAD"), cancellable = true)
	private void reterraforged$readReadySearchChunk(int x, int z, ChunkStatus status, boolean load,
			CallbackInfoReturnable<ChunkAccess> callback) {
		if (load && LocateTrace.observing()) {
			ChunkHolder holder = this.getVisibleChunkIfPresent(ChunkPos.asLong(x, z));
			if (holder == null || holder.getChunkIfPresent(status) == null) LocateTrace.coldSyncRead();
		}
		boolean biomeLookup = status == ChunkStatus.BIOMES && !load;
		boolean onServerThread = Thread.currentThread() == this.mainThread;
		// A search beside the server thread gets no chunk at all here: it would wait for that thread, which generates what is missing.
		if (!HydrologySearch.active(this.level) || onServerThread && status != ChunkStatus.STRUCTURE_STARTS && !biomeLookup) {
			return;
		}
		HydrologySearch.checkTime();
		ChunkHolder holder = onServerThread ? this.getVisibleChunkIfPresent(ChunkPos.asLong(x, z)) : null;
		ChunkAccess chunk = holder == null ? null : holder.getChunkIfPresent(status);
		if (chunk != null || biomeLookup) {
			// A biome miss uses LevelReader's usual uncached, deadline-aware biome sampler.
			callback.setReturnValue(chunk);
			return;
		}
		HydrologySearch.requireReady(this.level, SectionPos.sectionToBlockCoord(x, 8), SectionPos.sectionToBlockCoord(z, 8));
		HydrologySearch.skip();
	}
}
