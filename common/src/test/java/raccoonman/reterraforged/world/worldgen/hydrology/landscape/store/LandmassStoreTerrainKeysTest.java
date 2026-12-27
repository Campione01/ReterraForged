package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities.World;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;

class LandmassStoreTerrainKeysTest {
	private static final int COMPACT = StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION;
	private static final int KINDS = StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION;
	@TempDir Path root;

	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void theRecordSelectsItsOwnTerrainEvenWhenTheActiveProjectionChanges() throws Exception {
		var preset = preset();
		var request = request(preset);
		var active = FluvialTransportIdentities.active(request);
		var compact = World.forProducer(preset, active, COMPACT);
		var kinds = World.forProducer(preset, active, KINDS);
		var changed = preset.copy();
		changed.miscellaneous().strataDecorator ^= true;
		var changedActive = FluvialTransportIdentities.active(request(changed));
		var changedKinds = World.forProducer(changed, changedActive, KINDS);
		assertEquals(compact, World.forProducer(changed, changedActive, COMPACT));
		assertNotEquals(kinds.transport().terrain(), changedKinds.transport().terrain());
		var world = createCompact(this.root, compact);
		assertEquals(COMPACT, world.prodAlgorithmVersion());
		var domain = IslandDomainFingerprint.from(changed);
		var store = LandmassStore.openSealed(this.root, domain,
			producer -> World.forProducer(changed, changedKinds.transport(), producer), ignored -> {});
		assertEquals(compact.repository(), store.identity());
		assertEquals(compact.transport(), store.world().seal().identity());
		store.requireCanonicalIdentity(FluvialRepository.Identity.ofWorld(changed, request.seed(), world.prodAlgorithmVersion()), domain);
		for (var wrong : List.of(kinds, new World(compact.repository(), kinds.transport().withShaping(compact.transport().shaping())))) {
			assertTerrainMismatch(assertThrows(FluvialOverlayUnavailableException.class,
				() -> LandmassStore.openSealed(this.root, domain, producer -> wrong, ignored -> {})));
		}
		changed.climate().moisture.seedOffset++;
		assertTerrainMismatch(assertThrows(FluvialOverlayUnavailableException.class, () -> LandmassStore.openSealed(this.root, domain,
			producer -> World.forProducer(changed, changedKinds.transport(), producer), ignored -> {})));
		assertArrayEquals(world.serialize(), Files.readAllBytes(store.directory().resolve(WorldRecord.FILE_NAME)));
	}

	@Test
	void aKnownTerrainKeyCannotAdmitANewerWorld() throws Exception {
		var preset = preset();
		var active = FluvialTransportIdentities.active(request(preset));
		var inputs = World.forProducer(preset, active, KINDS);
		var record = LandmassStore.createSealed(this.root, inputs.repository(), StoreLandmasses.NODE_BUDGET,
			new WorldRecord.Seal(inputs.transport(), ArtifactFingerprint.hashUtf8("newer world"))).finish();
		byte[] newer = SealedLandmassStoreTest.begunBy(StoredFormFiles.PROD_ALGORITHM_VERSION + 1, record.serialize());
		Path file = Files.write(LandmassStore.directory(this.root).resolve(WorldRecord.FILE_NAME), newer);
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> LandmassStore.openSealed(this.root,
			IslandDomainFingerprint.from(preset), producer -> inputs, ignored -> {}));
		assertEquals(FluvialOverlayUnavailableException.Reason.UNSUPPORTED_VERSION, failure.reason());
		assertEquals(FluvialOverlayUnavailableException.VersionDirection.NEWER, failure.versionDirection());
		assertArrayEquals(newer, Files.readAllBytes(file));
	}

	@Test
	void theLoaderRefusesExtendedTerrainUnderTheCompactProducer() throws Exception {
		var preset = preset();
		var request = request(preset);
		var active = FluvialTransportIdentities.active(request);
		var store = WorldFluvialRepositoryLoader.storeRoot(this.root, request.dimension());
		var wrong = createCompact(store, World.forProducer(preset, active, KINDS));
		var loader = new WorldFluvialRepositoryLoader(ignored -> { throw new AssertionError("Unexpected import"); }, 1, ignored -> {}, ignored -> {});
		assertTerrainMismatch(assertThrows(FluvialOverlayUnavailableException.class, () -> loader.verify(request)));
		assertArrayEquals(wrong.serialize(), Files.readAllBytes(LandmassStore.directory(store).resolve(WorldRecord.FILE_NAME)));
	}

	private static void assertTerrainMismatch(FluvialOverlayUnavailableException failure) {
		assertEquals(FluvialOverlayUnavailableException.Reason.BOUND_ELSEWHERE, failure.reason(), failure::getMessage);
		assertEquals(FluvialOverlayUnavailableException.BindingMismatch.Field.PRESET, failure.bindingMismatch());
	}

	private static Preset preset() {
		var preset = Presets.makeRTFDefault().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().runoffProfile = FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		return preset;
	}

	private FluvialOverlayRequest request(Preset preset) {
		return new FluvialOverlayRequest(this.root, null, WorldFluvialBinding.DIMENSION_ID, StoreLandmasses.SEED, preset);
	}

	private static WorldRecord createCompact(Path root, World inputs) throws Exception {
		var record = LandmassStore.createSealed(root, inputs.repository(), StoreLandmasses.NODE_BUDGET,
			new WorldRecord.Seal(inputs.transport(), ArtifactFingerprint.hashUtf8("terrain binding"))).finish();
		if (record.prodAlgorithmVersion() == COMPACT) return record;
		byte[] compact = SealedLandmassStoreTest.begunBy(COMPACT, record.serialize());
		Files.write(LandmassStore.directory(root).resolve(WorldRecord.FILE_NAME), compact);
		return WorldRecord.parse(compact, root.toString());
	}
}
