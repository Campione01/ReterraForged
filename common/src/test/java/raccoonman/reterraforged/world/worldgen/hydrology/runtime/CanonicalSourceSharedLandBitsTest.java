package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * Review M4: a lookup keeps nothing between calls. What its nearest-land searches learn is in the world's shared LAND bits, so
 * the next lookup, on whatever thread, reads it there; and those bits are bounded while a store holds the world.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 180 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalSourceSharedLandBitsTest {
	private static final AtomicLong SAMPLES = new AtomicLong();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	/** Island S around the origin and island N 40,000 blocks south; open ocean everywhere else. */
	static boolean land(int x, int z) {
		SAMPLES.incrementAndGet();
		return Math.abs(x) <= 320 && Math.abs(z) <= 320 || Math.abs(x) <= 320 && Math.abs(z - 40_000) <= 320;
	}

	@Test
	void theNextLookupOnAnotherThreadReadsWhatTheFirstOnesSearchStored(@TempDir Path directory) throws Exception {
		ExecutorService other = Executors.newSingleThreadExecutor();
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceSharedLandBitsTest::land)) {
			// An open-ocean cell: the search for LAND within reach samples every 16-grid node around it once.
			int cellX = 20_000 / 16, cellZ = 30_000 / 16;
			long before = SAMPLES.get();
			assertEquals(0, world.discover(cellX, cellZ).plans().size());
			long cold = SAMPLES.get() - before;
			before = SAMPLES.get();
			assertEquals(0, TestDeadlines.get(other.submit(() -> world.discover(cellX + 1, cellZ)), 60, TimeUnit.SECONDS).plans().size());
			long neighbour = SAMPLES.get() - before;
			assertTrue(cold > 2_000, "the first ocean cell searched its reach: " + cold + " samples");
			assertTrue(neighbour * 4 < cold, "the neighbouring cell, asked on another thread, searched again: " + neighbour + " samples after " + cold);
		} finally {
			other.shutdownNow();
		}
	}

	@Test
	void theSharedLandBitsAreDroppedBeyondTheirBoundWhenNobodyIsInside(@TempDir Path directory) throws Exception {
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceSharedLandBitsTest::land)) {
			var bits = world.topology().landBits();
			world.discover(0, 0);
			assertEquals(1, bits.peek(0, 0), "S's flood stored its start's bit");
			int tiles = world.topology().landTiles();
			assertTrue(tiles > 2, "S's first touch stored bits in several tiles: " + tiles);
			// Within the bound nothing is dropped when the lookup leaves the topology.
			world.discover(0, 40_000 / 16);
			assertEquals(1, bits.peek(0, 0));
			assertTrue(world.topology().landTiles() > tiles);
		}
		try (var world = StoredFloodWorld.open(directory.resolve("bounded"), CanonicalSourceSharedLandBitsTest::land)) {
			var bits = world.topology().landBits();
			world.source.idleLandTiles(2);
			world.discover(0, 0);
			world.discover(0, 40_000 / 16);
			assertEquals(-1, bits.peek(0, 0), "over the bound: the bits were dropped when N's first touch left the topology");
			assertEquals(1, world.discover(1, 1).plans().size(), "and the store still answers for S");
			assertEquals(2, world.source.geodesicBuilds());
			// A lookup over open sea never enters the topology; what its search stored is dropped when it ends over the bound.
			assertEquals(0, world.discover(20_000 / 16, 30_000 / 16).plans().size());
			assertEquals(0, world.topology().landTiles(), "an ocean lookup left its LAND bits over the bound");
		}
	}

	@Test
	void closingTheSourceEmptiesWhatLookupsShared(@TempDir Path directory) throws Exception {
		var world = StoredFloodWorld.open(directory, CanonicalSourceSharedLandBitsTest::land);
		var topology = world.topology();
		try {
			world.discover(0, 0);
			world.discover(20_000 / 16, 30_000 / 16);
			assertTrue(topology.landTiles() > 0);
			assertEquals(1, topology.ownerships().size());
		} finally {
			world.close();
		}
		assertEquals(0, topology.landTiles(), "the shared LAND bits outlived the source");
		assertEquals(0, topology.ownerships().size());
		assertEquals(0, world.source.activeLookups());
	}
}
