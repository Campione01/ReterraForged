package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverPreview;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.structure.CartographerMap;

public final class LevelStructureLocateService implements StructureLocateService, AutoCloseable {
	private static final Logger LOGGER = LogUtils.getLogger();
	private static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("reterraforged.asyncLocate", "true"));
	private static final boolean TRACE = LocateTrace.ENABLED;
	private static final ThreadMXBean CPU = ManagementFactory.getThreadMXBean();
	private static final int MAX_GROUPS_WITHOUT_REQUESTS = 32;
	private static final int MAX_LOOKAHEAD = 32;
	private static final int MAX_PROBES_PER_LEVEL = 16;
	private static final int MAX_PROBES_PER_SERVER = 24;
	private static final int MAX_PREFETCHES_PER_LEVEL = 8;
	private static final int MAX_PREFETCH_PROBES_PER_LEVEL = 8;
	private static final int MAX_PREFETCH_PROBES_PER_SERVER = 12;
	private static final int MAX_CACHED_PREFIX_CANDIDATES = 4096;
	private static final int PREFETCH_START_CACHE_TICKS = 100;
	private static final int NATURAL_RECHECK_PASSES = 20;
	private static final int WARM_LIFETIME = 1200;
	private static final Claim PENDING = new Claim(Status.PENDING, null);
	private static final Claim EXHAUSTED = new Claim(Status.EXHAUSTED, null);
	private static final Claim CANCELLED = new Claim(Status.CANCELLED, null);

	private record Finding(ChunkPos chunk, int references) { }
	private record Evidence(Map<ResourceKey<Structure>, Finding> starts, long rangeReadyGameTime) { }
	private record ProbeResult(long generation, Probe probe, ChunkPos position, @Nullable ChunkResult<ChunkAccess> result, @Nullable Throwable error) { }
	private record Prepared(long generation, long id, ChunkPos position, @Nullable FluvialOverlay.ReadLease lease) { }
	private record Enumerated(long generation, Search search, List<LocateCursor.Candidate> candidates,
			LocateCursor.Checkpoint checkpoint, boolean finished) { }
	private record PrefetchedCandidates(LocateCursor.Plan plan, List<LocateCursor.Candidate> order,
			LocateCursor.Checkpoint checkpoint, boolean finished) { }

	private static final class Probe {
		final long id;
		final boolean prefetch;
		final Set<Search> subscribers = new HashSet<>();
		long ticketPass;
		long retryPreparation;
		long nextNaturalCheck;
		long rangeReadyGameTime;
		boolean preparing;
		boolean ticket;
		boolean engineFuture;
		long handoffThroughTick;
		@Nullable ChunkAccess handoff;
		@Nullable FluvialOverlay.ReadLease lease;
		@Nullable RoadWeaverPreview.Lease roadWeaver;
		volatile boolean cancelled;

		Probe(long id, boolean prefetch) {
			this.id = id;
			this.prefetch = prefetch;
		}
	}

	private static final class Search {
		final Query query;
		final boolean prefetch;
		final Set<Consumer> consumers = new LinkedHashSet<>();
		final Map<ChunkPos, Evidence> evidence = new HashMap<>();
		final LocateCursor.CandidateOrder order = new LocateCursor.CandidateOrder();
		final Map<ChunkPos, List<LocateCursor.Candidate>> awaitingPreviews = new HashMap<>();
		final ArrayDeque<LocateCursor.Candidate> enumerated = new ArrayDeque<>();
		final Set<ChunkPos> outstanding = new HashSet<>();
		Set<ResourceKey<Structure>> structures = Set.of();
		LocateCursor.Plan plan;
		LocateCursor cursor;
		@Nullable LocateCursor.Checkpoint enumerationCheckpoint;
		boolean enumerating;
		boolean enumerationFinished;
		LocateCursor.Selection selection;
		int selectIndex;
		int desired;
		int warmCount;
		long warmUntil;
		long captureAfter;
		int lastProgressTick;
		long dataReadyGameTime;
		long requestedGameTime;
		int prefetchOwners;
		boolean prefetchComplete;
		// Idle generation has been switched off meanwhile.
		boolean dropped;
		@Nullable Target revalidating;
		Claim answer = PENDING;

		Search(Query query, int tick) {
			this(query, tick, false);
		}

		Search(Query query, int tick, boolean prefetch) {
			this.query = query;
			this.prefetch = prefetch;
			this.selection = new LocateCursor.Selection(query.origin());
			this.lastProgressTick = tick;
		}

		void restartSelection() {
			this.selection = new LocateCursor.Selection(this.query.origin());
			this.selectIndex = 0;
			this.dataReadyGameTime = 0;
			this.revalidating = null;
			this.answer = PENDING;
		}

		boolean wantsWarm(long pass) { return this.desired > 0 && pass <= this.warmUntil; }
	}

	// A notification may be shared by independent owners of the same query.
	private static final class Consumer implements Request {
		final LevelStructureLocateService service;
		final Search search;
		final long generation;
		final Runnable notifyReady;

		Consumer(LevelStructureLocateService service, Search search, long generation, Runnable notifyReady) {
			this.service = service;
			this.search = search;
			this.generation = generation;
			this.notifyReady = notifyReady;
		}
	}

	/** A villager's independently cancellable interest in warming a query's input data. */
	public interface Prefetch { }

	private static final class PrefetchHandle implements Prefetch {
		final LevelStructureLocateService service;
		final Search search;
		final long generation;
		boolean active = true;

		PrefetchHandle(LevelStructureLocateService service, Search search, long generation) {
			this.service = service;
			this.search = search;
			this.generation = generation;
		}
	}

	private final ServerLevel level;
	private final GeneratorContext context;
	private final FluvialOverlay overlay;
	private final LocateChunkAccess chunks;
	private final BiFunction<ServerLevel, ChunkPos, RoadWeaverPreview.Lease> beginPreview;
	private final LocateChunkAccess.Rings rings;
	// Map-only recovery has no persistent hints, speculative searches or background enumeration.
	private final boolean recoveryOnly;
	private final LocateSavedData data;
	private final LinkedHashMap<Query, Search> searches = new LinkedHashMap<>();
	private final Map<Query, Search> prefetches = new LinkedHashMap<>();
	private final Map<Query, PrefetchedCandidates> prefetchedCandidates = new LinkedHashMap<>();
	private final Map<ChunkPos, Probe> probes = new LinkedHashMap<>();
	private final LinkedHashMap<ChunkPos, Probe> naturalWaits = new LinkedHashMap<>();
	private final Set<Search> activeRecoveries = new LinkedHashSet<>();
	private final Map<Probe, ChunkPos> engineFlights = new HashMap<>();
	private final Map<ChunkPos, Evidence> startIndex = new LinkedHashMap<>(256, 0.75F, true);
	private final ConcurrentLinkedQueue<ProbeResult> completed = new ConcurrentLinkedQueue<>();
	private final ConcurrentLinkedQueue<Prepared> prepared = new ConcurrentLinkedQueue<>();
	private final ConcurrentLinkedQueue<Enumerated> enumerated = new ConcurrentLinkedQueue<>();
	private final ArrayDeque<Consumer> notifications = new ArrayDeque<>();
	private final AtomicBoolean invalidated = new AtomicBoolean();
	@Nullable private Search capturing;
	private boolean captureSkipKnown;
	private long generation;
	private long sequence;
	private long pass;
	private int rotation;
	private int referenceCommits;
	private volatile boolean closed;

	LevelStructureLocateService(ServerLevel level, GeneratorContext context, FluvialOverlay overlay,
			LocateChunkAccess chunks, LocateChunkAccess.Rings rings, @Nullable LocateSavedData data,
			BiFunction<ServerLevel, ChunkPos, RoadWeaverPreview.Lease> beginPreview) {
		this.level = level;
		this.context = context;
		this.overlay = overlay;
		this.chunks = chunks;
		this.beginPreview = beginPreview;
		this.rings = rings;
		this.recoveryOnly = data == null;
		this.data = data == null ? new LocateSavedData() : data;
		if (!this.recoveryOnly) {
			this.generation = data.open(level.dimension().location() + "/" + level.getSeed() + "/"
				+ level.getChunkSource().getGenerator().getClass().getName() + "/" + StoredFormFiles.PROD_ALGORITHM_VERSION);
		}
	}

	public static boolean asyncEnabled() {
		return ENABLED;
	}

	@Nullable
	public static LevelStructureLocateService create(ServerLevel level) {
		if (!HydrologySearch.enabled(level)) return null;
		if ((Object) level.getChunkSource().randomState() instanceof RTFRandomState random) {
			GeneratorContext context = random.generatorContext();
			if (context != null && context.fluvialOverlay() != null) {
				try (var accounting = LocateTickAccounting.open(level)) {
					return new LevelStructureLocateService(level, context, context.fluvialOverlay(),
						(LocateChunkAccess) level.getChunkSource(), (LocateChunkAccess.Rings) level.getChunkSource().getGeneratorState(),
						ENABLED ? level.getDataStorage().computeIfAbsent(LocateSavedData.FACTORY, LocateSavedData.FILE_NAME) : null, RoadWeaverPreview::begin);
				}
			}
		}
		return null;
	}

	/** Recovery is private to saved SEARCH jobs. New loot, trades and dolphins still see the configured service. */
	static @Nullable StructureLocateService forMaps(ServerLevel level, boolean createRecovery) {
		var service = StructureLocateService.get(level);
		if (service != null) return service;
		return level instanceof Host host ? host.reterraforged$mapRecovery(createRecovery) : null;
	}

	static void tickRecovery(MinecraftServer server) {
		var budget = new LocateBudget(server);
		var levels = new ArrayList<LevelStructureLocateService>();
		for (ServerLevel level : server.getAllLevels()) {
			var recovery = level instanceof Host host ? host.reterraforged$mapRecovery(false) : null;
			if (recovery != null) {
				levels.add(recovery);
				recovery.countDemand(budget);
			}
		}
		for (int i = 0; i < levels.size() && budget.step(); i++) {
			var recovery = levels.get(Math.floorMod(server.getTickCount() / 4 + i, levels.size()));
			recovery.deliverNotifications(budget);
			if (budget.hasTime()) recovery.drain(budget);
		}
	}

	public static boolean enabled(ServerLevel level) {
		return ENABLED && HydrologySearch.enabled(level);
	}

	/** Preview lookups hand cold hydrology requests off without taking the overlay's queue monitor. */
	public static void deferHydrologyRequest(Runnable task) {
		LocateBackground.submit(true, task);
	}

	/** Preview slices share the low-priority mailbox, with no wait in the submitting thread. */
	public static boolean submitPreview(Runnable task) {
		return LocateBackground.submit(true, task);
	}

	/** Called after vanilla (and other mods) have expanded the effective holders into their placements. */
	public static boolean capture(ServerLevel level, BlockPos origin, int radius, boolean skipKnown,
			Map<StructurePlacement, Set<Holder<Structure>>> placements, long seed) {
		if (forMaps(level, false) instanceof LevelStructureLocateService service) {
			Search search = service.capturing;
			if (search != null && search.query.origin().equals(origin) && search.query.radius() == radius
					&& service.captureSkipKnown == skipKnown) {
				HydrologySearch.checkTime();
				search.plan = LocateCursor.Plan.capture(placements, seed, origin, radius);
				search.cursor = new LocateCursor(search.plan);
				Set<ResourceKey<Structure>> structures = new HashSet<>();
				placements.values().forEach(group -> group.forEach(holder -> holder.unwrapKey().ifPresent(structures::add)));
				search.structures = Set.copyOf(structures);
				search.lastProgressTick = level.getServer().getTickCount();
				return true;
			}
		}
		return false;
	}

	public static boolean capturing(ServerLevel level, BlockPos origin, int radius, boolean skipKnown) {
		return forMaps(level, false) instanceof LevelStructureLocateService service && service.capturing != null
			&& service.capturing.query.origin().equals(origin) && service.capturing.query.radius() == radius
			&& service.captureSkipKnown == skipKnown;
	}

	public static void invalidateAfterReload(MinecraftServer server, CompletableFuture<Void> reload) {
		List<LevelStructureLocateService> levels = new ArrayList<>();
		for (ServerLevel level : server.getAllLevels()) {
			if (forMaps(level, false) instanceof LevelStructureLocateService service) levels.add(service);
		}
		if (!levels.isEmpty()) {
			try (var accounting = LocateTickAccounting.open(server)) {
				reload.thenRun(() -> levels.forEach(LevelStructureLocateService::resourcesReloaded));
			}
		}
	}

	public static void roadWeaverStartsChanged(ServerLevel level, ChunkAccess chunk) {
		if (forMaps(level, false) instanceof LevelStructureLocateService service) {
			try (var accounting = LocateTickAccounting.open(level)) {
				service.remember(chunk.getPos(), service.evidence(chunk));
				service.resetFor(chunk.getPos());
			}
		}
	}

	private Search newSearch(Query query) {
		Search search = new Search(query, this.tickCount());
		if (this.recoveryOnly) this.activeRecoveries.add(search);
		return search;
	}

	/** Nothing where landmasses are computed as they are needed: whole ones far from every player would be, for maps that nobody may buy. */
	@Override
	public void warm(Query query, int desired) {
		if (this.overlay instanceof FluvialOverlay.Lazy) return;
		try (var accounting = LocateTickAccounting.open(this.level)) {
			if (this.closed || desired <= 0) return;
			Search search = this.searches.computeIfAbsent(query, this::newSearch);
			search.desired = Math.max(search.desired, desired);
			search.warmUntil = this.pass + WARM_LIFETIME;
			if (this.searches.size() > MAX_GROUPS_WITHOUT_REQUESTS) {
				var iterator = this.searches.values().iterator();
				while (iterator.hasNext()) {
					Search oldest = iterator.next();
					if (oldest != search && oldest.consumers.isEmpty()) {
						this.detach(oldest);
						this.activeRecoveries.remove(oldest);
						iterator.remove();
						break;
					}
				}
			}
		}
	}

	@Override
	public Request request(Query query, Runnable notification) {
		try (var accounting = LocateTickAccounting.open(this.level, "locate-request")) {
			Search search = this.searches.computeIfAbsent(query, this::newSearch);
			Consumer consumer = new Consumer(this, search, this.generation, notification);
			boolean first = search.consumers.isEmpty();
			boolean warmed = first && search.answer.status() == Status.FOUND;
			if (first) search.requestedGameTime = this.level.getGameTime();
			search.consumers.add(consumer);
			if (warmed) {
				if (LocateTickAccounting.canWork(this.level)) {
					this.finishSelection(search, search.answer.target());
				} else {
					search.revalidating = search.answer.target();
					search.answer = PENDING;
				}
			} else if (first && search.cursor == null && this.hasPrefetch(query)) {
				LocateBudget budget = new LocateBudget(this.level.getServer());
				if (budget.step()) {
					this.captureQuery(search);
					this.installWarmPrefix(search);
					this.advanceWarmPrefix(search, budget);
				}
			} else if (search.answer.status() != Status.PENDING) this.notifications.add(consumer);
			return consumer;
		}
	}

	/** Warm raw structure evidence in vanilla order without creating a true locate consumer. */
	public @Nullable Prefetch prefetch(Query query) {
		try (var accounting = LocateTickAccounting.open(this.level)) {
			if (this.closed || !this.looksAhead()) return null;
			Search search = this.prefetches.get(query);
			if (search == null) {
				if (this.prefetches.size() >= MAX_PREFETCHES_PER_LEVEL) return null;
				search = new Search(query, this.tickCount(), true);
				this.prefetches.put(query, search);
			}
			search.prefetchOwners++;
			return new PrefetchHandle(this, search, this.generation);
		}
	}

	/** Whether a map may be looked for before a player asks for it. */
	public boolean looksAhead() {
		return FluvialOverlay.looksAhead(this.overlay);
	}

	/** A villager that no longer ticks cannot give its own up. Whoever has asked for the same places keeps them. */
	private void dropPrefetches() {
		for (Search search : this.prefetches.values()) {
			search.dropped = true;
			this.detach(search);
		}
		this.prefetches.clear();
	}

	public boolean prefetchActive(Prefetch prefetch) {
		return prefetch instanceof PrefetchHandle handle && handle.active && !handle.search.dropped && !this.closed
			&& handle.service == this && handle.generation == this.generation;
	}

	public boolean prefetchReady(Prefetch prefetch) {
		return this.prefetchActive(prefetch) && ((PrefetchHandle) prefetch).search.prefetchComplete;
	}

	public void cancelPrefetch(Prefetch prefetch) {
		try (var accounting = LocateTickAccounting.open(this.level)) {
			if (!this.prefetchActive(prefetch)) return;
			PrefetchHandle handle = (PrefetchHandle) prefetch;
			handle.active = false;
			if (--handle.search.prefetchOwners == 0) {
				this.prefetches.remove(handle.search.query, handle.search);
				this.detach(handle.search);
			}
		}
	}

	@Override
	public Claim peek(Request request) {
		try (var accounting = LocateTickAccounting.open(this.level)) {
			Consumer consumer = this.live(request);
			return consumer == null ? CANCELLED : consumer.search.answer;
		}
	}

	@Override
	public Progress progress(Request request) {
		try (var accounting = LocateTickAccounting.open(this.level)) {
			Consumer consumer = this.live(request);
			if (consumer == null) return new Progress(Status.CANCELLED, false, null, -1);
			Search search = consumer.search;
			Status status = search.answer.status();
			boolean requiredRangesReady = status == Status.FOUND || status == Status.EXHAUSTED;
			if (search.revalidating != null) {
				ChunkPos chunk = search.revalidating.chunk();
				Probe probe = this.probes.get(chunk);
				boolean rangeReady = probe != null && probe.lease != null;
				return new Progress(Status.PENDING, rangeReady, chunk, search.lastProgressTick);
			}
			ChunkPos blocked = status == Status.PENDING && search.selectIndex < search.order.size()
				? search.order.get(search.selectIndex).chunk() : null;
			return new Progress(status, requiredRangesReady, blocked, search.lastProgressTick);
		}
	}

	@Override
	public Claim claim(Request request, Predicate<Target> accept) {
		try (var accounting = LocateTickAccounting.open(this.level, "claim-start")) {
			Consumer consumer = this.live(request);
			if (consumer == null) return CANCELLED;
			if (this.invalidated.get() || !LocateTickAccounting.canWork(this.level)) return PENDING;
			Search search = consumer.search;
			Claim result = search.answer;
			if (result.status() == Status.EXHAUSTED) this.cancel(request);
			if (result.status() != Status.FOUND || !accept.test(result.target())) return result.status() == Status.FOUND ? PENDING : result;

			Target target = result.target();
			if (target.structure() == null) {
				if (search.query.skipKnown()) {
					// Only the accepting consumer may invoke the backend's reference-consuming lookup.
					search.answer = PENDING;
					BlockPos claimed = this.locate(search, true);
					if (claimed == null) return PENDING;
					result = new Claim(Status.FOUND, Target.direct(claimed));
				}
				this.cancel(request);
				return result;
			}
			ChunkAccess chunk = this.readyStarts(target.chunk());
			if (chunk == null) {
				// Delayed consumers may outlive the native handoff. Keep the ordered prefix and reacquire only its winner.
				search.answer = PENDING;
				search.revalidating = target;
				search.lastProgressTick = this.tickCount();
				return PENDING;
			}
			search.revalidating = null;
			StructureStart start = this.eligibleStart(search, target, chunk);
			if (start == null) {
				this.refreshSelection(search, target, chunk);
				return PENDING;
			}
			int before = start.getReferences();
			if (search.query.skipKnown()) {
				this.level.structureManager().addReference(start);
				chunk.setUnsaved(true);
				this.referenceCommits++;
				this.remember(target.chunk(), this.evidence(chunk));
				this.resetFor(target.chunk());
			}
			this.data.remember(target);
			this.cancel(request);
			if (TRACE) LOGGER.info("RTF_LOCATE_CLAIM tick={} dimension={} structure={} chunkX={} chunkZ={} locateX={} locateY={} locateZ={} referencesBefore={} referencesAfter={} pieces={}",
				this.level.getServer().getTickCount(), this.level.dimension().location(), target.structure().location(),
				target.chunk().x, target.chunk().z, target.position().getX(), target.position().getY(), target.position().getZ(),
				before, start.getReferences(), start.getPieces().size());
			return result;
		}
	}

	@Override
	public void cancel(Request request) {
		try (var accounting = LocateTickAccounting.open(this.level)) {
			Consumer consumer = this.live(request);
			if (consumer == null) return;
			Search search = consumer.search;
			search.consumers.remove(consumer);
			if (search.consumers.isEmpty() && (!search.wantsWarm(this.pass)
					|| search.cursor == null && search.answer.status() == Status.FOUND)) {
				this.detach(search);
				this.searches.remove(search.query, search);
				this.activeRecoveries.remove(search);
			}
		}
	}

	@Nullable
	private Consumer live(Request request) {
		if (this.closed) return null;
		if (request instanceof Consumer consumer && consumer.service == this && consumer.generation == this.generation
				&& consumer.search.consumers.contains(consumer)) return consumer;
		return null;
	}

	@Override
	public void drainCompleted() {
		try (var accounting = LocateTickAccounting.open(this.level)) {
			LocateBudget budget = new LocateBudget(this.level.getServer());
			for (ServerLevel other : this.level.getServer().getAllLevels()) {
				if (StructureLocateService.get(other) instanceof LevelStructureLocateService service) service.countDemand(budget);
			}
			if (budget.step()) this.deliverNotifications(budget);
			if (budget.step()) this.drain(budget);
		}
	}

	public static void tick(MinecraftServer server) {
		if (!ENABLED) return;
		boolean active = false;
		for (ServerLevel level : server.getAllLevels()) {
			if (enabled(level)) {
				active = true;
				break;
			}
		}
		if (!active) return;
		try (var accounting = LocateTickAccounting.open(server, "tick-dispatch")) {
			LocateBudget budget = new LocateBudget(server);
			List<LevelStructureLocateService> levels = new ArrayList<>();
			for (ServerLevel level : server.getAllLevels()) {
				if (StructureLocateService.get(level) instanceof LevelStructureLocateService service) {
					levels.add(service);
					service.countDemand(budget);
				}
			}
			if (levels.isEmpty()) return;
			long cpu = threadCpu();
			int first = Math.floorMod(server.getTickCount(), levels.size());
			for (int index = 0; index < levels.size() && budget.step(); index++) {
				LevelStructureLocateService service = levels.get((first + index) % levels.size());
				service.deliverNotifications(budget);
				if (System.nanoTime() < budget.deadline) CartographerMap.advanceOffers(service.level, budget.deadline);
				if (service.advanceWarmRequests(budget) && budget.hasTime()) {
					service.deliverNotifications(budget);
					if (budget.hasTime()) CartographerMap.advanceOffers(service.level, budget.deadline);
				}
			}
			for (int index = 0; index < levels.size(); index++) {
				LevelStructureLocateService service = levels.get((first + index) % levels.size());
				if (budget.step()) service.drain(budget);
				budget.references += service.referenceCommits;
				service.referenceCommits = 0;
			}
			for (int index = 0; index < levels.size() && System.nanoTime() < budget.deadline; index++) {
				LevelStructureLocateService service = levels.get((first + index) % levels.size());
				budget.previewSamples += CartographerMap.tick(service.level, budget.deadline);
			}
			if (TRACE) {
				long mainCpu = cpu < 0 ? -1 : threadCpu() - cpu;
				boolean recorded = LocateTickAccounting.recordTickWork(server, budget.candidates, budget.tickets, budget.hydrology,
					budget.callbacks, budget.references, budget.previewSamples, mainCpu);
				if (!recorded || LocateTickAccounting.TRACE_TICKS) {
					LOGGER.info("RTF_LOCATE_TICK tick={} candidates={} tickets={} hydrologyRequests={} callbacks={} references={} previewSamples={} mainCpuNs={} managedBlock={} coldSyncReads={}",
						server.getTickCount(), budget.candidates, budget.tickets, budget.hydrology, budget.callbacks, budget.references,
						budget.previewSamples, mainCpu, LocateTrace.currentManagedBlocks(), LocateTrace.currentColdSyncReads());
				}
			}
		}
	}

	public void resourcesReloaded() {
		try (var accounting = LocateTickAccounting.open(this.level)) {
			this.invalidated.set(true);
		}
	}

	@Override
	public void close() {
		try (var accounting = LocateTickAccounting.open(this.level)) {
			CartographerMap.close(this.level);
			this.closed = true;
			for (Prepared result; (result = this.prepared.poll()) != null;) releaseLease(result.lease);
			for (var entry : this.probes.entrySet()) {
				entry.getValue().cancelled = true;
				if (entry.getValue().engineFuture) this.removeTicket(entry.getKey(), entry.getValue());
				else this.release(entry.getKey(), entry.getValue());
			}
			this.probes.clear();
			this.naturalWaits.clear();
			this.activeRecoveries.clear();
			this.startIndex.clear();
			this.searches.clear();
			this.prefetches.clear();
			this.prefetchedCandidates.clear();
			this.enumerated.clear();
			this.notifications.clear();
		}
	}

	/** The level has now closed its native chunk source. */
	public void finishClose() {
		try (var accounting = LocateTickAccounting.open(this.level)) {
			for (var entry : this.engineFlights.entrySet()) this.release(entry.getValue(), entry.getKey());
			this.engineFlights.clear();
			this.completed.clear();
		}
	}

	private void deliverNotifications(LocateBudget budget) {
		if (!this.notifications.isEmpty() || this.invalidated.get()) {
			try (var accounting = LocateTickAccounting.open(this.level, "notify-offers")) {
				if (this.invalidated.getAndSet(false)) this.invalidate(budget);
				for (int index = 0, count = this.notifications.size(); index < count && budget.step(); index++) {
					Consumer consumer = this.notifications.removeFirst();
					if (this.live(consumer) != null || consumer.generation != this.generation) consumer.notifyReady.run();
				}
			}
		}
	}

	void drain(LocateBudget budget) {
		if (this.closed) return;
		this.pass++;
		if (this.invalidated.getAndSet(false)) this.invalidate(budget);

		if (!this.prepared.isEmpty() || !this.completed.isEmpty() || !this.enumerated.isEmpty()) {
			try (var accounting = LocateTickAccounting.open(this.level, "locate-completions")) {
				while (!this.prepared.isEmpty() && budget.step()) this.handle(this.prepared.remove(), budget);
				while (!this.completed.isEmpty() && budget.step()) this.handle(this.completed.remove(), budget);
				while (!this.enumerated.isEmpty() && budget.step()) this.handle(this.enumerated.remove(), budget);
			}
		}
		if ((!this.probes.isEmpty() || !this.naturalWaits.isEmpty()) && budget.hasTime()) {
			try (var accounting = LocateTickAccounting.open(this.level, "native-admission")) {
				this.advanceProbes(budget);
				this.checkNaturalStarts(budget);
			}
		}
		if (budget.hasTime()) {
			try (var accounting = LocateTickAccounting.open(this.level, "locate-selection")) {
				this.advanceSearches(budget);
			}
		}
	}

	private void advanceProbes(LocateBudget budget) {
		var probes = this.probes.entrySet().iterator();
		while (probes.hasNext()) {
			if (!budget.step()) break;
			var entry = probes.next();
			ChunkPos position = entry.getKey();
			Probe probe = entry.getValue();
			if (probe.handoff != null) {
				if (this.tickCount() > probe.handoffThroughTick && !this.awaitingMapClaim(position)) {
					this.release(position, probe);
					probes.remove();
					this.removeFromBudget(probe, budget);
				}
			} else if (budget.requested && !probe.engineFuture && isPrefetchOnly(probe)) {
				continue;
			} else if (probe.ticket && !probe.engineFuture && probe.ticketPass < this.pass) {
				this.schedule(position, probe);
			} else if (!probe.ticket && !probe.preparing && probe.retryPreparation <= this.pass) {
				this.prepare(position, probe);
				budget.hydrology++;
			}
		}
	}

	// Passive observations have no ticket or lease. Visit due entries in FIFO order within the tick budget.
	private void checkNaturalStarts(LocateBudget budget) {
		for (int i = 0; i < MAX_PROBES_PER_LEVEL && !this.naturalWaits.isEmpty(); i++) {
			var entry = this.naturalWaits.firstEntry();
			Probe probe = entry.getValue();
			if (this.pass < probe.nextNaturalCheck || !budget.step()) break;
			ChunkPos position = entry.getKey();
			var ready = this.chunks.reterraforged$readyLocateStarts(position);
			if (ready == null) {
				probe.nextNaturalCheck = this.pass + NATURAL_RECHECK_PASSES;
				this.naturalWaits.putLast(position, probe);
				continue;
			}
			this.remember(position, this.evidence(ready));
			this.naturalWaits.remove(position);
			for (Search search : probe.subscribers) {
				search.outstanding.remove(position);
				if (this.recoveryOnly) this.activeRecoveries.add(search);
			}
		}
	}

	// The ledger can take more than one tick to revisit a map after its winning chunk loads.
	private boolean awaitingMapClaim(ChunkPos position) {
		return this.recoveryOnly && this.activeRecoveries.stream().anyMatch(search ->
			search.cursor != null && search.answer.status() == Status.FOUND && position.equals(search.answer.target().chunk()));
	}

	boolean canRequestMap(Query query) {
		return !this.recoveryOnly || this.activeRecoveries.size() < MAX_PROBES_PER_LEVEL || this.searches.containsKey(query);
	}

	private void advanceSearches(LocateBudget budget) {
		if (!this.prefetches.isEmpty() && !this.looksAhead()) this.dropPrefetches();
		var ordered = new ArrayList<Search>();
		var warm = new ArrayList<Search>();
		var iterator = (this.recoveryOnly ? this.activeRecoveries : this.searches.values()).iterator();
		while (iterator.hasNext()) {
			Search search = iterator.next();
			if (!search.consumers.isEmpty()) ordered.add(search);
			else if (search.wantsWarm(this.pass)) warm.add(search);
			else {
				this.detach(search);
				iterator.remove();
				if (this.recoveryOnly) this.searches.remove(search.query);
			}
		}
		List<Search> speculative = budget.requested ? List.of() : new ArrayList<>(this.prefetches.values());
		if (ordered.isEmpty() && warm.isEmpty() && speculative.isEmpty()) return;
		int round = this.rotation++;
		for (int sweep = 0; sweep < MAX_LOOKAHEAD; sweep++) {
			boolean moved = this.advanceGroup(ordered, round, budget);
			moved |= this.advanceGroup(speculative, round, budget);
			moved |= this.advanceGroup(warm, round, budget);
			if (!moved) break;
		}
	}

	private boolean advanceGroup(List<Search> searches, int round, LocateBudget budget) {
		if (searches.isEmpty()) return false;
		int offset = Math.floorMod(round, searches.size());
		boolean moved = false;
		for (int i = 0; i < searches.size() && budget.step(); i++) {
			moved |= this.advance(searches.get((offset + i) % searches.size()), budget);
		}
		return moved;
	}

	private void countDemand(LocateBudget budget) {
		budget.active += this.probes.size();
		for (Probe probe : this.probes.values()) {
			if (probe.prefetch) budget.prefetchActive++;
		}
		budget.requested |= (this.recoveryOnly ? this.activeRecoveries : this.searches.values()).stream()
			.anyMatch(search -> !search.consumers.isEmpty());
	}

	private static boolean isPrefetchOnly(Probe probe) {
		return probe.prefetch && probe.subscribers.stream().allMatch(search -> search.prefetch);
	}

	private void removeFromBudget(Probe probe, LocateBudget budget) {
		budget.active--;
		if (probe.prefetch) budget.prefetchActive--;
	}

	private void invalidate(LocateBudget budget) {
		this.generation = this.data.invalidate();
		CartographerMap.invalidatePreviews(this.level);
		for (Search search : this.searches.values()) this.notifications.addAll(search.consumers);
		this.searches.clear();
		this.prefetches.clear();
		this.prefetchedCandidates.clear();
		for (var entry : this.probes.entrySet()) {
			entry.getValue().cancelled = true;
			if (entry.getValue().engineFuture) this.removeTicket(entry.getKey(), entry.getValue());
			else this.release(entry.getKey(), entry.getValue());
			this.removeFromBudget(entry.getValue(), budget);
		}
		this.probes.clear();
		this.naturalWaits.clear();
		this.activeRecoveries.clear();
		this.startIndex.clear();
	}

	private boolean advance(Search search, LocateBudget budget) {
		if (search.prefetchComplete) return false;
		if (search.revalidating != null) {
			this.subscribe(search, search.revalidating.chunk(), budget);
			return false;
		}
		if (search.cursor == null) {
			if (search.answer.status() == Status.FOUND || this.pass < search.captureAfter) return false;
			this.captureQuery(search);
			if (!search.prefetch && !search.consumers.isEmpty()) {
				this.installWarmPrefix(search);
				this.advanceWarmPrefix(search, budget);
			}
			return true;
		}
		if (search.answer.status() == Status.PENDING && search.order.hasWarmAt(search.selectIndex)) {
			return this.advanceWarmPrefix(search, budget);
		}
		boolean selecting = search.answer.status() == Status.PENDING && this.select(search, budget);
		if (search.prefetchComplete || search.revalidating != null || search.answer.status() == Status.EXHAUSTED
				|| search.outstanding.size() >= MAX_LOOKAHEAD) return selecting;
		if (search.answer.status() == Status.FOUND && (!search.wantsWarm(this.pass) || search.warmCount >= search.desired)) return selecting;

		if (this.recoveryOnly && (!search.outstanding.isEmpty() || search.selectIndex < search.order.size())) return selecting;
		LocateCursor.Candidate candidate = search.enumerated.peekFirst();
		if (candidate == null) {
			if (this.recoveryOnly && !search.enumerationFinished && budget.hasTime()) {
				// Keep one candidate until admitted. Never walk the already reduced prefix again.
				var next = search.cursor.next(this.rings::reterraforged$readyLocateRings);
				search.enumerationFinished = search.cursor.finished();
				if (next != null) search.enumerated.addLast(next);
				return next != null || search.enumerationFinished;
			}
			if (!search.enumerating && !search.enumerationFinished && !this.recoveryOnly) this.enumerate(search);
			return selecting;
		}
		ChunkPos chunk = candidate.chunk();
		boolean rejected = false;
		if (!search.evidence.containsKey(chunk) && !search.outstanding.contains(chunk)) {
			rejected = this.subscribeCandidate(search, candidate, budget);
			// A full probe pool is not an admission. Retry this position before offering later candidates.
			if (!rejected && !search.evidence.containsKey(chunk) && !search.outstanding.contains(chunk)) return selecting;
		}
		search.enumerated.removeFirst();
		budget.candidates++;
		search.order.add(candidate);
		if (!rejected && search.wantsWarm(this.pass)) {
			Evidence evidence = search.evidence.get(chunk);
			if (evidence == null) search.awaitingPreviews.computeIfAbsent(chunk, position -> new ArrayList<>()).add(candidate);
			else this.warmPreview(search, candidate, evidence);
		}
		return true;
	}

	private boolean select(Search search, LocateBudget budget) {
		if (search.selectIndex == search.order.size()) {
			if (search.enumerationFinished && search.enumerated.isEmpty()) this.finishSelection(search, search.selection.finish());
			return false;
		}
		LocateCursor.Candidate candidate = search.order.get(search.selectIndex);
		if (!search.selection.enter(candidate)) {
			this.finishSelection(search, search.selection.finish());
			return true;
		}
		if (search.selection.needs(candidate)) {
			Evidence evidence = search.evidence.get(candidate.chunk());
			if (evidence == null && search.order.hasWarmAt(search.selectIndex)) {
				evidence = this.startIndex.get(candidate.chunk());
				if (evidence != null) this.observe(search, candidate.chunk(), evidence);
			}
			if (evidence == null && !this.subscribeCandidate(search, candidate, budget)) {
				evidence = search.evidence.get(candidate.chunk());
				if (evidence == null) return false;
			}
			if (evidence != null) {
				search.dataReadyGameTime = Math.max(search.dataReadyGameTime, evidence.rangeReadyGameTime);
				Target target = this.match(search, candidate, evidence);
				if (target != null) {
					search.selection.hit(candidate, target);
					if (candidate.completesSpreadSearch(search.plan)) {
						search.selectIndex++;
						this.finishSelection(search, search.selection.finish());
						return true;
					}
				}
			}
		}
		search.selectIndex++;
		search.lastProgressTick = this.tickCount();
		return true;
	}

	private void finishSelection(Search search, @Nullable Target target) {
		if (search.prefetch) {
			if (target != null && this.readyStarts(target.chunk()) == null) {
				search.revalidating = target;
				return;
			}
			if (target != null) {
				Probe ready = this.probes.get(target.chunk());
				if (ready != null && ready.prefetch && ready.handoff != null) {
					ready.handoffThroughTick = Math.max(ready.handoffThroughTick, (long) this.tickCount() + PREFETCH_START_CACHE_TICKS);
				}
			}
			// A scratch reducer only determines when enough evidence has been collected.
			search.prefetchComplete = true;
			this.prefetches.remove(search.query, search);
			this.cacheCandidates(search);
			search.restartSelection();
			search.evidence.clear();
			search.order.clear();
			search.enumerated.clear();
			this.detach(search);
			return;
		}
		if (target == null || search.consumers.isEmpty()) {
			this.publish(search, target);
			return;
		}
		search.answer = PENDING;
		search.revalidating = target;
		search.lastProgressTick = this.tickCount();
		ChunkAccess chunk = this.readyStarts(target.chunk());
		if (chunk != null) this.validateSelected(search, chunk);
		else if (!search.wantsWarm(this.pass)) this.detach(search);
	}

	private void cacheCandidates(Search search) {
		int count = search.order.size() + search.enumerated.size();
		if (search.enumerationCheckpoint == null || count > MAX_CACHED_PREFIX_CANDIDATES) return;
		List<LocateCursor.Candidate> order = new ArrayList<>(count);
		order.addAll(search.order);
		order.addAll(search.enumerated);
		this.prefetchedCandidates.remove(search.query);
		if (this.prefetchedCandidates.size() >= MAX_PREFETCHES_PER_LEVEL) {
			this.prefetchedCandidates.remove(this.prefetchedCandidates.keySet().iterator().next());
		}
		this.prefetchedCandidates.put(search.query, new PrefetchedCandidates(search.plan, List.copyOf(order),
			search.enumerationCheckpoint, search.enumerationFinished));
	}

	private boolean hasPrefetch(Query query) {
		for (Query candidate : this.prefetchedCandidates.keySet()) {
			if (sameSearch(query, candidate)) return true;
		}
		return false;
	}

	private static boolean sameSearch(Query first, Query other) {
		return first.destination().equals(other.destination()) && first.radius() == other.radius() && first.skipKnown() == other.skipKnown();
	}

	private void installWarmPrefix(Search search) {
		if (search.plan == null) return;
		PrefetchedCandidates match = this.prefetchedCandidates.get(search.query);
		if (match == null || !match.plan.sameCandidates(search.plan)) {
			match = null;
			for (var entry : this.prefetchedCandidates.entrySet()) {
				PrefetchedCandidates candidate = entry.getValue();
				if (sameSearch(search.query, entry.getKey()) && candidate.plan.sameCandidates(search.plan)
						&& (match == null || candidate.order.size() > match.order.size())) match = candidate;
			}
		}
		// The real capture has already run the current placement filters and mod hooks.
		if (match != null) {
			search.order.useWarm(match.order);
			search.cursor = new LocateCursor(search.plan, match.checkpoint);
			search.enumerationFinished = match.finished;
		}
	}

	private boolean advanceWarmRequests(LocateBudget budget) {
		boolean moved = false;
		for (Search search : this.searches.values()) {
			if (!budget.hasTime()) break;
			if (!search.consumers.isEmpty()) moved |= this.advanceWarmPrefix(search, budget);
		}
		return moved;
	}

	private boolean advanceWarmPrefix(Search search, LocateBudget budget) {
		if (!this.hasWarmWork(search) || !budget.hasTime()) return false;
		try (var accounting = LocateTickAccounting.open(this.level, "warm-replay")) {
			boolean moved = false;
			while (this.hasWarmWork(search) && budget.hasTime()) {
				if (!this.select(search, budget)) break;
				moved = true;
			}
			return moved;
		}
	}

	private boolean hasWarmWork(Search search) {
		return search.answer.status() == Status.PENDING && search.revalidating == null && search.order.hasWarmAt(search.selectIndex);
	}

	private void validateSelected(Search search, ChunkAccess chunk) {
		Target target = search.revalidating;
		if (target == null) return;
		if (this.eligibleStart(search, target, chunk) == null) {
			this.refreshSelection(search, target, chunk);
			return;
		}
		search.revalidating = null;
		if (search.prefetch) {
			this.finishSelection(search, target);
			return;
		}
		if (TRACE && !search.consumers.isEmpty()) {
			BlockPos origin = search.query.origin();
			long ready = Math.max(search.requestedGameTime, search.dataReadyGameTime);
			LOGGER.info("RTF_LOCATE_SELECT originX={} originY={} originZ={} gameTime={} dataReadyGameTime={} chunkX={} chunkZ={}",
				origin.getX(), origin.getY(), origin.getZ(), this.level.getGameTime(), ready, target.chunk().x, target.chunk().z);
		}
		this.publish(search, target);
	}

	private @Nullable StructureStart eligibleStart(Search search, Target target, ChunkAccess chunk) {
		Structure structure = this.level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE).get(target.structure());
		StructureStart start = structure == null ? null : chunk.getStartForStructure(structure);
		return start != null && start.isValid() && (!search.query.skipKnown() || start.canBeReferenced()) ? start : null;
	}

	private void refreshSelection(Search search, Target target, ChunkAccess chunk) {
		this.remember(target.chunk(), this.evidence(chunk));
		this.resetFor(target.chunk());
		search.restartSelection();
	}

	private void publish(Search search, @Nullable Target target) {
		if (target != null && TRACE && search.wantsWarm(this.pass)) {
			LOGGER.info("RTF_LOCATE_WARM_COMPLETE tick={} dimension={} structure={} chunkX={} chunkZ={}",
				this.level.getServer().getTickCount(), this.level.dimension().location(), target.structure().location(),
				target.chunk().x, target.chunk().z);
		}
		search.answer = target == null ? EXHAUSTED : new Claim(Status.FOUND, target);
		search.lastProgressTick = this.tickCount();
		this.notifications.addAll(search.consumers);
	}

	@Nullable
	private Target match(Search search, LocateCursor.Candidate candidate, Evidence evidence) {
		for (Holder<Structure> holder : candidate.placement().structures()) {
			ResourceKey<Structure> key = holder.unwrapKey().orElse(null);
			if (key == null) continue;
			Finding finding = evidence.starts.get(key);
			if (finding != null && (!search.query.skipKnown() || finding.references == 0)) {
				return new Target(key, finding.chunk, candidate.placement().rule().getLocatePos(finding.chunk));
			}
		}
		return null;
	}

	private static int available(Search search, @Nullable Evidence evidence) {
		if (evidence == null) return 0;
		int available = 0;
		for (var entry : evidence.starts.entrySet()) {
			if (search.structures.contains(entry.getKey()) && (!search.query.skipKnown() || entry.getValue().references == 0)) available++;
		}
		return available;
	}

	private void observe(Search search, ChunkPos position, Evidence evidence) {
		Evidence previous = search.evidence.put(position, evidence);
		search.warmCount += available(search, evidence) - available(search, previous);
		List<LocateCursor.Candidate> previews = search.awaitingPreviews.remove(position);
		if (previews != null && search.wantsWarm(this.pass)) {
			for (var candidate : previews) this.warmPreview(search, candidate, evidence);
		}
	}

	private void warmPreview(Search search, LocateCursor.Candidate candidate, Evidence evidence) {
		Target target = this.match(search, candidate, evidence);
		if (target == null) return;
		this.data.remember(target);
		CartographerMap.warmTarget(this.level, target.position());
	}

	private void captureQuery(Search search) {
		search.captureAfter = this.pass + 1;
		BlockPos direct = this.locate(search, false);
		if (direct == null) return;
		if (search.wantsWarm(this.pass)) CartographerMap.warmTarget(this.level, direct);
		search.desired = 0;
		if (search.prefetch) this.finishSelection(search, null);
		else if (!search.consumers.isEmpty()) this.publish(search, Target.direct(direct));
	}

	/** A backend may return a position before the placement hook, or fall through to it at claim time. */
	private @Nullable BlockPos locate(Search search, boolean skipKnown) {
		this.capturing = search;
		this.captureSkipKnown = skipKnown;
		try (var accounting = LocateTickAccounting.open(this.level, "capture-placements");
				var scope = HydrologySearch.openLocate(this.level, task -> LocateBackground.submit(search.prefetch, task))) {
			BlockPos direct = this.level.findNearestMapStructure(search.query.destination(), search.query.origin(),
				search.query.radius(), skipKnown);
			if (search.cursor != null) return null;
			if (direct == null && !HydrologySearch.incomplete()) {
				search.plan = new LocateCursor.Plan(List.of(), List.of(), this.level.getSeed(), search.query.origin(), search.query.radius());
				search.cursor = new LocateCursor(search.plan);
			}
			return direct;
		} catch (HydrologySearch.Unavailable | HydrologySearch.Limit deferred) {
			return null;
		} finally {
			this.capturing = null;
		}
	}

	private void enumerate(Search search) {
		Map<ConcentricRingsStructurePlacement, List<ChunkPos>> positions = new HashMap<>();
		for (LocateCursor.Placement group : search.plan.rings()) {
			var ring = (ConcentricRingsStructurePlacement) group.rule();
			List<ChunkPos> ready = this.rings.reterraforged$readyLocateRings(ring);
			if (ready == null) return;
			positions.put(ring, List.copyOf(ready));
		}
		long epoch = this.generation;
		LocateCursor cursor = search.cursor;
		search.enumerating = LocateBackground.submit(search.prefetch, () -> {
			List<LocateCursor.Candidate> batch = new ArrayList<>(MAX_LOOKAHEAD);
			try {
				for (int index = 0; index < MAX_LOOKAHEAD; index++) {
					LocateCursor.Candidate candidate = cursor.next(positions::get);
					if (candidate == null) break;
					batch.add(candidate);
				}
			} finally {
				if (!this.closed) this.enumerated.add(new Enumerated(epoch, search, List.copyOf(batch), cursor.checkpoint(), cursor.finished()));
			}
		});
	}

	private void handle(Enumerated result, LocateBudget budget) {
		Map<Query, Search> owner = result.search.prefetch ? this.prefetches : this.searches;
		if (result.generation != this.generation || owner.get(result.search.query) != result.search || result.search.prefetchComplete) return;
		result.search.enumerating = false;
		result.search.enumerationFinished = result.finished;
		result.search.enumerationCheckpoint = result.checkpoint;
		result.search.enumerated.addAll(result.candidates);
		if (result.search.prefetch) return;
		int speculative = 0;
		for (LocateCursor.Candidate candidate : result.candidates) {
			if (speculative == 2 || budget.active >= MAX_PROBES_PER_SERVER / 2 || !budget.step()) break;
			if (candidate.placement().structures().stream()
					.anyMatch(holder -> holder.unwrapKey().filter(key -> this.data.hasHint(candidate.chunk(), key)).isPresent())) {
				this.subscribeCandidate(result.search, candidate, budget);
				speculative++;
			}
		}
	}

	/** True only when this placement cannot make a start in a chunk with no existing evidence. */
	private boolean subscribeCandidate(Search search, LocateCursor.Candidate candidate, LocateBudget budget) {
		ChunkPos chunk = candidate.chunk();
		// A subscribed probe owns readiness checks, including the passive RoadWeaver cadence.
		if (search.outstanding.contains(chunk) || !budget.hasTime()) return false;
		if (!this.startIndex.containsKey(chunk) && LocateChunkPresence.rejectsNewCandidate(this.level, chunk, candidate.placement().rule())) {
			return true;
		}
		if (budget.hasTime()) this.subscribe(search, chunk, budget);
		return false;
	}

	private void subscribe(Search search, ChunkPos position, LocateBudget budget) {
		if (search.outstanding.contains(position)) return;
		boolean revalidating = search.revalidating != null && search.revalidating.chunk().equals(position);
		ChunkAccess ready = this.readyStarts(position);
		if (ready != null) {
			Evidence evidence = this.evidence(ready);
			if (search.prefetch) this.remember(position, evidence);
			observe(search, position, evidence);
			if (revalidating) this.validateSelected(search, ready);
			return;
		}
		Evidence indexed = revalidating ? null : this.startIndex.get(position);
		if (indexed != null) {
			observe(search, position, indexed);
			return;
		}
		Probe probe = this.naturalWaits.get(position);
		if (probe != null) {
			if (this.recoveryOnly) this.activeRecoveries.remove(search);
		} else {
			probe = this.probes.get(position);
		}
		if (probe == null) {
			if (this.probes.size() >= MAX_PROBES_PER_LEVEL || budget.active >= MAX_PROBES_PER_SERVER) return;
			if (search.prefetch && (this.probes.size() >= MAX_PREFETCH_PROBES_PER_LEVEL
				|| budget.prefetchActive >= MAX_PREFETCH_PROBES_PER_SERVER)) return;
			probe = new Probe(++this.sequence, search.prefetch);
			this.probes.put(position, probe);
			budget.active++;
			if (probe.prefetch) budget.prefetchActive++;
		}
		probe.subscribers.add(search);
		search.outstanding.add(position);
	}

	@Nullable
	private ChunkAccess readyStarts(ChunkPos position) {
		Probe probe = this.probes.get(position);
		if (probe != null && probe.handoff != null) return probe.handoff;
		return this.chunks.reterraforged$readyLocateStarts(position);
	}

	private void prepare(ChunkPos position, Probe probe) {
		long id = probe.id;
		long epoch = this.generation;
		FluvialOverlay hydrology = this.overlay;

		// The actual terrain tile includes its filter border; monument biome samples may straddle a tile edge.
		int minX = position.getMinBlockX() - 32;
		int minZ = position.getMinBlockZ() - 32;
		int maxX = position.getMaxBlockX() + 32;
		int maxZ = position.getMaxBlockZ() + 32;
		if (this.context.cache != null) {
			var lower = this.context.generator.hydrologyFootprint(this.context.cache.chunkToTile(SectionPos.blockToSectionCoord(minX)),
				this.context.cache.chunkToTile(SectionPos.blockToSectionCoord(minZ)));
			var upper = this.context.generator.hydrologyFootprint(this.context.cache.chunkToTile(SectionPos.blockToSectionCoord(maxX)),
				this.context.cache.chunkToTile(SectionPos.blockToSectionCoord(maxZ)));
			minX = lower.minX();
			minZ = lower.minZ();
			maxX = upper.maxX();
			maxZ = upper.maxZ();
		}
		int x0 = minX, z0 = minZ, x1 = maxX, z1 = maxZ;
		boolean lowPriority = isPrefetchOnly(probe);
		probe.preparing = LocateBackground.submit(lowPriority, () -> {
			if (probe.cancelled) return;
			FluvialOverlay.ReadLease lease = null;
			try {
				lease = hydrology.retainRange(x0, z0, x1, z1);
				if (FluvialOverlay.classifyRange(hydrology, x0, z0, x1, z1) == FluvialOverlay.RangeStatus.NEEDS_PREPARATION) {
					// A villager's prefetch may be older than the switch.
					if (!probe.cancelled && (!lowPriority || FluvialOverlay.looksAhead(hydrology))) {
						FluvialOverlay.request(hydrology, x0, z0, x1, z1,
							lowPriority ? FluvialOverlay.Priority.IDLE : FluvialOverlay.Priority.START_AHEAD);
					}
					lease.close();
					lease = null;
				}
			} catch (RuntimeException failure) {
				closeLease(lease);
				lease = null;
				LOGGER.warn("Structure locate range preparation failed for {}", position, failure);
			}
			if (this.closed) {
				closeLease(lease);
			} else {
				Prepared result = new Prepared(epoch, id, position, lease);
				this.prepared.add(result);
				// A concurrent close either drains the message or leaves it for this producer.
				if (this.closed && this.prepared.remove(result)) closeLease(lease);
			}
		});
	}

	private void handle(Prepared result, LocateBudget budget) {
		Probe probe = this.probes.get(result.position);
		if (result.generation != this.generation || probe == null || probe.id != result.id) {
			releaseLease(result.lease);
			return;
		}
		probe.preparing = false;
		if (result.lease == null) {
			probe.retryPreparation = this.pass + 4;
			return;
		}
		RoadWeaverPreview.Lease preview = this.beginPreview.apply(this.level, result.position);
		if (preview == null) {
			releaseLease(result.lease);
			this.probes.remove(result.position);
			this.removeFromBudget(probe, budget);
			probe.nextNaturalCheck = this.pass + NATURAL_RECHECK_PASSES;
			this.naturalWaits.put(result.position, probe);
			// Recovery advances one candidate at a time. Keep its cursor and consumers, not an active slot.
			if (this.recoveryOnly) this.activeRecoveries.removeAll(probe.subscribers);
			return;
		}
		probe.roadWeaver = preview;
		probe.lease = result.lease;
		probe.rangeReadyGameTime = this.level.getGameTime();
		probe.ticketPass = this.pass;
		probe.ticket = true;
		this.chunks.reterraforged$addLocateTicket(result.position, probe.id);
		budget.tickets++;
	}

	private void schedule(ChunkPos position, Probe probe) {
		probe.engineFuture = true;
		this.engineFlights.put(probe, position);
		long epoch = this.generation;
		this.chunks.reterraforged$locateStarts(position).whenComplete((result, error) ->
			this.completed.add(new ProbeResult(epoch, probe, position, result, error)));
	}

	private void handle(ProbeResult result, LocateBudget budget) {
		budget.callbacks++;
		this.engineFlights.remove(result.probe);
		Probe probe = this.probes.get(result.position);
		if (result.generation != this.generation || probe != result.probe) {
			this.release(result.position, result.probe);
			return;
		}
		probe.engineFuture = false;
		if (probe.subscribers.isEmpty()) {
			this.release(result.position, probe);
			this.probes.remove(result.position);
			this.removeFromBudget(probe, budget);
			return;
		}
		ChunkAccess chunk = result.result == null ? null : result.result.orElse(null);
		if (chunk == null) {
			probe.ticketPass = this.pass;
			if (result.error != null || !probe.ticket) {
				if (result.error != null) LOGGER.warn("Structure starts future failed for {}", result.position, result.error);
				this.release(result.position, probe);
				probe.retryPreparation = this.pass + 4;
			}
			return;
		}
		Evidence evidence = this.evidence(chunk, probe.rangeReadyGameTime);
		this.remember(result.position, evidence);
		boolean handoff = probe.subscribers.stream().anyMatch(search ->
			search.revalidating != null && search.revalidating.chunk().equals(result.position));
		boolean cacheStart = probe.prefetch && probe.subscribers.stream().anyMatch(search ->
			search.prefetch && available(search, evidence) > 0);
		boolean demandedStart = probe.subscribers.stream().anyMatch(search ->
			!search.consumers.isEmpty() && available(search, evidence) > 0);
		boolean retain = handoff || cacheStart || demandedStart;
		if (retain) {
			// Retain native data for delivery or briefly as a bounded cache of valid starts, without claiming it.
			probe.handoff = chunk;
			probe.handoffThroughTick = (long) this.tickCount() + (cacheStart ? PREFETCH_START_CACHE_TICKS : 1);
		}
		for (Search search : probe.subscribers) {
			search.outstanding.remove(result.position);
			if (search.revalidating != null && search.revalidating.chunk().equals(result.position)) {
				this.validateSelected(search, chunk);
			}
		}
		if (retain) {
			probe.subscribers.clear();
			return;
		}
		this.release(result.position, probe);
		this.probes.remove(result.position);
		this.removeFromBudget(probe, budget);
	}

	private Evidence evidence(ChunkAccess chunk) {
		return this.evidence(chunk, this.level.getGameTime());
	}

	private Evidence evidence(ChunkAccess chunk, long readyGameTime) {
		var registry = this.level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
		Map<ResourceKey<Structure>, Finding> starts = new HashMap<>();
		chunk.getAllStarts().forEach((structure, start) -> {
			if (start.isValid()) registry.getResourceKey(structure).ifPresent(key -> starts.put(key, new Finding(start.getChunkPos(), start.getReferences())));
		});
		return new Evidence(Map.copyOf(starts), readyGameTime);
	}

	private void remember(ChunkPos position, Evidence evidence) {
		this.startIndex.put(position, evidence);
		if (this.startIndex.size() > 4096) this.startIndex.remove(this.startIndex.keySet().iterator().next());
		Probe probe = this.probes.get(position);
		if (probe == null) probe = this.naturalWaits.get(position);
		if (probe != null) for (Search search : probe.subscribers) observe(search, position, evidence);
		for (Search search : this.searches.values()) {
			if (search.evidence.containsKey(position)) observe(search, position, evidence);
		}
	}

	private void resetFor(ChunkPos position) {
		for (Search search : this.searches.values()) {
			if (search.query.skipKnown() && search.evidence.containsKey(position)) search.restartSelection();
		}
	}

	private void detach(Search search) {
		for (ChunkPos position : search.outstanding) {
			Probe probe = this.naturalWaits.get(position);
			if (probe != null) {
				probe.subscribers.remove(search);
				if (probe.subscribers.isEmpty()) this.naturalWaits.remove(position);
				continue;
			}
			probe = this.probes.get(position);
			if (probe == null) continue;
			probe.subscribers.remove(search);
			if (probe.subscribers.isEmpty() && !probe.engineFuture) {
				probe.cancelled = true;
				this.release(position, probe);
				this.probes.remove(position);
			} else if (probe.subscribers.isEmpty()) {
				// Retain the compatibility/read leases until the already running native callback settles.
				this.removeTicket(position, probe);
			}
		}
		search.outstanding.clear();
	}

	private void release(ChunkPos position, Probe probe) {
		this.removeTicket(position, probe);
		probe.handoff = null;
		if (probe.roadWeaver != null) probe.roadWeaver.close();
		probe.roadWeaver = null;
		releaseLease(probe.lease);
		probe.lease = null;
	}

	private void removeTicket(ChunkPos position, Probe probe) {
		if (probe.ticket) this.chunks.reterraforged$removeLocateTicket(position, probe.id);
		probe.ticket = false;
	}

	private static void closeLease(@Nullable FluvialOverlay.ReadLease lease) {
		if (lease != null) lease.close();
	}

	private static void releaseLease(@Nullable FluvialOverlay.ReadLease lease) {
		if (lease != null && lease != FluvialOverlay.ReadLease.NONE) LocateBackground.release(lease::close);
	}

	private int tickCount() {
		return this.level.getServer().getTickCount();
	}

	private static long threadCpu() {
		return TRACE && CPU.isCurrentThreadCpuTimeSupported() ? CPU.getCurrentThreadCpuTime() : -1;
	}
}
