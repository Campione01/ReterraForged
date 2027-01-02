package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

class EditorSpawnSelectionTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void spawnLandUsesBothStrictTerrainThresholdsAtTheExactBlock() {
		int x = 24668, z = 18354;
		var height = new AtomicInteger(6);
		var edge = new AtomicInteger(3);
		TerrainSurfaceSampler sampler = (sx, sz, sample) -> {
			assertEquals(x, sx);
			assertEquals(z, sz);
			sample.set(edge.get(), height.get(), 2, 5, 0, 0);
		};
		assertTrue(RealisticPreparation.selectedSpawnLand(sampler, x, z));
		height.set(5);
		assertFalse(RealisticPreparation.selectedSpawnLand(sampler, x, z));
		height.set(6);
		edge.set(2);
		assertFalse(RealisticPreparation.selectedSpawnLand(sampler, x, z));
	}

	@Test
	void movingSpawnFromRefusedWaterToLandImmediatelyRestoresHeldResultAndDone() {
		var preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var initial = RealisticPreparation.draft(preset, 42);
		var held = new HeldResult(new FluvialResultIdentity("manifest", "content", initial.seed(), initial.inputFingerprint(), initial.settingsFingerprint(),
			initial.islands(), initial.policy(), initial.fastMode(), initial.rillsEnabled(), initial.timeBudgetSeconds(), initial.filterFingerprint()));
		var redraws = new AtomicInteger();
		var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
		try {
			coordinator.updateDraft(true, initial);
			assertTrue(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
				@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.completedFuture(held); }
				@Override public void cancel() { }
			}));
			coordinator.frameShown(false, "content");
			coordinator.frameShown(true, "content");
			assertEquals(FluvialPreviewState.READY, coordinator.state());
			Runnable update = () -> coordinator.updateDraft(true, RealisticPreparation.draft(preset, 42));
			EditorHydrology.selectSpawn(preset, 24668, 18354, update, coordinator::drawnIdentity, redraws::incrementAndGet);
			assertEquals(FluvialPreviewState.STALE, coordinator.state());
			assertNull(coordinator.readyResult(RealisticPreparation.draft(preset, 42)));
			EditorHydrology.selectSpawn(preset, 24668, 18355, update, coordinator::drawnIdentity, redraws::incrementAndGet);
			assertEquals(FluvialPreviewState.READY, coordinator.state());
			assertSame(held, coordinator.readyResult(RealisticPreparation.draft(preset, 42)));
			assertEquals(2, redraws.get());
			EditorHydrology.selectSpawn(preset, 24668, 18356, update, coordinator::drawnIdentity, redraws::incrementAndGet);
			assertEquals(2, redraws.get(), "moving to more land does not regenerate an unchanged overlay");
		} finally {
			coordinator.close();
		}
	}

	@Test
	void fallsSwitchedOffAndOnAgainAskForAPictureEachTime() {
		var preset = Presets.makeRTFDefault().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.rivers().waterfalls.enabled = true;
		var initial = RealisticPreparation.draft(preset, 42);
		var held = new HeldResult(new FluvialResultIdentity("manifest", "content", initial.seed(), initial.inputFingerprint(), initial.settingsFingerprint(),
			initial.islands(), initial.policy(), initial.fastMode(), initial.rillsEnabled(), initial.timeBudgetSeconds(), initial.filterFingerprint()));
		var requests = new ViewportRequests();
		var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
		try {
			coordinator.setPreviewsOnDisplay(true, false);
			coordinator.updateDraft(true, initial);
			assertTrue(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
				@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.completedFuture(held); }
				@Override public void cancel() { }
			}));
			coordinator.frameShown(false, "content");
			assertEquals(FluvialPreviewState.READY, coordinator.state());
			Runnable edited = () -> EditorHydrology.updateDraft(() -> coordinator.updateDraft(true, RealisticPreparation.draft(preset, 42)),
				coordinator::drawnIdentity, () -> requests.changed(0L));

			preset.rivers().waterfalls.enabled = false;
			edited.run();
			assertEquals(FluvialPreviewState.STALE, coordinator.state());
			assertTrue(requests.poll(ViewportRequests.DEBOUNCE_MILLIS));
			assertEquals(FluvialPreviewCoordinator.NO_OVERLAY, coordinator.drawnIdentity(), "the picture that is made now has no computed water");
			requests.finished();

			preset.rivers().waterfalls.tallFalls = !preset.rivers().waterfalls.tallFalls;
			edited.run();
			assertFalse(requests.waiting(), "still outdated, so the picture stays");
			preset.rivers().waterfalls.tallFalls = !preset.rivers().waterfalls.tallFalls;

			preset.rivers().waterfalls.enabled = true;
			edited.run();
			assertEquals(FluvialPreviewState.READY, coordinator.state());
			assertTrue(requests.poll(ViewportRequests.DEBOUNCE_MILLIS));
			assertEquals("content", coordinator.drawnIdentity(), "and this one has it again");
		} finally {
			coordinator.close();
		}
	}

	@Test
	void flatSelectionLeavesTheRealisticCoordinatorUntouched() {
		var preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		assertFalse(EditorHydrology.selectSpawn(preset, -2, 4,
			() -> { throw new AssertionError("updated REALISTIC draft"); },
			() -> { throw new AssertionError("queried REALISTIC overlay"); },
			() -> { throw new AssertionError("redrew REALISTIC preview"); }));
		assertEquals(SpawnType.USER_SELECTED, preset.world().properties.spawnType);
		assertEquals(-2, preset.world().properties.spawnX);
		assertEquals(4, preset.world().properties.spawnZ);
	}

	private record HeldResult(FluvialResultIdentity identity) implements FluvialResult {
		@Override public boolean ownsAnchor(int x, int z) { return z != 18354; }
		@Override public boolean acceptsSpawn(FluvialDraft draft) { return !draft.selectedSpawn() || this.ownsAnchor(draft.anchorX(), draft.anchorZ()); }
		@Override public FluvialOverlay overlay() {
			return new FluvialOverlay() {
				@Override public boolean owns(float x, float z) { return true; }
				@Override public void mark(Cell cell, float x, float z) { }
				@Override public boolean compose(Cell cell, float x, float z) { return false; }
			};
		}
		@Override public FluvialBundle bundle() { throw new UnsupportedOperationException(); }
		@Override public void release() { }
	}
}
