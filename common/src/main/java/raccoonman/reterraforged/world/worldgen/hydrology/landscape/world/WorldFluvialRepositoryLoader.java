package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.FileNotFoundException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.function.Function;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings.FastMode;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.SeedVectorProof;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredLandmassException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.WorldRecord;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;

/** Installs a v4 snapshot once, then opens the independent committed world store. */
public final class WorldFluvialRepositoryLoader implements FluvialOverlaySource {
	public static final String BUNDLE_RESOURCE = "fluvial_bundle/";
	private static final String IMPORT_PROOF = "imported_bundle";
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	@FunctionalInterface
	public interface BundleSource {
		InputStream open(String fileName) throws IOException;

		/** Sources that advertise bundle names also opt in to verification of named v4 extensions. */
		default @Nullable Set<String> names() throws IOException {
			return null;
		}
	}

	interface CommittedReads {
		default void proof(Path root, LandmassStore store) throws IOException, FluvialOverlayUnavailableException {
			verifyImportProof(root, store);
		}

		default Optional<FluvialPreparationDispatch> dispatch(LandmassStore store) throws IOException {
			return readPreparationDispatch(store);
		}

		default RealisticFluvialOverlay.Island island(LandmassStore store, LandmassEntry entry, int cacheTiles) throws StoredLandmassException {
			return store.open(entry, cacheTiles).island();
		}

		default ExploredLandscape explore(LandmassStore store, FluvialOverlayRequest request, int cacheTiles, Consumer<String> info, Consumer<String> warn)
			throws IOException, FluvialOverlayUnavailableException {
			return ExploredLandscape.open(store, request, cacheTiles, info, warn);
		}
	}

	private final Function<FluvialOverlayRequest, BundleSource> bundles;
	private final CommittedReads reads;
	private final int cacheTiles;
	private final Consumer<String> info;
	private final Consumer<String> warn;
	private @Nullable PendingOpen pending;

	// The integrated server inherits this WorldStem's resource manager. Abandoned loads must not keep packs alive.
	private record PendingOpen(WeakReference<ResourceManager> resources, Path root, SeedVectorProof vectors) {
		boolean matches(FluvialOverlayRequest request) {
			return request.resources() != null && this.resources.get() == request.resources()
				&& this.root.equals(storeRoot(request.worldRoot(), request.dimension()));
		}
	}

	public WorldFluvialRepositoryLoader(Function<FluvialOverlayRequest, BundleSource> bundles, int cacheTiles, Consumer<String> info, Consumer<String> warn) {
		this(bundles, cacheTiles, info, warn, new CommittedReads() {});
	}

	WorldFluvialRepositoryLoader(Function<FluvialOverlayRequest, BundleSource> bundles, int cacheTiles, Consumer<String> info, Consumer<String> warn,
		CommittedReads reads) {
		this.bundles = bundles;
		this.reads = reads;
		this.cacheTiles = cacheTiles;
		this.info = info;
		this.warn = warn;
	}

	private static final class Shared {
		static final WorldFluvialRepositoryLoader INSTANCE = new WorldFluvialRepositoryLoader(
			request -> new PackBundle(request.resources()), 96, LOGGER::info, LOGGER::warn);
	}

	public static WorldFluvialRepositoryLoader standard() {
		return Shared.INSTANCE;
	}

	/** <world>/data/reterraforged/hydrology/<dimension>-<16 hex of its SHA-256>. */
	public static Path storeRoot(Path worldRoot, String dimension) {
		String readable = dimension.replaceAll("[^A-Za-z0-9._-]", "_");
		if (readable.isBlank() || readable.equals(".") || readable.equals("..")) readable = "dimension";
		if (readable.length() > 80) readable = readable.substring(0, 80);
		return worldRoot.normalize().resolve("data").resolve("reterraforged").resolve("hydrology")
			.resolve(readable + "-" + ArtifactFingerprint.hashUtf8(dimension).value().substring(0, 16));
	}

	/** Shared check for entry points that are about to skip REALISTIC because of the active preset. */
	public static void requireInactivePresetAllowed(Path worldRoot, String dimension) throws FluvialOverlayUnavailableException {
		Path root = storeRoot(worldRoot, dimension);
		if (WorldInitializationReceipt.exists(root) || Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
			throw FluvialOverlayUnavailableException.boundElsewhere("This world has committed REALISTIC hydrology. Restore its matching preset.",
				BindingMismatch.Field.PRESET);
		}
	}

	@FunctionalInterface
	private interface Open<T> {
		T run() throws FluvialOverlayUnavailableException;
	}

	// Unchecked refusals can escape a reader directly, including paths that only translate checked I/O failures.
	private static <T> T opening(Open<T> operation) throws FluvialOverlayUnavailableException {
		try {
			return operation.run();
		} catch (FluvialOverlayUnavailableException | RuntimeException | OutOfMemoryError failure) {
			LandmassStore.checkOpenMemory(failure);
			throw failure;
		}
	}

	@Override
	public synchronized FluvialOverlay load(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		this.pending = null;
		return opening(() -> this.seededOverlay(this.resolve(request)));
	}

	@Override
	public synchronized Loaded open(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		var pass = this.pending;
		this.pending = null;
		var vectors = pass != null && pass.matches(request) ? pass.vectors() : null;
		return opening(() -> this.openSession(request, this.resolve(request, null, BundleCheckProgress.NONE, vectors)));
	}

	private Loaded openSession(FluvialOverlayRequest request, LandmassStore store) throws FluvialOverlayUnavailableException {
		if (request.noises() == null || store.world().seal().identity().policy() == FluvialWorldPolicy.PRECOMPUTED_SET_ONLY) {
			FluvialPreparationDispatch dispatch;
			try {
				dispatch = this.reads.dispatch(store).orElse(null);
			} catch (IOException failure) {
				throw damaged(store.root(), "cannot read the committed preparation status", failure);
			}
			var overlay = this.seededOverlay(store);
			return new Loaded(overlay, new FixedSession(store, overlay, FluvialWorldSession.exports(store, request), dispatch));
		}
		try {
			var exploration = this.reads.explore(store, request, this.cacheTiles, this.info, this.warn);
			return new Loaded(exploration.overlay(), exploration);
		} catch (IOException failure) {
			throw damaged(store.root(), "cannot open the committed coverage", failure);
		}
	}

	public synchronized void verify(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		this.pending = null;
		var vectors = request.resources() == null ? null : new SeedVectorProof();
		var store = opening(() -> this.resolve(request, null, BundleCheckProgress.NONE, vectors));
		if (vectors != null) this.pending = new PendingOpen(new WeakReference<>(request.resources()), store.root(), vectors);
	}

	public synchronized void verifyFresh(FluvialOverlayRequest request, @Nullable CreateProof proof, BundleCheckProgress progress)
		throws FluvialOverlayUnavailableException {
		this.pending = null;
		opening(() -> this.resolve(request, proof, progress, null));
	}

	/** What the checks without landmass payloads found: the binding that decides, and the payload work behind it. */
	public record BundleHeader(ArtifactFingerprint binding, int outlineFiles, int landmasses, long payloadBytes) {}

	/** Follows a payload pass and can stop it: {@link #cancelled()} is asked before each payload and as its bytes are read. */
	public interface BundleCheckProgress {
		BundleCheckProgress NONE = new BundleCheckProgress() {};

		default void started(BundleHeader header) {}

		default void phase(String name, long nanos) {}

		default void committing() {}

		default void outlineFiles(int done) {}

		default void landmasses(int done) {}

		/**
		 * The payload bytes verified so far, the header's payloadBytes once every file was read: each file counts once, however often the check
		 * reads it again (outline pages are read again for the pages of later outlines).
		 */
		default void bytes(long verified) {}

		/** Every byte the check has read so far, re-reads included. */
		default void bytesRead(long read) {}

		default boolean cancelled() {
			return false;
		}
	}

	/**
	 * The checks of {@link #verifyBundle} that open no landmass payload: the binding and its identity, the manifest, the
	 * canonical preset, the declared limits and the exact resource names. They read a few small files.
	 */
	public synchronized BundleHeader verifyBundleHeader(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		return opening(() -> {
			Path root = requestRoot(request);
			var identity = importIdentity(request, root);
			return readHeader(this.bundles.apply(request), root, identity).header();
		});
	}

	/**
	 * Checks the same bundle data as a fresh import, including decoded READY coverage. The world root only names the store
	 * in diagnostics. This method opens pack streams and writes no files.
	 */
	public void verifyBundle(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		this.verifyBundle(request, BundleCheckProgress.NONE);
	}

	/** {@link #verifyBundle(FluvialOverlayRequest)}, reported to {@code progress}; it throws CancellationException once that is cancelled. */
	public synchronized void verifyBundle(FluvialOverlayRequest request, BundleCheckProgress progress) throws FluvialOverlayUnavailableException {
		opening(() -> {
			Path root = requestRoot(request);
			var identity = importIdentity(request, root);
			return validateBundle(this.bundles.apply(request), root, identity, progress);
		});
	}

	private static Path requestRoot(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		if (!WorldFluvialBinding.DIMENSION_ID.equals(request.dimension())) {
			throw new FluvialOverlayUnavailableException(Reason.MISSING, "No prepared REALISTIC landscape for dimension " + request.dimension());
		}
		return storeRoot(request.worldRoot(), request.dimension());
	}

	private record ImportIdentity(FluvialTransportIdentity transport, FluvialRepository.Identity repository,
		IslandDomainFingerprint domain, int initialNodeBudget) {}

	private static ImportIdentity importIdentity(FluvialOverlayRequest request, Path root) throws FluvialOverlayUnavailableException {
		try {
			var transport = FluvialTransportIdentities.active(request);
			var repository = new FluvialRepository.Identity(transport.seed(), transport.terrain(), transport.shaping(),
				transport.unitsPerNormalized(), transport.seaLevel());
			return new ImportIdentity(transport, repository, IslandDomainFingerprint.from(request.preset()),
				request.preset().fluvialErosion().quality.nodeBudget());
		} catch (IOException | RuntimeException invalid) {
			throw damaged(root, "cannot establish the effective REALISTIC preset and terrain: " + invalid.getMessage(), invalid);
		}
	}

	private record VerifiedBundle(SelectedBinding binding, WorldFluvialBundleVerifier.VerifiedV4 metadata,
		WorldRecord.Seal seal, List<LandmassStore.VerifiedSeed> seeds) {}

	/** A successful Create check. No open resources, payload buffers or decoded landscape are carried into world load. */
	public static final class CreateProof {
		private final ImportIdentity identity;
		private final WorldRecord.Seal seal;
		private final List<LandmassStore.VerifiedSeed> seeds;
		private final Map<String, VerifiedBundleSource.Frame> frames;
		private final @Nullable ArtifactFingerprint dispatch;

		private CreateProof(ImportIdentity identity, VerifiedBundle bundle, VerifiedBundleSource source) {
			this.identity = identity;
			this.seal = bundle.seal();
			this.seeds = bundle.seeds();
			this.frames = source.proofs();
			this.dispatch = dispatchDigest(bundle.metadata());
		}

		private static @Nullable ArtifactFingerprint dispatchDigest(WorldFluvialBundleVerifier.VerifiedV4 metadata) {
			return metadata.dispatch() == null ? null : ArtifactFingerprint.hash(metadata.dispatch().bytes());
		}

		private VerifiedBundle reuse(Header header, Path root, ImportIdentity live) throws FluvialOverlayUnavailableException {
			if (!this.identity.equals(live) || !this.seal.bindingDigest().equals(header.header().binding())
				|| !Objects.equals(this.dispatch, dispatchDigest(header.metadata()))) {
				throw damaged(root, "the selected REALISTIC datapack changed after Create", null);
			}
			return new VerifiedBundle(header.binding(), header.metadata(), this.seal, this.seeds);
		}
	}

	public synchronized CreateProof verifyForCreate(FluvialOverlayRequest request, BundleCheckProgress progress)
		throws FluvialOverlayUnavailableException {
		return opening(() -> {
			Path root = requestRoot(request);
			var identity = importIdentity(request, root);
			var source = new VerifiedBundleSource(this.bundles.apply(request), Map.of());
			var bundle = validateBundle(source, root, identity, progress);
			stopIfCancelled(progress);
			return new CreateProof(identity, bundle, source);
		});
	}

	private record Header(SelectedBinding binding, WorldFluvialBundleVerifier.VerifiedV4 metadata, BundleHeader header) {}

	private static Header readHeader(BundleSource source, Path root, ImportIdentity identity) throws FluvialOverlayUnavailableException {
		SelectedBinding selected = readBinding(source, root);
		FluvialTransportIdentities.requireMatch(selected.binding().transportIdentity(), identity.transport());
		try {
			var verified = WorldFluvialBundleVerifier.readV4(source.names(), selected.binding(), source::open, HydrologyArtifactCodecs.production(),
				LandmassStore.LIMITS);
			requireGeometryPreset(verified, identity.domain());
			long payload = 0;
			for (var ref : verified.canonical().geometry().values()) payload += ArtifactStreams.HEADER_BYTES + (long) ref.encodedBytes();
			for (var island : verified.manifest().islands()) {
				payload += 2L * ArtifactStreams.HEADER_BYTES + island.raster().encodedBytes() + island.vectors().encodedBytes();
				if (island.rills() != null) payload += ArtifactStreams.HEADER_BYTES + (long) island.rills().encodedBytes();
			}
			return new Header(selected, verified, new BundleHeader(ArtifactFingerprint.hash(selected.encoded()),
				verified.canonical().geometry().size(), verified.manifest().islands().size(), payload));
		} catch (UnsupportedArtifactVersionException version) {
			throw unsupportedBundle(version);
		} catch (IOException | RuntimeException failure) {
			throw damaged(root, "the selected REALISTIC datapack is invalid: " + failure.getMessage(), failure);
		}
	}

	private static VerifiedBundle validateBundle(BundleSource bundle, Path root, ImportIdentity identity, BundleCheckProgress progress)
		throws FluvialOverlayUnavailableException {
		Header header = readHeader(bundle, root, identity);
		progress.started(header.header());
		BundleSource source = new ProgressSource(bundle, progress);
		SelectedBinding selected = header.binding();
		var verified = header.metadata();
		try {
			var codecs = HydrologyArtifactCodecs.production();
			var prepared = verified.canonical().prepared();
			var seal = new WorldRecord.Seal(identity.transport(), ArtifactFingerprint.hash(selected.encoded()));
			var coverage = LandmassStore.seedValidation(identity.repository(), identity.initialNodeBudget(), seal);
			var geometry = new WorldFluvialBundleVerifier.GeometryReferences(prepared);
			var geometryFrames = verified.canonical().geometry();
			var geometryPages = new GeodesicOwnershipStore.BundleValidation();
			int outlines = 0;
			for (var ref : geometryFrames.values()) {
				var owned = WorldFluvialBundleVerifier.readGeometry(source::open, ref.key(), identity.transport().seed(),
					identity.domain(), codecs, WorldFluvialBundleVerifier.bound(ref, LandmassStore.LIMITS), ref);
				geometry.verify(owned);
				geometryPages.add(owned);
				progress.outlineFiles(++outlines);
			}
			geometry.requireAnchors();
			var seeds = new ArrayList<LandmassStore.VerifiedSeed>();
			for (var island : verified.manifest().islands()) {
				var member = prepared.get(island.domainId());
				if (island.rills() != null) {
					WorldFluvialBundleVerifier.readRills(source::open, island, codecs, LandmassStore.LIMITS);
				}
				try (var raster = source.open(island.raster().key().fileName());
					var vectors = source.open(island.vectors().key().fileName())) {
					var form = StoredFormFiles.readVerified(frame(raster, island.raster()), frame(vectors, island.vectors()),
						codecs, rasterHeader -> coverage.requireRaster(island, rasterHeader, member.profile()));
					seeds.add(coverage.verify(seeds.size(), island, member.descriptor(), form));
				}
				progress.landmasses(seeds.size());
			}
			return new VerifiedBundle(selected, verified, seal, List.copyOf(seeds));
		} catch (UnsupportedArtifactVersionException version) {
			stopIfCancelled(progress);
			throw unsupportedBundle(version);
		} catch (IOException | RuntimeException | OutOfMemoryError failure) {
			// Readers may wrap the stop in their own failure; a cancelled pass never reports a damaged bundle.
			stopIfCancelled(progress);
			throw damaged(root, "the selected REALISTIC datapack is invalid: " + failure.getMessage(), failure);
		}
	}

	private static void stopIfCancelled(BundleCheckProgress progress) {
		if (progress.cancelled()) {
			throw new CancellationException("The REALISTIC bundle check was cancelled");
		}
	}

	/**
	 * The bundle's payload streams, counted for {@code progress} and stopped once it is cancelled. A file's bytes count toward
	 * the verified total once, up to the furthest position any stream of that file reached.
	 */
	static final class ProgressSource implements BundleSource {
		private final BundleSource source;
		private final BundleCheckProgress progress;
		private final Map<String, Long> reached = new HashMap<>();
		private long read;
		private long verified;

		ProgressSource(BundleSource source, BundleCheckProgress progress) {
			this.source = source;
			this.progress = progress;
		}

		@Override
		public InputStream open(String fileName) throws IOException {
			stopIfCancelled(this.progress);
			return new FilterInputStream(this.source.open(fileName)) {
				private long position;
				private long marked;

				@Override
				public int read() throws IOException {
					stopIfCancelled(ProgressSource.this.progress);
					int value = super.read();
					if (value >= 0) this.advance(1);
					return value;
				}

				@Override
				public int read(byte[] buffer, int offset, int length) throws IOException {
					stopIfCancelled(ProgressSource.this.progress);
					int count = super.read(buffer, offset, length);
					if (count > 0) this.advance(count);
					return count;
				}

				@Override
				public long skip(long count) throws IOException {
					stopIfCancelled(ProgressSource.this.progress);
					long skipped = super.skip(count);
					if (skipped > 0) this.advance(skipped);
					return skipped;
				}

				@Override
				public synchronized void mark(int limit) {
					super.mark(limit);
					this.marked = this.position;
				}

				@Override
				public synchronized void reset() throws IOException {
					super.reset();
					this.position = this.marked;
				}

				private void advance(long count) {
					this.position += count;
					ProgressSource.this.count(fileName, this.position, count);
				}
			};
		}

		@Override
		public Set<String> names() throws IOException {
			return this.source.names();
		}

		private void count(String fileName, long position, long count) {
			long read, verified;
			synchronized (this) {
				this.read += count;
				long before = this.reached.getOrDefault(fileName, 0L);
				if (position > before) {
					this.reached.put(fileName, position);
					this.verified += position - before;
				}
				read = this.read;
				verified = this.verified;
			}
			this.progress.bytesRead(read);
			this.progress.bytes(verified);
		}
	}

	private static StoredFormFiles.Frame frame(InputStream input, WorldFluvialManifestV4.EnvelopeRef reference) throws IOException {
		return new StoredFormFiles.Frame(input, reference.key(), WorldFluvialBundleVerifier.bound(reference, LandmassStore.LIMITS),
			header -> WorldFluvialBundleVerifier.requireEnvelope(reference, header));
	}

	private record SelectedBinding(byte[] encoded, WorldFluvialBinding binding) {
	}

	private static SelectedBinding readBinding(BundleSource source, Path root) throws FluvialOverlayUnavailableException {
		byte[] encoded;
		try (InputStream input = source.open(WorldFluvialBinding.FILE_NAME)) {
			encoded = input.readNBytes(WorldFluvialBinding.MAXIMUM_BYTES + 1);
		} catch (FileNotFoundException | NoSuchFileException missing) {
			LandmassStore.checkOpenMemory(missing);
			throw new FluvialOverlayUnavailableException(Reason.MISSING,
				"Prepare the REALISTIC landscape or install a matching preset datapack before world creation", missing);
		} catch (IOException failure) {
			throw damaged(root, "cannot read the datapack binding", failure);
		}
		try {
			return new SelectedBinding(encoded, WorldFluvialBinding.deserializeCurrent(encoded));
		} catch (UnsupportedArtifactVersionException version) {
			throw unsupportedBundle(version);
		} catch (IOException failure) {
			throw damaged(root, "the datapack binding is invalid: " + failure.getMessage(), failure);
		}
	}

	private static void requireGeometryPreset(WorldFluvialBundleVerifier.VerifiedV4 verified, IslandDomainFingerprint domain)
		throws FluvialOverlayUnavailableException {
		for (var island : verified.canonical().prepared().values()) {
			if (!island.descriptor().presetFingerprint().equals(domain)) {
				throw FluvialOverlayUnavailableException.boundElsewhere("Canonical geometry belongs to a different terrain preset",
					BindingMismatch.Field.PRESET);
			}
		}
	}

	/** Reads the creation receipt from the committed import proof, independent of the original datapack. */
	public static Optional<FluvialPreparationDispatch> readPreparationDispatch(LandmassStore store) throws IOException {
		Path proof = store.root().resolve(IMPORT_PROOF);
		if (Files.notExists(proof.resolve(PreparationDispatchFile.FILE_NAME), LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
		var seal = store.world().seal();
		var seeded = store.seeded();
		if (seal == null || seeded.isEmpty() || seeded.getFirst().descriptor() == null) {
			throw new IOException("Preparation dispatch requires a sealed primary identity");
		}
		var primary = seeded.getFirst();
		var identity = new PreparationDispatchFile.Identity(seal.bindingDigest(), seal.identity().seed(), primary.descriptor().presetFingerprint(),
			seal.identity().policy(), seeded.stream().map(entry -> entry.domainId()).toList(), primary.nodeBudget());
		try (var input = Files.newInputStream(ordinaryFile(proof, PreparationDispatchFile.FILE_NAME))) {
			return Optional.of(PreparationDispatchFile.read(input, identity).dispatch());
		}
	}

	private RealisticFluvialOverlay seededOverlay(LandmassStore store) throws FluvialOverlayUnavailableException {
		var islands = new ArrayList<RealisticFluvialOverlay.Island>();
		for (var entry : store.seeded()) {
			try {
				islands.add(this.reads.island(store, entry, this.cacheTiles));
			} catch (StoredLandmassException failure) {
				throw damaged(store.root(), "cannot open sealed landmass " + entry.domainId() + ": " + failure.detail(), failure);
			}
		}
		return new RealisticFluvialOverlay(islands, store.identity().unitsPerNormalized());
	}

	private record FixedSession(LandmassStore store, RealisticFluvialOverlay overlay, HydrologyDatapackExport exportService,
		@Nullable FluvialPreparationDispatch preparationDispatch) implements FluvialWorldSession {
		@Override
		public void close() {
			RealisticExploration.detachFixed(this);
			this.exportService.close();
			this.overlay.release();
		}
	}

	/** Creation only, before the dedicated server sets its initial spawn. Never repair a missing or incomplete import here. */
	synchronized void prepareDedicatedSpawn(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		Path root = requestRoot(request);
		if (!needsSpawnPreparation(request, root)) return;
		var identity = importIdentity(request, root);
		Path scratch = null;
		try {
			Files.createDirectories(root.getParent());
			scratch = Files.createTempDirectory(root.getParent(), ".spawn-");
			LOGGER.info("Preparing the dedicated server's REALISTIC spawn island in {} mode", request.preset().fluvialErosion().fastMode ? "Quick" : "full");
			long start = System.nanoTime();
			var prepared = WorldFluvialBundleExporter.prepareSpawn(scratch, request, identity.transport());
			this.installBundle(root, identity, prepared, request.preset().fluvialErosion().exploreInFull);
			LOGGER.info("Prepared and installed the REALISTIC spawn island in {} seconds", (System.nanoTime() - start) / 1_000_000_000L);
		} catch (IOException failure) {
			throw damaged(root, "cannot prepare the initial spawn landscape: " + failure.getMessage(), failure);
		} finally {
			if (scratch != null) this.deleteStaging(scratch);
		}
	}

	static boolean needsSpawnPreparation(FluvialOverlayRequest request, Path root) {
		return request.noises() != null && Files.notExists(root, LinkOption.NOFOLLOW_LINKS)
			&& Files.notExists(WorldInitializationReceipt.path(root), LinkOption.NOFOLLOW_LINKS)
			&& request.resources().listResourceStacks("fluvial_bundle", id -> "reterraforged".equals(id.getNamespace())).isEmpty();
	}

	private void installBundle(Path root, ImportIdentity identity, BundleSource input, boolean exploreInFull) throws FluvialOverlayUnavailableException {
		this.installBundle(root, identity, input, exploreInFull, null, BundleCheckProgress.NONE);
	}

	private void installBundle(Path root, ImportIdentity identity, BundleSource input, boolean exploreInFull,
		@Nullable CreateProof proof, BundleCheckProgress progress) throws FluvialOverlayUnavailableException {
		long start = System.nanoTime();
		stopIfCancelled(progress);
		VerifiedBundleSource source;
		VerifiedBundle bundle;
		if (proof == null) {
			source = new VerifiedBundleSource(input);
			bundle = validateBundle(source, root, identity, progress);
		} else {
			source = new VerifiedBundleSource(input, proof.frames);
			var header = readHeader(source, root, identity);
			bundle = proof.reuse(header, root, identity);
			progress.started(header.header());
		}
		progress.phase("validate", System.nanoTime() - start);
		this.importSnapshot(root, identity, source, bundle, initialExplorationMode(bundle.metadata(), exploreInFull), progress);
	}

	private LandmassStore resolve(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		return this.resolve(request, null, BundleCheckProgress.NONE, null);
	}

	private LandmassStore resolve(FluvialOverlayRequest request, @Nullable CreateProof proof, BundleCheckProgress progress,
		@Nullable SeedVectorProof vectors)
		throws FluvialOverlayUnavailableException {
		if (!WorldFluvialBinding.DIMENSION_ID.equals(request.dimension())) {
			throw new FluvialOverlayUnavailableException(Reason.MISSING, "No prepared REALISTIC landscape for dimension " + request.dimension());
		}
		Path root = storeRoot(request.worldRoot(), request.dimension());
		boolean committed = Files.exists(root, LinkOption.NOFOLLOW_LINKS);
		if (committed && !Files.isDirectory(LandmassStore.directory(root), LinkOption.NOFOLLOW_LINKS)) throw otherLayout(root);
		if (!committed && WorldInitializationReceipt.exists(root)) throw damaged(root, "the initialized landscape store is missing", null);
		var identity = importIdentity(request, root);
		if (!committed) {
			this.installBundle(root, identity, this.bundles.apply(request), request.preset().fluvialErosion().exploreInFull, proof, progress);
		}
		long start = System.nanoTime();
		try {
			var store = LandmassStore.openSealed(root, identity.domain(), producer -> producer == StoredFormFiles.PROD_ALGORITHM_VERSION
				? new FluvialTransportIdentities.World(identity.repository(), identity.transport())
				: FluvialTransportIdentities.World.forProducer(request.preset(), identity.transport(), producer), this.warn, vectors);
			boolean pending = WorldInitializationReceipt.require(root, store.world(), true);
			this.reads.proof(root, store);
			if (pending) WorldInitializationReceipt.publish(root);
			progress.phase("reopen", System.nanoTime() - start);
			this.info.accept("Opened sealed REALISTIC hydrology " + root + " (" + store.world().seal().identity().policy().getSerializedName()
				+ ", " + store.seeded().size() + " imported landmasses)"
				+ (vectors != null && vectors.reused() > 0 ? " reusedVectorChecks=" + vectors.reused() : ""));
			if (store.world().prodAlgorithmVersion() != StoredFormFiles.PROD_ALGORITHM_VERSION) {
				this.info.accept("This world was begun by an older build (producer " + store.world().prodAlgorithmVersion()
					+ "). Its stored landmasses keep their rivers; the others are computed by this build (producer " + StoredFormFiles.PROD_ALGORITHM_VERSION + ")");
			}
			return store;
		} catch (UnsupportedArtifactVersionException version) {
			throw unsupportedBundle(version);
		} catch (IOException failure) {
			throw damaged(root, failure.getMessage(), failure);
		}
	}

	// A world snapshot can carry an explicit in-game override. Never derive exploration from the prepared islands.
	private static FastMode initialExplorationMode(WorldFluvialBundleVerifier.VerifiedV4 verified, boolean exploreInFull) {
		var manifest = verified.manifest();
		FastMode saved = verified.canonical().fastMode();
		if (manifest.identity().policy() == FluvialWorldPolicy.PRECOMPUTED_SET_ONLY) return saved;
		if (manifest.source() == WorldFluvialManifestV4.Source.WORLD_SNAPSHOT && saved != FastMode.PRESET) return saved;
		return exploreInFull ? FastMode.STANDARD : FastMode.FAST;
	}

	private void importSnapshot(Path root, ImportIdentity identity, VerifiedBundleSource source, VerifiedBundle bundle, FastMode explorationMode,
		BundleCheckProgress progress)
		throws FluvialOverlayUnavailableException {
		long start = System.nanoTime();
		var selected = bundle.binding();
		var verified = bundle.metadata();
		BundleSource payload = progress == BundleCheckProgress.NONE ? source::openVerified : new ProgressSource(source::openVerified, progress);
		Path staging = null;
		try {
			var codecs = HydrologyArtifactCodecs.production();
			Files.createDirectories(root.getParent());
			staging = Files.createTempDirectory(root.getParent(), "." + root.getFileName() + ".import-");
			var creation = LandmassStore.createSealed(staging, identity.repository(), identity.initialNodeBudget(), bundle.seal());
			// Large frames are copied with the exact first-pass digest, one private file at a time.
			try (var geometryStore = creation.geometryStore(identity.domain())) {
				int outlines = 0;
				for (var ref : verified.canonical().geometry().values()) {
					String name = ref.key().fileName();
					Path frame = staging.resolve(name);
					copyVerifiedFrame(payload, name, frame);
					var geometry = WorldFluvialBundleVerifier.readGeometry(ignored -> Files.newInputStream(frame),
						ref.key(), identity.transport().seed(), identity.domain(),
						codecs, WorldFluvialBundleVerifier.bound(ref, LandmassStore.LIMITS), ref);
					geometryStore.publishVerifiedFrame(geometry, frame);
					progress.outlineFiles(++outlines);
				}
			}
			int ordinal = 0;
			for (var island : verified.manifest().islands()) {
				String raster = island.raster().key().fileName(), vectors = island.vectors().key().fileName();
				copyVerifiedFrame(payload, raster, creation.directory().resolve(raster));
				copyVerifiedFrame(payload, vectors, creation.directory().resolve(vectors));
				if (island.rills() != null) {
					String rills = island.rills().key().fileName();
					copyVerifiedFrame(payload, rills, creation.directory().resolve(rills));
				}
				creation.seed(bundle.seeds().get(ordinal++));
				progress.landmasses(ordinal);
			}
			creation.finish(explorationMode);
			Path proof = Files.createDirectory(staging.resolve(IMPORT_PROOF));
			Files.write(proof.resolve(WorldFluvialBinding.FILE_NAME), selected.encoded(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			String manifest = selected.binding().manifestKey().fileName();
			copyVerifiedFrame(source::openVerified, manifest, proof.resolve(manifest));
			copyVerifiedFrame(source::openVerified, CanonicalLandmassFile.FILE_NAME, proof.resolve(CanonicalLandmassFile.FILE_NAME));
			if (verified.dispatch() != null) {
				Files.write(proof.resolve(PreparationDispatchFile.FILE_NAME), verified.dispatch().bytes(),
					StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			}
			progress.phase("copy", System.nanoTime() - start);
			stopIfCancelled(progress);
			start = System.nanoTime();
			var staged = LandmassStore.openSealed(staging, identity.repository(), identity.domain(), identity.transport(), this.warn);
			verifyImportProof(staging, staged);
			progress.committing();
			stopIfCancelled(progress);
			WorldInitializationReceipt.stage(staging, staged.world());
			if (Files.exists(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("A committed landscape appeared during import");
			Files.move(staging, root, StandardCopyOption.ATOMIC_MOVE);
			LandmassStore.settle(root);
			progress.phase("staging", System.nanoTime() - start);
		} catch (VerifiedBundleSource.Changed changed) {
			throw damaged(root, "the selected REALISTIC datapack is invalid: " + changed.getMessage(), changed);
		} catch (UnsupportedArtifactVersionException version) {
			throw unsupportedBundle(version);
		} catch (AtomicMoveNotSupportedException unsupported) {
			throw damaged(root, "atomic installation of the landscape is unavailable", unsupported);
		} catch (IOException | RuntimeException failure) {
			stopIfCancelled(progress);
			throw damaged(root, "cannot install the verified REALISTIC datapack: " + failure.getMessage(), failure);
		} finally {
			if (staging != null) deleteStaging(staging);
		}
	}

	private static void copyVerifiedFrame(BundleSource source, String name, Path target) throws IOException {
		try (var input = source.open(name);
			var output = FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			input.transferTo(Channels.newOutputStream(output));
			output.force(true);
		}
	}

	private static void verifyImportProof(Path root, LandmassStore store) throws IOException, FluvialOverlayUnavailableException {
		Path proof = root.resolve(IMPORT_PROOF);
		var seal = store.world().seal();
		WorldFluvialBinding binding;
		try (var input = Files.newInputStream(ordinaryFile(proof, WorldFluvialBinding.FILE_NAME))) {
			byte[] encoded = input.readNBytes(WorldFluvialBinding.MAXIMUM_BYTES + 1);
			if (!seal.bindingDigest().equals(ArtifactFingerprint.hash(encoded))) throw new IOException("The saved import binding has changed");
			binding = WorldFluvialBinding.deserializeCommitted(encoded, store.world().prodAlgorithmVersion());
		}
		FluvialTransportIdentities.requireMatch(binding.transportIdentity(), seal.identity());
		var codecs = HydrologyArtifactCodecs.production();
		var verified = WorldFluvialBundleVerifier.readV4(null, binding, name -> Files.newInputStream(ordinaryFile(proof, name)), codecs, LandmassStore.LIMITS);
		var named = verified.manifest().islands();
		var seeded = store.seeded();
		if (seeded.size() != named.size()) throw new IOException("The committed READY coverage count differs from its manifest");
		var artifacts = HydrologyArtifactStore.at(store.directory(), LandmassStore.LIMITS, codecs, CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD);
		for (int index = 0; index < seeded.size(); index++) {
			var entry = seeded.get(index);
			var island = named.get(index);
			var descriptor = entry.descriptor();
			var prepared = verified.canonical().prepared().get(island.domainId());
			var expected = prepared.descriptor();
			if (!entry.domainId().equals(island.domainId()) || entry.nodeBudget() != island.nodeBudget()
				|| !entry.lattice().equals(island.lattice()) || !entry.ownedBox().equals(island.ownedBox())
				|| entry.enclosed() != island.enclosed() || !entry.profile().equals(prepared.profile())
				|| !Arrays.equals(entry.riverContinents(), island.riverContinents().stream().mapToLong(Long::longValue).toArray())
				|| descriptor == null || !descriptor.id().equals(expected.id()) || descriptor.contentHash() != expected.contentHash()
				|| !entry.storedForm().storedFormHash().equals(island.storedFormHash())
				|| !entry.storedForm().raster().equals(island.raster().key()) || !entry.storedForm().vectors().equals(island.vectors().key())
				|| !Objects.equals(entry.rills(), island.rills() == null ? null : island.rills().key())) {
				throw new IOException("The committed READY entry differs from its manifest: " + entry.domainId());
			}
			WorldFluvialBundleVerifier.requireEnvelope(island.raster(), artifacts.verifyRequired(island.raster().key(), null));
			WorldFluvialBundleVerifier.requireEnvelope(island.vectors(), artifacts.verifyRequired(island.vectors().key(), null));
			if (island.rills() != null) {
				WorldFluvialBundleVerifier.requireEnvelope(island.rills(), artifacts.verifyRequired(island.rills().key(), null));
			}
		}
		for (var ref : verified.canonical().geometry().values()) {
			WorldFluvialBundleVerifier.requireEnvelope(ref, artifacts.verifyRequired(ref.key(), null));
		}
		readPreparationDispatch(store);
	}

	private static Path ordinaryFile(Path directory, String name) throws IOException {
		Path file = directory.resolve(name);
		if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
			throw new IOException("The committed import proof is missing " + name);
		}
		return file;
	}

	private static FluvialOverlayUnavailableException unsupportedBundle(UnsupportedArtifactVersionException version) throws FluvialOverlayUnavailableException {
		LandmassStore.checkOpenMemory(version);
		VersionDirection direction = version.foundVersion() > version.supportedVersion() ? VersionDirection.NEWER : VersionDirection.OLDER;
		return FluvialOverlayUnavailableException.unsupportedVersion(version.getMessage() + " Use a matching preset datapack.", direction);
	}

	private static FluvialOverlayUnavailableException otherLayout(Path root) throws FluvialOverlayUnavailableException {
		int older = 0, newer = 0;
		try (var children = Files.newDirectoryStream(root)) {
			for (Path child : children) {
				String name = child.getFileName().toString();
				if (name.matches("v[1-9][0-9]{0,8}") && Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
					int version = Integer.parseInt(name.substring(1));
					older = version < LandmassStore.LAYOUT_VERSION ? Math.max(older, version) : older;
					newer = version > LandmassStore.LAYOUT_VERSION ? Math.max(newer, version) : newer;
				}
			}
		} catch (IOException unreadable) {
			return damaged(root, "cannot inspect its committed layout", unreadable);
		}
		if (newer == 0 && older == 0) return damaged(root, "its store layout is incomplete", null);
		VersionDirection direction = newer != 0 ? VersionDirection.NEWER : VersionDirection.OLDER;
		int found = newer != 0 ? newer : older;
		return FluvialOverlayUnavailableException.unsupportedVersion("The landscape in " + root + " has store version " + found
			+ " (this build reads " + LandmassStore.LAYOUT_VERSION + ")", direction);
	}

	private static FluvialOverlayUnavailableException damaged(Path root, String detail, @Nullable Throwable cause) throws FluvialOverlayUnavailableException {
		if (cause != null) LandmassStore.checkOpenMemory(cause);
		return new FluvialOverlayUnavailableException(Reason.CORRUPT, "The REALISTIC landscape in " + root + " is unavailable: " + detail
			+ ". Restore its matching committed store or prepare a fresh world.", cause);
	}

	/** Delete only the current import's private staging directory. */
	private void deleteStaging(Path staging) {
		if (!Files.isDirectory(staging, LinkOption.NOFOLLOW_LINKS)) return;
		try (var paths = Files.walk(staging)) {
			for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
		} catch (IOException failure) {
			this.warn.accept("Could not remove unused landscape staging " + staging + ": " + failure.getMessage());
		}
	}

	private static ResourceLocation resource(String name) {
		return ResourceLocation.fromNamespaceAndPath("reterraforged", BUNDLE_RESOURCE + name);
	}

	/** Resolve all hydrology files from the one pack that supplied the winning binding. */
	private static final class PackBundle implements BundleSource {
		private final ResourceManager resources;
		private @Nullable Resource binding;

		private PackBundle(ResourceManager resources) {
			this.resources = resources;
		}

		private Resource binding() throws IOException {
			if (this.binding == null) {
				this.binding = this.resources.getResource(resource(WorldFluvialBinding.FILE_NAME))
					.orElseThrow(() -> new FileNotFoundException(WorldFluvialBinding.FILE_NAME));
			}
			return this.binding;
		}

		@Override
		public InputStream open(String fileName) throws IOException {
			var binding = this.binding();
			if (WorldFluvialBinding.FILE_NAME.equals(fileName)) return binding.open();
			String pack = binding.sourcePackId();
			for (var resource : this.resources.getResourceStack(resource(fileName))) {
				if (pack.equals(resource.sourcePackId())) return resource.open();
			}
			throw new FileNotFoundException("Missing from fluvial binding's pack: " + fileName);
		}

		@Override
		public Set<String> names() throws IOException {
			String pack = this.binding().sourcePackId();
			Set<String> names = new HashSet<>();
			var stacks = this.resources.listResourceStacks("fluvial_bundle", id -> "reterraforged".equals(id.getNamespace()));
			for (var entry : stacks.entrySet()) {
				String relative = entry.getKey().getPath();
				for (var resource : entry.getValue()) {
					if (!pack.equals(resource.sourcePackId())) continue;
					if (!relative.startsWith(BUNDLE_RESOURCE)) throw new IOException("Invalid resource in the fluvial bundle: " + relative);
					names.add(relative.substring(BUNDLE_RESOURCE.length()));
				}
			}
			return names;
		}
	}
}
