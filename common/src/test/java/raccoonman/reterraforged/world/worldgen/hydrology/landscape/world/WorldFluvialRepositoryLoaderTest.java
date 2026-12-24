package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RepositoryFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;

/**
 * The world loader on a world of the earlier fixed-set layout ({@code v1}: the bundle's binding, manifest, raster and vectors, as
 * that layout's import kept them): the world is refused as made by an older build, with or without its datapack and whatever its
 * files hold, before any of them is read, and nothing in its folder changes. The loader's table on the layout it reads is
 * {@link WorldLandmassLoaderTest}; this class also holds the helpers both use.
 */
class WorldFluvialRepositoryLoaderTest {
	@TempDir
	static Path temp;
	static Path bundle;
	static int worlds;

	@BeforeAll
	static void setUp() throws IOException {
		RealIslandFixture fixture = RealIslandFixture.get();
		RepositoryFiles files = RepositoryFiles.write(fixture, temp.resolve("preview"), fixture.result.stored.withCurrentVersion());
		Path pack = temp.resolve("pack");
		WorldFluvialBundleExporter.export(pack, files.store, files.manifest);
		bundle = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
	}

	@AfterAll
	static void releaseFixture() {
		bundle = null;
	}

	static WorldFluvialRepositoryLoader.BundleSource directory(Path directory) {
		return name -> {
			try {
				return Files.newInputStream(directory.resolve(name));
			} catch (NoSuchFileException missing) {
				throw new FileNotFoundException(name);
			}
		};
	}

	static final WorldFluvialRepositoryLoader.BundleSource NO_BUNDLE = name -> {
		throw new FileNotFoundException(name);
	};

	static Map<String, String> tree(Path root) throws IOException {
		Map<String, String> hashes = new TreeMap<>();
		if (Files.exists(root)) {
			try (var paths = Files.walk(root)) {
				for (Path path : paths.filter(Files::isRegularFile).toList()) {
					hashes.put(root.relativize(path).toString(), ArtifactFingerprint.hash(Files.readAllBytes(path)).value());
				}
			}
		}
		return hashes;
	}

	// The binding with one of its seven version fields changed and its checksum trailer made valid again.
	static byte[] futureBinding(byte[] encoded, int field, int version) {
		byte[] changed = encoded.clone();
		ByteBuffer.wrap(changed).putInt(4 + 4 * field, version);
		int body = changed.length - ArtifactFingerprint.BYTE_LENGTH;
		System.arraycopy(ArtifactFingerprint.hash(Arrays.copyOf(changed, body)).bytes(), 0, changed, body, ArtifactFingerprint.BYTE_LENGTH);
		return changed;
	}

	static void flip(Path file, long position) throws IOException {
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			ByteBuffer one = ByteBuffer.allocate(1);
			channel.read(one, position);
			one.put(0, (byte) (one.get(0) ^ 0x01));
			one.rewind();
			channel.write(one, position);
		}
	}

	interface IoAction {
		void run() throws IOException;
	}

	static Path io(IoAction action) {
		try {
			action.run();
		} catch (IOException failure) {
			throw new java.io.UncheckedIOException(failure);
		}
		return null;
	}

	/** A world whose store holds the fixed set in {@code v1}: the bundle's four files, byte for byte. */
	static Path fixedSetWorld() throws IOException {
		Path root = Files.createDirectories(temp.resolve("world-" + worlds++));
		Path v1 = Files.createDirectories(WorldFluvialRepositoryLoader.storeRoot(root, WorldFluvialBinding.DIMENSION_ID).resolve("v1"));
		try (var paths = Files.list(bundle)) {
			for (Path path : paths.toList()) {
				Files.copy(path, v1.resolve(path.getFileName()));
			}
		}
		return root;
	}

	static FluvialOverlayRequest request(Path root) {
		return new FluvialOverlayRequest(root, null, WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED, RealIslandFixture.get().preset);
	}

	@Test
	void aWorldOfTheFixedSetIsRefusedAsOlderWithOrWithoutItsDatapackAndLeftAsItIs() throws Exception {
		Path root = fixedSetWorld();
		Path store = WorldFluvialRepositoryLoader.storeRoot(root, WorldFluvialBinding.DIMENSION_ID);
		List<String> opened = new ArrayList<>();
		WorldFluvialRepositoryLoader.BundleSource files = directory(bundle);
		WorldFluvialRepositoryLoader.BundleSource watched = name -> {
			opened.add(name);
			return files.open(name);
		};
		List<String> info = new ArrayList<>(), warn = new ArrayList<>();
		Map<String, String> before = tree(store);
		for (WorldFluvialRepositoryLoader.BundleSource source : List.of(NO_BUNDLE, watched)) {
			WorldFluvialRepositoryLoader loader = new WorldFluvialRepositoryLoader(request -> source, 8, info::add, warn::add);
			FluvialOverlayUnavailableException loading = assertThrows(FluvialOverlayUnavailableException.class, () -> loader.load(request(root)));
			FluvialOverlayUnavailableException verifying = assertThrows(FluvialOverlayUnavailableException.class, () -> loader.verify(request(root)));
			for (FluvialOverlayUnavailableException failure : List.of(loading, verifying)) {
				assertEquals(Reason.UNSUPPORTED_VERSION, failure.reason());
				assertEquals(VersionDirection.OLDER, failure.versionDirection());
				assertTrue(failure.getMessage().contains("has store version 1 (this build reads " + LandmassStore.LAYOUT_VERSION + ")"),
					"the fixed-set refusal identifies both store versions");
			}
			System.out.println("[fixed set] " + (source == NO_BUNDLE ? "without" : "with") + " the bundle -> " + loading.getMessage());
		}
		assertEquals(before, tree(store), "the refused world was changed");
		assertFalse(Files.exists(LandmassStore.directory(store)), "the bundle was imported beside the older landscape");
		assertTrue(opened.isEmpty(), "the bundle was read for a world that already has a store");
		assertTrue(info.isEmpty() && warn.isEmpty(), info + " " + warn);
		// A layout from the future beside it wins the wording: the world was last written by a newer build.
		Files.createDirectories(store.resolve("v" + (LandmassStore.LAYOUT_VERSION + 1)));
		FluvialOverlayUnavailableException newer = assertThrows(FluvialOverlayUnavailableException.class,
			() -> new WorldFluvialRepositoryLoader(request -> NO_BUNDLE, 8, info::add, warn::add).load(request(root)));
		assertEquals(VersionDirection.NEWER, newer.versionDirection(), newer.getMessage());
	}

	// What the files of the fixed set hold is never read: damage to them, or a v1 without its files, is the same older world.
	@Test
	void whatTheFixedSetHoldsIsNotRead() throws Exception {
		List<String> rows = List.of("one flipped byte in the binding", "a binding of version 4", "no binding", "an empty v1");
		for (String row : rows) {
			Path root = fixedSetWorld();
			Path store = WorldFluvialRepositoryLoader.storeRoot(root, WorldFluvialBinding.DIMENSION_ID);
			Path v1 = store.resolve("v1"), binding = v1.resolve(WorldFluvialBinding.FILE_NAME);
			switch (row) {
				case "one flipped byte in the binding" -> flip(binding, 100);
				case "a binding of version 4" -> Files.write(binding, futureBinding(Files.readAllBytes(binding), 0, WorldFluvialBinding.VERSION + 1));
				case "no binding" -> Files.delete(binding);
				default -> {
					try (var paths = Files.list(v1)) {
						for (Path path : paths.toList()) {
							Files.delete(path);
						}
					}
				}
			}
			Map<String, String> before = tree(store);
			WorldFluvialRepositoryLoader loader = new WorldFluvialRepositoryLoader(request -> directory(bundle), 8, message -> {
			}, message -> {
			});
			FluvialOverlayUnavailableException failure = assertThrows(FluvialOverlayUnavailableException.class, () -> loader.load(request(root)), row);
			assertEquals(VersionDirection.OLDER, failure.versionDirection(), row + ": " + failure.getMessage());
			assertEquals(before, tree(store), row + ": the store was changed");
			assertTrue(Files.isDirectory(v1) && !Files.exists(LandmassStore.directory(store)), row);
		}
	}
}
