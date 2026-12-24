package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleVerifier;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;

/**
 * A landscape prepared with core revision 2 (the stored-world-expression bundle as committed before revision 3, kept unchanged
 * under {@code fluvial/revision-2-landscape/}) has an archived v3 binding and v1 store namespace.
 * World initialization refuses the binding, and a saved world of the old fixed-set layout is left intact.
 */
final class RevisionTwoLandscapeTest {
	private static final String ROOT = "/fluvial/revision-2-landscape/" + WorldFluvialBinding.BUNDLE_DIRECTORY + "/";
	private static final List<String> FILES = List.of(WorldFluvialBinding.FILE_NAME,
		"3c302a6085b25ff5beca49b6263a373c733f5a31ad9bc40f39e8b6d2d9231ed4.manifest.zst",
		"a679eeb64bc2ef030f39f2edad2c9858dd9f8e424f6a311c6415ee556b9a6a88.raster.zst",
		"f97fba76ae6dcf716f907838d898b4e42295e2c25b1ab94d191d66e1b446546c.vectors.zst");
	@TempDir
	Path temp;

	@BeforeAll
	static void bootstrap() {
		raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void theBindingNamesStoredFormTwo() throws IOException {
		byte[] preview = StoredWorldExpressionTest.withCurrentStoreVersion(bytes(WorldFluvialBinding.FILE_NAME));
		var failure = assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> WorldFluvialBinding.deserialize(preview));
		assertEquals("World fluvial binding", failure.format());
		assertEquals("stored form", failure.layer());
		assertEquals(2, failure.foundVersion());
		assertEquals(StoredFormFiles.STORED_FORM_VERSION, failure.supportedVersion());
		assertEquals(StoredForm.VERSION, StoredFormFiles.STORED_FORM_VERSION);
	}

	@Test
	void anOlderDatapackIsRefusedBeforeAnyPayloadReadOrWorldWrite() throws IOException {
		ForcingExperimentLandscapeTest.assertV3BindingRefused(this.temp, bytes(WorldFluvialBinding.FILE_NAME));
	}

	@Test
	void aSavedWorldOfRevisionTwoIsRefusedAsOlderAndLeftAsItIs() throws IOException {
		Path world = Files.createDirectory(this.temp.resolve("saved"));
		Path store = WorldFluvialRepositoryLoader.storeRoot(world, WorldFluvialBinding.DIMENSION_ID);
		Path committed = Files.createDirectories(store.resolve("v1"));
		for (String name : FILES) Files.write(committed.resolve(name), bytes(name));
		List<Path> before;
		try (var paths = Files.walk(world)) {
			before = paths.sorted().toList();
		}
		var loader = new WorldFluvialRepositoryLoader(request -> {
			throw new AssertionError("the refused world accessed its datapack");
		}, 8, message -> {}, message -> {});
		var request = new FluvialOverlayRequest(world, null, WorldFluvialBinding.DIMENSION_ID, StoredWorldExpressionTest.SEED, StoredWorldExpressionTest.preset());
		for (var failure : List.of(assertThrowsExactly(FluvialOverlayUnavailableException.class, () -> loader.load(request)),
			assertThrowsExactly(FluvialOverlayUnavailableException.class, () -> loader.verify(request)))) {
			assertEquals(Reason.UNSUPPORTED_VERSION, failure.reason(), failure.getMessage());
			assertEquals(VersionDirection.OLDER, failure.versionDirection(), failure.getMessage());
			assertTrue(failure.getMessage().contains("has store version 1 (this build reads 5)"), failure.getMessage());
		}
		for (String name : FILES) assertArrayEquals(bytes(name), Files.readAllBytes(committed.resolve(name)), name);
		try (var paths = Files.walk(world)) {
			assertEquals(before, paths.sorted().toList(), "the refused world was changed");
		}
	}

	@Test
	void theDatapackCheckRefusesTheArchivedStoreNamespace() throws IOException {
		Path zip = this.temp.resolve("revision-2.zip");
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
		try (var input = RevisionTwoLandscapeTest.class.getResourceAsStream(ROOT + name)) {
			if (input == null) throw new FileNotFoundException(ROOT + name);
			return input.readAllBytes();
		}
	}
}
