package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;

public final class HydrologyArtifactStore {
	public static final int STORE_VERSION = 2;

	@FunctionalInterface
	interface AtomicReplacement {
		void move(Path source, Path target) throws IOException;
	}

	/** Reads the file a store holds under a key in full, and throws where that is not the content the key names. */
	@FunctionalInterface
	public interface ContentReader {
		void read(ArtifactKey key) throws IOException;
	}

	private static final AtomicReplacement ATOMIC_REPLACEMENT =
		(source, target) -> Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);

	public enum Mode {
		PREVIEW,
		WORLD
	}

	private final Path directory;
	private final ArtifactLimits limits;
	private final ArtifactCompressionRegistry compressions;
	private final CompressionCodec preferredCodec;
	private final Mode mode;
	private final HydrologyArtifactStore stagingOwner;
	private @Nullable FileChannel stagingLock;
	private final AtomicReplacement replacement;
	private final HydrologyPreviewCache previewCache;
	private final @Nullable MessageDigest requiredReadDigest;
	private final ConcurrentMap<ArtifactKey, CompletableFuture<?>> inFlight = new ConcurrentHashMap<>();
	private Set<String> pins = Set.of();

	public HydrologyArtifactStore(Path root, ArtifactLimits limits, ArtifactCompressionRegistry compressions, CompressionCodec preferredCodec) throws IOException {
		this(root, limits, compressions, preferredCodec, Mode.PREVIEW);
	}

	/** WORLD opens an existing repository without mutating it. Import into a separate writable staging store before publication. */
	public HydrologyArtifactStore(Path root, ArtifactLimits limits, ArtifactCompressionRegistry compressions, CompressionCodec preferredCodec, Mode mode) throws IOException {
		this(versioned(root), limits, compressions, preferredCodec, mode, null, ATOMIC_REPLACEMENT);
	}

	HydrologyArtifactStore(Path root, ArtifactLimits limits, ArtifactCompressionRegistry compressions, CompressionCodec preferredCodec, Mode mode,
		AtomicReplacement replacement) throws IOException {
		this(versioned(root), limits, compressions, preferredCodec, mode, null, replacement);
	}

	/**
	 * A store over {@code directory} itself instead of a versioned root: the landmass store keeps the same envelopes in a layout
	 * directory of its own. WORLD never changes the directory; PREVIEW creates it and writes to it.
	 */
	public static HydrologyArtifactStore at(Path directory, ArtifactLimits limits, ArtifactCompressionRegistry compressions, CompressionCodec preferredCodec, Mode mode) throws IOException {
		return new HydrologyArtifactStore(directory, limits, compressions, preferredCodec, mode, null, ATOMIC_REPLACEMENT);
	}

	private static Path versioned(Path root) {
		return root == null ? null : root.resolve("v" + STORE_VERSION);
	}

	private HydrologyArtifactStore(Path directory, ArtifactLimits limits, ArtifactCompressionRegistry compressions, CompressionCodec preferredCodec,
		Mode mode, HydrologyArtifactStore stagingOwner, AtomicReplacement replacement) throws IOException {
		this(directory, limits, compressions, preferredCodec, mode, stagingOwner, replacement, null);
	}

	/** A private reader for a single vector validation. Hash the exact serialized bytes supplied to the decoder. */
	public HydrologyArtifactStore digestingRequiredRead(MessageDigest digest) throws IOException {
		return new HydrologyArtifactStore(this.directory, this.limits, this.compressions, this.preferredCodec, Mode.WORLD, null,
			this.replacement, digest);
	}

	private HydrologyArtifactStore(Path directory, ArtifactLimits limits, ArtifactCompressionRegistry compressions, CompressionCodec preferredCodec,
		Mode mode, HydrologyArtifactStore stagingOwner, AtomicReplacement replacement, @Nullable MessageDigest requiredReadDigest) throws IOException {
		this.requiredReadDigest = requiredReadDigest;
		if (directory == null || limits == null || compressions == null || preferredCodec == null || mode == null) {
			throw new IllegalArgumentException("Artifact store configuration cannot be null");
		}
		this.directory = directory;
		this.limits = limits;
		this.compressions = compressions;
		this.preferredCodec = preferredCodec;
		this.mode = mode;
		this.stagingOwner = stagingOwner;
		this.replacement = Objects.requireNonNull(replacement);
		this.previewCache = stagingOwner == null ? HydrologyPreviewCache.forStore(directory) : null;
		if (this.mode == Mode.PREVIEW) {
			Files.createDirectories(this.directory);
			if (this.previewCache != null) {
				this.previewCache.cleanStaging();
				this.previewCache.enforceQuota(HydrologyPreviewCache.QUOTA_BYTES);
			}
		}
	}

	public Path directory() {
		return this.directory;
	}

	public HydrologyArtifactStore createStaging() throws IOException {
		this.requireWritable();
		Path parent = this.directory.toAbsolutePath().getParent().toRealPath();
		Path stagingRoot = Files.createTempDirectory(parent, HydrologyPreviewCache.STAGING);
		FileChannel lock = null;
		try {
			if (this.previewCache != null) {
				this.previewCache.activeStages.add(stagingRoot);
				lock = FileChannel.open(stagingRoot.resolve(HydrologyPreviewCache.OWNER), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
				if (lock.tryLock() == null) throw new IOException("Preview staging directory in use");
			}
			var staging = new HydrologyArtifactStore(versioned(stagingRoot), this.limits, this.compressions, this.preferredCodec, Mode.PREVIEW, this,
				this.replacement);
			staging.stagingLock = lock;
			return staging;
		} catch (IOException | RuntimeException failure) {
			if (this.previewCache != null) this.previewCache.activeStages.remove(stagingRoot);
			if (lock != null) {
				lock.close();
				deleteOnFailure(stagingRoot.resolve(HydrologyPreviewCache.OWNER), failure);
			}
			deleteOnFailure(stagingRoot, failure);
			throw failure;
		}
	}

	public void publishFrom(HydrologyArtifactStore staging) throws IOException {
		if (staging == null || staging == this) throw new IllegalArgumentException("A separate staging store is required");
		this.requireWritable();
		staging.requireWritable();
		List<Path> files;
		try (var paths = Files.list(staging.directory)) {
			files = paths.filter(Files::isRegularFile)
				.filter(path -> ArtifactKey.isFileName(path.getFileName().toString()))
				.sorted(Comparator.comparing(path -> path.getFileName().toString().contains(".manifest.") ? 1 : 0))
				.toList();
		}
		for (Path source : files) {
			Path target = this.directory.resolve(source.getFileName().toString());
			if (this.previewCache == null) {
				this.replacement.move(source, target);
			} else {
				synchronized (this.previewCache) {
					if (this.isPinned(target)) {
						if (!hasIdenticalTarget(source, target)) throw new IOException("Pinned preview artifact is unavailable");
					} else {
						this.replacement.move(source, target);
					}
				}
			}
		}
	}

	/**
	 * Publishes a run's already verified files, with a raster, vectors and optional rills per island and the manifest last.
	 * The staging store is exclusively owned by the caller and consumed on publication or failure.
	 */
	public synchronized void publishVerified(HydrologyArtifactStore staging, List<ArtifactKey> artifactKeys, ArtifactKey manifestKey) throws IOException {
		this.publishVerified(staging, artifactKeys, manifestKey, List.of());
	}

	/** Canonical export also publishes the verified DOMAIN identities referenced by its prepared landmasses. */
	public synchronized void publishVerified(HydrologyArtifactStore staging, List<ArtifactKey> artifactKeys, ArtifactKey manifestKey,
		List<ArtifactKey> identityKeys) throws IOException {
		this.publishVerified(staging, artifactKeys, manifestKey, identityKeys, Set.of(), null);
	}

	/**
	 * Reused preview members must be verified and leased through publication. The new manifest is always staged.
	 *
	 * @param identityInPlace asked for an identity that this store already holds in other bytes: builds store the same content in different
	 *        forms, and a file that reads stays. Null refuses other bytes, as everywhere else
	 */
	public synchronized void publishVerified(HydrologyArtifactStore staging, List<ArtifactKey> artifactKeys, ArtifactKey manifestKey,
		List<ArtifactKey> identityKeys, Set<ArtifactKey> reused, @Nullable ContentReader identityInPlace) throws IOException {
		if (this.previewCache == null) {
			if (!reused.isEmpty()) throw new IllegalArgumentException("Reused members require a shared preview cache");
			this.publishReady(staging, artifactKeys, manifestKey, identityKeys, reused, identityInPlace);
		} else {
			synchronized (this.previewCache) {
				this.publishReady(staging, artifactKeys, manifestKey, identityKeys, reused, identityInPlace);
			}
		}
	}

	private void publishReady(HydrologyArtifactStore staging, List<ArtifactKey> artifactKeys, ArtifactKey manifestKey,
		List<ArtifactKey> identityKeys, Set<ArtifactKey> reused, @Nullable ContentReader identityInPlace) throws IOException {
		this.requireWritable();
		if (staging == null || staging.stagingOwner != this) {
			throw new IllegalArgumentException("This store did not create the staging store");
		}
		List<Path> installed = new ArrayList<>();
		Path pendingManifest = null;
		try {
			var keys = new ArrayList<>(artifactKeys);
			var identities = List.copyOf(identityKeys);
			Set<String> newPins = publicationNames(keys, manifestKey, identities);
			keys.addAll(identities);
			Path root = staging.requireStagingRoot();
			Path live = root.getParent().resolve(this.directory.getFileName());
			requireDirectDirectory(live);
			requireDirectDirectory(staging.directory);
			var staged = staging.stagedFileNames();
			var reusableNames = new HashSet<String>();
			for (ArtifactKey key : reused) {
				String name = key.fileName();
				if (key.equals(manifestKey) || !newPins.contains(name) || !this.previewCache.pinned(name)
					|| !Files.isRegularFile(live.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
					throw new IOException("Reused preview artifact is unavailable: " + name);
				}
				reusableNames.add(name);
			}
			var available = new HashSet<>(staged);
			available.addAll(reusableNames);
			if (!newPins.equals(available) || !staged.contains(manifestKey.fileName())) {
				throw new IOException("Staging files do not match the publication keys");
			}

			for (ArtifactKey key : keys) {
				if (!staged.contains(key.fileName())) continue;
				Path source = staging.path(key);
				Path target = live.resolve(key.fileName());
				if (identityInPlace != null && key.kind() == ArtifactKind.DOMAIN ? hasIdentityTarget(source, target, key, identityInPlace)
					: hasIdenticalTarget(source, target)) continue;
				Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
				installed.add(target);
			}
			Path source = staging.path(manifestKey);
			Path target = live.resolve(manifestKey.fileName());
			if (!hasIdenticalTarget(source, target)) {
				pendingManifest = Files.createTempFile(live, ".manifest-", ".tmp");
				Files.move(source, pendingManifest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			}
			// Finish staging cleanup before the manifest becomes visible. No fallible operation follows the commit.
			staging.discardStaging();
			if (pendingManifest != null) Files.move(pendingManifest, target, StandardCopyOption.ATOMIC_MOVE);
			if (this.previewCache == null) {
				this.pins = newPins;
			} else {
				this.retainPreviewPins(newPins);
				this.previewCache.enforceQuota(HydrologyPreviewCache.QUOTA_BYTES);
			}
		} catch (IOException | RuntimeException failure) {
			if (pendingManifest != null) deleteOnFailure(pendingManifest, failure);
			for (int i = installed.size() - 1; i >= 0; i--) deleteOnFailure(installed.get(i), failure);
			try {
				staging.discardStaging();
			} catch (IOException | RuntimeException cleanupFailure) {
				failure.addSuppressed(cleanupFailure);
			}
			throw failure;
		}
	}

	synchronized boolean retainPreviewReady(Set<ArtifactKey> keys, long epoch) {
		synchronized (this.previewCache) {
			if (epoch != this.previewCache.epoch()) return false;
			this.retainPreviewPins(keys.stream().map(ArtifactKey::fileName).collect(Collectors.toUnmodifiableSet()));
			return true;
		}
	}

	private void retainPreviewPins(Set<String> names) {
		var retained = new HashSet<>(this.pins);
		retained.addAll(names);
		this.pins = Set.copyOf(retained);
		this.previewCache.setPins(this, this.pins);
	}

	<T> void writeOptionalPreview(ArtifactKey key, T value, ArtifactSerializer<T> serializer, long epoch) throws IOException {
		this.requireWritable();
		this.writeWithCompression(key, value, serializer, this.compressions.require(CompressionCodec.DEFLATE), epoch);
	}

	/** Removes only a staging directory created by createStaging, not a preview or world repository. */
	public synchronized void discardStaging() throws IOException {
		try {
			Path root;
			try (var lock = this.stagingLock) {
				root = this.requireStagingRoot();
				if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return;
				deleteStagedFiles(this.directory);
			}
			if (this.stagingLock != null) Files.deleteIfExists(root.resolve(HydrologyPreviewCache.OWNER));
			Files.delete(root);
		} finally {
			if (this.stagingLock != null) this.stagingOwner.previewCache.activeStages.remove(this.directory.getParent());
		}
	}

	static void deleteStagedFiles(Path directory) throws IOException {
		if (!Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
			requireDirectDirectory(directory);
			try (var paths = Files.newDirectoryStream(directory)) {
				for (Path path : paths) {
					if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
						throw new IOException("Staging contains a non-file entry: " + path);
					}
					Files.delete(path);
				}
			}
			Files.delete(directory);
		}
	}

	public synchronized void discard() {
		if (this.mode == Mode.WORLD || !this.pins.isEmpty()) return;
		try (var paths = Files.walk(this.directory)) {
			paths.sorted(Comparator.reverseOrder()).forEach(path -> {
				try {
					Files.deleteIfExists(path);
				} catch (IOException ignored) {
				}
			});
		} catch (IOException ignored) {
		}
	}

	public <T> Optional<T> read(ArtifactKey key, ArtifactSerializer<T> serializer) {
		Path path = this.path(key);
		if (!Files.isRegularFile(path)) return Optional.empty();
		try (InputStream input = Files.newInputStream(path)) {
			T value = ArtifactStreams.read(input, key, this.compressions, this.limits, serializer, null, () -> false);
			if (this.mode == Mode.PREVIEW) this.touch(path);
			return Optional.of(value);
		} catch (ArtifactCodecUnavailableException unavailable) {
			return Optional.empty();
		} catch (ArtifactRejectedException | IllegalArgumentException rejected) {
			this.reject(path);
			return Optional.empty();
		} catch (IOException transientFailure) {
			return Optional.empty();
		}
	}

	public <T> T readRequired(ArtifactKey key, ArtifactSerializer<T> serializer) throws IOException {
		return this.readRequired(key, serializer, null, () -> false);
	}

	<T> T readRequired(ArtifactKey key, ArtifactSerializer<T> serializer, CompressionCodec requiredCodec,
		BooleanSupplier cancelled) throws IOException {
		Path path = this.path(key);
		if (!Files.isRegularFile(path)) throw new RequiredArtifactException("Required artifact is missing: " + key.fileName());
		try (InputStream input = Files.newInputStream(path)) {
			InputStream source = this.requiredReadDigest == null ? input : new DigestInputStream(input, this.requiredReadDigest);
			T value = ArtifactStreams.read(source, key, this.compressions, this.limits, serializer, requiredCodec, cancelled);
			this.markUsed(key);
			return value;
		} catch (RequiredArtifactException exception) {
			throw exception;
		} catch (ArtifactCodecUnavailableException | ArtifactRejectedException | IllegalArgumentException exception) {
			throw new RequiredArtifactException("Required artifact was rejected: " + key.fileName(), exception);
		}
	}

	public <T> CompressionCodec write(ArtifactKey key, T value, ArtifactSerializer<T> serializer) throws IOException {
		this.requireWritable();
		return this.writeWithCompression(key, value, serializer, this.compressions.preferred(this.preferredCodec));
	}

	/** Writes a verified durable envelope, with a cancellation check before exposing its final name. */
	public <T> CompressionCodec writeUntilCancelled(ArtifactKey key, T value, ArtifactSerializer<T> serializer, BooleanSupplier cancelled) throws IOException {
		this.requireWritable();
		return this.writeWithCompression(key, value, serializer, this.compressions.preferred(this.preferredCodec), -1L, cancelled);
	}

	public <T> CompressionCodec write(ArtifactKey key, T value, ArtifactSerializer<T> serializer, CompressionCodec codec) throws IOException {
		this.requireWritable();
		return this.writeWithCompression(key, value, serializer, this.compressions.require(codec));
	}

	public void writeRaster(ArtifactKey key, RasterContainer.Header header, RasterContainer.TileSource tiles) throws IOException {
		this.requireWritable();
		RasterContainer.write(this.path(key), key, header, tiles, this.limits);
	}

	public void writeRaster(ArtifactKey key, RasterContainer.Header header, RasterContainer.TileSource tiles,
		HydrologyParallelism parallelism, BooleanSupplier cancelled) throws IOException {
		this.requireWritable();
		RasterContainer.write(this.path(key), key, header, tiles, this.limits, parallelism, cancelled);
	}

	public RasterContainer openRaster(ArtifactKey key) throws IOException {
		return RasterContainer.open(this.path(key), key, this.compressions, this.limits);
	}

	/** The optional sink must not use decoded bytes before this verification succeeds. */
	public ArtifactStreams.Header verifyRequired(ArtifactKey key, OutputStream decoded) throws IOException {
		Path path = this.path(key);
		if (!Files.isRegularFile(path)) throw new RequiredArtifactException("Required artifact is missing: " + key.fileName());
		try (InputStream input = Files.newInputStream(path)) {
			var header = ArtifactStreams.verify(input, key, this.compressions, this.limits, decoded);
			this.markUsed(key);
			return header;
		} catch (ArtifactCodecUnavailableException | ArtifactRejectedException | IllegalArgumentException exception) {
			throw new RequiredArtifactException("Required artifact was rejected: " + key.fileName(), exception);
		}
	}

	private <T> CompressionCodec writeWithCompression(ArtifactKey key, T value, ArtifactSerializer<T> serializer, ArtifactCompression compression) throws IOException {
		return this.writeWithCompression(key, value, serializer, compression, -1L);
	}

	private <T> CompressionCodec writeWithCompression(ArtifactKey key, T value, ArtifactSerializer<T> serializer,
		ArtifactCompression compression, long previewEpoch) throws IOException {
		return this.writeWithCompression(key, value, serializer, compression, previewEpoch, () -> false);
	}

	private <T> CompressionCodec writeWithCompression(ArtifactKey key, T value, ArtifactSerializer<T> serializer,
		ArtifactCompression compression, long previewEpoch, BooleanSupplier cancelled) throws IOException {
		this.checkWriteCancelled(cancelled);
		Path temporary = this.temporary(key);
		try {
			var header = this.encode(temporary, key, value, serializer, compression, () -> true);
			this.commit(temporary, header, serializer, previewEpoch, cancelled);
			return compression.codec();
		} catch (IOException | RuntimeException failure) {
			deleteOnFailure(temporary, failure);
			throw failure;
		}
	}

	private Path temporary(ArtifactKey key) throws IOException {
		return Files.createTempFile(this.directory, key.fileName() + ".", ".tmp");
	}

	private <T> ArtifactStreams.Header encode(Path temporary, ArtifactKey key, T value, ArtifactSerializer<T> serializer,
		ArtifactCompression compression, BooleanSupplier goesOn) throws IOException {
		// A worker that gave way leaves a part of the file behind.
		try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
			var header = ArtifactStreams.write(channel, key, value, serializer, compression, this.limits, goesOn);
			channel.force(true);
			return header;
		}
	}

	private <T> void commit(Path temporary, ArtifactStreams.Header header, ArtifactSerializer<T> serializer, long previewEpoch,
		BooleanSupplier cancelled) throws IOException {
		Path target = this.path(header.key());
		this.checkWriteCancelled(cancelled);
		try (InputStream input = Files.newInputStream(temporary)) {
			ArtifactStreams.requireReadback(input, header, this.compressions, this.limits, serializer);
		}
		this.checkWriteCancelled(cancelled);
		if (this.previewCache == null) {
			this.replacement.move(temporary, target);
		} else {
			synchronized (this.previewCache) {
				if (previewEpoch >= 0 && previewEpoch != this.previewCache.epoch()) {
					Files.deleteIfExists(temporary);
					return;
				}
				this.replacement.move(temporary, target);
				this.previewCache.enforceQuota(HydrologyPreviewCache.QUOTA_BYTES);
			}
		}
	}

	/**
	 * Begins {@link #write(ArtifactKey, Object, ArtifactSerializer, CompressionCodec)} on a worker, if one is free, while the
	 * caller goes on with other files. Until finish() nothing is visible under the key and no failure is reported. The value must
	 * not change before that. The worker needs the two 64 KiB buffers of the envelope writer and what the serializer needs. It
	 * gives them back between two blocks when it may not go on, and finish() then encodes the file.
	 */
	public <T> EarlyWrite<T> writeEarly(HydrologyParallelism workers, ArtifactKey key, T value, ArtifactSerializer<T> serializer,
		CompressionCodec codec) throws IOException {
		this.requireWritable();
		return new EarlyWrite<>(this, workers, key, value, serializer, this.compressions.require(codec));
	}

	/** One write in two steps. The owner calls all methods, on one thread. */
	public static final class EarlyWrite<T> implements AutoCloseable {
		private final HydrologyArtifactStore store;
		private final ArtifactSerializer<T> serializer;
		private final EarlyJob encoding;
		private Path temporary;
		private ArtifactStreams.Header header;

		private EarlyWrite(HydrologyArtifactStore store, HydrologyParallelism workers, ArtifactKey key, T value,
			ArtifactSerializer<T> serializer, ArtifactCompression compression) {
			this.store = store;
			this.serializer = serializer;
			this.encoding = EarlyJob.start(workers, goesOn -> {
				if (this.temporary == null) this.temporary = store.temporary(key);
				this.header = store.encode(this.temporary, key, value, serializer, compression, goesOn);
			});
		}

		/** Returns when no worker is at this file any more, so that the owner may pause. What is left to do waits for finish(). */
		public void settle() {
			this.encoding.settle();
		}

		/** Encodes the file if no worker has, reads it back and gives it its name. Throws what the write in one step throws. */
		public void finish() throws IOException {
			this.encoding.take();
			if (this.temporary == null) throw new IllegalStateException("The artifact is already written");
			this.store.commit(this.temporary, this.header, this.serializer, -1L, () -> false);
			this.temporary = null;
		}

		/** Deletes a file that was not finished. */
		@Override public void close() throws IOException {
			this.encoding.abandon();
			if (this.temporary != null) Files.deleteIfExists(this.temporary);
			this.temporary = null;
		}
	}

	private static void checkWriteCancelled(BooleanSupplier cancelled) {
		if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Artifact publication was cancelled");
	}

	public void exportRequired(ArtifactKey key, OutputStream output) throws IOException {
		if (key == null || output == null) throw new IllegalArgumentException("Artifact export inputs are required");
		Path path = this.path(key);
		if (!Files.isRegularFile(path)) throw new RequiredArtifactException("Required artifact is missing: " + key.fileName());
		try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
			ArtifactStreams.Header header;
			try {
				header = ArtifactStreams.verify(channel, key, this.compressions, this.limits);
			} catch (ArtifactCodecUnavailableException | ArtifactRejectedException | IllegalArgumentException exception) {
				throw new RequiredArtifactException("Required artifact was rejected during export: " + key.fileName(), exception);
			}
			ArtifactStreams.copyVerified(channel, header, output);
			this.markUsed(key);
		}
	}

	public void importRequired(ArtifactKey key, InputStream input) throws IOException {
		if (key == null || input == null) throw new IllegalArgumentException("Artifact import inputs are required");
		this.requireWritable();
		Path temporary = Files.createTempFile(this.directory, key.fileName() + ".", ".tmp");
		try {
			try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
				try {
					ArtifactStreams.stageImport(input, Channels.newOutputStream(channel), key, this.compressions, this.limits);
				} catch (ArtifactCodecUnavailableException | ArtifactRejectedException | IllegalArgumentException exception) {
					throw new RequiredArtifactException("Imported artifact was rejected: " + key.fileName(), exception);
				}
				channel.force(true);
			}
			ArtifactStreams.verify(temporary, key, this.compressions, this.limits);
			this.replacement.move(temporary, this.path(key));
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	@SuppressWarnings("unchecked")
	public <T> CompletableFuture<T> readThrough(ArtifactKey key, ArtifactSerializer<T> serializer, Supplier<T> computer, Executor executor) {
		this.requireWritable();
		CompletableFuture<?> existing = this.inFlight.get(key);
		if (existing != null) return (CompletableFuture<T>) existing;

		CompletableFuture<T> published = new CompletableFuture<>();
		existing = this.inFlight.putIfAbsent(key, published);
		if (existing != null) return (CompletableFuture<T>) existing;

		long previewEpoch = this.previewCache == null ? -1L : this.previewCache.epoch();
		CompletableFuture.supplyAsync(() -> {
			Optional<T> cached = this.read(key, serializer);
			if (cached.isPresent()) return cached.get();
			T computed = computer.get();
			try {
				this.writeWithCompression(key, computed, serializer, this.compressions.preferred(this.preferredCodec), previewEpoch);
			} catch (IOException cacheFailure) {
				// Cache persistence must never become a correctness dependency.
			}
			return computed;
		}, executor).whenComplete((result, error) -> {
			if (error == null) published.complete(result);
			else published.completeExceptionally(error);
			this.inFlight.remove(key, published);
		});
		return published;
	}

	/** Replaces the preview's current pin set. Pinned bytes still count towards the quota. */
	public synchronized void setPins(Set<ArtifactKey> keys) {
		this.requireWritable();
		this.pins = keys.stream().map(ArtifactKey::fileName).collect(Collectors.toUnmodifiableSet());
		if (this.previewCache != null) {
			this.previewCache.setPins(this, this.pins);
			this.previewCache.enforceQuota(HydrologyPreviewCache.QUOTA_BYTES);
		}
	}

	public synchronized boolean remove(ArtifactKey key) {
		return this.removeUnpinned(this.path(key));
	}

	public synchronized int clear() {
		if (this.mode == Mode.WORLD) return 0;
		if (this.previewCache != null) return this.previewCache.clear().removedFiles();
		int removed = 0;
		try (var paths = Files.list(this.directory)) {
			for (Path path : paths.filter(Files::isRegularFile).toList()) {
				String name = path.getFileName().toString();
				if ((ArtifactKey.isFileName(name) || name.endsWith(".tmp")) && !this.isPinned(path) && Files.deleteIfExists(path)) removed++;
			}
		} catch (IOException ignored) {
		}
		return removed;
	}

	public synchronized void enforceQuota(long maximumBytes) {
		if (maximumBytes < 0L) throw new IllegalArgumentException("Artifact quota cannot be negative");
		if (this.mode == Mode.WORLD) return;
		if (this.previewCache != null) {
			this.previewCache.enforceQuota(maximumBytes);
			return;
		}
		List<Path> files = new ArrayList<>();
		long total = 0L;
		try (var paths = Files.list(this.directory)) {
			for (Path path : paths.filter(Files::isRegularFile).filter(value -> ArtifactKey.isFileName(value.getFileName().toString())).toList()) {
				files.add(path);
				total = Math.addExact(total, Files.size(path));
			}
			if (total <= maximumBytes) return;
			files.sort(Comparator.comparingLong(this::lastModified));
			for (Path path : files) {
				if (this.isPinned(path)) continue;
				long size = Files.size(path);
				if (Files.deleteIfExists(path)) total -= size;
				if (total <= maximumBytes) return;
			}
		} catch (IOException | ArithmeticException ignored) {
		}
	}

	private Path path(ArtifactKey key) {
		return this.directory.resolve(key.fileName());
	}

	private static Set<String> publicationNames(List<ArtifactKey> keys, ArtifactKey manifestKey, List<ArtifactKey> identities) {
		if (manifestKey == null || manifestKey.kind() != ArtifactKind.MANIFEST || keys.isEmpty()) {
			throw new IllegalArgumentException("Publication requires raster/vectors pairs and a manifest");
		}
		Set<String> names = new HashSet<>();
		names.add(manifestKey.fileName());
		for (int i = 0; i < keys.size();) {
			if (i + 1 >= keys.size()) throw new IllegalArgumentException("Publication requires raster/vectors pairs");
			ArtifactKey raster = keys.get(i++);
			ArtifactKey vectors = keys.get(i++);
			if (raster.kind() != ArtifactKind.RASTER || vectors.kind() != ArtifactKind.VECTORS
				|| !names.add(raster.fileName()) || !names.add(vectors.fileName())) {
				throw new IllegalArgumentException("Publication artifact keys must be distinct raster/vectors pairs");
			}
			if (i < keys.size() && keys.get(i).kind() == ArtifactKind.RILLS) {
				ArtifactKey rills = keys.get(i++);
				if (!RillPlanArtifact.isKey(rills) || !names.add(rills.fileName())) {
					throw new IllegalArgumentException("Publication rill references must be distinct");
				}
			}
		}
		for (ArtifactKey identity : identities) {
			if (identity.kind() != ArtifactKind.DOMAIN || !names.add(identity.fileName())) {
				throw new IllegalArgumentException("Publication identities must be distinct DOMAIN artifacts");
			}
		}
		return Set.copyOf(names);
	}

	private Set<String> stagedFileNames() throws IOException {
		Set<String> names = new HashSet<>();
		try (var paths = Files.newDirectoryStream(this.directory)) {
			for (Path path : paths) {
				if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
					throw new IOException("Staging contains a non-file entry: " + path);
				}
				names.add(path.getFileName().toString());
			}
		}
		return names;
	}

	private Path requireStagingRoot() throws IOException {
		if (this.stagingOwner == null) throw new IllegalStateException("Not an owned staging store");
		Path root = this.directory.getParent();
		if (!Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) requireDirectDirectory(root);
		return root;
	}

	static void requireDirectDirectory(Path path) throws IOException {
		if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
			throw new IOException("Not a direct store directory: " + path);
		}
	}

	private static boolean hasIdenticalTarget(Path source, Path target) throws IOException {
		if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) return false;
		if (!isIdentical(source, target)) throw differs(target, null);
		return true;
	}

	/** An identity is named by its content, so a file of other bytes that reads under this key is as good as the staged one. */
	private static boolean hasIdentityTarget(Path source, Path target, ArtifactKey key, ContentReader inPlace) throws IOException {
		if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) return false;
		if (isIdentical(source, target)) return true;
		if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) throw differs(target, null);
		try {
			inPlace.read(key);
		} catch (IOException unreadable) {
			throw differs(target, unreadable);
		}
		return true;
	}

	private static boolean isIdentical(Path source, Path target) throws IOException {
		return Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) && Files.mismatch(source, target) == -1L;
	}

	private static IOException differs(Path target, @Nullable IOException cause) {
		return new IOException("Existing artifact differs from staged content: " + target.getFileName(), cause);
	}

	private static void deleteOnFailure(Path path, Throwable failure) {
		try {
			Files.deleteIfExists(path);
		} catch (IOException | RuntimeException cleanupFailure) {
			failure.addSuppressed(cleanupFailure);
		}
	}

	private void requireWritable() {
		if (this.mode == Mode.WORLD) throw new IllegalStateException("World artifact stores are read-only");
	}

	private boolean isPinned(Path path) {
		String name = path.getFileName().toString();
		return this.previewCache == null ? this.pins.contains(name) : this.previewCache.pinned(name);
	}

	/** Called after a successful preview read or export, including indexed rasters. */
	public void markUsed(ArtifactKey key) {
		if (this.previewCache != null) this.touch(this.path(key));
	}

	private void touch(Path path) {
		try {
			Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis()));
		} catch (IOException ignored) {
		}
	}

	private long lastModified(Path path) {
		try {
			return Files.getLastModifiedTime(path).toMillis();
		} catch (IOException ignored) {
			return Long.MIN_VALUE;
		}
	}

	private synchronized void reject(Path path) {
		this.removeUnpinned(path);
	}

	private boolean removeUnpinned(Path path) {
		if (this.mode == Mode.WORLD) return false;
		if (this.previewCache != null) {
			synchronized (this.previewCache) {
				return this.deleteUnpinned(path);
			}
		}
		return this.deleteUnpinned(path);
	}

	private boolean deleteUnpinned(Path path) {
		if (this.isPinned(path)) return false;
		try {
			return Files.deleteIfExists(path);
		} catch (IOException ignored) {
			return false;
		}
	}
}
