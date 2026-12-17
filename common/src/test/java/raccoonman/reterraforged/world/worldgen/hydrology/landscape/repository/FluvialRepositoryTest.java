package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository.Part;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreMemoryFaults;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * The overlay read from files (StoredFormFiles + manifest v3, opened through FluvialRepository) is the in-memory overlay of part 1,
 * bit for bit, on both cell paths; the tile cache keeps its bound under concurrent readers and changes no answer; open verifies.
 */
class FluvialRepositoryTest {
	static final int TILE_BLOCKS = RealIslandFixture.TILE_BLOCKS;
	private static final String STORE_DIRECTORY = "v" + HydrologyArtifactStore.STORE_VERSION;
	static RealIslandFixture fixture;

	@org.junit.jupiter.api.AfterAll
	static void releaseFixture() {
		fixture = null;
	}
	static RepositoryFiles files;
	@TempDir
	static Path temp;

	@BeforeAll
	static void setUp() throws IOException {
		fixture = RealIslandFixture.get();
		files = RepositoryFiles.write(fixture, temp.resolve("store"));
		System.out.printf("[repository] raster %d bytes, vectors %d bytes, manifest %d bytes; owned box %d,%d .. %d,%d%n", Files.size(files.raster()),
			Files.size(files.vectors()), Files.size(files.manifestFile()), fixture.box[0], fixture.box[1], fixture.box[2], fixture.box[3]);
	}

	static FluvialRepository.Opened open(int tiles) throws FluvialOverlayUnavailableException {
		return FluvialRepository.open(files.storeRoot, files.manifest.key(), files.identity, tiles);
	}

	static RasterTileCache cache(RealisticFluvialOverlay overlay) {
		return overlay.islands().get(0).tiles();
	}

	@Test
	void ownershipFromTheIndexIsTheReadLayersOnEveryBlock() throws Exception {
		RealisticFluvialOverlay overlay = open(RasterTileCache.DEFAULT_CAPACITY).overlay();
		long checked = 0, owned = 0;
		for (int z = fixture.box[1] - 40; z <= fixture.box[3] + 40; z++) {
			for (int x = fixture.box[0] - 40; x <= fixture.box[2] + 40; x++) {
				boolean expected = fixture.overlay.owns(x, z);
				if (overlay.owns(x, z) != expected) {
					fail("file-backed owns " + !expected + " but the read layer says " + expected + " at " + x + "," + z);
				}
				owned += expected ? 1 : 0;
				checked++;
			}
		}
		// Blocks of the lattice whose tiles are absent and blocks off the lattice decode nothing.
		RealisticFluvialOverlay fresh = open(RasterTileCache.DEFAULT_CAPACITY).overlay();
		StoredForm.Header h = fixture.reader.header();
		RasterTileCache tiles = cache(fresh);
		int absent = 0;
		for (int tz = 0; tz < h.tilesZ; tz++) {
			for (int tx = 0; tx < h.tilesX; tx++) {
				if (!tiles.present(tx, tz)) {
					absent++;
					assertTrue(!fresh.owns((float) (h.originX + (tx * 128 + 64) * h.spacing), (float) (h.originZ + (tz * 128 + 64) * h.spacing)));
				}
			}
		}
		fresh.owns((float) h.originX - 100, (float) h.originZ - 100);
		assertEquals(0, tiles.loads(), "answering from the index decoded a tile");
		System.out.printf("[repository] ownership equal to the in-memory overlay on %d blocks (%d owned); %d absent tiles answered from the index%n", checked, owned, absent);
	}

	/** Generator tiles holding water and generator tiles across a raster tile border, both inside the island. */
	static List<int[]> comparedTiles() {
		List<int[]> tiles = new ArrayList<>(RealisticFluvialOverlayTest.waterTiles(fixture, 4));
		StoredForm.Header h = fixture.reader.header();
		int borderX = (int) (h.originX + StoredForm.TILE * h.spacing), borderZ = (int) (h.originZ + StoredForm.TILE * h.spacing);
		int midX = (fixture.box[0] + fixture.box[2]) / 2, midZ = (fixture.box[1] + fixture.box[3]) / 2;
		tiles.add(new int[] { Math.floorDiv(borderX, TILE_BLOCKS), Math.floorDiv(midZ, TILE_BLOCKS) });
		tiles.add(new int[] { Math.floorDiv(midX, TILE_BLOCKS), Math.floorDiv(borderZ, TILE_BLOCKS) });
		tiles.add(new int[] { Math.floorDiv(borderX, TILE_BLOCKS), Math.floorDiv(borderZ, TILE_BLOCKS) });
		return tiles;
	}

	@Test
	void bothCellPathsAreTheInMemoryOverlaysBitForBit() throws Exception {
		RealisticFluvialOverlay overlay = open(RasterTileCache.DEFAULT_CAPACITY).overlay();
		GeneratorContext memory = fixture.context();
		GeneratorContext disk = GeneratorContext.makeCached(fixture.preset, fixture.noise, RealIslandFixture.SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		Cell a = new Cell(), b = new Cell();
		long cells = 0, owned = 0, water = 0, uncached = 0;
		try {
			for (int[] t : comparedTiles()) {
				try (Tile expected = memory.generator.generate(t[0], t[1]).join(); Tile actual = disk.generator.generate(t[0], t[1]).join()) {
					for (int i = 0; i < expected.getBacking().length; i++) {
						RealisticFluvialOverlayTest.assertSameCell(expected.getBacking()[i], actual.getBacking()[i], "tile " + t[0] + "," + t[1] + " cell " + i);
						cells++;
						water += raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform.holdsWater(actual.getBacking()[i].fluvialLandform) ? 1 : 0;
					}
				}
				for (int dz = 0; dz < TILE_BLOCKS; dz += 3) {
					for (int dx = 0; dx < TILE_BLOCKS; dx += 3) {
						int x = t[0] * TILE_BLOCKS + dx, z = t[1] * TILE_BLOCKS + dz;
						memory.lookup.applyCell(a.reset(), x, z, false, true);
						disk.lookup.applyCell(b.reset(), x, z, false, true);
						RealisticFluvialOverlayTest.assertSameCell(a, b, "uncached " + x + "," + z);
						owned += overlay.owns(x, z) ? 1 : 0;
						uncached++;
					}
				}
			}
		} finally {
			memory.close();
			disk.close();
		}
		assertTrue(water > 0 && owned > 0, "the compared tiles hold no water or no owned cell");
		System.out.printf("[repository] tile path: %d cells bit-identical (%d holding water); uncached path: %d cells bit-identical (%d owned)%n", cells, water, uncached, owned);
	}

	@Test
	void theCacheKeepsItsBoundUnderSixteenThreadsAndReleaseChangesNoAnswer() throws Exception {
		int capacity = 2;
		RealisticFluvialOverlay bounded = open(capacity).overlay();
		StoredForm.Header h = fixture.reader.header();
		RealisticFluvialOverlay unbounded = open(h.tilesX * h.tilesZ).overlay();
		RasterTileCache tiles = cache(bounded);
		int points = 4096;
		int[] xs = new int[points], zs = new int[points];
		float[] base = new float[points], beachNoise = new float[points], height = new float[points], level = new float[points];
		byte[] landform = new byte[points];
		SplittableRandom random = new SplittableRandom(7);
		Cell cell = new Cell();
		for (int i = 0; i < points; i++) {
			xs[i] = random.nextInt(fixture.box[0], fixture.box[2] + 1);
			zs[i] = random.nextInt(fixture.box[1], fixture.box[3] + 1);
			fixture.heightmap.applyTerrain(cell.reset(), xs[i], zs[i]);
			base[i] = cell.height;
			beachNoise[i] = cell.beachNoise;
			fixture.overlay.compose(cell, xs[i], zs[i]);
			height[i] = cell.height;
			level[i] = cell.fluvialWaterLevel;
			landform[i] = cell.fluvialLandform;
		}
		AtomicInteger maximum = new AtomicInteger();
		AtomicBoolean running = new AtomicBoolean(true);
		AtomicReference<String> failure = new AtomicReference<>();
		AtomicInteger releases = new AtomicInteger();
		CountDownLatch start = new CountDownLatch(1);
		List<Thread> threads = new ArrayList<>();
		for (int t = 0; t < 16; t++) {
			int seed = t;
			threads.add(new Thread(() -> {
				SplittableRandom mine = new SplittableRandom(seed);
				Cell c = new Cell();
				Object scratch = bounded.newScratch();
				try {
					start.await();
					for (int n = 0; n < 6000 && failure.get() == null; n++) {
						int i = mine.nextInt(points);
						RealisticFluvialOverlay overlay = (n & 1) == 0 ? bounded : unbounded;
						c.reset();
						c.height = base[i];
						c.beachNoise = beachNoise[i];
						overlay.compose(c, xs[i], zs[i], scratch);
						if (Float.floatToRawIntBits(c.height) != Float.floatToRawIntBits(height[i]) || c.fluvialLandform != landform[i]
							|| Float.floatToRawIntBits(c.fluvialWaterLevel) != Float.floatToRawIntBits(level[i])) {
							failure.compareAndSet(null, "answer changed at " + xs[i] + "," + zs[i]);
						}
						maximum.accumulateAndGet(tiles.resident(), Math::max);
					}
				} catch (Throwable error) {
					failure.compareAndSet(null, error.toString());
				}
			}));
		}
		Thread watcher = new Thread(() -> {
			while (running.get()) {
				maximum.accumulateAndGet(tiles.resident(), Math::max);
				if ((releases.incrementAndGet() & 63) == 0) {
					bounded.release();
				}
				Thread.onSpinWait();
			}
		});
		threads.forEach(Thread::start);
		watcher.start();
		start.countDown();
		for (Thread thread : threads) {
			thread.join(300_000);
			assertTrue(!thread.isAlive(), "a reader did not finish");
		}
		running.set(false);
		watcher.join(10_000);
		if (failure.get() != null) {
			fail(failure.get());
		}
		assertTrue(maximum.get() <= capacity, "the cache held " + maximum.get() + " tiles, its capacity is " + capacity);
		assertTrue(tiles.occupied() <= capacity && tiles.resident() == tiles.occupied(), "slots " + tiles.occupied() + ", counted " + tiles.resident());
		assertTrue(tiles.loads() > capacity, "the readers never evicted, so the bound was not exercised");
		System.out.printf("[repository] 16 threads x 6000 reads: most tiles held %d (capacity %d), %d loads, %d release sweeps, answers unchanged%n",
			maximum.get(), capacity, tiles.loads(), releases.get() / 64);
	}

	@ParameterizedTest
	@EnumSource(Part.class)
	void aMemoryRefusalAtEachReadLeavesTheStoreIntact(Part part) throws Exception {
		Path copy = copyStore("memory-" + part);
		var before = storeState(copy);
		Throwable direct = part == Part.RASTER ? new OutOfMemoryError("simulated read failure") : StoreMemoryFaults.refused();
		for (Throwable fault : List.of(direct, StoreMemoryFaults.wrapped(StoreMemoryFaults.shortage()))) {
			String at = part + " / " + fault.getClass().getSimpleName();
			var failure = assertThrows(FluvialOverlayUnavailableException.class,
				() -> FluvialRepository.load(copy, files.manifest.key(), files.identity, 1, true, failRead(part, fault)), at);
			assertEquals(Reason.NOT_ENOUGH_MEMORY, failure.reason(), at);
			assertSame(fault, failure.getCause(), at);
			assertEquals(before, storeState(copy), at);
		}
	}

	private static FluvialRepository.Reader failRead(Part target, Throwable fault) {
		return new FluvialRepository.Reader() {
			@Override
			<T> T read(Part part, ArtifactKey key, String island, FluvialRepository.Read<T> source) throws FluvialOverlayUnavailableException {
				return super.read(part, key, island, () -> {
					T result = source.run();
					if (part != target) return result;
					if (fault instanceof IOException checked) throw checked;
					if (fault instanceof RuntimeException unchecked) throw unchecked;
					throw (OutOfMemoryError) fault;
				});
			}
		};
	}

	private record StoreFile(Object key, FileTime modified, ArtifactFingerprint bytes) {}

	private static Map<Path, StoreFile> storeState(Path root) throws IOException {
		Map<Path, StoreFile> state = new HashMap<>();
		try (var paths = Files.walk(root)) {
			for (Path path : paths.toList()) {
				BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
				state.put(root.relativize(path), new StoreFile(attributes.fileKey(), attributes.lastModifiedTime(),
					attributes.isRegularFile() ? ArtifactFingerprint.hash(Files.readAllBytes(path)) : null));
			}
		}
		return state;
	}

	@Test
	void openVerifiesEveryFileSoAFlippedTileByteFailsBeforeAnyTileIsRead() throws Exception {
		Path copy = copyStore("flipped-at-open");
		long position = tileBlobPosition(copy);
		flip(copy.resolve(STORE_DIRECTORY).resolve(files.written.raster().fileName()), position);
		var before = storeState(copy);
		FluvialOverlayUnavailableException failure = assertThrows(FluvialOverlayUnavailableException.class,
			() -> FluvialRepository.open(copy, files.manifest.key(), files.identity, 8));
		assertEquals(Reason.CORRUPT, failure.reason());
		assertEquals(before, storeState(copy));
		System.out.println("[repository] flipped tile byte at open: " + failure.getMessage());
	}

	@Test
	void aTileDamagedAfterOpenThrowsOnItsFirstRead() throws Exception {
		Path copy = copyStore("flipped-after-open");
		RealisticFluvialOverlay overlay = FluvialRepository.open(copy, files.manifest.key(), files.identity, 8).overlay();
		long position = tileBlobPosition(copy);
		flip(copy.resolve(STORE_DIRECTORY).resolve(files.written.raster().fileName()), position);
		int[] block = blockInFirstPresentTile();
		Cell cell = new Cell();
		fixture.heightmap.applyTerrain(cell.reset(), block[0], block[1]);
		UncheckedIOException failure = assertThrows(UncheckedIOException.class, () -> overlay.compose(cell, block[0], block[1]));
		System.out.println("[repository] damaged tile after open: " + failure.getMessage());
	}

	@Test
	void identityMismatchesAreBoundElsewhere() {
		FluvialRepository.Identity id = files.identity;
		FluvialRepository.Identity[] others = {
			new FluvialRepository.Identity(id.seed() ^ (1L << 40), id.inputFingerprint(), id.settingsFingerprint(), id.unitsPerNormalized(), id.seaLevel()),
			new FluvialRepository.Identity(id.seed(), id.inputFingerprint(), id.settingsFingerprint(), id.unitsPerNormalized() + 64, id.seaLevel()),
			new FluvialRepository.Identity(id.seed(), id.inputFingerprint(), id.settingsFingerprint(), id.unitsPerNormalized(), id.seaLevel() + 1),
		};
		for (FluvialRepository.Identity other : others) {
			FluvialOverlayUnavailableException failure = assertThrows(FluvialOverlayUnavailableException.class,
				() -> FluvialRepository.open(files.storeRoot, files.manifest.key(), other, 8));
			assertEquals(Reason.BOUND_ELSEWHERE, failure.reason(), failure.getMessage());
			System.out.println("[repository] " + failure.getMessage());
		}
	}

	@Test
	void theSeaLevelInBlocksIsLevelsWaterTimesTheWorldHeight() throws Exception {
		// RTF's land test is height > Levels.water: for sea level 63 the shoreline lies at 62 blocks.
		assertEquals(62.0, FluvialRepository.Identity.seaLevelBlocks(fixture.levels));
		assertEquals(fixture.levels.water * fixture.levels.worldHeight, files.identity.seaLevel());
		try (RasterContainer raster = RasterContainer.open(files.raster(), files.written.raster(), HydrologyArtifactCodecs.production(), FluvialRepository.LIMITS)) {
			assertEquals(Double.doubleToRawLongBits(files.identity.seaLevel()), Double.doubleToRawLongBits(raster.header().seaLevel()), "the header carries the helper's value");
		}
		open(8);
		// A result written with Levels.waterLevel (63) belongs to no world of this preset.
		StoredForm stored = fixture.result.stored;
		StoredForm.Header h = stored.header;
		StoredForm at63 = new StoredForm(new StoredForm.Header(h.originX, h.originZ, h.spacing, h.width, h.height, fixture.levels.waterLevel, h.read),
			stored.tiles, stored.vectors);
		RepositoryFiles wrong = RepositoryFiles.write(fixture, temp.resolve("sea-63"), at63);
		FluvialOverlayUnavailableException failure = assertThrows(FluvialOverlayUnavailableException.class,
			() -> FluvialRepository.open(wrong.storeRoot, wrong.manifest.key(), wrong.identity, 8));
		assertEquals(Reason.BOUND_ELSEWHERE, failure.reason());
		assertTrue(failure.getMessage().contains("63.0") && failure.getMessage().contains("62.0"), failure.getMessage());
		System.out.println("[repository] header sea level 63: " + failure.getMessage());
	}

	// No file handle outlives a tile load: on Windows an open handle makes moving the store directory fail (the editor's publication
	// and the world loader's import both move directories), and a read after the files are gone must fail, not reuse a handle.
	@Test
	void theStoreCanBeReplacedAndDeletedWhileTheOverlayIsReferencedAndAfterClose() throws Exception {
		Path copy = copyStore("replaced-while-open");
		FluvialRepository.Opened opened = FluvialRepository.open(copy, files.manifest.key(), files.identity, 8);
		int[] reads = readEverywhere(opened.overlay());
		assertTrue(reads[0] > 0 && opened.overlay().islands().get(0).tiles().loads() > 1, "several tiles were read");
		Path moved = temp.resolve("replaced-while-open-moved");
		Files.move(copy, moved, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
		Files.move(moved, copy, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
		Path raster = copy.resolve(STORE_DIRECTORY).resolve(files.written.raster().fileName());
		Files.copy(files.raster(), raster, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		try (var paths = Files.list(copy.resolve(STORE_DIRECTORY))) {
			for (Path path : paths.toList()) {
				Files.delete(path);
			}
		}
		Files.delete(copy.resolve(STORE_DIRECTORY));
		assertTrue(opened.overlay() != null, "the overlay is still referenced");
		// With the files gone, a tile not in the cache cannot load: an unchecked failure, never a silent zero correction.
		opened.overlay().release();
		int[] block = blockInFirstPresentTile();
		Cell cell = new Cell();
		fixture.heightmap.applyTerrain(cell.reset(), block[0], block[1]);
		assertThrows(UncheckedIOException.class, () -> opened.overlay().compose(cell, block[0], block[1]));
		opened.close();
		opened.close();

		Path second = copyStore("deleted-after-close");
		FluvialRepository.Opened again = FluvialRepository.open(second, files.manifest.key(), files.identity, 8);
		readEverywhere(again.overlay());
		again.close();
		Files.move(second, temp.resolve("deleted-after-close-moved"), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
		second = temp.resolve("deleted-after-close-moved");
		try (var paths = Files.list(second.resolve(STORE_DIRECTORY))) {
			for (Path path : paths.toList()) {
				Files.delete(path);
			}
		}
		System.out.printf("[repository] store replaced and deleted while referenced after %d reads on 8 threads, %d tile loads%n", reads[0],
			opened.overlay().islands().get(0).tiles().loads());
	}

	// Composes owned blocks across the island from eight threads; returns the number of cells read.
	static int[] readEverywhere(RealisticFluvialOverlay overlay) throws Exception {
		List<int[]> blocks = new ArrayList<>();
		for (int z = fixture.box[1]; z <= fixture.box[3]; z += 48) {
			for (int x = fixture.box[0]; x <= fixture.box[2]; x += 48) {
				if (fixture.overlay.owns(x, z)) {
					blocks.add(new int[] { x, z });
				}
			}
		}
		AtomicInteger count = new AtomicInteger();
		AtomicReference<Throwable> failure = new AtomicReference<>();
		List<Thread> threads = new ArrayList<>();
		for (int t = 0; t < 8; t++) {
			int offset = t;
			Thread thread = new Thread(() -> {
				Cell cell = new Cell();
				try {
					for (int i = offset; i < blocks.size(); i += 8) {
						int[] b = blocks.get(i);
						fixture.heightmap.applyTerrain(cell.reset(), b[0], b[1]);
						overlay.compose(cell, b[0], b[1]);
						count.incrementAndGet();
					}
				} catch (Throwable thrown) {
					failure.set(thrown);
				}
			});
			threads.add(thread);
			thread.start();
		}
		for (Thread thread : threads) {
			thread.join();
		}
		if (failure.get() != null) {
			throw new AssertionError("a reader failed", failure.get());
		}
		return new int[] { count.get() };
	}

	static Path copyStore(String name) throws IOException {
		Path copy = temp.resolve(name);
		Path directory = Files.createDirectories(copy.resolve(STORE_DIRECTORY));
		try (var paths = Files.list(files.store.directory())) {
			for (Path path : paths.toList()) {
				Files.copy(path, directory.resolve(path.getFileName()));
			}
		}
		return copy;
	}

	// A byte in the middle of the first present tile's blob, as a file position.
	static long tileBlobPosition(Path store) throws IOException {
		StoredForm.Header h = fixture.reader.header();
		try (RasterContainer raster = RasterContainer.open(store.resolve(STORE_DIRECTORY).resolve(files.written.raster().fileName()), files.written.raster(),
			HydrologyArtifactCodecs.production(), FluvialRepository.LIMITS)) {
			for (int tz = 0; tz < h.tilesZ; tz++) {
				for (int tx = 0; tx < h.tilesX; tx++) {
					RasterContainer.TileMetadata entry = raster.tileMetadata(tx, tz);
					if (entry.present()) {
						return ArtifactStreams.HEADER_BYTES + entry.offset() + entry.length() / 2;
					}
				}
			}
		}
		throw new AssertionError("no present tile");
	}

	static int[] blockInFirstPresentTile() {
		StoredForm.Header h = fixture.reader.header();
		for (int tz = 0; tz < h.tilesZ; tz++) {
			for (int tx = 0; tx < h.tilesX; tx++) {
				if (fixture.result.stored.tiles[tz * h.tilesX + tx] != null) {
					for (int j = tz * 128; j < Math.min(h.height, tz * 128 + 128); j++) {
						for (int i = tx * 128; i < Math.min(h.width, tx * 128 + 128); i++) {
							int x = (int) (h.originX + i * h.spacing), z = (int) (h.originZ + j * h.spacing);
							if (fixture.overlay.owns(x, z)) {
								return new int[] { x, z };
							}
						}
					}
				}
			}
		}
		throw new AssertionError("no owned block");
	}

	static void flip(Path file, long position) throws IOException {
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			ByteBuffer one = ByteBuffer.allocate(1);
			channel.read(one, position);
			one.put(0, (byte) (one.get(0) ^ 0x10));
			one.rewind();
			channel.write(one, position);
		}
	}
}
