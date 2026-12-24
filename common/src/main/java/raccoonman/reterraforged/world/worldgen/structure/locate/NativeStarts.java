package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverPreview;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/**
 * Gets the structure starts of single chunks from the chunk system for a search beside the server thread. The search asks and waits; the
 * server thread only passes the request on and looks for the result in later ticks.
 */
final class NativeStarts {
	/** {@link LevelStructureLocateService} numbers its tickets from 1 up. A search has one ticket at a time. */
	private static final long TICKET_ID = -1L;
	/** A ticket counts from the next tick on. A level that ignores it for this long, 10 s, is not served any more. */
	private static final int MAX_UNLOADED_TICKS = 200;

	private final ServerLevel level;
	private final LocateChunkAccess chunks;
	private final BiFunction<ServerLevel, ChunkPos, RoadWeaverPreview.Lease> beginPreview;
	private final AtomicReference<Request> current = new AtomicReference<>();
	private volatile boolean closed;

	NativeStarts(ServerLevel level, LocateChunkAccess chunks, BiFunction<ServerLevel, ChunkPos, RoadWeaverPreview.Lease> beginPreview) {
		this.level = level;
		this.chunks = chunks;
		this.beginPreview = beginPreview;
	}

	/**
	 * Search thread.
	 *
	 * @param hydrology keeps what the starts of this chunk read; closed in any case, also when this throws
	 * @return the chunk with its starts, or null when the chunk system must not be asked for it
	 * @throws CompletionException when the chunk system failed
	 */
	@Nullable ChunkAccess get(ChunkPos chunk, FluvialOverlay.ReadLease hydrology) {
		var request = new Request(chunk, hydrology);
		this.current.set(request);
		// Either the server thread that has closed this still finds the request, or it is taken back here.
		if (this.closed && this.current.compareAndSet(request, null)) request.abandon();
		return HydrologySearch.await(request.answer).orElse(null);
	}

	/** Server tick. */
	void tick() {
		Request request = this.current.get();
		// The search may already have asked for its next chunk when this one is over.
		if (request != null && request.advance()) this.current.compareAndSet(request, null);
	}

	/** Server thread: nobody waits any more. */
	void close() {
		this.closed = true;
		Request request = this.current.getAndSet(null);
		if (request != null) request.abandon();
	}

	/** Belongs to the server thread, apart from its answer. */
	private final class Request {
		final ChunkPos chunk;
		final FluvialOverlay.ReadLease hydrology;
		final CompletableFuture<Optional<ChunkAccess>> answer = new CompletableFuture<>();
		@Nullable RoadWeaverPreview.Lease preview;
		boolean ticket;
		@Nullable CompletableFuture<ChunkResult<ChunkAccess>> starts;
		int unloadedTicks;

		Request(ChunkPos chunk, FluvialOverlay.ReadLease hydrology) {
			this.chunk = chunk;
			this.hydrology = hydrology;
		}

		/** Whether it is over. */
		boolean advance() {
			if (this.preview == null) {
				this.preview = NativeStarts.this.beginPreview.apply(NativeStarts.this.level, this.chunk);
				if (this.preview == null) {
					// RoadWeaver would take the starts of a chunk that is only looked at for those of a chunk that a player reaches.
					this.giveBack();
					this.answer.complete(Optional.empty());
					return true;
				}
				NativeStarts.this.chunks.reterraforged$addLocateTicket(this.chunk, TICKET_ID);
				this.ticket = true;
				return false;
			}
			if (this.starts == null) this.starts = NativeStarts.this.chunks.reterraforged$locateStarts(this.chunk);
			if (!this.starts.isDone()) return false;
			ChunkAccess made;
			try {
				made = this.starts.join().orElse(null);
			} catch (CompletionException | CancellationException failed) {
				this.giveBack();
				this.answer.completeExceptionally(failed);
				return true;
			}
			if (made == null && ++this.unloadedTicks < MAX_UNLOADED_TICKS) {
				this.starts = null;
				return false;
			}
			this.giveBack();
			if (made == null) this.answer.completeExceptionally(new IllegalStateException("The chunk system does not load chunk " + this.chunk));
			else this.answer.complete(Optional.of(made));
			return true;
		}

		/** Ends it without an answer. What the chunk system has begun still needs the leases. */
		void abandon() {
			this.removeTicket();
			if (this.starts == null) this.giveBack();
			else this.starts.whenComplete((made, failure) -> this.giveBack());
		}

		private void giveBack() {
			this.removeTicket();
			if (this.preview != null) this.preview.close();
			if (this.hydrology != FluvialOverlay.ReadLease.NONE) LocateBackground.release(this.hydrology::close);
		}

		private void removeTicket() {
			if (this.ticket) NativeStarts.this.chunks.reterraforged$removeLocateTicket(this.chunk, TICKET_ID);
			this.ticket = false;
		}
	}
}
