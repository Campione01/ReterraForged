package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32C;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer.Header;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer.ReadParameter;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer.TileMetadata;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.NamedArray;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.Vectors;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class RasterContainerTest {
	private static final ArtifactCompressionRegistry CODECS = HydrologyArtifactCodecs.production();
	private static final ArtifactLimits LIMITS = ArtifactLimits.TEST;
	private static final String DOMAIN = "1234567890abcdef1234567890abcdef";
	private static final ArtifactKey RASTER = new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION,
		ArtifactFingerprint.hashUtf8("raster fixture"));
	private static final ArtifactKey VECTORS = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION,
		ArtifactFingerprint.hashUtf8("vectors fixture"));
	private static final int ENVELOPE = 88;
	private static final int INDEX_ENTRY = 18;
	private static final int EDGE = 133;
	private static final int NODES = EDGE * EDGE;
	private static final int[] PRESENT = {0, 1, 5};
	private static final int LAST = PRESENT[PRESENT.length - 1];
	private static final Header HEADER = header(StoredFormFiles.PROD_ALGORITHM_VERSION);

	@TempDir
	Path directory;

	private static Header header(int producer) {
		return new Header(StoredFormFiles.STORED_FORM_VERSION, producer, DOMAIN, -192.25, 384.5, 12.0, 257, 129, 63.5,
			List.of(new ReadParameter("waterSearch", 16.0), new ReadParameter("edgeDepth__", -0.0)),
			192, 128, 2, 3, 3, 2, ArtifactFingerprint.hashUtf8("stored"), ArtifactFingerprint.hashUtf8("input"));
	}

	/** Heights stand as they are in the rasters of 0.0.11 and before, and as differences from their neighbours in those of this build. */
	@Test
	void rasterMatchesWireLayoutAndRewritesByteForByte() throws IOException {
		rasterMatchesWireLayoutAndRewritesByteForByte(StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION, false);
		rasterMatchesWireLayoutAndRewritesByteForByte(StoredFormFiles.PROD_ALGORITHM_VERSION, true);
	}

	private void rasterMatchesWireLayoutAndRewritesByteForByte(int producer, boolean predicted) throws IOException {
		Fixture fixture = fixture(header(producer));
		byte[] header = referenceHeader(producer);
		assertArrayEquals(header, Arrays.copyOf(fixture.payload(), header.length));
		ByteArrayInputStream input = new ByteArrayInputStream(fixture.payload());
		assertEquals(header(producer), RasterContainer.readHeader(input));
		assertEquals(header.length, fixture.payload().length - input.available());
		assertTrue(header.length <= RasterContainer.MAXIMUM_HEADER_BYTES);
		assertEquals(CompressionCodec.NONE, assertEnvelopeAccepted(fixture.envelope(), RASTER, fixture.payload()));

		try (RasterContainer raster = open(fixture.path())) {
			assertEquals(header(producer), raster.header());
			long offset = header.length + 6 * INDEX_ENTRY;
			for (int i = 0; i < fixture.tiles().length; i++) {
				TileMetadata entry = metadata(raster, i);
				Tile expected = fixture.tiles()[i];
				if (expected == null) {
					assertFalse(entry.present());
					assertEquals(new TileMetadata(0, 0, 0, 0), entry);
					assertNull(readTile(raster, i));
					continue;
				}
				assertTrue(entry.present());
				assertEquals(offset, entry.offset());
				byte[] blob = frame(fixture.payload(), entry);
				byte[] raw = referenceTile(expected, predicted);
				assertEquals(crc(blob), entry.crc32c());
				assertArrayEquals(raw, inflate(blob));
				assertArrayEquals(deflate(raw, predicted ? 6 : 1), blob);
				assertTileEquals(expected, readTile(raster, i));
				offset += blob.length;
			}
			assertEquals(fixture.payload().length, offset);
			assertEquals(RasterContainer.ALL_OWNED | RasterContainer.HAS_FLOOR, metadata(raster, 0).flags());
			assertEquals(RasterContainer.ALL_OCEAN, metadata(raster, 1).flags());
			assertEquals(RasterContainer.ALL_OWNED | RasterContainer.HAS_WATER | RasterContainer.HAS_FLOOR, metadata(raster, LAST).flags());
			assertTrue(metadata(raster, LAST).allOwned());
			assertThrows(IndexOutOfBoundsException.class, () -> raster.readTile(3, 0));
			assertThrows(IndexOutOfBoundsException.class, () -> raster.tileMetadata(-1, 0));
			Path rewrite = this.directory.resolve("rewrite.raster");
			RasterContainer.write(rewrite, RASTER, raster.header(), raster::readTile, LIMITS);
			assertArrayEquals(fixture.envelope(), Files.readAllBytes(rewrite));
		}
	}

	@Test
	void rasterGrantsCoverLayerJoinAndCodecOverlapWithoutChangingBytes() throws IOException {
		int first = 2 * EDGE + 2;
		byte[] flags = new byte[NODES];
		flags[first] = 3;
		short[] lake = new short[NODES];
		lake[first] = 4;
		byte[] rock = new byte[NODES];
		new Random(31415).nextBytes(rock);
		long key = 385L << 32;
		var joins = new RasterContainer.JoinedColumns(new long[] {key, key + 1, key + 2}, new double[] {1.25, -0.0, -5.75});
		Tile tile = new Tile(new short[NODES], flags, new short[NODES], lake, rock, new byte[NODES], new byte[NODES],
			new float[NODES], new short[NODES], joins);
		List<Long> grants = new ArrayList<>();
		Path path = this.directory.resolve("joined.raster");
		RasterContainer.write(path, RASTER, HEADER, observed((x, z) -> x == 0 && z == 0 ? tile : null, grants::add), LIMITS);

		// Independently reproduce the full nine-layer frame and all six directory entries.
		int raw = 1 + 16 * NODES + 4 + 3 * 16;
		ByteBuffer plain = ByteBuffer.allocate(raw);
		plain.put((byte) 0xff);
		plain.position(1 + 2 * NODES).put(flags);
		plain.putShort(1 + 5 * NODES + 2 * first, (short) 4);
		plain.position(1 + 7 * NODES).put(rock);
		plain.position(1 + 16 * NODES).putInt(3);
		for (int i = 0; i < 3; i++) plain.putLong(joins.keys()[i]).putDouble(joins.heights()[i]);
		byte[] compressed = deflate(plain.array());
		byte[] header = referenceHeader();
		int offset = header.length + 6 * INDEX_ENTRY;
		ByteBuffer payload = ByteBuffer.allocate(offset + compressed.length);
		payload.put(header).putLong(offset).putInt(compressed.length).putInt(crc(compressed));
		payload.putShort((short) (RasterContainer.HAS_WATER | RasterContainer.HAS_FLOOR));
		payload.position(offset).put(compressed);
		assertArrayEquals(encode(RASTER, payload.array(), CompressionCodec.NONE), Files.readAllBytes(path));

		long entry = 128 + array(INDEX_ENTRY);
		long directory = entry + array(8);
		long capacity = array(raw + raw / 128 + 1024);
		long retained = directory + 64 + capacity;
		long peak = retained + 96 + 32 + 512 + array(8192) + array(raw);
		assertEquals(List.of(directory + 64 + 96 + 32, peak, retained, entry), grants.subList(2, 6));
		assertEquals(0L, grants.getLast());
		try (RasterContainer raster = open(path)) {
			grants.clear();
			Tile decoded = raster.readTile(0, 0, grants::add);
			long base = 512 + array(1) + array(compressed.length);
			long layers = 96 + 4 * array(2 * NODES) + 4 * array(NODES) + array(4 * NODES);
			long fixed = base + array(16 * NODES + 4) + array(9 * 8) + layers;
			long joined = 32 + 2 * array(3 * 8);
			long readPeak = fixed + array(3 * 16) + joined;
			assertEquals(List.of(base, fixed, readPeak, layers + joined), grants);
			assertEquals(layers + joined, decoded.bytes());
			assertArrayEquals(joins.keys(), decoded.joins().keys());
			assertArrayEquals(joins.heights(), decoded.joins().heights());
			grants.clear();
			assertThrows(IllegalStateException.class, () -> raster.readTile(0, 0, bytes -> {
				grants.add(bytes);
				if (bytes == readPeak) throw new IllegalStateException("denied joins");
			}));
			assertEquals(List.of(base, fixed, readPeak, 0L), grants);
		}
	}

	private static StoredForm singleRow(int width, StoredForm.Tile... tiles) {
		var core = new StoredForm.Header(StoredForm.VERSION, 0, 0, 1, width, 1, 63, new ReadParameters());
		int cells = Math.ceilDiv(width - 1, ChannelVectors.INDEX_CELL) + 1;
		float[] f = new float[0];
		int[] empty = new int[0];
		var vectors = ChannelVectors.of(new int[] {0}, f, f, f, f, f, empty, empty, new byte[0], f, empty, 0, 0,
			cells, 1, new int[cells + 1], empty);
		return new StoredForm(core, tiles, vectors);
	}

	@Test
	void packedJoinsRemainChargedEvenWhenTheCodecWouldRejectThem() {
		var limits = new ArtifactLimits(1000, 19);
		var joins = new RasterContainer.JoinedColumns(new long[] {0}, new double[] {-0.0});
		var full = new Tile(new short[NODES], new byte[NODES], new short[NODES], new short[NODES], new byte[NODES],
			new byte[NODES], new byte[NODES], new float[NODES], new short[NODES], joins);
		full.flags()[2 * EDGE + 2] = 3;
		full.lake()[2 * EDGE + 2] = 1;
		var form = singleRow(1, StoredFormFiles.toStoredTile(0, 0, full));
		long base = array(8) + 128 + 4 * array(2 * NODES) + 5 * array(NODES) + array(4 * NODES);
		long actual = RasterContainer.actualRasterColumnsBytes(form);
		assertEquals(base + 32 + 2 * array(8), actual);
		long bound = RasterContainer.aprioriRasterColumnsBytes(1, 1, 1, limits);
		assertEquals(base + 32 + 2 * array(4 * 8), bound);
		assertTrue(bound >= actual);
		assertThrows(IllegalArgumentException.class, () -> RasterContainer.actualWriteBytes(form, 1, limits));
		assertThrows(IllegalArgumentException.class, () -> RasterContainer.actualReadBytes(form, limits));
	}

	@Test
	void composedRasterBoundsCoverBatchOverlapAndVerification() throws IOException {
		int first = 2 * EDGE + 2;
		byte[] flags = new byte[NODES];
		flags[first] = 3;
		short[] lake = new short[NODES];
		lake[first] = 1;
		var joins = new RasterContainer.JoinedColumns(new long[] {0, 1}, new double[] {0.25, -0.0});
		var full = new Tile(new short[NODES], flags, new short[NODES], lake, new byte[NODES], new byte[NODES],
			new byte[NODES], new float[NODES], new short[NODES], joins);
		var tiles = new StoredForm.Tile[33];
		tiles[0] = StoredFormFiles.toStoredTile(0, 0, full);
		for (int x : new int[] {1, 32}) {
			byte[] owned = new byte[NODES];
			owned[first] = 1;
			tiles[x] = new StoredForm.Tile(x, 0, new short[NODES], null, owned, null);
		}
		var form = singleRow(4097, tiles);
		var core = form.header;
		var header = StoredFormFiles.rasterHeader(DOMAIN, 192, HEADER.inputContentHash(), core, HEADER.storedFormHash());
		long allLayers = 128 + 4 * array(2 * NODES) + 5 * array(NODES) + array(4 * NODES);
		long minimal = 128 + array(2 * NODES) + array(NODES);
		long columns = RasterContainer.actualRasterColumnsBytes(form);
		assertEquals(array(33 * 8) + allLayers + 32 + 2 * array(2 * 8) + 2 * minimal, columns);
		long maximum = RasterContainer.aprioriRasterColumnsBytes(core.width, core.height, core.spacing, LIMITS);
		// The last one-column interior admits four joins, the 32 full-width interiors admit 258 each.
		assertEquals(array(33 * 8) + 33 * allLayers + 32 * (32 + 2 * array(258 * 8)) + 32 + 2 * array(4 * 8), maximum);
		assertTrue(columns < maximum);
		var parallel = new HydrologyParallelism() {
			@Override public int workers() { return 64; }
			@Override public void forEach(int from, int to, BooleanSupplier cancelled, RangeTask task) { task.run(from, to); }
		};
		var path = this.directory.resolve("composed.raster");
		List<Long> grants = new ArrayList<>();
		RasterContainer.write(path, RASTER, header, observed(StoredFormFiles.rasterTiles(form), grants::add), LIMITS, parallel, () -> false);
		long write = RasterContainer.actualWriteBytes(form, parallel.workers(), LIMITS);
		assertEquals(grants.stream().mapToLong(Long::longValue).max().orElseThrow(), write);
		assertTrue(RasterContainer.actualWriteBytes(form, 1, LIMITS) < write);
		// A full slot has at most (128 + 1) * (1 + 1) joins at this spacing.
		int upperRaw = 1 + 16 * NODES + 4 + 16 * 258;
		long upperSlot = 64 + 96 + 32 + 512 + array(8192) + array(upperRaw) + array(upperRaw + upperRaw / 128 + 1024);
		long upper = RasterContainer.aprioriWriteBytes(core.width, core.height, core.spacing, LIMITS);
		assertEquals(128 + array(INDEX_ENTRY) + array(8 * 32) + 32 * upperSlot, upper);
		assertTrue(write < upper);
		try (var raster = open(path)) {
			grants.clear();
			Tile decoded = raster.readTile(0, 0, grants::add);
			long read = RasterContainer.actualReadBytes(form, LIMITS);
			int raw = 1 + 16 * NODES + 4 + 16 * 2;
			long blob = array(raster.tileMetadata(0, 0).length());
			assertEquals(grants.get(2) - blob + array(raw + raw / 128 + 1024), read);
			assertTrue(read >= decoded.bytes() + 2 * array(NODES));
			assertTrue(read < RasterContainer.aprioriReadBytes(core.width, core.height, core.spacing, LIMITS));
			long retained = RasterContainer.actualRetainedIndexBytes(form);
			long opening = RasterContainer.actualIndexBytes(form);
			assertTrue(retained >= array(33 * INDEX_ENTRY));
			assertTrue(opening >= retained + array(RasterContainer.MAXIMUM_HEADER_BYTES) + array(raster.index().leadBytes()));
			assertTrue(opening <= RasterContainer.aprioriIndexBytes(core.width, core.height));
			assertTrue(retained <= RasterContainer.aprioriRetainedIndexBytes(core.width, core.height));
		}
		assertThrows(IllegalArgumentException.class, () -> RasterContainer.actualWriteBytes(form, 0, LIMITS));
		assertThrows(IllegalArgumentException.class, () -> RasterContainer.actualReadBytes(form, new ArtifactLimits(1000, 32)));
		assertThrows(IllegalArgumentException.class, () -> RasterContainer.aprioriIndexBytes(65536, 65536));
		assertThrows(IllegalArgumentException.class, () -> RasterContainer.aprioriReadBytes(1, 1, Double.NaN, LIMITS));
		assertTrue(RasterContainer.aprioriWriteBytes(4097, 128, 1e6, ArtifactLimits.PREVIEW) > Integer.MAX_VALUE);
	}

	@Test
	void verifiedIndexReservesOverlapBeforeReadingAndTransfersOnlyDecodedTile() throws IOException {
		byte[] flags = new byte[NODES];
		flags[2 * EDGE + 2] = 1;
		long key = 385L << 32;
		var joins = new RasterContainer.JoinedColumns(new long[] {key, key + 1}, new double[] {-0.0, 2.25});
		Tile source = new Tile(new short[NODES], flags, null, null, null, null, null, null, null, joins);
		Path path = this.directory.resolve("indexed.raster");
		RasterContainer.write(path, RASTER, HEADER, (x, z) -> x == 0 && z == 0 ? source : null, LIMITS);
		var index = RasterContainer.openIndex(path, RASTER, CODECS, LIMITS);
		long base = 512 + array(1) + array(index.tileMetadata(0, 0).length());
		long layers = 96 + array(2 * NODES) + array(NODES);
		long fixed = base + array(3 * NODES + 4) + array(9 * 8) + layers;
		long joined = 32 + 2 * array(2 * 8);
		long peak = fixed + array(2 * 16) + joined;
		List<Long> grants = new ArrayList<>();
		Path missing = this.directory.resolve("absent.raster");
		assertNull(index.readTile(missing, 1, 0, grants::add));
		assertEquals(List.of(0L), grants);
		grants.clear();
		// A denied initial grant must win even over an unreadable file.
		assertThrows(IllegalStateException.class, () -> index.readTile(missing, 0, 0, bytes -> {
			grants.add(bytes);
			if (bytes == base) throw new IllegalStateException("denied blob");
		}));
		assertEquals(List.of(base, 0L), grants);
		grants.clear();
		assertThrows(IllegalStateException.class, () -> index.readTile(path, 0, 0, bytes -> {
			grants.add(bytes);
			if (bytes == peak) throw new IllegalStateException("denied joins");
		}));
		assertEquals(List.of(base, fixed, peak, 0L), grants);
		grants.clear();
		Tile decoded = index.readTile(path, 0, 0, grants::add);
		assertEquals(List.of(base, fixed, peak, layers + joined), grants);
		assertEquals(layers + joined, decoded.bytes());
		assertTileEquals(index.readTile(path, 0, 0), decoded);
		assertArrayEquals(joins.keys(), decoded.joins().keys());
		assertArrayEquals(joins.heights(), decoded.joins().heights());
	}

	@Test
	void directCancellationPrecedesFirstRasterFetch() {
		var header = new Header(HEADER.storedFormVersion(), HEADER.prodAlgorithmVersion(), DOMAIN, 0, 0, 1, 1, 1, 63,
			List.of(), 192, 128, 2, 3, 1, 1, HEADER.storedFormHash(), HEADER.inputContentHash());
		List<String> trace = new ArrayList<>();
		// 4762d9fa: write, direct executor, then the worker before its first tile access.
		assertThrows(CancellationException.class, () -> RasterContainer.write(this.directory.resolve("cancel.raster"), RASTER, header,
			(x, z) -> {
				trace.add("fetch");
				throw new IOException("unexpected tile access");
			}, LIMITS, HydrologyParallelism.direct(), () -> {
				trace.add("check");
				return trace.size() == 3;
			}));
		assertEquals(List.of("check", "check", "check"), trace);
	}

	@Test
	void firstRasterSourceFailureFollowsWorkerOrder() {
		var header = new Header(HEADER.storedFormVersion(), HEADER.prodAlgorithmVersion(), DOMAIN, 0, 0, 1, 129, 1, 63,
			List.of(), 192, 128, 2, 3, 2, 1, HEADER.storedFormHash(), HEADER.inputContentHash());
		List<Integer> fetched = new ArrayList<>();
		List<Long> grants = new ArrayList<>();
		HydrologyParallelism reversed = new HydrologyParallelism() {
			@Override public int workers() { return 2; }
			@Override public void forEach(int from, int to, BooleanSupplier cancelled, RangeTask task) {
				for (int i = to - 1; i >= from; i--) task.run(i, i + 1);
			}
		};
		// 4762d9fa: the first dispatched range fails before the lower coordinate is requested.
		var source = observed((x, z) -> {
			fetched.add(x);
			throw new IOException("failed tile " + x);
		}, grants::add);
		var failure = assertThrows(IOException.class, () -> RasterContainer.write(this.directory.resolve("failure.raster"),
			RASTER, header, source, LIMITS, reversed, () -> false));
		assertEquals("failed tile 1", failure.getMessage());
		assertEquals(List.of(1), fetched);
		assertEquals(0L, grants.getLast());
	}

	@Test
	void rasterBatchesStayBoundedAndReleaseGrantsOnRefusal() throws IOException {
		var header = new Header(HEADER.storedFormVersion(), HEADER.prodAlgorithmVersion(), DOMAIN, 0, 0, 1, 4097, 1, 63,
			List.of(), 192, 128, 2, 3, 33, 1, HEADER.storedFormHash(), HEADER.inputContentHash());
		Tile tile = new Tile(new short[NODES], new byte[NODES], null, null);
		tile.flags()[2 * EDGE + 2] = 1;
		var tiles = new StoredForm.Tile[33];
		tiles[0] = StoredFormFiles.toStoredTile(0, 0, tile);
		tiles[32] = StoredFormFiles.toStoredTile(32, 0, tile);
		var frozen = StoredFormFiles.rasterTiles(singleRow(4097, tiles));
		List<Integer> fetched = new ArrayList<>();
		var source = new RasterContainer.TileSource() {
			@Override public StoredForm frozenForm() { return frozen.frozenForm(); }
			@Override public Tile tile(int tx, int tz) throws IOException {
				fetched.add(tx);
				return frozen.tile(tx, tz);
			}
		};
		List<Integer> batches = new ArrayList<>();
		HydrologyParallelism reversed = new HydrologyParallelism() {
			@Override public int workers() { return 64; }
			@Override public void forEach(int from, int to, BooleanSupplier cancelled, RangeTask task) {
				batches.add(to - from);
				for (int i = to - 1; i >= from; i--) task.run(i, i + 1);
			}
		};
		Path direct = this.directory.resolve("direct.raster");
		Path parallel = this.directory.resolve("parallel.raster");
		RasterContainer.write(direct, RASTER, header, (x, z) -> x == 0 || x == 32 ? tile : null, LIMITS);
		List<Long> grants = new ArrayList<>();
		RasterContainer.write(parallel, RASTER, header, observed(source, grants::add), LIMITS, reversed, () -> false);
		assertArrayEquals(Files.readAllBytes(direct), Files.readAllBytes(parallel));
		assertEquals(List.of(32, 1), batches);
		assertEquals(33, fetched.size());
		for (int i = 0; i < 32; i++) assertEquals(31 - i, fetched.get(i));
		assertEquals(32, fetched.getLast());
		int raw = 1 + 3 * NODES;
		long peak = 128 + array(INDEX_ENTRY) + array(32 * 8) + 64 + 96 + 512
			+ array(8192) + array(raw) + array(raw + raw / 128 + 1024);
		assertEquals(peak, grants.get(3));
		assertEquals(peak - array(32 * 8) + array(8), grants.get(7));
		assertEquals(0L, grants.getLast());
		batches.clear();
		fetched.clear();
		grants.clear();
		var denied = observed(source, bytes -> {
			grants.add(bytes);
			if (bytes == peak) throw new IllegalStateException("denied batch");
		});
		assertThrows(IllegalStateException.class, () -> RasterContainer.write(parallel, RASTER, header, denied, LIMITS, reversed, () -> false));
		assertTrue(batches.isEmpty());
		assertTrue(fetched.isEmpty());
		assertEquals(0L, grants.getLast());
		assertArrayEquals(Files.readAllBytes(direct), Files.readAllBytes(parallel));
	}

	private static RasterContainer.TileSource observed(RasterContainer.TileSource source, StoredFormFiles.GrantObserver grant) {
		return new RasterContainer.TileSource() {
			@Override public StoredForm frozenForm() { return source.frozenForm(); }
			@Override public Tile tile(int tx, int tz) throws IOException { return source.tile(tx, tz); }
			@Override public StoredFormFiles.GrantObserver observer() { return grant; }
		};
	}

	private static long array(int bytes) {
		return 32 + ((bytes + 15L) & ~15L);
	}

	@Test
	void concurrentReadsUseIndependentPositionsAndDecodedArrays() throws Exception {
		Fixture fixture = fixture();
		try (RasterContainer raster = open(fixture.path()); var threads = Executors.newFixedThreadPool(8)) {
			List<Callable<Void>> copies = new ArrayList<>();
			for (int worker = 0; worker < 16; worker++) {
				int shift = worker;
				copies.add(() -> {
					for (int turn = 0; turn < 18; turn++) {
						int tile = (turn + shift) % fixture.tiles().length;
						Tile decoded = readTile(raster, tile);
						if (fixture.tiles()[tile] == null) {
							assertNull(decoded);
						} else {
							assertTileEquals(fixture.tiles()[tile], decoded);
							decoded.dz()[91] ^= 1;
						}
					}
					return null;
				});
			}
			for (var completed : threads.invokeAll(copies, 30, TimeUnit.SECONDS)) completed.get();
		}
	}

	@Test
	void rejectsEnvelopeHeaderKindVersionFingerprintTruncationAndTrailingData() throws IOException {
		Fixture fixture = fixture();
		byte[] envelope = fixture.envelope();
		for (int offset : new int[] {0, 11, 12}) {
			assertOuterRasterRejected(flip(envelope, offset));
		}
		byte[] wrongKind = envelope.clone();
		wrongKind[6] = (byte) ArtifactKind.VECTORS.id();
		assertOuterRasterRejected(wrongKind);
		for (int length : new int[] {0, ENVELOPE - 1, ENVELOPE + 4, ENVELOPE + fixture.indexStart() + 3, envelope.length - 1}) {
			assertOuterRasterRejected(Arrays.copyOf(envelope, length));
		}
		assertOuterRasterRejected(Arrays.copyOf(envelope, envelope.length + 1));
		// DEFLATE is a valid generic envelope but cannot provide stable raster offsets.
		byte[] deflated = encode(RASTER, fixture.payload(), CompressionCodec.DEFLATE);
		assertEquals(CompressionCodec.DEFLATE, assertEnvelopeAccepted(deflated, RASTER, fixture.payload()));
		assertRasterOpenRejected(deflated, "must use NONE");
	}

	@Test
	void rejectsCorruptContainerHeaderWithRepairedEnvelope() throws IOException {
		byte[] payload = fixture().payload();
		assertInnerOpenRejected(flip(payload, 0), "magic");
		int unsupportedVersion = RasterContainer.PROFILE_PAYLOAD_VERSION + 1;
		byte[] future = withInt(payload, Integer.BYTES, unsupportedVersion);
		var failure = assertThrows(UnsupportedArtifactVersionException.class, () -> {
			try (RasterContainer ignored = openRepaired(future)) { }
		});
		assertEquals("payload", failure.layer());
		assertEquals(unsupportedVersion, failure.foundVersion());
		assertEquals(RasterContainer.PROFILE_PAYLOAD_VERSION, failure.supportedVersion());
		assertInnerOpenRejected(flip(payload, 18, 0x7f), "identity");
		assertInnerOpenRejected(withLong(payload, 66, Double.doubleToRawLongBits(Double.POSITIVE_INFINITY)), "geometry");
		assertInnerOpenRejected(withInt(payload, 74, Integer.MAX_VALUE), "geometry");
		assertInnerOpenRejected(withInt(payload, 90, Integer.MAX_VALUE), "parameter count");
		int firstParameterValue = 94 + 2 + HEADER.readParameters().getFirst().name().length();
		assertInnerOpenRejected(withLong(payload, firstParameterValue, Double.doubleToRawLongBits(Double.NaN)), "read parameter");
		byte[] duplicate = payload.clone();
		System.arraycopy(duplicate, 96, duplicate, firstParameterValue + 10, 11);
		assertInnerOpenRejected(duplicate, "duplicate raster read parameter");
		assertInnerOpenRejected(Arrays.copyOf(payload, 33), "header is truncated");
	}

	@Test
	void rejectsIndexGapOverlapBoundsUnknownFlagsAndTrailingDataWithRepairedEnvelope() throws IOException {
		Fixture fixture = fixture();
		byte[] payload = fixture.payload();
		int index = fixture.indexStart();
		long tileStart = ByteBuffer.wrap(payload).getLong(index);
		assertInnerOpenRejected(flip(payload, index + 7), "gap, overlap or out-of-bounds");
		assertInnerOpenRejected(withLong(payload, index, tileStart - 1), "gap, overlap or out-of-bounds");
		assertInnerOpenRejected(withLong(payload, index, Long.MAX_VALUE), "gap, overlap or out-of-bounds");
		assertInnerOpenRejected(withInt(payload, index + 8, -1), "gap, overlap or out-of-bounds");
		assertInnerOpenRejected(withInt(payload, fixture.entry(LAST) + 8, payload.length), "gap, overlap or out-of-bounds");
		assertInnerOpenRejected(flip(payload, index + 16), "unknown flags");
		assertInnerOpenRejected(flip(payload, fixture.entry(2) + 11), "gap, overlap or out-of-bounds");
		assertInnerOpenRejected(flip(payload, fixture.entry(2) + 7), "Absent raster tile");
		assertInnerOpenRejected(Arrays.copyOf(payload, index + 5 * INDEX_ENTRY), "index exceeds");
		assertInnerOpenRejected(Arrays.copyOf(payload, payload.length + 1), "trailing data");
	}

	@Test
	void rejectsEachOfThreeDamagedTilesOnlyWhenReadAfterOuterRepair() throws IOException {
		Fixture fixture = fixture();
		for (int tile : PRESENT) {
			int position = (int) ByteBuffer.wrap(fixture.payload()).getLong(fixture.entry(tile));
			assertOuterRasterRejected(flip(fixture.envelope(), ENVELOPE + position));
			byte[] payload = flip(fixture.payload(), position);
			try (RasterContainer raster = openRepaired(payload)) {
				assertTrue(metadata(raster, tile).present());
				for (int neighbor : PRESENT) {
					if (neighbor != tile) assertTileEquals(fixture.tiles()[neighbor], readTile(raster, neighbor));
				}
				assertTileRejected(raster, tile, "CRC32C");
			}
		}
	}

	@Test
	void rejectsFalseTileChecksumWithValidFrame() throws IOException {
		Fixture fixture = fixture();
		byte[] payload = flip(fixture.payload(), fixture.entry(LAST) + 12);
		try (RasterContainer raster = openRepaired(payload)) {
			assertArrayEquals(referenceTile(fixture.tiles()[LAST]), inflate(frame(payload, metadata(raster, LAST))));
			assertTileRejected(raster, LAST, "CRC32C");
		}
	}

	@Test
	void rejectsCompleteFrameWithShortInflatedTile() throws IOException {
		Fixture fixture = fixture();
		byte[] raw = referenceTile(fixture.tiles()[LAST]);
		assertEquals(0, raw[raw.length - 1]);
		byte[] blob = deflate(Arrays.copyOf(raw, raw.length - 1));
		assertEquals(raw.length - 1, inflate(blob).length);
		try (RasterContainer raster = openRepaired(replaceLastFrame(fixture, blob))) {
			assertTileRejected(raster, LAST, "inflated length");
		}
	}

	@Test
	void rejectsCompleteFrameWithLongInflatedTile() throws IOException {
		Fixture fixture = fixture();
		byte[] raw = referenceTile(fixture.tiles()[LAST]);
		byte[] blob = deflate(Arrays.copyOf(raw, raw.length + 1));
		assertEquals(raw.length + 1, inflate(blob).length);
		try (RasterContainer raster = openRepaired(replaceLastFrame(fixture, blob))) {
			assertTileRejected(raster, LAST, "inflated length");
		}
	}

	@Test
	void rejectsTileFrameTrailingDataLayerMaskAndInconsistentFlags() throws IOException {
		Fixture fixture = fixture();
		byte[] blob;
		try (RasterContainer raster = open(fixture.path())) {
			blob = frame(fixture.payload(), metadata(raster, LAST));
		}
		byte[] raw = inflate(blob);
		try (RasterContainer raster = openRepaired(replaceLastFrame(fixture, Arrays.copyOf(blob, blob.length + 1)))) {
			assertTileRejected(raster, LAST, "frame is incomplete or has trailing data");
		}
		// The mask claims a belt correction layer whose samples are absent.
		try (RasterContainer raster = openRepaired(replaceLastFrame(fixture, deflate(flip(raw, 0, 64))))) {
			assertTileRejected(raster, LAST, "inflated length does not match its layers");
		}
		byte[] absentLake = Arrays.copyOf(raw, raw.length - 2 * NODES);
		absentLake[0] &= ~2;
		try (RasterContainer raster = openRepaired(replaceLastFrame(fixture, deflate(absentLake)))) {
			assertTileRejected(raster, LAST, "missing a required layer");
		}
		int f = fixture.entry(LAST) + 17;
		try (RasterContainer raster = openRepaired(flip(fixture.payload(), f, RasterContainer.ALL_OWNED))) {
			assertTileRejected(raster, LAST, "flags do not match the index");
		}
	}

	/** The union of eight nodes at a time says and refuses what a walk from node to node does, on tiles of every width at the edge. */
	@Test
	void theCheckOfATileSeesEveryNode() throws IOException {
		var random = new Random(27182);
		Path path = this.directory.resolve("checked.raster");
		int accepted = 0, refused = 0;
		for (int edge : new int[] {1, 7, 8, 9, 13, 120, 127, 128}) {
			Header header = new Header(HEADER.storedFormVersion(), HEADER.prodAlgorithmVersion(), DOMAIN, 0, 0, 12, 128 + edge, edge, 63.5, List.of(),
				192, 128, 2, 3, 2, 1, HEADER.storedFormHash(), HEADER.inputContentHash());
			for (int round = 0; round < 24; round++) {
				Tile tile = marked(random, edge, round);
				String expected = walked(tile, edge);
				try {
					RasterContainer.write(path, RASTER, header, (x, z) -> x == 1 ? tile : null, LIMITS);
				} catch (ArtifactRejectedException refusal) {
					assertEquals(expected, refusal.getMessage(), "width " + edge + " round " + round);
					refused++;
					continue;
				}
				try (RasterContainer raster = open(path)) {
					assertEquals(expected, "" + raster.tileMetadata(1, 0).flags(), "width " + edge + " round " + round);
					Tile read = raster.readTile(1, 0);
					assertTileEquals(tile, read);
					assertArrayEquals(tile.flags2(), read.flags2());
					for (int i = 0; tile.landLaid() != null && i < NODES; i++) {
						assertEquals(Float.floatToRawIntBits(tile.landLaid()[i]), Float.floatToRawIntBits(read.landLaid()[i]));
					}
				}
				accepted++;
			}
		}
		assertTrue(accepted > 60 && refused > 60, accepted + " accepted, " + refused + " refused");
	}

	/** The same refusals where a stored tile was damaged but its frame and checksum are whole. */
	@Test
	void refusesAStoredTileWithAWrongLakeIndexOrWithoutAnOwnedNode() throws IOException {
		Fixture fixture = fixture();
		byte[] raw = referenceTile(fixture.tiles()[LAST]);
		int node = 2 * EDGE + 2, flags = 1 + 2 * NODES + node, lake = 1 + 5 * NODES + 2 * node;
		var damages = List.of(flip(raw, lake + 1, 4), flip(raw, lake + 3, 4), flip(raw, lake, 0x80), flip(raw, flags, 1), flip(flip(raw, flags, 1), lake + 1, 4));
		var words = List.of("Raster tile has an invalid lake index", "Raster tile has an invalid lake index", "Raster tile has an invalid lake index",
			"Present raster tile has no owned interior node", "Present raster tile has no owned interior node");
		for (int i = 0; i < damages.size(); i++) {
			try (RasterContainer raster = openRepaired(replaceLastFrame(fixture, deflate(damages.get(i))))) {
				var failure = assertThrows(ArtifactRejectedException.class, () -> readTile(raster, LAST));
				assertEquals(words.get(i), failure.getMessage(), "damage " + i);
			}
		}
	}

	/** Mostly one kind of node with a single other one anywhere, the layers that such a tile needs, and now and then one that it does not. */
	private static Tile marked(Random random, int edge, int round) {
		byte[] flags = new byte[NODES], flags2 = round % 3 == 0 ? new byte[NODES] : null;
		Arrays.fill(flags, (byte) (round % 4 == 0 ? 0 : round % 4 == 1 ? 64 : 65));
		int node = random.nextInt(3) == 0 ? NODES - 1 - random.nextInt(9) : (2 + random.nextInt(edge)) * EDGE + 2 + random.nextInt(edge);
		flags[node] ^= (byte) (1 << random.nextInt(8));
		if (round % 4 == 0 && random.nextBoolean()) flags[(1 + edge) * EDGE + 1 + edge] |= 1;
		if (flags2 != null) flags2[random.nextInt(NODES)] = (byte) (1 << random.nextInt(8));
		boolean wet = false, floor = false;
		for (int i = 0; i < NODES; i++) {
			wet |= (flags[i] & 2) != 0;
			floor |= (flags[i] & 14) != 0 || flags2 != null && (flags2[i] & (4 | 3 | 128)) != 0;
		}
		short[] lake = wet != (random.nextInt(9) == 0) ? new short[NODES] : null;
		if (lake != null) for (int i = 0; i < NODES; i++) if ((flags[i] & 2) != 0) lake[i] = 7;
		if (lake != null && random.nextInt(4) == 0) lake[random.nextInt(NODES)] = (short) random.nextInt(-2, 3);
		float[] laid = round % 5 == 0 ? new float[NODES] : null;
		if (laid != null) for (int i = 0; i < NODES; i++) laid[i] = Float.intBitsToFloat(random.nextInt());
		short[] heights = new short[NODES];
		for (int i = 0; i < NODES; i++) heights[i] = (short) random.nextInt();
		return new Tile(heights, flags, floor != (random.nextInt(9) == 0) ? heights : null, lake, null, null, flags2, laid, null, null);
	}

	/** The check as it was read up to 0.0.13.1, one node after the other: the flags of the index, or the words of the refusal. */
	private static String walked(Tile tile, int edge) {
		boolean anyOwned = false, allOwned = true, allOcean = true;
		for (int z = 2; z < 2 + edge; z++) {
			for (int x = 2; x < 2 + edge; x++) {
				int flags = tile.flags()[z * EDGE + x];
				anyOwned |= (flags & 1) != 0;
				allOwned &= (flags & 1) != 0;
				allOcean &= (flags & 64) != 0;
			}
		}
		if (!anyOwned) return "Present raster tile has no owned interior node";
		boolean water = false, floor = false, lake = false;
		for (int i = 0; i < NODES; i++) {
			int flags = tile.flags()[i];
			boolean lakeNode = (flags & 2) != 0;
			water |= (flags & 18) != 0;
			floor |= (flags & 14) != 0 || tile.flags2() != null && (tile.flags2()[i] & (4 | 3 | 128)) != 0;
			lake |= lakeNode;
			if (tile.lake() != null && (lakeNode ? tile.lake()[i] <= 0 : tile.lake()[i] != 0)) return "Raster tile has an invalid lake index";
		}
		if (floor != (tile.zFinal() != null) || lake != (tile.lake() != null)) return "Raster tile is missing a required layer or has an unused layer";
		return "" + ((allOwned ? RasterContainer.ALL_OWNED : 0) | (water ? RasterContainer.HAS_WATER : 0) | (floor ? RasterContainer.HAS_FLOOR : 0)
			| (allOcean ? RasterContainer.ALL_OCEAN : 0));
	}

	@Test
	void failedWritePreservesTargetAndRemovesItsTemporaryFile() throws IOException {
		Fixture fixture = fixture();
		IOException failure = assertThrows(IOException.class, () -> RasterContainer.write(fixture.path(), RASTER, HEADER, (x, z) -> {
			if (x == 1) throw new IOException("injected tile source failure");
			return fixture.tiles()[0];
		}, LIMITS));
		assertEquals("injected tile source failure", failure.getMessage());
		assertArrayEquals(fixture.envelope(), Files.readAllBytes(fixture.path()));
		try (var files = Files.list(this.directory)) {
			assertEquals(List.of(fixture.path()), files.toList());
		}
	}

	@Test
	void vectorsRoundTripAllTypesInOrderWithRawBitsAndStableEnvelope() throws IOException {
		VectorsArtifactSerializer serializer = new VectorsArtifactSerializer();
		Vectors source = vectors();
		var store = new HydrologyArtifactStore(this.directory, LIMITS, CODECS, CompressionCodec.NONE);
		assertEquals(CompressionCodec.DEFLATE, store.write(VECTORS, source, serializer, CompressionCodec.DEFLATE));
		Path path = store.directory().resolve(VECTORS.fileName());
		byte[] envelope = Files.readAllBytes(path);
		byte[] payload = serializer.serialize(source);
		assertEquals(CompressionCodec.DEFLATE, assertEnvelopeAccepted(envelope, VECTORS, payload));
		assertArrayEquals(referenceVectors(), payload);
		var prefix = new ByteArrayInputStream(payload);
		var header = VectorsArtifactSerializer.readHeader(prefix);
		assertEquals(DOMAIN, header.domainId());
		assertEquals(RASTER.fingerprint(), header.rasterFingerprint());
		assertEquals(VectorsArtifactSerializer.MAXIMUM_HEADER_BYTES, payload.length - prefix.available());

		Vectors read = store.readRequired(VECTORS, serializer);
		assertEquals(source.domainId(), read.domainId());
		assertEquals(source.rasterFingerprint(), read.rasterFingerprint());
		assertEquals(source.arrays().stream().map(NamedArray::name).toList(), read.arrays().stream().map(NamedArray::name).toList());
		float[] floats = (float[]) read.arrays().get(1).values();
		assertEquals(0x7fc01234, Float.floatToRawIntBits(floats[0]));
		assertEquals(0x80000000, Float.floatToRawIntBits(floats[1]));
		double[] doubles = (double[]) read.arrays().get(2).values();
		assertEquals(0xfff8000000001234L, Double.doubleToRawLongBits(doubles[0]));
		assertEquals(0x8000000000000000L, Double.doubleToRawLongBits(doubles[1]));
		assertArrayEquals(payload, serializer.serialize(read));
		store.write(VECTORS, read, serializer, CompressionCodec.DEFLATE);
		assertArrayEquals(envelope, Files.readAllBytes(path));
	}

	@Test
	void vectorsRejectCorruptEnvelopeAndMalformedNamedArraysWithValidEnvelopes() throws IOException {
		byte[] payload = referenceVectors();
		byte[] envelope = encode(VECTORS, payload, CompressionCodec.DEFLATE);
		assertEnvelopeRejected(flip(envelope, ENVELOPE), VECTORS);
		assertVectorsRejected(flip(payload, 0), "magic");
		int unsupportedVersion = VectorsArtifactSerializer.SEMANTIC_VERSION + 1;
		assertVectorsRejected(withInt(payload, Integer.BYTES, unsupportedVersion), "version " + unsupportedVersion + " is unsupported");
		assertVectorsRejected(withInt(payload, 74, -1), "array count");
		assertVectorsRejected(flip(payload, 80, 0x7f), "array name");
		assertVectorsRejected(flip(payload, 81, 0x7f), "array type");
		assertVectorsRejected(withInt(payload, 82, -1), "array length");
		assertVectorsRejected(withInt(payload, 82, Integer.MAX_VALUE), "array length");
		assertVectorsRejected(flip(payload, 100, 'f' ^ 'i'), "duplicate vectors array name");
		assertVectorsRejected(Arrays.copyOf(payload, payload.length - 3), "array length");
		assertVectorsRejected(Arrays.copyOf(payload, payload.length + 1), "trailing data");
		assertThrows(IllegalArgumentException.class, () -> new NamedArray("booleanFlag", new boolean[] {true}));
	}

	private Fixture fixture() throws IOException { return fixture(HEADER); }

	private Fixture fixture(Header header) throws IOException {
		Tile[] tiles = new Tile[6];
		short[] dz = new short[NODES];
		Random random = new Random(31415);
		for (int i = 0; i < dz.length; i++) dz[i] = (short) random.nextInt();
		byte[] owned = new byte[NODES];
		for (int z = 2; z < 130; z++) Arrays.fill(owned, z * EDGE + 2, z * EDGE + 130, (byte) 1);
		owned[50 * EDGE + 50] |= 4;
		short[] floor = dz.clone();
		tiles[0] = new Tile(dz, owned, floor, null);
		byte[] ocean = new byte[NODES];
		for (int z = 2; z < 130; z++) Arrays.fill(ocean, z * EDGE + 2, z * EDGE + 130, (byte) 64);
		ocean[2 * EDGE + 2] |= 1;
		tiles[1] = new Tile(new short[NODES], ocean, null, null);
		byte[] lakeFlags = new byte[NODES];
		lakeFlags[2 * EDGE + 2] = 3;
		short[] lake = new short[NODES];
		lake[2 * EDGE + 2] = 4;
		tiles[LAST] = new Tile(new short[NODES], lakeFlags, new short[NODES], lake);
		Path path = this.directory.resolve("fixture.raster");
		RasterContainer.write(path, RASTER, header, (x, z) -> tiles[z * 3 + x], LIMITS);
		byte[] envelope = Files.readAllBytes(path);
		return new Fixture(path, envelope, ArtifactEnvelope.decode(envelope, RASTER, CODECS, LIMITS), tiles, referenceHeader().length);
	}

	private static byte[] referenceHeader() throws IOException { return referenceHeader(StoredFormFiles.PROD_ALGORITHM_VERSION); }

	private static byte[] referenceHeader(int producer) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeInt(0x52544652);
			out.writeInt(RasterContainer.SEMANTIC_VERSION);
			out.writeInt(StoredFormFiles.STORED_FORM_VERSION);
			out.writeInt(producer);
			out.writeUTF(DOMAIN);
			out.writeDouble(-192.25);
			out.writeDouble(384.5);
			out.writeDouble(12.0);
			out.writeInt(257);
			out.writeInt(129);
			out.writeDouble(63.5);
			out.writeInt(2);
			out.writeUTF("waterSearch");
			out.writeDouble(16.0);
			out.writeUTF("edgeDepth__");
			out.writeDouble(-0.0);
			for (int n : new int[] {192, 128, 2, 3, 3, 2}) out.writeInt(n);
			out.write(HEADER.storedFormHash().bytes());
			out.write(HEADER.inputContentHash().bytes());
		}
		return bytes.toByteArray();
	}

	private static byte[] referenceTile(Tile tile) throws IOException { return referenceTile(tile, true); }

	private static byte[] referenceTile(Tile tile, boolean predicted) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeByte((tile.zFinal() == null ? 0 : 1) | (tile.lake() == null ? 0 : 2));
			for (short value : tile.dz()) out.writeShort(value);
			out.write(tile.flags());
			if (tile.zFinal() != null && predicted) out.write(referenceDifferences(tile.zFinal()));
			else if (tile.zFinal() != null) for (short value : tile.zFinal()) out.writeShort(value);
			if (tile.lake() != null) for (short value : tile.lake()) out.writeShort(value);
		}
		return bytes.toByteArray();
	}

	/** Of each height the west one, or the north one in the first column, plus the slope from north-west to north; 0 before the first. */
	private static byte[] referenceDifferences(short[] heights) {
		byte[] bytes = new byte[2 * NODES];
		for (int i = 0; i < NODES; i++) {
			int guess = i == 0 ? 0 : i < EDGE ? heights[i - 1] : i % EDGE == 0 ? heights[i - EDGE]
				: heights[i - 1] + heights[i - EDGE] - heights[i - EDGE - 1];
			int difference = Math.floorMod(heights[i] - guess + 32768, 65536) - 32768;
			int coded = difference < 0 ? -2 * difference - 1 : 2 * difference;
			bytes[i] = (byte) (coded / 256);
			bytes[NODES + i] = (byte) (coded % 256);
		}
		return bytes;
	}

	private static Vectors vectors() {
		return new Vectors(DOMAIN, RASTER.fingerprint(), List.of(
			new NamedArray("i", new int[] {Integer.MIN_VALUE, 5, Integer.MAX_VALUE}),
			new NamedArray("f", new float[] {Float.intBitsToFloat(0x7fc01234), -0.0f}),
			new NamedArray("d", new double[] {Double.longBitsToDouble(0xfff8000000001234L), -0.0}),
			new NamedArray("s", new short[] {Short.MIN_VALUE, Short.MAX_VALUE}),
			new NamedArray("b", new byte[0]),
			new NamedArray("l", new long[] {Long.MIN_VALUE, Long.MAX_VALUE})));
	}

	private static byte[] referenceVectors() throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeInt(0x52544656);
			out.writeInt(VectorsArtifactSerializer.SEMANTIC_VERSION);
			out.writeUTF(DOMAIN);
			out.write(RASTER.fingerprint().bytes());
			out.writeInt(6);
			out.writeUTF("i"); out.writeByte(1); out.writeInt(3);
			out.writeInt(Integer.MIN_VALUE); out.writeInt(5); out.writeInt(Integer.MAX_VALUE);
			out.writeUTF("f"); out.writeByte(2); out.writeInt(2);
			out.writeInt(0x7fc01234); out.writeInt(0x80000000);
			out.writeUTF("d"); out.writeByte(3); out.writeInt(2);
			out.writeLong(0xfff8000000001234L); out.writeLong(0x8000000000000000L);
			out.writeUTF("s"); out.writeByte(4); out.writeInt(2);
			out.writeShort(Short.MIN_VALUE); out.writeShort(Short.MAX_VALUE);
			out.writeUTF("b"); out.writeByte(5); out.writeInt(0);
			out.writeUTF("l"); out.writeByte(6); out.writeInt(2);
			out.writeLong(Long.MIN_VALUE); out.writeLong(Long.MAX_VALUE);
		}
		return bytes.toByteArray();
	}

	private void assertOuterRasterRejected(byte[] envelope) throws IOException {
		assertEnvelopeRejected(envelope, RASTER);
		assertRasterOpenRejected(envelope, "");
	}

	private void assertInnerOpenRejected(byte[] payload, String reason) throws IOException {
		byte[] envelope = encode(RASTER, payload, CompressionCodec.NONE);
		assertEnvelopeAccepted(envelope, RASTER, payload);
		assertRasterOpenRejected(envelope, reason);
	}

	private void assertRasterOpenRejected(byte[] envelope, String reason) throws IOException {
		Path path = Files.write(this.directory.resolve("mutated.raster"), envelope);
		var failure = assertThrows(ArtifactRejectedException.class, () -> {
			try (RasterContainer ignored = open(path)) { }
		}, reason);
		assertTrue(failure.getMessage().contains(reason), failure::getMessage);
	}

	private RasterContainer openRepaired(byte[] payload) throws IOException {
		byte[] envelope = encode(RASTER, payload, CompressionCodec.NONE);
		assertEnvelopeAccepted(envelope, RASTER, payload);
		return open(Files.write(this.directory.resolve("repaired.raster"), envelope));
	}

	private static void assertVectorsRejected(byte[] payload, String reason) throws IOException {
		byte[] envelope = encode(VECTORS, payload, CompressionCodec.DEFLATE);
		assertEnvelopeAccepted(envelope, VECTORS, payload);
		var failure = assertThrows(ArtifactRejectedException.class, () -> new VectorsArtifactSerializer().deserialize(payload), reason);
		assertTrue(failure.getMessage().contains(reason), failure::getMessage);
	}

	private static CompressionCodec assertEnvelopeAccepted(byte[] envelope, ArtifactKey key, byte[] payload) throws IOException {
		ByteArrayOutputStream streamed = new ByteArrayOutputStream();
		var header = ArtifactStreams.verify(new ByteArrayInputStream(envelope), key, CODECS, LIMITS, streamed);
		assertArrayEquals(payload, ArtifactEnvelope.decode(envelope, key, CODECS, LIMITS));
		assertArrayEquals(payload, streamed.toByteArray());
		assertEquals(ArtifactFingerprint.hash(payload), header.payloadHash());
		return header.codec();
	}

	private static void assertEnvelopeRejected(byte[] envelope, ArtifactKey key) {
		assertThrows(ArtifactRejectedException.class, () -> ArtifactEnvelope.decode(envelope, key, CODECS, LIMITS));
		assertThrows(ArtifactRejectedException.class, () -> ArtifactStreams.verify(new ByteArrayInputStream(envelope), key, CODECS, LIMITS));
	}

	private static void assertTileRejected(RasterContainer raster, int index, String reason) {
		var failure = assertThrows(ArtifactRejectedException.class, () -> readTile(raster, index), reason);
		assertTrue(failure.getMessage().contains(reason), failure::getMessage);
	}

	private static void assertTileEquals(Tile expected, Tile actual) {
		assertArrayEquals(expected.dz(), actual.dz());
		assertArrayEquals(expected.flags(), actual.flags());
		assertArrayEquals(expected.zFinal(), actual.zFinal());
		assertArrayEquals(expected.lake(), actual.lake());
	}

	private static RasterContainer open(Path path) throws IOException {
		return RasterContainer.open(path, RASTER, CODECS, LIMITS);
	}

	private static TileMetadata metadata(RasterContainer raster, int index) {
		return raster.tileMetadata(index % 3, index / 3);
	}

	private static Tile readTile(RasterContainer raster, int index) throws IOException {
		return raster.readTile(index % 3, index / 3);
	}

	private static byte[] encode(ArtifactKey key, byte[] payload, CompressionCodec codec) throws IOException {
		return ArtifactEnvelope.encode(key, payload, CODECS.require(codec), LIMITS);
	}

	private static byte[] frame(byte[] payload, TileMetadata entry) {
		return Arrays.copyOfRange(payload, (int) entry.offset(), (int) entry.offset() + entry.length());
	}

	private static byte[] inflate(byte[] blob) throws IOException {
		try (var input = new InflaterInputStream(new ByteArrayInputStream(blob))) {
			return input.readAllBytes();
		}
	}

	private static byte[] deflate(byte[] raw) throws IOException { return deflate(raw, 6); }

	private static byte[] deflate(byte[] raw, int level) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		Deflater deflater = new Deflater(level);
		try (var output = new DeflaterOutputStream(bytes, deflater)) {
			output.write(raw);
		} finally {
			deflater.end();
		}
		return bytes.toByteArray();
	}

	private static int crc(byte[] bytes) {
		CRC32C value = new CRC32C();
		value.update(bytes);
		return (int) value.getValue();
	}

	private static byte[] replaceLastFrame(Fixture fixture, byte[] blob) {
		int entry = fixture.entry(LAST);
		int offset = (int) ByteBuffer.wrap(fixture.payload()).getLong(entry);
		byte[] payload = Arrays.copyOf(fixture.payload(), offset + blob.length);
		System.arraycopy(blob, 0, payload, offset, blob.length);
		ByteBuffer.wrap(payload).putInt(entry + 8, blob.length).putInt(entry + 12, crc(blob));
		return payload;
	}

	private static byte[] flip(byte[] bytes, int position) {
		return flip(bytes, position, 1);
	}

	private static byte[] flip(byte[] bytes, int position, int mask) {
		byte[] result = bytes.clone();
		result[position] ^= mask;
		return result;
	}

	private static byte[] withInt(byte[] bytes, int position, int n) {
		byte[] result = bytes.clone();
		ByteBuffer.wrap(result).putInt(position, n);
		return result;
	}

	private static byte[] withLong(byte[] bytes, int position, long n) {
		byte[] result = bytes.clone();
		ByteBuffer.wrap(result).putLong(position, n);
		return result;
	}

	private record Fixture(Path path, byte[] envelope, byte[] payload, Tile[] tiles, int indexStart) {
		int entry(int i) {
			return this.indexStart + i * INDEX_ENTRY;
		}
	}
}
