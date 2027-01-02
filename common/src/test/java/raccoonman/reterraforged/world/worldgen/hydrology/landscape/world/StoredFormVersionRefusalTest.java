package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest.IslandEntryV3;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredFormReaders;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredLandmassException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * The raster-level version checks behind the binding. An unsupported stored form or producer for that form
 * is refused by the stored-form reader, bundle export and world repository alike.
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

	@Test
	void publishedAndCurrentProducersRemainReadableAcrossTheGap() throws IOException, StoredLandmassException {
		int form = StoredFormFiles.STORED_FORM_VERSION;
		int delivery = StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION;
		assertEquals(delivery, StoredFormFiles.PROD_ALGORITHM_VERSION);
		var source = new StoredForm.Header(form, -32, 64, 16, 17, 17, SEA, new ReadParameters());
		var current = StoredFormFiles.rasterHeader(DOMAIN, UNITS, INPUT, source, STORED);
		assertEquals(delivery, current.prodAlgorithmVersion());
		assertTrue(StoredFormReaders.require(DOMAIN, form, delivery).reads(delivery));
		assertEquals(form, StoredFormFiles.readHeader(current).version);
		for (int producer : new int[]{StoredFormFiles.CONFLUENCE_PROD_ALGORITHM_VERSION, StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION,
				StoredFormFiles.NATURAL_RIVERS_PROD_ALGORITHM_VERSION, StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION,
				StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION, StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION,
				StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION, StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION,
				StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION, StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION,
				StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION, StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION}) {
			assertTrue(StoredFormReaders.reads(form, producer));
			assertTrue(StoredFormReaders.require(DOMAIN, form, producer).reads(producer));
			var encoded = producer == delivery ? current : new RasterContainer.Header(form, producer, DOMAIN, -32, 64, 16, 17, 17, SEA,
				current.readParameters(), UNITS, StoredForm.TILE, StoredForm.APRON_LO, StoredForm.APRON_HI, 1, 1, STORED, INPUT);
			assertEquals(form, StoredFormFiles.readHeader(encoded).version);
		}
		source.read.valleySides = true;
		var marked = StoredFormFiles.rasterHeader(DOMAIN, UNITS, INPUT, source, STORED);
		var older = new RasterContainer.Header(form, StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION, DOMAIN,
			-32, 64, 16, 17, 17, SEA, marked.readParameters(), UNITS, StoredForm.TILE, StoredForm.APRON_LO, StoredForm.APRON_HI, 1, 1, STORED, INPUT);
		assertThrowsExactly(raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException.class,
			() -> StoredFormFiles.readHeader(older));

		for (String mark : new String[] { "variedBars", "softWaters" }) {
			source.read.set(mark, "1");
			assertThrowsExactly(IllegalArgumentException.class, () -> StoredFormFiles.rasterHeader(DOMAIN, UNITS, INPUT, source, STORED));
			source.read.set(mark, "0");
		}
		source.read.riverTable = true;
		source.read.poolLips = true;
		var pools = StoredFormFiles.rasterHeader(DOMAIN, UNITS, INPUT, source, STORED);
		assertTrue(StoredFormFiles.readHeader(pools).read.poolLips);
		var kinds = new RasterContainer.Header(form, StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION, DOMAIN,
			-32, 64, 16, 17, 17, SEA, pools.readParameters(), UNITS, StoredForm.TILE, StoredForm.APRON_LO, StoredForm.APRON_HI, 1, 1, STORED, INPUT);
		assertThrowsExactly(raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException.class,
			() -> StoredFormFiles.readHeader(kinds));

		source.read.riverSurface = source.read.riverPlants = source.read.lakeEnds = true;
		for (String mark : new String[] { "bayGrass", "shortRims" }) {
			source.read.set(mark, "1");
			var plan = StoredFormFiles.rasterHeader(DOMAIN, UNITS, INPUT, source, STORED);
			assertEquals(1.0, StoredFormFiles.readHeader(plan).read.asMap().get(mark));
			var poolLips = new RasterContainer.Header(form, StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION, DOMAIN,
				-32, 64, 16, 17, 17, SEA, plan.readParameters(), UNITS, StoredForm.TILE, StoredForm.APRON_LO, StoredForm.APRON_HI, 1, 1, STORED, INPUT);
			assertThrowsExactly(raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException.class,
				() -> StoredFormFiles.readHeader(poolLips));
			source.read.set(mark, "0");
		}
		source.read.valleySides = true;
		for (String mark : new String[] { "headHollows", "riffleFronts", "looseBanks", "variedBars", "softWaters" }) {
			source.read.set(mark, "1");
			var finer = StoredFormFiles.rasterHeader(DOMAIN, UNITS, INPUT, source, STORED);
			assertEquals(1.0, StoredFormFiles.readHeader(finer).read.asMap().get(mark));
			int before = mark.equals("softWaters") ? StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION : StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION;
			var old = new RasterContainer.Header(form, before, DOMAIN,
				-32, 64, 16, 17, 17, SEA, finer.readParameters(), UNITS, StoredForm.TILE, StoredForm.APRON_LO, StoredForm.APRON_HI, 1, 1, STORED, INPUT);
			assertThrowsExactly(raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException.class,
				() -> StoredFormFiles.readHeader(old));
			source.read.set(mark, "0");
		}
	}

	@Test
	void waterMarksAreOptionalOnlyFromTheirOwnProducer() throws IOException {
		int form = StoredFormFiles.STORED_FORM_VERSION;
		var read = ReadParameters.stored();
		var source = new StoredForm.Header(form, -32, 64, 16, 17, 17, SEA, read);
		read.tallFalls = true;
		assertThrowsExactly(IllegalArgumentException.class, () -> StoredFormFiles.rasterHeader(DOMAIN, UNITS, INPUT, source, STORED));
		read.tallFalls = false;
		for (String name : List.of("waterfalls", "tallFalls", "glaciers")) {
			assertFalse(read.asMap().containsKey(name));
			assertThrowsExactly(IllegalArgumentException.class, () -> read.set(name, "0.5"));
		}
		for (var profile : List.of(ComputationProfile.STANDARD, ComputationProfile.FAST)) {
			for (int falls = 0; falls <= 2; falls++) {
				read.waterfalls = falls > 0;
				read.tallFalls = falls == 2;
				for (boolean glaciers : new boolean[] { false, true }) {
					read.glaciers = glaciers;
					var current = StoredFormFiles.rasterHeader(DOMAIN, UNITS, INPUT, source, STORED, profile);
					assertEquals(read.asMap(), StoredFormFiles.readHeader(current).read.asMap());
					var previous = new RasterContainer.Header(form, StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION, DOMAIN,
						-32, 64, 16, 17, 17, SEA, current.readParameters(), UNITS, StoredForm.TILE, StoredForm.APRON_LO, StoredForm.APRON_HI,
						1, 1, STORED, INPUT, profile);
					if (read.waterfalls || read.glaciers) {
						assertThrowsExactly(RequiredArtifactException.class, () -> StoredFormFiles.readHeader(previous));
					} else {
						assertEquals(read.asMap(), StoredFormFiles.readHeader(previous).read.asMap());
					}
				}
			}
		}
	}

	@ParameterizedTest
	@MethodSource("rasterVersions")
	void aRasterOfAnotherVersionIsRefusedByItsVersion(int storedForm, int algorithm, String layer, int found, int supported,
		VersionDirection direction) throws IOException {
		if (storedForm == StoredFormFiles.STORED_FORM_VERSION) {
			assertFalse(StoredFormReaders.reads(storedForm, algorithm));
			var refused = assertThrowsExactly(StoredLandmassException.class,
				() -> StoredFormReaders.require(DOMAIN, storedForm, algorithm));
			assertEquals(StoredLandmassException.Reason.UNSUPPORTED_VERSION, refused.reason());
			assertEquals(direction, refused.versionDirection());
		}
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
		assertTrue(failure.getMessage().contains("Fluvial raster " + layer + ": unsupported version " + found + " (this build reads " + supported + ")"),
			failure.getMessage());
	}

	private static Stream<Arguments> rasterVersions() throws IOException {
		int legacyForm = StoredForm.LEGACY_VERSION;
		int legacyAlgorithm = StoredFormFiles.LEGACY_PROD_ALGORITHM_VERSION;
		int currentForm = StoredFormFiles.STORED_FORM_VERSION;
		int currentAlgorithm = StoredFormFiles.PROD_ALGORITHM_VERSION;
		return Stream.of(
			archivedStoredForm("revision-4-landscape"),
			archivedStoredForm("revision-3-landscape"),
			archivedStoredForm("revision-2-landscape"),
			algorithmMismatch(legacyForm, legacyAlgorithm - 6, legacyAlgorithm, VersionDirection.OLDER),
			algorithmMismatch(legacyForm, legacyAlgorithm - 5, legacyAlgorithm, VersionDirection.OLDER),
			algorithmMismatch(legacyForm, legacyAlgorithm - 4, legacyAlgorithm, VersionDirection.OLDER),
			algorithmMismatch(legacyForm, legacyAlgorithm - 3, legacyAlgorithm, VersionDirection.OLDER),
			algorithmMismatch(legacyForm, legacyAlgorithm - 2, legacyAlgorithm, VersionDirection.OLDER),
			algorithmMismatch(legacyForm, legacyAlgorithm - 1, legacyAlgorithm, VersionDirection.OLDER),
			algorithmMismatch(legacyForm, legacyAlgorithm + 1, legacyAlgorithm, VersionDirection.NEWER),
			storedFormMismatch(legacyForm + 1, legacyAlgorithm - 5, VersionDirection.OLDER),
			storedFormMismatch(currentForm + 1, currentAlgorithm + 1, VersionDirection.NEWER),
			algorithmMismatch(currentForm, StoredFormFiles.PREVIOUS_PROD_ALGORITHM_VERSION, currentAlgorithm, VersionDirection.OLDER),
			algorithmMismatch(currentForm, StoredFormFiles.MATERIAL_PROD_ALGORITHM_VERSION, currentAlgorithm, VersionDirection.OLDER),
			algorithmMismatch(currentForm, StoredFormFiles.RETREAT_PROD_ALGORITHM_VERSION, currentAlgorithm, VersionDirection.OLDER),
			algorithmMismatch(currentForm, StoredFormFiles.LAYERED_BANKS_PROD_ALGORITHM_VERSION, currentAlgorithm, VersionDirection.OLDER),
			algorithmMismatch(currentForm, currentAlgorithm + 1, currentAlgorithm, VersionDirection.NEWER));
	}

	private static Arguments archivedStoredForm(String fixture) throws IOException {
		String path = "/fluvial/" + fixture + "/" + WorldFluvialBinding.BUNDLE_DIRECTORY + "/" + WorldFluvialBinding.FILE_NAME;
		try (var archive = StoredFormVersionRefusalTest.class.getResourceAsStream(path)) {
			assertNotNull(archive, path);
			var header = new DataInputStream(archive);
			header.skipNBytes(6L * Integer.BYTES);
			return storedFormMismatch(header.readInt(), header.readInt(), VersionDirection.OLDER);
		}
	}

	private static Arguments storedFormMismatch(int storedForm, int algorithm, VersionDirection direction) {
		return Arguments.of(storedForm, algorithm, "stored form", storedForm, StoredFormFiles.STORED_FORM_VERSION, direction);
	}

	private static Arguments algorithmMismatch(int storedForm, int algorithm, int supported, VersionDirection direction) {
		return Arguments.of(storedForm, algorithm, "algorithm", algorithm, supported, direction);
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
