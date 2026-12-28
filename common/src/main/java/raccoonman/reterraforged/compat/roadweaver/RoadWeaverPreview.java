package raccoonman.reterraforged.compat.roadweaver;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.saveddata.SavedData;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;

/** Owns speculative STARTS admissions and deferred RoadWeaver notifications for one live level. */
public final class RoadWeaverPreview extends SavedData {
	private static final String DATA_NAME = "rtf_roadweaver_preview";
	private static final String DEFERRED_CHUNKS = "deferred_chunks";
	private static final Factory<RoadWeaverPreview> FACTORY = new Factory<>(RoadWeaverPreview::new, RoadWeaverPreview::load, null);
	private static final Lease INERT = () -> { };

	private final Map<Long, ChunkState> states = new ConcurrentHashMap<>();
	private final Set<Long> active = ConcurrentHashMap.newKeySet();
	private final AtomicBoolean changed = new AtomicBoolean();

	public interface Host {
		@Nullable RoadWeaverPreview reterraforged$roadWeaverPreview();
		void reterraforged$roadWeaverStartsChanged(ChunkAccess chunk, boolean updateStructureCheck);
	}

	@FunctionalInterface
	public interface Lease extends AutoCloseable {
		@Override void close();
	}

	private static final class ChunkState {
		volatile int previewers;
		volatile boolean ordinary;
		boolean publishing;
		volatile boolean deferred;
	}

	public static RoadWeaverPreview open(ServerLevel level) {
		return level.getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
	}

	/** Acquire before adding a preview ticket; keep it until the native STARTS work has settled. */
	@Nullable
	public static Lease begin(ServerLevel level, ChunkPos position) {
		if (level.dimension() != Level.OVERWORLD) return INERT;
		RoadWeaverPreview preview = from(level);
		if (preview != null) return preview.acquire(position.toLong());
		return RoadWeaverHooks.loaded() ? null : INERT;
	}

	private static @Nullable RoadWeaverPreview from(ServerLevel level) {
		return level instanceof Host host ? host.reterraforged$roadWeaverPreview() : null;
	}

	private Lease acquire(long position) {
		this.states.compute(position, (key, existing) -> {
			ChunkState state = existing == null ? new ChunkState() : existing;
			if (state.previewers++ == 0) this.active.add(position);
			return state;
		});
		return new PreviewLease(position);
	}

	private final class PreviewLease implements Lease {
		private final long position;
		private final AtomicBoolean closed = new AtomicBoolean();

		PreviewLease(long position) {
			this.position = position;
		}

		@Override
		public void close() {
			if (!this.closed.compareAndSet(false, true)) return;
			RoadWeaverPreview.this.states.computeIfPresent(this.position, (key, state) -> {
				if (--state.previewers != 0) return state;
				RoadWeaverPreview.this.active.remove(this.position);
				state.ordinary = false;
				return state.deferred ? state : null;
			});
		}
	}

	/** A real chunk request can share an outstanding preview's STARTS task. */
	public static void ordinaryDemand(ServerLevel level, long position) {
		RoadWeaverPreview preview = from(level);
		if (preview != null && !preview.active.isEmpty() && preview.active.contains(position)) {
			try (var accounting = LocateTickAccounting.open(level)) {
				preview.setOrdinary(position);
			}
		}
	}

	/** Vanilla's higher-status task also asks for the starts in its dependency area. */
	public static void ordinaryDependencies(ServerLevel level, ChunkPos center, int radius) {
		RoadWeaverPreview preview = from(level);
		if (preview == null || preview.active.isEmpty()) return;
		try (var accounting = LocateTickAccounting.open(level)) {
			for (long position : preview.active) {
				if (center.getChessboardDistance(ChunkPos.getX(position), ChunkPos.getZ(position)) <= radius) {
					preview.setOrdinary(position);
				}
			}
		}
	}

	private void setOrdinary(long position) {
		if (!this.active.contains(position)) return;
		this.states.computeIfPresent(position, (key, state) -> {
			if (state.previewers != 0) state.ordinary = true;
			return state;
		});
	}

	/** Wraps RoadWeaver's original injector, including its normal load callback after world reload. */
	public static void onStructureStarts(ServerLevel level, ChunkAccess chunk, Runnable injector) {
		RoadWeaverPreview preview = from(level);
		if (preview == null || chunk == null) {
			injector.run();
			return;
		}
		long position = chunk.getPos().toLong();
		ChunkState state = preview.states.get(position);
		if (state == null) {
			injector.run();
			return;
		}
		try (var accounting = LocateTickAccounting.open(level)) {
			synchronized (state) {
				if (!state.publishing && state.previewers != 0 && !state.ordinary) {
					preview.setDeferred(state, true);
					return;
				}
				injector.run();
				if (!state.publishing && state.deferred) {
					preview.setDeferred(state, false);
					preview.retireIfIdle(position, state);
					((Host) level).reterraforged$roadWeaverStartsChanged(chunk, false);
				}
			}
		}
	}

	/** The other effect in the same RoadWeaver callback is a sign-text dirty mark. */
	public static boolean deferSignText(ServerLevel level, ChunkPos position) {
		RoadWeaverPreview preview = from(level);
		ChunkState state = preview == null || position == null ? null : preview.states.get(position.toLong());
		if (state == null) return false;
		try (var accounting = LocateTickAccounting.open(level)) {
			synchronized (state) {
				return state.deferred && !state.publishing;
			}
		}
	}

	/** A warm STARTS holder has no second notification; publish before the engine reads its starts. */
	public static void beforeOrdinaryRead(ServerLevel level, @Nullable ChunkAccess chunk) {
		RoadWeaverPreview preview = from(level);
		// Deferred starts can outlive their preview lease. Only an empty state table rules them all out.
		if (preview == null || chunk == null || preview.states.isEmpty()) return;
		long position = chunk.getPos().toLong();
		ChunkState state = preview.states.get(position);
		if (state == null || !state.deferred) return;
		try (var accounting = LocateTickAccounting.open(level)) {
			synchronized (state) {
				if (!state.deferred || state.publishing) return;
				state.ordinary = true;
				state.publishing = true;
				try {
					RoadWeaverHooks.publish(level, chunk);
					preview.setDeferred(state, false);
					preview.retireIfIdle(position, state);
					((Host) level).reterraforged$roadWeaverStartsChanged(chunk, true);
				} finally {
					state.publishing = false;
				}
			}
		}
	}

	public static boolean enabled(ServerLevel level) {
		return from(level) != null;
	}

	private void setDeferred(ChunkState state, boolean deferred) {
		if (state.deferred == deferred) return;
		state.deferred = deferred;
		this.changed.set(true);
	}

	private void retireIfIdle(long position, ChunkState state) {
		this.states.computeIfPresent(position, (key, existing) ->
			existing == state && existing.previewers == 0 && !existing.deferred ? null : existing);
	}

	private static RoadWeaverPreview load(CompoundTag tag, HolderLookup.Provider registries) {
		RoadWeaverPreview preview = new RoadWeaverPreview();
		for (long position : tag.getLongArray(DEFERRED_CHUNKS)) {
			ChunkState state = new ChunkState();
			state.deferred = true;
			preview.states.put(position, state);
		}
		return preview;
	}

	@Override
	public boolean isDirty() {
		return this.changed.get() || super.isDirty();
	}

	@Override
	public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
		// A later engine callback sets changed again, even while this snapshot is being written.
		this.changed.set(false);
		this.setDirty();
		long[] positions = this.states.entrySet().stream().filter(entry -> entry.getValue().deferred)
			.mapToLong(Map.Entry::getKey).sorted().toArray();
		tag.putLongArray(DEFERRED_CHUNKS, positions);
		return tag;
	}
}
