package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import raccoonman.reterraforged.client.gui.screen.PresetPackFixture;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialWorldSession;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleExporter;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.BudgetRefusal;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.DeferredIsland;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkipReason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

class FluvialPreparationDispatchTest {
	private static final long SEED = 0x7a11_0000_0000_002aL;
	private static final long HEAP = 2L << 30;
	// Two separate coastal landmasses within M2's search envelope.
	private static final CanonicalWorldFixture.Land TWO_ISLANDS = (x, z) ->
		Math.abs(z) <= 96 && (Math.abs(x) <= 128 || Math.abs(x - 512) <= 96);

	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void spawnFirstKeepsTheExactEagerPrimaryAndRestoresItsOwnReceipt(@TempDir Path directory) throws Exception {
		var preset = preset();
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		var noises = TestContexts.noise(preset);
		var store = FluvialPreparationServiceTest.store(directory.resolve("cache/reterraforged/hydrology-preview"));
		var service = CanonicalWorldFixture.service(store, 1, () -> HEAP, TWO_ISLANDS, new AtomicInteger());
		var eager = service.prepare(new FluvialPreparationRequest(preset, noises, SEED, null), () -> false, ignored -> {});
		assertEquals(new FluvialPreparationDispatch(2, 2, 0, StopReason.COMPLETED, List.of()), eager.dispatch());
		var storedNeighbor = eager.manifest().island(1);
		var neighbor = eager.canonicalLandmasses().get(storedNeighbor.domainId()).descriptor();

		service.computeForTest((plan, ordinal) -> fail("spawn-first must reuse the verified primary member and defer all other members"));
		var request = new FluvialPreparationRequest(preset, noises, SEED);
		var spawn = service.prepare(request, () -> false, ignored -> {});
		assertEquals(eager.manifest().island(0), spawn.manifest().island(0));
		assertEquals(eager.islands().getFirst().storedFormHash(), spawn.islands().getFirst().storedFormHash());
		assertEquals(new FluvialPreparationDispatch(2, 1, 0, StopReason.DEFERRED_TO_EXPLORATION,
			List.of(new DeferredIsland(neighbor.id().value(), neighbor.canonicalAnchorX(), neighbor.canonicalAnchorZ(), FluvialQuality.DRAFT))),
			spawn.dispatch());

		var reopened = new FluvialPreparationService(store, 1, () -> HEAP,
			(settings, lookup, seed) -> fail("the exact request must restore its receipt before opening a terrain context"));
		var restored = reopened.prepare(request, () -> false, ignored -> {});
		assertEquals(spawn.manifestKey(), restored.manifestKey());
		assertEquals(spawn.dispatch(), restored.dispatch());

		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		var fixed = service.prepare(new FluvialPreparationRequest(preset, noises, SEED), () -> false, ignored -> {});
		assertEquals(eager.manifestKey(), fixed.manifestKey());
		assertEquals(eager.dispatch(), fixed.dispatch());
	}

	@Test
	void onlyTheNodeLimitedNeighborEntersTheBudgetReceipt(@TempDir Path directory) throws Exception {
		var preset = preset();
		preset.fluvialErosion().fastMode = false;
		var noises = TestContexts.noise(preset);
		// Narrow L shapes give large bounding boxes without flooding their interiors. At DRAFT the eastern
		// lattice fits at spacing 32 despite covering over 2^31 columns. The western lattice cannot fit.
		CanonicalWorldFixture.Land land = (x, z) -> {
			if (Math.abs(x) <= 128 && Math.abs(z) <= 96) return true;
			int offset = Math.abs(x) - 512;
			int extent = x > 0 ? 49_152 : 65_536;
			return offset >= 0 && offset <= extent && z >= 0 && z <= extent && (offset == 0 || z == 0);
		};
		TerrainSurfaceSampler sampler = (x, z, out) -> {
			boolean dry = land.land(x, z);
			out.set(dry ? 1 : 0, dry ? .75F : .25F, .25F, .5F, 0, 0);
		};
		var sampled = PreparationDomains.discoverCanonical((spawn, cancelled) -> List.of(new int[] {512, 0}, new int[] {-512, 0}),
			sampler, BlockPos.ZERO, BlockPos.ZERO, SEED, IslandDomainFingerprint.from(preset),
			new LandmassPreparation(preset, noises, SEED, () -> HEAP), FluvialQuality.DRAFT, 2, () -> false);
		assertEquals(2, sampled.plans().size());
		var east = sampled.plans().getLast();
		assertEquals(32, east.coverageLattice().spacing());
		assertTrue(NativeAdaptivePreparation.censusColumns(east.coverageLattice()) > Integer.MAX_VALUE);
		assertEquals(1, sampled.skipped().size());
		var budget = sampled.skipped().getFirst();
		assertEquals(SkipReason.NEEDS_CUT_LATTICE, budget.reason());

		var store = FluvialPreparationServiceTest.store(directory.resolve("cache/reterraforged/hydrology-preview"));
		var service = CanonicalWorldFixture.service(store, 1, () -> HEAP, land, new AtomicInteger());
		service.computeForTest((plan, ordinal) -> {
			assertEquals(0, ordinal);
			assertEquals(sampled.plans().getFirst().descriptor().id(), plan.descriptor().id());
			return null;
		});
		var request = new FluvialPreparationRequest(preset, noises, SEED);
		var coastal = service.prepare(request, () -> false, ignored -> {});
		assertEquals(1, coastal.manifest().islandCount());
		assertEquals(sampled.skipped(), coastal.skippedCandidates());
		var neighbor = east.descriptor();
		assertEquals(StopReason.DEFERRED_TO_EXPLORATION, coastal.dispatch().stopReason());
		assertEquals(List.of(new DeferredIsland(neighbor.id().value(), neighbor.canonicalAnchorX(), neighbor.canonicalAnchorZ(),
			FluvialQuality.DRAFT)), coastal.dispatch().deferredIslands());
		assertEquals(List.of(new BudgetRefusal(budget.domainId(), budget.x(), budget.z())), coastal.dispatch().budgetRefusals());

		var reopened = new FluvialPreparationService(store, 1, () -> HEAP,
			(settings, lookup, seed) -> fail("the cached request must restore the deferred neighbor and node refusal"));
		var restored = reopened.prepare(request, () -> false, ignored -> {});
		assertEquals(coastal.skippedCandidates(), restored.skippedCandidates());
		assertEquals(coastal.dispatch(), restored.dispatch());
	}

	@Test
	void resolvedPeninsulaReachesDispatchAtEveryQualityWithTheConfirmedIdentity(@TempDir Path directory) throws Exception {
		// The 256-grid frame has seed 30's dimensions (50,881 x 41,665). Only the 16-grid
		// owner sees the last 1,024 blocks. The expanded frame still fits each quality's node cap.
		CanonicalWorldFixture.Land land = (x, z) -> x == 0 && z >= 0 && z <= 41_216
			|| z == 0 && x >= 0 && x <= 50_432 || x == 16 && z >= 41_216 && z <= 42_240;
		for (var quality : FluvialQuality.values()) {
			var preset = preset();
			preset.fluvialErosion().quality = quality;
			preset.fluvialErosion().fastMode = false;
			// This probe stops before allocation. Give the fixed budget and the simulated JVM the same capacity.
			long capacity = 16L << 30;
			var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory.resolve(quality.name())),
				quality == FluvialQuality.BALANCED ? 16 : 1, () -> capacity, land, new AtomicInteger());
			var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
			var confirmed = new ArrayList<String>();
			var estimate = service.estimateFullMode(request, () -> false, confirmed::add).orElseThrow();
			assertEquals(1, estimate.islands().size());
			var lattice = assertResolvedPeninsula(estimate.islands().getFirst());
			service.forecastForTest(new HeapReservations(new AdmissionCollector(() -> 0, () -> {}),
				System::nanoTime, capacity, () -> capacity), FullModeMemoryForecast.MODEL);
			var dispatched = new ArrayList<LandmassPreparation.Plan>();
			service.computeForTest((plan, ordinal) -> {
				assertEquals(0, ordinal);
				dispatched.add(plan);
				return new LandmassPreparation.Cancelled(Stage.LATTICE);
			});
			var stages = new ArrayList<Stage>();
			assertThrows(CancellationException.class, () -> service.prepare(request, () -> false, p -> stages.add(p.stage())));
			assertEquals(Stage.LATTICE, stages.getLast());
			assertEquals(1, dispatched.size());
			var plan = dispatched.getFirst();
			assertEquals(50_881L * 41_665, NativeAdaptivePreparation.censusColumns(plan.initialLattice()));
			assertEquals(lattice, plan.coverageLattice());
			assertEquals(List.of(plan.descriptor().id().value()), confirmed);
			preset.fluvialErosion().fastMode = true;
			var quick = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
			var quickConfirmed = new ArrayList<String>();
			assertTrue(service.estimateFullMode(quick, () -> false, quickConfirmed::add).isEmpty());
			assertEquals(confirmed, quickConfirmed);
		}
	}

	private static PreparationLattice assertResolvedPeninsula(FullModePreparationEstimate.Estimate estimate)
		throws FluvialPreparationRefusedException {
		var lattice = estimate.workload().lattice();
		assertTrue(estimate.wallSeconds().central() > 0);
		long columns = 50_881L * 42_625;
		assertEquals(columns, NativeAdaptivePreparation.censusColumns(lattice));
		assertEquals((double) columns, estimate.workload().frameColumns());
		return lattice;
	}

	@Test
	void resolvedNeighborReachesDispatchAndBecomesTheAutomaticPrimary(@TempDir Path directory) throws Exception {
		var preset = preset();
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 128 && Math.abs(z) <= 96
			|| x == 768 && z >= 0 && z <= 41_216 || z == 0 && x >= 768 && x <= 51_200
			|| x == 784 && z >= 41_216 && z <= 42_240;
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 4, () -> HEAP, land, new AtomicInteger());
		var selected = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		var manualIds = new ArrayList<String>();
		var estimate = service.estimateFullMode(selected, () -> false, manualIds::add).orElseThrow();
		assertEquals(2, estimate.islands().size());
		assertTrue(estimate.islands().getFirst().workload().frameColumns() < Integer.MAX_VALUE);
		var neighbor = assertResolvedPeninsula(estimate.islands().getLast());
		var attempted = new ArrayList<String>();
		var fast = new ArrayList<Boolean>();
		service.computeForTest((plan, ordinal) -> {
			// A fixed set retries a refused neighbor with FAST, whose coverage is not the full-mode estimate's.
			if (!plan.profile().isFast()) assertEquals(estimate.islands().get(ordinal).workload().lattice(), plan.coverageLattice());
			attempted.add(plan.descriptor().id().value());
			fast.add(plan.profile().isFast());
			// Let the small selected primary finish, then stop the large neighbor in both modes before solving.
			return ordinal == 0 ? null : uncertifiedSupport();
		});
		var prepared = service.prepare(selected, () -> false, ignored -> {});
		assertEquals(3, attempted.size());
		assertEquals(List.of(false, false, true), fast);
		assertEquals(attempted.get(1), attempted.get(2));
		assertEquals(1, prepared.manifest().islandCount());
		assertEquals(List.of(prepared.manifest().island(0).domainId()), manualIds);
		assertEquals(manualIds.getFirst(), attempted.getFirst());
		assertEquals(1, prepared.skippedCandidates().size());
		assertEquals(attempted.getLast(), prepared.skippedCandidates().getFirst().domainId());
		assertEquals(SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED, prepared.skippedCandidates().getFirst().reason());
		// The in-game creation rows list the skipped neighbor as uncertified.
		var skipped = prepared.skippedCandidates().getFirst();
		assertEquals(List.of(new BudgetRefusal(skipped.domainId(), skipped.x(), skipped.z(), true)), prepared.dispatch().budgetRefusals());
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		var automatic = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		var automaticIds = new ArrayList<String>();
		var forecast = service.estimateFullMode(automatic, () -> false, automaticIds::add).orElseThrow();
		assertEquals(List.of(attempted.getLast()), automaticIds);
		assertEquals(neighbor, assertResolvedPeninsula(forecast.islands().getFirst()));
	}

	@Test
	void sharedFineRegionDoesNotEnlargeAnIslandWithForeignLabels(@TempDir Path directory) throws Exception {
		var preset = preset();
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		// Two coarse owners are joined by a 16-grid bridge. Only the primary's labels should count.
		CanonicalWorldFixture.Land land = (x, z) -> z == 0 && x >= 0 && x <= 50_432
			|| x == 0 && z >= 768 && z <= 42_240 || x == 16 && z >= 0 && z <= 768;
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> HEAP, land, new AtomicInteger());
		var selected = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		var primary = service.estimateFullMode(selected, () -> false).orElseThrow().islands().getFirst().workload().lattice();
		assertTrue(primary.maxZ() >= 384 && primary.maxZ() < 1024, "include the owned bridge only");
	}

	@Test
	void onlyAnActualSubgridContactGrowsTheDetailedFramePastIntColumns(@TempDir Path directory) throws Exception {
		var preset = preset();
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().quality = FluvialQuality.DETAILED;
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		CanonicalWorldFixture.Land base = (x, z) -> z == 0 && x >= 0 && x <= 50_432 || x == 0 && z >= 0 && z <= 41_728;
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> HEAP, base, new AtomicInteger());
		service.forecastForTest(new HeapReservations(new AdmissionCollector(() -> 0, () -> {}),
			System::nanoTime, 8L << 30, () -> 0L), FullModeMemoryForecast.MODEL);
		var advisory = service.estimateEditor(request, () -> false, null).orElseThrow();
		assertNotNull(advisory.advice().forecast());
		var lattice = advisory.time().islands().getFirst().workload().lattice();
		assertEquals(12, lattice.spacing());
		assertEquals(2_139_495_169, NativeAdaptivePreparation.censusColumns(lattice));
		// No additional 16-grid site, but x=12 can project back to (0,41728) within 64 steps.
		CanonicalWorldFixture.Land tip = (x, z) -> base.land(x, z) || z == 41_728 && x >= 0 && x <= 12
			|| x == 12 && z >= 41_728 && z <= 41_760;
		var grown = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> HEAP, tip, new AtomicInteger());
		var estimate = grown.estimateFullMode(request, () -> false).orElseThrow().islands().getFirst();
		var expanded = estimate.workload().lattice();
		assertTrue(estimate.wallSeconds().central() > 0);
		int southNodes = Math.ceilDiv(512, lattice.spacing());
		assertEquals(new PreparationLattice(lattice.originX(), lattice.originZ(), 12, lattice.width(), lattice.height() + southNodes, true), expanded);
		assertEquals(50_881L * 42_565, NativeAdaptivePreparation.censusColumns(expanded));
	}

	@Test
	void growthKeepsLongCountsAndAComputeRefusalStillDiscardsTheStagedIsland(@TempDir Path directory) throws Exception {
		// One 512-block southward extension of the smaller frame reaches seed 23's dimensions.
		var original = new PreparationLattice(-4032, -11520, 16, 2965, 2801, true);
		assertEquals(47_425L * 44_801, NativeAdaptivePreparation.censusColumns(original));
		var grown = new PreparationLattice(-4032, -11520, 16, 2965, 2833, true);
		assertEquals(47_425L * 45_313, NativeAdaptivePreparation.censusColumns(grown));
		var refusal = FluvialPreparationRefusedException.fullModeTooLarge();
		assertEquals(FluvialPreparationRefusedException.Kind.FULL_MODE_TOO_LARGE, refusal.kind());
		assertEquals(FluvialPreparationRefusedException.Scope.MACHINE_OR_SESSION, refusal.scope());
		var preset = preset();
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> HEAP,
			TWO_ISLANDS, new AtomicInteger());
		service.computeForTest((plan, ordinal) -> ordinal == 0 ? null : LandmassPreparation.Refused.of(refusal));
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		var stages = new ArrayList<Stage>();
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, p -> stages.add(p.stage())));
		var cause = FluvialPreparationRefusedException.find(failure);
		assertNotNull(cause);
		assertEquals(refusal.kind(), cause.kind());
		assertEquals(LandmassPreparation.FailureKind.FULL_MODE_TOO_LARGE, cause.canonicalRefusal().kind());
		FluvialPreparationRefusalsTest.assertTranslation(cause, failure);
		assertTrue(stages.contains(Stage.VERIFYING));
		assertFalse(stages.contains(Stage.READY));
		assertFalse(service.isRunning());
		try (var files = Files.walk(directory)) {
			assertTrue(files.noneMatch(Files::isRegularFile));
		}
	}

	@Test
	void fixedSetRetriesUncertifiedNeighborInFastModeAndReopensBothProfiles(@TempDir Path directory) throws Exception {
		var preset = fixedTwoIslandPreset();
		var store = FluvialPreparationServiceTest.store(directory.resolve("cache/reterraforged/hydrology-preview"));
		var service = CanonicalWorldFixture.service(store, 1, () -> HEAP, TWO_ISLANDS, new AtomicInteger());
		record Attempt(int ordinal, String domainId, ComputationProfile profile) {}
		var attempted = new ArrayList<Attempt>();
		service.computeForTest((plan, ordinal) -> {
			attempted.add(new Attempt(ordinal, plan.descriptor().id().value(), plan.profile()));
			return ordinal == 1 && plan.profile().equals(ComputationProfile.STANDARD) ? uncertifiedSupport() : null;
		});
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		var result = service.prepare(request, () -> false, ignored -> {});
		var manifest = result.manifest();
		assertEquals(2, manifest.islandCount());
		var primary = manifest.island(0);
		var neighbor = manifest.island(1);
		assertEquals(List.of(new Attempt(0, primary.domainId(), ComputationProfile.STANDARD),
			new Attempt(1, neighbor.domainId(), ComputationProfile.STANDARD),
			new Attempt(1, neighbor.domainId(), ComputationProfile.FAST)), attempted);
		assertTrue(result.skippedCandidates().isEmpty());
		assertEquals(new FluvialPreparationDispatch(2, 2, 0, StopReason.COMPLETED, List.of()), result.dispatch());
		var prepared = result.canonicalLandmasses();
		assertEquals(ComputationProfile.STANDARD, prepared.get(primary.domainId()).profile());
		assertEquals(ComputationProfile.FAST, prepared.get(neighbor.domainId()).profile());
		var identity = FluvialRepository.Identity.of(preset, SEED);
		assertEquals(ComputationProfile.STANDARD, FluvialRepository.verifyCachedIsland(store, manifest, primary, identity).profile());
		assertEquals(ComputationProfile.FAST, FluvialRepository.verifyCachedIsland(store, manifest, neighbor, identity).profile());

		var reopened = CanonicalWorldFixture.service(store, 1, () -> HEAP, TWO_ISLANDS, new AtomicInteger());
		var repeated = new ArrayList<Attempt>();
		reopened.computeForTest((plan, ordinal) -> {
			repeated.add(new Attempt(ordinal, plan.descriptor().id().value(), plan.profile()));
			return ordinal == 1 && !plan.profile().isFast() ? uncertifiedSupport() : null;
		});
		var cached = reopened.prepare(request, () -> false, ignored -> {});
		assertEquals(List.of(), repeated, "both profiles must be recovered before solving either island");
		assertEquals(result.manifestKey(), cached.manifestKey());
		assertEquals(result.dispatch(), cached.dispatch());
		assertEquals(ComputationProfile.STANDARD, cached.canonicalLandmasses().get(primary.domainId()).profile());
		assertEquals(ComputationProfile.FAST, cached.canonicalLandmasses().get(neighbor.domainId()).profile());

		Path pack = directory.resolve("pack");
		PresetPackFixture.write(pack, preset);
		String dimension = WorldFluvialBinding.DIMENSION_ID;
		var staged = FluvialTransportIdentities.staged(pack, SEED, dimension);
		WorldFluvialBundleExporter.exportPreparedV4(pack, store, manifest, prepared, staged.identity(), result.dispatch());
		Path world = Files.createDirectory(directory.resolve("world"));
		var location = new PackLocationInfo("fixed-set", Component.literal("Fixed set"), PackSource.WORLD, Optional.empty());
		var noises = TestContexts.noise(staged.preset());
		try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(new PathPackResources(location, pack)))) {
			assertFixedSet(new FluvialOverlayRequest(world, resources, dimension, SEED, staged.preset(), noises), result);
		}
		try (var noPack = new MultiPackResourceManager(PackType.SERVER_DATA, List.of())) {
			assertFixedSet(new FluvialOverlayRequest(world, noPack, dimension, SEED, staged.preset(), noises), result);
		}

		// A receipt without its FAST raster must miss, while the primary remains reusable.
		Files.move(store.directory().resolve(neighbor.rasterKey().fileName()), directory.resolve("missing-neighbor.raster"));
		var repaired = reopened.prepare(request, () -> false, ignored -> {});
		assertEquals(List.of(new Attempt(1, neighbor.domainId(), ComputationProfile.STANDARD),
			new Attempt(1, neighbor.domainId(), ComputationProfile.FAST)), repeated);
		assertEquals(neighbor, repaired.manifest().island(1));
	}

	private static void assertFixedSet(FluvialOverlayRequest request, FluvialPreparationResult result) throws Exception {
		var loaded = WorldFluvialRepositoryLoader.standard().open(request);
		try (var session = assertInstanceOf(FluvialWorldSession.class, loaded.session())) {
			assertEquals(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, session.policy());
			assertEquals(result.dispatch(), session.preparationDispatch());
			var seeded = session.store().seeded();
			assertEquals(2, seeded.size());
			assertEquals(result.manifest().island(0).domainId(), seeded.getFirst().domainId());
			assertEquals(ComputationProfile.STANDARD, seeded.getFirst().profile());
			assertEquals(result.manifest().island(1).domainId(), seeded.getLast().domainId());
			assertEquals(ComputationProfile.FAST, seeded.getLast().profile());
			assertTrue(loaded.overlay().owns(0, 0));
			assertTrue(loaded.overlay().owns(512, 0));
		}
	}

	@Test
	void arcReadFailureCannotCacheASkippedNeighbor(@TempDir Path directory) throws Exception {
		var preset = fixedTwoIslandPreset();
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), SEED);
		var store = FluvialPreparationServiceTest.store(directory.resolve("cache/reterraforged/hydrology-preview"));
		var service = CanonicalWorldFixture.service(store, 1, () -> HEAP, TWO_ISLANDS, new AtomicInteger());
		var failedNeighbors = new ArrayList<String>();
		service.computeForTest((plan, ordinal) -> {
			if (ordinal == 0) return null;
			failedNeighbors.add(plan.descriptor().id().value());
			var cause = new IOException("invalid adaptive arc record at edge 0");
			var error = new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.UNCERTIFIED_CROSSING,
				"native adaptive arc backing read failed: " + cause.getMessage());
			error.initCause(cause);
			return LandmassPreparation.adaptiveRefusal(error);
		});
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		var refused = FluvialPreparationRefusedException.find(failure);
		assertNotNull(refused);
		assertFalse(refused.canonicalRefusal().reproducible());
		assertEquals(1, failedNeighbors.size());

		var reopened = CanonicalWorldFixture.service(store, 1, () -> HEAP, TWO_ISLANDS, new AtomicInteger());
		var retried = new ArrayList<String>();
		reopened.computeForTest((plan, ordinal) -> {
			if (ordinal == 1) retried.add(plan.descriptor().id().value());
			return null;
		});
		var result = reopened.prepare(request, () -> false, ignored -> {});
		assertEquals(failedNeighbors, retried);
		assertEquals(2, result.manifest().islandCount());
		assertEquals(retried.getFirst(), result.manifest().island(1).domainId());
	}

	@Test
	void uncertifiedPrimaryStillRefusesTheBatch(@TempDir Path directory) throws Exception {
		var preset = fixedTwoIslandPreset();
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> HEAP,
			TWO_ISLANDS, new AtomicInteger());
		service.computeForTest((plan, ordinal) -> {
			assertEquals(0, ordinal);
			return uncertifiedSupport();
		});
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), SEED);
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusedException.find(failure);
		assertNotNull(refusal);
		assertEquals(FluvialPreparationRefusedException.Kind.ADAPTIVE_SUPPORT_UNCERTIFIED, refusal.kind());
		assertEquals(FluvialPreparationRefusedException.Scope.MACHINE_OR_SESSION, refusal.scope());
		try (var files = Files.walk(directory)) {
			assertTrue(files.noneMatch(Files::isRegularFile));
		}
	}

	private static Preset fixedTwoIslandPreset() {
		var preset = preset();
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		return preset;
	}

	private static LandmassPreparation.Refused uncertifiedSupport() {
		return LandmassPreparation.adaptiveRefusal(new AdaptiveDrainage.Refusal(
			AdaptiveDrainage.Reason.UNCERTIFIED_TERMINAL, "missing receiver station"));
	}

	@Test
	void forecastUsesConfiguredRowsEvenWhenThePoolIsSmaller(@TempDir Path directory) throws Exception {
		var preset = fixedTwoIslandPreset();
		int capacity = raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers.capacity();
		int configured = capacity + 2;
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory),
			configured, () -> HEAP, TWO_ISLANDS, new AtomicInteger());
		var calls = new AtomicInteger();
		service.forecastForTest(HeapReservations.shared(), input -> {
			assertEquals(configured, input.workers());
			assertEquals(capacity, input.parallelism());
			calls.incrementAndGet();
			return new FullModeMemoryForecast.Peak(100L << 20, 0L);
		});
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		assertTrue(service.estimateFullMode(request, () -> false).isPresent());
		assertEquals(2, calls.get());
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void startRechecksAllColdMembersBeforeSolvingEvenWhenTheTimeEstimateStopsEarly(boolean expires, @TempDir Path directory) throws Exception {
		var preset = fixedTwoIslandPreset();
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED, new FluvialPreparationOptions(1));
		var clock = new AtomicLong();
		var store = FluvialPreparationServiceTest.store(directory.resolve("cache/reterraforged/hydrology-preview"));
		var service = new FluvialPreparationService(store, 1, () -> HEAP,
			(settings, lookup, seed) -> CanonicalWorldFixture.context(settings, seed, TWO_ISLANDS, new AtomicInteger()), clock::get);
		var free = new AtomicLong(8L << 30);
		var collector = new AdmissionCollector(clock::get, () -> {
			if (expires) clock.set(TimeUnit.SECONDS.toNanos(1));
		});
		var account = new HeapReservations(collector, System::nanoTime, free.get(), free::get);
		var seen = new ArrayList<String>();
		service.forecastForTest(account, input -> {
			var id = input.plan().descriptor().id().value();
			if (!seen.contains(id)) seen.add(id);
			return new FullModeMemoryForecast.Peak(seen.indexOf(id) == 0 ? 100L << 20 : 300L << 20, 1L << 20);
		});
		var solved = new ArrayList<String>();
		service.computeForTest((plan, ordinal) -> {
			assertTrue(expires, "no solver may start before the whole cold set fits");
			solved.add(plan.descriptor().id().value());
			return null;
		});
		assertEquals(1, service.estimateFullMode(request, () -> false).orElseThrow().islands().size());
		free.set(858_993_460L + (200L << 20));
		if (expires) {
			var result = service.prepare(request, () -> false, ignored -> {});
			assertEquals(2, seen.size());
			assertEquals(List.of(seen.getFirst()), solved);
			assertEquals(1, collector.collections());
			assertEquals(StopReason.TIME_BUDGET_EXHAUSTED, result.dispatch().stopReason());
			assertEquals(seen.getLast(), result.dispatch().deferredIslands().getFirst().domainId());

			// Now even a cold primary would not fit. Its verified member needs no solve.
			clock.set(0);
			free.set(858_993_460L + (50L << 20));
			solved.clear();
			var cached = service.prepare(request, () -> false, ignored -> {});
			assertTrue(solved.isEmpty());
			assertEquals(result.manifest().island(0), cached.manifest().island(0));
			assertEquals(StopReason.TIME_BUDGET_EXHAUSTED, cached.dispatch().stopReason());
			assertEquals(2, collector.collections());
			return;
		}
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusedException.find(failure);
		assertNotNull(refusal);
		assertEquals(8704, refusal.forecast().requiredMiB());
		assertEquals(2, seen.size());
		assertEquals(1, collector.collections());
	}

	@Test
	void cacheMissAtTheDeadlineKeepsTheLastDispatchedIslandThroughReady(@TempDir Path directory) throws Exception {
		var preset = fixedTwoIslandPreset();
		preset.rivers().rillsEnabled = false;
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED, new FluvialPreparationOptions(1));
		var store = FluvialPreparationServiceTest.store(directory.resolve("cache/reterraforged/hydrology-preview"));
		var clock = new AtomicLong();
		var service = new FluvialPreparationService(store, 1, () -> HEAP,
			(settings, lookup, seed) -> CanonicalWorldFixture.context(settings, seed, TWO_ISLANDS, new AtomicInteger()), clock::get);
		service.computeForTest((plan, ordinal) -> {
			assertEquals(0, ordinal, "the deferred neighbor must not start");
			return null;
		});
		var work = new PreparationWork() {
			volatile boolean primaryVerified;

			@Override public boolean cancelled() { return false; }
			@Override public int threadPriority() { return Thread.MIN_PRIORITY; }
			@Override public int checkpoint(boolean await) {
				// The first waiting checkpoint after verification is inside the neighbor's cache lookup.
				if (await && this.primaryVerified) clock.set(TimeUnit.SECONDS.toNanos(1));
				return 1;
			}
		};
		var publication = new ArrayList<FluvialPreparationProgress>();
		var result = service.prepare(request, work, event -> {
			if (event.stage() == Stage.VERIFYING && event.stageProgress() == 1.0) work.primaryVerified = true;
			if (event.stage() == Stage.MANIFEST || event.stage() == Stage.READY) publication.add(event);
		});
		assertEquals(StopReason.TIME_BUDGET_EXHAUSTED, result.dispatch().stopReason());
		assertEquals(1, result.dispatch().deferredIslands().size());
		assertEquals(1, result.manifest().islandCount());
		assertEquals(Stage.MANIFEST, publication.getFirst().stage());
		assertEquals(Stage.READY, publication.getLast().stage());
		for (var event : publication) {
			assertEquals(1_000L, event.elapsedMillis());
			assertEquals(1, event.islandIndex());
			assertEquals(1, event.islandCount());
		}
	}

	@Test
	void budgetStopsBeforeTheNextNeighborAndLeavesThePrimaryFullyVerified(@TempDir Path directory) throws Exception {
		var preset = preset();
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		preset.rivers().rillsEnabled = false;
		var noises = TestContexts.noise(preset);
		var store = FluvialPreparationServiceTest.store(directory.resolve("cache/reterraforged/hydrology-preview"));
		var clock = new AtomicLong();
		var service = new FluvialPreparationService(store, 1, () -> HEAP,
			(settings, lookup, seed) -> CanonicalWorldFixture.context(settings, seed, TWO_ISLANDS, new AtomicInteger()), clock::get);
		var attempted = new ArrayList<String>();
		service.computeForTest((plan, ordinal) -> {
			attempted.add(plan.descriptor().id().value());
			// Simulate a budget that expired while the primary was still computing.
			clock.set(TimeUnit.SECONDS.toNanos(1));
			return null;
		});
		var request = FluvialPreparationRequest.forEditor(preset, noises, SEED, new FluvialPreparationOptions(1));
		var events = new ArrayList<FluvialPreparationProgress>();
		var timed = service.prepare(request, () -> false, events::add);
		assertEquals(List.of(timed.manifest().island(0).domainId()), attempted);
		assertEquals(1, timed.dispatch().timeBudgetSeconds());
		assertEquals(StopReason.TIME_BUDGET_EXHAUSTED, timed.dispatch().stopReason());
		assertEquals(1, timed.dispatch().deferredIslands().size());
		assertTrue(events.stream().anyMatch(event -> event.stage() == Stage.VERIFYING && event.stageProgress() == 1.0));
		assertEquals(Stage.READY, events.getLast().stage());

		// A new timed Start has its own budget and can reuse the verified primary.
		clock.set(0);
		attempted.clear();
		var completed = service.prepare(request, () -> false, ignored -> {});
		String neighbor = timed.dispatch().deferredIslands().getFirst().domainId();
		assertEquals(List.of(neighbor), attempted);
		assertEquals(StopReason.COMPLETED, completed.dispatch().stopReason());
		assertEquals(2, completed.manifest().islandCount());
		assertEquals(timed.manifest().island(0), completed.manifest().island(0));
		assertEquals(neighbor, completed.manifest().island(1).domainId());
	}

	@Test
	void namedSeedsKeepSpawnAndRankedIdentitiesAtBothIslandModes(@TempDir Path directory) throws Exception {
		for (long seed : new long[] {-39796458L, 42L, 0L}) {
			for (var mode : IslandGenerationMode.values()) {
				var preset = preset();
				preset.island().generationMode = mode;
				var noises = TestContexts.noise(preset);
				Path caseRoot = directory.resolve(seed + "-" + mode.name());
				var centers = GeneratorContext.makeUncached(preset, noises, (int) seed, 3, 0, 2, null);
				try {
					var terrain = islands(centers.generator.getHeightmap().continent());
					var eagerService = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(caseRoot.resolve("eager")),
						1, () -> HEAP, terrain, new AtomicInteger());
					var spawnService = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(caseRoot.resolve("spawn")),
						1, () -> HEAP, terrain, new AtomicInteger());
					var eager = eagerService.prepare(new FluvialPreparationRequest(preset, noises, seed, null), () -> false, ignored -> {});
					var spawn = spawnService.prepare(new FluvialPreparationRequest(preset, noises, seed), () -> false, ignored -> {});
					assertEquals(eager.manifest().island(0), spawn.manifest().island(0), caseRoot.toString());
					var primaryId = eager.manifest().island(0).domainId();
					var primary = eager.canonicalLandmasses().get(primaryId);
					assertEquals(primary.descriptor().contentHash(), spawn.canonicalLandmasses().get(primaryId).descriptor().contentHash());
					assertEquals(primary.geometryKeys(), spawn.canonicalLandmasses().get(primaryId).geometryKeys());
					assertEquals(eager.islands().getFirst().storedFormHash(), spawn.islands().getFirst().storedFormHash());
					var deferred = spawn.dispatch().deferredIslands().stream().map(DeferredIsland::domainId).toList();
					assertEquals(java.util.Arrays.stream(eager.manifest().islands()).skip(1).map(island -> island.domainId()).toList(),
						deferred, caseRoot.toString());
				} finally {
					centers.close();
				}
			}
		}
	}

	private static Preset preset() {
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.world().continent.continentScale = 600;
		preset.fluvialErosion().maximumComputedIslands = 2;
		return preset;
	}

	private static CanonicalWorldFixture.Land islands(Continent continent) {
		return (x, z) -> {
			if (Math.abs(x) <= 160 && Math.abs(z) <= 160) return true;
			long center = continent.getNearestCenter(x, z);
			return Math.abs(x - PosUtil.unpackLeft(center)) <= 128 && Math.abs(z - PosUtil.unpackRight(center)) <= 128;
		};
	}
}
