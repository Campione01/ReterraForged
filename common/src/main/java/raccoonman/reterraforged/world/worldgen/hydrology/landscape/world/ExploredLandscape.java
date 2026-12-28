package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import net.minecraft.server.MinecraftServer;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.server.LandmassWaitGrace;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseLandBitmap;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.Exploration;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.ExplorationStatus;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassKeeper;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassLog;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyOverlayStats;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LocalSeaRules;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CanonicalLandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.StartAhead;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.StoredLandmassKeeper;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * The REALISTIC landscape of a world whose store follows exploration, for the life of the level that opened it: the world's landmass
 * store and the one lazy overlay over it, which the level generates with and every add-on context gets through the registry. A
 * landmass is computed the first time anything needs it and committed to the store before anything reads it; a landmass the store
 * has, seeded from the editor or explored before, is opened from it and never computed. The game tells it where the players are and
 * are about to be, and whether a single-player game is paused ({@link RealisticExploration}); whoever changes the player's settings
 * saves them here. The level closes it when it closes.
 */
public final class ExploredLandscape implements FluvialWorldSession {
	/** The folder beside the store's layout directory where a computation keeps its scratch files while it runs. */
	public static final String WORK = "work";
	private static final long LOCATION_LOG_INTERVAL = TimeUnit.SECONDS.toNanos(1);

	private final LandmassStore store;
	private @Nullable HydrologyDatapackExport exportService;
	private final LazyFluvialOverlay overlay;
	private final StartAhead startAhead;
	private final KeeperLog keeper;
	private final List<LandmassStore.Orphan> orphans;
	private final Consumer<String> info;
	private final AtomicBoolean closed = new AtomicBoolean();
	private final AtomicInteger serverThreadWaits = new AtomicInteger();
	private final AtomicInteger activeLandmassWaits = new AtomicInteger();
	private long lastLocationLog = System.nanoTime() - LOCATION_LOG_INTERVAL;
	@Nullable
	private volatile Thread serverThread;
	// A dedicated server's: when its next tick is due, which names the tick its watchdog checks, and what that watchdog leaves out.
	@Nullable
	private volatile LongSupplier watchdogTick;
	@Nullable
	private volatile LandmassWaitGrace grace;

	/**
	 * The landscape of a world with today's preparation behind it.
	 *
	 * @param request names the world's preset, seed and noise registry
	 * @param cacheTiles decoded raster tiles each opened landmass may hold
	 */
	public static ExploredLandscape open(LandmassStore store, FluvialOverlayRequest request, int cacheTiles, Consumer<String> info, Consumer<String> warn)
		throws IOException, FluvialOverlayUnavailableException {
		HolderGetter<Noise> noises = Objects.requireNonNull(request.noises(), "a landscape that follows exploration needs the world's noise registry");
		store.requireCanonicalIdentity(FluvialRepository.Identity.ofWorld(request.preset(), request.seed(), store.world().prodAlgorithmVersion()),
			IslandDomainFingerprint.from(request.preset()));
		Preset preset = request.preset();
		var dispatch = WorldFluvialRepositoryLoader.readPreparationDispatch(store);
		Path work = store.root().resolve(WORK);
		leftovers(work, warn);
		CanonicalLandmassSource source = new CanonicalLandmassSource(preset, noises, request.seed(), authorsRills(store, preset));
		var session = new ExploredLandscape(store, source, source.bitmap(), store.identity().unitsPerNormalized(),
			preset.fluvialErosion().quality, cacheTiles, info, warn);
		dispatch.ifPresent(session.overlay::installPreparationDispatch);
		session.exportService = FluvialWorldSession.exports(store, request);
		return session;
	}

	@Override
	public @org.jetbrains.annotations.Nullable raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch preparationDispatch() {
		return this.overlay.preparationDispatch();
	}

	/** A seeded companion, even an empty plan, marks a world that authors rills during exploration. */
	static boolean authorsRills(LandmassStore store, Preset preset) {
		return preset.rivers().rillsEnabled && store.seeded().stream().anyMatch(entry -> entry.rills() != null);
	}

	/**
	 * @param presetQuality the quality of the world's preset, which the exploration quality follows unless the player chose another
	 * @throws IOException the store's directory cannot be listed; the source is closed
	 */
	public ExploredLandscape(LandmassStore store, LandmassSource source, CoarseLandBitmap bitmap, int unitsPerNormalized, FluvialQuality presetQuality, int cacheTiles,
		Consumer<String> info, Consumer<String> warn) throws IOException {
		this.store = Objects.requireNonNull(store, "store");
		this.info = info;
		try {
			if (source instanceof CanonicalLandmassSource canonical) canonical.attachStore(store);
			// Every raster header now, at level start: the first lookup that finds no entry would otherwise read them on a chunk worker.
			this.orphans = store.orphans();
		} catch (IOException | RuntimeException failure) {
			source.close();
			throw failure;
		}
		for (LandmassStore.Orphan orphan : this.orphans) {
			warn.accept("The REALISTIC landmass " + orphan.domainId() + " has files without an entry (" + orphan.raster().fileName()
				+ "), left by an interrupted write; they are completed when the landmass is first needed");
		}
		if (store.staleLandmasses() > 0) {
			info.accept(String.format(Locale.ROOT, "REALISTIC landscape: %d landmass(es) of this world were computed by an older build; each is discarded"
				+ " and computed again when it is first needed. %s", store.staleLandmasses(), LandmassStore.STALE_SEAMS));
		}
		this.keeper = new KeeperLog(store, new StoredLandmassKeeper(store, cacheTiles), info);
		this.overlay = new LazyFluvialOverlay(bitmap, source, LocalSeaRules.PROVISIONAL, unitsPerNormalized,
			Exploration.stored(store, presetQuality, cacheTiles).withKeeper(this.keeper));
		this.startAhead = new StartAhead(this.overlay);
		this.overlay.onWait(new LazyFluvialOverlay.WaitListener() {
			@Override
			public void waiting(LazyFluvialOverlay.Landmass landmass, long found, boolean point) {
				ExploredLandscape.this.waiting(found);
			}

			@Override
			public void waited(LazyFluvialOverlay.Landmass landmass, long nanos, boolean point, @Nullable Throwable failure) {
				ExploredLandscape.this.waited(landmass, nanos, failure);
			}

			@Override
			public void located(int blockX, int blockZ, long nanos, int landmasses) {
				ExploredLandscape.this.located(blockX, blockZ, nanos, landmasses);
			}

			@Override
			public void locating(long begun) {
				ExploredLandscape.this.waiting(begun);
			}

			@Override
			public void locateEnded(long nanos, @Nullable Throwable failure, boolean retryAvailable) {
				ExploredLandscape.this.locateEnded(nanos, failure, retryAvailable);
			}

			@Override
			public void waitingForMemory(long begun) {
				ExploredLandscape.this.waiting(begun);
			}

			@Override
			public void waitedForMemory(long nanos, boolean admitted) {
				ExploredLandscape.this.waitedForMemory(nanos, admitted);
			}
		});
	}

	private static void leftovers(Path work, Consumer<String> warn) {
		if (!Files.isDirectory(work)) {
			return;
		}
		try (Stream<Path> left = Files.list(work)) {
			long count = left.count();
			if (count > 0) {
				warn.accept(count + " scratch folder(s) of REALISTIC landmass computations that did not finish are in " + work
					+ "; the world never reads them and they can be removed while the world is closed");
			}
		} catch (IOException ignored) {
			// Only a warning depends on it.
		}
	}

	public LandmassStore store() {
		return this.store;
	}

	@Override
	public HydrologyDatapackExport exportService() {
		return Objects.requireNonNull(this.exportService, "This exploration session was constructed without a preset");
	}

	/** The seat: the overlay the level generates with and the registry gives every add-on context. */
	public LazyFluvialOverlay overlay() {
		return this.overlay;
	}

	public StartAhead startAhead() {
		return this.startAhead;
	}

	/** The rasters without an entry that the store had when this landscape was opened, read before any lookup. */
	public List<LandmassStore.Orphan> orphansAtOpen() {
		return this.orphans;
	}

	/** Waits of the server thread for a landmass so far; each is logged. */
	public int serverThreadWaits() {
		return this.serverThreadWaits.get();
	}

	/**
	 * Saves the player's settings and makes the overlay take them: the pause and the worker limits at once, the quality for every
	 * landmass not yet computed, the start-ahead distance from the next sample of the players.
	 */
	public void saveSettings(LandmassWorldSettings settings) throws IOException {
		this.store.saveSettings(settings);
		this.overlay.settingsChanged();
	}

	/**
	 * The level's server, once the level is bound: its thread is the one whose waits are logged, and the game's hints about its
	 * players reach this landscape. Null leaves the hints out and takes the calling thread as the server thread. The binding calls it.
	 */
	public void attach(@Nullable Object server) {
		this.attach(server, server instanceof MinecraftServer minecraft && minecraft.isDedicatedServer() ? minecraft::getNextTickTime : null);
	}

	/**
	 * {@link #attach(Object)}, given when the next tick of a server with a watchdog is due (it names the tick the watchdog checks), or
	 * null for a server without one: a single-player game, whose waits nothing leaves out.
	 */
	public void attach(@Nullable Object server, @Nullable LongSupplier watchdogTick) {
		this.serverThread = server instanceof MinecraftServer minecraft ? minecraft.getRunningThread() : Thread.currentThread();
		if (server instanceof MinecraftServer) AdmissionCollector.shared().serverThread(this.serverThread);
		this.watchdogTick = watchdogTick;
		this.grace = watchdogTick == null ? null : new LandmassWaitGrace();
		RealisticExploration.attach(server, this);
	}

	/**
	 * On a dedicated server's watchdog thread: what the watchdog leaves out of the tick due at {@code nextTickTime}, the server
	 * thread's waits for landmasses in it (at most 5 minutes). The first time in a tick that this keeps the tick within
	 * {@code max-tick-time}, one line says so, with what an operator can do about it.
	 */
	public long watchdogGrace(long nextTickTime, long now, long maxTickNanos) {
		LandmassWaitGrace current = this.grace;
		if (current == null) {
			return 0L;
		}
		boolean workActive = this.activeLandmassWaits.get() > 0 || this.overlay.hasRunningSolves();
		long waited = current.sampleChunkWait(nextTickTime, now, workActive, () -> ServerThreadWaits.chunkBlocked(this.serverThread));
		long over = now - nextTickTime;
		if (waited > 0L && over > maxTickNanos && current.firstSave(nextTickTime)) {
			String verdict = over - waited <= maxTickNanos ? "does not count that time"
				: waited >= LandmassWaitGrace.MAX_NANOS ? "counts the waiting beyond 5 minutes" : "does not count it, but the rest of the tick is over the limit too";
			this.info.accept(String.format(Locale.ROOT, "REALISTIC hydrology: this server tick has waited %.1f s for landmasses and chunk dependencies so far; "
				+ "the watchdog %s (max-tick-time %d ms, at most 5 minutes of waiting per tick). On a server that uses /locate, explorer maps or dolphins far "
				+ "from explored land, pregenerate that land or raise max-tick-time in server.properties.", waited / 1e9, verdict, maxTickNanos / 1_000_000L));
		}
		return waited;
	}

	// The server thread starts to wait: the watchdog of a dedicated server leaves the wait out of its tick from now on.
	private void waiting(long found) {
		this.activeLandmassWaits.incrementAndGet();
		LandmassWaitGrace current = this.grace;
		LongSupplier tick = this.watchdogTick;
		if (current != null && tick != null && Thread.currentThread() == this.serverThread) {
			current.begin(tick.getAsLong(), found);
		}
	}

	// A first touch on the server thread (a structure or biome search, a chunk loaded there) is an accepted wait: one line each.
	private void waited(LazyFluvialOverlay.Landmass landmass, long nanos, @Nullable Throwable failure) {
		this.activeLandmassWaits.decrementAndGet();
		if (Thread.currentThread() != this.serverThread) {
			return;
		}
		LandmassWaitGrace current = this.grace;
		if (current != null) {
			current.end(System.nanoTime());
		}
		this.serverThreadWaits.incrementAndGet();
		this.info.accept(String.format(Locale.ROOT, "REALISTIC hydrology: the server thread waited %.2f s for landmass %s at %d, %d, for %s%s", nanos / 1e9,
			landmass.id(), landmass.plan().startBlockX(), landmass.plan().startBlockZ(), ServerThreadWaits.reason(),
			failure == null ? "" : "; it could not be had (" + failure.getMessage() + ")"));
	}

	// The server thread waited for other region floods to end and give back their heap: the same grace as a wait for a landmass
	// (waiting above began it), and one line.
	private void waitedForMemory(long nanos, boolean admitted) {
		this.activeLandmassWaits.decrementAndGet();
		if (Thread.currentThread() != this.serverThread) {
			return;
		}
		LandmassWaitGrace current = this.grace;
		if (current != null) {
			current.end(System.nanoTime());
		}
		this.info.accept(String.format(Locale.ROOT, "REALISTIC hydrology: the server thread waited %.2f s for the memory other landmass floods held, for %s%s",
			nanos / 1e9, ServerThreadWaits.reason(), admitted ? "" : "; they did not end in time, so this request fails and is tried again by the next one"));
	}

	// The server thread's own first touch (review 2, minor 3): the source floods a region in that call, for seconds when it is
	// large; it is a wait for land like the others, under the same grace (waiting above began it). The line follows in located.
	private void locateEnded(long nanos, @Nullable Throwable failure, boolean retryAvailable) {
		this.activeLandmassWaits.decrementAndGet();
		if (Thread.currentThread() != this.serverThread) {
			return;
		}
		LandmassWaitGrace current = this.grace;
		if (current != null) {
			current.end(System.nanoTime());
		}
		if (failure != null) {
			boolean memory = failure instanceof LandmassUnavailableException refused && refused.memoryRefusal();
			String result = "it could not be had";
			if (memory) {
				result = retryAvailable ? "the source refused it for memory, and the request is tried once more if the heap allows"
					: "the source refused it for memory on the final attempt, so this request fails";
			}
			this.info.accept(String.format(Locale.ROOT, "REALISTIC hydrology: the server thread spent %.2f s locating land for %s; %s (%s)", nanos / 1e9,
				ServerThreadWaits.reason(), result, failure.getMessage()));
		}
	}

	// The locate that comes before a first touch, when the server thread pays it.
	private void located(int blockX, int blockZ, long nanos, int landmasses) {
		if (Thread.currentThread() != this.serverThread) {
			return;
		}
		long now = System.nanoTime();
		if (now - this.lastLocationLog < LOCATION_LOG_INTERVAL) {
			return;
		}
		this.lastLocationLog = now;
		this.info.accept(String.format(Locale.ROOT, "REALISTIC hydrology: the server thread located %d landmass(es) around %d, %d in %.2f s, for %s", landmasses, blockX,
			blockZ, nanos / 1e9, ServerThreadWaits.reason()));
	}

	/**
	 * Stops the overlay's work (running computations through their cancel signal, waiters fail at once) and closes the store's
	 * keeper; a landmass being committed at that moment is still committed. Afterwards nothing of this landscape runs or waits, so
	 * nothing holds up the world's saving. Closing again does nothing.
	 */
	@Override
	public void close() {
		if (!this.closed.compareAndSet(false, true)) {
			return;
		}
		long begun = System.nanoTime();
		if (this.exportService != null) this.exportService.close();
		RealisticExploration.detach(this);
		this.overlay.onWait(null);
		this.overlay.close();
		LazyOverlayStats stats = this.overlay.stats();
		StoredLandmassKeeper kept = this.keeper.stored;
		this.info.accept(String.format(Locale.ROOT,
			"REALISTIC exploration of %s closed in %d ms: %d resident landmass(es), %d computed and committed, %d opened from the store, %d refused, %d damaged; "
				+ "%d wait(s) for a landmass (%d on the server thread, %d on RTF's tile pools), %d cell(s) resolved on RTF's tile pools",
			this.store.root(), (System.nanoTime() - begun) / 1_000_000L, this.overlay.landmasses().size(), kept.committed(), kept.opened(), kept.refused(), kept.damaged(),
			stats.waitCount(), this.serverThreadWaits.get(), stats.tilePoolWaits(), stats.tilePoolResolves()));
	}

	// The store's keeper, with one line in the log for every landmass it opens, commits or refuses.
	private static final class KeeperLog implements LandmassKeeper, LandmassLog.Sink {
		final Set<String> seededIds;
		final StoredLandmassKeeper stored;
		final Consumer<String> info;

		@Override public void computationInfo(String line) { this.info.accept(line); }

		@Override
		public boolean canRecallEvicted() {
			return this.stored.canRecallEvicted();
		}

		@Override
		public boolean keeps(LandmassSource.Plan plan) throws IOException {
			return this.stored.keeps(plan);
		}

		KeeperLog(LandmassStore store, StoredLandmassKeeper stored, Consumer<String> info) {
			this.seededIds = store.seededIds();
			this.stored = stored;
			this.info = info;
		}

		@Override
		public Kept recall(LandmassSource.Plan plan) throws IOException {
			return this.recallForComputation(plan).kept();
		}

		@Override
		public Recall recallForComputation(LandmassSource.Plan plan) throws IOException {
			long begun = System.nanoTime();
			Recall recalled = this.stored.recallForComputation(plan);
			Kept kept = recalled.kept();
			if (kept == null || kept.damaged()) {
				return recalled;
			}
			if (kept.orphaned()) {
				this.info.accept(String.format(Locale.ROOT, "REALISTIC landmass %s at %d, %d has files without an entry; it is computed to complete them", plan.id(),
					plan.startBlockX(), plan.startBlockZ()));
			} else if (kept.island() != null) {
				String origin = this.seededIds.contains(plan.id()) ? "seeded" : "explored";
				this.info.accept(String.format(Locale.ROOT, "REALISTIC landmass %s at %d, %d opened from the world's store (%s, %s) in %d ms", plan.id(), plan.startBlockX(),
					plan.startBlockZ(), origin, quality(kept.nodeBudget()), (System.nanoTime() - begun) / 1_000_000L));
			} else {
				this.info.accept(String.format(Locale.ROOT, "REALISTIC landmass %s at %d, %d keeps RTF's own rivers, as its entry says: %s", plan.id(), plan.startBlockX(),
					plan.startBlockZ(), kept.refusal().kind()));
			}
			return recalled;
		}

		@Override
		public Kept keep(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Computed computed, int workers) throws IOException, Conflict {
			return this.keep(plan, nodeBudget, computed, workers, OpeningRoom.UNLIMITED);
		}

		@Override
		public Kept keep(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Computed computed, int workers, OpeningRoom room)
			throws IOException, Conflict {
			Kept kept = this.stored.keep(plan, nodeBudget, computed, workers, room);
			if (!kept.damaged() && kept.recalled()) {
				this.logRacedWinner(plan, kept);
			} else if (!kept.damaged()) {
				LandmassLog.committed(this.info, String.format(Locale.ROOT,
					"REALISTIC landmass %s at %d, %d computed (%s, %d ms) and committed to the world's store: stored form %s, %d bytes", plan.id(), plan.startBlockX(),
					plan.startBlockZ(), quality(nodeBudget), computed.timing().prepareMillis(), kept.storedFormHash(), kept.bytes()));
			}
			return kept;
		}

		@Override
		public Kept refuse(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Refused refusal) throws IOException, Conflict {
			Kept kept = this.stored.refuse(plan, nodeBudget, refusal);
			if (!kept.damaged() && kept.recalled()) {
				this.logRacedWinner(plan, kept);
			} else if (!kept.damaged()) {
				LandmassLog.committed(this.info, String.format(Locale.ROOT, "REALISTIC landmass %s at %d, %d keeps RTF's own rivers for good (%s): %s; committed to the world's store", plan.id(),
					plan.startBlockX(), plan.startBlockZ(), refusal.kind(), refusal.detail()));
			}
			return kept;
		}

		private void logRacedWinner(LandmassSource.Plan plan, Kept kept) {
			LandmassLog.committed(this.info, String.format(Locale.ROOT, "REALISTIC landmass %s at %d, %d opened after a concurrent commit (%s): stored form %s, %d bytes",
				plan.id(), plan.startBlockX(), plan.startBlockZ(), quality(kept.nodeBudget()), kept.storedFormHash(), kept.bytes()));
		}

		@Override
		public void close() {
			this.stored.close();
		}

		private static String quality(int nodeBudget) {
			FluvialQuality quality = ExplorationStatus.quality(nodeBudget);
			return quality == null ? nodeBudget + " nodes" : quality.name();
		}
	}
}
