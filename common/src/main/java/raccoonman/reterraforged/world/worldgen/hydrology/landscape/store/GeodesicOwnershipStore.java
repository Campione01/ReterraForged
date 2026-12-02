package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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

/**
 * Complete immutable geometry is the authority. The catalog, 4096-block pages and descriptor records are derived and world-bound.
 * Construction performs no I/O; ordinary point reads decode only their page and, when needed, the one referenced descriptor.
 * <p>
 * <b>Locks.</b> Readers run on every chunk thread, so nothing slow happens under a lock they take. The monitor guards only the
 * in-memory view (the catalog, the page and owner caches, the publication in flight) and is held for map operations alone: never
 * during file I/O, decoding or merging. Writers (a publication, a refusal, a recovery, a rebuild from geometry) are serialised by
 * the write lock, taken before the monitor and never under it; a reader takes it only to load a catalog nobody has loaded yet or
 * to rebuild a damaged derived file. A publication prepares and writes everything up to the catalog rename against the old view,
 * which readers keep using; then the view changes in one step under the monitor (the new catalog and the publication's
 * projection); then the pages are written one by one. A reader that needs a page of the new view before it is written merges it
 * in memory from the page as it was and the projection.
 * <p>
 * A live checkpoint forces the verified geometry and the staged catalog. Page and owner files are recoverable projections.
 * The import path retains its durable pending record, and live worlds can recover pending records written by older builds.
 */
public final class GeodesicOwnershipStore implements AutoCloseable {
	public static final String INDEX_DIRECTORY = "geodesic-index-v1";
	public static final int PAGE_BLOCKS = 4096;
	private static final int SIDE = PAGE_BLOCKS / GeodesicLandRegion.FINE_SPACING, POINTS = SIDE * SIDE;
	private static final int COARSE_SIDE = PAGE_BLOCKS / CoarseLandObservations.SPACING;
	private static final int VERSION = 1, RULE = GeodesicOwnership.RULE_VERSION;
	private static final int CATALOG_MAGIC = 0x47454341, PAGE_MAGIC = 0x47455047, OWNER_MAGIC = 0x47454F44, PENDING_MAGIC = 0x4745504E,
		REFUSED_MAGIC = 0x47455246;
	private static final int MAX_REFUSED_BYTES = 64 << 20;
	private static final int MAX_REGIONS = 1_000_000, MAX_CATALOG_BYTES = 128 << 20, MAX_PAGE_BYTES = 16 << 20;
	private static final int SCREEN_CATALOG_REGIONS = 8192, SCREEN_CATALOG_BYTES = 64 * SCREEN_CATALOG_REGIONS + 4096;
	/** Review B m6: an owner record of a fine-only descriptor at the fine-region ceiling fits, with headroom. */
	static final int MAX_OWNER_BYTES = Math.toIntExact(ownerRecordBytes(CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes()) + (64 << 10));
	private static final int PAGE_CACHE_SIZE = 8, OWNER_CACHE_SIZE = 8;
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
	private final @Nullable AdmissionCollector collector;
	private final boolean checkpointed;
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
	private long ownerBytes;
	// Guarded by the write lock: geometry a recovery has decoded and its next steps need again.
	private @Nullable GeodesicOwnership prefetched;
	private final LongAdder geometryLoads = new LongAdder(), pageReads = new LongAdder(), pageRebuilds = new LongAdder(), catalogReads = new LongAdder(),
		catalogRebuilds = new LongAdder(), ownerReads = new LongAdder(), coarseSamples = new LongAdder();
	private volatile boolean closed, readersStopping, projectionWritesStopped;
	private volatile Consumer<Stage> probe = ignored -> {};

	/**
	 * For a caller that holds no lock another thread waits on (an import, a tool): a geometry read short of heap takes the shared
	 * admission collection once and reads free heap again before it refuses.
	 */
	public GeodesicOwnershipStore(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed, IslandDomainFingerprint preset) {
		this(artifacts, worldIdentityKey, seed, preset, AdmissionCollector::freeHeap, AdmissionCollector.shared());
	}

	/**
	 * For a caller that reads under a lock others wait on (the canonical source's monitor): a read short of heap is refused at once,
	 * and the caller takes the shared collection after leaving the lock (review A M3) and asks again.
	 */
	public static GeodesicOwnershipStore refusingOnly(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed,
		IslandDomainFingerprint preset, LongSupplier availableHeap) {
		return new GeodesicOwnershipStore(artifacts, worldIdentityKey, seed, preset, availableHeap, null);
	}

	/** A live world's index. The verified ownership and its catalog form the durable checkpoint. */
	public static GeodesicOwnershipStore checkpointed(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed,
		IslandDomainFingerprint preset, LongSupplier availableHeap) {
		return new GeodesicOwnershipStore(artifacts, worldIdentityKey, seed, preset, availableHeap, null, true);
	}

	GeodesicOwnershipStore(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed, IslandDomainFingerprint preset, LongSupplier availableHeap) {
		this(artifacts, worldIdentityKey, seed, preset, availableHeap, null);
	}

	GeodesicOwnershipStore(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed, IslandDomainFingerprint preset, LongSupplier availableHeap,
		@Nullable AdmissionCollector collector) {
		this(artifacts, worldIdentityKey, seed, preset, availableHeap, collector, false);
	}

	private GeodesicOwnershipStore(HydrologyArtifactStore artifacts, ArtifactFingerprint worldIdentityKey, long seed, IslandDomainFingerprint preset,
		LongSupplier availableHeap, @Nullable AdmissionCollector collector, boolean checkpointed) {
		this.collector = collector;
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
		ByteArrayOutputStream payload = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(payload)) { writeRefusal(out, patch, keys); }
		String name = ArtifactFingerprint.hash(payload.toByteArray()).value() + ".refused";
		this.writeLock.lock();
		try {
			this.writeFrame(this.refusedDirectory, name, REFUSED_MAGIC, out -> writeRefusal(out, patch, keys));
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

	public record Point(ArtifactKey regionKey, @Nullable HydrologyDomainDescriptor owner, @Nullable Long coarseSite, int distanceSteps) {
		public ArtifactKey key() { return this.regionKey; }
	}
	public record Stats(long geometryLoads, long pageReads, long pageRebuilds, long catalogReads, long catalogRebuilds, long ownerReads,
		int cachedPages, int cachedOwners, long coarseSamples) { }
	enum Stage { INTENT_WRITTEN, GEOMETRY_VERIFIED, CATALOG_PUBLISHED, PAGE_PUBLISHED }
	void probe(Consumer<Stage> probe) { this.probe = Objects.requireNonNull(probe); }
	/** Test hook: whether a publication's projection stands in for pages it has not written. */
	boolean publicationInFlight() { return this.publishing != null; }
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
		return this.publish(ownership, null);
	}

	/** Publishes the verified geometry frame from the parent of this import's private layout directory. */
	public ArtifactKey publishVerifiedFrame(GeodesicOwnership ownership, Path frame) throws IOException {
		Path source = frame.toAbsolutePath().normalize();
		if (!source.equals(this.artifactDirectory.getParent().resolve(ownership.key().fileName()))) {
			throw new IllegalArgumentException("The verified geometry frame must be in the import staging directory");
		}
		return this.publish(ownership, source);
	}

	private ArtifactKey publish(GeodesicOwnership ownership, @Nullable Path frame) throws IOException {
		this.check();
		this.requireWorld(ownership);
		this.writeLock.lock();
		try {
			// A later scoped writer may have appended geometry since this instance last published.
			Catalog before = this.refreshCatalog();
			ArtifactKey key = ownership.key();
			if (before.entries.containsKey(key.fingerprint().value())) {
				if (frame != null) throw new IOException("The import already published " + key.fileName());
				this.geometryLocked(key);
				return key;
			}
			Projection projection = new Projection(ownership, this.worldIdentityKey);
			CatalogEntry entry = CatalogEntry.of(ownership);
			List<Long> touched = touched(entry);
			// Validate every affected page before leaving an intent or writing any new semantic geometry.
			for (long page : touched) this.merged(this.page(page, before, !this.checkpointed), page, projection);
			boolean committing = false;
			try {
				if (!this.checkpointed) {
					this.writeFrame(this.directory, PENDING, PENDING_MAGIC, out -> writeEntry(out, entry));
					this.probe.accept(Stage.INTENT_WRITTEN);
				}
				this.check();
				if (frame == null) {
					this.writeGeometry(ownership);
				} else {
					StoreFiles.move(frame, direct(this.artifactDirectory, key.fileName()));
					this.geometryLocked(key);
				}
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
				for (long page : touched) {
					if (this.projectionWritesStopped) break;
					this.check();
					Page merged = this.page(page);
					this.writePage(page, merged);
					publication.unwritten.remove(page);
					this.probe.accept(Stage.PAGE_PUBLISHED);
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
					}
				}
				throw failure;
			}
		} finally {
			this.unlockWrite();
		}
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
		int region = page.regionAt(local);
		if (region < 0) return Optional.empty();
		int owner = page.ownerAt(local);
		return Optional.of(new Point(page.regions.get(region), owner < 0 ? null : this.owner(page.ownerRefs.get(owner)),
			page.distance[local] < 0 ? null : page.source[local], page.distance[local]));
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
				int region = page.regionAt(fine);
				int owner = page.ownerAt(fine);
				long bit = 1L << (index & 63);
				this.terrain[index] = (byte) (region >= 0 || (page.land[index >>> 6] & bit) != 0 ? 1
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
		this.check();
		return this.readGeometry(key);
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
		for (;;) {
			this.check();
			if (this.readersStopping && !this.writeLock.isHeldByCurrentThread()) {
				throw new java.util.concurrent.CancellationException("Geodesic lookup was cancelled");
			}
			try {
				if (lock.tryLock(25, java.util.concurrent.TimeUnit.MILLISECONDS)) return;
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new java.util.concurrent.CancellationException("Geodesic lookup was interrupted");
			}
		}
	}

	private void unlockWrite() {
		if (this.writeLock.getHoldCount() == 1) {
			this.prefetched = null;
			if (this.closed) synchronized (this) {
				this.catalog = null;
				this.publishing = null;
				this.pages.clear();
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
	private GeodesicOwnership geometryLocked(ArtifactKey key) throws IOException {
		requireKey(key);
		if (this.prefetched != null && this.prefetched.key().equals(key)) return this.prefetched;
		return this.readGeometry(key);
	}

	private GeodesicOwnership readGeometry(ArtifactKey key) throws IOException {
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
		long required = codec.requiredReadHeapBytes(header, prefix), available = Math.max(0L, this.availableHeap.getAsLong());
		if (required > available && this.collector != null) available = this.collector.reread(this.availableHeap, required);
		if (required > available) throw new MemoryRefusedException(required, available);
		this.geometryLoads.increment();
		return this.artifacts.readRequired(key, codec);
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

	private void writeGeometry(GeodesicOwnership ownership) throws IOException {
		ArtifactKey key = ownership.key();
		Path path = direct(this.artifactDirectory, key.fileName());
		if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
			ArtifactStreams.Header header = this.geometryHeader(path, key);
			try { this.geometryLocked(key); return; }
			catch (UnsupportedArtifactVersionException | GeodesicOwnershipCodec.ProtectedGeometryException | MemoryRefusedException future) { throw future; }
			catch (IOException invalid) {
				// Only an envelope naming this exact canonical payload can be repaired from the complete supplied value.
				byte[] payload = new GeodesicOwnershipCodec(key, this.seed, this.preset).serialize(ownership);
				if (!header.payloadHash().equals(ArtifactFingerprint.hash(payload))) throw new ProtectedData("Existing geometry does not name this canonical payload", invalid);
			}
		}
		HydrologyArtifactStore writer = HydrologyArtifactStore.at(this.artifactDirectory, LandmassStore.LIMITS, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW);
		writer.writeUntilCancelled(key, ownership, new GeodesicOwnershipCodec(key, this.seed, this.preset),
			() -> this.closed || Thread.currentThread().isInterrupted());
		this.geometryLocked(key);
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
	private Catalog refreshCatalog() throws IOException {
		Catalog found = this.readCatalog();
		synchronized (this) {
			Catalog current = this.catalog;
			if (current != null && current.entries.equals(found.entries)) return current;
			var cached = this.pages.entrySet().iterator();
			while (cached.hasNext()) {
				var page = cached.next();
				if (!page.getValue().dependency.equals(dependency(page.getKey(), found.candidates(page.getKey())))) cached.remove();
				else page.getValue().catalogTag = found.tag;
			}
			this.catalog = found;
			return found;
		}
	}

	/** Under the write lock: reads the catalog file, rebuilding it from the geometry when it is missing or damaged, and completes or retires a pending publication. */
	private Catalog readCatalog() throws IOException {
		this.check();
		Catalog found;
		Path path = direct(this.directory, CATALOG);
		try {
			this.catalogReads.increment();
			found = this.readCatalogFrame(path, MAX_CATALOG_BYTES, MAX_REGIONS, false);
		} catch (NoSuchFileException | CorruptDerived rebuild) {
			found = this.rebuildCatalog();
		}
		return this.recoverPending(found);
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

	private Catalog rebuildCatalog() throws IOException {
		this.catalogRebuilds.increment();
		synchronized (this) { this.pages.clear(); }
		TreeMap<String, CatalogEntry> entries = new TreeMap<>();
		Catalog recovered = new Catalog(entries);
		ArtifactKey aborted = null;
		boolean retiredIntent = false;
		Path pending = direct(this.directory, PENDING);
		try (DataInputStream input = this.readFrame(pending, PENDING_MAGIC, 4096)) {
			CatalogEntry intent = readEntry(input); end(input);
			Path path = direct(this.artifactDirectory, intent.key.fileName());
			if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
				this.geometryHeader(path, intent.key);
				try {
					this.prefetched = this.geometryLocked(intent.key);
					if (!CatalogEntry.of(this.prefetched).equals(intent)) throw new ProtectedData("Pending geometry differs from its intent");
				} catch (UnsupportedArtifactVersionException | GeodesicOwnershipCodec.ProtectedGeometryException | ProtectedData | MemoryRefusedException protectedData) {
					throw protectedData;
				} catch (IOException incomplete) {
					aborted = intent.key;
					Files.deleteIfExists(pending);
					retiredIntent = true;
				}
			} else {
				Files.deleteIfExists(pending);
				retiredIntent = true;
			}
		} catch (NoSuchFileException absent) { }
		try (DirectoryStream<Path> files = Files.newDirectoryStream(this.artifactDirectory, "*" + DOMAIN_SUFFIX)) {
			for (Path path : files) {
				this.check();
				String name = path.getFileName().toString();
				if (!ArtifactKey.isFileName(name)) continue;
				ArtifactKey key;
				try (InputStream input = Files.newInputStream(direct(this.artifactDirectory, name))) {
					byte[] prefix = input.readNBytes(12);
					if (prefix.length < 12 || ByteBuffer.wrap(prefix).getInt() != 0x52544648) throw new ProtectedData("Unrecognized domain artifact during catalog recovery");
					int semantic = ByteBuffer.wrap(prefix).getInt(8);
					if (semantic < RULE) continue;
					GeodesicOwnershipCodec.requireVersion(semantic, RULE, "artifact semantic version");
					key = new ArtifactKey(ArtifactKind.DOMAIN, RULE, ArtifactFingerprint.parse(name.substring(0, 64)));
				}
				if (key.equals(aborted)) continue;
				GeodesicOwnership ownership = this.geometryLocked(key);
				if (entries.size() == MAX_REGIONS) throw new IOException("Geometry catalog exceeds its format bound");
				CatalogEntry entry = CatalogEntry.of(ownership);
				Projection projection = new Projection(ownership, this.worldIdentityKey);
				Object nextTag = new Object();
				for (long pageKey : touched(entry)) {
					Page page = this.merged(this.page(pageKey, recovered, false), pageKey, projection);
					var candidates = new ArrayList<>(recovered.candidates(pageKey));
					candidates.add(entry);
					candidates.sort(Comparator.comparing(value -> value.key.fingerprint().value()));
					page.dependency = dependency(pageKey, candidates); page.catalogTag = nextTag;
					synchronized (this) { this.cachePage(pageKey, page); }
				}
				entries.put(key.fingerprint().value(), entry);
				recovered = new Catalog(entries, nextTag);
				this.prefetched = ownership;
			}
		}
		if (entries.isEmpty() && Files.isDirectory(this.pagesDirectory, LinkOption.NOFOLLOW_LINKS)) {
			try (DirectoryStream<Path> pages = Files.newDirectoryStream(this.pagesDirectory, "*.page")) {
				if (pages.iterator().hasNext()) throw new IOException("Derived geodesic pages remain but no complete geometry can restore their catalog");
			}
		}
		if (!entries.isEmpty() || retiredIntent) this.writeCatalog(recovered);
		return recovered;
	}

	private Catalog recoverPending(Catalog before) throws IOException {
		Path pending = direct(this.directory, PENDING);
		CatalogEntry intent;
		try (DataInputStream input = this.readFrame(pending, PENDING_MAGIC, 4096)) { intent = readEntry(input); end(input); }
		catch (NoSuchFileException absent) { return before; }
		CatalogEntry committed = before.entries.get(intent.key.fingerprint().value());
		if (committed != null) {
			if (!committed.equals(intent)) throw new ProtectedData("Pending geometry bounds differ from its committed catalog entry");
			Files.deleteIfExists(pending);
			return before;
		}
		Path geometry = direct(this.artifactDirectory, intent.key.fileName());
		if (!Files.exists(geometry, LinkOption.NOFOLLOW_LINKS)) { Files.deleteIfExists(pending); return before; }
		this.geometryHeader(geometry, intent.key);
		GeodesicOwnership ownership;
		try { ownership = this.geometryLocked(intent.key); }
		catch (UnsupportedArtifactVersionException | GeodesicOwnershipCodec.ProtectedGeometryException | MemoryRefusedException unsupported) { throw unsupported; }
		catch (IOException incomplete) { Files.deleteIfExists(pending); return before; }
		if (!CatalogEntry.of(ownership).equals(intent)) throw new ProtectedData("Pending geometry differs from its bound intent");
		this.prefetched = ownership;
		Projection projection = new Projection(ownership, this.worldIdentityKey);
		for (long page : touched(intent)) this.merged(this.page(page, before, true), page, projection);
		this.writeOwners(ownership);
		Catalog after = before.add(intent);
		this.writeCatalog(after);
		synchronized (this) {
			this.retagUnaffected(after, intent);
			for (long page : touched(intent)) this.pages.remove(page);
		}
		Files.deleteIfExists(pending);
		return after;
	}

	private void writeCatalog(Catalog catalog) throws IOException {
		this.writeFrame(this.directory, CATALOG, CATALOG_MAGIC, out -> {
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
				GeodesicOwnership ownership = this.geometryLocked(entry.key);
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
	private void cachePage(long key, Page page) {
		page.lastUsed = ++this.cacheClock;
		this.pages.put(key, page);
		while (this.pages.size() > PAGE_CACHE_SIZE) {
			Long eldest = null;
			long stamp = Long.MAX_VALUE;
			for (var cached : this.pages.entrySet()) {
				if (cached.getValue() != page && cached.getValue().lastUsed < stamp) {
					stamp = cached.getValue().lastUsed;
					eldest = cached.getKey();
				}
			}
			if (eldest == null) break;
			this.pages.remove(eldest);
		}
	}

	private Page merged(Page previous, long pageKey, Projection projection) throws IOException {
		return merge(previous, pageKey, projection, this::check);
	}

	@FunctionalInterface
	private interface MergeCheck {
		void check() throws IOException;
	}

	private static Page merge(Page previous, long pageKey, Projection projection, MergeCheck control) throws IOException {
		Page page = previous.copy();
		GeodesicOwnership ownership = projection.ownership;
		mergeCoarse(page.known, page.land, pageKey, ownership.coarseObservations());
		IntArrayList indices = projection.nodes.get(pageKey);
		if (indices == null) return page;
		page.allocate();
		int regionOrdinal = page.regionOrdinal(ownership.key());
		var region = ownership.region();
		for (int at = 0; at < indices.size(); at++) {
			if ((at & 1023) == 0) control.check();
			int n = indices.getInt(at);
			long node = region.node(n);
			int index = Math.floorMod(z(node), SIDE) * SIDE + Math.floorMod(x(node), SIDE);
			if (page.region[index] >= 0 && !page.regions.get(page.region[index]).equals(ownership.key())) {
				throw overlappingRegions();
			}
			HydrologyDomainDescriptor descriptor = ownership.ownerAtNode(n);
			int ownerOrdinal = descriptor == null ? -1 : page.ownerOrdinal(projection.ownerRef(descriptor));
			int label = region.sourceOrdinalAtNode(n), distance = region.distanceStepsAtNode(n);
			long source = label < 0 ? 0L : region.coarseSource(label);
			if (page.region[index] >= 0) {
				OwnerRef old = page.owner[index] < 0 ? null : page.ownerRefs.get(page.owner[index]);
				OwnerRef now = ownerOrdinal < 0 ? null : page.ownerRefs.get(ownerOrdinal);
				if (!sameOwner(old, now) || page.distance[index] != distance || page.source[index] != source) throw new IOException("A repeated region changed a point label");
			} else page.pointCount++;
			page.region[index] = regionOrdinal; page.owner[index] = ownerOrdinal; page.source[index] = source; page.distance[index] = distance;
		}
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
	private static final class Page {
		ArtifactFingerprint dependency;
		volatile Object catalogTag;
		/** The cache clock at the last hit; written without a lock, and a lost update only makes the page look a little older. */
		long lastUsed;
		final long[] known = new long[4], land = new long[4];
		final List<ArtifactKey> regions = new ArrayList<>();
		final List<OwnerRef> ownerRefs = new ArrayList<>();
		final Map<ArtifactKey, Integer> regionOrdinals = new HashMap<>();
		final Map<ArtifactFingerprint, Integer> ownerOrdinals = new HashMap<>();
		int[] region, owner, distance;
		long[] source;
		int pointCount;
		Page(ArtifactFingerprint dependency) { this.dependency = dependency; }
		void allocate() {
			if (this.region != null) return;
			this.region = new int[POINTS]; this.owner = new int[POINTS]; this.distance = new int[POINTS]; this.source = new long[POINTS];
			Arrays.fill(this.region, -1); Arrays.fill(this.owner, -1); Arrays.fill(this.distance, -1);
		}
		int regionAt(int index) { return this.region == null ? -1 : this.region[index]; }
		int ownerAt(int index) { return this.owner == null ? -1 : this.owner[index]; }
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
			result.pointCount = this.pointCount;
			if (this.region != null) {
				result.region = this.region.clone(); result.owner = this.owner.clone(); result.distance = this.distance.clone(); result.source = this.source.clone();
			}
			return result;
		}
	}

	private Page readPage(long pageKey) throws IOException {
		return this.readPage(pageKey, false);
	}

	private Page readPage(long pageKey, boolean passive) throws IOException {
		try (DataInputStream input = this.readFrame(direct(this.pagesDirectory, pageName(pageKey)), PAGE_MAGIC, MAX_PAGE_BYTES, passive)) {
			if (input.readInt() != x(pageKey) || input.readInt() != z(pageKey)) throw new CorruptDerived("Geodesic page coordinates differ from its name");
			Page page = new Page(GeodesicOwnershipCodec.fingerprint(input));
			for (int i = 0; i < 4; i++) page.known[i] = input.readLong();
			for (int i = 0; i < 4; i++) {
				page.land[i] = input.readLong();
				if ((page.land[i] & ~page.known[i]) != 0) throw new CorruptDerived("Coarse LAND is marked outside known observations");
			}
			int regions = boundedCount(input, POINTS, ArtifactFingerprint.BYTE_LENGTH);
			for (int i = 0; i < regions; i++) if (page.regionOrdinal(key(input)) != i) throw new CorruptDerived("Duplicate page region key");
			int owners = boundedCount(input, POINTS, 108);
			for (int i = 0; i < owners; i++) {
				OwnerRef ref = this.readOwnerRef(input);
				if (!page.regionOrdinals.containsKey(ref.geometry) || page.ownerOrdinal(ref) != i) throw new CorruptDerived("Invalid page owner palette");
			}
			int count = boundedCount(input, POINTS, 24), previous = -1;
			if (count != 0) page.allocate();
			for (int i = 0; i < count; i++) {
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
			page.pointCount = count;
			end(input);
			return page;
		} catch (EOFException | IllegalArgumentException truncated) { throw new CorruptDerived("Invalid geodesic page body", truncated); }
	}

	private void writePage(long pageKey, Page page) throws IOException {
		this.writeFrame(this.pagesDirectory, pageName(pageKey), PAGE_MAGIC, out -> {
			out.writeInt(x(pageKey)); out.writeInt(z(pageKey)); out.write(page.dependency.bytes());
			for (long word : page.known) out.writeLong(word);
			for (long word : page.land) out.writeLong(word);
			List<ArtifactKey> regions = page.regions.stream().sorted(Comparator.comparing(key -> key.fingerprint().value())).toList();
			Map<ArtifactKey, Integer> regionOrdinal = new HashMap<>();
			out.writeInt(regions.size());
			for (int i = 0; i < regions.size(); i++) { regionOrdinal.put(regions.get(i), i); out.write(regions.get(i).fingerprint().bytes()); }
			List<OwnerRef> owners = page.ownerRefs.stream().sorted(Comparator.comparing(ref -> ref.fingerprint.value())).toList();
			Map<ArtifactFingerprint, Integer> ownerOrdinal = new HashMap<>();
			out.writeInt(owners.size());
			for (int i = 0; i < owners.size(); i++) { ownerOrdinal.put(owners.get(i).fingerprint, i); writeOwnerRef(out, owners.get(i)); }
			out.writeInt(page.pointCount);
			if (page.region != null) for (int i = 0; i < POINTS; i++) {
				if (page.region[i] < 0) continue;
				out.writeInt(i); out.writeInt(regionOrdinal.get(page.regions.get(page.region[i])));
				out.writeInt(page.owner[i] < 0 ? -1 : ownerOrdinal.get(page.ownerRefs.get(page.owner[i]).fingerprint));
				out.writeLong(page.source[i]); out.writeInt(page.distance[i]);
			}
		});
	}

	private static String pageName(long page) { return x(page) + "_" + z(page) + ".page"; }
	private static int boundedCount(DataInputStream input, int maximum, int minimumBytes) throws IOException {
		int count = input.readInt();
		if (count < 0 || count > maximum || (long) count * minimumBytes > input.available()) throw new CorruptDerived("Derived table exceeds its payload");
		return count;
	}
	private static ArtifactFingerprint dependency(long page, List<CatalogEntry> entries) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeLong(page); out.writeInt(entries.size());
			for (CatalogEntry entry : entries) writeEntry(out, entry);
		}
		return ArtifactFingerprint.hash(bytes.toByteArray());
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
		for (int i = 0; i < geometry.ownerCount(); i++) {
			if (this.projectionWritesStopped) return;
			this.check();
			HydrologyDomainDescriptor descriptor = geometry.owner(i);
			this.writeOwner(this.reference(descriptor, geometry.key(), i), descriptor);
		}
	}
	private void writeOwner(OwnerRef ref, HydrologyDomainDescriptor descriptor) throws IOException {
		Path path = direct(this.ownersDirectory, ref.fingerprint.value() + ".owner");
		try { this.readOwner(ref); return; }
		catch (NoSuchFileException | CorruptDerived missing) { }
		catch (ProtectedData | UnsupportedArtifactVersionException protectedCache) {
			if (this.checkpointed) return;
			throw protectedCache;
		}
		byte[] payload = new DomainArtifactSerializer().serialize(descriptor);
		this.writeFrame(this.ownersDirectory, path.getFileName().toString(), OWNER_MAGIC, out -> {
			out.write(ref.fingerprint.bytes()); out.writeUTF(ref.id); out.writeLong(ref.contentHash); out.writeInt(payload.length); out.write(payload);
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
		try { loaded = this.readOwner(ref); }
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
			GeodesicOwnership geometry = this.geometryLocked(ref.geometry);
			if (ref.ordinal >= geometry.ownerCount()) throw new IOException("Descriptor palette ordinal is outside its complete geometry");
			HydrologyDomainDescriptor descriptor = geometry.owner(ref.ordinal);
			this.requireOwner(ref, descriptor);
			this.writeOwner(ref, descriptor);
			return new CachedOwner(descriptor, 512L + 8L * descriptor.coarseLandMask().length);
		} finally { this.unlockWrite(); }
	}

	private CachedOwner readOwner(OwnerRef ref) throws IOException {
		this.ownerReads.increment();
		try (DataInputStream input = this.readFrame(direct(this.ownersDirectory, ref.fingerprint.value() + ".owner"), OWNER_MAGIC, MAX_OWNER_BYTES)) {
			if (!GeodesicOwnershipCodec.fingerprint(input).equals(ref.fingerprint) || !input.readUTF().equals(ref.id) || input.readLong() != ref.contentHash) {
				throw new CorruptDerived("Descriptor record differs from its palette reference");
			}
			int size = input.readInt();
			if (size < 1 || size > MAX_OWNER_BYTES || size != input.available()) throw new CorruptDerived("Invalid descriptor record length");
			byte[] payload = new byte[size]; input.readFully(payload);
			HydrologyDomainDescriptor descriptor;
			try { descriptor = GeodesicOwnershipCodec.readDescriptor(payload); }
			catch (UnsupportedArtifactVersionException unsupported) { throw unsupported; }
			catch (IOException | IllegalArgumentException corrupt) { throw new CorruptDerived("Invalid descriptor record payload", corrupt); }
			this.requireOwner(ref, descriptor);
			return new CachedOwner(descriptor, size + 512L);
		} catch (EOFException | IllegalArgumentException corrupt) { throw new CorruptDerived("Invalid descriptor record", corrupt); }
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
	private void writeFrame(Path parent, String name, int magic, Payload payload) throws IOException {
		this.check();
		boolean projection = this.checkpointed && (magic == PAGE_MAGIC || magic == OWNER_MAGIC);
		if (projection && this.projectionWritesStopped) return;
		requireDirectory(parent);
		Path target = direct(parent, name);
		if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
			try (DataInputStream ignored = this.readFrame(target, magic, frameLimit(magic))) { }
			catch (CorruptDerived ownDamage) { /* A recognized, same-world derived frame may be replaced. */ }
			catch (ProtectedData | UnsupportedArtifactVersionException protectedCache) {
				if (projection) return;
				throw protectedCache;
			}
		}
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream output = new DataOutputStream(bytes)) {
			output.writeInt(magic); output.writeInt(VERSION); output.writeInt(RULE); output.write(this.worldIdentityKey.bytes());
			output.writeLong(this.seed); output.writeUTF(this.preset.value());
			payload.write(output);
			if (bytes.size() > frameLimit(magic) - ArtifactFingerprint.BYTE_LENGTH) throw new IOException("Derived geodesic frame exceeds its format bound");
			output.write(ArtifactFingerprint.hash(bytes.toByteArray()).bytes());
		}
		Path staged = StoreFiles.stage(parent, name, bytes.toByteArray(), null, !projection);
		try {
			this.files.writeLock().lock();
			try {
				this.check();
				if (projection && this.projectionWritesStopped) {
					Files.deleteIfExists(staged);
					return;
				}
				StoreFiles.move(staged, target);
			} finally { this.files.writeLock().unlock(); }
			// A lost catalog rename leaves the old valid catalog. Its derived geometry index can be recomputed.
			if (!projection && (!this.checkpointed || magic != CATALOG_MAGIC)) StoreFiles.force(target);
		} catch (IOException | RuntimeException | Error failure) { StoreFiles.discard(staged, failure); throw failure; }
	}
	private DataInputStream readFrame(Path path, int magic, int maximum) throws IOException {
		return this.readFrame(path, magic, maximum, false);
	}

	private DataInputStream readFrame(Path path, int magic, int maximum, boolean passive) throws IOException {
		direct(path.getParent(), path.getFileName().toString());
		byte[] bytes;
		var readers = this.files.readLock();
		if (passive) {
			if (!readers.tryLock()) throw new IOException("Geodesic projection is being published");
		} else {
			this.lockForRead(readers);
		}
		try {
			long size = Files.size(path);
			if (size > maximum || size < 12) throw new ProtectedData("Unrecognized geodesic derived frame length");
			bytes = Files.readAllBytes(path);
		} finally { readers.unlock(); }
		DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes, 0, Math.max(0, bytes.length - ArtifactFingerprint.BYTE_LENGTH)));
		try {
			if (input.readInt() != magic) throw new ProtectedData("Unknown geodesic derived frame");
			GeodesicOwnershipCodec.requireVersion(input.readInt(), VERSION, "derived format");
			GeodesicOwnershipCodec.requireVersion(input.readInt(), RULE, "derived rule");
			if (!GeodesicOwnershipCodec.fingerprint(input).equals(this.worldIdentityKey) || input.readLong() != this.seed || !input.readUTF().equals(this.preset.value())) {
				throw new ProtectedData("Derived geodesic data belongs to another world");
			}
		} catch (EOFException unknown) { throw new ProtectedData("Truncated geodesic binding cannot be safely replaced", unknown); }
		int body = bytes.length - ArtifactFingerprint.BYTE_LENGTH;
		if (!Arrays.equals(checksum(bytes, body), Arrays.copyOfRange(bytes, body, bytes.length))) throw new CorruptDerived("Derived geodesic checksum failed");
		return input;
	}
	private static int frameLimit(int magic) {
		return magic == CATALOG_MAGIC ? MAX_CATALOG_BYTES : magic == PAGE_MAGIC ? MAX_PAGE_BYTES : magic == OWNER_MAGIC ? MAX_OWNER_BYTES
			: magic == REFUSED_MAGIC ? MAX_REFUSED_BYTES : 4096;
	}
	private static void end(DataInputStream input) throws IOException { if (input.read() != -1) throw new CorruptDerived("Trailing derived geodesic data"); }
	private static byte[] checksum(byte[] bytes, int length) {
		try { MessageDigest digest = MessageDigest.getInstance("SHA-256"); digest.update(bytes, 0, length); return digest.digest(); }
		catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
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
