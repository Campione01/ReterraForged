package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.jetbrains.annotations.Nullable;

import net.minecraft.server.level.ChunkResult;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;

public interface LocateChunkAccess {
	void reterraforged$addLocateTicket(ChunkPos chunk, long id);

	void reterraforged$removeLocateTicket(ChunkPos chunk, long id);

	CompletableFuture<ChunkResult<ChunkAccess>> reterraforged$locateStarts(ChunkPos chunk);

	@Nullable ChunkAccess reterraforged$readyLocateStarts(ChunkPos chunk);

	/** Worker-safe read of a completed biome palette from the published visible-holder map. */
	@Nullable ChunkAccess reterraforged$readyPreviewBiomes(int x, int z);

	interface Rings {
		@Nullable List<ChunkPos> reterraforged$readyLocateRings(ConcentricRingsStructurePlacement placement);

		/** Every ring placement of the level with its positions, which may still be in the making. Server thread; never changes once it has any. */
		default Map<ConcentricRingsStructurePlacement, CompletableFuture<List<ChunkPos>>> reterraforged$locateRings() { return Map.of(); }
	}
}
