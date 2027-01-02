package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;

/**
 * The WORLD_POLICY audit's "Edit policy after READY": Start prepares by the world policy (an exploration world computes the spawn
 * island and defers its neighbours, a sealed world computes them all), but the policy is in neither fingerprint. A READY result of
 * one policy was still READY after switching to the other, so Done exported the old coverage: Follow to Sealed failed only at export
 * validation, Sealed to Follow exported eager coverage without the deferred handoff. The policy is now part of what a result is for.
 */
class RealisticDraftPolicyTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void followToSealedMakesTheResultStaleAndBackMakesItCurrent() {
		assertPolicySwitch(FluvialWorldPolicy.FOLLOWS_EXPLORATION, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY);
	}

	@Test
	void sealedToFollowMakesTheResultStaleAndBackMakesItCurrent() {
		assertPolicySwitch(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, FluvialWorldPolicy.FOLLOWS_EXPLORATION);
	}

	private static void assertPolicySwitch(FluvialWorldPolicy from, FluvialWorldPolicy to) {
		Preset preset = realistic(from);
		FluvialDraft before = RealisticPreparation.draft(preset, 42);
		assertEquals(from, before.policy());
		var held = new HeldResult(new FluvialResultIdentity("manifest", "content", before.seed(), before.inputFingerprint(), before.settingsFingerprint(),
			before.islands(), before.policy(), before.fastMode(), before.rillsEnabled(), before.timeBudgetSeconds(), before.filterFingerprint()));
		var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
		try {
			coordinator.updateDraft(true, before);
			coordinator.start((draft, progress) -> new FluvialComputation.Job() {
				@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.completedFuture(held); }
				@Override public void cancel() { }
			});
			coordinator.frameShown(false, "content");
			coordinator.frameShown(true, "content");
			assertEquals(FluvialPreviewState.READY, coordinator.state());

			preset.fluvialErosion().worldPolicy = to;
			FluvialDraft after = RealisticPreparation.draft(preset, 42);
			assertEquals(before.settingsFingerprint(), after.settingsFingerprint(), "the policy is not in the settings fingerprint");
			coordinator.updateDraft(true, after);
			assertEquals(FluvialPreviewState.STALE, coordinator.state(), from + " to " + to + " makes the result stale, so Start computes again");
			assertNull(coordinator.readyResult(after), "Done does not export the other policy's coverage");
			assertFalse(coordinator.readyFor(after));

			preset.fluvialErosion().worldPolicy = from;
			coordinator.updateDraft(true, RealisticPreparation.draft(preset, 42));
			assertEquals(FluvialPreviewState.READY, coordinator.state(), "switching back makes it current without a new run");
			assertSame(held, coordinator.readyResult(RealisticPreparation.draft(preset, 42)));
		} finally {
			coordinator.close();
		}
	}

	// A run's result is for the policy its frozen preset was prepared by, and a run refuses a draft of another policy.
	@Test
	void aComputedResultIsForThePolicyItsFrozenPresetWasPreparedBy(@TempDir Path scratch) {
		Preset preset = realistic(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY);
		var entry = new WorldFluvialManifest.IslandEntryV3(0, "0".repeat(32), ArtifactFingerprint.hashUtf8("policy-raster"),
			ArtifactFingerprint.hashUtf8("policy-vectors"), ArtifactFingerprint.hashUtf8("policy-stored"), 0, 0, 4, 4, 16, 0, 0, 48, 48, true, new long[0]);
		var manifest = WorldFluvialManifest.V3.create(42L, FluvialInputFingerprint.from(preset), FluvialInputFingerprint.settings(preset.fluvialErosion()),
			new WorldFluvialManifest.IslandEntryV3[] { entry });
		var prepared = new FluvialPreparationResult(scratch, manifest, List.of(), 0L);
		RealisticPreparation preparation = new RealisticPreparation(scratch);
		try {
			var result = preparation.new ServiceResult(null, prepared, new FluvialRepository.Opened(null, null, manifest), preset.copy(), null);
			assertEquals(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, result.identity().policy());
			assertTrue(RealisticPreparation.draft(preset, 42).sameIdentity(result.identity()));
			preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
			assertFalse(RealisticPreparation.draft(preset, 42).sameIdentity(result.identity()));
		} finally {
			preparation.close();
		}
	}

	@Test
	void fastRillsAndRequestBudgetEachMakeAReadyResultStale() {
		var preset = realistic(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY);
		var before = RealisticPreparation.draft(preset, 42);
		var held = new HeldResult(new FluvialResultIdentity("manifest", "content", before.seed(), before.inputFingerprint(), before.settingsFingerprint(),
			before.islands(), before.policy(), before.fastMode(), before.rillsEnabled(), before.timeBudgetSeconds(), before.filterFingerprint()));
		var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
		try {
			coordinator.updateDraft(true, before);
			coordinator.start((draft, progress) -> new FluvialComputation.Job() {
				@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.completedFuture(held); }
				@Override public void cancel() { }
			});
			coordinator.frameShown(false, "content");
			coordinator.frameShown(true, "content");
			assertEquals(FluvialPreviewState.READY, coordinator.state());

			var fast = preset.copy();
			fast.fluvialErosion().fastMode = !before.fastMode();
			var rills = preset.copy();
			rills.rivers().rillsEnabled = !before.rillsEnabled();
			for (var after : List.of(RealisticPreparation.draft(fast, 42), RealisticPreparation.draft(rills, 42),
				RealisticPreparation.draft(preset, 42, new raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions(10)))) {
				coordinator.updateDraft(true, after);
				assertEquals(FluvialPreviewState.STALE, coordinator.state());
				assertNull(coordinator.readyResult(after));
				coordinator.updateDraft(true, before);
				assertSame(held, coordinator.readyResult(before));
			}
		} finally {
			coordinator.close();
		}
	}

	@Test
	void aDraftAlwaysNamesAPolicy() {
		assertEquals(FluvialWorldPolicy.FOLLOWS_EXPLORATION, new FluvialDraft(1L, "input", "settings", 0, 0).policy(), "the codec's default");
		assertThrows(NullPointerException.class, () -> new FluvialDraft(1L, "input", "settings", 0, 0, false, 1, null));
		assertEquals(FluvialWorldPolicy.FOLLOWS_EXPLORATION, new FluvialResultIdentity("m", "c", 1L, "input", "settings").policy());
	}

	private static Preset realistic(FluvialWorldPolicy policy) {
		Preset preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().worldPolicy = policy;
		return preset;
	}

	private static final class HeldResult implements FluvialResult {
		private final FluvialResultIdentity identity;

		HeldResult(FluvialResultIdentity identity) {
			this.identity = identity;
		}

		@Override public FluvialResultIdentity identity() { return this.identity; }
		@Override public boolean ownsAnchor(int x, int z) { return true; }
		@Override public FluvialOverlay overlay() { return null; }
		@Override public boolean waterInFootprint(int minX, int minZ, int maxX, int maxZ) { return false; }
		@Override public int[] primaryIslandBox() { return new int[] { 0, 0, 0, 0 }; }
		@Override public FluvialBundle bundle() { return null; }
		@Override public void release() { }
	}
}
