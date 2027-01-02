package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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
	void previewKeepsItsLockUntilDiscardAndOtherStoresHaveNone(@TempDir Path game) throws Exception {
		var cache = HydrologyPreviewCache.open(game);
		var staging = cache.artifacts().createStaging();
		Path root = staging.directory().getParent();
		try {
			Path data = Files.writeString(staging.directory().resolve("pending.tmp"), "live");
			cache.clear();
			assertEquals("live", Files.readString(data));
			try (var channel = FileChannel.open(root.resolve(HydrologyPreviewCache.OWNER), StandardOpenOption.WRITE)) {
				assertThrows(OverlappingFileLockException.class, channel::tryLock);
			}
		} finally {
			staging.discardStaging();
		}
		assertFalse(Files.exists(root));
		var world = new HydrologyArtifactStore(game.resolve("data/reterraforged/hydrology"), ArtifactLimits.TEST,
			HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		var imported = world.createStaging();
		assertFalse(Files.exists(imported.directory().getParent().resolve(HydrologyPreviewCache.OWNER)));
		imported.discardStaging();
	}

	@Test
	void openingAndClearingReclaimOnlyAbandonedPreviewStages(@TempDir Path game) throws Exception {
		var cache = HydrologyPreviewCache.open(game);
		var store = cache.artifacts();
		Path parent = store.directory().getParent();
		Path other = Files.createDirectory(parent.resolve("other"));
		Path kept = Files.writeString(other.resolve("data"), "untouched");
		Path link = Files.createSymbolicLink(parent.resolve(".staging-link"), other);
		Path old = Files.createDirectory(parent.resolve(".staging-old"));
		Files.writeString(Files.createDirectory(old.resolve(store.directory().getFileName())).resolve("old.tmp"), "old");
		Path fresh = Files.createDirectory(parent.resolve(".staging-fresh"));
		Path stage = Files.createDirectory(parent.resolve(".staging-held"));
		Path data = Files.writeString(stage.resolve("unfinished.tmp"), "computing");
		Path owner = stage.resolve(HydrologyPreviewCache.OWNER);
		try (var channel = FileChannel.open(owner, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
		     var held = channel.lock()) {
			for (Path path : new Path[] {stage, other, old}) Files.setLastModifiedTime(path, FileTime.fromMillis(1));
			HydrologyPreviewCache.open(game);
			assertFalse(Files.exists(old));
			assertEquals("computing", Files.readString(data));
		}
		Files.setLastModifiedTime(stage, FileTime.fromMillis(System.currentTimeMillis()));
		assertTrue(cache.clear().failures().isEmpty());
		assertFalse(Files.exists(stage));
		assertTrue(Files.exists(fresh));
		assertTrue(Files.isSymbolicLink(link));
		assertEquals("untouched", Files.readString(kept));
	}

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
