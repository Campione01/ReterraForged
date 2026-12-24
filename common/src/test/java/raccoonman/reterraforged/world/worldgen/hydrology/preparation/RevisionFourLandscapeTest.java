package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;

import java.io.IOException;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;

/**
 * The d1f1258 canonical export (core revision 4.1, stored form 4 of algorithm 5) retains its store-v1 files under
 * {@code fluvial/revision-4-landscape/}. World initialization refuses the archived binding v3.
 */
final class RevisionFourLandscapeTest {
	private static final String ROOT = "/fluvial/revision-4-landscape/" + WorldFluvialBinding.BUNDLE_DIRECTORY + "/";

	@BeforeAll
	static void bootstrap() {
		raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void theBindingNamesStoredFormFourOfAlgorithmFive() throws IOException {
		byte[] binding = StoredWorldExpressionTest.withCurrentStoreVersion(ForcingExperimentLandscapeTest.bytes(ROOT + WorldFluvialBinding.FILE_NAME));
		var failure = assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> WorldFluvialBinding.deserialize(binding));
		assertEquals("stored form", failure.layer());
		assertEquals(4, failure.foundVersion());
		assertEquals(StoredFormFiles.STORED_FORM_VERSION, failure.supportedVersion());
	}

	@Test
	void theV3CanonicalBundleIsRefusedBeforeAnyPayloadReadOrWorldWrite(@TempDir Path world) throws Exception {
		ForcingExperimentLandscapeTest.assertArchivedBundleRefused(world, ROOT,
			"8b688362e059ecd934227efb7d651bef83ebc9d117fe28fd6f72e14bcd5248df.raster.zst");
	}
}
