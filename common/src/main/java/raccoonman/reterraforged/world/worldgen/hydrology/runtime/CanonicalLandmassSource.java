package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineDiscoveryLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandDisk;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.RefusedLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CommitGrant;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModeMemoryForecast;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModeProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryNeed;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryWaiter;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationWork;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * Persistent fixed-16 land topology, with raw-block fallback only for mixed lookup cells. Land whose identity exceeds a fixed
 * limit (review B B1) belongs to one refused plan per world, which keeps RTF's own rivers; it never throws into a lookup.
 * <p>
 * <b>Concurrency.</b> Lookups run on every chunk thread at once and take no source-wide lock. A lookup's confined state (its
 * resolver scope with the scope's terrain memo, its heap admission) lives for one call; nothing is kept per thread. What lookups
 * share is world-pure: the completed topology, the world's 16-grid LAND bits (which their nearest-land searches read instead of
 * memos of their own) and the stored index. A region flood runs on the asking thread, outside every lock; sampling workers only
 * look ahead for it. The topology is cleared, when a store holds it, only while no computation runs and no lookup is inside it.
 * Completed geometry reaches the store on the publisher's own thread ({@link StorePublisher}): no lookup and no computation
 * writes it, waits for it, or fails with it.
 */
public final class CanonicalLandmassSource implements LandmassSource {
    private static final org.apache.logging.log4j.Logger LOGGER = org.apache.logging.log4j.LogManager.getLogger("ReTerraForged");
    private static final Runnable NO_TERRAIN_CHECKPOINT = () -> {};
    static final String PUBLISHER_THREAD = "RTF-Fluvial-Geometry-Publisher";
    private static final int COARSE = 256, FINE = 16, SEA_REACH = 768, RATIO = COARSE / FINE;
    /** Farthest block of a 16-block cell from (x + 8, z + 8), rounded up: sqrt(8^2 + 8^2) = 11.3. */
    private static final int CELL_REACH = 12;
    /** Not a canonical identity version: the refused plan's id can never equal a landmass's. */
    private static final int REFUSED_IDENTITY = -1;
    /** Tiles of 32 by 32 grid nodes sampled ahead around each tile a flood enters. */
    private static final int FLOOD_PREFETCH_RING = 2;
    /**
     * How long a flood refused for other floods' heap waits for them to end before its refusal stands; the dedicated server's
     * watchdog leaves at most as much waiting out of a tick.
     */
    static final long FLOOD_ROOM_WAIT_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(5);
    /** In play: how long a flood waits for the ones that refused it to end, before it is enough to fit beside them. */
    private static final long FLOOD_TURN_WAIT_NANOS = TimeUnit.SECONDS.toNanos(30);
    /** With a store attached and nobody inside the topology, the shared LAND bits are dropped beyond this many tiles (24 MiB). */
    static final int IDLE_LAND_TILES = 65_536;
    private static final int RESIDENT_PLANS = 256, RESIDENT_BITMAP_PAGES = 64;
    private volatile int idleLandTiles = IDLE_LAND_TILES;
    private final GeneratorContext probe;
    private final LandmassPreparation preparation;
    /** The probe's terrain, safe on any thread: the sampling workers and every lookup's searches sample through it. */
    private final TerrainSurfaceSampler terrain;
    private final AtomicInteger active = new AtomicInteger();
    private final CoarseLandBitmap bitmap;
    private final long seed;
    private final boolean presetFastMode;
    private final IslandDomainFingerprint fingerprint;
    private final LinkedHashMap<String, Plan> plans = new LinkedHashMap<>();
    /** In the store, handed to the publisher, or given up by it until the next clear. */
    private final Set<ArtifactKey> publishedGeometry = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<RefusedLand.Patch> publishedRefusals = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
    /** Writes to the attached store, on its own thread; null without a store. */
    private volatile @Nullable StorePublisher publisher;
    /** Each takes back the mark of a publication that was given up; the next clear runs them, so what is flooded again is published again. */
    private final java.util.concurrent.ConcurrentLinkedQueue<Runnable> givenUp = new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** The place of a refused lookup, for the first lookup of the {@link #retry} that runs on that thread now. */
    private final Map<Thread, Long> retrySeniority = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile java.util.function.@Nullable LongConsumer stampProbe;
    private volatile @Nullable Runnable beforeCommitGrant;
    private final Plan refusedPlan;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean closingResources = new AtomicBoolean();
    /** Guards the three fields below: who uses the in-memory topology, and the clear that waits for them. */
    private final Object topologyUse = new Object();
    private int computations, insideTopology;
    /** A computation's end asked for the clear; it runs as soon as nobody is inside and nothing is queued for the store. */
    private boolean clearWanted;
    private volatile @Nullable GeodesicOwnershipStore geometryStore;
    private volatile @Nullable LandmassStore landmassStore;
    private volatile boolean sealedCoverage;
    /** The landmass the attached store seeded first: the spawn landmass of the world's prepared landscape. */
    private volatile @Nullable String seededSpawn;
    private volatile raccoonman.reterraforged.world.worldgen.hydrology.domain.@Nullable LandSamplers samplingPool;
    private final LongSupplier availableHeap;
    private final AdmissionCollector admission;
    /** The process-wide account of temporary flood and solve workspaces, unless a fixture supplies its own. */
    private final HeapReservations reservations;
    private final java.util.concurrent.atomic.AtomicLong peakFloodRequirement = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.LongAdder topologyClears = new java.util.concurrent.atomic.LongAdder();

    /** Test hook: the largest heap requirement any lookup's flood asked admission for. */
    long peakFloodRequirementForTest() { return this.peakFloodRequirement.get(); }
    private volatile LongSupplier storeHeap = AdmissionCollector::freeHeap, publisherClock = System::nanoTime;

    public CanonicalLandmassSource(Preset preset, HolderGetter<Noise> noises, long seed) {
        this(preset, noises, seed, false);
    }

    public CanonicalLandmassSource(Preset preset, HolderGetter<Noise> noises, long seed, boolean authorRills) {
        this(preset, seed, openProbe(preset, noises, seed), new LandmassPreparation(preset.copy(), noises, seed, authorRills));
    }

    private static GeneratorContext openProbe(Preset preset, HolderGetter<Noise> noises, long seed) {
        if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) throw new IllegalArgumentException("REALISTIC hydrology is turned off");
        return GeneratorContext.makeUncached(preset.copy(), noises, seed, 3, 0, 2, null);
    }

    /** The probe belongs to this source; the preparation owns a separate context for each call. */
    CanonicalLandmassSource(Preset preset, long seed, GeneratorContext probe, LandmassPreparation preparation) {
        this(preset, seed, probe, preparation, CanonicalLandmassSource::availableHeap, AdmissionCollector.shared(), HeapReservations.shared());
    }

    CanonicalLandmassSource(Preset preset, long seed, GeneratorContext probe, LandmassPreparation preparation, LongSupplier availableHeap) {
        this(preset, seed, probe, preparation, availableHeap, AdmissionCollector.shared());
    }

    CanonicalLandmassSource(Preset preset, long seed, GeneratorContext probe, LandmassPreparation preparation, LongSupplier availableHeap,
        AdmissionCollector admission) {
        this(preset, seed, probe, preparation, availableHeap, admission, new HeapReservations(admission));
    }

    CanonicalLandmassSource(Preset preset, long seed, GeneratorContext probe, LandmassPreparation preparation, LongSupplier availableHeap,
        AdmissionCollector admission, HeapReservations reservations) {
        this.availableHeap = Objects.requireNonNull(availableHeap);
        this.admission = Objects.requireNonNull(admission);
        this.reservations = Objects.requireNonNull(reservations);
        this.probe = Objects.requireNonNull(probe);
        this.preparation = Objects.requireNonNull(preparation);
        this.terrain = TerrainSurfaceSampler.heightmap(probe.generator.getHeightmap());
        this.seed = seed;
        this.presetFastMode = preset.fluvialErosion().fastMode;
        this.fingerprint = IslandDomainFingerprint.from(preset);
        this.bitmap = new CoarseLandBitmap((x, z) -> {
            check();
            return bitmapLand(x / COARSE, z / COARSE);
        }, RESIDENT_BITMAP_PAGES);
        long sentinel = HydrologyDomainDescriptor.pack(Integer.MIN_VALUE / COARSE, Integer.MIN_VALUE / COARSE);
        this.refusedPlan = new Plan(HydrologyDomainId.create(seed, this.fingerprint, Integer.MIN_VALUE, Integer.MIN_VALUE, REFUSED_IDENTITY).value(),
            sentinel, CoarseMask.of(COARSE, new long[] {sentinel}), new Refused("TOO_LARGE", LandmassPreparation.overLimitMessage(preparation.topology().limits())));
    }

    /** The one plan of every point whose land identity a fixed limit refused. */
    public Plan refusedPlan() { return this.refusedPlan; }

    /** Called before the world starts using the source. A stored index is never warmed by sampling at open. */
    public synchronized void attachStore(LandmassStore store) throws IOException {
        check();
        if (this.geometryStore != null) throw new IllegalStateException("Geometry store is already attached");
        if (!store.identity().equals(FluvialRepository.Identity.ofWorld(this.probe.preset, this.seed, store.world().prodAlgorithmVersion()))) {
            throw new IllegalArgumentException("Geometry store belongs to another world");
        }
        var geometry = store.geometryStore(this.fingerprint, this.storeHeap);
        var refused = this.preparation.topology().refused();
        for (var patch : geometry.refusals()) {
            refused.add(patch);
            this.publishedRefusals.add(patch);
        }
        // The store first: a publication object is made only once the publisher is there, and takes the store when it is made.
        this.geometryStore = geometry;
        this.landmassStore = store;
        this.sealedCoverage = store.world().seal() != null;
        this.seededSpawn = store.world().seeded().isEmpty() ? null : store.world().seeded().getFirst().domainId();
        this.publisher = new StorePublisher(PUBLISHER_THREAD, this::publicationsSettled, this.publisherClock);
    }

    public CoarseLandBitmap bitmap() { return this.bitmap; }

    @Override public HeapReservations reservations() { return this.reservations; }

    /** The same effective snapshot used when a live flight chooses its preparation budget. */
    public EffectiveFluvialSettings effectiveSettings(int nodeBudget) {
        return this.preparation.effectiveSettings(nodeBudget);
    }

    /** One terrain-only sample. The screen keeps its own bounded cache and never fills a gameplay bitmap page. */
    public boolean screenLand(int blockX, int blockZ) {
        beginLookup();
        try {
            var sample = new TerrainSurfaceSampler.Sample();
            this.terrain.sample(blockX, blockZ, sample);
            return sample.land();
        } finally {
            endLookup();
        }
    }

    /** Passively reads only already-published coarse projections of the attached store. */
    public GeodesicOwnershipStore.@Nullable ScreenView screenGeometry() {
        var store = this.geometryStore;
        return store == null ? null : store.screenView();
    }

    /** The landmass the attached store seeded first, or null without a store or seeded entries. */
    public @Nullable String seededSpawnLandmass() { return this.seededSpawn; }

    public long geodesicBuilds() { return this.preparation.topology().geodesicStats().buildCount(); }
    @Override public boolean supportsCellDiscovery() { return true; }
    @Override public int discoveryCellSize() { return FINE; }
    @Override public boolean supportsInPlaceSuspension() { return true; }
    @Override public boolean presetFastMode() { return this.presetFastMode; }

    @Override
    public boolean hasStoredStandard(String domainId) {
        var store = this.landmassStore;
        if (store == null) return false;
        var saved = store.screenEntry(domainId);
        return saved != null && saved.state() == LandmassStore.ScreenEntryState.CURRENT && saved.entry() != null
            && saved.entry().ready() && saved.entry().profile().equals(ComputationProfile.STANDARD);
    }

    @Override
    public List<Plan> locate(int gx, int gz) {
        return withLookup(lookup -> lookup.locate(gx, gz));
    }

    @Override
    public CoarseHints coarseHints() {
        return (gx, gz, discarded, checkpoint) -> withLookup(discarded,
            checkpoint == null ? NO_TERRAIN_CHECKPOINT : checkpoint, lookup -> lookup.locate(gx, gz));
    }

    @Override
    public CellDiscovery discoverCell(int cellX, int cellZ, int reachBlocks) {
        return this.discoverCell(cellX, cellZ, reachBlocks, () -> false);
    }

    @Override
    public CellDiscovery discoverCell(int cellX, int cellZ, int reachBlocks, BooleanSupplier discarded) {
        return this.discoverCell(cellX, cellZ, reachBlocks, discarded, NO_TERRAIN_CHECKPOINT);
    }

    @Override
    public CellDiscovery discoverCell(int cellX, int cellZ, int reachBlocks, BooleanSupplier discarded, Runnable beforeTerrainSample) {
        return withLookup(discarded, beforeTerrainSample, lookup -> lookup.discoverCell(cellX, cellZ, reachBlocks));
    }

    /**
     * The canonical owner of raw LAND for a spawn anchor. Distant hillslope witnesses are not canonical attachments.
     * Returns its id, {@link CellDiscovery#UNOWNED} for an unowned block, or null after a fixed-limit refusal.
     */
    public @Nullable String landOwner(int x, int z) {
        return withLookup(lookup -> lookup.landOwner(x, z));
    }

    private void restore(GeodesicOwnershipStore geometry, Plan plan, Work work) {
        withLookup(lookup -> {
            lookup.restore(geometry, plan, work);
            return null;
        });
    }

    /** Lookups run concurrently, outside every source-wide lock, each with state of its own for this call; close waits for the ones in flight. */
    private <T> T withLookup(java.util.function.Function<Lookup, T> call) {
        return withLookup(() -> false, NO_TERRAIN_CHECKPOINT, call);
    }

    private <T> T withLookup(BooleanSupplier discarded, Runnable beforeTerrainSample, java.util.function.Function<Lookup, T> call) {
        beginLookup();
        Lookup lookup = null;
        try {
            lookup = new Lookup(discarded, Objects.requireNonNull(beforeTerrainSample));
            if (!this.retrySeniority.isEmpty()) {
                Long kept = this.retrySeniority.remove(Thread.currentThread());
                if (kept != null) lookup.stamp = kept;
            }
            T found = call.apply(lookup);
            if (discarded.getAsBoolean()) throw new CancellationException("Landmass discovery discarded");
            return found;
        } finally {
            try {
                if (lookup != null) lookup.release();
                // A lookup over open sea never enters the topology, and its searches store LAND bits all the same.
                if (!this.closed.get() && this.geometryStore != null && this.preparation.topology().landTiles() > this.idleLandTiles) {
                    synchronized (this.topologyUse) {
                        if (this.insideTopology == 0) topologyIdle(false);
                    }
                }
            } finally {
                endLookup();
            }
        }
    }

    private void beginLookup() {
        synchronized (this.active) {
            check();
            this.active.incrementAndGet();
        }
    }

    private void endLookup() {
        if (this.active.decrementAndGet() == 0) synchronized (this.active) { this.active.notifyAll(); }
    }

    /**
     * LAND at a node of the 256-block grid for the bitmap, from any thread and under no lock: the shared LAND bits, then the
     * store's known sample, then the terrain. A bitmap page keeps its own bits, so nothing is stored for it here.
     */
    private boolean bitmapLand(int gridX, int gridZ) {
        int known = this.preparation.topology().landBits().peek(gridX * RATIO, gridZ * RATIO);
        if (known >= 0) return known == 1;
        var store = this.geometryStore;
        try {
            if (store != null) {
                int stored = store.coarseSample(gridX, gridZ);
                if (stored >= 0) return stored == 1;
            }
        } catch (IOException failure) { throw unavailable(failure); }
        var sample = new TerrainSurfaceSampler.Sample();
        this.terrain.sample(gridX * COARSE, gridZ * COARSE, sample);
        return sample.land();
    }

    /**
     * The confined state of one lookup, for one call: its resolver scope with the scope's terrain memo, and its heap admission.
     * Its nearest-land searches keep no memo: they read the world's shared LAND bits, which every lookup fills and reads.
     */
    private final class Lookup {
        private final BooleanSupplier discarded;
        private final TerrainSurfaceSampler lookupTerrain;
        private final boolean prefetch;
        private CanonicalLandmassResolver.@Nullable Scope resolver;
        private final TerrainSurfaceSampler sampler = (x, z, output) -> resolver().sample(x, z, output);
        private final raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions.LandBits bits = preparation.topology().landBits();
        private final NearestCoarseLand coarse = NearestCoarseLand.over(COARSE, this::coarseLand, this::cancelled);
        private long admittedHeap = Long.MAX_VALUE, retainedAtAdmission, lastRequired;
        private HeapReservations.Snapshot reservedAtAdmission = reservations.snapshot();
        private HeapReservations.@Nullable Reservation reservation;
        /**
         * This lookup's place among the floods, taken when it first enters the topology: older floods are senior in the heap
         * account too. The retry of a lookup that was refused for other floods' heap takes the refused lookup's place.
         */
        private long stamp;
        private boolean inside, baselineRead;

        Lookup(BooleanSupplier discarded, Runnable beforeTerrainSample) {
            this.discarded = Objects.requireNonNull(discarded);
            this.prefetch = beforeTerrainSample == NO_TERRAIN_CHECKPOINT;
            this.lookupTerrain = this.prefetch ? terrain : new CanonicalLandmassResolver.CheckedTerrain(terrain, beforeTerrainSample);
        }

        private CanonicalLandmassResolver.Scope resolver() {
            if (this.resolver == null) {
                readBaseline();
                this.resolver = preparation.topology().resolver().scope(
                    new IslandDomainResolver.Request(seed, fingerprint, 0, 0, this.lookupTerrain, this::cancelled, ignored -> {}),
                    preparation.topology(), bytes -> admit(bytes, CanonicalLandmassResolver.SCOPE_MEMO_BYTES), this.prefetch);
            }
            return this.resolver;
        }

        /** Closed, interrupted, or (thrown as the memory refusal it is) asked to give its heap to an older flood. */
        private boolean cancelled() {
            if (this.discarded.getAsBoolean()) return true;
            giveWayIfAsked();
            return CanonicalLandmassSource.this.cancelled();
        }

        private void checkDiscovery() {
            if (cancelled()) throw new CancellationException("Landmass discovery cancelled");
        }

        /**
         * An older flood needs the heap this lookup's flood holds: the lookup unwinds with the memory refusal that names it, and
         * waits for it in admitAgain holding nothing. Asked at every cancellation check and before every step of its workspace.
         */
        private void giveWayIfAsked() {
            var held = this.reservation;
            if (held == null) return;
            var shortage = held.revoked();
            if (shortage != null) {
                throw LandmassUnavailableException.memory("Geodesic discovery gives way to an older flood that needs its heap ("
                    + shortage.heldByOthers() + " bytes reserved by it)", this.lastRequired, new MemoryNeed(this.lastRequired, true, false), shortage);
            }
        }

        List<Plan> locate(int gx, int gz) {
            beginDiscovery();
            if (!this.coarse.isLand(gx, gz)) return List.of();
            var point = point(Math.multiplyExact(gx, COARSE), Math.multiplyExact(gz, COARSE));
            if (point == null) return List.of();
            if (point.refused()) return List.of(refusedPlan);
            return point.owner() == null ? List.of() : List.of(plan(point.owner()));
        }

        @Nullable String landOwner(int x, int z) {
            beginDiscovery();
            Site found;
            try {
                var representative = resolver().projectKnownLand(x, z, this::hasOwnedSample);
                found = representative == null ? null : point(representative.x(), representative.z());
            } catch (FineDiscoveryLimitException | LandmassLimitException limit) {
                publishLater(null);
                return null;
            }
            if (found != null && found.refused()) return null;
            return found == null || found.owner() == null ? CellDiscovery.UNOWNED : found.owner().id().value();
        }

        CellDiscovery discoverCell(int cellX, int cellZ, int reachBlocks) {
            beginDiscovery();
            if (reachBlocks < 0) throw new IllegalArgumentException("Negative discovery reach");
            int x = Math.multiplyExact(cellX, FINE), z = Math.multiplyExact(cellZ, FINE);
            var normal = normalCell(x, z, reachBlocks);
            if (normal != null) return normal;
            Map<String, Plan> relevant = new LinkedHashMap<>();
            int reach = Math.max(reachBlocks, SEA_REACH);
            long minX = Math.floorDiv((long) x - reach, COARSE), maxX = Math.floorDiv((long) x + FINE - 1 + reach, COARSE);
            long minZ = Math.floorDiv((long) z - reach, COARSE), maxZ = Math.floorDiv((long) z + FINE - 1 + reach, COARSE);
            // Holds all coarse LAND within SEA_REACH of any block of the cell.
            List<CoarseSite> coarseLand = new ArrayList<>();
            for (long gz = minZ; gz <= maxZ; gz++) for (long gx = minX; gx <= maxX; gx++) {
                checkDiscovery();
                long distanceX = Math.max(x - gx * COARSE, Math.max(0, gx * COARSE - ((long) x + FINE - 1)));
                long distanceZ = Math.max(z - gz * COARSE, Math.max(0, gz * COARSE - ((long) z + FINE - 1)));
                if (distanceX * distanceX + distanceZ * distanceZ > (long) reach * reach) continue;
                if (!this.coarse.isLand((int) gx, (int) gz)) continue;
                int px = Math.toIntExact(gx * COARSE), pz = Math.toIntExact(gz * COARSE);
                var found = point(px, pz);
                Plan owner = found == null ? null : found.refused() ? refusedPlan : found.owner() == null ? null : plan(found.owner());
                if (owner != null) add(relevant, owner);
                coarseLand.add(new CoarseSite(px, pz, owner));
            }
            var sample = new TerrainSurfaceSampler.Sample();
            LandDisk fineLand = null;
            String[] owners = new String[FINE * FINE];
            boolean[] coarseSeaSuppression = new boolean[owners.length];
            BitSet unattached = null;
            for (int dz = 0; dz < FINE; dz++) for (int dx = 0; dx < FINE; dx++) {
                checkDiscovery();
                int px = Math.addExact(x, dx), pz = Math.addExact(z, dz);
                this.sampler.sample(px, pz, sample);
                if (sample.land()) {
                    Site found;
                    try {
                        var witness = resolver().witnessForKnownLand(px, pz, this::hasOwnedSample);
                        if (witness instanceof CanonicalLandmassResolver.UnattachedWitness far) {
                            // The native census takes this branch only when the nearest aligned sample is not LAND.
                            // A distant refusal has no owner to certify a hillslope in its stored product.
                            found = far.nearestIsLand() ? null : point(far.x(), far.z());
                            if (found != null && found.owner() != null) {
                                if (unattached == null) unattached = new BitSet();
                                unattached.set(dz * FINE + dx);
                            } else found = null;
                        } else found = witness == null ? null : point(witness.x(), witness.z());
                    } catch (FineDiscoveryLimitException | LandmassLimitException limit) {
                        publishLater(null);
                        found = Site.REFUSED;
                    }
                    if (found != null && found.refused()) {
                        owners[dz * FINE + dx] = refusedPlan.id();
                        add(relevant, refusedPlan);
                    } else if (found == null || found.owner() == null) owners[dz * FINE + dx] = CellDiscovery.UNOWNED;
                    else {
                        Plan owner = plan(found.owner());
                        owners[dz * FINE + dx] = owner.id();
                        add(relevant, owner);
                    }
                } else {
                    owners[dz * FINE + dx] = CellDiscovery.UNOWNED;
                    var coarseSea = nearest(coarseLand, px, pz);
                    if (coarseSea != null) {
                        if (coarseSea.owner() == null) throw new IllegalStateException("Coarse SEA ownership has no LAND source");
                        owners[dz * FINE + dx] = coarseSea.owner().id();
                        coarseSeaSuppression[dz * FINE + dx] = true;
                    } else {
                        // Review B M3: one disk around the cell proves open ocean for all 256 blocks; only a cell with 16-grid LAND within
                        // reach of some block searches block by block, in the same disk.
                        if (fineLand == null) fineLand = this.bits.disk(x + FINE / 2, z + FINE / 2, CELL_REACH, SEA_REACH, this::fineLand, this::checkDiscovery);
                        var near = fineLand.hasLand() ? fineLand.nearest(px, pz) : java.util.OptionalLong.empty();
                        if (near.isPresent()) {
                            var found = point(Math.multiplyExact(HydrologyDomainDescriptor.unpackX(near.getAsLong()), FINE),
                                Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(near.getAsLong()), FINE));
                            if (found != null && !found.refused() && found.owner() != null && found.owner().canonicalKind().orElseThrow() == LandmassKind.FINE_ONLY) {
                                Plan owner = plan(found.owner());
                                owners[dz * FINE + dx] = owner.id();
                                add(relevant, owner);
                            }
                        }
                    }
                }
            }
            return new CellDiscovery(new ArrayList<>(relevant.values()), null, ExactOwnership.fromBlocks(FINE, owners, coarseSeaSuppression, unattached));
        }

        /** What {@link NearestCoarseLand#nearestWithin} answers for SEA_REACH, from the LAND nodes this lookup has already found. */
        private static @Nullable CoarseSite nearest(List<CoarseSite> land, int x, int z) {
            CoarseSite best = null;
            long bestSquare = (long) SEA_REACH * SEA_REACH;
            for (var site : land) {
                long dx = (long) site.x() - x, dz = (long) site.z() - z, square = dx * dx + dz * dz;
                if (square > bestSquare || square == bestSquare && best != null && (site.x() > best.x() || site.x() == best.x() && site.z() >= best.z())) continue;
                best = site;
                bestSquare = square;
            }
            return best;
        }

        /** A conservative proof for both possible raw LAND and SEA branches, with no terrain sampling. */
        private @Nullable CellDiscovery normalCell(int x, int z, int requestedReach) {
            var store = geometryStore;
            if (store == null || (long) x + FINE > Integer.MAX_VALUE || (long) z + FINE > Integer.MAX_VALUE) return null;
            try {
                GeodesicOwnershipStore.Point first = null;
                for (int dz : new int[] {0, FINE}) for (int dx : new int[] {0, FINE}) {
                    checkDiscovery();
                    var found = store.findPoint(x + dx, z + dz);
                    if (found.isEmpty()) return null;
                    var value = found.get();
                    if (first == null) first = value;
                    else if (!Objects.equals(ownerId(first), ownerId(value)) || !first.key().equals(value.key())) return null;
                }
                var owner = first.owner();
                Plan plan = owner == null ? null : plan(owner);
                boolean coarseOwner = owner != null && owner.canonicalKind().orElseThrow() == LandmassKind.COARSE;
                boolean covered = false;
                int reach = Math.max(requestedReach, SEA_REACH);
                long minX = Math.floorDiv((long) x - reach, COARSE), maxX = Math.floorDiv((long) x + FINE - 1 + reach, COARSE);
                long minZ = Math.floorDiv((long) z - reach, COARSE), maxZ = Math.floorDiv((long) z + FINE - 1 + reach, COARSE);
                for (long gz = minZ; gz <= maxZ; gz++) for (long gx = minX; gx <= maxX; gx++) {
                    checkDiscovery();
                    long px = gx * COARSE, pz = gz * COARSE;
                    long dx = Math.max(x - px, Math.max(0, px - ((long) x + FINE - 1)));
                    long dz = Math.max(z - pz, Math.max(0, pz - ((long) z + FINE - 1)));
                    if (dx * dx + dz * dz > (long) reach * reach) continue;
                    int land = knownCoarse(store, (int) gx, (int) gz);
                    if (land < 0) return null;
                    if (land == 0) continue;
                    if (!coarseOwner || !plan.coarseLand().contains((int) gx, (int) gz)) return null;
                    long farX = Math.max(Math.abs(px - x), Math.abs(px - ((long) x + FINE - 1)));
                    long farZ = Math.max(Math.abs(pz - z), Math.abs(pz - ((long) z + FINE - 1)));
                    if (farX * farX + farZ * farZ <= (long) SEA_REACH * SEA_REACH) covered = true;
                }
                if (coarseOwner && !covered) return null;
                return new CellDiscovery(plan == null ? List.of() : List.of(plan), null,
                    ExactOwnership.constant(FINE, plan == null ? CellDiscovery.UNOWNED : plan.id()));
            } catch (IOException failure) { throw unavailable(failure); }
        }

        /**
         * Review B m9: a coarse sample the store knows is read from it once and then kept in the shared LAND bits, for every
         * lookup; a sample nobody knows stays unknown (-1) and is not sampled here.
         */
        private int knownCoarse(GeodesicOwnershipStore store, int gx, int gz) throws IOException {
            int known = this.bits.peek(gx * RATIO, gz * RATIO);
            if (known >= 0) return known;
            int land = store.coarseSample(gx, gz);
            if (land >= 0) this.bits.store(gx * RATIO, gz * RATIO, land == 1);
            return land;
        }

        /** LAND at a 256-grid node: the shared LAND bits, then the store's known sample, then the terrain. */
        private boolean coarseLand(int gx, int gz) {
            try {
                var store = geometryStore;
                int known = store == null ? this.bits.peek(gx * RATIO, gz * RATIO) : knownCoarse(store, gx, gz);
                return known >= 0 ? known == 1 : this.bits.land(gx * RATIO, gz * RATIO, this.lookupTerrain);
            } catch (IOException failure) { throw unavailable(failure); }
        }

        /** LAND at a 16-grid node: the shared LAND bits, then a point the store holds (stored points are LAND), then the terrain. */
        private boolean fineLand(int gx, int gz) {
            int known = this.bits.peek(gx, gz);
            if (known >= 0) return known == 1;
            try {
                var store = geometryStore;
                if (store != null && store.findPoint(gx * FINE, gz * FINE).isPresent()) {
                    this.bits.store(gx, gz, true);
                    return true;
                }
            } catch (IOException failure) { throw unavailable(failure); }
            return this.bits.land(gx, gz, this.lookupTerrain);
        }

        /** Refused land counts as owned: a projection stops on it exactly as it would on land with an identity. */
        private boolean hasOwnedSample(int x, int z) {
            var sample = point(x, z);
            return sample != null && (sample.refused() || sample.owner() != null);
        }

        private @Nullable Site point(int x, int z) {
            var store = geometryStore;
            try {
                if (store != null) {
                    var saved = store.findPoint(x, z);
                    if (saved.isPresent()) return new Site(saved.get().owner(), false);
                }
            } catch (IOException failure) { throw unavailable(failure); }
            // From here the lookup is inside the in-memory topology: it may flood, wait for a flood, build an ownership.
            boolean entered = enterTopology();
            try {
                Optional<GeodesicOwnership> found;
                try {
                    found = resolver().ownershipAt(x, z);
                } catch (FineDiscoveryLimitException | LandmassLimitException limit) {
                    publishLater(null);
                    return Site.REFUSED;
                }
                if (found.isEmpty()) return null;
                GeodesicOwnership ownership = found.get();
                publishLater(ownership);
                var region = ownership.region();
                int node = region.indexOfFine(x / FINE, z / FINE);
                if (node < 0) throw new IllegalStateException("A completed region lost its lookup point");
                return new Site(ownership.ownerAtNode(node), false);
            } finally {
                if (entered) leaveTopology();
            }
        }

        private boolean enterTopology() {
            if (this.inside) return false;
            this.inside = true;
            if (this.stamp == 0) this.stamp = reservations.stamp();
            var probe = stampProbe;
            if (probe != null) probe.accept(this.stamp);
            synchronized (topologyUse) {
                // The flood allowance includes 48 MiB beyond the memo. Keep up to 32 MiB for the next lattice.
                if (insideTopology++ == 0 && computations == 0 && this.prefetch && samplingPool != null) {
                    preparation.topology().landBits().keepHeights();
                }
            }
            return true;
        }

        private void leaveTopology() {
            this.inside = false;
            synchronized (topologyUse) {
                if (--insideTopology == 0) topologyIdle(true);
            }
        }

        /**
         * Inside the topology, with the ownership this lookup found, or null after a refusal: when that is news to the store,
         * the publisher is handed what the topology has completed. The lookup writes nothing and waits for nothing.
         */
        private void publishLater(@Nullable GeodesicOwnership found) {
            if (publisher == null) return;
            if (found != null) {
                if (publishedGeometry.contains(found.key())) return;
            } else if (publishedRefusals.containsAll(preparation.topology().refused().patches())) return;
            handOver();
        }

        void restore(GeodesicOwnershipStore geometry, Plan plan, Work work) {
            beginDiscovery();
            try {
                var saved = geometry.findPoint(plan.startBlockX(), plan.startBlockZ());
                if (saved.isPresent() && preparation.topology().ownerships().stream()
                    .noneMatch(known -> known.key().equals(saved.get().regionKey()))) {
                    var restored = geometry.load(saved.get().regionKey());
                    // It came from the store: nothing to write, so nobody hands it to the publisher once it is in memory.
                    publishedGeometry.add(restored.key());
                    readBaseline();
                    preparation.topology().remember(restored, () -> cancelled() || work.cancelled(), bytes -> admit(bytes, 0));
                }
            } catch (IOException failure) { throw unavailable(failure); }
        }

        private void beginDiscovery() {
            checkDiscovery();
        }

        /**
         * The heap account, what the topology retains and free heap, read once, before the first thing of this lookup that can
         * need heap (its resolver scope, a restore). Free heap is read last: a workspace another flood allocates, or a region the
         * topology gains, between two of the readings is then missing from free heap without being credited to this lookup, so
         * the three together can only understate its room. A lookup the store answers never comes here: it reads no heap and
         * takes none of the topology's locks. The caller holds no lock.
         */
        private void readBaseline() {
            if (this.baselineRead) return;
            this.baselineRead = true;
            this.reservedAtAdmission = reservations.snapshot();
            this.retainedAtAdmission = preparation.topology().retainedBytes();
            this.admittedHeap = availableHeap.getAsLong();
        }

        /**
         * Inside a flood or a cache publication, so it only refuses. Free heap counts garbage nobody has collected; the caller takes
         * the shared collection through {@link #admitAgain} once it holds nothing. The requirement is everything retained since
         * this lookup read free heap, as before, with the scope's memo allowance. The reservation is only this lookup's own
         * temporary workspace: not the memo allowance, not the regions other lookups publish meanwhile, and nothing at all while
         * the workspace is small or the lookup only waits.
         */
        private void admit(long absoluteBytes, long allowanceInIt) {
            long allowance = 48L << 20;
            long required = allowance + Math.max(0, absoluteBytes - this.retainedAtAdmission);
            peakFloodRequirement.accumulateAndGet(required, Math::max);
            long workspace = Math.max(0, absoluteBytes - allowanceInIt - preparation.topology().retainedBytes());
            var held = this.reservation;
            if (held == null && workspace >= HeapReservations.FLOOR_BYTES) held = this.reservation = this.stamp != 0 ? reservations.open(this.stamp) : reservations.open();
            if (held != null) {
                this.lastRequired = required;
                giveWayIfAsked();
                try {
                    held.admitFlood(required, workspace, allowance + allowanceInIt, this.admittedHeap, this.reservedAtAdmission);
                } catch (HeapReservations.Shortage shortage) {
                    throw refusal(required, shortage);
                }
            }
            // A growth the account admitted fits the reading; everything else is checked against it here. Garbage in it is not in the way.
            if (required > this.admittedHeap && !reservations.fitsAfterCollection(held, required)) {
                throw refusal(required, held != null ? held.refusal(required, this.admittedHeap, this.reservedAtAdmission)
                    : reservations.refusal(this.stamp, required, this.admittedHeap, this.reservedAtAdmission));
            }
        }

        /**
         * Other floods in the way: unwind, holding nothing, and wait for them in admitAgain. Otherwise the requirement does not
         * fit this heap even alone, and the refusal stands unless a collection finds room.
         */
        private LandmassUnavailableException refusal(long required, HeapReservations.Shortage shortage) {
            long available = Math.max(0L, shortage.available());
            // Only a growing workspace has to leave the reserve free. Anything else is compared with all free heap, and waits for no more.
            var need = shortage.besideReserve() ? shortage.need() : new MemoryNeed(required, false, shortage.need().alone());
            if (!shortage.othersInTheWay()) {
                return LandmassUnavailableException.memory("Geodesic discovery needs " + required + " heap bytes; " + available + " available", required,
                    need, null);
            }
            return LandmassUnavailableException.memory("Geodesic discovery needs " + required + " heap bytes; " + available
                + " available, " + shortage.heldByOthers() + " reserved by other workspaces", required, need, shortage);
        }

        /** The call is over, however it ended: its workspace is released (and reported to the collector). */
        void release() {
            var held = this.reservation;
            this.reservation = null;
            if (held != null) held.close();
        }
    }

    /** Coarse samples this source asked its store for (review B m9). */
    long storedCoarseSamples() { return this.geometryStore == null ? 0 : this.geometryStore.stats().coarseSamples(); }

    /** Test hook: the bound of the shared LAND bits, in tiles, instead of {@link #IDLE_LAND_TILES}. */
    void idleLandTiles(int tiles) { this.idleLandTiles = tiles; }

    /** Test hook: how often the in-memory topology was dropped because the store holds it. */
    long topologyClears() { return this.topologyClears.sum(); }

    private static @Nullable String ownerId(GeodesicOwnershipStore.Point point) { return point.owner() == null ? null : point.owner().id().value(); }

    private record Site(@Nullable HydrologyDomainDescriptor owner, boolean refused) {
        static final Site REFUSED = new Site(null, true);
    }

    /** A LAND node of the 256-block grid at its block, and the plan it belongs to, null without an owner. */
    private record CoarseSite(int x, int z, @Nullable Plan owner) {}

    /**
     * Hands the publisher everything the topology has completed that nobody handed over yet: refused land, then the ownerships
     * in the order the topology lists them. The mark is what makes each one handed over once. Nothing here writes or waits.
     */
    private void handOver() {
        var out = this.publisher;
        if (out == null) return;
        var topology = this.preparation.topology();
        for (var patch : topology.refused().patches()) {
            // At most one distinct mask per refused node. Do not allocate and sort bucketKeys just to count them.
            long maskBytes = Math.multiplyExact((long) patch.nodeCount(), 32L + Long.BYTES * RefusedLand.Patch.MASK_WORDS);
            if (this.publishedRefusals.add(patch) && !out.submit(new RefusalPublication(patch), maskBytes)) {
                this.publishedRefusals.remove(patch);
                return;
            }
        }
        for (var ownership : topology.ownerships()) {
            if (!handOver(out, ownership)) return;
        }
    }

    private boolean handOver(StorePublisher out, GeodesicOwnership ownership) {
        if (!this.publishedGeometry.add(ownership.key()) || out.submit(new GeometryPublication(ownership), ownership.retainedBytes())) return true;
        this.publishedGeometry.remove(ownership.key());
        return false;
    }

    /** A write that failed for the store's heap is worth trying again once free heap, read after the shared collection, covers it. */
    private boolean storeHeapCovers(Throwable failure) {
        return !(failure instanceof GeodesicOwnershipStore.MemoryRefusedException memory)
            || this.admission.reread(this.storeHeap, memory.requiredBytes()) >= memory.requiredBytes();
    }

    /** On the publisher's thread: the store does not hold it, and it is not tried again before the next clear. */
    private void gaveUp(String what, Throwable failure, Runnable unmark) {
        if (this.closed.get() && failure instanceof CancellationException) return;
        this.givenUp.add(unmark);
        LOGGER.warn("REALISTIC hydrology: {} could not be written to the world's store ({}); it is kept in memory for now, and the land is "
            + "flooded again when it is needed after that", what, failure.toString());
    }

    private final class GeometryPublication implements StorePublisher.Publication {
        private final GeodesicOwnershipStore store = Objects.requireNonNull(geometryStore);
        private final GeodesicOwnership ownership;

        GeometryPublication(GeodesicOwnership ownership) { this.ownership = ownership; }

        @Override public void write() throws IOException { this.store.publish(this.ownership); }
        @Override public boolean worthTrying(Throwable last) { return storeHeapCovers(last); }

        @Override
        public void over(@Nullable Throwable failure) {
            if (failure == null) return;
            var region = this.ownership.region();
            var key = this.ownership.key();
            var published = publishedGeometry;
            gaveUp("the geometry of the land region at " + region.anchorBlockX() + ", " + region.anchorBlockZ(), failure,
                () -> published.remove(key));
        }
    }

    private final class RefusalPublication implements StorePublisher.Publication {
        private final GeodesicOwnershipStore store = Objects.requireNonNull(geometryStore);
        private final RefusedLand.Patch patch;

        RefusalPublication(RefusedLand.Patch patch) { this.patch = patch; }

        @Override public void write() throws IOException { this.store.publishRefusal(this.patch); }

        @Override
        public void over(@Nullable Throwable failure) {
            if (failure != null) gaveUp("the record of land a size limit refused", failure, () -> publishedRefusals.remove(this.patch));
        }
    }

    /** On the publisher's thread, when nothing is left for it to try: the store holds what it was given, so the clear may run. */
    private void publicationsSettled() {
        synchronized (this.topologyUse) {
            if (this.insideTopology == 0) topologyIdle(false);
        }
    }

    /**
     * Under topologyUse, with no lookup inside the topology: when the last one has left it and when a computation ends (then
     * {@code retry}: the requests that were in flight have ended, so what failed to be written and has waited long enough gets
     * its next try), when a lookup ends over the bound of the LAND bits, and when the publisher has nothing left to try.
     * <p>
     * A clear that a computation's end asked for runs as soon as no computation runs, nobody is inside and nothing is queued for
     * the store or being written to it: a region must be in the store before memory drops it, or the next lookup would flood it
     * again. What failed to be written gets its last try first, and the clear waits for that try, not for anything after it.
     */
    private void topologyIdle(boolean retry) {
        if (this.closed.get()) return;
        var out = this.publisher;
        if (out == null) return;
        if (retry) out.retryDue();
        if (this.computations != 0) return;
        var topology = this.preparation.topology();
        if (this.clearWanted && !out.retryLast() && out.pending() == 0) {
            // Completed regions that no lookup has found since have not been handed over yet.
            handOver();
            if (out.pending() == 0) {
                clearTopology();
                return;
            }
        }
        if (topology.landTiles() > this.idleLandTiles) topology.clearLandBits();
    }

    /** Under topologyUse, with no computation running, no lookup inside and nothing pending for the store. */
    private void clearTopology() {
        this.clearWanted = false;
        this.preparation.topology().clear();
        // What the store does not hold is handed over again when it is flooded again.
        for (Runnable unmark = this.givenUp.poll(); unmark != null; unmark = this.givenUp.poll()) unmark.run();
        this.topologyClears.increment();
    }

    private Plan plan(HydrologyDomainDescriptor descriptor) {
        String id = descriptor.id().value();
        synchronized (this.plans) {
            Plan known = this.plans.get(id);
            if (known != null) return known;
        }
        Plan created = new Plan(id,
            HydrologyDomainDescriptor.pack(descriptor.canonicalAnchorX() / descriptor.coarseSpacing(), descriptor.canonicalAnchorZ() / descriptor.coarseSpacing()),
            CoarseMask.of(descriptor.coarseSpacing(), descriptor.coarseLandMask()), null, descriptor);
        synchronized (this.plans) {
            Plan known = this.plans.putIfAbsent(id, created);
            if (known != null) return known;
            if (this.plans.size() > RESIDENT_PLANS) this.plans.pollFirstEntry();
            return created;
        }
    }

    @Override
    public Outcome compute(Plan plan, Work work) {
        return compute(plan, work, null);
    }

    long aheadBytes(Plan plan, int budget, boolean fast, int workers) {
        var quality = this.effectiveSettings(budget).effective().namedQuality().orElse(null);
        var rule = quality == null ? new LandmassPreparation.Budget(budget) : new LandmassPreparation.Named(quality);
        var planned = this.preparation.plan(plan.identity(), rule, fast ? ComputationProfile.FAST : ComputationProfile.STANDARD);
        return planned instanceof LandmassPreparation.Plan ready
            ? FullModeMemoryForecast.ahead(this.preparation, ready, this.probe, workers, this.reservations.regions()) : 0L;
    }

    Outcome compute(Plan plan, Work work, @Nullable CommitGrant grant) {
        Objects.requireNonNull(plan.identity(), "Canonical computation needs a complete identity");
        synchronized (this.topologyUse) {
            check();
            this.computations++;
        }
        try {
            GeodesicOwnershipStore geometry = this.geometryStore;
            if (geometry != null) {
                try {
                    restore(geometry, plan, work);
                } catch (LandmassUnavailableException refused) {
                    if (!admitAgain(refused, work)) throw refused;
                    retry(refused, () -> {
                        restore(geometry, plan, work);
                        return null;
                    });
                }
            }
            var effective = this.effectiveSettings(work.nodeBudget()).effective();
            FluvialQuality quality = effective.namedQuality().orElse(null);
            LandmassPreparation.QualityRule rule = quality == null ? new LandmassPreparation.Budget(effective.nodeBudget()) : new LandmassPreparation.Named(quality);
            ComputationProfile profile = work.profile();
            var planning = this.preparation.plan(plan.identity(), rule, profile);
            if (planning instanceof LandmassPreparation.Refused refused) return refusal(refused);
            var control = new PreparationWork() {
                @Override public @Nullable CommitGrant commitGrant() { return grant; }
                @Override public boolean background() { return work.background(); }
                @Override public MemoryWaiter waiter() { return work.waiter(); }
                @Override public int attemptNumber() { return work.attemptNumber(); }
                @Override public long parkedNanos() { return work.parkedNanos(); }
                @Override public long activeNanos() { return work.activeNanos(); }
                @Override public boolean reportNativeProgress() { return !profile.isFast(); }
                @Override public int checkpoint(boolean await) { return work.checkpoint(await); }
                @Override public int threadPriority() { return work.threadPriority(); }
                @Override public boolean cancelled() { return CanonicalLandmassSource.this.cancelled() || work.cancelled(); }
            };
            var samplingPlan = (LandmassPreparation.Plan) planning;
            var result = this.preparation.compute(samplingPlan, control,
                profile.isFast() ? progress -> work.progress(progress.stage().name(), progress.totalProgress())
                    : FullModeProgress.forLandmass(samplingPlan, effective, work.workers(), work::activeNanos, work::progress),
                null, this.reservations);
            if (result instanceof LandmassPreparation.Refused refused) return refusal(refused);
            if (result instanceof LandmassPreparation.Cancelled) throw new CancellationException("Landmass computation cancelled");
            var computed = (LandmassPreparation.Computed) result;
            var probe = this.beforeCommitGrant;
            if (grant != null && probe != null) probe.run();
            if (control.cancelled()) throw new CancellationException("Landmass computation cancelled before storage");
            List<ArtifactKey> durableGeometry = List.of();
            if (this.sealedCoverage) {
                if (geometry == null) throw new IllegalStateException("Sealed landmass has no geometry store");
                try {
                    for (var ownership : computed.geometryArtifacts()) geometry.publish(ownership, grant);
                } catch (IOException failure) {
                    StoredLandmassKeeper.checkMemoryFailure(failure);
                    throw new UncheckedIOException("Cannot publish geometry for " + plan.id(), failure);
                }
                durableGeometry = computed.geometryArtifacts().stream().map(GeodesicOwnership::key).distinct().toList();
            } else {
                var out = this.publisher;
                if (out != null) for (var ownership : computed.geometryArtifacts()) {
                    if (!handOver(out, ownership)) break;
                }
            }
            return new Computed(computed.stored(), computed.storedFormHash(), computed.inputContentHash(), computed.lattice().enclosed(),
                computed.riverContinents(), new Timing(computed.timings().totalMillis(), computed.timings().sampleMillis(), computed.timings().solveMillis(), 0,
                    computed.timings().finishMillis()), durableGeometry, computed.rills(), samplingPlan.profile());
        } finally {
            // With a store, memory holds the topology only for the computations and lookups that use it: the store answers the rest.
            synchronized (this.topologyUse) {
                if (--this.computations == 0) this.preparation.topology().landBits().releaseHeights();
                if (this.computations == 0 && this.geometryStore != null) {
                    this.clearWanted = true;
                    if (this.insideTopology == 0) topologyIdle(true);
                }
            }
        }
    }

    /**
     * Review A M3: a memory refusal from {@link #locate}, {@link #discoverCell} or a restore is retried once, after the shared
     * collection, by a caller that holds neither this source's monitor nor the overlay's locate lock. Not synchronized. A refusal
     * for the heap of other floods first waits, holding nothing, until those floods have ended ({@link #FLOOD_ROOM_WAIT_NANOS}).
     */
    @Override
    public boolean admitAgain(LandmassUnavailableException refused) {
        return admitAgain(refused, null);
    }

    @Override
    public boolean waitsUntilRoom(LandmassUnavailableException refused) {
        return refused.memoryNeed().known() && this.admission.inPlay();
    }

    /**
     * In play only. A refusal would fail the chunk, the arrival or the tick for a shortage of the moment, so this waits on the server
     * thread too: like the wait for a landmass, the overlay tells the watchdog. The rules are those of {@link FlightMemory}.
     */
    @Override
    public boolean awaitRoom(LandmassUnavailableException refused, Supplier<MemoryWaiter> waiter, long waitNanos) {
        long begun = this.reservations.nanoTime();
        var shortage = refused.getCause() instanceof HeapReservations.Shortage named ? named : null;
        LongSupplier heap = refused.getCause() instanceof GeodesicOwnershipStore.MemoryRefusedException ? this.storeHeap : this.availableHeap;
        var need = refused.memoryNeed();
        Supplier<MemoryWaiter> asking = () -> this.cancelled() ? MemoryWaiter.STOPPED : waiter.get();
        boolean collected = false;
        while (asking.get().waits()) {
            long waited = this.reservations.nanoTime() - begun;
            boolean turn = shortage == null || waited >= FLOOD_TURN_WAIT_NANOS || this.reservations.awaitRoom(shortage, this::cancelled, 0L);
            if (turn && heap.getAsLong() >= refused.requiredHeapBytes() && this.reservations.fits(need)) return true;
            var ground = this.reservations.ground(need, List.of());
            if (waited >= waitNanos || ground != null && (ground.certain() || collected && asking.get().endsInDecision())) return false;
            if (this.reservations.makeRoom(need, asking, waited) != null) collected = true;
            else this.reservations.pause(TimeUnit.MILLISECONDS.toNanos(50));
        }
        return false;
    }

    private boolean admitAgain(LandmassUnavailableException refused, @Nullable Work work) {
        if (refused.requiredHeapBytes() < 0 || this.closed.get()) return false;
        if (refused.getCause() instanceof HeapReservations.Shortage shortage && !awaitRoom(shortage, work)) return false;
        LongSupplier heap = refused.getCause() instanceof GeodesicOwnershipStore.MemoryRefusedException ? this.storeHeap : this.availableHeap;
        BooleanSupplier stopped = () -> this.cancelled() || work != null && work.cancelled();
        return this.admission.collectForDiscovery(heap, refused.requiredHeapBytes(), stopped) >= refused.requiredHeapBytes();
    }

    private boolean awaitRoom(HeapReservations.Shortage shortage, @Nullable Work work) {
        if (work == null) return this.reservations.awaitRoom(shortage, this::cancelled, FLOOD_ROOM_WAIT_NANOS);
        BooleanSupplier cancelled = () -> this.cancelled() || work.cancelled();
        return this.reservations.awaitRoom(shortage, cancelled, FLOOD_ROOM_WAIT_NANOS, wait -> LandmassScheduler.awaitRestoreRoom(() -> {
            boolean room = wait.getAsBoolean();
            if (cancelled.getAsBoolean()) throw new CancellationException("Landmass computation cancelled");
            return room;
        }));
    }

    /**
     * The first lookup of {@code call} keeps the place of the lookup {@code refused} refused for other floods' heap, so nothing
     * that began later is its senior. Each retry has its own place (or none), and restores the enclosing retry's unused place
     * when it ends.
     */
    @Override
    public <T> T retry(LandmassUnavailableException refused, Supplier<T> call) {
        Thread self = Thread.currentThread();
        long stamp = refused.getCause() instanceof HeapReservations.Shortage shortage ? shortage.seniority() : 0;
        Long outer = stamp == 0 ? this.retrySeniority.remove(self) : this.retrySeniority.put(self, stamp);
        try {
            return call.get();
        } finally {
            if (outer != null) this.retrySeniority.put(self, outer);
            else this.retrySeniority.remove(self);
        }
    }

    @Override
    public boolean waitsForOtherFloods(LandmassUnavailableException refused) {
        return refused.memoryRefusal() && refused.getCause() instanceof HeapReservations.Shortage shortage && shortage.othersInTheWay();
    }

    /** Test hook: told the place of every lookup when it enters the topology. */
    void stampProbe(java.util.function.@Nullable LongConsumer probe) { this.stampProbe = probe; }

    /** Test hook after the solve drains, before any synchronous store operation. */
    void beforeCommitGrant(Runnable probe) { this.beforeCommitGrant = probe; }

    /** Test hook, before {@link #attachStore}: the clock the publisher of the attached store measures its retries with. */
    synchronized void publisherClock(LongSupplier clock) {
        if (this.geometryStore != null) throw new IllegalStateException("The geometry store is already attached");
        this.publisherClock = Objects.requireNonNull(clock);
    }

    /** Test hook, before {@link #attachStore}: the free-heap reading the attached geometry store refuses against. */
    synchronized void storeHeap(LongSupplier heap) {
        if (this.geometryStore != null) throw new IllegalStateException("The geometry store is already attached");
        this.storeHeap = Objects.requireNonNull(heap);
    }

    static LandmassUnavailableException memoryFailure(LandmassPreparation.Refused refused) {
        var memory = Objects.requireNonNull(refused.memory());
        return LandmassUnavailableException.memory(refused.kind() + ": " + refused.message(), memory.requiredBytes(), memory.need(), memory.shortage());
    }

    static Refused refusal(LandmassPreparation.Refused refused) {
        if (!refused.reproducible()) {
            String message = refused.kind() + ": " + refused.message();
            if (refused.memory() != null) throw memoryFailure(refused);
            if (refused.kind() == LandmassPreparation.FailureKind.NOT_ENOUGH_MEMORY) {
                throw LandmassUnavailableException.memory(message, null);
            }
            if (refused.kind() == LandmassPreparation.FailureKind.ADAPTIVE_SUPPORT_UNCERTIFIED) {
                throw LandmassUnavailableException.arcStorage(message);
            }
            throw new LandmassUnavailableException(message);
        }
        return new Refused(refused.kind().name(), refused.message(), refused.kind());
    }

    private static long availableHeap() { return AdmissionCollector.freeHeap(); }

    private static void add(Map<String, Plan> plans, Plan plan) { plans.putIfAbsent(plan.id(), plan); }
    private static LandmassUnavailableException unavailable(IOException cause) {
        String message = "Geodesic lookup is unavailable: " + cause.getMessage();
        return StoredLandmassKeeper.unavailable(message, cause);
    }
    private boolean cancelled() { return this.closed.get() || Thread.currentThread().isInterrupted(); }
    private void check() { if (cancelled()) throw new CancellationException("Landmass source closed"); }

    /**
     * The 16-grid LAND samples of floods are taken ahead of them by this many workers of the source's own pool (0: none); the
     * overlay passes its exploration's waiting-worker limit. Nobody waits for a worker, so its threads are daemons at
     * {@link #SAMPLER_PRIORITY} and end when idle.
     */
    @Override
    public synchronized void samplingWorkers(int workers) {
        if (workers < 0) throw new IllegalArgumentException("Negative sampling workers");
        check();
        this.preparation.topology().samplingPool(null, 0);
        if (this.samplingPool != null) this.samplingPool.close();
        this.samplingPool = null;
        if (workers == 0) return;
        var pool = new raccoonman.reterraforged.world.worldgen.hydrology.domain.LandSamplers(workers, SAMPLER_PRIORITY, "RTF-Fluvial-Flood-Sampler");
        this.samplingPool = pool;
        this.preparation.topology().samplingPool(pool, FLOOD_PREFETCH_RING);
    }

    /**
     * Normal priority, as the chunk threads that wait for the flood. Below it the workers starve exactly when the machine is
     * busy: the flood then samples everything itself, and on Windows each worker it wakes still takes a processor from it for a
     * moment, which made a first touch beside 16 busy threads slower than with no workers at all. The property is for experiments.
     */
    static final int SAMPLER_PRIORITY = Integer.getInteger("reterraforged.fluvial.samplerPriority", Thread.NORM_PRIORITY);

    /** Lookups in flight now. */
    int activeLookups() { return this.active.get(); }

    LandmassPreparation.@Nullable Readback reserveReadback(String domainId, Computed computed, Runnable releaseCaches, Work work, CommitGrant grant) {
        var store = this.landmassStore;
        if (store == null) return null;
        return grant.readback(this.reservations, StoredLandmassKeeper.publicationBytes(computed, store.hasEntry(domainId)),
            this.availableHeap, this.admission, releaseCaches, work::cancelled, work::waiter);
    }

    long publicationBytes() {
        var out = this.publisher;
        return out == null ? 0 : out.retainedBytes();
    }

    /** Test hook: what the publisher has done so far; all zero without a store. */
    StorePublisher.Counts publications() {
        var out = this.publisher;
        return out == null ? new StorePublisher.Counts(0, 0, 0, 0) : out.counts();
    }

    /** Test hook: why the publisher's latest failed try failed, or null. */
    @Nullable Throwable lastPublicationFailure() {
        var out = this.publisher;
        return out == null ? null : out.lastFailure();
    }

    /** Test hook: waits until the publisher has nothing left to try. */
    boolean awaitPublications(long nanos) throws InterruptedException {
        var out = this.publisher;
        return out == null || out.awaitSettled(nanos);
    }

    @Override public void stopBackgroundPublication() {
        var geometry = this.geometryStore;
        if (geometry != null) geometry.stopProjectionWrites();
        var out = this.publisher;
        if (out != null) out.discardUnstarted();
    }

    @Override public void cancelPending() {
        synchronized (this.active) {
            this.closed.set(true);
        }
        var geometry = this.geometryStore;
        if (geometry != null) geometry.stopReaders();
        this.stopBackgroundPublication();
    }

    @Override public void close() {
        if (!this.closingResources.compareAndSet(false, true)) return;
        cancelPending();
        // Cancelled lookups leave at their next checkpoint. Keep the probe alive until the last admitted reader leaves.
        boolean interrupted = false;
        synchronized (this.active) {
            while (this.active.get() > 0) {
                try {
                    this.active.wait();
                } catch (InterruptedException stopped) {
                    interrupted = true;
                }
            }
        }
        try {
            this.retrySeniority.clear();
            // Let an admitted checkpoint finish within the deadline before revoking further publication.
            var out = this.publisher;
            if (out != null && !out.close()) LOGGER.debug("REALISTIC geometry checkpoint did not complete within the close budget");
            if (this.geometryStore != null) this.geometryStore.closeWhenIdle();
            synchronized (this) {
                this.preparation.topology().samplingPool(null, 0);
                // Workers stop at their next 64 samples and are waited for; none may sample the probe after it is closed.
                if (this.samplingPool != null) this.samplingPool.close();
                this.probe.close();
                this.preparation.topology().clear();
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
