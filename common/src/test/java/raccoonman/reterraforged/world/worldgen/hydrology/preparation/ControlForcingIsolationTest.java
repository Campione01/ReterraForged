package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleExporter;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;

/**
 * The independent review's M1, as permanent tests: the forcing is a value of the request and of the landmass preparation, so a
 * control run cannot solve under production's identity and cannot change a production solve, and its result never reaches a
 * production world.
 */
class ControlForcingIsolationTest {
	private static final long SEED = 42;
	private static final CanonicalWorldFixture.Land LAND = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
	private static final CanonicalWorldFixture.Land SMALL = (x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32;

	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	private static FluvialPreparationResult prepare(Path store, FluvialPreparationRequest request) throws IOException {
		return CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(store), 1, () -> 256L << 20, LAND, new AtomicInteger())
			.prepare(request, () -> false, ignored -> {});
	}

	// Review scenario (a): before the fix a production request run while a control forcing was switched on solved with forcing A
	// and was published under production's identity. A control run is now a request of its own, and production's request is the
	// same before and after it.
	@Test
	void aControlRequestSolvesWithItsForcingUnderItsOwnIdentityAndLeavesProductionsRequestAlone(@TempDir Path directory) throws Exception {
		var request = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false);
		var control = FluvialPreparationRequest.control(request.preset(), request.noises(), request.worldSeed(), request.spawnSearchCenter(), ErosionForcing.A);
		var production = prepare(directory.resolve("production"), request);
		var a = prepare(directory.resolve("control"), control);
		var again = prepare(directory.resolve("again"), request);
		var settings = request.preset().fluvialErosion();
		assertEquals(CanonicalSettingsFingerprint.of(settings), production.settingsFingerprint());
		assertEquals(CanonicalSettingsFingerprint.of(settings, ErosionForcing.A), a.settingsFingerprint());
		assertNotEquals(production.settingsFingerprint(), a.settingsFingerprint());
		assertNotEquals(production.islands().getFirst().storedFormHash(), a.islands().getFirst().storedFormHash(), "the control run solved with forcing A");
		assertEquals(production.islands().getFirst().storedFormHash(), again.islands().getFirst().storedFormHash());
		assertEquals(production.settingsFingerprint(), again.settingsFingerprint());
		assertEquals(production.manifestKey(), again.manifestKey());
	}

	// Review scenario (b): before the fix a control run entering while a production compute sampled made that compute solve with
	// forcing A. A control preparation now runs beside a production compute without touching it.
	@Test
	void aConcurrentControlComputationCannotChangeAProductionSolve() throws Exception {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var production = CanonicalWorldFixture.preparation(preset, SEED, () -> 256L << 20, SMALL, new AtomicInteger(), ErosionForcing.PRODUCTION);
		var overrides = ErosionOverrides.of(Map.of("sediment", "false", "captureBudget", "0", "alluviumMax", "0", "hillslopeRhoMax", "0", "lakeKeepMargin", "0"));
		var control = CanonicalWorldFixture.preparation(preset, SEED, () -> 256L << 20, SMALL, new AtomicInteger(), ErosionForcing.A, overrides);
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY - 1, () -> false);
		var plan = plan(production, work);
		var controlPlan = plan(control, work);
		var clean = assertInstanceOf(LandmassPreparation.Computed.class, production.compute(plan, work));

		var controlSolving = new CountDownLatch(1);
		var controlInput = new AtomicReference<HydrologyInput>();
		control.solveInputForTest(input -> {
			controlInput.set(input);
			controlSolving.countDown();
		});
		var productionInput = new AtomicReference<HydrologyInput>();
		production.solveInputForTest(productionInput::set);
		var controlResult = new AtomicReference<LandmassPreparation.Computation>();
		var started = new AtomicBoolean();
		var other = new Thread(() -> controlResult.set(control.compute(controlPlan, work)), "control-forcing-run");
		var raced = production.compute(plan, work, event -> {
			if (event.stage() == FluvialPreparationProgress.Stage.SAMPLING && started.compareAndSet(false, true)) {
				other.start();
				try {
					assertTrue(TestDeadlines.await(controlSolving, 120, TimeUnit.SECONDS), "the control run reached its solve while production sampled");
				} catch (InterruptedException interrupted) {
					throw new IllegalStateException(interrupted);
				}
			}
		});
		TestDeadlines.join(other, 120, TimeUnit.SECONDS);
		assertTrue(started.get());
		var computed = assertInstanceOf(LandmassPreparation.Computed.class, raced);
		assertEquals(0.85, productionInput.get().erosion.upliftFactor);
		assertEquals(20, productionInput.get().erosion.upliftSteps);
		assertTrue(productionInput.get().erosion.upliftAdditive);
		assertTrue(productionInput.get().erosion.sediment);
		assertEquals(5, productionInput.get().erosion.captureBudget);
		assertEquals(clean.storedFormHash(), computed.storedFormHash());
		// The control run did solve with forcing A.
		assertEquals(1.0, controlInput.get().erosion.upliftFactor);
		assertEquals(0, controlInput.get().erosion.upliftSteps);
		assertFalse(controlInput.get().erosion.upliftAdditive);
		assertFalse(controlInput.get().erosion.sediment);
		assertEquals(0, controlInput.get().erosion.captureBudget);
		assertEquals(CanonicalSettingsFingerprint.of(preset.fluvialErosion(), ErosionForcing.A, overrides), control.settingsFingerprint());
		var controlComputed = assertInstanceOf(LandmassPreparation.Computed.class, controlResult.get());
		assertNotEquals(clean.storedFormHash(), controlComputed.storedFormHash());
	}

	// A control request's result never lands in a production world: its manifest carries the control identity, production's
	// identity cannot open it, and a world created from its exported datapack refuses the bundle and holds no seed of it.
	@Test
	void aControlResultNeverReachesAProductionWorld(@TempDir Path directory) throws Exception {
		var request = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false);
		var preset = request.preset();
		var control = FluvialPreparationRequest.control(preset, request.noises(), request.worldSeed(), request.spawnSearchCenter(), ErosionForcing.A);
		var preview = FluvialPreparationServiceTest.store(directory.resolve("preview"));
		var service = CanonicalWorldFixture.service(preview, 1, () -> 256L << 20, LAND, new AtomicInteger());
		var result = service.prepare(control, () -> false, ignored -> {});
		var identity = FluvialRepository.Identity.of(preset, request.worldSeed());
		assertNotEquals(identity.settingsFingerprint(), result.manifest().settingsFingerprint());
		assertThrows(FluvialOverlayUnavailableException.class, () -> FluvialRepository.verify(result.storeRoot(), result.manifestKey(), identity));

		Path world = Files.createDirectory(directory.resolve("world"));
		var worldRequest = new FluvialOverlayRequest(world, null, WorldFluvialBinding.DIMENSION_ID, request.worldSeed(), preset);
		var production = FluvialTransportIdentities.active(worldRequest);
		var controlIdentity = new FluvialTransportIdentity(production.seed(), production.dimension(), production.preset(), production.terrain(),
			result.settingsFingerprint(), production.noiseRegistry(), production.unitsPerNormalized(), production.seaLevel(), production.policy());
		// A control pack must reach the settings check in current transport, with all other identities matching.
		Path pack = directory.resolve("pack");
		WorldFluvialBundleExporter.exportPreparedV4(pack, preview, result.manifest(), result.canonicalLandmasses(), controlIdentity);
		Path bundle = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		List<String> info = new ArrayList<>();
		var loader = new WorldFluvialRepositoryLoader(overlay -> name -> open(bundle.resolve(name)), 8, info::add, message -> {});
		var failure = assertThrows(FluvialOverlayUnavailableException.class,
			() -> loader.load(worldRequest));
		assertEquals(FluvialOverlayUnavailableException.Reason.BOUND_ELSEWHERE, failure.reason(), failure::getMessage);
		assertEquals(BindingMismatch.Field.SETTINGS, failure.bindingMismatch());
		assertFalse(Files.exists(WorldFluvialRepositoryLoader.storeRoot(world, WorldFluvialBinding.DIMENSION_ID)),
			"refusing a control run must leave the production world without a hydrology store");
	}

	// The review's m-a: the legacy reference path builds its own request from the one it is given, and a control request keeps
	// its forcing there: the solve runs forcing A, the result carries the control identity and differs from production's.
	@Test
	void aControlRequestOnTheLegacyReferencePathSolvesWithItsForcingUnderItsOwnIdentity(@TempDir Path directory) throws Exception {
		var production = FluvialPreparationServiceTest.request(SEED);
		var overrides = ErosionOverrides.of(Map.of("sediment", "false", "captureBudget", "0"));
		var control = FluvialPreparationRequest.control(production.preset(), production.noises(), production.worldSeed(), null, ErosionForcing.A, overrides);
		var seenProduction = new AtomicReference<ErosionParameters>();
		var seenControl = new AtomicReference<ErosionParameters>();
		var p = legacy(directory.resolve("production"), seenProduction).prepare(production, () -> false, ignored -> {});
		var a = legacy(directory.resolve("control"), seenControl).prepare(control, () -> false, ignored -> {});
		var settings = production.preset().fluvialErosion();
		assertEquals(0.85, seenProduction.get().upliftFactor);
		assertTrue(seenProduction.get().upliftAdditive);
		assertEquals(1.0, seenControl.get().upliftFactor, "the legacy control run solved with forcing A");
		assertEquals(0, seenControl.get().upliftSteps);
		assertFalse(seenControl.get().upliftAdditive);
		assertTrue(seenProduction.get().sediment);
		assertEquals(5, seenProduction.get().captureBudget);
		assertFalse(seenControl.get().sediment);
		assertEquals(0, seenControl.get().captureBudget);
		assertEquals(FluvialInputFingerprint.settings(settings), p.settingsFingerprint());
		assertEquals(FluvialInputFingerprint.settings(settings, ErosionForcing.A, overrides), a.settingsFingerprint());
		assertNotEquals(p.settingsFingerprint(), a.settingsFingerprint());
		assertNotEquals(p.islands().getFirst().storedFormHash(), a.islands().getFirst().storedFormHash());
		assertNotEquals(p.manifestKey(), a.manifestKey());
	}

	private static FluvialPreparationService legacy(Path store, AtomicReference<ErosionParameters> seen) throws IOException {
		return FluvialPreparationService.legacyReference(FluvialPreparationServiceTest.store(store), 1, () -> 6L << 30, input -> {
			seen.set(input.erosion);
			return HydrologySolver.solve(input);
		});
	}

	private static LandmassPreparation.Plan plan(LandmassPreparation preparation, PreparationWork work) {
		var resolved = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(BlockPos.ZERO, work)).descriptor();
		return assertInstanceOf(LandmassPreparation.Plan.class, preparation.plan(resolved, new LandmassPreparation.Named(FluvialQuality.DRAFT)));
	}

	private static InputStream open(Path file) throws IOException {
		try {
			return Files.newInputStream(file);
		} catch (NoSuchFileException missing) {
			throw new FileNotFoundException(file.toString());
		}
	}
}
