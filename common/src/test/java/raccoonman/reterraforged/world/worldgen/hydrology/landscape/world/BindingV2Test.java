package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest.IslandEntryV3;

class BindingV2Test {
	private static final long SEED = 0xfedcba987654322aL;
	private static final String OVERWORLD = WorldFluvialBinding.DIMENSION_ID;
	private static final ArtifactFingerprint INPUT = ArtifactFingerprint.hashUtf8("binding input");
	private static final ArtifactFingerprint SETTINGS = ArtifactFingerprint.hashUtf8("binding settings");
	private static final ArtifactFingerprint STORED_FORM = ArtifactFingerprint.hashUtf8("stored form");
	private static final String DOMAIN = "ab".repeat(16);
	private static final String OTHER_DOMAIN = "01".repeat(16);
	private static final String PREFIX = WorldFluvialBinding.BUNDLE_DIRECTORY + "/";
	private static final int SHA_BYTES = ArtifactFingerprint.BYTE_LENGTH;
	private static final int MANIFEST_KEY_POS = 9 * Integer.BYTES + Long.BYTES + 2 + 19 + 2 + 64 + SHA_BYTES;
	private static final int FIRST_ORDINAL_POS = MANIFEST_KEY_POS + 1 + Integer.BYTES + SHA_BYTES + Long.BYTES + 1;
	private static final int FIRST_RASTER_POS = FIRST_ORDINAL_POS + 1 + 2 + 32;
	private static final int FIRST_VECTORS_POS = FIRST_RASTER_POS + 1 + Integer.BYTES + SHA_BYTES;

	@TempDir
	Path temp;

	@Test
	void bindingRoundTripsAndUsesAll64SeedBits() throws Exception {
		var manifest = manifest(0);
		var binding = WorldFluvialBinding.from(manifest);
		var encoded = binding.serialize();
		var restored = WorldFluvialBinding.read(new ByteArrayInputStream(encoded));
		assertEquals(382, encoded.length);
		ByteBuffer header = ByteBuffer.wrap(encoded);
		assertEquals(0x46574244, header.getInt());
		String archivePath = "/fluvial/revision-2-landscape/" + PREFIX + WorldFluvialBinding.FILE_NAME;
		try (var archive = BindingV2Test.class.getResourceAsStream(archivePath)) {
			assertNotNull(archive, archivePath);
			var archivedHeader = new DataInputStream(archive);
			archivedHeader.skipNBytes(Integer.BYTES);
			assertEquals(archivedHeader.readInt(), header.getInt());
		}
		for (int version : new int[] { HydrologyArtifactStore.STORE_VERSION, WorldFluvialManifest.V3.SEMANTIC_VERSION,
			RasterContainer.SEMANTIC_VERSION, VectorsArtifactSerializer.SEMANTIC_VERSION, StoredFormFiles.STORED_FORM_VERSION,
			StoredFormFiles.PROD_ALGORITHM_VERSION, WorldFluvialBinding.EXPRESSION_VERSION }) {
			assertEquals(version, header.getInt());
		}
		assertEquals(WorldFluvialBinding.EXPRESSION_VERSION, restored.expressionVersion());
		assertEquals(SEED, header.getLong());
		assertEquals(SEED, restored.worldSeed());
		assertEquals(manifest.key(), restored.manifestKey());
		assertEquals(manifest.contentHash(), restored.manifestContentHash());
		assertEquals(List.of(manifest.key(), manifest.island(0).rasterKey(), manifest.island(0).vectorsKey()), restored.artifactKeys());
		assertArrayEquals(binding.islands(), restored.islands());
		assertArrayEquals(encoded, restored.serialize());
		restored.requireIdentity(SEED, OVERWORLD, INPUT, SETTINGS);
		restored.requireManifest(manifest);

		long otherSeed = SEED ^ (1L << 48);
		assertEquals((int) SEED, (int) otherSeed);
		assertThrows(IOException.class, () -> restored.requireIdentity(otherSeed, OVERWORLD, INPUT, SETTINGS));
		assertThrows(IOException.class, () -> restored.requireIdentity(SEED, "minecraft:the_nether", INPUT, SETTINGS));
		assertThrows(IOException.class, () -> restored.requireIdentity(SEED, OVERWORLD, STORED_FORM, SETTINGS));
		assertThrows(IOException.class, () -> restored.requireIdentity(SEED, OVERWORLD, INPUT, STORED_FORM));
		assertThrows(IOException.class, () -> restored.requireManifest(manifest(1)));
	}

	@Test
	void rejectsVersionsSyntaxBoundsAndTrailingDataEvenWithFreshChecksums() throws Exception {
		byte[] encoded = WorldFluvialBinding.from(manifest(0)).serialize();
		byte[] body = Arrays.copyOf(encoded, encoded.length - SHA_BYTES);
		for (int offset = Integer.BYTES; offset < 9 * Integer.BYTES; offset += Integer.BYTES) {
			byte[] unsupported = body.clone();
			ByteBuffer header = ByteBuffer.wrap(unsupported);
			int supportedVersion = offset == Integer.BYTES ? WorldFluvialBinding.VERSION : header.getInt(offset);
			int unsupportedVersion = supportedVersion + 1;
			header.putInt(offset, unsupportedVersion);
			assertTrue(assertThrows(IOException.class, () -> WorldFluvialBinding.deserialize(sign(unsupported)))
				.getMessage().contains("unsupported version " + unsupportedVersion));
		}
		for (int length : new int[] { 0, 4, 40, FIRST_RASTER_POS, body.length - 1 }) {
			assertThrows(IOException.class, () -> WorldFluvialBinding.deserialize(sign(Arrays.copyOf(body, length))), "truncation " + length);
		}
		assertThrows(IOException.class, () -> WorldFluvialBinding.deserialize(new byte[WorldFluvialBinding.MAXIMUM_BYTES + 1]));
		assertThrows(IOException.class, () -> WorldFluvialBinding.read(new ByteArrayInputStream(new byte[WorldFluvialBinding.MAXIMUM_BYTES + 1])));
		assertTrue(assertThrows(IOException.class, () -> WorldFluvialBinding.deserialize(sign(Arrays.copyOf(body, body.length + 1))))
			.getMessage().contains("trailing data"));
		assertThrows(IOException.class, () -> WorldFluvialBinding.deserialize(flip(encoded, encoded.length - 1)));
		byte[] wrongOrdinal = body.clone();
		wrongOrdinal[FIRST_ORDINAL_POS] = 1;
		assertThrows(IOException.class, () -> WorldFluvialBinding.deserialize(sign(wrongOrdinal)));
		byte[] wrongRasterKind = body.clone();
		wrongRasterKind[FIRST_RASTER_POS] = (byte) ArtifactKind.VECTORS.id();
		assertThrows(IOException.class, () -> WorldFluvialBinding.deserialize(sign(wrongRasterKind)));
		byte[] wrongVectorVersion = body.clone();
		ByteBuffer.wrap(wrongVectorVersion).putInt(FIRST_VECTORS_POS + 1, VectorsArtifactSerializer.SEMANTIC_VERSION + 1);
		assertThrows(IOException.class, () -> WorldFluvialBinding.deserialize(sign(wrongVectorVersion)));
		byte[] wrongDomain = body.clone();
		wrongDomain[FIRST_ORDINAL_POS + 3] = 'g';
		assertThrows(IOException.class, () -> WorldFluvialBinding.deserialize(sign(wrongDomain)));

		byte[] changedHash = sign(flip(body, body.length - 1));
		assertThrows(IOException.class, () -> WorldFluvialBinding.deserialize(changedHash).requireManifest(manifest(0)));
		byte[] changedKey = sign(flip(body, MANIFEST_KEY_POS + 5));
		assertThrows(IOException.class, () -> WorldFluvialBinding.deserialize(changedKey).requireManifest(manifest(0)));
	}

	@Test
	void exporterCopiesOnlyTheBoundBytesAndZipVerifiesThem() throws Exception {
		var fixture = fixture();
		var binding = WorldFluvialBundleExporter.export(fixture.pack(), fixture.store(), fixture.manifest());
		Path bundle = fixture.pack().resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		try (var files = Files.list(bundle)) {
			assertEquals(Set.of(WorldFluvialBinding.FILE_NAME, fixture.manifest().key().fileName(),
				fixture.island().rasterKey().fileName(), fixture.island().vectorsKey().fileName()),
				files.map(file -> file.getFileName().toString()).collect(Collectors.toSet()));
		}
		for (var key : binding.artifactKeys()) {
			assertArrayEquals(Files.readAllBytes(fixture.store().directory().resolve(key.fileName())), Files.readAllBytes(bundle.resolve(key.fileName())));
		}
		assertArrayEquals(binding.serialize(), Files.readAllBytes(bundle.resolve(WorldFluvialBinding.FILE_NAME)));
		Path zip = zip("minimal.zip", zipEntries(binding, bundle));
		assertArrayEquals(binding.serialize(), requireZip(zip).serialize());
		assertThrows(IOException.class, () -> WorldFluvialBundleVerifier.requireZip(zip, SEED ^ (1L << 32), OVERWORLD, INPUT, SETTINGS));
		assertThrows(IOException.class, () -> WorldFluvialBundleVerifier.requireAbsent(zip));
		WorldFluvialBundleVerifier.requireAbsent(zip("ordinary.zip", Map.of("pack.mcmeta", new byte[0])));
		assertThrows(IOException.class, () -> WorldFluvialBundleExporter.export(fixture.pack(), fixture.store(), fixture.manifest()));
		assertTrue(Files.isDirectory(bundle));
	}

	@Test
	void zipRejectsMissingExtraDuplicateAndDamagedEntries() throws Exception {
		var fixture = fixture();
		var binding = WorldFluvialBundleExporter.export(fixture.pack(), fixture.store(), fixture.manifest());
		var entries = zipEntries(binding, fixture.pack().resolve(WorldFluvialBinding.BUNDLE_DIRECTORY));
		String raster = PREFIX + fixture.island().rasterKey().fileName();
		String vectors = PREFIX + fixture.island().vectorsKey().fileName();
		String bindingFile = PREFIX + WorldFluvialBinding.FILE_NAME;
		byte[] vectorBytes = entries.remove(vectors);
		assertThrows(IOException.class, () -> requireZip(zip("missing.zip", entries)));

		entries.put(vectors, vectorBytes);
		entries.put(PREFIX + "unexpected.zst", new byte[0]);
		assertThrows(IOException.class, () -> requireZip(zip("extra.zip", entries)));
		entries.remove(PREFIX + "unexpected.zst");
		entries.put(PREFIX + "other/", new byte[0]);
		assertThrows(IOException.class, () -> requireZip(zip("extra-directory.zip", entries)));
		entries.remove(PREFIX + "other/");

		entries.put(vectors, flip(vectorBytes, vectorBytes.length - 1));
		assertThrows(IOException.class, () -> requireZip(zip("corrupt-vector.zip", entries)));
		entries.put(vectors, vectorBytes);
		byte[] rasterBytes = entries.get(raster);
		entries.put(raster, flip(rasterBytes, 0));
		assertThrows(IOException.class, () -> requireZip(zip("corrupt-raster.zip", entries)));
		entries.put(raster, rasterBytes);

		// ZipOutputStream refuses duplicate names, so alter both headers of a same-length alias.
		String alias = PREFIX + "binding.bix";
		entries.put(alias, entries.get(bindingFile));
		Path duplicate = zip("duplicate.zip", entries);
		byte[] duplicateBytes = Files.readAllBytes(duplicate);
		replaceZipName(duplicateBytes, alias, bindingFile);
		Files.write(duplicate, duplicateBytes);
		assertTrue(assertThrows(IOException.class, () -> requireZip(duplicate)).getMessage().contains("duplicate"));
	}

	@Test
	void exporterFailsClosedForMissingCorruptAndSemanticallyUnrelatedArtifacts() throws Exception {
		var fixture = fixture();
		Path vectorsFile = fixture.store().directory().resolve(fixture.island().vectorsKey().fileName());
		byte[] vectors = Files.readAllBytes(vectorsFile);
		Files.delete(vectorsFile);
		expectNoPublishedBundle(fixture);
		Files.write(vectorsFile, flip(vectors, vectors.length - 1));
		expectNoPublishedBundle(fixture);
		assertTrue(Files.isRegularFile(vectorsFile));

		// Self-consistent envelope, but points to another raster.
		writeVectors(fixture, fixture.island().domainId(), INPUT);
		expectNoPublishedBundle(fixture);

		// A new outer envelope does not repair a mismatch of the declared raster lattice.
		Files.write(vectorsFile, vectors);
		writeRaster(fixture, OTHER_DOMAIN);
		expectNoPublishedBundle(fixture);
	}

	@Test
	void zipRejectsUnrelatedArtifactsWithValidEnvelopes() throws Exception {
		var fixture = fixture();
		var binding = WorldFluvialBundleExporter.export(fixture.pack(), fixture.store(), fixture.manifest());
		var entries = zipEntries(binding, fixture.pack().resolve(WorldFluvialBinding.BUNDLE_DIRECTORY));
		writeVectors(fixture, OTHER_DOMAIN, fixture.island().rasterFingerprint());
		String vectorName = fixture.island().vectorsKey().fileName();
		entries.put(PREFIX + vectorName, Files.readAllBytes(fixture.store().directory().resolve(vectorName)));
		assertTrue(assertThrows(IOException.class, () -> requireZip(zip("wrong-vector-domain.zip", entries))).getMessage().contains("do not match the raster"));
	}

	private Fixture fixture() throws IOException {
		var store = new HydrologyArtifactStore(this.temp.resolve("store"), ArtifactLimits.TEST, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		var manifest = manifest(0);
		store.write(manifest.key(), manifest,
			new WorldFluvialManifestSerializer.V3(manifest.key(), SEED, INPUT, SETTINGS));
		var fixture = new Fixture(store, this.temp.resolve("pack"), manifest);
		writeRaster(fixture, fixture.island().domainId());
		writeVectors(fixture, fixture.island().domainId(), fixture.island().rasterFingerprint());
		var unrelated = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, INPUT);
		store.write(unrelated, vectors(fixture.island().domainId(), fixture.island().rasterFingerprint()), new VectorsArtifactSerializer());
		return fixture;
	}

	private static WorldFluvialManifest.V3 manifest(int minX) {
		ArtifactFingerprint raster = HydrologyArtifactFingerprints.raster(SEED, INPUT, SETTINGS, DOMAIN, StoredFormFiles.PROD_ALGORITHM_VERSION,
			StoredFormFiles.STORED_FORM_VERSION, -32, 64, 16, 17, 17, STORED_FORM);
		var island = new IslandEntryV3(0, DOMAIN, raster, HydrologyArtifactFingerprints.vectors(raster, STORED_FORM), STORED_FORM,
			-32, 64, 17, 17, 16, minX, 65, 64, 128, true, new long[] { -1L, 0x100000001L });
		return WorldFluvialManifest.V3.create(SEED, INPUT, SETTINGS, new IslandEntryV3[] { island });
	}

	private static void writeRaster(Fixture fixture, String domain) throws IOException {
		var header = new RasterContainer.Header(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.PROD_ALGORITHM_VERSION,
			domain, -32, 64, 16, 17, 17, 63, List.of(new RasterContainer.ReadParameter("channelThreshold", 0.25)),
			192, 128, 2, 3, 1, 1, STORED_FORM, INPUT);
		fixture.store().writeRaster(fixture.island().rasterKey(), header, (tx, tz) -> null);
	}

	private static VectorsArtifactSerializer.Vectors vectors(String domain, ArtifactFingerprint raster) {
		return new VectorsArtifactSerializer.Vectors(domain, raster, List.of(new VectorsArtifactSerializer.NamedArray("start", new int[] { 0 })));
	}

	private static void writeVectors(Fixture fixture, String domain, ArtifactFingerprint raster) throws IOException {
		fixture.store().write(fixture.island().vectorsKey(), vectors(domain, raster), new VectorsArtifactSerializer(), CompressionCodec.DEFLATE);
	}

	private void expectNoPublishedBundle(Fixture fixture) throws IOException {
		assertThrows(IOException.class, () -> WorldFluvialBundleExporter.export(fixture.pack(), fixture.store(), fixture.manifest()));
		Path destination = fixture.pack().resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		assertFalse(Files.exists(destination));
		try (var children = Files.list(destination.getParent())) {
			assertEquals(0L, children.count());
		}
	}

	private static Map<String, byte[]> zipEntries(WorldFluvialBinding binding, Path bundle) throws IOException {
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("pack.mcmeta", new byte[0]);
		entries.put(PREFIX, new byte[0]);
		entries.put(PREFIX + WorldFluvialBinding.FILE_NAME, binding.serialize());
		for (var key : binding.artifactKeys()) entries.put(PREFIX + key.fileName(), Files.readAllBytes(bundle.resolve(key.fileName())));
		return entries;
	}

	private Path zip(String file, Map<String, byte[]> entries) throws IOException {
		Path zip = this.temp.resolve(file);
		try (var output = new ZipOutputStream(Files.newOutputStream(zip))) {
			for (var entry : entries.entrySet()) {
				output.putNextEntry(new ZipEntry(entry.getKey()));
				output.write(entry.getValue());
				output.closeEntry();
			}
		}
		return zip;
	}

	private static WorldFluvialBinding requireZip(Path zip) throws IOException {
		return WorldFluvialBundleVerifier.requireZip(zip, SEED, OVERWORLD, INPUT, SETTINGS,
			HydrologyArtifactCodecs.production(), ArtifactLimits.TEST);
	}

	private static void replaceZipName(byte[] zip, String from, String to) {
		byte[] original = from.getBytes(StandardCharsets.US_ASCII);
		byte[] replacement = to.getBytes(StandardCharsets.US_ASCII);
		assertEquals(original.length, replacement.length);
		int count = 0;
		for (int index = 0; index <= zip.length - original.length; index++) {
			if (Arrays.equals(zip, index, index + original.length, original, 0, original.length)) {
				System.arraycopy(replacement, 0, zip, index, replacement.length);
				count++;
			}
		}
		assertEquals(2, count);
	}

	private static byte[] sign(byte[] body) {
		byte[] encoded = Arrays.copyOf(body, body.length + SHA_BYTES);
		System.arraycopy(ArtifactFingerprint.hash(body).bytes(), 0, encoded, body.length, SHA_BYTES);
		return encoded;
	}

	private static byte[] flip(byte[] source, int index) {
		byte[] changed = source.clone();
		changed[index] ^= 1;
		return changed;
	}

	private record Fixture(HydrologyArtifactStore store, Path pack, WorldFluvialManifest.V3 manifest) {
		IslandEntryV3 island() { return this.manifest.island(0); }
	}
}
