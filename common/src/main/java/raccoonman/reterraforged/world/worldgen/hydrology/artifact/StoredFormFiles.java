package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer.ReadParameter;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.NamedArray;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.Vectors;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.DeltaColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochHistoryFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LandformFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TileSource;

/** Adapts the frozen stored form to the format-neutral raster and vectors codecs. */
public final class StoredFormFiles {
	public static final int STORED_FORM_VERSION = StoredForm.VERSION;
	public static final int MATERIAL_PROD_ALGORITHM_VERSION = 20;
	public static final int SEGMENTED_PROD_ALGORITHM_VERSION = 21;
	public static final int CONFLUENCE_PROD_ALGORITHM_VERSION = 22;
	public static final int RETREAT_PROD_ALGORITHM_VERSION = 23;
	public static final int LAYERED_BANKS_PROD_ALGORITHM_VERSION = 24;
	/** The producer of the release 0.0.9, whose worlds this build opens. */
	public static final int BANK_AND_LAKE_PROD_ALGORITHM_VERSION = 25;
	/** The producer of the release 0.0.10, whose worlds this build opens. */
	public static final int NATURAL_RIVERS_PROD_ALGORITHM_VERSION = 26;
	/** The producer of the release 0.0.11, whose worlds this build opens. */
	public static final int RIVER_DELTAS_PROD_ALGORITHM_VERSION = 27;
	/** Producer 28 of release 0.0.12 introduced {@link PredictedHeights}. */
	public static final int COMPACT_FILES_PROD_ALGORITHM_VERSION = 28;
	/** Producer 29 of 0.0.13-dev.1 first named the rock settings of river beds in the terrain input. */
	public static final int RIVER_KINDS_PROD_ALGORITHM_VERSION = 29;
	/** Pools shoal into riffles where the header carries the poolLips mark. */
	public static final int POOL_LIPS_PROD_ALGORITHM_VERSION = 30;
	public static final int RIVER_PLAN_PROD_ALGORITHM_VERSION = 31;
	public static final int FINER_RIVERS_PROD_ALGORITHM_VERSION = 32;
	public static final int OPEN_MOUTHS_PROD_ALGORITHM_VERSION = 33;
	/** Uneven banks, beds, shallows and sea floors where the header carries the softWaters mark. */
	public static final int SOFT_WATERS_PROD_ALGORITHM_VERSION = 34;
	/** Waterfalls and glaciers are selected by the stored landmass. */
	public static final int WATERFALLS_PROD_ALGORITHM_VERSION = StoredForm.WATERFALLS_PRODUCER;
	public static final int ICE_SHORE_PROD_ALGORITHM_VERSION = StoredForm.ICE_SHORE_PRODUCER;
	/** All keys, headers and world records in this process must agree on one writer. */
	public static final int PROD_ALGORITHM_VERSION = StoredForm.CURRENT_PRODUCER;
	public static final int COVERAGE_PROD_ALGORITHM_VERSION = 19;
	public static final int PORTABLE_PROD_ALGORITHM_VERSION = 18;
	public static final int BLOCK_PROD_ALGORITHM_VERSION = 17;
	public static final int PREVIOUS_PROD_ALGORITHM_VERSION = 16;
	public static final int EPOCH_HISTORY_PROD_ALGORITHM_VERSION = 15;
	public static final int ADAPTIVE_PROD_ALGORITHM_VERSION = 14;
	public static final int LEGACY_PROD_ALGORITHM_VERSION = 11;

	private static final List<String> VECTOR_ORDER = List.of(
		"start", "x", "z", "water", "depth", "width", "order", "receiving", "end", "lakeLevel", "lakeNodes",
		"indexOriginX", "indexOriginZ", "cellsX", "cellsZ", "cellStart", "cellSegment"
	);

	private static final List<String> CAPTURE_ORDER = List.of(
		"step", "capturePoint", "aggressorHead", "passVictim", "passAggressor", "areaMoved", "oldOutlet", "newOutlet"
	);
	private static final List<String> RELICT_ORDER = List.of("kind", "parent", "age");
	private static final List<String> SHOULDER_ORDER = List.of("shoulder");
	private static final List<String> DELTA_ORDER = List.of("deltaCells", "deltaColumns", "deltaWidths");
	private static final List<String> DELTA_MOUTH_ORDER = List.of("deltaMouths", "deltaCellMouths");
	private static final List<String> MOUTH_ORDER = List.of("mouthFans", "mouthTapers");
	private static final String GLACIER_ROWS = "glacierRows";
	private static final List<String> RIVER_COLUMN_ORDER = riverColumns(false);
	private static final List<String> RIVER_TYPE_ORDER = List.of("riverTypeRow", "riverType", "riverTypeStrength");
	private static final List<String> RIVER_TABLE_ORDER = Stream.of(RIVER_COLUMN_ORDER, RIVER_TYPE_ORDER).flatMap(List::stream).toList();
	private static final List<String> SECOND_ISLAND_ORDER = riverColumns(true);
	static final String SURFACE_ROWS = "riverSurfaceRows";
	private static final List<String> TERRACE_ORDER = List.of("terraceColumns", "terraceStrengths");
	private static final String ADAPTIVE_FACTS = "adaptiveFacts";
	private static final List<List<String>> OPTIONAL_GROUPS = List.of(RELICT_ORDER, SHOULDER_ORDER, DELTA_ORDER, DELTA_MOUTH_ORDER,
		MOUTH_ORDER, List.of(GLACIER_ROWS), RIVER_TABLE_ORDER, SECOND_ISLAND_ORDER, List.of(SURFACE_ROWS), TERRACE_ORDER, CAPTURE_ORDER, List.of(ADAPTIVE_FACTS));

	private static List<String> riverColumns(boolean second) {
		return Arrays.stream(RiverTable.Column.values()).filter(column -> column.second() == second).map(RiverTable.Column::storedName).toList();
	}

	/** Absolute capacity of the current synchronous operation, excluding caller-owned inputs. */
	@FunctionalInterface
	public interface GrantObserver {
		GrantObserver NONE = bytes -> {};
		void resize(long bytes);
	}

	public static long arrayBytes(long payload) {
		return Math.addExact(32L, Math.addExact(payload, 15L) & ~15L);
	}

	/**
	 * Outer stream arrays only. The same bound covers typed write/readback and full
	 * envelope verification. SHA/provider objects, native zlib, and serializer work
	 * (including the segmented logical pages) have different owners.
	 */
	public static long aprioriEnvelopeBytes(ArtifactLimits limits) {
		return actualEnvelopeBytes(Math.min(Integer.MAX_VALUE, limits.maximumEncodedBytes()),
			Math.max(limits.maximumUncompressedBytes(), limits.maximumInflatedVectorBytes()));
	}

	/** Use proven maxima until both lengths are known. NONE stores the same length twice. */
	public static long actualEnvelopeBytes(long encoded, long plain) {
		if (encoded < 0 || encoded > Integer.MAX_VALUE || plain < 0 || plain > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("invalid envelope length");
		}
		// Header, two one-byte probes, fingerprint/hash reads, clones and digest output.
		long framing = arrayBytes(ArtifactStreams.HEADER_BYTES) + 2 * arrayBytes(1) + 6 * arrayBytes(ArtifactFingerprint.BYTE_LENGTH);
		long serial = arrayBytes(64L << 10);
		long input = arrayBytes(Math.clamp(encoded, 1L, 1L << 20));
		long transfer = arrayBytes(Math.clamp(plain, 1L, 1L << 20));
		return framing + Math.max(2 * serial, input + Math.max(serial, transfer));
	}

	/** Reopened named primitive columns including capture copies, not the frozen source.
	 * In a valid frame each of at most 256 arrays costs its wire payload plus <=47 B.
	 * CaptureTable.fromColumns can duplicate at most that entire set. */
	public static long aprioriVectorReadbackBytes(ArtifactLimits limits) {
		return 2L * (limits.maximumInflatedVectorBytes() + 256L * 47);
	}

	public static long actualVectorReadbackBytes(StoredForm form) {
		var v = form.vectors;
		long vertex = arrayBytes(4L * v.x.length);
		long stream = arrayBytes(4L * v.streamCount);
		long flags = arrayBytes(v.streamCount);
		long columns = arrayBytes(4L * v.start.length) + (v.shoulder == null ? 5 : 6) * vertex
			+ 2 * stream + flags + (v.kind == null ? 0 : 2 * stream + flags)
			+ 2 * arrayBytes(4L * v.lakeCount) + 2 * arrayBytes(8) + 2 * arrayBytes(4)
			+ ChannelVectors.actualVectorIndexBytes(v.cellStart.length - 1, v.cellSegment.length);
		if (form.header.read.softWaters) columns += Math.max(arrayBytes(0), v.mouthFanBytes()) + arrayBytes(4L * v.mouthTapers().length);
		if (form.header.read.glaciers) columns += v.glaciers == null ? arrayBytes(0) : v.glaciers.bytes();
		if (v.deltas != null) {
			columns += arrayBytes(4L * v.deltas.cells().length) + arrayBytes(2L * v.deltas.columns().length) + arrayBytes(v.deltas.cellCount());
			if (v.deltas.mouths() != null) columns += arrayBytes(4L * v.deltas.mouths().length) + arrayBytes(2L * v.deltas.cellMouths().length);
		}
		if (v.table != null) columns = Math.addExact(columns, v.table.bytes());
		if (form.header.read.riverSurface) columns += arrayBytes(Integer.BYTES);
		if (form.header.terraceDrainage != null) {
			long[] keys = StoredFormCoreAccess.terraceKeys(form.header.terraceDrainage);
			int count = keys == null ? 0 : keys.length;
			columns += arrayBytes(8L * count) + arrayBytes(count);
		}
		if (form.captures != null) columns += 16 * arrayBytes(4L * form.captures.size());
		return columns;
	}

	/** Gameplay streams its files. Beside an older entry it restores independent facts
	 * and tiles as well, with the block rows as one table. */
	public record PublicationBytes(long write, long retained, long hash) {}

	public static PublicationBytes actualPublicationBytes(StoredForm form, ArtifactLimits limits) {
		var facts = form.adaptiveFacts();
		long write = Math.addExact(actualEnvelopeBytes(0, 0),
			AdaptiveSegments.actualPageBytes(AdaptiveFacts.actualEncodedBytes(facts), false));
		long columns = channelBytes(Math.addExact(namedBytes(form), decodedFactsBytes(facts)));
		long retained = Math.addExact(columns, captureBytes(form) == 0 ? 0 : 80L);
		return new PublicationBytes(write, retained, hashBytes(form));
	}

	/**
	 * What the block rows of a stored landmass take when it is opened for play, in bytes of heap.
	 *
	 * @param kept the rows as they stay
	 * @param reading the most that is needed beside them until the last row is read
	 */
	public record RowsRoom(long kept, long reading) {
		/** Of a landmass without block rows. */
		public static final RowsRoom NONE = new RowsRoom(0, 0);
	}

	/** What the vectors take while a stored landmass is opened for play: until they are decoded, and until its reader is built. */
	public record OpeningBytes(long decode, long reader) {}

	/** The room is that of the block rows in the file, which the check of the written file has counted. */
	public static OpeningBytes actualOpeningBytes(StoredForm form, ArtifactLimits limits, RowsRoom rows) {
		long captures = captureBytes(form), named = namedBytes(form);
		var facts = form.adaptiveFacts();
		long plain = Math.min(vectorPayloadBound(named, facts, AdaptiveFacts.actualEncodedBytes(facts)), limits.maximumInflatedVectorBytes());
		long encoded = Math.min(RasterContainer.compressedBound(plain),
			Math.min(limits.maximumEncodedBytes(), Integer.MAX_VALUE - ArtifactStreams.HEADER_BYTES));
		long envelope = actualEnvelopeBytes(encoded, plain);

		// The rows come first and stay. PageReader operates after the named arrays and before
		// CaptureTable.fromColumns. Its input buffer and decoded facts remain live through the last page.
		var rest = facts.withoutRows();
		long logical = AdaptiveFacts.actualEncodedBytes(rest);
		long pages = AdaptiveSegments.actualPageBytes(logical, true);
		if (logical != 0) pages = Math.addExact(pages, arrayBytes(8192)); // FactsInput's buffered stream
		if (logical > AdaptiveSegments.PAGE) pages = Math.max(pages, FactsAhead.bytes(rest, logical));
		long withRows = Math.addExact(named, rows.kept()), restored = Math.addExact(withRows, decodedFactsBytes(rest));
		long table = captures == 0 ? 0 : Math.addExact(captures, 80L);
		long decode = Math.max(Math.addExact(withRows, Math.addExact(envelope, rows.reading())),
			Math.addExact(restored, Math.max(Math.addExact(envelope, pages), Math.addExact(192L, table))));
		// The reader drops the capture table after validation.
		long reader = Math.addExact(Math.subtractExact(channelBytes(restored), captures),
			FluvialReader.actualReaderBytes(form.vectors, form.header.read, true));
		return new OpeningBytes(decode, reader);
	}

	private static long captureBytes(StoredForm form) {
		return form.captures == null ? 0 : 8 * arrayBytes(4L * form.captures.size());
	}

	private static long namedBytes(StoredForm form) {
		return Math.subtractExact(actualVectorReadbackBytes(form), captureBytes(form));
	}

	/** Four one-element scalar arrays retire when the ChannelVectors object takes their place. */
	private static long channelBytes(long restored) {
		return Math.addExact(Math.subtractExact(restored, 2 * arrayBytes(8) + 2 * arrayBytes(4)), 192L);
	}

	private static long vectorPayloadBound(long named, AdaptiveFacts facts, long logical) {
		// Every ordinary array's 32-byte heap header covers its ASCII name, type
		// and length. The adaptive size field and each page descriptor fit in 32 B.
		long plain = Math.addExact(named, VectorsArtifactSerializer.MAXIMUM_HEADER_BYTES + Integer.BYTES);
		if (logical == 0) return plain;
		if (!facts.blockFacts().columns().isEmpty()) plain = Math.addExact(plain, RowFrames.payloadBound(logical));
		long full = (logical - 1) / AdaptiveSegments.PAGE;
		long tail = logical - full * AdaptiveSegments.PAGE;
		long last = Math.min(AdaptiveSegments.MAX_ENCODED, RasterContainer.compressedBound(tail));
		return Math.addExact(plain, 32L + full * (32L + AdaptiveSegments.MAX_ENCODED) + 32L + last);
	}

	private static long decodedFactsBytes(AdaptiveFacts facts) {
		// Both final block producers use the same packed columns and integer pages.
		// Expanding every row here would allocate views before admission.
		long bytes = Math.addExact(AdaptiveFacts.actualBaseBytes(facts, false), facts.blockFacts().bytes());
		bytes = Math.addExact(bytes, decodedHistoryBytes(facts.epochHistory()));
		bytes = Math.addExact(bytes, LandformFacts.actualLandformBytes(facts.landformFacts(), facts.epochHistory()));
		var coverage = facts.coverage();
		if (coverage == null) return bytes;
		// AdaptiveCoverage.read expands the frozen view into FactsInput.Ints:
		// eleven fields per leaf, 16K ints per page and an exact final page.
		long payload = 11L * Integer.BYTES * coverage.size();
		long pages = Math.ceilDiv(payload, 65536L);
		long decoded = 32L + arrayBytes(8L * pages) + (pages - 1) * arrayBytes(65536L)
			+ arrayBytes(payload - (pages - 1) * 65536L);
		return Math.addExact(Math.subtractExact(bytes, coverage.bytes()), decoded);
	}

	// Native history can share keys and spans between phases. The decoder creates
	// distinct keys and phase spans. Bound event geometry by both references per
	// event, avoiding a product-sized identity map during the preflight itself.
	private static long decodedHistoryBytes(EpochHistoryFacts history) {
		if (history.isEmpty()) return 0;
		var first = history.events().isEmpty() ? history.phases().getFirst().earlierKey() : history.events().getFirst().receipt().key();
		long chars = first.domain().length();
		long bytes = 64 + 32 + arrayBytes(2 * chars) + arrayBytes(3 * chars);
		// Three immutable list directories and at most eight bytes per reference.
		bytes += 3 * 80L + 24L * history.events().size() + 8L * history.phases().size();
		for (var event : history.events()) {
			bytes = Math.addExact(bytes, 48 + 96 + 32 + spanBytes(event.former().size()) + spanBytes(event.current().size()));
		}
		for (var phase : history.phases()) {
			bytes = Math.addExact(bytes, 96 + 2 * 32 + spanBytes(phase.earlier().size()) + spanBytes(phase.later().size()));
		}
		return bytes;
	}

	private static long spanBytes(int stations) {
		return 32 + arrayBytes(4L * Double.BYTES * stations);
	}

	/** Additional arrays live during full verification of this producer's own staged
	 * product. Excludes the source, opaque provider state and variable object graphs.
	 * For an untrusted file, keep the format bounds until its own counts are verified. */
	public static long aprioriVerificationBytes(int width, int height, double spacing, ArtifactLimits limits) {
		long opening = RasterContainer.aprioriIndexBytes(width, height);
		long index = RasterContainer.aprioriRetainedIndexBytes(width, height);
		long hash = arrayBytes(Math.max(4L * StoredForm.EDGE * StoredForm.EDGE, limits.maximumInflatedVectorBytes()));
		long readers = Math.multiplyExact(2, FluvialReader.aprioriReaderBytes(width, height, spacing, true));
		long working = Math.max(Math.max(hash, readers), Math.max(AdaptiveSegments.aprioriPageBytes(true),
			RasterContainer.aprioriReadBytes(width, height, spacing, limits)));
		long view = Math.addExact(index, Math.addExact(aprioriVectorReadbackBytes(limits), working));
		return Math.addExact(aprioriEnvelopeBytes(limits), Math.max(opening, view));
	}

	/** The final form is available only after the exact material and capture-trace merge. */
	public static long actualVerificationBytes(StoredForm form, ArtifactLimits limits) {
		return actualVerificationBytes(form, limits, true);
	}

	/** Once joins are fixed, the channel, capture table and raster shapes are final.
	 * Until all late facts are attached, reserve a full logical page instead of using
	 * the shorter, intermediate payload. */
	public static long actualVerificationBytes(StoredForm form, ArtifactLimits limits, boolean factsFinal) {
		var v = form.vectors;
		long hash = hashBytes(form);
		// Both readers use the frozen vector counts. The first remains live while the second builds.
		long readers = Math.multiplyExact(2, FluvialReader.actualReaderBytes(v, form.header.read, true));
		long page = factsFinal ? AdaptiveSegments.actualPageBytes(AdaptiveFacts.actualEncodedBytes(form.adaptiveFacts()), true)
			: AdaptiveSegments.aprioriPageBytes(true);
		long working = Math.max(Math.max(hash, readers), Math.max(page, RasterContainer.actualReadBytes(form, limits)));
		long view = Math.addExact(RasterContainer.actualRetainedIndexBytes(form),
			Math.addExact(actualVectorReadbackBytes(form), working));
		return Math.addExact(aprioriEnvelopeBytes(limits), Math.max(RasterContainer.actualIndexBytes(form), view));
	}

	private static long hashBytes(StoredForm form) {
		var v = form.vectors;
		long largest = Math.max((long) StoredForm.EDGE * StoredForm.EDGE, Math.max(v.start.length, v.x.length));
		largest = Math.max(largest, Math.max(v.cellStart.length, v.cellSegment.length));
		largest = Math.max(largest, Math.max(v.lakeCount, form.captures == null ? 0 : form.captures.size()));
		if (v.table != null) largest = Math.max(largest, v.table.types.firstRow().length);
		long hashPayload = 4L * largest;
		if (v.deltas != null) hashPayload = Math.max(hashPayload, 2L * v.deltas.columns().length);
		if (form.header.terraceDrainage != null) {
			long[] keys = StoredFormCoreAccess.terraceKeys(form.header.terraceDrainage);
			if (keys != null) hashPayload = Math.max(hashPayload, 8L * keys.length);
		}
		return arrayBytes(hashPayload);
	}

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
		return write(store, seed, inputFingerprint, settingsFingerprint, domainId, unitsPerNormalized, inputContentHash, form, storedHash,
			parallelism, cancelled, ComputationProfile.STANDARD);
	}

	public static Written write(HydrologyArtifactStore store, long seed, ArtifactFingerprint inputFingerprint,
		ArtifactFingerprint settingsFingerprint, String domainId, int unitsPerNormalized, ArtifactFingerprint inputContentHash,
		StoredForm form, ArtifactFingerprint storedHash, HydrologyParallelism parallelism, BooleanSupplier cancelled,
		ComputationProfile profile) throws IOException {
		return write(store, seed, inputFingerprint, settingsFingerprint, domainId, unitsPerNormalized, inputContentHash,
			form, storedHash, parallelism, cancelled, profile, GrantObserver.NONE);
	}

	public static Written write(HydrologyArtifactStore store, long seed, ArtifactFingerprint inputFingerprint,
		ArtifactFingerprint settingsFingerprint, String domainId, int unitsPerNormalized, ArtifactFingerprint inputContentHash,
		StoredForm form, ArtifactFingerprint storedHash, HydrologyParallelism parallelism, BooleanSupplier cancelled,
		ComputationProfile profile, GrantObserver grant) throws IOException {
		return write(store, seed, inputFingerprint, settingsFingerprint, domainId, unitsPerNormalized, inputContentHash,
			form, storedHash, parallelism, cancelled, profile, grant, BesideVectors.NOTHING);
	}

	/** What may run beside the vectors, whose one outer stream leaves most workers idle. */
	public interface BesideVectors {
		BesideVectors NOTHING = new BesideVectors() {
			@Override public void start() {
			}

			@Override public void settle() {
			}
		};

		/** Called once on the writing thread, when the raster is in place and its workers are free again. It must not wait. */
		void start() throws IOException;

		/** Called on the writing thread before the grant of the vectors ends, also after a failure. No worker is left behind it. */
		void settle();
	}

	public static Written write(HydrologyArtifactStore store, long seed, ArtifactFingerprint inputFingerprint,
		ArtifactFingerprint settingsFingerprint, String domainId, int unitsPerNormalized, ArtifactFingerprint inputContentHash,
		StoredForm form, ArtifactFingerprint storedHash, HydrologyParallelism parallelism, BooleanSupplier cancelled,
		ComputationProfile profile, GrantObserver grant, BesideVectors beside) throws IOException {
		checkCancelled(cancelled);
		profile.requireSupported("Fluvial raster");
		Written keys = keys(seed, inputFingerprint, settingsFingerprint, domainId, form.header, storedHash, profile);
		store.writeRaster(keys.raster(), rasterHeader(domainId, unitsPerNormalized, inputContentHash, form.header, storedHash, profile), rasterTiles(form, grant),
			parallelism, cancelled);
		checkCancelled(cancelled);
		var codec = AdaptiveSegments.checking(form.adaptiveFacts(), grant, parallelism);
		try {
			beside.start();
			store.write(keys.vectors(), encodeVectors(domainId, keys.raster().fingerprint(), form),
				codec, CompressionCodec.DEFLATE);
		} finally {
			beside.settle();
			grant.resize(0);
		}
		checkCancelled(cancelled);
		return keys;
	}

	/** The keys of a stored form in a world of this identity, as {@link #write} names its files; nothing is written. */
	public static Written keys(long seed, ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint, String domainId,
		StoredForm.Header header, ArtifactFingerprint storedHash) {
		return keys(seed, inputFingerprint, settingsFingerprint, domainId, header, storedHash, ComputationProfile.STANDARD);
	}

	public static Written keys(long seed, ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint, String domainId,
		StoredForm.Header header, ArtifactFingerprint storedHash, ComputationProfile profile) {
		requireWritable(header);
		ArtifactFingerprint rasterFingerprint = profile.bind("raster-profile", HydrologyArtifactFingerprints.raster(seed, inputFingerprint, settingsFingerprint,
			domainId, PROD_ALGORITHM_VERSION, header.version, header.originX, header.originZ, header.spacing,
			header.width, header.height, storedHash));
		ArtifactKey rasterKey = new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION, rasterFingerprint);
		ArtifactKey vectorsKey = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION,
			HydrologyArtifactFingerprints.vectors(rasterFingerprint, storedHash));
		return new Written(rasterKey, vectorsKey, storedHash);
	}

	public static ArtifactFingerprint rasterFingerprint(long seed, ArtifactFingerprint input, ArtifactFingerprint settings,
		RasterContainer.Header header) {
		return header.profile().bind("raster-profile", HydrologyArtifactFingerprints.raster(seed, input, settings, header.domainId(),
			header.prodAlgorithmVersion(), header.storedFormVersion(), header.originX(), header.originZ(), header.spacing(),
			header.width(), header.height(), header.storedFormHash()));
	}

	/** The raster header {@link #write} gives a stored form. */
	public static RasterContainer.Header rasterHeader(String domainId, int unitsPerNormalized, ArtifactFingerprint inputContentHash,
		StoredForm.Header header, ArtifactFingerprint storedHash) {
		return rasterHeader(domainId, unitsPerNormalized, inputContentHash, header, storedHash, ComputationProfile.STANDARD);
	}

	public static RasterContainer.Header rasterHeader(String domainId, int unitsPerNormalized, ArtifactFingerprint inputContentHash,
		StoredForm.Header header, ArtifactFingerprint storedHash, ComputationProfile profile) {
		requireWritable(header);
		var parameters = readParameters(header.read);
		return new RasterContainer.Header(header.version, PROD_ALGORITHM_VERSION, domainId,
			header.originX, header.originZ, header.spacing, header.width, header.height, header.seaLevel, parameters,
			unitsPerNormalized, StoredForm.TILE, StoredForm.APRON_LO, StoredForm.APRON_HI, header.tilesX, header.tilesZ,
			storedHash, inputContentHash, profile);
	}

	private static List<ReadParameter> readParameters(ReadParameters read) {
		return read.asMap().entrySet().stream()
			.map(entry -> new ReadParameter(entry.getKey(), ((Number) entry.getValue()).doubleValue())).toList();
	}

	/** The stored form's tiles as the raster container takes them. */
	public static RasterContainer.TileSource rasterTiles(StoredForm form) {
		return rasterTiles(form, GrantObserver.NONE);
	}

	private static RasterContainer.TileSource rasterTiles(StoredForm form, GrantObserver grant) {
		TileSource tiles = form.source();
		return new RasterContainer.TileSource() {
			@Override public GrantObserver observer() { return grant; }
			@Override public StoredForm frozenForm() { return form; }
			@Override public RasterContainer.Tile tile(int tx, int tz) {
				StoredForm.Tile tile = tiles.tile(tx, tz);
				return tile == null ? null : new RasterContainer.Tile(tile.dz, tile.flags, tile.zFinal, tile.lake, tile.rock,
					tile.alluvium, tile.flags2, tile.landLaid, tile.beltCorrection, StoredFormCoreAccess.joinedColumns(tile.joins));
			}
		};
	}

	/**
	 * Writes the complete vectors file of a stored form into this empty file: the DEFLATE envelope, byte for byte what {@link #write}
	 * stores, for any number of workers. The caller owns the channel and durability.
	 */
	public static void writeVectorsFile(FileChannel file, Written keys, String domainId, StoredForm form, ArtifactCompressionRegistry codecs,
		ArtifactLimits limits, HydrologyParallelism workers) throws IOException {
		ArtifactStreams.write(file, keys.vectors(), encodeVectors(domainId, keys.raster().fingerprint(), form),
			AdaptiveSegments.checking(form.adaptiveFacts(), GrantObserver.NONE, workers), codecs.require(CompressionCodec.DEFLATE), limits);
	}

	public static StoredForm read(HydrologyArtifactStore store, ArtifactLimits limits,
		ArtifactKey rasterKey, ArtifactKey vectorsKey) throws IOException {
		try (RasterContainer raster = RasterContainer.open(store.directory().resolve(rasterKey.fileName()), rasterKey,
			HydrologyArtifactCodecs.production(), limits)) {
			var header = readHeader(raster.header());
			return readForm(raster.header(), raster::readTile, header,
				readStoredVectors(store, rasterKey, vectorsKey, raster.header(), header, HydrologyParallelism.direct(), null), () -> false);
		}
	}

	/** Reads all tiles from an already verified raster and checks the vectors envelope in one streaming DEFLATE pass. */
	public static StoredForm read(HydrologyArtifactStore store, RasterContainer raster, ArtifactKey rasterKey, ArtifactKey vectorsKey,
		BooleanSupplier cancelled) throws IOException {
		checkCancelled(cancelled);
		var header = readHeader(raster.header());
		requireVectorsKey(rasterKey, vectorsKey, raster.header());
		var vectors = validateVectors(store.readRequired(vectorsKey, vectorsCodec(raster.header()), CompressionCodec.DEFLATE, cancelled),
			rasterKey, raster.header(), header);
		return readForm(raster.header(), raster::readTile, header, vectors, cancelled);
	}

	/** Publication-only readback. A tile becomes a borrowed page only after every field
	 * is equal to the independently decoded page. No disk read is needed on sample misses. */
	public static StoredForm verificationView(HydrologyArtifactStore store, RasterContainer raster, Written files,
			StoredForm original, BooleanSupplier cancelled, GrantObserver grant) throws IOException {
		return verificationView(store, raster, files, original, cancelled, grant, HydrologyParallelism.direct());
	}

	/** The workers only read pages and tiles ahead. Verdict and first failure are the same without them, and so is the bound of the grant. */
	public static StoredForm verificationView(HydrologyArtifactStore store, RasterContainer raster, Written files,
			StoredForm original, BooleanSupplier cancelled, GrantObserver grant, HydrologyParallelism workers) throws IOException {
		return checkWritten(store, raster, files, original, cancelled, grant, workers).view();
	}

	/** Files that hold the form they were written from: its view, and what their block rows take when so many workers open them for play. */
	public record CheckedFiles(StoredForm view, RowsRoom rows) {}

	/** The same check as {@link #verificationView}, which also counts the block rows as an open landmass keeps them. */
	public static CheckedFiles checkWritten(HydrologyArtifactStore store, RasterContainer raster, Written files,
			StoredForm original, BooleanSupplier cancelled, GrantObserver grant, HydrologyParallelism workers) throws IOException {
		checkCancelled(cancelled);
		var header = readHeader(raster.header());
		requireVectorsKey(files.raster(), files.vectors(), raster.header());
		var codec = AdaptiveSegments.checking(original.adaptiveFacts(), grant, workers);
		var value = store.readRequired(files.vectors(), codec, CompressionCodec.DEFLATE, cancelled);
		long vectors = codec.bytes();
		for (var column : value.vectors().arrays()) {
			if (CAPTURE_ORDER.contains(column.name())) {
				vectors += arrayBytes(4L * java.lang.reflect.Array.getLength(column.values()));
			}
		}
		if (original.vectors.table != null) vectors += original.vectors.table.derivedBytes();
		grant.resize(vectors);
		var decoded = validateVectors(value, files.raster(), raster.header(), header);
		long retained = vectors;
		GrantObserver tileGrant = grant == GrantObserver.NONE ? grant : bytes -> grant.resize(retained + bytes);
		boolean same = !codec.different() && original.tiles.length == Math.multiplyExact(header.tilesX, header.tilesZ);
		// The buffers of the adaptive pages are free again. Their share of the grant takes the tiles that are read at once.
		long pages = AdaptiveSegments.actualPageBytes(original.adaptiveFacts().encodedBytes(), true);
		try (var tiles = new TilesAhead(raster, original, pages, workers, tileGrant)) {
			for (int i = 0; i < tiles.count(); i++) {
				checkCancelled(cancelled);
				same &= tiles.take(i);
			}
		}
		checkCancelled(cancelled);
		// ContentHash consumes exactly the fields proved equal above, in its original order.
		// Channels, captures, terrace limits and the header are independently decoded.
		if (!same) throw new RequiredArtifactException("Stored fluvial form content hash does not match");
		var view = new StoredForm(StoredFormCoreAccess.withTerrace(header, decoded.terrace()), original.tiles,
			decoded.channels(), decoded.captures(), decoded.adaptiveFacts());
		var payload = new DigestAhead(original.adaptiveFacts(), pages, workers);
		// The facts come last in the hash, when the copy of the largest array before them is free again.
		grant.resize(retained + Math.max(payload.bytes(), arrayBytes(Math.max(4 * StoredForm.EDGE * StoredForm.EDGE, codec.largestArray()))));
		if (!ContentHash.of(view, payload).equals(raster.header().storedFormHash().value())) {
			throw new RequiredArtifactException("Stored fluvial form content hash does not match");
		}
		grant.resize(retained);
		checkCancelled(cancelled);
		return new CheckedFiles(view, codec.rowsRoom());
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
				vectorsCodec(header), envelope -> {
					vectors.check().check(envelope);
					if (envelope.codec() != CompressionCodec.DEFLATE) {
						throw new RequiredArtifactException("Fluvial vectors must use DEFLATE");
					}
				});
			return new VerifiedForm(index, readForm(header, tiles, storedHeader, validateVectors(framed, raster.key(), header, storedHeader), () -> false));
		});
	}

	private static StoredForm readForm(RasterContainer.Header raster, RasterContainer.TileSource source,
		StoredForm.Header header, StoredVectors vectors, BooleanSupplier cancelled) throws IOException {
		var form = decodeForm(source, header, vectors, cancelled);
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
		String format = "Fluvial raster";
		header.profile().requireSupported(format);
		requireReadableProducer(format, header.storedFormVersion(), header.prodAlgorithmVersion());
	}

	public static void requireReadableProducer(String format, int storedVersion, int algorithm) throws UnsupportedArtifactVersionException {
		// Versions 23 and 24 were unpublished and have no compatible reader.
		if (storedVersion == STORED_FORM_VERSION
				&& (algorithm == BLOCK_PROD_ALGORITHM_VERSION || algorithm == PORTABLE_PROD_ALGORITHM_VERSION
					|| algorithm == COVERAGE_PROD_ALGORITHM_VERSION || algorithm == SEGMENTED_PROD_ALGORITHM_VERSION
						|| algorithm == CONFLUENCE_PROD_ALGORITHM_VERSION || algorithm == BANK_AND_LAKE_PROD_ALGORITHM_VERSION
						|| algorithm == NATURAL_RIVERS_PROD_ALGORITHM_VERSION || algorithm == RIVER_DELTAS_PROD_ALGORITHM_VERSION
						|| algorithm == COMPACT_FILES_PROD_ALGORITHM_VERSION || algorithm == RIVER_KINDS_PROD_ALGORITHM_VERSION
						|| algorithm == POOL_LIPS_PROD_ALGORITHM_VERSION
						|| algorithm == RIVER_PLAN_PROD_ALGORITHM_VERSION || algorithm == FINER_RIVERS_PROD_ALGORITHM_VERSION
						|| algorithm == OPEN_MOUTHS_PROD_ALGORITHM_VERSION || algorithm == SOFT_WATERS_PROD_ALGORITHM_VERSION
						|| algorithm == WATERFALLS_PROD_ALGORITHM_VERSION)) return;
		int expectedAlgorithm = switch (storedVersion) {
			case StoredForm.LEGACY_VERSION -> LEGACY_PROD_ALGORITHM_VERSION;
			case StoredForm.ADAPTIVE_VERSION -> ADAPTIVE_PROD_ALGORITHM_VERSION;
			case StoredForm.EPOCH_HISTORY_VERSION -> EPOCH_HISTORY_PROD_ALGORITHM_VERSION;
			case StoredForm.PREVIOUS_VERSION -> PREVIOUS_PROD_ALGORITHM_VERSION;
			case STORED_FORM_VERSION -> PROD_ALGORITHM_VERSION;
			default -> throw new UnsupportedArtifactVersionException(format, "stored form", storedVersion, STORED_FORM_VERSION);
		};
		if (algorithm != expectedAlgorithm) {
			throw new UnsupportedArtifactVersionException(format, "algorithm", algorithm, expectedAlgorithm);
		}
	}

	private static void requireWritable(StoredForm.Header header) {
		if (header.version != STORED_FORM_VERSION) {
			throw new IllegalArgumentException("This build writes fluvial stored form " + STORED_FORM_VERSION + ", got " + header.version);
		}
		if (header.read.variedBars && !header.read.riverTable) {
			throw new IllegalArgumentException("The variedBars mark requires a river table");
		}
		if (header.read.softWaters && !header.read.riverTable) {
			throw new IllegalArgumentException("The softWaters mark requires a river table");
		}
		if (header.read.tallFalls && !header.read.waterfalls) {
			throw new IllegalArgumentException("The tallFalls mark requires waterfalls");
		}
	}

	public static StoredForm.Header readHeader(RasterContainer.Header header) throws IOException {
		requireProducer(header);
		if (header.tile() != StoredForm.TILE || header.apronLow() != StoredForm.APRON_LO || header.apronHigh() != StoredForm.APRON_HI) {
			throw new RequiredArtifactException("Unsupported fluvial stored form tiling " + header.tile() + " / " + header.apronLow()
				+ " / " + header.apronHigh());
		}
		var read = ReadParameters.stored().forProducer(header.prodAlgorithmVersion());
		try {
			for (ReadParameter parameter : header.readParameters()) {
				read.set(parameter.name(), Double.toString(parameter.value()));
			}
		} catch (IllegalArgumentException failure) {
			throw new RequiredArtifactException("Invalid fluvial raster read parameter", failure);
		}
		if (header.prodAlgorithmVersion() < RIVER_KINDS_PROD_ALGORITHM_VERSION && read.extendedPlacement()
				|| header.prodAlgorithmVersion() < POOL_LIPS_PROD_ALGORITHM_VERSION && read.poolLips
				|| read.shortRims && (header.prodAlgorithmVersion() < RIVER_PLAN_PROD_ALGORITHM_VERSION || !read.riverTable)
				|| read.headHollows && (header.prodAlgorithmVersion() < FINER_RIVERS_PROD_ALGORITHM_VERSION || !read.valleySides || !read.riverTable)
				|| read.riffleFronts && (header.prodAlgorithmVersion() < FINER_RIVERS_PROD_ALGORITHM_VERSION || !read.poolLips || !read.riverTable)
				|| read.variedBars && (header.prodAlgorithmVersion() < FINER_RIVERS_PROD_ALGORITHM_VERSION || !read.riverTable)
				|| read.softWaters && (header.prodAlgorithmVersion() < SOFT_WATERS_PROD_ALGORITHM_VERSION || !read.riverTable)
				|| (read.waterfalls || read.glaciers) && header.prodAlgorithmVersion() < WATERFALLS_PROD_ALGORITHM_VERSION
				|| read.tallFalls && !read.waterfalls
				|| read.looseBanks && (header.prodAlgorithmVersion() < FINER_RIVERS_PROD_ALGORITHM_VERSION || !read.valleySides || !read.riverTable)
				|| read.bayGrass && (header.prodAlgorithmVersion() < RIVER_PLAN_PROD_ALGORITHM_VERSION || !read.riverPlants || !read.lakeEnds)
				|| read.riverPlants && !read.riverSurface || !readParameters(read).equals(header.readParameters())) {
			throw new RequiredArtifactException("Fluvial raster read parameters do not match the frozen schema");
		}
		return new StoredForm.Header(header.storedFormVersion(), header.originX(), header.originZ(), header.spacing(), header.width(), header.height(),
			header.seaLevel(), read);
	}

	public static ChannelVectors readVectors(HydrologyArtifactStore store, ArtifactKey rasterKey, ArtifactKey vectorsKey,
		RasterContainer.Header header) throws IOException {
		return readStoredVectors(store, rasterKey, vectorsKey, header, readHeader(header), HydrologyParallelism.direct(), null).channels();
	}

	/** Reader state apart from the tiles, which may be loaded lazily. */
	public record ReaderData(StoredForm.Header header, ChannelVectors channels, AdaptiveFacts adaptiveFacts) {
		public ReaderData(StoredForm.Header header, ChannelVectors channels) {
			this(header, channels, AdaptiveFacts.EMPTY);
		}

		public FluvialReader reader(TileSource tiles) {
			return FluvialReader.fromStored(header, tiles, channels, adaptiveFacts);
		}
	}

	public static ReaderData readReaderData(HydrologyArtifactStore store, ArtifactKey rasterKey, ArtifactKey vectorsKey,
		RasterContainer.Header raster, StoredForm.Header header) throws IOException {
		return readReaderData(store, rasterKey, vectorsKey, raster, header, HydrologyParallelism.direct());
	}

	/**
	 * The workers only shorten the wait: the data and every refusal of a damaged file are the same without them. The facts are for a
	 * reader, which asks their block rows for single positions.
	 */
	public static ReaderData readReaderData(HydrologyArtifactStore store, ArtifactKey rasterKey, ArtifactKey vectorsKey,
		RasterContainer.Header raster, StoredForm.Header header, HydrologyParallelism workers) throws IOException {
		var decoded = readStoredVectors(store, rasterKey, vectorsKey, raster, header, workers, header);
		return new ReaderData(StoredFormCoreAccess.withTerrace(header, decoded.terrace()), decoded.channels(), decoded.adaptiveFacts());
	}

	/** The lattice, or null, is that of AdaptiveFacts.readFrom. */
	private static StoredVectors readStoredVectors(HydrologyArtifactStore store, ArtifactKey rasterKey, ArtifactKey vectorsKey,
		RasterContainer.Header header, StoredForm.Header coreHeader, HydrologyParallelism workers, StoredForm.Header lattice) throws IOException {
		requireVectorsKey(rasterKey, vectorsKey, header);
		return validateVectors(store.readRequired(vectorsKey, vectorsCodec(header, workers, lattice)), rasterKey, header, coreHeader);
	}

	private static AdaptiveSegments vectorsCodec(RasterContainer.Header header) {
		return vectorsCodec(header, HydrologyParallelism.direct(), null);
	}

	private static AdaptiveSegments vectorsCodec(RasterContainer.Header header, HydrologyParallelism workers, StoredForm.Header lattice) {
		return switch (header.prodAlgorithmVersion()) {
			case SEGMENTED_PROD_ALGORITHM_VERSION, CONFLUENCE_PROD_ALGORITHM_VERSION, BANK_AND_LAKE_PROD_ALGORITHM_VERSION,
				NATURAL_RIVERS_PROD_ALGORITHM_VERSION, RIVER_DELTAS_PROD_ALGORITHM_VERSION,
				COMPACT_FILES_PROD_ALGORITHM_VERSION, RIVER_KINDS_PROD_ALGORITHM_VERSION,
				POOL_LIPS_PROD_ALGORITHM_VERSION, RIVER_PLAN_PROD_ALGORITHM_VERSION, FINER_RIVERS_PROD_ALGORITHM_VERSION,
				OPEN_MOUTHS_PROD_ALGORITHM_VERSION, SOFT_WATERS_PROD_ALGORITHM_VERSION,
				WATERFALLS_PROD_ALGORITHM_VERSION, ICE_SHORE_PROD_ALGORITHM_VERSION -> AdaptiveSegments.reading(workers, lattice);
			default -> AdaptiveSegments.HISTORICAL;
		};
	}

	private static void requireVectorsKey(ArtifactKey rasterKey, ArtifactKey vectorsKey, RasterContainer.Header header) throws IOException {
		ArtifactFingerprint expected = HydrologyArtifactFingerprints.vectors(rasterKey.fingerprint(), header.storedFormHash());
		if (!vectorsKey.equals(new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, expected))) {
			throw new RequiredArtifactException("Fluvial vectors key does not match the raster");
		}
	}

	private record StoredVectors(ChannelVectors channels, StoredForm.CaptureTable captures, TerraceDrainage terrace, AdaptiveFacts adaptiveFacts) {
	}

	private static StoredVectors validateVectors(AdaptiveSegments.Value value, ArtifactKey rasterKey, RasterContainer.Header header,
		StoredForm.Header coreHeader) throws IOException {
		Vectors vectors = value.vectors();
		List<String> names = vectors.arrays().stream().map(NamedArray::name).toList();
		List<String> expected = new ArrayList<>(VECTOR_ORDER);
		for (List<String> group : OPTIONAL_GROUPS) {
			if (names.contains(group.getFirst())) expected.addAll(group);
		}
		if (!vectors.domainId().equals(header.domainId()) || !vectors.rasterFingerprint().equals(rasterKey.fingerprint())
			|| !names.equals(expected)) {
			throw new RequiredArtifactException("Fluvial vectors identity or array order does not match the raster");
		}
		int deltas = names.indexOf(DELTA_ORDER.getFirst());
		if (deltas >= 0 != coreHeader.read.riverDeltas) {
			throw new RequiredArtifactException("Fluvial vectors and raster disagree about river deltas");
		}
		int mouths = names.indexOf(DELTA_MOUTH_ORDER.getFirst());
		if (mouths >= 0 != coreHeader.read.deltaMouths) {
			throw new RequiredArtifactException("Fluvial vectors and raster disagree about the mouths of river deltas");
		}
		int table = names.indexOf(RIVER_TABLE_ORDER.getFirst());
		int islands = names.indexOf(SECOND_ISLAND_ORDER.getFirst());
		if (table >= 0 != coreHeader.read.riverTable || islands >= 0 && table < 0) {
			throw new RequiredArtifactException("Fluvial vectors and raster disagree about the river table");
		}
		int surface = names.indexOf(SURFACE_ROWS);
		if (surface >= 0 != coreHeader.read.riverSurface || surface >= 0 && (table < 0
				|| !(vectors.arrays().get(surface).values() instanceof int[] count) || count.length != 1
				|| count[0] != value.facts().blockFacts().columns().size() || names.contains(ADAPTIVE_FACTS))) {
			throw new RequiredArtifactException("Fluvial vectors and raster disagree about river surface rows");
		}
		int fans = names.indexOf(MOUTH_ORDER.getFirst());
		if ((fans >= 0) != coreHeader.read.softWaters) {
			throw new RequiredArtifactException("Fluvial mouth fans disagree with the soft waters mark");
		}
		int ice = names.indexOf(GLACIER_ROWS);
		if ((ice >= 0) != coreHeader.read.glaciers) {
			throw new RequiredArtifactException("Glacier rows disagree with the glacier mark");
		}
		ChannelVectors decoded = decodeVectors(vectors.arrays(), names.indexOf("kind"), names.indexOf("shoulder"),
			deltas, mouths, table, islands, fans, ice, coreHeader.read.iceShores);
		double cellsX = Math.ceil((header.width() - 1) * header.spacing() / ChannelVectors.INDEX_CELL) + 1;
		double cellsZ = Math.ceil((header.height() - 1) * header.spacing() / ChannelVectors.INDEX_CELL) + 1;
		if (decoded.indexOriginX != header.originX() || decoded.indexOriginZ != header.originZ()
			|| decoded.cellsX != cellsX || decoded.cellsZ != cellsZ) {
			throw new RequiredArtifactException("Fluvial vector index geometry does not match the raster");
		}
		int capture = names.indexOf("step");
		int terrace = names.indexOf("terraceColumns");
		int adaptive = names.indexOf(ADAPTIVE_FACTS);
		var facts = decodeAdaptiveFacts(value, adaptive, coreHeader, decoded);
		return new StoredVectors(decoded, capture < 0 ? null : decodeCaptures(vectors.arrays(), capture, header.width() * header.height()),
			terrace < 0 ? null : decodeTerrace(vectors.arrays(), terrace, header), facts);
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

	/** A separate compact section supplies all adaptive facts. No legacy tail is legal in the array prefix. */
	static StoredForm chunkedCore(Vectors arrays, ArtifactKey key, RasterContainer raster, BooleanSupplier cancelled)
			throws IOException {
		if (arrays.arrays().stream().anyMatch(array -> ADAPTIVE_FACTS.equals(array.name())))
			throw new IOException("Mixed adaptive facts formats");
		var header = readHeader(raster.header());
		var decoded = validateVectors(new AdaptiveSegments.Value(arrays, AdaptiveFacts.EMPTY), key, raster.header(), header);
		return decodeForm(raster::readTile, header, decoded, cancelled);
	}

	private static StoredForm decodeForm(RasterContainer.TileSource source, StoredForm.Header header,
			StoredVectors vectors, BooleanSupplier cancelled) throws IOException {
		var tiles = new StoredForm.Tile[Math.multiplyExact(header.tilesX, header.tilesZ)];
		for (int tz = 0; tz < header.tilesZ; tz++) {
			for (int tx = 0; tx < header.tilesX; tx++) {
				checkCancelled(cancelled);
				tiles[tz * header.tilesX + tx] = toStoredTile(tx, tz, source.tile(tx, tz));
			}
		}
		checkCancelled(cancelled);
		return new StoredForm(StoredFormCoreAccess.withTerrace(header, vectors.terrace()), tiles, vectors.channels(),
			vectors.captures(), vectors.adaptiveFacts());
	}

	static Vectors chunkedArrays(String domainId, ArtifactFingerprint raster, StoredForm form) {
		return encodeVectors(domainId, raster, form, 0).vectors();
	}

	private static AdaptiveSegments.Value encodeVectors(String domainId, ArtifactFingerprint raster, StoredForm form) {
		return encodeVectors(domainId, raster, form, form.blockFacts().columns().size());
	}

	private static AdaptiveSegments.Value encodeVectors(String domainId, ArtifactFingerprint raster, StoredForm form, int rows) {
		ChannelVectors vectors = form.vectors;
		List<NamedArray> arrays = new ArrayList<>(VECTOR_ORDER.size());
		appendArrays(arrays, VECTOR_ORDER,
			vectors.start, vectors.x, vectors.z, vectors.water, vectors.depth, vectors.width, vectors.order, vectors.receiving,
			vectors.end, vectors.lakeLevel, vectors.lakeNodes, new double[] {vectors.indexOriginX}, new double[] {vectors.indexOriginZ},
			new int[] {vectors.cellsX}, new int[] {vectors.cellsZ}, vectors.cellStart, vectors.cellSegment);
		if (vectors.kind != null) appendArrays(arrays, RELICT_ORDER, vectors.kind, vectors.parent, vectors.age);
		if (vectors.shoulder != null) appendArrays(arrays, SHOULDER_ORDER, vectors.shoulder);
		if (vectors.deltas != null) appendArrays(arrays, DELTA_ORDER, vectors.deltas.cells(), vectors.deltas.columns(), vectors.deltas.widths());
		if (vectors.deltas != null && vectors.deltas.mouths() != null) {
			appendArrays(arrays, DELTA_MOUTH_ORDER, vectors.deltas.mouths(), vectors.deltas.cellMouths());
		}
		if (form.header.read.softWaters) appendArrays(arrays, MOUTH_ORDER, vectors.mouthFans(), vectors.mouthTapers());
		if (form.header.read.glaciers) arrays.add(new NamedArray(GLACIER_ROWS,
			vectors.glaciers == null ? new long[0] : vectors.glaciers.words()));
		if (vectors.table != null) {
			byte[][] columns = vectors.table.columns();
			int first = RIVER_COLUMN_ORDER.size();
			appendArrays(arrays, RIVER_COLUMN_ORDER, (Object[]) columns);
			appendArrays(arrays, RIVER_TYPE_ORDER, vectors.table.types.firstRow(), vectors.table.types.type(), vectors.table.types.strength());
			if (columns.length > first) appendArrays(arrays, SECOND_ISLAND_ORDER, (Object[]) Arrays.copyOfRange(columns, first, columns.length));
			if (form.header.read.riverSurface) arrays.add(new NamedArray(SURFACE_ROWS, new int[] {rows}));
		}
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
		return new AdaptiveSegments.Value(new Vectors(domainId, raster, arrays), form.adaptiveFacts());
	}

	private static void appendArrays(List<NamedArray> arrays, List<String> names, Object... values) {
		for (int i = 0; i < names.size(); i++) {
			arrays.add(new NamedArray(names.get(i), values[i]));
		}
	}

	private static AdaptiveFacts decodeAdaptiveFacts(AdaptiveSegments.Value value, int index, StoredForm.Header header, ChannelVectors channels)
		throws IOException {
		try {
			var facts = index < 0 ? value.facts() : AdaptiveFacts.decode(array(value.vectors().arrays(), index, byte[].class));
			facts.requireCompatible(header, channels);
			return facts;
		} catch (AdaptiveFacts.UnsupportedVersionException unsupported) {
			throw new UnsupportedArtifactVersionException("Fluvial vectors", "adaptive facts", unsupported.version(), AdaptiveFacts.VERSION);
		} catch (IllegalArgumentException | ArithmeticException failure) {
			throw new RequiredArtifactException("Invalid fluvial adaptive facts: " + failure.getMessage(), failure);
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

	private static ChannelVectors decodeTable(List<NamedArray> a, ChannelVectors lines, int table, int islands, boolean softWaters) {
		int first = RIVER_COLUMN_ORDER.size(), types = table + first;
		byte[][] columns = new byte[islands < 0 ? first : first + SECOND_ISLAND_ORDER.size()][];
		for (int i = 0; i < columns.length; i++) columns[i] = array(a, i < first ? table + i : islands + i - first, byte[].class);
		return RiverTable.attach(lines, columns, array(a, types, int[].class), array(a, types + 1, byte[].class),
			array(a, types + 2, byte[].class), softWaters);
	}

	private static ChannelVectors decodeVectors(List<NamedArray> a, int relicts, int shoulder, int deltas, int mouths, int table, int islands, int fans, int ice, boolean iceShores)
		throws IOException {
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
			vectors = StoredFormCoreAccess.withShoulder(vectors, shoulder < 0 ? null : array(a, shoulder, float[].class));
			if (table >= 0) vectors = decodeTable(a, vectors, table, islands, fans >= 0);
			else if (vectors.hasDryRivers()) throw new IllegalArgumentException("dry river without a river table");
			if (fans >= 0) vectors = vectors.withMouthFans(array(a, fans, int[].class))
				.withMouthTapers(array(a, fans + 1, float[].class));
			if (ice >= 0) vectors = vectors.withGlaciers(GlacierIce.decode(array(a, ice, long[].class), iceShores));
			return deltas < 0 ? vectors : vectors.withDeltas(
				DeltaColumns.of(array(a, deltas, int[].class), array(a, deltas + 1, short[].class), array(a, deltas + 2, byte[].class),
					mouths < 0 ? null : array(a, mouths, int[].class), mouths < 0 ? null : array(a, mouths + 1, short[].class), table >= 0));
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
