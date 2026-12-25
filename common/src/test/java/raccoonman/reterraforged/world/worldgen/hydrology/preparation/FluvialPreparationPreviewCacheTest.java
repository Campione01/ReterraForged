package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.EvolutionSummaryArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyPreviewCache;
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
	void repeatedStartAfterReopeningUsesVerifiedReadyBeforeDiscovery() throws Exception {
		var preset = preset();
		var coldStore = this.store();
		var cold = prepare(service(coldStore), preset);
		assertEquals(2, count(coldStore, ArtifactKind.REQUEST_INDEX), "the verified batch and member indexes exist");

		var reopenedStore = this.store();
		var reopened = new FluvialPreparationService(reopenedStore, 1, () -> HEAP,
			(settings, noises, seed) -> fail("an identical Start must reuse READY before opening a terrain context"));
		var events = new ArrayList<FluvialPreparationProgress>();
		var hit = reopened.prepare(request(preset), () -> false, events::add);
		assertEquals(cold.manifestKey(), hit.manifestKey());
		assertEquals(cold.manifest().island(0), hit.manifest().island(0));
		assertEquals(cold.islands(), hit.islands(), "reports retain the verified production measurements");
		assertEquals(cold.skippedCandidates(), hit.skippedCandidates());
		assertEquals(cold.resolutionGeodesicCosts(), hit.resolutionGeodesicCosts());
		var id = hit.manifest().island(0).domainId();
		assertEquals(cold.canonicalLandmasses().get(id).geometryKeys(), hit.canonicalLandmasses().get(id).geometryKeys());
		assertEquals(List.of(Stage.ANCHOR, Stage.READY), events.stream().map(FluvialPreparationProgress::stage).toList());
		assertEquals(1, events.getLast().islandCount());

		var material = preset.copy();
		material.surface().erosion().screeValue += 0.01F;
		material.miscellaneous().erosionDecorator = !material.miscellaneous().erosionDecorator;
		assertEquals(cold.manifestKey(), prepare(reopened, material).manifestKey(),
			"material edits reuse the verified result without opening a terrain context");

		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		assertEquals(cold.manifestKey(), prepare(reopened, preset).manifestKey(),
			"the policy is bound at transport and preserves reusable preview facts");
	}

	@Test
	void erosionEditReusesSampledInputsAndMatchesAColdSolve() throws Exception {
		var preset = preset();
		var store = this.store();
		var cold = prepare(service(store), preset);
		assertEquals(1, count(store, ArtifactKind.PREPARED_INPUT), "the cold Start publishes its READY prepared inputs");
		var summary = HydrologyArtifactFingerprints.evolutionSummary(cold.manifest().island(0).rasterKey());
		assertTrue(store.read(summary, EvolutionSummaryArtifact.INSTANCE).orElseThrow().metrics().isPresent());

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
	void filterEditChangesTerrainIdentityAndForcesFreshSampling() throws Exception {
		var preset = preset();
		var store = this.store();
		var cold = prepare(service(store), preset);
		assertEquals(1, count(store, ArtifactKind.PREPARED_INPUT));

		var changed = preset.copy();
		changed.filters().erosion.scale += 0.1F;
		var phases = new ArrayList<FluvialPreparationProgress>();
		var filtered = service(this.store()).prepare(request(changed), () -> false, phases::add);
		assertNotEquals(cold.inputFingerprint(), filtered.inputFingerprint());
		assertNotEquals(cold.manifestKey(), filtered.manifestKey());
		assertTrue(phases.stream().anyMatch(event -> event.stage() == Stage.SAMPLING),
			"changed terrain filters cannot restore prepared inputs from the old identity");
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
		assertFalse(changed.skippedCandidates().isEmpty(), "the new request preserves its neighbor discovery evidence");
		assertEquals(3, count(this.store(), ArtifactKind.REQUEST_INDEX),
			"the two coverage requests retain separate receipts and share one member receipt");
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
