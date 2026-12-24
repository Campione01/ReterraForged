package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.BufferedOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import net.minecraft.core.RegistryAccess;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.data.worldgen.Datapacks;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities.StagedPreset;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExportResult.Limit;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExportResult.LimitExceeded;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExportResult.Refused;

/** Publishes a complete preset and one committed world snapshot on the I/O executor. */
public final class HydrologyDatapackExport implements AutoCloseable {
	private static final long MAXIMUM_ZIP_BYTES = 4L << 30;
	private static final String PACK_METADATA = "pack.mcmeta";
	private static final String BUNDLE_PREFIX = WorldFluvialBinding.BUNDLE_DIRECTORY + "/";
	private static final ArtifactFingerprint UNBOUND_METADATA = ArtifactFingerprint.hash(new byte[0]);

	@FunctionalInterface
	public interface SnapshotProvider {
		/** Captures the requested READY view and releases store coordination before returning. */
		WorldExportSnapshot capture(ExportSelection selection) throws IOException;
	}

	public static final class Refusal extends IOException {
		private final Refused result;

		public Refusal(ExportFailure reason, String detail) {
			this(new Refused(reason, detail, Optional.empty()));
		}

		public Refusal(Limit kind, long actual, long maximum) {
			this(new Refused(ExportFailure.LIMIT_EXCEEDED, kind + " measured " + actual + " with a maximum of " + maximum,
				Optional.of(new LimitExceeded(kind, actual, maximum))));
		}

		private Refusal(Refused result) {
			super(result.detail());
			this.result = result;
		}

		public Refused result() {
			return this.result;
		}
	}

	private final Path outputDirectory;
	private final Preset preset;
	private final SnapshotProvider snapshots;
	private final Executor io;
	private final PackOperations packs;
	private boolean exporting;
	private boolean closed;

	public HydrologyDatapackExport(Path worldRoot, Preset sourcePreset, SnapshotProvider snapshots, Executor io) {
		this(worldRoot, sourcePreset, snapshots, io, new StandardPackOperations());
	}

	HydrologyDatapackExport(Path worldRoot, Preset sourcePreset, SnapshotProvider snapshots, Executor io, PackOperations packs) {
		this.outputDirectory = worldRoot.toAbsolutePath().normalize().resolve("exports").resolve("reterraforged");
		this.preset = sourcePreset.copy();
		this.snapshots = Objects.requireNonNull(snapshots);
		this.io = Objects.requireNonNull(io);
		this.packs = Objects.requireNonNull(packs);
	}

	public CompletionStage<ExportResult> export(ExportSelection selection, RegistryAccess registries) {
		Objects.requireNonNull(selection);
		Objects.requireNonNull(registries);
		synchronized (this) {
			if (this.closed) return CompletableFuture.completedFuture(closedRefusal().result());
			if (this.exporting) {
				return CompletableFuture.completedFuture(new Refusal(ExportFailure.IN_PROGRESS, "A hydrology export is already running").result());
			}
			this.exporting = true;
		}
		try {
			return CompletableFuture.supplyAsync(() -> this.runExport(selection, registries), this.io)
				.whenComplete((result, failure) -> this.finishExport()).minimalCompletionStage();
		} catch (RejectedExecutionException unavailable) {
			this.finishExport();
			return CompletableFuture.completedFuture(new Refusal(ExportFailure.IO, "The hydrology export executor is unavailable").result());
		}
	}

	private ExportResult runExport(ExportSelection selection, RegistryAccess registries) {
		Path staging = null;
		try {
			this.requireOpen();
			WorldExportSnapshot snapshot = this.snapshots.capture(selection);
			if (snapshot == null) throw new Refusal(ExportFailure.SNAPSHOT_INVALID, "The committed hydrology snapshot is missing");
			requireSnapshot(snapshot, selection);
			this.requireOpen();
			Files.createDirectories(this.outputDirectory);
			staging = Files.createTempDirectory(this.outputDirectory, ".hydrology-");
			Path content = staging.resolve("pack");
			StagedPreset staged = this.packs.stagePreset(this.preset, registries, staging, content, snapshot.identity());
			if (!staged.identity().equals(snapshot.identity())) {
				throw new Refusal(ExportFailure.TERRAIN_UNPORTABLE, "The staged preset does not reproduce the world's effective terrain or policy");
			}
			var domain = IslandDomainFingerprint.from(staged.preset());
			for (var prepared : snapshot.prepared().values()) {
				if (!prepared.descriptor().presetFingerprint().equals(domain)) {
					throw new Refusal(ExportFailure.SNAPSHOT_INVALID, "A committed descriptor belongs to a different terrain preset");
				}
			}
			ArtifactFingerprint manifest = this.packs.addBundle(content, snapshot);
			Path zip = staging.resolve("snapshot.zip");
			writeZip(content, zip);
			long bytes = Files.size(zip);
			this.packs.verifyBundle(zip, snapshot.identity(), manifest);
			Path target = this.outputDirectory.resolve("reterraforged-hydrology-" + UUID.randomUUID() + ".zip");
			this.publish(zip, target);
			return new ExportResult.Published(target, snapshot.islands().size(), bytes, manifest);
		} catch (Refusal refused) {
			return refused.result();
		} catch (RequiredArtifactException | IllegalArgumentException invalid) {
			return new Refusal(ExportFailure.SNAPSHOT_INVALID, detail(invalid)).result();
		} catch (IOException | RuntimeException failure) {
			return new Refusal(ExportFailure.IO, detail(failure)).result();
		} finally {
			if (staging != null) cleanup(staging);
		}
	}

	private static void requireSnapshot(WorldExportSnapshot snapshot, ExportSelection selection) throws Refusal {
		var islands = snapshot.islands();
		requireLimit(Limit.ISLANDS, islands.size(), WorldFluvialManifestV4.MAXIMUM_ISLANDS);
		// Reuse the transport's count, ordering and uniqueness rules before opening a staged datapack.
		new WorldFluvialManifestV4(snapshot.identity(), WorldFluvialManifestV4.Source.WORLD_SNAPSHOT,
			snapshot.baseCount(), UNBOUND_METADATA, islands);
		if (!selection.allReady()) {
			var selectedExplored = new HashSet<>(selection.canonicalIds());
			for (var island : islands.subList(0, snapshot.baseCount())) selectedExplored.remove(island.domainId());
			var explored = new HashSet<String>();
			for (var island : islands.subList(snapshot.baseCount(), islands.size())) explored.add(island.domainId());
			if (!explored.containsAll(selectedExplored)) {
				String missing = selectedExplored.stream().filter(id -> !explored.contains(id)).sorted().findFirst().orElseThrow();
				throw new Refusal(ExportFailure.UNKNOWN_OR_UNREADY_ISLAND, "The selected explored island is not READY: " + missing);
			}
			if (!explored.equals(selectedExplored)) {
				throw new Refusal(ExportFailure.SNAPSHOT_INVALID, "The committed view includes unselected explored islands");
			}
		}
		if (snapshot.prepared().size() != islands.size()) {
			throw new Refusal(ExportFailure.SNAPSHOT_INVALID, "The committed view has incomplete canonical metadata");
		}
		long references = 0;
		for (var island : islands) {
			var prepared = snapshot.prepared().get(island.domainId());
			if (prepared == null || prepared.geometryKeys().isEmpty() || prepared.nodeBudget() != island.nodeBudget()
				|| !prepared.descriptor().id().value().equals(island.domainId()) || prepared.descriptor().seed() != snapshot.identity().seed()) {
				throw new Refusal(ExportFailure.SNAPSHOT_INVALID, "The committed island has incomplete or inconsistent metadata: " + island.domainId());
			}
			references += prepared.geometryKeys().size();
		}
		requireLimit(Limit.GEOMETRY_REFERENCES, references, CanonicalLandmassFile.MAXIMUM_V4_GEOMETRY_REFERENCES);
	}

	private static void requireLimit(Limit kind, long actual, long maximum) throws Refusal {
		if (actual > maximum) throw new Refusal(kind, actual, maximum);
	}

	private static Refusal closedRefusal() {
		return new Refusal(ExportFailure.WORLD_CLOSED, "The world is closed");
	}

	private synchronized void requireOpen() throws Refusal {
		if (this.closed) throw closedRefusal();
	}

	private synchronized void finishExport() {
		this.exporting = false;
	}

	private synchronized void publish(Path staging, Path target) throws IOException {
		this.requireOpen();
		Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
	}

	@Override
	public synchronized void close() {
		this.closed = true;
	}

	private static String detail(Exception failure) {
		String message = failure.getMessage();
		return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
	}

	private record ZipMember(long size, long crc) { }

	private static void writeZip(Path pack, Path zip) throws IOException {
		if (!Files.isRegularFile(pack.resolve(PACK_METADATA), LinkOption.NOFOLLOW_LINKS)) {
			throw new Refusal(ExportFailure.TERRAIN_UNPORTABLE, "The staged preset has no pack.mcmeta");
		}
		var expected = new HashMap<String, ZipMember>();
		try (var paths = Files.walk(pack);
			var stream = new BufferedOutputStream(Files.newOutputStream(zip, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE));
			var output = new ZipOutputStream(new BoundedZipOutput(stream, MAXIMUM_ZIP_BYTES))) {
			for (Path file : paths.sorted().toList()) {
				if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) continue;
				if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("The staged datapack contains a non-file entry");
				String name = pack.relativize(file).toString().replace('\\', '/');
				var entry = new ZipEntry(name);
				output.putNextEntry(entry);
				long size = Files.copy(file, output);
				output.closeEntry();
				expected.put(name, new ZipMember(size, entry.getCrc()));
			}
		}
		try (var archive = new ZipFile(zip.toFile())) {
			for (var entries = archive.entries(); entries.hasMoreElements();) {
				var entry = entries.nextElement();
				var member = expected.remove(entry.getName());
				if (member == null || entry.isDirectory() || member.size() != entry.getSize() || member.crc() != entry.getCrc()) {
					throw new IOException("The ZIP entry differs from the staged datapack: " + entry.getName());
				}
				if (!entry.getName().startsWith(BUNDLE_PREFIX)) {
					try (var input = new CheckedInputStream(archive.getInputStream(entry), new CRC32())) {
						if (input.transferTo(OutputStream.nullOutputStream()) != member.size() || input.getChecksum().getValue() != member.crc()) {
							throw new IOException("The ZIP preset entry failed verification: " + entry.getName());
						}
					}
				}
			}
			if (!expected.isEmpty()) throw new IOException("The ZIP is missing files from the staged datapack");
		}
	}

	static final class BoundedZipOutput extends FilterOutputStream {
		private final long maximum;
		private long written;

		BoundedZipOutput(OutputStream out, long maximum) {
			super(out);
			this.maximum = maximum;
		}

		@Override
		public void write(int value) throws IOException {
			requireLimit(Limit.ZIP_BYTES, this.written + 1, this.maximum);
			this.out.write(value);
			this.written++;
		}

		@Override
		public void write(byte[] bytes, int offset, int length) throws IOException {
			long next = this.written + length;
			requireLimit(Limit.ZIP_BYTES, next, this.maximum);
			this.out.write(bytes, offset, length);
			this.written = next;
		}
	}

	private static void cleanup(Path staging) {
		try (var paths = Files.walk(staging)) {
			for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
		} catch (IOException | RuntimeException failure) {
			RTFCommon.LOGGER.warn("Failed to clean hydrology export staging {}", staging, failure);
		}
	}

	interface PackOperations {
		StagedPreset stagePreset(Preset preset, RegistryAccess registries, Path staging, Path pack, FluvialTransportIdentity identity) throws IOException;
		ArtifactFingerprint addBundle(Path pack, WorldExportSnapshot snapshot) throws IOException;
		void verifyBundle(Path zip, FluvialTransportIdentity identity, ArtifactFingerprint manifest) throws IOException;
	}

	private static final class StandardPackOperations implements PackOperations {
		@Override
		public StagedPreset stagePreset(Preset preset, RegistryAccess registries, Path staging, Path pack, FluvialTransportIdentity identity)
			throws IOException {
			try {
				Datapacks.makePreset(preset, registries, staging, pack, "ReTerraForged Hydrology").run();
			} catch (RuntimeException unavailable) {
				throw new Refusal(ExportFailure.TERRAIN_UNPORTABLE, "Cannot generate the frozen preset: " + detail(unavailable));
			}
			try {
				return FluvialTransportIdentities.staged(pack, identity.seed(), identity.dimension());
			} catch (IOException | RuntimeException unavailable) {
				throw new Refusal(ExportFailure.TERRAIN_UNPORTABLE, "Cannot reproduce the world's effective terrain: " + detail(unavailable));
			}
		}

		@Override
		public ArtifactFingerprint addBundle(Path pack, WorldExportSnapshot snapshot) throws IOException {
			return WorldFluvialBundleExporter.exportSnapshot(pack, snapshot).manifestKey().fingerprint();
		}

		@Override
		public void verifyBundle(Path zip, FluvialTransportIdentity identity, ArtifactFingerprint manifest) throws IOException {
			var verified = WorldFluvialBundleVerifier.requireZip(zip, identity.seed(), identity.dimension(), identity.terrain(), identity.shaping());
			if (!identity.equals(verified.transportIdentity()) || !manifest.equals(verified.manifestKey().fingerprint())) {
				throw new Refusal(ExportFailure.SNAPSHOT_INVALID, "The ZIP manifest or transport identity changed after staging");
			}
		}
	}
}
