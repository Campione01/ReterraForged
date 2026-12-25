package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest.IslandEntryV3;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * The raster-level version checks behind the binding: a raster whose header names another stored form or algorithm than this build
 * (revision 4 wrote 4 and 4, revision 3 wrote 3 and 3, revision 2 wrote 2 and 2) is refused by its version, by the stored-form reader, the bundle export and the world repository alike.
 */
class StoredFormVersionRefusalTest {
	private static final long SEED = 0x2345_6789_abcd_ef2aL;
	private static final ArtifactFingerprint INPUT = ArtifactFingerprint.hashUtf8("refusal input");
	private static final ArtifactFingerprint SETTINGS = ArtifactFingerprint.hashUtf8("refusal settings");
	private static final ArtifactFingerprint STORED = ArtifactFingerprint.hashUtf8("refusal stored form");
	private static final String DOMAIN = "cd".repeat(16);
	private static final int UNITS = 192;
	private static final double SEA = 63.0;

	@TempDir
	Path temp;

	@ParameterizedTest
	@CsvSource({ "4, 5, stored form, 4, 5, OLDER", "3, 3, stored form, 3, 5, OLDER", "2, 2, stored form, 2, 5, OLDER", "5, 5, algorithm, 5, 11, OLDER", "5, 6, algorithm, 6, 11, OLDER", "5, 7, algorithm, 7, 11, OLDER",
		"5, 8, algorithm, 8, 11, OLDER", "5, 9, algorithm, 9, 11, OLDER", "6, 6, stored form, 6, 5, NEWER", "5, 10, algorithm, 10, 11, OLDER", "5, 12, algorithm, 12, 11, NEWER" })
	void aRasterOfAnotherVersionIsRefusedByItsVersion(int storedForm, int algorithm, String layer, int found, int supported,
		VersionDirection direction) throws IOException {
		assertEquals(5, StoredFormFiles.STORED_FORM_VERSION);
		assertEquals(11, StoredFormFiles.PROD_ALGORITHM_VERSION);
		var header = header(storedForm, algorithm);
		assertMismatch(assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> StoredFormFiles.readHeader(header)),
			"Fluvial raster", layer, found, supported);

		var store = new HydrologyArtifactStore(this.temp.resolve("store"), ArtifactLimits.TEST, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		var manifest = manifest(storedForm, algorithm);
		store.write(manifest.key(), manifest, new WorldFluvialManifestSerializer.V3(manifest.key(), SEED, INPUT, SETTINGS));
		IslandEntryV3 island = manifest.island(0);
		store.writeRaster(island.rasterKey(), header, (tx, tz) -> null);
		store.write(island.vectorsKey(), new VectorsArtifactSerializer.Vectors(DOMAIN, island.rasterFingerprint(),
			List.of(new VectorsArtifactSerializer.NamedArray("start", new int[] { 0 }))), new VectorsArtifactSerializer(), CompressionCodec.DEFLATE);

		Path pack = this.temp.resolve("pack");
		assertMismatch(assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> WorldFluvialBundleExporter.export(pack, store, manifest,
			HydrologyArtifactCodecs.production(), ArtifactLimits.TEST)), "World fluvial raster of island " + DOMAIN, layer, found, supported);
		assertFalse(Files.exists(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY)), "a refused raster was exported");

		var expected = new FluvialRepository.Identity(SEED, INPUT, SETTINGS, UNITS, SEA);
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> FluvialRepository.verify(this.temp.resolve("store"), manifest.key(), expected));
		assertEquals(Reason.UNSUPPORTED_VERSION, failure.reason(), failure.getMessage());
		assertEquals(direction, failure.versionDirection(), failure.getMessage());
		assertTrue(failure.getMessage().contains("holds stored form " + storedForm + " of algorithm " + algorithm + " (this build reads 5 of 11)"), failure.getMessage());
	}

	private static RasterContainer.Header header(int storedForm, int algorithm) {
		return new RasterContainer.Header(storedForm, algorithm, DOMAIN, -32, 64, 16, 17, 17, SEA,
			List.of(new RasterContainer.ReadParameter("freeboard", 1.0)), UNITS, StoredForm.TILE, StoredForm.APRON_LO, StoredForm.APRON_HI,
			1, 1, STORED, INPUT);
	}

	private static WorldFluvialManifest.V3 manifest(int storedForm, int algorithm) {
		ArtifactFingerprint raster = HydrologyArtifactFingerprints.raster(SEED, INPUT, SETTINGS, DOMAIN, algorithm, storedForm, -32, 64, 16, 17, 17, STORED);
		var island = new IslandEntryV3(0, DOMAIN, raster, HydrologyArtifactFingerprints.vectors(raster, STORED), STORED,
			-32, 64, 17, 17, 16, 0, 65, 64, 128, true, new long[] { -1L });
		return WorldFluvialManifest.V3.create(SEED, INPUT, SETTINGS, new IslandEntryV3[] { island });
	}

	private static void assertMismatch(UnsupportedArtifactVersionException failure, String format, String layer, int found, int supported) {
		assertEquals(format, failure.format());
		assertEquals(layer, failure.layer());
		assertEquals(found, failure.foundVersion());
		assertEquals(supported, failure.supportedVersion());
	}
}
