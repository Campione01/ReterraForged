package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.Objects;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.Structure;

/** Main-thread entry point for asynchronous, dimension-local structure searches. */
public interface StructureLocateService {
	interface Host {
		@Nullable StructureLocateService reterraforged$structureLocateService();

		default @Nullable LevelStructureLocateService reterraforged$mapRecovery(boolean create) { return null; }
	}

	@Nullable
	static StructureLocateService get(ServerLevel level) {
		return level instanceof Host host ? host.reterraforged$structureLocateService() : null;
	}

	record Query(TagKey<Structure> destination, BlockPos origin, int radius, boolean skipKnown) {
		public Query {
			Objects.requireNonNull(destination);
			origin = origin.immutable();
			if (radius < 0) throw new IllegalArgumentException("Negative structure search radius");
		}
	}

	/** An early backend answer supplies a position but no registry key or start to claim. */
	record Target(@Nullable ResourceKey<Structure> structure, ChunkPos chunk, BlockPos position) {
		static Target direct(BlockPos position) {
			return new Target(null, new ChunkPos(position), position);
		}

		public Target {
			position = position.immutable();
		}
	}

	enum Status {
		PENDING, FOUND, EXHAUSTED, CANCELLED
	}

	record Claim(Status status, @Nullable Target target) { }

	/** Range readiness covers the ordered search through its answer, independent of a live chunk for claim. */
	record Progress(Status status, boolean requiredRangesReady, @Nullable ChunkPos blockedCandidate, int lastProgressTick) { }

	/** Opaque handle belonging to the service and generation that created it. */
	interface Request { }

	/** Speculatively prepare up to the requested number of eligible starts without claiming any. */
	void warm(Query query, int desired);

	/** Register an independent consumer. Notifications are hints, delivered on the main thread. */
	Request request(Query query, Runnable notification);

	/** Service queued completions and advance bounded work on the main thread. */
	void drainCompleted();

	/** Read the current answer without reserving or adding a reference. */
	Claim peek(Request request);

	/** Read a request's current dependency and its last forward transition in server ticks. */
	default Progress progress(Request request) {
		Status status = this.peek(request).status();
		return new Progress(status, status == Status.FOUND || status == Status.EXHAUSTED, null, -1);
	}

	default Claim claim(Request request) {
		return this.claim(request, target -> true);
	}

	/**
	 * Adopt the current answer once, after checking it is still eligible and accepted by the consumer.
	 * A rejected candidate remains pending. A repeated adoption returns CANCELLED.
	 */
	Claim claim(Request request, Predicate<Target> accept);

	/** Release the consumer's interest without consuming a reference. */
	void cancel(Request request);
}
