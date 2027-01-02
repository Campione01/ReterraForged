package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;

/**
 * The Islands slider left the settings fingerprint (a world's landmasses do not depend on it), but a result computed for another
 * number of islands holds other islands: moving the slider makes a computed result stale, moving it back makes it current again,
 * and the fingerprint stays the same throughout. A single continent always computes one island, whatever the slider says.
 */
class RealisticDraftIslandsTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theIslandsSliderMakesAComputedResultStaleWithoutChangingTheFingerprint() {
		Preset preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.fluvialErosion().maximumComputedIslands = 1;
		FluvialDraft one = RealisticPreparation.draft(preset, 42);
		assertEquals(1, one.islands());
		var held = new HeldResult(new FluvialResultIdentity("manifest", "content", one.seed(), one.inputFingerprint(), one.settingsFingerprint(),
			one.islands(), one.policy(), one.fastMode(), one.rillsEnabled(), one.timeBudgetSeconds(), one.filterFingerprint()));
		var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
		try {
			coordinator.updateDraft(true, one);
			coordinator.start((draft, progress) -> new FluvialComputation.Job() {
				@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.completedFuture(held); }
				@Override public void cancel() { }
			});
			coordinator.frameShown(false, "content");
			coordinator.frameShown(true, "content");
			assertEquals(FluvialPreviewState.READY, coordinator.state());

			preset.fluvialErosion().maximumComputedIslands = 3;
			FluvialDraft three = RealisticPreparation.draft(preset, 42);
			assertEquals(3, three.islands());
			assertEquals(one.settingsFingerprint(), three.settingsFingerprint(), "the slider is not in the settings fingerprint");
			assertNotEquals(one, three);
			coordinator.updateDraft(true, three);
			assertEquals(FluvialPreviewState.STALE, coordinator.state(), "a result computed for one island is stale for three");
			assertNull(coordinator.readyResult(three), "Done does not publish it");

			preset.fluvialErosion().maximumComputedIslands = 1;
			coordinator.updateDraft(true, RealisticPreparation.draft(preset, 42));
			assertEquals(FluvialPreviewState.READY, coordinator.state(), "moving the slider back makes it current without a new run");
			assertSame(held, coordinator.readyResult(RealisticPreparation.draft(preset, 42)));

			preset.world().continent.continentType = ContinentType.SINGLE;
			FluvialDraft single = RealisticPreparation.draft(preset, 42);
			preset.fluvialErosion().maximumComputedIslands = 5;
			assertEquals(1, RealisticPreparation.draft(preset, 42).islands(), "a single continent computes one island");
			assertEquals(single, RealisticPreparation.draft(preset, 42), "the slider of a single continent changes nothing");
		} finally {
			coordinator.close();
		}
	}

	// The result of a run is for the islands its frozen preset asked the service for, not for how many it found.
	@Test
	void aComputedResultIsForTheIslandsItsFrozenPresetAskedFor(@TempDir Path scratch) {
		Preset preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.fluvialErosion().maximumComputedIslands = 3;
		var entry = new WorldFluvialManifest.IslandEntryV3(0, "0".repeat(32), ArtifactFingerprint.hashUtf8("islands-raster"),
			ArtifactFingerprint.hashUtf8("islands-vectors"), ArtifactFingerprint.hashUtf8("islands-stored"), 0, 0, 4, 4, 16, 0, 0, 48, 48, true, new long[0]);
		var manifest = WorldFluvialManifest.V3.create(42L, FluvialInputFingerprint.from(preset), FluvialInputFingerprint.settings(preset.fluvialErosion()),
			new WorldFluvialManifest.IslandEntryV3[] { entry });
		var prepared = new FluvialPreparationResult(scratch, manifest, List.of(), 0L);
		RealisticPreparation preparation = new RealisticPreparation(scratch);
		try {
			var result = preparation.new ServiceResult(null, prepared, new FluvialRepository.Opened(null, null, manifest), preset.copy(), null);
			assertEquals(3, result.identity().islands(), "one island found, three asked for");
			assertTrue(RealisticPreparation.draft(preset, 42).sameIdentity(result.identity()));
			preset.fluvialErosion().maximumComputedIslands = 2;
			assertFalse(RealisticPreparation.draft(preset, 42).sameIdentity(result.identity()));
		} finally {
			preparation.close();
		}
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
