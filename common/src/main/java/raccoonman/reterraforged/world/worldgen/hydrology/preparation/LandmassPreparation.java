package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionMetrics;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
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
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.PresetFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.FluvialStageKeys;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.PreviewPreparedInputs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalCoast;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineDiscoveryLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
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
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Scope;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.IslandPeak.Phase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeStrata;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.JoinCarry;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4LakePlacement;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochHistoryFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NetworkWorkspace;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolverColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * Resolves and computes one canonical landmass without a spawn search, a preset copy, or a store. The caller supplies a
 * stable preset and noise-registry snapshot for this instance's lifetime; neither is mutated here. Calls may run concurrently:
 * every call owns its generator context, controls and worker pools, and keeps the calling thread as its coordinator.
 * The caller's priority is restored before returning. Progress callbacks are serialized but sampling may report from a worker.
 */
public final class LandmassPreparation {
	private static final long HEADROOM = 32L << 20;
	// Primitive route/column state and the extra terminal pit verification in the existing detailed solver entry.
	private static final long RILL_WORKSPACE = 64L << 20;
	private static final int RILL_BYTES_PER_NODE = 8;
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
	private final @Nullable ArtifactFingerprint runoffPresetFingerprint;
	/** Taken once, with the settings identity computed from it; every solve of this preparation runs it. */
	private final ErosionForcing forcing;
	private final ErosionOverrides overrides;
	private final LongSupplier availableHeap;
	private final Origin origin;
	private final AdmissionCollector admission;
	private final HeapReservations reservations;
	private final Supplier<GeneratorContext> contexts;
	private final CanonicalLandmassResolver.SharedCache topology;
	private final boolean authorRills;
	private final NativeStrata.Input strata;
	private volatile @Nullable Consumer<HeightReceipt> pageSink;

	/** Opt into typed page metrics for this owner. Capture once per pool. */
	void pageMetrics(Consumer<HeightReceipt> sink) { this.pageSink = sink; }

	public LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed) {
		this(preset, noises, seed, topologyFor(preset, seed));
	}

	public LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, CanonicalLandmassResolver.SharedCache topology) {
		this(preset, noises, seed, LandmassPreparation::availableHeap,
			() -> GeneratorContext.makeUncached(preset, noises, seed, 3, 0, 2, null), topology);
	}

	/** The running world's topology follows its saved rules, including on the first visit after an upgrade. */
	public LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, boolean authorRills) {
		this(preset, noises, seed, LandmassPreparation::availableHeap,
			() -> GeneratorContext.makeUncached(preset, noises, seed, 3, 0, 2, null),
			topologyFor(preset, seed),
			AdmissionCollector.shared(), HeapReservations.shared(), ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION, authorRills, Origin.OTHER);
	}

	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap) {
		this(preset, noises, seed, availableHeap, () -> GeneratorContext.makeUncached(preset, noises, seed, 3, 0, 2, null));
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
		this(preset, noises, seed, availableHeap, contexts, forcing, overrides, false);
	}

	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		ErosionForcing forcing, ErosionOverrides overrides, boolean authorRills) {
		this(preset, noises, seed, availableHeap, contexts, forcing, overrides, authorRills, Origin.OTHER);
	}

	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		ErosionForcing forcing, ErosionOverrides overrides, boolean authorRills, Origin origin) {
		this(preset, noises, seed, availableHeap, contexts, forcing, overrides, authorRills, origin,
			strataFor(preset, seed, forcing));
	}

	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		ErosionForcing forcing, ErosionOverrides overrides, boolean authorRills, Origin origin, NativeStrata.Input strata) {
		this(preset, noises, seed, availableHeap, contexts, forcing, overrides, authorRills, origin, strata, AdmissionCollector.shared());
	}

	/** {@code admission} follows the caller, not the origin: the editor also plans Quick Hydrology, which has {@link Origin#OTHER}. */
	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		ErosionForcing forcing, ErosionOverrides overrides, boolean authorRills, Origin origin, NativeStrata.Input strata,
		AdmissionCollector admission) {
		this(preset, noises, seed, availableHeap, contexts, topologyFor(preset, seed),
			admission, HeapReservations.shared(), forcing, overrides, authorRills, origin, strata);
	}

	/** Test hook: the admission collector replaces the process-wide one. */
	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		AdmissionCollector admission) {
		this(preset, noises, seed, availableHeap, contexts, admission, Origin.OTHER);
	}

	LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		AdmissionCollector admission, Origin origin) {
		this(preset, noises, seed, availableHeap, contexts, topologyFor(preset, seed), admission,
			new HeapReservations(admission), ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION, false, origin);
	}

	private LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		CanonicalLandmassResolver.SharedCache topology) {
		this(preset, noises, seed, availableHeap, contexts, topology, AdmissionCollector.shared(), HeapReservations.shared(),
			ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION);
	}

	private LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		CanonicalLandmassResolver.SharedCache topology, AdmissionCollector admission, HeapReservations reservations,
		ErosionForcing forcing, ErosionOverrides overrides) {
		this(preset, noises, seed, availableHeap, contexts, topology, admission, reservations, forcing, overrides, false, Origin.OTHER);
	}

	private LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		CanonicalLandmassResolver.SharedCache topology, AdmissionCollector admission, HeapReservations reservations,
		ErosionForcing forcing, ErosionOverrides overrides, boolean authorRills, Origin origin) {
		this(preset, noises, seed, availableHeap, contexts, topology, admission, reservations, forcing, overrides, authorRills, origin,
			strataFor(preset, seed, forcing));
	}

	private static CanonicalLandmassResolver.SharedCache topologyFor(Preset preset, long seed) {
		return new CanonicalLandmassResolver.SharedCache(seed, IslandDomainFingerprint.from(preset), preset.rulesVersion());
	}

	private static NativeStrata.Input strataFor(Preset preset, long seed, ErosionForcing forcing) {
		// Match FluvialPreparationRequest: the no-uplift control never consumes native layers.
		return forcing == ErosionForcing.PRODUCTION ? FluvialPreparationRequest.freezeStrata(preset, seed)
			: NativeStrata.Input.defaults(seed, NativeStrata.DEFAULT_SCALE);
	}

	private LandmassPreparation(Preset preset, HolderGetter<Noise> noises, long seed, LongSupplier availableHeap, Supplier<GeneratorContext> contexts,
		CanonicalLandmassResolver.SharedCache topology, AdmissionCollector admission, HeapReservations reservations,
		ErosionForcing forcing, ErosionOverrides overrides, boolean authorRills, Origin origin, NativeStrata.Input strata) {
		this.strata = Objects.requireNonNull(strata);
		this.origin = origin;
		this.preset = Objects.requireNonNull(preset);
		this.noises = Objects.requireNonNull(noises);
		this.seed = seed;
		this.availableHeap = Objects.requireNonNull(availableHeap);
		this.admission = origin == Origin.EDITOR ? admission.outsidePlay() : admission;
		this.reservations = Objects.requireNonNull(reservations);
		this.contexts = Objects.requireNonNull(contexts);
		this.domainFingerprint = IslandDomainFingerprint.from(preset);
		this.inputFingerprint = FluvialInputFingerprint.from(preset, this.strata);
		this.forcing = Objects.requireNonNull(forcing);
		this.overrides = Objects.requireNonNull(overrides);
		var settings = preset.fluvialErosion();
		this.effectiveSettings = EffectiveFluvialSettings.resolve(settings);
		this.runoffPresetFingerprint = SolveBackends.runoffPresetFingerprint(preset, this.effectiveSettings.effective());
		this.settingsFingerprint = CanonicalSettingsFingerprint.of(settings, forcing, overrides);
		this.topology = Objects.requireNonNull(topology);
		this.authorRills = authorRills && preset.rivers().rillsEnabled;
		if (topology.seed() != seed || !topology.presetFingerprint().equals(this.domainFingerprint)) throw new IllegalArgumentException("Topology belongs to another world");
	}

	public CanonicalLandmassResolver.SharedCache topology() { return this.topology; }

	public EffectiveFluvialSettings effectiveSettings(int nodeBudget) {
		return this.effectiveSettings.withNodeBudget(nodeBudget);
	}

	ErosionForcing forcing() { return this.forcing; }

	ArtifactFingerprint settingsFingerprint() { return this.settingsFingerprint; }

	GeometryScope geometryScope(IslandDomainResolver.Request request) {
		return new GeometryScope(request, null);
	}

	GeometryScope neighborScope(IslandDomainResolver.Request request, CoastalNeighborSearch.Budget budget) {
		return new GeometryScope(request, Objects.requireNonNull(budget));
	}

	static @Nullable Refused scopedRefusal(RuntimeException failure) {
		return failure instanceof HeapRefusal refused ? refused.outcome() : null;
	}

	/**
	 * Heap for writing, checking and opening a solved island. A live solve can transfer its grant through commit.
	 */
	public static final class Readback implements AutoCloseable {
		private final HeapReservations account;
		private final HeapReservations.Reservation held;
		private final LongSupplier availableHeap;
		private final AdmissionCollector collector;
		private final Runnable releaseCaches;
		private long admittedBytes;

		private Readback(HeapReservations account, LongSupplier availableHeap, AdmissionCollector collector, Runnable releaseCaches) {
			this(account, account.open(Origin.OTHER), 0L, availableHeap, collector, releaseCaches);
		}

		Readback(HeapReservations account, HeapReservations.Reservation held, long scratch, LongSupplier availableHeap,
			AdmissionCollector collector, Runnable releaseCaches) {
			this.account = account;
			this.held = held;
			this.admittedBytes = scratch;
			this.availableHeap = availableHeap;
			this.collector = collector;
			this.releaseCaches = releaseCaches;
		}

		/** What the account counts for it: nothing below {@link HeapReservations#FLOOR_BYTES}. */
		public long bytes() { return this.held.bytes(); }

		/**
		 * Makes sure of this many bytes in all, for a step whose need was not known before. It asks once and does not wait for the
		 * memory of others.
		 *
		 * @throws HeapReservations.Shortage they are not there; what was admitted before stays
		 */
		public void atLeast(long bytes) {
			// The entry is durable. Only the opening workspace remains in this grant.
			if (this.held.bytes() > this.admittedBytes) this.held.producer(this.admittedBytes, 0L, 0L);
			if (bytes > this.admittedBytes) this.admit(bytes, this.releaseCaches, () -> false);
		}

		private void admit(long bytes, Runnable release, BooleanSupplier cancelled) {
			var baseline = this.account.snapshot();
			long margin = readbackMarginBytes(bytes);
			try {
				this.held.admitSolve(bytes, bytes, 0L, margin, Math.max(0, this.availableHeap.getAsLong()), baseline);
			} catch (HeapReservations.Shortage denied) {
				// Drop reconstructible tiles before the existing collector reads free heap again.
				release.run();
				if (denied.othersInTheWay()) throw denied;
				baseline = this.account.snapshot();
				var fresh = this.collector.reread(this.availableHeap, denied.required(), cancelled);
				this.held.admitSolve(bytes, bytes, 0L, margin, fresh.available(), baseline);
			}
			this.admittedBytes = bytes;
		}

		@Override
		public void close() { this.held.close(); }
	}

	/** Asks once and does not wait. */
	public static Readback reserveReadback(HeapReservations account, long bytes, LongSupplier availableHeap, AdmissionCollector collector,
		Runnable releaseCaches) {
		var room = new Readback(account, availableHeap, collector, releaseCaches);
		return admitted(room, bytes, releaseCaches, () -> false);
	}

	private static Readback admitted(Readback room, long bytes, Runnable release, BooleanSupplier cancelled) {
		try {
			room.admit(bytes, release, cancelled);
			return room;
		} catch (RuntimeException | Error failure) {
			room.close();
			throw failure;
		}
	}

	/**
	 * Small workspaces count against the allowance. As in publication, leave room at the idle gate, which stops at equality even before
	 * the first array is allocated.
	 */
	private static long readbackMarginBytes(long bytes) { return bytes < HeapReservations.FLOOR_BYTES ? Math.addExact(bytes, 1L) : 1L; }

	/**
	 * The same for an island that was solved in play. A refusal throws the solved island away, so a shortage is first waited out, without
	 * the computation slot and for as long as a solve waits for its own growth.
	 *
	 * @param waiter see {@link PreparationWork#waiter}
	 * @throws HeapReservations.Shortage the last one, when the time is over
	 */
	public static Readback reserveReadback(HeapReservations account, long bytes, LongSupplier availableHeap, AdmissionCollector collector,
		Runnable releaseCaches, BooleanSupplier cancelled, Supplier<MemoryWaiter> waiter) {
		HeapReservations.Shortage latest;
		try {
			return admitted(new Readback(account, availableHeap, collector, releaseCaches), bytes, releaseCaches, cancelled);
		} catch (HeapReservations.Shortage denied) {
			if (!collector.inPlay()) throw denied;
			latest = denied;
		}
		long begun = System.nanoTime();
		BooleanSupplier over = () -> collector.patienceNanos(waiter.get(), account.vacant(), System.nanoTime() - begun) <= 0L
			|| Thread.currentThread().isInterrupted();
		MemoryNeed need = latest.need();
		Runnable wait = () -> {
			do {
				LatticeSampler.checkCancelled(cancelled);
				if (waiter.get().waits()) account.askForRoom();
				LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
			} while (!account.fits(need) && !over.getAsBoolean());
		};
		while (!over.getAsBoolean()) {
			if (Thread.currentThread() instanceof AdmissionCollector.GraphCoordinator coordinator) coordinator.awaitCollection(wait);
			else wait.run();
			try {
				return admitted(new Readback(account, availableHeap, collector, releaseCaches), bytes, () -> {}, cancelled);
			} catch (HeapReservations.Shortage denied) {
				latest = denied;
			}
		}
		var room = new Readback(account, availableHeap, collector, releaseCaches);
		var held = room.held;
		try {
			long only = held.onlyOne();
			if (only < 0L) throw latest;
			var round = collector.collectForPlayer(availableHeap, account.freeBytesFor(latest.need()), account.heapLimitBytes(),
				() -> cancelled.getAsBoolean() ? MemoryWaiter.STOPPED : waiter.get());
			LatticeSampler.checkCancelled(cancelled);
			if (round == null) throw latest;
			try {
				held.admitSolve(bytes, bytes, 0L, readbackMarginBytes(bytes), round.available(), account.snapshot());
				room.admittedBytes = bytes;
				return room;
			} catch (HeapReservations.Shortage again) {
				throw held.onlyOneSince(only) ? account.refusedAfter(round, again, held.bytes()) : again;
			}
		} catch (RuntimeException | Error failure) {
			held.close();
			throw failure;
		}
	}

	/**
	 * Each geometry reservation opens with its own reading. Growth also checks the shared account's
	 * current heap projection. Inside the region build lock these checks only refuse; {@link #admitted} catches the refusal
	 * after that lock is released, asks the shared collector and retries once when the fresh figure covers it.
	 */
	final class GeometryScope {
		private final CanonicalLandmassResolver.Scope scope;
		private final IslandDomainResolver.Request request;
		private record Reading(long heap, HeapReservations.Snapshot reservations, long topology) {}

		// The live projection sees all published topology. Only the part already present
		// at the fixed reading can also be omitted from the original budget check.
		private record Demand(long workspace, long retained) {
			long required(Reading reading) {
				return Math.addExact(HEADROOM + GEOMETRY_HEADROOM,
					Math.addExact(this.workspace, Math.max(0, this.retained - reading.topology())));
			}
		}

		private Reading reading;
		private boolean collected;
		private Demand demand;
		private HeapReservations.Reservation reservation;
		private final @Nullable CoastalNeighborSearch.Budget searchBudget;
		private long searchWorkspace;

		private GeometryScope(IslandDomainResolver.Request request, @Nullable CoastalNeighborSearch.Budget searchBudget) {
			this.request = request;
			this.searchBudget = searchBudget;
			this.scope = topology.resolver().scope(request, topology, this::require, searchBudget == null);
		}

		CanonicalLandmassResolver.Scope scope() { return this.scope; }

		/** Both editor entry points already have the chosen island's complete ownership field. */
		Planning plan(HydrologyDomainDescriptor descriptor, Named rule, ComputationProfile profile, boolean required) {
			var preparation = LandmassPreparation.this;
			if (profile.isFast() || preparation.forcing != ErosionForcing.PRODUCTION) {
				return preparation.plan(descriptor, rule, profile);
			}
			// Coastal ranking already holds this scope's reservation and meters the terrain sampler.
			if (this.searchBudget != null) return preparation.plan(descriptor, rule, profile, this);
			try {
				return admitted(() -> preparation.plan(descriptor, rule, profile, this), true);
			} catch (HeapRefusal refused) {
				if (required) throw refused;
				return refused.outcome();
			}
		}

		<T> T search(Supplier<T> attempt) { return this.reservedAttempt(attempt, false, null); }

		private PreparationLattice checkGrowth(HydrologyDomainDescriptor descriptor, HydrologyBounds seeds,
			PreparationLattice lattice, int budget) throws FluvialPreparationRefusedException {
			var growth = LatticeGrowth.canonical(lattice, budget, true);
			if (!growth.needsBorderCheck()) return lattice;
			this.ensureReservation();
			var geometry = new LandmassOwnership(descriptor, this.request.sampler(), this.request.cancelled(), null, topology);
			long retained = topology.retainedBytes();
			geometry.prepare(bytes -> this.require(retained + bytes));
			return growth.checkBorder(geometry, seeds, this.request.sampler(), this.request.cancelled());
		}

		void searchWorkspace(long bytes) {
			this.searchWorkspace = bytes;
			this.require(LandmassPreparation.this.topology.retainedBytes() + CanonicalLandmassResolver.SCOPE_MEMO_BYTES);
		}

		<T> T admitted(Supplier<T> attempt) { return this.admitted(attempt, false); }

		private <T> T admitted(Supplier<T> attempt, boolean planning) {
			try {
				return this.reservedAttempt(attempt, planning, null);
			} catch (HeapRefusal refused) {
				if (refused.settled) throw refused;
				return this.reservedAttempt(attempt, planning, refused);
			}
		}

		private void ensureReservation() {
			if (this.reservation != null) return;
			this.reservation = reservations.open(origin);
			this.readHeap();
		}

		private long readHeap() {
			var baseline = reservations.snapshot();
			long retained = topology.retainedBytes();
			this.reading = new Reading(Math.max(0L, availableHeap.getAsLong()), baseline, retained);
			return this.reading.heap();
		}

		private <T> T reservedAttempt(Supplier<T> attempt, boolean planning, @Nullable HeapRefusal retry) {
			try {
				if (retry == null) {
					this.collected = false;
					// Discovery takes its place before a flood. Planning can use the completed
					// ownership alone, so open only for a cache miss or a border check.
					if (!planning) this.ensureReservation();
					return attempt.get();
				}
				this.reservation = reservations.open(origin);
				var measured = admission.measure(this::readHeap, retry.required, false);
				// The failed attempt may itself have published completed regions.
				this.collected = measured.collectionRequested();
				long required = this.demand.required(this.reading);
				if (required > this.reading.heap()) this.check(required, this.demand.workspace());
				return attempt.get();
			} finally {
				if (this.reservation != null) {
					this.reservation.close();
					this.reservation = null;
				}
			}
		}

		private void require(long bytes) {
			this.ensureReservation();
			long retained = Math.min(bytes, topology.retainedBytes());
			long workspace = Math.addExact(this.searchWorkspace, bytes - retained);
			this.demand = new Demand(workspace, retained);
			long required = this.demand.required(this.reading);
			if (this.searchBudget != null) this.searchBudget.workspace(required - HEADROOM - GEOMETRY_HEADROOM);
			this.check(required, workspace);
		}

		private void check(long required, long workspace) {
			try {
				reservations.checkDiscovery(this.reservation, required, workspace, HEADROOM + GEOMETRY_HEADROOM,
					this.reading.heap(), this.reading.reservations(), origin, this.collected);
			} catch (HeapReservations.Shortage shortage) {
				throw refusal(shortage);
			}
		}

		HeapRefusal refusal(HeapReservations.Shortage shortage) {
			var decision = Objects.requireNonNull(shortage.discovery);
			var failure = new HeapRefusal("Geodesic discovery", " (resolution is quality-independent)",
				new Named(LandmassPreparation.this.preset.fluvialErosion().quality), decision.requested(),
				Math.max(0L, Math.min(decision.free(), shortage.available())), false, shortage);
			failure.collectionRequested = decision.forecast().collected();
			if (origin == Origin.EDITOR) failure.discovery = decision.forecast();
			return failure;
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

	/** Canonical refusal kinds, including limits that share a display projection in the editor. */
	public enum FailureKind {
		MODE_OFF, NO_LAND_NEAR_SPAWN, NO_COASTAL_BASIN, LAND_EXCLUDED, NOT_ENOUGH_MEMORY,
		UNSUPPORTED_TERRAIN_TYPES, TOO_MANY_RIVER_MAPS, OCEAN_GUARD_BAND_UNPROVED, ISLAND_NOT_ENCLOSED,
		SPAWN_NOT_ON_LAND, SPAWN_NOT_ON_ISLAND, TOO_LARGE, TOO_LARGE_FOR_BUDGET, FINE_DISCOVERY_LIMIT, FULL_MODE_TOO_LARGE,
		ADAPTIVE_SUPPORT_UNCERTIFIED
	}

	/** A lossless structured projection of the existing preparation refusal, not a parsed diagnostic message. */
	public record PreparationRefusal(FluvialPreparationRefusedException.Kind kind, Scope scope,
		@Nullable FluvialPreparationRefusedException.Border border,
		@Nullable FluvialPreparationRefusedException.GuardBand guardBand,
		@Nullable FluvialPreparationRefusedException.Memory memory, int excludedNodes, @Nullable String coreReason,
		@Nullable FluvialPreparationRefusedException.SpawnIsland spawnIsland, boolean reproducibleAdaptiveFailure) {}

	/**
	 * availableBytes is the call's heap allowance when it refused: the fresh reading after the shared admission collection
	 * (see {@link AdmissionCollector}), reusable after discarded candidate arrays become unreachable. need is the whole need of the
	 * refused step, for a verdict on whether it can ever fit.
	 */
	public record MemoryRequirement(QualityRule rule, long requiredBytes, long availableBytes, @Nullable HeapReservations.Shortage shortage,
		MemoryNeed need) {
		public MemoryRequirement(QualityRule rule, long requiredBytes, long availableBytes) {
			this(rule, requiredBytes, availableBytes, null, new MemoryNeed(requiredBytes, true, false));
		}
	}
	/** Known LAND seed bounds supplied to coverage planning, before ownership-ring padding. */
	public record BudgetLimit(QualityRule rule, HydrologyBounds samplingBounds, int maximumSpacing) {}
	public record FineDiscoveryLimit(CanonicalLandmassResolver.IncompleteReason reason,
		CanonicalLandmassResolver.Limits limits, int x, int z) {}

	/** Preparation scope controls the editor. Exploration can commit reproducible refusals as legacy rivers. */
	public record Refused(FailureKind kind, Scope scope, String message, @Nullable PreparationRefusal preparation,
		@Nullable MemoryRequirement memory, @Nullable CanonicalLandmassResolver.Limits identityLimits,
		@Nullable BudgetLimit budget, @Nullable FineDiscoveryLimit fineDiscovery) implements Resolution, Planning, Computation {
		public Refused(FailureKind kind, Scope scope, String message, @Nullable PreparationRefusal preparation,
			@Nullable MemoryRequirement memory, @Nullable CanonicalLandmassResolver.Limits identityLimits, @Nullable BudgetLimit budget) {
			this(kind, scope, message, preparation, memory, identityLimits, budget, null);
		}
		public boolean reproducible() {
			return this.scope == Scope.WORLD || switch (this.kind) {
				case FULL_MODE_TOO_LARGE, TOO_LARGE_FOR_BUDGET, NO_COASTAL_BASIN, LAND_EXCLUDED,
					ISLAND_NOT_ENCLOSED, OCEAN_GUARD_BAND_UNPROVED -> true;
				case ADAPTIVE_SUPPORT_UNCERTIFIED -> this.preparation != null && this.preparation.reproducibleAdaptiveFailure();
				default -> false;
			};
		}

		static Refused of(FluvialPreparationRefusedException failure) {
			return of(failure, failure.scope());
		}
		static Refused of(FluvialPreparationRefusedException failure, Scope scope) {
			var detail = new PreparationRefusal(failure.kind(), scope, failure.border(), failure.guardBand(),
				failure.memory(), failure.excludedNodes(), failure.coreReason(), failure.spawnIsland(), false);
			return new Refused(FailureKind.valueOf(failure.kind().name()), scope, failure.getMessage(), detail, null, null, null);
		}
		/**
		 * Review B M1 and its delta md3: every reason at the fixed production limits is a property of the world, and land over them
		 * has one refusal, as the runtime's one refused plan: which limit a resolve meets first depends on its start and on what
		 * earlier queries remembered. The fine discovery's reason and place stay as a diagnostic; test limits keep their own kind.
		 */
		static Refused of(FineDiscoveryLimitException failure) {
			var detail = new FineDiscoveryLimit(failure.reason(), failure.limits(), failure.x(), failure.z());
			if (failure.limits().fixed()) return overLimit(failure.limits(), detail);
			return new Refused(FailureKind.FINE_DISCOVERY_LIMIT, Scope.MACHINE_OR_SESSION, failure.getMessage(), null, null, null, null, detail);
		}

		static Refused of(LandmassLimitException failure) {
			if (failure.limits().fixed()) return overLimit(failure.limits(), null);
			return new Refused(FailureKind.TOO_LARGE, Scope.WORLD, failure.getMessage(), null, null, failure.limits(), null);
		}

		private static Refused overLimit(CanonicalLandmassResolver.Limits limits, @Nullable FineDiscoveryLimit detail) {
			return new Refused(FailureKind.TOO_LARGE, Scope.WORLD, overLimitMessage(limits), null, null, limits, null, detail);
		}
	}

	/**
	 * An initial estimate from identity seeds, not a coverage verdict. Actual attached-islet discovery and fine flooding may
	 * enlarge the box or require a coarser candidate. requiredHeapBytes covers the whole node cap plus the estimated initial
	 * geometry workspace; compute preflights actual geometry and arrays instead. This is not a heap reservation or a formal
	 * worst-case bound on FineLandComponents' transient search sets/queue, which the geometry callbacks do not account for.
	 */
	/** The one refusal of land over the fixed production identity limits, in the editor and in the world. */
	public static final String OVER_LIMIT_MESSAGE = overLimitMessage(CanonicalLandmassResolver.Limits.PRODUCTION);

	public static String overLimitMessage(CanonicalLandmassResolver.Limits limits) {
		return "Land beyond the fixed identity limits (" + limits + ") keeps RTF's own rivers";
	}

	private record GrowthProof(ArtifactKey ownership, int budget) {}

	public static final class Plan implements Planning {
		private final HydrologyDomainDescriptor descriptor;
		private final QualityRule rule;
		private final ComputationProfile profile;
		private final HydrologyBounds identityBounds;
		private final PreparationLattice initialLattice, coverageLattice;
		private final @Nullable GrowthProof rejectedGrowth;
		private final ArtifactFingerprint inputFingerprint;
		private final ArtifactFingerprint settingsFingerprint;
		private final long geometryHeapBytes;
		private final boolean authorRills;

		private Plan(HydrologyDomainDescriptor descriptor, QualityRule rule, ComputationProfile profile,
			HydrologyBounds identityBounds, PreparationLattice initialLattice, PreparationLattice coverageLattice, ArtifactFingerprint inputFingerprint,
			ArtifactFingerprint settingsFingerprint, boolean authorRills, @Nullable GrowthProof rejectedGrowth) {
			this.authorRills = authorRills;
			this.rejectedGrowth = rejectedGrowth;
			this.descriptor = descriptor;
			this.rule = rule;
			this.profile = profile;
			this.identityBounds = identityBounds;
			this.initialLattice = initialLattice;
			this.coverageLattice = coverageLattice;
			this.inputFingerprint = inputFingerprint;
			this.settingsFingerprint = settingsFingerprint;
			long identityNodes = descriptor.coarseLandMask().length;
			this.geometryHeapBytes = GEOMETRY_HEADROOM + identityNodes * BYTES_PER_IDENTITY_NODE
				+ estimatedSeedTileBytes(descriptor.canonicalKind().orElseThrow(), identityBounds, identityNodes);
		}

		public HydrologyDomainDescriptor descriptor() { return this.descriptor; }
		public QualityRule rule() { return this.rule; }
		public ComputationProfile profile() { return this.profile; }
		public HydrologyBounds identityBounds() { return this.identityBounds; }
		public PreparationLattice initialLattice() { return this.initialLattice; }
		/** The resolved frame for forecasts. The identity estimate still keys preview reuse. */
		PreparationLattice coverageLattice() { return this.coverageLattice; }
		PreparationLattice maximumLattice() {
			return LatticeGrowth.canonical(this.coverageLattice, this.rule.nodeBudget(), true).maximumFrame();
		}

		NativeAdaptiveDrainage.Limits nativeLimits(PreparationLattice lattice, long columns, int budget) {
			boolean balanced = this.rule instanceof Named named && named.quality() == FluvialQuality.BALANCED
				&& budget == named.nodeBudget();
			// Preserve original page sizing. Later refinements have separate admissions.
			int initial = balanced ? 18 << 20 : budget;
			long evaluations = balanced ? Math.ceilDiv(382_132_496L * 6, 5) : NativeAdaptiveDrainage.DEFAULT_EPOCH_COLUMNS;
			return NativeAdaptivePreparation.limits(lattice, columns, budget >= FluvialQuality.DETAILED.nodeBudget(), initial, evaluations);
		}
		/** This tests only the initial estimate. False does not mean unowned and must not suppress a computation. */
		public boolean initialEstimateContainsBlock(int x, int z) { return contains(this.initialLattice, x, z); }
		public long requiredHeapBytes() { return this.heapBytes(this.rule.nodeBudget()); }
		public long initialHeapBytes() {
			// Actual arrays are admitted separately after geometry preparation. Do not charge the
			// initial geometry check for a finer solve already ruled out by the resolved border.
			return this.heapBytes(Math.min(this.initialLattice.nodes(), this.coverageLattice.nodes()));
		}

		/** Peak payload while both old and new ground arrays are live, including the subsequent solve. */
		public long growthHeapBytes(PreparationLattice current, PreparationLattice next) {
			return outsideHeapBytes() + arrayHeapBytes(current, next) + this.heldRills(next.nodes());
		}

		long heapBytes(int nodes) {
			return outsideHeapBytes() + coarseBytes(nodes) + this.heldRills(nodes);
		}

		/** Heap bytes beside the solver: the geometry of the landmass and the allowance for small allocations. */
		long outsideHeapBytes() { return HEADROOM + this.geometryHeapBytes; }

		long coarseBytes(int nodes) { return SolveBackends.coarseBytes(nodes, this.profile.isFast()); }

		private long arrayHeapBytes(PreparationLattice current, PreparationLattice next) {
			return Math.max(coarseBytes(next.nodes()), 13L * (current.nodes() + (long) next.nodes()));
		}

		/** Heap bytes of the rill planner, which runs when the solve is over. */
		long rillWorkspace(int nodes) { return this.authorRills ? RILL_WORKSPACE + (long) nodes * RILL_BYTES_PER_NODE : 0L; }

		/** The same with what these regions leave empty behind its two columns. */
		long rillWorkspace(int nodes, HeapRegions regions) {
			return this.authorRills ? rillWorkspace(nodes) + 2 * regions.end((long) Integer.BYTES * nodes) : 0L;
		}

		/** The part of it that a solve holds from its start, because its arrays leave less than that when the planner runs. */
		long heldRills(int nodes) { return Math.max(0L, this.rillWorkspace(nodes) - SolveBackends.freeForRills(nodes, this.profile.isFast())); }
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
		List<GeodesicOwnership> geometryArtifacts, SubgridStats subgrid, @Nullable RillPlan rills) implements Computation {
		public Computed(HydrologyDomainDescriptor descriptor, PreparationLattice lattice, PreparedOwnership ownership,
			HydrologyResult coreResult, ArtifactFingerprint inputContentHash, long[] riverContinents, int landNodes,
			int unitsPerNormalized, float seaLevel, int growthSteps, int samplingAttempts, Timings timings,
			List<GeodesicOwnership> geometryArtifacts, SubgridStats subgrid) {
			this(descriptor, lattice, ownership, coreResult, inputContentHash, riverContinents, landNodes, unitsPerNormalized, seaLevel,
				growthSteps, samplingAttempts, timings, geometryArtifacts, subgrid, null);
		}
		public Computed { riverContinents = riverContinents.clone(); geometryArtifacts = List.copyOf(geometryArtifacts); }
		@Override public long[] riverContinents() { return this.riverContinents.clone(); }
		long memberBytes() {
			long mask = BlockCompositionAssembly.Lease.array(8L * this.descriptor.coarseLandMaskView().remaining());
			return Math.addExact(16L << 10, Math.addExact(mask + this.descriptor.coastalBytes(),
				8L * this.riverContinents.length + 4096L * this.geometryArtifacts.size()));
		}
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
					this.topology.limits(), point.getX(), point.getZ()));
			};
		} catch (LandmassLimitException refused) {
			return worldLimit(refused);
		} catch (FineDiscoveryLimitException incomplete) {
			return Refused.of(incomplete);
		} catch (HeapRefusal refused) {
			return refused.report(run.stage, null, RefusalLog.discovery(point, refused.reservedByOthers()));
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
		return this.plan(descriptor, rule, ComputationProfile.STANDARD);
	}

	public Planning plan(HydrologyDomainDescriptor descriptor, QualityRule rule, ComputationProfile profile) {
		return plan(descriptor, rule, profile, null);
	}

	private Planning plan(HydrologyDomainDescriptor descriptor, QualityRule rule, ComputationProfile profile,
		@Nullable GeometryScope resolved) {
		Objects.requireNonNull(rule);
		if (!profile.supported()) throw new IllegalArgumentException("Unsupported landmass computation profile: " + profile);
		this.requireSnapshot();
		HydrologyBounds identity = this.requireDescriptor(descriptor);
		if (!this.enabled()) return modeOff();
		try {
			requireWorldExtent(identity);
			HydrologyBounds seeds = identity;
			GeodesicOwnership ownership = null;
			if (resolved != null) {
				ownership = resolved.scope.ownershipForDescriptor(descriptor);
				// The editor needs the effective profile before forecasting the spawn island's heap.
				if (!profile.isFast() && requiresQuick(ownership.region(), resolved.request.cancelled())) {
					return this.plan(descriptor, rule, ComputationProfile.FAST, resolved);
				}
				seeds = LandmassOwnership.geodesicSeedBounds(descriptor, identity, ownership,
					() -> LatticeSampler.checkCancelled(resolved.request.cancelled()));
			}
			int budget = this.budget(rule);
			PreparationLattice initial = null;
			GrowthProof rejectedGrowth = null;
			for (int spacing : spacings(rule)) {
				if (initial == null) {
					initial = coverageCandidate(identity, budget, spacing);
					if (initial == null) continue;
					this.checkCensus(profile, initial);
				}
				var lattice = resolved == null ? initial : coverageCandidate(seeds, budget, spacing);
				if (lattice == null) continue;
				if (resolved != null) {
					this.checkCensus(profile, lattice);
					try {
						var checked = resolved.checkGrowth(descriptor, seeds, lattice, budget);
						if (checked != lattice) this.checkCensus(profile, checked);
						lattice = checked;
					} catch (LatticeGrowth.BudgetExceeded exceeded) {
						rejectedGrowth = new GrowthProof(ownership.key(), budget);
						continue;
					}
				}
				return new Plan(descriptor, rule, profile, identity, initial, lattice,
					this.inputFingerprint, this.settingsFingerprint, this.authorRills, rejectedGrowth);
			}
			return budgetRefusal(seeds, rule, profile);
		} catch (FluvialPreparationRefusedException refused) {
			return Refused.of(refused);
		} catch (FineDiscoveryLimitException incomplete) {
			return Refused.of(incomplete);
		} catch (LandmassLimitException refused) {
			return worldLimit(refused);
		}
	}

	private static boolean requiresQuick(GeodesicLandRegion region, BooleanSupplier cancelled) {
		return CanonicalCoast.exceedsFloodLimit(region, CanonicalLandmassResolver.Limits.BEFORE_LARGE_LANDMASSES.maxFineRegionNodes(), cancelled);
	}

	private void checkCensus(ComputationProfile profile, PreparationLattice lattice) throws FluvialPreparationRefusedException {
		if (!profile.isFast() && this.forcing == ErosionForcing.PRODUCTION) NativeAdaptivePreparation.censusColumns(lattice);
	}

	FullModeMemoryForecast.Input memoryInput(Plan plan, int workers, FullModeMemoryForecast.Placement placement, HeapRegions regions) {
		var lattice = plan.coverageLattice();
		long columns = (lattice.maxX() - (long) lattice.originX() + 1) * (lattice.maxZ() - (long) lattice.originZ() + 1);
		return new FullModeMemoryForecast.Input(plan, columns, workers, Math.min(workers, HydrologyWorkers.capacity()), this.origin,
			this.effectiveSettings(plan.rule.nodeBudget()).effective(), this.forcing, this.overrides,
			plan.authorRills, plan.rillWorkspace(lattice.nodes()), placement, regions);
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
		return computeForPublication(plan, work, progress, reuse, reservations, null);
	}

	Computation computeForPublication(Plan plan, PreparationWork work, @Nullable Consumer<FluvialPreparationProgress> progress,
		@Nullable PreparedInputReuse reuse, Consumer<HeapAllowance> recipient) {
		return computeForPublication(plan, work, progress, reuse, this.reservations, recipient);
	}

	private Computation computeForPublication(Plan plan, PreparationWork work, @Nullable Consumer<FluvialPreparationProgress> progress,
		@Nullable PreparedInputReuse reuse, HeapReservations reservations, @Nullable Consumer<HeapAllowance> recipient) {
		Objects.requireNonNull(plan);
		this.requireSnapshot();
		this.requireDescriptor(plan.descriptor);
		if (!this.inputFingerprint.equals(plan.inputFingerprint) || !this.settingsFingerprint.equals(plan.settingsFingerprint)) {
			throw new IllegalArgumentException("Landmass plan belongs to different terrain or fluvial settings");
		}
		if (this.authorRills != plan.authorRills) {
			throw new IllegalArgumentException("Landmass plan belongs to a different rill profile");
		}
		var run = new Run(work, progress);
		Thread caller = Thread.currentThread();
		int callerPriority = caller.getPriority();
		try {
			caller.setPriority(work.threadPriority());
			AdmissionCollector.Reading reading;
			try {
				return this.computeOnce(plan, run, work, reuse, reservations, recipient);
			} catch (HeapRefusal refused) {
				if (run.cancelled.getAsBoolean()) return new Cancelled(run.stage);
				if (refused.settled) return refused.report(run, plan, work);
				// Geometry and row callbacks can refuse under a shared lock. Only the
				// unwound coordinator may collect and retry the preparation.
				try (var ignored = run.log.waiting()) {
					reading = this.origin == Origin.OTHER && reservations.observesReclamation()
						? this.admission.collectForAdmission(this.availableHeap, refused.required, run.cancelled)
						: this.admission.measure(this.availableHeap, refused.required, false);
				}
				if (run.cancelled.getAsBoolean()) return new Cancelled(run.stage);
				if (refused.required > reading.available()) return refused.settledWith(reading.available()).after(reading).report(run, plan, work);
			}
			try {
				return this.computeOnce(plan, run, work, reuse, reservations, recipient);
			} catch (HeapRefusal refused) {
				return run.cancelled.getAsBoolean() ? new Cancelled(run.stage) : refused.after(reading).report(run, plan, work);
			}
		} finally {
			caller.setPriority(callerPriority);
		}
	}

	private Computation computeOnce(Plan plan, Run run, PreparationWork work, @Nullable PreparedInputReuse reuse,
		HeapReservations reservations, @Nullable Consumer<HeapAllowance> recipient) {
		boolean fast = plan.profile.isFast();
		GeneratorContext context = null;
		HydrologyScheduler scheduler = null;
		HeapAllowance heap = null;
		try (var cleanup = new ReadyLeases.Cleanup()) {
			int workers = run.admit();
			if (!this.enabled()) return modeOff();
			run.step(Stage.LATTICE, 0.0);
			// During exploration a typed refusal asks the scheduler for Quick, also on a restored region.
			boolean full = !fast && this.forcing == ErosionForcing.PRODUCTION;
			var known = full ? this.topology.cachedRegionAt(plan.descriptor.canonicalAnchorX(), plan.descriptor.canonicalAnchorZ()) : null;
			if (known != null && requiresQuick(known, run.cancelled)) throw FluvialPreparationRefusedException.fullModeTooLarge();
			heap = run.heap = new HeapAllowance(plan, reservations, run.log);
			heap.cancelled = run.cancelled;
			heap.placeWanted = () -> work.checkpoint(false) == 0;
			heap.waiter = () -> {
				var asking = work.waiter();
				// A step of a landmass asked for by hand does not wait in a place that something more urgent wants.
				return asking == MemoryWaiter.REQUEST && work.checkpoint(false) == 0 ? MemoryWaiter.STOPPED : asking;
			};
			cleanup.add(() -> { if (run.heap != null) run.heap.close(); });
			run.control.regions = heap.regions;
			run.control.workspace = heap::liveWorkspace;
			run.control.indexWorkspace = heap::liveIndex;
			// Background work should not wait for collection just to learn that its first routing cannot fit.
			boolean background = work.background();
			if (!background) heap.admitLattice(plan.initialHeapBytes());
			context = this.context();
			cleanup.first(context::close);
			if (full) {
				var input = this.memoryInput(plan, workers, FullModeMemoryForecast.Placement.from(context), heap.regions);
				heap.placement = input.placement();
				if (this.origin == Origin.OTHER) heap.planSurvey(input, work);
				else heap.planPages(FullModeMemoryForecast.MODEL.estimate(input).bytes());
			} else if (fast && background) {
				heap.requireRouting(FullModeMemoryForecast.MODEL.estimate(
					this.memoryInput(plan, workers, FullModeMemoryForecast.Placement.from(context), heap.regions)), work);
			}
			if (background) heap.admitLattice(plan.initialHeapBytes());
			var geometry = new LandmassOwnership(plan.descriptor, TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()),
				run.cancelled, run.control, this.topology);
			geometry.prepare(heap::geometry);
			if (full && known == null && requiresQuick(geometry.geometryArtifacts().getFirst().region(), run.cancelled)) {
				throw FluvialPreparationRefusedException.fullModeTooLarge();
			}
			requireWorldExtent(geometry.seedBounds());
			scheduler = new HydrologyScheduler(new HydrologyScheduler.Config("RTF-Landmass", 1, workers, 4, work.threadPriority()));
			cleanup.first(scheduler::closeAndAwait);
			run.step(Stage.LATTICE, 1.0);
			long sampleStart = System.nanoTime();
			PreparedInputRequest request = reuse == null ? null
				: new PreparedInputRequest(plan.descriptor, this.inputFingerprint, this.noises, plan.rule, this.budget(plan.rule));
			PreparedInput restored = reuse == null ? null : restorePreparedInput(reuse, request, run, geometry, heap);
			var settings = this.effectiveSettings(plan.rule.nodeBudget()).effective();
			var frames = fast ? TerrainBlockSource.Options.NONE
				: TerrainBlockSource.Options.configured(this.seed, this.inputFingerprint, reservations, this.availableHeap)
					.withPointCancellation(run.cancelled);
			if (full) {
				heap.openHeights(context.generator.getHeightmap().levels().worldHeight, frames, settings.round6().landscapeAge());
			}
			SampleAttempt attempt;
			if (restored == null) {
				attempt = this.sample(plan, context, scheduler, run, geometry, heap);
			} else {
				run.tracker.planned(List.of(restored.lattice()));
				run.tracker.island(0, restored.lattice());
				run.step(Stage.SAMPLING, 1.0);
				attempt = restored.attempt();
			}
			geometry.landBits().releaseHeights();
			if (attempt == null) return budgetRefusal(geometry.seedBounds(), plan.rule, plan.profile);
			long sampleMillis = millisSince(sampleStart);
			var lattice = attempt.completed.lattice();
			var sampled = attempt.completed.sampled();
			if (fast && (!lattice.enclosed() || sampled.boundaryMode() != HydrologyInput.BoundaryMode.OWNED_DIVIDE)) {
				return Refused.of(new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.ISLAND_NOT_ENCLOSED,
					"FAST hydrology requires an enclosed owned-divide lattice"), Scope.MACHINE_OR_SESSION);
			}
			heap.sampled(lattice, geometry);
			run.control.check();
			if (heap.planPagesAgain()) {
				heap.openHeights(context.generator.getHeightmap().levels().worldHeight, frames, settings.round6().landscapeAge());
			}
			var sampledInputHash = SampledInputFingerprint.of(lattice, sampled, run.cancelled);
			if (reuse != null && restored == null) {
				try {
					reuse.sampled(request, PreparedInput.of(attempt, geometry));
				} catch (IOException cacheFailure) {
					// Persistence belongs to the caller and cannot affect a successful sample.
				}
			}
			if (reuse instanceof PreviewPreparedInputs previewInputs) {
				run.control.baseFlow = (source, solve) -> previewInputs.baseFlow(request, sampledInputHash, settings,
					source.ownershipFingerprint(), solve);
			}
			int solverSeed = FluvialInputFingerprint.solverSeed(this.seed, settings.evolutionSeed());
			long solveStart = System.nanoTime();
			var backend = SolveBackends.cpu(workers);
			if (heap.heights != null) {
				heap.census = heap.heights.census(attempt.completed);
				frames = frames.withPages(heap.census.access());
			}
			HydrologyResult solved;
			RillPlan rills = null;
			var preview = work.previewFlow();
			FlowRouting previewRouting = null;
			int budget = this.budget(plan.rule);
			var runoffProfile = settings.runoffProfile();
			long climateWorkspace = runoffProfile == RunoffProfile.LEGACY ? 0L : NativeAdaptivePreparation.climateWorkspace(lattice);
			heap.adaptive(climateWorkspace);
			HeapAllowance allowance = heap;
			run.control.rivers = allowance;
			if (fast) run.control.fastStack = allowance.fastGrants(lattice.nodes());
			NativeAdaptivePreparation adaptive = !fast && this.forcing == ErosionForcing.PRODUCTION
				? new NativeAdaptivePreparation(context, plan.descriptor, geometry.adaptiveScope(), lattice, sampled,
					plan.nativeLimits(lattice, NativeAdaptivePreparation.censusColumns(lattice), budget), this.seed,
					this.runoffPresetFingerprint == null ? ArtifactFingerprint.parse(PresetFingerprints.forAdmission(this.preset))
						: this.runoffPresetFingerprint, bytes -> allowance.adaptive(Math.addExact(climateWorkspace, bytes)),
					allowance.graphAdmission(lattice, run.cancelled), plan.heldRills(lattice.nodes()), frames.scratch())
				: null;
			if (plan.authorRills) {
				run.control.rills = allowance.rillGrants(lattice.nodes());
				run.control.rillBytes = plan.rillWorkspace(lattice.nodes());
			}
			if (adaptive != null) {
				run.control.island = allowance;
				allowance.grid = lattice;
				allowance.writerThreads = workers;
				allowance.scratch = frames.scratch();
				adaptive.publicationMemory(allowance);
				var data = allowance.censusInput();
				if (data != null) {
					adaptive.censusInput(data.completed(), data.pages(), data.access());
					allowance.heights.observe(adaptive);
				}
				allowance.epochs = new EpochWorkspace(frames.scratch(), lattice.nodes(), allowance::reserveProposal,
					allowance::releaseProposal, allowance::coarseGrowth);
				run.control.material = allowance.epochs;
				adaptive.bindPeak((bound, domain) -> allowance.prepareIsland(bound, domain, run.tracker::memoryDecision));
			}
			try (adaptive; var prepared = SolveBackends.input(context, lattice, sampled, settings, runoffProfile, this.forcing, this.overrides,
				this.seed, this.runoffPresetFingerprint, solverSeed, workers, run.control, task -> {
					var thread = new Thread(task, "RTF-Landmass-Solve");
					thread.setDaemon(true);
					thread.setPriority(work.threadPriority());
					return thread;
				}, frames, adaptive, attempt.completed.climate(), this.strata).withSeaOwner(geometry::sea)) {
				if (adaptive != null) allowance.prepared(prepared.input());
				Consumer<HydrologyInput> observer = this.solveInputForTest;
				if (observer != null) observer.accept(prepared.input());
				if (plan.authorRills) {
					var heightmap = context.generator.getHeightmap();
					String domain = plan.descriptor.id().value();
					var withRills = fast ? RillPreparation.solveFast(prepared, heightmap, domain)
						: RillPreparation.solve(prepared, heightmap, domain);
					solved = withRills.core();
					rills = withRills.plan();
					if (preview != null) previewRouting = withRills.routing();
				} else if (preview == null) {
					solved = fast ? FastPreparation.solve(prepared.input()) : backend.solve().apply(prepared.input());
				} else if (fast) {
					var detailed = FastPreparation.solveDetailed(prepared.input());
					solved = detailed.result();
					previewRouting = detailed.routing();
				} else {
					var detailed = HydrologySolver.solveForPublication(prepared.input());
					solved = detailed.result;
					if (detailed.solve != null) previewRouting = detailed.solve.routing;
				}
				PublicationProgress.report(run.control, PublicationProgress.Step.RILLS, 1, 1);
				if (prepared.input().read.glaciers && !solved.empty) {
					solved = GlacierTerrain.finish(context, prepared.input(), sampled, solved, rills);
				}
			}
			heap.releaseHeights();
			run.control.finishSolve();
			ClearedStageWarnings.log(solved.statistics, plan.descriptor.id().value());
			ReleasedOutlets.log(solved.statistics, plan.descriptor.id().value());
			long solveMillis = millisSince(solveStart);
			run.control.check();
			Scope solveRefusalScope = fast ? Scope.MACHINE_OR_SESSION : Scope.WORLD;
			if (solved.empty) return Refused.of(FluvialPreparationRefusedException.noCoastalBasin(solved.emptyReason), solveRefusalScope);
			if (solved.excludedNodes != 0) return Refused.of(FluvialPreparationRefusedException.landExcluded(solved.excludedNodes), solveRefusalScope);
			var provenance = SampledInputFingerprint.bindRunoff(sampledInputHash, runoffProfile, solved);
			long finishStart = System.nanoTime();
			solved = solved.withCurrentStoredFormVersion();
			var intervals = run.tracker.attemptNanos();
			if (!intervals.isEmpty()) solved = solved.withDiagnostic("preparationAttemptNanos", intervals);
			if (heap.memoryMetrics) System.err.println("RTF_ATTEMPTS island=" + plan.descriptor.id().value()
				+ " solveNanos=" + intervals);
			if (adaptive != null) solved = solved.withDiagnostic("configuredEvolutionSeed", settings.evolutionSeed());
			if (adaptive != null
				&& solved.statistics.get("adaptiveOwnershipFingerprint") instanceof String ownerKey
				&& solved.statistics.get("bootstrapFlowFingerprint") instanceof String baseKey) {
				var owner = ArtifactFingerprint.parse(ownerKey);
				var stages = FluvialStageKeys.completedOwner(this.seed, plan.descriptor.id().value(), this.inputFingerprint,
					owner, provenance, ArtifactFingerprint.parse(baseKey), this.settingsFingerprint,
					adaptive.filteredIdentity(this.inputFingerprint, owner), ArtifactFingerprint.parse(solved.contentHash),
					plan.rule, budget, settings, StoredFormFiles.PROD_ALGORITHM_VERSION, solved.stored.header.version);
				solved = solved.withDiagnostic("preparationStageKeys", stages);
			}
			PreparedOwnership ownership;
			try {
				ownership = PreparedOwnership.ofBounded(lattice, solved.stored, run.cancelled);
			} catch (IOException invalidOwnership) {
				throw new IllegalStateException("Computed landmass has no stored ownership", invalidOwnership);
			}
			if (preview != null && previewRouting != null) preview.accept(previewRouting.area);
			var computed = new Computed(plan.descriptor, lattice, ownership, solved, provenance, sampled.riverContinents(), sampled.landNodes(),
				sampled.unitsPerNormalized(), sampled.seaLevel(), attempt.completed.growthSteps(), attempt.attempts,
				new Timings(run.elapsedMillis(), sampleMillis, solveMillis, millisSince(finishStart), attempt.coverageNanos / 1_000_000L,
					geometry.discoveryNanos() / 1_000_000L, geometry.geodesicNanos() / 1_000_000L),
				restored == null ? geometry.geometryArtifacts() : restored.geometryArtifacts(),
				restored == null ? geometry.subgridStats() : restored.subgridStats(), rills);
			if (!fast && recipient != null) heap.computed(computed);
			run.step(Stage.READY, 1.0);
			if (!fast && recipient != null) {
				recipient.accept(heap);
				run.heap = null; // The publishing run now owns the lease, including cleanup on failure.
			} else {
				var grant = work.commitGrant();
				if (grant != null) {
					grant.take(heap.reservation, computed);
					heap.transferred = true;
				}
			}
			return computed;
		} catch (FastPreparation.UnsupportedDomainException refused) {
			return Refused.of(new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.NO_COASTAL_BASIN,
				refused.getMessage()), Scope.MACHINE_OR_SESSION);
		} catch (FluvialPreparationRefusedException refused) {
			if (fast && (refused.kind() == FluvialPreparationRefusedException.Kind.ISLAND_NOT_ENCLOSED
				|| refused.kind() == FluvialPreparationRefusedException.Kind.OCEAN_GUARD_BAND_UNPROVED)) {
				return Refused.of(refused, Scope.MACHINE_OR_SESSION);
			}
			return Refused.of(refused);
		} catch (AdaptiveDrainage.Refusal refused) {
			return adaptiveRefusal(refused);
		} catch (ErosionSolver.InvalidEpoch failed) {
			if (failed.getCause() instanceof AdaptiveDrainage.Refusal refused) return adaptiveRefusal(refused);
			throw failed;
		} catch (FineDiscoveryLimitException incomplete) {
			return Refused.of(incomplete);
		} catch (LandmassLimitException refused) {
			return worldLimit(refused);
		} catch (CancellationException stopped) {
			return new Cancelled(run.stage);
		} finally {
			run.control.rivers = BlockCompositionAssembly.Lease.none();
			run.control.island = null;
			run.control.material = ErosionSolver.MaterialLease.Unmetered.INSTANCE;
			run.control.rills = ignored -> {};
			run.control.rillBytes = 0L;
			run.control.fastStack = ignored -> {};
			run.control.workspace = (array, columns) -> {};
			run.control.indexWorkspace = (array, columns) -> {};
			run.heap = null;
		}
	}

	public static Refused adaptiveRefusal(AdaptiveDrainage.Refusal refused) {
		boolean reproducible = switch (refused.reason()) {
			case NODE_LIMIT, UNCERTIFIED_COVERAGE, UNCERTIFIED_LEAF, UNCERTIFIED_TERMINAL,
				MISSING_SURFACE, NO_LEGAL_ROUTE, INVALID_ACCOUNTING -> true;
			// Geometry fails directly. NativeAdaptiveArcStorage attaches the storage failure as the cause.
			case UNCERTIFIED_CROSSING -> refused.getCause() == null;
		};
		String detail = refused.reason() + ": " + refused.getMessage();
		var diagnostic = new PreparationRefusal(FluvialPreparationRefusedException.Kind.ADAPTIVE_SUPPORT_UNCERTIFIED,
			Scope.MACHINE_OR_SESSION, null, null, null, 0, detail, null, reproducible);
		return new Refused(FailureKind.ADAPTIVE_SUPPORT_UNCERTIFIED, Scope.MACHINE_OR_SESSION,
			"REALISTIC adaptive support could not be certified. " + detail, diagnostic, null, null, null);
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
				long arrays = heap.plan.coarseBytes(lattice.nodes());
				long required = HEADROOM + geometry.estimatedRetainedBytes() + arrays + heap.plan.heldRills(lattice.nodes());
				if (restoreWorkspace > Long.MAX_VALUE - required) throw new IOException("Prepared-input restore workspace is too large");
				heap.admit(required + restoreWorkspace, arrays + restoreWorkspace, 0L, 0L, 0L, 0L, 0L,
					new GraphCheck(run.cancelled, false, false, true, AdaptiveDrainage.IndexCost.NONE));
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
		var metrics = new LatticeSampler.SamplingMetrics(plan.profile.equals(ComputationProfile.FAST) || this.runoffPresetFingerprint == null
			? null : (heightmap, lattice, samples) -> FluvialDriverSampler.climateRunoff(heightmap, lattice, this.seed,
				this.runoffPresetFingerprint, run.control, samples), heap.heights == null ? null : heap.heights.sampling());
		int attempts = 0;
		int budget = this.budget(plan.rule);
		var proof = plan.rejectedGrowth;
		boolean sameGrowth = proof != null && proof.budget() == budget
			&& proof.ownership().equals(geometry.geometryArtifacts().getFirst().key());
		for (int spacing : spacings(plan.rule)) {
			run.control.check();
			PreparationLattice candidate = coverageCandidate(geometry.seedBounds(), budget, spacing);
			if (candidate == null) continue;
			// PreparedInputsArtifact stores the candidate ordinal, including failed growth attempts.
			attempts++;
			if (sameGrowth && spacing < plan.coverageLattice.spacing()) continue;
			this.checkCensus(plan.profile, candidate);
			try {
				heap.sampling(candidate, geometry, 0L);
			} catch (HeapRefusal refused) {
				// The tracker announces sampling only after admission. Label the refusal independently.
				refused.allocationStage = Stage.SAMPLING;
				throw refused;
			}
			run.tracker.planned(List.of(candidate));
			run.tracker.island(0, candidate);
			run.step(Stage.SAMPLING, 0.0);
			geometry.beginSamplingAttempt();
			try {
				var completed = LatticeSampler.sampleCanonicalGrowing(context, candidate, plan.descriptor, scheduler, run.cancelled,
					fraction -> run.step(Stage.SAMPLING, fraction), budget, (current, next, reclaimable, added) -> {
						this.checkCensus(plan.profile, next);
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

	private void requireSnapshot() {
		if (!this.domainFingerprint.equals(IslandDomainFingerprint.from(this.preset))
			|| !this.inputFingerprint.equals(FluvialInputFingerprint.from(this.preset, this.strata))
			|| !this.settingsFingerprint.equals(CanonicalSettingsFingerprint.of(this.preset.fluvialErosion(), this.forcing, this.overrides))) {
			throw new IllegalStateException("LandmassPreparation requires an unchanged caller preset snapshot");
		}
		// A reload can invalidate this producer, but must never relabel the frozen solve.
		if (this.forcing == ErosionForcing.PRODUCTION) {
			var current = FluvialInputFingerprint.strata(this.preset, this.seed, ignored -> {});
			if (current.scale() != this.strata.scale() || !current.tags().equals(this.strata.tags())) {
				throw new IllegalStateException("Native strata changed after the landmass snapshot");
			}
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
	private static Refused budgetRefusal(HydrologyBounds seeds, QualityRule rule, ComputationProfile profile) {
		int maximum = rule instanceof Budget ? PreparationLattice.MAX_BUDGET_SPACING : 32;
		Scope scope = profile.isFast() ? Scope.MACHINE_OR_SESSION : Scope.WORLD;
		return new Refused(FailureKind.TOO_LARGE_FOR_BUDGET, scope,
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
	private volatile LongConsumer heapAdmissionsForTest;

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

	/** Required solve capacity, including native workspace, independent of optional cache grants. */
	void heapAdmissionsForTest(LongConsumer observer) {
		this.heapAdmissionsForTest = observer;
	}

	/** Test hook: bytes every geometry check of a computation adds, to reach its refuse-only path after the initial preflight. */
	void geometryWorkspaceForTest(long bytes) {
		this.geometryWorkspaceForTest = bytes;
	}

	/** E6 borrows the final lattice and its rebound raw source. */
	record CensusInput(LatticeSampler.SampledLattice completed, RawHeightPages pages, RawHeightPages.Access access) {}

	/** The pool key stays fixed across Q4 retries. Attempt follows the solver,
	 * while publication generation and cancellation belong to the survey sample. */
	record HeightReceipt(long attempt, RawHeightPages.Invoice invoice, RawHeightPages.External external,
			@Nullable NativeFiniteEvidence.Counts finite, long directoryBytes, long evidenceBytes) {
		void log() {
			System.err.println("RTF_HEIGHT " + invoice + " external=" + external + " solveAttempt=" + attempt
				+ " directoryBytes=" + directoryBytes + " evidenceBytes=" + evidenceBytes + " finite=" + finite);
		}
	}

	static final class HeightSession implements AutoCloseable {
		private final WorkKey key;
		private final EpochKey epoch;
		private final RawHeightPages pages;
		private final @Nullable Consumer<HeightReceipt> sink;
		private long attempt, lastSurvey;
		private ChangeSet.Lease lease;
		private RawHeightPages.Access access;

		HeightSession(WorkKey key, int age, RawHeightPages pages, @Nullable Consumer<HeightReceipt> sink) {
			this.key = key;
			this.epoch = new EpochKey(key.ownerKey(), age, 0);
			this.pages = pages;
			this.sink = sink;
			this.attempt = key.attemptId();
			this.access = bind("SAMPLING", 0);
		}

		private RawHeightPages.Access bind(String phase, long generation) {
			var next = new ChangeSet.Revision(this.key.identity(), this.epoch, generation, generation, 0, 0, 0, 0, 0);
			if (this.lease != null) {
				this.pages.handoff(phase, next);
				this.lease.close();
			}
			this.lease = new ChangeSet.Lease(next);
			var context = new SurfaceView.Context(SurfaceView.Stage.SAMPLING, this.key.ownerKey(), "none", "raw",
				phase, 0, "terrain", 0, 0, 0);
			return this.pages.bind(this.lease, new SurfaceView.Key(next, SurfaceView.Layer.RAW,
				SurfaceView.Unit.NORMALIZED_FLOAT, context, generation));
		}

		RawHeightPages.Access sampling() { return this.access; }

		CensusInput census(LatticeSampler.SampledLattice completed) {
			if (this.key.identity().terrain().scaleBits() != Double.doubleToRawLongBits(completed.sampled().unitsPerNormalized())) {
				throw new IllegalArgumentException("Different census height scale");
			}
			report("SAMPLING");
			this.access = bind("CENSUS", 1);
			return new CensusInput(completed, this.pages, this.access);
		}

		void observe(NativeAdaptivePreparation adaptive) {
			if (this.sink != null) adaptive.pageMetrics(this.key, this::survey);
		}

		// E6 drains the survey once. Combine its exact sample with the pending
		// RAW interval before any later phase or retry can consume those counts.
		void survey(NativeAdaptivePreparation.SurveyReceipt receipt) {
			var events = receipt.events();
			var sample = events.volumes().sample();
			// One domain assigns increasing generations across both phases and attempts.
			if (this.sink == null) return;
			if (!this.key.equals(sample.key())) throw new IllegalArgumentException("Different height request");
			if (sample.generation() <= this.lastSurvey) return;
			var invoice = this.pages.drain(sample, events.volumes(), events.costs());
			this.lastSurvey = sample.generation();
			this.sink.accept(new HeightReceipt(this.attempt, invoice, this.pages.external(),
				receipt.finite(), receipt.directoryBytes(), receipt.evidenceBytes()));
		}

		void retry() {
			report("DISCARD");
			this.attempt++;
		}

		private void report(String phase) {
			if (this.sink == null) return;
			long thread = Thread.currentThread().threadId();
			var sample = new PreparationMetrics.WorkSample(this.key, phase + "/" + this.attempt, this.lease.revision().generation(), phase,
				"height-pages", 0, new PreparationMetrics.Timing(thread, thread, -1, -1, -1, -1), false, null);
			this.sink.accept(new HeightReceipt(this.attempt, this.pages.drain(sample, null, null),
				this.pages.external(), null, -1, -1));
		}

		@Override public void close() {
			try (var cleanup = new ReadyLeases.Cleanup()) {
				cleanup.add(this.lease::close);
				cleanup.add(() -> this.pages.release(new WorkState(this.key, 0, Thread.currentThread().getPriority(), false, true)));
				if (this.lease.revision().generation() > 0) report("SOLVE");
			}
		}
	}

	private record GraphCheck(BooleanSupplier cancelled, boolean wide, boolean editorRequired, boolean optional, AdaptiveDrainage.IndexCost index) {}

	/** One computation's allowance, held until its workers and context have drained. */
	final class HeapAllowance implements AutoCloseable, PublicationMemory, PublicationCounters.GrantObserver,
		NativePublicationSurvey.PartAdmission, NativePublicationSurvey.MaterialStorage {
		EvolutionMetrics evolutionMetrics;
		private final Plan plan;
		private final HeapReservations reservations;
		private final HeapReservations.Reservation reservation;
		private boolean transferred;
		final HeapRegions regions;
		private record FixedReading(HeapReservations.Snapshot baseline, long available) {}
		private FixedReading fixedReading;
		private long workspace, liveArrays, residentArrays, retainedGeometry, adaptiveBytes;
		private HeapReservations.Shortage publicationShortage;
		private final boolean naturalRecovery;
		private final Thread coordinator = Thread.currentThread();
		private boolean nearPressure;
		private final boolean memoryMetrics = Boolean.getBoolean("rtf.fluvial.memoryMetrics");
		private long requiredPeak, buildPeak, solvePeak, validationPeak, resumePeak;
		private boolean boundChecked;
		private FullModeWorkspace.Bound firstGraph;
		private Consumer<FluvialPreparationProgress.MemoryDecision> decisions;
		private boolean protectedIsland;

		private long publicationBase, grantPeak, grantedPeak, deniedPeak, optional, optionalPeak;
		long publicationGrantPeak() { return this.grantPeak; }
		long grantedPeak() { return this.grantedPeak; }
		long deniedPeak() { return this.deniedPeak; }
		private String grantStage;
		private TerrainScratch scratch;
		private NativePublicationSurvey.MaterialReservation materialFile;
		private boolean singleTable;
		private final IslandPeak schedule = new IslandPeak();
		private long frozen, frozenColumns, core, proofBase;
		private int attempt;
		EpochWorkspace epochs;
		private ErosionSolver.ProposalBudget proposal;
		private NetworkWorkspace network;
		private long readerRetirement;

		void networkWindow(NetworkWorkspace window) {
			// NetworkWorkspace.prepare has proved native C4, typed treads and no route walk.
			this.c4Join = true;
			this.network = window;
		}
		private FullModeWorkspace.Bound compiled;
		private BlockCompositionAssembly.OutputDomain outputDomain;
		private BlockCompositionAssembly.OutputBytes outputBound;
		private long coarseRoom, providerHeld, rillPeak;
		/** The bytes, reserved and live, of the first graph that has gone behind the last routing. The native engine keeps it for a second attempt. */
		private long passingGraph, passingPayload;
		/** The columns of the solver's state in the survey and behind it, in bytes. */
		private long publishedMaterial;
		private int epoch;
		private PreparationLattice grid;
		private int writerThreads;
		private ErosionParameters erosion;
		private int filterApron;
		private long receipts, networkColumns, reader, q4Final, planner, trialPeak;
		private FluvialReader.Account readerCache;
		private long stagedOutput;

		BlockCompositionAssembly.Lease readerLease(StoredForm form) {
			if (this.heights != null) this.heights.report("PRE_DELTAS");
			return pinReader(form);
		}

		private BlockCompositionAssembly.Lease pinReader(StoredForm form) {
			// The reader opens after both packs and drainage joins. Only heritage can
			// still allocate coarse columns. Publication replaces this owner-only window.
			if (this.readerRetirement > 0) {
				this.reservation.finishNetwork(this.readerRetirement);
				this.readerRetirement = 0;
			}
			if (this.readerCache == null) this.readerCache = FluvialReader.pin(form.vectors, this);
			return this;
		}

		private void releaseReaders() {
			if (this.readerCache != null) {
				this.readerCache.close();
				this.readerCache = null;
			}
		}
		private boolean canRetry;

		@Override public void erosion(ErosionParameters parameters, int apron) {
			this.erosion = parameters;
			this.filterApron = apron;
		}

		@Override public void q4Bytes(long bytes) {
			if (this.memoryMetrics) this.trialPeak = Math.max(this.trialPeak, bytes);
			this.parts.window("q4", bytes);
		}

		void publicationShape(ChannelNetwork network, int lakes, List<?> admissions) {
			this.canRetry = !admissions.isEmpty() && this.attempt == 0;
			this.receipts = Q4LakePlacement.actualCertificatesBytes(admissions);
			this.q4Final = Q4LakePlacement.actualQ4Bytes(admissions);
			this.networkColumns = network == null ? 0 : ChannelNetwork.actualNetworkColumnsBytes(network);
			this.planner = !this.plan.authorRills ? 0 : Math.addExact(Q4LakePlacement.actualRillIndexBytes(admissions),
				RillPlanner.actualPlanningBytes(this.grid.nodes(), this.grid.spacing(),
					network == null ? 0 : network.streams.size(), lakes, false));
		}

		private void projectErosion(FullModeWorkspace.Bound bound, BlockCompositionAssembly.OutputDomain domain) {
			int n = this.grid.nodes(), width = this.grid.width(), height = this.grid.height(), spacing = this.grid.spacing();
			try {
				long fluid = FluvialWaterPlanner.aprioriTrialFluidBytes(width, height, spacing);
				var profile = new AdaptiveDrainage.Profile(domain.coarse(), domain.coarse() / 4,
					domain.coarse() == 128 ? 4 : 8);
				var proof = AdaptiveMemoryProjection.erosionBound(width, height, spacing, this.filterApron,
					profile, this.erosion, fluid);
				long extra = proof.workingExtra();
				this.schedule.phase(Phase.FLOW, this.proofBase, bound.working(), extra, bound.extraValidation());
				this.schedule.phase(Phase.PROPOSAL, this.proofBase, proof.rollbackBank(), proof.histories(),
					Math.max(proof.trial(), Math.addExact(proof.capture(), proof.receipts())));
				this.schedule.phase(Phase.ROLLBACK, this.proofBase, proof.rollbackBank(), this.epochs.saddleBound(), extra);
				this.schedule.phase(Phase.NETWORK, this.proofBase, bound.index(), ChannelNetwork.aprioriNetworkWorkspaceBytes(n),
					ChannelNetwork.aprioriNetworkColumnsBytes(n), extra, FullModeWorkspace.VALLEY_PACK_BYTES);
				this.schedule.phase(Phase.RILL, this.proofBase, this.plan.authorRills ? RemainingWorkspace.rillUpper(this.grid) : 0);
				if (this.memoryMetrics) System.err.println("RTF_EROSION fluid=" + fluid + " proof=" + proof);
			} catch (ArithmeticException unrepresentable) {
				this.schedule.phase(Phase.FLOW, IslandPeak.UNKNOWN);
			}
		}

		void prepareIsland(FullModeWorkspace.Bound bound, BlockCompositionAssembly.OutputDomain domain,
			Consumer<FluvialPreparationProgress.MemoryDecision> notify) {
			this.compiled = bound;
			this.outputDomain = domain;
			this.coarseRoom = this.plan.coarseBytes(domain.nodes());
			this.providerHeld = bound.held() - bound.graph().initialMaterial() - (long) SolverColumns.SETTLED * domain.nodes();
			boolean passes = SolveBackends.countsEpochs(false);
			this.passingGraph = passes ? bound.graph().retainedBytes() : 0L;
			this.passingPayload = passes ? bound.graph().retainedPayload() : 0L;
			this.epochs.bind(bound.flow().donors());
			long arrays = this.liveArrays - this.adaptiveBytes;
			if (SolveBackends.countsEpochs(false)) {
				// This window covers no epoch: each one asks for what it counts itself. The editor's schedule names the most of them.
				var envelope = this.epochs.envelope();
				long most = Math.max(envelope.bootstrap().total(), envelope.epochs().total());
				arrays = Math.max(arrays, persistentBytes(domain.nodes()) + this.epochs.providerBytes() + most + this.plan.heldRills(domain.nodes()));
			}
			this.outputBound = BlockCompositionAssembly.aprioriOutputBytes(domain);
			if (this.outputBound.representable()) materialReservation(this.outputBound.segmentBytes());
			long base = HEADROOM + this.retainedGeometry + arrays + bound.first();
			this.proofBase = base;
			this.schedule.phase(Phase.FIRST, base);
			this.schedule.phase(Phase.FLOW, base, bound.working());
			this.schedule.phase(Phase.VALIDATION, base, bound.index(), bound.extraValidation(), this.epochs.saddleBound());
			this.schedule.phase(Phase.BELT, base, bound.index(), this.epochs.saddleBound());
			if (LandmassPreparation.this.origin == Origin.EDITOR) projectErosion(bound, domain);
			this.schedule.remaining(Phase.FIRST, this.erosion.sediment, this.materialFile != null);
			this.schedule.output(base, bound.survey(), this.outputBound, dedicatedBytes(), IslandPeak.UNKNOWN, IslandPeak.UNKNOWN);
			traceWindow("graph");
			if (LandmassPreparation.this.origin == Origin.EDITOR) graphReady(bound, notify);
		}

		/** Live bytes of what the graph was built from, and of the graph where it outlives the last routing. */
		private long heldBehindRouting() { return this.providerHeld - this.passingPayload; }

		/** Heap bytes of the input and the settled columns, which stay through all epochs. */
		private long persistentBytes(int nodes) { return SolverColumns.input(nodes, this.regions) + SolverColumns.settled(nodes, this.regions); }

		private long dedicatedBytes() { return this.materialFile == null ? 0 : this.materialFile.bytes(); }

		private void traceWindow(String stage) {
			if (this.memoryMetrics) System.err.println("RTF_PHASE phase=" + stage + " attempt=" + this.attempt
				+ " epoch=" + this.epoch + " upper=" + this.schedule.upper() + " protected=" + this.reservation.guaranteedBytes()
				+ " segment=" + dedicatedBytes() + " phases=" + this.schedule.snapshot());
		}

		@Override public void frozenForm(StoredForm form) {
			this.attempt++;
			if (this.heights != null) this.heights.report("PRE_FINAL");
			pinReader(form);
			this.reader = RemainingWorkspace.readWorkspace(form);
			long identity = EpochHistoryFacts.actualHistoryIdentityBytes(form.epochHistory());
			// The actual lease already owns the reader and receipt windows independently.
			this.frozenColumns = Math.addExact(RemainingWorkspace.immutableColumns(form, true), this.networkColumns);
			this.frozen = Math.addExact(this.frozenColumns, Math.addExact(identity, RemainingWorkspace.captureBytes(form)));
			this.stagedOutput = Math.addExact(this.frozen, Math.addExact(this.reader, this.parts.bytes("q4")));
			this.schedule.phase(Phase.NETWORK, this.proofBase, this.networkColumns);
			// Original spans and event paths survive into the late trace merge. Their
			// handoff is not proven by the encoded length of the current product.
			boolean unbounded = this.receipts != 0 || !form.epochHistory().isEmpty()
				|| (form.header.read.c4Hydraulics && !form.adaptiveFacts().fineCorridors().isEmpty());
			this.schedule.phase(Phase.Q4_FINAL, this.proofBase, this.stagedOutput,
				unbounded ? IslandPeak.UNKNOWN : this.q4Final - this.receipts);
			this.schedule.phase(Phase.RILL, this.proofBase, this.stagedOutput,
				Math.max(0, this.planner - this.plan.rillWorkspace(this.grid.nodes())));
			this.schedule.phase(Phase.COVERAGE, this.proofBase, this.stagedOutput);
			considerUpgrade(Phase.EXACT, heldBehindRouting() + this.residentArrays, this.canRetry,
				this.materialFile != null, "vectors");
		}

		@Override public void discardAttempt() {
			if (this.heights != null) this.heights.retry();
			this.publicationBase = 0;
			releaseReaders();
			long block = this.parts.bytes("block-facts");
			if (block != 0) this.parts.retire("block-facts", block);
			this.singleTable = false;
			this.parts.retire(RiverTable.PART, this.parts.bytes(RiverTable.PART));
			this.frozen = this.frozenColumns = 0;
			this.epoch = 0;
			this.joinBank = 0;
			this.readerRetirement = 0;
			this.schedule.remaining(Phase.FLOW, false, this.materialFile != null);
			// No second attempt arrays exist yet. Return to the complete coarse envelope
			// before solveOnce can create its masks, state, routing or transaction.
			restoreAttempt(this.compiled.first(), heldBehindRouting());
			traceWindow("retry");
		}

		void restoreAttempt(long immutableGraph, long heldGraph) {
			LatticeSampler.checkCancelled(this.cancelled);
			long base = Math.subtractExact(this.liveArrays, this.adaptiveBytes);
			long workspace = Math.addExact(base, immutableGraph);
			long fixed = Math.addExact(HEADROOM + this.retainedGeometry, workspace);
			boolean editor = LandmassPreparation.this.origin == Origin.EDITOR;
			boolean wide = this.compiled != null && this.compiled.graph().frame().area() > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT;
			this.admit(fixed, workspace, heldGraph, 0L, heldGraph, 0L, 0L,
				new GraphCheck(this.cancelled, wide, editor, false, AdaptiveDrainage.IndexCost.NONE));
			this.liveArrays = workspace;
			this.adaptiveBytes = immutableGraph;
			this.coarseRoom = base;
		}

		@Override public void outputCounts(BlockCompositionAssembly.OutputCounts counts) {
			this.outputBound = BlockCompositionAssembly.actualOutputBytes(this.outputDomain, counts);
			// Frozen raster, network, certificates and reader capacity are in publicationBase.
			// No completed attempt can prove a pending Q4 retry of a different material state.
			long assemblyExtra = this.canRetry ? IslandPeak.UNKNOWN : this.stagedOutput;
			this.schedule.output(this.publicationBase - this.frozen, this.compiled.survey(), this.outputBound,
				dedicatedBytes(), assemblyExtra, assemblyExtra);
			if (this.memoryMetrics) System.err.println("RTF_OUTPUT counts=" + counts + " bound=" + this.outputBound);
			considerUpgrade(Phase.EXACT, heldBehindRouting() + this.residentArrays, this.canRetry,
				this.outputBound.singleTable() && dedicatedBytes() >= this.outputBound.segmentBytes(),
				counts.getClass().getSimpleName());
		}

		LongConsumer fastGrants(int nodes) {
			long coarse = Math.multiplyExact((long) SolveBackends.FAST_BYTES_PER_NODE, nodes);
			long ends = FastPreparation.endBytes(nodes, this.regions);
			this.parts.window("fast-stack", ends);
			// FlowRouting serializes overflow callbacks. No worker borrows the
			// climate or rill allowance, nor advances the coordinator checkpoint.
			return liveAndStack -> this.parts.window("fast-stack", Math.max(ends, liveAndStack - coarse));
		}

		LongConsumer rillGrants(int nodes) {
			// A fully frozen island still owns a product, but never builds an adaptive graph.
			long included = this.plan.rillWorkspace(nodes);
			return bytes -> rillBytes(bytes, included);
		}

		private void rillBytes(long bytes, long included) {
			if (this.memoryMetrics) this.rillPeak = Math.max(this.rillPeak, bytes);
			if (bytes > included || this.parts.bytes("rills") > 0) {
				this.parts.window("rills", Math.max(0, bytes - included));
			}
		}

		private long stackHeld;

		FlowRouting.Lease trackStack(FlowRouting.Lease owner) {
			// The routing serializes the callbacks even when a worker adds a page.
			return new FlowRouting.Lease() {
				@Override public void reserveRequired(long bytes) { owner.reserveRequired(bytes); }
				@Override public void cancelReservation(long bytes) { owner.cancelReservation(bytes); }
				@Override public void allocated(long bytes) {
					owner.allocated(bytes);
					stackHeld = Math.addExact(stackHeld, bytes);
				}
				@Override public void retire(long bytes) {
					owner.retire(bytes);
					stackHeld = Math.subtractExact(stackHeld, bytes);
				}
			};
		}

		long bootstrapGrowth(long capacity) {
			return Math.subtractExact(capacity, this.stackHeld);
		}

		long bootstrapNeed(long validation, EpochWorkspace window) {
			return Math.addExact(bootstrapGrowth(validation), window.bootstrap());
		}

		void topologyOverlap(long bytes) {
			this.parts.window("belt-topology", bytes);
		}

		private void coarseGrowth(long bytes) {
			// Inside an admitted window the existing grant absorbs page changes.
			// Outside it only the excess can request more of this island's capacity.
			if (bytes > this.coarseRoom || this.parts.bytes("coarse-growth") > 0) {
				this.parts.window("coarse-growth", Math.max(0L, bytes - this.coarseRoom));
			}
		}

		void reserveProposal(ErosionSolver.ProposalBudget budget) {
			int n = this.outputDomain.nodes();
			long settled = SolverColumns.settled(n, this.regions);
			long other = this.epochs.providerBytes();
			long need = Math.addExact(persistentBytes(n) + other, budget.total());
			long rills = this.plan.heldRills(n);
			long coarse = this.liveArrays - this.adaptiveBytes - rills;
			long capacity = Math.max(coarse, need);
			long workspace = Math.addExact(Math.addExact(capacity, rills), this.compiled.first());
			long fixed = Math.addExact(HEADROOM + this.retainedGeometry, workspace);
			long held = this.providerHeld + settled + budget.live() + budget.bankLive();
			boolean wide = this.compiled.graph().frame().area() > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT;
			long deferred = wide ? 0 : rills + capacity - need;
			var check = new GraphCheck(this.cancelled, wide, LandmassPreparation.this.origin == Origin.EDITOR,
				false, AdaptiveDrainage.IndexCost.NONE);
			this.admit(fixed, workspace, held, held, this.providerHeld + settled, deferred, budget.increment(), check);
			this.proposal = budget;
			this.coarseRoom = budget.pages() + other;
			this.reservation.holdRollback(workspace);
			this.epoch++;
			this.schedule.phase(Phase.PROPOSAL, fixed);
			this.schedule.phase(Phase.ROLLBACK, fixed);
			if (this.memoryMetrics) {
				this.requiredPeak = Math.max(this.requiredPeak, fixed);
				System.err.println("RTF_PROPOSAL epoch=" + this.epoch + " fixed=" + fixed + " held=" + held
					+ " extra=" + (capacity - coarse) + " budget=" + budget);
			}
		}

		void releaseProposal() {
			this.proposal = null;
			this.reservation.holdRollback(0);
		}


		@Override public void mandatoryPublicationGrant(long peak, String stage) {
			if (!this.memoryMetrics) return;
			long absolute = Math.addExact(Math.addExact(this.publicationBase, peak), this.parts.requiredBytes());
			this.requiredPeak = Math.max(this.requiredPeak, absolute);
			if (absolute > this.grantPeak) {
				this.grantPeak = absolute;
				this.grantStage = stage;
			}
		}

		private long offered, reclaimed;

		@Override public long reserveRequired(String part, long bytes, long returnable) {
			this.offered = returnable;
			this.reclaimed = 0;
			try {
				this.parts.reserveRequired(part, bytes);
				return this.reclaimed;
			} finally {
				this.offered = 0;
			}
		}

		@Override public void reserveRequired(String part, long bytes) { this.parts.reserveRequired(part, bytes); }
		@Override public void allocated(String part, long bytes) { this.parts.allocated(part, bytes); }
		@Override public void retire(String part, long bytes) { this.parts.retire(part, bytes); }
		@Override public void transfer(String from, String to, long bytes) { this.parts.transfer(from, to, bytes); }

		@Override public NativePublicationSurvey.MaterialReservation materialReservation(long bytes) {
			if (this.materialFile == null && this.scratch != null && bytes > 0) {
				try {
					this.materialFile = NativePublicationSurvey.MaterialReservation.reserve(this.scratch, bytes);
				} catch (IOException | SecurityException unavailable) {
					// A failed opening has not accepted an external table. The resident
					// table must pass its own admission before the first row is built.
					return null;
				}
			}
			return this.materialFile;
		}

		@Override public void materialMode(long bytes, boolean external) {
			this.singleTable = external;
			if (this.memoryMetrics) System.err.println("RTF_SEGMENT rows=" + bytes + " external=" + external
				+ " dedicated=" + (this.materialFile == null ? 0 : this.materialFile.chargedBytes()));
		}

		private BooleanSupplier cancelled = () -> false;
		/** Whether something more urgent wants the slot of this solve. */
		private BooleanSupplier placeWanted = () -> false;
		Supplier<MemoryWaiter> waiter = () -> MemoryWaiter.NOBODY;
		private final IslandParts parts = new IslandParts(this::chargeParts);
		private @Nullable HeightSession heights;
		private @Nullable CensusInput census;
		private long pageBudget;
		/** The forecast of the whole solve in the running game, in bytes; zero elsewhere. */
		private long surveyPeak;
		private boolean c4Join;
		private long joinBank;
		private FullModeMemoryForecast.Placement placement;

		// Wide domains have no NetworkWorkspace callback. Check the same
		// publication prerequisites directly on the prepared input.
		private void prepared(HydrologyInput input) {
			if (this.heights != null) this.heights.report("CENSUS");
			this.c4Join = input.network.c4Hydraulics && input.adaptiveEpoch != null
				&& input.adaptiveEpoch.exactFinish() != null && input.erosion.epochFlow
				&& input.erosion.uplift() && input.erosion.stepSchedule.isEmpty();
		}

		void spillWorkspace(SpillWorkspacePlan plan) {
			long shared = 0;
			if (this.c4Join && this.placement != null && this.placement.layout().blocks().total() == this.filterApron) {
				shared = FullModeWorkspace.sharedJoinWorkers(plan, this.placement.tileBytes(), this.erosion.sediment);
			}
			long reused = this.parts.spillWorkspace(plan, shared, this.c4Join ? this.joinBank : 0);
			this.reservation.joinUse(reused);
			long total = Math.addExact(this.reservation.chargeBase(), this.parts.bytes());
			this.schedule.phase(Phase.JOIN_CERTIFY, HEADROOM + this.retainedGeometry, total);
			if (this.memoryMetrics) System.err.println("RTF_JOIN attempt=" + this.attempt
				+ " workspace=" + plan.footprint().totalBytes() + " shared=" + shared + " bank=" + reused
				+ " added=" + this.parts.bytes("join-certify"));
		}

		/** True while a named part is asked for that the solve can do without. */
		private boolean optionalPart;

		/** One strict check without a wait or a collection. See {@code DrainageJoins.ProofOwner}. */
		boolean spillWorkspaceIfFree(SpillWorkspacePlan plan, SpillWorkspacePlan whole) {
			this.optionalPart = true;
			try {
				this.parts.window("join-ahead", whole.footprint().totalBytes() - plan.footprint().totalBytes());
				spillWorkspace(plan);
				return true;
			} catch (HeapReservations.Shortage noRoom) {
				// The joins go on with the workers that they have.
				return false;
			} finally {
				this.parts.window("join-ahead", 0L);
				this.optionalPart = false;
			}
		}

		/** One strict check like {@link #spillWorkspaceIfFree}. */
		@Override public boolean reserveIfFree(String part, long bytes) {
			this.optionalPart = true;
			try {
				this.parts.reserveRequired(part, bytes);
				return true;
			} catch (HeapReservations.Shortage noRoom) {
				// The caller asks again for less.
				return false;
			} finally {
				this.optionalPart = false;
			}
		}

		void spillReleased(SpillWorkspacePlan.Retained before, SpillWorkspacePlan.Retained after) {
			this.parts.spillRetained(new JoinCarry(after.poolBytes(), after.forestBytes()));
			this.reservation.joinUse(0);
			this.joinBank = 0;
			if (this.memoryMetrics) System.err.println("RTF_JOIN_RELEASE attempt=" + this.attempt
				+ " before=" + before.bytes() + " after=" + after.bytes());
		}

		@Nullable CensusInput censusInput() { return this.census; }

		private WorkKey workKey(int scale) {
			var terrain = new ChangeSet.Terrain(seed, "minecraft:overworld", domainFingerprint.value(),
				ArtifactFingerprint.hashUtf8(strata.receipt()).value(), preset.world().properties.shoreProfile.name(),
				"heightmap-v" + IslandDomainFingerprint.VERSION, Double.doubleToRawLongBits(scale));
			var descriptor = this.plan.descriptor;
			var identity = new ChangeSet.Identity(ChangeSet.Arm.A0, terrain, inputFingerprint.value(),
				settingsFingerprint.value(), this.reservation.rank(), descriptor.algorithmVersion(),
				GeodesicOwnership.RULE_VERSION, StoredForm.VERSION);
			return new WorkKey("RTF-Landmass", this.reservation.rank(), identity, descriptor.id().value(), 1, false);
		}

		void openHeights(int scale, TerrainBlockSource.Options frames, int age) {
			if (this.pageBudget <= 0) return;
			var key = workKey(scale);
			Consumer<HeightReceipt> sink = pageSink;
			if (sink == null && this.memoryMetrics) sink = HeightReceipt::log;
			var pages = this.parts.openHeightPages(key, 0, this.pageBudget, TerrainScratch.ISLAND_BYTES,
				frames.scratch(), sink != null, null);
			if (pages != null) this.heights = new HeightSession(key, age, pages, sink);
		}

		private void releaseHeights() {
			if (this.heights == null) return;
			var session = this.heights;
			this.heights = null;
			this.census = null;
			session.close();
		}

		private String pendingStage;
		private long transientPeak;

		private void chargeParts(String part, long capacity, long held) {
			long overhead = Math.addExact(HEADROOM, this.retainedGeometry);
			long returned = Math.min(this.offered, this.reservation.optionalGrant());
			long required = Math.addExact(overhead, Math.addExact(this.reservation.chargeBase() - returned, capacity));
			boolean growing = capacity > this.parts.bytes();
			// Exchange checks the entire grant. Report the minimum separately:
			// a smaller heap can run without speculative raw pages and extra lanes.
			if (this.memoryMetrics && growing) {
				System.err.println("RTF_PART phase=" + (part.equals("publication") ? this.pendingStage : part)
					+ " attempt=" + this.attempt + " epoch=" + this.epoch + " capacity=" + capacity + " live=" + held + " returned=" + returned
					+ " required=" + required + " protectedPeak=" + this.reservation.guaranteedBytes());
				this.transientPeak = Math.max(this.transientPeak, capacity);
			}
			long mandatory = required - this.parts.bytes("height-pages") - (this.reservation.optionalGrant() - returned);
			exchangeParts(part, capacity, held, overhead);
			if (growing && !part.equals("height-pages") && !this.optionalPart) observeAdmission(mandatory);
		}

		private void exchangeParts(String part, long capacity, long held, long overhead) {
			// A speculative page grant may lose a race with another owner.
			// openHeightPages will continue with the exact direct source.
			if (part.equals("height-pages") || this.optionalPart) {
				// It can end inside another part's request, which has its own offer of unused grants.
				this.reservation.exchange(capacity, held, overhead, HEADROOM, this.fixedReading.available, this.fixedReading.baseline, 0L);
				return;
			}
			long change = capacity - this.parts.bytes();
			Runnable step = () -> attempt(this.reservation.creditedBytes(), () -> this.reservation.withinRoom(() ->
				this.reclaimed = this.reservation.exchange(this.parts.bytes() + change, held, overhead, HEADROOM,
					this.fixedReading.available, this.fixedReading.baseline, this.offered)));
			try {
				step.run();
			} catch (HeapReservations.Shortage shortfall) {
				if (this.protectedIsland) throw refusal(shortfall, true);
				if (recoverable(shortfall) || waitsForOthers(shortfall) || mandatoryRetry(shortfall)) {
					if (Thread.currentThread() != this.coordinator) throw refusal(shortfall, false);
					recover(shortfall, this.cancelled, false, step);
					return;
				}
				if (shortfall.othersInTheWay()) throw refusal(shortfall, true);
				var reading = reread(shortfall.required());
				try {
					step.run();
				} catch (HeapReservations.Shortage failure) {
					throw refusal(failure, true).after(reading);
				}
			}
		}

		/**
		 * A mandatory step, without a wait or a collection. When it is refused, the optional height pages end, the reading for the whole
		 * workspace is taken again if that was too small, and the step is tried once more.
		 *
		 * @param heldBytes what this solve certainly holds now, beside its geometry
		 */
		private void attempt(long heldBytes, Runnable step) {
			try {
				step.run();
			} catch (HeapReservations.Shortage shortage) {
				if (this.protectedIsland || Thread.currentThread() != this.coordinator) throw shortage;
				long freed = this.parts.endHeightPages();
				if (freed > 0L) {
					org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").info(
						"REALISTIC height pages end for a step that needs their memory: freedBytes={} requiredBytes={}", freed, shortage.required());
				}
				boolean better = shortage.projection == null && refresh(this.reservations.snapshot(), freeHeapReading(), heldBytes);
				if (freed <= 0L && !better) throw shortage;
				step.run();
			}
		}

		private void computed(Computed computed) {
			this.memberBytes = computed.memberBytes();
			releaseReaders();
			if (this.compiled == null) return;
			// At this boundary Q4 is final, workers have drained the exact survey and
			// the immutable product, rill count and geometry references are all known.
			var remaining = RemainingWorkspace.of(computed, this.writerThreads);
			long held = Math.addExact(remaining.retained(), this.memberBytes);
			long workspace = Math.addExact(held, this.residentArrays);
			long fixed = Math.addExact(HEADROOM + this.retainedGeometry, workspace);
			var key = workKey(computed.unitsPerNormalized());
			var publication = remaining.publication(key, HEADROOM, this.memberBytes,
				Math.addExact(this.retainedGeometry, this.residentArrays), List.of());
			this.reservation.producer(workspace, this.residentArrays, this.parts.live());
			this.parts.clear();
			this.workspace = workspace;
			this.canRetry = false;
			boolean covered = computed.stored().blockFacts().columns().isEmpty()
				|| this.singleTable && this.outputBound.segmentBytes() <= dedicatedBytes();
			// Neither the immutable product nor the writer reads the proposal or the
			// external pre-material table. Do not retain either into another island.
			releaseSolver();
			if (covered) {
				this.schedule.remaining(new IslandPeak.Remaining(key, java.util.Set.of(Phase.SERIALIZE), publication, null));
				bindRemaining(this.residentArrays, "computed");
			}
			if (this.memoryMetrics) System.err.println("RTF_FROZEN held=" + held + " fixed=" + fixed
				+ " trialPeak=" + this.trialPeak + " work=" + remaining);
		}

		private long memberBytes;

		/** Change owners only when the pending Q4 branch is closed and a bound
		 * exists for every remaining operation. A failed upgrade never refuses work. */
		private void considerUpgrade(Phase next, long held, boolean retry, boolean dedicated, String checkpoint) {
			this.schedule.remaining(next, retry, dedicated);
			bindRemaining(held, checkpoint);
		}

		private void bindRemaining(long held, String checkpoint) {
			var basis = this.fixedReading;
			if (this.decisions == null || this.protectedIsland) return;
			long fixed = Math.addExact(HEADROOM + this.retainedGeometry, this.reservation.phaseBytes() + this.parts.bytes());
			var current = new HeapReservations.Handoff(fixed, Math.max(0, fixed - this.retainedGeometry - held), held);
			long upper = this.schedule.upper();
			if (upper < fixed) {
				traceWindow(checkpoint);
				return;
			}
			LatticeSampler.checkCancelled(this.cancelled);
			try {
				boolean acquired = this.schedule.bind(this.reservation, current, basis.available, basis.baseline, false);
				if (!acquired && upper <= basis.available && this.reservation.soleHolder()) {
					var sample = reread(Math.max(0, upper - held));
					LatticeSampler.checkCancelled(this.cancelled);
					acquired = this.schedule.bind(this.reservation, current, basis.available, basis.baseline, sample.collectionRequested());
				}
				if (acquired) {
					this.protectedIsland = true;
					this.decisions.accept(FluvialPreparationProgress.MemoryDecision.GUARANTEED);
				}
				traceWindow(checkpoint);
			} catch (HeapReservations.Shortage revoked) {
				throw refusal(revoked, true);
			}
		}

		void publicationBytes(String part, long bytes) {
			this.pendingStage = part;
			this.parts.window("publication", bytes);
		}

		void publishedMember() {
			this.cancelled = () -> false;
			this.decisions = null;
			this.proposal = null;
			this.compiled = null;
			this.outputDomain = null;
			this.outputBound = null;
			this.erosion = null;
			this.scratch = null;
			this.parts.clear();
			this.retainedGeometry = 0;
			this.workspace = this.memberBytes;
			this.reservation.completedIsland(this.workspace, false);
		}

		void handToNext() {
			this.reservation.completedIsland(this.workspace, true);
		}

		private final RefusalLog log;

		HeapAllowance(Plan plan, HeapReservations reservations) {
			this(plan, reservations, new RefusalLog(System::nanoTime));
		}

		private HeapAllowance(Plan plan, HeapReservations reservations, RefusalLog log) {
			this.log = log;
			this.plan = plan;
			this.reservations = reservations;
			this.regions = reservations.regions();
			this.naturalRecovery = LandmassPreparation.this.origin == Origin.OTHER && reservations.observesReclamation()
				&& (!plan.profile.isFast() || LandmassPreparation.this.admission.inPlay());
			this.fixedReading = new FixedReading(reservations.snapshot(), Math.max(0L, LandmassPreparation.this.availableHeap.getAsLong()));
			this.reservation = reservations.open(plan.profile.isFast() ? Origin.OTHER : LandmassPreparation.this.origin);
		}

		// A live shortfall counts garbage as used. Wait only on the solve owner,
		// never on a row worker or for a speculative buffer. Only drained graph
		// boundaries can yield the scheduler slot. Peers keep their priority.
		private boolean recoverable(HeapReservations.Shortage shortage) {
			return this.naturalRecovery && shortage.projection != null && !shortage.othersInTheWay()
				&& Thread.currentThread() == this.coordinator;
		}

		/** Only other workspaces are in the way of a solve that has sampled its landmass already: it waits for them and does not start over. */
		private boolean waitsForOthers(HeapReservations.Shortage shortage) {
			return this.naturalRecovery && shortage.othersInTheWay() && this.residentArrays > 0L
				&& Thread.currentThread() == this.coordinator && this.reservation.revoked() == null;
		}

		private AdmissionCollector.Reading admissionReading(long bytes, boolean force) {
			String prior = EvolutionMetrics.admission(this.evolutionMetrics, "admissionCollection");
			try {
				return LandmassPreparation.this.admission.measure(LandmassPreparation.this.availableHeap, bytes, force);
			} finally {
				EvolutionMetrics.admission(this.evolutionMetrics, prior);
			}
		}

		private static boolean withinFifth(long required, long available) {
			return required > 0 && available < required && available >= required - required / 5;
		}

		private boolean mandatoryRetry(HeapReservations.Shortage shortage) {
			if (LandmassPreparation.this.origin != Origin.OTHER || this.protectedIsland
				|| !this.naturalRecovery && !this.plan.profile.isFast()) return false;
			// checkRoom precedes the live projection. A fresh fixed reading can itself
			// have been reduced by garbage, or the second check can expose a new deficit.
			if (this.reservation.nearMiss(shortage)) return true;
			if (!this.reservations.observesReclamation()
				|| shortage.required() > this.reservations.maxHeapBytes() - Origin.OTHER.headroom(this.reservations.maxHeapBytes())) return false;
			// A solve that a player waits for begins with less than its peak, so any part of what is missing now can be garbage.
			return withinFifth(shortage.required(), shortage.available())
				|| playerWaits() && !shortage.othersInTheWay() && Thread.currentThread() == this.coordinator;
		}

		private void logRecovery(long required, long before, long after, AdmissionCollector.Reading reading, boolean admitted) {
			org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").info(
				"REALISTIC heap recovery: mode={} requiredBytes={} beforeAvailableBytes={} afterAvailableBytes={} collectionRequested={} collectionCompleted={} admitted={}",
				this.plan.profile.isFast() ? "QUICK" : "FULL", required, Math.max(0L, before), Math.max(0L, after),
				reading.collectionRequested(), reading.collectionCompleted(), admitted);
		}

		private void recover(HeapReservations.Shortage shortage, BooleanSupplier cancelled, boolean drained, Runnable admit) {
			long start = this.memoryMetrics ? System.nanoTime() : 0L;
			String previous = EvolutionMetrics.admission(this.evolutionMetrics, "admissionRecovery");
			try (var ignored = this.log.waiting()) {
				// Both modes can recover without stopping the game. Outside play QUICK has no natural wait.
				var terminal = shortage;
				var wait = new SolveWait(this.reservations, this.reservation, cancelled, this::playerWaits, this.placeWanted, drained);
				if (recoverable(shortage) && !playerWaits() || waitsForOthers(shortage)) {
					terminal = wait.await(shortage, admit);
					if (terminal == null) return;
				}
				if (playerWaits()) {
					terminal = admitForPlayer(cancelled, admit);
					if (terminal != null && waitsForOthers(terminal)) terminal = wait.await(terminal, admit);
					if (terminal == null) return;
				}
				long before = terminal.projection != null ? terminal.projection.available()
					: this.reservation.projectedAvailable(this.reservations.measuredFreeBytes());
				long freeBytes = terminal.required() + Origin.OTHER.headroom(this.reservations.maxHeapBytes());
				long only = this.reservation.onlyOne();
				AdmissionCollector.Reading round = null;
				if (only >= 0L && playerWaits()) {
					round = LandmassPreparation.this.admission.collectForPlayer(this.reservations::measuredFreeBytes, freeBytes,
						this.reservations.heapLimitBytes(), () -> cancelled.getAsBoolean() ? MemoryWaiter.STOPPED : this.waiter.get());
					LatticeSampler.checkCancelled(cancelled);
				}
				var reading = round;
				if (reading == null) {
					if (!mandatoryRetry(terminal) && !mandatoryRetry(shortage)) throw refusal(terminal, true);
					reading = LandmassPreparation.this.admission.collectForAdmission(this.reservations::measuredFreeBytes, freeBytes, cancelled);
				}
				long after = this.reservation.projectedAvailable(reading.available());
				boolean accepted = false;
				try {
					LatticeSampler.checkCancelled(cancelled);
					this.measured = true;
					admit.run();
					accepted = true;
				} catch (HeapReservations.Shortage denied) {
					// Nobody else used the heap from before the round until now: it says something about this step.
					boolean shown = round != null && this.reservation.onlyOneSince(only);
					long held = this.reservation.bytes() + (denied.projection == null ? this.retainedGeometry : 0L);
					throw refusal(shown ? this.reservations.refusedAfter(round, denied, held) : denied, true).after(reading);
				} finally {
					logRecovery(terminal.required(), before, after, reading, accepted);
				}
			} finally {
				EvolutionMetrics.admission(this.evolutionMetrics, previous);
				if (this.memoryMetrics) System.err.println("RTF_RECOVERY epoch=" + this.epoch + " required=" + shortage.required()
					+ " before=" + shortage.available() + " after=" + this.reservation.freeForProjection()
					+ " elapsedNanos=" + (System.nanoTime() - start));
			}
		}

		private boolean playerWaits() { return LandmassPreparation.this.admission.inPlay() && this.waiter.get() != MemoryWaiter.NOBODY; }

		/**
		 * Tries a refused step again and again while the game's own collections go on. With the memory of a whole solve at stake this
		 * lasts until a round of collections is allowed for the player: that settles a shortage without starting over.
		 *
		 * @return the last refusal; null once the step is admitted
		 */
		private HeapReservations.@Nullable Shortage admitForPlayer(BooleanSupplier cancelled, Runnable admit) {
			long begun = this.reservations.nanoTime();
			for (;;) {
				LatticeSampler.checkCancelled(cancelled);
				HeapReservations.Shortage refused;
				try {
					admit.run();
					return null;
				} catch (HeapReservations.Shortage denied) {
					refused = denied;
				}
				long left = refused.othersInTheWay() ? 0L : LandmassPreparation.this.admission.patienceNanos(this.waiter.get(),
					this.reservation.onlyOne() >= 0L, this.reservations.nanoTime() - begun);
				if (left <= 0L) return refused;
				this.reservations.pause(Math.min(left, TimeUnit.MILLISECONDS.toNanos(25)));
			}
		}

		/**
		 * Keeps the larger of two readings for the check of the whole workspace. Both are heap that this solve can have: what was free then, or
		 * what is free now with what the solve certainly holds. The first can have counted garbage, or a workspace that has ended since.
		 *
		 * @param baseline the account's snapshot from before the fresh reading
		 * @param heldBytes what this solve certainly holds now, beside its geometry
		 * @return whether the reading in use has changed
		 */
		private boolean refresh(HeapReservations.Snapshot baseline, long fresh, long heldBytes) {
			long available = this.reservations.measuresHeap() ? Math.addExact(fresh, Math.addExact(heldBytes, this.retainedGeometry)) : fresh;
			if (this.reservation.roomIn(available, baseline)
				<= this.reservation.roomIn(this.fixedReading.available, this.fixedReading.baseline)) return false;
			this.fixedReading = new FixedReading(baseline, available);
			return true;
		}

		// At LATTICE there is no solver state to preserve by parking for natural
		// reclamation. Check the net budget before opening the terrain context.
		void admitLattice(long required) {
			if (LandmassPreparation.this.origin != Origin.OTHER || !this.reservations.observesReclamation()) {
				admit(required, required - HEADROOM);
				return;
			}
			var room = initialRoom(required);
			if (room.available() < required) room = reclaimInitial(room);
			while (room.available() >= required) {
				try {
					reserve(required, required - HEADROOM);
					return;
				} catch (HeapReservations.Shortage shortage) {
					// A frame or another owner spent the gap before the locked grant.
					if (this.initialCollection != null) throw refusal(shortage, true).after(this.initialCollection);
					if (shortage.othersInTheWay()) throw refusal(shortage, true);
					room = reclaimInitial(initialRoom(required));
				}
			}
			throw initialRefusal("Landmass computation", room);
		}

		private AdmissionCollector.Reading initialCollection;

		private HeapReservations.Forecast initialRoom(long peak) {
			return this.reservation.initialRoom(peak, this.fixedReading.available, this.fixedReading.baseline,
				this.initialCollection != null && this.initialCollection.collectionRequested());
		}

		private HeapReservations.Forecast reclaimInitial(HeapReservations.Forecast before) {
			var need = new MemoryNeed(before.peak(), true, false);
			if (this.initialCollection != null || this.reservations.certain(need)) return before;
			// Background work that has no prospect now does not wait in its place for a collection. It is tried again later.
			if (LandmassPreparation.this.admission.inPlay() && this.reservations.hopeless(need)) return before;
			try (var ignored = this.log.waiting()) {
				this.initialCollection = LandmassPreparation.this.admission.collectHoldingNothing(this.reservations::measuredFreeBytes,
					before.peak() + Origin.OTHER.headroom(before.maxHeap()), this.cancelled,
					() -> this.waiter.get() != MemoryWaiter.NOBODY || this.placeWanted.getAsBoolean());
			}
			LatticeSampler.checkCancelled(this.cancelled);
			this.fixedReading = new FixedReading(this.reservations.snapshot(), freeHeapReading());
			var after = initialRoom(before.peak());
			logRecovery(before.peak(), before.available(), after.available(), this.initialCollection, after.available() >= after.peak());
			return after;
		}

		private HeapRefusal initialRefusal(String work, HeapReservations.Forecast reading) {
			var refused = new HeapRefusal(work, "", this.plan.rule, reading.peak(), Math.max(0L, reading.available()), true);
			// This initial check precedes our first grant. Later shortages carry their own peer count.
			refused.initialPeers = this.reservations.reserved();
			refused.alone = this.reservation.undisturbed();
			return this.initialCollection == null ? refused : refused.after(this.initialCollection);
		}

		/** Coordinator only, outside every shared lock. */
		void admit(long required, long workspace) {
			admit(required, workspace, 0L);
		}

		void admit(long required, long workspace, long liveAtThisCheck) {
			admit(required, workspace, liveAtThisCheck, 0L, 0L, 0L, 0L, null);
		}

		/** @param lasting the part of {@code liveAtThisCheck} that stays until this solve asks again, so that others need not leave room for it */
		private void admit(long required, long workspace, long liveAtThisCheck, long lasting, long completed, long deferred, long liveLimit,
			@Nullable GraphCheck graph) {
			if (this.memoryMetrics && graph == null) this.requiredPeak = Math.max(this.requiredPeak, required);
			// Mutually exclusive scratch reduces only this projection. It is not resident
			// material, cannot reimburse a drop in free heap and is never published to peers.
			long covered = Math.addExact(liveAtThisCheck, deferred);
			FullModeWorkspace.Bound first = graph != null && graph.editorRequired() ? this.firstGraph : null;
			if (first != null) this.firstGraph = null;
			AdmissionCollector.Reading early = null;
			long pending = Math.max(0, workspace - this.residentArrays - covered) + HEADROOM;
			if (first != null) {
				var request = new HeapReservations.Handoff(required, pending, this.residentArrays + first.held());
				early = bindPeak(first, request, graph);
			}
			if (graph != null && graph.editorRequired() && !graph.wide() && required <= this.fixedReading.available
				&& required > this.reservation.guaranteedBytes()) {
				// A handoff may drop the whole previous flow within the collection floor.
				// Ask once on crossing into one second of editor churn. Only a required
				// ordinary handoff can use the same final collection as a hard shortage.
				// Neither the check nor its acceptance threshold changes.
				long free = this.reservation.freeForProjection();
				boolean tight = free - pending < (256L << 20) + HEADROOM;
				if (early == null && tight && !this.nearPressure && free >= pending && this.reservation.soleHolder()) {
					LatticeSampler.checkCancelled(graph.cancelled());
					early = admissionReading(pending, completed > 0);
					free = this.reservation.freeForProjection();
				}
				this.nearPressure = free - pending < (256L << 20) + HEADROOM;
			}
			boolean mandatory = graph == null || !graph.optional();
			long held = Math.addExact(this.residentArrays + liveAtThisCheck, this.parts.live());
			Runnable grant = () -> reserve(required, workspace, covered, lasting, completed, deferred > 0L, liveLimit, graph);
			Runnable step = mandatory ? () -> attempt(held, grant) : grant;
			try {
				step.run();
			} catch (HeapReservations.Shortage shortage) {
				boolean retry = mandatory && (waitsForOthers(shortage) || mandatoryRetry(shortage));
				if (shortage.othersInTheWay() && !retry) {
					var blocked = refusal(shortage, true);
					throw early == null ? blocked : blocked.after(early);
				}
				// A fixed budget refusal carries the original requirement. Only a live projection
				// can be short because other threads have produced garbage since the last collection.
				boolean projection = liveAtThisCheck != 0L && shortage.projection != null;
				if (mandatory && (recoverable(shortage) || retry)) {
					recoverGrant(shortage, graph, step);
					return;
				}
				if (!this.naturalRecovery && projection && graph != null && graph.wide()) {
					String prior = EvolutionMetrics.admission(this.evolutionMetrics, "admissionWait");
					try {
						LandmassPreparation.this.admission.awaitCoveredFloor(shortage.required(), graph.cancelled());
					} finally {
						EvolutionMetrics.admission(this.evolutionMetrics, prior);
					}
				}
				var baseline = this.reservations.snapshot();
				boolean force = projection && graph != null && !graph.wide() && graph.editorRequired();
				if (force) LatticeSampler.checkCancelled(graph.cancelled());
				boolean collected = early != null && early.collectionRequested();
				var reading = this.naturalRecovery || collected
					? new AdmissionCollector.Reading(freeHeapReading(), collected)
					: admissionReading(shortage.required(), force);
				long fresh = reading.available();
				refresh(baseline, fresh, held);
				try {
					step.run();
				} catch (HeapReservations.Shortage afterCollection) {
					if (mandatory && !reading.collectionRequested() && mandatoryRetry(afterCollection)) {
						recoverGrant(afterCollection, graph, step);
						return;
					}
					if (first != null) {
						var origin = afterCollection.projection;
						afterCollection.binding = origin != null ? origin : new HeapReservations.Forecast(required,
							afterCollection.available(), this.reservations.maxHeapBytes(), Math.max(0,
								this.reservations.maxHeapBytes() - fresh), reading.collectionRequested());
					}
					throw refusal(afterCollection, true).after(reading);
				}
			}
		}

		private void recoverGrant(HeapReservations.Shortage shortage, @Nullable GraphCheck graph, Runnable step) {
			if (Thread.currentThread() != this.coordinator) throw refusal(shortage, false);
			recover(shortage, graph == null ? this.cancelled : graph.cancelled(), graph != null, step);
		}

		void geometry(long absoluteWorkspace) {
			// The catalogue retains this callback for later foreign-islet discoveries while sampling arrays are live. It may run
			// inside the region build lock, so it only refuses.
			long geometry = absoluteWorkspace + LandmassPreparation.this.geometryWorkspaceForTest;
			long required = HEADROOM + geometry + this.liveArrays;
			// Geometry already built before this sampling step is reflected in the measured heap.
			long workspace = this.liveArrays + Math.max(0L, geometry - this.retainedGeometry);
			checkRevoked();
			if (workspace <= this.workspace && required <= this.fixedReading.available) return;
			try {
				reserve(required, workspace);
			} catch (HeapReservations.Shortage shortage) {
				throw refusal(shortage, shortage.othersInTheWay());
			}
		}

		void sampling(PreparationLattice lattice, LandmassOwnership geometry, long residentArrays) {
			this.liveArrays = this.plan.coarseBytes(lattice.nodes()) + this.plan.heldRills(lattice.nodes());
			this.residentArrays = residentArrays;
			this.retainedGeometry = geometry.estimatedRetainedBytes();
			long required = HEADROOM + this.retainedGeometry + this.liveArrays;
			var observer = LandmassPreparation.this.arrayAdmissionsForTest;
			if (observer != null) observer.accept(new long[] { lattice.nodes(), this.liveArrays, required });
			this.admit(required, this.liveArrays);
		}

		void sampled(PreparationLattice lattice, LandmassOwnership geometry) {
			// The completed input owns its three float arrays and two byte arrays on either the sampling or restore path.
			sampling(lattice, geometry, SolverColumns.input(lattice.nodes(), this.regions));
		}

		void adaptive(long bytes) {
			resizeAdaptive(bytes, 0L);
		}

		// The graph callback is immediately followed by its real material handoff.
		// Consume the ticket before any callback so a retry cannot inherit a prior GC.
		void graphReady(FullModeWorkspace.Bound first, Consumer<FluvialPreparationProgress.MemoryDecision> decisions) {
			this.firstGraph = first;
			this.decisions = decisions;
			this.boundChecked = true;
		}

		private @Nullable AdmissionCollector.Reading bindPeak(FullModeWorkspace.Bound bound,
			HeapReservations.Handoff first, GraphCheck graph) {
			var basis = this.fixedReading;
			long upper = this.compiled == null ? Math.addExact(first.fixed(), bound.increment()) : this.schedule.upper();
			boolean proved = upper >= first.fixed();
			LatticeSampler.checkCancelled(graph.cancelled());
			AdmissionCollector.Reading reading = null;
			HeapReservations.Binding decision;
			try {
				decision = this.reservation.bind(first, upper, basis.available, basis.baseline, false, proved);
				if (decision.proved() && !decision.guaranteed() && !decision.refused() && upper <= decision.fixedBudget()
					&& upper <= decision.reading().maxHeap() - Origin.EDITOR.headroom(decision.reading().maxHeap())) {
					LatticeSampler.checkCancelled(graph.cancelled());
					reading = LandmassPreparation.this.admission.measure(LandmassPreparation.this.availableHeap,
						Math.max(0, upper - first.held()), !graph.wide() && this.reservation.soleHolder());
					LatticeSampler.checkCancelled(graph.cancelled());
					decision = this.reservation.bind(first, upper, basis.available, basis.baseline, reading.collectionRequested(), proved);
				}
			} catch (HeapReservations.Shortage revoked) {
				var denied = refusal(revoked, true);
				throw reading == null ? denied : denied.after(reading);
			}
			if (this.memoryMetrics) System.err.println("RTF_BINDING lower=" + first.fixed() + " upper=" + upper
				+ " pending=" + first.pending() + " available=" + decision.reading().available()
				+ " fixed=" + decision.fixedBudget() + " live=" + decision.liveBudget() + " held=" + first.held()
				+ " guaranteed=" + decision.guaranteed() + " phases=" + bound);
			// The ordinary fixed and live shortage path below remains the only refusal authority.
			this.protectedIsland = decision.guaranteed();
			this.decisions.accept(this.protectedIsland ? FluvialPreparationProgress.MemoryDecision.GUARANTEED
				: FluvialPreparationProgress.MemoryDecision.ON_DEMAND);
			return reading;
		}

		NativeAdaptivePreparation.GraphBudget graphAdmission(PreparationLattice lattice, BooleanSupplier cancelled)
			throws FluvialPreparationRefusedException {
			boolean wide = NativeAdaptivePreparation.censusColumns(lattice) > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT;
			boolean editor = LandmassPreparation.this.origin == Origin.EDITOR && !this.plan.profile.isFast();
			var required = new GraphCheck(cancelled, wide, editor, false, AdaptiveDrainage.IndexCost.NONE);
			var optional = new GraphCheck(cancelled, wide, false, true, AdaptiveDrainage.IndexCost.NONE);
			return (bytes, resident, material, allocation, deferred, increment, index) ->
				adaptiveGraph(bytes, lattice.nodes(), resident, material, allocation == AdaptiveDrainage.Allocation.RESUME,
					deferred, increment, allocation == AdaptiveDrainage.Allocation.OPTIONAL ? optional
						: index.reserved() == 0 ? required : new GraphCheck(cancelled, wide, editor, false, index));
		}

		// Between committed epochs resumeCoarse is followed only by timer/stage
		// bookkeeping and computing the next ProposalBudget. reserveRollback must
		// pass both checks before begin can grow a single backup. Keep the fixed
		// coarse reservation and any explicit validation or wide-frame demand.
		static long beforeProposalIncrement(long increment, int committed, int steps, boolean wide) {
			return !wide && committed > 0 && committed < steps && increment == Long.MAX_VALUE ? 0L : increment;
		}

		static long graphOverlap(long live, long stack, long previous, long snapshot) {
			// The solver's material carries the stack and the epoch carries the old projection
			// and saved transfer column. Saddle pages and belt sediment are separate.
			return Math.max(0, live - stack - previous - snapshot);
		}

		/** What of the graph and the live {@code material} is still there when this solve asks again. */
		private long lasting(long graph, long material, int nodes) {
			// A commit releases the rows and the floors that were saved for its epoch. What the proposal found stays.
			if (this.proposal != null) {
				return graph + Math.min(material, SolverColumns.settled(nodes, this.regions) + this.proposal.live() + this.proposal.bankLive());
			}
			// Behind the last epoch the graph and the columns of the network go one after another.
			return this.epoch == this.erosion.steps ? SolverColumns.published(nodes, this.regions) : graph + material;
		}

		private void adaptiveGraph(long bytes, int nodes, long residentGraph, long extraMaterial, boolean resumeMaterial, long deferred, long increment,
			GraphCheck graph) {
			// The settled columns survive every native graph call, including the final routing pass.
			// The callback knows which other arrays already exist at this allocation site.
			long permanentMaterial = SolverColumns.settled(nodes, this.regions);
			long material = Math.addExact(permanentMaterial, extraMaterial);
			boolean bound = this.epochs != null && this.compiled != null;
			if (bound) {
				long previous = this.proposal == null ? 0 : this.proposal.previous();
				long snapshot = this.proposal == null ? 0 : this.proposal.snapshot();
				material = Math.addExact(material, graphOverlap(this.epochs.live(), this.stackHeld, previous, snapshot));
			}
			long coarsePeak = this.liveArrays - this.adaptiveBytes;
			// The coarse solver is suspended throughout this synchronous graph operation. Its live
			// arrays are already in the heap reading. Always reserve the full coarse workspace
			// at handback, even when only validation can allocate before the next admission.
			// No sampled grid exists for a stand-alone graph callback.
			long residentCoarse = coarsePeak == 0 ? 0 : Math.addExact(this.residentArrays, material);
			long rills = Math.min(coarsePeak, this.plan.heldRills(nodes));
			long coarseBudget = coarsePeak - rills;
			boolean counted = bound && SolveBackends.countsEpochs(false);
			// Graph construction and the baseline fingerprint cannot open an epoch.
			// Before opening the transaction, reserveProposal replaces this window.
			long pages = -1L;
			if (resumeMaterial && this.compiled != null && this.epoch == 0 && increment == Long.MAX_VALUE) {
				if (counted) {
					var opening = this.epochs.envelope().bootstrap();
					long other = this.epochs.providerBytes();
					increment = Math.max(0L, persistentBytes(nodes) + other + opening.total() - residentCoarse);
					pages = opening.pages() + other;
				} else if (!graph.wide()) {
					// The reduced bound is valid only for the lifetime of this island's own segment.
					increment = bootstrapNeed(this.compiled.flow().materialProjectionBound(), this.epochs);
				}
			}
			var ending = this.network;
			this.network = null;
			if (ending == null && resumeMaterial && this.proposal == null && this.epochs != null
					&& this.compiled != null && this.erosion != null) {
				increment = beforeProposalIncrement(increment, this.epoch, this.erosion.steps, graph.wide());
			}
			// Behind the last epoch the window of the network, the pack and the joins takes the place of the whole proposal.
			boolean closing = ending != null && resumeMaterial && increment == Long.MAX_VALUE && (counted || !graph.wide())
				&& this.proposal == null && this.epochs != null && this.epoch == this.erosion.steps;
			if (closing) increment = ending.peak();
			long lasting = bound ? lasting(residentGraph, material, nodes) : 0L;
			boolean staged = resumeMaterial && !graph.wide() && increment != Long.MAX_VALUE;
			var window = FullModeWorkspace.Coarse.of(coarseBudget, residentCoarse,
				resumeMaterial && increment != Long.MAX_VALUE ? increment : 0L, staged);
			if (closing && this.memoryMetrics) System.err.println("RTF_NETWORK budget=" + coarseBudget + " resident=" + residentCoarse
				+ " capacity=" + window.capacity() + " retainedLease=" + this.epochs.live() + " " + ending);
			deferred = Math.addExact(deferred, window.deferred());
			long coarse = resumeMaterial ? Math.addExact(window.capacity(), rills) : residentCoarse;
			long workspace = Math.addExact(coarse, bytes);
			long charge = Math.addExact(HEADROOM + this.retainedGeometry, workspace);
			if (this.memoryMetrics && !graph.optional()) {
				this.requiredPeak = Math.max(this.requiredPeak, charge);
				if (!this.boundChecked && graph.editorRequired()) this.buildPeak = Math.max(this.buildPeak, charge);
				else if (!resumeMaterial) this.solvePeak = Math.max(this.solvePeak, charge);
				else if (ending == null && (increment != Long.MAX_VALUE && increment != 0 || graph.index().reserved() != 0)) {
					this.validationPeak = Math.max(this.validationPeak, charge);
				} else this.resumePeak = Math.max(this.resumePeak, charge);
			}
			if (this.memoryMetrics && graph.index().reserved() != 0) {
				System.err.println("RTF_CORRIDOR required=" + charge
					+ " index=" + graph.index().reserved() + " residentTail=" + graph.index().residentTail());
			}
			// Until the next graph admission the resumed graph cannot be allocated again.
			// Only permanent coarse arrays share that guarantee, not the loop's extra material.
			long completed = resumeMaterial
				? Math.addExact(residentGraph, Math.min(coarsePeak - this.residentArrays, permanentMaterial)) : 0L;
			// A live coarse array cannot spend graph, placement or rill workspace. During
			// graph operations the coarse solver is suspended and cannot allocate at all.
			long liveLimit = resumeMaterial ? Math.min(increment, window.capacity() - residentCoarse) : 0L;
			// Network scratch has an absolute material grant, not a second live-array credit.
			if (closing) liveLimit = 0;
			this.admit(charge, workspace, Math.addExact(residentCoarse - this.residentArrays, residentGraph) + graph.index().residentTail(),
				lasting, completed, deferred, liveLimit, graph);
			// No staged network handback on wide grids. Share only the rill
			// workspace actually funded at resume, before rill planning starts.
			if (graph.wide()) this.joinBank = resumeMaterial ? rills : 0;
			if (closing) {
				this.coarseRoom = Math.addExact(this.epochs.live(), ending.scratch());
				this.readerRetirement = ending.peak() - ending.heritage();
				this.joinBank = window.capacity() - residentCoarse - ending.joins() - ending.heritage();
			} else if (resumeMaterial && this.proposal == null) {
				this.coarseRoom = pages < 0L ? liveLimit : pages;
			}
			this.liveArrays = Math.addExact(coarsePeak, bytes);
			this.adaptiveBytes = bytes;
			if (counted && resumeMaterial) this.reservation.keep(true);
		}

		// The exact survey reads the existing frozen columns. Keep identity tables,
		// capture copies and all new assembly grants pending. On exit the late trace
		// merge and any fresh Q4 attempt must not inherit the survey-only credit.
		static long publicationHeld(long provider, long columns, long frozenColumns, boolean enter) {
			return Math.addExact(provider + columns, enter ? frozenColumns : 0L);
		}

		@Override
		public void handoff(long material, BooleanSupplier cancelled) {
			LatticeSampler.checkCancelled(cancelled);
			long retained = -1L;
			boolean enter = material > 0;
			if (this.compiled != null) {
				int nodes = this.outputDomain.nodes();
				long published = SolverColumns.published(nodes, this.regions);
				retained = publicationHeld(heldBehindRouting(), published, this.frozenColumns, enter);
				if (enter) {
					// PUBLICATION released the final Flow, corridor index, topology and traversal
					// buffers. A Q4 retry must resume the coarse account before allocating again.
					long columns = SolverColumns.input(nodes, this.regions) + published;
					this.core = Math.addExact(this.compiled.first() - this.passingGraph, Math.addExact(columns, material));
					// The frozen vector grant includes the rows and types from here on.
					this.parts.retire(RiverTable.PART, this.parts.bytes(RiverTable.PART));
					this.workspace = Math.addExact(this.core, this.frozen);
					this.publishedMaterial = material;
					this.schedule.remaining(Phase.EXACT, this.canRetry, this.materialFile != null);
				} else {
					// The rills are planned behind the survey, over the same columns and two of their own.
					this.workspace = Math.addExact(Math.addExact(this.core, this.frozen), this.plan.rillWorkspace(nodes, this.regions));
					retained = Math.addExact(retained, this.publishedMaterial);
				}
			}
			if (enter) {
				this.publicationBase = Math.addExact(this.workspace, HEADROOM + this.retainedGeometry);
				if (this.memoryMetrics) this.optional = 0;
			}
			if (this.memoryMetrics) System.err.println("RTF_HANDOFF enter=" + enter
				+ " required=" + (this.workspace + HEADROOM + this.retainedGeometry) + " material=" + material
				+ " frozenColumns=" + (enter ? this.frozenColumns : 0));
			long credit = retained;
			long held = Math.addExact(this.residentArrays + Math.max(0L, retained), Math.addExact(material, this.parts.live()));
			Runnable step = () -> attempt(held, () -> {
				this.reservation.handoffPublication(this.workspace, material, this.retainedGeometry, HEADROOM, this.fixedReading.available,
					this.fixedReading.baseline, credit, this.residentArrays);
				this.reservation.keep(false);
			});
			this.measured = false;
			try {
				step.run();
			} catch (HeapReservations.Shortage shortage) {
				boolean waits = waitsForOthers(shortage);
				if (shortage.othersInTheWay() && !waits) throw refusal(shortage, true);
				LatticeSampler.checkCancelled(cancelled);
				if (waits || recoverable(shortage)) {
					recover(shortage, cancelled, false, step);
					return;
				}
				var reading = reread(shortage.required());
				try {
					LatticeSampler.checkCancelled(cancelled);
					step.run();
				} catch (HeapRefusal revoked) {
					throw revoked.after(reading);
				} catch (HeapReservations.Shortage denied) {
					throw refusal(denied, true).after(reading);
				}
			}
		}

		private long gameSurveyLimit = Long.MAX_VALUE;

		/**
		 * Refuses background work that would lose its sampling and its census at the first routing. The figure is compared with both the fixed
		 * allowance and the live game budget. A player can come for the landmass meanwhile and is not held to an estimate.
		 */
		void requireRouting(FullModeMemoryForecast.Peak forecast, PreparationWork work) {
			long bytes = forecast.routingBytes();
			var reading = initialRoom(bytes);
			if (reading.available() >= bytes || !work.background()) return;
			if (this.reservations.observesReclamation()
					&& (withinFifth(bytes, reading.available()) || withinFifth(bytes, this.fixedReading.available))) {
				reading = reclaimInitial(reading);
				if (reading.available() >= bytes || !work.background()) return;
			}
			var refused = initialRefusal("Landmass computation", reading);
			refused.forecast = true;
			throw refused;
		}

		// Optional pages may use only the surplus above the forecast. The
		// actual grant goes through both limits in chargeParts, like proof pages.
		// Every later check counts the pages in use a second time beside that grant.
		void planPages(long peak) {
			long surplus = initialRoom(peak).available() - peak;
			this.pageBudget = Math.max(0, surplus - FullModeWorkspace.HEIGHT_PAGE_BYTES);
		}

		/**
		 * At the start others can have been in the way, or garbage that no collection had shown yet. The sampling can take minutes, so the pool is
		 * asked for once more behind it. That is the last use: the census fills the pages, and hardly anything behind the joins reads them.
		 */
		boolean planPagesAgain() {
			if (this.surveyPeak == 0L || this.heights != null) return false;
			refresh(this.reservations.snapshot(), freeHeapReading(), this.residentArrays);
			planPages(this.surveyPeak);
			return this.pageBudget > 0L;
		}

		void planSurvey(FullModeMemoryForecast.Input input, PreparationWork work) {
			var forecast = FullModeMemoryForecast.MODEL.estimate(input);
			requireRouting(forecast, work);
			long peak = this.surveyPeak = forecast.bytes();
			if (initialRoom(peak).available() >= peak) {
				planPages(peak);
			} else {
				var placement = input.placement();
				this.gameSurveyLimit = NativePublicationSurvey.boundedBytes(placement.layout(),
					placement.tileBytes(), PublicationMode.selected() == PublicationMode.HYBRID);
			}
		}

		@Override
		public long surveyLimit() {
			long held = this.reservation.guaranteedBytes();
			if (held != 0) return held - (this.workspace + HEADROOM + this.retainedGeometry);
			return this.publicationBase == 0 ? Long.MAX_VALUE : this.gameSurveyLimit;
		}

		@Override
		public boolean surveyLimitFromStart() {
			return this.reservation.guaranteedBytes() == 0 && this.publicationBase != 0 && this.gameSurveyLimit != Long.MAX_VALUE;
		}

		@Override
		public boolean reserve(long additionalBytes) {
			return reserve(additionalBytes, true);
		}

		@Override public boolean reserve(long additionalBytes, boolean required) {
			// A denial is thrown here too, and its identity tells it from the shortage of a reservation that a senior has revoked.
			Runnable grant = () -> {
				if (!this.reservation.reservePublication(additionalBytes, this.retainedGeometry, HEADROOM, this.fixedReading.available,
					this.fixedReading.baseline, required, shortage -> this.publicationShortage = shortage)) throw this.publicationShortage;
			};
			Runnable step = !required ? grant : () -> attempt(this.reservation.creditedBytes(), () -> {
				if (this.measured) this.reservation.withinRoom(grant); else grant.run();
			});
			try {
				long requested = Math.addExact(this.reservation.phaseBytes(), additionalBytes);
				boolean accepted = true;
				try {
					step.run();
				} catch (HeapReservations.Shortage shortage) {
					if (shortage != this.publicationShortage) throw shortage;
					accepted = false;
				}
				try {
					if (!accepted && required && (recoverable(this.publicationShortage) || waitsForOthers(this.publicationShortage))) {
						recover(this.publicationShortage, this.cancelled, false, step);
						accepted = true;
					}
				} finally {
					if (this.memoryMetrics) {
						long absolute = Math.addExact(Math.addExact(requested, this.retainedGeometry + HEADROOM), this.parts.bytes());
						if (required) {
							long mandatory = absolute - this.parts.bytes("height-pages") - this.reservation.optionalGrant();
							this.requiredPeak = Math.max(this.requiredPeak, mandatory);
							if (accepted) this.grantedPeak = Math.max(this.grantedPeak, absolute);
							else this.deniedPeak = Math.max(this.deniedPeak, absolute);
						}
						this.optional = this.reservation.optionalGrant();
						this.optionalPeak = Math.max(this.optionalPeak, this.optional);
						System.err.println("RTF_GRANT phase=survey mandatory=" + required + " delta=" + additionalBytes
							+ " required=" + absolute
							+ " protectedPeak=" + this.reservation.guaranteedBytes()
							+ " optional=" + this.optional + " accepted=" + accepted);
					}
				}
				return accepted;
			} catch (HeapReservations.Shortage revoked) {
				throw refusal(revoked, true);
			}
		}

		private long freeHeapReading() {
			return Math.max(0, LandmassPreparation.this.availableHeap.getAsLong());
		}

		/** Whether the heap has been read again for a denied grant since the last handoff. Mandatory grants then use the room of that handoff. */
		private boolean measured;

		@Override
		public AdmissionCollector.Reading measure(long bytes) {
			this.measured = true;
			return reread(bytes);
		}

		private AdmissionCollector.Reading reread(long bytes) {
			return this.naturalRecovery ? new AdmissionCollector.Reading(freeHeapReading(), false)
				: LandmassPreparation.this.admission.measure(LandmassPreparation.this.availableHeap, bytes, false);
		}

		@Override
		public HeapRefusal refusal(long bytes) {
			return refusal(this.publicationShortage, true);
		}

		@Override
		public void retainedPages(long bytes) {
			this.reservation.retainedPages(bytes);
		}

		@Override
		public void release() {
			this.reservation.releasePublication(this.workspace);
		}

		private void resizeAdaptive(long bytes, long liveAtThisCheck) {
			if (bytes == this.adaptiveBytes && liveAtThisCheck == 0L) return;
			long workspace = Math.addExact(this.liveArrays, bytes - this.adaptiveBytes);
			this.admit(Math.addExact(HEADROOM + this.retainedGeometry, workspace), workspace, liveAtThisCheck);
			this.liveArrays = workspace;
			this.adaptiveBytes = bytes;
		}

		void growth(PreparationLattice current, PreparationLattice next, long reclaimable, LandmassOwnership geometry) {
			this.liveArrays = this.plan.arrayHeapBytes(current, next) + this.plan.heldRills(next.nodes());
			// Candidate and river-map buffers can become unreachable during classification before the sampled result exists.
			this.residentArrays = Math.min(reclaimable, (long) Float.BYTES * current.nodes());
			this.retainedGeometry = geometry.estimatedRetainedBytes();
			long required = HEADROOM + this.retainedGeometry + this.liveArrays;
			var observer = LandmassPreparation.this.arrayAdmissionsForTest;
			if (observer != null) observer.accept(new long[] { next.nodes(), this.liveArrays, required, current.nodes() });
			this.admit(required, this.liveArrays);
		}

		private void reserve(long required, long workspace) {
			reserve(required, workspace, 0L, 0L, 0L, false, 0L, null);
		}

		private void reserve(long required, long workspace, long covered, long lasting, long completed, boolean staged, long liveLimit,
			@Nullable GraphCheck graph) {
			if (this.memoryMetrics && graph != null && !graph.optional() && (completed != 0 || this.protectedIsland)) {
				System.err.println("RTF_REQUIRED phase=graph attempt=" + this.attempt + " epoch=" + this.epoch
					+ " required=" + (required + this.parts.bytes()) + " protectedPeak=" + this.reservation.guaranteedBytes()
					+ " pending=" + (HEADROOM + Math.max(0L, workspace - this.residentArrays - covered))
					+ " completed=" + completed + " liveLimit=" + liveLimit);
			}
			this.reservation.admitSolve(required, workspace, this.residentArrays + lasting, HEADROOM, this.fixedReading.available,
				this.fixedReading.baseline, covered - lasting, Math.max(0L, completed - lasting), staged, liveLimit,
				graph == null ? AdaptiveDrainage.IndexCost.NONE : graph.index());
			this.workspace = workspace;
			observeAdmission(Math.addExact(required, this.parts.requiredBytes()));
		}

		private void observeAdmission(long required) {
			if (this.memoryMetrics) this.requiredPeak = Math.max(this.requiredPeak, required);
			var observer = LandmassPreparation.this.heapAdmissionsForTest;
			if (observer != null) observer.accept(required);
		}

		void liveWorkspace(int @Nullable [] workspace, Object... columns) {
			this.reservation.liveWorkspace(workspace, columns);
		}

		void liveIndex(int @Nullable [] tail, Object... columns) {
			this.reservation.liveWorkspace(true, tail, columns);
		}

		void checkRevoked() {
			var shortage = this.reservation.revoked();
			if (shortage != null) throw refusal(shortage, true);
		}

		private HeapRefusal refusal(HeapReservations.Shortage shortage, boolean settled) {
			var refused = new HeapRefusal("Landmass computation", "", this.plan.rule, shortage.required(),
				Math.max(0L, shortage.available()), settled, shortage);
			// A live projection leaves out the geometry, which is in the heap already. The whole need does not.
			if (shortage.projection != null) refused.geometry = this.retainedGeometry;
			return refused;
		}

		@Override public void close() {
			if (this.memoryMetrics) System.err.println("RTF_LEASE held=" + this.reservation.guaranteedBytes()
				+ " required=" + this.requiredPeak + " build=" + this.buildPeak + " solve=" + this.solvePeak
				+ " accepted=" + this.grantedPeak + " denied=" + this.deniedPeak
				+ " grantPeak=" + this.grantPeak + " grantStage=" + this.grantStage + " optionalPeak=" + this.optionalPeak
				+ " namedPeak=" + this.parts.peak() + " transientPeak=" + this.transientPeak + " lastPhase=" + this.pendingStage
				+ " validation=" + this.validationPeak + " resume=" + this.resumePeak + " sweepLimit=" + surveyLimit());
			try (var cleanup = new ReadyLeases.Cleanup()) {
				cleanup.add(this::releaseHeights);
				cleanup.add(this::releaseSolver);
				cleanup.add(this.parts::clear);
				if (!this.transferred) cleanup.add(this.reservation::close);
			}
		}

		private void releaseSolver() {
			try (var cleanup = new ReadyLeases.Cleanup()) {
				cleanup.add(this::releaseReaders);
				if (this.epochs != null) {
					cleanup.add(this.epochs::close);
					this.epochs = null;
				}
				if (this.materialFile != null) {
					var file = this.materialFile;
					this.materialFile = null;
					cleanup.add(() -> {
						try {
							file.close();
						} catch (IOException failure) {
							throw new java.io.UncheckedIOException(failure);
						}
					});
				}
			}
		}
	}

	/** settled: the shared collection and the fresh reading have already been taken for this refusal. */
	static final class HeapRefusal extends RuntimeException implements SolveControl.MemoryRefusal {
		private static final long serialVersionUID = 1L;
		private final String work, detail;
		private final QualityRule rule;
		private final long required, available;
		private final boolean settled;
		private final @Nullable HeapReservations.Shortage shortage;
		private final long heapUsed = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
		private boolean collectionRequested, collectionCompleted;
		/** Used only without a shortage, which carries its own. */
		private boolean alone;
		private boolean forecast;
		private long initialPeers;
		private long geometry;
		private @Nullable Stage allocationStage;
		private @Nullable HeapReservations.Forecast discovery;

		FluvialPreparationRefusedException domainFailure(FluvialQuality quality, BlockPos point) {
			if (this.discovery == null) {
				return FluvialPreparationRefusedException.canonical(report(Stage.DOMAIN, null, RefusalLog.discovery(point, reservedByOthers())),
					quality, point.getX(), point.getZ());
			}
			var reading = new HeapReservations.Forecast(this.discovery.peak(), this.discovery.available(),
				this.discovery.maxHeap(), this.discovery.used(), this.collectionRequested);
			reading.warn("DOMAIN", false, RefusalLog.discovery(point, reservedByOthers()));
			return FluvialPreparationRefusedException.memoryForecast(reading.minimumHeap(Origin.EDITOR), reading.maxHeap(), true);
		}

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
		HeapRefusal after(AdmissionCollector.Reading reading) {
			this.collectionRequested |= reading.collectionRequested();
			this.collectionCompleted |= reading.collectionCompleted();
			return this;
		}

		// Log only a terminal refusal. Optional graph pages and preview cache misses may recover.
		Refused report(Stage stage) {
			return report(stage, null, "");
		}

		private long reservedByOthers() {
			return this.shortage == null ? this.initialPeers : this.shortage.heldByOthers();
		}

		private Refused report(Run run, Plan plan, PreparationWork work) {
			return report(run.stage, plan.profile(), run.log.solve(plan, work, reservedByOthers()));
		}

		private Refused report(Stage stage, @Nullable ComputationProfile profile, String fields) {
			var live = this.shortage == null ? null : this.shortage.projection;
			long available = live == null ? this.available : Math.max(0L, live.available());
			org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").warn(
				"REALISTIC heap refusal: work={} requiredBytes={} availableBytes={} stage={} heapMaxBytes={} heapUsedBytes={} collectionRequested={} mode={} collectionCompleted={} lostBytes={}{}",
				this.work, this.required, available, this.allocationStage == null ? stage : this.allocationStage,
				live == null ? Runtime.getRuntime().maxMemory() : live.maxHeap(), live == null ? this.heapUsed : live.used(),
				this.collectionRequested, profile == null ? "UNKNOWN" : profile.isFast() ? "QUICK" : "FULL", this.collectionCompleted,
				this.shortage == null ? 0L : this.shortage.need().lostBytes(), fields);
			return outcome();
		}

		Refused outcome() {
			String held = this.shortage != null && this.shortage.othersInTheWay()
				? ", " + this.shortage.heldByOthers() + " reserved by other workspaces" : "";
			var need = this.shortage == null ? new MemoryNeed(this.required, true, this.alone) : this.shortage.need();
			return new Refused(FailureKind.NOT_ENOUGH_MEMORY, Scope.MACHINE_OR_SESSION,
				this.work + " needs " + this.required + " heap bytes; " + this.available + " available" + held + this.detail,
				null, new MemoryRequirement(this.rule, this.required, this.available, this.shortage,
					new MemoryNeed(need.bytes() + this.geometry, true, need.alone(), need.round(), this.forecast, need.lostBytes())), null, null);
		}
	}

	private static final class Run {
		private final RefusalLog log;
		private final PreparationProgressTracker tracker;
		private final BooleanSupplier cancelled;
		private final SolveControlAdapter.Controlled control;
		private volatile @Nullable HeapAllowance heap;
		private volatile Stage stage = Stage.DOMAIN;

		Run(PreparationWork work, @Nullable Consumer<FluvialPreparationProgress> progress) {
			Objects.requireNonNull(work);
			this.log = new RefusalLog(work::activeNanos);
			int priority = work.threadPriority();
			if (priority < Thread.MIN_PRIORITY || priority > Thread.MAX_PRIORITY) throw new IllegalArgumentException("Invalid preparation priority");
			this.cancelled = () -> {
				if (Thread.currentThread().isInterrupted() || work.cancelled()) return true;
				var held = this.heap;
				if (held != null) held.checkRevoked();
				return false;
			};
			this.tracker = new PreparationProgressTracker(progress == null ? ignored -> {} : progress, 1);
			this.control = new SolveControlAdapter(this.cancelled, this::step, this.tracker.erosionFraction(), this.tracker::checkpoint).controlled(work);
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
