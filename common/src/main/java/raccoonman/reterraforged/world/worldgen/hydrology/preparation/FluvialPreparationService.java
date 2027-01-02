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
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.ObjLongConsumer;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.PreviewPreparationCache;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.PreviewFlowArea;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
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
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkipReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkippedCandidate;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationDomains.Domain;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.DomainCost;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.LiveWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** Prepares one verified, preview-only island set without accessing a running world. */
public final class FluvialPreparationService {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	private static final AtomicInteger RUN_IDS = new AtomicInteger();
	private static final LongSupplier JVM_HEAP = FluvialPreparationService::availableHeap;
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
	private HeapReservations forecastHeap = HeapReservations.shared();
	private final AtomicReference<EstimateTicket> nextStart = new AtomicReference<>();

	private FullModeMemoryForecast forecastModel = FullModeMemoryForecast.MODEL;

	void forecastForTest(HeapReservations account, FullModeMemoryForecast model) {
		this.nextStart.set(null);
		this.forecastHeap = account;
		this.forecastModel = model;
	}
	private volatile java.util.function.@org.jetbrains.annotations.Nullable BiFunction<LandmassPreparation.Plan, Integer, LandmassPreparation.Computation> computeForTest;

	/**
	 * Test hook: a computation outcome for a plan and island ordinal instead of computing it (null: compute). A limit that refuses
	 * only at computation time cannot be built from fixture terrain: the plan's region was resolved within the same limits first.
	 */
	void computeForTest(java.util.function.@org.jetbrains.annotations.Nullable BiFunction<LandmassPreparation.Plan, Integer, LandmassPreparation.Computation> outcome) {
		this.computeForTest = outcome;
	}

	private @Nullable ObjLongConsumer<String> publicationProbe;

	void publicationForTest(ObjLongConsumer<String> probe) {
		this.publicationProbe = probe;
	}

	private volatile @Nullable Consumer<DomainCost> domainMetrics = Boolean.getBoolean("rtf.fluvial.memoryMetrics")
		? cost -> System.err.println("RTF_DOMAIN " + cost) : null;

	/** Capture once per discovery so both events reach the same consumer. */
	void domainMetrics(@Nullable Consumer<DomainCost> metrics) {
		this.domainMetrics = metrics;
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
		this(store, workers, JVM_HEAP);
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
			return this.run(request, () -> Thread.currentThread().isInterrupted() || work.cancelled(), progress, nextRunId(), work);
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
		long runId = nextRunId();
		var task = new FutureTask<>(() -> this.run(request, () -> interrupted.get() || work.cancelled(), progress, runId, work));
		Thread coordinator = ownedThread(task, runName(runId) + "-Run", priority);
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

	public @Nullable PreviewFlowArea readPreviewFlow(ArtifactKey raster) {
		return PreviewFlowArea.read(this.store, raster);
	}

	public WorldFluvialBinding exportBundle(Path datapackOutputRoot, FluvialPreparationResult ready) throws IOException {
		if (!this.store.directory().equals(ready.storeDirectory())) throw new IOException("Fluvial result belongs to another preview store");
		if (!ready.canonicalLandmasses().isEmpty()) {
			return WorldFluvialBundleExporter.exportCanonical(datapackOutputRoot, this.store, ready.manifest(), ready.canonicalLandmasses(), ready.dispatch());
		}
		if (this.legacyReference) return WorldFluvialBundleExporter.export(datapackOutputRoot, this.store, ready.manifest());
		throw new UnsupportedArtifactVersionException("Fluvial preparation", "identity", 2, CanonicalLandmassResolver.ALGORITHM_VERSION);
	}

	private static long nextRunId() {
		return Integer.toUnsignedLong(RUN_IDS.incrementAndGet());
	}

	private static String runName(long runId) {
		return "RTF-Fluvial-Preparation-" + runId;
	}

	private FluvialPreparationResult run(FluvialPreparationRequest request, BooleanSupplier cancelled,
		Consumer<FluvialPreparationProgress> progress, long runId, PreparationWork work) throws IOException {
		if (this.legacyReference) {
			var legacy = FluvialPreparationRequest.legacyReference(request.preset(), request.noises(), request.worldSeed(), request.spawnSearchCenter(),
				request.forcing(), request.overrides());
			return this.runLegacyReference(legacy, cancelled, progress, runName(runId), work);
		}
		return this.runCanonical(request, cancelled, progress, runId, work);
	}

	/**
	 * Cold wall-time scenarios for a full-mode editor request before Start. Call on a cancellable background thread.
	 * Uses Start's resolved ownership and lattice limits, including border samples where growth can change admission.
	 * No solve, native census, artifact lookup, staging or publication occurs. An empty result means this producer
	 * or mode has no full-mode model.
	 * Spawn-first includes just the first island. For a fixed set, the central scenario determines which
	 * islands start before the deadline. The island in progress can finish after the deadline.
	 */
	public Optional<FullModePreparationEstimate.Preflight> estimateFullMode(FluvialPreparationRequest request,
		BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		return estimateFullMode(request, cancelled, null);
	}

	/**
	 * The editor can also check a held result against the actual primary chosen by Start. Only a
	 * successful plan supplies evidence. Quick Hydrology needs just that island and has no forecast.
	 */
	public Optional<FullModePreparationEstimate.Preflight> estimateFullMode(FluvialPreparationRequest request,
		BooleanSupplier cancelled, @Nullable Consumer<String> primary) throws FluvialPreparationRefusedException {
		return estimate(request, cancelled, primary, false, () -> 0).map(EditorEstimate::time);
	}

	public record EditorEstimate(@Nullable FullModePreparationEstimate.Preflight time,
			@Nullable FluvialPreparationRefusedException advice, @Nullable EditorMemory memory) {
		public EditorEstimate(FullModePreparationEstimate.Preflight time, @Nullable FluvialPreparationRefusedException advice) {
			this(time, advice, null);
		}
	}

	/** A low-memory hint does not invalidate an otherwise complete time estimate. */
	public Optional<EditorEstimate> estimateEditor(FluvialPreparationRequest request,
		BooleanSupplier cancelled, @Nullable Consumer<String> primary) throws FluvialPreparationRefusedException {
		return estimateEditorAdmission(request, cancelled, primary).filter(result -> result.time() != null);
	}

	/** Both modes use this entry point on the editor worker. QUICK has a memory estimate but no time model.
	 * The next matching Start on this service consumes the estimate once, even for a new frozen request object. */
	public Optional<EditorEstimate> estimateEditorAdmission(FluvialPreparationRequest request,
		BooleanSupplier cancelled, @Nullable Consumer<String> primary) throws FluvialPreparationRefusedException {
		return estimateEditorAdmission(request, cancelled, primary, () -> 0);
	}

	/** Read the share of processors used by other programs once, after island discovery. */
	public Optional<EditorEstimate> estimateEditorAdmission(FluvialPreparationRequest request,
		BooleanSupplier cancelled, @Nullable Consumer<String> primary, DoubleSupplier otherPrograms) throws FluvialPreparationRefusedException {
		this.nextStart.set(null);
		return estimate(request, cancelled, primary, true, otherPrograms);
	}

	private Optional<EditorEstimate> estimate(FluvialPreparationRequest request,
		BooleanSupplier cancelled, @Nullable Consumer<String> primary, boolean includeMemoryOptions,
		DoubleSupplier otherPrograms) throws FluvialPreparationRefusedException {
		Objects.requireNonNull(request);
		Objects.requireNonNull(cancelled);
		Preset preset = request.preset();
		var settings = preset.fluvialErosion();
		if (this.legacyReference || preset.rivers().hydrologyMode != HydrologyMode.REALISTIC || !includeMemoryOptions && settings.fastMode && primary == null) {
			return Optional.empty();
		}
		BooleanSupplier stopping = () -> Thread.currentThread().isInterrupted() || cancelled.getAsBoolean();
		LatticeSampler.checkCancelled(stopping);
		int count = request.spawnFirst() || !includeMemoryOptions && settings.fastMode ? 1 : settings.effectiveMaximumComputedIslands(preset.world().continent.continentType);
		var profile = settings.fastMode ? ComputationProfile.FAST : ComputationProfile.STANDARD;
		var context = this.contexts.create(preset, request.noises(), request.worldSeed());
		try {
			var fingerprint = IslandDomainFingerprint.from(preset);
			var key = domainKey(request, preset, fingerprint, context.generator.getHeightmap().levels().worldHeight, nextRunId(), count, true);
			var samplerRequest = new CanonicalSamplerScope.Request(key, this.workers,
				PreparationWork.fixed(this.workers, PRIORITY, stopping), "discovery", this.domainMetrics);
			var start = this.planCanonical(request, preset, context, profile, fingerprint, stopping, samplerRequest, () -> {});
			LatticeSampler.checkCancelled(stopping);
			if (primary != null) primary.accept(start.discovery().plans().getFirst().descriptor().id().value());
			var plans = start.discovery().plans();
			FullModePreparationEstimate.EditorForecast forecast = null;
			if (plans.stream().anyMatch(plan -> !plan.profile().isFast())) {
				int budget = count == 1 ? 0 : request.options().timeBudgetSeconds();
				forecast = FullModePreparationEstimate.forecast(schedule(request, plans, settings.quality),
					settings.quality, budget, otherPrograms.getAsDouble(), Runtime.getRuntime().availableProcessors());
				plans = plans.subList(0, forecast.time().islands().size());
			} else if (!includeMemoryOptions) {
				return Optional.empty();
			}
			EditorMemory memory = null;
			if (request.origin() == Origin.EDITOR) {
				memory = admission(context, start.preparation(), plans, null, null, stopping, includeMemoryOptions);
				LatticeSampler.checkCancelled(stopping);
				if (includeMemoryOptions) {
					var timing = forecast != null && forecast.underLoad()
						? new StartTiming(AdmissionKey.of(request, start.discovery().plans()), forecast.schedules()) : null;
					this.nextStart.set(new EstimateTicket(AdmissionKey.of(request, plans), memory, timing));
				}
			}
			var advice = memory == null || memory.selected().fits() ? null : FluvialPreparationRefusedException.editorRefusal(memory);
			return Optional.of(new EditorEstimate(forecast == null ? null : forecast.time(), advice, memory));
		} finally {
			context.close();
		}
	}

	// Do not retain terrain, ownership arrays, a context or a preview store between Estimate and Start.
	private record AdmissionKey(long seed, ArtifactFingerprint input, ArtifactFingerprint settings, boolean rills,
			boolean spawnFirst, int timeBudget, LandmassPreparation.QualityRule quality, ComputationProfile profile,
			List<String> domains) {
		static AdmissionKey of(FluvialPreparationRequest request, List<LandmassPreparation.Plan> plans) {
			var first = plans.getFirst();
			return new AdmissionKey(request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint(), request.authorRills(),
				request.spawnFirst(), request.options().timeBudgetSeconds(), first.rule(), first.profile(),
				plans.stream().map(plan -> plan.descriptor().id().value()).toList());
		}
	}

	// Memory applies only to the predicted cold prefix. The clock follows the full ordered
	// discovery even when Start restores a member and the cold set changes.
	private record StartTiming(AdmissionKey discovery, List<FullModePreparationEstimate.Schedule> schedules) {}
	private record EstimateTicket(AdmissionKey key, EditorMemory memory, @Nullable StartTiming timing) {}

	record StartWindow(LandmassPreparation.Plan primary, BooleanSupplier expired) {}

	private record Projection(EditorMemory.Heap heap, long peak, boolean primaryOnly) {}

	// Serial islands share one peak. A cache hit or expired dispatch never charges a skipped island.
	private static Projection project(List<FullModeMemoryForecast.Input> inputs, HeapReservations reservations,
			FullModeMemoryForecast model, @Nullable StartWindow start, LongSupplier availableHeap,
			@Nullable EditorMemory previous, BooleanSupplier cancelled) {
		long peak = 0L, primaryPeak = 0L;
		var largest = inputs.getFirst().plan();
		boolean quick = largest.profile().isFast();
		for (var input : inputs) {
			long bytes = required(input, model);
			if (bytes > peak) largest = input.plan();
			if (start != null && input.plan() == start.primary()) primaryPeak = bytes;
			peak = Math.max(peak, bytes);
		}
		EditorMemory.Heap heap;
		if (previous != null && previous.selected().requiredBytes() == peak) {
			heap = previous.heap();
		} else if (availableHeap == JVM_HEAP) {
			heap = reservations.measureEditorHeap(peak, quick, cancelled);
		} else {
			heap = reservations.measureEditorHeap(peak, quick, cancelled, Math.max(0, availableHeap.getAsLong()));
		}
		boolean primaryOnly = start != null && peak > heap.availableBytes(quick) && start.expired().getAsBoolean();
		if (primaryOnly) peak = primaryPeak;
		if (start != null && peak > heap.availableBytes(quick)) {
			heap.forecast(peak, quick).warn("LATTICE", quick, RefusalLog.forecast(primaryOnly ? start.primary() : largest, reservations.reserved()));
		}
		return new Projection(heap, peak, primaryOnly);
	}

	// QUICK admits the actual first lattice. A possible later expansion must not veto an island at Start.
	private static long required(FullModeMemoryForecast.Input input, FullModeMemoryForecast model) {
		return input.plan().profile().isFast() ? FullModeWorkspace.quick(input, input.lattice()) : model.estimate(input).bytes();
	}

	static @Nullable FluvialPreparationRefusedException editorMemory(List<FullModeMemoryForecast.Input> inputs,
		HeapReservations reservations, FullModeMemoryForecast model, @Nullable StartWindow start) {
		var projection = project(inputs, reservations, model, start, JVM_HEAP, null, () -> false);
		var reading = projection.heap.forecast(projection.peak, inputs.getFirst().plan().profile().isFast());
		if (reading.peak() == 0 || reading.peak() <= reading.available()) return null;
		var origin = inputs.getFirst().plan().profile().isFast() ? Origin.OTHER : Origin.EDITOR;
		return FluvialPreparationRefusedException.memoryForecast(reading.minimumHeap(origin), reading.maxHeap(), false);
	}

	private EditorMemory admission(GeneratorContext context, LandmassPreparation preparation,
			List<LandmassPreparation.Plan> plans, @Nullable StartWindow start, @Nullable EditorMemory previous,
			BooleanSupplier cancelled, boolean alternatives) {
		var placement = FullModeMemoryForecast.Placement.from(context);
		var inputs = plans.stream().map(plan -> preparation.memoryInput(plan, this.workers, placement, this.forecastHeap.regions())).toList();
		var projection = project(inputs, this.forecastHeap, this.forecastModel, start, this.availableHeap, previous, cancelled);
		if (previous != null && previous.heap() == projection.heap && (!projection.primaryOnly || plans.size() == 1)) {
			return previous;
		}
		var first = plans.getFirst();
		var quality = ((LandmassPreparation.Named) first.rule()).quality();
		var selected = projection.heap.option(quality, first.profile().isFast(), projection.peak);
		if (!alternatives || start != null && selected.fits()) return new EditorMemory(projection.heap, selected, List.of());
		if (projection.primaryOnly) plans = List.of(first);
		return alternatives(context, preparation, plans, placement, projection.heap, selected, cancelled);
	}

	private EditorMemory alternatives(GeneratorContext context, LandmassPreparation preparation,
			List<LandmassPreparation.Plan> plans, FullModeMemoryForecast.Placement placement, EditorMemory.Heap heap,
			EditorMemory.Option selected, BooleanSupplier cancelled) {
		var quality = selected.quality();
		var first = plans.getFirst();

		var descriptor = first.descriptor();
		var scope = preparation.geometryScope(new IslandDomainResolver.Request(descriptor.seed(), descriptor.presetFingerprint(),
			descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()),
			cancelled, ignored -> {}));
		var options = new ArrayList<EditorMemory.Option>();
		for (int index = quality.ordinal(); index >= 0; index--) {
			var candidate = FluvialQuality.values()[index];
			for (var profile : List.of(ComputationProfile.STANDARD, ComputationProfile.FAST)) {
				// The selected QUICK row already covers same-quality QUICK.
				if (candidate == quality && (!profile.isFast() || selected.quick())) continue;
				long peak = 0L;
				for (var plan : plans) {
					LatticeSampler.checkCancelled(cancelled);
					var result = scope.plan(plan.descriptor(), new LandmassPreparation.Named(candidate), profile, false);
					if (!(result instanceof LandmassPreparation.Plan alternative)) {
						peak = -1;
						break;
					}
					var input = preparation.memoryInput(alternative, this.workers, placement, this.forecastHeap.regions());
					peak = Math.max(peak, required(input, this.forecastModel));
				}
				options.add(heap.option(candidate, profile.isFast(), peak));
			}
		}
		return new EditorMemory(heap, selected, options);
	}

	private List<FullModePreparationEstimate.Schedule> schedule(FluvialPreparationRequest request,
		List<LandmassPreparation.Plan> plans, FluvialQuality quality) {
		var effective = request.effectiveSettings().effective();
		int workers = Math.min(this.workers, HydrologyWorkers.capacity());
		return plans.stream().map(plan -> FullModePreparationEstimate.schedule(
			plan, effective.round6().landscapeAge(), effective.runoffProfile(),
			workers, quality)).toList();
	}

	/** Compatibility fixture for FullModePreflightSamplerTest. Only CanonicalSamplerScope owns live pools. */
	@Nullable LandSamplers preflightSamplers(int islands) {
		return islands == 1 && this.workers > 1 ? new LandSamplers(this.workers - 1, PRIORITY, "RTF-Fluvial-Preflight") : null;
	}

	/** One discovery attempt per invocation. Discovery has no stored transport or resolved island owner yet. */
	private static WorkKey domainKey(FluvialPreparationRequest request, Preset preset, IslandDomainFingerprint fingerprint,
			int unitsPerNormalized, long runId, int count, boolean preflight) {
		var terrain = new ChangeSet.Terrain(request.worldSeed(), "minecraft:overworld", fingerprint.value(),
			ArtifactFingerprint.hashUtf8(request.strata().receipt()).value(), preset.world().properties.shoreProfile.name(),
			"heightmap-v" + IslandDomainFingerprint.VERSION, Double.doubleToRawLongBits(unitsPerNormalized));
		var identity = new ChangeSet.Identity(ChangeSet.Arm.A0, terrain, request.inputFingerprint().value(),
			request.settingsFingerprint().value(), runId, CanonicalLandmassResolver.ALGORITHM_VERSION,
			GeodesicOwnershipCodec.SEMANTIC_VERSION, 0);
		return new WorkKey(preflight ? "RTF-Fluvial-Preflight-" + runId : runName(runId), runId, identity, "spawn", count, preflight);
	}

	private record CanonicalStart(@Nullable BlockPos selectedSpawn, LandmassPreparation preparation,
		PreparationDomains.CanonicalDiscovery discovery) {}

	private CanonicalStart planCanonical(FluvialPreparationRequest request, Preset preset, GeneratorContext context,
		ComputationProfile profile, IslandDomainFingerprint fingerprint, BooleanSupplier cancelled,
		CanonicalSamplerScope.Request samplerRequest, Runnable anchorLocated)
		throws FluvialPreparationRefusedException {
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
			() -> this.contexts.create(preset, request.noises(), request.worldSeed()), request.forcing(), request.overrides(),
			request.authorRills(), profile.isFast() ? Origin.OTHER : request.origin(), request.strata(),
			AdmissionCollector.shared().outsidePlay());
		request.requireCurrentInputs();
		// Publish under the identity of the forcing and settings the preparation solves with.
		var effective = request.effectiveSettings();
		if (preparation.forcing() != request.forcing() || !preparation.settingsFingerprint().equals(request.settingsFingerprint())
			|| !effective.sameEffectiveTuple(preparation.effectiveSettings(effective.effective().nodeBudget()))) {
			throw new IllegalStateException("The landmass preparation's forcing or settings identity differs from the request's");
		}
		anchorLocated.run();
		// One private topology. The handoff uses at most 32 MiB of the 64 MiB geometry headroom.
		if (profile.isFast() && !samplerRequest.key().preflight() && samplerRequest.key().islandCount() == 1 && this.workers > 1) {
			preparation.topology().landBits().keepHeights();
		}
		var discovery = PreparationDomains.discoverCanonical(sampler, center, selectedSpawn, request.worldSeed(),
			fingerprint, preparation, effective.effective().namedQuality().orElseThrow(), profile, cancelled, samplerRequest);
		return new CanonicalStart(selectedSpawn, preparation, discovery);
	}

	private FluvialPreparationResult runCanonical(FluvialPreparationRequest request, BooleanSupplier cancelled,
		Consumer<FluvialPreparationProgress> progress, long runId, PreparationWork work) throws IOException {
		var ticket = this.nextStart.getAndSet(null);
		var tracker = new PreparationProgressTracker(progress, this.workers, this.nanoTime);
		var run = new Run(tracker, cancelled, work);
		HydrologyArtifactStore staging = null;
		FluvialPreparationResult published = null;
		try (var cleanup = new ReadyLeases.Cleanup(); var leases = new ReadyLeases(this.publicationProbe)) {
			run.control.check();
			Preset preset = request.preset();
			run.step(Stage.ANCHOR, 0.0);
			if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) {
				throw new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.MODE_OFF, "REALISTIC hydrology is turned off");
			}
			var settings = preset.fluvialErosion();
			var profile = settings.fastMode ? ComputationProfile.FAST : ComputationProfile.STANDARD;
			int requestedCount = settings.effectiveMaximumComputedIslands(preset.world().continent.continentType);
			boolean spawnFirst = request.spawnFirst();
			int timeBudgetSeconds = spawnFirst || requestedCount == 1 ? 0 : request.options().timeBudgetSeconds();
			request.requireCurrentInputs();
			var cache = PreviewPreparationCache.open(this.store, preset, request.noises(), request.worldSeed(), request.inputFingerprint(),
				request.settingsFingerprint(), request.spawnSearchCenter(), spawnFirst, timeBudgetSeconds, profile, request.authorRills());
			if (cache != null) cleanup.add(cache::close);
			if (cache != null && timeBudgetSeconds == 0) {
				var restored = cache.restoreRequest(run.control::check);
				if (restored != null) {
					tracker.planned(restored.islands().stream().map(IslandReport::lattice).toList());
					tracker.island(restored.islands().size() - 1, restored.islands().getLast().lattice());
					var result = new FluvialPreparationResult(restored.storeDirectory(), restored.manifest(), restored.islands(), tracker.elapsedMillis(),
						restored.skippedCandidates(), restored.canonicalLandmasses(), restored.resolutionGeodesicCosts(), restored.dispatch());
					ready(tracker);
					published = result;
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
			boolean neighborDiscoveryComplete;
			try (var resources = new ReadyLeases.Cleanup()) {
				var context = this.contexts.create(preset, request.noises(), request.worldSeed());
				resources.add(context::close);
				var fingerprint = IslandDomainFingerprint.from(preset);
				var key = domainKey(request, preset, fingerprint, context.generator.getHeightmap().levels().worldHeight, runId, requestedCount, false);
				var samplerRequest = new CanonicalSamplerScope.Request(key, this.workers, run.control, "discovery", this.domainMetrics);
				var start = this.planCanonical(request, preset, context, profile, fingerprint, cancelled, samplerRequest, () -> {
						run.step(Stage.ANCHOR, 1.0);
						run.step(Stage.DOMAIN, 0.0);
					});
				var selectedSpawn = start.selectedSpawn();
				var preparation = start.preparation();
				var discovery = start.discovery();
				var plans = discovery.plans();
				neighborDiscoveryComplete = discovery.neighborDiscoveryComplete();
				resolutionCosts = discovery.geodesicCosts();
				skipped.addAll(discovery.skipped());
				run.step(Stage.DOMAIN, 1.0);
				run.step(Stage.LATTICE, 0.0);
				var planned = spawnFirst ? List.of(plans.getFirst()) : plans;
				boolean binding = request.origin() == Origin.EDITOR;
				tracker.planned(planned.stream().map(LandmassPreparation.Plan::coverageLattice).toList());
				if (planned.stream().anyMatch(plan -> !plan.profile().isFast())) {
					var timing = binding && ticket != null ? ticket.timing : null;
					var schedules = timing != null && timing.discovery.equals(AdmissionKey.of(request, planned))
						? timing.schedules : schedule(request, planned, settings.quality);
					tracker.fullMode(schedules, timeBudgetSeconds);
				}
				run.step(Stage.LATTICE, 1.0);
				boolean fixed = settings.worldPolicy == FluvialWorldPolicy.PRECOMPUTED_SET_ONLY && !profile.isFast();
				var verifiedMembers = new LinkedHashMap<LandmassPreparation.Plan, FluvialPreparationResult>();
				if (binding) {
					var cold = new ArrayList<LandmassPreparation.Plan>();
					for (int i = 0; i < planned.size(); i++) {
						if (i > 0 && budgetExpired(timeBudgetSeconds, tracker.elapsedMillis())) break;
						var plan = planned.get(i);
						var restored = cache == null ? null : cache.restoreMember(cache.member(plan, i == 0 ? selectedSpawn : null),
							i > 0 && fixed, run.control::check);
						if (restored != null) verifiedMembers.put(plan, restored);
						else if (i == 0 || !budgetExpired(timeBudgetSeconds, tracker.elapsedMillis())) cold.add(plan);
					}
					if (!cold.isEmpty()) {
						var previous = ticket != null && ticket.key.equals(AdmissionKey.of(request, cold)) ? ticket.memory : null;
						var window = new StartWindow(plans.getFirst(), () -> budgetExpired(timeBudgetSeconds, tracker.elapsedMillis()));
						var report = admission(context, preparation, cold, window, previous, run.cancelled, true);
						if (!report.selected().fits()) throw FluvialPreparationRefusedException.editorRefusal(report);
						run.editorHeap = report.heap();
					}
				}
				staging = this.store.createStaging();
				var scheduler = new HydrologyScheduler(new HydrologyScheduler.Config(runName(runId), 1, this.workers, 4, work.threadPriority()));
				resources.first(scheduler::closeAndAwait);
				for (int i = 0; i < plans.size(); i++) {
					if (i > 0 && (spawnFirst || budgetExpired(timeBudgetSeconds, tracker.elapsedMillis()))) {
						stopReason = spawnFirst ? StopReason.DEFERRED_TO_EXPLORATION : StopReason.TIME_BUDGET_EXHAUSTED;
						deferred = deferredFrom(plans, i, settings.quality);
						break;
					}
					var plan = plans.get(i);
					BlockPos spawn = i == 0 ? selectedSpawn : null;
					var member = cache == null ? null : cache.member(plan, spawn);
					boolean allowFallback = i > 0 && fixed && !plan.profile().isFast();
					if (binding && member != null) run.control.check();
					var restored = binding ? verifiedMembers.get(plan)
						: member == null ? null : cache.restoreMember(member, allowFallback, run.control::check);
					if (restored == null && member != null && i > 0 && budgetExpired(timeBudgetSeconds, tracker.elapsedMillis())) {
						stopReason = StopReason.TIME_BUDGET_EXHAUSTED;
						deferred = deferredFrom(plans, i, settings.quality);
						break;
					}
					tracker.island(i, plan.coverageLattice());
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
						scheduler, run, work, spawn, skipped, allowFallback, leases,
						discovery.geodesicCosts().getOrDefault(plan.descriptor().id().value(), LandmassPreparation.GeodesicCost.NONE), cache, member);
					if (island != null) {
						entries.add(island.entry());
						reports.add(island.report());
						canonical.put(plan.descriptor().id().value(), island.canonical());
						leases.publishedMember();
					}
					tracker.finishIsland();
				}
			}
			run.step(Stage.MANIFEST, 0.0);
			leases.publish(entries.size(), canonical.values());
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
				if (entry.rills() != null) keys.add(entry.rills());
			}
			var identities = canonical.values().stream().flatMap(prepared -> prepared.geometryKeys().stream()).distinct().toList();
			run.step(Stage.MANIFEST, 1.0);
			var dispatch = new FluvialPreparationDispatch(requestedCount, verified.islandCount(), timeBudgetSeconds, stopReason, deferred, neighborDiscoveryComplete);
			var result = new FluvialPreparationResult(this.store.directory(), verified, reports, tracker.elapsedMillis(), skipped, canonical, resolutionCosts, dispatch);
			run.control.check();
			// A verified neighbor may have missed the time cutoff. Publish only dispatched files.
			var reused = new java.util.HashSet<>(keys);
			reused.addAll(identities);
			reused.retainAll(cache == null ? java.util.Set.of() : cache.reusedFiles());
			// The preview folder is shared by all builds. One that stored the same land in another form left a file as good as ours.
			this.store.publishVerified(staging, keys, manifest.key(), identities, reused, key -> {
				var codec = new GeodesicOwnershipCodec(key, request.worldSeed(), IslandDomainFingerprint.from(preset));
				leases.publishedGeometry(codec.requiredReadHeapBytes(this.store), () -> this.store.readRequired(key, codec));
			});
			if (cache != null && !cancelled.getAsBoolean()) cache.publishReady(result);
			LOGGER.info("prepared {} of {} canonical landmasses", result.islands().size(), result.consideredIslandCount());
			ready(tracker);
			published = result;
			return result;
		} catch (IOException | RuntimeException failure) {
			if (published != null) {
				LOGGER.warn("REALISTIC result is READY but resource cleanup failed", failure);
				return published;
			}
			discardAfterFailure(staging, failure);
			if (failure instanceof CancellationException stopping) throw stopping;
			if (failure instanceof LandmassPreparation.HeapRefusal refused) {
				// The memory projection has no island border, including for the final set.
				var typed = FluvialPreparationRefusedException.canonical(refused.report(run.stage),
					request.effectiveSettings().effective().namedQuality().orElseThrow(), 0, 0);
				typed.initCause(refused);
				throw typed;
			}
			throw new IOException("Fluvial " + run.stage.name().toLowerCase(java.util.Locale.ROOT) + ": " + failure.getMessage(), failure);
		} catch (Error fatal) {
			if (published == null) discardAfterFailure(staging, fatal);
			throw fatal;
		}
	}

	private static void ready(PreparationProgressTracker tracker) {
		try {
			tracker.update(Stage.READY, 1.0);
		} catch (RuntimeException listenerFailure) {
			LOGGER.warn("REALISTIC result was published but the READY listener failed", listenerFailure);
		}
	}

	static boolean budgetExpired(int seconds, long elapsedMillis) {
		return seconds > 0 && elapsedMillis >= seconds * 1000L;
	}

	private static List<DeferredIsland> deferredFrom(List<LandmassPreparation.Plan> plans, int first,
		raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality quality) {
		return plans.subList(first, plans.size()).stream().map(plan -> {
			var domain = plan.descriptor();
			return new DeferredIsland(domain.id().value(), domain.canonicalAnchorX(), domain.canonicalAnchorZ(), quality);
		}).toList();
	}

	private LandmassPreparation.Computation solveCanonical(LandmassPreparation preparation, LandmassPreparation.Plan plan,
		int ordinal, PreparationWork work, Run run, @Nullable PreviewPreparationCache cache, ReadyLeases leases) {
		leases.beginComputation();
		var hook = this.computeForTest;
		var outcome = hook == null ? null : hook.apply(plan, ordinal);
		if (outcome != null) return outcome;
		return preparation.computeForPublication(plan, work, run::relay, cache == null ? null : cache.preparedInputs(), leases::take);
	}

	private PreparedIsland prepareCanonicalIsland(FluvialPreparationRequest request, Preset preset, GeneratorContext context,
		LandmassPreparation preparation, LandmassPreparation.Plan plan, int ordinal, HydrologyArtifactStore staging,
		HydrologyScheduler scheduler, Run run, PreparationWork work, BlockPos selectedSpawn, List<SkippedCandidate> skipped, boolean allowFallback,
		ReadyLeases leases, LandmassPreparation.GeodesicCost resolutionCost, PreviewPreparationCache cache, PreviewPreparationCache.Member member) throws IOException {
		var descriptor = plan.descriptor();
		float[][] previewFlow = cache == null ? null : new float[1][];
		var computationWork = new PreparationWork() {
			@Override public boolean reportNativeProgress() { return true; }
			@Override public @Nullable Consumer<float[]> previewFlow() {
				return previewFlow == null ? null : area -> previewFlow[0] = area;
			}
			@Override public boolean cancelled() { return run.cancelled.getAsBoolean() || work.cancelled(); }
			@Override public int threadPriority() { return work.threadPriority(); }
			@Override public int checkpoint(boolean await) {
				LatticeSampler.checkCancelled(run.cancelled);
				int allowance = work.checkpoint(await);
				LatticeSampler.checkCancelled(run.cancelled);
				return allowance;
			}
		};
		var outcome = this.solveCanonical(preparation, plan, ordinal, computationWork, run, cache, leases);
		if (allowFallback && outcome instanceof LandmassPreparation.Refused refusal && refusal.reproducible()) {
			run.control.check();
			var retry = preparation.plan(descriptor, plan.rule(), ComputationProfile.FAST);
			if (retry instanceof LandmassPreparation.Plan fast) {
				plan = fast;
				// Keep the original member key so the next STANDARD request can find the FAST replacement.
				if (previewFlow != null) previewFlow[0] = null;
				outcome = this.solveCanonical(preparation, fast, ordinal, computationWork, run, null, leases);
			} else {
				outcome = (LandmassPreparation.Refused) retry;
			}
		}
		if (outcome instanceof LandmassPreparation.Cancelled stopped) throw new CancellationException("Canonical preparation cancelled at " + stopped.stage());
		if (outcome instanceof LandmassPreparation.Refused refused) {
			if (ordinal != 0 && PreparationDomains.canSkipAfterSolve(refused)) {
				skipped.add(PreparationDomains.skippedNeighbor(descriptor, refused));
				return null;
			}
			// A live allocation can still lose memory after a positive estimate. Keep the
			// actual denial and compare alternatives against its net reading, never a new GC.
			if (run.editorHeap != null && run.stage == Stage.LATTICE && refused.memory() != null) {
				boolean quick = plan.profile().isFast();
				var heap = run.editorHeap.atRefusal(refused.memory(), quick);
				var selected = heap.option(preset.fluvialErosion().quality, quick, refused.memory().requiredBytes());
				var report = alternatives(context, preparation, List.of(plan),
					FullModeMemoryForecast.Placement.from(context), heap, selected, run.cancelled);
				throw FluvialPreparationRefusedException.editorRefusal(report, refused);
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
		StoredFormFiles.Written files;
		ArtifactKey rills;
		var geometryKeys = new ArrayList<ArtifactKey>();
		var geometries = computed.geometryArtifacts();
		var workers = run.workers(scheduler);
		try (var writes = new GeometryWrites(staging, request.worldSeed(), descriptor.presetFingerprint(), geometries, workers,
				() -> run.step(Stage.SERIALIZING, SolveSteps.RASTER_WRITTEN))) {
			files = StoredFormWriter.write(staging, request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint(),
				descriptor.id().value(), computed.unitsPerNormalized(), provenance, solved, workers, run.cancelled, plan.profile(),
				leases.observer("write"), writes);
			run.step(Stage.SERIALIZING, SolveSteps.FORM_WRITTEN);
			rills = computed.rills() == null ? null
				: RillPlanArtifact.write(staging, descriptor.id().value(), files.storedFormHash(), computed.rills(), leases.observer("rill-write"));
			for (int i = 0; i < geometries.size(); i++) {
				run.control.check();
				int turn = i;
				leases.geometry("geometry-write", geometries.get(i), () -> writes.finish(turn));
				geometryKeys.add(geometries.get(i).key());
			}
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
		}, run.cancelled, descriptor.id().value(), computed.unitsPerNormalized(), provenance, plan.profile(), leases.observer("verify"), workers);
		for (var geometry : computed.geometryArtifacts()) {
			run.control.check();
			ArtifactKey key = geometry.key();
			leases.geometry("geometry-verify", geometry, () -> staging.readRequired(key,
				new GeodesicOwnershipCodec(key, request.worldSeed(), descriptor.presetFingerprint())));
		}
		long verifyMillis = millisSince(verifyStart);
		if (previewFlow != null && previewFlow[0] != null) {
			var flow = takePreviewFlow(lattice, previewFlow);
			run.control.check();
			cache.publishFlow(files.raster(), flow);
		}
		long rasterBytes = Files.size(staging.directory().resolve(files.raster().fileName()));
		long vectorsBytes = Files.size(staging.directory().resolve(files.vectors().fileName()));
		run.step(Stage.VERIFYING, 1.0);
		var bounds = computed.bounds();
		var entry = new WorldFluvialManifest.IslandEntryV3(ordinal, descriptor.id().value(), files.raster().fingerprint(), files.vectors().fingerprint(),
			files.storedFormHash(), lattice.originX(), lattice.originZ(), lattice.width(), lattice.height(), lattice.spacing(),
			bounds.minX(), bounds.minZ(), bounds.maxX(), bounds.maxZ(), lattice.enclosed(), computed.riverContinents(), rills);
		var timings = computed.timings();
		var report = new IslandReport(descriptor.id().value(), lattice, computed.landNodes(), solved.excludedNodes, computed.ownership().nodes(),
			computed.unitsPerNormalized(), computed.seaLevel(), this.backend.decision(), provenance, files.storedFormHash(), timings.sampleMillis(),
			timings.solveMillis(), writeMillis, verifyMillis, rasterBytes, vectorsBytes, computed.growthSteps(), timings.coverageMillis(), timings.isletDiscoveryMillis(),
			resolutionCost.totalMillis(), timings.geodesicMillis());
		var canonical = new CanonicalLandmassFile.Prepared(descriptor, plan.rule().nodeBudget(), geometryKeys, plan.profile());
		if (member != null) cache.remember(member, entry, report, canonical, solved);
		return new PreparedIsland(entry, report, computed.ownership(), canonical);
	}

	/** Detach the solver callback's array before validation, cancellation or cache I/O can fail. */
	static PreviewFlowArea takePreviewFlow(PreparationLattice lattice, float[][] pending) {
		float[] area = pending[0];
		pending[0] = null;
		return new PreviewFlowArea(lattice, area);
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
				var effective = request.effectiveSettings().effective();
				var runoffPresetFingerprint = SolveBackends.runoffPresetFingerprint(preset, effective);
				int solverSeed = FluvialInputFingerprint.solverSeed(request.worldSeed(), effective.evolutionSeed());
				for (int i = 0; i < domains.size(); i++) {
					PreparationLattice lattice = lattices.get(i);
					tracker.island(i, lattice);
					var island = this.prepareIsland(request, preset, context, domains.get(i), lattice, runoffPresetFingerprint, solverSeed,
						entries.size(), staging, scheduler, previous, run, name, i == 0 ? selectedSpawn : null, skipped, domains);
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
		PreparationLattice planned, @Nullable ArtifactFingerprint runoffPresetFingerprint, int solverSeed, int ordinal,
		HydrologyArtifactStore staging, HydrologyScheduler scheduler, List<PreparedOwnership> previous, Run run, String name,
		BlockPos selectedSpawn, List<SkippedCandidate> skipped, List<Domain> domains) throws IOException {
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
		var sampledInputHash = SampledInputFingerprint.of(lattice, sampled, run.cancelled);
		var solverThreads = new SolveThreads(name + "-Solve-" + ordinal, run.control.threadPriority());
		var control = run.control;
		long solveStart = System.nanoTime();
		run.step(Stage.EXCLUSION, 0.0);
		HydrologyResult solved;
		var settings = request.effectiveSettings().effective();
		var frames = TerrainBlockSource.Options.configured(request.worldSeed(),
			request.inputFingerprint(), HeapReservations.shared(), this.availableHeap);
		try (var prepared = SolveBackends.input(context, lattice, sampled, settings, settings.runoffProfile(),
			request.forcing(), request.overrides(), request.worldSeed(), runoffPresetFingerprint, solverSeed, this.workers,
			control, solverThreads, frames, null, null, request.strata())) {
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
		var provenance = SampledInputFingerprint.bindRunoff(sampledInputHash, settings.runoffProfile(), solved);
		solved = solved.withCurrentStoredFormVersion();
		var ownership = PreparedOwnership.of(lattice, solved.stored, run.cancelled);
		var bounds = ownership.bounds();
		run.step(Stage.SERIALIZING, 0.0);
		long writeStart = System.nanoTime();
		var files = StoredFormWriter.write(staging, request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint(),
			domain.id(), sampled.unitsPerNormalized(), provenance, solved, run.workers(scheduler), run.cancelled);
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

	private record PreparedIsland(WorldFluvialManifest.IslandEntryV3 entry, IslandReport report, PreparedOwnership ownership,
		CanonicalLandmassFile.@Nullable Prepared canonical) {
		PreparedIsland(WorldFluvialManifest.IslandEntryV3 entry, IslandReport report, PreparedOwnership ownership) {
			this(entry, report, ownership, null);
		}
	}

	private static final class Run {
		private final PreparationProgressTracker tracker;
		private final BooleanSupplier cancelled;
		private final SolveControlAdapter.Controlled control;
		private final PreparationWork work;
		private volatile Stage stage = Stage.ANCHOR;
		private @Nullable EditorMemory.Heap editorHeap;
		private int discoveryChecks;

		Run(PreparationProgressTracker tracker, BooleanSupplier cancelled, PreparationWork work) {
			this.tracker = tracker;
			this.cancelled = cancelled;
			this.work = work;
			this.control = new SolveControlAdapter(cancelled, this::step, tracker.erosionFraction(), tracker::checkpoint).controlled(work);
		}

		/** For work beside the coordinator, which gives way when the live allowance of this run falls or pauses. */
		LiveWorkers workers(HydrologyScheduler scheduler) {
			return new LiveWorkers(scheduler, this.work::checkpoint);
		}

		void relay(FluvialPreparationProgress event) {
			if (event.stage() == Stage.READY) return; // The service still has to serialize and verify the island.
			this.stage = event.stage();
			LatticeSampler.checkCancelled(this.cancelled);
			this.tracker.relay(event);
			LatticeSampler.checkCancelled(this.cancelled);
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
