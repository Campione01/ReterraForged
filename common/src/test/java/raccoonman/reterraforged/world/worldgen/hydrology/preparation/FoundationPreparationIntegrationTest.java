package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ChunkedVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveEpochInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

class FoundationPreparationIntegrationTest {
	private static final int SEED = 42;
	private final CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
	private final List<PreparationMetrics> phases = new ArrayList<>();
	private final List<NativeAdaptivePreparation.SurveyReceipt> surveys = new ArrayList<>();
	private HydrologyResult original;
	private ArtifactFingerprint digest;
	private ChangeSet.Identity id;
	@TempDir Path directory;

	@BeforeAll static void bootstrap() { FluvialTransportTestBootstrap.bootstrap(); }

	@Test void samplingCensusAndSideStreamShareOnlyTheirOwnGeneration() throws Exception {
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.rivers().rillsEnabled = true;
		preset.fluvialErosion().fastMode = false;
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		var old = prepare(request, false);
		var current = prepare(request, true);
		assertEquals(old.manifestKey(), current.manifestKey());
		assertEquals(old.manifest().contentHash(), current.manifest().contentHash());
		assertEquals(old.islands().getFirst().storedFormHash(), current.islands().getFirst().storedFormHash());
		assertEquals(old.islands().getFirst().inputContentHash(), current.islands().getFirst().inputContentHash());
		var entry = current.manifest().island(0);
		var keys = new ArrayList<>(current.canonicalLandmasses().get(entry.domainId()).geometryKeys());
		assertEquals(1, keys.size());
		assertNotNull(entry.rills());
		keys.addAll(List.of(entry.rasterKey(), entry.vectorsKey(), entry.rills(), current.manifestKey()));
		for (ArtifactKey key : keys) {
			assertEquals(-1L, Files.mismatch(old.storeDirectory().resolve(key.fileName()),
				current.storeDirectory().resolve(key.fileName())), key.fileName());
		}
		var expected = FluvialRepository.Identity.of(preset, SEED);
		try (var before = FluvialRepository.open(old.storeRoot(), old.manifestKey(), expected, 96);
			 var after = FluvialRepository.open(current.storeRoot(), current.manifestKey(), expected, 96)) {
			assertEquals(before.manifest().island(0), after.manifest().island(0));
			assertEquals(before.identity(), after.identity());
			for (int x : new int[]{-16, 0, 16}) {
				assertArrayEquals(read(before, x), read(after, x));
			}
		}
		// No original census, borrowed pages or preparation lease is live here.
		var store = FluvialPreparationServiceTest.store(this.directory.resolve("paged"));
		try (var stream = FileChannel.open(this.directory.resolve("side.vec"));
			 var raster = store.openRaster(entry.rasterKey())) {
			var restored = ChunkedVectors.readVerified(stream, this.digest, entry.rasterKey(), raster, this.id,
				ArtifactLimits.TEST, () -> false);
			assertArrayEquals(ContentHash.canonical(this.original.stored, this.id, List.of()), restored.facts().canonicalHash());
			assertEquals(this.original.contentHash, ContentHash.of(restored.form()));
			assertNotNull(restored.form().adaptiveFacts().coverage().exactColumns());
		}
	}

	private static int[] read(FluvialRepository.Opened result, int x) {
		var cell = new Cell();
		cell.height = (float) (result.identity().seaLevel() / result.identity().unitsPerNormalized())
			+ .05F + Math.floorMod(x, 7) / 4096F;
		cell.terrain = TerrainType.FLATS;
		assertTrue(result.overlay().owns(x, 0));
		result.overlay().mark(cell, x, 0);
		result.overlay().compose(cell, x, 0);
		return new int[]{Float.floatToRawIntBits(cell.height), Float.floatToRawIntBits(cell.fluvialWaterLevel),
			cell.fluvialLandform, cell.terrain.getId()};
	}

	private FluvialPreparationResult prepare(FluvialPreparationRequest request, boolean paged) throws IOException {
		var store = FluvialPreparationServiceTest.store(this.directory.resolve(paged ? "paged" : "direct"));
		var service = CanonicalWorldFixture.service(store, 1, () -> 512L << 20, this.land, new AtomicInteger());
		// Supply the same bounded E7 test owner for both arms. The service still chooses the
		// domain, writes, verifies and publishes the five real products.
		service.computeForTest((plan, ordinal) -> {
			try {
				return compute(plan, request, paged);
			} catch (IOException failure) {
				throw new UncheckedIOException(failure);
			}
		});
		return service.prepare(request, () -> false, ignored -> {});
	}

	private static void checkLayers(GeneratorContext world, NativeAdaptiveDrainage source, HydrologyResult solved,
			NativeAdaptivePreparation.CensusInput incoming) {
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		var grid = incoming.completed().lattice();
		var sampled = incoming.completed().sampled();
		try (var reader = solved.reader()) {
			var island = new RealisticFluvialOverlay.Island(reader, grid.originX(), grid.originZ(),
				grid.maxX(), grid.maxZ(), sampled.riverContinents());
			var overlay = new RealisticFluvialOverlay(List.of(island), sampled.unitsPerNormalized());
			RawHeightPages.Access old;
			try (var scope = new NativeAdaptivePreparation.PublicationPages(incoming, source, overlay,
					layout, SurfaceView.Stage.SHORE)) {
				assertSame(scope, source.publicationPages());
				old = scope.filtered();
				var plan = new HeightRetentionPlan(2);
				assertTrue(plan.requireFiltered(old.source, 0, 0));
				assertTrue(plan.requirePublicationBase(scope.publicationBase().source, 0, 0));
				var cache = scope.shore(plan.freeze(), overlay, layout);
				try (var renderer = NativeAdaptivePlacementBase.shore(world, overlay, layout, SolveControl.NONE,
						bounds -> true, cache)) {
					double blocks = renderer.height(0, 0);
					assertEquals(blocks, cache.lookup(0, 0) * (double) sampled.unitsPerNormalized());
					assertTrue(Double.isNaN(scope.base(0, 0)));
					assertTrue(scope.retainBase(plan, 0, 0, blocks));
					assertEquals(Double.doubleToRawLongBits(blocks), Double.doubleToRawLongBits(scope.base(0, 0)));
				}
				// One adjacent lake node makes (0,0) a frozen SHORE interest.
				var header = reader.header();
				var lattice = new Lattice(header.width, header.height, header.spacing);
				int n = lattice.size;
				var state = new ErosionState(lattice, new float[n], new byte[n], new float[n], new float[n], 0);
				int row = (int) (-header.originZ / header.spacing);
				int col = (int) (-header.originX / header.spacing);
				state.lakeId.set(row * header.width + col + 1, state.addLake(64, -1));
				PublicationMemory grant = bytes -> true;
				try (var rows = new RowParallel(1);
					 var exact = new NativePublicationSurvey(world, overlay, layout, source, box -> true, rows,
						SolveControl.NONE, grant)) {
					scope.bindShore(exact, grant, header, state, SolveControl.NONE);
					assertThrows(IllegalStateException.class, () -> exact.bindShore(cache));
					assertEquals(scope.base(0, 0), exact.shoreline().height(0, 0));
					assertNull(exact.finiteCounts());
				}
			}
			assertThrows(IllegalStateException.class, old::check);
			NativeAdaptivePreparation.PublicationPages previous;
			try (var scope = new NativeAdaptivePreparation.PublicationPages(incoming, source, overlay,
					layout, SurfaceView.Stage.FINAL)) {
				previous = scope;
				assertTrue(Double.isNaN(scope.base(0, 0)));
				var plan = new HeightRetentionPlan(1);
				assertTrue(plan.requirePublicationBase(scope.publicationBase().source, 0, 0));
				assertTrue(scope.retainBase(plan.freeze(), 0, 0, 91.25));
			}
			// Mutation: identical island, overlay, layout, layer and coordinates, but
			// a retired FINAL access. It must fail even before the first PLAN job.
			try (var retry = new NativeAdaptivePreparation.PublicationPages(incoming, source, overlay,
					layout, SurfaceView.Stage.FINAL);
				 var rows = new RowParallel(1);
				 var exact = new NativePublicationSurvey(world, overlay, layout, source, box -> true, rows,
					SolveControl.NONE, bytes -> true)) {
				assertThrows(IllegalStateException.class, () -> exact.bindFinalBase(previous.publicationBase(),
					new HeightRetentionPlan(1).freeze(), previous::base, previous::retainBase));
				assertNotEquals(previous.publicationBase().source, retry.publicationBase().source);
				assertTrue(Double.isNaN(retry.base(0, 0)));
				var requests = new ArrayList<Long>();
				retry.bindFinal(exact, bytes -> {
					requests.add(bytes);
					return false;
				}, solved.stored);
				assertEquals(List.of(NativePublicationSurvey.finiteEvidenceBytes(layout, layout.cacheTiles()),
					NativeAdaptivePreparation.PublicationPages.directoryBudget(layout)), requests);
				assertNull(exact.finiteCounts());
				// Both denials leave the consumer free to accept a fresh base.
				exact.bindFinalBase(retry.publicationBase(), new HeightRetentionPlan(1).freeze(),
					retry::base, retry::retainBase);
			}
			incoming.access().requireRaw();
		}
	}

	/** Every column the coverage workers certify has no terminal at the source. The stored files drop terminals, so only this shows it. */
	private static void checkCoverageProbes(AdaptiveEpochInput epoch, PreparationLattice lattice) {
		var source = (NativeAdaptiveDrainage) epoch.domain().source();
		var probe = epoch.coverage().open();
		int[] certified = new int[Kind.values().length];
		int[] outlets = new int[2];
		source.samplingRuns(epoch.domain().bounds(), (z, x0, x1, kind) -> {
			for (int x = x0; x < x1; x++) {
				var site = source.exactSample(x, z);
				boolean regular = Math.floorMod(x - lattice.originX(), lattice.spacing()) == 0 && Math.floorMod(z - lattice.originZ(), lattice.spacing()) == 0;
				if (site.terminal() != Terminal.NONE) outlets[regular ? 1 : 0]++;
				if (!probe.plain(x, z, kind)) continue;
				certified[kind.ordinal()]++;
				if (site.terminal() != Terminal.NONE || site.kind() != kind || !Float.isFinite(site.base().elevation())) fail("certified " + site);
			}
		});
		assertTrue(certified[Kind.OWNED.ordinal()] > 0 && certified[Kind.SEA.ordinal()] > 0);
		assertTrue(outlets[0] > 0 && outlets[1] > 0, "outlets beside the land, on and off the lattice");
	}

	private LandmassPreparation.Computed compute(LandmassPreparation.Plan plan, FluvialPreparationRequest request,
			boolean paged) throws IOException {
		assertEquals(ComputationProfile.STANDARD, plan.profile());
		var preset = request.preset();
		var descriptor = plan.descriptor();
		var domain = descriptor.id().value();
		var world = CanonicalWorldFixture.context(preset, SEED, this.land, new AtomicInteger());
		var map = world.generator.getHeightmap();
		int units = map.levels().worldHeight;
		var identity = new ChangeSet.Identity(ChangeSet.Arm.G_CANDIDATE,
			new ChangeSet.Terrain(SEED, "overworld", request.inputFingerprint().value(), "fixture", "coast", "lattice",
				Double.doubleToRawLongBits(units)), request.inputFingerprint().value(), request.settingsFingerprint().value(),
			0, StoredFormFiles.PROD_ALGORITHM_VERSION, AdaptiveFacts.VERSION, ChunkedVectors.PROVISIONAL);
		var budget = plan.rule().nodeBudget();
		var settings = request.effectiveSettings().withNodeBudget(budget).effective();
		var climate = SolveBackends.runoffPresetFingerprint(preset, settings);
		var owner = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(map), () -> false);
		try (var scheduler = HydrologyScheduler.production(1);
			 var pool = paged ? NativeCensusPagesTest.Pool.open(SEED, units,
				new RawHeightPages.Capacity(1024, 512, 1024, 0, 0), true) : null;
			 var sampling = paged ? pool.lease(0) : null;
			 var census = paged ? pool.lease(1) : null) {
			owner.prepare();
			owner.beginSamplingAttempt();
			var raw = paged ? pool.bind(sampling, SurfaceView.Layer.RAW) : null;
			var metrics = new LatticeSampler.SamplingMetrics(climate == null ? null :
				(heightmap, grid, samples) -> FluvialDriverSampler.climateRunoff(heightmap, grid, SEED, climate,
					SolveControl.NONE, samples), raw);
			var completed = LatticeSampler.sampleCanonicalGrowing(world, plan.coverageLattice(), descriptor, scheduler,
				() -> false, ignored -> {}, budget, (current, next, reclaimable, added) -> {}, null, true, owner, metrics);
			var grid = completed.lattice();
			var sampled = completed.sampled();
			var sampleHash = SampledInputFingerprint.of(grid, sampled, () -> false);
			var limits = plan.nativeLimits(grid, NativeAdaptivePreparation.censusColumns(grid), budget);
			var adaptive = new NativeAdaptivePreparation(world, descriptor, owner.adaptiveScope(), grid, sampled,
				limits, SEED, climate == null ? request.inputFingerprint() : climate,
				bytes -> assertTrue(bytes >= 0), (bytes, resident, material, kind, deferred, increment, index) -> {},
				0, null);
			adaptive.publicationMemory(bytes -> true);
			if (paged) {
				assertTrue(pool.drain("SAMPLING").volumes().rawRequests() > 0);
				pool.pages().handoff("CENSUS", census.revision());
				assertThrows(IllegalStateException.class, raw::requireRaw);
				adaptive.censusInput(completed, pool.pages(), pool.bind(census, SurfaceView.Layer.RAW));
				adaptive.metrics(this.phases::add);
				adaptive.pageMetrics(pool.work(), this.surveys::add);
			}
			int seed = FluvialInputFingerprint.solverSeed(SEED, settings.evolutionSeed());
			try (adaptive; var prepared = SolveBackends.input(world, grid, sampled, settings, settings.runoffProfile(),
					ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION, SEED, climate, seed, 1, SolveControl.NONE,
					Thread::new, TerrainBlockSource.Options.NONE, adaptive, completed.climate(), request.strata())) {
				if (paged) {
					assertTrue(pool.drain("CENSUS").costs().rawAlreadyPresent() > 0);
					assertEquals("CENSUS", this.phases.getFirst().phase());
				}
				var result = RillPreparation.solve(prepared, map, domain);
				var solved = result.core().withCurrentStoredFormVersion();
				assertFalse(solved.empty);
				if (paged) {
					this.id = identity;
					var source = (NativeAdaptiveDrainage) prepared.input().adaptiveEpoch.domain().source();
					assertNull(source.publicationPages());
					checkLayers(world, source, solved, new NativeAdaptivePreparation.CensusInput(completed, pool.pages(),
						pool.bind(census, SurfaceView.Layer.RAW)));
					assertTrue(this.phases.stream().anyMatch(row -> row.phase().equals("FINAL")));
					long generation = 0;
					for (var receipt : this.surveys) {
						var events = receipt.events();
						var sample = events.volumes().sample();
						assertSame(pool.work(), sample.key());
						assertSame(sample, events.costs().sample());
						assertTrue(sample.generation() > generation);
						generation = sample.generation();
						assertEquals(-1, events.costs().filteredRebuilt());
						assertEquals(-1, events.costs().filteredRetainedAtGeneration());
						if (sample.phase().equals("SHORE")) {
							assertNull(receipt.finite());
							assertEquals(0L, receipt.evidenceBytes());
						} else {
							assertEquals("FINAL", sample.phase());
							assertNotNull(receipt.finite());
							assertTrue(receipt.directoryBytes() > 0 && receipt.evidenceBytes() > 0);
						}
					}
					assertEquals("FINAL", this.surveys.getLast().events().costs().sample().phase());
					var keys = StoredFormFiles.keys(SEED, request.inputFingerprint(), request.settingsFingerprint(), domain,
						solved.stored.header, ArtifactFingerprint.parse(solved.contentHash));
					try (var file = FileChannel.open(this.directory.resolve("side.vec"),
							StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
						// Mutation: same domain, same bytes, different solve's published support.
						assertThrows(IllegalStateException.class, () -> prepared.writeChunked(file, keys.raster(),
							this.original, identity, List.of(), ArtifactLimits.TEST, HydrologyParallelism.direct(), () -> false));
						assertEquals(0, file.size());
						this.digest = prepared.writeChunked(file, keys.raster(), solved, identity, List.of(),
							ArtifactLimits.TEST, HydrologyParallelism.direct(), () -> false);
					}
				} else {
					this.original = solved;
					checkCoverageProbes(prepared.input().adaptiveEpoch, grid);
				}
				return new LandmassPreparation.Computed(descriptor, grid,
					PreparedOwnership.ofBounded(grid, solved.stored, () -> false), solved,
					SampledInputFingerprint.bindRunoff(sampleHash, settings.runoffProfile(), solved),
					sampled.riverContinents(), sampled.landNodes(), units, sampled.seaLevel(), completed.growthSteps(),
					1, new LandmassPreparation.Timings(0, 0, 0, 0), owner.geometryArtifacts(), owner.subgridStats(), result.plan());
			}
		} finally {
			world.close();
		}
	}
}
