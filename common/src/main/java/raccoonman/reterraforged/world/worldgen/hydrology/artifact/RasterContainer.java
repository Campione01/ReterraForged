package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.GrantObserver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** The RASTER v1 format; owns the shared read channel until closed. */
public final class RasterContainer implements AutoCloseable {
	public static final int SEMANTIC_VERSION = 1;
	public static final int PROFILE_PAYLOAD_VERSION = 2;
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
		+ MAX_PARAMETERS * (2 + MAX_NAME_LENGTH + Double.BYTES) + 6 * Integer.BYTES + 2 * ArtifactFingerprint.BYTE_LENGTH
		+ ComputationProfile.WIRE_BYTES;

	private static final VarHandle WORDS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());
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
	private static final int CODEC_BUFFER = 8192;
	// Java shells for the codec, checksum and buffer views. Native zlib state is outside the heap account.
	private static final long CODEC_OBJECTS = 512;
	private static final long TILE_OBJECT = 96;
	private static final long JOINS_OBJECT = 32;
	private static final long ENTRY_WORK = 128 + arrayBytes(INDEX_ENTRY_BYTES);
	private static final long WRITE_HEADER_WORK = 2048 + 2 * arrayBytes(MAXIMUM_HEADER_BYTES);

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
		ArtifactFingerprint inputContentHash, ComputationProfile profile) {
		public Header(int storedFormVersion, int prodAlgorithmVersion, String domainId, double originX, double originZ,
			double spacing, int width, int height, double seaLevel, List<ReadParameter> readParameters, int unitsPerNormalized,
			int tile, int apronLow, int apronHigh, int tilesX, int tilesZ, ArtifactFingerprint storedFormHash,
			ArtifactFingerprint inputContentHash) {
			this(storedFormVersion, prodAlgorithmVersion, domainId, originX, originZ, spacing, width, height,
				seaLevel, readParameters, unitsPerNormalized, tile, apronLow, apronHigh, tilesX, tilesZ, storedFormHash,
				inputContentHash, ComputationProfile.STANDARD);
		}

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
			if (storedFormHash == null || inputContentHash == null || profile == null) {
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

		public long bytes() {
			return joinedBytes(this.keys.length);
		}
	}

	private static long joinedBytes(int count) {
		return Math.addExact(JOINS_OBJECT, Math.multiplyExact(2L, arrayBytes(Math.multiplyExact(8L, count))));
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

		/** Retained capacity of a decoded tile, including the two joined-column arrays. */
		public long bytes() {
			long bytes = TILE_OBJECT;
			for (Layer layer : LAYERS) {
				Object values = layer.values.apply(this);
				if (values == null) continue;
				boolean shared = false;
				for (int i = 0; i < layer.ordinal(); i++) {
					if (LAYERS[i].values.apply(this) == values) {
						shared = true;
						break;
					}
				}
				if (!shared) bytes = Math.addExact(bytes, layer.bytes());
			}
			return this.joins == null ? bytes : Math.addExact(bytes, this.joins.bytes());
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

		default GrantObserver observer() {
			return GrantObserver.NONE;
		}

		/** Optional immutable directory matching tile(tx, tz), for sizing without fetching a tile. */
		default StoredForm frozenForm() {
			return null;
		}
	}

	/** Before solving, all slots of the largest possible batch can contain all layers and joins.
	 * The source arrays are borrowed. ArtifactStreams and native codec state are separate. */
	public static long aprioriWriteBytes(int width, int height, double spacing, ArtifactLimits limits) {
		int slots = Math.min(MAXIMUM_TILE_BATCH, tileCount(width, height));
		int joins = maximumJoins(width, height, spacing, limits);
		long all = Math.multiplyExact(slots, writeTileBytes(FIXED_LAYER_MASK, joins, limits));
		return Math.max(WRITE_HEADER_WORK, Math.addExact(batchDirectory(slots), all));
	}

	/** After composition, use the writer's exact row-major batches, including holes and the last partial batch. */
	public static long actualWriteBytes(StoredForm form, int workers, ArtifactLimits limits) {
		if (workers < 1 || limits == null) throw new IllegalArgumentException("Invalid raster writer settings");
		int count = tileCount(form);
		int batch = batchSize(workers);
		long peak = WRITE_HEADER_WORK;
		for (int start = 0; start < count;) {
			int length = Math.min(batch, count - start);
			long bytes = batchDirectory(length);
			peak = Math.max(peak, planningBytes(bytes, length));
			for (int i = 0; i < length; i++) {
				StoredForm.Tile tile = form.tiles[start + i];
				if (tile == null) continue;
				int mask = storedMask(tile);
				int joins = storedJoins(form.header, start + i, tile, mask, limits);
				bytes = Math.addExact(bytes, writeTileBytes(mask, joins, limits));
			}
			peak = Math.max(peak, bytes);
			start += length;
		}
		return peak;
	}

	/** Full materialization keeps a growing prefix of tiles. The later index-only open
	 * retains a slice of the complete lead instead of a separately allocated index. */
	public record PublicationBytes(long write, long opening, long index, long lead, long read, long columns) {}

	/** The gameplay scheduler fixes its worker count only after admission. Smaller batches
	 * can straddle a largest-batch boundary, so check every legal alignment in one pass. */
	public static PublicationBytes actualPublicationBytes(StoredForm form, ArtifactLimits limits) {
		int count = tileCount(form);
		int slots = Math.min(count, MAXIMUM_TILE_BATCH);
		long write = Math.max(WRITE_HEADER_WORK, planningBytes(batchDirectory(slots), slots));
		long[] batches = new long[MAXIMUM_TILE_BATCH / 2];
		long encoded = MAXIMUM_HEADER_BYTES + (long) INDEX_ENTRY_BYTES * count;
		long columns = arrayBytes(8L * count), read = columns;
		for (int i = 0; i < count; i++) {
			var tile = form.tiles[i];
			long slot = 0;
			if (tile != null) {
				int mask = storedMask(tile);
				int joins = storedJoins(form.header, i, tile, mask, limits);
				slot = writeTileBytes(mask, joins, limits);
				encoded = Math.addExact(encoded, encodedCapacity(rawBytes(mask, joins), limits));
				read = Math.max(read, Math.addExact(columns, readTileBytes(mask, joins, limits)));
				columns = Math.addExact(columns, rasterColumns(mask, tile.support2 != null, joins));
			}
			for (int w = batches.length; w > 0; w--) {
				int width = batchSize(w);
				batches[w - 1] = Math.addExact(batches[w - 1], slot);
				if (i + 1 == count || (i + 1) % width == 0) {
					long directory = batchDirectory(i % width + 1);
					write = Math.max(write, Math.addExact(directory, batches[w - 1]));
					batches[w - 1] = 0;
				}
				if (count <= width) break;
			}
		}
		// The NONE envelope is verified before the index is allocated. Its two buffers
		// also cover the single transfer buffer used to finish the staged raster.
		long payload = Math.min(encoded, Math.min(limits.maximumEncodedBytes(), limits.maximumUncompressedBytes()));
		long opening = Math.max(actualIndexBytes(form), StoredFormFiles.actualEnvelopeBytes(payload, payload));
		long index = actualRetainedIndexBytes(form);
		long prefix = ArtifactStreams.HEADER_BYTES + MAXIMUM_HEADER_BYTES;
		long lead = Math.addExact(index, (prefix + 15) & ~15L);
		return new PublicationBytes(write, opening, index, lead, read, columns);
	}

	/** Maximum additional workspace for one verification tile, over and above the open index. */
	public static long aprioriReadBytes(int width, int height, double spacing, ArtifactLimits limits) {
		tileCount(width, height);
		return readTileBytes(FIXED_LAYER_MASK, maximumJoins(width, height, spacing, limits), limits);
	}

	/** No compressed lengths are available at composition. Bound each blob by that tile's own encoder capacity. */
	public static long actualReadBytes(StoredForm form, ArtifactLimits limits) {
		if (limits == null) throw new IllegalArgumentException("Missing raster limits");
		int count = tileCount(form);
		long peak = 0;
		for (int i = 0; i < count; i++) {
			StoredForm.Tile tile = form.tiles[i];
			if (tile == null) continue;
			int mask = storedMask(tile);
			int joins = storedJoins(form.header, i, tile, mask, limits);
			peak = Math.max(peak, readTileBytes(mask, joins, limits));
		}
		return peak;
	}

	/** Peak while open/openIndex holds the prefix, index and new lead copy for hashing. */
	public static long aprioriIndexBytes(int width, int height) {
		return indexWorkspace(tileCount(width, height), MAX_PARAMETERS, true);
	}

	public static long actualIndexBytes(StoredForm form) {
		return indexWorkspace(tileCount(form), form.header.read.asMap().size(), true);
	}

	/** Portion of the opening peak that stays live during all verification reads. */
	public static long aprioriRetainedIndexBytes(int width, int height) {
		return indexWorkspace(tileCount(width, height), MAX_PARAMETERS, false);
	}

	public static long actualRetainedIndexBytes(StoredForm form) {
		return indexWorkspace(tileCount(form), form.header.read.asMap().size(), false);
	}

	private static long indexWorkspace(int tiles, int parameters, boolean opening) {
		if (parameters < 0 || parameters > MAX_PARAMETERS) throw new IllegalArgumentException("Invalid raster parameter count");
		long index = Math.multiplyExact((long) INDEX_ENTRY_BYTES, tiles);
		// Header, profile, three fingerprints, domain, container, list and read-only views.
		long fields = 1024 + 3 * arrayBytes(ArtifactFingerprint.BYTE_LENGTH) + arrayBytes(2L * DOMAIN_ID_LENGTH);
		long refs = arrayBytes(Math.multiplyExact(8L, parameters));
		long names = Math.multiplyExact(parameters, 64 + arrayBytes(2L * MAX_NAME_LENGTH));
		long retained = Math.addExact(Math.addExact(fields, refs), Math.addExact(names, arrayBytes(index)));
		if (!opening) return retained;

		long header = MAXIMUM_HEADER_BYTES - (long) (MAX_PARAMETERS - parameters) * (2 + MAX_NAME_LENGTH + Double.BYTES);
		long lead = Math.addExact(ArtifactStreams.HEADER_BYTES, Math.addExact(header, index));
		long copies = Math.addExact(arrayBytes(MAXIMUM_HEADER_BYTES), arrayBytes(lead));
		// At most 64 names: JDK 21 HashSet grows at most to 128 buckets. Allow both tables,
		// old/new tree nodes, list copies and temporary input/digest state during validation.
		long tables = arrayBytes(8L * 64) + arrayBytes(8L * 128);
		long validation = Math.addExact(2048 + tables, Math.addExact(2 * refs, Math.multiplyExact(256L, parameters)));
		return Math.addExact(retained, Math.addExact(copies, validation));
	}

	private static int tileCount(int width, int height) {
		if (width < 1 || height < 1 || Math.multiplyExact((long) width, height) > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Invalid raster frame");
		}
		return Math.multiplyExact(Math.ceilDiv(width, TILE), Math.ceilDiv(height, TILE));
	}

	private static int tileCount(StoredForm form) {
		var header = form.header;
		int count = tileCount(header.width, header.height);
		if (!Double.isFinite(header.spacing) || header.spacing <= 0 || header.tilesX != Math.ceilDiv(header.width, TILE)
				|| header.tilesZ != Math.ceilDiv(header.height, TILE) || count != form.tiles.length) {
			throw new IllegalArgumentException("Invalid stored raster frame or directory");
		}
		return count;
	}

	private static int maximumJoins(int width, int height, double spacing, ArtifactLimits limits) {
		if (!Double.isFinite(spacing) || spacing <= 0 || limits == null) throw new IllegalArgumentException("Invalid raster bounds");
		return joinCapacity(spacing, Math.min(TILE, width), Math.min(TILE, height), limits.maximumUncompressedBytes() - Integer.BYTES);
	}

	private static int storedMask(StoredForm.Tile tile) {
		if ((tile.zFinal != null && tile.zFinal.length != NODE_COUNT) || (tile.lake != null && tile.lake.length != NODE_COUNT)) {
			throw new IllegalArgumentException("Invalid raster layer length");
		}
		return layerMask(tile);
	}

	private static int layerMask(StoredForm.Tile tile) {
		return (tile.zFinal == null ? 0 : Layer.Z_FINAL.presentBit) | (tile.lake == null ? 0 : Layer.LAKE.presentBit)
			| (tile.rock == null ? 0 : Layer.ROCK.presentBit) | (tile.alluvium == null ? 0 : Layer.ALLUVIUM.presentBit)
			| (tile.flags2 == null ? 0 : Layer.FLAGS2.presentBit) | (tile.landLaid == null ? 0 : Layer.LAND_LAID.presentBit)
			| (tile.beltCorrection == null ? 0 : Layer.BELT.presentBit);
	}

	private static int storedJoins(StoredForm.Header header, int position, StoredForm.Tile tile, int mask, ArtifactLimits limits) {
		if (tile.joins == null) return 0;
		int joins = Math.toIntExact(tile.joins.bytes() / JOIN_BYTES);
		int width = header.width - position % header.tilesX * TILE;
		int height = header.height - position / header.tilesX * TILE;
		if (joins > maximumJoins(width, height, header.spacing, limits) || rawBytes(mask, joins) > Integer.MAX_VALUE - 8L) {
			throw new IllegalArgumentException("Joined columns exceed raster bounds");
		}
		return joins;
	}

	private static long rawBytes(int mask, int joins) {
		long extra = joins == 0 ? 0 : Math.addExact(Integer.BYTES, Math.multiplyExact((long) JOIN_BYTES, joins));
		return Math.addExact(rawTileLength(mask), extra);
	}

	private static long writeTileBytes(int mask, int joins, ArtifactLimits limits) {
		// The separate worst-case layer and join counts can together exceed the Java array ceiling.
		long raw = Math.min(Integer.MAX_VALUE - 8L, rawBytes(mask, joins));
		long objects = BatchTile.OBJECT + TILE_OBJECT + (joins == 0 ? 0 : JOINS_OBJECT);
		return compressionBytes(objects, raw, encodedCapacity(raw, limits));
	}

	private static long readTileBytes(int mask, int joins, ArtifactLimits limits) {
		long decoded = TILE_OBJECT;
		for (Layer layer : LAYERS) {
			if (layer.present(mask)) decoded = Math.addExact(decoded, layer.bytes());
		}
		int blob = encodedCapacity(rawBytes(mask, joins), limits);
		long raw = Math.addExact(rawTileLength(mask) - 1L, joins == 0 ? 0 : Integer.BYTES);
		long work = Math.addExact(decodeBase(blob), Math.addExact(arrayBytes(raw), arrayBytes(8L * LAYERS.length)));
		if (joins != 0) {
			decoded = Math.addExact(decoded, joinedBytes(joins));
			work = Math.addExact(work, arrayBytes(Math.multiplyExact((long) JOIN_BYTES, joins)));
		}
		// Verification rebuilds support2 after retiring the inflater, while the decoded tile is still live.
		if (Layer.FLAGS2.present(mask) || Layer.BELT.present(mask)) {
			work = Math.max(work, Math.addExact(128L, Math.multiplyExact(2L, arrayBytes(NODE_COUNT))));
		}
		return Math.addExact(decoded, work);
	}

	/** Retained raster columns only. Aprons have a fixed size, but joins use the clipped interior at each edge. */
	public static long aprioriRasterColumnsBytes(int width, int height, double spacing, ArtifactLimits limits) {
		int count = tileCount(width, height);
		if (!Double.isFinite(spacing) || spacing <= 0 || limits == null) throw new IllegalArgumentException("Invalid raster bounds");
		long bytes = arrayBytes(Math.multiplyExact(8L, count));
		long full = rasterColumns(FIXED_LAYER_MASK, true, 0);
		bytes = Math.addExact(bytes, Math.multiplyExact(count, full));
		// Full rectangles, the two edge strips and their corner. No directory scan at the guarantee point.
		for (int x = 0; x < 2; x++) {
			int w = x == 0 ? TILE : width % TILE;
			int nx = x == 0 ? width / TILE : 1;
			for (int z = 0; z < 2; z++) {
				int h = z == 0 ? TILE : height % TILE;
				int nz = z == 0 ? height / TILE : 1;
				if (w == 0 || h == 0 || nx == 0 || nz == 0) continue;
				// Both arrays are already packed when the codec first enforces its byte limit.
				int joins = geometricJoinCapacity(spacing, w, h, Integer.MAX_VALUE);
				if (joins != 0) bytes = Math.addExact(bytes, Math.multiplyExact(Math.multiplyExact((long) nx, nz), joinedBytes(joins)));
			}
		}
		return bytes;
	}

	/** One composed product, including empty directory slots and the derived support masks. */
	public static long actualRasterColumnsBytes(StoredForm form) {
		long bytes = arrayBytes(Math.multiplyExact(8L, tileCount(form)));
		for (StoredForm.Tile tile : form.tiles) {
			if (tile == null) continue;
			int joins = tile.joins == null ? 0 : Math.toIntExact(tile.joins.bytes() / JOIN_BYTES);
			bytes = Math.addExact(bytes, rasterColumns(storedMask(tile), tile.support2 != null, joins));
		}
		return bytes;
	}

	private static long rasterColumns(int mask, boolean support, int joins) {
		long bytes = 128; // StoredForm.Tile
		for (Layer layer : LAYERS) {
			if (layer.present(mask)) bytes = Math.addExact(bytes, layer.bytes());
		}
		if (support) bytes = Math.addExact(bytes, arrayBytes(NODE_COUNT));
		return joins == 0 ? bytes : Math.addExact(bytes, joinedBytes(joins));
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
				return index.decodePresentTile(blob, tx, tz, entry, GrantObserver.NONE);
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
		GrantObserver observer = tiles.observer();
		try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			// One fixed header builder, its trimmed copy and bounded UTF/fingerprint scratch.
			observer.resize(WRITE_HEADER_WORK);
			byte[] headerBytes = writeHeader(header);
			long maximum = Math.min(limits.maximumEncodedBytes(), limits.maximumUncompressedBytes());
			long indexStart = headerBytes.length;
			long offset = Math.addExact(indexStart, indexLength(header));
			if (offset > maximum) throw new IOException("Raster header and tile index exceed the configured limit");
			writeFully(channel, ByteBuffer.wrap(headerBytes), ArtifactStreams.HEADER_BYTES);
			observer.resize(ENTRY_WORK);
			ByteBuffer entry = ByteBuffer.allocate(INDEX_ENTRY_BYTES);
			int total = Math.multiplyExact(header.tilesX(), header.tilesZ());
			int batchSize = batchSize(parallelism.workers());
			for (int start = 0; start < total;) {
				int length = Math.min(batchSize, total - start);
				BatchTile[] batch = encodeBatch(header, tiles, limits, parallelism, cancelled, start, length, observer);
				for (BatchTile tile : batch) {
					checkCancelled(cancelled);
					entry.clear();
					if (tile == null) {
						entry.putLong(0L).putInt(0).putInt(0).putShort((short) 0);
					} else {
						if (tile.length > maximum - offset) throw new IOException("Raster payload exceeds the configured limit");
						writeFully(channel, ByteBuffer.wrap(tile.encoded, 0, tile.length), ArtifactStreams.HEADER_BYTES + offset);
						entry.putLong(offset).putInt(tile.length).putInt(tile.crc32c).putShort((short) tile.flags);
						offset += tile.length;
					}
					entry.flip();
					writeFully(channel, entry, ArtifactStreams.HEADER_BYTES + indexStart);
					indexStart += INDEX_ENTRY_BYTES;
				}
				start += length;
				observer.resize(ENTRY_WORK);
			}
			checkCancelled(cancelled);
			// ArtifactStreams.finishUncompressed reads this payload with a single buffer capped at 1 MiB.
			observer.resize(2048 + arrayBytes(Math.min(1L << 20, offset)) + arrayBytes(ArtifactStreams.HEADER_BYTES));
			ArtifactStreams.finishUncompressed(channel, key, limits);
			channel.force(true);
		} finally {
			observer.resize(0);
		}
	}

	private static int batchSize(int workers) {
		return workers <= 1 ? 1 : 2 * Math.min(MAXIMUM_TILE_BATCH / 2, workers);
	}

	private static long batchDirectory(int slots) {
		return Math.addExact(ENTRY_WORK, arrayBytes(Math.multiplyExact(8L, slots)));
	}

	private static long planningBytes(long directory, int slots) {
		return Math.addExact(directory, Math.multiplyExact(slots, BatchTile.OBJECT + TILE_OBJECT + JOINS_OBJECT));
	}

	private static long parallelBatchBytes(Header header, StoredForm form, ArtifactLimits limits, int start, int length, long directory) {
		if (form == null || form.header.tilesX != header.tilesX() || form.header.tilesZ != header.tilesZ()
				|| form.tiles.length != header.tilesX() * header.tilesZ()) {
			// Opaque sources have no directory. Admit the current batch before dispatch without reading ahead.
			int joins = maximumJoins(header.width(), header.height(), header.spacing(), limits);
			return Math.addExact(directory, Math.multiplyExact(length, writeTileBytes(FIXED_LAYER_MASK, joins, limits)));
		}
		// Only inspect immutable sizes here. Layer, ownership and codec errors belong to the worker in task order.
		long peak = directory;
		for (int i = start; i < start + length; i++) {
			StoredForm.Tile tile = form.tiles[i];
			if (tile == null) continue;
			int joins = tile.joins == null ? 0 : Math.toIntExact(tile.joins.bytes() / JOIN_BYTES);
			peak = Math.addExact(peak, writeTileBytes(layerMask(tile), joins, limits));
		}
		return peak;
	}

	private static BatchTile[] encodeBatch(Header header, TileSource tiles, ArtifactLimits limits, HydrologyParallelism parallelism,
		BooleanSupplier cancelled, int start, int length, GrantObserver observer) throws IOException {
		long directory = batchDirectory(length);
		observer.resize(planningBytes(directory, length));
		BatchTile[] batch = new BatchTile[length];
		// Only the direct executor can resize on the caller after fetching its single tile.
		boolean direct = parallelism == HydrologyParallelism.direct();
		if (!direct && observer != GrantObserver.NONE) {
			observer.resize(parallelBatchBytes(header, tiles.frozenForm(), limits, start, length, directory));
		}
		try {
			parallelism.forEach(0, length, cancelled, (from, to) -> {
				for (int i = from; i < to; i++) {
					checkCancelled(cancelled);
					int position = start + i;
					int tx = position % header.tilesX();
					int tz = position / header.tilesX();
					try {
						Tile tile = tiles.tile(tx, tz);
						BatchTile pending = tile == null ? null : new BatchTile(tile, limits, tileFlags(header, tx, tz, tile), predictsHeights(header));
						if (direct) observer.resize(pending == null ? directory : Math.addExact(directory, pending.peakBytes()));
						if (pending != null) {
							pending.encode();
							batch[i] = pending;
						}
					} catch (IOException failure) {
						throw new UncheckedIOException(failure);
					}
				}
			});
		} catch (UncheckedIOException failure) {
			throw failure.getCause();
		}
		long retained = directory;
		for (BatchTile tile : batch) {
			if (tile != null) retained = Math.addExact(retained, tile.bytes());
		}
		observer.resize(retained);
		return batch;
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

	/** The limits this container was opened with. */
	ArtifactLimits limits() {
		return this.verifiedIndex.limits;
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
		return this.readTile(tx, tz, GrantObserver.NONE);
	}

	/** Transfers the decoded tile's capacity to the caller, which retires it after the last use. */
	public Tile readTile(int tx, int tz, GrantObserver observer) throws IOException {
		try {
			TileMetadata entry = this.tileMetadata(tx, tz);
			if (!entry.present()) {
				observer.resize(0);
				return null;
			}
			observer.resize(decodeBase(entry.length()));
			Tile tile = this.verifiedIndex.readPresentTile(this.channel, tx, tz, entry, observer);
			if (observer != GrantObserver.NONE) observer.resize(tile.bytes());
			return tile;
		} catch (IOException | RuntimeException | Error failure) {
			observer.resize(0);
			throw failure;
		}
	}

	private static long decodeBase(int length) {
		return Math.addExact(CODEC_OBJECTS + arrayBytes(1), arrayBytes(length));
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
			return this.readTile(path, tx, tz, GrantObserver.NONE);
		}

		/** Charges the decode before allocation and transfers only the returned tile to the caller's account. */
		public Tile readTile(Path path, int tx, int tz, GrantObserver observer) throws IOException {
			try {
				TileMetadata entry = this.tileMetadata(tx, tz);
				if (!entry.present()) {
					observer.resize(0);
					return null;
				}
				observer.resize(decodeBase(entry.length()));
				Tile tile;
				try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
					tile = this.readPresentTile(channel, tx, tz, entry, observer);
				}
				if (observer != GrantObserver.NONE) observer.resize(tile.bytes());
				return tile;
			} catch (IOException | RuntimeException | Error failure) {
				observer.resize(0);
				throw failure;
			}
		}

		private Tile readPresentTile(FileChannel channel, int tx, int tz, TileMetadata entry, GrantObserver observer) throws IOException {
			byte[] blob = new byte[entry.length()];
			readFully(channel, ByteBuffer.wrap(blob), ArtifactStreams.HEADER_BYTES + entry.offset());
			return this.decodePresentTile(blob, tx, tz, entry, observer);
		}

		private Tile decodePresentTile(byte[] blob, int tx, int tz, TileMetadata entry, GrantObserver observer) throws IOException {
			if (checksum(blob) != entry.crc32c()) throw new ArtifactRejectedException("Raster tile CRC32C does not match");
			Tile tile = inflateTile(blob, this.header, tx, tz, this.limits, observer);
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
			if (version != SEMANTIC_VERSION && version != PROFILE_PAYLOAD_VERSION) {
				throw new UnsupportedArtifactVersionException("Raster container", "payload", version, PROFILE_PAYLOAD_VERSION);
			}
			ComputationProfile profile = version == PROFILE_PAYLOAD_VERSION ? ComputationProfile.read(input) : ComputationProfile.STANDARD;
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
				readFingerprint(input), readFingerprint(input), profile);
		} catch (EOFException truncated) {
			throw new ArtifactRejectedException("Raster container header is truncated", truncated);
		} catch (IllegalArgumentException invalid) {
			throw new ArtifactRejectedException("Raster container header is invalid: " + invalid.getMessage(), invalid);
		}
	}

	private static byte[] writeHeader(Header header) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(MAXIMUM_HEADER_BYTES);
		try (DataOutputStream output = new DataOutputStream(bytes)) {
			output.writeInt(MAGIC);
			boolean profiled = !header.profile().equals(ComputationProfile.STANDARD);
			output.writeInt(profiled ? PROFILE_PAYLOAD_VERSION : SEMANTIC_VERSION);
			if (profiled) header.profile().write(output);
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
		int owned = 0;
		int every = -1;
		for (int z = APRON_LOW; z < APRON_LOW + interiorHeight; z++) {
			int first = z * EDGE + APRON_LOW;
			owned |= union(tile.flags(), first, first + interiorWidth, 0);
			every &= ~union(tile.flags(), first, first + interiorWidth, -1);
		}
		if ((owned & OWNED) == 0) throw new ArtifactRejectedException("Present raster tile has no owned interior node");
		boolean allOwned = (every & OWNED) != 0;
		boolean allOcean = (every & OCEAN) != 0;
		int marks = union(tile.flags(), 0, NODE_COUNT, 0);
		boolean water = (marks & WATER) != 0;
		boolean lake = (marks & LAKE) != 0;
		boolean floor = (marks & FLOOR) != 0 || tile.flags2() != null && (union(tile.flags2(), 0, NODE_COUNT, 0) & SECONDARY_FLOOR) != 0;
		if (tile.lake() != null) {
			for (int i = 0; i < NODE_COUNT; i++) {
				if ((tile.flags()[i] & LAKE) != 0 ? tile.lake()[i] <= 0 : tile.lake()[i] != 0) {
					throw new ArtifactRejectedException("Raster tile has an invalid lake index");
				}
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

	/** The bits that any of these nodes holds, each node taken with these flips. */
	private static int union(byte[] nodes, int from, int to, int flips) {
		int single = 0;
		long words = 0;
		int i = from;
		for (long flip = flips; i + Long.BYTES <= to; i += Long.BYTES) words |= (long) WORDS.get(nodes, i) ^ flip;
		for (; i < to; i++) single |= nodes[i] ^ flips;
		words |= words >>> 32;
		words |= words >>> 16;
		return (single | (int) (words | words >>> 8)) & 255;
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
		return geometricJoinCapacity(spacing, width, height, Math.max(0, remainingBytes / JOIN_BYTES));
	}

	private static int geometricJoinCapacity(double spacing, int width, int height, int cap) {
		long x = (long) Math.min(cap, Math.ceil(width * spacing) + 1.0);
		long z = (long) Math.min(cap, Math.ceil(height * spacing) + 1.0);
		return (int) Math.min(cap, Math.multiplyExact(x, z));
	}

	static long compressedBound(long rawBytes) {
		// Allow more than zlib's worst-case overhead.
		return Math.addExact(rawBytes, Math.addExact(rawBytes / 128, 1024L));
	}

	private static int encodedCapacity(long raw, ArtifactLimits limits) {
		return Math.toIntExact(Math.min(Math.min(limits.maximumEncodedBytes(), Integer.MAX_VALUE - 8L), compressedBound(raw)));
	}

	private static long compressionBytes(long objects, long raw, int capacity) {
		long buffers = Math.addExact(arrayBytes(raw), arrayBytes(capacity));
		long codec = Math.addExact(CODEC_OBJECTS, arrayBytes(CODEC_BUFFER));
		return Math.addExact(Math.addExact(objects, codec), buffers);
	}

	/** Whether the final heights are {@link PredictedHeights}. Earlier producers store them plain. */
	private static boolean predictsHeights(Header header) {
		return header.prodAlgorithmVersion() >= StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION;
	}

	private static final class BatchTile {
		private static final long OBJECT = 64;
		/** With predicted heights a tenth smaller than the fastest level, for about half a second more of one thread on a large landmass. */
		private static final int PREDICTED_LEVEL = 6;
		private final int mask;
		private final int rawLength;
		private final int capacity;
		private Tile source;
		private byte[] encoded;
		private int length;
		private final int flags;
		private final boolean predicted;
		private int crc32c;

		BatchTile(Tile tile, ArtifactLimits limits, int flags, boolean predicted) throws IOException {
			this.source = tile;
			this.flags = flags;
			this.predicted = predicted;
			int layers = 0;
			for (Layer layer : LAYERS) {
				if (layer.values.apply(tile) != null) layers |= layer.presentBit;
			}
			long bytes = rawTileLength(layers);
			if (tile.joins() != null) {
				layers |= HAS_JOINS;
				long extra = Math.addExact(Integer.BYTES, Math.multiplyExact((long) JOIN_BYTES, tile.joins().keys().length));
				if (extra > limits.maximumUncompressedBytes()) throw new IOException("Raster joined columns exceed the configured limit");
				bytes = Math.addExact(bytes, extra);
			}
			if (bytes > Integer.MAX_VALUE - 8L) throw new IOException("Raster tile exceeds Java array bounds");
			this.mask = layers;
			this.rawLength = (int) bytes;
			this.capacity = encodedCapacity(bytes, limits);
		}

		long bytes() {
			long bytes = OBJECT;
			if (this.source != null) bytes += TILE_OBJECT + (this.source.joins() == null ? 0 : JOINS_OBJECT);
			return this.encoded == null ? bytes : Math.addExact(bytes, arrayBytes(this.encoded.length));
		}

		long peakBytes() {
			return compressionBytes(this.bytes(), this.rawLength, this.capacity);
		}

		void encode() throws IOException {
			ByteBuffer raw = ByteBuffer.allocate(this.rawLength);
			raw.put((byte) this.mask);
			for (Layer layer : LAYERS) {
				if (!layer.present(this.mask)) continue;
				if (layer == Layer.Z_FINAL && this.predicted) PredictedHeights.write(raw, this.source.zFinal(), EDGE);
				else layer.write(raw, layer.values.apply(this.source));
			}
			JoinedColumns joins = this.source.joins();
			if (joins != null) {
				raw.putInt(joins.keys().length);
				for (int i = 0; i < joins.keys().length; i++) {
					raw.putLong(joins.keys()[i]).putDouble(joins.heights()[i]);
				}
			}
			this.source = null;
			// Match DeflateArtifactCompression's single input, finish and chunk order. Keep the
			// admitted output array, avoiding both a growing stream and its final trimmed copy.
			this.encoded = new byte[this.capacity];
			byte[] buffer = new byte[CODEC_BUFFER];
			Deflater deflater = new Deflater(this.predicted ? PREDICTED_LEVEL : Deflater.BEST_SPEED);
			try {
				deflater.setInput(raw.array());
				deflater.finish();
				while (!deflater.finished()) {
					int count = deflater.deflate(buffer);
					if (count > this.capacity - this.length) throw new IOException("Compressed hydrology artifact exceeds configured limit");
					System.arraycopy(buffer, 0, this.encoded, this.length, count);
					this.length += count;
				}
			} finally {
				deflater.end();
			}
			CRC32C crc = new CRC32C();
			crc.update(this.encoded, 0, this.length);
			this.crc32c = (int) crc.getValue();
		}
	}

	private static Tile inflateTile(byte[] blob, Header header, int tx, int tz, ArtifactLimits limits, GrantObserver observer) throws IOException {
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
			long working = 0;
			if (observer != GrantObserver.NONE) {
				working = Math.addExact(decodeBase(blob.length), arrayBytes(bytes - 1));
				working = Math.addExact(working, TILE_OBJECT + arrayBytes(8L * LAYERS.length));
				for (Layer layer : LAYERS) {
					if (layer.present(mask)) working = Math.addExact(working, layer.bytes());
				}
				observer.resize(working);
			}
			byte[] raw = inflateExactly(inflater, bytes - 1);
			ByteBuffer input = ByteBuffer.wrap(raw);
			Object[] arrays = new Object[LAYERS.length];
			for (Layer layer : LAYERS) {
				if (!layer.present(mask)) continue;
				arrays[layer.ordinal()] = layer == Layer.Z_FINAL && predictsHeights(header) ? PredictedHeights.read(input, EDGE) : layer.read(input);
			}
			JoinedColumns joins = hasJoins
				? readJoins(inflater, input.getInt(), header, tx, tz, limits.maximumUncompressedBytes() - Integer.BYTES, observer, working) : null;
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

	private static JoinedColumns readJoins(Inflater inflater, int count, Header header, int tx, int tz, int remainingBytes,
		GrantObserver observer, long working)
		throws DataFormatException, ArtifactRejectedException {
		int width = Math.min(TILE, header.width() - tx * TILE);
		int height = Math.min(TILE, header.height() - tz * TILE);
		if (count <= 0 || count > joinCapacity(header.spacing(), width, height, remainingBytes)) {
			throw new ArtifactRejectedException("Raster joined-column count exceeds the tile bounds");
		}
		int bytes = Math.multiplyExact(count, JOIN_BYTES);
		if (observer != GrantObserver.NONE) {
			observer.resize(Math.addExact(working, Math.addExact(arrayBytes(bytes), joinedBytes(count))));
		}
		ByteBuffer input = ByteBuffer.wrap(inflateExactly(inflater, bytes));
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

		long bytes() {
			return arrayBytes(Math.multiplyExact((long) NODE_COUNT, this.elementBytes));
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
			int end = input.position() + NODE_COUNT * this.elementBytes;
			Object result;
			if (this.elementBytes == Float.BYTES) {
				float[] floats = new float[NODE_COUNT];
				input.asFloatBuffer().get(floats);
				result = floats;
			} else {
				short[] shorts = new short[NODE_COUNT];
				input.asShortBuffer().get(shorts);
				result = shorts;
			}
			input.position(end);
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
