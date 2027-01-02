package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/** Per-directory preview maintenance shared by publishers, readers and the Clear action. */
public final class HydrologyPreviewCache {
	public static final long QUOTA_BYTES = 2L << 30;
	static final String STAGING = ".staging-";
	static final String OWNER = "owner.lock";
	private static final Path PREVIEW_DIRECTORY = Path.of("cache", "reterraforged", "hydrology-preview", "v" + HydrologyArtifactStore.STORE_VERSION);
	private static final Map<Path, HydrologyPreviewCache> CACHES = new ConcurrentHashMap<>();

	private final Path directory;
	// On some systems closing even a second channel releases all this process's locks on the file.
	final Set<Path> activeStages = ConcurrentHashMap.newKeySet();
	private final Map<Object, Set<String>> pins = new WeakHashMap<>();
	private long epoch;

	private HydrologyPreviewCache(Path directory) {
		this.directory = directory;
	}

	public static HydrologyPreviewCache open(Path gameDirectory) {
		var cache = shared(gameDirectory.toAbsolutePath().normalize().resolve(PREVIEW_DIRECTORY));
		cache.cleanStaging();
		return cache;
	}

	void cleanStaging() {
		Path parent = this.directory.getParent();
		var cutoff = FileTime.from(Instant.now().minus(1, ChronoUnit.DAYS));
		try {
			HydrologyArtifactStore.requireDirectDirectory(parent);
			try (var entries = Files.newDirectoryStream(parent, STAGING + "*")) {
				for (Path stage : entries) {
					try {
						this.cleanStage(stage, cutoff);
					} catch (IOException | DirectoryIteratorException | SecurityException | OverlappingFileLockException busy) {
						// Another game or a busy file can leave this attempt for the next opening.
					}
				}
			}
		} catch (IOException | DirectoryIteratorException | SecurityException unavailable) {
			// The preview directory can be absent or unavailable even when Clear is requested.
		}
	}

	private void cleanStage(Path stage, FileTime cutoff) throws IOException {
		HydrologyArtifactStore.requireDirectDirectory(stage);
		Path owner = stage.resolve(OWNER);
		boolean legacy = Files.notExists(owner, LinkOption.NOFOLLOW_LINKS);
		if (this.activeStages.contains(stage)) return;
		if (legacy && Files.getLastModifiedTime(stage, LinkOption.NOFOLLOW_LINKS).compareTo(cutoff) >= 0) return;
		try (var channel = legacy ? null : FileChannel.open(owner, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
		     var lock = legacy ? null : channel.tryLock()) {
			if (!legacy && lock == null) return;
			try (var files = Files.newDirectoryStream(stage)) {
				for (Path file : files) {
					if (file.equals(owner)) continue;
					if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.delete(file);
					else HydrologyArtifactStore.deleteStagedFiles(file);
				}
			}
		}
		if (!legacy) Files.delete(owner);
		Files.delete(stage);
	}

	static HydrologyPreviewCache forStore(Path directory) {
		Path absolute = directory.toAbsolutePath().normalize();
		return absolute.endsWith(PREVIEW_DIRECTORY) ? shared(absolute) : null;
	}

	private static HydrologyPreviewCache shared(Path directory) {
		return CACHES.computeIfAbsent(directory, HydrologyPreviewCache::new);
	}

	public HydrologyArtifactStore artifacts() throws IOException {
		return HydrologyArtifactStore.at(this.directory, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW);
	}

	public synchronized long epoch() {
		return this.epoch;
	}

	public synchronized Lease pin(Set<ArtifactKey> keys) {
		var lease = new Lease(this);
		this.setPins(lease, keys.stream().map(ArtifactKey::fileName).collect(Collectors.toUnmodifiableSet()));
		return lease;
	}

	synchronized void setPins(Object owner, Set<String> names) {
		if (names.isEmpty()) {
			this.pins.remove(owner);
		} else {
			this.pins.put(owner, Set.copyOf(names));
		}
	}

	synchronized boolean pinned(String name) {
		for (var keys : this.pins.values()) {
			if (keys.contains(name)) return true;
		}
		return false;
	}

	@FunctionalInterface
	public interface Publication {
		void publish() throws IOException;
	}

	/** Hold the Clear generation check across the final optional publication. */
	public synchronized boolean publishIfCurrent(long expectedEpoch, Publication publication) throws IOException {
		if (expectedEpoch != this.epoch) return false;
		publication.publish();
		return true;
	}

	public synchronized ClearResult clear() {
		this.epoch++;
		this.cleanStaging();
		return this.evict(0L, true);
	}

	synchronized ClearResult enforceQuota(long maximumBytes) {
		if (maximumBytes < 0) throw new IllegalArgumentException("Preview quota cannot be negative");
		return this.evict(maximumBytes, false);
	}

	private ClearResult evict(long maximumBytes, boolean clear) {
		long total = 0L;
		long pinnedBytes = 0L;
		long removedBytes = 0L;
		int removedFiles = 0;
		var failures = new ArrayList<String>();
		var files = new ArrayList<Candidate>();
		if (Files.notExists(this.directory, LinkOption.NOFOLLOW_LINKS)) return new ClearResult(0L, 0, 0L, List.of());
		if (!Files.isDirectory(this.directory, LinkOption.NOFOLLOW_LINKS)) {
			return new ClearResult(0L, 0, 0L, List.of("Preview cache is not a directory"));
		}
		try (var entries = Files.newDirectoryStream(this.directory)) {
			for (var file : entries) {
				String name = file.getFileName().toString();
				if (!ArtifactKey.isFileName(name) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
				try {
					long bytes = Files.size(file);
					total = Math.addExact(total, bytes);
					if (this.pinned(name)) {
						pinnedBytes = Math.addExact(pinnedBytes, bytes);
					} else {
						files.add(new Candidate(file, bytes, Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS)));
					}
				} catch (IOException failure) {
					failures.add(name + ": " + failure.getMessage());
				}
			}
		} catch (IOException | ArithmeticException failure) {
			failures.add("Cannot list preview cache: " + failure.getMessage());
		}
		files.sort(Comparator.comparing(Candidate::touched).thenComparing(file -> file.path().getFileName().toString()));
		for (var candidate : files) {
			if (!clear && total <= maximumBytes) break;
			try {
				if (Files.deleteIfExists(candidate.path())) {
					total -= candidate.bytes();
					removedBytes += candidate.bytes();
					removedFiles++;
				}
			} catch (IOException failure) {
				failures.add(candidate.path().getFileName() + ": " + failure.getMessage());
			}
		}
		return new ClearResult(removedBytes, removedFiles, pinnedBytes, failures);
	}

	public record ClearResult(long removedBytes, int removedFiles, long pinnedBytes, List<String> failures) {
		public ClearResult {
			failures = List.copyOf(failures);
		}
	}

	public static final class Lease implements AutoCloseable {
		private final HydrologyPreviewCache owner;

		private Lease(HydrologyPreviewCache owner) {
			this.owner = owner;
		}

		@Override
		public void close() {
			synchronized (this.owner) {
				if (this.owner.pins.remove(this) != null) this.owner.enforceQuota(QUOTA_BYTES);
			}
		}
	}

	private record Candidate(Path path, long bytes, FileTime touched) {}
}
