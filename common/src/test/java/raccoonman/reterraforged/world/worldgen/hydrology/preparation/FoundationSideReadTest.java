package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ChunkedVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CompactStoredReader;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BaseOverridePage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class FoundationSideReadTest {
    private static final int SEED = 42;

    @BeforeAll static void bootstrap() { FluvialTransportTestBootstrap.bootstrap(); }

    @Test void reopenTheAcceptedSolveAfterItsLastCensusBorrow(@TempDir Path root) throws Exception {
        var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
        preset.world().continent.continentType = ContinentType.MULTI;
        preset.rivers().rillsEnabled = true;
        preset.fluvialErosion().fastMode = false;
        var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
        // Extend the integration fixture by one off-grid arm beyond the 64-step attachment range.
        CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96
            || z == 1 && x > 96 && x <= 166;
        var store = FluvialPreparationServiceTest.store(root.resolve("formal"));
        var path = root.resolve("private.vec");
        FluvialPreparationResult result;
        List<ArtifactKey> keys;
        var before = new ArrayList<byte[]>();
        Side side;
        try (var live = new LiveSolve(request, land)) {
            var service = CanonicalWorldFixture.service(store, 1, () -> 512L << 20, land, new AtomicInteger());
            service.computeForTest((plan, ordinal) -> {
                assertEquals(0, ordinal.intValue());
                try {
                    return live.solve(plan);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            });
            result = service.prepare(request, PreparationWork.fixed(1, Thread.NORM_PRIORITY - 1, () -> false), ignored -> {});
            var entry = result.manifest().island(0);
            var geometry = result.canonicalLandmasses().get(entry.domainId()).geometryKeys();
            assertEquals(1, geometry.size());
            assertNotNull(entry.rills());
            assertEquals(live.computed.storedFormHash(), entry.storedFormHash());
            keys = List.of(geometry.getFirst(), entry.rasterKey(), entry.vectorsKey(), entry.rills(), result.manifestKey());
            for (var key : keys) before.add(Files.readAllBytes(result.storeDirectory().resolve(key.fileName())));
            side = live.write(path, entry.rasterKey());
        }

        var identity = FluvialRepository.Identity.of(preset, SEED);
        try (var formal = FluvialRepository.open(result.storeRoot(), result.manifestKey(), identity, 96)) {
            assertEquals(result.manifest().contentHash(), formal.manifest().contentHash());
            var island = formal.overlay().islands().getFirst();
            assertEquals(side.rills(), island.rills());
            var key = formal.manifest().island(0).rasterKey();
            try (var shared = reopen(path, store, key, side, island.reader())) {
                // No open compact channel, native owner, solver or renderer remains here.
                compare(island.reader(), shared, side);
            }
        }
        for (int i = 0; i < keys.size(); i++) {
            var name = keys.get(i).fileName();
            assertArrayEquals(before.get(i), Files.readAllBytes(result.storeDirectory().resolve(name)), name);
        }
        System.out.printf("N7 worldHash=%s stored=%s formalVectors=%d privateVectors=%d sha256=%s filesUnchanged=%d%n",
            Long.toUnsignedString(result.manifest().contentHash()), result.manifest().island(0).storedFormHash(),
            before.get(2).length, Files.size(path), side.digest(), keys.size());
    }

    private record Run(int z, int left, int right, Kind kind, boolean unattached) {}
    private record Side(ChangeSet.Identity id, ArtifactFingerprint digest, RillPlan rills, int units,
                        List<BaseOverridePage> bases, Bounds frame, List<Run> runs, byte[] canonical, byte[] proof, byte[] facts) {}

    /** The service publishes the five ordinary artifacts before the test relinquishes this one prepared input. */
    private static final class LiveSolve implements AutoCloseable {
        private final FluvialPreparationRequest request;
        private final GeneratorContext world;
        private NativeAdaptivePreparation adaptive;
        private SolveBackends.PreparedInput prepared;
        private LandmassPreparation.Computed computed;

        LiveSolve(FluvialPreparationRequest request, CanonicalWorldFixture.Land land) {
            this.request = request;
            world = CanonicalWorldFixture.context(request.preset(), SEED, land, new AtomicInteger());
        }

        LandmassPreparation.Computed solve(LandmassPreparation.Plan plan) throws IOException {
            assertNull(prepared, "The side reader must not start another solve");
            assertEquals(ComputationProfile.STANDARD, plan.profile());
            var descriptor = plan.descriptor();
            var map = world.generator.getHeightmap();
            int budget = plan.rule().nodeBudget();
            var settings = request.effectiveSettings().withNodeBudget(budget).effective();
            var climate = SolveBackends.runoffPresetFingerprint(request.preset(), settings);
            var owner = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(map), () -> false);
            owner.prepare();
            owner.beginSamplingAttempt();
            var metrics = new LatticeSampler.SamplingMetrics(climate == null ? null :
                (heightmap, grid, samples) -> FluvialDriverSampler.climateRunoff(heightmap, grid, SEED, climate,
                    SolveControl.NONE, samples));
            LatticeSampler.SampledLattice completed;
            try (var scheduler = HydrologyScheduler.production(1)) {
                completed = LatticeSampler.sampleCanonicalGrowing(world, plan.coverageLattice(), descriptor, scheduler,
                    () -> false, ignored -> {}, budget, (current, next, reclaimable, added) -> {}, null, true, owner, metrics);
            }
            var grid = completed.lattice();
            var sampled = completed.sampled();
            var sampleHash = SampledInputFingerprint.of(grid, sampled, () -> false);
            var limits = plan.nativeLimits(grid, NativeAdaptivePreparation.censusColumns(grid), budget);
            adaptive = new NativeAdaptivePreparation(world, descriptor, owner.adaptiveScope(), grid, sampled,
                limits, SEED, climate == null ? request.inputFingerprint() : climate, bytes -> assertTrue(bytes >= 0),
                (bytes, resident, material, kind, deferred, increment, index) -> {}, 0, null);
            adaptive.publicationMemory(bytes -> true);
            int seed = FluvialInputFingerprint.solverSeed(SEED, settings.evolutionSeed());
            prepared = SolveBackends.input(world, grid, sampled, settings, settings.runoffProfile(),
                ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION, SEED, climate, seed, 1, SolveControl.NONE,
                Thread::new, TerrainBlockSource.Options.NONE, adaptive, completed.climate(), request.strata());
            var result = RillPreparation.solve(prepared, map, descriptor.id().value());
            var solved = result.core().withCurrentStoredFormVersion();
            assertFalse(solved.empty);
            assertEquals(0, solved.excludedNodes);
            assertNotNull(result.plan());
            computed = new LandmassPreparation.Computed(descriptor, grid,
                PreparedOwnership.ofBounded(grid, solved.stored, () -> false), solved,
                SampledInputFingerprint.bindRunoff(sampleHash, settings.runoffProfile(), solved),
                sampled.riverContinents(), sampled.landNodes(), sampled.unitsPerNormalized(), sampled.seaLevel(),
                completed.growthSteps(), 1, new LandmassPreparation.Timings(0, 0, 0, 0),
                owner.geometryArtifacts(), owner.subgridStats(), result.plan());
            return computed;
        }

        Side write(Path path, ArtifactKey raster) throws IOException {
            var solved = computed.coreResult();
            var form = solved.stored;
            int units = computed.unitsPerNormalized();
            var id = new ChangeSet.Identity(ChangeSet.Arm.G_CANDIDATE,
                new ChangeSet.Terrain(SEED, "overworld", request.inputFingerprint().value(), "fixture", "coast", "lattice",
                    Double.doubleToRawLongBits(units)), request.inputFingerprint().value(), request.settingsFingerprint().value(),
                0, StoredFormFiles.PROD_ALGORITHM_VERSION, AdaptiveFacts.VERSION, ChunkedVectors.PROVISIONAL);
            var source = (NativeAdaptiveDrainage) prepared.input().adaptiveEpoch.domain().source();
            var coverage = form.adaptiveFacts().coverage();
            var census = source.censusFor(coverage);
            var frame = coverage.bounds();
            var bases = bases(census);
            var canonical = ContentHash.canonical(form, id, bases);
            var runs = new ArrayList<Run>();
            var proof = ContentHash.coverage(canonical, frame, form.blockFacts(), (box, sink) ->
                census.visitRuns(box, (z, left, right, kind, unattached) -> {
                    runs.add(new Run(z, left, right, kind, unattached));
                    sink.accept(z, left, right, kind, unattached);
                }));
            try (var file = FileChannel.open(path, CREATE_NEW, WRITE)) {
                var digest = prepared.writeChunked(file, raster, solved, id, bases, ArtifactLimits.TEST,
                    HydrologyParallelism.direct(), () -> false);
                return new Side(id, digest, computed.rills(), units, bases, frame, runs, canonical, proof, form.adaptiveFacts().encode());
            }
        }

        private List<BaseOverridePage> bases(NativeAdaptiveCoverage census) {
            var grid = computed.lattice();
            int units = computed.unitsPerNormalized();
            try (var reader = computed.coreResult().reader()) {
                var island = new RealisticFluvialOverlay.Island(reader, grid.originX(), grid.originZ(),
                    grid.maxX(), grid.maxZ(), computed.riverContinents());
                var overlay = new RealisticFluvialOverlay(List.of(island), units);
                var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
                try (var renderer = new NativeAdaptivePlacementBase(world, overlay, layout, SolveControl.NONE, tile -> {
                    if (census.coverage(tile).owned() != tile.area()) return false;
                    for (int z = tile.z0(); z < tile.z1(); z++)
                        for (int x = tile.x0(); x < tile.x1(); x++)
                            if (!reader.owned(x, z)) return false;
                    return true;
                })) {
                    // Two adjacent non-shore columns on opposite sides of the signed page boundary.
                    for (int z = 0; z < 32; z++) {
                        if (reader.shoreAt(-1, z) == null && reader.shoreAt(0, z) == null)
                            return List.of(base(renderer, units, -1, z), base(renderer, units, 0, z));
                    }
                    throw new AssertionError("No exposed placement bases at the page boundary");
                }
            }
        }

        private static BaseOverridePage base(NativeAdaptivePlacementBase renderer, int units, int x, int z) {
            double blocks = renderer.height(x, z);
            assertTrue(Double.isFinite(blocks));
            float height = (float) (blocks / units);
            assertEquals(Double.doubleToRawLongBits(blocks), Double.doubleToRawLongBits((double) height * units));
            long[] mask = new long[16];
            int at = (z & 31) * 32 + (x & 31);
            mask[at >>> 6] = 1L << (at & 63);
            return new BaseOverridePage(x >> 5, z >> 5, mask, new int[]{Float.floatToRawIntBits(height)});
        }

        @Override public void close() {
            try (var owner = adaptive) {
                if (prepared != null) prepared.close();
            } finally {
                world.close();
            }
        }
    }

    private static FluvialReader reopen(Path path, HydrologyArtifactStore store, ArtifactKey key,
                                        Side side, FluvialReader old) throws IOException {
        try (var file = FileChannel.open(path, READ); var raster = store.openRaster(key)) {
            var pages = CompactStoredReader.open(file, side.digest(), key, raster, side.id(), ArtifactLimits.TEST, () -> false);
            var shared = pages.reader();
            assertSame(shared, pages.reader());
            assertEquals(side.units(), raster.header().unitsPerNormalized());
            assertEquals(old.header().width, shared.header().width);
            assertEquals(old.header().height, shared.header().height);
            for (var base : side.bases()) {
                int at = base.next(0), x = base.worldX(at), z = base.worldZ(at);
                boolean present = old.adaptiveFacts().blockFacts().columns().stream()
                    .anyMatch(c -> (c.x() >> 5) == (x >> 5) && (c.z() >> 5) == (z >> 5));
                assertEquals(present, pages.copyPage(x, z, OutputStream.nullOutputStream(), () -> false) > 0);
            }

            // Mutation: keep the same open raster, dimensions and versions, change only its expected identity.
            var bytes = key.fingerprint().bytes();
            bytes[0] ^= 1;
            var other = new ArtifactKey(key.kind(), key.semanticVersion(), ArtifactFingerprint.ofBytes(bytes));
            var mismatch = assertThrows(RequiredArtifactException.class, () -> CompactStoredReader.open(
                file, side.digest(), other, raster, side.id(), ArtifactLimits.TEST, () -> false));
            assertEquals("Fluvial vectors identity or array order does not match the raster", mismatch.getMessage());
            return shared;
        }
    }

    private static void compare(FluvialReader old, FluvialReader shared, Side side) {
        // The formal reader has let go of the leaves of its coverage, so all facts are compared with those of the solve.
        assertArrayEquals(side.facts(), shared.adaptiveFacts().encode());
        assertArrayEquals(old.adaptiveFacts().compactRemainder().encode(), shared.adaptiveFacts().compactRemainder().encode());
        assertEquals(old.adaptiveFacts().blockFacts().columns(), shared.adaptiveFacts().blockFacts().columns());
        var exact = shared.exactCoverage();
        assertEquals(side.frame(), exact.bounds());
        assertArrayEquals(side.proof(), ContentHash.coverage(side.canonical(), side.frame(),
            shared.adaptiveFacts().blockFacts(), exact));
        var a = new BlockSample();
        var b = new BlockSample();
        int applied = 0, unattached = 0;
        long checked = 0;
        for (var run : side.runs()) {
            int z = run.z();
            for (int x = run.left(); x < run.right(); x++) {
                try {
                    assertEquals(run.kind(), exact.kindAt(x, z));
                    assertEquals(run.unattached(), exact.unattachedAt(x, z));
                    assertEquals(run.unattached(), old.unattachedAt(x, z));
                    assertEquals(run.unattached(), shared.unattachedAt(x, z));
                    if (run.unattached()) unattached++;
                    assertEquals(old.owned(x, z), shared.owned(x, z));
                    assertEquals(old.exactColumn(x, z), shared.exactColumn(x, z));
                    assertEquals(old.shoreAt(x, z), shared.shoreAt(x, z));
                    var page = side.bases().get(x < 0 ? 0 : 1);
                    boolean hit = page.applies(x, z);
                    assertEquals(hit, shared.hasBaseOverride(x, z));
                    double terrain = 90.75;
                    double expected = terrain;
                    if (hit) {
                        applied++;
                        assertEquals(page.bitsAt(x, z), shared.baseRawBits(x, z));
                        expected = (double) Float.intBitsToFloat(page.bitsAt(x, z)) * side.units();
                    }
                    bits(old.sampleForPlacement(x, z, expected, a), shared.sampleForPlacement(x, z, terrain, b));
                    sameSample(a, b);
                    checked++;
                } catch (AssertionError mismatch) {
                    throw new AssertionError("Published column (" + x + "," + z + ") " + side.id(), mismatch);
                }
            }
        }
        assertEquals(side.frame().area(), checked);
        assertEquals(2, applied);
        assertTrue(unattached > 0);
        System.out.printf("N7 columns=%d unattached=%d applied=%d rills=%d canonical=%s coverage=%s%n",
            checked, unattached, applied, side.rills().columns().size(), ArtifactFingerprint.ofBytes(side.canonical()),
            ArtifactFingerprint.ofBytes(side.proof()));
    }

    private static void bits(double expected, double actual) {
        assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual));
    }

    private static void sameSample(BlockSample a, BlockSample b) {
        assertEquals(a.owned, b.owned);
        assertEquals(a.absolute, b.absolute);
        assertEquals(a.landform, b.landform);
        assertEquals(a.stream, b.stream);
        assertEquals(a.lake, b.lake);
        assertEquals(a.relict, b.relict);
        assertEquals(a.terraceLevel, b.terraceLevel);
        assertEquals(a.entrenched, b.entrenched);
        assertEquals(a.cliffBand, b.cliffBand);
        assertEquals(a.exactColumn, b.exactColumn);
        bits(a.height, b.height);
        bits(a.correction, b.correction);
        bits(a.water, b.water);
        bits(a.bed, b.bed);
        bits(a.channelWidth, b.channelWidth);
        bits(a.relative, b.relative);
        bits(a.floor, b.floor);
        bits(a.distanceToWater, b.distanceToWater);
        bits(a.sideCut, b.sideCut);
        bits(a.alluvium, b.alluvium);
    }
}
