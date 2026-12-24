package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyPreviewCache;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyPreviewCache.ClearResult;

class PreviewCacheClearingTest {
	private static final ArtifactSerializer<byte[]> BYTES = new ArtifactSerializer<>() {
		@Override public byte[] serialize(byte[] value) { return value; }
		@Override public byte[] deserialize(byte[] payload) { return payload; }
	};

	// Clear runs on the I/O executor, never on the caller, and its line arrives through the client executor.
	@Test
	void clearRunsOffTheClientThreadAndReportsFreedFilesBytesAndPinnedBytes(@TempDir Path game) throws IOException {
		var cache = HydrologyPreviewCache.open(game);
		var store = cache.artifacts();
		var pinned = key("shown result");
		var old = key("earlier result");
		var older = key("older result");
		store.setPins(Set.of(pinned));
		for (var key : List.of(pinned, old, older)) {
			store.write(key, new byte[] {1, 2, 3}, BYTES, CompressionCodec.NONE);
		}
		long each = Files.size(store.directory().resolve(old.fileName()));
		List<Runnable> io = new ArrayList<>();
		List<Runnable> client = new ArrayList<>();
		var clearing = new PreviewCacheClearing(cache::clear, io::add, client::add);
		int[] finished = {0};

		clearing.start(() -> finished[0]++);
		assertEquals(1, io.size(), "Clear is handed to the I/O executor");
		assertTrue(Files.exists(store.directory().resolve(old.fileName())), "nothing is removed on the calling thread");
		assertFalse(clearing.available(false), "Clear is unavailable while it runs");
		clearing.start(() -> finished[0]++);
		assertEquals(1, io.size(), "a second press while one Clear runs starts nothing");

		io.remove(0).run();
		assertNull(clearing.status(), "the line is set on the client thread");
		assertEquals(1, client.size());
		client.remove(0).run();

		assertEquals(1, finished[0]);
		assertTrue(clearing.available(false));
		assertTrue(Files.exists(store.directory().resolve(pinned.fileName())), "the shown result keeps its files");
		assertFalse(Files.exists(store.directory().resolve(old.fileName())));
		assertFalse(Files.exists(store.directory().resolve(older.fileName())));
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEARED, "2", PreviewCacheClearing.size(2 * each))
			.append(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_KEPT, PreviewCacheClearing.size(each))), clearing.status());
	}

	@Test
	void aRunningCalculationMakesClearUnavailable() {
		var clearing = new PreviewCacheClearing(() -> new ClearResult(0, 0, 0, List.of()), Runnable::run, Runnable::run);
		assertTrue(clearing.available(false));
		assertFalse(clearing.available(true), "a calculation runs");
	}

	// Clear stays available while a result is shown: the editor's own store pins it in the cache that Clear empties.
	@Test
	void theResultOnScreenKeepsItsFilesThroughClear(@TempDir Path game) throws IOException {
		var editorStore = new HydrologyArtifactStore(RealisticPreparation.previewRoot(game), ArtifactLimits.PREVIEW,
			HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		var shown = key("shown result");
		var earlier = key("earlier result");
		editorStore.write(shown, new byte[] {1, 2, 3}, BYTES, CompressionCodec.NONE);
		editorStore.write(earlier, new byte[] {4, 5, 6}, BYTES, CompressionCodec.NONE);
		editorStore.setPins(Set.of(shown));
		long bytes = Files.size(editorStore.directory().resolve(shown.fileName()));

		var cleared = HydrologyPreviewCache.open(game).clear();
		assertEquals(bytes, cleared.pinnedBytes(), "the shown result is reported as in use");
		assertEquals(1, cleared.removedFiles());
		assertTrue(Files.exists(editorStore.directory().resolve(shown.fileName())), "the shown result keeps its files");
		assertFalse(Files.exists(editorStore.directory().resolve(earlier.fileName())));
	}

	@Test
	void aFailedClearSaysSoAndCanBeTriedAgain() {
		var clearing = new PreviewCacheClearing(() -> {
			throw new IllegalStateException("cache directory is locked");
		}, Runnable::run, Runnable::run);
		clearing.start(() -> {});
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_FAILED), clearing.status());
		assertTrue(clearing.available(false));
	}

	@Test
	void theLineNamesAnEmptyCacheAndFilesThatStayed() {
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_EMPTY), PreviewCacheClearing.describe(new ClearResult(0, 0, 0, List.of())));
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEARED, "4", "6.0 MB")
			.append(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_NOT_REMOVED, "2")),
			PreviewCacheClearing.describe(new ClearResult(6L << 20, 4, 0, List.of("a: locked", "b: locked"))));
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEARED, "0", "0 B")
			.append(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_KEPT, "512 B")),
			PreviewCacheClearing.describe(new ClearResult(0, 0, 512, List.of())), "only pinned files remain");
	}

	@Test
	void sizesUseTheLargestUnitAtOrAboveOne() {
		assertEquals("0 B", PreviewCacheClearing.size(0));
		assertEquals("1023 B", PreviewCacheClearing.size(1023));
		assertEquals("1.0 KB", PreviewCacheClearing.size(1024));
		assertEquals("1.0 MB", PreviewCacheClearing.size(1L << 20));
		assertEquals("1.5 MB", PreviewCacheClearing.size(3L << 19));
		assertEquals("2.0 GB", PreviewCacheClearing.size(2L << 30));
	}

	private static ArtifactKey key(String name) {
		return new ArtifactKey(ArtifactKind.PREPARED_INPUT, 1, ArtifactFingerprint.hashUtf8(name));
	}
}
