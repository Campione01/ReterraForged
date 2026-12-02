package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineDiscoveryLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Scope;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * Resolves and computes one canonical landmass without a spawn search, a preset copy, or a store. The caller supplies a
 * stable preset and noise-registry snapshot for this instance's lifetime; neither is mutated here. Calls may run concurrently:
 * every call owns its generator context, controls and worker pools, and keeps the calling thread as its coordinator.
 * The caller's priority is restored before returning. Progress callbacks are serialized but sampling may report from a worker.
 */
public final class LandmassPreparation {
	private static final int BYTES_PER_NODE = SolveBackends.BYTES_PER_NODE;
	private static final long HEADROOM = 32L << 20;
	// Matches LandmassOwnership's scope allowance and IsletCatalogue's initial union-work estimate.
	private static final long GEOMETRY_HEADROOM = 64L << 20;
	private static final int BYTES_PER_IDENTITY_NODE = 32;
	private static final int WORK_PER_SEED_TILE = 2400;
	private final Preset preset;
	private final HolderGetter<Noise> noises;
	private final long seed;
	private final IslandDomainFingerprint domainFingerprint;
	private final ArtifactFingerprint inputFingerprint;
	private final ArtifactFingerprint settingsFingerprint;
	private final EffectiveFluvialSettings effectiveSettings;
	/** Taken once, with the settings identity computed from it; every solve of this preparation runs it. */
	private final ErosionForcing forcing;
	private final ErosionOverrides overrides;
	private final LongSupplier availableHeap;
	private final AdmissionCollector admission;
	private final HeapReservations reservations;
	private final Supplier<GeneratorContext> contexts;
	private final CanonicalLandmassResolver.SharedCache topology;

	public LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed) {
		this(preset, noises, seed, new CanonicalLandmassResolver.SharedCache(seed, IslandDomainFingerprint.from(preset)));
	}

	public LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, CanonicalLandmassResolver.SharedCache topology) {
		this(preset, noises, seed, LandmassPreparation::availableHeap,
			() -> GeneratorContext.makeUncached(preset, noises, (int) seed, 3, 0, 2, null), topology);
	}

	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap) {
		this(preset, noises, seed, availableHeap, () -> GeneratorContext.makeUncached(preset, noises, (int) seed, 3, 0, 2, null));
	}

	/** Test hook: every supplied context must be fresh, call-owned, and free of a fluvial overlay. */
	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts) {
		this(preset, noises, seed, availableHeap, contexts, AdmissionCollector.shared());
	}

	/** A preparation of the given forcing: production's, or a control request's (FluvialPreparationRequest.control). */
	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		ErosionForcing forcing) {
		this(preset, noises, seed, availableHeap, contexts, forcing, ErosionOverrides.PRODUCTION);
	}

	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		ErosionForcing forcing, ErosionOverrides overrides) {
		this(preset, noises, seed, availableHeap, contexts, new CanonicalLandmassResolver.SharedCache(seed, IslandDomainFingerprint.from(preset)),
			AdmissionCollector.shared(), HeapReservations.shared(), forcing, overrides);
	}

	/** Test hook: the admission collector replaces the process-wide one. */
	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		AdmissionCollector admission) {
		this(preset, noises, seed, availableHeap, contexts, new CanonicalLandmassResolver.SharedCache(seed, IslandDomainFingerprint.from(preset)), admission,
			new HeapReservations(admission), ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION);
	}

	private LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		CanonicalLandmassResolver.SharedCache topology) {
		this(preset, noises, seed, availableHeap, contexts, topology, AdmissionCollector.shared(), HeapReservations.shared(),
			ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION);
	}

	private LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		CanonicalLandmassResolver.SharedCache topology, AdmissionCollector admission, HeapReservations reservations,
		ErosionForcing forcing, ErosionOverrides overrides) {
		this.preset = Objects.requireNonNull(preset);
		this.noises = Objects.requireNonNull(noises);
		this.seed = seed;
		this.availableHeap = Objects.requireNonNull(availableHeap);
		this.admission = Objects.requireNonNull(admission);
		this.reservations = Objects.requireNonNull(reservations);
		this.contexts = Objects.requireNonNull(contexts);
		this.domainFingerprint = IslandDomainFingerprint.from(preset);
		this.inputFingerprint = FluvialInputFingerprint.from(preset);
		this.forcing = Objects.requireNonNull(forcing);
		this.overrides = Objects.requireNonNull(overrides);
		var settings = preset.fluvialErosion();
		this.effectiveSettings = EffectiveFluvialSettings.resolve(settings);
		this.settingsFingerprint = CanonicalSettingsFingerprint.of(settings, forcing, overrides);
		this.topology = Objects.requireNonNull(topology);
		if (topology.seed() != seed || !topology.presetFingerprint().equals(this.domainFingerprint)) throw new IllegalArgumentException("Topology belongs to another world");
	}

	public CanonicalLandmassResolver.SharedCache topology() { return this.topology; }

	public EffectiveFluvialSettings effectiveSettings(int nodeBudget) {
		return this.effectiveSettings.withNodeBudget(nodeBudget);
	}

	ErosionForcing forcing() { return this.forcing; }

	ArtifactFingerprint settingsFingerprint() { return this.settingsFingerprint; }

	GeometryScope geometryScope(IslandDomainResolver.Request request) { return new GeometryScope(request); }

	static @Nullable Refused scopedRefusal(RuntimeException failure) {
		return failure instanceof HeapRefusal refused ? refused.outcome() : null;
	}

	/**
	 * One geometry allowance per scope, read when the scope opens. Reservation growth also checks the shared account's
	 * current heap projection. Inside the region build lock these checks only refuse; {@link #admitted} catches the refusal
	 * after that lock is released, asks the shared collector and retries once when the fresh figure covers it.
	 */
	final class GeometryScope {
		private final CanonicalLandmassResolver.Scope scope;
		private final long retained;
		private long available;
		private HeapReservations.Reservation reservation;
		private HeapReservations.Snapshot baseline;

		private GeometryScope(IslandDomainResolver.Request request) {
			this.retained = LandmassPreparation.this.topology.retainedBytes();
			this.available = this.readHeap();
			this.scope = new CanonicalLandmassResolver().scope(request, LandmassPreparation.this.topology, this::require);
		}

		CanonicalLandmassResolver.Scope scope() { return this.scope; }

		<T> T admitted(Supplier<T> attempt) {
			try {
				return this.reservedAttempt(attempt);
			} catch (HeapRefusal refused) {
				if (refused.settled) throw refused;
				this.available = LandmassPreparation.this.admission.reread(this::readHeap, refused.required);
				if (refused.required > this.available) throw refused.settledWith(this.available);
				return this.reservedAttempt(attempt);
			}
		}

		private long readHeap() {
			this.baseline = LandmassPreparation.this.reservations.snapshot();
			return Math.max(0L, LandmassPreparation.this.availableHeap.getAsLong());
		}

		private <T> T reservedAttempt(Supplier<T> attempt) {
			try (var held = LandmassPreparation.this.reservations.open()) {
				this.reservation = held;
				return attempt.get();
			}
		}

		private void require(long bytes) {
			long workspace = Math.max(0, bytes - this.retained);
			long required = HEADROOM + GEOMETRY_HEADROOM + workspace;
			if (required > this.available) throw this.refusal(required, this.available);
			try {
				this.reservation.admit(required, workspace, this.available, this.baseline);
			} catch (HeapReservations.Shortage shortage) {
				throw this.refusal(required, Math.min(this.available, shortage.available()));
			}
		}

		private HeapRefusal refusal(long required, long free) {
			return new HeapRefusal("Geodesic discovery", " (resolution is quality-independent)",
				new Named(LandmassPreparation.this.preset.fluvialErosion().quality), required, free, false);
		}
	}

	public sealed interface QualityRule permits Named, Budget {
		int nodeBudget();
	}

	/** Uses the named spacings 8, 12, 16, 24 and 32, accepting the first complete grown box within the quality's cap. */
	public record Named(FluvialQuality quality) implements QualityRule {
		public Named { Objects.requireNonNull(quality); }
		@Override public int nodeBudget() { return this.quality.nodeBudget(); }
	}

	/** Chooses the first complete grown box that fits, at spacings 8 through 96 in steps of four. */
	public record Budget(int nodeBudget) implements QualityRule {
		public Budget {
			if (nodeBudget < 1) throw new IllegalArgumentException("Landmass node budget must be positive");
		}
	}

	public sealed interface Resolution permits Resolved, NotLand, UnownedLand, Refused, Cancelled {}
	public sealed interface Planning permits Plan, Refused {}
	public sealed interface Computation permits Computed, Refused, Cancelled {}

	public record GeodesicCost(long regionsBuilt, long landTests, long discoveryNanos, long multisourceNanos) {
		public static final GeodesicCost NONE = new GeodesicCost(0, 0, 0, 0);
		public long totalMillis() { return (this.discoveryNanos + this.multisourceNanos) / 1_000_000L; }
	}
	/** Shared-cache work deltas are exact for the serial census; concurrent callers may share the same work. */
	public record Resolved(HydrologyDomainDescriptor descriptor, long elapsedMillis, GeodesicCost geodesic) implements Resolution {
		public Resolved(HydrologyDomainDescriptor descriptor, long elapsedMillis) { this(descriptor, elapsedMillis, GeodesicCost.NONE); }
	}
	public record NotLand(BlockPos position) implements Resolution {
		public NotLand { position = Objects.requireNonNull(position).immutable(); }
	}
	public record UnownedLand(BlockPos position, @Nullable FineLandComponents.ClosedIslet closed) implements Resolution {
		public UnownedLand { position = Objects.requireNonNull(position).immutable(); }
	}
	public record Cancelled(Stage stage) implements Resolution, Computation {}

	/** Existing refusal names are retained; only fixed identity and node-cap failures add names. */
	public enum FailureKind {
		MODE_OFF, NO_LAND_NEAR_SPAWN, NO_COASTAL_BASIN, LAND_EXCLUDED, NOT_ENOUGH_MEMORY,
		UNSUPPORTED_TERRAIN_TYPES, TOO_MANY_RIVER_MAPS, OCEAN_GUARD_BAND_UNPROVED, ISLAND_NOT_ENCLOSED,
		SPAWN_NOT_ON_LAND, SPAWN_NOT_ON_ISLAND, TOO_LARGE, TOO_LARGE_FOR_BUDGET, FINE_DISCOVERY_LIMIT
	}

	/** A lossless structured projection of the existing preparation refusal, not a parsed diagnostic message. */
	public record PreparationRefusal(FluvialPreparationRefusedException.Kind kind, Scope scope,
		@Nullable FluvialPreparationRefusedException.Border border,
		@Nullable FluvialPreparationRefusedException.GuardBand guardBand,
		@Nullable FluvialPreparationRefusedException.Memory memory, int excludedNodes, @Nullable String coreReason,
		@Nullable FluvialPreparationRefusedException.SpawnIsland spawnIsland) {}

	/**
	 * availableBytes is the call's heap allowance when it refused: the fresh reading after the shared admission collection
	 * (see {@link AdmissionCollector}), reusable after discarded candidate arrays become unreachable.
	 */
	public record MemoryRequirement(QualityRule rule, long requiredBytes, long availableBytes, @Nullable HeapReservations.Shortage shortage) {
		public MemoryRequirement(QualityRule rule, long requiredBytes, long availableBytes) { this(rule, requiredBytes, availableBytes, null); }
	}
	/** Known LAND seed bounds supplied to coverage planning, before ownership-ring padding. */
	public record BudgetLimit(QualityRule rule, HydrologyBounds samplingBounds, int maximumSpacing) {}
	public record FineDiscoveryLimit(CanonicalLandmassResolver.IncompleteReason reason,
		CanonicalLandmassResolver.Limits limits, int x, int z) {}

	/** MACHINE_OR_SESSION outcomes must not be persisted as facts about the world. */
	public record Refused(FailureKind kind, Scope scope, String message, @Nullable PreparationRefusal preparation,
		@Nullable MemoryRequirement memory, @Nullable CanonicalLandmassResolver.Limits identityLimits,
		@Nullable BudgetLimit budget, @Nullable FineDiscoveryLimit fineDiscovery) implements Resolution, Planning, Computation {
		public Refused(FailureKind kind, Scope scope, String message, @Nullable PreparationRefusal preparation,
			@Nullable MemoryRequirement memory, @Nullable CanonicalLandmassResolver.Limits identityLimits, @Nullable BudgetLimit budget) {
			this(kind, scope, message, preparation, memory, identityLimits, budget, null);
		}
		static Refused of(FluvialPreparationRefusedException failure) {
			var detail = new PreparationRefusal(failure.kind(), failure.scope(), failure.border(), failure.guardBand(),
				failure.memory(), failure.excludedNodes(), failure.coreReason(), failure.spawnIsland());
			return new Refused(FailureKind.valueOf(failure.kind().name()), failure.scope(), failure.getMessage(), detail, null, null, null);
		}
		/**
		 * Review B M1 and its delta md3: every reason at the fixed production limits is a property of the world, and land over them
		 * has one refusal, as the runtime's one refused plan: which limit a resolve meets first depends on its start and on what
		 * earlier queries remembered. The fine discovery's reason and place stay as a diagnostic; test limits keep their own kind.
		 */
		static Refused of(FineDiscoveryLimitException failure) {
			var detail = new FineDiscoveryLimit(failure.reason(), failure.limits(), failure.x(), failure.z());
			if (failure.limits().equals(CanonicalLandmassResolver.Limits.PRODUCTION)) return overLimit(detail);
			return new Refused(FailureKind.FINE_DISCOVERY_LIMIT, Scope.MACHINE_OR_SESSION, failure.getMessage(), null, null, null, null, detail);
		}

		static Refused of(LandmassLimitException failure) {
			if (failure.limits().equals(CanonicalLandmassResolver.Limits.PRODUCTION)) return overLimit(null);
			return new Refused(FailureKind.TOO_LARGE, Scope.WORLD, failure.getMessage(), null, null, failure.limits(), null);
		}

		private static Refused overLimit(@Nullable FineDiscoveryLimit detail) {
			return new Refused(FailureKind.TOO_LARGE, Scope.WORLD, OVER_LIMIT_MESSAGE, null, null, CanonicalLandmassResolver.Limits.PRODUCTION, null, detail);
		}
	}

	/**
	 * An initial estimate from identity seeds, not a coverage verdict. Actual attached-islet discovery and fine flooding may
	 * enlarge the box or require a coarser candidate. requiredHeapBytes covers the whole node cap plus the estimated initial
	 * geometry workspace; compute preflights actual geometry and arrays instead. This is not a heap reservation or a formal
	 * worst-case bound on FineLandComponents' transient search sets/queue, which the geometry callbacks do not account for.
	 */
	/** The one refusal of land over the fixed production identity limits, in the editor and in the world. */
	public static final String OVER_LIMIT_MESSAGE = "Land beyond the fixed identity limits (" + CanonicalLandmassResolver.Limits.PRODUCTION
		+ ") keeps RTF's own rivers";

	public static final class Plan implements Planning {
		private final HydrologyDomainDescriptor descriptor;
		private final QualityRule rule;
		private final HydrologyBounds identityBounds;
		private final PreparationLattice initialLattice;
		private final ArtifactFingerprint inputFingerprint;
		private final ArtifactFingerprint settingsFingerprint;
		private final long geometryHeapBytes;

		private Plan(HydrologyDomainDescriptor descriptor, QualityRule rule, HydrologyBounds identityBounds, PreparationLattice initialLattice,
			ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint) {
			this.descriptor = descriptor;
			this.rule = rule;
			this.identityBounds = identityBounds;
			this.initialLattice = initialLattice;
			this.inputFingerprint = inputFingerprint;
			this.settingsFingerprint = settingsFingerprint;
			long identityNodes = descriptor.coarseLandMask().length;
			this.geometryHeapBytes = GEOMETRY_HEADROOM + identityNodes * BYTES_PER_IDENTITY_NODE
				+ estimatedSeedTileBytes(descriptor.canonicalKind().orElseThrow(), identityBounds, identityNodes);
		}

		public HydrologyDomainDescriptor descriptor() { return this.descriptor; }
		public QualityRule rule() { return this.rule; }
		public HydrologyBounds identityBounds() { return this.identityBounds; }
		public PreparationLattice initialLattice() { return this.initialLattice; }
		/** This tests only the initial estimate. False does not mean unowned and must not suppress a computation. */
		public boolean initialEstimateContainsBlock(int x, int z) { return contains(this.initialLattice, x, z); }
		public long requiredHeapBytes() { return this.heapBytes(this.rule.nodeBudget()); }
		public long initialHeapBytes() { return this.heapBytes(this.initialLattice.nodes()); }

		/** Peak payload while both old and new ground arrays are live, including the subsequent solve. */
		public long growthHeapBytes(PreparationLattice current, PreparationLattice next) {
			return HEADROOM + this.geometryHeapBytes + arrayHeapBytes(current, next);
		}

		private long heapBytes(int nodes) { return HEADROOM + this.geometryHeapBytes + (long) nodes * BYTES_PER_NODE; }
	}

	/** coverageMillis is a subset of sampleMillis; isletDiscoveryMillis is a separate prepare phase, already inside totalMillis. */
	public record Timings(long totalMillis, long sampleMillis, long solveMillis, long finishMillis, long coverageMillis, long isletDiscoveryMillis,
		long geodesicMillis) {
		public Timings(long totalMillis, long sampleMillis, long solveMillis, long finishMillis, long coverageMillis, long isletDiscoveryMillis) {
			this(totalMillis, sampleMillis, solveMillis, finishMillis, coverageMillis, isletDiscoveryMillis, 0);
		}
		public Timings(long totalMillis, long sampleMillis, long solveMillis, long finishMillis) {
			this(totalMillis, sampleMillis, solveMillis, finishMillis, 0, 0, 0);
		}
	}

	/** Actual LAND projections counted only on the final accepted solve lattice. A miss is not proof of a longer river path. */
	public record SubgridStats(int reattachedPoints, int maximumSteps, int unrepresentedMisses, int connectedBeyondLimit) {
		public SubgridStats(int reattachedPoints, int maximumSteps, int unrepresentedMisses) {
			this(reattachedPoints, maximumSteps, unrepresentedMisses, 0);
		}
	}

	/** The result owns its in-memory core arrays; callers must keep the core's immutable-by-convention contract. */
	public record Computed(HydrologyDomainDescriptor descriptor, PreparationLattice lattice, PreparedOwnership ownership,
		HydrologyResult coreResult, ArtifactFingerprint inputContentHash, long[] riverContinents, int landNodes,
		int unitsPerNormalized, float seaLevel, int growthSteps, int samplingAttempts, Timings timings,
		List<GeodesicOwnership> geometryArtifacts, SubgridStats subgrid) implements Computation {
		public Computed { riverContinents = riverContinents.clone(); geometryArtifacts = List.copyOf(geometryArtifacts); }
		@Override public long[] riverContinents() { return this.riverContinents.clone(); }
		public HydrologyBounds bounds() { return this.ownership.bounds(); }
		public boolean coversBlock(int x, int z) { return contains(this.lattice, x, z); }
		public StoredForm stored() { return this.coreResult.stored; }
		public ChannelVectors vectors() { return this.coreResult.stored.vectors; }
		public ArtifactFingerprint storedFormHash() { return ArtifactFingerprint.parse(this.coreResult.contentHash); }
	}

	public Resolution resolve(BlockPos position, PreparationWork work) {
		return this.resolve(position, work, null);
	}

	public Resolution resolve(BlockPos position, PreparationWork work, @Nullable Consumer<FluvialPreparationProgress> progress) {
		BlockPos point = Objects.requireNonNull(position).immutable();
		this.requireSnapshot();
		var run = new Run(work, progress);
		Thread caller = Thread.currentThread();
		int callerPriority = caller.getPriority();
		GeneratorContext context = null;
		try {
			caller.setPriority(work.threadPriority());
			run.admit();
			if (!this.enabled()) return modeOff();
			run.step(Stage.DOMAIN, 0.0);
			context = this.context();
			var geoBefore = this.topology.geodesicStats();
			var request = new IslandDomainResolver.Request(this.seed, this.domainFingerprint, point.getX(), point.getZ(),
				TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()), run.cancelled, ignored -> {});
			var scope = this.geometryScope(request);
			var resolved = scope.admitted(() -> scope.scope().resolveDetailed(point.getX(), point.getZ()));
			run.control.check();
			run.step(Stage.DOMAIN, 1.0);
			var geoCost = geodesicDelta(geoBefore, this.topology.geodesicStats());
			return switch (resolved) {
				case CanonicalLandmassResolver.Owned owned -> new Resolved(owned.descriptor(), run.elapsedMillis(), geoCost);
				case CanonicalLandmassResolver.Unowned unowned -> new UnownedLand(point, unowned.closed());
				case CanonicalLandmassResolver.NotLand ignored -> new NotLand(point);
				case CanonicalLandmassResolver.Incomplete incomplete -> Refused.of(new FineDiscoveryLimitException(incomplete.reason(),
					CanonicalLandmassResolver.Limits.PRODUCTION, point.getX(), point.getZ()));
			};
		} catch (LandmassLimitException refused) {
			return worldLimit(refused);
		} catch (FineDiscoveryLimitException incomplete) {
			return Refused.of(incomplete);
		} catch (HeapRefusal refused) {
			return refused.outcome();
		} catch (CancellationException stopped) {
			return new Cancelled(run.stage);
		} finally {
			try {
				if (context != null) context.close();
			} finally {
				caller.setPriority(callerPriority);
			}
		}
	}

	/** Invalid or stale descriptors are caller errors; a valid world that cannot fit returns Refused. */
	public Planning plan(HydrologyDomainDescriptor descriptor, QualityRule rule) {
		Objects.requireNonNull(rule);
		this.requireSnapshot();
		HydrologyBounds seeds = this.requireDescriptor(descriptor);
		if (!this.enabled()) return modeOff();
		try {
			requireWorldExtent(seeds);
			for (int spacing : spacings(rule)) {
				PreparationLattice lattice = coverageCandidate(seeds, this.budget(rule), spacing);
				if (lattice != null) return new Plan(descriptor, rule, seeds, lattice, this.inputFingerprint, this.settingsFingerprint);
			}
			return budgetRefusal(seeds, rule);
		} catch (LandmassLimitException refused) {
			return worldLimit(refused);
		}
	}

	public Computation compute(Plan plan, PreparationWork work) {
		return this.compute(plan, work, null);
	}

	/**
	 * Returns only after all call-owned workers have drained; it never launches another coordinator. Sampling and growth
	 * preflights run on the coordinator outside every shared lock and take the shared collection in place; a geometry check
	 * refuses inside the region build lock, and the whole computation is tried once more after it has unwound.
	 */
	public Computation compute(Plan plan, PreparationWork work, @Nullable Consumer<FluvialPreparationProgress> progress) {
		return this.compute(plan, work, progress, null);
	}

	/** Optional prepared-input reuse for a caller that owns the preview cache and its publication. */
	public Computation compute(Plan plan, PreparationWork work, @Nullable Consumer<FluvialPreparationProgress> progress,
		@Nullable PreparedInputReuse reuse) {
		return this.compute(plan, work, progress, reuse, this.reservations);
	}

	/** Use the same workspace account as the caller's preceding geometry lookups. */
	public Computation compute(Plan plan, PreparationWork work, @Nullable Consumer<FluvialPreparationProgress> progress,
		@Nullable PreparedInputReuse reuse, HeapReservations reservations) {
		Objects.requireNonNull(plan);
		this.requireSnapshot();
		this.requireDescriptor(plan.descriptor);
		if (!this.inputFingerprint.equals(plan.inputFingerprint) || !this.settingsFingerprint.equals(plan.settingsFingerprint)) {
			throw new IllegalArgumentException("Landmass plan belongs to different terrain or fluvial settings");
		}
		var run = new Run(work, progress);
		Thread caller = Thread.currentThread();
		int callerPriority = caller.getPriority();
		try {
			caller.setPriority(work.threadPriority());
			try {
				return this.computeOnce(plan, run, work, reuse, reservations);
			} catch (HeapRefusal refused) {
				if (run.cancelled.getAsBoolean()) return new Cancelled(run.stage);
				if (refused.settled) return refused.outcome();
				long available = this.admission.reread(this.availableHeap, refused.required);
				if (run.cancelled.getAsBoolean()) return new Cancelled(run.stage);
				if (refused.required > available) return refused.settledWith(available).outcome();
			}
			try {
				return this.computeOnce(plan, run, work, reuse, reservations);
			} catch (HeapRefusal refused) {
				return run.cancelled.getAsBoolean() ? new Cancelled(run.stage) : refused.outcome();
			}
		} finally {
			caller.setPriority(callerPriority);
		}
	}

	private Computation computeOnce(Plan plan, Run run, PreparationWork work, @Nullable PreparedInputReuse reuse,
		HeapReservations reservations) {
		GeneratorContext context = null;
		HydrologyScheduler scheduler = null;
		HeapAllowance heap = null;
		try {
			int workers = run.admit();
			if (!this.enabled()) return modeOff();
			run.step(Stage.LATTICE, 0.0);
			heap = run.heap = new HeapAllowance(plan, reservations);
			heap.admit(plan.initialHeapBytes(), plan.initialHeapBytes() - HEADROOM);
			context = this.context();
			var geometry = new LandmassOwnership(plan.descriptor, TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()),
				run.cancelled, run.control, this.topology);
			geometry.prepare(heap::geometry);
			requireWorldExtent(geometry.seedBounds());
			scheduler = new HydrologyScheduler(new HydrologyScheduler.Config("RTF-Landmass", 1, workers, 4, work.threadPriority()));
			run.step(Stage.LATTICE, 1.0);
			long sampleStart = System.nanoTime();
			PreparedInputRequest request = reuse == null ? null
				: new PreparedInputRequest(plan.descriptor, this.inputFingerprint, this.noises, plan.rule, this.budget(plan.rule));
			PreparedInput restored = reuse == null ? null : restorePreparedInput(reuse, request, run, geometry, heap);
			SampleAttempt attempt;
			if (restored == null) {
				attempt = this.sample(plan, context, scheduler, run, geometry, heap);
			} else {
				run.tracker.planned(List.of(restored.lattice()));
				run.tracker.island(0, restored.lattice());
				run.step(Stage.SAMPLING, 1.0);
				attempt = restored.attempt();
			}
			if (attempt == null) return budgetRefusal(geometry.seedBounds(), plan.rule);
			long sampleMillis = millisSince(sampleStart);
			var lattice = attempt.completed.lattice();
			var sampled = attempt.completed.sampled();
			heap.sampled(lattice, geometry);
			run.control.check();
			var provenance = SampledInputFingerprint.of(lattice, sampled, run.cancelled);
			if (reuse != null && restored == null) {
				try {
					reuse.sampled(request, PreparedInput.of(attempt, geometry));
				} catch (IOException cacheFailure) {
					// Persistence belongs to the caller and cannot affect a successful sample.
				}
			}
			var settings = this.effectiveSettings(plan.rule.nodeBudget()).effective();
			int solverSeed = FluvialInputFingerprint.solverSeed(this.seed, settings.evolutionSeed());
			long solveStart = System.nanoTime();
			var backend = SolveBackends.cpu(workers);
			HydrologyResult solved;
			try (var prepared = SolveBackends.input(context, lattice, sampled, settings, this.forcing, this.overrides,
				solverSeed, workers, run.control, task -> {
					var thread = new Thread(task, "RTF-Landmass-Solve");
					thread.setDaemon(true);
					thread.setPriority(work.threadPriority());
					return thread;
				})) {
				Consumer<HydrologyInput> observer = this.solveInputForTest;
				if (observer != null) observer.accept(prepared.input());
				solved = backend.solve().apply(prepared.input());
			}
			run.control.finishSolve();
			ClearedStageWarnings.log(solved.statistics, plan.descriptor.id().value());
			ReleasedOutlets.log(solved.statistics, plan.descriptor.id().value());
			long solveMillis = millisSince(solveStart);
			run.control.check();
			if (solved.empty) return Refused.of(FluvialPreparationRefusedException.noCoastalBasin(solved.emptyReason));
			if (solved.excludedNodes != 0) return Refused.of(FluvialPreparationRefusedException.landExcluded(solved.excludedNodes));
			long finishStart = System.nanoTime();
			PreparedOwnership ownership;
			try {
				ownership = PreparedOwnership.ofBounded(lattice, solved.stored, run.cancelled);
			} catch (IOException invalidOwnership) {
				throw new IllegalStateException("Computed landmass has no stored ownership", invalidOwnership);
			}
			run.step(Stage.READY, 1.0);
			return new Computed(plan.descriptor, lattice, ownership, solved, provenance, sampled.riverContinents(), sampled.landNodes(),
				sampled.unitsPerNormalized(), sampled.seaLevel(), attempt.completed.growthSteps(), attempt.attempts,
				new Timings(run.elapsedMillis(), sampleMillis, solveMillis, millisSince(finishStart), attempt.coverageNanos / 1_000_000L,
					geometry.discoveryNanos() / 1_000_000L, geometry.geodesicNanos() / 1_000_000L),
				restored == null ? geometry.geometryArtifacts() : restored.geometryArtifacts(),
				restored == null ? geometry.subgridStats() : restored.subgridStats());
		} catch (FluvialPreparationRefusedException refused) {
			return Refused.of(refused);
		} catch (FineDiscoveryLimitException incomplete) {
			return Refused.of(incomplete);
		} catch (LandmassLimitException refused) {
			return worldLimit(refused);
		} catch (CancellationException stopped) {
			return new Cancelled(run.stage);
		} finally {
			try {
				if (scheduler != null) scheduler.closeAndAwait();
			} finally {
				try {
					if (context != null) context.close();
				} finally {
					if (heap != null) heap.close();
					run.heap = null;
				}
			}
		}
	}

	private static @Nullable PreparedInput restorePreparedInput(PreparedInputReuse reuse, PreparedInputRequest request,
		Run run, LandmassOwnership geometry, HeapAllowance heap) {
		PreparationLattice[] admitted = new PreparationLattice[1];
		try {
			var restored = reuse.restore(request, (lattice, restoreWorkspace) -> {
				run.control.check();
				if (restoreWorkspace < 0 || lattice.nodes() > request.nodeBudget()
					|| !contains(lattice, request.descriptor().canonicalAnchorX(), request.descriptor().canonicalAnchorZ())) {
					throw new IOException("Prepared-input lattice or restore workspace is invalid");
				}
				long arrays = (long) lattice.nodes() * BYTES_PER_NODE;
				long required = HEADROOM + geometry.estimatedRetainedBytes() + arrays;
				if (restoreWorkspace > Long.MAX_VALUE - required) throw new IOException("Prepared-input restore workspace is too large");
				heap.admit(required + restoreWorkspace, arrays + restoreWorkspace);
				heap.liveArrays = arrays;
				admitted[0] = lattice;
			});
			run.control.check();
			if (restored != null && restored.lattice().equals(admitted[0])) return restored;
		} catch (IOException cacheMiss) {
			// A refused optional restore leaves the original sampling path available.
		} catch (HeapRefusal cacheMiss) {
			// A reservation asked to give way cannot continue through the optional-cache fallback.
			heap.checkRevoked();
		}
		heap.liveArrays = 0;
		return null;
	}

	private @Nullable SampleAttempt sample(Plan plan, GeneratorContext context, HydrologyScheduler scheduler, Run run,
		LandmassOwnership geometry, HeapAllowance heap)
		throws FluvialPreparationRefusedException {
		var metrics = new LatticeSampler.SamplingMetrics();
		int attempts = 0;
		for (int spacing : spacings(plan.rule)) {
			run.control.check();
			PreparationLattice candidate = coverageCandidate(geometry.seedBounds(), this.budget(plan.rule), spacing);
			if (candidate == null) continue;
			heap.sampling(candidate, geometry, 0L);
			run.tracker.planned(List.of(candidate));
			run.tracker.island(0, candidate);
			run.step(Stage.SAMPLING, 0.0);
			attempts++;
			geometry.beginSamplingAttempt();
			try {
				var completed = LatticeSampler.sampleCanonicalGrowing(context, candidate, plan.descriptor, scheduler, run.cancelled,
					fraction -> run.step(Stage.SAMPLING, fraction), this.budget(plan.rule), (current, next, reclaimable, added) -> {
						heap.growth(current, next, reclaimable, geometry);
						run.tracker.grown(next);
					}, run.control, true, geometry, metrics);
				return new SampleAttempt(completed, attempts, metrics.coverageNanos());
			} catch (LatticeGrowth.BudgetExceeded exceeded) {
				// This candidate's arrays and workers have unwound. Only geometry, never heap availability, selects the next spacing.
				heap.liveArrays = 0;
				heap.residentArrays = 0;
			}
		}
		return null;
	}

	private static boolean contains(PreparationLattice lattice, int x, int z) {
		return x >= lattice.originX() && x <= lattice.maxX() && z >= lattice.originZ() && z <= lattice.maxZ();
	}

	private static int[] spacings(QualityRule rule) {
		if (rule instanceof Named) return new int[] {8, 12, 16, 24, 32};
		int[] values = new int[(PreparationLattice.MAX_BUDGET_SPACING - PreparationLattice.MIN_BUDGET_SPACING) / PreparationLattice.BUDGET_SPACING_STEP + 1];
		for (int i = 0; i < values.length; i++) values[i] = PreparationLattice.MIN_BUDGET_SPACING + i * PreparationLattice.BUDGET_SPACING_STEP;
		return values;
	}

	private static @Nullable PreparationLattice coverageCandidate(HydrologyBounds seeds, int budget, int spacing) {
		var candidate = PreparationLattice.coverageCandidate(seeds, budget, spacing);
		if (candidate.isPresent()) return candidate.get();
		// With the fixed world-extent ceiling, every representable candidate fits an int node count.
		if (PreparationLattice.coverageCandidate(seeds, Integer.MAX_VALUE, spacing).isEmpty()) {
			throw new LandmassLimitException(CanonicalLandmassResolver.Limits.PRODUCTION);
		}
		return null;
	}

	private static void requireWorldExtent(HydrologyBounds seeds) {
		var limits = CanonicalLandmassResolver.Limits.PRODUCTION;
		if ((long) seeds.maxX() - seeds.minX() > limits.maxExtentBlocks() || (long) seeds.maxZ() - seeds.minZ() > limits.maxExtentBlocks()) {
			throw new LandmassLimitException(limits);
		}
	}

	private static long estimatedSeedTileBytes(LandmassKind kind, HydrologyBounds bounds, long identityNodes) {
		if (kind == LandmassKind.FINE_ONLY) return 0;
		int tile = FineLandComponents.COARSE_SPACING, radius = FineLandComponents.ATTACHMENT_RADIUS / tile;
		long width = Math.floorDiv((long) bounds.maxX(), tile) - Math.floorDiv((long) bounds.minX(), tile) + 1 + radius * 2L;
		long height = Math.floorDiv((long) bounds.maxZ(), tile) - Math.floorDiv((long) bounds.minZ(), tile) + 1 + radius * 2L;
		long perSite = (2L * radius + 1) * (2L * radius + 1);
		return WORK_PER_SEED_TILE * Math.min(identityNodes * perSite, width * height);
	}

	private static long arrayHeapBytes(PreparationLattice current, PreparationLattice next) {
		return Math.max((long) next.nodes() * BYTES_PER_NODE, 13L * (current.nodes() + (long) next.nodes()));
	}

	private void requireSnapshot() {
		if (!this.domainFingerprint.equals(IslandDomainFingerprint.from(this.preset))
			|| !this.inputFingerprint.equals(FluvialInputFingerprint.from(this.preset))
			|| !this.settingsFingerprint.equals(CanonicalSettingsFingerprint.of(this.preset.fluvialErosion(), this.forcing, this.overrides))) {
			throw new IllegalStateException("LandmassPreparation requires an unchanged caller preset snapshot");
		}
	}

	private HydrologyBounds requireDescriptor(HydrologyDomainDescriptor descriptor) {
		Objects.requireNonNull(descriptor);
		if (descriptor.seed() != this.seed || !this.domainFingerprint.equals(descriptor.presetFingerprint())) {
			throw new IllegalArgumentException("Landmass descriptor belongs to a different seed or terrain preset");
		}
		LandmassKind kind = descriptor.canonicalKind().orElseThrow(() -> new IllegalArgumentException("Landmass descriptor has no supported canonical kind"));
		long[] mask = descriptor.coarseLandMask();
		if (descriptor.refinementSpacing() != CanonicalLandmassResolver.CONNECTION_SPACING
			|| descriptor.oceanGuardCells() != CanonicalLandmassResolver.OCEAN_GUARD_CELLS
			|| mask.length == 0 || !HydrologyDomainIntegrity.valid(descriptor)
			|| !descriptor.id().equals(HydrologyDomainId.create(this.seed, this.domainFingerprint, descriptor.canonicalAnchorX(),
				descriptor.canonicalAnchorZ(), descriptor.algorithmVersion()))) {
			throw new IllegalArgumentException("Landmass descriptor is not a valid canonical descriptor");
		}
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		long canonical = mask[0];
		for (int i = 0; i < mask.length; i++) {
			long node = mask[i];
			if (i > 0 && mask[i - 1] == node) throw new IllegalArgumentException("Duplicate landmass identity node");
			long x = (long) HydrologyDomainDescriptor.unpackX(node) * kind.spacing(), z = (long) HydrologyDomainDescriptor.unpackZ(node) * kind.spacing();
			if (x < Integer.MIN_VALUE || x > Integer.MAX_VALUE || z < Integer.MIN_VALUE || z > Integer.MAX_VALUE) throw new IllegalArgumentException("Unrepresentable identity node");
			minX = Math.min(minX, (int) x); minZ = Math.min(minZ, (int) z);
			maxX = Math.max(maxX, (int) x); maxZ = Math.max(maxZ, (int) z);
			if (NearestCoarseLand.compareSigned(node, canonical) < 0) canonical = node;
		}
		if ((long) HydrologyDomainDescriptor.unpackX(canonical) * kind.spacing() != descriptor.canonicalAnchorX()
			|| (long) HydrologyDomainDescriptor.unpackZ(canonical) * kind.spacing() != descriptor.canonicalAnchorZ()) {
			throw new IllegalArgumentException("Landmass anchor is not the signed-minimum identity node");
		}
		var bounds = new HydrologyBounds(minX, minZ, maxX, maxZ);
		try {
			var land = kind == LandmassKind.COARSE ? bounds.expand(kind.spacing()) : bounds;
			if (!land.equals(descriptor.landBounds()) || !land.expand(kind.spacing() * descriptor.oceanGuardCells()).equals(descriptor.samplingBounds())) {
				throw new IllegalArgumentException("Landmass bounds do not match its canonical identity mask");
			}
		} catch (ArithmeticException invalid) {
			throw new IllegalArgumentException("Unrepresentable canonical descriptor bounds", invalid);
		}
		return bounds;
	}

	private boolean enabled() { return this.preset.rivers().hydrologyMode == HydrologyMode.REALISTIC; }
	private GeneratorContext context() { return Objects.requireNonNull(this.contexts.get()); }
	private static Refused modeOff() {
		return Refused.of(new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.MODE_OFF, "REALISTIC hydrology is turned off"));
	}
	private static Refused worldLimit(LandmassLimitException failure) {
		return Refused.of(failure);
	}
	private static Refused budgetRefusal(HydrologyBounds seeds, QualityRule rule) {
		int maximum = rule instanceof Budget ? PreparationLattice.MAX_BUDGET_SPACING : 32;
		return new Refused(FailureKind.TOO_LARGE_FOR_BUDGET, Scope.WORLD,
			"No enclosed landmass lattice fits " + rule.nodeBudget() + " nodes through spacing " + maximum,
			null, null, null, new BudgetLimit(rule, seeds, maximum));
	}
	private static long availableHeap() {
		Runtime vm = Runtime.getRuntime();
		return vm.maxMemory() - (vm.totalMemory() - vm.freeMemory());
	}
	private static long millisSince(long start) { return (System.nanoTime() - start) / 1_000_000L; }
	private static GeodesicCost geodesicDelta(GeodesicLandRegions.Stats before, GeodesicLandRegions.Stats after) {
		return new GeodesicCost(after.buildCount() - before.buildCount(), after.samples() - before.samples(),
			after.discoveryNanos() - before.discoveryNanos(), after.multisourceNanos() - before.multisourceNanos());
	}
	public record PreparedInputRequest(HydrologyDomainDescriptor descriptor, ArtifactFingerprint terrainFingerprint,
		HolderGetter<Noise> noiseRegistry, QualityRule quality, int nodeBudget) {}

	/** Call before restoring arrays. The workspace is the cache's additional peak restore memory in bytes. */
	@FunctionalInterface
	public interface PreparedInputAdmission {
		void admit(PreparationLattice lattice, long restoreWorkspace) throws IOException;
	}

	public interface PreparedInputReuse {
		/** Returns freshly owned inputs after admission, or null on a miss. */
		@Nullable PreparedInput restore(PreparedInputRequest request, PreparedInputAdmission admission) throws IOException;

		/** The arrays are borrowed for this call. Stage a copy before publishing the caller's READY result. */
		default void sampled(PreparedInputRequest request, PreparedInput input) throws IOException {}
	}

	public record PreparedInput(PreparationLattice lattice, float[] elevation, byte[] kind, byte[] owned,
		float[] erodibility, float[] rain, long[] riverContinents, int landNodes, float seaLevel, int unitsPerNormalized,
		HydrologyInput.BoundaryMode boundaryMode, int growthSteps, int attempts, List<GeodesicOwnership> geometryArtifacts,
		SubgridStats subgridStats) {
		public PreparedInput {
			int nodes = lattice.nodes();
			if (elevation.length != nodes || kind.length != nodes || owned.length != nodes || erodibility.length != nodes
				|| rain.length != nodes || landNodes < 0 || landNodes > nodes || unitsPerNormalized < 1 || !Float.isFinite(seaLevel)
				|| growthSteps < 0 || attempts < 1) {
				throw new IllegalArgumentException("Invalid prepared-input shape");
			}
			Objects.requireNonNull(riverContinents);
			Objects.requireNonNull(boundaryMode);
			Objects.requireNonNull(subgridStats);
			geometryArtifacts = List.copyOf(geometryArtifacts);
		}

		private static PreparedInput of(SampleAttempt attempt, LandmassOwnership geometry) {
			var input = attempt.completed.sampled();
			return new PreparedInput(attempt.completed.lattice(), input.baseElevation(), input.nodeKind(), input.owned(),
				input.erodibility(), input.rain(), input.riverContinents(), input.landNodes(), input.seaLevel(), input.unitsPerNormalized(),
				input.boundaryMode(), attempt.completed.growthSteps(), attempt.attempts(), geometry.geometryArtifacts(), geometry.subgridStats());
		}

		private SampleAttempt attempt() {
			return new SampleAttempt(new LatticeSampler.SampledLattice(this.lattice,
				new LatticeSampler.Sampled(this.elevation, this.kind, this.owned, this.erodibility, this.rain, this.riverContinents,
					this.landNodes, this.seaLevel, this.unitsPerNormalized, this.boundaryMode), this.growthSteps), this.attempts, 0L);
		}
	}

	private record SampleAttempt(LatticeSampler.SampledLattice completed, int attempts, long coverageNanos) {}

	private volatile long geometryWorkspaceForTest;
	private volatile int namedBudgetForTest;
	private volatile Consumer<HydrologyInput> solveInputForTest;
	private volatile Consumer<long[]> arrayAdmissionsForTest;

	/** Test hook: the node budget of a named quality, so a small landmass reaches the coarse named spacings. */
	void namedBudgetForTest(int nodes) {
		this.namedBudgetForTest = nodes;
	}

	/** Test hook: sees each computation's solver input before the solve. Its block source is valid until the solve finishes. */
	void solveInputForTest(Consumer<HydrologyInput> observer) {
		this.solveInputForTest = observer;
	}

	private int budget(QualityRule rule) {
		int test = this.namedBudgetForTest;
		return rule instanceof Named && test > 0 ? test : rule.nodeBudget();
	}

	/**
	 * Test hook: sees each admission of the sampling arrays as {lattice nodes, the arrays' bytes, the bytes admitted} (sampling of a
	 * candidate or of the completed lattice) or {next lattice nodes, the arrays' bytes, the bytes admitted, current lattice nodes}
	 * (a growth step).
	 */
	void arrayAdmissionsForTest(Consumer<long[]> observer) {
		this.arrayAdmissionsForTest = observer;
	}

	/** Test hook: bytes every geometry check of a computation adds, to reach its refuse-only path after the initial preflight. */
	void geometryWorkspaceForTest(long bytes) {
		this.geometryWorkspaceForTest = bytes;
	}

	/** One computation's allowance, held until its workers and context have drained. */
	private final class HeapAllowance implements AutoCloseable {
		private final Plan plan;
		private final HeapReservations reservations;
		private final HeapReservations.Reservation reservation;
		private HeapReservations.Snapshot baseline;
		private long available;
		private long workspace, liveArrays, residentArrays, retainedGeometry;

		HeapAllowance(Plan plan, HeapReservations reservations) {
			this.plan = plan;
			this.reservations = reservations;
			this.baseline = reservations.snapshot();
			this.available = Math.max(0L, LandmassPreparation.this.availableHeap.getAsLong());
			this.reservation = reservations.open();
		}

		/** Coordinator only, outside every shared lock. */
		void admit(long required, long workspace) {
			try {
				reserve(required, workspace);
			} catch (HeapReservations.Shortage shortage) {
				if (shortage.othersInTheWay()) throw refusal(shortage, true);
				this.baseline = this.reservations.snapshot();
				this.available = LandmassPreparation.this.admission.reread(LandmassPreparation.this.availableHeap, required);
				try {
					reserve(required, workspace);
				} catch (HeapReservations.Shortage afterCollection) {
					throw refusal(afterCollection, true);
				}
			}
		}

		void geometry(long absoluteWorkspace) {
			// The catalogue retains this callback for later foreign-islet discoveries while sampling arrays are live. It may run
			// inside the region build lock, so it only refuses.
			long geometry = absoluteWorkspace + LandmassPreparation.this.geometryWorkspaceForTest;
			long required = HEADROOM + geometry + this.liveArrays;
			// Geometry already built before this sampling step is reflected in the measured heap.
			long workspace = this.liveArrays + Math.max(0L, geometry - this.retainedGeometry);
			checkRevoked();
			if (workspace <= this.workspace && required <= this.available) return;
			try {
				reserve(required, workspace);
			} catch (HeapReservations.Shortage shortage) {
				throw refusal(shortage, shortage.othersInTheWay());
			}
		}

		void sampling(PreparationLattice lattice, LandmassOwnership geometry, long residentArrays) {
			this.liveArrays = (long) lattice.nodes() * BYTES_PER_NODE;
			this.residentArrays = residentArrays;
			this.retainedGeometry = geometry.estimatedRetainedBytes();
			long required = HEADROOM + this.retainedGeometry + this.liveArrays;
			var observer = LandmassPreparation.this.arrayAdmissionsForTest;
			if (observer != null) observer.accept(new long[] { lattice.nodes(), this.liveArrays, required });
			this.admit(required, this.liveArrays);
		}

		void sampled(PreparationLattice lattice, LandmassOwnership geometry) {
			// The completed input owns its three float arrays and two byte arrays on either the sampling or restore path.
			sampling(lattice, geometry, (3L * Float.BYTES + 2L) * lattice.nodes());
		}

		void growth(PreparationLattice current, PreparationLattice next, long reclaimable, LandmassOwnership geometry) {
			this.liveArrays = arrayHeapBytes(current, next);
			// Candidate and river-map buffers can become unreachable during classification before the sampled result exists.
			this.residentArrays = Math.min(reclaimable, (long) Float.BYTES * current.nodes());
			this.retainedGeometry = geometry.estimatedRetainedBytes();
			long required = HEADROOM + this.retainedGeometry + this.liveArrays;
			var observer = LandmassPreparation.this.arrayAdmissionsForTest;
			if (observer != null) observer.accept(new long[] { next.nodes(), this.liveArrays, required, current.nodes() });
			this.admit(required, this.liveArrays);
		}

		private void reserve(long required, long workspace) {
			this.reservation.admitSolve(required, workspace, this.residentArrays, HEADROOM, this.available, this.baseline);
			this.workspace = workspace;
		}

		void checkRevoked() {
			var shortage = this.reservation.revoked();
			if (shortage != null) throw refusal(shortage, true);
		}

		private HeapRefusal refusal(HeapReservations.Shortage shortage, boolean settled) {
			return new HeapRefusal("Landmass computation", "", this.plan.rule, shortage.required(),
				Math.max(0L, shortage.available()), settled, shortage);
		}

		@Override public void close() { this.reservation.close(); }
	}

	/** settled: the shared collection and the fresh reading have already been taken for this refusal. */
	private static final class HeapRefusal extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final String work, detail;
		private final QualityRule rule;
		private final long required, available;
		private final boolean settled;
		private final @Nullable HeapReservations.Shortage shortage;

		HeapRefusal(String work, String detail, QualityRule rule, long required, long available, boolean settled) {
			this(work, detail, rule, required, available, settled, null);
		}
		HeapRefusal(String work, String detail, QualityRule rule, long required, long available, boolean settled,
			@Nullable HeapReservations.Shortage shortage) {
			this.work = work; this.detail = detail; this.rule = rule;
			this.required = required; this.available = available; this.settled = settled;
			this.shortage = shortage;
		}
		HeapRefusal settledWith(long freshAvailable) {
			return new HeapRefusal(this.work, this.detail, this.rule, this.required, freshAvailable, true, this.shortage);
		}
		Refused outcome() {
			String held = this.shortage != null && this.shortage.othersInTheWay()
				? ", " + this.shortage.heldByOthers() + " reserved by other workspaces" : "";
			return new Refused(FailureKind.NOT_ENOUGH_MEMORY, Scope.MACHINE_OR_SESSION,
				this.work + " needs " + this.required + " heap bytes; " + this.available + " available" + held + this.detail,
				null, new MemoryRequirement(this.rule, this.required, this.available, this.shortage), null, null);
		}
	}

	private static final class Run {
		private final PreparationProgressTracker tracker;
		private final BooleanSupplier cancelled;
		private final SolveControlAdapter.Controlled control;
		private volatile @Nullable HeapAllowance heap;
		private volatile Stage stage = Stage.DOMAIN;

		Run(PreparationWork work, @Nullable Consumer<FluvialPreparationProgress> progress) {
			Objects.requireNonNull(work);
			int priority = work.threadPriority();
			if (priority < Thread.MIN_PRIORITY || priority > Thread.MAX_PRIORITY) throw new IllegalArgumentException("Invalid preparation priority");
			this.cancelled = () -> {
				if (Thread.currentThread().isInterrupted() || work.cancelled()) return true;
				var held = this.heap;
				if (held != null) held.checkRevoked();
				return false;
			};
			this.tracker = new PreparationProgressTracker(progress == null ? ignored -> {} : progress, 1);
			this.control = new SolveControlAdapter(this.cancelled, this::step, this.tracker.erosionFraction()).controlled(work);
		}

		int admit() { return this.control.checkpoint(true); }
		long elapsedMillis() { return this.tracker.elapsedMillis(); }
		void step(Stage stage, double fraction) {
			this.stage = stage;
			LatticeSampler.checkCancelled(this.cancelled);
			this.tracker.update(stage, fraction);
			// Sampling can report from a worker: never acknowledge quiescence from a progress callback.
			LatticeSampler.checkCancelled(this.cancelled);
		}
	}
}
