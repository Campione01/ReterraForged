package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.function.ObjLongConsumer;

import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.GrantObserver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.HeapAllowance;

/** One canonical run owns the transferred STANDARD leases until READY or abandonment. */
final class ReadyLeases implements AutoCloseable {
	private final Cleanup held = new Cleanup();
	private final @Nullable ObjLongConsumer<String> probe;
	private @Nullable HeapAllowance current;
	private @Nullable HeapAllowance completed;
	private @Nullable HeapAllowance publisher;
	private @Nullable GrantObserver publishing;
	private long publishingBytes;

	ReadyLeases(@Nullable ObjLongConsumer<String> probe) {
		this.probe = probe;
	}

	void beginComputation() {
		if (this.current != null) throw new IllegalStateException("Previous island has not joined the manifest");
		if (this.completed != null) {
			this.completed.handToNext();
			this.completed = null;
		}
	}

	void take(HeapAllowance lease) {
		if (this.current != null) throw new IllegalStateException("An island may transfer only one lease");
		this.held.add(lease::close);
		this.publisher = this.current = lease;
	}

	void publishedMember() {
		if (this.current == null) return;
		this.current.publishedMember();
		this.completed = this.current;
		this.current = null;
	}

	GrantObserver observer(String part) {
		return this.current == null ? GrantObserver.NONE : observer(this.current, part);
	}

	private GrantObserver observer(HeapAllowance lease, String part) {
		return bytes -> {
			lease.publicationBytes(part, bytes);
			if (this.probe != null) this.probe.accept(part, bytes);
		};
	}

	@FunctionalInterface
	interface GeometryIO { void run() throws IOException; }

	void geometry(String part, GeodesicOwnership geometry, GeometryIO operation) throws IOException {
		var grant = observer(part);
		try (var cleanup = new Cleanup()) {
			cleanup.add(() -> grant.resize(0));
			if (grant != GrantObserver.NONE) grant.resize(GeodesicOwnershipStore.geometryWorkspaceBytes(geometry));
			operation.run();
		}
	}

	void publish(int members, Collection<CanonicalLandmassFile.Prepared> metadata) {
		if (this.publisher == null) return;
		long references = 0;
		for (var member : metadata) references += member.geometryKeys().size();
		// Even if the last island was FAST or cached, the set still has one shared publication workspace.
		var publishing = this.publishing = observer(this.publisher, "publish");
		this.held.first(() -> publishing.resize(0));
		publishing.resize(this.publishingBytes = publishBytes(members, references));
	}

	/** Reads a geometry file of an earlier run during the publication, {@code bytes} of heap beside the workspace of {@link #publish}. */
	void publishedGeometry(long bytes, GeometryIO operation) throws IOException {
		try (var cleanup = new Cleanup()) {
			var grant = this.publishing;
			if (grant != null) {
				cleanup.add(() -> grant.resize(this.publishingBytes));
				grant.resize(Math.addExact(this.publishingBytes, bytes));
			}
			operation.run();
		}
	}

	static long publishBytes(int members, long geometryReferences) {
		// ArtifactStreams frame and serializer buffers, growing manifest buffer plus copies, decoded
		// entries (including continent arrays), and key lists, paths and pin sets before deduplication.
		long streams = (1L << 20) + 4L * (64L << 10);
		long manifest = 4L * WorldFluvialManifestSerializer.V3.MAXIMUM_PAYLOAD_BYTES + (16L << 10) * members;
		long files = 1L + 3L * members + geometryReferences;
		return streams + manifest + (4L << 10) * files;
	}

	@Override public void close() {
		this.held.close();
	}

	/** Run all releases once. Try-with-resources preserves an earlier refusal or cancellation. */
	static final class Cleanup implements AutoCloseable {
		private final ArrayDeque<Runnable> actions = new ArrayDeque<>();

		void add(Runnable release) { this.actions.addLast(release); }
		void first(Runnable release) { this.actions.addFirst(release); }

		@Override public void close() {
			Throwable first = null;
			while (!this.actions.isEmpty()) {
				try {
					this.actions.removeFirst().run();
				} catch (RuntimeException | Error failure) {
					if (first == null) first = failure;
					else if (first != failure) first.addSuppressed(failure);
				}
			}
			if (first instanceof RuntimeException failure) throw failure;
			if (first instanceof Error failure) throw failure;
		}
	}
}
