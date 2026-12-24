package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.LiveWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

import static org.junit.jupiter.api.Assertions.*;

/** The verification with one worker and with 16: the same view, polls, verdict and first failure. */
class TilesAheadTest {
	private static final int TILES = 23;
	private static HydrologyScheduler scheduler;
	@TempDir Path temp;

	@BeforeAll
	static void open() {
		scheduler = HydrologyScheduler.production(16);
	}

	@AfterAll
	static void close() {
		scheduler.closeAndAwait();
	}

	private record Outcome(String content, String failure, int polls, List<Long> grants) {
	}

	private HydrologyArtifactStore store() throws IOException {
		return new HydrologyArtifactStore(this.temp, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
	}

	private static StoredFormFiles.Written write(HydrologyArtifactStore store, StoredForm form, ArtifactFingerprint name) throws IOException {
		return StoredFormFiles.write(store, 42L, ArtifactFingerprint.hashUtf8("tiles input"), ArtifactFingerprint.hashUtf8("tiles settings"),
			"1".repeat(32), 256, ArtifactFingerprint.hashUtf8("tiles provenance"), form, name, scheduler, () -> false);
	}

	private interface Damage {
		void apply(Path raster) throws IOException;
	}

	private Outcome outcome(HydrologyArtifactStore store, StoredFormFiles.Written files, StoredForm original, Damage damage,
		int cancelAt, HydrologyParallelism workers) throws IOException {
		var polls = new AtomicInteger();
		var grants = new ArrayList<Long>();
		String content = null, failure = null;
		Path path = store.directory().resolve(files.raster().fileName()), sane = this.temp.resolve("sane");
		Files.copy(path, sane, StandardCopyOption.REPLACE_EXISTING);
		try (var raster = store.openRaster(files.raster())) {
			// The envelope was sound when it was opened. What the tiles themselves check comes behind that.
			damage.apply(path);
			var view = StoredFormFiles.verificationView(store, raster, files, original, () -> polls.incrementAndGet() == cancelAt, grants::add, workers);
			assertSame(original.tiles, view.tiles);
			content = ContentHash.of(view);
		} catch (IOException | RuntimeException thrown) {
			failure = thrown.toString();
		}
		Files.copy(sane, path, StandardCopyOption.REPLACE_EXISTING);
		return new Outcome(content, failure, polls.get(), grants);
	}

	private Outcome both(HydrologyArtifactStore store, StoredFormFiles.Written files, StoredForm original, Damage damage,
		int cancelAt) throws IOException {
		var single = outcome(store, files, original, damage, cancelAt, HydrologyParallelism.direct());
		var ahead = outcome(store, files, original, damage, cancelAt, scheduler);
		assertEquals(single.content(), ahead.content());
		assertEquals(single.failure(), ahead.failure());
		assertEquals(single.polls(), ahead.polls());
		assertEquals(single.grants().getLast(), ahead.grants().getLast());
		long bound = StoredFormFiles.actualVerificationBytes(original, ArtifactLimits.PREVIEW);
		if (single.failure() == null) {
			assertTrue(Collections.max(ahead.grants()) + RasterContainer.actualRetainedIndexBytes(original) <= bound);
			assertEquals(Collections.max(single.grants()), Collections.max(ahead.grants()), "the pages stay the peak");
			assertNotEquals(single.grants(), ahead.grants(), "several tiles were read at once");
		}
		return single;
	}

	@Test
	void workersKeepTheVerdictAndTheFirstDamageInRowOrder() throws IOException {
		var original = form(1, true);
		var store = this.store();
		var files = write(store, original, ArtifactFingerprint.parse(ContentHash.of(original)));
		var sound = both(store, files, original, raster -> { }, -1);
		assertEquals(files.storedFormHash().value(), sound.content());
		var live = new PagesAheadTest.Unsteady();
		var unsteady = outcome(store, files, original, raster -> { }, -1, new LiveWorkers(scheduler, live));
		assertEquals(sound.content(), unsteady.content());
		assertEquals(sound.polls(), unsteady.polls());
		assertTrue(live.pauses() > 0, "the owner never waited");
		String stopped = both(store, files, original, raster -> { }, sound.polls() - 10).failure();
		assertTrue(stopped.startsWith("java.util.concurrent.CancellationException"), stopped);

		var changed = form(1, true);
		changed.tiles[17].dz[StoredForm.EDGE + 9] ^= 1;
		String different = both(store, files, changed, raster -> { }, -1).failure();
		assertTrue(different.contains("content hash does not match"), different);

		long[] at = new long[TILES];
		try (var raster = store.openRaster(files.raster())) {
			for (int i = 0; i < TILES; i++) at[i] = ArtifactStreams.HEADER_BYTES + raster.tileMetadata(i, 0).offset();
		}
		// Tile 20 ends too early. A wrong checksum in front of it is reported first, also behind a tile that is only different.
		String cut = both(store, files, original, raster -> truncate(raster, at[20] + 5), -1).failure();
		assertTrue(cut.contains("truncated"), cut);
		String checksum = both(store, files, original, raster -> {
			flip(raster, at[3] + 7);
			truncate(raster, at[20] + 5);
		}, -1).failure();
		assertTrue(checksum.contains("CRC32C"), checksum);
		assertEquals(checksum, both(store, files, changed, raster -> flip(raster, at[19] + 7), -1).failure());
	}

	/** The grant of the tiles read at once follows the original, so larger stored ones are read alone. */
	@Test
	void largerStoredTilesAreReadAloneAndStayDifferent() throws IOException {
		var stored = form(2, true);
		var original = form(2, false);
		var store = this.store();
		var files = write(store, stored, ArtifactFingerprint.parse(ContentHash.of(original)));
		assertTrue(both(store, files, original, raster -> { }, -1).failure().contains("content hash does not match"));
		var single = outcome(store, files, original, raster -> { }, -1, HydrologyParallelism.direct());
		var ahead = outcome(store, files, original, raster -> { }, -1, scheduler);
		assertTrue(ahead.grants().containsAll(single.grants()), "every larger tile had its own grant");
	}

	private static void truncate(Path path, long size) throws IOException {
		try (var channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
			channel.truncate(size);
		}
	}

	private static void flip(Path path, long at) throws IOException {
		try (var channel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			var one = ByteBuffer.allocate(1);
			assertEquals(1, channel.read(one, at));
			assertEquals(1, channel.write(one.put(0, (byte) ~one.get(0)).flip(), at));
		}
	}

	private static StoredForm form(long seed, boolean layered) {
		var random = new Random(seed);
		var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, TILES * StoredForm.TILE - 5, 16, 62, new ReadParameters());
		int nx = (int) Math.ceil((h.width - 1) * h.spacing / ChannelVectors.INDEX_CELL) + 1;
		int nz = (int) Math.ceil((h.height - 1) * h.spacing / ChannelVectors.INDEX_CELL) + 1;
		float[] floats = new float[0];
		int[] ints = new int[0];
		var vectors = ChannelVectors.of(new int[] {0}, floats, floats, floats, floats, floats, ints, ints,
			new byte[0], floats, ints, h.originX, h.originZ, nx, nz, new int[nx * nz + 1], ints);
		var tiles = new StoredForm.Tile[h.tilesX];
		int n = StoredForm.EDGE * StoredForm.EDGE;
		for (int tx = 0; tx < tiles.length; tx++) {
			byte[] flags = new byte[n], alluvium = new byte[n], flags2 = new byte[n];
			short[] dz = new short[n], top = new short[n];
			float[] laid = new float[n];
			Arrays.fill(flags, (byte) StoredForm.OWNED);
			for (int i = 0; i < n; i++) {
				dz[i] = (short) random.nextInt(64);
				top[i] = (short) random.nextInt(4096);
				alluvium[i] = (byte) random.nextInt();
				if (random.nextInt(9) == 0) flags2[i] = StoredForm.DEPOSIT;
				laid[i] = random.nextFloat();
			}
			tiles[tx] = layered ? new StoredForm.Tile(tx, 0, dz, top, flags, null, null, alluvium, flags2, laid)
				: new StoredForm.Tile(tx, 0, dz, null, flags, null);
		}
		// About 5 MB of facts, whose page buffers leave their grant to the tiles.
		var facts = BlockFacts.EMPTY.withUnattachedRuns(120 * 4000, sink -> {
			for (int z = 0; z < 120; z++) for (int x = 0; x < 4000; x++) sink.add(z, 5 * x, 5 * x + 1 + (x & 1));
		});
		return new StoredForm(h, tiles, vectors).withBlockFacts(facts);
	}
}
