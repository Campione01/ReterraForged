package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.FileNotFoundException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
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
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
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

	private final Function<FluvialOverlayRequest, BundleSource> bundles;
	private final int cacheTiles;
	private final Consumer<String> info;
	private final Consumer<String> warn;

	public WorldFluvialRepositoryLoader(Function<FluvialOverlayRequest, BundleSource> bundles, int cacheTiles, Consumer<String> info, Consumer<String> warn) {
		this.bundles = bundles;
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

	@Override
	public synchronized FluvialOverlay load(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		return this.seededOverlay(this.resolve(request));
	}

	@Override
	public synchronized Loaded open(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		var store = this.resolve(request);
		if (request.noises() == null || store.world().seal().identity().policy() == FluvialWorldPolicy.PRECOMPUTED_SET_ONLY) {
			var overlay = this.seededOverlay(store);
			return new Loaded(overlay, new FixedSession(store, overlay, FluvialWorldSession.exports(store, request)));
		}
		try {
			var exploration = ExploredLandscape.open(store, request, this.cacheTiles, this.info, this.warn);
			return new Loaded(exploration.overlay(), exploration);
		} catch (IOException failure) {
			throw damaged(store.root(), "cannot open the committed coverage", failure);
		}
	}

	public synchronized void verify(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		this.resolve(request);
	}

	public synchronized void verify(FluvialOverlayRequest request, ImportProgress progress) throws FluvialOverlayUnavailableException {
		this.resolve(request, progress);
	}

	public enum ImportStage { COPYING, VERIFYING, INSTALLING }

	/** Payload counts are per stage. INSTALLING is indeterminate until the sealed store and receipt are verified. */
	@FunctionalInterface
	public interface ImportProgress {
		ImportProgress NONE = (stage, done, total) -> {};

		void update(ImportStage stage, int done, int total);
	}

	/** What the checks without landmass payloads found: the binding that decides, and the payload work behind it. */
	public record BundleHeader(ArtifactFingerprint binding, int outlineFiles, int landmasses, long payloadBytes) {}

	/** Follows a payload pass and can stop it: {@link #cancelled()} is asked before each payload and as its bytes are read. */
	public interface BundleCheckProgress {
		BundleCheckProgress NONE = new BundleCheckProgress() {};

		default void started(BundleHeader header) {}

		default void outlineFiles(int done) {}

		default void landmasses(int done) {}

		default void bytes(long read) {}

		default boolean cancelled() {
			return false;
		}
	}

	/**
	 * The checks of {@link #verifyBundle} that open no landmass payload: the binding and its identity, the manifest, the
	 * canonical preset, the declared limits and the exact resource names. They read a few small files.
	 */
	public synchronized BundleHeader verifyBundleHeader(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		Path root = requestRoot(request);
		return this.readHeader(request, root, importIdentity(request, root)).header();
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
		Path root = requestRoot(request);
		this.validateBundle(request, root, importIdentity(request, root), progress);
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

	private record VerifiedBundle(SelectedBinding binding, WorldFluvialBundleVerifier.VerifiedV4 metadata, List<LandmassStore.VerifiedSeed> seeds) {}

	private record Header(BundleSource source, SelectedBinding binding, WorldFluvialBundleVerifier.VerifiedV4 metadata, BundleHeader header) {}

	private Header readHeader(FluvialOverlayRequest request, Path root, ImportIdentity identity) throws FluvialOverlayUnavailableException {
		return this.readHeader(request, root, identity, this.bundles.apply(request));
	}

	private Header readHeader(FluvialOverlayRequest request, Path root, ImportIdentity identity, BundleSource source)
		throws FluvialOverlayUnavailableException {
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
			}
			return new Header(source, selected, verified, new BundleHeader(ArtifactFingerprint.hash(selected.encoded()),
				verified.canonical().geometry().size(), verified.manifest().islands().size(), payload));
		} catch (UnsupportedArtifactVersionException version) {
			throw unsupportedBundle(version);
		} catch (IOException | RuntimeException failure) {
			throw damaged(root, "the selected REALISTIC datapack is invalid: " + failure.getMessage(), failure);
		}
	}

	private VerifiedBundle validateBundle(FluvialOverlayRequest request, Path root, ImportIdentity identity, BundleCheckProgress progress)
		throws FluvialOverlayUnavailableException {
		Header header = this.readHeader(request, root, identity);
		return this.validateBundle(header, root, identity, progress, header.source());
	}

	private VerifiedBundle validateBundle(Header header, Path root, ImportIdentity identity, BundleCheckProgress progress, BundleSource payloadSource)
		throws FluvialOverlayUnavailableException {
		progress.started(header.header());
		BundleSource source = new ProgressSource(payloadSource, progress, new AtomicLong());
		SelectedBinding selected = header.binding();
		var verified = header.metadata();
		try {
			var codecs = HydrologyArtifactCodecs.production();
			var prepared = verified.canonical().prepared();
			var seal = new WorldRecord.Seal(identity.transport(), ArtifactFingerprint.hash(selected.encoded()));
			var coverage = LandmassStore.seedValidation(identity.repository(), identity.initialNodeBudget(), seal);
			var geometry = new WorldFluvialBundleVerifier.GeometryReferences(prepared);
			var geometryFrames = verified.canonical().geometry();
			GeodesicOwnershipStore.VerifiedGeometrySource frames = key -> {
				var ref = geometryFrames.get(key);
				return WorldFluvialBundleVerifier.readGeometry(source::open, key, identity.transport().seed(),
					identity.domain(), codecs, WorldFluvialBundleVerifier.bound(ref, LandmassStore.LIMITS), ref);
			};
			var geometryPages = new GeodesicOwnershipStore.BundleValidation(coverage.identityKey(), frames);
			int outlines = 0;
			for (var key : geometryFrames.keySet()) {
				var owned = frames.read(key);
				geometry.verify(owned);
				geometryPages.add(owned);
				progress.outlineFiles(++outlines);
			}
			geometry.requireAnchors();
			var seeds = new ArrayList<LandmassStore.VerifiedSeed>();
			for (var island : verified.manifest().islands()) {
				try (var raster = source.open(island.raster().key().fileName());
					var vectors = source.open(island.vectors().key().fileName())) {
					var form = StoredFormFiles.readVerified(frame(raster, island.raster()), frame(vectors, island.vectors()),
						codecs, rasterHeader -> coverage.requireRaster(island, rasterHeader));
					seeds.add(coverage.verify(seeds.size(), island, prepared.get(island.domainId()).descriptor(), form));
				}
				progress.landmasses(seeds.size());
			}
			return new VerifiedBundle(selected, verified, List.copyOf(seeds));
		} catch (UnsupportedArtifactVersionException version) {
			stopIfCancelled(progress);
			throw unsupportedBundle(version);
		} catch (IOException | RuntimeException failure) {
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

	/** The bundle's payload streams, counted for {@code progress} and stopped once it is cancelled. */
	private record ProgressSource(BundleSource source, BundleCheckProgress progress, AtomicLong read) implements BundleSource {
		@Override
		public InputStream open(String fileName) throws IOException {
			stopIfCancelled(this.progress);
			return new FilterInputStream(this.source.open(fileName)) {
				@Override
				public int read() throws IOException {
					stopIfCancelled(ProgressSource.this.progress);
					int value = super.read();
					if (value >= 0) ProgressSource.this.count(1);
					return value;
				}

				@Override
				public int read(byte[] buffer, int offset, int length) throws IOException {
					stopIfCancelled(ProgressSource.this.progress);
					int count = super.read(buffer, offset, length);
					if (count > 0) ProgressSource.this.count(count);
					return count;
				}

				@Override
				public long skip(long count) throws IOException {
					stopIfCancelled(ProgressSource.this.progress);
					long skipped = super.skip(count);
					if (skipped > 0) ProgressSource.this.count(skipped);
					return skipped;
				}
			};
		}

		@Override
		public Set<String> names() throws IOException {
			return this.source.names();
		}

		private void count(long bytes) {
			this.progress.bytes(this.read.addAndGet(bytes));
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
				islands.add(store.open(entry, this.cacheTiles).island());
			} catch (StoredLandmassException failure) {
				throw damaged(store.root(), "cannot open sealed landmass " + entry.domainId() + ": " + failure.detail(), failure);
			}
		}
		return new RealisticFluvialOverlay(islands, store.identity().unitsPerNormalized());
	}

	private record FixedSession(LandmassStore store, RealisticFluvialOverlay overlay, HydrologyDatapackExport exportService) implements FluvialWorldSession {
		@Override
		public void close() {
			this.exportService.close();
			this.overlay.release();
		}
	}

	private LandmassStore resolve(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		return this.resolve(request, ImportProgress.NONE);
	}

	private LandmassStore resolve(FluvialOverlayRequest request, ImportProgress progress) throws FluvialOverlayUnavailableException {
		Path root = requestRoot(request);
		boolean committed = Files.exists(root, LinkOption.NOFOLLOW_LINKS);
		if (committed && !Files.isDirectory(LandmassStore.directory(root), LinkOption.NOFOLLOW_LINKS)) throw otherLayout(root);
		if (!committed && WorldInitializationReceipt.exists(root)) throw damaged(root, "the initialized landscape store is missing", null);
		var identity = importIdentity(request, root);
		long importStarted = !committed && progress != ImportProgress.NONE ? System.nanoTime() : 0;
		if (!committed) this.importSnapshot(root, identity, request, progress);
		try {
			var store = LandmassStore.openSealed(root, identity.repository(), identity.domain(), identity.transport(), this.warn);
			WorldInitializationReceipt.require(root, store.world());
			verifyImportProof(root, store);
			this.info.accept("Opened sealed REALISTIC hydrology " + root + " (" + store.world().seal().identity().policy().getSerializedName()
				+ ", " + store.seeded().size() + " imported landmasses)");
			if (importStarted != 0) this.info.accept("Installed REALISTIC hydrology in " + (System.nanoTime() - importStarted) / 1_000_000 + " ms");
			return store;
		} catch (IOException failure) {
			throw damaged(root, failure.getMessage(), failure);
		}
	}

	private void importSnapshot(Path root, ImportIdentity identity, FluvialOverlayRequest request, ImportProgress progress) throws FluvialOverlayUnavailableException {
		BundleSource source = this.bundles.apply(request);
		Path staging = null;
		try {
			var header = this.readHeader(request, root, identity, source);
			var selected = header.binding();
			var metadata = header.metadata();
			var codecs = HydrologyArtifactCodecs.production();
			Files.createDirectories(root.getParent());
			staging = Files.createTempDirectory(root.getParent(), "." + root.getFileName() + ".import-");
			var creation = LandmassStore.createSealed(staging, identity.repository(), identity.initialNodeBudget(),
				new WorldRecord.Seal(identity.transport(), ArtifactFingerprint.hash(selected.encoded())));
			var artifacts = creation.artifacts();
			// Import the exact payload frames into private staging first; semantic checks then read the staged bytes that will be installed.
			int outlines = metadata.canonical().geometry().size();
			int landmasses = metadata.manifest().islands().size();
			int copies = outlines + 2 * landmasses;
			int copied = 0;
			long copyingStarted = System.nanoTime();
			progress.update(ImportStage.COPYING, copied, copies);
			for (var ref : metadata.canonical().geometry().values()) {
				importArtifact(source, artifacts, ref);
				progress.update(ImportStage.COPYING, ++copied, copies);
			}
			for (var island : metadata.manifest().islands()) {
				importArtifact(source, artifacts, island.raster());
				progress.update(ImportStage.COPYING, ++copied, copies);
				importArtifact(source, artifacts, island.vectors());
				progress.update(ImportStage.COPYING, ++copied, copies);
			}
			long copyingNanos = System.nanoTime() - copyingStarted;
			BundleSource stagedArtifacts = artifactSource(artifacts);
			int checks = outlines + landmasses;
			long verifyingStarted = System.nanoTime();
			progress.update(ImportStage.VERIFYING, 0, checks);
			VerifiedBundle bundle = this.validateBundle(header, root, identity, new BundleCheckProgress() {
				@Override
				public void outlineFiles(int done) {
					progress.update(ImportStage.VERIFYING, done, checks);
				}

				@Override
				public void landmasses(int done) {
					progress.update(ImportStage.VERIFYING, outlines + done, checks);
				}
			}, stagedArtifacts);
			long verifyingNanos = System.nanoTime() - verifyingStarted;
			long installingStarted = System.nanoTime();
			progress.update(ImportStage.INSTALLING, 0, 0);
			var verified = bundle.metadata();
			try (var geometryStore = creation.geometryStore(identity.domain())) {
				for (var ref : verified.canonical().geometry().values()) {
					var geometry = WorldFluvialBundleVerifier.readGeometry(stagedArtifacts::open, ref.key(), identity.transport().seed(), identity.domain(),
						codecs, WorldFluvialBundleVerifier.bound(ref, LandmassStore.LIMITS), ref);
					geometryStore.publish(geometry);
				}
			}
			for (var seed : bundle.seeds()) creation.seed(seed);
			creation.finish();
			Path proof = Files.createDirectory(staging.resolve(IMPORT_PROOF));
			Files.write(proof.resolve(WorldFluvialBinding.FILE_NAME), selected.encoded(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			copyMetadata(source, selected.binding().manifestKey().fileName(), proof, verified.manifestBytes());
			copyMetadata(source, CanonicalLandmassFile.FILE_NAME, proof, verified.canonicalBytes());
			if (verified.dispatch() != null) {
				Files.write(proof.resolve(PreparationDispatchFile.FILE_NAME), verified.dispatch().bytes(),
					StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			}
			var staged = LandmassStore.openSealed(staging, identity.repository(), identity.domain(), identity.transport(), this.warn);
			verifyImportProof(staging, staged);
			if (Files.exists(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("A committed landscape appeared during import");
			Files.move(staging, root, StandardCopyOption.ATOMIC_MOVE);
			LandmassStore.settle(root);
			WorldInitializationReceipt.publish(root, staged.world());
			this.info.accept("REALISTIC hydrology import stages: copyingMs=" + millis(copyingNanos)
				+ " verifyingMs=" + millis(verifyingNanos) + " installingMs=" + millis(System.nanoTime() - installingStarted));
		} catch (UnsupportedArtifactVersionException version) {
			throw unsupportedBundle(version);
		} catch (AtomicMoveNotSupportedException unsupported) {
			throw damaged(root, "atomic installation of the landscape is unavailable", unsupported);
		} catch (IOException | RuntimeException failure) {
			throw damaged(root, "cannot install the verified REALISTIC datapack: " + failure.getMessage(), failure);
		} finally {
			if (staging != null) deleteStaging(staging);
		}
	}

	private static long millis(long nanos) {
		return nanos / 1_000_000L;
	}

	private static BundleSource artifactSource(HydrologyArtifactStore artifacts) {
		return name -> {
			if (name.isBlank() || name.equals(".") || name.equals("..") || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) {
				throw new IOException("Invalid staged hydrology artifact name: " + name);
			}
			Path path = artifacts.directory().resolve(name);
			if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new FileNotFoundException(name);
			return Files.newInputStream(path);
		};
	}

	private static void importArtifact(BundleSource source, HydrologyArtifactStore store, WorldFluvialManifestV4.EnvelopeRef ref) throws IOException {
		try (var input = source.open(ref.key().fileName())) {
			var bounded = new ArtifactStreams.BoundedInput(input, ArtifactStreams.HEADER_BYTES + ref.encodedBytes());
			var imported = store.importVerified(ref.key(), bounded);
			if (bounded.remaining() != 0 || input.read() != -1) {
				throw new IOException("The referenced artifact frame has a different transport length: " + ref.key().fileName());
			}
			WorldFluvialBundleVerifier.requireEnvelope(ref, imported);
		}
	}

	private static void copyMetadata(BundleSource source, String name, Path target, long maximum) throws IOException {
		try (var input = source.open(name);
			var output = Files.newOutputStream(target.resolve(name), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			byte[] buffer = new byte[8192];
			long total = 0;
			int count;
			while ((count = input.read(buffer)) != -1) {
				total += count;
				if (total > maximum) throw new IOException("Import proof exceeds its size limit: " + name);
				output.write(buffer, 0, count);
			}
		}
	}

	private static void verifyImportProof(Path root, LandmassStore store) throws IOException, FluvialOverlayUnavailableException {
		Path proof = root.resolve(IMPORT_PROOF);
		var seal = store.world().seal();
		WorldFluvialBinding binding;
		try (var input = Files.newInputStream(ordinaryFile(proof, WorldFluvialBinding.FILE_NAME))) {
			byte[] encoded = input.readNBytes(WorldFluvialBinding.MAXIMUM_BYTES + 1);
			if (!seal.bindingDigest().equals(ArtifactFingerprint.hash(encoded))) throw new IOException("The saved import binding has changed");
			binding = WorldFluvialBinding.deserializeCurrent(encoded);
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
			var expected = verified.canonical().prepared().get(island.domainId()).descriptor();
			if (!entry.domainId().equals(island.domainId()) || entry.nodeBudget() != island.nodeBudget()
				|| !entry.lattice().equals(island.lattice()) || !entry.ownedBox().equals(island.ownedBox())
				|| entry.enclosed() != island.enclosed()
				|| !Arrays.equals(entry.riverContinents(), island.riverContinents().stream().mapToLong(Long::longValue).toArray())
				|| descriptor == null || !descriptor.id().equals(expected.id()) || descriptor.contentHash() != expected.contentHash()
				|| !entry.storedForm().storedFormHash().equals(island.storedFormHash())
				|| !entry.storedForm().raster().equals(island.raster().key()) || !entry.storedForm().vectors().equals(island.vectors().key())) {
				throw new IOException("The committed READY entry differs from its manifest: " + entry.domainId());
			}
			WorldFluvialBundleVerifier.requireEnvelope(island.raster(), artifacts.verifyRequired(island.raster().key(), null));
			WorldFluvialBundleVerifier.requireEnvelope(island.vectors(), artifacts.verifyRequired(island.vectors().key(), null));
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

	private static FluvialOverlayUnavailableException unsupportedBundle(UnsupportedArtifactVersionException version) {
		VersionDirection direction = version.foundVersion() > version.supportedVersion() ? VersionDirection.NEWER : VersionDirection.OLDER;
		return FluvialOverlayUnavailableException.unsupportedVersion(version.getMessage() + " Use a matching preset datapack.", direction);
	}

	private static FluvialOverlayUnavailableException otherLayout(Path root) {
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

	private static FluvialOverlayUnavailableException damaged(Path root, String detail, Throwable cause) {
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
