package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HydrologyPreviewCacheTest {
	private static final ArtifactSerializer<byte[]> BYTES = new ArtifactSerializer<>() {
		@Override public byte[] serialize(byte[] value) { return value; }
		@Override public byte[] deserialize(byte[] payload) { return payload; }
	};

	@Test
	void quotaEvictsOldUnpinnedArtifactsAcrossHandles(@TempDir Path game) throws Exception {
		var cache = HydrologyPreviewCache.open(game);
		var store = cache.artifacts();
		var other = cache.artifacts();
		var pinned = key("pinned");
		var old = key("old");
		var fresh = key("fresh");
		store.write(pinned, new byte[] {1}, BYTES, CompressionCodec.NONE);
		store.write(old, new byte[] {2}, BYTES, CompressionCodec.NONE);
		store.write(fresh, new byte[] {3}, BYTES, CompressionCodec.NONE);
		Files.setLastModifiedTime(store.directory().resolve(pinned.fileName()), FileTime.fromMillis(1));
		Files.setLastModifiedTime(store.directory().resolve(old.fileName()), FileTime.fromMillis(2));
		Files.setLastModifiedTime(store.directory().resolve(fresh.fileName()), FileTime.fromMillis(3));
		long bytes = Files.size(store.directory().resolve(fresh.fileName()));
		try (var lease = cache.pin(Set.of(pinned))) {
			other.enforceQuota(bytes * 2);
			assertTrue(Files.exists(store.directory().resolve(pinned.fileName())), "the shared preview lease pins the oldest artifact");
			assertFalse(Files.exists(store.directory().resolve(old.fileName())), "quota removes the oldest unpinned artifact");
			assertTrue(Files.exists(store.directory().resolve(fresh.fileName())));
		}
	}

	@Test
	void clearPreservesPinsAndActiveStagingAndInvalidatesQueuedOptionalWrites(@TempDir Path game) throws Exception {
		var cache = HydrologyPreviewCache.open(game);
		var store = cache.artifacts();
		var pinned = key("pinned");
		var discarded = key("discarded");
		var queued = key("queued");
		store.setPins(Set.of(pinned));
		store.write(pinned, new byte[] {1}, BYTES, CompressionCodec.NONE);
		store.write(discarded, new byte[] {2}, BYTES, CompressionCodec.NONE);
		long bytes = Files.size(store.directory().resolve(pinned.fileName()));
		Path active = Files.writeString(store.directory().resolve("active.tmp"), "preview writer");
		var running = new AtomicReference<Runnable>();
		var result = store.readThrough(queued, BYTES, () -> new byte[] {3}, running::set);

		var cleared = cache.clear();
		assertEquals(1, cleared.removedFiles());
		assertEquals(bytes, cleared.removedBytes());
		assertEquals(bytes, cleared.pinnedBytes());
		assertTrue(cleared.failures().isEmpty());
		assertTrue(Files.exists(active), "Clear leaves active staging to its owner");
		assertTrue(Files.exists(store.directory().resolve(pinned.fileName())));

		running.get().run();
		assertArrayEquals(new byte[] {3}, result.join());
		assertFalse(Files.exists(store.directory().resolve(queued.fileName())), "a pre-Clear optional write cannot repopulate the preview cache");
	}

	private static ArtifactKey key(String name) {
		return new ArtifactKey(ArtifactKind.PREPARED_INPUT, 1, ArtifactFingerprint.hashUtf8(name));
	}
}
