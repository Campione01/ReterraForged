package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.nio.ByteBuffer;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities.World;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassLog;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * The REALISTIC landscape of one world, landmass by landmass: {@code <store root>/v5/} holds the immutable world record
 * ({@link WorldRecord}) and the mutable {@link LandmassWorldSettings}. The active artifact directory holds one self-checked
 * entry per landmass ({@link LandmassEntry}) and each READY landmass's raster, vectors and optional rills. Unsealed terrain migrations use a
 * child keyed by the world identity. Entries are added while the game runs. Only
 * {@link #prepareRecompute} may remove a freshly verified corrupt explored landmass, before its replacement is computed.
 * <p>
 * <b>Opening</b> verifies the world record and every seeded entry in full (entry against the hash the record names, raster
 * envelope end to end, vectors decoded). A seeded entry that is missing or damaged fails the world: it is never computed again.
 * Entries of explored landmasses are not read at open; each is checked on a cache miss (its trailer, its world) and
 * when it is first opened (the raster's lead against the hash in the entry, the vectors whole; every tile against its CRC when it
 * loads). A damaged one fails that landmass and no other. Temporary files an interrupted writer left are reported and ignored.
 * <p>
 * <b>Committing</b> a landmass ({@link #commit}) goes in this order, under the lock stripe for that landmass:
 * <ol>
 * <li>the raster to a temporary file, forced, moved atomically onto its name;</li>
 * <li>the vectors likewise;</li>
 * <li>both read back from their names and verified in full: envelopes, every tile, the content hash of the decoded form;</li>
 * <li>the entry to a temporary file, forced, then renamed atomically. The rename is the commit point: before it the landmass does
 * not exist for any reader, after it the entry is complete. The renamed entry is forced once more;</li>
 * <li>the store then updates its bounded cache and returns the entry, for the caller to publish.</li>
 * </ol>
 * Landmasses on different lock stripes can commit in parallel. A reader on another thread finds either no entry or a complete one.
 * <p>
 * <b>A writer that dies</b> before the rename leaves a raster, or a raster and its vectors, without an entry, and possibly
 * temporary files. Raster and vectors are named by their content, so the same computation finds its own files again:
 * {@link #commit} keeps a file that verifies and rewrites one that does not. A build with another solver or other lattice rules
 * must not compute such a landmass again, because terrain may already have been generated from it: {@link #commit} refuses when
 * the store holds a raster of the landmass under another key, {@link #lookup} reports the files as an orphan, and {@link #adopt}
 * writes the entry for them after verifying them in full. What an entry says beyond its raster header (the coarse land, the river
 * continents, whether the lattice encloses the landmass) comes from the caller again.
 * <p>
 * Unsealed stores support the Decision 19 development migration that drops older seeds and discards older explored entries.
 * Players' worlds keep the entries of each supported release. New landmasses use the current producer
 * alongside those older entries without rewriting the seal.
 */
public final class LandmassStore {
	/** Layout 5 binds the imported world record to its exact transport identity and producer. */
	public static final int LAYOUT_VERSION = 5;
	public static final ArtifactLimits LIMITS = FluvialRepository.LIMITS;
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	/** Decision 19: what a log line about a stale landmass adds. Only unsealed stores come to it. */
	public static final String STALE_SEAMS = "Only a development world without an import seal does this, players' worlds keep their landmasses;"
		+ " chunks generated before keep their rivers, and a seam where they meet the recomputed rivers is accepted";
	private static final String RASTER_SUFFIX = ArtifactKey.suffix(ArtifactKind.RASTER);
	private static final String VECTORS_SUFFIX = ArtifactKey.suffix(ArtifactKind.VECTORS);
	private static final String RILLS_SUFFIX = ArtifactKey.suffix(ArtifactKind.RILLS);
	private static final String DOMAIN_SUFFIX = ArtifactKey.suffix(ArtifactKind.DOMAIN);
	private static final int LOCK_STRIPES = 256;
	private static final int HOT_ENTRIES = 64;
	private static final long HOT_ENTRY_BYTES = 64L << 20;
	private static final int SCREEN_CHANGE_HISTORY = 256;
	private static final ArtifactSerializer<VectorsArtifactSerializer.Header> VECTOR_IDENTITY = new ArtifactSerializer<>() {
		@Override
		public byte[] serialize(VectorsArtifactSerializer.Header value) throws IOException { throw new IOException("Read-only repair identity probe"); }
		@Override
		public VectorsArtifactSerializer.Header deserialize(byte[] payload) throws IOException {
			try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
				if (input.readInt() == 0x52544656) {
					int version = input.readInt();
					if (version != VectorsArtifactSerializer.SEMANTIC_VERSION) {
						throw new UnsupportedArtifactVersionException("vectors", "payload", version, VectorsArtifactSerializer.SEMANTIC_VERSION);
					}
				}
			}
			return VectorsArtifactSerializer.readHeader(new ByteArrayInputStream(payload));
		}
	};

	/** The steps of a commit, in order; a probe is told each one as it is reached. */
	enum Step {
		BEGIN, RASTER_PARTIAL, RASTER_STAGED, RASTER_MOVED, VECTORS_STAGED, VECTORS_MOVED, VERIFIED, ENTRY_PARTIAL, ENTRY_STAGED, ENTRY_RENAMED, PUBLISHED
	}

	/** For tests that interrupt a publication or refuse a read before it runs. */
	@FunctionalInterface
	interface Probe {
		void at(Step step, String domainId);

		default void beforeRead(ReadStep step) throws IOException {}
	}

	enum ReadStep { COMMIT, ADOPT, REPAIR, READY, INDEX, REPAIR_HEADER, REPAIR_VECTORS, REPAIR_SCAN, ORPHAN_SCAN }

	enum RepairStep { VERIFIED, ARTIFACT_REMOVED, ENTRY_REMOVED }

	@FunctionalInterface
	interface RepairProbe {
		void at(RepairStep step, String domainId);
	}

	public enum State {
		/** The landmass has an entry: READY, or left to RTF's own rivers. */
		COMMITTED,
		/** The store holds nothing of the landmass: it may be computed. */
		ABSENT,
		/** The store holds a raster of the landmass and no entry: adopt it, do not compute it with other rules. */
		ORPHANED,
		/** The landmass has an entry that cannot be used; only confirmed corruption can be explicitly reset. */
		DAMAGED
	}

	/** A raster without an entry, by what its unverified header says. */
	public record Orphan(String domainId, ArtifactKey raster, int storedFormVersion, int prodAlgorithmVersion, ComputationProfile profile) {
		public Orphan(String domainId, ArtifactKey raster, int storedFormVersion, int prodAlgorithmVersion) {
			this(domainId, raster, storedFormVersion, prodAlgorithmVersion, ComputationProfile.STANDARD);
		}
	}

	/** What the store knows of one landmass. */
	public record Lookup(State state, @Nullable LandmassEntry entry, List<Orphan> orphans, @Nullable StoredLandmassException failure) {
		private static final Lookup ABSENT = new Lookup(State.ABSENT, null, List.of(), null);
	}

	/**
	 * A committed landmass. The flags say whether this commit wrote the files or found them, verified, from an earlier attempt.
	 *
	 * @param rows what the block rows take when the same workers open the landmass, or null when its entry was there already
	 */
	public record Committed(LandmassEntry entry, boolean rasterWritten, boolean vectorsWritten, boolean entryWritten,
		@Nullable StoredFormFiles.RowsRoom rows) {
	}

	/** The read layer of one READY landmass. Holds no file handle; {@link #close} drops its decoded tiles. */
	public record Opened(LandmassEntry entry, RealisticFluvialOverlay.Island island) implements AutoCloseable {
		@Override
		public void close() {
			if (this.island.tiles() != null) {
				this.island.tiles().release();
			}
		}
	}

	/** One entry file as a diagnostic listing finds it. */
	public record Listed(String domainId, @Nullable LandmassEntry entry, @Nullable StoredLandmassException failure) {
	}

	public enum ScreenEntryState { CURRENT, STALE, DAMAGED, UNAVAILABLE }

	/** Screen metadata from the active world. The referenced raster and vectors remain unopened. */
	public record ScreenEntry(String id, @Nullable LandmassEntry entry, ScreenEntryState state) {
	}

	/** IDs changed after a screen revision, or the starting revision for a new historical scan. */
	public record ScreenChanges(long revision, List<String> ids, boolean rescan) {
	}

	/** Everything in the store's directory, for diagnostics. Nothing is cached and nothing is changed. */
	public record Inventory(List<Listed> entries, List<Orphan> orphans, List<Path> leftovers, List<Path> unreferencedArtifacts, List<Path> unknown) {
	}

	private record Slot(@Nullable LandmassEntry entry, @Nullable StoredLandmassException failure, int encodedBytes) {
		Lookup lookup() {
			return new Lookup(this.entry != null ? State.COMMITTED : State.DAMAGED, this.entry, List.of(), this.failure);
		}

		long retainedBytes() {
			// Entries keep their serialized form and decoded arrays, plus a small number of objects.
			return 2L * this.encodedBytes + 512;
		}
	}

	private final Path root, directory;
	private final FluvialRepository.Identity identity, writer;
	private final Map<Integer, FluvialRepository.Identity> earlierWriters;
	private final WorldRecord world;
	private final HydrologyArtifactStore artifacts;
	private final Consumer<String> warn;
	private final LinkedHashMap<String, Slot> hotEntries = new LinkedHashMap<>();
	private long hotEntryBytes;
	private final Object[] locks = new Object[LOCK_STRIPES];
	private static final ReentrantLock[] PUBLICATION_LOCKS = new ReentrantLock[LOCK_STRIPES];
	static {
		Arrays.setAll(PUBLICATION_LOCKS, index -> new ReentrantLock());
	}
	private final String[] screenChanges = new String[SCREEN_CHANGE_HISTORY];
	private long screenRevision;
	private final Object settingsLock = new Object();
	private volatile List<LandmassEntry> seeded = List.of();
	private volatile Map<String, Slot> seededSlots = Map.of();
	private volatile List<Path> leftovers = List.of();
	private volatile @Nullable Map<String, List<Orphan>> orphans;
	private volatile @Nullable LandmassWorldSettings settings;
	private volatile Probe probe = (step, domainId) -> {
	};
	private volatile LongSupplier entryReadHeap;
	private final EntryAdmission admission;
	private volatile RepairProbe repairProbe = (step, domainId) -> {
	};
	private final Object markLock = new Object();
	/** The producer named by the world's {@link NewerLandmassMark}, 0 without one. */
	private int markedProducer;
	private final LongAdder staleDiscarded = new LongAdder();
	private final Set<String> staleRasters = ConcurrentHashMap.newKeySet();

	private LandmassStore(Path root, FluvialRepository.Identity identity, WorldRecord world, HydrologyArtifactStore artifacts, Consumer<String> warn,
		EntryAdmission admission, FluvialRepository.Identity writer, Map<Integer, FluvialRepository.Identity> earlierWriters) {
		this.root = root;
		this.directory = activeDirectory(root, world);
		this.identity = identity;
		this.world = world;
		this.writer = writer;
		this.earlierWriters = earlierWriters;
		this.artifacts = artifacts;
		this.warn = warn;
		this.admission = admission;
		this.entryReadHeap = admission.freeHeap();
		Arrays.setAll(this.locks, index -> new Object());
	}

	/** {@code <store root>/v5}, the location of the world record and world settings. */
	public static Path directory(Path storeRoot) {
		return storeRoot.resolve("v" + LAYOUT_VERSION);
	}

	private static Path activeDirectory(Path storeRoot, WorldRecord world) {
		Path directory = directory(storeRoot);
		return world.usesTerrainDirectory() ? directory.resolve("terrain-" + world.identityKey().value()) : directory;
	}

	/**
	 * Starts the store of a new world in {@code storeRoot}, normally a staging directory that the caller moves into place when
	 * {@link Creation#finish} has written the world record: a store without its record is damage.
	 *
	 * @param initialNodeBudget the node budget of the preset's quality when the world is created; recorded for information
	 */
	public static Creation create(Path storeRoot, FluvialRepository.Identity identity, int initialNodeBudget) throws IOException {
		return new Creation(storeRoot, identity, initialNodeBudget, null);
	}

	/** Starts a staged world with the exact transport seal that authorized its creation. */
	public static Creation createSealed(Path storeRoot, FluvialRepository.Identity identity, int initialNodeBudget, WorldRecord.Seal seal)
		throws IOException {
		if (!matchesTransport(identity, Objects.requireNonNull(seal).identity())) {
			throw new IllegalArgumentException("The world repository and its seal have different identities");
		}
		return new Creation(storeRoot, identity, initialNodeBudget, seal);
	}

	/** Identifies and checks the seed records a bundle would install, without creating a store. */
	public static SeedValidation seedValidation(FluvialRepository.Identity identity, int initialNodeBudget, WorldRecord.Seal seal) {
		if (!matchesTransport(identity, Objects.requireNonNull(seal).identity())) {
			throw new IllegalArgumentException("The world repository and its seal have different identities");
		}
		return new SeedValidation(identity, newWorldRecord(identity, initialNodeBudget, List.of(), seal).identityKey());
	}

	private static WorldRecord newWorldRecord(FluvialRepository.Identity identity, int initialNodeBudget,
		List<WorldRecord.Seeded> seeded, @Nullable WorldRecord.Seal seal) {
		return new WorldRecord(identity.seed(), WorldFluvialBinding.DIMENSION_ID, identity.inputFingerprint(), identity.settingsFingerprint(),
			ExplorationRules.CURRENT, initialNodeBudget, seeded, seal);
	}

	public static final class VerifiedSeed {
		private final LandmassEntry entry;

		private VerifiedSeed(LandmassEntry entry) {
			this.entry = entry;
		}
	}

	public static final class SeedValidation {
		private final FluvialRepository.Identity identity;
		private final ArtifactFingerprint identityKey;

		private SeedValidation(FluvialRepository.Identity identity, ArtifactFingerprint identityKey) {
			this.identity = identity;
			this.identityKey = identityKey;
		}

		public ArtifactFingerprint identityKey() {
			return this.identityKey;
		}

		/** Check the advertised lattice before decoding or allocating its tiles. */
		public void requireRaster(WorldFluvialManifestV4.Island island, RasterContainer.Header header) throws IOException {
			this.requireRaster(island, header, ComputationProfile.STANDARD);
		}

		public void requireRaster(WorldFluvialManifestV4.Island island, RasterContainer.Header header, ComputationProfile expectedProfile) throws IOException {
			header.profile().requireSupported("Fluvial raster");
			if (!hasLattice(header, island.lattice()) || !header.domainId().equals(island.domainId())
				|| !header.storedFormHash().equals(island.storedFormHash())) {
				throw new IOException("The raster header does not match the manifest island " + island.domainId());
			}
			if (!header.profile().equals(expectedProfile)) {
				throw new IOException("The raster computation profile does not match the manifest island " + island.domainId());
			}
		}

		public VerifiedSeed verify(int ordinal, WorldFluvialManifestV4.Island island, HydrologyDomainDescriptor descriptor,
			StoredFormFiles.VerifiedForm form) throws IOException {
			return this.verify(ordinal, island, descriptor, StoredFormReaders.content(form.raster(), form.form()));
		}

		private VerifiedSeed verify(int ordinal, WorldFluvialManifestV4.Island island, HydrologyDomainDescriptor descriptor,
			StoredFormReader.Content content) throws IOException {
			String id = island.domainId();
			LandmassEntry.Lattice lattice = island.lattice();
			if (descriptor.seed() != this.identity.seed() || !descriptor.id().value().equals(id)
				|| (long) lattice.width() * lattice.height() > island.nodeBudget()) {
				throw new IOException("The seeded descriptor or node budget does not match the manifest island " + id);
			}
			if (!island.ownedBox().equals(content.ownedBox())) {
				throw new IOException("The decoded owned box does not match the manifest island " + id);
			}
			var index = content.raster();
			var header = index.header();
			CoarseLand coarseLand = CoarseLand.of(descriptor.coarseSpacing(), descriptor.coarseLandMask());
			LandmassEntry entry = LandmassEntry.ready(this.identityKey, id, LandmassEntry.Origin.SEEDED, ordinal, island.nodeBudget(),
				coarseLand, new LandmassEntry.StoredFormRef(header.storedFormVersion(), header.prodAlgorithmVersion(),
					island.raster().key(), island.vectors().key(), island.storedFormHash(), index.leadBytes(), index.leadHash()),
				lattice, island.ownedBox(), island.enclosed(), island.riverContinents().stream().mapToLong(Long::longValue).toArray(), descriptor,
				island.rills() == null ? null : island.rills().key(), header.profile());
			try {
				requireHeader(entry, header, this.identity);
			} catch (StoredLandmassException failure) {
				throw new IOException(failure.getMessage(), failure);
			}
			return new VerifiedSeed(entry);
		}
	}

	/**
	 * After a created store's folder was moved to its place: forces the world record under its new path, so that the move reaches
	 * the disk as an entry's rename does. A failure is left to the next start, which either finds the store or imports again.
	 */
	public static void settle(Path storeRoot) {
		try {
			StoreFiles.force(directory(storeRoot).resolve(WorldRecord.FILE_NAME));
		} catch (IOException ignored) {
			// The store is in place; only its durability against a power failure in the next seconds is unknown.
		}
	}

	/** The store of a world being created: artifacts are streamed in, entries seeded, the world record written last. */
	public static final class Creation {
		private final Path directory;
		private final FluvialRepository.Identity identity;
		private final int initialNodeBudget;
		private final ArtifactFingerprint identityKey;
		private final @Nullable WorldRecord.Seal seal;
		private final List<LandmassEntry> seeded = new ArrayList<>();
		private boolean finished;

		private Creation(Path storeRoot, FluvialRepository.Identity identity, int initialNodeBudget, @Nullable WorldRecord.Seal seal) throws IOException {
			this.directory = LandmassStore.directory(storeRoot);
			this.identity = Objects.requireNonNull(identity);
			this.initialNodeBudget = initialNodeBudget;
			this.seal = seal;
			this.identityKey = this.record(List.of()).identityKey();
			if (seal == null) {
				Files.createDirectories(this.directory);
			} else {
				Files.createDirectories(storeRoot);
				Files.createDirectory(this.directory);
			}
		}

		public Path directory() {
			return this.directory;
		}

		/** A writable artifact store over the directory, to stream a bundle's raster and vectors files into it, verified. */
		public HydrologyArtifactStore artifacts() throws IOException {
			return HydrologyArtifactStore.at(this.directory, LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE, HydrologyArtifactStore.Mode.PREVIEW);
		}

		/** Geometry is imported before the final world record; seeded entries do not change this identity prefix. */
		public GeodesicOwnershipStore geometryStore(IslandDomainFingerprint presetFingerprint) throws IOException {
			return new GeodesicOwnershipStore(this.artifacts(), this.identityKey, this.identity.seed(), presetFingerprint);
		}

		/**
		 * Writes the seeded entry of one island of an editor's manifest, whose raster is already in the directory. The raster is
		 * verified end to end here; that it is the island's is checked with everything else when the finished store is opened.
		 *
		 * @param nodeBudget the node budget of the editor quality the island was computed at
		 * @param coarseLand the island's coarse land when the producer delivered it
		 */
		public LandmassEntry seed(WorldFluvialManifest.IslandEntryV3 island, int nodeBudget, @Nullable CoarseLand coarseLand) throws IOException {
			return this.seed(island, nodeBudget, coarseLand, null);
		}

		/** Canonical imports retain the editor's actual budget and full identity, independent of the world's default quality. */
		public LandmassEntry seed(WorldFluvialManifest.IslandEntryV3 island, int nodeBudget, @Nullable CoarseLand coarseLand,
			@Nullable HydrologyDomainDescriptor descriptor) throws IOException {
			if (this.seal != null) {
				throw new IllegalStateException("A sealed store requires current manifest islands");
			}
			if (this.finished || island.selectionOrdinal() != this.seeded.size()) {
				throw new IllegalStateException("Seeded entries are written in their order, before the world record");
			}
			RasterContainer.VerifiedIndex index = RasterContainer.openIndex(this.directory.resolve(island.rasterKey().fileName()), island.rasterKey(),
				HydrologyArtifactCodecs.production(), LIMITS);
			RasterContainer.Header header = index.header();
			if (descriptor != null && descriptor.seed() != this.identity.seed()) throw new IOException("The seeded descriptor belongs to another world seed");
			LandmassEntry entry = LandmassEntry.ready(this.identityKey, island.domainId(), LandmassEntry.Origin.SEEDED, island.selectionOrdinal(), nodeBudget,
				coarseLand, new LandmassEntry.StoredFormRef(header.storedFormVersion(), header.prodAlgorithmVersion(), island.rasterKey(), island.vectorsKey(),
					island.storedFormHash(), index.leadBytes(), index.leadHash()),
				new LandmassEntry.Lattice(island.originX(), island.originZ(), island.width(), island.height(), island.spacing()),
				new LandmassEntry.OwnedBox(island.ownedMinX(), island.ownedMinZ(), island.ownedMaxX(), island.ownedMaxZ()), island.enclosed(),
				island.riverContinents(), descriptor, island.rills());
			return this.writeSeed(entry);
		}

		/** Verifies the decoded stored form against the manifest before making the seed available to the new world. */
		public LandmassEntry seed(int ordinal, WorldFluvialManifestV4.Island island, HydrologyDomainDescriptor descriptor) throws IOException {
			this.requireSeedSequence(ordinal, island.domainId());
			var validator = new SeedValidation(this.identity, this.identityKey);
			String id = island.domainId();
			ArtifactKey rasterKey = island.raster().key();
			ArtifactKey vectorsKey = island.vectors().key();
			Path raster = this.directory.resolve(rasterKey.fileName());
			RasterContainer.Header header = RasterContainer.peekHeader(raster, rasterKey, LIMITS);
			validator.requireRaster(island, header);
			if (header.storedFormVersion() != StoredFormFiles.STORED_FORM_VERSION || header.prodAlgorithmVersion() != StoredFormFiles.PROD_ALGORITHM_VERSION) {
				throw new IOException("The raster producer does not match the manifest island " + id);
			}
			try {
				StoredFormReader reader = StoredFormReaders.require(id, header.storedFormVersion(), header.prodAlgorithmVersion());
				StoredFormReader.Content content = reader.verifyContent(this.artifacts(), raster, rasterKey, vectorsKey);
				return this.seed(validator.verify(ordinal, island, descriptor, content));
			} catch (StoredLandmassException failure) {
				throw new IOException(failure.getMessage(), failure);
			}
		}

		/** Called after the original verified artifact frames have been copied into staging. */
		public LandmassEntry seed(VerifiedSeed verified) throws IOException {
			var entry = verified.entry;
			this.requireSeedSequence(entry.seededOrdinal(), entry.domainId());
			if (!this.identityKey.equals(entry.identityKey())) throw new IOException("The verified seed belongs to a different world seal");
			return this.writeSeed(entry);
		}

		private void requireSeedSequence(int ordinal, String id) throws IOException {
			if (this.seal == null || this.finished || ordinal != this.seeded.size() || ordinal >= WorldRecord.MAXIMUM_SEEDED) {
				throw new IllegalStateException("A sealed store writes seeds in manifest order before finishing");
			}
			if (this.seeded.stream().anyMatch(entry -> entry.domainId().equals(id))) {
				throw new IOException("The manifest repeats seeded landmass " + id);
			}
		}

		private LandmassEntry writeSeed(LandmassEntry entry) throws IOException {
			if (entry.rills() != null) {
				var artifacts = HydrologyArtifactStore.at(this.directory, LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE,
					HydrologyArtifactStore.Mode.WORLD);
				RillPlanArtifact.forLandmass(entry.rills(), entry.domainId(), entry.storedForm().storedFormHash(), entry.ownedBox()).readFrom(artifacts);
			}
			Path target = this.directory.resolve(entry.fileName());
			StoreFiles.move(StoreFiles.stage(this.directory, entry.fileName(), entry.serialize(), null), target);
			this.seeded.add(entry);
			return entry;
		}

		/** Writes the player's settings (the quality follows the preset), then the world record; with it the store is complete. */
		public WorldRecord finish() throws IOException {
			return this.finish(LandmassWorldSettings.FastMode.PRESET);
		}

		public WorldRecord finish(LandmassWorldSettings.FastMode fastMode) throws IOException {
			if (this.finished) {
				throw new IllegalStateException("The world record is written once");
			}
			LandmassWorldSettings.defaults().withFastMode(fastMode).save(this.directory);
			List<WorldRecord.Seeded> named = new ArrayList<>();
			for (LandmassEntry entry : this.seeded) {
				named.add(new WorldRecord.Seeded(entry.domainId(), entry.hash()));
			}
			WorldRecord record = this.record(named);
			Path target = this.directory.resolve(WorldRecord.FILE_NAME);
			StoreFiles.move(StoreFiles.stage(this.directory, WorldRecord.FILE_NAME, record.serialize(), null), target);
			StoreFiles.force(target);
			this.finished = true;
			return record;
		}

		private WorldRecord record(List<WorldRecord.Seeded> named) {
			return newWorldRecord(this.identity, this.initialNodeBudget, named, this.seal);
		}
	}

	/**
	 * Opens the store of a world.
	 *
	 * @param expected what the world generates with: seed, fingerprints, units per normalised height, sea level
	 * @param warn receives one line per leftover temporary file and per settings problem
	 * @throws FluvialOverlayUnavailableException a failure of the world: CORRUPT, BOUND_ELSEWHERE or UNSUPPORTED_VERSION
	 */
	public static LandmassStore open(Path storeRoot, FluvialRepository.Identity expected, Consumer<String> warn) throws FluvialOverlayUnavailableException {
		return openStore(storeRoot, expected, null, null, warn, EntryAdmission.SHARED, Map.of());
	}

	/** Test hook: {@link #open} with its own free-heap reading and collection for entry reads. */
	static LandmassStore open(Path storeRoot, FluvialRepository.Identity expected, Consumer<String> warn, EntryAdmission admission)
		throws FluvialOverlayUnavailableException {
		return openStore(storeRoot, expected, null, null, warn, admission, Map.of());
	}

	/** Opens a sealed world of this build's producer against its exact current inputs. */
	public static LandmassStore openSealed(Path storeRoot, FluvialRepository.Identity expected, IslandDomainFingerprint expectedDomain,
		FluvialTransportIdentity expectedTransport, Consumer<String> warn) throws FluvialOverlayUnavailableException {
		var current = new World(expected, Objects.requireNonNull(expectedTransport));
		return openSealed(storeRoot, expectedDomain, producer -> producer == StoredFormFiles.PROD_ALGORITHM_VERSION ? current : null, warn);
	}

	/** Project the seal and each subsequent producer that wrote landmasses with its own keys. */
	public static LandmassStore openSealed(Path storeRoot, IslandDomainFingerprint expectedDomain, IntFunction<World> identities,
		Consumer<String> warn) throws FluvialOverlayUnavailableException {
		return openSealed(storeRoot, expectedDomain, identities, warn, null);
	}

	public static LandmassStore openSealed(Path storeRoot, IslandDomainFingerprint expectedDomain, IntFunction<World> identities,
		Consumer<String> warn, @Nullable SeedVectorProof vectors) throws FluvialOverlayUnavailableException {
		return openStore(storeRoot, null, Objects.requireNonNull(expectedDomain), Objects.requireNonNull(identities), warn, EntryAdmission.SHARED, Map.of(), vectors);
	}

	/** Opens an unsealed canonical world. Legacy seeded identities are refused before an old quality fingerprint can mask their age. */
	public static LandmassStore openCanonical(Path storeRoot, FluvialRepository.Identity expected, IslandDomainFingerprint expectedDomain,
		Consumer<String> warn) throws FluvialOverlayUnavailableException {
		return openCanonical(storeRoot, expected, expectedDomain, warn, null);
	}

	/** The exact input and domain fingerprints that a predecessor used for this preset. */
	public record LegacyTerrainIdentity(ArtifactFingerprint inputFingerprint, IslandDomainFingerprint domainFingerprint) {
		public LegacyTerrainIdentity {
			Objects.requireNonNull(inputFingerprint);
			Objects.requireNonNull(domainFingerprint);
		}
	}

	/** Opens a saved world under its storage lock and migrates the supplied predecessor if it is the committed identity. */
	public static LandmassStore openCanonical(Path storeRoot, FluvialRepository.Identity expected, IslandDomainFingerprint expectedDomain,
		Consumer<String> warn, @Nullable LegacyTerrainIdentity predecessor) throws FluvialOverlayUnavailableException {
		return openCanonicalWithPredecessors(storeRoot, expected, expectedDomain, warn, predecessor == null ? Map.of()
			: Map.of(predecessor.inputFingerprint(), predecessor.domainFingerprint()));
	}

	/** The old input and corresponding domain must match one of the caller's exact historical projections. */
	public static LandmassStore openCanonicalWithPredecessors(Path storeRoot, FluvialRepository.Identity expected,
		IslandDomainFingerprint expectedDomain, Consumer<String> warn, Map<ArtifactFingerprint, IslandDomainFingerprint> predecessors)
		throws FluvialOverlayUnavailableException {
		return openStore(storeRoot, expected, Objects.requireNonNull(expectedDomain), null, warn, EntryAdmission.SHARED, Map.copyOf(predecessors));
	}

	/**
	 * The free-heap reading entry reads are admitted against, and the shared collection a refusal may ask for where no lock of the
	 * store or the runtime is held (opening, listing). In play it only waits for a collection of the game's own.
	 */
	record EntryAdmission(LongSupplier freeHeap, AdmissionCollector collector) {
		static final EntryAdmission SHARED = new EntryAdmission(AdmissionCollector::freeHeap, AdmissionCollector.shared());

		/** For opening a world, before anybody plays in it. */
		private EntryAdmission opening() {
			return new EntryAdmission(this.freeHeap, this.collector.outsidePlay());
		}
	}

	/**
	 * A read the session's free heap cannot admit even after the shared collection: a fact about this session, never damage.
	 * Opening maps it to {@link Reason#NOT_ENOUGH_MEMORY}.
	 */
	public static final class NotEnoughMemoryException extends IOException {
		private static final long serialVersionUID = 1L;
		private final long requiredBytes;

		NotEnoughMemoryException(MemoryRefusedException refused) {
			super(refused.getMessage() + ", also after the shared collection; nothing is damaged", refused);
			this.requiredBytes = refused.requiredBytes();
		}

		public long requiredBytes() {
			return this.requiredBytes;
		}
	}

	// A failed allocation says nothing about the bytes on disk. The solver's HeapRefusal
	// is package-private, so match its exact binary type, never an exception message.
	private static final String HEAP_REFUSAL = LandmassPreparation.class.getName() + "$HeapRefusal";

	private static @Nullable Throwable memoryCause(@Nullable Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof OutOfMemoryError || cause instanceof HeapReservations.Shortage
				|| cause instanceof MemoryRefusedException || cause instanceof NotEnoughMemoryException
				|| cause instanceof GeodesicOwnershipStore.MemoryRefusedException
				|| cause instanceof LandmassUnavailableException unavailable && unavailable.memoryRefusal()
				|| cause instanceof FluvialPreparationRefusedException refused && refused.kind() == FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY
				|| cause instanceof FluvialOverlayUnavailableException overlay && overlay.reason() == Reason.NOT_ENOUGH_MEMORY
				|| cause.getClass().getName().equals(HEAP_REFUSAL)) return cause;
		}
		return null;
	}

	/** Keep a read failure out of corruption, repair and replacement decisions. The original
	 * entry refusal must still reach the existing collection decision outside the store lock. */
	static void rethrowReadAbort(@Nullable Throwable failure) {
		Throwable cause = memoryCause(failure);
		if (cause == null) {
			for (Throwable interrupted = failure; interrupted != null; interrupted = interrupted.getCause()) {
				if (interrupted instanceof CancellationException cancelled) throw cancelled;
				if (interrupted instanceof InterruptedException || interrupted instanceof java.io.InterruptedIOException
					|| interrupted instanceof java.nio.channels.ClosedByInterruptException) {
					throw (CancellationException) new CancellationException("Landmass read interrupted").initCause(interrupted);
				}
			}
			return;
		}
		if (cause instanceof OutOfMemoryError exhausted) throw exhausted;
		if (cause instanceof RuntimeException refused) throw refused;
		if (cause instanceof NotEnoughMemoryException exhausted) {
			throw LandmassUnavailableException.memory(exhausted.getMessage(), exhausted.requiredBytes(), failure);
		}
		if (cause instanceof GeodesicOwnershipStore.MemoryRefusedException geometry) {
			throw LandmassUnavailableException.memory(geometry.getMessage(), geometry.requiredBytes(), failure);
		}
		if (cause instanceof FluvialPreparationRefusedException refused) {
			var original = refused.canonicalRefusal();
			if (original != null && original.memory() != null) {
				throw LandmassUnavailableException.memory(refused.getMessage(), original.memory().requiredBytes(), failure);
			}
			if (refused.memory() != null) {
				throw LandmassUnavailableException.memory(refused.getMessage(), Math.multiplyExact(refused.memory().requiredMiB(), 1L << 20), failure);
			}
		}
		throw LandmassUnavailableException.memory(cause.getMessage(), failure);
	}

	/** A session refusal can be typed even when the failing layer has no exact byte count. */
	public static boolean isMemoryFailure(@Nullable Throwable failure) {
		return memoryCause(failure) != null;
	}

	/** At a world or repository boundary, retain the full cause chain for the session refusal. */
	public static void checkOpenMemory(Throwable failure) throws FluvialOverlayUnavailableException {
		if (failure instanceof FluvialOverlayUnavailableException unavailable && unavailable.reason() == Reason.NOT_ENOUGH_MEMORY) throw unavailable;
		if (memoryCause(failure) != null) {
			throw new FluvialOverlayUnavailableException(Reason.NOT_ENOUGH_MEMORY,
				"Not enough memory to read the REALISTIC landscape in this session", failure);
		}
	}

	@FunctionalInterface
	private interface Read<T, X extends Exception> {
		T run() throws X;
	}

	// Review A M3 / B m7 at the store's own entry points that hold no lock: a refused entry read takes the shared collection once.
	private static <T, X extends Exception> T admitted(EntryAdmission admission, LongSupplier freeHeap, Read<T, X> read) throws X {
		try {
			return read.run();
		} catch (MemoryRefusedException refused) {
			if (admission.collector().reread(freeHeap, refused.requiredBytes()) < refused.requiredBytes()) throw refused;
			return read.run();
		}
	}

	private static FluvialOverlayUnavailableException notEnoughMemory(String where, MemoryRefusedException refused) {
		return new FluvialOverlayUnavailableException(Reason.NOT_ENOUGH_MEMORY, "the landscape in " + where + " cannot be opened in this session: "
			+ new NotEnoughMemoryException(refused).getMessage() + ". Give the game more memory or close other programs, then open the world again", refused);
	}

	private static LandmassStore openStore(Path storeRoot, @Nullable FluvialRepository.Identity expected, @Nullable IslandDomainFingerprint expectedDomain,
		@Nullable IntFunction<World> identities, Consumer<String> warn, EntryAdmission admission,
		Map<ArtifactFingerprint, IslandDomainFingerprint> predecessors)
		throws FluvialOverlayUnavailableException {
		return openStore(storeRoot, expected, expectedDomain, identities, warn, admission, predecessors, null);
	}

	private static LandmassStore openStore(Path storeRoot, @Nullable FluvialRepository.Identity expected, @Nullable IslandDomainFingerprint expectedDomain,
		@Nullable IntFunction<World> identities, Consumer<String> warn, EntryAdmission admission,
		Map<ArtifactFingerprint, IslandDomainFingerprint> predecessors, @Nullable SeedVectorProof vectors)
		throws FluvialOverlayUnavailableException {
		LandmassStore store;
		try {
			store = admitted(admission.opening(), admission.freeHeap(),
				() -> openOnce(storeRoot, expected, expectedDomain, identities, warn, admission, predecessors, vectors));
		} catch (MemoryRefusedException refused) {
			throw notEnoughMemory(storeRoot.toString(), refused);
		} catch (FluvialOverlayUnavailableException | RuntimeException | OutOfMemoryError failure) {
			checkOpenMemory(failure);
			throw failure;
		}
		for (Path leftover : store.leftovers) {
			warn.accept("An interrupted REALISTIC landmass write left " + leftover + "; it is not part of the landscape and is not used");
		}
		return store;
	}

	private static LandmassStore openOnce(Path storeRoot, @Nullable FluvialRepository.Identity expected, @Nullable IslandDomainFingerprint expectedDomain,
		@Nullable IntFunction<World> identities, Consumer<String> warn, EntryAdmission admission,
		Map<ArtifactFingerprint, IslandDomainFingerprint> predecessors, @Nullable SeedVectorProof vectors)
		throws FluvialOverlayUnavailableException {
		Path directory = directory(storeRoot);
		String where = storeRoot.toString();
		if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
			throw missingLayout(storeRoot);
		}
		Path recordFile = directory.resolve(WorldRecord.FILE_NAME);
		byte[] encoded;
		try {
			if (!Files.isRegularFile(recordFile, LinkOption.NOFOLLOW_LINKS)) {
				throw new NoSuchFileException(recordFile.toString());
			}
			if (Files.size(recordFile) > WorldRecord.MAXIMUM_BYTES) {
				throw new IOException("the world record is " + Files.size(recordFile) + " bytes long");
			}
			encoded = Files.readAllBytes(recordFile);
		} catch (IOException failure) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the landscape in " + where + " is damaged: its world record cannot be read ("
				+ failure.getMessage() + ")", failure);
		}
		WorldRecord world = WorldRecord.parse(encoded, where);
		if (identities != null) {
			World projection = identities.apply(world.prodAlgorithmVersion());
			if (projection == null) throw WorldRecord.unsupportedProducer(world.prodAlgorithmVersion(), where);
			FluvialRepository.Identity carried = projection.repository();
			requireSealedIdentity(world, carried, projection.transport(), where);
			var active = world.prodAlgorithmVersion() == StoredFormFiles.PROD_ALGORITHM_VERSION ? projection
				: identities.apply(StoredFormFiles.PROD_ALGORITHM_VERSION);
			if (active == null) throw WorldRecord.unsupportedProducer(StoredFormFiles.PROD_ALGORITHM_VERSION, where);
			LandmassStore store = construct(storeRoot, carried, world, warn, admission, active.repository(),
				StoredFormReaders.earlierWriters(world.prodAlgorithmVersion(), identities));
			store.requireWriterMark(where);
			store.requireCanonicalIdentityOnce(carried, Objects.requireNonNull(expectedDomain));
			store.recoverPendingCommits(where);
			store.verifySeeded(where, vectors);
			store.verifySealedCoverage(where);
			return store;
		}
		if (world.seal() != null) {
			throw new FluvialOverlayUnavailableException(Reason.BOUND_ELSEWHERE, "the sealed landscape in " + where + " requires the exact world transport identity");
		}
		Objects.requireNonNull(expected);
		var predecessorDomain = predecessors.get(world.inputFingerprint());
		if (predecessorDomain != null && !world.usesTerrainDirectory() && !world.inputFingerprint().equals(expected.inputFingerprint())) {
			var oldIdentity = new FluvialRepository.Identity(expected.seed(), world.inputFingerprint(), expected.settingsFingerprint(),
				expected.unitsPerNormalized(), expected.seaLevel());
			requireIdentity(world, oldIdentity, where);
			LandmassStore oldStore = construct(storeRoot, oldIdentity, world, warn, admission, oldIdentity, Map.of());
			oldStore.verifyTerrainPredecessor(predecessorDomain, where);
			world = oldStore.publishTerrainMigration(expected.inputFingerprint(), recordFile, where);
		}
		requireTerrainIdentity(world, expected, where);
		if (expectedDomain == null) requireSettingsIdentity(world, expected, where);
		LandmassStore store = construct(storeRoot, expected, world, warn, admission, expected, Map.of());
		WorldRecord current = store.dropStaleSeeds(where);
		if (current != world) store = construct(storeRoot, expected, current, warn, admission, expected, Map.of());
		if (expectedDomain != null) store.requireCanonicalIdentityOnce(expected, expectedDomain);
		store.recoverPendingCommits(where);
		store.verifySeeded(where, null);
		return store;
	}

	private static LandmassStore construct(Path storeRoot, FluvialRepository.Identity expected, WorldRecord world, Consumer<String> warn,
		EntryAdmission admission, FluvialRepository.Identity writer, Map<Integer, FluvialRepository.Identity> earlierWriters)
		throws FluvialOverlayUnavailableException {
		try {
			Path active = activeDirectory(storeRoot, world);
			if (!Files.isDirectory(active, LinkOption.NOFOLLOW_LINKS)) {
				throw new IOException("the active artifact directory is missing or invalid: " + active);
			}
			LandmassStore store = new LandmassStore(storeRoot, expected, world, HydrologyArtifactStore.at(active, LIMITS,
				HydrologyArtifactCodecs.production(), CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD), warn, admission, writer, earlierWriters);
			store.leftovers = store.findLeftovers();
			return store;
		} catch (IOException failure) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the landscape store " + storeRoot + " cannot be opened: " + failure.getMessage(), failure);
		}
	}

	// Validate committed work before retiring its directory. The ordinary stale lookup can delete files, so use read-only checks.
	private void verifyTerrainPredecessor(IslandDomainFingerprint domain, String where) throws FluvialOverlayUnavailableException {
		Set<String> named = new HashSet<>();
		int staleSeeds = 0;
		try {
			for (WorldRecord.Seeded seed : this.world.seeded()) {
				LandmassEntry entry = this.readTerrainEntry(seed.domainId(), domain);
				if (!entry.ready() || entry.origin() != LandmassEntry.Origin.SEEDED || entry.seededOrdinal() != named.size()
					|| !entry.hash().equals(seed.entryHash())) {
					throw corrupt(seed.domainId(), StoredLandmassException.Part.ENTRY, "the seeded entry differs from the world record", null);
				}
				named.add(seed.domainId());
				if (this.verifyTerrainArtifacts(entry)) staleSeeds++;
			}
			if (staleSeeds != 0 && staleSeeds != named.size()) {
				throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the landscape in " + where + " names seeded landmasses of different builds");
			}
			try (DirectoryStream<Path> files = Files.newDirectoryStream(this.directory, "*" + LandmassEntry.FILE_SUFFIX)) {
				for (Path file : files) {
					String name = file.getFileName().toString();
					String id = name.substring(0, name.length() - LandmassEntry.FILE_SUFFIX.length());
					if (!LandmassEntry.isDomainId(id) || named.contains(id)) continue;
					LandmassEntry entry = this.readTerrainEntry(id, domain);
					// Decision 19 can already have removed the record's references to old seeds.
					if (!this.verifyTerrainArtifacts(entry) && entry.origin() == LandmassEntry.Origin.SEEDED) {
						throw corrupt(id, StoredLandmassException.Part.ENTRY, "the entry says it was seeded, but the world record does not name it", null);
					}
				}
			}
		} catch (StoredLandmassException failure) {
			String detail = "the predecessor terrain of the landscape in " + where + " cannot be migrated: " + failure.detail();
			if (failure.reason() == StoredLandmassException.Reason.UNSUPPORTED_VERSION && failure.versionDirection() != null) {
				throw FluvialOverlayUnavailableException.unsupportedVersion(detail, failure.versionDirection());
			}
			Reason reason = switch (failure.reason()) {
				case UNSUPPORTED_VERSION -> Reason.UNSUPPORTED_VERSION;
				case BOUND_ELSEWHERE -> Reason.BOUND_ELSEWHERE;
				default -> Reason.CORRUPT;
			};
			throw new FluvialOverlayUnavailableException(reason, detail, failure);
		} catch (IOException failure) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the predecessor terrain of the landscape in " + where
				+ " cannot be read: " + failure.getMessage(), failure);
		}
	}

	private LandmassEntry readTerrainEntry(String id, IslandDomainFingerprint domain)
		throws IOException, StoredLandmassException, FluvialOverlayUnavailableException {
		directStoreFile(this.directory, LandmassEntry.fileName(id));
		LandmassEntry entry = this.readEntry(id);
		if (entry == null) {
			throw corrupt(id, StoredLandmassException.Part.ENTRY, "the entry is missing", null);
		}
		HydrologyDomainDescriptor descriptor = entry.descriptor();
		if (descriptor == null && entry.origin() == LandmassEntry.Origin.SEEDED) {
			throw FluvialOverlayUnavailableException.unsupportedVersion("the seeded landmass " + id
				+ " has a legacy identity without canonical metadata", VersionDirection.OLDER);
		}
		if (descriptor != null && !descriptor.presetFingerprint().equals(domain)) {
			throw FluvialOverlayUnavailableException.boundElsewhere("the predecessor landmass " + id
				+ " belongs to another terrain preset", BindingMismatch.Field.PRESET);
		}
		if (entry.ready() && (long) entry.lattice().width() * entry.lattice().height() > entry.nodeBudget()) {
			throw corrupt(id, StoredLandmassException.Part.ENTRY, "the prepared lattice exceeds its recorded node budget", null);
		}
		return entry;
	}

	/** Verifies the readable containers of a committed entry, returning whether its producer is stale. */
	private boolean verifyTerrainArtifacts(LandmassEntry entry) throws IOException, StoredLandmassException {
		if (!entry.ready()) return false;
		String id = entry.domainId();
		LandmassEntry.StoredFormRef stored = entry.storedForm();
		boolean stale = staleForm(entry) != null;
		StoredFormReader reader = stale && stored.raster().semanticVersion() == RasterContainer.SEMANTIC_VERSION
			&& stored.vectors().semanticVersion() == VectorsArtifactSerializer.SEMANTIC_VERSION ? null : this.reader(entry);
		Path raster = directStoreFile(this.directory, stored.raster().fileName());
		Path vectors = directStoreFile(this.directory, stored.vectors().fileName());
		protectArtifactVersion(id, raster, stored.raster(), StoredLandmassException.Part.RASTER);
		var index = this.requireArtifacts(entry, true);
		protectArtifactVersion(id, vectors, stored.vectors(), StoredLandmassException.Part.VECTORS);
		if (reader != null) {
			reader.open(this.artifacts, raster, index, entry, 1, HydrologyParallelism.direct());
		} else {
			// The normal producer reader can reject older channel arrays. Verify their shared container and binding.
			VectorsArtifactSerializer.Header payload;
			try {
				payload = this.artifacts.readRequired(stored.vectors(), VECTOR_IDENTITY);
			} catch (UnsupportedArtifactVersionException unsupported) {
				rethrowReadAbort(unsupported);
				throw unsupported(id, StoredLandmassException.Part.VECTORS, unsupported.layer(), unsupported.foundVersion(), unsupported.supportedVersion());
			}
			if (!id.equals(payload.domainId()) || !stored.raster().fingerprint().equals(payload.rasterFingerprint())) {
				throw new StoredLandmassException(id, StoredLandmassException.Reason.BOUND_ELSEWHERE, StoredLandmassException.Part.VECTORS,
					"the vectors belong to another landmass or raster", null);
			}
		}
		return stale;
	}

	private WorldRecord publishTerrainMigration(ArtifactFingerprint currentInput, Path recordFile, String where) throws FluvialOverlayUnavailableException {
		WorldRecord migrated = this.world.migrateTerrain(currentInput);
		Path active = activeDirectory(this.root, migrated);
		try {
			try {
				Files.createDirectory(active);
			} catch (FileAlreadyExistsException interrupted) {
				// An interrupted publish can leave the empty destination before the record selects it.
				if (!Files.isDirectory(active, LinkOption.NOFOLLOW_LINKS)) throw interrupted;
				try (DirectoryStream<Path> files = Files.newDirectoryStream(active)) {
					if (files.iterator().hasNext()) throw interrupted;
				}
			}
			writeWorldRecord(recordFile, migrated);
		} catch (IOException failure) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the terrain identity of the landscape in " + where
				+ " cannot be migrated: " + failure.getMessage(), failure);
		}
		LOGGER.info("The REALISTIC landscape in {} has a new terrain identity. Landmasses are computed again when needed. {}",
			where, "Already generated chunks keep their terrain and may meet the new terrain at a seam.");
		return migrated;
	}

	private static void writeWorldRecord(Path target, WorldRecord world) throws IOException {
		Path temporary = StoreFiles.stage(target.getParent(), WorldRecord.FILE_NAME, world.serialize(), null);
		try {
			StoreFiles.move(temporary, target);
		} catch (IOException | RuntimeException | Error failure) {
			StoreFiles.discard(temporary, failure);
			throw failure;
		}
		StoreFiles.force(target);
	}

	/**
	 * Decision 19: when every seeded entry the world record names was prepared by an older build, the record is replaced by one
	 * without them (same identity key), and each is logged. The entries are then stale explored files like any other. A record whose
	 * seeds come from different builds was not written by any build: damage.
	 */
	private WorldRecord dropStaleSeeds(String where) throws FluvialOverlayUnavailableException {
		List<WorldRecord.Seeded> named = this.world.seeded();
		List<String> stale = new ArrayList<>();
		for (int ordinal = 0; ordinal < named.size(); ordinal++) {
			String version = this.staleSeed(named.get(ordinal), ordinal);
			if (version != null) stale.add(named.get(ordinal).domainId() + " (" + version + ")");
		}
		if (stale.isEmpty()) return this.world;
		if (stale.size() != named.size()) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the landscape in " + where + " names seeded landmasses of different builds; "
				+ stale + " are older than the others");
		}
		WorldRecord rewritten = this.world.withoutSeeds();
		Path target = directory(this.root).resolve(WorldRecord.FILE_NAME);
		try {
			writeWorldRecord(target, rewritten);
		} catch (IOException failure) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the landscape in " + where + " cannot drop the seeded landmasses an older build prepared: "
				+ failure.getMessage(), failure);
		}
		for (String seed : stale) {
			LOGGER.info("The REALISTIC landmass {} was prepared in the editor by an older build and is not used: this world computes it from its own settings"
				+ " when it is first needed. {}", seed, STALE_SEAMS);
		}
		return rewritten;
	}

	// The older version of the seed the record names at this ordinal, or null: current, or damaged (reported by the checks that follow).
	private @Nullable String staleSeed(WorldRecord.Seeded seed, int ordinal) {
		try {
			LandmassEntry entry = this.readEntry(seed.domainId());
			if (entry == null || !entry.hash().equals(seed.entryHash()) || entry.origin() != LandmassEntry.Origin.SEEDED || entry.seededOrdinal() != ordinal) {
				return null;
			}
			return staleForm(entry);
		} catch (StoredLandmassException failure) {
			rethrowReadAbort(failure);
			return olderEntryFormat(failure) && trailerIs(this.directory.resolve(LandmassEntry.fileName(seed.domainId())), seed.entryHash()) ? failure.detail() : null;
		}
	}

	private static boolean trailerIs(Path file, ArtifactFingerprint hash) {
		try {
			byte[] bytes = Files.readAllBytes(file);
			return bytes.length >= ArtifactFingerprint.BYTE_LENGTH
				&& Arrays.equals(bytes, bytes.length - ArtifactFingerprint.BYTE_LENGTH, bytes.length, hash.bytes(), 0, ArtifactFingerprint.BYTE_LENGTH);
		} catch (IOException unreadable) {
			return false;
		}
	}

	/**
	 * Decision 19: why a READY entry is stale (its stored form, algorithm or container versions are older than this build's and none is
	 * newer), or null.
	 */
	static @Nullable String staleForm(LandmassEntry entry) {
		if (!entry.ready() || !entry.profile().equals(ComputationProfile.STANDARD)) return null;
		LandmassEntry.StoredFormRef stored = entry.storedForm();
		int raster = stored.raster().semanticVersion(), vectors = stored.vectors().semanticVersion();
		boolean reads = StoredFormReaders.reads(stored.storedFormVersion(), stored.prodAlgorithmVersion());
		boolean newer = raster > RasterContainer.SEMANTIC_VERSION || vectors > VectorsArtifactSerializer.SEMANTIC_VERSION
			|| !reads && StoredFormReaders.newer(stored.storedFormVersion(), stored.prodAlgorithmVersion());
		boolean older = raster < RasterContainer.SEMANTIC_VERSION || vectors < VectorsArtifactSerializer.SEMANTIC_VERSION || !reads;
		return older && !newer ? "stored form " + stored.storedFormVersion() + " of algorithm " + stored.prodAlgorithmVersion() + ", raster container " + raster
			+ ", vectors " + vectors : null;
	}

	// An entry file whose checksum holds and whose format an older build wrote.
	private static boolean olderEntryFormat(StoredLandmassException failure) {
		return failure.reason() == StoredLandmassException.Reason.UNSUPPORTED_VERSION && failure.part() == StoredLandmassException.Part.ENTRY
			&& failure.versionDirection() == VersionDirection.OLDER
			// An earlier FAST computation profile can still own generated terrain; refuse it without discarding the entry.
			&& !(failure.getCause() instanceof UnsupportedArtifactVersionException);
	}

	private static boolean staleRaster(RasterContainer.Header header) {
		return header.profile().equals(ComputationProfile.STANDARD)
			&& !StoredFormReaders.reads(header.storedFormVersion(), header.prodAlgorithmVersion())
			&& !StoredFormReaders.newer(header.storedFormVersion(), header.prodAlgorithmVersion());
	}

	/**
	 * Decision 19, under the landmass's lock: the files the stale entry names, when their names prove them that older computation of
	 * this landmass in this world, then the entry. The landmass is then absent (a raster of this build left beside it is found when
	 * the landmass is committed, under the name its computation gives it).
	 */
	private void discardStale(String id, @Nullable LandmassEntry entry, String version) throws IOException {
		if (entry != null && entry.ready()) {
			LandmassEntry.StoredFormRef stored = entry.storedForm();
			LandmassEntry.Lattice lattice = entry.lattice();
			ArtifactFingerprint raster = HydrologyArtifactFingerprints.raster(this.world.seed(), this.world.inputFingerprint(), this.world.settingsFingerprint(), id,
				stored.prodAlgorithmVersion(), stored.storedFormVersion(), lattice.originX(), lattice.originZ(), lattice.spacing(), lattice.width(), lattice.height(),
				stored.storedFormHash());
			if (raster.equals(stored.raster().fingerprint())) {
				if (stored.vectors().fingerprint().equals(HydrologyArtifactFingerprints.vectors(raster, stored.storedFormHash()))) {
					Files.deleteIfExists(this.repairPath(stored.vectors().fileName()));
				}
				Files.deleteIfExists(this.repairPath(stored.raster().fileName()));
			}
		}
		Files.deleteIfExists(this.repairPath(LandmassEntry.fileName(id)));
		this.recordScreenChange(id);
		this.refreshOrphans(id);
		this.staleDiscarded.increment();
		LOGGER.info("The stored REALISTIC landmass {} was computed by an older build ({}; this build writes stored form {} of algorithm {}); it is discarded"
			+ " and computed again when it is needed. {}", id, version, StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.PROD_ALGORITHM_VERSION, STALE_SEAMS);
	}

	/** Decision 19: stale landmasses this store discarded in this session. */
	public long staleDiscarded() {
		return this.staleDiscarded.sum();
	}

	/** Decision 19: landmasses with a raster of an older build, as the raster scan ({@link #orphans}) found them. */
	public int staleLandmasses() {
		return this.staleRasters.size();
	}

	private static FluvialOverlayUnavailableException missingLayout(Path root) {
		int older = 0, newer = 0;
		if (Files.isDirectory(root)) {
			try (DirectoryStream<Path> paths = Files.newDirectoryStream(root, "v*")) {
				for (Path path : paths) {
					if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue;
					try {
						int version = Integer.parseInt(path.getFileName().toString().substring(1));
						if (version > 0 && version < LAYOUT_VERSION) older = Math.max(older, version);
						if (version > LAYOUT_VERSION) newer = Math.max(newer, version);
					} catch (NumberFormatException ignored) {
					}
				}
			} catch (IOException failure) {
				return new FluvialOverlayUnavailableException(Reason.CORRUPT, "the landscape versions in " + root + " cannot be read", failure);
			}
		}
		int version = newer != 0 ? newer : older;
		return version == 0
			? new FluvialOverlayUnavailableException(Reason.CORRUPT, "the landscape folder " + root + " has no v" + LAYOUT_VERSION + " store")
			: FluvialOverlayUnavailableException.unsupportedVersion("the landscape in " + root + " uses store layout " + version
				+ " (this build reads " + LAYOUT_VERSION + ")", newer != 0 ? VersionDirection.NEWER : VersionDirection.OLDER);
	}

	private static void requireIdentity(WorldRecord world, FluvialRepository.Identity expected, String where) throws FluvialOverlayUnavailableException {
		requireTerrainIdentity(world, expected, where);
		requireSettingsIdentity(world, expected, where);
	}

	private static boolean matchesTransport(FluvialRepository.Identity expected, FluvialTransportIdentity transport) {
		return expected.seed() == transport.seed() && WorldFluvialBinding.DIMENSION_ID.equals(transport.dimension())
			&& expected.inputFingerprint().equals(transport.terrain()) && expected.settingsFingerprint().equals(transport.shaping())
			&& expected.unitsPerNormalized() == transport.unitsPerNormalized() && Double.compare(expected.seaLevel(), transport.seaLevel()) == 0;
	}

	private static void requireSealedIdentity(WorldRecord world, FluvialRepository.Identity expected, FluvialTransportIdentity expectedTransport,
		String where) throws FluvialOverlayUnavailableException {
		WorldRecord.Seal seal = world.seal();
		if (seal == null) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the landscape in " + where + " has no initialization seal");
		}
		requireIdentity(world, expected, where);
		FluvialTransportIdentities.requireMatch(seal.identity(), expectedTransport);
		if (!matchesTransport(expected, seal.identity())) {
			throw FluvialOverlayUnavailableException.boundElsewhere("The sealed terrain projection differs from the current generator",
				BindingMismatch.Field.PRESET);
		}
	}

	private static void requireTerrainIdentity(WorldRecord world, FluvialRepository.Identity expected, String where) throws FluvialOverlayUnavailableException {
		if (world.seed() != expected.seed()) {
			throw FluvialOverlayUnavailableException.boundElsewhere("the landscape in " + where + " was prepared for seed " + world.seed()
				+ ", but this world's seed is " + expected.seed(), new BindingMismatch.Seed(world.seed(), expected.seed()));
		}
		if (!WorldFluvialBinding.DIMENSION_ID.equals(world.dimension())) {
			throw FluvialOverlayUnavailableException.boundElsewhere("the landscape in " + where + " belongs to " + world.dimension(), BindingMismatch.Field.DIMENSION);
		}
		if (!world.inputFingerprint().equals(expected.inputFingerprint())) {
			throw FluvialOverlayUnavailableException.boundElsewhere("the landscape in " + where
				+ " was prepared for another terrain preset than the one this world generates with", BindingMismatch.Field.PRESET);
		}
	}

	private static void requireSettingsIdentity(WorldRecord world, FluvialRepository.Identity expected, String where) throws FluvialOverlayUnavailableException {
		if (!world.settingsFingerprint().equals(expected.settingsFingerprint())) {
			throw FluvialOverlayUnavailableException.boundElsewhere("the landscape in " + where
				+ " was prepared with other REALISTIC hydrology settings than this world's", BindingMismatch.Field.SETTINGS);
		}
	}

	/**
	 * Also guards factories that receive an already opened low-level store, such as an isolated benchmark. It holds no lock: an
	 * entry read refused for heap takes the shared collection once, and a lasting shortage is {@link Reason#NOT_ENOUGH_MEMORY}.
	 */
	public void requireCanonicalIdentity(FluvialRepository.Identity expected, IslandDomainFingerprint expectedDomain) throws FluvialOverlayUnavailableException {
		try {
			admitted(this.admission.opening(), this.entryReadHeap, () -> {
				this.requireCanonicalIdentityOnce(expected, expectedDomain);
				return null;
			});
		} catch (MemoryRefusedException refused) {
			throw notEnoughMemory(this.root.toString(), refused);
		} catch (FluvialOverlayUnavailableException | RuntimeException | OutOfMemoryError failure) {
			checkOpenMemory(failure);
			throw failure;
		}
	}

	private void requireCanonicalIdentityOnce(FluvialRepository.Identity expected, IslandDomainFingerprint expectedDomain) throws FluvialOverlayUnavailableException {
		String where = this.root.toString();
		requireTerrainIdentity(this.world, expected, where);
		List<WorldRecord.Seeded> named = this.world.seeded();
		Map<String, Slot> canonical = new LinkedHashMap<>();
		for (int ordinal = 0; ordinal < named.size(); ordinal++) {
			WorldRecord.Seeded seed = named.get(ordinal);
			try {
				LandmassEntry entry = this.readNamedEntry(seed.domainId());
				if (entry == null || !entry.hash().equals(seed.entryHash()) || entry.origin() != LandmassEntry.Origin.SEEDED
					|| entry.seededOrdinal() != ordinal || !entry.ready()) {
					throw corrupt(seed.domainId(), StoredLandmassException.Part.ENTRY, "the seeded entry differs from the world record", null);
				}
				HydrologyDomainDescriptor descriptor = entry.descriptor();
				if (descriptor == null) {
					throw FluvialOverlayUnavailableException.unsupportedVersion("the seeded landmass " + entry.domainId()
						+ " has a legacy identity without canonical metadata", VersionDirection.OLDER);
				}
				if (!descriptor.presetFingerprint().equals(expectedDomain)) {
					throw FluvialOverlayUnavailableException.boundElsewhere("the seeded canonical landmass belongs to another terrain preset", BindingMismatch.Field.PRESET);
				}
				if ((long) entry.lattice().width() * entry.lattice().height() > entry.nodeBudget()) {
					throw corrupt(entry.domainId(), StoredLandmassException.Part.ENTRY, "the prepared lattice exceeds its recorded node budget", null);
				}
				canonical.put(entry.domainId(), new Slot(entry, null, 0));
			} catch (StoredLandmassException failure) {
				if (failure.reason() == StoredLandmassException.Reason.UNSUPPORTED_VERSION) {
					throw FluvialOverlayUnavailableException.unsupportedVersion(failure.detail(), failure.versionDirection());
				}
				throw new FluvialOverlayUnavailableException(failure.reason() == StoredLandmassException.Reason.BOUND_ELSEWHERE ? Reason.BOUND_ELSEWHERE : Reason.CORRUPT,
					"the canonical seeded landmass " + seed.domainId() + " cannot be used: " + failure.detail(), failure);
			}
		}
		requireSettingsIdentity(this.world, expected, where);
		this.seededSlots = Map.copyOf(canonical);
	}

	private void verifySeeded(String where, @Nullable SeedVectorProof vectors) throws FluvialOverlayUnavailableException {
		List<LandmassEntry> verified = new ArrayList<>();
		Map<String, Slot> slots = new LinkedHashMap<>();
		List<WorldRecord.Seeded> named = this.world.seeded();
		for (int ordinal = 0; ordinal < named.size(); ordinal++) {
			WorldRecord.Seeded expected = named.get(ordinal);
			String id = expected.domainId();
			try {
				LandmassEntry entry = this.readNamedEntry(id);
				if (entry == null) {
					throw corrupt(id, StoredLandmassException.Part.ENTRY, "the entry the world record names is missing", null);
				}
				if (!entry.hash().equals(expected.entryHash()) || entry.origin() != LandmassEntry.Origin.SEEDED || entry.seededOrdinal() != ordinal || !entry.ready()) {
					throw corrupt(id, StoredLandmassException.Part.ENTRY, "the entry is not the one the world record names", null);
				}
				StoredFormReader reader = this.reader(entry);
				RasterContainer.VerifiedIndex index = this.requireArtifacts(entry, true);
				if (vectors == null) reader.open(this.artifacts, this.rasterPath(entry), index, entry, 1, HydrologyParallelism.direct());
				else vectors.verify(reader, this.artifacts, this.rasterPath(entry), index, entry);
				verified.add(entry);
				slots.put(id, new Slot(entry, null, 0));
			} catch (StoredLandmassException failure) {
				String detail = "the seeded landmass " + id + " of the landscape in " + where + " cannot be used: " + failure.detail();
				throw switch (failure.reason()) {
					case UNSUPPORTED_VERSION -> failure.versionDirection() != null
						? FluvialOverlayUnavailableException.unsupportedVersion(detail, failure.versionDirection())
						: new FluvialOverlayUnavailableException(Reason.UNSUPPORTED_VERSION, detail, failure);
					case BOUND_ELSEWHERE -> new FluvialOverlayUnavailableException(Reason.BOUND_ELSEWHERE, detail, failure);
					default -> new FluvialOverlayUnavailableException(Reason.CORRUPT, detail, failure);
				};
			}
		}
		this.seededSlots = Map.copyOf(slots);
		this.seeded = List.copyOf(verified);
	}

	private @Nullable LandmassEntry readNamedEntry(String id) throws StoredLandmassException {
		synchronized (this.lock(id)) {
			Slot cached = this.seededSlots.get(id);
			return cached == null ? this.readEntry(id) : cached.entry();
		}
	}

	public Path root() {
		return this.root;
	}

	/**
	 * Review B m7: an entry read would leave less free heap than its bytes and their decoded arrays need. A fact about this
	 * session, never damage: the caller may take the shared collection outside the store's locks and read again.
	 */
	public static final class MemoryRefusedException extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final long requiredBytes;

		MemoryRefusedException(String domainId, long requiredBytes, long availableBytes) {
			super("Reading the entry of landmass " + domainId + " needs " + requiredBytes + " heap bytes; " + availableBytes + " available");
			this.requiredBytes = requiredBytes;
		}

		public long requiredBytes() {
			return this.requiredBytes;
		}
	}

	/** Test hook: the free-heap reading entry reads are admitted against. */
	public void entryReadHeap(LongSupplier freeHeap) {
		this.entryReadHeap = Objects.requireNonNull(freeHeap);
	}

	// The encoded bytes, their decoded masks (at most as large again) and a fixed workspace.
	private void admitEntryRead(String id, long size) {
		long required = 3L * size + (16L << 20), available = Math.max(0L, this.entryReadHeap.getAsLong());
		if (required > available) throw new MemoryRefusedException(id, required, available);
	}

	public Path directory() {
		return this.directory;
	}

	public WorldRecord world() {
		return this.world;
	}

	public FluvialRepository.Identity identity() {
		return this.identity;
	}

	/**
	 * The index of the land geometry of this world, for the one source that publishes into it. The caller closes it.
	 *
	 * @param freeHeap the heap in bytes a read may take; asked on every read, on the thread that reads
	 */
	public GeodesicOwnershipStore geometryStore(IslandDomainFingerprint presetFingerprint, LongSupplier freeHeap) throws IOException {
		var artifacts = HydrologyArtifactStore.at(this.directory, LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD);
		// Geometry is on the disk long before its landmass, which may still be refused. A page may be written again without any new landmass.
		return GeodesicOwnershipStore.checkpointed(artifacts, this.world.identityKey(), this.identity.seed(), presetFingerprint, freeHeap,
			() -> this.markNewerProducer(StoredFormFiles.PROD_ALGORITHM_VERSION));
	}

	/** The seeded entries in the order they decide ownership, all READY and verified. */
	public List<LandmassEntry> seeded() {
		return this.seeded;
	}

	/** The immutable seed index verified at open. Every other committed entry is explored. */
	public Set<String> seededIds() {
		return this.seededSlots.keySet();
	}

	/** The temporary files found when the store was opened. They are never used and never removed. */
	public List<Path> leftovers() {
		return this.leftovers;
	}

	void probe(Probe probe) {
		this.probe = Objects.requireNonNull(probe);
	}

	void repairProbe(RepairProbe probe) {
		this.repairProbe = Objects.requireNonNull(probe);
	}

	/** A bounded-step cursor for the explored entry files. The caller owns it and runs it off the server thread. */
	public final class ScreenScan implements AutoCloseable {
		private final DirectoryStream<Path> stream;
		private final Iterator<Path> files;
		private final Set<String> seededIds = new HashSet<>();
		private @Nullable String pending;

		private ScreenScan() throws IOException {
			for (LandmassEntry entry : LandmassStore.this.seeded) this.seededIds.add(entry.domainId());
			this.stream = Files.newDirectoryStream(LandmassStore.this.directory);
			this.files = this.stream.iterator();
		}

		/** Examines one directory item. A read refused for heap can be retried at the same item. */
		public boolean step(Consumer<ScreenEntry> accept) throws IOException {
			String id = this.pending;
			if (id == null) {
				try {
					if (!this.files.hasNext()) return false;
					String name = this.files.next().getFileName().toString();
					if (!name.endsWith(LandmassEntry.FILE_SUFFIX)) return true;
					id = name.substring(0, name.length() - LandmassEntry.FILE_SUFFIX.length());
				} catch (DirectoryIteratorException failure) {
					throw failure.getCause();
				}
				if (!LandmassEntry.isDomainId(id) || this.seededIds.contains(id)) return true;
				this.pending = id;
			}
			ScreenEntry found = LandmassStore.this.screenEntry(id);
			this.pending = null;
			if (found != null) accept.accept(found);
			return true;
		}

		@Override
		public void close() throws IOException {
			this.stream.close();
		}
	}

	public ScreenScan screenScan() throws IOException {
		return new ScreenScan();
	}

	/** Capture before opening a historical scan to include commits made during and after that scan. */
	public long screenRevision() {
		synchronized (this.screenChanges) {
			return this.screenRevision;
		}
	}

	/** Snapshot at most {@code limit} changed IDs. A cursor older than the retained history must rescan the directory. */
	public ScreenChanges screenChanges(long afterRevision, int limit) {
		if (limit < 1) throw new IllegalArgumentException("A screen changes batch must have a positive limit");
		synchronized (this.screenChanges) {
			long revision = this.screenRevision;
			if (afterRevision < Math.max(0L, revision - SCREEN_CHANGE_HISTORY) || afterRevision > revision) {
				return new ScreenChanges(revision, List.of(), true);
			}
			int size = (int) Math.min(limit, revision - afterRevision);
			List<String> ids = new ArrayList<>(size);
			for (int offset = 0; offset < size; offset++) {
				ids.add(this.screenChanges[(int) (afterRevision + offset) & (SCREEN_CHANGE_HISTORY - 1)]);
			}
			return new ScreenChanges(afterRevision + size, List.copyOf(ids), false);
		}
	}

	private void recordScreenChange(String id) {
		synchronized (this.screenChanges) {
			this.screenChanges[(int) this.screenRevision & (SCREEN_CHANGE_HISTORY - 1)] = id;
			this.screenRevision++;
		}
	}

	/** Classifies a resident slot without reading from disk or warming the runtime cache. */
	public @Nullable ScreenEntry screenCachedEntry(String id) {
		Slot cached = this.cachedSlot(id);
		return cached == null ? null : this.screenEntry(id, cached.entry(), cached.failure());
	}

	/** Reads one named entry passively, without opening its artifacts or changing the runtime cache. */
	public @Nullable ScreenEntry screenEntry(String id) {
		requireId(id);
		ScreenEntry cached = this.screenCachedEntry(id);
		if (cached != null) return cached;
		try {
			LandmassEntry entry = this.readEntry(id, LinkOption.NOFOLLOW_LINKS);
			if (entry == null) return null;
			if (entry.origin() == LandmassEntry.Origin.SEEDED) {
				throw corrupt(id, StoredLandmassException.Part.ENTRY, "the entry says it was seeded, but the world record does not name it", null);
			}
			this.requireExploration(id);
			this.requireCommittedReceipt(entry);
			return this.screenEntry(id, entry, null);
		} catch (StoredLandmassException failure) {
			return this.screenEntry(id, null, failure);
		}
	}

	/** Reads vectors for the named current READY entry. Returns null if the entry is unavailable or its hash has changed. */
	public @Nullable ChannelVectors readScreenVectors(String id, ArtifactFingerprint expectedEntryHash) throws IOException, StoredLandmassException {
		ScreenEntry found = this.screenEntry(id);
		if (found == null || found.state() != ScreenEntryState.CURRENT) return null;
		LandmassEntry entry = found.entry();
		if (entry == null || !entry.ready() || !entry.hash().equals(expectedEntryHash)) return null;
		if (!entry.identityKey().equals(this.world.identityKey()) || entry.descriptor() != null && entry.descriptor().seed() != this.world.seed()) {
			throw new StoredLandmassException(id, StoredLandmassException.Reason.BOUND_ELSEWHERE, StoredLandmassException.Part.ENTRY,
				"the entry belongs to another world, seed, preset or settings", null);
		}
		LandmassEntry.StoredFormRef stored = entry.storedForm();
		RasterContainer.VerifiedIndex index = this.requireArtifacts(entry, false);
		return StoredFormFiles.readVectors(this.artifacts, stored.raster(), stored.vectors(), index.header());
	}

	private ScreenEntry screenEntry(String id, @Nullable LandmassEntry entry, @Nullable StoredLandmassException failure) {
		if (failure != null) {
			rethrowReadAbort(failure);
			ScreenEntryState state = olderEntryFormat(failure) ? ScreenEntryState.STALE
				: failure.reason() == StoredLandmassException.Reason.CORRUPT ? ScreenEntryState.DAMAGED : ScreenEntryState.UNAVAILABLE;
			return new ScreenEntry(id, entry, state);
		}
		if (entry != null && entry.ready()) {
			if (staleForm(entry) != null) return new ScreenEntry(id, entry, ScreenEntryState.STALE);
			try {
				this.reader(entry); // Only checks versions and chooses a codec.
			} catch (StoredLandmassException unsupported) {
				return new ScreenEntry(id, entry, ScreenEntryState.UNAVAILABLE);
			}
		}
		return new ScreenEntry(id, entry, ScreenEntryState.CURRENT);
	}

	/** Whether the store has an entry file of this landmass now. The file is not read, so it can be a damaged one. */
	public boolean hasEntry(String domainId) {
		requireId(domainId);
		return Files.exists(this.directory.resolve(LandmassEntry.fileName(domainId)));
	}

	/**
	 * What the store holds of a landmass. The entry is checked on a cache miss. ABSENT and ORPHANED change when the
	 * landmass is committed or adopted. The first lookup that finds no entry reads the header of every raster in the store
	 * once, to know the orphans ({@link #orphans} does the same ahead
	 * of time).
	 */
	public Lookup lookup(String domainId) throws IOException {
		requireId(domainId);
		Slot slot = this.cachedSlot(domainId);
		if (slot != null) {
			return slot.lookup();
		}
		// An entry read refused for heap takes the shared collection once, after the landmass's lock is released.
		return admitted(this.admission, this.entryReadHeap, () -> {
			synchronized (this.lock(domainId)) {
				return this.lookupLocked(domainId);
			}
		});
	}

	private void verifySealedCoverage(String where) throws FluvialOverlayUnavailableException {
		Set<String> imported = new HashSet<>();
		for (var entry : this.world.seeded()) imported.add(entry.domainId());
		Set<String> explored = new HashSet<>();
		Path coverage = LandmassCommitReceipt.directory(this.directory);
		try {
			if (Files.exists(coverage, LinkOption.NOFOLLOW_LINKS)) {
				if (!Files.isDirectory(coverage, LinkOption.NOFOLLOW_LINKS)) throw new IOException("invalid committed coverage directory");
				try (var paths = Files.newDirectoryStream(coverage, "*" + LandmassCommitReceipt.FILE_SUFFIX)) {
					for (var path : paths) {
						String name = path.getFileName().toString();
						String id = name.substring(0, name.length() - LandmassCommitReceipt.FILE_SUFFIX.length());
						if (!LandmassEntry.isDomainId(id) || imported.contains(id) || !explored.add(id)
							|| !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
							|| !Files.isRegularFile(this.directory.resolve(LandmassEntry.fileName(id)), LinkOption.NOFOLLOW_LINKS)) {
							throw new IOException("a committed coverage receipt has no unique explored entry: " + name);
						}
						var receipt = LandmassCommitReceipt.read(this.directory, id, this.world.identityKey());
						if (receipt == null) throw new IOException("a committed coverage receipt disappeared: " + name);
						for (var reference : receipt.geometry()) {
							String geometry = reference.key().fileName();
							var attributes = Files.readAttributes(this.directory.resolve(geometry), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
							if (!attributes.isRegularFile() || attributes.size() != ArtifactStreams.HEADER_BYTES + (long) reference.encodedBytes()) {
								throw new IOException("committed explored geometry is not intact: " + geometry);
							}
						}
					}
				}
			}
			int restored = 0;
			try (var paths = Files.newDirectoryStream(this.directory, "*" + LandmassEntry.FILE_SUFFIX)) {
				for (var path : paths) {
					String name = path.getFileName().toString();
					String id = name.substring(0, name.length() - LandmassEntry.FILE_SUFFIX.length());
					if (imported.contains(id) || explored.contains(id)) continue;
					if (!LandmassEntry.isDomainId(id)) throw new IOException("invalid landmass entry name: " + name);
					if (this.hasPendingCommit(id) || LandmassCommitReceipt.read(this.directory, id, this.world.identityKey()) != null) continue;
					// Older writers could stop after renaming a refusal. Only it proves its entire (empty) coverage.
					this.requireExploration(id);
					var entry = this.readEntry(id);
					if (entry == null || entry.origin() != LandmassEntry.Origin.EXPLORED || entry.status() != LandmassEntry.Status.LEGACY_RIVERS) {
						throw new IOException("an explored landmass has no committed coverage receipt: " + name);
					}
					StoreFiles.force(path);
					LandmassCommitReceipt.of(entry, List.of()).publish(this.directory);
					restored++;
				}
			}
			if (restored > 0) this.warn.accept("Restored missing coverage receipts for " + restored + " REALISTIC landmass refusals in " + where);
		} catch (StoredLandmassException invalid) {
			throw recoveryFailure(where, invalid);
		} catch (IOException failure) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the landscape in " + where + " has incomplete committed coverage: "
				+ failure.getMessage(), failure);
		}
	}

	/** Read the actual committed metadata for a snapshot instead of using a cached lookup. */
	public @Nullable LandmassEntry readForExport(String id) throws IOException {
		requireId(id);
		return admitted(this.admission, this.entryReadHeap, () -> {
			synchronized (this.lock(id)) {
				try {
					var entry = this.readEntry(id);
					if (entry != null && entry.ready()) {
						this.reader(entry);
						this.readRills(entry);
					}
					return entry;
				} catch (StoredLandmassException invalid) {
					throw new IOException(invalid.getMessage(), invalid);
				}
			}
		});
	}

	private Lookup lookupLocked(String id) throws IOException {
		Slot slot = this.slotLocked(id);
		if (slot != null) {
			return slot.lookup();
		}
		if (this.world.seal() != null && this.hasPendingCommit(id)) return Lookup.ABSENT;
		List<Orphan> found = this.orphanTable().get(id);
		if (found != null) {
			for (Orphan orphan : found) {
				if (!orphan.profile().supported()) {
					return new Slot(null, incompatibleProfile(id, StoredLandmassException.Part.RASTER, orphan.profile()), 0).lookup();
				}
			}
		}
		if (this.world.seal() != null && (LandmassCommitReceipt.read(this.directory, id, this.world.identityKey()) != null
			|| found != null && !found.isEmpty())) {
			// The entry and its receipt can arrive between the first read and the artifact scan.
			Slot published = this.slotLocked(id);
			if (published != null) return published.lookup();
			if (this.hasPendingCommit(id)) return Lookup.ABSENT;
			return new Slot(null, corrupt(id, StoredLandmassException.Part.ENTRY,
				"committed coverage or a published artifact exists without its complete sealed entry", null), 0).lookup();
		}
		return found == null || found.isEmpty() ? Lookup.ABSENT : new Lookup(State.ORPHANED, null, List.copyOf(found), null);
	}

	private @Nullable Slot cachedSlot(String id) {
		Slot seeded = this.seededSlots.get(id);
		if (seeded != null) return seeded;
		synchronized (this.hotEntries) {
			return this.hotEntries.get(id);
		}
	}

	// Insertion order gives bounded eviction without modifying the cache on a passive screen read.
	private void cacheSlot(String id, @Nullable Slot slot) {
		synchronized (this.hotEntries) {
			Slot replaced = this.hotEntries.remove(id);
			if (replaced != null) this.hotEntryBytes -= replaced.retainedBytes();
			if (slot == null || slot.retainedBytes() > HOT_ENTRY_BYTES) return;
			this.hotEntries.put(id, slot);
			this.hotEntryBytes += slot.retainedBytes();
			while (this.hotEntries.size() > HOT_ENTRIES || this.hotEntryBytes > HOT_ENTRY_BYTES) {
				this.hotEntryBytes -= this.hotEntries.pollFirstEntry().getValue().retainedBytes();
			}
		}
	}

	// Uses the verified hot slot, or rechecks the entry on disk; null when it has no entry file.
	private @Nullable Slot slotLocked(String id) throws IOException {
		Slot slot = this.cachedSlot(id);
		if (slot == null) {
			try {
				slot = this.readEntrySlot(id);
				if (slot != null) {
					LandmassEntry entry = slot.entry();
					if (this.world.seal() == null) {
						String stale = staleForm(entry);
						if (stale != null) {
							this.discardStale(id, entry, stale);
							return null;
						}
					} else if (entry.ready()) {
						this.reader(entry);
					}
					if (entry.origin() == LandmassEntry.Origin.SEEDED) {
						throw corrupt(id, StoredLandmassException.Part.ENTRY, "the entry says it was seeded, but the world record does not name it", null);
					}
					this.requireExploration(id);
					this.requireCommittedReceipt(entry);
				}
			} catch (StoredLandmassException failure) {
				rethrowReadAbort(failure);
				if (this.world.seal() == null && olderEntryFormat(failure)) {
					this.discardStale(id, null, failure.detail());
					return null;
				}
				// An entry and the sealed coverage receipt are published separately. A reader does not join the writer.
				if (this.world.seal() != null && failure.reason() == StoredLandmassException.Reason.CORRUPT && this.hasPendingCommit(id)) {
					return null;
				}
				slot = new Slot(null, failure, 0);
			}
			if (slot != null) {
				this.cacheSlot(id, slot);
			}
		}
		return slot;
	}

	private void requireCommittedReceipt(LandmassEntry entry) throws StoredLandmassException {
		if (this.world.seal() == null) return;
		String id = entry.domainId();
		try {
			var receipt = LandmassCommitReceipt.read(this.directory, id, this.world.identityKey());
			if (receipt == null) throw new IOException("the committed coverage receipt is missing");
			receipt.requireEntry(entry);
		} catch (IOException invalid) {
			throw corrupt(id, StoredLandmassException.Part.ENTRY, invalid.getMessage(), invalid);
		}
	}

	/**
	 * The explored landmasses of this world, by id, each as its own entry file says: the entry with its coarse land, or why it cannot
	 * be used. For a later session to rebuild which coarse nodes belong to which landmass without locating them again. It costs one
	 * listing of the directory and one read of each entry not read before (a few hundred bytes and its coarse land); no raster is
	 * read. The entry files are the authority, and only a bounded set of recently read entries stays in the store's cache.
	 * Seeded landmasses are {@link #seeded}; temporary files and rasters without an entry are not listed.
	 */
	public List<Listed> explored() throws IOException {
		try {
			return admitted(this.admission, this.entryReadHeap, this::exploredOnce);
		} catch (MemoryRefusedException refused) {
			throw new NotEnoughMemoryException(refused);
		}
	}

	private List<Listed> exploredOnce() throws IOException {
		Set<String> seededIds = new HashSet<>();
		for (WorldRecord.Seeded seeded : this.world.seeded()) {
			seededIds.add(seeded.domainId());
		}
		List<Listed> listed = new ArrayList<>();
		try (DirectoryStream<Path> files = Files.newDirectoryStream(this.directory, "*" + LandmassEntry.FILE_SUFFIX)) {
			for (Path file : files) {
				String name = file.getFileName().toString();
				String id = name.substring(0, name.length() - LandmassEntry.FILE_SUFFIX.length());
				if (!LandmassEntry.isDomainId(id) || seededIds.contains(id)) {
					continue;
				}
				Slot slot;
				synchronized (this.lock(id)) {
					slot = this.slotLocked(id);
				}
				if (slot != null) {
					listed.add(new Listed(id, slot.entry(), slot.failure()));
				}
			}
		}
		listed.sort(java.util.Comparator.comparing(Listed::domainId));
		return List.copyOf(listed);
	}

	/**
	 * Builds the read layer of a READY landmass. Index-only: the raster's lead is read and compared with the hash in the entry, the
	 * vectors and any companion are read whole; no tile is read. The cost is the same the first time and after the caller dropped an earlier
	 * {@link Opened}, and does not grow with the raster.
	 *
	 * @throws StoredLandmassException the landmass cannot be used; no other landmass is affected
	 */
	public Opened open(LandmassEntry entry, int cacheTiles) throws StoredLandmassException {
		return this.open(entry, cacheTiles, HydrologyParallelism.direct());
	}

	/** The same with workers, which only shorten the wait. */
	public Opened open(LandmassEntry entry, int cacheTiles, HydrologyParallelism workers) throws StoredLandmassException {
		this.requireEntryIdentity(entry);
		StoredFormReader reader = this.reader(entry);
		RasterContainer.VerifiedIndex index = this.requireArtifacts(entry, false);
		RillPlan rills = this.readRills(entry);
		return new Opened(entry, reader.open(this.artifacts, this.rasterPath(entry), index, entry, cacheTiles, workers).withRills(rills));
	}

	/** Reads the committed companion. Entries without a reference have no authored rills. */
	public RillPlan readRills(LandmassEntry entry) throws StoredLandmassException {
		this.requireEntryIdentity(entry);
		ArtifactKey key = entry.rills();
		if (key == null) return RillPlan.EMPTY;
		try {
			directStoreFile(this.directory, key.fileName());
			return RillPlanArtifact.forLandmass(key, entry.domainId(), entry.storedForm().storedFormHash(), entry.ownedBox()).readFrom(this.artifacts);
		} catch (UnsupportedArtifactVersionException version) {
			rethrowReadAbort(version);
			throw unsupported(entry.domainId(), StoredLandmassException.Part.RILLS, version.layer(), version.foundVersion(), version.supportedVersion());
		} catch (IOException failure) {
			throw corrupt(entry.domainId(), StoredLandmassException.Part.RILLS, failure.getMessage(), failure);
		}
	}

	private void requireEntryIdentity(LandmassEntry entry) throws StoredLandmassException {
		if (!entry.identityKey().equals(this.world.identityKey()) || entry.descriptor() != null && entry.descriptor().seed() != this.world.seed()) {
			throw new StoredLandmassException(entry.domainId(), StoredLandmassException.Reason.BOUND_ELSEWHERE, StoredLandmassException.Part.ENTRY,
				"the entry belongs to another world, seed, preset or settings", null);
		}
	}

	/** {@link #commit(PreparedLandmass, HydrologyParallelism, BooleanSupplier)} on the calling thread alone, never cancelled. */
	public Committed commit(PreparedLandmass prepared) throws IOException, StoredLandmassException {
		return this.commit(prepared, HydrologyParallelism.direct(), () -> false);
	}

	/**
	 * Stores an explored landmass durably, in the order the class comment gives, and returns its entry once the entry is committed and
	 * in the store's index. Committing the same landmass again returns the entry it has.
	 *
	 * @param parallelism packs the raster's tiles and the vectors' pages and checks both; the files do not depend on it
	 * @throws IOException the files could not be written or did not read back; nothing was committed, and what was written is
	 * found again by the next attempt
	 * @throws StoredLandmassException the store holds this landmass in another form: a damaged entry, an entry of another stored
	 * form, or a raster under another key
	 */
	public Committed commit(PreparedLandmass prepared, HydrologyParallelism parallelism, BooleanSupplier cancelled) throws IOException, StoredLandmassException {
		return this.commit(prepared, List.of(), parallelism, cancelled);
	}

	/** Stores READY facts with the geometry that the producer published before the handoff. */
	public Committed commit(PreparedLandmass prepared, List<ArtifactKey> geometry, HydrologyParallelism parallelism,
		BooleanSupplier cancelled) throws IOException, StoredLandmassException {
		PreparedLandmass.Details details = prepared.details();
		String id = details.domainId();
		this.requireExploration(id);
		this.requireDescriptorSeed(details.descriptor());
		StoredForm form = prepared.stored();
		StoredForm.Header header = form.header;
		if (header.seaLevel != this.identity.seaLevel()) {
			throw new IllegalArgumentException("The landmass was solved for sea level " + header.seaLevel + ", this world's is " + this.identity.seaLevel());
		}
		if (header.version != StoredFormFiles.STORED_FORM_VERSION) {
			throw new IllegalArgumentException("This build writes stored form " + StoredFormFiles.STORED_FORM_VERSION + ", not " + header.version);
		}
		LandmassEntry.Lattice lattice = lattice(header);
		StoredFormFiles.Written keys = StoredFormFiles.keys(this.writer.seed(), this.writer.inputFingerprint(), this.writer.settingsFingerprint(), id, header,
			prepared.storedFormHash(), prepared.profile());
		ArtifactKey rills = prepared.rills() == null ? null : RillPlanArtifact.key(id, prepared.storedFormHash(), prepared.rills());
		StoredFormReader reader = StoredFormReaders.require(id, header.version, StoredFormFiles.PROD_ALGORITHM_VERSION);
		List<WorldFluvialManifestV4.EnvelopeRef> coverage;
		if (this.world.seal() != null) {
			if (geometry.isEmpty()) throw new IOException("Sealed READY landmass is missing committed geometry: " + id);
			var proofs = new ArrayList<WorldFluvialManifestV4.EnvelopeRef>();
			for (var key : new LinkedHashSet<>(geometry)) {
				if (key.kind() != ArtifactKind.DOMAIN || key.semanticVersion() != GeodesicOwnershipCodec.SEMANTIC_VERSION) {
					throw new IOException("Invalid committed geometry reference for " + id);
				}
				proofs.add(WorldFluvialManifestV4.EnvelopeRef.of(this.artifacts.verifyRequired(key, null)));
			}
			coverage = List.copyOf(proofs);
		} else {
			coverage = List.of();
		}
		Probe probe = this.probe;
		return this.withPublicationLock(id, () -> {
			Lookup current = this.lookupLocked(id);
			if (current.state() == State.DAMAGED) {
				throw current.failure();
			}
			if (current.state() == State.COMMITTED) {
				LandmassEntry existing = current.entry();
				if (existing.ready()) {
					boolean sameRaster = existing.storedForm().raster().equals(keys.raster());
					boolean sameProfile = existing.profile().equals(prepared.profile());
					// A race across profiles keeps the winner's companion with its raster. A same-profile retry must name the same companion.
					if ((sameRaster || details.descriptor() != null || !sameProfile) && (!sameProfile || Objects.equals(existing.rills(), rills))) {
						this.requireSameIdentity(existing, details.coarseLand(), details.descriptor());
						if (sameRaster && sameProfile) {
							this.requireArtifacts(existing, false);
							this.readRills(existing);
						} else {
							this.verifyReadyContent(existing, this.rasterPath(existing));
						}
						return new Committed(existing, false, false, false, null);
					}
				}
				throw new StoredLandmassException(id, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.ENTRY,
					"the landmass is already committed in another form; it is not computed again", null);
			}
			// Complete orphan files skip raster staging, including its cancellation checks.
			checkCommitCancelled(cancelled);
			this.refuseOtherRaster(id, current.orphans(), keys.raster());
			// Raster and vectors lie here before their entry does. The geometry may be a file that the older build left, stored without the mark.
			this.markNewerProducer(StoredFormFiles.PROD_ALGORITHM_VERSION);
			probe.at(Step.BEGIN, id);
			// A sealed entry needs its coverage receipt, and a FAST entry must retain its profile through a switch and restart.
			boolean recoverable = this.world.seal() != null || !prepared.profile().equals(ComputationProfile.STANDARD);
			Path raster = recoverable && current.state() == State.ABSENT ? PendingLandmassCommit.raster(this.directory, id)
				: this.directory.resolve(keys.raster().fileName());
			Path vectors = this.directory.resolve(keys.vectors().fileName());
			boolean rasterWritten = false, vectorsWritten = false;
			if (!Files.exists(raster) || recoverable && current.state() == State.ABSENT) {
				this.writeRaster(prepared, keys, raster, parallelism, cancelled, probe);
				rasterWritten = true;
			}
			if (!Files.exists(vectors)) {
				this.writeVectors(prepared, keys, vectors, parallelism, probe);
				vectorsWritten = true;
			}
			StoredFormReader.WrittenContent checked;
			try {
				this.probe.beforeRead(ReadStep.COMMIT);
				checked = reader.verifyWritten(this.artifacts, raster, keys, form, parallelism);
			} catch (IOException | RuntimeException unreadable) {
				rethrowReadAbort(unreadable);
				if (rasterWritten && vectorsWritten) {
					throw new IOException("Landmass " + id + " did not read back as it was written: " + unreadable.getMessage(), unreadable);
				}
				// A file left by an earlier attempt is damaged: the content-named files of this very computation replace it.
				this.warn.accept("A REALISTIC landmass file left by an interrupted write of " + id + " does not verify (" + unreadable.getMessage()
					+ "); it is written again");
				if (!rasterWritten) {
					this.writeRaster(prepared, keys, raster, parallelism, cancelled, probe);
					rasterWritten = true;
				}
				if (!vectorsWritten) {
					this.writeVectors(prepared, keys, vectors, parallelism, probe);
					vectorsWritten = true;
				}
				try {
					this.probe.beforeRead(ReadStep.COMMIT);
					checked = reader.verifyWritten(this.artifacts, raster, keys, form, parallelism);
				} catch (IOException | RuntimeException failure) {
					rethrowReadAbort(failure);
					if (failure instanceof IOException io) throw io;
					throw new IOException("Landmass " + id + " did not read back as it was written: " + failure.getMessage(), failure);
				}
			}
			StoredFormReader.Content content = checked.content();
			if (content.ownedBox() == null) {
				throw new IOException("Landmass " + id + " owns no node");
			}
			checkCommitCancelled(cancelled);
			if (rills != null) this.writeRills(prepared, rills, content.ownedBox());
			RasterContainer.Header written = content.raster().header();
			LandmassEntry entry = LandmassEntry.ready(this.world.identityKey(), id, LandmassEntry.Origin.EXPLORED, -1, details.nodeBudget(), details.coarseLand(),
				new LandmassEntry.StoredFormRef(written.storedFormVersion(), written.prodAlgorithmVersion(), keys.raster(), keys.vectors(), prepared.storedFormHash(),
					content.raster().leadBytes(), content.raster().leadHash()),
				lattice, content.ownedBox(), details.enclosed(), details.riverContinents(), details.descriptor(), rills, prepared.profile());
			requireHeader(entry, written, this.writer);
			if (recoverable) {
				this.publishPendingCommit(new PendingLandmassCommit(entry, coverage), probe);
			} else {
				probe.at(Step.VERIFIED, id);
				this.commitEntry(entry, probe, coverage);
			}
			return new Committed(entry, rasterWritten, vectorsWritten, true, checked.rows());
		});
	}

	/**
	 * Stores, for good, that the world refuses this landmass: it keeps RTF's own rivers. A refusal of the machine or the session is
	 * never stored.
	 *
	 * @param nodeBudget the node budget the landmass was tried with
	 * @param coarseLand its coarse land, by which later sessions find this entry from a block
	 */
	public LandmassEntry commitRefusal(String domainId, int nodeBudget, CoarseLand coarseLand, PreparedLandmass.Refusal refusal) throws IOException, StoredLandmassException {
		return this.commitRefusal(domainId, nodeBudget, coarseLand, refusal, null);
	}

	public LandmassEntry commitRefusal(String domainId, int nodeBudget, CoarseLand coarseLand, PreparedLandmass.Refusal refusal,
		@Nullable HydrologyDomainDescriptor descriptor) throws IOException, StoredLandmassException {
		requireId(domainId);
		this.requireExploration(domainId);
		this.requireDescriptorSeed(descriptor);
		if (refusal.machine()) {
			throw new IllegalArgumentException("The refusal " + refusal.kind() + " depends on this machine or session; it is not stored");
		}
		LandmassEntry entry = LandmassEntry.legacyRivers(this.world.identityKey(), domainId, nodeBudget, coarseLand, refusal.kind(), refusal.detail(), descriptor);
		return this.withPublicationLock(domainId, () -> {
			Lookup current = this.lookupLocked(domainId);
			if (current.state() == State.DAMAGED) {
				throw current.failure();
			}
			if (current.state() == State.COMMITTED) {
				if (!current.entry().ready() && current.entry().refusalKind().equals(refusal.kind())) {
					this.requireSameIdentity(current.entry(), coarseLand, descriptor);
					return current.entry();
				}
				throw new StoredLandmassException(domainId, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.ENTRY,
					"the landmass is already committed in another form; it is not refused afterwards", null);
			}
			this.refuseOtherRaster(domainId, current.orphans(), null);
			Probe probe = this.probe;
			if (this.world.seal() == null) {
				this.commitEntry(entry, probe);
			} else {
				probe.at(Step.BEGIN, domainId);
				this.publishPendingCommit(new PendingLandmassCommit(entry, List.of()), probe);
			}
			return entry;
		});
	}

	/**
	 * The rasters without an entry. Reads the header of every raster in the store, once per store; call it ahead of time to keep
	 * that cost out of the first lookup that finds no entry.
	 */
	public List<Orphan> orphans() throws IOException {
		List<Orphan> all = new ArrayList<>();
		for (Map.Entry<String, List<Orphan>> found : this.orphanTable().entrySet()) {
			if (!Files.exists(this.directory.resolve(LandmassEntry.fileName(found.getKey())))) {
				all.addAll(found.getValue());
			}
		}
		return List.copyOf(all);
	}

	/**
	 * Writes the entry of a landmass whose raster and vectors a writer left without one. The files are verified in full and read
	 * with the reader of their own stored-form version, so a landmass computed by an earlier build stays what it was. The entry is
	 * the one {@link #commit} would have written.
	 *
	 * @throws StoredLandmassException the files cannot be used (damaged, of a version this build does not read, of another world,
	 * or more than one raster claims the landmass); the landmass stays unavailable
	 */
	public LandmassEntry adopt(PreparedLandmass.Details details) throws IOException, StoredLandmassException {
		String id = details.domainId();
		this.requireExploration(id);
		this.requireDescriptorSeed(details.descriptor());
		return this.withPublicationLock(id, () -> {
			Lookup current = this.lookupLocked(id);
			if (current.state() == State.DAMAGED) {
				throw current.failure();
			}
			if (current.state() == State.COMMITTED) {
				this.requireSameIdentity(current.entry(), details.coarseLand(), details.descriptor());
				return current.entry();
			}
			if (current.orphans().size() != 1) {
				throw new StoredLandmassException(id, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.RASTER,
					current.orphans().isEmpty() ? "the store holds no raster of the landmass to adopt" : current.orphans().size() + " rasters claim the landmass", null);
			}
			Orphan orphan = current.orphans().get(0);
			StoredFormReader reader = StoredFormReaders.require(id, orphan.storedFormVersion(), orphan.prodAlgorithmVersion());
			if (orphan.raster().semanticVersion() != RasterContainer.SEMANTIC_VERSION) {
				throw unsupported(id, StoredLandmassException.Part.RASTER, "raster container", orphan.raster().semanticVersion(), RasterContainer.SEMANTIC_VERSION);
			}
			Path raster = this.directory.resolve(orphan.raster().fileName());
			RasterContainer.Header peeked;
			StoredFormReader.Content content;
			ArtifactKey vectors;
			try {
				this.probe.beforeRead(ReadStep.ADOPT);
				peeked = RasterContainer.peekHeader(raster, orphan.raster(), LIMITS);
				if (!peeked.profile().supported()) throw incompatibleProfile(id, StoredLandmassException.Part.RASTER, peeked.profile());
				vectors = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION,
					HydrologyArtifactFingerprints.vectors(orphan.raster().fingerprint(), peeked.storedFormHash()));
				content = reader.verifyContent(this.artifacts, raster, orphan.raster(), vectors);
			} catch (IOException | RuntimeException unusable) {
				throw corrupt(id, StoredLandmassException.Part.RASTER, "the files left without an entry do not verify: " + unusable.getMessage(), unusable);
			}
			RasterContainer.Header header = content.raster().header();
			if (content.ownedBox() == null || header.originX() != Math.rint(header.originX()) || header.originZ() != Math.rint(header.originZ())
				|| header.spacing() != Math.rint(header.spacing())) {
				throw corrupt(id, StoredLandmassException.Part.RASTER, "the raster left without an entry has no owned node or no whole-block lattice", null);
			}
			LandmassEntry entry;
			try {
				entry = LandmassEntry.ready(this.world.identityKey(), id, LandmassEntry.Origin.EXPLORED, -1, details.nodeBudget(), details.coarseLand(),
					new LandmassEntry.StoredFormRef(header.storedFormVersion(), header.prodAlgorithmVersion(), orphan.raster(), vectors, header.storedFormHash(),
						content.raster().leadBytes(), content.raster().leadHash()),
					new LandmassEntry.Lattice((int) header.originX(), (int) header.originZ(), header.width(), header.height(), (int) header.spacing()),
					content.ownedBox(), details.enclosed(), details.riverContinents(), details.descriptor(), header.profile());
			} catch (IllegalArgumentException invalid) {
				throw corrupt(id, StoredLandmassException.Part.RASTER, "the raster left without an entry cannot be described: " + invalid.getMessage(), invalid);
			}
			requireHeader(entry, header, this.ownerOf(header));
			this.commitEntry(entry, this.probe);
			return entry;
		});
	}

	private void requireDescriptorSeed(@Nullable HydrologyDomainDescriptor descriptor) {
		if (descriptor != null && descriptor.seed() != this.world.seed()) {
			throw new IllegalArgumentException("The canonical descriptor belongs to another world seed");
		}
	}

	private void requireExploration(String id) throws StoredLandmassException {
		if (this.world.policy() == WorldRecord.Policy.PRECOMPUTED_SET_ONLY) {
			throw new StoredLandmassException(id, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.ENTRY,
				"this world is restricted to its initialized landmasses", null);
		}
	}

	private void requireSameIdentity(LandmassEntry entry, CoarseLand land, @Nullable HydrologyDomainDescriptor descriptor) throws StoredLandmassException {
		HydrologyDomainDescriptor existing = entry.descriptor();
		if (existing == null && descriptor == null) return;
		if (!Objects.equals(entry.coarseLand(), land) || (existing == null) != (descriptor == null)
			|| existing != null && (!existing.id().equals(descriptor.id()) || existing.contentHash() != descriptor.contentHash())) {
			throw new StoredLandmassException(entry.domainId(), StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.ENTRY,
				"the committed landmass has different identity metadata", null);
		}
	}

	/**
	 * Rechecks a reported failure and clears only this world's corrupt explored landmass for recomputation. A stale report
	 * cannot remove a healthy entry, an orphan, another world's data, or an unsupported version. No backup is created.
	 */
	public Lookup prepareRecompute(String domainId, StoredLandmassException observed) throws IOException, StoredLandmassException {
		requireId(domainId);
		Objects.requireNonNull(observed);
		rethrowReadAbort(observed);
		if (this.world.seal() != null || !domainId.equals(observed.domainId()) || observed.reason() != StoredLandmassException.Reason.CORRUPT
			|| observed.part() == StoredLandmassException.Part.RILLS) throw observed;
		return this.withPublicationLock(domainId, () -> {
			this.requireRepairWorld(domainId);
			for (WorldRecord.Seeded seeded : this.world.seeded()) {
				if (seeded.domainId().equals(domainId)) {
					throw new StoredLandmassException(domainId, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.ENTRY,
						"a seeded entry is bound to the world record and cannot be reset as explored work", null);
				}
			}
			LandmassEntry entry = null;
			StoredLandmassException damage;
			try {
				Slot persisted = this.readRepairEntry(domainId);
				if (persisted == null) {
					this.cacheSlot(domainId, null);
					this.recordScreenChange(domainId);
					return this.lookupLocked(domainId);
				}
				entry = persisted.entry();
				if (entry.ready()) {
					StoredFormReader reader = this.reader(entry);
					this.protectRepairArtifacts(entry, new LinkedHashSet<>());
					this.requireArtifacts(entry, true);
					try {
						this.probe.beforeRead(ReadStep.REPAIR);
						reader.verifyContent(this.artifacts, this.rasterPath(entry), entry.storedForm().raster(), entry.storedForm().vectors());
					} catch (IOException | RuntimeException invalid) {
						requireRepairableRead(invalid);
						throw corrupt(domainId, StoredLandmassException.Part.RASTER, "the stored form failed full verification", invalid);
					}
				}
				this.cacheSlot(domainId, persisted);
				this.recordScreenChange(domainId);
				return new Lookup(State.COMMITTED, entry, List.of(), null);
			} catch (StoredLandmassException failure) {
				if (failure.reason() != StoredLandmassException.Reason.CORRUPT || entry != null && entry.rills() != null) {
					rethrowReadAbort(failure);
					throw failure;
				}
				requireRepairableRead(failure);
				damage = failure;
			}
			Set<Path> artifacts = new LinkedHashSet<>();
			if (entry != null && entry.ready()) this.protectRepairArtifacts(entry, artifacts);
			this.findRepairArtifacts(domainId, artifacts);
			Path entryPath = this.repairPath(LandmassEntry.fileName(domainId));
			RepairProbe probe = this.repairProbe;
			if (Thread.currentThread().isInterrupted()) throw new CancellationException("Landmass repair interrupted");
			this.cacheSlot(domainId, new Slot(null, damage, 0));
			try {
				probe.at(RepairStep.VERIFIED, domainId);
				// Keep the damaged entry until its identified artifacts are gone, so an interrupted reset remains retryable.
				for (Path artifact : artifacts) {
					Files.deleteIfExists(artifact);
					probe.at(RepairStep.ARTIFACT_REMOVED, domainId);
				}
				Files.deleteIfExists(entryPath);
				probe.at(RepairStep.ENTRY_REMOVED, domainId);
				this.cacheSlot(domainId, null);
				Map<String, List<Orphan>> table = this.orphans;
				if (table != null) table.remove(domainId);
				return Lookup.ABSENT;
			} finally {
				this.recordScreenChange(domainId);
			}
		});
	}

	private void requireRepairWorld(String id) throws IOException, StoredLandmassException {
		Path path = directStoreFile(directory(this.root), WorldRecord.FILE_NAME);
		if (Files.size(path) > WorldRecord.MAXIMUM_BYTES) throw new IOException("The current world record is too large");
		try {
			WorldRecord current = WorldRecord.parse(Files.readAllBytes(path), this.directory.toString());
			requireIdentity(current, this.identity, this.directory.toString());
			if (!current.identityKey().equals(this.world.identityKey())) {
				throw new StoredLandmassException(id, StoredLandmassException.Reason.BOUND_ELSEWHERE, StoredLandmassException.Part.ENTRY,
					"the store's world record changed since it was opened", null);
			}
			if (!Arrays.equals(current.serialize(), this.world.serialize())) {
				throw new StoredLandmassException(id, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.ENTRY,
					"the immutable world record changed since it was opened", null);
			}
		} catch (FluvialOverlayUnavailableException failure) {
			StoredLandmassException.Reason reason = failure.reason() == Reason.UNSUPPORTED_VERSION ? StoredLandmassException.Reason.UNSUPPORTED_VERSION
				: failure.reason() == Reason.BOUND_ELSEWHERE ? StoredLandmassException.Reason.BOUND_ELSEWHERE : StoredLandmassException.Reason.CONFLICT;
			throw new StoredLandmassException(id, reason, StoredLandmassException.Part.ENTRY, "the current world record does not permit repair",
				failure.versionDirection(), failure);
		}
	}

	private @Nullable Slot readRepairEntry(String id) throws IOException, StoredLandmassException {
		Path path = this.repairPath(LandmassEntry.fileName(id));
		if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
		try (InputStream input = Files.newInputStream(path)) {
			byte[] prefix = input.readNBytes(8);
			if (prefix.length == 8 && ByteBuffer.wrap(prefix).getInt() == 0x5254464C) {
				int version = ByteBuffer.wrap(prefix).getInt(4);
				if (version != LandmassEntry.VERSION && version != LandmassEntry.PROFILE_VERSION) {
					throw unsupported(id, StoredLandmassException.Part.ENTRY, "entry", version, LandmassEntry.VERSION);
				}
			}
		}
		long size = Files.size(path);
		if (size > LandmassEntry.MAXIMUM_BYTES) throw corrupt(id, StoredLandmassException.Part.ENTRY, "the entry exceeds its format limit", null);
		this.admitEntryRead(id, size);
		byte[] encoded = Files.readAllBytes(path);
		LandmassEntry entry = LandmassEntry.parse(encoded, id);
		if (!id.equals(entry.domainId()) || !this.world.identityKey().equals(entry.identityKey())
			|| entry.descriptor() != null && entry.descriptor().seed() != this.world.seed()) {
			throw new StoredLandmassException(id, StoredLandmassException.Reason.BOUND_ELSEWHERE, StoredLandmassException.Part.ENTRY,
				"the entry belongs to another landmass or world", null);
		}
		if (entry.origin() != LandmassEntry.Origin.EXPLORED) {
			throw new StoredLandmassException(id, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.ENTRY, "the entry is not explored work", null);
		}
		return new Slot(entry, null, encoded.length);
	}

	private void protectRepairArtifacts(LandmassEntry entry, Set<Path> targets) throws IOException, StoredLandmassException {
		String id = entry.domainId();
		requireStandardRepair(id, entry.profile());
		this.reader(entry);
		LandmassEntry.StoredFormRef stored = entry.storedForm();
		ArtifactKey vectors = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION,
			HydrologyArtifactFingerprints.vectors(stored.raster().fingerprint(), stored.storedFormHash()));
		if (!vectors.equals(stored.vectors())) {
			throw new StoredLandmassException(id, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.VECTORS,
				"the entry names vectors not proven to belong to this landmass", null);
		}
		Path raster = this.repairPath(stored.raster().fileName());
		if (Files.exists(raster, LinkOption.NOFOLLOW_LINKS)) {
			protectArtifactVersion(id, raster, stored.raster(), StoredLandmassException.Part.RASTER);
			try {
				this.probe.beforeRead(ReadStep.REPAIR_HEADER);
				RasterContainer.Header header = RasterContainer.peekHeader(raster, stored.raster(), LIMITS);
				this.requireRepairRaster(id, stored.raster(), header);
			} catch (IOException | RuntimeException damagedHeader) {
				requireRepairableRead(damagedHeader);
			}
		}
		this.protectRepairVectors(id, stored.raster(), vectors, targets);
		if (Files.exists(raster, LinkOption.NOFOLLOW_LINKS)) targets.add(raster);
	}

	private void findRepairArtifacts(String id, Set<Path> targets) throws IOException, StoredLandmassException {
		try (DirectoryStream<Path> files = Files.newDirectoryStream(this.directory, "*" + RASTER_SUFFIX)) {
			for (Path file : files) {
				String name = file.getFileName().toString();
				ArtifactKey key;
				RasterContainer.Header header;
				try {
					key = new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION,
						ArtifactFingerprint.parse(name.substring(0, name.length() - RASTER_SUFFIX.length())));
					if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
					this.probe.beforeRead(ReadStep.REPAIR_SCAN);
					header = RasterContainer.peekHeader(file, key, LIMITS);
				} catch (IOException | RuntimeException unidentified) {
					rethrowReadAbort(unidentified);
					// This file cannot be attributed to the requested id; leave it and every other landmass alone.
					continue;
				}
				if (!id.equals(header.domainId())) continue;
				this.requireRepairRaster(id, key, header);
				ArtifactKey vectors = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION,
					HydrologyArtifactFingerprints.vectors(key.fingerprint(), header.storedFormHash()));
				this.protectRepairVectors(id, key, vectors, targets);
				// The raster keeps the proof of its vectors' world/id until those vectors have been removed.
				targets.add(this.repairPath(name));
			}
		}
	}

	private void requireRepairRaster(String id, ArtifactKey key, RasterContainer.Header header) throws StoredLandmassException {
		requireStandardRepair(id, header.profile());
		// A raster of an older build is stale work of this landmass (decision 19), removed with the rest; a newer one is protected.
		if (!staleRaster(header)) StoredFormReaders.require(id, header.storedFormVersion(), header.prodAlgorithmVersion());
		var owner = this.ownerOf(header);
		ArtifactFingerprint fingerprint = StoredFormFiles.rasterFingerprint(owner.seed(), owner.inputFingerprint(), owner.settingsFingerprint(), header);
		if (!id.equals(header.domainId()) || !key.fingerprint().equals(fingerprint) || header.seaLevel() != this.identity.seaLevel()
			|| header.unitsPerNormalized() != this.identity.unitsPerNormalized()) {
			throw new StoredLandmassException(id, StoredLandmassException.Reason.BOUND_ELSEWHERE, StoredLandmassException.Part.RASTER,
				"the raster is not proven to belong to this landmass and world", null);
		}
	}

	private static void requireStandardRepair(String id, ComputationProfile profile) throws StoredLandmassException {
		if (!profile.supported()) throw incompatibleProfile(id, StoredLandmassException.Part.RASTER, profile);
		if (!profile.equals(ComputationProfile.STANDARD)) {
			throw new StoredLandmassException(id, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.RASTER,
				"damaged FAST artifacts retain their committed computation profile", null);
		}
	}

	private void protectRepairVectors(String id, ArtifactKey raster, ArtifactKey vectors, Set<Path> targets) throws IOException, StoredLandmassException {
		Path path = this.repairPath(vectors.fileName());
		if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
		protectArtifactVersion(id, path, vectors, StoredLandmassException.Part.VECTORS);
		try {
			this.probe.beforeRead(ReadStep.REPAIR_VECTORS);
			var payload = this.artifacts.readRequired(vectors, VECTOR_IDENTITY);
			if (!id.equals(payload.domainId()) || !raster.fingerprint().equals(payload.rasterFingerprint())) {
				throw new StoredLandmassException(id, StoredLandmassException.Reason.BOUND_ELSEWHERE, StoredLandmassException.Part.VECTORS,
					"the vectors belong to another landmass or raster", null);
			}
		} catch (UnsupportedArtifactVersionException unsupported) {
			rethrowReadAbort(unsupported);
			throw unsupported(id, StoredLandmassException.Part.VECTORS, unsupported.layer(), unsupported.foundVersion(), unsupported.supportedVersion());
		} catch (IOException | RuntimeException damagedVectors) {
			requireRepairableRead(damagedVectors);
		}
		targets.add(path);
	}

	private Path repairPath(String fileName) throws IOException {
		return directStoreFile(this.directory, fileName);
	}

	private static Path directStoreFile(Path directory, String fileName) throws IOException {
		Path root = directory.toAbsolutePath().normalize();
		Path path = root.resolve(fileName).normalize();
		if (!root.equals(path.getParent()) || Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
			throw new IOException("Repair target is not a direct regular store file: " + path);
		}
		return path;
	}

	private static void protectArtifactVersion(String id, Path path, ArtifactKey key, StoredLandmassException.Part part) throws IOException, StoredLandmassException {
		try (InputStream input = Files.newInputStream(path)) {
			byte[] prefix = input.readNBytes(ArtifactStreams.HEADER_BYTES + 8);
			// The common envelope prefix is fixed even when its payload version is not understood.
			if (prefix.length >= 12 && ByteBuffer.wrap(prefix).getInt() == 0x52544648) {
				int format = Short.toUnsignedInt(ByteBuffer.wrap(prefix).getShort(4));
				if (format != 1) throw unsupported(id, part, "artifact envelope", format, 1);
				int semantic = ByteBuffer.wrap(prefix).getInt(8);
				if (semantic != key.semanticVersion()) throw unsupported(id, part, "artifact", semantic, key.semanticVersion());
				if (key.kind() == ArtifactKind.RASTER && prefix.length >= ArtifactStreams.HEADER_BYTES + 8 && prefix[7] == CompressionCodec.NONE.id()
					&& ByteBuffer.wrap(prefix).getInt(ArtifactStreams.HEADER_BYTES) == 0x52544652) {
					int payload = ByteBuffer.wrap(prefix).getInt(ArtifactStreams.HEADER_BYTES + 4);
					if (payload != RasterContainer.SEMANTIC_VERSION && payload != RasterContainer.PROFILE_PAYLOAD_VERSION) {
						throw unsupported(id, part, "raster payload", payload, RasterContainer.SEMANTIC_VERSION);
					}
				}
			}
			ArtifactStreams.Header header;
			try {
				header = ArtifactStreams.parseHeader(prefix, key, LIMITS);
			} catch (IOException | RuntimeException malformed) {
				rethrowReadAbort(malformed);
				return; // A malformed envelope is checked as corruption by the subsequent read.
			}
			// This public availability check must escape the corruption catches: missing codecs never authorize deletion.
			HydrologyArtifactCodecs.production().require(header.codec());
		}
	}

	private static void checkCommitCancelled(BooleanSupplier cancelled) {
		if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
			throw new CancellationException("Landmass publication cancelled");
		}
	}

	private static void requireRepairableRead(Throwable failure) throws IOException {
		rethrowReadAbort(failure);
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof UnsupportedArtifactVersionException
				|| cause instanceof FileSystemException && !(cause instanceof NoSuchFileException)) {
				throw new IOException("The failed read does not establish repairable corruption", failure);
			}
		}
	}

	/**
	 * Every file of the store's directory, read afresh. Slow in a large world; for diagnostics, not for the game's paths. An entry
	 * read refused for heap takes the shared collection once; a lasting shortage is {@link NotEnoughMemoryException}.
	 */
	public Inventory inventory() throws IOException {
		try {
			return admitted(this.admission, this.entryReadHeap, this::inventoryOnce);
		} catch (MemoryRefusedException refused) {
			throw new NotEnoughMemoryException(refused);
		}
	}

	private Inventory inventoryOnce() throws IOException {
		List<Listed> listed = new ArrayList<>();
		List<Path> temporaries = new ArrayList<>(), artifactFiles = new ArrayList<>(), unknown = new ArrayList<>();
		Set<String> referenced = new HashSet<>();
		try (DirectoryStream<Path> files = Files.newDirectoryStream(this.directory)) {
			for (Path file : files) {
				String name = file.getFileName().toString();
				if (name.endsWith(StoreFiles.TEMPORARY_SUFFIX)) {
					temporaries.add(file);
				} else if (name.endsWith(LandmassEntry.FILE_SUFFIX) && LandmassEntry.isDomainId(name.substring(0, name.length() - LandmassEntry.FILE_SUFFIX.length()))) {
					String id = name.substring(0, name.length() - LandmassEntry.FILE_SUFFIX.length());
					try {
						LandmassEntry entry = this.readEntry(id);
						if (entry != null) {
							listed.add(new Listed(id, entry, null));
							if (entry.ready()) {
								referenced.add(entry.storedForm().raster().fileName());
								referenced.add(entry.storedForm().vectors().fileName());
								if (entry.rills() != null) referenced.add(entry.rills().fileName());
							}
						}
					} catch (StoredLandmassException failure) {
						rethrowReadAbort(failure);
						listed.add(new Listed(id, null, failure));
					}
				} else if (name.endsWith(RASTER_SUFFIX) || name.endsWith(VECTORS_SUFFIX) || name.endsWith(RILLS_SUFFIX)) {
					artifactFiles.add(file);
				} else if ((name.endsWith(DOMAIN_SUFFIX) && ArtifactKey.isFileName(name))
					|| name.equals(GeodesicOwnershipStore.INDEX_DIRECTORY) && Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
					// Geometry has its own world-bound catalog and recovery path, not raster-orphan semantics.
				} else if (!name.equals(WorldRecord.FILE_NAME) && !name.equals(LandmassWorldSettings.FILE_NAME) && !name.equals(PregenerationRequests.FILE_NAME)) {
					unknown.add(file);
				}
			}
		}
		artifactFiles.removeIf(file -> referenced.contains(file.getFileName().toString()));
		listed.sort(java.util.Comparator.comparing(Listed::domainId));
		return new Inventory(List.copyOf(listed), this.scanOrphans().values().stream().flatMap(List::stream).toList(), List.copyOf(temporaries),
			List.copyOf(artifactFiles), List.copyOf(unknown));
	}

	/**
	 * The player's settings of this world. A missing or damaged file gives the defaults (the quality follows the preset's) and a
	 * warning; it never fails the world.
	 */
	public LandmassWorldSettings settings() {
		LandmassWorldSettings current = this.settings;
		if (current == null) {
			synchronized (this.settingsLock) {
				current = this.settings;
				if (current == null) {
				this.settings = current = LandmassWorldSettings.load(directory(this.root), this.warn);
				}
			}
		}
		return current;
	}

	/** Replaces the settings file atomically. Landmasses already computed keep the budget their entries record. */
	public void saveSettings(LandmassWorldSettings changed) throws IOException {
		synchronized (this.settingsLock) {
			changed.save(directory(this.root));
			this.settings = changed;
		}
	}

	/** The pregeneration requests of this world; a missing or damaged file gives none and, when damaged, a warning. */
	public PregenerationRequests pregenerationRequests() {
		synchronized (this.settingsLock) {
			return PregenerationRequests.load(directory(this.root), this.warn);
		}
	}

	public void savePregenerationRequests(PregenerationRequests requests) throws IOException {
		synchronized (this.settingsLock) {
			requests.save(directory(this.root));
		}
	}

	private void writeRaster(PreparedLandmass prepared, StoredFormFiles.Written keys, Path target, HydrologyParallelism parallelism, BooleanSupplier cancelled,
		Probe probe) throws IOException {
		String id = prepared.details().domainId();
		StoredForm form = prepared.stored();
		// The writer asks for cancellation between tiles: the eighth question comes with part of the raster in the temporary file.
		AtomicInteger asked = new AtomicInteger();
		BooleanSupplier watched = () -> {
			if (asked.incrementAndGet() == 8) {
				probe.at(Step.RASTER_PARTIAL, id);
			}
			return cancelled.getAsBoolean();
		};
		Path temporary = RasterContainer.stage(this.directory, keys.raster(),
			StoredFormFiles.rasterHeader(id, this.identity.unitsPerNormalized(), prepared.inputContentHash(), form.header, prepared.storedFormHash(), prepared.profile()),
			StoredFormFiles.rasterTiles(form), LIMITS, parallelism, watched);
		try {
			probe.at(Step.RASTER_STAGED, id);
			StoreFiles.move(temporary, target);
		} catch (IOException | RuntimeException | Error failure) {
			StoreFiles.discard(temporary, failure);
			throw failure;
		}
		probe.at(Step.RASTER_MOVED, id);
	}

	private void writeVectors(PreparedLandmass prepared, StoredFormFiles.Written keys, Path target, HydrologyParallelism parallelism, Probe probe)
		throws IOException {
		String id = prepared.details().domainId();
		Path temporary = StoreFiles.stage(this.directory, keys.vectors().fileName(), channel -> StoredFormFiles.writeVectorsFile(channel, keys, id,
			prepared.stored(), HydrologyArtifactCodecs.production(), LIMITS, parallelism), true);
		try {
			probe.at(Step.VECTORS_STAGED, id);
			StoreFiles.move(temporary, target);
		} catch (IOException | RuntimeException | Error failure) {
			StoreFiles.discard(temporary, failure);
			throw failure;
		}
		probe.at(Step.VECTORS_MOVED, id);
	}

	private void writeRills(PreparedLandmass prepared, ArtifactKey key, LandmassEntry.OwnedBox bounds) throws IOException {
		String id = prepared.details().domainId();
		var serializer = RillPlanArtifact.forLandmass(key, id, prepared.storedFormHash(), bounds);
		Path target = this.directory.resolve(key.fileName());
		if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
			Path temporary = StoreFiles.stage(this.directory, key.fileName(), serializer.frame(prepared.rills(), LIMITS), null);
			try {
				StoreFiles.move(temporary, target);
			} catch (IOException | RuntimeException | Error failure) {
				StoreFiles.discard(temporary, failure);
				throw failure;
			}
		}
		directStoreFile(this.directory, key.fileName());
		serializer.readFrom(this.artifacts);
	}

	private void requireWriterMark(String where) throws FluvialOverlayUnavailableException {
		synchronized (this.markLock) {
			try {
				int producer = NewerLandmassMark.requireReadable(this.directory, where, StoredFormFiles.PROD_ALGORITHM_VERSION);
				if (producer > this.world.prodAlgorithmVersion() && producer >= StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION) {
					var owner = this.writerFor(producer);
					if (owner == null) throw WorldRecord.unsupportedProducer(producer, where);
					if (!NewerLandmassMark.readInput(this.directory, producer).equals(owner.inputFingerprint())) {
						throw FluvialOverlayUnavailableException.boundElsewhere("the preset has changed since producer " + producer
							+ " wrote to the landscape in " + where, BindingMismatch.Field.PRESET);
					}
				}
				this.markedProducer = producer;
			} catch (NewerLandmassMark.DamagedMarkException damaged) {
				throw FluvialOverlayUnavailableException.damagedMark("the landscape in " + where + " cannot tell whether a newer version stored in it: its mark "
					+ damaged.getMessage(), damaged.mark(), damaged);
			}
		}
	}

	/** Before the first file of the landmass is stored: a world begun by an older build is from now on refused by that build when it is opened. */
	private void markNewerProducer(int producer) throws IOException {
		if (this.world.seal() == null || producer <= this.world.prodAlgorithmVersion()) return;
		synchronized (this.markLock) {
			if (producer <= this.markedProducer) return;
			if (producer >= StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION) {
				var owner = this.writerFor(producer);
				if (owner == null) throw new IOException("No terrain inputs for producer " + producer);
				NewerLandmassMark.write(this.directory, producer, owner.inputFingerprint());
			} else {
				NewerLandmassMark.write(this.directory, producer);
			}
			this.markedProducer = producer;
		}
	}

	private void publishPendingCommit(PendingLandmassCommit pending, Probe probe) throws IOException, StoredLandmassException {
		pending.publish(this.directory);
		probe.at(Step.VERIFIED, pending.entry().domainId());
		this.finishPendingCommit(pending, probe);
	}

	private static FluvialOverlayUnavailableException recoveryFailure(String where, StoredLandmassException invalid) {
		rethrowReadAbort(invalid);
		if (invalid.reason() == StoredLandmassException.Reason.UNSUPPORTED_VERSION) {
			return FluvialOverlayUnavailableException.unsupportedVersion(invalid.detail(), invalid.versionDirection());
		}
		Reason reason = invalid.reason() == StoredLandmassException.Reason.BOUND_ELSEWHERE ? Reason.BOUND_ELSEWHERE : Reason.CORRUPT;
		return new FluvialOverlayUnavailableException(reason, "could not recover a landmass in " + where + ": " + invalid.detail(), invalid);
	}

	private void recoverPendingCommits(String where) throws FluvialOverlayUnavailableException {
		try (DirectoryStream<Path> files = Files.newDirectoryStream(this.directory, "*" + PendingLandmassCommit.SUFFIX)) {
			for (Path file : files) {
				String name = file.getFileName().toString();
				String id = name.substring(0, name.length() - PendingLandmassCommit.SUFFIX.length());
				if (!LandmassEntry.isDomainId(id) || name.equals(NewerLandmassMark.FILE_NAME)) continue;
				var publication = this.publicationLock(id);
				if (!publication.tryLock()) continue;
				try {
					this.recoverPendingCommit(id);
				} finally {
					publication.unlock();
				}
			}
		} catch (StoredLandmassException invalid) {
			throw recoveryFailure(where, invalid);
		} catch (IOException invalid) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "could not recover a landmass in " + where + ": " + invalid.getMessage(), invalid);
		}
	}

	private boolean hasPendingCommit(String id) {
		return Files.exists(PendingLandmassCommit.path(this.directory, id), LinkOption.NOFOLLOW_LINKS);
	}

	// The intent is written after all named artifacts verify. A restart uses its entry and geometry, irrespective of settings.
	private void recoverPendingCommit(String id) throws IOException, StoredLandmassException {
		Path journal = PendingLandmassCommit.path(this.directory, id);
		if (!Files.exists(journal, LinkOption.NOFOLLOW_LINKS)) return;
		PendingLandmassCommit pending;
		try {
			this.admitEntryRead(id, Files.size(journal));
			pending = PendingLandmassCommit.read(this.directory, id, this.world.identityKey());
		} catch (UnsupportedArtifactVersionException version) {
			throw unsupported(id, StoredLandmassException.Part.ENTRY, version.layer(), version.foundVersion(), version.supportedVersion());
		}
		if (pending == null) return;
		if (pending.entry().ready()) {
			Path raster = this.rasterPath(pending.entry());
			Path source = Files.exists(raster) ? raster : PendingLandmassCommit.raster(this.directory, id);
			this.verifyReadyContent(pending.entry(), source);
		} else if (this.world.seal() == null) {
			throw corrupt(id, StoredLandmassException.Part.ENTRY, "a refusal journal requires a sealed world", null);
		}
		for (var proof : pending.geometry()) {
			if (!proof.equals(WorldFluvialManifestV4.EnvelopeRef.of(this.artifacts.verifyRequired(proof.key(), null)))) {
				throw corrupt(id, StoredLandmassException.Part.ENTRY, "the geometry proof of interrupted publication does not match", null);
			}
		}
		this.finishPendingCommit(pending, this.probe);
	}

	private void finishPendingCommit(PendingLandmassCommit pending, Probe probe) throws IOException, StoredLandmassException {
		LandmassEntry entry = pending.entry();
		String id = entry.domainId();
		this.requireExploration(id);
		this.requireDescriptorSeed(entry.descriptor());
		LandmassEntry existing = this.readEntry(id);
		if (existing != null && !existing.equals(entry)) {
			throw new StoredLandmassException(id, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.ENTRY,
				"the interrupted publication names a different committed entry", null);
		}
		if (entry.ready()) {
			Path raster = this.rasterPath(entry);
			if (!Files.exists(raster)) {
				StoreFiles.move(PendingLandmassCommit.raster(this.directory, id), raster);
			}
			StoreFiles.force(raster);
			StoreFiles.force(this.directory.resolve(entry.storedForm().vectors().fileName()));
			if (entry.rills() != null) StoreFiles.force(directStoreFile(this.directory, entry.rills().fileName()));
		}
		if (existing == null) {
			this.commitEntry(entry, probe, pending.geometry());
		} else {
			StoreFiles.force(this.directory.resolve(entry.fileName()));
			if (this.world.seal() != null) {
				synchronized (this) {
					LandmassCommitReceipt.of(entry, pending.geometry()).publish(this.directory);
				}
			}
			this.cacheSlot(id, new Slot(entry, null, entry.serialize().length));
			this.recordScreenChange(id);
		}
		Files.deleteIfExists(PendingLandmassCommit.path(this.directory, id));
	}

	private void verifyReadyContent(LandmassEntry entry, Path raster) throws StoredLandmassException {
		String id = entry.domainId();
		var stored = entry.storedForm();
		var reader = this.reader(entry);
		try {
			this.probe.beforeRead(ReadStep.READY);
			var content = reader.verifyContent(this.artifacts, raster, stored.raster(), stored.vectors());
			var index = content.raster();
			if (index.leadBytes() != stored.rasterLeadBytes() || !index.leadHash().equals(stored.rasterLeadHash())
				|| !entry.ownedBox().equals(content.ownedBox())) {
				throw corrupt(id, StoredLandmassException.Part.RASTER, "the verified artifacts differ from the entry", null);
			}
			requireHeader(entry, index.header(), this.ownerOf(index.header()));
		} catch (UnsupportedArtifactVersionException version) {
			rethrowReadAbort(version);
			throw unsupported(id, StoredLandmassException.Part.RASTER, version.layer(), version.foundVersion(), version.supportedVersion());
		} catch (IOException | RuntimeException invalid) {
			throw corrupt(id, StoredLandmassException.Part.RASTER, "the prepared artifacts cannot be verified: " + invalid.getMessage(), invalid);
		}
		this.readRills(entry);
	}

	// The commit point and what follows it. The caller holds the landmass's lock and has found no entry.
	private void commitEntry(LandmassEntry entry, Probe probe) throws IOException {
		this.commitEntry(entry, probe, List.of());
	}

	private void commitEntry(LandmassEntry entry, Probe probe, List<WorldFluvialManifestV4.EnvelopeRef> geometry) throws IOException {
		String id = entry.domainId();
		if (entry.ready()) this.markNewerProducer(entry.storedForm().prodAlgorithmVersion());
		var receipt = this.world.seal() == null ? null : LandmassCommitReceipt.of(entry, geometry);
		Path target = this.directory.resolve(entry.fileName());
		byte[] encoded = entry.serialize();
		int encodedBytes = encoded.length;
		Path temporary = StoreFiles.stage(this.directory, entry.fileName(), encoded, () -> probe.at(Step.ENTRY_PARTIAL, id));
		try {
			probe.at(Step.ENTRY_STAGED, id);
			if (Files.exists(target)) {
				throw new IOException("An entry of landmass " + id + " appeared while it was being committed");
			}
			StoreFiles.move(temporary, target);
		} catch (IOException | RuntimeException | Error failure) {
			StoreFiles.discard(temporary, failure);
			throw failure;
		}
		try {
			probe.at(Step.ENTRY_RENAMED, id);
			StoreFiles.force(target);
			if (receipt != null) {
				synchronized (this) {
					receipt.publish(this.directory);
				}
			}
			this.cacheSlot(id, new Slot(entry, null, encodedBytes));
			Map<String, List<Orphan>> table = this.orphans;
			if (table != null) {
				table.remove(id);
			}
		} finally {
			// After rename, even an interrupted publication changes what a passive disk read will find.
			this.recordScreenChange(id);
		}
		probe.at(Step.PUBLISHED, id);
	}

	// A raster of this landmass under another key was written by another computation of it (another solver, other lattice rules).
	private void refuseOtherRaster(String id, List<Orphan> found, @Nullable ArtifactKey mine) throws StoredLandmassException {
		for (Orphan orphan : found) {
			if (!orphan.profile().supported()) throw incompatibleProfile(id, StoredLandmassException.Part.RASTER, orphan.profile());
			if (!orphan.raster().equals(mine)) {
				throw new StoredLandmassException(id, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.RASTER,
					"the store holds the raster " + orphan.raster().fileName() + " of this landmass (stored form " + orphan.storedFormVersion() + " of algorithm "
						+ orphan.prodAlgorithmVersion() + ") from another computation; it is adopted, not computed again", null);
			}
		}
	}

	private @Nullable LandmassEntry readEntry(String id, LinkOption... links) throws StoredLandmassException {
		Slot found = this.readEntrySlot(id, links);
		return found == null ? null : found.entry();
	}

	private @Nullable Slot readEntrySlot(String id, LinkOption... links) throws StoredLandmassException {
		Path file = this.directory.resolve(LandmassEntry.fileName(id));
		LinkOption[] options = this.world.seal() == null ? links : new LinkOption[] { LinkOption.NOFOLLOW_LINKS };
		byte[] encoded;
		try {
			BasicFileAttributes attributes;
			try {
				attributes = Files.readAttributes(file, BasicFileAttributes.class, options);
			} catch (NoSuchFileException gone) {
				return null;
			}
			if (!attributes.isRegularFile() || attributes.size() > LandmassEntry.MAXIMUM_BYTES) {
				throw new IOException("it is not a file an entry can be");
			}
			this.admitEntryRead(id, attributes.size());
			try (InputStream input = Files.newInputStream(file, options)) {
				encoded = new byte[(int) attributes.size()];
				if (input.readNBytes(encoded, 0, encoded.length) != encoded.length || input.read() != -1) {
					throw new IOException("the entry length changed while it was read");
				}
			}
		} catch (IOException failure) {
			throw corrupt(id, StoredLandmassException.Part.ENTRY, "the entry cannot be read: " + failure.getMessage(), failure);
		}
		LandmassEntry entry = LandmassEntry.parse(encoded, id);
		if (!entry.domainId().equals(id)) {
			throw corrupt(id, StoredLandmassException.Part.ENTRY, "the entry describes landmass " + entry.domainId(), null);
		}
		if (!entry.identityKey().equals(this.world.identityKey()) || entry.descriptor() != null && entry.descriptor().seed() != this.world.seed()) {
			throw new StoredLandmassException(id, StoredLandmassException.Reason.BOUND_ELSEWHERE, StoredLandmassException.Part.ENTRY,
				"the entry belongs to another world, seed, preset or settings", null);
		}
		return new Slot(entry, null, encoded.length);
	}

	// A world begun by an older build holds that build's landmasses and newer ones. None is older than its record.
	private StoredFormReader reader(LandmassEntry entry) throws StoredLandmassException {
		LandmassEntry.StoredFormRef stored = entry.storedForm();
		if (this.world.seal() != null && stored.storedFormVersion() != this.world.storedFormVersion()) {
			throw unsupported(entry.domainId(), StoredLandmassException.Part.RASTER, "stored form", stored.storedFormVersion(), this.world.storedFormVersion());
		}
		if (this.world.seal() != null && stored.prodAlgorithmVersion() < this.world.prodAlgorithmVersion()) {
			throw unsupported(entry.domainId(), StoredLandmassException.Part.RASTER, "producer algorithm", stored.prodAlgorithmVersion(),
				this.world.prodAlgorithmVersion());
		}
		if (stored.raster().semanticVersion() != RasterContainer.SEMANTIC_VERSION) {
			throw unsupported(entry.domainId(), StoredLandmassException.Part.RASTER, "raster container", stored.raster().semanticVersion(), RasterContainer.SEMANTIC_VERSION);
		}
		if (stored.vectors().semanticVersion() != VectorsArtifactSerializer.SEMANTIC_VERSION) {
			throw unsupported(entry.domainId(), StoredLandmassException.Part.VECTORS, "vectors", stored.vectors().semanticVersion(), VectorsArtifactSerializer.SEMANTIC_VERSION);
		}
		return StoredFormReaders.require(entry.domainId(), stored.storedFormVersion(), stored.prodAlgorithmVersion());
	}

	private Path rasterPath(LandmassEntry entry) {
		return this.directory.resolve(entry.storedForm().raster().fileName());
	}

	// The raster's index: from a verification of the whole envelope, or from its lead alone against the hash in the entry.
	private RasterContainer.VerifiedIndex requireArtifacts(LandmassEntry entry, boolean wholeEnvelope) throws StoredLandmassException {
		String id = entry.domainId();
		LandmassEntry.StoredFormRef stored = entry.storedForm();
		Path raster = this.rasterPath(entry);
		if (!Files.isRegularFile(raster)) {
			throw corrupt(id, StoredLandmassException.Part.RASTER, "the landscape file " + stored.raster().fileName() + " is missing", null);
		}
		RasterContainer.VerifiedIndex index;
		try {
			this.probe.beforeRead(ReadStep.INDEX);
			index = wholeEnvelope ? RasterContainer.openIndex(raster, stored.raster(), HydrologyArtifactCodecs.production(), LIMITS)
				: RasterContainer.openIndexOnly(raster, stored.raster(), LIMITS, stored.rasterLeadBytes(), stored.rasterLeadHash());
		} catch (IOException | RuntimeException failure) {
			if (failure instanceof UnsupportedArtifactVersionException version) {
				rethrowReadAbort(failure);
				throw unsupported(id, StoredLandmassException.Part.RASTER, version.layer(), version.foundVersion(), version.supportedVersion());
			}
			throw corrupt(id, StoredLandmassException.Part.RASTER, "the landscape file " + stored.raster().fileName() + " is damaged: " + failure.getMessage(), failure);
		}
		if (index.leadBytes() != stored.rasterLeadBytes() || !index.leadHash().equals(stored.rasterLeadHash())) {
			throw corrupt(id, StoredLandmassException.Part.RASTER, "the header and tile index of " + stored.raster().fileName() + " are not the ones its entry names", null);
		}
		requireHeader(entry, index.header(), this.ownerOf(index.header()));
		if (wholeEnvelope) this.readRills(entry);
		return index;
	}

	private static boolean hasLattice(RasterContainer.Header raster, LandmassEntry.Lattice lattice) {
		return raster.originX() == lattice.originX() && raster.originZ() == lattice.originZ() && raster.spacing() == lattice.spacing()
			&& raster.width() == lattice.width() && raster.height() == lattice.height();
	}

	private @Nullable FluvialRepository.Identity writerFor(int producer) {
		return producer == StoredFormFiles.PROD_ALGORITHM_VERSION ? this.writer : this.earlierWriters.get(producer);
	}

	// Producers through 28 used the original seal even when a later release grew the landmass.
	private FluvialRepository.Identity ownerOf(RasterContainer.Header header) throws StoredLandmassException {
		int producer = header.prodAlgorithmVersion();
		if (this.world.seal() == null || producer <= StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION
			|| producer == this.world.prodAlgorithmVersion()) return this.identity;
		var owner = this.writerFor(producer);
		if (owner == null) throw unsupported(header.domainId(), StoredLandmassException.Part.RASTER,
			"producer algorithm", producer, StoredFormFiles.PROD_ALGORITHM_VERSION);
		return owner;
	}

	private static void requireHeader(LandmassEntry entry, RasterContainer.Header raster, FluvialRepository.Identity identity) throws StoredLandmassException {
		String id = entry.domainId();
		LandmassEntry.StoredFormRef stored = entry.storedForm();
		LandmassEntry.Lattice lattice = entry.lattice();
		String name = stored.raster().fileName();
		if (!raster.profile().supported()) throw incompatibleProfile(id, StoredLandmassException.Part.RASTER, raster.profile());
		ArtifactFingerprint fingerprint = StoredFormFiles.rasterFingerprint(identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint(), raster);
		if (raster.storedFormVersion() != stored.storedFormVersion() || raster.prodAlgorithmVersion() != stored.prodAlgorithmVersion()
			|| !raster.profile().equals(entry.profile()) || !raster.domainId().equals(id) || !raster.storedFormHash().equals(stored.storedFormHash()) || !hasLattice(raster, lattice)
			|| !stored.raster().fingerprint().equals(fingerprint)) {
			throw corrupt(id, StoredLandmassException.Part.RASTER, "the landscape file " + name + " does not match its entry", null);
		}
		if (!stored.vectors().fingerprint().equals(HydrologyArtifactFingerprints.vectors(stored.raster().fingerprint(), stored.storedFormHash()))) {
			throw corrupt(id, StoredLandmassException.Part.ENTRY, "the entry names vectors that do not belong to its raster", null);
		}
		if (raster.unitsPerNormalized() != identity.unitsPerNormalized()) {
			throw new StoredLandmassException(id, StoredLandmassException.Reason.BOUND_ELSEWHERE, StoredLandmassException.Part.RASTER,
				"the landscape was prepared for a terrain height of " + raster.unitsPerNormalized() + " blocks, this world's is " + identity.unitsPerNormalized(), null);
		}
		if (Double.compare(raster.seaLevel(), identity.seaLevel()) != 0) {
			throw new StoredLandmassException(id, StoredLandmassException.Reason.BOUND_ELSEWHERE, StoredLandmassException.Part.RASTER,
				"the landscape was prepared for sea level " + raster.seaLevel() + ", this world's is " + identity.seaLevel(), null);
		}
	}

	private Map<String, List<Orphan>> orphanTable() throws IOException {
		Map<String, List<Orphan>> table = this.orphans;
		if (table == null) {
			synchronized (this) {
				table = this.orphans;
				if (table == null) {
					this.orphans = table = this.scanOrphans();
				}
			}
		}
		return table;
	}

	/**
	 * A raster scan that ran while the landmass's entry stood skipped its rasters; with the entry gone, a raster of this build beside
	 * it is an orphan. Waits for a scan in progress; a scan that has not run yet sees the store without the entry.
	 */
	private void refreshOrphans(String id) throws IOException {
		Map<String, List<Orphan>> table;
		synchronized (this) {
			table = this.orphans;
		}
		if (table == null) return;
		try {
			List<Orphan> found = this.scanOrphans(id).get(id);
			if (found == null) table.remove(id);
			else table.put(id, found);
		} catch (IOException | RuntimeException | Error failure) {
			// The entry is gone. A scan from before its removal cannot prove absence.
			synchronized (this) {
				if (this.orphans == table) this.orphans = null;
			}
			throw failure;
		}
	}

	private Map<String, List<Orphan>> scanOrphans() throws IOException {
		return this.scanOrphans(null);
	}

	private Map<String, List<Orphan>> scanOrphans(@Nullable String only) throws IOException {
		Map<String, List<Orphan>> table = new ConcurrentHashMap<>();
		try (DirectoryStream<Path> files = Files.newDirectoryStream(this.directory, "*" + RASTER_SUFFIX)) {
			for (Path file : files) {
				String name = file.getFileName().toString();
				RasterContainer.Header header;
				ArtifactKey key;
				try {
					key = new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION,
						ArtifactFingerprint.parse(name.substring(0, name.length() - RASTER_SUFFIX.length())));
					this.probe.beforeRead(ReadStep.ORPHAN_SCAN);
					header = RasterContainer.peekHeader(file, key, LIMITS);
				} catch (IOException | RuntimeException unreadable) {
					rethrowReadAbort(unreadable);
					continue;
				}
				String id = header.domainId();
				if (only != null && !only.equals(id)) continue;
				if (this.world.seal() == null && staleRaster(header)) {
					// Decision 19: work of an older build is never adopted; its landmass is computed again.
					this.staleRasters.add(id);
					continue;
				}
				if (!Files.exists(this.directory.resolve(LandmassEntry.fileName(id)))) {
					table.computeIfAbsent(id, unused -> new CopyOnWriteArrayList<>())
						.add(new Orphan(id, key, header.storedFormVersion(), header.prodAlgorithmVersion(), header.profile()));
				}
			}
		}
		return table;
	}

	private List<Path> findLeftovers() throws IOException {
		List<Path> found = new ArrayList<>();
		try (DirectoryStream<Path> files = Files.newDirectoryStream(this.directory, "*" + StoreFiles.TEMPORARY_SUFFIX)) {
			for (Path file : files) {
				found.add(file);
			}
		}
		found.sort(null);
		return List.copyOf(found);
	}

	private Object lock(String id) {
		int hash = id.hashCode();
		return this.locks[(hash ^ (hash >>> 16)) & (LOCK_STRIPES - 1)];
	}

	private ReentrantLock publicationLock(String id) {
		int hash = 31 * this.directory.toAbsolutePath().normalize().hashCode() + id.hashCode();
		return PUBLICATION_LOCKS[(hash ^ (hash >>> 16)) & (LOCK_STRIPES - 1)];
	}

	@FunctionalInterface
	private interface Publication<T> {
		T run() throws IOException, StoredLandmassException;
	}

	// Writers take the session stripe first. Ordinary readers use only their own session's stripe.
	private <T> T withPublicationLock(String id, Publication<T> operation) throws IOException, StoredLandmassException {
		long waiting = LandmassLog.beforeStoreLock();
		synchronized (this.lock(id)) {
			var publication = this.publicationLock(id);
			publication.lock();
			try {
				LandmassLog.storeLocked(waiting);
				this.recoverPendingCommit(id);
				return operation.run();
			} finally {
				publication.unlock();
			}
		}
	}

	private static LandmassEntry.Lattice lattice(StoredForm.Header header) {
		if (header.originX != Math.rint(header.originX) || header.originZ != Math.rint(header.originZ) || header.spacing != Math.rint(header.spacing)
			|| Math.abs(header.originX) > Integer.MAX_VALUE || Math.abs(header.originZ) > Integer.MAX_VALUE || header.spacing > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("A landmass lattice has a whole-block origin and spacing");
		}
		return new LandmassEntry.Lattice((int) header.originX, (int) header.originZ, header.width, header.height, (int) header.spacing);
	}

	private static void requireId(String domainId) {
		if (!LandmassEntry.isDomainId(domainId)) {
			throw new IllegalArgumentException("Not a landmass id: " + domainId);
		}
	}

	private static StoredLandmassException corrupt(String id, StoredLandmassException.Part part, String detail, @Nullable Throwable cause) {
		rethrowReadAbort(cause);
		return new StoredLandmassException(id, StoredLandmassException.Reason.CORRUPT, part, detail, cause);
	}

	private static StoredLandmassException incompatibleProfile(String id, StoredLandmassException.Part part, ComputationProfile profile) {
		try {
			profile.requireSupported("Fluvial raster");
		} catch (UnsupportedArtifactVersionException version) {
			return StoredLandmassException.unsupportedProfile(id, part, version);
		}
		throw new IllegalArgumentException("Expected an unsupported computation profile");
	}

	private static StoredLandmassException unsupported(String id, StoredLandmassException.Part part, String what, int found, int supported) {
		return new StoredLandmassException(id, StoredLandmassException.Reason.UNSUPPORTED_VERSION, part,
			"the landmass has " + what + " version " + found + " (this build reads " + supported + ")", found > supported ? VersionDirection.NEWER : VersionDirection.OLDER, null);
	}
}
