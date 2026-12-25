package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer.ReadParameter;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.NamedArray;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.Vectors;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TileSource;

/** Adapts the frozen stored form to the format-neutral raster and vectors codecs. */
public final class StoredFormFiles {
	public static final int STORED_FORM_VERSION = StoredForm.VERSION;
	// The frozen solver does not expose a separate algorithm constant.
	public static final int PROD_ALGORITHM_VERSION = 11;

	private static final List<String> VECTOR_ORDER = List.of(
		"start", "x", "z", "water", "depth", "width", "order", "receiving", "end", "lakeLevel", "lakeNodes",
		"indexOriginX", "indexOriginZ", "cellsX", "cellsZ", "cellStart", "cellSegment"
	);

	private static final List<String> CAPTURE_ORDER = List.of(
		"step", "capturePoint", "aggressorHead", "passVictim", "passAggressor", "areaMoved", "oldOutlet", "newOutlet"
	);
	private static final List<String> RELICT_ORDER = List.of("kind", "parent", "age");
	private static final List<String> SHOULDER_ORDER = List.of("shoulder");
	private static final List<String> TERRACE_ORDER = List.of("terraceColumns", "terraceStrengths");
	private static final List<List<String>> OPTIONAL_GROUPS = List.of(RELICT_ORDER, SHOULDER_ORDER, TERRACE_ORDER, CAPTURE_ORDER);

	private StoredFormFiles() {
	}

	public record Written(ArtifactKey raster, ArtifactKey vectors, ArtifactFingerprint storedFormHash) {
	}

	public static Written write(HydrologyArtifactStore store, long seed, ArtifactFingerprint inputFingerprint,
		ArtifactFingerprint settingsFingerprint, String domainId, int unitsPerNormalized,
		ArtifactFingerprint inputContentHash, StoredForm form) throws IOException {
		return write(store, seed, inputFingerprint, settingsFingerprint, domainId, unitsPerNormalized, inputContentHash, form,
			ArtifactFingerprint.parse(ContentHash.of(form)), HydrologyParallelism.direct(), () -> false);
	}

	public static Written write(HydrologyArtifactStore store, long seed, ArtifactFingerprint inputFingerprint,
		ArtifactFingerprint settingsFingerprint, String domainId, int unitsPerNormalized, ArtifactFingerprint inputContentHash,
		StoredForm form, ArtifactFingerprint storedHash, HydrologyParallelism parallelism, BooleanSupplier cancelled) throws IOException {
		checkCancelled(cancelled);
		Written keys = keys(seed, inputFingerprint, settingsFingerprint, domainId, form.header, storedHash);
		store.writeRaster(keys.raster(), rasterHeader(domainId, unitsPerNormalized, inputContentHash, form.header, storedHash), rasterTiles(form),
			parallelism, cancelled);
		checkCancelled(cancelled);
		store.write(keys.vectors(), encodeVectors(domainId, keys.raster().fingerprint(), form),
			new VectorsArtifactSerializer(), CompressionCodec.DEFLATE);
		checkCancelled(cancelled);
		return keys;
	}

	/** The keys of a stored form in a world of this identity, as {@link #write} names its files; nothing is written. */
	public static Written keys(long seed, ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint, String domainId,
		StoredForm.Header header, ArtifactFingerprint storedHash) {
		ArtifactFingerprint rasterFingerprint = HydrologyArtifactFingerprints.raster(seed, inputFingerprint, settingsFingerprint,
			domainId, PROD_ALGORITHM_VERSION, header.version, header.originX, header.originZ, header.spacing,
			header.width, header.height, storedHash);
		ArtifactKey rasterKey = new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION, rasterFingerprint);
		ArtifactKey vectorsKey = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION,
			HydrologyArtifactFingerprints.vectors(rasterFingerprint, storedHash));
		return new Written(rasterKey, vectorsKey, storedHash);
	}

	/** The raster header {@link #write} gives a stored form. */
	public static RasterContainer.Header rasterHeader(String domainId, int unitsPerNormalized, ArtifactFingerprint inputContentHash,
		StoredForm.Header header, ArtifactFingerprint storedHash) {
		var parameters = readParameters(header.read);
		return new RasterContainer.Header(header.version, PROD_ALGORITHM_VERSION, domainId,
			header.originX, header.originZ, header.spacing, header.width, header.height, header.seaLevel, parameters,
			unitsPerNormalized, StoredForm.TILE, StoredForm.APRON_LO, StoredForm.APRON_HI, header.tilesX, header.tilesZ,
			storedHash, inputContentHash);
	}

	private static List<ReadParameter> readParameters(ReadParameters read) {
		return read.asMap().entrySet().stream()
			.map(entry -> new ReadParameter(entry.getKey(), ((Number) entry.getValue()).doubleValue())).toList();
	}

	/** The stored form's tiles as the raster container takes them. */
	public static RasterContainer.TileSource rasterTiles(StoredForm form) {
		TileSource tiles = form.source();
		return (tx, tz) -> {
			StoredForm.Tile tile = tiles.tile(tx, tz);
			return tile == null ? null : new RasterContainer.Tile(tile.dz, tile.flags, tile.zFinal, tile.lake, tile.rock,
				tile.alluvium, tile.flags2, tile.landLaid, tile.beltCorrection, StoredFormCoreAccess.joinedColumns(tile.joins));
		};
	}

	/** The complete vectors file of a stored form: the DEFLATE envelope, byte for byte what {@link #write} stores. */
	public static byte[] vectorsFile(Written keys, String domainId, StoredForm form, ArtifactCompressionRegistry codecs,
		ArtifactLimits limits) throws IOException {
		byte[] payload = new VectorsArtifactSerializer().serialize(encodeVectors(domainId, keys.raster().fingerprint(), form));
		return ArtifactEnvelope.encode(keys.vectors(), payload, codecs.require(CompressionCodec.DEFLATE), limits);
	}

	public static StoredForm read(HydrologyArtifactStore store, ArtifactLimits limits,
		ArtifactKey rasterKey, ArtifactKey vectorsKey) throws IOException {
		try (RasterContainer raster = RasterContainer.open(store.directory().resolve(rasterKey.fileName()), rasterKey,
			HydrologyArtifactCodecs.production(), limits)) {
			return readForm(raster.header(), raster::readTile, readHeader(raster.header()),
				readStoredVectors(store, rasterKey, vectorsKey, raster.header()), () -> false);
		}
	}

	/** Reads all tiles from an already verified raster and checks the vectors envelope in one streaming DEFLATE pass. */
	public static StoredForm read(HydrologyArtifactStore store, RasterContainer raster, ArtifactKey rasterKey, ArtifactKey vectorsKey,
		BooleanSupplier cancelled) throws IOException {
		checkCancelled(cancelled);
		var header = readHeader(raster.header());
		requireVectorsKey(rasterKey, vectorsKey, raster.header());
		var vectors = validateVectors(store.readRequired(vectorsKey, new VectorsArtifactSerializer(), CompressionCodec.DEFLATE, cancelled),
			rasterKey, raster.header());
		return readForm(raster.header(), raster::readTile, header, vectors, cancelled);
	}

	/** One caller-owned bundle stream, with its exact expected envelope and size bounds. */
	public record Frame(InputStream input, ArtifactKey key, ArtifactLimits limits, ArtifactStreams.HeaderCheck check) {}

	public record VerifiedForm(RasterContainer.VerifiedIndex raster, StoredForm form) {}

	/** Verifies the two transport streams and the decoded hash without opening a store. */
	public static VerifiedForm readVerified(Frame raster, Frame vectors, ArtifactCompressionRegistry codecs,
		RasterContainer.HeaderCheck rasterCheck) throws IOException {
		return RasterContainer.readVerified(raster.input(), raster.key(), codecs, raster.limits(), raster.check(), header -> {
			requireProducer(header);
			rasterCheck.check(header);
		}, (index, tiles) -> {
			var header = index.header();
			var storedHeader = readHeader(header);
			requireVectorsKey(raster.key(), vectors.key(), header);
			var framed = ArtifactStreams.readVerified(vectors.input(), vectors.key(), codecs, vectors.limits(),
				new VectorsArtifactSerializer(), envelope -> {
					vectors.check().check(envelope);
					if (envelope.codec() != CompressionCodec.DEFLATE) {
						throw new RequiredArtifactException("Fluvial vectors must use DEFLATE");
					}
				});
			return new VerifiedForm(index, readForm(header, tiles, storedHeader, validateVectors(framed, raster.key(), header), () -> false));
		});
	}

	private static StoredForm readForm(RasterContainer.Header raster, RasterContainer.TileSource source,
		StoredForm.Header header, StoredVectors vectors, BooleanSupplier cancelled) throws IOException {
		var tiles = new StoredForm.Tile[Math.multiplyExact(header.tilesX, header.tilesZ)];
		for (int tz = 0; tz < header.tilesZ; tz++) {
			for (int tx = 0; tx < header.tilesX; tx++) {
				checkCancelled(cancelled);
				tiles[tz * header.tilesX + tx] = toStoredTile(tx, tz, source.tile(tx, tz));
			}
		}
		checkCancelled(cancelled);
		var form = new StoredForm(StoredFormCoreAccess.withTerrace(header, vectors.terrace()), tiles, vectors.channels(), vectors.captures());
		if (!ContentHash.of(form).equals(raster.storedFormHash().value())) {
			throw new RequiredArtifactException("Stored fluvial form content hash does not match");
		}
		checkCancelled(cancelled);
		return form;
	}

	private static void checkCancelled(BooleanSupplier cancelled) {
		if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
			throw new CancellationException("Fluvial stored form I/O was cancelled");
		}
	}

	private static void requireProducer(RasterContainer.Header header) throws IOException {
		if (header.storedFormVersion() != STORED_FORM_VERSION) {
			throw new UnsupportedArtifactVersionException("Fluvial raster", "stored form", header.storedFormVersion(), STORED_FORM_VERSION);
		}
		if (header.prodAlgorithmVersion() != PROD_ALGORITHM_VERSION) {
			throw new UnsupportedArtifactVersionException("Fluvial raster", "algorithm", header.prodAlgorithmVersion(), PROD_ALGORITHM_VERSION);
		}
	}

	public static StoredForm.Header readHeader(RasterContainer.Header header) throws IOException {
		requireProducer(header);
		if (header.tile() != StoredForm.TILE || header.apronLow() != StoredForm.APRON_LO || header.apronHigh() != StoredForm.APRON_HI) {
			throw new RequiredArtifactException("Unsupported fluvial stored form tiling " + header.tile() + " / " + header.apronLow()
				+ " / " + header.apronHigh());
		}
		var read = new ReadParameters();
		try {
			for (ReadParameter parameter : header.readParameters()) {
				read.set(parameter.name(), Double.toString(parameter.value()));
			}
		} catch (IllegalArgumentException failure) {
			throw new RequiredArtifactException("Invalid fluvial raster read parameter", failure);
		}
		if (!readParameters(read).equals(header.readParameters())) {
			throw new RequiredArtifactException("Fluvial raster read parameters do not match the frozen schema");
		}
		return new StoredForm.Header(header.originX(), header.originZ(), header.spacing(), header.width(), header.height(),
			header.seaLevel(), read);
	}

	public static ChannelVectors readVectors(HydrologyArtifactStore store, ArtifactKey rasterKey, ArtifactKey vectorsKey,
		RasterContainer.Header header) throws IOException {
		return readStoredVectors(store, rasterKey, vectorsKey, header).channels();
	}

	/** Header and vectors for the lazy reader, with the checked sparse terrace limits restored. */
	public record ReaderData(StoredForm.Header header, ChannelVectors channels) {
	}

	public static ReaderData readReaderData(HydrologyArtifactStore store, ArtifactKey rasterKey, ArtifactKey vectorsKey,
		RasterContainer.Header raster, StoredForm.Header header) throws IOException {
		var decoded = readStoredVectors(store, rasterKey, vectorsKey, raster);
		return new ReaderData(StoredFormCoreAccess.withTerrace(header, decoded.terrace()), decoded.channels());
	}

	private static StoredVectors readStoredVectors(HydrologyArtifactStore store, ArtifactKey rasterKey, ArtifactKey vectorsKey,
		RasterContainer.Header header) throws IOException {
		requireVectorsKey(rasterKey, vectorsKey, header);
		return validateVectors(store.readRequired(vectorsKey, new VectorsArtifactSerializer()), rasterKey, header);
	}

	private static void requireVectorsKey(ArtifactKey rasterKey, ArtifactKey vectorsKey, RasterContainer.Header header) throws IOException {
		ArtifactFingerprint expected = HydrologyArtifactFingerprints.vectors(rasterKey.fingerprint(), header.storedFormHash());
		if (!vectorsKey.equals(new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, expected))) {
			throw new RequiredArtifactException("Fluvial vectors key does not match the raster");
		}
	}

	private record StoredVectors(ChannelVectors channels, StoredForm.CaptureTable captures, TerraceDrainage terrace) {
	}

	private static StoredVectors validateVectors(Vectors vectors, ArtifactKey rasterKey, RasterContainer.Header header) throws IOException {
		List<String> names = vectors.arrays().stream().map(NamedArray::name).toList();
		List<String> expected = new ArrayList<>(VECTOR_ORDER);
		for (List<String> group : OPTIONAL_GROUPS) {
			if (names.contains(group.getFirst())) expected.addAll(group);
		}
		if (!vectors.domainId().equals(header.domainId()) || !vectors.rasterFingerprint().equals(rasterKey.fingerprint())
			|| !names.equals(expected)) {
			throw new RequiredArtifactException("Fluvial vectors identity or array order does not match the raster");
		}
		ChannelVectors decoded = decodeVectors(vectors.arrays(), names.indexOf("kind"), names.indexOf("shoulder"));
		double cellsX = Math.ceil((header.width() - 1) * header.spacing() / ChannelVectors.INDEX_CELL) + 1;
		double cellsZ = Math.ceil((header.height() - 1) * header.spacing() / ChannelVectors.INDEX_CELL) + 1;
		if (decoded.indexOriginX != header.originX() || decoded.indexOriginZ != header.originZ()
			|| decoded.cellsX != cellsX || decoded.cellsZ != cellsZ) {
			throw new RequiredArtifactException("Fluvial vector index geometry does not match the raster");
		}
		int capture = names.indexOf("step");
		int terrace = names.indexOf("terraceColumns");
		return new StoredVectors(decoded, capture < 0 ? null : decodeCaptures(vectors.arrays(), capture, header.width() * header.height()),
			terrace < 0 ? null : decodeTerrace(vectors.arrays(), terrace, header));
	}

	/** The caller owns the open raster and any tile cache. */
	public static TileSource tileSource(RasterContainer raster) {
		return (tx, tz) -> {
			try {
				return readTile(raster, tx, tz);
			} catch (IOException failure) {
				throw new UncheckedIOException(failure);
			}
		};
	}

	public static StoredForm.Tile readTile(RasterContainer raster, int tx, int tz) throws IOException {
		var header = raster.header();
		if (tx < 0 || tz < 0 || tx >= header.tilesX() || tz >= header.tilesZ()) return null;
		return toStoredTile(tx, tz, raster.readTile(tx, tz));
	}

	public static StoredForm.Tile toStoredTile(int tx, int tz, RasterContainer.Tile tile) {
		if (tile == null) return null;
		var stored = new StoredForm.Tile(tx, tz, tile.dz(), tile.zFinal(), tile.flags(), tile.lake(), tile.rock(),
			tile.alluvium(), tile.flags2(), tile.landLaid(), tile.beltCorrection());
		return StoredFormCoreAccess.withJoins(stored, tile.joins());
	}

	private static Vectors encodeVectors(String domainId, ArtifactFingerprint raster, StoredForm form) {
		ChannelVectors vectors = form.vectors;
		List<NamedArray> arrays = new ArrayList<>(VECTOR_ORDER.size());
		appendArrays(arrays, VECTOR_ORDER,
			vectors.start, vectors.x, vectors.z, vectors.water, vectors.depth, vectors.width, vectors.order, vectors.receiving,
			vectors.end, vectors.lakeLevel, vectors.lakeNodes, new double[] {vectors.indexOriginX}, new double[] {vectors.indexOriginZ},
			new int[] {vectors.cellsX}, new int[] {vectors.cellsZ}, vectors.cellStart, vectors.cellSegment);
		if (vectors.kind != null) appendArrays(arrays, RELICT_ORDER, vectors.kind, vectors.parent, vectors.age);
		if (vectors.shoulder != null) appendArrays(arrays, SHOULDER_ORDER, vectors.shoulder);
		if (form.header.terraceDrainage != null) {
			long[] keys = StoredFormCoreAccess.terraceKeys(form.header.terraceDrainage);
			byte[] strengths = StoredFormCoreAccess.terraceStrengths(form.header.terraceDrainage);
			// An empty pair records the frozen unchecked sentinel. The omitted pair records absence.
			appendArrays(arrays, TERRACE_ORDER, keys == null ? new long[0] : keys, strengths == null ? new byte[0] : strengths);
		}
		StoredForm.CaptureTable captures = form.captures;
		if (captures != null) {
			appendArrays(arrays, CAPTURE_ORDER, captures.step, captures.capturePoint, captures.aggressorHead, captures.passVictim,
				captures.passAggressor, captures.areaMoved, captures.oldOutlet, captures.newOutlet);
		}
		return new Vectors(domainId, raster, arrays);
	}

	private static void appendArrays(List<NamedArray> arrays, List<String> names, Object... values) {
		for (int i = 0; i < names.size(); i++) {
			arrays.add(new NamedArray(names.get(i), values[i]));
		}
	}

	private static TerraceDrainage decodeTerrace(List<NamedArray> arrays, int first, RasterContainer.Header header)
		throws RequiredArtifactException {
		try {
			long[] keys = array(arrays, first, long[].class);
			byte[] strengths = array(arrays, first + 1, byte[].class);
			if (keys.length != strengths.length) throw new IllegalArgumentException("terrace limits length");
			if (keys.length == 0) return StoredFormCoreAccess.terrace(null, null);
			double invSpacing = 1.0 / header.spacing();
			for (int i = 0; i < keys.length; i++) {
				long key = keys[i];
				int u = (int) Math.floor(((int) key - header.originX()) * invSpacing);
				int v = (int) Math.floor(((int) (key >> 32) - header.originZ()) * invSpacing);
				if ((i > 0 && key <= keys[i - 1]) || u < 0 || v < 0 || u >= header.width() || v >= header.height()) {
					throw new IllegalArgumentException("terrace limits must be sorted, unique and within the lattice");
				}
			}
			return StoredFormCoreAccess.terrace(keys, strengths);
		} catch (IllegalArgumentException failure) {
			throw new RequiredArtifactException("Invalid fluvial terrace limits: " + failure.getMessage(), failure);
		}
	}

	private static StoredForm.CaptureTable decodeCaptures(List<NamedArray> a, int first, int nodes) throws IOException {
		try {
			return StoredForm.CaptureTable.fromColumns(nodes, array(a, first, int[].class), array(a, first + 1, int[].class),
				array(a, first + 2, int[].class), array(a, first + 3, int[].class), array(a, first + 4, int[].class),
				array(a, first + 5, float[].class), array(a, first + 6, int[].class), array(a, first + 7, int[].class));
		} catch (IllegalArgumentException failure) {
			throw new RequiredArtifactException("Invalid fluvial capture table: " + failure.getMessage(), failure);
		}
	}

	private static ChannelVectors decodeVectors(List<NamedArray> a, int relicts, int shoulder) throws IOException {
		try {
			double[] originX = array(a, 11, double[].class);
			double[] originZ = array(a, 12, double[].class);
			int[] cellsX = array(a, 13, int[].class);
			int[] cellsZ = array(a, 14, int[].class);
			if (originX.length != 1 || originZ.length != 1 || cellsX.length != 1 || cellsZ.length != 1
				|| !Double.isFinite(originX[0]) || !Double.isFinite(originZ[0])) {
				throw new IllegalArgumentException("vector index dimensions");
			}
			int[] cellStart = array(a, 15, int[].class);
			int[] cellSegment = array(a, 16, int[].class);
			if (cellsX[0] < 1 || cellsZ[0] < 1 || (long) cellsX[0] * cellsZ[0] + 1 != cellStart.length) {
				throw new IllegalArgumentException("vector index length");
			}
			for (int i = 1; i < cellStart.length; i++) {
				if (cellStart[i - 1] > cellStart[i]) throw new IllegalArgumentException("vector index offsets are not ascending");
			}
			var vectors = ChannelVectors.of(array(a, 0, int[].class), array(a, 1, float[].class), array(a, 2, float[].class),
				array(a, 3, float[].class), array(a, 4, float[].class), array(a, 5, float[].class), array(a, 6, int[].class),
				array(a, 7, int[].class), array(a, 8, byte[].class),
				relicts < 0 ? null : array(a, relicts, byte[].class), relicts < 0 ? null : array(a, relicts + 1, int[].class),
				relicts < 0 ? null : array(a, relicts + 2, float[].class), array(a, 9, float[].class), array(a, 10, int[].class),
				originX[0], originZ[0], cellsX[0], cellsZ[0], cellStart, cellSegment);
			return StoredFormCoreAccess.withShoulder(vectors, shoulder < 0 ? null : array(a, shoulder, float[].class));
		} catch (IllegalArgumentException | IndexOutOfBoundsException failure) {
			throw new RequiredArtifactException("Invalid fluvial vector arrays", failure);
		}
	}

	private static <T> T array(List<NamedArray> arrays, int index, Class<T> type) {
		Object value = arrays.get(index).values();
		if (!type.isInstance(value)) throw new IllegalArgumentException("Unexpected vector type for " + arrays.get(index).name());
		return type.cast(value);
	}
}
