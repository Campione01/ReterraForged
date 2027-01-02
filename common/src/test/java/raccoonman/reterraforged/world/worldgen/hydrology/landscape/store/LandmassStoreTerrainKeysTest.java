package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntFunction;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities.World;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.DamagedMark;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.DamagedMark.Damage;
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
	void aLaterWritersPlacementFilterIsCheckedBeforeRecoveryWithoutChangingTheOriginalSeal() throws Exception {
		var preset = TestContexts.withRules(preset(), WorldRules.BEACH_TURF);
		preset.filters().smoothing.iterations = 1;
		var changed = preset.copy();
		changed.filters().smoothing.iterations = 2;
		var active = FluvialTransportIdentities.active(request(preset));
		var edited = FluvialTransportIdentities.active(request(changed));
		IntFunction<World> original = producer -> World.forProducer(preset, active, producer);
		IntFunction<World> other = producer -> World.forProducer(changed, edited, producer);
		int released = StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION;
		int soft = StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION;
		var domain = IslandDomainFingerprint.from(preset);
		var world = create(this.root, original.apply(released), released);
		var directory = LandmassStore.directory(this.root);
		LandmassStore.openSealed(this.root, domain, other, ignored -> {});

		// The older writer is checked with its own projection even when a newer one is available.
		NewerLandmassMark.write(directory, soft, original.apply(soft).repository().inputFingerprint());
		assertTerrainMismatch(assertThrows(FluvialOverlayUnavailableException.class,
			() -> LandmassStore.openSealed(this.root, domain, other, ignored -> {})));
		var store = LandmassStore.openSealed(this.root, domain, original, ignored -> {});
		try (var index = store.geometryStore(domain, () -> Long.MAX_VALUE)) {
			index.publish(GeodesicCheckpointProcess.regions(StoreLandmasses.SEED, domain).a());
		}
		int latest = StoredFormFiles.PROD_ALGORITHM_VERSION;
		assertEquals(latest, NewerLandmassMark.read(directory));
		assertEquals(original.apply(latest).repository().inputFingerprint(), NewerLandmassMark.readInput(directory, latest));
		LandmassStore.openSealed(this.root, domain, original, ignored -> {});

		// If recovery ran first, this incomplete journal would report damage instead of a changed preset.
		Path pending = PendingLandmassCommit.path(directory, StoreLandmasses.domainId(0));
		byte[] fragment = { 1, 2 };
		Files.write(pending, fragment);
		assertTerrainMismatch(assertThrows(FluvialOverlayUnavailableException.class,
			() -> LandmassStore.openSealed(this.root, domain, other, ignored -> {})));
		assertArrayEquals(fragment, Files.readAllBytes(pending));
		assertArrayEquals(world.serialize(), Files.readAllBytes(directory.resolve(WorldRecord.FILE_NAME)));
	}

	/** The player is told to move the named file out of the world, so each refusal has to name one that is there. */
	@Test
	void aWorldWithADamagedWriterFileOpensOnceTheNamedFilesAreMovedOut() throws Throwable {
		var preset = preset();
		var active = FluvialTransportIdentities.active(request(preset));
		IntFunction<World> inputs = producer -> World.forProducer(preset, active, producer);
		var domain = IslandDomainFingerprint.from(preset);
		int released = StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION, latest = StoredFormFiles.PROD_ALGORITHM_VERSION;
		create(this.root, inputs.apply(released), released);
		Path directory = LandmassStore.directory(this.root);
		Executable open = () -> LandmassStore.openSealed(this.root, domain, inputs, ignored -> {});
		// The geometry is what a landmass stores first, behind the mark.
		var landmasses = GeodesicCheckpointProcess.regions(StoreLandmasses.SEED, domain);
		try (var index = LandmassStore.openSealed(this.root, domain, inputs, ignored -> {}).geometryStore(domain, () -> Long.MAX_VALUE)) {
			index.publish(landmasses.a());
		}
		open.execute();
		Path mark = directory.resolve(NewerLandmassMark.FILE_NAME), writer = directory.resolve("writer-" + latest + ".input");
		byte[] whole = Files.readAllBytes(writer);

		Files.write(writer, Arrays.copyOf(whole, whole.length - 1));
		assertDamaged(writer, Damage.WRONG_LENGTH, open);
		Path outside = Files.createDirectories(this.root.resolve("outside"));
		Files.move(writer, outside.resolve(writer.getFileName()));
		assertDamaged(mark, Damage.INVALID_CONTENT, open);
		Files.move(mark, outside.resolve(mark.getFileName()));
		open.execute();

		try (var index = LandmassStore.openSealed(this.root, domain, inputs, ignored -> {}).geometryStore(domain, () -> Long.MAX_VALUE)) {
			index.publish(landmasses.b());
		}
		assertEquals(latest, NewerLandmassMark.read(directory));
		assertArrayEquals(whole, Files.readAllBytes(writer));
		open.execute();
	}

	private static void assertDamaged(Path file, Damage damage, Executable open) {
		var refused = assertThrows(FluvialOverlayUnavailableException.class, open);
		assertEquals(FluvialOverlayUnavailableException.Reason.CORRUPT, refused.reason(), refused::getMessage);
		assertEquals(new DamagedMark(file.getFileName().toString(), damage), refused.damagedMark(), refused::getMessage);
		assertTrue(Files.exists(file), "the named file is there");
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
		return create(root, inputs, COMPACT);
	}

	private static WorldRecord create(Path root, World inputs, int producer) throws Exception {
		var record = LandmassStore.createSealed(root, inputs.repository(), StoreLandmasses.NODE_BUDGET,
			new WorldRecord.Seal(inputs.transport(), ArtifactFingerprint.hashUtf8("terrain binding"))).finish();
		if (record.prodAlgorithmVersion() == producer) return record;
		byte[] bytes = SealedLandmassStoreTest.begunBy(producer, record.serialize());
		Files.write(LandmassStore.directory(root).resolve(WorldRecord.FILE_NAME), bytes);
		return WorldRecord.parse(bytes, root.toString());
	}
}
