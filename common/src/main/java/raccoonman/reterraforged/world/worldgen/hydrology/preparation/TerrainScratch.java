package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.platform.ConfigUtil;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;

/** Attempt files carry their reservation in the name and remain locked until their owner closes. */
final class TerrainScratch {
	static final long ISLAND_BYTES = 3L << 30;
	static final long ROOT_BYTES = 4L << 30;
	// The two file ceilings (saddle and material) still bound this shared pool.
	// A rollback log can use only spare capacity, never a separate disk grant.
	static final long SEGMENT_BYTES = 2L * ISLAND_BYTES;
	static final long FREE_FLOOR = 8L << 30;
	// World, limit, kind. The larger height file names its share of the quota in place of a kind.
	private static final Pattern ATTEMPT = Pattern.compile("rtf-frame-v1-([0-9a-f]{64})-[0-9a-f]{32}-([0-9]{1,10})-(?:([pds])|h([0-9]{1,10}))\\.frames");
	private static final String ACCOUNT = "account.lock";
	private static final ReentrantLock LOCAL_ACCOUNT = new ReentrantLock();
	private static final Set<Path> LOCAL_ATTEMPTS = ConcurrentHashMap.newKeySet();

	@FunctionalInterface
	interface DiskSpace {
		long usable(Path directory) throws IOException;
	}

	private final Path dataDirectory;
	private final String world;
	private final DiskSpace disk;

	static @Nullable TerrainScratch configured(long seed, ArtifactFingerprint terrain) {
		try {
			Path data = ConfigUtil.getConfigPath().toAbsolutePath().normalize().getParent();
			return data == null ? null : new TerrainScratch(data, ArtifactFingerprint.hashUtf8(seed + ":" + terrain),
				root -> Files.getFileStore(root).getUsableSpace());
		} catch (SecurityException | ExceptionInInitializerError | NoClassDefFoundError unavailable) {
			// Standalone callers without a loader and denied config paths can still sample exactly.
			return null;
		}
	}

	TerrainScratch(Path dataDirectory, ArtifactFingerprint world, DiskSpace disk) {
		this.dataDirectory = dataDirectory;
		this.world = world.value();
		this.disk = disk;
	}

	@Nullable Lease open(long expected, boolean prefetch) throws IOException {
		return this.open(expected, prefetch ? expected : ISLAND_BYTES, prefetch ? 'p' : 'd');
	}

	/** Optional height pages share the ordinary frame quota. Ring writes reuse this fixed grant.
	 *
	 * @param least bytes of the file, null when there is no room for them
	 * @param most bytes it takes instead while no other file uses the quota and the disk could hold both quotas in full beside
	 *     the surplus. The quota pays only the least size, so every later file finds the same room either way */
	@Nullable Lease openHeightRing(long least, long most) throws IOException {
		var ample = most > least ? this.open(most - least, most, most, 'd') : null;
		return ample != null ? ample : this.open(least, least, 'd');
	}

	/** A dedicated demand file. The full requested charge stays in force until close,
	 * even when the current attempt writes only a prefix of the reservation. */
	@Nullable Lease openExact(long bytes) throws IOException {
		return this.open(bytes, bytes, 's');
	}

	private @Nullable Lease open(long expected, long ceiling, char kind) throws IOException {
		return this.open(0, expected, ceiling, kind);
	}

	/** @param surplus bytes of the file that no quota pays, 0 for every file but the larger height file */
	private @Nullable Lease open(long surplus, long expected, long ceiling, char kind) throws IOException {
		if (expected < 1 || expected > ISLAND_BYTES) return null;
		Path root = this.root();
		if (!LOCAL_ACCOUNT.tryLock()) return null;
		try (var account = account(root); var guard = lock(account)) {
			if (guard == null) return null;
			Usage usage = this.usage(root, true);
			if (kind == 'p' && usage.prefetch) return null;
			long quota = kind == 's' ? SEGMENT_BYTES - usage.segments
				: Math.min(ROOT_BYTES - usage.root, ROOT_BYTES - usage.world);
			long room = usage.room(this.disk.usable(root));
			if (surplus > 0 && (usage.root != 0 || room < ROOT_BYTES + SEGMENT_BYTES + surplus)) return null;
			long limit = Math.min(ceiling, Math.min(quota, room));
			if (limit < expected) return null;
			String id = UUID.randomUUID().toString().replace("-", "");
			String charged = surplus > 0 ? "h" + (limit - surplus) : String.valueOf(kind);
			Path path = root.resolve("rtf-frame-v1-" + this.world + "-" + id + "-" + limit + "-" + charged + ".frames");
			FileChannel file = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ,
				StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
			try {
				FileLock active = file.tryLock();
				if (active == null) throw new IOException("Could not lock the new terrain attempt");
				var created = attempt(path);
				if (created == null) throw new IOException("Missing or redirected terrain attempt");
				LOCAL_ATTEMPTS.add(path);
				return new Lease(root, path, file, active, limit, created);
			} catch (IOException | RuntimeException failure) {
				file.close();
				Files.deleteIfExists(path);
				throw failure;
			}
		} finally {
			LOCAL_ACCOUNT.unlock();
		}
	}

	private Path root() throws IOException {
		Path root = this.dataDirectory.toRealPath();
		for (String part : new String[] { "cache", "reterraforged", "hydrology-scratch" }) {
			root = root.resolve(part);
			try {
				Files.createDirectory(root);
			} catch (FileAlreadyExistsException exists) {
				// All existing components still have to satisfy the directory and redirect checks.
			}
			if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !root.equals(root.toRealPath())) {
				throw new IOException("Redirected terrain scratch directory");
			}
		}
		return root;
	}

	private static FileChannel account(Path root) throws IOException {
		return FileChannel.open(root.resolve(ACCOUNT), StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
	}

	private static @Nullable FileLock lock(FileChannel channel) throws IOException {
		try {
			return channel.tryLock();
		} catch (OverlappingFileLockException busy) {
			return null;
		}
	}

	private static @Nullable BasicFileAttributes attempt(Path file) throws IOException {
		try {
			var info = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			return info.isRegularFile() && file.equals(file.toRealPath()) ? info : null;
		} catch (NoSuchFileException gone) {
			// An owner can finish while an account scan is visiting this directory entry.
			return null;
		}
	}

	private Usage usage(Path root, boolean reclaim) throws IOException {
		long rootBytes = 0, worldBytes = 0, segments = 0, written = 0, pending = 0;
		boolean prefetch = false;
		try (DirectoryStream<Path> files = Files.newDirectoryStream(root, "rtf-frame-v1-*.frames")) {
			for (Path file : files) {
				var name = ATTEMPT.matcher(file.getFileName().toString());
				if (!name.matches()) continue;
				var info = attempt(file);
				if (info == null) continue;
				long limit = Long.parseLong(name.group(2));
				long share = name.group(4) == null ? limit : Long.parseLong(name.group(4));
				if (limit < 1 || limit > ISLAND_BYTES || share < 1 || share > limit) continue;
				if (reclaim && reclaim(file)) continue;
				long charge = Math.max(limit, info.size());
				written = Math.addExact(written, info.size());
				pending += charge - info.size();
				if ("s".equals(name.group(3))) {
					segments += charge;
				} else {
					long paid = charge - (limit - share);
					rootBytes += paid;
					if (name.group(1).equals(this.world)) worldBytes += paid;
					prefetch |= "p".equals(name.group(3));
				}
			}
		} catch (DirectoryIteratorException failure) {
			throw failure.getCause();
		}
		return new Usage(rootBytes, worldBytes, segments, written, pending, prefetch);
	}

	private static boolean reclaim(Path file) {
		if (LOCAL_ATTEMPTS.contains(file)) return false;
		try {
			try (var stale = FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
			     var claim = lock(stale)) {
				if (claim == null) return false;
			}
			return Files.deleteIfExists(file);
		} catch (IOException | SecurityException unavailable) {
			// A locked or inaccessible file still consumes its recorded budget.
			return false;
		}
	}

	private record Usage(long root, long world, long segments, long written, long pending, boolean prefetch) {
		// Both pools draw on the same disk. Each reserved byte is either in a
		// file or still pending. A write consumes its existing reservation.
		long room(long usable) {
			return Math.min(usable / 4, usable - FREE_FLOOR) - written - pending;
		}
	}

	final class Lease implements AutoCloseable {
		final FileChannel file;
		final long limit;
		private final Path root, path;
		private final FileLock active;
		private final BasicFileAttributes created;
		private boolean closed;

		private Lease(Path root, Path path, FileChannel file, FileLock active, long limit, BasicFileAttributes created) {
			this.root = root;
			this.path = path;
			this.file = file;
			this.active = active;
			this.limit = limit;
			this.created = created;
		}

		boolean canWrite(long bytes) throws IOException {
			if (!this.active.isValid() || bytes > this.limit - this.file.size()) return false;
			if (!LOCAL_ACCOUNT.tryLock()) return false;
			try (var account = account(this.root); var guard = lock(account)) {
				if (guard == null) return false;
				var usage = TerrainScratch.this.usage(this.root, false);
				return usage.room(TerrainScratch.this.disk.usable(this.root)) >= 0;
			} finally {
				LOCAL_ACCOUNT.unlock();
			}
		}

		@Override
		public void close() throws IOException {
			if (this.closed) return;
			this.closed = true;
			try {
				// Keep the local marker through deletion. Only the creator removes its own
				// UUID path here, without contending for either account lock.
				this.file.close();
				var current = attempt(this.path);
				if (current == null) return;
				// The Windows provider does not supply file keys.
				Object key = this.created.fileKey();
				if (key != null ? key.equals(current.fileKey()) : this.created.creationTime().equals(current.creationTime())) {
					Files.deleteIfExists(this.path);
				}
			} finally {
				LOCAL_ATTEMPTS.remove(this.path);
			}
		}
	}
}
