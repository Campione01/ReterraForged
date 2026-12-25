package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.PreviewPreparationCache;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandSamplers;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleExporter;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.DeferredIsland;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkipReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkippedCandidate;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationDomains.Domain;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** Prepares one verified, preview-only island set without accessing a running world. */
public final class FluvialPreparationService {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	private static final AtomicInteger RUN_IDS = new AtomicInteger();
	private static final int PRIORITY = Thread.NORM_PRIORITY - 1;
	static final int BYTES_PER_NODE = SolveBackends.BYTES_PER_NODE;
	static final long IO_HEADROOM = 32L * 1024 * 1024;
	private final HydrologyArtifactStore store;
	private final int workers;
	private final LongSupplier availableHeap;
	private final SolveBackends.Backend backend;
	private final ContextFactory contexts;
	private final boolean legacyReference;
	private final LongSupplier nanoTime;
	private volatile java.util.function.@org.jetbrains.annotations.Nullable BiFunction<LandmassPreparation.Plan, Integer, LandmassPreparation.Computation> computeForTest;

	/**
	 * Test hook: a computation outcome for a plan and island ordinal instead of computing it (null: compute). A limit that refuses
	 * only at computation time cannot be built from fixture terrain: the plan's region was resolved within the same limits first.
	 */
	void computeForTest(java.util.function.@org.jetbrains.annotations.Nullable BiFunction<LandmassPreparation.Plan, Integer, LandmassPreparation.Computation> outcome) {
		this.computeForTest = outcome;
	}
	private final AtomicBoolean running = new AtomicBoolean();

	public FluvialPreparationService(Path previewStoreRoot) throws IOException {
		this(previewStoreRoot, Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 16));
	}

	public FluvialPreparationService(Path previewStoreRoot, int workers) throws IOException {
		this(new HydrologyArtifactStore(previewStoreRoot.toAbsolutePath().normalize(), ArtifactLimits.PREVIEW,
			HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE), workers);
	}

	/** Use the same preview store for preparation, pinning, and cache maintenance. */
	public FluvialPreparationService(HydrologyArtifactStore store, int workers) {
		this(store, workers, FluvialPreparationService::availableHeap);
	}

	/** The supplied byte count sets the heap budget used by preflight for each run. */
	public FluvialPreparationService(HydrologyArtifactStore store, int workers, LongSupplier availableHeap) {
		this(store, workers, availableHeap, SolveBackends.cpu(workers).solve(), FluvialPreparationService::context, false);
	}

	/** Existing solver-injection fixtures exercise only the unchanged legacy reference path, never the editor default. */
	FluvialPreparationService(HydrologyArtifactStore store, int workers, LongSupplier availableHeap,
		Function<HydrologyInput, HydrologyResult> solver) {
		this(store, workers, availableHeap, solver, FluvialPreparationService::context, true);
	}

	FluvialPreparationService(HydrologyArtifactStore store, int workers, LongSupplier availableHeap, ContextFactory contexts) {
		this(store, workers, availableHeap, SolveBackends.cpu(workers).solve(), contexts, false);
	}

	FluvialPreparationService(HydrologyArtifactStore store, int workers, LongSupplier availableHeap, ContextFactory contexts, LongSupplier nanoTime) {
		this(store, workers, availableHeap, SolveBackends.cpu(workers).solve(), contexts, false, nanoTime);
	}

	/** Explicit retained legacy adapter; editor and canonical exploration use the ordinary constructors. */
	public static FluvialPreparationService legacyReference(HydrologyArtifactStore store, int workers) {
		return legacyReference(store, workers, FluvialPreparationService::availableHeap);
	}

	static FluvialPreparationService legacyReference(HydrologyArtifactStore store, int workers, LongSupplier availableHeap) {
		return legacyReference(store, workers, availableHeap, SolveBackends.cpu(workers).solve());
	}

	static FluvialPreparationService legacyReference(HydrologyArtifactStore store, int workers, LongSupplier availableHeap,
		Function<HydrologyInput, HydrologyResult> solver) {
		return new FluvialPreparationService(store, workers, availableHeap, solver);
	}

	private FluvialPreparationService(HydrologyArtifactStore store, int workers, LongSupplier availableHeap,
		Function<HydrologyInput, HydrologyResult> solver, ContextFactory contexts, boolean legacyReference) {
		this(store, workers, availableHeap, solver, contexts, legacyReference, System::nanoTime);
	}

	private FluvialPreparationService(HydrologyArtifactStore store, int workers, LongSupplier availableHeap,
		Function<HydrologyInput, HydrologyResult> solver, ContextFactory contexts, boolean legacyReference, LongSupplier nanoTime) {
		if (workers < 1) throw new IllegalArgumentException("Worker count must be positive");
		this.store = Objects.requireNonNull(store);
		this.workers = workers;
		this.availableHeap = Objects.requireNonNull(availableHeap);
		this.backend = new SolveBackends.Backend(SolveBackends.cpu(workers).decision(), Objects.requireNonNull(solver));
		this.contexts = Objects.requireNonNull(contexts);
		this.legacyReference = legacyReference;
		this.nanoTime = Objects.requireNonNull(nanoTime);
	}

	@FunctionalInterface
	interface ContextFactory { GeneratorContext create(Preset preset, HolderGetter<Noise> noises, long seed); }

	private static GeneratorContext context(Preset preset, HolderGetter<Noise> noises, long seed) {
		return GeneratorContext.makeUncached(preset, noises, seed, 3, 0, 2, null);
	}

	/** True until the current prepare call has finished its run and joined its threads. */
	public boolean isRunning() {
		return this.running.get();
	}

	/**
	 * Blocks until computation, staging cleanup, and run-owned threads have all finished.
	 * The cancel supplier must be thread-safe; callbacks are serialized and may run on a preparation worker.
	 */
	public FluvialPreparationResult prepare(FluvialPreparationRequest request, BooleanSupplier cancelled,
		Consumer<FluvialPreparationProgress> progress) throws IOException {
		return this.prepareOwned(request, PreparationWork.fixed(this.workers, PRIORITY, cancelled), progress);
	}

	/** Runs on the caller's computation coordinator, so an in-place pause can release and reacquire that caller's slot. */
	public FluvialPreparationResult prepare(FluvialPreparationRequest request, PreparationWork work,
		Consumer<FluvialPreparationProgress> progress) throws IOException {
		Objects.requireNonNull(request);
		Objects.requireNonNull(work);
		Objects.requireNonNull(progress);
		int priority = work.threadPriority();
		if (priority < Thread.MIN_PRIORITY || priority > Thread.MAX_PRIORITY) throw new IllegalArgumentException("Invalid preparation priority");
		if (!this.running.compareAndSet(false, true)) throw new IllegalStateException("A fluvial preparation is already running");
		try {
			return this.run(request, () -> Thread.currentThread().isInterrupted() || work.cancelled(), progress,
				"RTF-Fluvial-Preparation-" + RUN_IDS.incrementAndGet(), work);
		} finally {
			this.running.set(false);
		}
	}

	private FluvialPreparationResult prepareOwned(FluvialPreparationRequest request, PreparationWork work,
		Consumer<FluvialPreparationProgress> progress) throws IOException {
		Objects.requireNonNull(request);
		Objects.requireNonNull(work);
		Objects.requireNonNull(progress);
		int priority = work.threadPriority();
		if (priority < Thread.MIN_PRIORITY || priority > Thread.MAX_PRIORITY) throw new IllegalArgumentException("Invalid preparation priority");
		if (!this.running.compareAndSet(false, true)) throw new IllegalStateException("A fluvial preparation is already running");
		var interrupted = new AtomicBoolean();
		String name = "RTF-Fluvial-Preparation-" + RUN_IDS.incrementAndGet();
		var task = new FutureTask<>(() -> this.run(request, () -> interrupted.get() || work.cancelled(), progress, name, work));
		Thread coordinator = ownedThread(task, name + "-Run", priority);
		boolean wasInterrupted = false;
		try {
			coordinator.start();
			for (;;) {
				try {
					return task.get();
				} catch (InterruptedException requested) {
					wasInterrupted = true;
					interrupted.set(true);
				} catch (ExecutionException failed) {
					Throwable cause = failed.getCause();
					if (cause instanceof IOException io) throw io;
					if (cause instanceof RuntimeException runtime) throw runtime;
					if (cause instanceof Error error) throw error;
					throw new IOException("Fluvial preparation failed", cause);
				}
			}
		} finally {
			join(coordinator);
			this.running.set(false);
			if (wasInterrupted) Thread.currentThread().interrupt();
		}
	}

	public WorldFluvialBinding exportBundle(Path datapackOutputRoot, FluvialPreparationResult ready) throws IOException {
		if (!this.store.directory().equals(ready.storeDirectory())) throw new IOException("Fluvial result belongs to another preview store");
		if (!ready.canonicalLandmasses().isEmpty()) {
			return WorldFluvialBundleExporter.exportCanonical(datapackOutputRoot, this.store, ready.manifest(), ready.canonicalLandmasses(), ready.dispatch());
		}
		if (this.legacyReference) return WorldFluvialBundleExporter.export(datapackOutputRoot, this.store, ready.manifest());
		throw new UnsupportedArtifactVersionException("Fluvial preparation", "identity", 2, CanonicalLandmassResolver.ALGORITHM_VERSION);
	}

	private FluvialPreparationResult run(FluvialPreparationRequest request, BooleanSupplier cancelled,
		Consumer<FluvialPreparationProgress> progress, String name, PreparationWork work) throws IOException {
		if (this.legacyReference) {
			var legacy = FluvialPreparationRequest.legacyReference(request.preset(), request.noises(), request.worldSeed(), request.spawnSearchCenter(),
				request.forcing(), request.overrides());
			return this.runLegacyReference(legacy, cancelled, progress, name, work);
		}
		return this.runCanonical(request, cancelled, progress, name, work);
	}

	private FluvialPreparationResult runCanonical(FluvialPreparationRequest request, BooleanSupplier cancelled,
		Consumer<FluvialPreparationProgress> progress, String name, PreparationWork work) throws IOException {
		var tracker = new PreparationProgressTracker(progress, this.workers, this.nanoTime);
		var run = new Run(tracker, cancelled, work);
		HydrologyArtifactStore staging = null;
		PreviewPreparationCache cache = null;
		try {
			run.control.check();
			Preset preset = request.preset();
			run.step(Stage.ANCHOR, 0.0);
			if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) {
				throw new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.MODE_OFF, "REALISTIC hydrology is turned off");
			}
			var settings = preset.fluvialErosion();
			int requestedCount = settings.effectiveMaximumComputedIslands(preset.world().continent.continentType);
			int timeBudgetSeconds = request.options().timeBudgetSeconds();
			boolean spawnFirst = request.spawnFirst();
			cache = PreviewPreparationCache.open(this.store, preset, request.noises(), request.worldSeed(), request.inputFingerprint(),
				request.settingsFingerprint(), request.spawnSearchCenter(), spawnFirst, timeBudgetSeconds);
			if (cache != null) {
				var restored = cache.restoreRequest(run.control::check);
				if (restored != null) {
					tracker.planned(restored.islands().stream().map(IslandReport::lattice).toList());
					tracker.island(restored.islands().size() - 1, restored.islands().getLast().lattice());
					var result = new FluvialPreparationResult(restored.storeDirectory(), restored.manifest(), restored.islands(), tracker.elapsedMillis(),
						restored.skippedCandidates(), restored.canonicalLandmasses(), restored.resolutionGeodesicCosts(), restored.dispatch());
					ready(tracker);
					return result;
				}
			}
			var entries = new ArrayList<WorldFluvialManifest.IslandEntryV3>();
			var reports = new ArrayList<IslandReport>();
			var skipped = new ArrayList<SkippedCandidate>();
			var canonical = new LinkedHashMap<String, CanonicalLandmassFile.Prepared>();
			Map<String, LandmassPreparation.GeodesicCost> resolutionCosts = Map.of();
			var deferred = List.<DeferredIsland>of();
			StopReason stopReason = StopReason.COMPLETED;
			GeneratorContext context = this.contexts.create(preset, request.noises(), request.worldSeed());
			HydrologyScheduler scheduler = null;
			try {
				Heightmap heightmap = context.generator.getHeightmap();
				var sampler = TerrainSurfaceSampler.heightmap(heightmap);
				SpawnType spawnType = preset.world().properties.spawnType;
				BlockPos selectedSpawn = spawnType == SpawnType.USER_SELECTED ? spawnType.getSearchCenter(context) : null;
				if (selectedSpawn != null) {
					var sample = new TerrainSurfaceSampler.Sample();
					sampler.sample(selectedSpawn.getX(), selectedSpawn.getZ(), sample);
					if (!sample.land()) throw FluvialPreparationRefusedException.spawnNotOnLand();
				}
				BlockPos center = request.spawnSearchCenter();
				if (center == null) center = selectedSpawn != null ? selectedSpawn : spawnType.getSearchCenter(context);
				var preparation = new LandmassPreparation(preset, request.noises(), request.worldSeed(), this.availableHeap,
					() -> this.contexts.create(preset, request.noises(), request.worldSeed()), request.forcing(), request.overrides());
				// Publish under the identity of the forcing and settings the preparation solves with.
				var effective = request.effectiveSettings();
				if (preparation.forcing() != request.forcing() || !preparation.settingsFingerprint().equals(request.settingsFingerprint())
					|| !effective.sameEffectiveTuple(preparation.effectiveSettings(effective.effective().nodeBudget()))) {
					throw new IllegalStateException("The landmass preparation's forcing or settings identity differs from the request's");
				}
				run.step(Stage.ANCHOR, 1.0);
				run.step(Stage.DOMAIN, 0.0);
				int samplerWorkers = Math.min(this.workers,
					Math.max(1, raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers.capacity() - 1));
				var domainSamplers = new LandSamplers(samplerWorkers, work.threadPriority(), "RTF-Fluvial-Domain-Sampler");
				preparation.topology().samplingPool(domainSamplers, 1);
				PreparationDomains.CanonicalDiscovery discovery;
				try {
					discovery = PreparationDomains.discoverCanonical(
						FluvialNeighborAnchorSampler.nearestCenter((x, z) -> heightmap.continent().getNearestCenter(x, z)), sampler, center,
						selectedSpawn, request.worldSeed(), IslandDomainFingerprint.from(preset), preparation,
						effective.effective().namedQuality().orElseThrow(), requestedCount,
						() -> cancelled.getAsBoolean() || work.cancelled(), run.control::check,
						event -> run.step(Stage.DOMAIN, Math.min(0.95D,
							event.totalSamples() / (double) CanonicalLandmassResolver.Limits.PRODUCTION.maxClassifiedNodes())));
				} finally {
					preparation.topology().samplingPool(null, 0);
					domainSamplers.close();
				}
				var plans = discovery.plans();
				resolutionCosts = discovery.geodesicCosts();
				skipped.addAll(discovery.skipped());
				run.step(Stage.DOMAIN, 1.0);
				run.step(Stage.LATTICE, 0.0);
				var planned = spawnFirst ? List.of(plans.getFirst()) : plans;
				tracker.planned(planned.stream().map(LandmassPreparation.Plan::initialLattice).toList());
				run.step(Stage.LATTICE, 1.0);
				staging = this.store.createStaging();
				scheduler = new HydrologyScheduler(new HydrologyScheduler.Config(name, 1, this.workers, 4, work.threadPriority()));
				for (int i = 0; i < plans.size(); i++) {
					if (i > 0 && (spawnFirst || timeBudgetSeconds > 0 && tracker.elapsedMillis() >= timeBudgetSeconds * 1000L)) {
						stopReason = spawnFirst ? StopReason.DEFERRED_TO_EXPLORATION : StopReason.TIME_BUDGET_EXHAUSTED;
						deferred = plans.subList(i, plans.size()).stream().map(plan -> {
							var descriptor = plan.descriptor();
							return new DeferredIsland(descriptor.id().value(), descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), settings.quality);
						}).toList();
						break;
					}
					var plan = plans.get(i);
					tracker.island(i, plan.initialLattice());
					BlockPos spawn = i == 0 ? selectedSpawn : null;
					var member = cache == null ? null : cache.member(plan, spawn);
					var restored = cache == null ? null : cache.restoreMember(member, run.control::check);
					if (restored != null) {
						var entry = restored.manifest().islands()[0];
						entries.add(PreviewPreparationCache.ordinal(entry, entries.size()));
						var report = restored.islands().getFirst();
						reports.add(report);
						tracker.grown(report.lattice());
						canonical.putAll(restored.canonicalLandmasses());
						tracker.finishIsland();
						continue;
					}
					var island = this.prepareCanonicalIsland(request, preset, context, preparation, plan, entries.size(), staging,
						scheduler, run, work, spawn, skipped,
						discovery.geodesicCosts().getOrDefault(plan.descriptor().id().value(), LandmassPreparation.GeodesicCost.NONE), cache, member);
					if (island != null) {
						entries.add(island.entry());
						reports.add(island.report());
						canonical.put(plan.descriptor().id().value(), new CanonicalLandmassFile.Prepared(plan.descriptor(), plan.rule().nodeBudget(), island.geometryKeys()));
					}
					tracker.finishIsland();
				}
			} finally {
				try {
					if (scheduler != null) scheduler.closeAndAwait();
				} finally {
					context.close();
				}
			}
			run.step(Stage.MANIFEST, 0.0);
			var manifest = WorldFluvialManifest.V3.create(request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint(),
				entries.toArray(WorldFluvialManifest.IslandEntryV3[]::new));
			var serializer = new WorldFluvialManifestSerializer.V3(manifest.key(), request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint());
			staging.write(manifest.key(), manifest, serializer, CompressionCodec.DEFLATE);
			var verified = staging.readRequired(manifest.key(), serializer);
			if (verified.contentHash() != manifest.contentHash() || !Arrays.equals(verified.islands(), manifest.islands())) {
				throw new IOException("Fluvial manifest differs after read-back");
			}
			List<ArtifactKey> keys = new ArrayList<>(entries.size() * 2);
			for (var entry : entries) {
				keys.add(entry.rasterKey());
				keys.add(entry.vectorsKey());
			}
			var identities = canonical.values().stream().flatMap(prepared -> prepared.geometryKeys().stream()).distinct().toList();
			run.step(Stage.MANIFEST, 1.0);
			var dispatch = new FluvialPreparationDispatch(requestedCount, verified.islandCount(), timeBudgetSeconds, stopReason, deferred);
			var result = new FluvialPreparationResult(this.store.directory(), verified, reports, tracker.elapsedMillis(), skipped, canonical, resolutionCosts, dispatch);
			run.control.check();
			this.store.publishVerified(staging, keys, manifest.key(), identities, cache == null ? java.util.Set.of() : cache.reusedFiles());
			if (cache != null && !cancelled.getAsBoolean()) cache.publishReady(result);
			LOGGER.info("prepared {} of {} canonical landmasses", result.islands().size(), result.consideredIslandCount());
			ready(tracker);
			return result;
		} catch (IOException | RuntimeException failure) {
			discardAfterFailure(staging, failure);
			if (failure instanceof CancellationException stopping) throw stopping;
			throw new IOException("Fluvial " + run.stage.name().toLowerCase(java.util.Locale.ROOT) + ": " + failure.getMessage(), failure);
		} catch (Error fatal) {
			discardAfterFailure(staging, fatal);
			throw fatal;
		} finally {
			if (cache != null) cache.close();
		}
	}

	private static void ready(PreparationProgressTracker tracker) {
		try {
			tracker.update(Stage.READY, 1.0);
		} catch (RuntimeException listenerFailure) {
			LOGGER.warn("REALISTIC result was published but the READY listener failed", listenerFailure);
		}
	}

	private PreparedIsland prepareCanonicalIsland(FluvialPreparationRequest request, Preset preset, GeneratorContext context,
		LandmassPreparation preparation, LandmassPreparation.Plan plan, int ordinal, HydrologyArtifactStore staging,
		HydrologyScheduler scheduler, Run run, PreparationWork work, BlockPos selectedSpawn, List<SkippedCandidate> skipped,
		LandmassPreparation.GeodesicCost resolutionCost, PreviewPreparationCache cache, PreviewPreparationCache.Member member) throws IOException {
		var descriptor = plan.descriptor();
		var computationWork = new PreparationWork() {
			@Override public boolean cancelled() { return run.cancelled.getAsBoolean() || work.cancelled(); }
			@Override public int threadPriority() { return work.threadPriority(); }
			@Override public int checkpoint(boolean await) {
				LatticeSampler.checkCancelled(run.cancelled);
				int allowance = work.checkpoint(await);
				LatticeSampler.checkCancelled(run.cancelled);
				return allowance;
			}
		};
		var hook = this.computeForTest;
		var outcome = hook == null ? null : hook.apply(plan, ordinal);
		if (outcome == null) outcome = preparation.compute(plan, computationWork, event -> {
			if (event.stage() != Stage.READY) run.step(event.stage(), event.stageProgress());
		}, cache == null ? null : cache.preparedInputs());
		if (outcome instanceof LandmassPreparation.Cancelled stopped) throw new CancellationException("Canonical preparation cancelled at " + stopped.stage());
		if (outcome instanceof LandmassPreparation.Refused refused) {
			if (ordinal != 0 && (refused.kind() == LandmassPreparation.FailureKind.NO_COASTAL_BASIN
				|| refused.kind() == LandmassPreparation.FailureKind.TOO_LARGE_FOR_BUDGET || refused.kind() == LandmassPreparation.FailureKind.TOO_LARGE)) {
				SkipReason reason = switch (refused.kind()) {
					case NO_COASTAL_BASIN -> SkipReason.NO_COASTAL_BASIN;
					case TOO_LARGE -> SkipReason.TOO_LARGE;
					default -> SkipReason.NEEDS_CUT_LATTICE;
				};
				skipped.add(new SkippedCandidate(descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), descriptor.id().value(), reason,
					reason == SkipReason.TOO_LARGE ? PreparationDomains.overLimitDetail(refused) : refused.kind() + ": " + refused.message()));
				return null;
			}
			throw FluvialPreparationRefusedException.canonical(refused, preset.fluvialErosion().quality, descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ());
		}
		var computed = (LandmassPreparation.Computed) outcome;
		var lattice = computed.lattice();
		run.tracker.grown(lattice);
		if (selectedSpawn != null && !containsSpawnLand(computed, selectedSpawn)) {
			throw FluvialPreparationRefusedException.spawnNotOnIsland(descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ());
		}
		var solved = computed.coreResult();
		var provenance = computed.inputContentHash();
		run.step(Stage.SERIALIZING, 0.0);
		long writeStart = System.nanoTime();
		var files = StoredFormWriter.write(staging, request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint(),
			descriptor.id().value(), computed.unitsPerNormalized(), provenance, solved, scheduler, run.cancelled);
		var geometryKeys = new ArrayList<ArtifactKey>();
		for (var geometry : computed.geometryArtifacts()) {
			run.control.check();
			ArtifactKey key = geometry.key();
			staging.write(key, geometry, new GeodesicOwnershipCodec(key, request.worldSeed(), descriptor.presetFingerprint()), CompressionCodec.DEFLATE);
			geometryKeys.add(key);
		}
		long writeMillis = millisSince(writeStart);
		run.step(Stage.SERIALIZING, 1.0);
		run.step(Stage.VERIFYING, 0.0);
		long verifyStart = System.nanoTime();
		var baseScratch = new Cell();
		// Both readers take the same base once the decoded form has matched the solve's content hash, so the verdict does
		// not depend on the base, and this one may skip the shore profile.
		StoredFormWriter.verify(staging, files, solved, (x, z) -> {
			context.generator.getHeightmap().applyTerrainAboveWater(baseScratch.reset(), (float) x, (float) z);
			return baseScratch.height * computed.unitsPerNormalized();
		}, run.cancelled, descriptor.id().value(), computed.unitsPerNormalized(), provenance);
		for (var key : geometryKeys) {
			run.control.check();
			staging.readRequired(key, new GeodesicOwnershipCodec(key, request.worldSeed(), descriptor.presetFingerprint()));
		}
		long verifyMillis = millisSince(verifyStart);
		long rasterBytes = Files.size(staging.directory().resolve(files.raster().fileName()));
		long vectorsBytes = Files.size(staging.directory().resolve(files.vectors().fileName()));
		run.step(Stage.VERIFYING, 1.0);
		var bounds = computed.bounds();
		var entry = new WorldFluvialManifest.IslandEntryV3(ordinal, descriptor.id().value(), files.raster().fingerprint(), files.vectors().fingerprint(),
			files.storedFormHash(), lattice.originX(), lattice.originZ(), lattice.width(), lattice.height(), lattice.spacing(),
			bounds.minX(), bounds.minZ(), bounds.maxX(), bounds.maxZ(), lattice.enclosed(), computed.riverContinents());
		var timings = computed.timings();
		var report = new IslandReport(descriptor.id().value(), lattice, computed.landNodes(), solved.excludedNodes, computed.ownership().nodes(),
			computed.unitsPerNormalized(), computed.seaLevel(), this.backend.decision(), provenance, files.storedFormHash(), timings.sampleMillis(),
			timings.solveMillis(), writeMillis, verifyMillis, rasterBytes, vectorsBytes, computed.growthSteps(), timings.coverageMillis(), timings.isletDiscoveryMillis(),
			resolutionCost.totalMillis(), timings.geodesicMillis());
		if (cache != null) {
			cache.remember(member, entry, report, new CanonicalLandmassFile.Prepared(descriptor, plan.rule().nodeBudget(), geometryKeys), solved);
		}
		return new PreparedIsland(entry, report, computed.ownership(), geometryKeys);
	}

	private static boolean containsSpawnLand(LandmassPreparation.Computed computed, BlockPos spawn) {
		var lattice = computed.lattice();
		if (!computed.ownership().owns(spawn.getX(), spawn.getZ())) return false;
		int x = (int) Math.floorDiv((long) spawn.getX() - lattice.originX() + lattice.spacing() / 2, lattice.spacing());
		int z = (int) Math.floorDiv((long) spawn.getZ() - lattice.originZ() + lattice.spacing() / 2, lattice.spacing());
		if (x < 0 || z < 0 || x >= lattice.width() || z >= lattice.height()) return false;
		var stored = computed.stored();
		var tile = stored.tiles[z / StoredForm.TILE * stored.header.tilesX + x / StoredForm.TILE];
		if (tile == null) return false;
		int index = (z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + x % StoredForm.TILE + StoredForm.APRON_LO;
		return (tile.flags[index] & StoredForm.OCEAN) == 0;
	}

	private FluvialPreparationResult runLegacyReference(FluvialPreparationRequest request, BooleanSupplier cancelled,
		Consumer<FluvialPreparationProgress> progress, String name, PreparationWork work) throws IOException {
		var tracker = new PreparationProgressTracker(progress, this.workers);
		var run = new Run(tracker, cancelled, work);
		HydrologyArtifactStore staging = null;
		try {
			run.control.check();
			Preset preset = request.preset();
			run.step(Stage.ANCHOR, 0.0);
			if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) {
				throw new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.MODE_OFF, "REALISTIC hydrology is turned off");
			}
			GeneratorContext context = GeneratorContext.makeUncached(preset, request.noises(), request.worldSeed(), 3, 0, 2, null);
			HydrologyScheduler scheduler = null;
			var entries = new ArrayList<WorldFluvialManifest.IslandEntryV3>();
			var reports = new ArrayList<IslandReport>();
			var skipped = new ArrayList<SkippedCandidate>();
			try {
				Heightmap heightmap = context.generator.getHeightmap();
				var sampler = TerrainSurfaceSampler.heightmap(heightmap);
				var settings = preset.fluvialErosion();
				FluvialQuality quality = settings.quality;
				var config = IslandDomainResolver.Config.production(quality.nodeBudget());
				SpawnType spawnType = preset.world().properties.spawnType;
				BlockPos selectedSpawn = spawnType == SpawnType.USER_SELECTED ? spawnType.getSearchCenter(context) : null;
				if (selectedSpawn != null) {
					var sample = new TerrainSurfaceSampler.Sample();
					sampler.sample(selectedSpawn.getX(), selectedSpawn.getZ(), sample);
					if (!sample.land()) throw FluvialPreparationRefusedException.spawnNotOnLand();
				}
				BlockPos center = request.spawnSearchCenter();
				if (center == null) center = selectedSpawn != null ? selectedSpawn : spawnType.getSearchCenter(context);
				BlockPos anchor = PreparationDomains.anchor(center, sampler, config.coarseSpacing(), 64, cancelled);
				if (anchor == null) {
					throw new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.NO_LAND_NEAR_SPAWN,
						"No land near the spawn within 64 coarse rings");
				}
				run.step(Stage.ANCHOR, 1.0);
				run.step(Stage.DOMAIN, 0.0);
				var discovery = PreparationDomains.discoverWithSkips(heightmap, sampler, anchor, request.worldSeed(), IslandDomainFingerprint.from(preset),
					config, quality.nodeBudget(), settings.effectiveMaximumComputedIslands(preset.world().continent.continentType), cancelled);
				var domains = discovery.domains();
				skipped.addAll(discovery.skipped());
				run.step(Stage.DOMAIN, 1.0);
				run.step(Stage.LATTICE, 0.0);
				var lattices = domains.stream().map(domain -> domain.plan(quality.nodeBudget())).toList();
				preflight(domains, lattices, quality, this.availableHeap.getAsLong());
				tracker.planned(lattices);
				run.step(Stage.LATTICE, 1.0);
				staging = this.store.createStaging();
				scheduler = new HydrologyScheduler(new HydrologyScheduler.Config(name, 1, this.workers, 4, work.threadPriority()));
				var previous = new ArrayList<PreparedOwnership>();
				int solverSeed = FluvialInputFingerprint.solverSeed(request.worldSeed(), request.effectiveSettings().effective().evolutionSeed());
				for (int i = 0; i < domains.size(); i++) {
					PreparationLattice lattice = lattices.get(i);
					tracker.island(i, lattice);
					var island = this.prepareIsland(request, preset, context, domains.get(i), lattice, solverSeed, entries.size(), staging,
						scheduler, previous, run, name, i == 0 ? selectedSpawn : null, skipped, domains);
					if (island != null) {
						entries.add(island.entry());
						reports.add(island.report());
						previous.add(island.ownership());
					}
					tracker.finishIsland();
				}
			} finally {
				try {
					if (scheduler != null) scheduler.closeAndAwait();
				} finally {
					context.close();
				}
			}
			run.step(Stage.MANIFEST, 0.0);
			var manifest = WorldFluvialManifest.V3.create(request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint(),
				entries.toArray(WorldFluvialManifest.IslandEntryV3[]::new));
			var serializer = new WorldFluvialManifestSerializer.V3(manifest.key(), request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint());
			staging.write(manifest.key(), manifest, serializer, CompressionCodec.DEFLATE);
			var verified = staging.readRequired(manifest.key(), serializer);
			if (verified.contentHash() != manifest.contentHash() || !Arrays.equals(verified.islands(), manifest.islands())) {
				throw new IOException("Fluvial manifest differs after read-back");
			}
			List<ArtifactKey> keys = new ArrayList<>(entries.size() * 2);
			for (var entry : entries) {
				keys.add(entry.rasterKey());
				keys.add(entry.vectorsKey());
			}
			run.step(Stage.MANIFEST, 1.0);
			var result = new FluvialPreparationResult(this.store.directory(), verified, reports, tracker.elapsedMillis(), skipped);
			// Publication is the final commit point; cancellation after it would invalidate the READY contract.
			this.store.publishVerified(staging, keys, manifest.key());
			LOGGER.info("prepared {} of {} islands", result.islands().size(), result.consideredIslandCount());
			try {
				tracker.update(Stage.READY, 1.0);
			} catch (RuntimeException listenerFailure) {
				LOGGER.warn("REALISTIC result was published but the READY listener failed", listenerFailure);
			}
			return result;
		} catch (IOException | RuntimeException failure) {
			discardAfterFailure(staging, failure);
			if (failure instanceof CancellationException cancelledRun) throw cancelledRun;
			throw new IOException("Fluvial " + run.stage.name().toLowerCase(java.util.Locale.ROOT) + ": " + failure.getMessage(), failure);
		} catch (Error fatal) {
			discardAfterFailure(staging, fatal);
			throw fatal;
		}
	}

	private PreparedIsland prepareIsland(FluvialPreparationRequest request, Preset preset, GeneratorContext context, Domain domain,
		PreparationLattice planned, int solverSeed, int ordinal, HydrologyArtifactStore staging, HydrologyScheduler scheduler,
		List<PreparedOwnership> previous, Run run, String name, BlockPos selectedSpawn, List<SkippedCandidate> skipped,
		List<Domain> domains) throws IOException {
		run.step(Stage.SAMPLING, 0.0);
		long start = System.nanoTime();
		FluvialQuality quality = preset.fluvialErosion().quality;
		var completed = LatticeSampler.sampleGrowing(context, planned, domain.coarseLand(), domain.coarseSpacing(), domain.anchorX(), domain.anchorZ(),
			scheduler, run.cancelled, value -> run.step(Stage.SAMPLING, value), key -> PreparedOwnership.contains(previous, key), quality.nodeBudget(),
			(current, next, reclaimable, newBuffers) -> {
				preflightGrowth(domains, quality, next, this.availableHeap.getAsLong(), reclaimable, newBuffers);
				run.tracker.grown(next);
			}, run.control);
		PreparationLattice lattice = completed.lattice();
		var sampled = completed.sampled();
		if (selectedSpawn != null && !containsSpawnLand(lattice, sampled.nodeKind(), selectedSpawn)) {
			throw FluvialPreparationRefusedException.spawnNotOnIsland(domain.anchorX(), domain.anchorZ());
		}
		if (!previous.isEmpty() && sampled.landNodes() > 0 && !PreparedOwnership.hasOwnedLand(sampled, run.cancelled)) {
			skipped.add(new SkippedCandidate(domain.anchorX(), domain.anchorZ(), domain.id(), SkipReason.NO_OWNED_LAND,
				"Earlier prepared islands already own all of this island's land"));
			return null;
		}
		long sampleMillis = millisSince(start);
		var provenance = SampledInputFingerprint.of(lattice, sampled, run.cancelled);
		var solverThreads = new SolveThreads(name + "-Solve-" + ordinal, run.control.threadPriority());
		var control = run.control;
		long solveStart = System.nanoTime();
		run.step(Stage.EXCLUSION, 0.0);
		HydrologyResult solved;
		try (var prepared = SolveBackends.input(context, lattice, sampled, request.effectiveSettings().effective(), request.forcing(), request.overrides(),
			solverSeed, this.workers, control, solverThreads)) {
			solved = this.backend.solve().apply(prepared.input());
		} finally {
			solverThreads.await();
		}
		control.finishSolve();
		ClearedStageWarnings.log(solved.statistics, domain.id());
		ReleasedOutlets.log(solved.statistics, domain.id());
		long solveMillis = millisSince(solveStart);
		LatticeSampler.checkCancelled(run.cancelled);
		if (solved.empty) {
			if (ordinal != 0) {
				skipped.add(new SkippedCandidate(domain.anchorX(), domain.anchorZ(), domain.id(), SkipReason.NO_COASTAL_BASIN, solved.emptyReason));
				return null;
			}
			throw FluvialPreparationRefusedException.noCoastalBasin(solved.emptyReason);
		}
		if (lattice.enclosed() && solved.excludedNodes != 0) {
			throw FluvialPreparationRefusedException.landExcluded(solved.excludedNodes);
		}
		var ownership = PreparedOwnership.of(lattice, solved.stored, run.cancelled);
		var bounds = ownership.bounds();
		run.step(Stage.SERIALIZING, 0.0);
		long writeStart = System.nanoTime();
		var files = StoredFormWriter.write(staging, request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint(),
			domain.id(), sampled.unitsPerNormalized(), provenance, solved, scheduler, run.cancelled);
		long writeMillis = millisSince(writeStart);
		run.step(Stage.SERIALIZING, 1.0);
		run.step(Stage.VERIFYING, 0.0);
		long verifyStart = System.nanoTime();
		var baseScratch = new Cell();
		// The verdict does not depend on the base (prepareCanonicalIsland).
		StoredFormWriter.verify(staging, files, solved, (x, z) -> {
			context.generator.getHeightmap().applyTerrainAboveWater(baseScratch.reset(), (float) x, (float) z);
			return baseScratch.height * sampled.unitsPerNormalized();
		}, run.cancelled, domain.id(), sampled.unitsPerNormalized(), provenance);
		long verifyMillis = millisSince(verifyStart);
		long rasterBytes = Files.size(staging.directory().resolve(files.raster().fileName()));
		long vectorsBytes = Files.size(staging.directory().resolve(files.vectors().fileName()));
		run.step(Stage.VERIFYING, 1.0);
		var entry = new WorldFluvialManifest.IslandEntryV3(ordinal, domain.id(), files.raster().fingerprint(), files.vectors().fingerprint(),
			files.storedFormHash(), lattice.originX(), lattice.originZ(), lattice.width(), lattice.height(), lattice.spacing(),
			bounds.minX(), bounds.minZ(), bounds.maxX(), bounds.maxZ(), lattice.enclosed(), sampled.riverContinents());
		var report = new IslandReport(domain.id(), lattice, sampled.landNodes(), solved.excludedNodes, ownership.nodes(),
			sampled.unitsPerNormalized(), sampled.seaLevel(), this.backend.decision(), provenance, files.storedFormHash(), sampleMillis,
			solveMillis, writeMillis, verifyMillis, rasterBytes, vectorsBytes, completed.growthSteps());
		return new PreparedIsland(entry, report, ownership);
	}

	private static boolean containsSpawnLand(PreparationLattice lattice, byte[] nodeKinds, BlockPos spawn) {
		int spacing = lattice.spacing();
		long x = Math.floorDiv((long) spawn.getX() - lattice.originX() + spacing / 2, spacing);
		long z = Math.floorDiv((long) spawn.getZ() - lattice.originZ() + spacing / 2, spacing);
		return x >= 0 && x < lattice.width() && z >= 0 && z < lattice.height()
			&& nodeKinds[(int) z * lattice.width() + (int) x] == HydrologyInput.LAND;
	}

	static long requiredHeap(int nodes) {
		return IO_HEADROOM + (long) nodes * BYTES_PER_NODE;
	}

	static void preflight(List<Domain> domains, List<PreparationLattice> lattices, FluvialQuality quality, long available)
		throws FluvialPreparationRefusedException {
		long required = requiredHeap(lattices.stream().mapToInt(PreparationLattice::nodes).max().orElseThrow());
		if (required <= available) return;
		throw heapRefusal(domains, quality, required, available);
	}

	static void preflightGrowth(List<Domain> domains, FluvialQuality quality, PreparationLattice next, long available,
		long reclaimableGroundBytes, long newGroundBytes) throws FluvialPreparationRefusedException {
		// The current ground arrays remain live during the copy but are freed before the solver. Express both
		// peaks against the budget a fresh attempt (including a lower-quality retry) would see.
		long needed = Math.max(requiredHeap(next.nodes()), IO_HEADROOM + reclaimableGroundBytes + newGroundBytes);
		long freshBudget = available + reclaimableGroundBytes;
		if (needed > freshBudget) throw heapRefusal(domains, quality, needed, freshBudget);
	}

	private static FluvialPreparationRefusedException heapRefusal(List<Domain> domains, FluvialQuality quality, long required, long available) {
		FluvialQuality recommendation = null;
		for (FluvialQuality lower : FluvialQuality.values()) {
			if (lower.ordinal() >= quality.ordinal()) break;
			int largest = domains.stream().mapToInt(domain -> domain.plan(lower.nodeBudget()).nodes()).max().orElseThrow();
			if (requiredHeap(largest) <= available) recommendation = lower;
		}
		return FluvialPreparationRefusedException.notEnoughMemory(quality, Math.ceilDiv(required, 1L << 20),
			Math.max(0, available) / (1L << 20), recommendation);
	}

	private static long availableHeap() {
		Runtime vm = Runtime.getRuntime();
		return vm.maxMemory() - (vm.totalMemory() - vm.freeMemory());
	}

	private static long millisSince(long start) {
		return (System.nanoTime() - start) / 1_000_000L;
	}

	private static void discardAfterFailure(HydrologyArtifactStore staging, Throwable cause) {
		if (staging == null) return;
		try {
			staging.discardStaging();
		} catch (IOException | RuntimeException cleanupFailure) {
			cause.addSuppressed(cleanupFailure);
		}
	}

	private static Thread ownedThread(Runnable task, String name) {
		return ownedThread(task, name, PRIORITY);
	}

	private static Thread ownedThread(Runnable task, String name, int priority) {
		var thread = new Thread(task, name);
		thread.setDaemon(true);
		thread.setPriority(priority);
		return thread;
	}

	private static void join(Thread thread) {
		boolean interrupted = false;
		while (thread.isAlive()) {
			try {
				thread.join();
			} catch (InterruptedException requested) {
				interrupted = true;
			}
		}
		if (interrupted) Thread.currentThread().interrupt();
	}

	private record PreparedIsland(WorldFluvialManifest.IslandEntryV3 entry, IslandReport report, PreparedOwnership ownership, List<ArtifactKey> geometryKeys) {
		PreparedIsland { geometryKeys = List.copyOf(geometryKeys); }
		PreparedIsland(WorldFluvialManifest.IslandEntryV3 entry, IslandReport report, PreparedOwnership ownership) {
			this(entry, report, ownership, List.of());
		}
	}

	private static final class Run {
		private final PreparationProgressTracker tracker;
		private final BooleanSupplier cancelled;
		private final SolveControlAdapter.Controlled control;
		private volatile Stage stage = Stage.ANCHOR;
		private int discoveryChecks;

		Run(PreparationProgressTracker tracker, BooleanSupplier cancelled, PreparationWork work) {
			this.tracker = tracker;
			this.cancelled = cancelled;
			this.control = new SolveControlAdapter(cancelled, this::step, tracker.erosionFraction()).controlled(work);
		}

		void step(Stage stage, double fraction) {
			this.stage = stage;
			LatticeSampler.checkCancelled(this.cancelled);
			this.tracker.update(stage, fraction);
			LatticeSampler.checkCancelled(this.cancelled);
		}

		boolean discoveryCancelled() {
			if (this.cancelled.getAsBoolean()) return true;
			if ((this.discoveryChecks++ & 1023) == 0) this.control.check();
			return this.cancelled.getAsBoolean();
		}
	}

	private static final class SolveThreads implements ThreadFactory {
		private final List<Thread> threads = new ArrayList<>();
		private final String name;
		private final int priority;

		SolveThreads(String name, int priority) {
			this.name = name;
			this.priority = priority;
		}

		@Override
		public synchronized Thread newThread(Runnable task) {
			Thread thread = ownedThread(task, this.name + "-" + (this.threads.size() + 1), this.priority);
			this.threads.add(thread);
			return thread;
		}

		void await() {
			// The frozen solver shuts down its pool; also wait for every actual worker it requested.
			List<Thread> started;
			synchronized (this) {
				started = List.copyOf(this.threads);
			}
			for (Thread thread : started) join(thread);
		}
	}
}
