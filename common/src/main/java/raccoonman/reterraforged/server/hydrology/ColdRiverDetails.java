package raccoonman.reterraforged.server.hydrology;

import java.io.IOException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.ToLongFunction;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile.Key;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.Detail;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.Segment;
import raccoonman.reterraforged.server.hydrology.HydrologyRiverDetail.Contribution;
import raccoonman.reterraforged.server.hydrology.HydrologyRiverDetail.Ranked;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.MemoryRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredLandmassException;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;

/** One world's viewport work and access-ordered cache of decoded cold vectors. */
final class ColdRiverDetails implements AutoCloseable {
	static final long MAX_CACHED_BYTES = 64L << 20;
	private static final int MAX_TRACKED_TILES = HydrologyService.MAX_VIEWS * HydrologyLimits.MAX_TILES;
	private static final long DECODE_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(500);
	private static final long VIEW_LIFETIME_NANOS = TimeUnit.SECONDS.toNanos(5);

	@FunctionalInterface
	interface Reader {
		@Nullable ChannelVectors read(String id, ArtifactFingerprint entryHash) throws IOException, StoredLandmassException;
	}

	@FunctionalInterface
	interface ResidentReader {
		@Nullable ChannelVectors read(String id, String storedFormHash);
	}

	record Source(String id, @Nullable ArtifactFingerprint entryHash, @Nullable String storedFormHash) {
	}

	private record Ref(String id, ArtifactFingerprint entryHash) {
	}

	private record Cached(ChannelVectors vectors, long bytes) {
	}

	private record Work(Key key, Tile tile, Source source, boolean resident) {
	}

	private static final class Tile {
		List<Source> sources;
		private final LinkedHashSet<Source> resident = new LinkedHashSet<>();
		private final LinkedHashMap<Source, Boolean> cold = new LinkedHashMap<>();
		List<Segment> segments = List.of();
		long lastRequested;
		boolean working, incomplete;

		// Only the cold river worker owns the ranking. Tile readers use the immutable published list.
		private final PriorityQueue<Ranked> best = HydrologyRiverDetail.newRanking();
		private final TreeSet<Ranked> trunks = new TreeSet<>(HydrologyRiverDetail.BEST_FIRST);

		Tile(List<Source> sources, Set<String> residentIds) {
			this.sources = List.copyOf(sources);
			this.enqueue(sources, residentIds);
		}

		boolean appendSources(List<Source> sources, Set<String> residentIds) {
			if (this.sources.equals(sources)) return true;
			var added = new LinkedHashSet<>(sources);
			// Removal or replacement can expose a candidate previously ranked out of the tile.
			if (!added.containsAll(this.sources)) return false;
			added.removeAll(this.sources);
			this.sources = List.copyOf(sources);
			this.enqueue(added, residentIds);
			return true;
		}

		private void enqueue(Collection<Source> sources, Set<String> residentIds) {
			for (Source source : sources) {
				if (residentIds.contains(source.id()) && source.storedFormHash() != null) this.resident.add(source);
				else this.cold.put(source, false);
			}
		}

		boolean hasWork() {
			return !this.resident.isEmpty() || !this.cold.isEmpty();
		}

		Work nextWork(Key key) {
			return this.resident.isEmpty() ? new Work(key, this, this.cold.firstEntry().getKey(), false) : new Work(key, this, this.resident.getFirst(), true);
		}

		void evicted(Source source) {
			this.resident.remove(source);
			this.cold.put(source, false);
			this.working = false;
		}

		void finish(Source source, boolean projected, boolean retryable) {
			boolean retried = Boolean.TRUE.equals(this.cold.remove(source));
			this.resident.remove(source);
			if (retryable && !retried) {
				// One retry at the tail lets other owners make progress while the cold slot recovers.
				this.cold.put(source, true);
			} else {
				this.incomplete |= !projected;
			}
			this.working = false;
		}

		List<Segment> merge(Contribution contribution) {
			for (Ranked segment : contribution.segments()) HydrologyRiverDetail.offer(this.best, segment);
			this.trunks.add(Objects.requireNonNull(contribution.trunk()));
			// The best 512 plus the reserved trunks always contain enough eligible candidates
			// to fill the tile. A trunk already present in the best 512 takes only one slot.
			var selected = new TreeSet<>(this.trunks);
			for (Ranked segment : this.best.stream().sorted(HydrologyRiverDetail.BEST_FIRST).toList()) {
				if (selected.size() >= HydrologyLimits.MAX_RIVER_SEGMENTS) break;
				selected.add(segment);
			}
			return selected.stream().limit(HydrologyLimits.MAX_RIVER_SEGMENTS).map(Ranked::segment).toList();
		}
	}

	private final Reader reader;
	private final ResidentReader residentReader;
	private final ToLongFunction<ChannelVectors> charge;
	private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
		Thread thread = new Thread(task, "RTF-Hydrology-ColdRivers");
		thread.setDaemon(true);
		thread.setPriority(Thread.NORM_PRIORITY - 1);
		return thread;
	});
	private final LinkedHashMap<Ref, Cached> cached = new LinkedHashMap<>(16, 0.75f, true);
	private final LinkedHashMap<Key, Tile> tiles = new LinkedHashMap<>(16, 0.75f, true);
	private final LinkedHashSet<Key> pending = new LinkedHashSet<>();
	private long retainedBytes;
	private long nextDecode;
	private boolean decoded, scheduled, closed;

	ColdRiverDetails(Reader reader, ResidentReader residentReader) {
		this(reader, residentReader, ColdRiverDetails::vectorCharge);
	}

	ColdRiverDetails(Reader reader, ResidentReader residentReader, ToLongFunction<ChannelVectors> charge) {
		this.reader = Objects.requireNonNull(reader);
		this.residentReader = Objects.requireNonNull(residentReader);
		this.charge = Objects.requireNonNull(charge);
	}

	/**
	 * Reports the completed portion immediately. In v1 PARTIAL means coverage is still pending
	 * or unavailable. A finished, ranked selection may be AVAILABLE at the packet cap.
	 * Compact tile segments outlive LRU eviction, including projections from vectors too large to retain.
	 */
	synchronized HydrologyRiverTile tile(Key key, List<Source> sources, boolean complete, Set<String> residentIds) {
		if (this.closed || sources.isEmpty()) {
			this.tiles.remove(key);
			this.pending.remove(key);
			return new HydrologyRiverTile(key, this.closed || complete ? Detail.NOT_RESIDENT : Detail.PARTIAL, List.of());
		}
		Tile tile = this.tiles.get(key);
		if (tile == null || !tile.appendSources(sources, residentIds)) {
			tile = new Tile(sources, residentIds);
			this.tiles.put(key, tile);
			if (this.tiles.size() > MAX_TRACKED_TILES) {
				var eldest = this.tiles.pollFirstEntry();
				this.pending.remove(eldest.getKey());
			}
		}
		tile.lastRequested = System.nanoTime();
		if (!tile.working && tile.hasWork()) {
			this.pending.add(key);
			if (!this.scheduled) this.schedule(0);
		}
		Detail detail = complete && !tile.incomplete && !tile.hasWork() ? Detail.AVAILABLE : Detail.PARTIAL;
		return new HydrologyRiverTile(key, detail, tile.segments);
	}

	private void schedule(long delay) {
		this.scheduled = true;
		this.worker.schedule(this::advance, delay, TimeUnit.NANOSECONDS);
	}

	private void advance() {
		Work work;
		ChannelVectors vectors = null;
		Ref load = null;
		synchronized (this) {
			long now = System.nanoTime();
			work = this.takeWork(now);
			if (work == null) {
				this.scheduled = false;
				return;
			}
			Source source = work.source;
			if (!work.resident && source.entryHash() != null) {
				Ref ref = new Ref(source.id(), source.entryHash());
				Cached cached = this.cached.get(ref);
				if (cached != null) {
					vectors = cached.vectors();
				} else {
					long delay = this.decoded ? this.nextDecode - now : 0;
					if (delay > 0) {
						this.schedule(delay);
						return;
					}
					load = ref;
					this.decoded = true;
					this.nextDecode = System.nanoTime() + DECODE_INTERVAL_NANOS;
				}
			}
			this.pending.remove(work.key);
			work.tile.working = true;
		}
		boolean projected = false;
		boolean retryable = false;
		boolean evicted = false;
		List<Segment> segments = null;
		try {
			if (work.resident) {
				vectors = this.residentReader.read(work.source.id(), Objects.requireNonNull(work.source.storedFormHash()));
				evicted = vectors == null && work.source.entryHash() != null;
			} else if (load != null) {
				vectors = this.reader.read(load.id(), load.entryHash());
				retryable = vectors == null;
			}
			if (vectors != null) {
				Contribution contribution = HydrologyRiverDetail.project(work.key, work.source.id(), vectors);
				if (contribution.trunk() != null) segments = work.tile.merge(contribution);
				projected = true;
			}
		} catch (MemoryRefusedException deferred) {
			retryable = true;
		} catch (IOException | StoredLandmassException | RuntimeException unavailable) {
			// The entry may have changed or failed validation. Keep that portion incomplete for this view.
		} finally {
			this.publish(work, load, vectors, projected, retryable, evicted, segments);
		}
	}

	private @Nullable Work takeWork(long now) {
		var requests = this.pending.iterator();
		while (!this.closed && requests.hasNext()) {
			Key key = requests.next();
			Tile tile = this.tiles.get(key);
			if (tile != null && tile.hasWork() && now - tile.lastRequested < VIEW_LIFETIME_NANOS) {
				return tile.nextWork(key);
			}
			requests.remove();
		}
		return null;
	}

	private synchronized void publish(Work work, @Nullable Ref load, @Nullable ChannelVectors vectors, boolean projected, boolean retryable, boolean evicted,
		@Nullable List<Segment> segments) {
		if (this.closed) return;
		if (load != null && vectors != null && projected) this.retain(load, vectors);
		if (this.tiles.get(work.key) == work.tile) {
			Tile tile = work.tile;
			if (segments != null) tile.segments = segments;
			if (evicted) tile.evicted(work.source);
			else tile.finish(work.source, projected, retryable);
			if (tile.hasWork()) this.pending.add(work.key);
		}
		this.scheduled = false;
		if (!this.pending.isEmpty()) this.schedule(0);
	}

	private void retain(Ref ref, ChannelVectors vectors) {
		long bytes = this.charge.applyAsLong(vectors);
		if (bytes <= 0 || bytes > MAX_CACHED_BYTES) return;
		while (this.retainedBytes + bytes > MAX_CACHED_BYTES) {
			this.retainedBytes -= this.cached.pollFirstEntry().getValue().bytes();
		}
		this.cached.put(ref, new Cached(vectors, bytes));
		this.retainedBytes += bytes;
	}

	private static long vectorCharge(ChannelVectors vectors) {
		// Include the primitive payload and conservative holder, array alignment and entry overhead.
		int arrays = 13 + (vectors.kind == null ? 0 : 3) + (vectors.shoulder == null ? 0 : 1);
		return vectors.bytes() + 256L + 64L * arrays;
	}

	synchronized long retainedBytes() {
		return this.retainedBytes;
	}

	synchronized boolean cached(String id, ArtifactFingerprint entryHash) {
		return this.cached.containsKey(new Ref(id, entryHash));
	}

	@Override
	public synchronized void close() {
		this.closed = true;
		this.pending.clear();
		this.tiles.clear();
		this.cached.clear();
		this.retainedBytes = 0;
		this.worker.shutdownNow();
	}
}
