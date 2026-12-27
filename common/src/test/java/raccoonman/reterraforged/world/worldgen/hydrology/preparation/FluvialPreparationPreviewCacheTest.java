package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactCompression;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactCompressionRegistry;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.EvolutionSummaryArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyPreviewCache;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.PreviewPreparedInputs;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicNodeRows;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;

class FluvialPreparationPreviewCacheTest {
	private static final long SEED = 0x7a11_0000_0000_002aL;
	private static final long HEAP = 512L << 20;
	private static final CanonicalWorldFixture.Land LAND = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;

	@TempDir Path directory;

	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void rockSettingsSeparateReadyEvenWithTheSameStrataTags() throws Exception {
		var preset = preset().forNewWorld();
		var service = service(this.store());
		var first = prepare(service, preset);
		var changed = preset.copy();
		changed.miscellaneous().strataDecorator ^= true;
		var next = prepare(service, changed);
		assertNotEquals(first.inputFingerprint(), next.inputFingerprint());
		assertNotEquals(first.manifestKey(), next.manifestKey());
		assertEquals(first.settingsFingerprint(), next.settingsFingerprint());
	}

	@Test
	void changingOnlyStrataScaleCannotRestoreAnEarlierPreview() throws Exception {
		var preset = preset();
		var service = service(this.store());
		var first = prepare(service, preset);
		var changed = preset.copy();
		changed.miscellaneous().strataRegionSize = 419;
		var next = prepare(service, changed);
		assertNotEquals(first.inputFingerprint(), next.inputFingerprint());
		assertNotEquals(first.manifestKey(), next.manifestKey());
		assertEquals(first.settingsFingerprint(), next.settingsFingerprint());
		assertEquals(first.manifestKey(), prepare(service, preset).manifestKey());
	}

	@Test
	void repeatedStartAfterReopeningUsesVerifiedReadyBeforeDiscovery() throws Exception {
		var preset = preset();
		var coldStore = this.store();
		var coldService = service(coldStore);
		var cold = prepare(coldService, preset);
		var flow = coldService.readPreviewFlow(cold.manifest().island(0).rasterKey());
		assertNotNull(flow, "Start keeps the original routing area for its READY raster");
		assertTrue(Float.isFinite(flow.at(0, 0)));
		assertTrue(Float.isNaN(flow.at(Integer.MAX_VALUE, 0)));
		assertEquals(2, count(coldStore, ArtifactKind.REQUEST_INDEX), "the verified batch and member indexes exist");

		var reopenedStore = this.store();
		var reopened = new FluvialPreparationService(reopenedStore, 1, () -> HEAP,
			(settings, noises, seed) -> fail("an identical Start must reuse READY before opening a terrain context"));
		var events = new ArrayList<FluvialPreparationProgress>();
		var hit = reopened.prepare(request(preset), () -> false, events::add);
		assertEquals(cold.manifestKey(), hit.manifestKey());
		assertEquals(cold.manifest().island(0), hit.manifest().island(0));
		var reopenedFlow = reopened.readPreviewFlow(hit.manifest().island(0).rasterKey());
		assertNotNull(reopenedFlow);
		assertEquals(flow.at(0, 0), reopenedFlow.at(0, 0));
		assertEquals(cold.islands(), hit.islands(), "reports retain the verified production measurements");
		assertEquals(cold.skippedCandidates(), hit.skippedCandidates());
		assertEquals(cold.resolutionGeodesicCosts(), hit.resolutionGeodesicCosts());
		var id = hit.manifest().island(0).domainId();
		assertEquals(cold.canonicalLandmasses().get(id).geometryKeys(), hit.canonicalLandmasses().get(id).geometryKeys());
		assertEquals(List.of(Stage.ANCHOR, Stage.READY), events.stream().map(FluvialPreparationProgress::stage).toList());
		assertEquals(1, events.getLast().islandCount());

		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		assertEquals(cold.manifestKey(), prepare(reopened, preset).manifestKey(),
			"the policy is bound at transport and preserves reusable preview facts");
	}

	@Test
	void editorStartSeparatesRillPlansAndSharesTerrainSamples() throws Exception {
		var preset = preset();
		assertTrue(preset.rivers().rillsEnabled);
		var enabled = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		var store = this.store();
		var cold = service(store).prepare(enabled, () -> false, ignored -> {});
		var entry = cold.manifest().island(0);
		assertNotNull(entry.rills());
		assertEquals(1, count(store, ArtifactKind.PREPARED_INPUT));

		var reopened = new FluvialPreparationService(this.store(), 1, () -> HEAP,
			(settings, noises, seed) -> fail("repeated editor Start must reuse READY before discovery"));
		var low = new HeapReservations(new AdmissionCollector(() -> 0L, () -> {}), System::nanoTime, 8L << 30, () -> 0L);
		reopened.forecastForTest(low, FullModeMemoryForecast.MODEL);
		var hit = reopened.prepare(enabled, () -> false, ignored -> {});
		assertEquals(cold.manifestKey(), hit.manifestKey());
		assertEquals(entry, hit.manifest().island(0));

		preset.rivers().rillsEnabled = false;
		var disabled = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		var phases = new ArrayList<FluvialPreparationProgress>();
		var core = service(this.store()).prepare(disabled, () -> false, phases::add);
		assertNull(core.manifest().island(0).rills());
		assertEquals(entry.storedFormHash(), core.manifest().island(0).storedFormHash());
		assertEquals(List.of(1.0), phases.stream().filter(event -> event.stage() == Stage.SAMPLING)
			.map(FluvialPreparationProgress::stageProgress).toList());
		assertEquals(4, count(store, ArtifactKind.REQUEST_INDEX));
		assertEquals(entry, reopened.prepare(enabled, () -> false, ignored -> {}).manifest().island(0));

		preset.rivers().rillsEnabled = true;
		preset.fluvialErosion().maximumComputedIslands = 2;
		var changed = service(this.store());
		changed.computeForTest((plan, ordinal) -> fail("the authored member should survive a coverage edit"));
		changed.forecastForTest(low, FullModeMemoryForecast.MODEL);
		var larger = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);
		assertEquals(entry, changed.prepare(larger, () -> false, ignored -> {}).manifest().island(0));
	}

	@Test
	void baseFlowSurvivesErosionEditsButNotSampleChanges() throws Exception {
		var preset = preset();
		var start = request(preset);
		var cold = prepare(service(this.store()), preset);
		var domain = cold.manifest().island(0).domainId();
		var rule = new LandmassPreparation.Named(preset.fluvialErosion().quality);
		var inputs = new LandmassPreparation.PreparedInputRequest(cold.canonicalLandmasses().get(domain).descriptor(),
			start.inputFingerprint(), start.noises(), rule, rule.nodeBudget());
		var cache = HydrologyPreviewCache.open(this.directory);
		var sample = ArtifactFingerprint.hashUtf8("sample");
		var owner = ArtifactFingerprint.hashUtf8("owner").value();
		var first = ArtifactFingerprint.hashUtf8("flow").value();
		try (var stage = new PreviewPreparedInputs(cache)) {
			assertEquals(first, stage.baseFlow(inputs, sample, start.effectiveSettings().effective(), owner, () -> first));
			stage.publishReady(Set.of(domain));
		}

		preset.fluvialErosion().erosionStrength = 0.75;
		var settings = request(preset).effectiveSettings().effective();
		try (var stage = new PreviewPreparedInputs(cache)) {
			assertEquals(first, stage.baseFlow(inputs, sample, settings, owner, () -> fail("BaseFlow must hit")));
			var other = ArtifactFingerprint.hashUtf8("other").value();
			assertEquals(other, stage.baseFlow(inputs, ArtifactFingerprint.hashUtf8("changed"), settings, owner, () -> other));
		}
	}

	@Test
	void erosionEditReusesSampledInputsAndMatchesAColdSolve() throws Exception {
		var preset = preset();
		preset.fluvialErosion().evolutionSeed = 1;
		var store = this.store();
		var cold = prepare(service(store), preset);
		assertEquals(1, count(store, ArtifactKind.PREPARED_INPUT), "the cold Start publishes its READY prepared inputs");
		var summary = HydrologyArtifactFingerprints.evolutionSummary(cold.manifest().island(0).rasterKey());
		var receipt = store.read(summary, EvolutionSummaryArtifact.INSTANCE).orElseThrow();
		assertTrue(receipt.metrics().isPresent());
		var run = receipt.run().orElseThrow();
		assertEquals(FluvialInputFingerprint.solverSeed(SEED, 1), run.solverSeed());
		assertEquals(1, run.configuredEvolutionSeed().orElseThrow());

		preset.fluvialErosion().erosionStrength = 0.75;
		var phases = new ArrayList<FluvialPreparationProgress>();
		var edited = service(this.store()).prepare(request(preset), () -> false, phases::add);
		var sampling = phases.stream().filter(event -> event.stage() == Stage.SAMPLING)
			.map(FluvialPreparationProgress::stageProgress).toList();
		assertEquals(List.of(1.0), sampling, "an erosion-only edit restores samples without running the sampler");
		assertTrue(phases.stream().anyMatch(event -> event.stage() == Stage.EVOLUTION), "an erosion edit still runs the solve");
		assertNotEquals(cold.settingsFingerprint(), edited.settingsFingerprint());

		var coldControl = prepare(service(FluvialPreparationServiceTest.store(this.directory.resolve("cold-control"))), preset);
		assertEquals(coldControl.islands().getFirst().inputContentHash(), edited.islands().getFirst().inputContentHash());
		assertEquals(coldControl.manifest().island(0).storedFormHash(), edited.manifest().island(0).storedFormHash());
	}

	@Test
	void fastStartSharesSamplesAndKeepsIndependentReadyAndMemberReceipts() throws Exception {
		var standardPreset = preset();
		var standard = prepare(service(this.store()), standardPreset);
		var standardEntry = standard.manifest().island(0);
		var fastPreset = standardPreset.copy();
		fastPreset.fluvialErosion().fastMode = true;
		var frozen = request(fastPreset);
		fastPreset.fluvialErosion().fastMode = false;

		var store = this.store();
		var preparing = service(store);
		var attempts = new AtomicInteger();
		preparing.computeForTest((plan, ordinal) -> {
			assertEquals(ComputationProfile.FAST, plan.profile());
			attempts.incrementAndGet();
			return null;
		});
		var phases = new ArrayList<FluvialPreparationProgress>();
		var fast = preparing.prepare(frozen, () -> false, phases::add);
		var fastEntry = fast.manifest().island(0);
		assertEquals(1, attempts.get(), "a FAST Start must solve even with matching STANDARD READY and member receipts");
		assertEquals(standardEntry.domainId(), fastEntry.domainId());
		assertEquals(standard.inputFingerprint(), fast.inputFingerprint());
		assertEquals(standard.settingsFingerprint(), fast.settingsFingerprint());
		assertEquals(standard.islands().getFirst().lattice(), fast.islands().getFirst().lattice());
		assertEquals(standard.islands().getFirst().inputContentHash(), fast.islands().getFirst().inputContentHash());
		assertEquals(List.of(1.0), phases.stream().filter(event -> event.stage() == Stage.SAMPLING)
			.map(FluvialPreparationProgress::stageProgress).toList(), "the two profiles reuse the same sampled inputs");
		assertEquals(1, count(store, ArtifactKind.PREPARED_INPUT));
		assertEquals(4, count(store, ArtifactKind.REQUEST_INDEX));
		assertNotEquals(standardEntry.rasterKey(), fastEntry.rasterKey());
		assertNotEquals(standardEntry.vectorsKey(), fastEntry.vectorsKey());
		assertEquals(ComputationProfile.FAST, fast.canonicalLandmasses().get(fastEntry.domainId()).profile());
		var flow = preparing.readPreviewFlow(fastEntry.rasterKey());
		assertNotNull(flow);
		assertTrue(Float.isFinite(flow.at(0, 0)));
		FluvialRepository.verify(fast.storeRoot(), fast.manifestKey(), FluvialRepository.Identity.of(standardPreset, SEED));

		var reopened = new FluvialPreparationService(this.store(), 1, () -> HEAP,
			(settings, noises, seed) -> fail("both profiles should hit their own READY after reopening"));
		assertEquals(standard.manifestKey(), prepare(reopened, standardPreset).manifestKey());
		assertEquals(fast.manifestKey(), reopened.prepare(frozen, () -> false, ignored -> {}).manifestKey());

		fastPreset.fluvialErosion().fastMode = true;
		fastPreset.fluvialErosion().maximumComputedIslands = 2;
		var changed = service(this.store());
		changed.computeForTest((plan, ordinal) -> fail("coverage changes must reuse a matching FAST member"));
		assertEquals(fastEntry, prepare(changed, fastPreset).manifest().island(0));
	}

	@Test
	void changedCoverageReplaysDiscoveryAndReusesMatchingReadyMember() throws Exception {
		var preset = preset();
		var first = prepare(service(this.store()), preset);
		preset.fluvialErosion().maximumComputedIslands = 2;
		var reopened = service(this.store());
		reopened.computeForTest((plan, ordinal) -> fail("coverage changes must reuse a matching READY member"));
		var phases = new ArrayList<FluvialPreparationProgress>();
		var changed = reopened.prepare(request(preset), () -> false, phases::add);

		assertEquals(first.manifest().island(0), changed.manifest().island(0));
		assertTrue(phases.stream().anyMatch(event -> event.stage() == Stage.DOMAIN), "the new coverage request runs discovery");
		assertTrue(phases.stream().anyMatch(event -> event.stage() == Stage.MANIFEST), "the new selection publishes a manifest");
		// Coastal discovery skips only actual candidate landmasses. This fixture has one island and sea around it.
		assertEquals(2, changed.dispatch().requestedCount());
		assertEquals(1, changed.dispatch().verifiedCount());
		assertTrue(changed.neighborDiscoveryComplete(), "searching the coast finishes without a cap");
		assertTrue(changed.skippedCandidates().isEmpty(), "the fixture has no neighboring island to skip");
		assertEquals(3, count(this.store(), ArtifactKind.REQUEST_INDEX),
			"the two coverage requests retain separate receipts and share one member receipt");
	}

	@Test
	void readyAndMemberVerificationPreserveRepositoryMemoryRefusals() throws Exception {
		var preset = preset();
		var initial = prepare(service(this.store()), preset);
		var denied = new OutOfMemoryError("vector read");
		var calls = new AtomicInteger();
		// Fail in the repository's real vector read, after the request or member index has opened.
		var codec = new ArtifactCompression() {
			@Override public CompressionCodec codec() { return CompressionCodec.DEFLATE; }
			@Override public boolean available() {
				if (StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
					frame.getClassName().equals(FluvialRepository.class.getName()) && frame.getMethodName().equals("verifyCachedIsland")))) {
					calls.incrementAndGet();
					throw denied;
				}
				return true;
			}
			@Override public byte[] compress(byte[] input, ArtifactLimits limits) { throw new AssertionError(); }
			@Override public byte[] decompress(byte[] input, int length, ArtifactLimits limits) { throw new AssertionError(); }
		};
		var store = new HydrologyArtifactStore(this.directory.resolve("cache/reterraforged/hydrology-preview"),
			ArtifactLimits.PREVIEW, new ArtifactCompressionRegistry(List.of(codec)), CompressionCodec.DEFLATE);
		for (int islands : new int[]{1, 2}) {
			preset.fluvialErosion().maximumComputedIslands = islands;
			var reopened = service(store);
			reopened.computeForTest((plan, ordinal) -> fail("a session refusal must not start a cold solve"));
			var failure = assertThrows(IOException.class, () -> prepare(reopened, preset));
			var refused = FluvialPreparationRefusedException.find(failure);
			assertNotNull(refused);
			assertEquals(FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY, refused.kind());
			assertEquals(FluvialPreparationRefusedException.Scope.MACHINE_OR_SESSION, refused.scope());
			assertEquals(denied, refused.getCause().getCause());
			assertEquals(islands, calls.get(), "one failed verification per request");
		}
		assertTrue(Files.isRegularFile(store.directory().resolve(initial.manifestKey().fileName())));
	}

	@Test
	void corruptFinalArtifactCannotSupplyAReadyHit() throws Exception {
		var preset = preset();
		var store = this.store();
		var cold = prepare(service(store), preset);
		Path raster = store.directory().resolve(cold.manifest().island(0).rasterKey().fileName());
		byte[] bytes = Files.readAllBytes(raster);
		bytes[bytes.length - 1] ^= 1;
		Files.write(raster, bytes);

		var attempts = new AtomicInteger();
		var reopened = service(this.store());
		reopened.computeForTest((plan, ordinal) -> {
			attempts.incrementAndGet();
			return null;
		});
		var refused = assertThrows(IOException.class, () -> prepare(reopened, preset),
			"a leased corrupt READY file must never be returned from the request index");
		assertEquals(1, attempts.get(), "a corrupt final raster must enter the normal compute path");
		assertTrue(refused.getMessage().contains("Existing artifact differs from staged content"));
		assertArrayEquals(bytes, Files.readAllBytes(raster), "publication preserves the older reader's file");

		store.setPins(Set.of());
		HydrologyPreviewCache.open(this.directory).clear();
		var recovered = prepare(reopened, preset);
		assertEquals(cold.manifest().island(0).storedFormHash(), recovered.manifest().island(0).storedFormHash());
	}

	/** All builds share the folder. An older one gives the same land the same name, but lists its nodes where this one stores runs. */
	@Test
	void landStoredByAnOlderBuildServesAStartAndStaysAsItIs() throws Exception {
		var preset = preset();
		var store = this.store();
		var cold = prepare(service(store), preset);
		var landmass = cold.canonicalLandmasses().get(cold.manifest().island(0).domainId());
		var key = landmass.geometryKeys().getFirst();
		var codec = new GeodesicOwnershipCodec(key, SEED, landmass.descriptor().presetFingerprint());
		Path land = store.directory().resolve(key.fileName());
		long runs = Files.size(land);
		store.write(key, store.readRequired(key, codec), new GeodesicNodeRows(codec), CompressionCodec.DEFLATE);
		byte[] rows = Files.readAllBytes(land);
		assertTrue(rows.length > runs, "the older form is another file");
		keepOnlyWhatNamesNoProducer(store);

		var grants = new ArrayList<Long>();
		var phases = new ArrayList<FluvialPreparationProgress>();
		var starting = service(this.store());
		starting.publicationForTest((part, bytes) -> { if (part.equals("publish")) grants.add(bytes); });
		var ready = starting.prepare(request(preset), () -> false, phases::add);
		assertEquals(cold.manifestKey(), ready.manifestKey());
		assertArrayEquals(rows, Files.readAllBytes(land));
		assertEquals(List.of(1.0), phases.stream().filter(event -> event.stage() == Stage.SAMPLING)
			.map(FluvialPreparationProgress::stageProgress).toList(), "the samples of the older build serve too");
		long publishing = ReadyLeases.publishBytes(1, landmass.geometryKeys().size());
		assertEquals(List.of(publishing, publishing + codec.requiredReadHeapBytes(store), publishing, 0L), grants);
		FluvialRepository.verify(ready.storeRoot(), ready.manifestKey(), FluvialRepository.Identity.of(preset, SEED));
		var reopened = new FluvialPreparationService(this.store(), 1, () -> HEAP,
			(settings, noises, seed) -> fail("the next Start must reuse READY beside the older file"));
		assertEquals(cold.manifestKey(), prepare(reopened, preset).manifestKey());

		rows[rows.length - 1] ^= 1;
		Files.write(land, rows);
		keepOnlyWhatNamesNoProducer(store);
		var refused = assertThrows(IOException.class, () -> prepare(service(this.store()), preset));
		assertTrue(refused.getMessage().contains("Existing artifact differs from staged content"), refused::toString);
		assertArrayEquals(rows, Files.readAllBytes(land), "a file that does not read is refused and stays");
	}

	/** What a build of another producer number finds of its own: the land and the samples. */
	private static void keepOnlyWhatNamesNoProducer(HydrologyArtifactStore store) throws IOException {
		try (var files = Files.list(store.directory())) {
			for (Path file : files.toList()) {
				String name = file.getFileName().toString();
				if (!name.endsWith(ArtifactKey.suffix(ArtifactKind.DOMAIN)) && !name.endsWith(ArtifactKey.suffix(ArtifactKind.PREPARED_INPUT))) Files.delete(file);
			}
		}
	}

	@Test
	void cancellationBeforeReadyPublishesNeitherAResultNorItsOptionalArtifacts() throws Exception {
		var store = this.store();
		var cancelled = new AtomicBoolean();
		assertThrows(CancellationException.class, () -> service(store).prepare(request(preset()), cancelled::get, event -> {
			if (event.stage() == Stage.MANIFEST && event.stageProgress() == 1.0) cancelled.set(true);
		}));
		assertEquals(0, count(store, ArtifactKind.MANIFEST), "cancellation before READY preserves an empty published set");
		assertOptionalEmpty(store);
	}

	@Test
	void clearDuringStartKeepsItsPrimaryPublicationAndDiscardsEarlierOptionalWork() throws Exception {
		var store = this.store();
		var cache = HydrologyPreviewCache.open(this.directory);
		var ready = service(store).prepare(request(preset()), () -> false, event -> {
			if (event.stage() == Stage.MANIFEST && event.stageProgress() == 1.0) cache.clear();
		});
		assertTrue(Files.isRegularFile(store.directory().resolve(ready.manifestKey().fileName())));
		assertOptionalEmpty(store);
	}

	private static void assertOptionalEmpty(HydrologyArtifactStore store) throws IOException {
		assertEquals(0, count(store, ArtifactKind.REQUEST_INDEX), "an abandoned generation must publish no request indexes");
		assertEquals(0, count(store, ArtifactKind.EVOLUTION), "an abandoned generation must publish no evolution summaries");
		assertEquals(0, count(store, ArtifactKind.PREPARED_INPUT), "an abandoned generation must publish no prepared inputs");
	}

	private static long count(HydrologyArtifactStore store, ArtifactKind kind) throws IOException {
		try (var files = Files.list(store.directory())) {
			return files.filter(file -> file.getFileName().toString().endsWith(ArtifactKey.suffix(kind))).count();
		}
	}

	private HydrologyArtifactStore store() throws IOException {
		return FluvialPreparationServiceTest.store(this.directory.resolve("cache/reterraforged/hydrology-preview"));
	}

	private static FluvialPreparationService service(HydrologyArtifactStore store) {
		return CanonicalWorldFixture.service(store, 1, () -> HEAP, LAND, new AtomicInteger());
	}

	private static Preset preset() {
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.world().continent.continentType = ContinentType.MULTI;
		return preset;
	}

	private static FluvialPreparationRequest request(Preset preset) {
		return new FluvialPreparationRequest(preset, TestContexts.noise(preset), SEED);
	}

	private static FluvialPreparationResult prepare(FluvialPreparationService service, Preset preset) throws IOException {
		return service.prepare(request(preset), () -> false, ignored -> {});
	}
}
