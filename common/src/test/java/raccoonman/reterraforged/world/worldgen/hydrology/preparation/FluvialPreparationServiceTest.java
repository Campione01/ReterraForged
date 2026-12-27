package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleVerifier;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage.BlockBase;

class FluvialPreparationServiceTest {
	private static final long SEED = 42;
	private static final long HEAP = 6L << 30;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void legacyReferenceOneAndFourWorkersKeepTheSameVerifiedCoreBytes(@TempDir Path directory) throws Exception {
		var request = request(SEED);
		var progress = new ArrayList<FluvialPreparationProgress>();
		Path first = directory.resolve("first"), second = directory.resolve("second");
		// The full Gradle worker has a 512 MiB cap; the memory-budget refusal is tested separately.
		var serial = FluvialPreparationService.legacyReference(store(first), 1, () -> HEAP, HydrologySolver::solve);
		var a = serial.prepare(request, () -> false, progress::add);
		var b = FluvialPreparationService.legacyReference(store(second), 4, () -> HEAP, HydrologySolver::solve)
			.prepare(request, () -> false, ignored -> {});
		assertEquals(a.manifestKey(), b.manifestKey());
		assertEquals(a.manifest().island(0), b.manifest().island(0));
		assertEquals(snapshot(first), snapshot(second));
		assertEquals(3, snapshot(first).size());
		assertTrue(a.islands().getFirst().lattice().enclosed());
		assertEquals(0, a.islands().getFirst().excludedNodes());
		assertTrue(a.islands().getFirst().landNodes() > 1000);
		assertTrue(a.skippedCandidates().isEmpty());
		assertEquals(1, a.consideredIslandCount());
		assertEquals(0.0, progress.getFirst().totalProgress());
		assertEquals(1.0, progress.getLast().totalProgress());
		assertEquals(Stage.READY, progress.getLast().stage());
		for (int n = 1; n < progress.size(); n++) assertTrue(progress.get(n).totalProgress() >= progress.get(n - 1).totalProgress());
		assertNoRunThreads();
		assertTrue(a.canonicalLandmasses().isEmpty(), "the explicit legacy reference is not an editor-export acceptance result");
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void canonicalEditorUsesTheExplorationComputeAndExportsDetailedMetadataForBalancedSettings(boolean fineOnly, @TempDir Path directory) throws Exception {
		var request = canonicalRequest(FluvialQuality.DETAILED, fineOnly);
		var preset = request.preset();
		CanonicalWorldFixture.Land land = fineOnly
			? (x, z) -> x >= 16 && x <= 640 && z >= 16 && z <= 640 && !(x % 256 == 0 && z % 256 == 0)
			: (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
		var closed = new AtomicInteger();
		var progress = new ArrayList<FluvialPreparationProgress>();
		Path first = directory.resolve("canonical-1"), second = directory.resolve("canonical-4");
		var serial = CanonicalWorldFixture.service(store(first), 1, () -> 512L << 20, land, closed);
		var a = serial.prepare(request, () -> false, progress::add);
		var b = CanonicalWorldFixture.service(store(second), 4, () -> 512L << 20, land, closed).prepare(request, () -> false, ignored -> {});
		assertEquals(a.manifestKey(), b.manifestKey());
		assertEquals(snapshot(first), snapshot(second));
		assertEquals(1, a.canonicalLandmasses().size());
		String id = a.manifest().island(0).domainId();
		var prepared = a.canonicalLandmasses().get(id);
		assertEquals(fineOnly ? LandmassKind.FINE_ONLY : LandmassKind.COARSE, prepared.descriptor().canonicalKind().orElseThrow());
		assertEquals(FluvialQuality.DETAILED.nodeBudget(), prepared.nodeBudget());
		assertThrows(UnsupportedOperationException.class, () -> a.canonicalLandmasses().clear());
		var direct = CanonicalWorldFixture.preparation(preset, SEED, () -> 512L << 20, land, closed);
		BlockPos point = fineOnly ? new BlockPos(16, 0, 16) : BlockPos.ZERO;
		var resolved = assertInstanceOf(LandmassPreparation.Resolved.class, direct.resolve(point, PreparationWork.fixed(1, 4, () -> false)));
		assertEquals(prepared.descriptor().id(), resolved.descriptor().id());
		assertEquals(prepared.descriptor().contentHash(), resolved.descriptor().contentHash());
		assertArrayEquals(prepared.descriptor().coarseLandMask(), resolved.descriptor().coarseLandMask());
		var plan = assertInstanceOf(LandmassPreparation.Plan.class, direct.plan(resolved.descriptor(), new LandmassPreparation.Named(FluvialQuality.DETAILED)));
		var computed = assertInstanceOf(LandmassPreparation.Computed.class, direct.compute(plan, PreparationWork.fixed(1, 4, () -> false)));
		assertEquals(computed.storedFormHash(), a.islands().getFirst().storedFormHash());
		assertEquals(computed.inputContentHash(), a.islands().getFirst().inputContentHash());
		assertEquals(6, closed.get());
		assertEquals(1, progress.stream().filter(event -> event.stage() == Stage.READY).count(), "API readiness cannot escape before publication");
		assertEquals(1.0, progress.getLast().totalProgress());
		for (int i = 1; i < progress.size(); i++) assertTrue(progress.get(i).totalProgress() >= progress.get(i - 1).totalProgress());

		Path output = directory.resolve("datapack");
		WorldFluvialBinding binding = serial.exportBundle(output, a);
		Set<String> expected = new HashSet<>();
		expected.add(WorldFluvialBinding.FILE_NAME);
		expected.add(CanonicalLandmassFile.FILE_NAME);
		for (ArtifactKey key : binding.artifactKeys()) expected.add(key.fileName());
		assertFalse(prepared.geometryKeys().isEmpty());
		for (ArtifactKey key : prepared.geometryKeys()) expected.add(key.fileName());
		Path bundle = output.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		try (var files = Files.list(bundle)) {
			assertEquals(expected, Set.copyOf(files.map(file -> file.getFileName().toString()).toList()));
		}
		var metadata = CanonicalLandmassFile.parse(Files.readAllBytes(bundle.resolve(CanonicalLandmassFile.FILE_NAME)), a.manifest());
		assertEquals(FluvialQuality.DETAILED.nodeBudget(), metadata.get(id).nodeBudget());
		assertEquals(prepared.geometryKeys(), metadata.get(id).geometryKeys());
		var legacyShape = new FluvialPreparationResult(a.storeDirectory(), a.manifest(), a.islands(), a.elapsedMillis(), a.skippedCandidates());
		var older = assertThrows(UnsupportedArtifactVersionException.class, () -> serial.exportBundle(directory.resolve("missing-canonical-metadata"), legacyShape));
		assertEquals(2, older.foundVersion());
		assertEquals(LandmassKind.COARSE.identityVersion(), older.supportedVersion());
		var balanced = preset.copy();
		balanced.fluvialErosion().quality = FluvialQuality.BALANCED;
		assertEquals(request.settingsFingerprint(), CanonicalSettingsFingerprint.of(balanced.fluvialErosion()));
		for (int variant = 0; variant < 3; variant++) {
			Path zip = directory.resolve("canonical-pack-" + variant + ".zip");
			var key = a.manifest().island(0).vectorsKey();
			zip(bundle, zip, variant == 1 ? key.fileName() : "", variant == 2 ? key.fileName() : "");
			if (variant == 0) {
				var read = WorldFluvialBundleVerifier.requireZip(zip, SEED, WorldFluvialBinding.DIMENSION_ID,
					request.inputFingerprint(), CanonicalSettingsFingerprint.of(balanced.fluvialErosion()));
				assertEquals(a.manifestKey(), read.manifestKey());
			} else {
				assertThrows(IOException.class, () -> WorldFluvialBundleVerifier.requireZip(zip, SEED, WorldFluvialBinding.DIMENSION_ID,
					request.inputFingerprint(), request.settingsFingerprint()));
			}
		}
		assertNoRunThreads();
	}

	@Test
	void fourWorkersFitCoverageAndRillsOnTheirLanesAndStoreTheFilesOfOne(@TempDir Path directory) throws Exception {
		var preset = canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.rivers().rillsEnabled = true;
		preset.fluvialErosion().densityTicks = FluvialErosionSettings.DENSITY_TICKS_MAX;
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		// A head can now need the trunk area of 650,000 instead of 400,000 at the same density.
		// Scale the three catchments by that ratio and the relief with their radius to retain the headwater slopes.
		double scale = Math.sqrt(650_000.0 / 400_000.0);
		double radius = 1200 * scale, summit = 200 * scale;
		float perBlock = 1.5F / preset.world().properties.worldHeight;
		CanonicalWorldFixture.Surface island = (x, z, cell, water) -> {
			double out = Math.hypot(x, z) / radius, ridge = Math.abs(Math.sin(1.5 * Math.atan2(z, x)));
			double height = out < 1 ? summit * (1 - out) * (1 - out * (1 - ridge)) + 1 : -5;
			// The fixture defaults to flats. The source rule and erosion both need the mountain rock of these valleys.
			if (height > 0) cell.terrain = TerrainType.MOUNTAINS_1;
			cell.height = water + (float) (height * perBlock);
			return height > 0;
		};
		Path first = directory.resolve("lanes-1"), second = directory.resolve("lanes-4");
		var closed = new AtomicInteger();
		long leaves = NativeCoverageProbes.workerLeaves(), routes = RillPreparation.laneRoutes();
		var a = CanonicalWorldFixture.service(store(first), 1, () -> 1L << 30, island, closed).prepare(request, () -> false, ignored -> {});
		assertEquals(leaves, NativeCoverageProbes.workerLeaves(), "one worker keeps the scalar coverage");
		assertEquals(routes, RillPreparation.laneRoutes(), "one worker keeps the serial rill plan");
		var store = store(second);
		var b = CanonicalWorldFixture.service(store, 4, () -> 1L << 30, island, closed).prepare(request, () -> false, ignored -> {});
		assertTrue(NativeCoverageProbes.workerLeaves() > leaves, "the coverage came from the sampling workers");
		long taken = RillPreparation.laneRoutes() - routes;
		assertTrue(taken >= 2, "expected at least two rill routes from the lanes, got " + taken);
		assertEquals(a.manifestKey(), b.manifestKey());
		assertEquals(snapshot(first), snapshot(second));
		var entry = b.manifest().island(0);
		var plan = RillPlanArtifact.read(store, entry.rills(), entry.domainId(), entry.storedFormHash());
		assertFalse(plan.isEmpty());
		assertTrue(plan.columns().stream().anyMatch(column -> column.isWet()), "the stored plan must contain water");
		assertNoRunThreads();
	}

	@ParameterizedTest
	@EnumSource(value = Stage.class, names = {"ANCHOR", "DOMAIN", "LATTICE", "SAMPLING", "EXCLUSION", "STORED_FORM", "SERIALIZING", "VERIFYING", "MANIFEST"})
	void canonicalCancellationBeforeEveryPublicationStepLeavesExistingStoreUntouched(Stage stage, @TempDir Path directory) throws Exception {
		var store = store(directory);
		Files.writeString(store.directory().resolve("old-ready.marker"), "unchanged");
		var before = snapshot(directory);
		var cancelled = new AtomicBoolean();
		var service = CanonicalWorldFixture.service(store, 4, () -> 256L << 20, (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
		assertThrows(CancellationException.class, () -> service.prepare(canonicalRequest(FluvialQuality.DRAFT, false), cancelled::get, event -> {
			if (event.stage() == stage && (stage != Stage.SAMPLING || event.stageProgress() > 0.0)) cancelled.set(true);
		}));
		assertTrue(cancelled.get());
		assertFalse(service.isRunning());
		assertEquals(before, snapshot(directory));
		assertOnlyLiveDirectory(directory);
		assertNoRunThreads();
	}

	@Test
	void registeredOverlayIsBypassedAndBaseInputsAreOriginal(@TempDir Path directory) throws Exception {
		var request = request(SEED);
		var preset = request.preset();
		var calls = new AtomicInteger();
		var overlay = new CountingOverlay(calls);
		var registry = FluvialOverlayRegistry.global();
		var registration = registry.register(overlay, SEED, FluvialOverlayRegistry.OVERWORLD, preset, null);
		try {
			assertSame(overlay, registry.lookup(preset, (int) SEED));
			var source = new AtomicReference<BlockBase>();
			var storedComplete = new AtomicBoolean();
			var service = new FluvialPreparationService(store(directory), 4, () -> HEAP, input -> {
				assertProduction5c5dProfile(input);
				var base = input.blockBase;
				assertNotNull(base);
				assertEquals(input.originX, base.originX());
				assertEquals(input.originZ, base.originZ());
				var direct = GeneratorContext.makeUncached(preset, request.noises(), (int) SEED, 3, 0, 2, null);
				try {
					var cell = new Cell();
					int node = IntStream.range(0, input.nodeKind.length)
						.filter(n -> input.nodeKind[n] == HydrologyInput.LAND && input.owned[n] != 0).findFirst().orElseThrow();
					int x0 = (int) (input.originX + node % input.width * input.spacing + 1);
					int z0 = (int) (input.originZ + node / input.width * input.spacing + 1);
					float[] frame = new float[9];
					base.source().loadFrame(x0, z0, 3, frame);
					for (int z = 0; z < 3; z++) {
						for (int x = 0; x < 3; x++) {
							direct.generator.getHeightmap().applyTerrain(cell.reset(), x0 + x, z0 + z);
							assertEquals(Float.floatToRawIntBits(cell.height * direct.levels.worldHeight), Float.floatToRawIntBits(frame[z * 3 + x]));
						}
					}
					for (int n = 0; n < input.baseElevation.length; n += 997) {
						direct.generator.getHeightmap().applyTerrain(cell.reset(),
							(float) (input.originX + n % input.width * input.spacing), (float) (input.originZ + n / input.width * input.spacing));
						assertEquals(Float.floatToRawIntBits(cell.height * direct.levels.worldHeight),
							Float.floatToRawIntBits(input.baseElevation[n]));
					}
				} finally {
					direct.close();
				}
				source.set(base);
				return HydrologySolver.solve(input);
			});
			assertNotNull(service.prepare(request, () -> false, event -> {
				if (event.stage() == Stage.STORED_FORM && event.stageProgress() == 1.0) {
					assertFalse(storedComplete.getAndSet(true));
					var base = source.getAndSet(null);
					assertNotNull(base);
					assertThrows(IllegalStateException.class, () -> base.source().height(base.originX(), base.originZ()));
				}
				if (event.stage() == Stage.SERIALIZING) assertTrue(storedComplete.get());
			}));
			assertTrue(storedComplete.get());
			assertEquals(0, calls.get());
			assertNoRunThreads();
		} finally {
			registry.unregister(registration);
		}
	}

	@ParameterizedTest
	@EnumSource(value = Stage.class, names = {"ANCHOR", "DOMAIN", "LATTICE", "SAMPLING", "EXCLUSION", "STORED_FORM",
		"SERIALIZING", "VERIFYING", "MANIFEST"})
	void cancellationBeforeEveryPublishStepLeavesTheStoreUnchanged(Stage stage, @TempDir Path directory) throws Exception {
		var store = store(directory);
		Files.writeString(store.directory().resolve("old-ready.marker"), "unchanged");
		var before = snapshot(directory);
		var stop = new AtomicBoolean();
		var refs = new ArrayList<WeakReference<?>>();
		var service = new FluvialPreparationService(store, 4, () -> HEAP, input -> {
			remember(input, refs);
			return HydrologySolver.solve(input);
		});
		assertThrows(CancellationException.class, () -> service.prepare(request(SEED), stop::get, event -> {
			assertOwnedThread(true);
			if (event.stage() == stage && (stage != Stage.SAMPLING || event.stageProgress() > 0.0)) stop.set(true);
		}));
		assertTrue(stop.get());
		assertEquals(before, snapshot(directory));
		assertOnlyLiveDirectory(directory);
		assertNoRunThreads();
		if (stage == Stage.VERIFYING) assertCollectable(service, refs);
	}

	@Test
	void editorStartConsumesThePostCollectionReadingFromTheMatchingEstimate(@TempDir Path directory) throws Exception {
		var preset = canonicalRequest(FluvialQuality.BALANCED, false).preset();
		preset.fluvialErosion().fastMode = false;
		long max = 4L << 30, used = 371_925_832L, peak = 5_115_114_023L;
		var free = new AtomicLong(max - (800L << 20));
		var collector = new AdmissionCollector(System::nanoTime, () -> free.set(max - used));
		var service = CanonicalWorldFixture.service(store(directory), 1, () -> HEAP,
			(x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
		service.forecastForTest(new HeapReservations(collector, System::nanoTime, max, free::get),
			input -> new FullModeMemoryForecast.Peak(peak, 0L));
		service.computeForTest((plan, ordinal) -> fail("refused before sampling"));
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		var estimate = service.estimateEditor(request, () -> false, null).orElseThrow();
		var report = estimate.memory();
		assertTrue(report.heap().collectionCompleted());
		assertEquals(used, report.heap().usedBytes());
		assertEquals(3_493_544_734L, report.selected().availableBytes());
		assertEquals(6144, report.selected().displayedHeapMiB());
		assertEquals(5, report.alternatives().size());
		assertTrue(report.alternatives().getFirst().quick());
		assertEquals(FluvialQuality.BALANCED, report.alternatives().getFirst().quality());
		assertTrue(report.alternatives().getFirst().fits());
		assertSame(report, estimate.advice().editorMemory());

		// The UI freezes a new request for Start. A different amount of incidental
		// garbage between the two must not shift the displayed half-GiB bucket.
		free.set(max - (800L << 20));
		var start = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		var failure = assertThrows(IOException.class, () -> service.prepare(start, () -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusedException.find(failure);
		assertSame(report, refusal.editorMemory());
		assertEquals(estimate.advice().forecast(), refusal.forecast());
		assertEquals(1L, collector.collections());
	}

	@Test
	void quickAdmissionListsEveryLowerPlanAgainstItsOwnReserve(@TempDir Path directory) throws Exception {
		var preset = canonicalRequest(FluvialQuality.BALANCED, false).preset();
		preset.fluvialErosion().fastMode = true;
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		long max = 4L << 30, free = (64L << 20) + FluvialPreparationRequest.Origin.OTHER.headroom(max);
		var collector = new AdmissionCollector(System::nanoTime, () -> {});
		var service = CanonicalWorldFixture.service(store(directory), 1, () -> HEAP,
			(x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
		service.forecastForTest(new HeapReservations(collector, System::nanoTime, max, () -> free), input -> {
			var named = (LandmassPreparation.Named) input.quality();
			long available = free - FluvialPreparationRequest.Origin.EDITOR.headroom(max);
			return new FullModeMemoryForecast.Peak(available + (named.quality() == FluvialQuality.FAST ? 1 : 0), 0);
		});
		service.computeForTest((plan, ordinal) -> fail("QUICK must refuse at LATTICE"));
		var estimate = service.estimateEditorAdmission(request, () -> false, null).orElseThrow();
		assertNull(estimate.time());
		var report = estimate.memory();
		assertTrue(report.selected().quick());
		assertFalse(report.selected().fits());
		assertEquals(64L << 20, report.selected().availableBytes());
		assertTrue(report.selected().requiredBytes() > report.selected().availableBytes());
		var rows = report.alternatives();
		assertEquals(List.of(FluvialQuality.FAST, FluvialQuality.FAST, FluvialQuality.DRAFT, FluvialQuality.DRAFT),
			rows.stream().map(EditorMemory.Option::quality).toList());
		assertEquals(List.of(false, true, false, true), rows.stream().map(EditorMemory.Option::quick).toList());
		assertEquals(List.of(false, false, true, false), rows.stream().map(EditorMemory.Option::fits).toList());
		for (var row : rows) {
			assertTrue(row.requiredBytes() > 0);
			assertEquals(report.heap().availableBytes(row.quick()), row.availableBytes());
		}
		assertEquals(rows.get(2).requiredBytes(), rows.get(2).availableBytes());
		assertNull(report.recommendedQuality(), "no QUICK quality fits");
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusedException.find(failure);
		assertSame(report, refusal.editorMemory());
		assertEquals(report.selected().displayedHeapMiB(), refusal.forecast().requiredMiB());
		assertEquals(1L, collector.collections());
	}

	@Test
	void editorAdviceAndStartRespectTheInjectedHeapBudget(@TempDir Path directory) throws Exception {
		var preset = canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.fluvialErosion().fastMode = false;
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		long peak = 512L << 20, pending = 2L << 20;
		var budget = new AtomicLong(peak + pending);
		var service = CanonicalWorldFixture.service(store(directory), 1, budget::get,
			(x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), System::nanoTime, HEAP, () -> HEAP);
		service.forecastForTest(account, input -> new FullModeMemoryForecast.Peak(peak, 0L));
		service.computeForTest((plan, ordinal) -> {
			throw new AssertionError("Start must refuse before solving");
		});

		var expected = new FluvialPreparationRefusedException.Forecast(6656, 6144, false);
		try (var peer = account.open()) {
			peer.admit(pending, pending, HEAP, account.snapshot());
			assertNull(service.estimateEditor(request, () -> false, null).orElseThrow().advice());
			budget.decrementAndGet();
			var advice = service.estimateEditor(request, () -> false, null).orElseThrow().advice();
			assertNotNull(advice);
			assertEquals(expected, advice.forecast());
		}
		budget.set(peak - 1);
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusedException.find(failure);
		assertNotNull(refusal);
		assertEquals(expected, refusal.forecast());
	}

	@Test
	void preflightRefusesBeforeSamplingAndRecommendsTheHighestFittingQuality(@TempDir Path directory) throws Exception {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DETAILED;
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), SEED);
		var store = store(directory);
		var stages = new ArrayList<Stage>();
		var service = new FluvialPreparationService(store, 4, () -> 1L, input -> {
			throw new AssertionError("preflight must stop before invoking the solver");
		});
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, value -> stages.add(value.stage())));
		assertTrue(failure.getMessage().contains("lattice"), failure.toString());
		assertTrue(failure.getMessage().contains("Not enough heap for DETAILED"), failure.toString());
		assertTrue(failure.getMessage().contains("No lower quality fits"), failure.toString());
		assertFalse(stages.contains(Stage.SAMPLING));
		assertEquals(Map.of(), snapshot(directory));
		assertOnlyLiveDirectory(directory);
		assertNoRunThreads();
		var domain = new PreparationDomains.Domain("owner", 21760, 17920, 256,
			new HydrologyBounds(-2816, -5632, 39936, 31488), new long[0]);
		var best = FluvialQuality.DETAILED;
		var plans = List.of(domain.plan(best.nodeBudget()));
		long required = (32L << 20) + 365L * plans.getFirst().nodes();
		assertEquals(required, FluvialPreparationService.requiredHeap(plans.getFirst().nodes()));
		assertDoesNotThrow(() -> FluvialPreparationService.preflight(List.of(domain), plans, best, required));
		var under = assertThrows(FluvialPreparationRefusedException.class,
			() -> FluvialPreparationService.preflight(List.of(domain), plans, best, required - 1));
		assertEquals(FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY, under.kind());
		var recommends = assertThrows(IOException.class, () -> FluvialPreparationService.preflight(List.of(domain), plans, best,
			FluvialPreparationService.requiredHeap(domain.plan(FluvialQuality.FAST.nodeBudget()).nodes())));
		assertTrue(recommends.getMessage().endsWith("Choose FAST."), recommends.toString());
	}

	@Test
	void successCpuFailureWriteFailureAndReadbackFailureDoNotRetainArrays(@TempDir Path directory) throws Exception {
		for (Stage stage : List.of(Stage.READY, Stage.EVOLUTION, Stage.SERIALIZING, Stage.VERIFYING)) {
			Path root = directory.resolve(stage.name());
			var store = store(root);
			var refs = new ArrayList<WeakReference<?>>();
			var service = new FluvialPreparationService(store, 4, () -> HEAP, input -> {
				remember(input, refs);
				if (stage == Stage.EVOLUTION) {
					input.control.progress("erosion", 0.5);
					throw new IllegalStateException("injected solve failure");
				}
				var result = HydrologySolver.solve(input);
				refs.add(new WeakReference<>(result.stored.tiles));
				return result;
			});
			Consumer<FluvialPreparationProgress> injection = event -> {
				if (event.stage() != stage || event.stageProgress() != 0.0) return;
				try (var roots = Files.list(root)) {
					Path stagingRoot = roots.filter(path -> path.getFileName().toString().startsWith(".staging-")).findFirst().orElseThrow();
					Path staged = stagingRoot.resolve("v" + HydrologyArtifactStore.STORE_VERSION);
					if (stage == Stage.SERIALIZING) {
						Files.delete(staged); // A real write error: the stage vanished before the raster creates its temp file.
					} else if (stage == Stage.VERIFYING) {
						try (var files = Files.list(staged)) {
							Path raster = files.filter(path -> path.getFileName().toString().endsWith(ArtifactKey.suffix(ArtifactKind.RASTER))).findFirst().orElseThrow();
							try (var channel = new java.io.RandomAccessFile(raster.toFile(), "rw")) {
								channel.seek(channel.length() - 1);
								int value = channel.read();
								channel.seek(channel.length() - 1);
								channel.write(value ^ 1);
							}
						}
					}
				} catch (IOException error) {
					throw new java.io.UncheckedIOException(error);
				}
			};
			if (stage == Stage.READY) {
				assertNotNull(service.prepare(request(SEED), () -> false, injection));
			} else {
				var failure = assertThrows(IOException.class, () -> service.prepare(request(SEED), () -> false, injection));
				assertTrue(failure.getMessage().contains(stage.name().toLowerCase(java.util.Locale.ROOT)), failure.toString());
				assertEquals(Map.of(), snapshot(root));
			}
			assertOnlyLiveDirectory(root);
			assertNoRunThreads();
			assertCollectable(service, refs);
		}
	}

	@Test
	void realisticOffAndSpawnWithNoLandHaveDistinctFailures(@TempDir Path directory) throws Exception {
		var service = new FluvialPreparationService(directory, 1);
		Preset off = TestContexts.preset();
		var disabled = assertThrows(IOException.class, () -> service.prepare(new FluvialPreparationRequest(off, TestContexts.noise(off), SEED),
			() -> false, ignored -> {}));
		assertTrue(disabled.getMessage().contains("turned off"), disabled.toString());
		Preset ocean = TestContexts.preset();
		ocean.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		ocean.world().controlPoints.shallowOcean = Float.MAX_VALUE;
		var oceanRequest = new FluvialPreparationRequest(ocean, TestContexts.noise(ocean), SEED, BlockPos.ZERO);
		var absent = assertThrows(IOException.class, () -> service.prepare(oceanRequest, () -> false, ignored -> {}));
		assertTrue(absent.getMessage().contains("No land near the spawn"), absent.toString());
		// The same bounded search must not fall back to a point in open sea.
		var samples = new AtomicInteger();
		assertNull(PreparationDomains.anchor(BlockPos.ZERO, (x, z, value) -> {
			samples.incrementAndGet();
			value.set(0, 0, 0.25F, 0.25F, 0, 0);
		}, 256, 64, () -> false));
		assertEquals(129 * 129, samples.get());
		assertEquals(Map.of(), snapshot(directory));
		assertNoRunThreads();
	}

	@Test
	void anEmptyCutSolveIsNotPublished(@TempDir Path directory) throws Exception {
		var service = new FluvialPreparationService(store(directory), 4, () -> HEAP, input -> {
			byte[] land = new byte[input.width * input.height];
			java.util.Arrays.fill(land, HydrologyInput.LAND);
			return HydrologySolver.solve(new HydrologyInput(input.originX, input.originZ, input.spacing, input.width, input.height,
				input.seaLevel, input.baseElevation, land, input.owned, input.erodibility, input.rain, input.erosion, input.network,
				input.read, input.control, input.threadFactory));
		});
		var failure = assertThrows(IOException.class, () -> service.prepare(request(SEED), () -> false, ignored -> {}));
		assertTrue(failure.getMessage().contains("no complete river basin reaches the sea"), failure.toString());
		assertEquals(Map.of(), snapshot(directory));
		assertOnlyLiveDirectory(directory);
		assertNoRunThreads();
	}

	static FluvialPreparationRequest request(long seed) {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		return new FluvialPreparationRequest(preset, TestContexts.noise(preset), seed);
	}

	static FluvialPreparationRequest canonicalRequest(FluvialQuality quality, boolean fineOnly) {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = quality;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.world().properties.spawnType = SpawnType.USER_SELECTED;
		preset.world().properties.spawnX = fineOnly ? 16 : 0;
		preset.world().properties.spawnZ = fineOnly ? 16 : 0;
		return new FluvialPreparationRequest(preset, TestContexts.noise(preset), SEED);
	}

	static void assertProduction5c5dProfile(HydrologyInput input) {
		assertNotNull(input.network.planform);
		assertEquals(1.0, input.network.planform.migration);
		assertTrue(input.network.entrenched);
		assertEquals(0.25, input.network.oldReliefShare);
		assertTrue(input.erosion.terraces);
		assertEquals(4.0, input.erosion.beltPlaneMax);
		assertEquals(0.0, input.erosion.climatePulse);
		assertEquals(1.0, input.read.bendAsymmetry);
		assertEquals(2.0, input.read.lakeStrip);
		assertEquals(5.0, input.read.riserWidth);
		assertEquals(1.0, input.read.cliffBands);
		assertEquals(6.0, input.read.layerThickness);
		assertEquals(4.0, input.read.cliffSlope);
		assertEquals(0.7, input.read.talusSlope);
		assertEquals(30, input.erosion.steps);
		assertEquals(0.85, input.erosion.upliftFactor);
		assertEquals(20, input.erosion.upliftSteps);
		assertTrue(input.erosion.upliftAdditive);
		assertTrue(input.erosion.sediment);
		assertEquals(5, input.erosion.captureBudget);
	}

	static HydrologyArtifactStore store(Path root) throws IOException {
		return new HydrologyArtifactStore(root, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
	}

	private static Map<String, ArtifactFingerprint> snapshot(Path root) throws IOException {
		var hashes = new TreeMap<String, ArtifactFingerprint>();
		try (var files = Files.walk(root)) {
			for (Path path : files.filter(Files::isRegularFile).toList()) {
				hashes.put(root.relativize(path).toString(), ArtifactFingerprint.hash(Files.readAllBytes(path)));
			}
		}
		return hashes;
	}

	private static void zip(Path bundle, Path zip, String omit, String corrupt) throws IOException {
		try (var out = new ZipOutputStream(Files.newOutputStream(zip)); var paths = Files.list(bundle)) {
			for (Path path : paths.toList()) {
				String name = path.getFileName().toString();
				if (name.equals(omit)) continue;
				out.putNextEntry(new ZipEntry(WorldFluvialBinding.BUNDLE_DIRECTORY + "/" + name));
				byte[] bytes = Files.readAllBytes(path);
				if (name.equals(corrupt)) bytes[bytes.length - 1] ^= 1;
				out.write(bytes);
				out.closeEntry();
			}
		}
	}

	private static void assertOnlyLiveDirectory(Path root) throws IOException {
		try (var paths = Files.list(root)) {
			assertEquals(List.of(root.resolve("v" + HydrologyArtifactStore.STORE_VERSION)), paths.toList());
		}
	}

	private static void remember(HydrologyInput input, List<WeakReference<?>> refs) {
		assertOwnedThread(false);
		refs.add(new WeakReference<>(input.baseElevation));
		refs.add(new WeakReference<>(input.erodibility));
		refs.add(new WeakReference<>(input.owned));
	}

	private static void assertCollectable(FluvialPreparationService service, List<WeakReference<?>> refs) throws Exception {
		assertFalse(refs.isEmpty());
		for (var field : FluvialPreparationService.class.getDeclaredFields()) {
			if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
			field.setAccessible(true);
			Object value = field.get(service);
			assertFalse(value instanceof HydrologyInput || value instanceof GeneratorContext || value instanceof LatticeSampler.Sampled
				|| value != null && value.getClass().isArray(), field.toString());
		}
		for (int attempt = 0; attempt < 40 && refs.stream().anyMatch(reference -> !reference.refersTo(null)); attempt++) {
			System.gc();
			Thread.sleep(25);
		}
		assertTrue(refs.stream().allMatch(reference -> reference.refersTo(null)), "run arrays remain reachable");
		java.lang.ref.Reference.reachabilityFence(service);
	}

	private static void assertOwnedThread(boolean allowSharedLeaf) {
		Thread thread = Thread.currentThread();
		assertTrue(thread.getName().startsWith("RTF-Fluvial-Preparation-")
			|| (allowSharedLeaf && HydrologyWorkers.isWorker()), thread.getName());
		assertTrue(thread.isDaemon());
		assertTrue(thread.getPriority() < Thread.NORM_PRIORITY);
	}

	private static void assertNoRunThreads() {
		assertFalse(Thread.getAllStackTraces().keySet().stream().anyMatch(thread ->
			thread.isAlive() && (thread.getName().startsWith("RTF-Fluvial-Preparation-") || thread.getName().startsWith("RTF-Landmass"))));
	}

	private record CountingOverlay(AtomicInteger calls) implements FluvialOverlay {
		@Override public boolean intersects(float x0, float z0, float x1, float z1) { calls.incrementAndGet(); return true; }
		@Override public boolean owns(float x, float z) { calls.incrementAndGet(); return true; }
		@Override public void mark(Cell cell, float x, float z) { calls.incrementAndGet(); cell.height += 42; }
		@Override public boolean compose(Cell cell, float x, float z) { calls.incrementAndGet(); cell.height += 42; return true; }
		@Override public void release() { calls.incrementAndGet(); }
	}
}
