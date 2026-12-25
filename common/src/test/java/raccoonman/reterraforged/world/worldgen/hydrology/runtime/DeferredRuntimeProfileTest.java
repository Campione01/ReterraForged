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
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

class DeferredRuntimeProfileTest {
	@Test
	void deferredFirstTouchKeepsTheEagerStoredFormAndOriginalQuality(@TempDir Path directory) throws Exception {
		FluvialTransportTestBootstrap.bootstrap();
		long seed = 42L;
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.world().continent.continentScale = 600;
		preset.world().properties.spawnType = SpawnType.USER_SELECTED;
		preset.world().properties.spawnX = 0;
		preset.world().properties.spawnZ = 0;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		preset.fluvialErosion().maximumComputedIslands = 2;
		var noises = TestContexts.noise(preset);
		var centers = CanonicalWorldFixture.context(preset, seed, (x, z) -> false, new AtomicInteger());
		try {
			var continent = centers.generator.getHeightmap().continent();
			CanonicalWorldFixture.Land terrain = (x, z) -> {
				if (Math.abs(x) <= 160 && Math.abs(z) <= 160) return true;
				long center = continent.getNearestCenter(x, z);
				return Math.abs(x - PosUtil.unpackLeft(center)) <= 128 && Math.abs(z - PosUtil.unpackRight(center)) <= 128;
			};
			var artifacts = new HydrologyArtifactStore(directory.resolve("preview"), ArtifactLimits.PREVIEW,
				HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
			var editor = CanonicalWorldFixture.service(artifacts, 1, () -> 2L << 30, terrain, new AtomicInteger());
			var eager = editor.prepare(new FluvialPreparationRequest(preset, noises, seed, null), () -> false, ignored -> {});
			var prepared = editor.prepare(new FluvialPreparationRequest(preset, noises, seed), () -> false, ignored -> {});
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
		} finally {
			centers.close();
		}
	}
}
