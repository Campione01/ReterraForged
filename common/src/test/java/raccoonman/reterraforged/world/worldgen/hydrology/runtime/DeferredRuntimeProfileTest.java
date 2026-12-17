package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;

class DeferredRuntimeProfileTest {
	@Test
	void deferredFirstTouchKeepsTheEagerStoredFormAndOriginalQuality(@TempDir Path directory) throws Exception {
		FluvialTransportTestBootstrap.bootstrap();
		long seed = 42L;
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.rivers().rillsEnabled = false;
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.world().properties.spawnType = SpawnType.USER_SELECTED;
		preset.world().properties.spawnX = 0;
		preset.world().properties.spawnZ = 0;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		preset.fluvialErosion().maximumComputedIslands = 2;
		var noises = TestContexts.noise(preset);
		// Independent coastal islands inside the bounded neighbor search, as in M2PreparationFixtureTest.
		CanonicalWorldFixture.Land terrain = (x, z) -> Math.abs(z) <= 96
			&& (Math.abs(x) <= 128 || Math.abs(x - 512) <= 96);
		var artifacts = new HydrologyArtifactStore(directory.resolve("preview"), ArtifactLimits.PREVIEW,
			HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		var editor = CanonicalWorldFixture.service(artifacts, 1, () -> 2L << 30, terrain, new AtomicInteger());
		var eager = editor.prepare(new FluvialPreparationRequest(preset, noises, seed, null), () -> false, ignored -> {});
		assertEquals(2, eager.manifest().islandCount());
		var prepared = editor.prepare(new FluvialPreparationRequest(preset, noises, seed), () -> false, ignored -> {});
		assertEquals(StopReason.DEFERRED_TO_EXPLORATION, prepared.dispatch().stopReason());
		var delayed = prepared.dispatch().deferredIslands().getFirst();
		assertEquals(eager.manifest().island(1).domainId(), delayed.domainId());

		var identity = FluvialRepository.Identity.of(preset, seed);
		Path save = directory.resolve("test-landscape");
		LandmassStore.create(save, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
		var store = LandmassStore.open(save, identity, ignored -> {});
		var probe = CanonicalWorldFixture.context(preset, seed, terrain, new AtomicInteger());
		var source = new CanonicalLandmassSource(preset, seed, probe, CanonicalWorldFixture.preparation(
			preset, seed, () -> 2L << 30, terrain, new AtomicInteger()), () -> 2L << 30);
		try (var live = new ExploredLandscape(store, source, source.bitmap(), identity.unitsPerNormalized(),
			FluvialQuality.DRAFT, 4, ignored -> {}, ignored -> {})) {
			live.overlay().installPreparationDispatch(prepared.dispatch());
			live.saveSettings(store.settings().withQuality(FluvialQuality.BALANCED));
			assertTrue(live.overlay().owns(delayed.anchorX(), delayed.anchorZ()));
			var entry = store.lookup(delayed.domainId()).entry();
			assertTrue(entry.ready());
			assertEquals(FluvialQuality.DRAFT.nodeBudget(), entry.nodeBudget());
			assertEquals(eager.manifest().island(1).storedFormHash(), entry.storedForm().storedFormHash());
		}
	}
}
