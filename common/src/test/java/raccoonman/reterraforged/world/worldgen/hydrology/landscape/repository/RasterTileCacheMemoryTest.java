package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.lang.ref.Reference;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache.Accounting;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache.MemoryUsage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class RasterTileCacheMemoryTest {
	private static final int NODES = StoredForm.EDGE * StoredForm.EDGE;
	private static final long BYTES = 32 + 16L * Math.ceilDiv(NODES, 16);
	private static final long SHORTS = 32 + 16L * Math.ceilDiv(2 * NODES, 16);
	private static final long FLOATS = 32 + 16L * Math.ceilDiv(4 * NODES, 16);
	private static final long BASIC = BYTES + SHORTS;
	private static final long FULL = 5 * BYTES + 4 * SHORTS + FLOATS + 2 * 64;
	private static final MemoryUsage EMPTY = new MemoryUsage(0, 0, 0);

	private static RasterTileCache cache(Accounting memory, RasterTileCache.Reader reader) {
		var hash = ArtifactFingerprint.hashUtf8("raster-tile-cache");
		var header = new RasterContainer.Header(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.PROD_ALGORITHM_VERSION,
			"0".repeat(32), 0, 0, 1, 2 * StoredForm.TILE + 1, 1, 63, List.of(), 192,
			StoredForm.TILE, StoredForm.APRON_LO, StoredForm.APRON_HI, 3, 1, hash, hash);
		return new RasterTileCache(header, (x, z) -> new RasterContainer.TileMetadata(0, x == 0 ? 17 : x == 1 ? 49 : 0, 0, 0),
			reader, 1, memory);
	}

	private static StoredForm.Tile basic(int tx, int tz) {
		return new StoredForm.Tile(tx, tz, new short[NODES], null, new byte[NODES], null);
	}

	private static StoredForm.Tile full(int tx, int tz) {
		var joins = new RasterContainer.JoinedColumns(new long[] { 128, 129, 130 }, new double[] { 1, 2, 3 });
		return StoredFormFiles.toStoredTile(tx, tz, new RasterContainer.Tile(new short[NODES], new byte[NODES],
			new short[NODES], new short[NODES], new byte[NODES], new byte[NODES], new byte[NODES],
			new float[NODES], new short[NODES], joins));
	}

	@Test
	void arraysAreAlignedSeparatelyIncludingSupportAndBothOddLengthJoinArrays() {
		assertEquals(32, RasterTileCache.arrayBytes(0));
		assertEquals(48, RasterTileCache.arrayBytes(16));
		assertEquals(64, RasterTileCache.arrayBytes(17));
		assertThrows(ArithmeticException.class, () -> RasterTileCache.arrayBytes(Long.MAX_VALUE));
		assertThrows(ArithmeticException.class, () -> RasterTileCache.arrayBytes(Long.MAX_VALUE - 15));
		assertThrows(IllegalArgumentException.class, () -> RasterTileCache.arrayBytes(-1));
		assertEquals(BASIC, RasterTileCache.tileBytes(basic(0, 0)));
		assertEquals(FULL, RasterTileCache.tileBytes(full(1, 0)));
	}

	@Test
	void decodingTransfersOnceAndReadersKeepEvictedAndReleasedTilesChargedAcrossCaches() {
		var memory = new Accounting();
		var peer = cache(memory, RasterTileCacheMemoryTest::basic);
		StoredForm.Tile other = peer.tile(0, 0);
		var tiles = cache(memory, (x, z) -> {
			if (x == 0) {
				assertEquals(new MemoryUsage(64, BASIC, 0), memory.snapshot());
				return basic(x, z);
			}
			assertEquals(new MemoryUsage(96, BASIC, BASIC), memory.snapshot());
			return full(x, z);
		});
		assertNull(tiles.tile(2, 0));
		StoredForm.Tile first = tiles.tile(0, 0);
		assertSame(first, tiles.tile(0, 0));
		assertEquals(new MemoryUsage(0, 2 * BASIC, 0), memory.snapshot());
		StoredForm.Tile second = tiles.tile(1, 0);
		assertEquals(2, tiles.loads());
		assertEquals(1, tiles.resident());
		assertEquals(new MemoryUsage(0, BASIC + FULL, BASIC), memory.snapshot());
		tiles.release();
		tiles.release();
		assertEquals(0, tiles.resident());
		assertEquals(new MemoryUsage(0, BASIC, BASIC + FULL), memory.snapshot());
		peer.release();
		assertEquals(new MemoryUsage(0, 0, 2 * BASIC + FULL), memory.snapshot());
		Reference.reachabilityFence(first);
		Reference.reachabilityFence(second);
		Reference.reachabilityFence(other);
		Reference.reachabilityFence(tiles);
		Reference.reachabilityFence(peer);
	}

	@Test
	void failedDecodeDropsOnlyItsBlobAndPreservesTheRefusalForRetry() {
		var memory = new Accounting();
		var reservations = new HeapReservations(new AdmissionCollector(() -> 0, () -> {}));
		var shortage = reservations.refusal(0, 1, 0, reservations.snapshot());
		var io = new IOException("bad raster");
		var attempts = new AtomicInteger();
		var tiles = cache(memory, (x, z) -> {
			assertEquals(new MemoryUsage(64, 0, 0), memory.snapshot());
			return switch (attempts.incrementAndGet()) {
				case 1 -> throw shortage;
				case 2 -> throw io;
				default -> basic(x, z);
			};
		});
		assertSame(shortage, assertThrows(HeapReservations.Shortage.class, () -> tiles.tile(0, 0)));
		assertEquals(EMPTY, memory.snapshot());
		assertSame(io, assertThrows(RasterTileCache.TileUnavailableException.class, () -> tiles.tile(0, 0)).getCause());
		assertEquals(EMPTY, memory.snapshot());
		assertEquals(0, tiles.occupied());
		assertEquals(0, tiles.resident());
		StoredForm.Tile retried = tiles.tile(0, 0);
		assertEquals(1, tiles.loads());
		assertEquals(new MemoryUsage(0, BASIC, 0), memory.snapshot());
		Reference.reachabilityFence(retried);
		Reference.reachabilityFence(tiles);
	}
}
