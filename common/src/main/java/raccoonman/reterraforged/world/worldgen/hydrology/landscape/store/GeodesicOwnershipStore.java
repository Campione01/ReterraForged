package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.zip.InflaterInputStream;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.chars.CharOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.GrantObserver;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CoarseLandObservations;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.RefusedLand;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CommitGrant;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassLog;

/**
 * Complete immutable geometry is the authority. The catalog, 4096-block pages and descriptor records are derived and world-bound.
 * Construction performs no I/O; ordinary point reads decode only their page and, when needed, the one referenced descriptor.
 * <p>
 * <b>Locks.</b> Readers run on every chunk thread, so nothing slow happens under a lock they take. The monitor guards only the
 * in-memory view (the catalog, the page and owner caches, the publication in flight) and is held for map operations alone: never
 * during file I/O, decoding or merging. Writers (a publication, a refusal, a derived page build) are serialised by
 * the write lock, taken before the monitor and never under it; a reader takes it only to load a catalog nobody has loaded yet or
 * to rebuild a damaged derived file. A publication prepares and writes everything up to the catalog rename against the old view,
 * which readers keep using; then the view changes in one step under the monitor (the new catalog and the publication's
 * projection); then the pages are written one by one. A reader that needs a page of the new view before it is written merges it
 * in memory from the page as it was and the projection.
 * <p>
 * A live checkpoint forces the verified geometry and the staged catalog. Page and owner files are recoverable projections.
 * The import path records a durable intent. Queries only use a catalog that already committed that intent.
 */
public final class GeodesicOwnershipStore implements AutoCloseable {
	public static final String INDEX_DIRECTORY = "geodesic-index-v1";
	public static final int PAGE_BLOCKS = 4096;
	/** The points of a page on the 16-grid, row after row of one z. */
	static final int SIDE = PAGE_BLOCKS / GeodesicLandRegion.FINE_SPACING, POINTS = SIDE * SIDE;
	private static final int COARSE_SIDE = PAGE_BLOCKS / CoarseLandObservations.SPACING;
	private static final int VERSION = 1, RULE = GeodesicOwnership.RULE_VERSION;
	/** Form 1 of a page lists every point with a region. This build reads it and writes form 2, {@link GeodesicPageRuns}. */
	private static final int POINT_ROWS_VERSION = 1, PAGE_VERSION = 2;
	private static final int CATALOG_MAGIC = 0x47454341, PAGE_MAGIC = 0x47455047, OWNER_MAGIC = 0x47454F44, PENDING_MAGIC = 0x4745504E,
		REFUSED_MAGIC = 0x47455246;
	private static final int MAX_REFUSED_BYTES = 64 << 20;
	private static final int MAX_REGIONS = 1_000_000, MAX_CATALOG_BYTES = 128 << 20, MAX_PAGE_BYTES = 16 << 20;
	private static final int SCREEN_CATALOG_REGIONS = 8192, SCREEN_CATALOG_BYTES = 64 * SCREEN_CATALOG_REGIONS + 4096;
	/** Review B m6: an owner record of a fine-only descriptor at the fine-region ceiling fits, with headroom. */
	static final int MAX_OWNER_BYTES = Math.toIntExact(ownerRecordBytes(CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes()) + (64 << 10));
	/** The upper count bounds the search for the oldest: pages of open sea weigh next to nothing. */
	private static final int MIN_CACHED_PAGES = 8, MAX_CACHED_PAGES = 1024, OWNER_CACHE_SIZE = 8;
	private static final long PAGE_CACHE_BYTES = 32L << 20;
	private static final long OWNER_CACHE_BYTES = 64L << 20;
	private static final String CATALOG = "catalog.bin", PENDING = "publication.pending";
	private static final String DOMAIN_SUFFIX = ArtifactKey.suffix(ArtifactKind.DOMAIN);
	private static final WriterLocks[] WRITER_LOCKS = new WriterLocks[64];
	static { Arrays.setAll(WRITER_LOCKS, ignored -> new WriterLocks()); }

	// A native rename admitted before close can outlive it. A reopening writer must not pass that operation.
	private static final class WriterLocks {
		final ReentrantLock writes = new ReentrantLock();
		final java.util.concurrent.locks.ReentrantReadWriteLock renames = new java.util.concurrent.locks.ReentrantReadWriteLock();
	}

	private final HydrologyArtifactStore artifacts;
	private final Path artifactDirectory, directory, pagesDirectory, ownersDirectory, refusedDirectory;
	private final ArtifactFingerprint worldIdentityKey;
	private final long seed;
	private final IslandDomainFingerprint preset;
	private final LongSupplier availableHeap;
	private final GrantObserver observer;
	private final @Nullable AdmissionCollector collector;
	private final boolean checkpointed;
	private final BeforeGeometry beforeGeometry;
	/** Serialises writers. Taken before the monitor, never under it. */
	private final ReentrantLock writeLock;
	/**
	 * Keeps a reader's read of a derived file (a page, an owner record) apart from a writer's rename onto that file: Windows
	 * refuses to replace a file that is open. Held for one read or one rename only, and nothing is taken under it; the bytes
	 * a writer renames were written to their temporary file before.
	 */
	final java.util.concurrent.locks.ReentrantReadWriteLock files;
	// The view readers answer from. It is written under the monitor. A reader's hit (a cached page of the catalog it sees, a
	// cached owner) takes no lock: readers on many threads would queue on it behind whichever of them is descheduled inside.
	private final ConcurrentHashMap<Long, Page> pages = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<ArtifactFingerprint, CachedOwner> owners = new ConcurrentHashMap<>();
	private volatile @Nullable Catalog catalog;
	/** The publication whose catalog is the view's while its pages are still being written. */
	private volatile @Nullable Publishing publishing;
	/** Counts cache insertions (under the monitor). A hit stamps its entry with it; the entry with the oldest stamp is dropped first. */
	private volatile long cacheClock;
	private long pageBytes, ownerBytes;
	private final LongAdder geometryLoads = new LongAdder(), pageReads = new LongAdder(), pageRebuilds = new LongAdder(), catalogReads = new LongAdder(),
		catalogRebuilds = new LongAdder(), ownerReads = new LongAdder(), coarseSamples = new LongAdder();
	private volatile boolean closed, readersStopping, projectionWritesStopped;
	private volatile Consumer<Stage> probe = ignored -> {};

	/**
	 * For a caller that holds no lock another thread waits on (an import, a tool), before anybody plays in the world: a geometry read
	 * short of heap takes the shared admission collection once and reads free heap again before it refuses.
	 */
	public GeodesicOwnershipStore(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed, IslandDomainFingerprint preset) {
		this(artifacts, worldIdentityKey, seed, preset, GrantObserver.NONE);
	}

	/** A scoped publisher supplies its synchronous workspace grant. A shared store needs a grant per calling thread. */
	public GeodesicOwnershipStore(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed, IslandDomainFingerprint preset,
		GrantObserver observer) {
		this(artifacts, worldIdentityKey, seed, preset, AdmissionCollector::freeHeap, AdmissionCollector.shared().outsidePlay(), false, observer, () -> {});
	}

	/**
	 * For a caller that reads under a lock others wait on (the canonical source's monitor): a read short of heap is refused at once,
	 * and the caller takes the shared collection after leaving the lock (review A M3) and asks again.
	 */
	public static GeodesicOwnershipStore refusingOnly(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed,
		IslandDomainFingerprint preset, LongSupplier availableHeap) {
		return new GeodesicOwnershipStore(artifacts, worldIdentityKey, seed, preset, availableHeap, null);
	}

	/** Runs under the write lock each time a geometry file or a page is about to be written. When it fails, that file is not written. */
	@FunctionalInterface
	interface BeforeGeometry {
		void run() throws IOException;
	}

	/** A live world's index, which {@link LandmassStore#geometryStore} opens. The verified ownership and its catalog form the durable checkpoint. */
	static GeodesicOwnershipStore checkpointed(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed,
		IslandDomainFingerprint preset, LongSupplier availableHeap, BeforeGeometry beforeGeometry) {
		return new GeodesicOwnershipStore(artifacts, worldIdentityKey, seed, preset, availableHeap, null, true, GrantObserver.NONE, beforeGeometry);
	}

	static GeodesicOwnershipStore checkpointed(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed,
		IslandDomainFingerprint preset, LongSupplier availableHeap, GrantObserver observer) {
		return new GeodesicOwnershipStore(artifacts, worldIdentityKey, seed, preset, availableHeap, null, true, observer, () -> {});
	}

	GeodesicOwnershipStore(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed, IslandDomainFingerprint preset, LongSupplier availableHeap) {
		this(artifacts, worldIdentityKey, seed, preset, availableHeap, null);
	}

	GeodesicOwnershipStore(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed, IslandDomainFingerprint preset, LongSupplier availableHeap,
		@Nullable AdmissionCollector collector) {
		this(artifacts, worldIdentityKey, seed, preset, availableHeap, collector, false, GrantObserver.NONE, () -> {});
	}

	private GeodesicOwnershipStore(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed, IslandDomainFingerprint preset,
		LongSupplier availableHeap, @Nullable AdmissionCollector collector, boolean checkpointed, GrantObserver observer, BeforeGeometry beforeGeometry) {
		this.collector = collector;
		this.observer = Objects.requireNonNull(observer);
		this.beforeGeometry = Objects.requireNonNull(beforeGeometry);
		this.checkpointed = checkpointed;
		this.artifacts = Objects.requireNonNull(artifacts);
		this.worldIdentityKey = Objects.requireNonNull(worldIdentityKey);
		this.seed = seed;
		this.preset = Objects.requireNonNull(preset);
		this.availableHeap = Objects.requireNonNull(availableHeap);
		this.artifactDirectory = artifacts.directory().toAbsolutePath().normalize();
		this.directory = this.artifactDirectory.resolve(INDEX_DIRECTORY);
		this.pagesDirectory = this.directory.resolve("pages");
		this.ownersDirectory = this.directory.resolve("owners");
		this.refusedDirectory = this.directory.resolve("refused");
		WriterLocks locks = WRITER_LOCKS[Math.floorMod(this.directory.hashCode(), WRITER_LOCKS.length)];
		this.writeLock = locks.writes;
		this.files = locks.renames;
	}

	/**
	 * Review B B1: land a fixed identity limit refused, so a later session refuses it without flooding again. Each patch is one
	 * immutable derived frame named by its content. Returns false, writing nothing, when the patch exceeds the frame bound; the
	 * session still remembers it in memory.
	 */
	public boolean publishRefusal(RefusedLand.Patch patch) throws IOException {
		this.check();
		long[] keys = patch.bucketKeys();
		if (64L + 40L * keys.length > MAX_REFUSED_BYTES - 1024) return false;
		MessageDigest hash = ArtifactFingerprint.sha256();
		try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), hash))) { writeRefusal(out, patch, keys); }
		String name = ArtifactFingerprint.ofBytes(hash.digest()).value() + ".refused";
		this.writeLock.lock();
		try {
			this.writeFrame(this.refusedDirectory, name, REFUSED_MAGIC, 18L + 40L * keys.length, out -> writeRefusal(out, patch, keys));
		} finally { this.unlockWrite(); }
		return true;
	}

	/** Every intact refused patch of this world. A damaged frame is derived data and is skipped; the next flood records it again. */
	public List<RefusedLand.Patch> refusals() throws IOException {
		this.check();
		List<RefusedLand.Patch> found = new ArrayList<>();
		if (!Files.isDirectory(this.refusedDirectory, LinkOption.NOFOLLOW_LINKS)) return found;
		List<Path> files = new ArrayList<>();
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(this.refusedDirectory, "*.refused")) { for (Path file : stream) files.add(file); }
		files.sort(Comparator.comparing(Path::toString));
		for (Path file : files) {
			try (DataInputStream input = this.readFrame(direct(this.refusedDirectory, file.getFileName().toString()), REFUSED_MAGIC, MAX_REFUSED_BYTES)) {
				found.add(readRefusal(input));
			} catch (CorruptDerived damaged) { /* Recomputed by the next lookup that reaches this land. */ }
		}
		return found;
	}

	private static void writeRefusal(DataOutputStream out, RefusedLand.Patch patch, long[] keys) throws IOException {
		out.writeByte(patch.grid().ordinal());
		out.writeInt(patch.limits().maxClassifiedNodes()); out.writeInt(patch.limits().maxExtentBlocks()); out.writeInt(patch.limits().maxFineRegionNodes());
		out.writeByte(patch.reason() == null ? -1 : patch.reason().ordinal());
		out.writeInt(keys.length);
		for (long key : keys) {
			out.writeLong(key);
			for (long word : patch.bucketMask(key)) out.writeLong(word);
		}
	}

	private static RefusedLand.Patch readRefusal(DataInputStream input) throws IOException {
		try {
			int grid = input.readByte();
			var limits = new CanonicalLandmassResolver.Limits(input.readInt(), input.readInt(), input.readInt());
			int reason = input.readByte();
			int count = input.readInt();
			var grids = RefusedLand.Grid.values();
			var reasons = CanonicalLandmassResolver.IncompleteReason.values();
			if (grid < 0 || grid >= grids.length || reason < -1 || reason >= reasons.length || count < 1 || count > MAX_REFUSED_BYTES / 40) {
				throw new CorruptDerived("Invalid refused patch header");
			}
			long[] keys = new long[count];
			long[][] masks = new long[count][];
			for (int i = 0; i < count; i++) {
				keys[i] = input.readLong();
				masks[i] = new long[RefusedLand.Patch.MASK_WORDS];
				for (int w = 0; w < masks[i].length; w++) masks[i][w] = input.readLong();
			}
			end(input);
			return RefusedLand.Patch.ofBuckets(grids[grid], limits, reason < 0 ? null : reasons[reason], keys, masks);
		} catch (EOFException | IllegalArgumentException invalid) { throw new CorruptDerived("Invalid refused patch", invalid); }
	}

	/** coarseSite is packed 256-GRID coordinates. Source-free LAND has null coarseSite and distance -1. */
	/**
	 * Bytes of one owner record frame whose canonical descriptor (no coastline, no outlets, a 32-digit id and a 64-digit preset)
	 * has maskNodes nodes: the frame header, the record's palette reference, DomainArtifactSerializer's payload, the checksum.
	 */
	static long ownerRecordBytes(int maskNodes) {
		long descriptor = 192L + 8L * maskNodes;
		long record = ArtifactFingerprint.BYTE_LENGTH + 2 + 32 + Long.BYTES + Integer.BYTES + descriptor;
		return 3L * Integer.BYTES + ArtifactFingerprint.BYTE_LENGTH + Long.BYTES + 2 + 64 + record + ArtifactFingerprint.BYTE_LENGTH;
	}

	/**
	 * One serial staged geometry write including its typed readback, or the later direct verification read. At the
	 * guarantee point use each already closed ownership in LandmassOwnership.geometryArtifacts() and take the maximum.
	 * A missing certificate cannot be inferred from the solve lattice. Its input retention stays with the caller.
	 * This is additional Java workspace only. Native compression, the key list, derived index projections and arbitrary
	 * old files (which need GeodesicOwnershipCodec.requiredReadHeapBytes) have separate admission.
	 */
	public static long aprioriGeometryWorkspaceBytes(GeodesicOwnership ownership) {
		return geometryWorkspaceBytes(ownership);
	}

	/** At composition use the actual Computed.geometryArtifacts() entries. Their encoded lengths are still unknown. */
	public static long actualGeometryWorkspaceBytes(GeodesicOwnership ownership) {
		return geometryWorkspaceBytes(ownership);
	}

	/**
	 * For a subsequent direct read of that same immutable staged artifact, once its verified header is available.
	 * Only ArtifactStreams.EncodedPayload shrinks. Keep the full write grant through its internal readback.
	 */
	public static long actualGeometryWorkspaceBytes(GeodesicOwnership ownership, ArtifactStreams.Header verified) {
		if (!ownership.key().equals(verified.key()) || verified.encodedLength() <= 0
			|| verified.codec() != CompressionCodec.DEFLATE && verified.codec() != CompressionCodec.NONE
			|| verified.codec() == CompressionCodec.NONE && verified.encodedLength() != verified.uncompressedLength()
			|| verified.uncompressedLength() > GeodesicOwnershipCodec.MAXIMUM_BYTES
			|| verified.uncompressedLength() != geometryPayloadLength(ownership)) {
			throw new IllegalArgumentException("Header does not match staged geodesic geometry");
		}
		long encodedBuffer = arrayBytes(Math.min(1L << 20, verified.encodedLength()));
		return Math.addExact(Math.subtractExact(actualGeometryWorkspaceBytes(ownership), arrayBytes(1L << 20)), encodedBuffer);
	}

	/** GeodesicOwnershipCodec.writeTo and the nested length-prefixed DomainArtifactSerializer frames, without clones. */
	private static long geometryPayloadLength(GeodesicOwnership ownership) {
		long nodes = ownership.region().nodeCount(), sources = ownership.region().coarseSourceCount();
		int preset = utfBytes(ownership.presetFingerprint().value());
		// Three magic/version fields, bounds, five region counts, five observation fields, seed, UTF and fingerprint.
		long fixed = 17L * Integer.BYTES + Long.BYTES + Short.BYTES + preset + ArtifactFingerprint.BYTE_LENGTH;
		long tables = GeodesicOwnershipCodec.regionTableBytes(ownership.region()) + 8L * ownership.coarseObservations().wordCount();
		long bytes = Math.addExact(fixed + tables, 8L * (sources == 0 ? nodes : sources));
		for (var descriptor : ownership.owners()) {
			long frame = Integer.BYTES + 96L + utfBytes(descriptor.id().value()) + preset;
			bytes = Math.addExact(bytes, Math.addExact(frame, descriptor.coastalBytes()));
		}
		return bytes;
	}

	/**
	 * Streaming write, typed readback and re-serialization of a known certificate. The input is already owned by the
	 * caller. Region closure and the second source-owner array are disjoint. A source-free mask covers all nodes,
	 * otherwise the masks partition the sources. Count descriptor copies, including coastline and outlets, without
	 * calling the cloning accessors. The stream buffers are those of ArtifactStreams and GeodesicOwnership.key.
	 */
	public static long geometryWorkspaceBytes(GeodesicOwnership ownership) {
		var land = ownership.region();
		long nodes = land.nodeCount(), sources = land.coarseSourceCount();
		// Each primitive count is an int. These fixed-width products and their table sum fit in a long.
		long region = arrayBytes(8L * nodes) + 2L * arrayBytes(4L * nodes) + arrayBytes(8L * sources)
			+ Math.max(arrayBytes(4L * nodes) + arrayBytes(nodes), arrayBytes(4L * sources));
		// Only land of very short runs needs more for the walk of the readback.
		region = Math.max(region, GeodesicLandRegion.restoreMaskBytes(land.nodeCount(), land.coarseSourceCount(), land.runCount()));
		long tables = region + arrayBytes(4L * sources) + arrayBytes(8L * ownership.coarseObservations().wordCount());
		long values = 8L * (sources == 0 ? nodes : sources);
		for (var descriptor : ownership.owners()) values = Math.addExact(values, descriptor.coastalBytes());
		// Each of the three long arrays per owner adds at most 32 header bytes and eight bytes of padding.
		long descriptors = Math.addExact(Math.multiplyExact(4L, values), (1024L + 4L * 3 * 40) * ownership.ownerCount());
		long streams = arrayBytes(ArtifactStreams.HEADER_BYTES) + arrayBytes(1L << 20) + 2L * arrayBytes(64L << 10)
			+ arrayBytes(1L) + (128L << 10) + (sources == 0 ? 8L << 20 : 0L);
		return Math.addExact(Math.addExact(tables, streams), descriptors);
	}

	public record Point(ArtifactKey regionKey, @Nullable HydrologyDomainDescriptor owner, @Nullable Long coarseSite, int distanceSteps) {
		public ArtifactKey key() { return this.regionKey; }
	}
	public record Stats(long geometryLoads, long pageReads, long pageRebuilds, long catalogReads, long catalogRebuilds, long ownerReads,
		int cachedPages, int cachedOwners, long coarseSamples) { }
	enum Stage { INTENT_WRITTEN, GEOMETRY_VERIFIED, CATALOG_PUBLISHED, PAGES_STAGED, PAGES_FORCED, PAGE_PUBLISHED, RENAMES_FORCED }
	void probe(Consumer<Stage> probe) { this.probe = Objects.requireNonNull(probe); }
	StoreFiles.PageForce pageForce = StoreFiles::forcePage;
	/** Test hook: whether a publication's projection stands in for pages it has not written. */
	boolean publicationInFlight() { return this.publishing != null; }
	/** Test hook for the page a reader can still hold across publication. */
	Page cachedPage(long key) { return this.pages.get(key); }
	public Stats stats() {
		int cachedPages, cachedOwners;
		synchronized (this) { cachedPages = this.pages.size(); cachedOwners = this.owners.size(); }
		return new Stats(this.geometryLoads.sum(), this.pageReads.sum(), this.pageRebuilds.sum(), this.catalogReads.sum(), this.catalogRebuilds.sum(),
			this.ownerReads.sum(), cachedPages, cachedOwners, this.coarseSamples.sum());
	}

	/**
	 * The catalog rename admits the entire verified region. Missing projections can always be rebuilt from that admission.
	 * Readers are not held up: they answer from the view as it was until the catalog is renamed, and from the new view after.
	 */
	public ArtifactKey publish(GeodesicOwnership ownership) throws IOException {
		return this.publish(ownership, null, null);
	}

	/** A sealed world's synchronous verification may borrow the drained solver's scratch for this ownership. */
	public ArtifactKey publish(GeodesicOwnership ownership, @Nullable CommitGrant grant) throws IOException {
		return this.publish(ownership, null, grant);
	}

	/** Publishes the verified geometry frame from the parent of this import's private layout directory. */
	public ArtifactKey publishVerifiedFrame(GeodesicOwnership ownership, Path frame) throws IOException {
		Path source = frame.toAbsolutePath().normalize();
		if (!source.equals(this.artifactDirectory.getParent().resolve(ownership.key().fileName()))) {
			throw new IllegalArgumentException("The verified geometry frame must be in the import staging directory");
		}
		return this.publish(ownership, source, null);
	}

	private ArtifactKey publish(GeodesicOwnership ownership, @Nullable Path frame, @Nullable CommitGrant grant) throws IOException {
		this.check();
		this.requireWorld(ownership);
		long waiting = LandmassLog.beforeStoreLock();
		this.writeLock.lock();
		try {
			LandmassLog.storeLocked(waiting);
			// A later scoped writer may have appended geometry since this instance last published.
			CatalogEntry entry = CatalogEntry.of(ownership);
			Catalog before = this.refreshCatalog(entry);
			ArtifactKey key = entry.key;
			if (before.entries.containsKey(key.fingerprint().value())) {
				if (frame != null) throw new IOException("The import already published " + key.fileName());
				this.readGeometry(key, this.observer, grant);
				return key;
			}
			Projection projection = new Projection(ownership, this.worldIdentityKey);
			List<Long> touched = touched(entry);
			// Validate every affected page before leaving an intent or writing any new semantic geometry.
			for (long page : touched) this.merged(this.page(page, before, !this.checkpointed), page, projection);
			boolean committing = false;
			try {
				if (!this.checkpointed) {
					this.writeFrame(this.directory, PENDING, PENDING_MAGIC, 64L, out -> writeEntry(out, entry));
					this.probe.accept(Stage.INTENT_WRITTEN);
				}
				this.check();
				this.writeGeometry(ownership, frame, grant);
				if (this.checkpointed) {
					// A READY receipt or the catalog may refer to the final geometry name after this checkpoint.
					this.check();
					StoreFiles.force(direct(this.artifactDirectory, key.fileName()));
				}
				this.probe.accept(Stage.GEOMETRY_VERIFIED);
				this.check();
				this.writeOwners(ownership);
				Catalog after = before.add(entry);
				committing = true;
				this.writeCatalog(after);
				Publishing publication = new Publishing(before, entry, projection, touched);
				// One step for every reader: the new catalog, and the projection that stands in for the pages not written yet.
				synchronized (this) {
					this.catalog = after;
					this.publishing = publication;
					this.retagUnaffected(after, entry);
				}
				this.probe.accept(Stage.CATALOG_PUBLISHED);
				if (this.checkpointed) {
					for (long page : touched) {
						if (this.projectionWritesStopped) break;
						this.check();
						this.writePage(page, this.page(page));
						publication.unwritten.remove(page);
						this.probe.accept(Stage.PAGE_PUBLISHED);
					}
				} else {
					this.publishImportPages(touched, publication);
				}
				synchronized (this) { this.publishing = null; }
				if (!this.checkpointed) Files.deleteIfExists(this.directory.resolve(PENDING));
				return key;
			} catch (IOException | RuntimeException | Error failure) {
				// Before the catalog rename nothing of the view changed. From it on, the view is read again from the files.
				if (committing) {
					synchronized (this) {
						this.catalog = null;
						this.publishing = null;
						this.pages.clear();
						this.pageBytes = 0;
					}
				}
				throw failure;
			}
		} finally {
			this.unlockWrite();
		}
	}

	/** A missing page is recoverable. An unforced file under its final name could look like foreign data after a crash. */
	private void publishImportPages(List<Long> touched, Publishing publication) throws IOException {
		var staged = new ArrayList<Path>(touched.size());
		int renamed = 0;
		try {
			for (long page : touched) {
				this.checkImportPages();
				this.writePage(page, this.page(page), staged);
			}
			this.probe.accept(Stage.PAGES_STAGED);
			this.checkImportPages();
			StoreFiles.forceStagedPages(staged, this.pageForce);
			this.probe.accept(Stage.PAGES_FORCED);
			for (long page : touched) {
				this.checkImportPages();
				Path target = direct(this.pagesDirectory, pageName(page));
				this.moveFrame(staged.get(renamed), target, false);
				renamed++;
				publication.unwritten.remove(page);
				this.probe.accept(Stage.PAGE_PUBLISHED);
			}
			// The pages share a directory. The last rename covers the ones before it in the NTFS log.
			this.pageForce.force(direct(this.pagesDirectory, pageName(touched.getLast())), true);
			this.probe.accept(Stage.RENAMES_FORCED);
		} catch (IOException | RuntimeException | Error failure) {
			for (int i = renamed; i < staged.size(); i++) StoreFiles.discard(staged.get(i), failure);
			throw failure;
		}
	}

	private void checkImportPages() throws IOException {
		this.check();
		if (this.projectionWritesStopped) throw new java.util.concurrent.CancellationException("Geodesic page publication stopped");
	}

	/** Checks the same coverage conflicts as publication without keeping full regions or replaying pack streams. */
	public static final class BundleValidation {
		private final Long2ObjectOpenHashMap<ValidationPage> pages = new Long2ObjectOpenHashMap<>();

		/** Called once per distinct geometry key. The codec has already checked each region's nodes and labels. */
		public void add(GeodesicOwnership ownership) throws IOException {
			var entry = CatalogEntry.of(ownership);
			for (long pageKey : touched(entry)) {
				GeodesicOwnershipCodec.check();
				var page = this.page(pageKey);
				mergeCoarse(page.known, page.land, pageKey, ownership.coarseObservations());
			}
			var region = ownership.region();
			for (int i = 0; i < region.nodeCount(); i++) {
				if ((i & 1023) == 0) GeodesicOwnershipCodec.check();
				long node = region.node(i);
				var page = this.page(pack(Math.floorDiv(x(node), SIDE), Math.floorDiv(z(node), SIDE)));
				if (!page.claim(Math.floorMod(z(node), SIDE) * SIDE + Math.floorMod(x(node), SIDE))) {
					throw overlappingRegions();
				}
			}
		}

		private ValidationPage page(long key) {
			return this.pages.computeIfAbsent(key, ignored -> new ValidationPage());
		}
	}

	private static final class ValidationPage {
		final long[] known = new long[4], land = new long[4];
		private @Nullable CharOpenHashSet sparse;
		private @Nullable BitSet dense;

		boolean claim(int index) {
			if (this.dense != null) {
				if (this.dense.get(index)) return false;
				this.dense.set(index);
				return true;
			}
			// A page with a few fine samples should not need a full 8 KiB bitmap.
			if (this.sparse == null) this.sparse = new CharOpenHashSet(4);
			if (!this.sparse.add((char) index)) return false;
			if (this.sparse.size() == 1024) {
				this.dense = new BitSet(POINTS);
				for (var points = this.sparse.iterator(); points.hasNext();) this.dense.set(points.nextChar());
				this.sparse = null;
			}
			return true;
		}
	}

	public Optional<Point> findPoint(int blockX, int blockZ) throws IOException {
		this.check();
		aligned(blockX, blockZ);
		Page page = this.page(pageKey(blockX, blockZ));
		int local = localPoint(blockX, blockZ);
		GeodesicPageRuns runs = page.runs;
		int run = runs.find(local);
		if (run < 0) return Optional.empty();
		int owner = runs.ownerAt(run);
		long source = runs.source(run, local);
		int distance = runs.distance(run, local, source);
		return Optional.of(new Point(page.regions.get(runs.regionAt(run)), owner < 0 ? null : this.owner(page.ownerRefs.get(owner)),
			distance < 0 ? null : source, distance));
	}

	/** The other fifteen nodes of this cell and its ring must match the origin's owner and region. */
	public boolean surrounds(int blockX, int blockZ, Point origin) throws IOException {
		this.check();
		aligned(blockX, blockZ);
		if (origin.owner() == null) return false;
		int step = GeodesicLandRegion.FINE_SPACING;
		Page page = null;
		long key = 0;
		for (int dz = -step; dz <= 2 * step; dz += step) for (int dx = -step; dx <= 2 * step; dx += step) {
			if (dx == 0 && dz == 0) continue;
			int x = blockX + dx, z = blockZ + dz;
			long next = pageKey(x, z);
			if (page == null || key != next) {
				key = next;
				page = this.page(key);
			}
			var runs = page.runs;
			int run = runs.find(localPoint(x, z));
			if (run < 0 || runs.ownerAt(run) < 0) return false;
			var owner = page.ownerRefs.get(runs.ownerAt(run));
			var geometry = page.regions.get(runs.regionAt(run));
			if (!owner.id.equals(origin.owner().id().value()) || !geometry.equals(origin.key())) return false;
		}
		return true;
	}

	/** -1 means unknown, never an assertion that a failed or absent field is unowned. */
	public int coarseSample(int gridX, int gridZ) throws IOException {
		this.check();
		this.coarseSamples.increment();
		Page page = this.page(pack(Math.floorDiv(gridX, COARSE_SIDE), Math.floorDiv(gridZ, COARSE_SIDE)));
		int index = Math.floorMod(gridZ, COARSE_SIDE) * COARSE_SIDE + Math.floorMod(gridX, COARSE_SIDE);
		long bit = 1L << (index & 63);
		return (page.known[index >>> 6] & bit) == 0 ? -1 : (page.land[index >>> 6] & bit) == 0 ? 0 : 1;
	}

	/** Only the world-aligned coarse samples and their proven owners. There are sixteen samples on each side. */
	public static final class ScreenPage {
		private final byte[] terrain = new byte[COARSE_SIDE * COARSE_SIDE];
		private final String[] owners = new String[COARSE_SIDE * COARSE_SIDE];

		private ScreenPage(Page page) {
			for (int index = 0; index < this.terrain.length; index++) {
				int fine = (index / COARSE_SIDE * SIDE + index % COARSE_SIDE) * (SIDE / COARSE_SIDE);
				int run = page.runs.find(fine);
				int owner = run < 0 ? -1 : page.runs.ownerAt(run);
				long bit = 1L << (index & 63);
				this.terrain[index] = (byte) (run >= 0 || (page.land[index >>> 6] & bit) != 0 ? 1
					: (page.known[index >>> 6] & bit) != 0 ? 0 : -1);
				if (owner >= 0) this.owners[index] = page.ownerRefs.get(owner).id;
			}
		}

		public int terrain(int x, int z) { return this.terrain[z * COARSE_SIDE + x]; }
		public @Nullable String owner(int x, int z) { return this.owners[z * COARSE_SIDE + x]; }
	}

	/** An off-thread view of verified, existing projections. It never recovers the catalog, rebuilds a page, or opens an owner. */
	public final class ScreenView {
		private @Nullable FileTime stamp;
		private @Nullable Object fileKey;
		private long size;
		private @Nullable Catalog diskCatalog;

		public @Nullable ScreenPage page(int pageX, int pageZ) {
			if (GeodesicOwnershipStore.this.closed || Thread.currentThread().isInterrupted()) return null;
			long key = pack(pageX, pageZ);
			Catalog active = GeodesicOwnershipStore.this.catalog;
			Page cached = GeodesicOwnershipStore.this.pages.get(key);
			if (active != null && cached != null && cached.catalogTag == active.tag) return new ScreenPage(cached);
			try {
				Catalog view = active != null ? active : this.diskCatalog();
				if (view == null || view.entries.size() > SCREEN_CATALOG_REGIONS) return null;
				Page page = GeodesicOwnershipStore.this.readPage(key, true);
				List<CatalogEntry> candidates = view.candidates(key);
				if (!page.dependency.equals(dependency(key, candidates))) return null;
				requireCatalogued(page, candidates);
				for (OwnerRef owner : page.ownerRefs) {
					if (!view.entries.containsKey(owner.geometry.fingerprint().value())) return null;
				}
				if (active != GeodesicOwnershipStore.this.catalog) return null;
				return new ScreenPage(page);
			} catch (IOException | IllegalArgumentException unavailable) {
				return null;
			}
		}

		private @Nullable Catalog diskCatalog() throws IOException {
			Path path = direct(GeodesicOwnershipStore.this.directory, CATALOG);
			BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			if (!attributes.isRegularFile() || attributes.size() > SCREEN_CATALOG_BYTES) return null;
			if (attributes.size() == this.size && attributes.lastModifiedTime().equals(this.stamp)
				&& Objects.equals(attributes.fileKey(), this.fileKey)) return this.diskCatalog;
			Catalog view = GeodesicOwnershipStore.this.readCatalogFrame(path, SCREEN_CATALOG_BYTES, SCREEN_CATALOG_REGIONS, true);
			this.stamp = attributes.lastModifiedTime();
			this.fileKey = attributes.fileKey();
			this.size = attributes.size();
			this.diskCatalog = view;
			return view;
		}
	}

	public ScreenView screenView() {
		return new ScreenView();
	}

	/** Reads the complete geometry; under no lock, so a large read holds up nobody. */
	public GeodesicOwnership load(ArtifactKey key) throws IOException {
		return this.load(key, this.observer);
	}

	public GeodesicOwnership load(ArtifactKey key, GrantObserver observer) throws IOException {
		this.check();
		return this.readGeometry(key, observer);
	}

	public Optional<GeodesicOwnership> findContaining(int blockX, int blockZ) throws IOException {
		Optional<Point> point = this.findPoint(blockX, blockZ);
		return point.isEmpty() ? Optional.empty() : Optional.of(this.readGeometry(point.get().regionKey()));
	}

	/** Leaves recoverable projection work for a later session once the server starts saving. */
	public void stopProjectionWrites() {
		this.projectionWritesStopped = true;
	}

	/** Lets in-flight lookups leave repair-lock waits when their world closes. */
	public void stopReaders() {
		this.readersStopping = true;
	}

	/** Marks the store closed after the publisher's deadline, without joining its native operation. */
	public void closeWhenIdle() {
		this.closed = true;
		if (this.writeLock.tryLock()) this.unlockWrite();
	}

	@Override public void close() {
		this.closed = true;
		this.writeLock.lock();
		this.unlockWrite();
	}

	private void lockForRead(java.util.concurrent.locks.Lock lock) throws IOException {
		long waiting = LandmassLog.beforeStoreLock();
		for (;;) {
			this.check();
			if (this.readersStopping && !this.writeLock.isHeldByCurrentThread()) {
				throw new java.util.concurrent.CancellationException("Geodesic lookup was cancelled");
			}
			try {
				if (lock.tryLock(25, java.util.concurrent.TimeUnit.MILLISECONDS)) {
					LandmassLog.storeLocked(waiting);
					return;
				}
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new java.util.concurrent.CancellationException("Geodesic lookup was interrupted");
			}
		}
	}

	private void unlockWrite() {
		if (this.writeLock.getHoldCount() == 1) {
			if (this.closed) synchronized (this) {
				this.catalog = null;
				this.publishing = null;
				this.pages.clear();
				this.pageBytes = 0;
				this.owners.clear();
				this.ownerBytes = 0;
			}
		}
		this.writeLock.unlock();
	}

	private void check() throws IOException {
		GeodesicOwnershipCodec.check();
		if (this.closed) {
			if (this.checkpointed) throw new java.util.concurrent.CancellationException("Geodesic checkpoint was cancelled");
			throw new IOException("Geodesic ownership store is closed");
		}
	}
	private void requireWorld(GeodesicOwnership ownership) throws IOException {
		requireKey(ownership.key());
		if (ownership.seed() != this.seed || !ownership.presetFingerprint().equals(this.preset)) throw new ProtectedData("Geodesic ownership belongs to another terrain world");
	}
	private static void requireKey(ArtifactKey key) throws IOException {
		if (key.kind() != ArtifactKind.DOMAIN) throw new IOException("Not a geodesic geometry artifact");
		GeodesicOwnershipCodec.requireVersion(key.semanticVersion(), RULE, "artifact semantic version");
	}

	/** Under the write lock: the geometry a recovery has just decoded, or a fresh read. */
	private GeodesicOwnership readGeometry(ArtifactKey key) throws IOException {
		return this.readGeometry(key, this.observer);
	}

	private GeodesicOwnership readGeometry(ArtifactKey key, GrantObserver observer) throws IOException {
		return this.readGeometry(key, observer, null);
	}

	private GeodesicOwnership readGeometry(ArtifactKey key, GrantObserver observer, @Nullable CommitGrant grant) throws IOException {
		requireKey(key);
		Path path = direct(this.artifactDirectory, key.fileName());
		ArtifactStreams.Header header = this.geometryHeader(path, key);
		if (Files.size(path) != ArtifactStreams.HEADER_BYTES + (long) header.encodedLength()) throw new IOException("Geodesic envelope length is incomplete");
		GeodesicOwnershipCodec codec = new GeodesicOwnershipCodec(key, this.seed, this.preset);
		byte[] prefix;
		try (InputStream file = Files.newInputStream(path)) {
			file.skipNBytes(ArtifactStreams.HEADER_BYTES);
			try (InputStream decoded = header.codec() == CompressionCodec.DEFLATE ? new InflaterInputStream(file) : file) {
				prefix = decoded.readNBytes(Math.min(512, header.uncompressedLength()));
			}
		}
		long required = codec.requiredReadHeapBytes(header, prefix);
		if (grant == null || !grant.coversGeometry(required)) {
			long available = Math.max(0L, this.availableHeap.getAsLong());
			if (required > available && this.collector != null) available = this.collector.reread(this.availableHeap, required);
			if (required > available) throw new MemoryRefusedException(required, available);
		}
		try {
			observer.resize(required);
			this.geometryLoads.increment();
			return this.artifacts.readRequired(key, codec);
		} finally { observer.resize(0L); }
	}

	public static final class MemoryRefusedException extends IOException {
		private final long requiredBytes, availableBytes;
		MemoryRefusedException(long requiredBytes, long availableBytes) {
			super("Geodesic geometry needs " + requiredBytes + " additional heap bytes; " + availableBytes + " available");
			this.requiredBytes = requiredBytes; this.availableBytes = availableBytes;
		}
		public long requiredBytes() { return this.requiredBytes; }
		public long availableBytes() { return this.availableBytes; }
	}

	private void writeGeometry(GeodesicOwnership ownership, @Nullable Path frame, @Nullable CommitGrant grant) throws IOException {
		ArtifactKey key = ownership.key();
		Path path = direct(this.artifactDirectory, key.fileName());
		if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
			this.beforeGeometry.run();
			if (frame == null) {
				HydrologyArtifactStore writer = HydrologyArtifactStore.at(this.artifactDirectory, LandmassStore.LIMITS,
					HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW);
				try {
					this.observer.resize(geometryWorkspaceBytes(ownership));
					writer.writeUntilCancelled(key, ownership, new GeodesicOwnershipCodec(key, this.seed, this.preset),
						() -> this.closed || Thread.currentThread().isInterrupted());
				} finally { this.observer.resize(0L); }
			} else {
				StoreFiles.move(frame, path);
			}
		}
		// A prior attempt may already have installed the frame. Validate it before advancing the catalog.
		this.readGeometry(key, this.observer, grant);
	}

	private ArtifactStreams.Header geometryHeader(Path path, ArtifactKey key) throws IOException {
		try (InputStream input = Files.newInputStream(path)) {
			byte[] bytes = input.readNBytes(ArtifactStreams.HEADER_BYTES);
			if (bytes.length < 12 || ByteBuffer.wrap(bytes).getInt() != 0x52544648) throw new ProtectedData("Unknown geodesic artifact envelope");
			int format = Short.toUnsignedInt(ByteBuffer.wrap(bytes).getShort(4));
			if (format != 1) throw new UnsupportedArtifactVersionException("Geodesic artifact", "envelope", format, 1);
			int semantic = ByteBuffer.wrap(bytes).getInt(8);
			GeodesicOwnershipCodec.requireVersion(semantic, RULE, "artifact semantic version");
			ArtifactStreams.Header header;
			try { header = ArtifactStreams.parseHeader(bytes, key, LandmassStore.LIMITS); }
			catch (IOException invalid) { throw new ProtectedData("Artifact envelope is not bound to the requested geometry key", invalid); }
			HydrologyArtifactCodecs.production().require(header.codec());
			return header;
		}
	}

	/** A reader's first access, or the first after a failed commit: the catalog is loaded once, under the write lock. */
	private Catalog loadCatalog() throws IOException {
		this.lockForRead(this.writeLock);
		try {
			synchronized (this) { if (this.catalog != null) return this.catalog; }
			Catalog found = this.readCatalog();
			synchronized (this) { this.catalog = found; }
			return found;
		} finally { this.unlockWrite(); }
	}

	/**
	 * Under the write lock, before a publication: the catalog as the files have it now. When another writer appended since this
	 * instance last looked, it becomes the view, and the cached pages it leaves valid stay.
	 */
	private Catalog refreshCatalog(CatalogEntry requested) throws IOException {
		Catalog found = this.readCommittedCatalog();
		if (found == null) {
			// Establish the first commit point before a geometry file or an intent can be left behind.
			found = new Catalog(new TreeMap<>());
			this.writeCatalog(found);
		}
		var intent = this.readPublicationIntent();
		if (intent != null) {
			var committed = found.entries.get(intent.key.fingerprint().value());
			if (!intent.equals(committed) && (committed != null || !intent.equals(requested))) {
				throw new ProtectedData("Geodesic publication does not match the requested region: " + intent.key.fileName());
			}
		}
		synchronized (this) {
			Catalog current = this.catalog;
			if (current != null && current.entries.equals(found.entries)) return current;
			var cached = this.pages.entrySet().iterator();
			while (cached.hasNext()) {
				var page = cached.next();
				if (!page.getValue().dependency.equals(dependency(page.getKey(), found.candidates(page.getKey())))) {
					this.pageBytes -= page.getValue().cacheBytes();
					cached.remove();
				} else page.getValue().catalogTag = found.tag;
			}
			this.catalog = found;
			return found;
		}
	}

	private Catalog readCatalog() throws IOException {
		Catalog found = this.readCommittedCatalog();
		if (found == null) return new Catalog(new TreeMap<>());
		var intent = this.readPublicationIntent();
		if (intent != null && !intent.equals(found.entries.get(intent.key.fingerprint().value()))) {
			throw new ProtectedData("Uncommitted geodesic publication: " + intent.key.fileName());
		}
		return found;
	}

	/** A missing catalog represents an empty view only in a store with no publication evidence. */
	private @Nullable Catalog readCommittedCatalog() throws IOException {
		this.check();
		Path path = direct(this.directory, CATALOG);
		try {
			this.catalogReads.increment();
			return this.readCatalogFrame(path, MAX_CATALOG_BYTES, MAX_REGIONS, false);
		} catch (NoSuchFileException absent) {
			if (!this.isUnpublished()) throw absent;
			return null;
		}
	}

	private boolean isUnpublished() throws IOException {
		if (!Files.notExists(this.directory.resolve(PENDING), LinkOption.NOFOLLOW_LINKS)
			|| !Files.notExists(this.pagesDirectory, LinkOption.NOFOLLOW_LINKS)
			|| !Files.notExists(this.ownersDirectory, LinkOption.NOFOLLOW_LINKS)) return false;
		// A first lookup may precede the first publication, including in a store with recorded refusals.
		// Existing geometry without a catalog is an incomplete store, even when no page was written.
		try (DirectoryStream<Path> files = Files.newDirectoryStream(this.artifactDirectory, "*" + DOMAIN_SUFFIX)) {
			return !files.iterator().hasNext();
		} catch (NoSuchFileException emptyDirectory) {
			return true;
		}
	}

	private @Nullable CatalogEntry readPublicationIntent() throws IOException {
		Path pending = direct(this.directory, PENDING);
		try (DataInputStream input = this.readFrame(pending, PENDING_MAGIC, 4096)) {
			CatalogEntry intent = readEntry(input);
			end(input);
			return intent;
		} catch (NoSuchFileException absent) {
			return null;
		}
	}

	private Catalog readCatalogFrame(Path path, int maximumBytes, int maximumRegions, boolean passive) throws IOException {
		try (DataInputStream input = this.readFrame(path, CATALOG_MAGIC, maximumBytes, passive)) {
			int count = input.readInt();
			if (count < 0 || count > maximumRegions || 64L * count > input.available()) throw new CorruptDerived("Invalid geometry catalog count");
			TreeMap<String, CatalogEntry> entries = new TreeMap<>();
			for (int i = 0; i < count; i++) {
				CatalogEntry entry = readEntry(input);
				if (entries.put(entry.key.fingerprint().value(), entry) != null) throw new CorruptDerived("Duplicate geometry catalog key");
			}
			end(input);
			return new Catalog(entries);
		}
	}

	private void writeCatalog(Catalog catalog) throws IOException {
		this.writeFrame(this.directory, CATALOG, CATALOG_MAGIC, 4L + 64L * catalog.entries.size(), out -> {
			out.writeInt(catalog.entries.size());
			for (CatalogEntry entry : catalog.entries.values()) writeEntry(out, entry);
		});
	}

	/** A reader's page: as the view defines it now. Called with no lock held (a publication calls it under its write lock). */
	private Page page(long pageKey) throws IOException {
		for (;;) {
			Catalog catalog = this.catalog;
			if (catalog != null) {
				// A page tagged for the catalog this reader sees is that view's page, whatever a writer does meanwhile.
				Page cached = this.pages.get(pageKey);
				if (cached != null && cached.catalogTag == catalog.tag) {
					long clock = this.cacheClock;
					if (cached.lastUsed != clock) cached.lastUsed = clock;
					return cached;
				}
			}
			Publishing publication;
			synchronized (this) {
				catalog = this.catalog;
				publication = this.publishing;
			}
			if (catalog == null) {
				this.loadCatalog();
				continue;
			}
			Page page = this.resolve(pageKey, catalog, publication, true, true);
			if (page == null) continue;
			synchronized (this) {
				// The view moved on while the page was read: decide again.
				if (this.catalog != catalog) continue;
				this.cachePage(pageKey, page);
			}
			return page;
		}
	}

	/** Under the write lock: the page as the given catalog defines it, which a recovery may not have made the view yet. */
	private Page page(long pageKey, Catalog catalog, boolean persistRebuild) throws IOException {
		Page page = this.resolve(pageKey, catalog, null, persistRebuild, false);
		synchronized (this) { this.cachePage(pageKey, page); }
		return page;
	}

	/**
	 * The page as the catalog defines it, from the cache, its file, or its geometry. No lock is held while a file is read. With a
	 * publication in flight, a page it has not written yet is the page as it was before, merged with the publication's projection.
	 * Null, for a reader only, when the view changed meanwhile and what was read may belong to the newer view.
	 */
	private @Nullable Page resolve(long pageKey, Catalog catalog, @Nullable Publishing publication, boolean persistRebuild, boolean reader) throws IOException {
		Page cached = this.pages.get(pageKey);
		if (cached != null && cached.catalogTag == catalog.tag) return cached;
		List<CatalogEntry> candidates = catalog.candidates(pageKey);
		ArtifactFingerprint expected = dependency(pageKey, candidates);
		if (cached != null && expected.equals(cached.dependency)) { cached.catalogTag = catalog.tag; return cached; }
		boolean unwritten = publication != null && publication.unwritten.contains(pageKey);
		Page page;
		try {
			this.pageReads.increment();
			page = this.readPage(pageKey);
			if (expected.equals(page.dependency)) requireCatalogued(page, candidates);
			else if (unwritten && publication.dependencyBefore(pageKey).equals(page.dependency)) {
				requireCatalogued(page, publication.before.candidates(pageKey));
				page = this.merged(page, pageKey, publication.projection);
				page.dependency = expected;
			} else throw new CorruptDerived("Geodesic page has stale geometry dependencies");
		} catch (NoSuchFileException | CorruptDerived | ProtectedData | UnsupportedArtifactVersionException rebuild) {
			if (!this.checkpointed && (rebuild instanceof ProtectedData || rebuild instanceof UnsupportedArtifactVersionException)) throw rebuild;
			if (reader && !this.viewIs(catalog)) return null;
			this.pageRebuilds.increment();
			if (unwritten) {
				page = this.merged(this.rebuild(pageKey, publication.before, false, false), pageKey, publication.projection);
				page.dependency = expected;
			} else page = this.rebuild(pageKey, catalog, persistRebuild, reader);
		}
		page.catalogTag = catalog.tag;
		return page;
	}

	private static void requireCatalogued(Page page, List<CatalogEntry> candidates) throws CorruptDerived {
		var allowed = new HashSet<ArtifactKey>();
		for (CatalogEntry entry : candidates) allowed.add(entry.key);
		if (!allowed.containsAll(page.regions)) throw new CorruptDerived("Geodesic page names uncatalogued geometry");
	}

	private boolean viewIs(Catalog catalog) { return this.catalog == catalog; }

	/** The page from the complete geometry of everything the catalog has on it: an empty page, or a rebuild under the write lock. */
	private Page rebuild(long pageKey, Catalog catalog, boolean persist, boolean reader) throws IOException {
		List<CatalogEntry> candidates = catalog.candidates(pageKey);
		if (candidates.isEmpty()) return new Page(dependency(pageKey, candidates));
		this.lockForRead(this.writeLock);
		try {
			if (reader) {
				Page written = this.writtenMeanwhile(pageKey, candidates);
				if (written != null) return written;
			}
			Map<ArtifactKey, Projection> decoded = new HashMap<>();
			Page page = this.rebuilt(pageKey, candidates, decoded);
			// A reader writes only what the view still is: a publication that came first has written a newer page.
			if (persist && (!reader || this.viewIs(catalog))) {
				this.writePage(pageKey, page);
				if (reader && !this.checkpointed) this.writeMissingPages(pageKey, catalog, candidates, decoded);
			}
			return page;
		} finally { this.unlockWrite(); }
	}

	/** Under the write lock, for a reader that waited for it: the page as another reader has rebuilt and written it meanwhile, or null. */
	private @Nullable Page writtenMeanwhile(long pageKey, List<CatalogEntry> candidates) {
		try {
			Page page = this.readPage(pageKey);
			if (!page.dependency.equals(dependency(pageKey, candidates))) return null;
			requireCatalogued(page, candidates);
			return page;
		} catch (IOException notThere) {
			return null;
		}
	}

	/** Under the write lock: the page merged from its candidates' geometry, each decoded once into {@code decoded}. */
	private Page rebuilt(long pageKey, List<CatalogEntry> candidates, Map<ArtifactKey, Projection> decoded) throws IOException {
		Page page = new Page(dependency(pageKey, candidates));
		for (CatalogEntry entry : candidates) {
			this.check();
			Projection projection = decoded.get(entry.key);
			if (projection == null) {
				GeodesicOwnership ownership = this.readGeometry(entry.key);
				if (!CatalogEntry.of(ownership).equals(entry)) throw new IOException("Geometry catalog bounds do not match the complete artifact");
				projection = new Projection(ownership, this.worldIdentityKey);
				decoded.put(entry.key, projection);
			}
			page = this.merged(page, pageKey, projection);
		}
		return page;
	}

	/**
	 * Under the write lock, after a reader rebuilt a page from geometry: the other pages of the same regions whose files are
	 * missing (a crash during a publication leaves them so) are rebuilt with the geometry already decoded, and written, so the
	 * readers that come next do not decode the same region again, each for its own page (review 2, minor 8). Best effort: a page
	 * this does not write is rebuilt by the reader that needs it, as before.
	 */
	private void writeMissingPages(long done, Catalog catalog, List<CatalogEntry> regions, Map<ArtifactKey, Projection> decoded) {
		Set<Long> seen = new HashSet<>();
		seen.add(done);
		try {
			for (CatalogEntry entry : regions) for (long pageKey : touched(entry)) {
				if (!seen.add(pageKey)) continue;
				this.check();
				if (Files.exists(direct(this.pagesDirectory, pageName(pageKey)), LinkOption.NOFOLLOW_LINKS)) continue;
				this.pageRebuilds.increment();
				this.writePage(pageKey, this.rebuilt(pageKey, catalog.candidates(pageKey), decoded));
			}
		} catch (IOException | RuntimeException notNow) {
			// Closed, interrupted, short of heap for another region's geometry, a file that cannot be written now: on demand, then.
		}
	}

	private void retagUnaffected(Catalog after, CatalogEntry changed) {
		for (var cached : this.pages.entrySet()) if (!changed.covers(cached.getKey())) cached.getValue().catalogTag = after.tag;
	}

	/** Under the monitor. */
	void cachePage(long key, Page page) {
		page.lastUsed = ++this.cacheClock;
		Page previous = this.pages.put(key, page);
		this.pageBytes += page.cacheBytes() - (previous == null ? 0L : previous.cacheBytes());
		while ((this.pageBytes > PAGE_CACHE_BYTES || this.pages.size() > MAX_CACHED_PAGES) && this.pages.size() > MIN_CACHED_PAGES) {
			Long eldest = null;
			long stamp = Long.MAX_VALUE;
			// A scan can cross many coarse pages. Avoid creating a map entry for each one.
			for (Long candidate : this.pages.keySet()) {
				Page cached = this.pages.get(candidate);
				if (cached != page && cached.lastUsed < stamp) {
					stamp = cached.lastUsed;
					eldest = candidate;
				}
			}
			if (eldest == null) break;
			this.pageBytes -= this.pages.remove(eldest).cacheBytes();
		}
	}

	private Page merged(Page previous, long pageKey, Projection projection) throws IOException {
		try {
			IntArrayList indices = projection.nodes.get(pageKey);
			int points = indices == null ? 0 : indices.size();
			int regions = previous.regions.size() + (points == 0 ? 0 : 1);
			int owners = previous.ownerRefs.size() + Math.min(projection.ownership.ownerCount(), points);
			long packed = points == 0 ? 0L : previous.runs.mergedStorage(points);
			this.observer.resize(Page.baseBytes(regions, owners) + previous.runs.storage() + Page.arrayCapacity(indices != null) + packed);
			return merge(previous, pageKey, projection, indices, this::check);
		} finally { this.observer.resize(0L); }
	}

	@FunctionalInterface
	private interface MergeCheck {
		void check() throws IOException;
	}

	private static Page merge(Page previous, long pageKey, Projection projection, @Nullable IntArrayList indices, MergeCheck control) throws IOException {
		Page page = previous.copy();
		GeodesicOwnership ownership = projection.ownership;
		mergeCoarse(page.known, page.land, pageKey, ownership.coarseObservations());
		if (indices == null) return page;
		var open = new GeodesicPageRuns.Open(page.runs);
		int regionOrdinal = page.regionOrdinal(ownership.key());
		var region = ownership.region();
		for (int at = 0; at < indices.size(); at++) {
			if ((at & 1023) == 0) control.check();
			int n = indices.getInt(at);
			long node = region.node(n);
			int index = Math.floorMod(z(node), SIDE) * SIDE + Math.floorMod(x(node), SIDE);
			if (open.region[index] >= 0 && !page.regions.get(open.region[index]).equals(ownership.key())) {
				throw overlappingRegions();
			}
			HydrologyDomainDescriptor descriptor = ownership.ownerAtNode(n);
			int ownerOrdinal = descriptor == null ? -1 : page.ownerOrdinal(projection.ownerRef(descriptor));
			int label = region.sourceOrdinalAtNode(n), distance = region.distanceStepsAtNode(n);
			long source = label < 0 ? 0L : region.coarseSource(label);
			if (open.region[index] >= 0) {
				OwnerRef old = open.owner[index] < 0 ? null : page.ownerRefs.get(open.owner[index]);
				OwnerRef now = ownerOrdinal < 0 ? null : page.ownerRefs.get(ownerOrdinal);
				if (!sameOwner(old, now) || open.distance[index] != distance || open.source[index] != source) throw new IOException("A repeated region changed a point label");
			}
			open.region[index] = regionOrdinal; open.owner[index] = ownerOrdinal; open.source[index] = source; open.distance[index] = distance;
		}
		page.runs = open.pack(pageKey);
		return page;
	}

	private static void mergeCoarse(long[] known, long[] landBits, long pageKey, CoarseLandObservations observations) throws IOException {
		int baseX = Math.multiplyExact(x(pageKey), COARSE_SIDE), baseZ = Math.multiplyExact(z(pageKey), COARSE_SIDE);
		int minX = Math.max(baseX, observations.minX()), minZ = Math.max(baseZ, observations.minZ());
		int maxX = Math.min(baseX + COARSE_SIDE - 1, observations.minX() + observations.width() - 1);
		int maxZ = Math.min(baseZ + COARSE_SIDE - 1, observations.minZ() + observations.height() - 1);
		for (int z = minZ; z <= maxZ; z++) for (int x = minX; x <= maxX; x++) {
			int index = (z - baseZ) * COARSE_SIDE + x - baseX, word = index >>> 6;
			long bit = 1L << (index & 63);
			boolean land = observations.sample(x, z) == 1;
			if ((known[word] & bit) != 0 && ((landBits[word] & bit) != 0) != land) throw new IOException("Contradictory coarse LAND observations");
			known[word] |= bit;
			if (land) landBits[word] |= bit;
		}
	}

	private static IOException overlappingRegions() {
		return new IOException("A fine LAND sample belongs to different completed geodesic regions");
	}

	private static boolean sameOwner(@Nullable OwnerRef a, @Nullable OwnerRef b) { return a == null ? b == null : b != null && a.fingerprint.equals(b.fingerprint); }

	private static final class Projection {
		final GeodesicOwnership ownership;
		final Long2ObjectOpenHashMap<IntArrayList> nodes = new Long2ObjectOpenHashMap<>();
		final Map<String, OwnerRef> refs = new HashMap<>();
		Projection(GeodesicOwnership ownership, ArtifactFingerprint worldIdentityKey) {
			this.ownership = ownership;
			for (int i = 0; i < ownership.ownerCount(); i++) {
				var owner = ownership.owner(i);
				this.refs.put(owner.id().value(), reference(worldIdentityKey, owner, ownership.key(), i));
			}
			for (int i = 0; i < ownership.region().nodeCount(); i++) {
				if ((i & 1023) == 0) GeodesicOwnershipCodec.check();
				long node = ownership.region().node(i);
				long page = pack(Math.floorDiv(x(node), SIDE), Math.floorDiv(z(node), SIDE));
				this.nodes.computeIfAbsent(page, ignored -> new IntArrayList()).add(i);
			}
		}
		OwnerRef ownerRef(HydrologyDomainDescriptor owner) { return this.refs.get(owner.id().value()); }
	}

	/** The catalog a reader answers from while a publication writes its pages: the pages still unwritten come from the projection. */
	private static final class Publishing {
		final Catalog before;
		final CatalogEntry entry;
		final Projection projection;
		final Set<Long> unwritten = ConcurrentHashMap.newKeySet();

		Publishing(Catalog before, CatalogEntry entry, Projection projection, List<Long> touched) {
			this.before = before;
			this.entry = entry;
			this.projection = projection;
			this.unwritten.addAll(touched);
		}

		ArtifactFingerprint dependencyBefore(long pageKey) throws IOException { return dependency(pageKey, this.before.candidates(pageKey)); }
	}

	/** Never changed once cached, except for the tag that names the catalog it was last checked against. */
	static final class Page {
		ArtifactFingerprint dependency;
		volatile Object catalogTag;
		/** The cache clock at the last hit; written without a lock, and a lost update only makes the page look a little older. */
		long lastUsed;
		final long[] known = new long[4], land = new long[4];
		final List<ArtifactKey> regions = new ArrayList<>();
		final List<OwnerRef> ownerRefs = new ArrayList<>();
		final Map<ArtifactKey, Integer> regionOrdinals = new HashMap<>();
		final Map<ArtifactFingerprint, Integer> ownerOrdinals = new HashMap<>();
		GeodesicPageRuns runs = GeodesicPageRuns.EMPTY;
		Page(ArtifactFingerprint dependency) { this.dependency = dependency; }
		static long arrayCapacity(boolean fine) {
			return 2L * arrayBytes(4L * Long.BYTES) + (fine ? 3L * arrayBytes(4L * POINTS) + arrayBytes(8L * POINTS) : 0L);
		}
		/** Arrays plus allowances for the page, map entry, and each palette key or reference with its ordinal. */
		static long baseBytes(int regions, int owners) {
			return arrayCapacity(false) + 2048L + 384L * regions + 640L * owners;
		}
		long cacheBytes() {
			return baseBytes(this.regions.size(), this.ownerRefs.size()) + this.runs.storage();
		}
		int regionOrdinal(ArtifactKey key) { return this.regionOrdinals.computeIfAbsent(key, added -> { this.regions.add(added); return this.regions.size() - 1; }); }
		int ownerOrdinal(OwnerRef ref) {
			Integer known = this.ownerOrdinals.get(ref.fingerprint);
			if (known != null) {
				OwnerRef previous = this.ownerRefs.get(known);
				if (ref.geometry.fingerprint().value().compareTo(previous.geometry.fingerprint().value()) < 0) this.ownerRefs.set(known, ref);
				return known;
			}
			int ordinal = this.ownerRefs.size(); this.ownerRefs.add(ref); this.ownerOrdinals.put(ref.fingerprint, ordinal); return ordinal;
		}
		Page copy() {
			Page result = new Page(this.dependency);
			result.catalogTag = this.catalogTag;
			System.arraycopy(this.known, 0, result.known, 0, 4); System.arraycopy(this.land, 0, result.land, 0, 4);
			result.regions.addAll(this.regions); result.ownerRefs.addAll(this.ownerRefs);
			result.regionOrdinals.putAll(this.regionOrdinals); result.ownerOrdinals.putAll(this.ownerOrdinals);
			result.runs = this.runs;
			return result;
		}
	}

	private Page readPage(long pageKey) throws IOException {
		return this.readPage(pageKey, false);
	}

	private Page readPage(long pageKey, boolean passive) throws IOException {
		try (var input = this.readFrame(direct(this.pagesDirectory, pageName(pageKey)), PAGE_MAGIC, MAX_PAGE_BYTES, passive)) {
			if (input.readInt() != x(pageKey) || input.readInt() != z(pageKey)) throw new CorruptDerived("Geodesic page coordinates differ from its name");
			input.include(Page.baseBytes(0, 0));
			Page page = new Page(GeodesicOwnershipCodec.fingerprint(input));
			for (int i = 0; i < 4; i++) page.known[i] = input.readLong();
			for (int i = 0; i < 4; i++) {
				page.land[i] = input.readLong();
				if ((page.land[i] & ~page.known[i]) != 0) throw new CorruptDerived("Coarse LAND is marked outside known observations");
			}
			int regions = boundedCount(input, POINTS, ArtifactFingerprint.BYTE_LENGTH);
			if (regions != 0) input.include(Page.baseBytes(regions, 0));
			for (int i = 0; i < regions; i++) if (page.regionOrdinal(key(input)) != i) throw new CorruptDerived("Duplicate page region key");
			int owners = boundedCount(input, POINTS, 108);
			long base = Page.baseBytes(regions, owners);
			if (owners != 0) input.include(base);
			for (int i = 0; i < owners; i++) {
				OwnerRef ref = this.readOwnerRef(input);
				if (!page.regionOrdinals.containsKey(ref.geometry) || page.ownerOrdinal(ref) != i) throw new CorruptDerived("Invalid page owner palette");
			}
			boolean rows = input.version == POINT_ROWS_VERSION;
			int remaining = rows ? boundedCount(input, POINTS, 24) : input.available();
			if (remaining != 0 && rows) {
				input.include(base + Page.arrayCapacity(true) - Page.arrayCapacity(false) + GeodesicPageRuns.storage(remaining));
				var open = new GeodesicPageRuns.Open(GeodesicPageRuns.EMPTY);
				readPointRows(input, open, remaining, regions, owners);
				page.runs = open.pack(pageKey);
			} else if (remaining != 0) {
				input.include(base + GeodesicPageRuns.readWorkspace(remaining));
				page.runs = GeodesicPageRuns.read(pageKey, input, regions, owners);
			}
			end(input);
			return page;
		} catch (EOFException | IllegalArgumentException truncated) { throw invalidPayload("Invalid geodesic page body", truncated); }
	}

	private static void readPointRows(DataInputStream input, GeodesicPageRuns.Open page, int count, int regions, int owners) throws IOException {
		for (int i = 0, previous = -1; i < count; i++) {
			int index = input.readInt(), region = input.readInt(), owner = input.readInt();
			long source = input.readLong();
			int distance = input.readInt();
			if (index <= previous || index >= POINTS || region < 0 || region >= regions || owner < -1 || owner >= owners || distance < -1
				|| distance >= CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes() || distance >= 0 && owner < 0 || distance < 0 && source != 0L) {
				throw new CorruptDerived("Invalid geodesic point record");
			}
			if (owner >= 0 && distance >= 0) {
				long sx = (long) x(source) * CoarseLandObservations.SPACING, sz = (long) z(source) * CoarseLandObservations.SPACING;
				if (sx != (int) sx || sz != (int) sz) throw new CorruptDerived("Invalid geodesic coarse source coordinates");
			}
			page.region[index] = region; page.owner[index] = owner; page.source[index] = source; page.distance[index] = distance; previous = index;
		}
	}

	private void writePage(long pageKey, Page page) throws IOException {
		this.writePage(pageKey, page, null);
	}

	private void writePage(long pageKey, Page page, @Nullable List<Path> staged) throws IOException {
		List<ArtifactKey> regions = page.regions.stream().sorted(Comparator.comparing(key -> key.fingerprint().value())).toList();
		List<OwnerRef> owners = page.ownerRefs.stream().sorted(Comparator.comparing(ref -> ref.fingerprint.value())).toList();
		int[] regionNumbers = new int[regions.size()], ownerNumbers = new int[owners.size()];
		for (int i = 0; i < regionNumbers.length; i++) regionNumbers[page.regionOrdinals.get(regions.get(i))] = i;
		for (int i = 0; i < ownerNumbers.length; i++) ownerNumbers[page.ownerOrdinals.get(owners.get(i).fingerprint)] = i;
		var runs = page.runs;
		long payload = 112L + 32L * regions.size() + 108L * owners.size() + runs.bytes(regionNumbers, ownerNumbers);
		this.writeFrame(this.pagesDirectory, pageName(pageKey), PAGE_MAGIC, payload, 0L, this.observer, staged, out -> {
			out.writeInt(x(pageKey)); out.writeInt(z(pageKey)); out.write(page.dependency.bytes());
			for (long word : page.known) out.writeLong(word);
			for (long word : page.land) out.writeLong(word);
			out.writeInt(regions.size());
			for (ArtifactKey region : regions) out.write(region.fingerprint().bytes());
			out.writeInt(owners.size());
			for (OwnerRef owner : owners) writeOwnerRef(out, owner);
			runs.write(out, regionNumbers, ownerNumbers);
		});
	}

	private static String pageName(long page) { return x(page) + "_" + z(page) + ".page"; }
	private static int boundedCount(DataInputStream input, int maximum, int minimumBytes) throws IOException {
		int count = input.readInt();
		if (count < 0 || count > maximum || (long) count * minimumBytes > input.available()) throw new CorruptDerived("Derived table exceeds its payload");
		return count;
	}
	private static ArtifactFingerprint dependency(long page, List<CatalogEntry> entries) throws IOException {
		MessageDigest hash = ArtifactFingerprint.sha256();
		try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), hash))) {
			out.writeLong(page); out.writeInt(entries.size());
			for (CatalogEntry entry : entries) writeEntry(out, entry);
		}
		return ArtifactFingerprint.ofBytes(hash.digest());
	}

	private record OwnerRef(ArtifactFingerprint fingerprint, String id, long contentHash, ArtifactKey geometry, int ordinal) { }
	private static final class CachedOwner {
		final HydrologyDomainDescriptor descriptor;
		final long bytes;
		/** As {@link Page#lastUsed}. */
		long lastUsed;

		CachedOwner(HydrologyDomainDescriptor descriptor, long bytes) { this.descriptor = descriptor; this.bytes = bytes; }
	}
	private OwnerRef reference(HydrologyDomainDescriptor descriptor, ArtifactKey geometry, int ordinal) {
		return reference(this.worldIdentityKey, descriptor, geometry, ordinal);
	}
	private static OwnerRef reference(ArtifactFingerprint worldIdentityKey, HydrologyDomainDescriptor descriptor, ArtifactKey geometry, int ordinal) {
		return new OwnerRef(ownerFingerprint(worldIdentityKey, descriptor.id().value(), descriptor.contentHash()),
			descriptor.id().value(), descriptor.contentHash(), geometry, ordinal);
	}
	private ArtifactFingerprint ownerFingerprint(String id, long contentHash) {
		return ownerFingerprint(this.worldIdentityKey, id, contentHash);
	}
	private static ArtifactFingerprint ownerFingerprint(ArtifactFingerprint worldIdentityKey, String id, long contentHash) {
		return ArtifactFingerprint.hashUtf8("reterraforged-geodesic-owner:1:" + RULE + ":" + worldIdentityKey.value() + ":" + id + ":" + Long.toUnsignedString(contentHash));
	}
	private static void writeOwnerRef(DataOutputStream output, OwnerRef ref) throws IOException {
		output.write(ref.fingerprint.bytes()); output.write(ref.id.getBytes(java.nio.charset.StandardCharsets.US_ASCII)); output.writeLong(ref.contentHash);
		output.write(ref.geometry.fingerprint().bytes()); output.writeInt(ref.ordinal);
	}
	private OwnerRef readOwnerRef(DataInputStream input) throws IOException {
		ArtifactFingerprint fingerprint = GeodesicOwnershipCodec.fingerprint(input);
		byte[] encoded = new byte[32]; input.readFully(encoded);
		String id = new String(encoded, java.nio.charset.StandardCharsets.US_ASCII);
		long contentHash = input.readLong(); ArtifactKey geometry = key(input); int ordinal = input.readInt();
		if (!LandmassEntry.isDomainId(id) || ordinal < 0 || ordinal >= CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes()
			|| !fingerprint.equals(this.ownerFingerprint(id, contentHash))) throw new CorruptDerived("Invalid descriptor palette reference");
		return new OwnerRef(fingerprint, id, contentHash, geometry, ordinal);
	}

	private void writeOwners(GeodesicOwnership geometry) throws IOException {
		if (this.projectionWritesStopped) return;
		// The validated partition gives exact mask lengths without copying a descriptor to ask its size.
		long counts = arrayBytes(4L * geometry.ownerCount());
		try {
			this.observer.resize(counts);
			int[] masks = new int[geometry.ownerCount()];
			int sources = geometry.region().coarseSourceCount();
			if (sources == 0) masks[0] = geometry.region().nodeCount();
			for (int i = 0; i < sources; i++) {
				if ((i & 1023) == 0) this.check();
				masks[geometry.sourceOwnerOrdinal(i)]++;
			}
			GrantObserver nested = bytes -> this.observer.resize(Math.addExact(counts, bytes));
			for (int i = 0; i < geometry.ownerCount(); i++) {
				if (this.projectionWritesStopped) return;
				this.check();
				HydrologyDomainDescriptor descriptor = geometry.owner(i);
				this.writeOwner(this.reference(descriptor, geometry.key(), i), descriptor, masks[i], nested);
			}
		} finally { this.observer.resize(0L); }
	}
	private void writeOwner(OwnerRef ref, HydrologyDomainDescriptor descriptor, int maskNodes, GrantObserver observer) throws IOException {
		Path path = direct(this.ownersDirectory, ref.fingerprint.value() + ".owner");
		try { this.readOwner(ref, observer); return; }
		catch (NoSuchFileException | CorruptDerived missing) { }
		catch (ProtectedData | UnsupportedArtifactVersionException protectedCache) {
			if (this.checkpointed) return;
			throw protectedCache;
		}
		long id = utfBytes(ref.id);
		long descriptorBytes = 96L + id + utfBytes(descriptor.presetFingerprint().value()) + 8L * maskNodes + descriptor.coastalBytes();
		long record = ArtifactFingerprint.BYTE_LENGTH + Short.BYTES + id + Long.BYTES + Integer.BYTES + descriptorBytes;
		// The serializer holds a mask, coastline and outlet copy at the same time. Only the two coastal lengths
		// combined are public, so allow for the extra aligned word when both lengths are odd.
		long copies = arrayBytes(8L * maskNodes) + arrayBytes(descriptor.coastalBytes()) + arrayBytes(0) + 16L;
		this.writeFrame(this.ownersDirectory, path.getFileName().toString(), OWNER_MAGIC, record, copies, observer, out -> {
			out.write(ref.fingerprint.bytes()); out.writeUTF(ref.id); out.writeLong(ref.contentHash);
			if (!new DomainArtifactSerializer().tryWriteLengthPrefixedTo(descriptor, out, Integer.BYTES + descriptorBytes)) {
				throw new IOException("Derived geodesic frame exceeds its format bound");
			}
		});
	}
	private HydrologyDomainDescriptor owner(OwnerRef ref) throws IOException {
		CachedOwner cached = this.owners.get(ref.fingerprint);
		if (cached != null) {
			long clock = this.cacheClock;
			if (cached.lastUsed != clock) cached.lastUsed = clock;
			return cached.descriptor;
		}
		CachedOwner loaded;
		try { loaded = this.readOwner(ref, this.observer); }
		catch (NoSuchFileException | CorruptDerived | ProtectedData | UnsupportedArtifactVersionException rebuild) {
			if (!this.checkpointed && (rebuild instanceof ProtectedData || rebuild instanceof UnsupportedArtifactVersionException)) throw rebuild;
			loaded = this.rebuildOwner(ref);
		}
		synchronized (this) {
			CachedOwner raced = this.owners.get(ref.fingerprint);
			if (raced != null) return raced.descriptor;
			loaded.lastUsed = ++this.cacheClock;
			this.owners.put(ref.fingerprint, loaded); this.ownerBytes += loaded.bytes;
			while (this.owners.size() > OWNER_CACHE_SIZE || this.ownerBytes > OWNER_CACHE_BYTES) {
				ArtifactFingerprint eldest = null;
				long stamp = Long.MAX_VALUE;
				for (var other : this.owners.entrySet()) {
					if (other.getValue().lastUsed < stamp) {
						stamp = other.getValue().lastUsed;
						eldest = other.getKey();
					}
				}
				if (eldest == null) break;
				this.ownerBytes -= this.owners.remove(eldest).bytes;
			}
		}
		return loaded.descriptor;
	}

	private CachedOwner rebuildOwner(OwnerRef ref) throws IOException {
		this.lockForRead(this.writeLock);
		try {
			GeodesicOwnership geometry = this.readGeometry(ref.geometry);
			if (ref.ordinal >= geometry.ownerCount()) throw new IOException("Descriptor palette ordinal is outside its complete geometry");
			HydrologyDomainDescriptor descriptor = geometry.owner(ref.ordinal);
			this.requireOwner(ref, descriptor);
			int sources = geometry.region().coarseSourceCount();
			int mask = sources == 0 ? geometry.region().nodeCount() : 0;
			for (int i = 0; i < sources; i++) if (geometry.sourceOwnerOrdinal(i) == ref.ordinal) mask++;
			this.writeOwner(ref, descriptor, mask, this.observer);
			return new CachedOwner(descriptor, 512L + 8L * mask);
		} finally { this.unlockWrite(); }
	}

	private CachedOwner readOwner(OwnerRef ref, GrantObserver observer) throws IOException {
		this.ownerReads.increment();
		try (var input = this.readFrame(direct(this.ownersDirectory, ref.fingerprint.value() + ".owner"), OWNER_MAGIC, MAX_OWNER_BYTES, false, observer)) {
			if (!GeodesicOwnershipCodec.fingerprint(input).equals(ref.fingerprint) || !input.readUTF().equals(ref.id) || input.readLong() != ref.contentHash) {
				throw new CorruptDerived("Descriptor record differs from its palette reference");
			}
			int size = input.readInt();
			if (size < 1 || size > MAX_OWNER_BYTES || size != input.available()) throw new CorruptDerived("Invalid descriptor record length");
			// The enclosing frame stays live through the nested payload copy, descriptor construction and validation.
			input.include(arrayBytes(size) + 3L * (size + 3L * 40));
			byte[] payload = new byte[size]; input.readFully(payload);
			HydrologyDomainDescriptor descriptor;
			try { descriptor = GeodesicOwnershipCodec.readDescriptor(payload); }
			catch (UnsupportedArtifactVersionException unsupported) { throw unsupported; }
			catch (IOException | IllegalArgumentException corrupt) { throw invalidPayload("Invalid descriptor record payload", corrupt); }
			this.requireOwner(ref, descriptor);
			return new CachedOwner(descriptor, size + 512L);
		} catch (EOFException | IllegalArgumentException corrupt) { throw invalidPayload("Invalid descriptor record", corrupt); }
	}
	private static CorruptDerived invalidPayload(String message, Throwable cause) {
		// A refused grant while decoding a valid projection must never authorize its replacement.
		LandmassStore.rethrowReadAbort(cause);
		return new CorruptDerived(message, cause);
	}
	private void requireOwner(OwnerRef ref, HydrologyDomainDescriptor descriptor) throws IOException {
		if (descriptor.seed() != this.seed || !descriptor.presetFingerprint().equals(this.preset)) throw new ProtectedData("Descriptor record belongs to another terrain world");
		if (!descriptor.id().value().equals(ref.id) || descriptor.contentHash() != ref.contentHash || descriptor.canonicalKind().isEmpty()
			|| !HydrologyDomainIntegrity.valid(descriptor) || !descriptor.id().equals(HydrologyDomainId.create(this.seed, this.preset, descriptor.canonicalAnchorX(),
				descriptor.canonicalAnchorZ(), descriptor.algorithmVersion()))) throw new CorruptDerived("Descriptor record identity does not match");
	}

	private record CatalogEntry(ArtifactKey key, HydrologyBounds blocks, HydrologyBounds coarse) {
		CatalogEntry {
			if (key.kind() != ArtifactKind.DOMAIN || key.semanticVersion() != RULE || blocks.minX() % 16 != 0 || blocks.minZ() % 16 != 0
				|| blocks.maxX() % 16 != 0 || blocks.maxZ() % 16 != 0
				|| (long) blocks.maxX() - blocks.minX() > CanonicalLandmassResolver.Limits.PRODUCTION.maxExtentBlocks()
				|| (long) blocks.maxZ() - blocks.minZ() > CanonicalLandmassResolver.Limits.PRODUCTION.maxExtentBlocks()) {
				throw new IllegalArgumentException("Invalid geodesic catalog bounds");
			}
			int lower = Math.ceilDiv(Integer.MIN_VALUE, 256), upper = Math.floorDiv(Integer.MAX_VALUE, 256);
			HydrologyBounds expected = new HydrologyBounds((int) Math.max(lower, Math.floorDiv((long) blocks.minX() - 768, 256)),
				(int) Math.max(lower, Math.floorDiv((long) blocks.minZ() - 768, 256)),
				(int) Math.min(upper, Math.ceilDiv((long) blocks.maxX() + 768, 256)),
				(int) Math.min(upper, Math.ceilDiv((long) blocks.maxZ() + 768, 256)));
			if (!expected.equals(coarse)) throw new IllegalArgumentException("Catalog observations do not cover the region-plus-768 window");
		}
		static CatalogEntry of(GeodesicOwnership value) {
			var observations = value.coarseObservations();
			return new CatalogEntry(value.key(), value.region().bounds(), new HydrologyBounds(observations.minX(), observations.minZ(),
				Math.addExact(observations.minX(), observations.width() - 1), Math.addExact(observations.minZ(), observations.height() - 1)));
		}
		boolean covers(long page) {
			long x = (long) x(page) * COARSE_SIDE, z = (long) z(page) * COARSE_SIDE;
			return this.coarse.minX() <= x + COARSE_SIDE - 1 && this.coarse.maxX() >= x && this.coarse.minZ() <= z + COARSE_SIDE - 1 && this.coarse.maxZ() >= z;
		}
	}
	private record Catalog(TreeMap<String, CatalogEntry> entries, Object tag) {
		Catalog(TreeMap<String, CatalogEntry> entries) { this(entries, new Object()); }
		Catalog add(CatalogEntry entry) throws IOException {
			if (this.entries.size() >= MAX_REGIONS) throw new IOException("Geometry catalog exceeds its format bound");
			var copy = new TreeMap<>(this.entries); copy.put(entry.key.fingerprint().value(), entry); return new Catalog(copy);
		}
		List<CatalogEntry> candidates(long page) { return this.entries.values().stream().filter(entry -> entry.covers(page)).toList(); }
	}
	private static void writeEntry(DataOutputStream out, CatalogEntry entry) throws IOException {
		out.write(entry.key.fingerprint().bytes()); GeodesicOwnershipCodec.writeBounds(out, entry.blocks); GeodesicOwnershipCodec.writeBounds(out, entry.coarse);
	}
	private static CatalogEntry readEntry(DataInputStream input) throws IOException {
		try { return new CatalogEntry(key(input), GeodesicOwnershipCodec.readBounds(input), GeodesicOwnershipCodec.readBounds(input)); }
		catch (IllegalArgumentException invalid) { throw new CorruptDerived("Invalid catalog geometry", invalid); }
	}

	private static ArtifactKey key(DataInputStream input) throws IOException { return new ArtifactKey(ArtifactKind.DOMAIN, RULE, GeodesicOwnershipCodec.fingerprint(input)); }
	private static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	private static int x(long packed) { return HydrologyDomainDescriptor.unpackX(packed); }
	private static int z(long packed) { return HydrologyDomainDescriptor.unpackZ(packed); }
	private static long pageKey(int blockX, int blockZ) { return pack(Math.floorDiv(blockX, PAGE_BLOCKS), Math.floorDiv(blockZ, PAGE_BLOCKS)); }
	private static int localPoint(int blockX, int blockZ) { return Math.floorMod(blockZ / 16, SIDE) * SIDE + Math.floorMod(blockX / 16, SIDE); }
	private static void aligned(int x, int z) { if (x % 16 != 0 || z % 16 != 0) throw new IllegalArgumentException("Geodesic point must be 16-block aligned"); }
	private static List<Long> touched(CatalogEntry entry) {
		List<Long> pages = new ArrayList<>();
		for (int z = Math.floorDiv(entry.coarse.minZ(), COARSE_SIDE); z <= Math.floorDiv(entry.coarse.maxZ(), COARSE_SIDE); z++) {
			for (int x = Math.floorDiv(entry.coarse.minX(), COARSE_SIDE); x <= Math.floorDiv(entry.coarse.maxX(), COARSE_SIDE); x++) pages.add(pack(x, z));
		}
		return pages;
	}

	@FunctionalInterface private interface Payload { void write(DataOutputStream output) throws IOException; }
	private void writeFrame(Path parent, String name, int magic, long length, Payload payload) throws IOException {
		this.writeFrame(parent, name, magic, length, 0L, this.observer, payload);
	}

	private void writeFrame(Path parent, String name, int magic, long length, long extra, GrantObserver observer, Payload payload) throws IOException {
		this.writeFrame(parent, name, magic, length, extra, observer, null, payload);
	}

	private void writeFrame(Path parent, String name, int magic, long length, long extra, GrantObserver observer,
			@Nullable List<Path> batch, Payload payload) throws IOException {
		this.check();
		boolean projection = this.checkpointed && (magic == PAGE_MAGIC || magic == OWNER_MAGIC);
		if (projection && this.projectionWritesStopped) return;
		requireDirectory(parent);
		Path target = direct(parent, name);
		if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
			try (var ignored = this.readFrame(target, magic, frameLimit(magic), false, observer)) { }
			catch (CorruptDerived ownDamage) { /* A recognized, same-world derived frame may be replaced. */ }
			catch (ProtectedData | UnsupportedArtifactVersionException protectedCache) {
				if (projection) return;
				throw protectedCache;
			}
		}
		long size = Math.addExact(length, 3L * Integer.BYTES + 2L * ArtifactFingerprint.BYTE_LENGTH
			+ Long.BYTES + Short.BYTES + utfBytes(this.preset.value()));
		if (size > frameLimit(magic)) throw new IOException("Derived geodesic frame exceeds its format bound");
		if (magic == PAGE_MAGIC) this.beforeGeometry.run();
		Path staged;
		try {
			observer.resize(Math.addExact(FrameOutput.bytes(size), extra));
			var frame = new FrameOutput(Math.toIntExact(size));
			try (var output = new DataOutputStream(frame)) {
				output.writeInt(magic); output.writeInt(version(magic)); output.writeInt(RULE); output.write(this.worldIdentityKey.bytes());
				output.writeLong(this.seed); output.writeUTF(this.preset.value());
				payload.write(output);
				if (output.size() != size - ArtifactFingerprint.BYTE_LENGTH) throw new IOException("Wrong geodesic frame payload length");
				output.write(checksum(frame.data, output.size()));
			}
			staged = StoreFiles.stage(parent, name, frame.data, null, !projection && batch == null);
		} catch (IOException | RuntimeException | Error failure) {
			try { observer.resize(0L); }
			catch (RuntimeException | Error release) { if (release != failure) failure.addSuppressed(release); }
			throw failure;
		}
		try {
			observer.resize(0L);
			if (batch != null) {
				batch.add(staged);
				return;
			}
			this.moveFrame(staged, target, projection);
			// A lost catalog rename leaves the old valid catalog. Its derived geometry index can be recomputed.
			if (!projection && (!this.checkpointed || magic != CATALOG_MAGIC)) StoreFiles.force(target);
		} catch (IOException | RuntimeException | Error failure) { StoreFiles.discard(staged, failure); throw failure; }
	}

	private void moveFrame(Path staged, Path target, boolean projection) throws IOException {
		this.files.writeLock().lock();
		try {
			this.check();
			if (projection && this.projectionWritesStopped) {
				Files.deleteIfExists(staged);
				return;
			}
			StoreFiles.move(staged, target);
		} finally { this.files.writeLock().unlock(); }
	}

	/** The exact frame, including its checksum. No buffer growth or snapshot is needed for hashing or staging. */
	private static final class FrameOutput extends OutputStream {
		final byte[] data;
		private int position;

		FrameOutput(int size) { this.data = new byte[size]; }
		static long bytes(long size) { return Math.addExact(32L, arrayBytes(size)); }
		long bytes() { return bytes(this.data.length); }
		@Override public void write(int value) throws IOException {
			if (this.position == this.data.length) throw new IOException("Wrong geodesic frame payload length");
			this.data[this.position++] = (byte) value;
		}
		@Override public void write(byte[] data, int offset, int length) throws IOException {
			if (length > this.data.length - this.position) throw new IOException("Wrong geodesic frame payload length");
			System.arraycopy(data, offset, this.data, this.position, length);
			this.position += length;
		}
	}

	/** Frame bytes remain granted until the decoder has finished, including any overlapping array copies. */
	private static final class FrameInput extends DataInputStream {
		private final GrantObserver observer;
		private final int size;
		int version;

		FrameInput(byte[] data, GrantObserver observer) {
			super(new ByteArrayInputStream(data, 0, Math.max(0, data.length - ArtifactFingerprint.BYTE_LENGTH)));
			this.observer = observer;
			this.size = data.length;
		}
		static long bytes(long size) { return Math.addExact(32L, arrayBytes(size)); }
		long bytes() { return bytes(this.size); }
		void include(long extra) { this.observer.resize(Math.addExact(this.bytes(), extra)); }
		@Override public void close() throws IOException {
			try { super.close(); } finally { this.observer.resize(0L); }
		}
	}

	/** The modified UTF-8 payload written by DataOutputStream.writeUTF, excluding its two-byte prefix. */
	private static int utfBytes(String text) {
		int bytes = 0;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			bytes += c >= 1 && c <= 0x7F ? 1 : c <= 0x7FF ? 2 : 3;
		}
		return bytes;
	}

	private FrameInput readFrame(Path path, int magic, int maximum) throws IOException {
		return this.readFrame(path, magic, maximum, false);
	}

	private FrameInput readFrame(Path path, int magic, int maximum, boolean passive) throws IOException {
		return this.readFrame(path, magic, maximum, passive, this.observer);
	}

	private FrameInput readFrame(Path path, int magic, int maximum, boolean passive, GrantObserver observer) throws IOException {
		direct(path.getParent(), path.getFileName().toString());
		var readers = this.files.readLock();
		if (passive) {
			if (!readers.tryLock()) throw new IOException("Geodesic projection is being published");
		} else {
			this.lockForRead(readers);
		}
		try {
			byte[] bytes;
			try {
				long size = Files.size(path);
				if (size > maximum || size < 12) throw new ProtectedData("Unrecognized geodesic derived frame length");
				observer.resize(FrameInput.bytes(size));
				bytes = new byte[Math.toIntExact(size)];
				try (var source = new DataInputStream(Files.newInputStream(path))) {
					source.readFully(bytes);
					if (source.read() != -1) throw new IOException("Geodesic frame changed during read");
				}
			} finally { readers.unlock(); }
			return this.verifyFrame(bytes, magic, observer);
		} catch (IOException | RuntimeException | Error failure) {
			observer.resize(0L);
			throw failure;
		}
	}

	private FrameInput verifyFrame(byte[] bytes, int magic, GrantObserver observer) throws IOException {
		var input = new FrameInput(bytes, observer);
		try {
			if (input.readInt() != magic) throw new ProtectedData("Unknown geodesic derived frame");
			input.version = input.readInt();
			if (magic != PAGE_MAGIC || input.version != POINT_ROWS_VERSION) GeodesicOwnershipCodec.requireVersion(input.version, version(magic), "derived format");
			GeodesicOwnershipCodec.requireVersion(input.readInt(), RULE, "derived rule");
			if (!GeodesicOwnershipCodec.fingerprint(input).equals(this.worldIdentityKey) || input.readLong() != this.seed || !input.readUTF().equals(this.preset.value())) {
				throw new ProtectedData("Derived geodesic data belongs to another world");
			}
		} catch (EOFException unknown) { throw new ProtectedData("Truncated geodesic binding cannot be safely replaced", unknown); }
		int body = bytes.length - ArtifactFingerprint.BYTE_LENGTH;
		if (!Arrays.equals(checksum(bytes, body), 0, ArtifactFingerprint.BYTE_LENGTH, bytes, body, bytes.length)) {
			throw new CorruptDerived("Derived geodesic checksum failed");
		}
		return input;
	}
	private static int version(int magic) { return magic == PAGE_MAGIC ? PAGE_VERSION : VERSION; }
	private static int frameLimit(int magic) {
		return magic == CATALOG_MAGIC ? MAX_CATALOG_BYTES : magic == PAGE_MAGIC ? MAX_PAGE_BYTES : magic == OWNER_MAGIC ? MAX_OWNER_BYTES
			: magic == REFUSED_MAGIC ? MAX_REFUSED_BYTES : 4096;
	}
	private static void end(DataInputStream input) throws IOException { if (input.read() != -1) throw new CorruptDerived("Trailing derived geodesic data"); }
	private static byte[] checksum(byte[] bytes, int length) {
		MessageDigest digest = ArtifactFingerprint.sha256();
		digest.update(bytes, 0, length);
		return digest.digest();
	}
	private static Path direct(Path parent, String name) throws IOException {
		Path root = parent.toAbsolutePath().normalize(), path = root.resolve(name).normalize();
		if (!root.equals(path.getParent()) || Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
			throw new ProtectedData("Geodesic path is not a direct regular file: " + path);
		}
		return path;
	}
	private static void requireDirectory(Path path) throws IOException {
		if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new ProtectedData("Geodesic directory is not owned storage");
		Files.createDirectories(path);
	}
	private static final class ProtectedData extends IOException {
		ProtectedData(String message) { super(message); }
		ProtectedData(String message, Throwable cause) { super(message, cause); }
	}
	private static final class CorruptDerived extends IOException {
		CorruptDerived(String message) { super(message); }
		CorruptDerived(String message, Throwable cause) { super(message, cause); }
	}
}
