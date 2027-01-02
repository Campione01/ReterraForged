package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateTracking;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.PresetFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialEstimateMemoryTest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;

class RealisticSpawnPolicyTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void selectedIslandCannotAuthorizeAnAutomaticSpawnWithoutItsCanonicalId(@TempDir Path directory) throws Exception {
		var preset = preset(SpawnType.USER_SELECTED);
		var selected = RealisticPreparation.draft(preset, 42L);
		var automatic = preset.copy();
		automatic.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		var next = RealisticPreparation.draft(automatic, 42L);
		assertEquals(selected.inputFingerprint(), next.inputFingerprint());
		assertNotEquals(selected, next);
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		var service = CanonicalWorldFixture.service(store, 1, () -> 2L << 30,
			(x, z) -> Math.abs(x) <= 768 && Math.abs(z) <= 768, new AtomicInteger());
		var primary = new AtomicReference<String>();
		var request = FluvialPreparationRequest.forEditor(automatic, TestContexts.noise(automatic), 42L);
		assertTrue(service.estimateFullMode(request, () -> false, primary::set).isPresent());
		assertNotNull(primary.get());
		try (var editor = new RealisticPreparation(directory)) {
			var different = held(editor, directory, preset, "0".repeat(32));
			assertFalse(different.acceptsSpawn(next), "a pending or refused preflight cannot validate the old island");
			different.confirmAutomaticSpawn(next, primary.get());
			assertFalse(different.acceptsSpawn(next));
			var same = held(editor, directory, preset, primary.get());
			assertFalse(same.acceptsSpawn(next));
			same.confirmAutomaticSpawn(next, primary.get());
			assertTrue(same.acceptsSpawn(next));
		}
	}

	@Test
	void automaticPoliciesAreDistinctForDoneExportAndDelayedConfirmations(@TempDir Path directory) {
		var preset = preset(SpawnType.CONTINENT_CENTER);
		var original = RealisticPreparation.draft(preset, 42L);
		assertEquals(SpawnType.CONTINENT_CENTER, original.withTimeBudgetSeconds(11).spawnType());
		try (var editor = new RealisticPreparation(directory);
			 var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			String id = "a".repeat(32);
			var result = held(editor, directory, preset, id);
			coordinator.updateDraft(true, original);
			assertTrue(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
				@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.completedFuture(result); }
				@Override public void cancel() {}
			}));
			coordinator.frameShown(false, result.identity().contentHash());
			coordinator.frameShown(true, result.identity().contentHash());
			assertSame(result, coordinator.readyResult(original));

			preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
			var changed = RealisticPreparation.draft(preset, 42L);
			assertNotEquals(original, changed, "both automatic modes have zero draft coordinates");
			coordinator.updateDraft(true, changed);
			assertEquals(FluvialPreviewState.STALE, coordinator.state());
			assertNull(coordinator.readyResult(changed));
			assertNull(coordinator.resultFor(changed));
			assertSame(result, coordinator.resultFor(original));
			var oldConfirmation = coordinator.spawnConfirmation(changed);
			assertNotNull(oldConfirmation);
			coordinator.updateDraft(true, original);
			oldConfirmation.accept(id);
			assertNull(coordinator.resultFor(changed));
			coordinator.updateDraft(true, changed);
			coordinator.spawnConfirmation(changed).accept("b".repeat(32));
			assertEquals(FluvialPreviewState.STALE, coordinator.state());
			assertNull(coordinator.resultFor(changed));
			coordinator.spawnConfirmation(changed).accept(id);
			assertSame(result, coordinator.readyResult(changed));
			assertSame(result, coordinator.resultFor(changed));
		}
	}

	@Test
	void automaticSpawnCannotConfirmAResultForAnotherFilterEvenWhenTheBorderMatches(@TempDir Path directory) {
		for (boolean phacelle : List.of(false, true)) {
			var preset = preset(SpawnType.WORLD_ORIGIN);
			var filters = preset.filters();
			if (phacelle) filters.erosion.phacelle = new FilterSettings.Phacelle();
			filters.smoothing = new FilterSettings.Smoothing(0, 1.5F, 1.0F);
			var original = RealisticPreparation.draft(preset, 42L);
			var placement = FluvialEstimateSession.Placement.of(filters);
			String id = "a".repeat(32);
			try (var editor = new RealisticPreparation(directory);
				 var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
				var result = held(editor, directory, preset, id);
				assertEquals(PresetFingerprints.filters(filters), result.identity().filterFingerprint());
				assertEquals(result.identity().filterFingerprint(), original.withTimeBudgetSeconds(11).filterFingerprint());
				var pending = new CompletableFuture<FluvialResult>();
				coordinator.updateDraft(true, original, placement);
				assertTrue(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
					@Override public CompletableFuture<FluvialResult> completion() { return pending; }
					@Override public void cancel() {}
				}));

				filters.smoothing.iterations = 1;
				var smoothed = RealisticPreparation.draft(preset, 42L);
				assertEquals(placement, FluvialEstimateSession.Placement.of(filters));
				assertNotEquals(original.filterFingerprint(), smoothed.filterFingerprint());
				assertNotEquals(original.inputFingerprint(), smoothed.inputFingerprint());
				coordinator.updateDraft(true, smoothed, placement);
				pending.complete(result);
				coordinator.frameShown(false, result.identity().contentHash());
				coordinator.frameShown(true, result.identity().contentHash());
				assertEquals(FluvialPreviewState.STALE, coordinator.state());
				assertNull(coordinator.drawnResult());
				assertFalse(coordinator.needsSpawnConfirmation());
				coordinator.confirmCurrentSpawn(id);
				assertNull(coordinator.readyResult(smoothed));
				assertNull(coordinator.resultFor(smoothed));
				assertSame(result, coordinator.resultFor(original));

				filters.smoothing.iterations = 0;
				if (phacelle) filters.erosion.dropletVolume = 0.31F;
				coordinator.updateDraft(true, RealisticPreparation.draft(preset, 42L), placement);
				assertSame(result, coordinator.readyResult(original), "inactive values do not change the result");
				if (phacelle) filters.erosion.phacelle.gain = 0.73F;
				else filters.erosion.dropletVolume = 0.31F;
				var edited = RealisticPreparation.draft(preset, 42L);
				assertNotEquals(original.filterFingerprint(), edited.filterFingerprint());
				assertNull(coordinator.readyResult(edited), "Done checks the frozen preset even before a redraw");
				assertNull(coordinator.resultFor(edited), "Export checks the saved preset");
				coordinator.updateDraft(true, edited, placement);
				assertEquals(FluvialPreviewState.STALE, coordinator.state());
				assertNull(coordinator.spawnConfirmation(edited));
			}
		}
	}

	// Restoring the rill setting needs a new memory estimate, but the primary island can confirm the held result at once.
	@Test
	void aConfirmationForAnAlreadyEstimatedKeyUsesTheKeptPrimaryIsland(@TempDir Path directory) {
		String id = "a".repeat(32);
		assertEquals(FluvialPreviewState.READY, this.replay(directory, id, id, false).state(), "the same island is usable again");
		assertEquals(FluvialPreviewState.STALE, this.replay(directory, id, "b".repeat(32), false).state(), "another island stays stale");
	}

	@Test
	void aPrimaryIslandFoundAfterTheDraftChangedBackStillConfirms(@TempDir Path directory) {
		String id = "a".repeat(32);
		var late = this.replay(directory, id, id, true);
		assertEquals(FluvialPreviewState.STALE, late.state(), "nothing proves the island before the run reports it");
		assertEquals(FluvialPreviewState.READY, late.afterReport(), "the report confirms the draft now shown");
		assertEquals(FluvialPreviewState.STALE, this.replay(directory, id, "b".repeat(32), true).afterReport());
	}

	private record Replay(FluvialPreviewState state, FluvialPreviewState afterReport) {
	}

	private Replay replay(Path directory, String heldId, String foundId, boolean reportLate) {
		var preset = preset(SpawnType.ISLANDS);
		preset.rivers().rillsEnabled = false;
		var original = RealisticPreparation.draft(preset, 42L);
		java.util.List<Consumer<String>> reporters = new java.util.ArrayList<>();
		var runs = new AtomicInteger();
		FluvialEstimateTracking.Run run = (cancelled, primary) -> {
			runs.incrementAndGet();
			if (primary != null) {
				if (reportLate) reporters.add(primary);
				else primary.accept(foundId);
			}
			return CompletableFuture.completedFuture(Optional.empty());
		};
		try (var editor = new RealisticPreparation(directory);
			 var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
			 var session = new FluvialEstimateSession(() -> 0L, 0L, failure -> fail(failure))) {
			var result = held(editor, directory, preset, heldId);
			coordinator.updateDraft(true, original);
			assertTrue(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
				@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.completedFuture(result); }
				@Override public void cancel() {}
			}));
			coordinator.frameShown(false, result.identity().contentHash());
			coordinator.frameShown(true, result.identity().contentHash());
			assertSame(result, coordinator.readyResult(original));

			preset.rivers().rillsEnabled = true;
			this.edit(preset, coordinator, session, run);
			assertEquals(FluvialPreviewState.STALE, coordinator.state(), "rills changed the identity: a new computation is needed");
			preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
			this.edit(preset, coordinator, session, run);
			assertEquals(2, runs.get(), "each key estimated once");
			var earlierReport = reporters.isEmpty() ? null : reporters.getLast();
			preset.rivers().rillsEnabled = false;
			this.edit(preset, coordinator, session, run);
			assertEquals(3, runs.get(), "changing rills refreshes memory even with a known primary");
			var before = coordinator.state();
			if (earlierReport != null) earlierReport.accept(foundId);
			return new Replay(before, coordinator.state());
		}
	}

	private void edit(Preset preset, FluvialPreviewCoordinator coordinator, FluvialEstimateSession session, FluvialEstimateTracking.Run run) {
		FluvialDraft draft = RealisticPreparation.draft(preset, 42L);
		var placement = FluvialEstimateSession.Placement.of(preset.filters().erosion);
		coordinator.updateDraft(true, draft, placement);
		var confirm = coordinator.spawnConfirmation(draft);
		var key = FluvialEstimateSession.Inputs.of(draft, preset.fluvialErosion(), preset.world().properties.spawnType, placement, session.key(),
			(seed, input, fromX, fromZ, toX, toZ) -> false);
		FluvialEstimateTracking.update(session, coordinator, key, confirm, run);
		session.tick(false);
	}

	@Test
	void placementChangesRefreshMemoryWithoutChangingTheTerrainOrPrimary() {
		var preset = preset(SpawnType.WORLD_ORIGIN);
		var erosion = preset.filters().erosion;
		erosion.dropletLifetime = 31;
		erosion.dropletsPerChunk = 10;
		var draft = RealisticPreparation.draft(preset, 42L);
		var refusal = FluvialEstimateMemoryTest.forecastRefusal();
		try (var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
			 var session = new FluvialEstimateSession(() -> 0L, 0L, failure -> fail(failure))) {
			this.edit(preset, coordinator, session, (cancelled, primary) -> {
				primary.accept("known island");
				return CompletableFuture.failedFuture(refusal);
			});
			assertSame(refusal, session.memoryAdvice());
			var first = (FluvialEstimateSession.Inputs) session.key();
			assertEquals(new FluvialEstimateSession.Placement(1, true), first.placement());

			erosion.dropletLifetime = 32;
			this.edit(preset, coordinator, session, (cancelled, primary) -> CompletableFuture.completedFuture(Optional.empty()));
			assertNull(session.memoryAdvice(), "The 31 to 32 transition changes the placement border");
			var wider = (FluvialEstimateSession.Inputs) session.key();
			assertEquals(new FluvialEstimateSession.Placement(2, true), wider.placement());
			assertEquals(first.timing(), wider.timing());
			assertNotEquals(draft.inputFingerprint(), coordinator.draft().inputFingerprint());
			assertEquals(FluvialInputFingerprint.from(preset).value(), coordinator.draft().inputFingerprint());
			assertEquals("known island", session.primary());
			assertEquals(draft.forEstimate(), RealisticPreparation.draft(preset, 42L).forEstimate());
			assertNotEquals(draft.filterFingerprint(), coordinator.draft().filterFingerprint());
			var widerFilter = coordinator.draft().filterFingerprint();

			erosion.dropletsPerChunk = 0;
			this.edit(preset, coordinator, session, (cancelled, primary) -> CompletableFuture.failedFuture(refusal));
			assertSame(refusal, session.memoryAdvice(), "Disabling the brush requires another estimate");
			assertEquals(new FluvialEstimateSession.Placement(2, false), ((FluvialEstimateSession.Inputs) session.key()).placement());
			assertEquals("known island", session.primary());
			assertEquals(draft.forEstimate(), RealisticPreparation.draft(preset, 42L).forEstimate());
			assertNotEquals(widerFilter, coordinator.draft().filterFingerprint());

			erosion.dropletsPerChunk = 1;
			this.edit(preset, coordinator, session, (cancelled, primary) -> CompletableFuture.completedFuture(Optional.empty()));
			assertNull(session.memoryAdvice());
			erosion.dropletsPerChunk = 200;
			this.edit(preset, coordinator, session, (cancelled, primary) -> fail("A positive count keeps the brush enabled"));
			assertEquals(4, session.starts());
			assertEquals("known island", session.primary());
		}
	}

	// A report is made on the run's own thread. If the player switches to another automatic policy before the report is handled on
	// the client thread, the island found for the old policy must not authorise the new one.
	@Test
	void aReportFromAnOldKeyCannotConfirmAnotherAutomaticPolicy(@TempDir Path directory) {
		String held = "a".repeat(32);
		var preset = preset(SpawnType.ISLANDS);
		var original = RealisticPreparation.draft(preset, 42L);
		java.util.ArrayDeque<Runnable> client = new java.util.ArrayDeque<>();
		java.util.List<Consumer<String>> reporters = new java.util.ArrayList<>();
		FluvialEstimateTracking.Run run = (cancelled, primary) -> {
			reporters.add(primary);
			return CompletableFuture.completedFuture(Optional.empty());
		};
		try (var editor = new RealisticPreparation(directory);
			 var coordinator = new FluvialPreviewCoordinator(client::add, () -> 0L);
			 var session = new FluvialEstimateSession(() -> 0L, 0L, failure -> fail(failure))) {
			var result = held(editor, directory, preset, held);
			coordinator.updateDraft(true, original);
			assertTrue(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
				@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.completedFuture(result); }
				@Override public void cancel() {}
			}));
			drain(client);
			coordinator.frameShown(false, result.identity().contentHash());
			coordinator.frameShown(true, result.identity().contentHash());
			drain(client);
			assertSame(result, coordinator.readyResult(original));

			preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
			this.edit(preset, coordinator, session, run);
			assertEquals(1, reporters.size());
			assertEquals(FluvialPreviewState.STALE, coordinator.state());

			// The player switches policy: the draft changes first, and the old run's thread reports its island before the estimate
			// of the new key has been named to the session.
			preset.world().properties.spawnType = SpawnType.CONTINENT_CENTER;
			coordinator.updateDraft(true, RealisticPreparation.draft(preset, 42L));
			reporters.get(0).accept(held);
			this.edit(preset, coordinator, session, run);
			drain(client);
			assertEquals(2, reporters.size());
			assertEquals(FluvialPreviewState.STALE, coordinator.state(), "the old policy's island does not authorise the new policy");
			assertNull(coordinator.resultFor(RealisticPreparation.draft(preset, 42L)));
			assertNull(session.primary());

			reporters.get(1).accept("b".repeat(32));
			drain(client);
			assertEquals(FluvialPreviewState.STALE, coordinator.state(), "the new policy picks another island");
			reporters.get(1).accept(held);
			drain(client);
			assertEquals(FluvialPreviewState.READY, coordinator.state(), "its own report of the same island confirms it");
		}
	}

	private static void drain(java.util.ArrayDeque<Runnable> client) {
		while (!client.isEmpty()) client.poll().run();
	}

	private static Preset preset(SpawnType type) {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.world().properties.spawnType = type;
		return preset;
	}

	private static RealisticPreparation.ServiceResult held(RealisticPreparation editor, Path directory, Preset preset, String domain) {
		var entry = new WorldFluvialManifest.IslandEntryV3(0, domain, ArtifactFingerprint.hashUtf8("raster"),
			ArtifactFingerprint.hashUtf8("vectors"), ArtifactFingerprint.hashUtf8("stored"), 0, 0, 4, 4, 16, 0, 0, 48, 48, true, new long[0]);
		var manifest = WorldFluvialManifest.V3.create(42L, FluvialInputFingerprint.from(preset), FluvialInputFingerprint.settings(preset.fluvialErosion()),
			new WorldFluvialManifest.IslandEntryV3[] {entry});
		var prepared = new FluvialPreparationResult(directory, manifest, List.of(), 0L);
		var opened = new FluvialRepository.Opened(new RealisticFluvialOverlay(List.of(), 256), null, manifest);
		return editor.new ServiceResult(null, prepared, opened, preset.copy(), null);
	}
}
