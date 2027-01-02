package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreparationStage;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;

class VerifiedPreviewReuseTest {
	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void timeoutAndFrameFailureKeepVerifiedReceiptsForTheNextStart(@TempDir Path directory) throws Exception {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		var draft = RealisticPreparation.draft(preset, 42L);
		var noises = TestContexts.noise(preset);
		var store = new HydrologyArtifactStore(RealisticPreparation.previewRoot(directory), ArtifactLimits.PREVIEW,
			HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		var closed = new AtomicInteger();
		var service = CanonicalWorldFixture.service(store, 1, () -> 6L << 30, (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, closed);
		var clock = new AtomicLong();
		try (var preparation = new RealisticPreparation(store, service);
			 var coordinator = new FluvialPreviewCoordinator(Runnable::run, clock::get)) {
			coordinator.updateDraft(true, draft);
			var cold = start(coordinator, preparation.computation(preset, noises));
			assertTrue(cold.contains(FluvialPreparationStage.DOMAIN));
			assertTrue(cold.contains(FluvialPreparationStage.VERIFYING));
			int coldContexts = closed.get();
			assertTrue(coldContexts > 0);
			var original = coordinator.drawnResult();
			var identity = original.identity();
			var receipts = indexes(store);
			assertReceipts(receipts);
			assertThrows(AssertionError.class, () -> assertReceipts(receipts.subList(0, 1)), "a missing index must be detected");

			coordinator.frameShown(false, identity.contentHash());
			clock.addAndGet(FluvialPreviewCoordinator.PUBLICATION_TIMEOUT_MILLIS + 1);
			coordinator.tick();
			assertEquals(FluvialPreviewState.READY, coordinator.state());
			assertTrue(coordinator.readyFor(draft));
			assertSame(original, coordinator.readyResult(draft));
			assertNotNull(coordinator.display().previewNotice());
			assertEquals(receipts, indexes(store));
			coordinator.frameShown(true, identity.contentHash());
			assertNull(coordinator.display().previewNotice());

			var hit = List.of(FluvialPreparationStage.ANCHOR, FluvialPreparationStage.READY);
			assertEquals(hit, start(coordinator, preparation.computation(preset, noises)), "timeout must not repeat discovery");
			assertEquals(identity, coordinator.drawnResult().identity());
			coordinator.frameFailed(new IOException("3D frame unavailable"));
			assertEquals(FluvialPreviewState.FAILED, coordinator.state());
			assertFalse(coordinator.readyFor(draft));
			assertTrue(coordinator.display().previewFailed());
			assertEquals(receipts, indexes(store));

			assertEquals(hit, start(coordinator, preparation.computation(preset, noises)), "frame failure must not repeat discovery");
			assertEquals(identity, coordinator.drawnResult().identity());
			coordinator.frameShown(false, identity.contentHash());
			coordinator.frameShown(true, identity.contentHash());
			assertTrue(coordinator.readyFor(draft));
			assertNull(coordinator.display().previewNotice());
			assertFalse(coordinator.display().previewFailed());
			assertEquals(coldContexts, closed.get(), "only the first Start needed terrain");

			preset.filters().smoothing.iterations++;
			var edited = RealisticPreparation.draft(preset, 42L);
			assertNotEquals(draft.inputFingerprint(), edited.inputFingerprint());
			assertEquals(draft.settingsFingerprint(), edited.settingsFingerprint());
			assertNotEquals(draft.filterFingerprint(), edited.filterFingerprint());
			coordinator.updateDraft(true, edited);
			assertEquals(FluvialPreviewState.STALE, coordinator.state());
			assertNull(coordinator.readyResult(edited));
			assertNull(coordinator.resultFor(edited));
			var recomputed = start(coordinator, preparation.computation(preset, noises));
			assertTrue(recomputed.contains(FluvialPreparationStage.DOMAIN), "a request for another filter cannot supply READY");
			assertTrue(recomputed.contains(FluvialPreparationStage.EVOLUTION), "a member for another filter cannot supply READY");
			assertEquals(4, indexes(store).size(), "each filter has its own request and member receipts");
			var updated = coordinator.drawnResult().identity();
			assertEquals(edited.filterFingerprint(), updated.filterFingerprint());
			coordinator.frameShown(false, updated.contentHash());
			coordinator.frameShown(true, updated.contentHash());
			assertTrue(coordinator.readyFor(edited));
			assertNull(coordinator.resultFor(draft));
		}
	}

	private static List<FluvialPreparationStage> start(FluvialPreviewCoordinator coordinator, FluvialComputation computation) throws Exception {
		var stages = new ConcurrentLinkedQueue<FluvialPreparationStage>();
		// The job future may wake a waiter before the coordinator receives the result. Wait for its overlay instead.
		var publishing = new CompletableFuture<Void>();
		coordinator.setDrawnChangedListener(() -> publishing.complete(null));
		assertTrue(coordinator.start((draft, progress) -> {
			var job = computation.start(draft, event -> {
				stages.add(event.stage());
				progress.accept(event);
			});
			job.completion().whenComplete((result, failure) -> {
				if (failure != null) publishing.completeExceptionally(failure);
			});
			return job;
		}));
		publishing.get(5, TimeUnit.MINUTES);
		coordinator.setDrawnChangedListener(null);
		assertEquals(FluvialPreviewState.PUBLISHING, coordinator.state());
		return List.copyOf(stages);
	}

	private static List<Path> indexes(HydrologyArtifactStore store) throws IOException {
		try (var files = Files.list(store.directory())) {
			return files.filter(Files::isRegularFile)
				.filter(file -> file.getFileName().toString().endsWith(ArtifactKey.suffix(ArtifactKind.REQUEST_INDEX)))
				.sorted().toList();
		}
	}

	private static void assertReceipts(List<Path> indexes) {
		assertEquals(2, indexes.size(), "verified request and member receipts");
	}
}
