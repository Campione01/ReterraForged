package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;

class NewerLandmassMarkTest {
	private static final IslandDomainFingerprint DOMAIN = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("canonical domain").value());
	@TempDir Path root;

	/** What the release 0.0.9 asks of a commit journal before it answers with the version. Fixed, whatever later builds ask. */
	@Test
	void theReleaseReadsItAsAJournalOfANewerVersion() throws IOException {
		int smallest = 88, magic = 0x52544650, format = 1;
		NewerLandmassMark.write(this.root, StoredFormFiles.PROD_ALGORITHM_VERSION);
		Path file = this.root.resolve(NewerLandmassMark.FILE_NAME);
		assertTrue(file.getFileName().toString().matches("[0-9a-f]{32}\\.pending-commit"), file.toString());
		var bytes = ByteBuffer.wrap(Files.readAllBytes(file));
		assertTrue(bytes.remaining() >= smallest, "a shorter journal is damaged to it");
		assertEquals(magic, bytes.getInt());
		assertTrue(bytes.getInt() > format);
		assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, NewerLandmassMark.read(this.root));
		try (var files = Files.list(this.root)) {
			assertEquals(1, files.count());
		}
	}

	@Test
	void aBuildRefusesWhatALaterOneMarkedAndOpensAWorldWithADamagedMark() throws Exception {
		var repository = StoreLandmasses.identity();
		var transport = new FluvialTransportIdentity(repository.seed(), WorldFluvialBinding.DIMENSION_ID, ArtifactFingerprint.hashUtf8("preset"),
			repository.inputFingerprint(), repository.settingsFingerprint(), ArtifactFingerprint.hashUtf8("registry"),
			repository.unitsPerNormalized(), repository.seaLevel(), FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		LandmassStore.createSealed(this.root, repository, StoreLandmasses.NODE_BUDGET, new WorldRecord.Seal(transport, ArtifactFingerprint.hashUtf8("binding"))).finish();
		Path directory = LandmassStore.directory(this.root);
		var warnings = new ArrayList<String>();
		NewerLandmassMark.write(directory, StoredFormFiles.PROD_ALGORITHM_VERSION);
		LandmassStore.openSealed(this.root, repository, DOMAIN, transport, warnings::add);
		NewerLandmassMark.write(directory, StoredFormFiles.PROD_ALGORITHM_VERSION + 1);
		var newer = assertThrows(FluvialOverlayUnavailableException.class,
			() -> LandmassStore.openSealed(this.root, repository, DOMAIN, transport, warnings::add));
		assertEquals(Reason.UNSUPPORTED_VERSION, newer.reason());
		assertEquals(VersionDirection.NEWER, newer.versionDirection());
		assertEquals(0, warnings.size(), warnings::toString);

		Path file = directory.resolve(NewerLandmassMark.FILE_NAME);
		byte[] damaged = Files.readAllBytes(file);
		damaged[damaged.length - 1] ^= 1;
		Files.write(file, damaged);
		LandmassStore.openSealed(this.root, repository, DOMAIN, transport, warnings::add);
		assertEquals(1, warnings.size(), warnings::toString);
	}
}
