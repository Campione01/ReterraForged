package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.zip.CRC32C;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** The RASTER v1 format; owns the shared read channel until closed. */
public final class RasterContainer implements AutoCloseable {
	public static final int SEMANTIC_VERSION = 1;
	public static final int TILE = 128;
	public static final int APRON_LOW = 2;
	public static final int APRON_HIGH = 3;
	public static final int EDGE = TILE + APRON_LOW + APRON_HIGH;
	public static final int ALL_OWNED = 1;
	public static final int HAS_WATER = 2;
	public static final int HAS_FLOOR = 4;
	public static final int ALL_OCEAN = 8;

	private static final int MAGIC = 0x52544652;
	private static final int INDEX_ENTRY_BYTES = Long.BYTES + 2 * Integer.BYTES + Short.BYTES;
	private static final int INDEX_FLAGS = ALL_OWNED | HAS_WATER | HAS_FLOOR | ALL_OCEAN;
	private static final int MAX_PARAMETERS = 64;
	static final int MAX_NAME_LENGTH = 64;
	static final int DOMAIN_ID_LENGTH = 32;
	public static final int MAXIMUM_HEADER_BYTES = 16 + 2 + DOMAIN_ID_LENGTH + 4 * Double.BYTES + 3 * Integer.BYTES
		+ MAX_PARAMETERS * (2 + MAX_NAME_LENGTH + Double.BYTES) + 6 * Integer.BYTES + 2 * ArtifactFingerprint.BYTE_LENGTH;

	private static final int NODE_COUNT = EDGE * EDGE;
	private static final int OWNED = 1;
	private static final int LAKE = 2;
	private static final int FLOOR = LAKE | 4 | 8;
	private static final int SECONDARY_FLOOR = StoredForm.DEPOSIT | StoredForm.TERRACE_MASK | StoredForm.ENTRENCHED;
	private static final int WATER = LAKE | 16;
	private static final int OCEAN = 64;
	private static final Layer[] LAYERS = Layer.values();
	private static final int LEGACY_LAYER_MASK = Layer.Z_FINAL.presentBit | Layer.LAKE.presentBit | Layer.ROCK.presentBit
		| Layer.ALLUVIUM.presentBit | Layer.FLAGS2.presentBit | Layer.LAND_LAID.presentBit;
	private static final int FIXED_LAYER_MASK = LEGACY_LAYER_MASK | Layer.BELT.presentBit;
	private static final int TERRACE_ALGORITHM = 11;
	private static final int HAS_JOINS = 128;
	private static final int JOIN_BYTES = Long.BYTES + Double.BYTES;
	private static final int MAXIMUM_TILE_BATCH = 32;
	private static final DeflateArtifactCompression TILE_COMPRESSION = new DeflateArtifactCompression(Deflater.BEST_SPEED);

	private final FileChannel channel;
	private final VerifiedIndex verifiedIndex;

	private RasterContainer(FileChannel channel, VerifiedIndex verifiedIndex) {
		this.channel = channel;
		this.verifiedIndex = verifiedIndex;
	}

	public record ReadParameter(String name, double value) {
		public ReadParameter {
			if (!validName(name) || !Double.isFinite(value)) {
				throw new IllegalArgumentException("Invalid raster read parameter: " + name);
			}
		}
	}

	public record Header(int storedFormVersion, int prodAlgorithmVersion, String domainId, double originX, double originZ,
		double spacing, int width, int height, double seaLevel, List<ReadParameter> readParameters, int unitsPerNormalized,
		int tile, int apronLow, int apronHigh, int tilesX, int tilesZ, ArtifactFingerprint storedFormHash,
		ArtifactFingerprint inputContentHash) {
		public Header {
			if (storedFormVersion <= 0 || prodAlgorithmVersion <= 0 || !validDomainId(domainId)) {
				throw new IllegalArgumentException("Invalid raster identity or producer version");
			}
			if (!Double.isFinite(originX) || !Double.isFinite(originZ) || !Double.isFinite(seaLevel) || !Double.isFinite(spacing)
				|| spacing <= 0 || width < 1 || height < 1 || (long) width * height > Integer.MAX_VALUE
				|| !Double.isFinite(originX + (width - 1) * spacing) || !Double.isFinite(originZ + (height - 1) * spacing)
				|| unitsPerNormalized <= 0 || tile != TILE || apronLow != APRON_LOW || apronHigh != APRON_HIGH
				|| tilesX != (width - 1) / TILE + 1 || tilesZ != (height - 1) / TILE + 1) {
				throw new IllegalArgumentException("Invalid raster geometry or units");
			}
			if (readParameters == null || readParameters.size() > MAX_PARAMETERS) {
				throw new IllegalArgumentException("Invalid raster read parameter count");
			}
			Set<String> names = new HashSet<>();
			for (ReadParameter parameter : readParameters) {
				if (parameter == null || !names.add(parameter.name())) {
					throw new IllegalArgumentException("Null or duplicate raster read parameter");
				}
			}
			readParameters = List.copyOf(readParameters);
			if (storedFormHash == null || inputContentHash == null) {
				throw new IllegalArgumentException("Raster content hashes are required");
			}
		}
	}

	/** Sorted world-column keys and exact finishing heights owned by the tile. */
	public record JoinedColumns(long[] keys, double[] heights) {
		public JoinedColumns {
			if (keys == null || heights == null || keys.length == 0 || keys.length != heights.length) {
				throw new IllegalArgumentException("Invalid raster join array lengths");
			}
		}
	}

	/** The arrays are owned by the caller and must not be modified while writing or using the tile. */
	public record Tile(short[] dz, byte[] flags, short[] zFinal, short[] lake, byte[] rock,
		byte[] alluvium, byte[] flags2, float[] landLaid, short[] beltCorrection, JoinedColumns joins) {
		public Tile(short[] dz, byte[] flags, short[] zFinal, short[] lake) {
			this(dz, flags, zFinal, lake, null);
		}

		public Tile(short[] dz, byte[] flags, short[] zFinal, short[] lake, byte[] rock) {
			this(dz, flags, zFinal, lake, rock, null, null, null);
		}

		public Tile(short[] dz, byte[] flags, short[] zFinal, short[] lake, byte[] rock,
			byte[] alluvium, byte[] flags2, float[] landLaid) {
			this(dz, flags, zFinal, lake, rock, alluvium, flags2, landLaid, null, null);
		}

		public Tile(short[] dz, byte[] flags, short[] zFinal, short[] lake, byte[] rock,
			byte[] alluvium, byte[] flags2, float[] landLaid, short[] beltCorrection, JoinedColumns joins) {
			this.dz = dz;
			this.flags = flags;
			this.zFinal = zFinal;
			this.lake = lake;
			this.rock = rock;
			this.alluvium = alluvium;
			this.flags2 = flags2;
			this.landLaid = landLaid;
			this.beltCorrection = beltCorrection;
			this.joins = joins;
			for (Layer layer : LAYERS) {
				Object values = layer.values.apply(this);
				if (values == null ? layer.presentBit == 0 : layer.length(values) != NODE_COUNT) {
					throw new IllegalArgumentException("Invalid raster tile layer: " + layer.name);
				}
			}
		}
	}

	public record TileMetadata(long offset, int length, int crc32c, int flags) {
		public boolean present() {
			return this.length != 0;
		}

		public boolean allOwned() {
			return (this.flags & ALL_OWNED) != 0;
		}
	}

	@FunctionalInterface
	public interface TileSource {
		/** Returns the tile at the given coordinates, or null for an absent tile. */
		Tile tile(int tx, int tz) throws IOException;
	}

	@FunctionalInterface
	public interface HeaderCheck {
		void check(Header header) throws IOException;
	}

	@FunctionalInterface
	interface VerifiedTiles<T> {
		/** Reads tiles once, in index order. */
		T read(VerifiedIndex index, TileSource tiles) throws IOException;
	}

	/** Verifies a transport frame sequentially. The index requires contiguous tiles in row-major order. */
	static <T> T readVerified(InputStream input, ArtifactKey key, ArtifactCompressionRegistry codecs, ArtifactLimits limits,
		ArtifactStreams.HeaderCheck envelopeCheck, HeaderCheck rasterCheck, VerifiedTiles<T> reader) throws IOException {
		requireRasterKey(key);
		return ArtifactStreams.consume(input, key, codecs, limits, null, () -> false, (envelope, payload) -> {
			envelopeCheck.check(envelope);
			if (envelope.codec() != CompressionCodec.NONE) throw new ArtifactRejectedException("Raster envelope must use NONE");
			var digest = ArtifactFingerprint.sha256();
			digest.update(ArtifactStreams.headerBytes(envelope));
			var lead = new DigestInputStream(new BufferedInputStream(payload, 64 * 1024), digest);
			int length = envelope.uncompressedLength();
			var frame = new ArtifactStreams.BoundedInput(lead, length);
			var header = readHeader(frame);
			rasterCheck.check(header);
			long indexSize = indexLength(header);
			if (indexSize > frame.remaining()) throw new ArtifactRejectedException("Raster tile index exceeds the payload bounds");
			var indexBytes = new byte[(int) indexSize];
			var data = new DataInputStream(frame);
			data.readFully(indexBytes);
			int tileStart = length - frame.remaining();
			ByteBuffer buffer = ByteBuffer.wrap(indexBytes);
			verifyIndex(buffer, tileStart, length, header, limits);
			lead.on(false);
			var index = new VerifiedIndex(header, buffer, ArtifactStreams.HEADER_BYTES + tileStart,
				ArtifactFingerprint.ofBytes(digest.digest()), limits);
			T result = reader.read(index, (tx, tz) -> {
				var entry = index.tileMetadata(tx, tz);
				if (!entry.present()) return null;
				if (entry.offset() != length - frame.remaining()) throw new IOException("Raster tiles must be read in index order");
				byte[] blob = new byte[entry.length()];
				data.readFully(blob);
				return index.decodePresentTile(blob, tx, tz, entry);
			});
			if (frame.remaining() != 0) throw new ArtifactRejectedException("Raster reader left unread tile data");
			return result;
		});
	}

	/** Writes a complete NONE envelope, replacing the target only after the tile index and envelope are finished. */
	public static void write(Path path, ArtifactKey key, Header header, TileSource tiles, ArtifactLimits limits) throws IOException {
		write(path, key, header, tiles, limits, HydrologyParallelism.direct(), () -> false);
	}

	/** Compresses bounded batches on the caller's workers; the caller writes every index entry in row-major order. */
	public static void write(Path path, ArtifactKey key, Header header, TileSource tiles, ArtifactLimits limits,
		HydrologyParallelism parallelism, BooleanSupplier cancelled) throws IOException {
		requireRasterKey(key);
		checkCancelled(cancelled);
		Path target = path.toAbsolutePath();
		Path temporary = Files.createTempFile(target.getParent(), ".raster-", ".tmp");
		try {
			fill(temporary, key, header, tiles, limits, parallelism, cancelled);
			checkCancelled(cancelled);
			Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	/**
	 * Writes the complete envelope to a new temporary file in {@code directory} and forces it to the disk; the file is named
	 * {@code <final name>.<random>.tmp} and is the caller's to move onto its final name or to delete. Nothing is left behind when the
	 * write fails.
	 */
	public static Path stage(Path directory, ArtifactKey key, Header header, TileSource tiles, ArtifactLimits limits,
		HydrologyParallelism parallelism, BooleanSupplier cancelled) throws IOException {
		requireRasterKey(key);
		checkCancelled(cancelled);
		Path temporary = Files.createTempFile(directory.toAbsolutePath(), key.fileName() + ".", ".tmp");
		try {
			fill(temporary, key, header, tiles, limits, parallelism, cancelled);
			checkCancelled(cancelled);
			return temporary;
		} catch (IOException | RuntimeException | Error failure) {
			try {
				Files.deleteIfExists(temporary);
			} catch (IOException cleanupFailure) {
				failure.addSuppressed(cleanupFailure);
			}
			throw failure;
		}
	}

	private static void fill(Path temporary, ArtifactKey key, Header header, TileSource tiles, ArtifactLimits limits,
		HydrologyParallelism parallelism, BooleanSupplier cancelled) throws IOException {
		byte[] headerBytes = writeHeader(header);
		long maximum = Math.min(limits.maximumEncodedBytes(), limits.maximumUncompressedBytes());
		long indexStart = headerBytes.length;
		long offset = indexStart + indexLength(header);
		if (offset > maximum) throw new IOException("Raster header and tile index exceed the configured limit");
		try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			writeFully(channel, ByteBuffer.wrap(headerBytes), ArtifactStreams.HEADER_BYTES);
			ByteBuffer entry = ByteBuffer.allocate(INDEX_ENTRY_BYTES);
			int total = Math.multiplyExact(header.tilesX(), header.tilesZ());
			int batchSize = parallelism.workers() <= 1 ? 1 : 2 * Math.min(MAXIMUM_TILE_BATCH / 2, parallelism.workers());
			for (int start = 0; start < total;) {
				int length = Math.min(batchSize, total - start);
				EncodedTile[] batch = encodeBatch(header, tiles, limits, parallelism, cancelled, start, length);
				for (EncodedTile tile : batch) {
					checkCancelled(cancelled);
					entry.clear();
					if (tile == null) {
						entry.putLong(0L).putInt(0).putInt(0).putShort((short) 0);
					} else {
						byte[] blob = tile.bytes();
						if (offset + blob.length > maximum) throw new IOException("Raster payload exceeds the configured limit");
						writeFully(channel, ByteBuffer.wrap(blob), ArtifactStreams.HEADER_BYTES + offset);
						entry.putLong(offset).putInt(blob.length).putInt(tile.crc32c()).putShort((short) tile.flags());
						offset += blob.length;
					}
					entry.flip();
					writeFully(channel, entry, ArtifactStreams.HEADER_BYTES + indexStart);
					indexStart += INDEX_ENTRY_BYTES;
				}
				start += length;
			}
			checkCancelled(cancelled);
			ArtifactStreams.finishUncompressed(channel, key, limits);
			channel.force(true);
		}
	}

	private static EncodedTile[] encodeBatch(Header header, TileSource tiles, ArtifactLimits limits, HydrologyParallelism parallelism,
		BooleanSupplier cancelled, int start, int length) throws IOException {
		EncodedTile[] batch = new EncodedTile[length];
		try {
			parallelism.forEach(0, length, cancelled, (from, to) -> {
				for (int i = from; i < to; i++) {
					checkCancelled(cancelled);
					int position = start + i;
					int tx = position % header.tilesX();
					int tz = position / header.tilesX();
					try {
						Tile tile = tiles.tile(tx, tz);
						if (tile != null) {
							int flags = tileFlags(header, tx, tz, tile);
							byte[] blob = encodeTile(tile, limits);
							batch[i] = new EncodedTile(blob, checksum(blob), flags);
						}
					} catch (IOException failure) {
						throw new UncheckedIOException(failure);
					}
				}
			});
		} catch (UncheckedIOException failure) {
			throw failure.getCause();
		}
		return batch;
	}

	private record EncodedTile(byte[] bytes, int crc32c, int flags) {
	}

	private static void checkCancelled(BooleanSupplier cancelled) {
		if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
			throw new CancellationException("Raster serialization was cancelled");
		}
	}

	public static RasterContainer open(Path path, ArtifactKey key, ArtifactCompressionRegistry codecs, ArtifactLimits limits) throws IOException {
		requireRasterKey(key);
		FileChannel channel = FileChannel.open(path, StandardOpenOption.READ);
		try {
			return new RasterContainer(channel, readVerifiedIndex(channel, key, codecs, limits));
		} catch (IOException | RuntimeException | Error failure) {
			try {
				channel.close();
			} catch (IOException closeFailure) {
				failure.addSuppressed(closeFailure);
			}
			throw failure;
		}
	}

	/** Verifies the raster and retains only its header and tile index, with no open file handle. */
	public static VerifiedIndex openIndex(Path path, ArtifactKey key, ArtifactCompressionRegistry codecs, ArtifactLimits limits) throws IOException {
		requireRasterKey(key);
		try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
			return readVerifiedIndex(channel, key, codecs, limits);
		}
	}

	private static VerifiedIndex readVerifiedIndex(FileChannel channel, ArtifactKey key, ArtifactCompressionRegistry codecs, ArtifactLimits limits)
		throws IOException {
		ArtifactStreams.Header envelope = ArtifactStreams.verify(channel, key, codecs, limits);
		if (envelope.codec() != CompressionCodec.NONE) throw new ArtifactRejectedException("Raster envelope must use NONE");
		int payloadLength = envelope.uncompressedLength();
		byte[] prefix = new byte[Math.min(payloadLength, MAXIMUM_HEADER_BYTES)];
		readFully(channel, ByteBuffer.wrap(prefix), ArtifactStreams.HEADER_BYTES);
		ByteArrayInputStream input = new ByteArrayInputStream(prefix);
		Header header = readHeader(input);
		int indexStart = prefix.length - input.available();
		long indexLength = indexLength(header);
		long tileStart = indexStart + indexLength;
		if (tileStart > payloadLength) throw new ArtifactRejectedException("Raster tile index exceeds the payload bounds");
		ByteBuffer index = ByteBuffer.allocate((int) indexLength);
		readFully(channel, index, ArtifactStreams.HEADER_BYTES + (long) indexStart);
		index.flip();
		verifyIndex(index, tileStart, payloadLength, header, limits);
		byte[] lead = new byte[ArtifactStreams.HEADER_BYTES + (int) tileStart];
		readFully(channel, ByteBuffer.wrap(lead), 0);
		return new VerifiedIndex(header, index, lead.length, ArtifactFingerprint.hash(lead), limits);
	}

	/**
	 * Opens a raster by its lead alone: the envelope header, the raster header and the tile index, {@code leadBytes} bytes from the
	 * start of the file, which must hash to {@code leadHash} ({@link VerifiedIndex#leadBytes()} and {@link VerifiedIndex#leadHash()}
	 * of an earlier full verification, kept by the caller behind a checksum of its own). The tile data is not read: every tile is
	 * checked against the index's CRC when it is loaded. The cost does not grow with the raster.
	 */
	public static VerifiedIndex openIndexOnly(Path path, ArtifactKey key, ArtifactLimits limits, int leadBytes, ArtifactFingerprint leadHash)
		throws IOException {
		requireRasterKey(key);
		try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
			long size = channel.size();
			if (leadBytes < ArtifactStreams.HEADER_BYTES || leadBytes > size) {
				throw new ArtifactRejectedException("Raster file is shorter than its recorded header and tile index");
			}
			byte[] lead = new byte[leadBytes];
			readFully(channel, ByteBuffer.wrap(lead), 0);
			if (!ArtifactFingerprint.hash(lead).equals(leadHash)) {
				throw new ArtifactRejectedException("Raster header and tile index do not match their recorded hash");
			}
			ArtifactStreams.Header envelope = ArtifactStreams.parseHeader(lead, key, limits);
			if (envelope.codec() != CompressionCodec.NONE) throw new ArtifactRejectedException("Raster envelope must use NONE");
			int payloadLength = envelope.uncompressedLength();
			if (envelope.encodedLength() != payloadLength || ArtifactStreams.HEADER_BYTES + (long) payloadLength != size) {
				throw new ArtifactRejectedException("Raster file length does not match its envelope");
			}
			int leadPayload = leadBytes - ArtifactStreams.HEADER_BYTES;
			ByteArrayInputStream input = new ByteArrayInputStream(lead, ArtifactStreams.HEADER_BYTES, leadPayload);
			Header header = readHeader(input);
			int indexStart = leadPayload - input.available();
			long indexLength = indexLength(header);
			if (indexStart + indexLength != leadPayload) throw new ArtifactRejectedException("Raster tile index does not end where its record says");
			ByteBuffer index = ByteBuffer.wrap(lead, ArtifactStreams.HEADER_BYTES + indexStart, (int) indexLength).slice();
			verifyIndex(index, leadPayload, payloadLength, header, limits);
			return new VerifiedIndex(header, index, leadBytes, leadHash, limits);
		}
	}

	/**
	 * Reads the raster header of a file and verifies nothing but the envelope header's own fields: enough to say which landmass a
	 * file claims to belong to, never enough to use it.
	 */
	public static Header peekHeader(Path path, ArtifactKey key, ArtifactLimits limits) throws IOException {
		requireRasterKey(key);
		try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
			byte[] lead = new byte[(int) Math.min(channel.size(), ArtifactStreams.HEADER_BYTES + (long) MAXIMUM_HEADER_BYTES)];
			readFully(channel, ByteBuffer.wrap(lead), 0);
			ArtifactStreams.parseHeader(lead, key, limits);
			return readHeader(new ByteArrayInputStream(lead, ArtifactStreams.HEADER_BYTES, lead.length - ArtifactStreams.HEADER_BYTES));
		}
	}

	public Header header() {
		return this.verifiedIndex.header();
	}

	/** The header and tile index this container was verified with; usable after the container is closed. */
	public VerifiedIndex index() {
		return this.verifiedIndex;
	}

	/** Checks one index entry without reading or decoding the tile. */
	public TileMetadata tileMetadata(int tx, int tz) {
		return this.verifiedIndex.tileMetadata(tx, tz);
	}

	/** Reads one tile using a positional channel read. Concurrent readers do not share a file cursor or buffers. */
	public Tile readTile(int tx, int tz) throws IOException {
		TileMetadata entry = this.tileMetadata(tx, tz);
		return entry.present() ? this.verifiedIndex.readPresentTile(this.channel, tx, tz, entry) : null;
	}

	@Override
	public void close() throws IOException {
		this.channel.close();
	}

	/** The immutable, in-memory header and index of one verified raster. */
	public static final class VerifiedIndex {
		private final Header header;
		private final ByteBuffer index;
		private final int leadBytes;
		private final ArtifactFingerprint leadHash;
		private final ArtifactLimits limits;

		private VerifiedIndex(Header header, ByteBuffer index, int leadBytes, ArtifactFingerprint leadHash, ArtifactLimits limits) {
			this.header = header;
			this.index = index.asReadOnlyBuffer();
			this.leadBytes = leadBytes;
			this.leadHash = leadHash;
			this.limits = limits;
		}

		public Header header() {
			return this.header;
		}

		/** Length of the file's lead: envelope header, raster header and tile index; the tile data follows it. */
		public int leadBytes() {
			return this.leadBytes;
		}

		/** SHA-256 of the lead; with it {@link RasterContainer#openIndexOnly} reopens the raster without reading the tile data. */
		public ArtifactFingerprint leadHash() {
			return this.leadHash;
		}

		/** Checks one index entry without opening the file. */
		public TileMetadata tileMetadata(int tx, int tz) {
			if (tx < 0 || tx >= this.header.tilesX() || tz < 0 || tz >= this.header.tilesZ()) {
				throw new IndexOutOfBoundsException("Raster tile (" + tx + ", " + tz + ") is outside the tile grid");
			}
			return metadata(this.index, (tz * this.header.tilesX() + tx) * INDEX_ENTRY_BYTES);
		}

		/** Reads one tile from the verified file (possibly moved). Each call owns its channel; absent tiles need none. */
		public Tile readTile(Path path, int tx, int tz) throws IOException {
			TileMetadata entry = this.tileMetadata(tx, tz);
			if (!entry.present()) return null;
			try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
				return this.readPresentTile(channel, tx, tz, entry);
			}
		}

		private Tile readPresentTile(FileChannel channel, int tx, int tz, TileMetadata entry) throws IOException {
			byte[] blob = new byte[entry.length()];
			readFully(channel, ByteBuffer.wrap(blob), ArtifactStreams.HEADER_BYTES + entry.offset());
			return this.decodePresentTile(blob, tx, tz, entry);
		}

		private Tile decodePresentTile(byte[] blob, int tx, int tz, TileMetadata entry) throws IOException {
			if (checksum(blob) != entry.crc32c()) throw new ArtifactRejectedException("Raster tile CRC32C does not match");
			Tile tile = inflateTile(blob, this.header, tx, tz, this.limits);
			if (tileFlags(this.header, tx, tz, tile) != entry.flags()) {
				throw new ArtifactRejectedException("Raster tile flags do not match the index");
			}
			return tile;
		}
	}

	/** Reads only the container header from an already verified payload. The caller owns the stream. */
	public static Header readHeader(InputStream payload) throws IOException {
		DataInputStream input = new DataInputStream(payload);
		try {
			if (input.readInt() != MAGIC) throw new ArtifactRejectedException("Raster container magic is invalid");
			int version = input.readInt();
			if (version != SEMANTIC_VERSION) {
				throw new ArtifactRejectedException("Raster container version " + version + " is unsupported (this build reads " + SEMANTIC_VERSION + ")");
			}
			int storedVersion = input.readInt();
			int algorithmVersion = input.readInt();
			String domainId = readAscii(input, DOMAIN_ID_LENGTH);
			double x = input.readDouble();
			double z = input.readDouble();
			double spacing = input.readDouble();
			int width = input.readInt();
			int height = input.readInt();
			double sea = input.readDouble();
			int count = input.readInt();
			if (count < 0 || count > MAX_PARAMETERS) throw new ArtifactRejectedException("Invalid raster read parameter count");
			List<ReadParameter> parameters = new ArrayList<>(count);
			for (int i = 0; i < count; i++) parameters.add(new ReadParameter(readAscii(input, MAX_NAME_LENGTH), input.readDouble()));
			return new Header(storedVersion, algorithmVersion, domainId, x, z, spacing, width, height, sea, parameters,
				input.readInt(), input.readInt(), input.readInt(), input.readInt(), input.readInt(), input.readInt(),
				readFingerprint(input), readFingerprint(input));
		} catch (EOFException truncated) {
			throw new ArtifactRejectedException("Raster container header is truncated", truncated);
		} catch (IllegalArgumentException invalid) {
			throw new ArtifactRejectedException("Raster container header is invalid: " + invalid.getMessage(), invalid);
		}
	}

	private static byte[] writeHeader(Header header) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream output = new DataOutputStream(bytes)) {
			output.writeInt(MAGIC);
			output.writeInt(SEMANTIC_VERSION);
			output.writeInt(header.storedFormVersion());
			output.writeInt(header.prodAlgorithmVersion());
			output.writeUTF(header.domainId());
			output.writeDouble(header.originX());
			output.writeDouble(header.originZ());
			output.writeDouble(header.spacing());
			output.writeInt(header.width());
			output.writeInt(header.height());
			output.writeDouble(header.seaLevel());
			output.writeInt(header.readParameters().size());
			for (ReadParameter parameter : header.readParameters()) {
				output.writeUTF(parameter.name());
				output.writeDouble(parameter.value());
			}
			output.writeInt(header.unitsPerNormalized());
			output.writeInt(header.tile());
			output.writeInt(header.apronLow());
			output.writeInt(header.apronHigh());
			output.writeInt(header.tilesX());
			output.writeInt(header.tilesZ());
			output.write(header.storedFormHash().bytes());
			output.write(header.inputContentHash().bytes());
		}
		return bytes.toByteArray();
	}

	private static long indexLength(Header header) {
		return (long) header.tilesX() * header.tilesZ() * INDEX_ENTRY_BYTES;
	}

	private static TileMetadata metadata(ByteBuffer index, int position) {
		return new TileMetadata(index.getLong(position), index.getInt(position + 8), index.getInt(position + 12),
			Short.toUnsignedInt(index.getShort(position + 16)));
	}

	private static void verifyIndex(ByteBuffer index, long offset, int payloadLength, Header header, ArtifactLimits limits) throws ArtifactRejectedException {
		int fixed = rawTileLength(FIXED_LAYER_MASK) + Integer.BYTES;
		long maximumRaw = fixed + (long) JOIN_BYTES * joinCapacity(header.spacing(), Math.min(TILE, header.width()),
			Math.min(TILE, header.height()), limits.maximumUncompressedBytes() - Integer.BYTES);
		long maximumBlob = header.prodAlgorithmVersion() < TERRACE_ALGORITHM
			? rawTileLength(LEGACY_LAYER_MASK) + 1024L : compressedBound(maximumRaw);
		for (int position = 0; position < index.limit(); position += INDEX_ENTRY_BYTES) {
			TileMetadata entry = metadata(index, position);
			if ((entry.flags() & ~INDEX_FLAGS) != 0) throw new ArtifactRejectedException("Raster tile index has unknown flags");
			if (!entry.present()) {
				if (entry.offset() != 0 || entry.crc32c() != 0 || entry.flags() != 0) {
					throw new ArtifactRejectedException("Absent raster tile has nonzero index metadata");
				}
			} else {
				if (entry.length() < 0 || entry.length() > maximumBlob || entry.offset() != offset
					|| entry.length() > payloadLength - offset) {
					throw new ArtifactRejectedException("Raster tile index has a gap, overlap or out-of-bounds entry");
				}
				offset += entry.length();
			}
		}
		if (offset != payloadLength) throw new ArtifactRejectedException("Raster container contains trailing data");
	}

	private static int tileFlags(Header header, int tx, int tz, Tile tile) throws ArtifactRejectedException {
		int interiorWidth = Math.min(TILE, header.width() - tx * TILE);
		int interiorHeight = Math.min(TILE, header.height() - tz * TILE);
		boolean anyOwned = false;
		boolean allOwned = true;
		boolean allOcean = true;
		for (int z = APRON_LOW; z < APRON_LOW + interiorHeight; z++) {
			for (int x = APRON_LOW; x < APRON_LOW + interiorWidth; x++) {
				int flags = tile.flags()[z * EDGE + x];
				anyOwned |= (flags & OWNED) != 0;
				allOwned &= (flags & OWNED) != 0;
				allOcean &= (flags & OCEAN) != 0;
			}
		}
		if (!anyOwned) throw new ArtifactRejectedException("Present raster tile has no owned interior node");
		boolean water = false;
		boolean floor = false;
		boolean lake = false;
		byte[] flags2 = tile.flags2();
		for (int i = 0; i < NODE_COUNT; i++) {
			int flags = tile.flags()[i];
			boolean lakeNode = (flags & LAKE) != 0;
			water |= (flags & WATER) != 0;
			floor |= (flags & FLOOR) != 0 || (flags2 != null && (flags2[i] & SECONDARY_FLOOR) != 0);
			lake |= lakeNode;
			if (tile.lake() != null && (lakeNode ? tile.lake()[i] <= 0 : tile.lake()[i] != 0)) {
				throw new ArtifactRejectedException("Raster tile has an invalid lake index");
			}
		}
		if (floor != (tile.zFinal() != null) || lake != (tile.lake() != null)) {
			throw new ArtifactRejectedException("Raster tile is missing a required layer or has an unused layer");
		}
		if (header.prodAlgorithmVersion() < TERRACE_ALGORITHM && (tile.beltCorrection() != null || tile.joins() != null)) {
			throw new ArtifactRejectedException("Raster tile has terrace layers for an older algorithm");
		}
		if (tile.joins() != null) validateJoins(header, tx, tz, tile.joins());
		return (allOwned ? ALL_OWNED : 0) | (water ? HAS_WATER : 0) | (floor ? HAS_FLOOR : 0) | (allOcean ? ALL_OCEAN : 0);
	}

	private static void validateJoins(Header header, int tx, int tz, JoinedColumns joins) throws ArtifactRejectedException {
		double invSpacing = 1.0 / header.spacing();
		for (int i = 0; i < joins.keys().length; i++) {
			long key = joins.keys()[i];
			int x = (int) key;
			int z = (int) (key >> 32);
			int u = (int) Math.floor((x - header.originX()) * invSpacing);
			int v = (int) Math.floor((z - header.originZ()) * invSpacing);
			if ((i > 0 && key <= joins.keys()[i - 1]) || !Double.isFinite(joins.heights()[i])
				|| u < 0 || v < 0 || u >= header.width() || v >= header.height() || u / TILE != tx || v / TILE != tz) {
				throw new ArtifactRejectedException("Raster joined columns must be sorted, unique, finite and within their tile");
			}
		}
	}

	// The configured byte budget also bounds the product when a header advertises very large spacing.
	private static int joinCapacity(double spacing, int width, int height, int remainingBytes) {
		int cap = Math.max(0, remainingBytes / JOIN_BYTES);
		long x = (long) Math.min(cap, Math.ceil(width * spacing) + 1.0);
		long z = (long) Math.min(cap, Math.ceil(height * spacing) + 1.0);
		return (int) Math.min(cap, x * z);
	}

	private static long compressedBound(long rawBytes) {
		// Allow more than zlib's worst-case overhead.
		return rawBytes + rawBytes / 128 + 1024;
	}

	private static byte[] encodeTile(Tile tile, ArtifactLimits limits) throws IOException {
		int mask = 0;
		for (Layer layer : LAYERS) {
			if (layer.values.apply(tile) != null) mask |= layer.presentBit;
		}
		JoinedColumns joins = tile.joins();
		long bytes = rawTileLength(mask);
		if (joins != null) {
			mask |= HAS_JOINS;
			long joinBytes = Integer.BYTES + (long) JOIN_BYTES * joins.keys().length;
			if (joinBytes > limits.maximumUncompressedBytes() || bytes + joinBytes > Integer.MAX_VALUE) {
				throw new IOException("Raster joined columns exceed the configured limit");
			}
			bytes += joinBytes;
		}
		ByteBuffer raw = ByteBuffer.allocate((int) bytes);
		raw.put((byte) mask);
		for (Layer layer : LAYERS) {
			if (layer.present(mask)) layer.write(raw, layer.values.apply(tile));
		}
		if (joins != null) {
			raw.putInt(joins.keys().length);
			for (int i = 0; i < joins.keys().length; i++) {
				raw.putLong(joins.keys()[i]).putDouble(joins.heights()[i]);
			}
		}
		return TILE_COMPRESSION.compress(raw.array(),
			new ArtifactLimits(Math.min(limits.maximumEncodedBytes(), compressedBound(bytes)), (int) bytes));
	}

	private static Tile inflateTile(byte[] blob, Header header, int tx, int tz, ArtifactLimits limits) throws IOException {
		Inflater inflater = new Inflater();
		try {
			inflater.setInput(blob);
			byte[] first = new byte[1];
			if (inflater.inflate(first) != 1) throw new ArtifactRejectedException("Raster tile is missing the layer mask");
			int mask = Byte.toUnsignedInt(first[0]);
			if (header.prodAlgorithmVersion() < TERRACE_ALGORITHM && (mask & ~LEGACY_LAYER_MASK) != 0) {
				throw new ArtifactRejectedException("Raster tile has unknown layer flags");
			}
			boolean hasJoins = (mask & HAS_JOINS) != 0;
			int bytes = rawTileLength(mask) + (hasJoins ? Integer.BYTES : 0);
			byte[] raw = inflateExactly(inflater, bytes - 1);
			ByteBuffer input = ByteBuffer.wrap(raw);
			Object[] arrays = new Object[LAYERS.length];
			for (Layer layer : LAYERS) {
				if (layer.present(mask)) arrays[layer.ordinal()] = layer.read(input);
			}
			JoinedColumns joins = hasJoins
				? readJoins(inflater, input.getInt(), header, tx, tz, limits.maximumUncompressedBytes() - Integer.BYTES) : null;
			// Finish the zlib trailer without accepting even one extra inflated byte.
			if (!inflater.finished() && inflater.inflate(first) != 0) {
				throw new ArtifactRejectedException("Raster tile inflated length does not match its layers");
			}
			if (!inflater.finished() || inflater.getRemaining() != 0) {
				throw new ArtifactRejectedException("Raster tile DEFLATE frame is incomplete or has trailing data");
			}
			return new Tile((short[]) arrays[Layer.DZ.ordinal()], (byte[]) arrays[Layer.FLAGS.ordinal()],
				(short[]) arrays[Layer.Z_FINAL.ordinal()], (short[]) arrays[Layer.LAKE.ordinal()], (byte[]) arrays[Layer.ROCK.ordinal()],
				(byte[]) arrays[Layer.ALLUVIUM.ordinal()], (byte[]) arrays[Layer.FLAGS2.ordinal()], (float[]) arrays[Layer.LAND_LAID.ordinal()],
				(short[]) arrays[Layer.BELT.ordinal()], joins);
		} catch (DataFormatException invalid) {
			throw new ArtifactRejectedException("Raster tile DEFLATE frame is invalid", invalid);
		} finally {
			inflater.end();
		}
	}

	private static byte[] inflateExactly(Inflater inflater, int expected) throws DataFormatException, ArtifactRejectedException {
		byte[] raw = new byte[expected];
		int length = 0;
		while (length < raw.length && !inflater.finished()) {
			int count = inflater.inflate(raw, length, raw.length - length);
			if (count == 0) break;
			length += count;
		}
		if (length != expected) throw new ArtifactRejectedException("Raster tile inflated length does not match its layers");
		return raw;
	}

	private static JoinedColumns readJoins(Inflater inflater, int count, Header header, int tx, int tz, int remainingBytes)
		throws DataFormatException, ArtifactRejectedException {
		int width = Math.min(TILE, header.width() - tx * TILE);
		int height = Math.min(TILE, header.height() - tz * TILE);
		if (count <= 0 || count > joinCapacity(header.spacing(), width, height, remainingBytes)) {
			throw new ArtifactRejectedException("Raster joined-column count exceeds the tile bounds");
		}
		ByteBuffer input = ByteBuffer.wrap(inflateExactly(inflater, count * JOIN_BYTES));
		long[] keys = new long[count];
		double[] heights = new double[count];
		for (int i = 0; i < count; i++) {
			keys[i] = input.getLong();
			heights[i] = input.getDouble();
		}
		return new JoinedColumns(keys, heights);
	}

	private static int rawTileLength(int mask) {
		int bytes = 1;
		for (Layer layer : LAYERS) {
			if (layer.present(mask)) bytes += NODE_COUNT * layer.elementBytes;
		}
		return bytes;
	}

	private enum Layer {
		DZ("dz", Short.BYTES, 0, Tile::dz),
		FLAGS("flags", Byte.BYTES, 0, Tile::flags),
		Z_FINAL("zFinal", Short.BYTES, 1, Tile::zFinal),
		LAKE("lake", Short.BYTES, 2, Tile::lake),
		ROCK("rock", Byte.BYTES, 4, Tile::rock),
		ALLUVIUM("alluvium", Byte.BYTES, 8, Tile::alluvium),
		FLAGS2("flags2", Byte.BYTES, 16, Tile::flags2),
		LAND_LAID("landLaid", Float.BYTES, 32, Tile::landLaid),
		BELT("beltCorrection", Short.BYTES, 64, Tile::beltCorrection);

		private final String name;
		private final int elementBytes;
		private final int presentBit;
		private final Function<Tile, Object> values;

		Layer(String name, int elementBytes, int presentBit, Function<Tile, Object> values) {
			this.name = name;
			this.elementBytes = elementBytes;
			this.presentBit = presentBit;
			this.values = values;
		}

		boolean present(int mask) {
			return this.presentBit == 0 || (mask & this.presentBit) != 0;
		}

		int length(Object values) {
			if (values instanceof float[] floats) return floats.length;
			return values instanceof byte[] bytes ? bytes.length : ((short[]) values).length;
		}

		void write(ByteBuffer output, Object values) {
			if (values instanceof byte[] bytes) {
				output.put(bytes);
			} else if (values instanceof short[] shorts) {
				for (short value : shorts) output.putShort(value);
			} else {
				for (float value : (float[]) values) output.putFloat(value);
			}
		}

		Object read(ByteBuffer input) {
			if (this.elementBytes == Byte.BYTES) {
				byte[] result = new byte[NODE_COUNT];
				input.get(result);
				return result;
			}
			if (this.elementBytes == Float.BYTES) {
				float[] result = new float[NODE_COUNT];
				for (int i = 0; i < result.length; i++) result[i] = input.getFloat();
				return result;
			}
			short[] result = new short[NODE_COUNT];
			for (int i = 0; i < result.length; i++) result[i] = input.getShort();
			return result;
		}
	}

	private static void requireRasterKey(ArtifactKey key) throws ArtifactRejectedException {
		if (key.kind() != ArtifactKind.RASTER || key.semanticVersion() != SEMANTIC_VERSION) {
			throw new ArtifactRejectedException("Raster key has the wrong kind or semantic version");
		}
	}

	private static void readFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
		while (buffer.hasRemaining()) {
			int count = channel.read(buffer, position);
			if (count < 0) throw new ArtifactRejectedException("Raster file is truncated");
			position += count;
		}
	}

	private static void writeFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
		while (buffer.hasRemaining()) position += channel.write(buffer, position);
	}

	private static int checksum(byte[] bytes) {
		CRC32C crc = new CRC32C();
		crc.update(bytes);
		return (int) crc.getValue();
	}

	static ArtifactFingerprint readFingerprint(DataInputStream input) throws IOException {
		byte[] bytes = new byte[ArtifactFingerprint.BYTE_LENGTH];
		input.readFully(bytes);
		return ArtifactFingerprint.ofBytes(bytes);
	}

	// These identifiers use the ASCII subset of the DataOutput UTF encoding.
	static String readAscii(DataInputStream input, int maximum) throws IOException {
		int length = input.readUnsignedShort();
		if (length > maximum) throw new ArtifactRejectedException("Artifact identifier is too long");
		byte[] bytes = new byte[length];
		input.readFully(bytes);
		for (byte value : bytes) if (value < 0) throw new ArtifactRejectedException("Artifact identifier is not ASCII");
		return new String(bytes, StandardCharsets.US_ASCII);
	}

	static boolean validName(String name) {
		if (name == null || name.isEmpty() || name.length() > MAX_NAME_LENGTH) return false;
		for (int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			if (!(c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (i != 0 && c >= '0' && c <= '9'))) return false;
		}
		return true;
	}

	static boolean validDomainId(String id) {
		if (id == null || id.length() != DOMAIN_ID_LENGTH) return false;
		for (int i = 0; i < id.length(); i++) {
			char c = id.charAt(i);
			if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
		}
		return true;
	}
}
