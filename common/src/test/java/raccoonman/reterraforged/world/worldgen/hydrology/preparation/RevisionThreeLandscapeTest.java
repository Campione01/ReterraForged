package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleVerifier;

/**
 * A landscape prepared with core revision 3 (the stored-world-expression bundle as committed before revision 4, kept unchanged
 * under {@code fluvial/revision-3-landscape/}) has an archived v3 binding and v1 store namespace.
 * The preview codec still exposes the historical stored-form field when the namespace is adapted in memory.
 */
final class RevisionThreeLandscapeTest {
	private static final String ROOT = "/fluvial/revision-3-landscape/" + WorldFluvialBinding.BUNDLE_DIRECTORY + "/";
	private static final List<String> FILES = List.of(WorldFluvialBinding.FILE_NAME,
		"ea0dd16b0a43b41df2e25579421430eb8017880dcd90a3e61c7aea83a0534560.manifest.zst",
		"05022739d956a8cf802d9fe0f556b5c3fa17828cc4ce05921cb523c1c44926b1.raster.zst",
		"84c9019b92f4fbd4a656f8d6839d403216a5689b07d94bfcb209f76df6b72d71.vectors.zst");

	@TempDir
	Path temp;

	@BeforeAll
	static void bootstrap() {
		raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void theBindingNamesStoredFormThree() throws IOException {
		byte[] preview = StoredWorldExpressionTest.withCurrentStoreVersion(bytes(WorldFluvialBinding.FILE_NAME));
		var failure = assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> WorldFluvialBinding.deserialize(preview));
		assertEquals("World fluvial binding", failure.format());
		assertEquals("stored form", failure.layer());
		assertEquals(3, failure.foundVersion());
		assertEquals(StoredFormFiles.STORED_FORM_VERSION, failure.supportedVersion());
		assertEquals(StoredForm.VERSION, StoredFormFiles.STORED_FORM_VERSION);
	}

	@Test
	void anOlderDatapackIsRefusedBeforeAnyPayloadReadOrWorldWrite() throws IOException {
		ForcingExperimentLandscapeTest.assertV3BindingRefused(this.temp, bytes(WorldFluvialBinding.FILE_NAME));
	}

	@Test
	void theDatapackCheckRefusesTheArchivedStoreNamespace() throws IOException {
		Path zip = this.temp.resolve("revision-3.zip");
		try (var output = new ZipOutputStream(Files.newOutputStream(zip))) {
			output.putNextEntry(new ZipEntry("pack.mcmeta"));
			output.closeEntry();
			for (String name : FILES) {
				output.putNextEntry(new ZipEntry(WorldFluvialBinding.BUNDLE_DIRECTORY + "/" + name));
				output.write(bytes(name));
				output.closeEntry();
			}
		}
		var identity = FluvialRepository.Identity.of(StoredWorldExpressionTest.preset(), StoredWorldExpressionTest.SEED);
		var failure = assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> WorldFluvialBundleVerifier.requireZip(zip,
			StoredWorldExpressionTest.SEED, WorldFluvialBinding.DIMENSION_ID, identity.inputFingerprint(), identity.settingsFingerprint()));
		assertEquals("store", failure.layer());
		assertEquals(1, failure.foundVersion());
		assertEquals(2, failure.supportedVersion());
	}

	private static byte[] bytes(String name) throws IOException {
		try (var input = RevisionThreeLandscapeTest.class.getResourceAsStream(ROOT + name)) {
			if (input == null) throw new FileNotFoundException(ROOT + name);
			return input.readAllBytes();
		}
	}
}
