package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.zip.CRC32C;
import java.util.zip.Deflater;
import java.util.zip.InflaterInputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.test.TestJvm;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.NamedArray;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.Vectors;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeStrata;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SharedReaderIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class StoredForm5c5dTest {
	private static final int SEAM = StoredForm.TILE * 8;
	private static final double JOIN_HEIGHT = 71.123456789;
	private static final int JOIN_Z = 18;
	private static final int RAW_NAN = 0x7fc0004b;
	private static final ArtifactLimits LIMITS = ArtifactLimits.PREVIEW;
	private static final List<String> READ_OPTIONS = List.of("bendAsymmetry", "lakeStrip", "riserWidth", "cliffBands",
		"layerThickness", "cliffSlope", "talusSlope");

	enum Profile { ABSENT, UNCHECKED, POPULATED }

	@Test
	void sparseOwnershipSurvivesStoredFormsWithAndWithoutExactColumns(@TempDir Path directory) throws Exception {
		var base = branchForm();
		var one = BlockFacts.EMPTY.withUnattachedRuns(1, sink -> sink.add(3, 4, 9));
		byte[] smallest = base.withBlockFacts(one).adaptiveFacts().encode();
		assertArrayEquals(ownershipPayload(-1, 1, 3, 4, 9), smallest);
		assertTrue(AdaptiveFacts.decode(smallest).blockFacts().unattachedAt(8, 3));

		var spans = BlockFacts.EMPTY.withUnattachedRuns(3, sink -> {
			sink.add(3, 4, 9);
			sink.add(3, 14, 15);
			sink.add(7, 1, 6);
		});
		var column = new BlockFacts.Column(12, 5, 2, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
			Round6Contracts.Material.BASE, 0, -1, false, -1, null, List.of());
		var withColumn = spans.withColumns(List.of(column));
		assertTrue(withColumn.ownershipOnly().columns().isEmpty());
		assertTrue(withColumn.ownershipOnly().unattachedAt(1, 7));
		var plain = base.withBlockFacts(BlockFacts.of(List.of(column))).adaptiveFacts().encode();
		var mixed = base.withBlockFacts(withColumn).adaptiveFacts().encode();
		assertEquals(1, ByteBuffer.wrap(plain).getInt(24));
		assertEquals(~1, ByteBuffer.wrap(mixed).getInt(24));
		assertArrayEquals(Arrays.copyOfRange(plain, 28, plain.length), Arrays.copyOfRange(mixed, 28, plain.length));
		assertFalse(AdaptiveFacts.decode(plain).blockFacts().unattachedAt(4, 3));

		var store = store(directory);
		var form = base.withBlockFacts(withColumn);
		var keys = write(store, form);
		try (var raster = store.openRaster(keys.raster())) {
			var eager = StoredFormFiles.read(store, LIMITS, keys.raster(), keys.vectors());
			var lazy = readLazy(store, keys, raster);
			for (var read : List.of(eager.blockFacts(), lazy.adaptiveFacts().blockFacts())) {
				assertEquals(new Bounds(1, 3, 15, 8), read.unattachedBounds());
				assertTrue(read.unattachedAt(8, 3));
				assertFalse(read.unattachedAt(9, 3));
				assertFalse(read.unattachedAt(4, 4));
				assertTrue(read.touchesUnattached(1, 4, 2, 8));
				assertFalse(read.touchesUnattached(9, 3, 14, 8));
				assertNull(read.column(8, 3));
				assertEquals(column, read.column(12, 5));
			}
		}
	}

	@Test
	void invalidUnattachedSectionsAndOutOfLatticeExtentsAreRejected() {
		for (int[] tail : new int[][] {
			{-1, 0}, {-1, Integer.MAX_VALUE, 0, 1, 2}, {-1, 2, 0, 1, 2},
			{-1, 1, 0, 2, 2}, {-1, 1, Integer.MAX_VALUE, 1, 2},
			{-1, 2, -1, -3, 1, -1, 1, 2}, {-1, 2, -1, -3, 1, -1, 0, 2}, {-1, 2, 2, 1, 3, 1, 1, 3}
		}) {
			assertThrows(IllegalArgumentException.class, () -> AdaptiveFacts.decode(ownershipPayload(tail)));
		}
		var base = branchForm();
		var out = AdaptiveFacts.decode(ownershipPayload(-1, 1, 8, -3, 1));
		assertTrue(out.blockFacts().unattachedAt(-3, 8));
		assertThrows(IllegalArgumentException.class, () -> base.withBlockFacts(out.blockFacts()));
	}

	private static byte[] ownershipPayload(int... tail) {
		var bytes = ByteBuffer.allocate((6 + tail.length) * Integer.BYTES);
		bytes.putInt(AdaptiveFacts.VERSION).position(6 * Integer.BYTES);
		for (int value : tail) bytes.putInt(value);
		return bytes.array();
	}

	@ParameterizedTest
	@EnumSource(Profile.class)
	void packedLayersAndLimitsSurviveBothReaders(Profile profile, @TempDir Path directory) throws Exception {
		var form = form(profile);
		var store = store(directory);
		var keys = write(store, form);
		try (var raster = store.openRaster(keys.raster())) {
			var eager = StoredFormFiles.read(store, LIMITS, keys.raster(), keys.vectors());
			var lazy = readLazy(store, keys, raster);
			var cache = new RasterTileCache(store.directory().resolve(keys.raster().fileName()), raster.index(), 2);
			assertEquals(ContentHash.of(form), ContentHash.of(eager));
			assertEquals(form.header.read.asMap(), lazy.header().read.asMap());
			for (var header : new StoredForm.Header[] {eager.header, lazy.header()}) {
				if (profile == Profile.ABSENT) {
					assertNull(header.terraceDrainage);
				} else {
					assertNotNull(header.terraceDrainage);
					if (profile == Profile.UNCHECKED) {
						assertNull(StoredFormCoreAccess.terraceKeys(header.terraceDrainage), "unchecked limits use the sentinel");
					} else {
						assertArrayEquals(new long[] {column(SEAM - 1, 48), column(SEAM, 48)},
							StoredFormCoreAccess.terraceKeys(header.terraceDrainage));
						assertArrayEquals(new byte[] {17, (byte) 254}, StoredFormCoreAccess.terraceStrengths(header.terraceDrainage));
					}
				}
			}
			for (var vectors : new ChannelVectors[] {eager.vectors, lazy.channels()}) {
				if (profile == Profile.ABSENT) {
					assertNull(vectors.kind);
					assertNull(vectors.parent);
					assertNull(vectors.age);
					assertNull(vectors.shoulder);
				} else {
					assertArrayEquals(new byte[] {0, 1, 2, 3, 4}, vectors.kind);
					assertArrayEquals(new int[] {-1, 0, 0, 0, 0}, vectors.parent);
					assertArrayEquals(new float[] {0f, .25f, .5f, .75f, 1f}, vectors.age);
					assertEquals(ChannelVectors.END_CLOSED, vectors.end[2]);
					assertEquals(RAW_NAN, Float.floatToRawIntBits(vectors.shoulder[0]));
					assertEquals(71.375f, vectors.shoulder[1]);
				}
			}
			for (int tx = 0; tx < 2; tx++) {
				var expected = form.tiles[tx];
				for (var tile : new StoredForm.Tile[] {eager.tiles[tx], cache.tile(tx, 0)}) {
					if (profile == Profile.ABSENT) {
						assertNull(tile.beltCorrection);
						assertNull(tile.support2);
						assertNull(tile.joins);
					} else {
						int at = index(tx, StoredForm.TILE, 6);
						assertEquals(-9, tile.beltCorrection[at], "belt on both sides of the seam");
						assertEquals(StoredForm.ENTRENCHED | 1, Byte.toUnsignedInt(tile.flags2[at]), "terrace and entrenched bits");
						assertArrayEquals(expected.support2, tile.support2, "support rebuilt over the whole apron");
						assertNotNull(tile.joins);
					}
				}
			}
			var expected = new FluvialReader(form.header, form.source(), form.vectors);
			var fromStore = new FluvialReader(eager.header, eager.source(), eager.vectors);
			var fromCache = new FluvialReader(lazy.header(), cache, lazy.channels());
			var sample = new BlockSample();
			if (profile == Profile.POPULATED) {
				fromCache.sample(SEAM, JOIN_Z, 70.0, sample);
				assertEquals(JOIN_HEIGHT, sample.height, "exact joined height in the east tile");
				assertTrue(sample.absolute);
			}
			for (int x = SEAM - 12; x <= SEAM + 12; x++) {
				for (int z = 16; z <= 92; z++) {
					byte[] serial = encoded(expected, x, z, 70.0);
					assertArrayEquals(serial, encoded(fromStore, x, z, 70.0));
					assertArrayEquals(serial, encoded(fromCache, x, z, 70.0));
				}
			}
		}
	}

	@Test
	void coldProductionCacheMatchesIndependentSerialDigests(@TempDir Path directory) throws Exception {
		var original = form(Profile.POPULATED);
		var store = store(directory);
		var keys = write(store, original);
		try (var raster = store.openRaster(keys.raster())) {
			var data = readLazy(store, keys, raster);
			var cache = new RasterTileCache(store.directory().resolve(keys.raster().fileName()), raster.index(), 2);
			var reader = new FluvialReader(data.header(), cache, data.channels());
			// Build the serial oracle from the original lab form and a separate reader. Digest in z,x order.
			var serial = new FluvialReader(original.header, original.source(), original.vectors);
			int edge = 8;
			int originX = SEAM - 32;
			int originZ = 12;
			int tilesX = 8, tilesZ = 11;
			float[][] heights = new float[tilesX * tilesZ][edge * edge];
			var pins = new ArrayList<SharedReaderIdentity.TileDigest>();
			var sample = new BlockSample();
			for (int tz = 0; tz < tilesZ; tz++) {
				for (int tx = 0; tx < tilesX; tx++) {
					float[] tile = heights[tz * tilesX + tx];
					var digest = MessageDigest.getInstance("SHA-256");
					var fields = ByteBuffer.allocate(102);
					for (int z = 0, row = 0; z < edge; z++) {
						for (int x = 0; x < edge; x++, row++) {
							int worldX = originX + tx * edge + x;
							int worldZ = originZ + tz * edge + z;
							tile[row] = 70f + (worldX % 7 - worldZ % 5) * .0625f;
							serial.sample(worldX, worldZ, tile[row], sample);
							fields.clear();
							Encoder.METHOD.invoke(null, fields, sample);
							digest.update(fields.array(), 0, fields.position());
						}
					}
					pins.add(new SharedReaderIdentity.TileDigest(tx, tz, edge * edge, HexFormat.of().formatHex(digest.digest())));
				}
			}
			var base = new SharedReaderIdentity.BaseGrid(originX, originZ, tilesX, tilesZ, edge,
				(x, z) -> heights[z * tilesX + x]);
			assertEquals(0, cache.loads());
			SharedReaderIdentity.verifyAgainstPins("5c5d-store-cache", reader, base, pins, System.out);
			assertEquals(2, cache.loads(), "each completed raster tile was published once");
		}
	}

	@Test
	void customGorgeProfileWithBandsOffSurvivesBothReaders(@TempDir Path directory) throws Exception {
		// The reader's side mode is frozen on class initialization. Never change it in the test worker.
		var command = TestJvm.command("legacy-gorge", 512, "-Drtf.fluvial.sideCut=legacy", "-cp",
			System.getProperty("java.class.path"), LegacyGorge.class.getName(), directory.toString());
		Path log = directory.resolve("legacy.log");
		Process child = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
		try {
			assertTrue(TestDeadlines.await(child, 2, TimeUnit.MINUTES), () -> TestDeadlines.processState(child));
			assertEquals(0, child.exitValue(), Files.readString(log));
		} finally {
			if (child.isAlive()) child.destroyForcibly();
		}
	}

	public static final class LegacyGorge {
		public static void main(String[] args) throws Exception {
			assertEquals("LEGACY", NativeStrata.Model.active().sideCut());
			checkGorge(Path.of(args[0]), true);
		}
	}

	@Test
	void sectionKeepsSingleReachGeometryAndRoundTripsGorgeParameters(@TempDir Path directory) throws Exception {
		assertEquals("SECTION", NativeStrata.Model.active().sideCut());
		checkGorge(directory, false);
	}

	private static void checkGorge(Path directory, boolean legacy) throws Exception {
		var original = gorgeForm();
		var custom = withRead(original, new ReadParameters().set("layerThickness", "40").set("cliffSlope", "8")
			.set("talusSlope", "1.4"));
		var baseline = reader(original);
		var expected = reader(custom);
		var store = store(directory);
		var keys = write(store, custom);
		assertNotEquals(ContentHash.of(original), keys.storedFormHash().value());
		var options = expectedReadMap(Map.of("layerThickness", 40.0, "cliffSlope", 8.0, "talusSlope", 1.4));
		try (var raster = store.openRaster(keys.raster())) {
			assertRasterReadMap(raster.header(), options);
			var eager = StoredFormFiles.read(store, LIMITS, keys.raster(), keys.vectors());
			var lazy = readLazy(store, keys, raster);
			var cache = new RasterTileCache(store.directory().resolve(keys.raster().fileName()), raster.index(), 1);
			var eagerReader = reader(eager);
			var lazyReader = new FluvialReader(lazy.header(), cache, lazy.channels());
			assertEquals(options, eager.header.read.asMap());
			assertEquals(options, lazy.header().read.asMap());
			int dryWalls = 0, changedDryWalls = 0;
			var old = new BlockSample();
			var wall = new BlockSample();
			for (int z = 507; z <= 531; z++) {
				baseline.sample(400, z, 300, old);
				expected.sample(400, z, 300, wall);
				if (wall.entrenched == 0 && wall.sideCut > 0 && Double.isNaN(wall.water)) {
					dryWalls++;
					if (wall.height != old.height) changedDryWalls++;
				}
				if (!legacy) {
					// The reverse bound cannot bind above this single reach's own shoulder.
					assertEquals(Double.doubleToRawLongBits(old.height), Double.doubleToRawLongBits(wall.height));
					assertEquals(Double.doubleToRawLongBits(old.sideCut), Double.doubleToRawLongBits(wall.sideCut));
				}
				byte[] serial = encoded(expected, 400, z, 300);
				assertArrayEquals(serial, encoded(eagerReader, 400, z, 300), "eager gorge profile at z=" + z);
				assertArrayEquals(serial, encoded(lazyReader, 400, z, 300), "lazy gorge profile at z=" + z);
			}
			assertTrue(dryWalls > 0, "the read must cross a cut dry gorge wall");
			if (legacy) assertTrue(changedDryWalls > 0, "fixture must distinguish the custom dry gorge wall from the default");
		}
	}

	@Test
	void equalReadValuesWithDifferentOptionNamesHaveDistinctArtifactKeys(@TempDir Path directory) throws Exception {
		var store = store(directory);
		var base = form(Profile.ABSENT);
		var hashes = new HashSet<ArtifactFingerprint>();
		var rasterKeys = new HashSet<ArtifactKey>();
		var vectorKeys = new HashSet<ArtifactKey>();
		// Disable side profiles so each pair differs only in the option name, with no implicit band parameters.
		for (var options : List.of(Map.<String, Double>of(), Map.of("bendAsymmetry", 1.0), Map.of("lakeStrip", 1.0),
			Map.of("riserWidth", 1.0), Map.of("cliffBands", 1.0))) {
			var read = new ReadParameters().set("sideReach", "0");
			options.forEach((name, value) -> read.set(name, value.toString()));
			var original = withRead(base, read);
			var keys = write(store, original);
			var expected = expectedReadMap(options);
			expected.put("sideReach", 0.0);
			assertTrue(hashes.add(keys.storedFormHash()), "duplicate content hash for " + options);
			assertTrue(rasterKeys.add(keys.raster()), "duplicate raster key for " + options);
			assertTrue(vectorKeys.add(keys.vectors()), "duplicate vectors key for " + options);
			try (var raster = store.openRaster(keys.raster())) {
				assertRasterReadMap(raster.header(), expected);
				assertEquals(keys.storedFormHash(), raster.header().storedFormHash());
				var eager = StoredFormFiles.read(store, LIMITS, keys.raster(), keys.vectors());
				var lazy = readLazy(store, keys, raster);
				assertEquals(expected, eager.header.read.asMap());
				assertEquals(expected, lazy.header().read.asMap());
				assertEquals(keys.storedFormHash().value(), ContentHash.of(eager));
			}
		}
	}

	@Test
	void vectorWireRequiresOpenBranchAtStoredParentVertexAndLevel(@TempDir Path directory) throws Exception {
		var form = branchForm();
		var store = store(directory);
		var keys = write(store, form);
		var codec = new VectorsArtifactSerializer();
		var wire = store.readRequired(keys.vectors(), codec);
		try (var raster = store.openRaster(keys.raster())) {
			var eager = StoredFormFiles.read(store, LIMITS, keys.raster(), keys.vectors());
			var lazy = readLazy(store, keys, raster);
			for (var vectors : new ChannelVectors[] {eager.vectors, lazy.channels()}) {
				assertEquals(ChannelVectors.KIND_OPEN_BRANCH, vectors.kind[1]);
				assertEquals(ChannelVectors.END_JOIN, vectors.end[1]);
				assertEquals(0, vectors.receiving[1]);
				assertEquals(20f, vectors.x[4]);
				assertEquals(10f, vectors.z[4]);
				assertEquals(24f, vectors.water[4]);
			}
			float[] unstoredX = form.vectors.x.clone();
			unstoredX[4] = 15; // On the parent's segment, at the same level as the valid join.
			float[] wrongZ = form.vectors.z.clone();
			wrongZ[4] = 11;
			float[] wrongLevel = form.vectors.water.clone();
			wrongLevel[3] = wrongLevel[4] = 23; // Still one level throughout the branch.
			for (var invalid : List.of(new NamedArray("x", unstoredX), new NamedArray("z", wrongZ),
				new NamedArray("water", wrongLevel))) {
				writeVectorColumn(store, keys, codec, wire, invalid);
				assertVectorDecodeRejected(store, keys, raster, "open branch endpoint 1");
			}
		}
	}

	@Test
	void vectorWireRefusesInvalidActiveEnds(@TempDir Path directory) throws Exception {
		var form = gorgeForm(); // The active-end rule also applies without optional relict metadata.
		var store = store(directory);
		var keys = write(store, form);
		var codec = new VectorsArtifactSerializer();
		var wire = store.readRequired(keys.vectors(), codec);
		try (var raster = store.openRaster(keys.raster())) {
			var eager = StoredFormFiles.read(store, LIMITS, keys.raster(), keys.vectors());
			assertEquals(ChannelVectors.END_OCEAN, eager.vectors.end[0]);
			assertEquals(ChannelVectors.END_OCEAN, readLazy(store, keys, raster).channels().end[0]);
			for (byte end : new byte[] {ChannelVectors.END_CLOSED, -1}) {
				byte[] invalid = form.vectors.end.clone();
				invalid[0] = end;
				writeVectorColumn(store, keys, codec, wire, new NamedArray("end", invalid));
				assertVectorDecodeRejected(store, keys, raster, "active end 0");
			}
		}
	}

	@Test
	void validEnvelopesWithUnsortedJoinKeysAreCorrupt(@TempDir Path directory) throws Exception {
		var store = store(directory);
		var keys = write(store, form(Profile.POPULATED));
		rewriteLastJoinFrame(store, keys, raw -> {
			var rows = ByteBuffer.wrap(raw);
			int first = raw.length - 2 * (Long.BYTES + Double.BYTES);
			assertEquals(2, rows.getInt(first - Integer.BYTES));
			assertEquals(column(SEAM, JOIN_Z), rows.getLong(first));
			rows.putLong(first, column(SEAM + 4, JOIN_Z));
			rows.putLong(first + Long.BYTES + Double.BYTES, column(SEAM, JOIN_Z));
			return raw;
		});
		assertLastRasterTileRejected(store, keys, "sorted, unique");
	}

	@Test
	void validRasterEnvelopeWithPresentEmptyJoinIsCorrupt(@TempDir Path directory) throws Exception {
		var store = store(directory);
		var keys = write(store, form(Profile.POPULATED));
		rewriteLastJoinFrame(store, keys, raw -> {
			int count = raw.length - 2 * (Long.BYTES + Double.BYTES) - Integer.BYTES;
			var rows = ByteBuffer.wrap(raw);
			assertEquals(2, rows.getInt(count));
			// Preserve the present bit and emit a complete DEFLATE frame with no join rows.
			rows.putInt(count, 0);
			return Arrays.copyOf(raw, count + Integer.BYTES);
		});
		assertLastRasterTileRejected(store, keys, "Raster joined-column count exceeds the tile bounds");
	}

	private static void rewriteLastJoinFrame(HydrologyArtifactStore store, StoredFormFiles.Written keys,
		UnaryOperator<byte[]> rewrite) throws Exception {
		Path path = store.directory().resolve(keys.raster().fileName());
		var codecs = HydrologyArtifactCodecs.production();
		byte[] payload = ArtifactEnvelope.decode(Files.readAllBytes(path), keys.raster(), codecs, LIMITS);
		RasterContainer.TileMetadata last;
		int lastIndex;
		try (var raster = store.openRaster(keys.raster())) {
			last = raster.tileMetadata(1, 0);
			lastIndex = Math.toIntExact(raster.tileMetadata(0, 0).offset()) - (Long.BYTES + 2 * Integer.BYTES + Short.BYTES);
		}
		int offset = Math.toIntExact(last.offset());
		byte[] raw;
		try (var frame = new InflaterInputStream(new ByteArrayInputStream(payload, offset, last.length()))) {
			raw = frame.readAllBytes();
		}
		byte[] blob = new DeflateArtifactCompression(Deflater.BEST_SPEED).compress(rewrite.apply(raw), LIMITS);
		payload = Arrays.copyOf(payload, offset + blob.length);
		System.arraycopy(blob, 0, payload, offset, blob.length);
		var crc = new CRC32C();
		crc.update(blob);
		ByteBuffer.wrap(payload).putInt(lastIndex + Long.BYTES, blob.length)
			.putInt(lastIndex + Long.BYTES + Integer.BYTES, (int) crc.getValue());
		Files.write(path, ArtifactEnvelope.encode(keys.raster(), payload, codecs.require(CompressionCodec.NONE), LIMITS));
	}

	private static void assertLastRasterTileRejected(HydrologyArtifactStore store, StoredFormFiles.Written keys,
		String message) throws Exception {
		var eager = assertThrows(ArtifactRejectedException.class,
			() -> StoredFormFiles.read(store, LIMITS, keys.raster(), keys.vectors()));
		assertTrue(eager.getMessage().contains(message), eager.getMessage());
		try (var raster = store.openRaster(keys.raster())) {
			Path path = store.directory().resolve(keys.raster().fileName());
			var cache = new RasterTileCache(path, raster.index(), 2);
			var lazy = assertThrows(RasterTileCache.TileUnavailableException.class, () -> cache.tile(1, 0));
			assertEquals(eager.getMessage(), lazy.getCause().getMessage());
			assertEquals(0, cache.resident());
		}
	}

	private static void writeVectorColumn(HydrologyArtifactStore store, StoredFormFiles.Written keys,
		VectorsArtifactSerializer codec, Vectors wire, NamedArray replacement) throws Exception {
		var arrays = wire.arrays().stream().map(a -> a.name().equals(replacement.name()) ? replacement : a).toList();
		store.write(keys.vectors(), new Vectors(wire.domainId(), wire.rasterFingerprint(), arrays), codec, CompressionCodec.DEFLATE);
	}

	private static void assertVectorDecodeRejected(HydrologyArtifactStore store, StoredFormFiles.Written keys,
		RasterContainer raster, String reason) {
		var eager = assertThrows(RequiredArtifactException.class,
			() -> StoredFormFiles.read(store, LIMITS, keys.raster(), keys.vectors()));
		var lazy = assertThrows(RequiredArtifactException.class, () -> readLazy(store, keys, raster));
		for (var failure : List.of(eager, lazy)) {
			assertEquals("Invalid fluvial vector arrays", failure.getMessage());
			assertEquals(reason, assertInstanceOf(IllegalArgumentException.class, failure.getCause()).getMessage());
		}
	}

	private static StoredFormFiles.ReaderData readLazy(HydrologyArtifactStore store, StoredFormFiles.Written keys,
		RasterContainer raster) throws Exception {
		return StoredFormFiles.readReaderData(store, keys.raster(), keys.vectors(), raster.header(),
			StoredFormFiles.readHeader(raster.header()));
	}

	private static Map<String, Object> expectedReadMap(Map<String, Double> options) {
		var read = new LinkedHashMap<>(new ReadParameters().asMap());
		READ_OPTIONS.forEach(read::remove);
		read.putAll(options);
		return read;
	}

	private static void assertRasterReadMap(RasterContainer.Header header, Map<String, Object> expected) {
		var read = new LinkedHashMap<String, Object>();
		header.readParameters().forEach(parameter -> read.put(parameter.name(), parameter.value()));
		assertEquals(expected, read);
	}

	private static HydrologyArtifactStore store(Path directory) throws Exception {
		return new HydrologyArtifactStore(directory, LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
	}

	private static StoredFormFiles.Written write(HydrologyArtifactStore store, StoredForm form) throws Exception {
		return StoredFormFiles.write(store, 42L, ArtifactFingerprint.hashUtf8("5c5d input"),
			ArtifactFingerprint.hashUtf8("5c5d settings"), "5".repeat(32), 256, ArtifactFingerprint.hashUtf8("5c5d sample"), form);
	}

	private static StoredForm gorgeForm() {
		var header = new StoredForm.Header(0, 0, 8, 128, 128, 40, new ReadParameters());
		int cells = indexCells(header.width, header.spacing);
		int[] offsets = new int[cells * cells + 1];
		for (int cz = 0; cz < cells; cz++) {
			for (int cx = 0; cx < cells; cx++) {
				int i = cz * cells + cx;
				// One straight reach plus the adjacent cells used by the dry wall and water queries.
				offsets[i + 1] = offsets[i] + (cx >= 10 && cx <= 14 && cz >= 14 && cz <= 16 ? 1 : 0);
			}
		}
		var line = ChannelVectors.of(new int[] {0, 2}, new float[] {376, 424}, new float[] {500, 500},
			new float[] {98, 98}, new float[] {2, 2}, new float[] {12, 12}, new int[] {1}, new int[] {-1},
			new byte[] {ChannelVectors.END_OCEAN}, new float[0], new int[0], 0, 0, cells, cells, offsets,
			new int[offsets[offsets.length - 1]]);
		return new StoredForm(header, new StoredForm.Tile[] {ownedTile()},
			StoredFormCoreAccess.withShoulder(line, new float[] {250, 250})).withCurrentVersion();
	}

	private static StoredForm branchForm() {
		var header = new StoredForm.Header(0, 0, 1, 32, 32, 0, new ReadParameters());
		var branch = ChannelVectors.of(new int[] {0, 3, 5}, new float[] {10, 20, 30, 15, 20},
			new float[] {10, 10, 10, 20, 10}, new float[] {25, 24, 23, 24, 24}, new float[] {2, 2, 2, 2, 2},
			new float[] {4, 4, 4, 4, 4}, new int[] {1, 1}, new int[] {-1, 0},
			new byte[] {ChannelVectors.END_OCEAN, ChannelVectors.END_JOIN},
			new byte[] {ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_OPEN_BRANCH}, new int[] {-1, 0}, new float[] {0, .25f},
			new float[0], new int[0], 0, 0, 2, 2, new int[] {0, 3, 3, 3, 3}, new int[] {0, 1, 3});
		return new StoredForm(header, new StoredForm.Tile[] {ownedTile()}, branch).withCurrentVersion();
	}

	private static StoredForm.Tile ownedTile() {
		int size = StoredForm.EDGE * StoredForm.EDGE;
		var flags = new byte[size];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		return new StoredForm.Tile(0, 0, new short[size], null, flags, null);
	}

	private static StoredForm withRead(StoredForm form, ReadParameters read) {
		var h = form.header;
		var header = new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
		return new StoredForm(StoredFormCoreAccess.withTerrace(header, h.terraceDrainage), form.tiles, form.vectors, form.captures);
	}

	private static FluvialReader reader(StoredForm form) {
		return new FluvialReader(form.header, form.source(), form.vectors);
	}

	private static StoredForm form(Profile profile) {
		var read = new ReadParameters();
		boolean packed = profile != Profile.ABSENT;
		if (packed) read.set("bendAsymmetry", "1").set("lakeStrip", "2").set("riserWidth", "4")
			.set("cliffBands", "1").set("layerThickness", "7").set("cliffSlope", "4.25").set("talusSlope", "0.75");
		var plain = new StoredForm.Header(0, 0, 8, StoredForm.TILE + 4, 18, 62, read);
		var header = switch (profile) {
			case ABSENT -> plain;
			case UNCHECKED -> StoredFormCoreAccess.withTerrace(plain, StoredFormCoreAccess.terrace(null, null));
			case POPULATED -> StoredFormCoreAccess.withTerrace(plain, StoredFormCoreAccess.terrace(
				new long[] {column(SEAM - 1, 48), column(SEAM, 48)}, new byte[] {17, (byte) 254}));
		};
		var tiles = new StoredForm.Tile[2];
		int size = StoredForm.EDGE * StoredForm.EDGE;
		for (int tx = 0; tx < tiles.length; tx++) {
			var flags = new byte[size];
			Arrays.fill(flags, (byte) StoredForm.OWNED);
			short[] floor = packed ? new short[size] : null;
			byte[] flags2 = packed ? new byte[size] : null;
			short[] belt = packed ? new short[size] : null;
			if (packed) {
				Arrays.fill(floor, (short) (73 / StoredForm.Z_QUANTUM));
				int at = index(tx, StoredForm.TILE, 6);
				flags2[at] = (byte) (StoredForm.ENTRENCHED | 1);
				flags2[at + 1] = 2;
				belt[at] = -9;
				belt[at + 1] = 13;
			}
			var tile = new StoredForm.Tile(tx, 0, new short[size], floor, flags, null, null, null, flags2, null, belt);
			if (packed) {
				var joins = tx == 0
					? new RasterContainer.JoinedColumns(new long[] {column(SEAM - 1, JOIN_Z)}, new double[] {JOIN_HEIGHT - 0.25})
					: new RasterContainer.JoinedColumns(new long[] {column(SEAM, JOIN_Z), column(SEAM + 4, JOIN_Z)},
						new double[] {JOIN_HEIGHT, JOIN_HEIGHT + 0.25});
				tile = StoredFormCoreAccess.withJoins(tile, joins);
			}
			tiles[tx] = tile;
		}
		return new StoredForm(header, tiles, vectors(header, packed)).withCurrentVersion();
	}

	private static ChannelVectors vectors(StoredForm.Header header, boolean packed) {
		int nx = indexCells(header.width, header.spacing);
		int nz = indexCells(header.height, header.spacing);
		int[] offsets = new int[nx * nz + 1];
		if (!packed) {
			return ChannelVectors.of(new int[] {0}, new float[0], new float[0], new float[0], new float[0], new float[0],
				new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, nx, nz, offsets, new int[0]);
		}
		int[] segments = new int[nx * nz * 5];
		for (int i = 0; i < offsets.length; i++) offsets[i] = i * 5;
		for (int i = 0; i < segments.length; i++) segments[i] = (i % 5) * 2;
		var vectors = ChannelVectors.of(new int[] {0, 2, 4, 6, 8, 10},
			new float[] {1007, 1050, 1010, 1007, 1000, 1030, 989, 1010, 1040, 1051},
			new float[] {48, 48, 70, 48, 90, 90, 34, 34, 75, 75},
			new float[] {67, 67, 67, 67, 68, 68, 69, 69, 68, 68},
			new float[] {2, 2, 1, 1, 1, 1, .5f, .5f, 0, 0},
			new float[] {8, 8, 5, 5, 6, 6, 4, 4, 3, 3},
			new int[] {1, 1, 1, 1, 1}, new int[] {-1, 0, -1, -1, -1},
			new byte[] {ChannelVectors.END_OCEAN, ChannelVectors.END_JOIN, ChannelVectors.END_CLOSED, ChannelVectors.END_CLOSED,
				ChannelVectors.END_CLOSED}, new byte[] {0, 1, 2, 3, 4}, new int[] {-1, 0, 0, 0, 0}, new float[] {0, .25f, .5f, .75f, 1},
			new float[0], new int[0], 0, 0, nx, nz, offsets, segments);
		float[] shoulders = new float[10];
		Arrays.fill(shoulders, Float.NaN);
		shoulders[0] = Float.intBitsToFloat(RAW_NAN);
		shoulders[1] = 71.375f;
		return StoredFormCoreAccess.withShoulder(vectors, shoulders);
	}

	private static int indexCells(int nodes, double spacing) {
		return (int) Math.ceil((nodes - 1) * spacing / ChannelVectors.INDEX_CELL) + 1;
	}

	private static int index(int tile, int x, int z) {
		return (z + StoredForm.APRON_LO) * StoredForm.EDGE + x - tile * StoredForm.TILE + StoredForm.APRON_LO;
	}

	private static long column(int x, int z) {
		return ((long) z << 32) | (x & 0xffffffffL);
	}

	private static byte[] encoded(FluvialReader reader, int x, int z, double base) throws Exception {
		var sample = new BlockSample();
		reader.sample(x, z, base, sample);
		var bytes = ByteBuffer.allocate(102);
		Encoder.METHOD.invoke(null, bytes, sample);
		return bytes.array();
	}

	private static class Encoder {
		static final java.lang.reflect.Method METHOD;

		static {
			try {
				METHOD = SharedReaderIdentity.class.getDeclaredMethod("encode", ByteBuffer.class, BlockSample.class);
				METHOD.setAccessible(true);
			} catch (ReflectiveOperationException failure) {
				throw new ExceptionInInitializerError(failure);
			}
		}
	}
}
