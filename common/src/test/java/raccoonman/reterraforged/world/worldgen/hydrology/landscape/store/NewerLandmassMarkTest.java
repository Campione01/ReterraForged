package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.DamagedMark;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.DamagedMark.Damage;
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
	void aWriterBindsItsInputsWithoutChangingTheJournalReadByReleasedBuilds() throws IOException {
		int producer = StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION;
		Path journal = this.root.resolve(NewerLandmassMark.FILE_NAME);
		NewerLandmassMark.write(this.root, producer);
		byte[] versionOnly = Files.readAllBytes(journal);
		var inputs = ArtifactFingerprint.hashUtf8("placement filter");
		NewerLandmassMark.write(this.root, producer, inputs);
		assertArrayEquals(versionOnly, Files.readAllBytes(journal));
		assertEquals(inputs, NewerLandmassMark.readInput(this.root, producer));

		Path file = this.root.resolve("writer-" + producer + ".input");
		byte[] damaged = Files.readAllBytes(file);
		damaged[damaged.length - 1] ^= 1;
		Files.write(file, damaged);
		var failure = assertThrows(NewerLandmassMark.DamagedMarkException.class, () -> NewerLandmassMark.readInput(this.root, producer));
		assertEquals(new DamagedMark(file.getFileName().toString(), Damage.INVALID_CONTENT), failure.mark());
	}

	@Test
	void aBuildRefusesWhatALaterOneMarkedAndAMarkThatIsDamaged() throws Exception {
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
		assertNull(newer.damagedMark());

		Path file = directory.resolve(NewerLandmassMark.FILE_NAME);
		byte[] mark = Files.readAllBytes(file), otherHash = mark.clone();
		otherHash[mark.length - 1] ^= 1;
		var damages = new LinkedHashMap<byte[], Damage>();
		damages.put(new byte[0], Damage.WRONG_LENGTH);
		damages.put(Arrays.copyOf(mark, mark.length - 1), Damage.WRONG_LENGTH);
		damages.put(Arrays.copyOf(mark, mark.length + 1), Damage.WRONG_LENGTH);
		damages.put(otherHash, Damage.INVALID_CONTENT);
		for (int offset = 0; offset < 3 * Integer.BYTES; offset += Integer.BYTES) damages.put(hashedWithZeroAt(mark, offset), Damage.INVALID_CONTENT);
		for (var damage : damages.entrySet()) {
			Files.write(file, damage.getKey());
			this.assertRefused(damage.getValue(), () -> LandmassStore.openSealed(this.root, repository, DOMAIN, transport, warnings::add));
		}
		Files.delete(file);
		Files.createDirectory(file);
		this.assertRefused(Damage.UNREADABLE, () -> LandmassStore.openSealed(this.root, repository, DOMAIN, transport, warnings::add));

		Files.delete(file);
		LandmassStore.openSealed(this.root, repository, DOMAIN, transport, warnings::add);
		assertEquals(0, warnings.size(), warnings::toString);
	}

	private void assertRefused(Damage damage, Executable open) throws IOException {
		var before = this.contents();
		var refused = assertThrows(FluvialOverlayUnavailableException.class, open);
		assertEquals(Reason.CORRUPT, refused.reason());
		assertEquals(new DamagedMark(NewerLandmassMark.FILE_NAME, damage), refused.damagedMark(), refused::getMessage);
		assertTrue(refused.getMessage().contains(NewerLandmassMark.FILE_NAME), refused::getMessage);
		assertEquals(before, this.contents(), "a refusal changes nothing");
	}

	/** Every file and folder of the store, the files with the hash of their bytes. */
	private Map<Path, String> contents() throws IOException {
		var contents = new TreeMap<Path, String>();
		try (var paths = Files.walk(this.root)) {
			for (Path path : paths.toList()) contents.put(path, Files.isDirectory(path) ? "folder" : ArtifactFingerprint.hash(Files.readAllBytes(path)).value());
		}
		return contents;
	}

	/** The mark with one of its numbers 0 and the hash that belongs to it. */
	private static byte[] hashedWithZeroAt(byte[] mark, int offset) {
		byte[] changed = mark.clone();
		int body = mark.length - ArtifactFingerprint.BYTE_LENGTH;
		ByteBuffer.wrap(changed).putInt(offset, 0).put(body, ArtifactFingerprint.hash(Arrays.copyOf(changed, body)).bytes());
		return changed;
	}
}
