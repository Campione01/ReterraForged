package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.PendingTile;

/** Only blocking calls publish. Never infer the generating chunk from the coordinates of a terrain sample. */
public final class RiverWaits {
	public enum Answer { READY, RIVERS, OTHER }
	public record Proof(Answer answer, @Nullable String landmass) {}
	private static final Proof READY = new Proof(Answer.READY, null);
	private static final Proof OTHER = new Proof(Answer.OTHER, null);

	/** The existing server-thread lookup. It does not schedule a step. */
	public interface Visible {
		@Nullable GenerationChunkHolder reterraforged$visible(long position);
	}

	public interface Registration extends AutoCloseable {
		@Override void close();
	}

	public interface BankGrid {
		boolean waitsFor(Thread worker);
	}

	private static final CopyOnWriteArrayList<Mark> waits = new CopyOnWriteArrayList<>();
	private static final CopyOnWriteArrayList<Reader> readers = new CopyOnWriteArrayList<>();

	private RiverWaits() {}

	public static boolean active() { return !waits.isEmpty(); }

	static class Worker {
		final Thread thread = Thread.currentThread();
		final @Nullable C2meWaits.Task task;

		Worker(@Nullable C2meWaits.Task task) { this.task = task; }
	}

	private static final class Mark extends Worker implements Registration {
		final LazyFluvialOverlay owner;
		final @Nullable PendingTile tile;
		final CountDownLatch flight;
		final Proof proof;

		Mark(LazyFluvialOverlay owner, @Nullable PendingTile tile, CountDownLatch flight, String landmass) {
			super(C2meWaits.current());
			this.proof = new Proof(Answer.RIVERS, landmass);
			this.owner = owner;
			this.tile = tile;
			this.flight = flight;
		}

		@Override public void close() { waits.remove(this); }
	}

	private static final class Reader extends Worker implements Registration {
		final @Nullable PendingTile tile;
		final @Nullable BankGrid grid;

		Reader(@Nullable PendingTile tile, @Nullable BankGrid grid, @Nullable C2meWaits.Task task) {
			super(task);
			this.tile = tile;
			this.grid = grid;
		}

		boolean dependsOn(Mark mark) {
			return this.grid != null ? this.grid.waitsFor(mark.thread) : this.tile == mark.tile;
		}

		@Override public void close() { readers.remove(this); }
	}

	static @Nullable Registration blocking(LazyFluvialOverlay owner, @Nullable PendingTile tile, CountDownLatch flight, String landmass) {
		if (flight.getCount() == 0) return null;
		Mark mark = new Mark(owner, tile, flight, landmass);
		waits.add(mark);
		return mark;
	}

	/** A reader may arrive before the tile's producer reaches its first river. */
	public static @Nullable Registration reading(PendingTile tile) {
		var task = C2meWaits.current();
		if (task == null) return null;
		Reader reader = new Reader(tile, null, task);
		readers.add(reader);
		return reader;
	}

	public static Registration joining(BankGrid grid) {
		Reader reader = new Reader(null, grid, C2meWaits.current());
		readers.add(reader);
		return reader;
	}

	/** Server thread only. An unknown dependency is left to the ordinary chunk path. */
	public static Answer check(ServerLevel level, int chunkX, int chunkZ) {
		return proof(level, chunkX, chunkZ).answer();
	}

	public static Proof proof(ServerLevel level, int chunkX, int chunkZ) {
		var source = level.getChunkSource();
		if (!((Object) source instanceof Visible visible)) return OTHER;
		var target = visible.reterraforged$visible(ChunkPos.asLong(chunkX, chunkZ));
		if (target == null) return OTHER;
		if (waits.isEmpty() || !((Object) source.randomState() instanceof RTFRandomState state)) {
			return ready(target) ? READY : OTHER;
		}
		var context = state.generatorContext();
		if (context == null || context.fluvialOverlay() == null) return ready(target) ? READY : OTHER;
		return proof(level, context.fluvialOverlay().searchOwner(), context.cache, visible, target);
	}

	/** Only for a previously proved chunk with a ticket. Missing, failed and cancelled work releases it. */
	public static boolean pendingFull(ServerLevel level, ChunkPos pos) {
		return (Object) level.getChunkSource() instanceof Visible visible && pendingFull(visible.reterraforged$visible(pos.toLong()));
	}

	static boolean pendingFull(@Nullable GenerationChunkHolder holder) {
		if (holder == null) return false;
		if (holder instanceof ChunkHolder && holder.getClass() != ChunkHolder.class) return C2meWaits.pendingFull(holder);
		var full = holder.getAllFutures().get(ChunkStatus.FULL.getIndex()).getSecond();
		return full != null && !full.isDone();
	}

	private static boolean ready(GenerationChunkHolder holder) {
		try {
			return holder.getChunkIfPresentUnchecked(ChunkStatus.FULL) != null;
		} catch (java.util.concurrent.CancellationException | java.util.concurrent.CompletionException failed) {
			return false;
		}
	}

	static Answer check(Object level, Object owner, Object cache, Visible visible, GenerationChunkHolder target) {
		return proof(level, owner, cache, visible, target).answer();
	}

	static Proof proof(Object level, Object owner, Object cache, Visible visible, GenerationChunkHolder target) {
		if (target.getClass() == ChunkHolder.class || !(target instanceof ChunkHolder)) {
			return checkMarks(owner, target, mark -> mark.tile != null && mark.tile.cache() == cache && vanilla(target, visible, mark.tile.queuedBy()));
		}
		return scheduledProof(owner, target, worker -> worker.task != null && worker.task.reachedFrom(level, visible, target));
	}

	static Answer scheduled(Object owner, GenerationChunkHolder target, Predicate<Worker> required) {
		return scheduledProof(owner, target, required).answer();
	}

	private static Proof scheduledProof(Object owner, GenerationChunkHolder target, Predicate<Worker> required) {
		return checkMarks(owner, target, mark -> {
			if (required.test(mark)) return true;
			for (Reader reader : readers) {
				if (!reader.dependsOn(mark) || !required.test(reader)) continue;
				// Another maker could have failed the grid during the scheduler walk.
				if (readers.contains(reader) && reader.dependsOn(mark)) return true;
			}
			return false;
		});
	}

	private static Proof checkMarks(Object owner, GenerationChunkHolder target, Predicate<Mark> required) {
		if (ready(target)) return READY;
		for (Mark mark : waits) {
			if (mark.owner != owner || mark.flight.getCount() == 0) continue;
			if (!required.test(mark)) continue;
			if (mark.flight.getCount() != 0 && waits.contains(mark)) return ready(target) ? READY : mark.proof;
		}
		return OTHER;
	}

	// An unfinished FULL request with a known non-FULL disk result must schedule every member of the generation layer.
	private static boolean vanilla(GenerationChunkHolder target, Visible visible, long chunk) {
		var disk = target.getPersistedStatus();
		if (chunk == PendingTile.NO_CHUNK || disk == null || disk == ChunkStatus.FULL) return false;
		var layer = ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FULL).accumulatedDependencies();
		int distance = target.getPos().getChessboardDistance(ChunkPos.getX(chunk), ChunkPos.getZ(chunk));
		if (distance > layer.getRadius() || layer.get(distance).isBefore(ChunkStatus.STRUCTURE_STARTS)) return false;
		var pending = target.getAllFutures().get(ChunkStatus.FULL.getIndex()).getSecond();
		if (pending == null || pending.isDone()) return false;
		var source = visible.reterraforged$visible(chunk);
		return source != null && source.getPersistedStatus() == ChunkStatus.EMPTY && source.getGenerationRefCount() > 0
			&& source.getChunkIfPresentUnchecked(ChunkStatus.STRUCTURE_STARTS) == null && !pending.isDone();
	}
}
