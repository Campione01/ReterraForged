package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleBinaryOperator;
import java.util.regex.Pattern;
import java.util.zip.CRC32C;
import java.util.zip.Deflater;
import java.util.zip.InflaterInputStream;

import javax.lang.model.element.Modifier;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PreparedLandmass;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredLandmassException;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SyntheticIsland;

class StoredFormFilesTest {
	private static final String ISLAND = "ad358fa2ab2603161fb426eae7df265a2140c912ed9275c5c59d6cf86bec049d";
	private static final String CUT = "fecfa7aa17d89b9d71eb6d3adfaeafd7b10973551816969a9a8c25ce5c8ba253";

	@Test
	@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
	void frozenIslandRoundTripsAndSamplesMatch(@TempDir Path directory) throws Exception {
		verify(directory, new SyntheticIsland(7, 63, 3072, 3072, 2700), ISLAND, true);
	}

	// Review m2, K03: the reader runs the read parameters its raster header names, not the class defaults.
	@Test
	void theRasterHeaderGivesBackTheReadParametersItWasWrittenWith() throws IOException {
		var read = new ReadParameters();
		for (var entry : new ReadParameters().asMap().entrySet()) {
			read.set(entry.getKey(), Double.toString(((Number) entry.getValue()).doubleValue() * 1.5 + 0.125));
		}
		var header = new StoredForm.Header(StoredForm.VERSION, -512.0, 256.0, 8.0, 300, 200, 62.0, read);
		var raster = StoredFormFiles.rasterHeader("0123456789abcdef0123456789abcdef", 384, ArtifactFingerprint.hashUtf8("input"), header,
			ArtifactFingerprint.hashUtf8("stored form"));
		var restored = StoredFormFiles.readHeader(raster);
		assertEquals(read.asMap(), restored.read.asMap());
		assertNotEquals(new ReadParameters().asMap(), restored.read.asMap());
	}

	@Test
	@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
	void frozenCutLandmassRoundTripsAndSamplesMatch(@TempDir Path directory) throws Exception {
		verify(directory, new SyntheticIsland(11, 63, 400, 3072, 2700), CUT, false);
	}


	@Test
	void sedimentLayersCrossTileApronsAndSurviveBothReaders(@TempDir Path directory) throws Exception {
		var original = tileForm(true, false);
		var store = codecStore(directory);
		var keys = writeFixture(store, original);
		try (var raster = store.openRaster(keys.raster())) {
			int eastApron = apronIndex(0, StoredForm.TILE, 6);
			int westInterior = apronIndex(1, StoredForm.TILE, 6);
			var west = raster.readTile(0, 0);
			var east = raster.readTile(1, 0);
			assertEquals(203, Byte.toUnsignedInt(west.alluvium()[eastApron]), "unsigned cover on the east apron");
			assertEquals(west.alluvium()[eastApron], east.alluvium()[westInterior]);
			assertEquals(StoredForm.DEPOSIT | StoredForm.RAISED, west.flags2()[eastApron]);
			assertEquals(west.flags2()[eastApron], east.flags2()[westInterior]);
			assertEquals(3.1875f, west.landLaid()[eastApron], "exact laid sediment on the east apron");
			assertEquals(west.landLaid()[eastApron], east.landLaid()[westInterior]);
			assertNotNull(west.zFinal(), "an apron-only deposit needs elevations");
			assertEquals(RasterContainer.HAS_FLOOR, raster.tileMetadata(0, 0).flags() & RasterContainer.HAS_FLOOR);

			var decoded = StoredFormFiles.read(store, raster, keys.raster(), keys.vectors(), () -> false);
			assertEquals(ContentHash.of(original), ContentHash.of(decoded));
			assertEquals(keys.storedFormHash().value(), ContentHash.of(decoded));
			var cache = new RasterTileCache(store.directory().resolve(keys.raster().fileName()), raster.index(), 2);
			var cached = new FluvialReader(decoded.header, cache, StoredFormFiles.readVectors(store, keys.raster(), keys.vectors(), raster.header()));
			var eager = new FluvialReader(decoded.header, decoded.source(), decoded.vectors);
			var originalReader = new FluvialReader(original.header, original.source(), original.vectors);
			assertEquals(0, cache.loads());
			var expected = new BlockSample();
			var actual = new BlockSample();
			int[] coverage = new int[4];
			int boundary = 8 * StoredForm.TILE;
			for (int x = boundary - 16; x <= boundary + 16; x++) {
				compareAt(originalReader, eager, (a, b) -> 70, expected, actual, coverage, x, 48);
				compareAt(eager, cached, (a, b) -> 70, expected, actual, coverage, x, 48);
			}
			cached.sample(boundary, 48, 70, actual);
			assertEquals(50.75, actual.alluvium);
			assertEquals(BlockSample.DEPOSIT, actual.landform);
			assertEquals(2, cache.loads());
			assertArrayEquals(east.flags2(), cache.tile(1, 0).flags2);
			assertArrayEquals(original.tiles[0].landLaid, decoded.tiles[0].landLaid, "eager laid apron");
			assertArrayEquals(original.tiles[1].landLaid, decoded.tiles[1].landLaid, "eager laid interior");
			assertArrayEquals(west.landLaid(), cache.tile(0, 0).landLaid, "lazy laid apron");
			assertArrayEquals(east.landLaid(), cache.tile(1, 0).landLaid, "lazy laid interior");

			var tiles = original.tiles.clone();
			var before = tiles[1];
			float[] changed = before.landLaid.clone();
			changed[westInterior] = Math.nextUp(changed[westInterior]);
			tiles[1] = new StoredForm.Tile(1, 0, before.dz, before.zFinal, before.flags, before.lake, before.rock,
				before.alluvium, before.flags2, changed);
			var changedForm = new StoredForm(original.header, tiles, original.vectors, original.captures);
			assertNotEquals(ContentHash.of(original), ContentHash.of(changedForm), "one laid float bit changes the hash");
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void damagedFloatLaidLayerIsCorrupt(boolean truncated, @TempDir Path directory) throws Exception {
		var original = tileForm(true, false);
		var identity = new FluvialRepository.Identity(42L, ArtifactFingerprint.hashUtf8("laid input"),
			ArtifactFingerprint.hashUtf8("laid settings"), 256, original.header.seaLevel);
		String domainId = "1".repeat(32);
		int nodeBudget = original.header.width * original.header.height;
		var creation = LandmassStore.create(directory, identity, nodeBudget);
		var store = creation.artifacts();
		var keys = StoredFormFiles.write(store, identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint(),
			domainId, identity.unitsPerNormalized(), ArtifactFingerprint.hashUtf8("laid provenance"), original);

		Path path = store.directory().resolve(keys.raster().fileName());
		var codecs = HydrologyArtifactCodecs.production();
		var limits = ArtifactLimits.PREVIEW;
		byte[] payload = ArtifactEnvelope.decode(Files.readAllBytes(path), keys.raster(), codecs, limits);
		RasterContainer.TileMetadata last;
		int lastIndex;
		try (var raster = store.openRaster(keys.raster())) {
			last = raster.tileMetadata(1, 0);
			// Two index entries directly precede tile (0,0); the second has the damaged tile's length and CRC.
			lastIndex = Math.toIntExact(raster.tileMetadata(0, 0).offset()) - (Long.BYTES + 2 * Integer.BYTES + Short.BYTES);
		}
		int offset = Math.toIntExact(last.offset());
		byte[] raw;
		try (var frame = new InflaterInputStream(new ByteArrayInputStream(payload, offset, last.length()))) {
			raw = frame.readAllBytes();
		}
		int floatStart = raw.length - StoredForm.EDGE * StoredForm.EDGE * Float.BYTES;
		int sample = floatStart + apronIndex(1, StoredForm.TILE, 6) * Float.BYTES;
		assertEquals(3.1875f, ByteBuffer.wrap(raw).getFloat(sample), "IEEE-754 float in the last layer");
		if (truncated) {
			raw = Arrays.copyOf(raw, raw.length - Float.BYTES);
		}
		byte[] blob = new DeflateArtifactCompression(Deflater.BEST_SPEED).compress(raw, limits);
		if (!truncated) {
			blob[0] = 0; // Break the zlib header, leaving the tile checksum and outer envelope to be rebuilt below.
		}
		payload = Arrays.copyOf(payload, offset + blob.length);
		System.arraycopy(blob, 0, payload, offset, blob.length);
		var index = ByteBuffer.wrap(payload);
		index.putInt(lastIndex + Long.BYTES, blob.length);
		var crc = new CRC32C();
		crc.update(blob);
		index.putInt(lastIndex + Long.BYTES + Integer.BYTES, (int) crc.getValue());
		Files.write(path, ArtifactEnvelope.encode(keys.raster(), payload, codecs.require(CompressionCodec.NONE), limits));
		String expected = truncated ? "inflated length" : "DEFLATE frame is invalid";

		var eager = assertThrows(ArtifactRejectedException.class,
			() -> StoredFormFiles.read(store, limits, keys.raster(), keys.vectors()));
		assertTrue(eager.getMessage().contains(expected), eager.getMessage());
		try (var raster = store.openRaster(keys.raster())) {
			var cache = new RasterTileCache(path, raster.index(), 1);
			var lazy = assertThrows(RasterTileCache.TileUnavailableException.class, () -> cache.tile(1, 0));
			assertEquals(eager.getMessage(), assertInstanceOf(ArtifactRejectedException.class, lazy.getCause()).getMessage());
			assertEquals(0, cache.loads());
			assertEquals(0, cache.resident());
		}

		creation.finish();
		var world = LandmassStore.open(directory, identity, message -> {});
		var details = new PreparedLandmass.Details(domainId, nodeBudget, true, new long[0], CoarseLand.of(16, new long[] {0L}));
		var failure = assertThrows(StoredLandmassException.class, () -> world.adopt(details));
		assertEquals(StoredLandmassException.Reason.CORRUPT, failure.reason());
		assertEquals(eager.getMessage(), assertInstanceOf(ArtifactRejectedException.class, failure.getCause()).getMessage());
	}

	@Test
	void absentLayersAndCapturesRemainAbsent(@TempDir Path directory) throws Exception {
		var original = tileForm(false, false);
		original.tiles[1] = null;
		var store = codecStore(directory);
		var keys = writeFixture(store, original);
		var decoded = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, keys.raster(), keys.vectors());
		assertEquals(ContentHash.of(original), ContentHash.of(decoded));
		assertNull(decoded.captures);
		assertNull(decoded.tiles[1]);
		var tile = decoded.tiles[0];
		assertNull(tile.alluvium);
		assertNull(tile.flags2);
		assertNull(tile.landLaid);
		assertNull(tile.support2);

		try (var raster = store.openRaster(keys.raster())) {
			var cache = new RasterTileCache(store.directory().resolve(keys.raster().fileName()), raster.index(), 1);
			assertNull(cache.tile(1, 0));
			assertEquals(0, cache.loads());
			var cached = cache.tile(0, 0);
			assertNull(cached.alluvium);
			assertNull(cached.flags2);
			assertNull(cached.landLaid);
		}
	}

	@Test
	void corridorBitSurvivesWithoutSediment(@TempDir Path directory) throws Exception {
		var original = tileForm(false, true);
		var store = codecStore(directory);
		var keys = writeFixture(store, original);
		try (var raster = store.openRaster(keys.raster())) {
			for (int tx = 0; tx < 2; tx++) {
				var raw = raster.readTile(tx, 0);
				var decoded = StoredFormFiles.readTile(raster, tx, 0);
				int at = apronIndex(tx, StoredForm.TILE, 6);
				assertEquals(StoredForm.CORRIDOR, raw.flags2()[at], "corridor bit in the persisted flags");
				assertEquals(StoredForm.CORRIDOR, decoded.flags2[at], "corridor bit in the reader's tile");
				assertNull(decoded.alluvium);
				assertNull(decoded.landLaid);
			}
		}
	}

	@Test
	void captureTableRoundTripsInBothWriters(@TempDir Path directory) throws Exception {
		var original = captureForm();
		var store = codecStore(directory);
		var keys = writeFixture(store, original);
		Path vectorsPath = store.directory().resolve(keys.vectors().fileName());
		Path published = directory.resolve("published");
		try (var file = FileChannel.open(published, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			StoredFormFiles.writeVectorsFile(file, keys, "1".repeat(32), original, HydrologyArtifactCodecs.production(), ArtifactLimits.PREVIEW,
				HydrologyParallelism.direct());
		}
		assertArrayEquals(Files.readAllBytes(vectorsPath), Files.readAllBytes(published), "world publisher and preview writer encode the same captures");
		var decoded = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, keys.raster(), keys.vectors());
		assertNotNull(decoded.captures);
		assertArrayEquals(new int[] {20, 25}, decoded.captures.step);
		assertArrayEquals(new int[] {944, 949}, decoded.captures.capturePoint);
		assertArrayEquals(new int[] {949, 955}, decoded.captures.aggressorHead);
		assertArrayEquals(new int[] {945, 950}, decoded.captures.passVictim);
		assertArrayEquals(new int[] {946, 951}, decoded.captures.passAggressor);
		assertArrayEquals(new float[] {200_123.5f, 250_126.75f}, decoded.captures.areaMoved);
		assertArrayEquals(new int[] {1010, 1012}, decoded.captures.oldOutlet);
		assertArrayEquals(new int[] {901, 905}, decoded.captures.newOutlet);
		assertEquals(ContentHash.of(original), ContentHash.of(decoded));
		assertNotEquals(ContentHash.of(new StoredForm(decoded.header, decoded.tiles, decoded.vectors)), ContentHash.of(decoded));
	}

	@Test
	void validVectorsEnvelopeWithChangedCaptureAreaIsCorrupt(@TempDir Path directory) throws Exception {
		var original = captureForm();
		var identity = new FluvialRepository.Identity(42L, ArtifactFingerprint.hashUtf8("capture input"),
			ArtifactFingerprint.hashUtf8("capture settings"), 256, original.header.seaLevel);
		String domainId = "1".repeat(32);
		int nodeBudget = original.header.width * original.header.height;
		var creation = LandmassStore.create(directory, identity, nodeBudget);
		var store = creation.artifacts();
		var keys = StoredFormFiles.write(store, identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint(),
			domainId, identity.unitsPerNormalized(), ArtifactFingerprint.hashUtf8("capture provenance"), original);
		var codec = new VectorsArtifactSerializer();
		var vectors = store.readRequired(keys.vectors(), codec);
		var areaColumn = vectors.arrays().stream().filter(a -> a.name().equals("areaMoved")).findFirst().orElseThrow();
		float[] area = ((float[]) areaColumn.values()).clone();
		assertEquals(200_123.5f, area[0]);
		area[0] = 200_124.5f;
		var arrays = vectors.arrays().stream()
			.map(a -> a == areaColumn ? new VectorsArtifactSerializer.NamedArray(a.name(), area) : a).toList();
		// Write a valid envelope for the same key. The raster retains the original stored-form hash.
		store.write(keys.vectors(), new VectorsArtifactSerializer.Vectors(vectors.domainId(), vectors.rasterFingerprint(), arrays), codec,
			CompressionCodec.DEFLATE);
		var verified = store.readRequired(keys.vectors(), codec);
		assertArrayEquals(area, (float[]) verified.arrays().stream().filter(a -> a.name().equals("areaMoved")).findFirst().orElseThrow().values());

		var mismatch = assertThrows(RequiredArtifactException.class,
			() -> StoredFormFiles.read(store, ArtifactLimits.PREVIEW, keys.raster(), keys.vectors()),
			"a valid envelope with a changed capture area must fail the stored-form hash");
		assertEquals("Stored fluvial form content hash does not match", mismatch.getMessage());

		creation.finish();
		var world = LandmassStore.open(directory, identity, message -> {});
		var details = new PreparedLandmass.Details(domainId, nodeBudget, true, new long[0], CoarseLand.of(16, new long[] {0L}));
		var failure = assertThrows(StoredLandmassException.class, () -> world.adopt(details));
		assertEquals(StoredLandmassException.Reason.CORRUPT, failure.reason());
		assertEquals(mismatch.getMessage(), assertInstanceOf(RequiredArtifactException.class, failure.getCause()).getMessage());
	}

	@Test
	void captureColumnsMustBeCompleteTypedAndInsideRaster(@TempDir Path directory) throws Exception {
		var original = captureForm();
		var store = codecStore(directory);
		var keys = writeFixture(store, original);
		var codec = new VectorsArtifactSerializer();
		var vectors = store.readRequired(keys.vectors(), codec);
		try (var raster = store.openRaster(keys.raster())) {
			for (var invalid : List.of(
				new VectorsArtifactSerializer.NamedArray("capturePoint", new int[] {944, original.header.width * original.header.height}),
				new VectorsArtifactSerializer.NamedArray("oldOutlet", new int[] {1010}),
				new VectorsArtifactSerializer.NamedArray("areaMoved", new int[] {0, 1}),
				new VectorsArtifactSerializer.NamedArray("newOutlet", new int[0]))) {
				var arrays = vectors.arrays().stream().map(a -> a.name().equals(invalid.name()) ? invalid : a).toList();
				store.write(keys.vectors(), new VectorsArtifactSerializer.Vectors(vectors.domainId(), vectors.rasterFingerprint(), arrays), codec, CompressionCodec.DEFLATE);
				assertThrows(RequiredArtifactException.class, () -> StoredFormFiles.readVectors(store, keys.raster(), keys.vectors(), raster.header()), invalid.name());
			}
			var missing = vectors.arrays().stream().filter(a -> !a.name().equals("areaMoved")).toList();
			store.write(keys.vectors(), new VectorsArtifactSerializer.Vectors(vectors.domainId(), vectors.rasterFingerprint(), missing), codec, CompressionCodec.DEFLATE);
			assertThrows(RequiredArtifactException.class, () -> StoredFormFiles.readVectors(store, keys.raster(), keys.vectors(), raster.header()), "incomplete capture table");
		}
	}

	@Test
	void publicationChecksEveryLogicalPageAndUnreferencedApron(@TempDir Path directory) throws Exception {
		var store = codecStore(directory);
		var original = tileForm(true, true).withBlockFacts(
			raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.EMPTY.withUnattachedRuns(1, sink -> sink.add(0, 0, 1)));
		var keys = writeFixture(store, original);
		try (var raster = store.openRaster(keys.raster())) {
			var eager = StoredFormFiles.read(store, raster, keys.raster(), keys.vectors(), () -> false);
			var grants = new java.util.ArrayList<Long>();
			var view = StoredFormFiles.verificationView(store, raster, keys, original, () -> false, grants::add);
			assertSame(original.adaptiveFacts(), view.adaptiveFacts());
			assertSame(original.tiles, view.tiles);
			assertNotSame(original.vectors, view.vectors);
			assertEquals(ContentHash.of(eager), ContentHash.of(view));
			assertTrue(grants.stream().anyMatch(bytes -> bytes > AdaptiveSegments.pageBytes(original.adaptiveFacts().encodedBytes(), true)));
		}
		var changed = tileForm(true, true).withBlockFacts(
			raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.EMPTY.withUnattachedRuns(1, sink -> sink.add(0, 0, 2)));
		for (var altered : List.of(changed, tileForm(true, true).withBlockFacts(original.blockFacts()))) {
			if (altered != changed) altered.tiles[1].dz[0] ^= 1;
			var sameKeys = StoredFormFiles.write(store, 42L, ArtifactFingerprint.hashUtf8("fixture input"),
				ArtifactFingerprint.hashUtf8("fixture settings"), "1".repeat(32), 256, ArtifactFingerprint.hashUtf8("fixture provenance"),
				altered, keys.storedFormHash(), raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism.direct(), () -> false);
			assertEquals(keys, sameKeys);
			try (var raster = store.openRaster(keys.raster())) {
				var old = assertThrows(RequiredArtifactException.class,
					() -> StoredFormFiles.read(store, raster, keys.raster(), keys.vectors(), () -> false));
				var error = assertThrows(RequiredArtifactException.class, () ->
					StoredFormFiles.verificationView(store, raster, keys, original, () -> false, StoredFormFiles.GrantObserver.NONE));
				assertEquals("Stored fluvial form content hash does not match", old.getMessage());
				assertEquals(old.getMessage(), error.getMessage());
			}
		}
	}

	@Test
	void envelopeBoundIncludesOverlappingInputAndVerificationBuffers() {
		long fixed = StoredFormFiles.arrayBytes(ArtifactStreams.HEADER_BYTES) + 2 * StoredFormFiles.arrayBytes(1)
			+ 6 * StoredFormFiles.arrayBytes(ArtifactFingerprint.BYTE_LENGTH);
		long block = StoredFormFiles.arrayBytes(1L << 20);
		assertEquals(fixed + 2 * block, StoredFormFiles.aprioriEnvelopeBytes(ArtifactLimits.PREVIEW));
		assertEquals(fixed + 2 * StoredFormFiles.arrayBytes(65536), StoredFormFiles.actualEnvelopeBytes(0, 0));
		assertEquals(fixed + block + StoredFormFiles.arrayBytes(90001), StoredFormFiles.actualEnvelopeBytes(90001, 1 << 22));
		assertThrows(IllegalArgumentException.class, () -> StoredFormFiles.actualEnvelopeBytes(-1, 1024));
	}

	@Test
	void verificationUpgradeCoversBothCaptureTablesAndEveryPageGrant(@TempDir Path directory) throws IOException {
		var form = captureForm().withBlockFacts(
			raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.EMPTY.withUnattachedRuns(1, sink -> sink.add(0, 0, 1)));
		var store = codecStore(directory);
		var limits = ArtifactLimits.PREVIEW;
		var h = form.header;
		long columns = StoredFormFiles.actualVectorReadbackBytes(form);
		assertEquals(16 * StoredFormFiles.arrayBytes(4L * form.captures.size()),
			columns - StoredFormFiles.actualVectorReadbackBytes(new StoredForm(h, form.tiles, form.vectors)));
		assertTrue(StoredFormFiles.aprioriVectorReadbackBytes(limits) >= columns);
		long actual = StoredFormFiles.actualVerificationBytes(form, limits);
		long intermediate = StoredFormFiles.actualVerificationBytes(form, limits, false);
		assertTrue(intermediate > actual);
		assertTrue(StoredFormFiles.aprioriVerificationBytes(h.width, h.height, h.spacing, limits) >= intermediate);
		var files = writeFixture(store, form);
		try (var raster = store.openRaster(files.raster())) {
			var grants = new java.util.ArrayList<Long>();
			var view = StoredFormFiles.verificationView(store, raster, files, form, () -> false, grants::add);
			assertEquals(columns, grants.getLast());
			assertTrue(actual >= java.util.Collections.max(grants) + RasterContainer.actualRetainedIndexBytes(form));
			assertEquals(ContentHash.of(form), ContentHash.of(view));
		}
	}

	private static HydrologyArtifactStore codecStore(Path directory) throws IOException {
		return new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
	}

	private static StoredFormFiles.Written writeFixture(HydrologyArtifactStore store, StoredForm form) throws IOException {
		return StoredFormFiles.write(store, 42L, ArtifactFingerprint.hashUtf8("fixture input"), ArtifactFingerprint.hashUtf8("fixture settings"),
			"1".repeat(32), 256, ArtifactFingerprint.hashUtf8("fixture provenance"), form);
	}

	private static StoredForm captureForm() {
		var f = tileForm(true, true);
		var captures = StoredForm.CaptureTable.fromColumns(f.header.width * f.header.height, new int[] {20, 25},
			new int[] {944, 949}, new int[] {949, 955}, new int[] {945, 950}, new int[] {946, 951},
			new float[] {200_123.5f, 250_126.75f}, new int[] {1010, 1012}, new int[] {901, 905});
		return new StoredForm(f.header, f.tiles, f.vectors, captures);
	}

	private static StoredForm tileForm(boolean sediment, boolean corridor) {
		var h = new StoredForm.Header(0, 0, 8, 136, 16, 62, new ReadParameters());
		int nx = (int) Math.ceil((h.width - 1) * h.spacing / ChannelVectors.INDEX_CELL) + 1;
		int nz = (int) Math.ceil((h.height - 1) * h.spacing / ChannelVectors.INDEX_CELL) + 1;
		float[] empty = new float[0];
		int[] emptyInt = new int[0];
		var vectors = ChannelVectors.of(new int[] {0}, empty, empty, empty, empty, empty, emptyInt, emptyInt,
			new byte[0], empty, emptyInt, h.originX, h.originZ, nx, nz, new int[nx * nz + 1], emptyInt);
		var tiles = new StoredForm.Tile[h.tilesX];
		int n = StoredForm.EDGE * StoredForm.EDGE;
		for (int tx = 0; tx < tiles.length; tx++) {
			byte[] flags = new byte[n];
			short[] dz = new short[n];
			short[] top = sediment ? new short[n] : null;
			byte[] alluvium = sediment ? new byte[n] : null;
			float[] laid = sediment ? new float[n] : null;
			byte[] flags2 = sediment || corridor ? new byte[n] : null;
			for (int z = 0; z < h.height; z++) {
				for (int x = Math.max(0, tx * StoredForm.TILE - StoredForm.APRON_LO);
					 x < Math.min(h.width, (tx + 1) * StoredForm.TILE + StoredForm.APRON_HI); x++) {
					int i = apronIndex(tx, x, z);
					flags[i] = StoredForm.OWNED;
					if (sediment) {
						top[i] = (short) Math.round(70.0 / StoredForm.Z_QUANTUM);
						if (x >= StoredForm.TILE - 3 && x <= StoredForm.TILE + 3 && z >= 4 && z <= 8) {
							alluvium[i] = (byte) (203 + x - StoredForm.TILE);
							if (x >= StoredForm.TILE) {
								flags2[i] = StoredForm.DEPOSIT | StoredForm.RAISED;
								laid[i] = x == StoredForm.TILE ? 3.1875f : 0.109375f;
								dz[i] = (short) Math.round(3.0 / StoredForm.DZ_QUANTUM);
								top[i] = (short) Math.round(73.0 / StoredForm.Z_QUANTUM);
							}
						}
					}
					if (corridor && x == StoredForm.TILE && z == 6) flags2[i] |= StoredForm.CORRIDOR;
				}
			}
			tiles[tx] = new StoredForm.Tile(tx, 0, dz, top, flags, null, null, alluvium, flags2, laid);
		}
		return new StoredForm(h, tiles, vectors).withCurrentVersion();
	}

	private static int apronIndex(int tx, int x, int z) {
		return (z + StoredForm.APRON_LO) * StoredForm.EDGE + x - tx * StoredForm.TILE + StoredForm.APRON_LO;
	}

	private static void verify(Path directory, SyntheticIsland terrain, String pinned, boolean requireLakeCoverage) throws Exception {
		// GateFixtures' inputs are package-private and the fixture package is frozen.
		Class<?> fixtures = Class.forName("raccoonman.reterraforged.world.worldgen.hydrology.v2.GateFixtures");
		Method makeInput = fixtures.getDeclaredMethod("input", SyntheticIsland.class, int.class, boolean.class,
			SolveControl.class, java.util.concurrent.ThreadFactory.class);
		makeInput.setAccessible(true);
		HydrologyResult result = HydrologySolver.solve((HydrologyInput) makeInput.invoke(null, terrain, 1, false, null, null));
		assertFalse(result.empty);
		assertEquals(pinned, result.contentHash);
		Method fixtureHeight = fixtures.getDeclaredMethod("height", SyntheticIsland.class, double.class, double.class);
		fixtureHeight.setAccessible(true);
		DoubleBinaryOperator baseHeight = (x, z) -> {
			try {
				return (Double) fixtureHeight.invoke(null, terrain, x, z);
			} catch (ReflectiveOperationException failure) {
				throw new AssertionError(failure);
			}
		};

		var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		var current = result.withCurrentStoredFormVersion();
		var written = StoredFormFiles.write(store, 42L, ArtifactFingerprint.hashUtf8("fixture input"),
			ArtifactFingerprint.hashUtf8("fixture settings"), "1".repeat(32), 256, ArtifactFingerprint.hashUtf8("fixture provenance"),
			current.stored);
		assertEquals(current.contentHash, written.storedFormHash().value());
		assertEquals(current.contentHash, ContentHash.of(StoredFormFiles.read(store, ArtifactLimits.PREVIEW, written.raster(), written.vectors())));

		Path rasterFile = store.directory().resolve(written.raster().fileName());
		Path vectorsFile = store.directory().resolve(written.vectors().fileName());
		try (var raster = RasterContainer.open(rasterFile, written.raster(), HydrologyArtifactCodecs.production(), ArtifactLimits.PREVIEW)) {
			var vectors = StoredFormFiles.readVectors(store, written.raster(), written.vectors(), raster.header());
			var fileTiles = StoredFormFiles.tileSource(raster);
			// Memoize on first access for this fixture; the production cache is owned by package B.
			Map<Long, StoredForm.Tile> decodedTiles = new HashMap<>();
			var lazy = new FluvialReader(StoredFormFiles.readHeader(raster.header()), (tx, tz) -> {
				long key = ((long) tx << 32) | Integer.toUnsignedLong(tz);
				if (!decodedTiles.containsKey(key)) decodedTiles.put(key, fileTiles.tile(tx, tz));
				return decodedTiles.get(key);
			}, vectors);
			var original = result.reader();
			var expected = new BlockSample();
			var actual = new BlockSample();
			var coverage = new int[4];

			for (int tz = 0; tz < result.stored.header.tilesZ; tz++) {
				for (int tx = 0; tx < result.stored.header.tilesX; tx++) {
					for (int z = tz * 2048; z <= (tz + 1) * 2048; z += 16) {
						for (int x = tx * 2048; x <= (tx + 1) * 2048; x += 16) {
							compareAt(original, lazy, baseHeight, expected, actual, coverage, x, z);
						}
					}
				}
			}
			for (int i = 0; i < vectors.x.length; i++) {
				compareAt(original, lazy, baseHeight, expected, actual, coverage, Math.round(vectors.x[i]), Math.round(vectors.z[i]));
			}
			int boundary = StoredForm.TILE * (int) result.stored.header.spacing;
			for (int edge = boundary; edge < boundary * result.stored.header.tilesX; edge += boundary) {
				for (int along = 0; along < boundary * result.stored.header.tilesZ; along += 16) {
					for (int offset = -1; offset <= 1; offset++) {
						compareAt(original, lazy, baseHeight, expected, actual, coverage, edge + offset, along);
						compareAt(original, lazy, baseHeight, expected, actual, coverage, along, edge + offset);
					}
				}
			}
			assertTrue(coverage[0] >= 100_000);
			assertTrue(coverage[1] > 0 && coverage[3] > 0, Arrays.toString(coverage));
			if (requireLakeCoverage) assertTrue(coverage[2] > 0, Arrays.toString(coverage));
			System.out.printf("D1 %s: raster %d / %d raw bytes, vectors %d / %d raw bytes; %d bit-identical samples, %d channel, %d lake, %d tile border%n",
				pinned, Files.size(rasterFile), result.stored.rasterBytes(), Files.size(vectorsFile), vectors.bytes(),
				coverage[0], coverage[1], coverage[2], coverage[3]);
		}
	}

	private static void compareAt(FluvialReader original, FluvialReader lazy, DoubleBinaryOperator height,
		BlockSample expected, BlockSample actual, int[] coverage, int x, int z) {
		double base = height.applyAsDouble(x, z);
		original.sample(x, z, base, expected);
		lazy.sample(x, z, base, actual);
		assertEquals(expected.owned, actual.owned);
		assertEquals(expected.absolute, actual.absolute);
		assertEquals(expected.landform, actual.landform);
		assertEquals(expected.stream, actual.stream);
		assertEquals(expected.lake, actual.lake);
		assertBits(expected.height, actual.height);
		assertBits(expected.correction, actual.correction);
		assertBits(expected.water, actual.water);
		assertBits(expected.bed, actual.bed);
		assertBits(expected.channelWidth, actual.channelWidth);
		assertBits(expected.relative, actual.relative);
		assertBits(expected.floor, actual.floor);
		assertBits(expected.distanceToWater, actual.distanceToWater);
		assertBits(expected.sideCut, actual.sideCut);
		assertBits(expected.alluvium, actual.alluvium);
		coverage[0]++;
		if (actual.landform == BlockSample.CHANNEL) coverage[1]++;
		if (actual.landform == BlockSample.LAKE) coverage[2]++;
		if (x > 0 && x % 2048 == 0 || z > 0 && z % 2048 == 0) coverage[3]++;
	}

	private static void assertBits(double expected, double actual) {
		assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual));
	}

	@Test
	void frozenCoreIoAndThreadOwnershipStayIsolated() throws Exception {
		Path source = Path.of("src/main/java/raccoonman/reterraforged/world/worldgen/hydrology/v2");
		try (var paths = Files.walk(source)) {
			var sources = paths.filter(path -> path.toString().endsWith(".java")).toList();
			assertFalse(sources.isEmpty());
			checkStaticFields(sources);
			for (Path file : sources) {
				String name = file.getFileName().toString();
				String java = Files.readString(file).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
				// The frozen lab archive reads CLM1 by path. The solver receives decoded climate controls.
				if (name.equals("ClimateRunoffArchive.java")) {
					java = java.replace("import java.nio.file.Files;", "").replace("import java.nio.file.Path;", "");
				} else {
					assertFalse(java.contains("ClimateRunoffArchive"), name);
				}
				assertFalse(java.contains("java.io.File") || java.contains("java.nio.file"), name);
				if (name.equals("RowParallel.java")) {
					// Both legacy and controlled batches now use the same tracked executor.
					assertEquals(0, count(java, "Executors."), name);
					assertFalse(java.contains("ForkJoinPool"), name);
					assertEquals(1, count(java, "new ThreadPoolExecutor("), name);
					assertTrue(java.contains("new ThreadPoolExecutor(allowance, allowance,") && java.contains("controlledPool(threads)"), name);
					assertTrue(java.contains("factory != null ? factory") && java.contains("this.factory = f;"), name);
					assertEquals(1, count(java, "factory.newThread(task)"), name);
					assertTrue(java.contains("controlledThreads.add(thread)") && java.contains("thread.join()"), name);
					assertTrue(java.contains("executor.shutdownNow()") && java.contains("executor.awaitTermination("), name);
					assertEquals(1, count(java, "new Thread("), name);
				} else {
					assertFalse(java.contains("Executors.") || java.contains("new Thread(")
						|| java.contains("new ThreadPoolExecutor(") || java.contains("ForkJoinPool"), name);
				}
				assertFalse(java.contains("ThreadLocal"), name);
			}
		}
	}

	private static void checkStaticFields(List<Path> sources) throws IOException {
		// Frozen lookup tables are final references, not immutable arrays.
		Set<String> frozenTables = Set.of("Lattice.java:DX", "Lattice.java:DZ", "Drivers.java:TERRAIN_TYPES",
			"FluvialReader.java:OFFSET_X", "FluvialReader.java:OFFSET_Z", "FluvialReader.java:OFFSET_D",
			// Revision 4: the Kinoshita meander tables, filled once in ChannelNetwork's static initialiser.
			"ChannelNetwork.java:SG_J0", "ChannelNetwork.java:SG_AMP", "ChannelNetwork.java:SG_RADIUS", "ChannelNetwork.java:SG_SHAPE",
			// Revision 5c: relict kind names, read only by the lab fixtures.
			"Planform.java:KIND_NAMES",
			// Delta 3: private neighbour offsets, iterated only by the outlet route walk.
			"StitchedRaiseCaps.java:DX", "StitchedRaiseCaps.java:DZ",
			// Round six: fixed grid kernels, offsets, and enum decoding tables.
			"ClimateRunoffControls.java:SHADOW_DISTANCES", "ClimateRunoffControls.java:LOAD_KERNEL",
			"ClimateRunoffControls.java:RELIEF_KERNEL", "ClimateRunoffControls.java:BY_ID",
			"EpochDrainage.java:FORWARD",
			"LandformFacts.java:TRACE_KINDS", "LandformFacts.java:MEMBERSHIPS", "LandformFacts.java:VALLEYS",
			"LandformFacts.java:RELICT_KINDS", "ValleyPointAssembly.java:CLASSES", "BlockFacts.java:MATERIALS",
			"BlockFacts.java:WET_KINDS", "BlockCompositionAssembly.java:X4", "BlockCompositionAssembly.java:Z4",
			"BlockCompositionAssembly.java:RING_X", "BlockCompositionAssembly.java:RING_Z",
			"ExactProfileAssembly.java:DX", "ExactProfileAssembly.java:DZ",
			// Foundation wave: the backed-up columns of an epoch, an enum decoding table and the four sides of a column.
			"EpochTransaction.java:BACKED", "MergeLanes.java:KINDS", "SurfaceMaterial.java:SIDE_X", "SurfaceMaterial.java:SIDE_Z",
			// River deltas: fixed steps, shares and weights that are only read.
			"DeltaMouths.java:STEPS", "DeltaMouths.java:STEP_NODES", "DeltaToday.java:ROUGH_WAVES", "DeltaToday.java:ROUGH_WEIGHTS",
			"RiverDeltas.java:ARM_SHARES",
			// Valley floors and fans: their size by the width of the river, only read.
			"FloorShape.java:RIVER_BLOCKS", "FloorShape.java:LEAST_FLOOR", "FloorShape.java:GREATEST_FLOOR", "FloorShape.java:LEAST_MILD_FLOOR",
			"RiverFans.java:STREAM_BLOCKS", "RiverFans.java:LEAST_RADIUS", "RiverFans.java:GREATEST_RADIUS", "RiverFans.java:GREATEST_HEIGHT",
			// Candidate distances and angles in the fixed order in which a tributary tries them.
			"CourseAngles.java:RUNS", "CourseAngles.java:TANGENTS", "CourseAngles.java:LAST",
			// Guided joins only iterate these private tables of approach lengths and headings.
			"JoinGuide.java:LEADS", "JoinGuide.java:HEADINGS", "JoinGuide.java:LAST",
			// The lake contour builds its spline weights once for twelve fixed offsets, independent of every lake.
			"LakeBasin.java:WEIGHTS",
			// Empty lists without an element to change: a mask without regained shore, a square of a lake without other water.
			"EpochWriteMask.java:NO_SHORE", "LakeOutline.java:NONE", "LakeOutline.java:NO_MOUTHS",
			"LakeOutline.java:NO_INFLOWS",
			// The kinds of marks on a bank in their fixed order.
			"BankMarks.java:KINDS");
		Set<String> orderings = Set.of("ActiveChannelSelection.java:ORDER", "AdaptiveLeafContacts.java:ORDER",
			"BlockFacts.java:ORDER", "CaptureEpoch.java:ORDER", "EpochHistoryFacts.java:PHASE_ORDER",
			"JointBlockComposition.java:GROUP_ORDER", "JointBlockComposition.java:LIFT_ORDER", "LakeShoreRefinement.java:COLUMN_ORDER",
			"LandformFacts.java:CAPTURE_ORDER", "LandformFacts.java:VALLEY_ORDER", "LandformFacts.java:ENTRY_ORDER",
			"LandformFacts.java:ACTIVE_ORDER", "LandformFacts.java:RELICT_ORDER", "LandformFacts.java:TREAD_ORDER",
			"PointMembershipIndex.java:ORDER", "Q4PlacementGate.java:ROW_ORDER");
		// The shared sentinels below are records consisting only of primitives.
		Set<String> valueRecords = Set.of("StitchedRaiseCaps.java:Point", "SedimentTransport.java:RefundIntake",
			"AdaptiveDrainage.java:IndexCost");
		Set<String> checkedRecords = new java.util.HashSet<>();
		var compiler = ToolProvider.getSystemJavaCompiler();
		try (var files = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
			var classes = files.getJavaFileObjectsFromPaths(sources);
			var parser = (JavacTask) compiler.getTask(null, files, null, List.of("-proc:none"), null, classes);
			for (CompilationUnitTree unit : parser.parse()) {
				String file = Path.of(unit.getSourceFile().toUri()).getFileName().toString();
				new TreeScanner<Void, Void>() {
					@Override
					public Void visitClass(ClassTree type, Void unused) {
						if (valueRecords.contains(file + ":" + type.getSimpleName())) {
							assertEquals(Tree.Kind.RECORD, type.getKind(), file);
							boolean indexCost = file.equals("AdaptiveDrainage.java") && type.getSimpleName().contentEquals("IndexCost");
							assertEquals(indexCost, type.getModifiers().getFlags().contains(Modifier.PUBLIC), file);
							if (file.equals("StitchedRaiseCaps.java")) {
								assertTrue(type.getModifiers().getFlags().contains(Modifier.PRIVATE), file);
							}
							var components = type.getMembers().stream().filter(member -> member instanceof VariableTree variable
								&& !variable.getModifiers().getFlags().contains(Modifier.STATIC)).map(VariableTree.class::cast).toList();
							assertFalse(components.isEmpty(), file + ":" + type.getSimpleName());
							if (indexCost) {
								assertEquals(List.of("long reserved", "long residentTail"), components.stream()
									.map(c -> c.getType() + " " + c.getName()).toList());
							}
							for (var component : components) {
								assertEquals(Tree.Kind.PRIMITIVE_TYPE, component.getType().getKind(), file + ":" + component.getName());
							}
							checkedRecords.add(file + ":" + type.getSimpleName());
						}
						for (Tree member : type.getMembers()) {
							if (!(member instanceof VariableTree variable)) continue;
							Tree declaredType = variable.getType();
							var flags = variable.getModifiers().getFlags();
							boolean implicit = type.getKind() == Tree.Kind.INTERFACE || type.getKind() == Tree.Kind.ANNOTATION_TYPE;
							if (declaredType == null || !(implicit || flags.contains(Modifier.STATIC))) continue;
							if (type.getKind() == Tree.Kind.ENUM && declaredType.toString().contentEquals(type.getSimpleName())
								&& variable.getInitializer() != null && variable.getInitializer().getKind() == Tree.Kind.NEW_CLASS) continue;
							String field = file + ":" + variable.getName();
							assertTrue(implicit || flags.contains(Modifier.FINAL), field);
							String initializer = variable.getInitializer() == null ? "" : variable.getInitializer().toString();
							// Sentinels with no arrays attached: the unchecked terrace and the plate of a panel with no dry column.
							boolean sentinel = switch (field) {
								case "CourseLand.java:NONE" -> flags.contains(Modifier.PRIVATE) && declaredType.toString().equals("double[]")
									&& variable.getInitializer() instanceof com.sun.source.tree.NewArrayTree empty
									&& empty.getInitializers() != null && empty.getInitializers().isEmpty();
								case "CourseLog.java:LABEL", "CourseLog.java:ENDS" -> flags.contains(Modifier.PRIVATE)
									&& declaredType.toString().equals("String[]")
									&& variable.getInitializer() instanceof com.sun.source.tree.NewArrayTree names
									&& names.getInitializers() != null && names.getInitializers().stream().map(entry ->
										entry instanceof com.sun.source.tree.LiteralTree literal ? literal.getValue() : null).toList().equals(
											field.endsWith(":LABEL") ? List.of("small", "medium", "large")
												: List.of("floor", "height", "lakeOrSea", "terrace", "otherRiver", "join"));
								case "TerraceDrainage.java:UNCHECKED" -> flags.contains(Modifier.PRIVATE)
									&& declaredType.toString().equals("TerraceDrainage") && initializer.equals("new TerraceDrainage(null, null)");
								case "RegionalSpill.java:NONE" -> type.getKind() == Tree.Kind.RECORD && type.getSimpleName().contentEquals("Plate")
									&& !type.getModifiers().getFlags().contains(Modifier.PUBLIC) && declaredType.toString().equals("Plate")
									&& initializer.equals("new Plate(null, null, null, null, null, null)");
								case "StitchedRaiseCaps.java:OUTSIDE" -> flags.contains(Modifier.PRIVATE) && declaredType.toString().equals("Point");
								case "SedimentTransport.java:NONE" -> type.getSimpleName().contentEquals("RefundIntake")
									&& declaredType.toString().equals("RefundIntake") && initializer.equals("new RefundIntake(0, 0, 0)");
								case "AdaptiveFacts.java:EMPTY" -> declaredType.toString().equals("AdaptiveFacts") && initializer.equals(
									"new AdaptiveFacts(null, List.of(), null, EpochHistoryFacts.EMPTY, LandformFacts.EMPTY, BlockFacts.EMPTY)");
								case "BlockFacts.java:EMPTY" -> initializer.equals("new BlockFacts(List.of())");
								case "EpochHistoryFacts.java:EMPTY" -> initializer.equals("new EpochHistoryFacts(List.of())");
								case "LandformFacts.java:EMPTY" -> initializer.equals("new LandformFacts(List.of(), List.of(), List.of(), List.of(), List.of(), List.of())");
								// Room for no floor: its arrays are empty and with() returns another table.
								case "TerraceFloors.java:NONE" -> declaredType.toString().equals("TerraceFloors")
									&& initializer.equals("new TerraceFloors(0)");
								case "HeapRegions.java:NONE" -> declaredType.toString().equals("HeapRegions") && initializer.equals("new HeapRegions(0L)");
								case "AdaptiveDrainage.java:NONE" -> type.getSimpleName().contentEquals("IndexCost")
									&& declaredType.toString().equals("IndexCost") && initializer.equals("new IndexCost(0, 0)");
								case "AdaptiveMaterialRouting.java:NONE", "FlowRouting.java:NONE", "EpochDrainage.java:NONE" -> {
									boolean saddle = file.equals("EpochDrainage.java");
									String lease = saddle ? "SaddleLease" : "Lease";
									yield type.getKind() == Tree.Kind.INTERFACE && type.getSimpleName().contentEquals(lease)
										&& declaredType.toString().equals(lease) && variable.getInitializer() instanceof NewClassTree init
										&& init.getIdentifier().toString().equals(lease) && init.getArguments().isEmpty()
										&& init.getClassBody() != null && init.getClassBody().getMembers().size() == (saddle ? 2 : 0)
										&& init.getClassBody().getMembers().stream().allMatch(memberTree ->
											memberTree instanceof com.sun.source.tree.MethodTree method
												&& Set.of("reserve", "release").contains(method.getName().toString())
												&& method.getBody() != null && method.getBody().getStatements().isEmpty());
								}
								case "AdaptiveDrainage.java:BASE_SURFACE" -> flags.contains(Modifier.PRIVATE)
									&& declaredType.toString().equals("Surface") && variable.getInitializer() instanceof NewClassTree surface
									&& surface.getClassBody() != null
									&& surface.getClassBody().getMembers().stream().allMatch(memberTree -> memberTree.getKind() == Tree.Kind.METHOD);
								// Fixed enum selections, never a clock, a registry or a per-solve account.
								case "DryBankCut.java:MODE" -> declaredType.toString().equals("DryBankCut")
									&& initializer.equals("parse(System.getProperty(\"rtf.fluvial.sideCut\", \"section\"))");
								case "StreamPowerIncision.java:CUT_TIME" -> declaredType.toString().equals("CutTime")
									&& initializer.equals("CutTime.parse(System.getProperty(\"rtf.fluvial.cutTime\", \"euler\"))");
								case "RegularGrid.java:TYPES" -> flags.contains(Modifier.PRIVATE)
									&& declaredType.toString().equals("Terminal[]") && initializer.equals("Terminal.values()");
								case "NativeStrata.java:GROUPS" -> flags.contains(Modifier.PRIVATE)
									&& declaredType.toString().equals("Group[]") && variable.getInitializer() instanceof com.sun.source.tree.NewArrayTree groups
									&& groups.getInitializers().size() == 4 && groups.getInitializers().stream().allMatch(group ->
										group instanceof NewClassTree init && init.getIdentifier().toString().equals("Group") && init.getClassBody() == null);
								case "NativeStrata.java:DEFAULT_TAGS" -> flags.contains(Modifier.PRIVATE)
									&& declaredType.toString().equals("List<List<String>>")
									&& initializer.equals("Arrays.stream(GROUPS).map((group)->Arrays.stream(group.blocks)"
										+ ".map((m)->\"minecraft:\" + m.name().toLowerCase(Locale.ROOT)).toList()).toList()");
								case "ClimateRunoffControls.java:PROFILE" -> flags.contains(Modifier.PRIVATE)
									&& declaredType.toString().equals("RunoffProfile") && initializer.equals("RunoffProfile.CLIMATE_REDISTRIBUTED_V1");
								// Answers for a river whose land nobody knows, and for one too short to bend. Both are empty.
								case "BankMarks.java:UNKNOWN" -> declaredType.toString().equals("Land")
									&& initializer.equals("new Land(null, null, null)");
								case "RiverCrossings.java:NONE" -> declaredType.toString().equals("RiverCrossings")
									&& initializer.equals("new RiverCrossings(new double[0], new byte[0], new BitSet())");
								// The account of a solve without one: it takes no claim and remembers nothing.
								case "LakeFillReturn.java:UNMETERED" -> flags.contains(Modifier.PRIVATE)
									&& declaredType.toString().equals("QuickWorkspace")
									&& variable.getInitializer() instanceof com.sun.source.tree.LambdaExpressionTree account
									&& account.getBody() instanceof com.sun.source.tree.BlockTree body && body.getStatements().isEmpty();
								default -> false;
							};
							boolean ordering = orderings.contains(field) && declaredType.toString().startsWith("Comparator<")
								&& initializer.startsWith("Comparator.comparing");
							// These unbound descriptors take the target array at each access and hold no solver data.
							boolean arrayAccess = flags.contains(Modifier.PRIVATE) && declaredType.toString().equals("VarHandle")
								&& switch (field) {
									case "AdaptiveFlatRanks.java:INT", "FloorRecord.java:PAGE_AT", "SparseWords.java:PAGE_AT" -> initializer.equals(
										"MethodHandles.arrayElementVarHandle(int[].class)");
									case "AdaptivePackedArcWindow.java:WORD", "FlowRouting.java:FALLING" -> initializer.equals(
										"MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN)");
									case "FlowRouting.java:RISING" -> initializer.equals(
										"MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN)");
									case "StoredForm.java:WORDS" -> initializer.equals(
										"MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder())");
									default -> false;
								};
							assertTrue(declaredType.getKind() == Tree.Kind.PRIMITIVE_TYPE || declaredType.toString().equals("String")
								|| (declaredType.getKind() == Tree.Kind.ARRAY_TYPE && frozenTables.contains(field))
								|| ordering || sentinel || arrayAccess
								|| (field.equals("SolveControl.java:NONE") && declaredType.toString().equals("SolveControl")), field);
						}
						return super.visitClass(type, unused);
					}
				}.scan(unit, null);
			}
		}
		assertEquals(valueRecords, checkedRecords);
	}

	private static long count(String text, String token) {
		return Pattern.compile(Pattern.quote(token)).matcher(text).results().count();
	}
}
