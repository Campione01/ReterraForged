package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;

/**
 * The ad0e23b forcing-experiment export (stored form 5 of algorithm 5) retains its store-v1 files under
 * {@code fluvial/forcing-experiment-landscape/}. World initialization refuses the archived binding v3.
 */
final class ForcingExperimentLandscapeTest {
	private static final int STORED_FORM_OFFSET = 6 * Integer.BYTES;
	private static final String ROOT = "/fluvial/forcing-experiment-landscape/" + WorldFluvialBinding.BUNDLE_DIRECTORY + "/";

	@BeforeAll
	static void bootstrap() {
		raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void theBindingNamesStoredFormFiveOfAlgorithmFive() throws IOException {
		assertArchivedProducerRefused(bytes(ROOT + WorldFluvialBinding.FILE_NAME), 5);
	}

	@Test
	void theV3BundleIsRefusedBeforeAnyPayloadReadOrWorldWrite(@TempDir Path world) throws Exception {
		assertArchivedBundleRefused(world, ROOT, "dec5fd0adc15ec7b6fd235fd381726600c36912368f78b3fbc94eec8f58277e6.raster.zst");
	}

	static void assertArchivedBundleRefused(Path world, String root, String raster) throws Exception {
		assertNotNull(ForcingExperimentLandscapeTest.class.getResource(root + raster), "historical .zst raster fixture");
		byte[] binding = bytes(root + WorldFluvialBinding.FILE_NAME);
		var version = assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> WorldFluvialBinding.deserialize(binding));
		assertEquals("store", version.layer());
		assertEquals(1, version.foundVersion());
		assertEquals(2, version.supportedVersion());
		assertV3BindingRefused(world, binding);
	}

	static void assertV3BindingRefused(Path world, byte[] binding) throws IOException {
		List<String> opened = new ArrayList<>();
		var loader = new WorldFluvialRepositoryLoader(request -> name -> {
			opened.add(name);
			if (!name.equals(WorldFluvialBinding.FILE_NAME)) throw new AssertionError("archived payload was opened: " + name);
			return new ByteArrayInputStream(binding);
		}, 8, message -> {}, message -> {});
		var request = new FluvialOverlayRequest(world, null, WorldFluvialBinding.DIMENSION_ID, StoredWorldExpressionTest.SEED, StoredWorldExpressionTest.preset());
		var failure = assertThrowsExactly(FluvialOverlayUnavailableException.class, () -> loader.load(request));
		assertEquals(Reason.UNSUPPORTED_VERSION, failure.reason());
		assertEquals(VersionDirection.OLDER, failure.versionDirection());
		assertTrue(failure.getMessage().contains("World fluvial binding binding: unsupported version 3 (this build reads 4)"),
			failure.getMessage());
		assertEquals(List.of(WorldFluvialBinding.FILE_NAME), opened);
		try (var files = Files.list(world)) {
			assertFalse(files.findAny().isPresent(), "refusing binding v3 leaves the world directory empty");
		}
	}

	@Test
	void theAlgorithmEightBundleIsRefusedBeforeReadingItsPayload(@TempDir Path world) throws Exception {
		olderAlgorithmBundleIsRefused(world, "stored-world-expression", 8);
	}

	@Test
	void theAlgorithmNineBundleIsRefusedBeforeReadingItsPayload(@TempDir Path world) throws Exception {
		olderAlgorithmBundleIsRefused(world, "stored-world-expression-5-9", 9);
	}

	@Test
	void theAlgorithmTenBundleIsRefusedBeforeReadingItsPayload(@TempDir Path world) throws Exception {
		olderAlgorithmBundleIsRefused(world, "stored-world-expression-5-10", 10);
	}

	private static void olderAlgorithmBundleIsRefused(Path world, String fixture, int algorithm) throws IOException {
		String root = "/fluvial/" + fixture + "/" + WorldFluvialBinding.BUNDLE_DIRECTORY + '/';
		byte[] archived = bytes(root + WorldFluvialBinding.FILE_NAME);
		assertArchivedProducerRefused(archived, algorithm);
		assertV3BindingRefused(world, archived);
	}

	private static void assertArchivedProducerRefused(byte[] archived, int algorithm) {
		byte[] preview = StoredWorldExpressionTest.withCurrentStoreVersion(archived);
		var storedForm = assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> WorldFluvialBinding.deserialize(preview));
		assertEquals("stored form", storedForm.layer());
		assertEquals(5, storedForm.foundVersion());
		assertEquals(StoredFormFiles.STORED_FORM_VERSION, storedForm.supportedVersion());

		// Advance only the stored-form field in a checksummed copy to exercise the archived algorithm's own guard.
		byte[] currentForm = preview.clone();
		ByteBuffer.wrap(currentForm).putInt(STORED_FORM_OFFSET, StoredFormFiles.STORED_FORM_VERSION);
		int bodyLength = currentForm.length - ArtifactFingerprint.BYTE_LENGTH;
		byte[] checksum = ArtifactFingerprint.hash(Arrays.copyOf(currentForm, bodyLength)).bytes();
		System.arraycopy(checksum, 0, currentForm, bodyLength, checksum.length);
		var producer = assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> WorldFluvialBinding.deserialize(currentForm));
		assertEquals("algorithm", producer.layer());
		assertEquals(algorithm, producer.foundVersion());
		assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, producer.supportedVersion());
	}

	static byte[] bytes(String resource) throws IOException {
		try (InputStream input = ForcingExperimentLandscapeTest.class.getResourceAsStream(resource)) {
			if (input == null) throw new FileNotFoundException(resource);
			return input.readAllBytes();
		}
	}
}
