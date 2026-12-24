package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;

/**
 * Review 3, item 1: the place a refused lookup keeps for its retry belongs to that retry. The first lookup the retry makes
 * takes it; a later lookup of the same call, and any lookup after the call, takes a place of its own, also when the retry asked
 * the source nothing (the overlay's retry finds the cell another thread has discovered meanwhile).
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalSourceRetrySeniorityTest {
	/** Four small islands 40,000 blocks apart: each first lookup of one floods it, entering the topology. */
	static boolean land(int x, int z) {
		for (int k = 0; k < 4; k++) if (Math.abs(x - k * 40_000) <= 600 && Math.abs(z) <= 600) return true;
		return false;
	}

	@Test
	void aRetryGivesTheRefusedPlaceToItsFirstLookupOnlyAndLeavesNothingWithTheThread(@TempDir Path directory) throws Exception {
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceRetrySeniorityTest::land)) {
			// A lookup enters the topology once per point it resolves there, each time with its one place.
			List<Long> places = new CopyOnWriteArrayList<>();
			world.source.stampProbe(place -> { if (places.isEmpty() || places.get(places.size() - 1) != place) places.add(place); });
			assertEquals(1, world.discover(0, 0).plans().size());
			assertEquals(1, places.size(), places.toString());
			long refusedPlace = places.get(0);
			var refused = LandmassUnavailableException.memory("Geodesic discovery gives way to an older flood", 2,
				world.reservations.refusal(refusedPlace, 2, 1, world.reservations.snapshot()));

			// The retry found its cell discovered meanwhile and asked the source nothing: the place is not left with the thread.
			assertEquals("discovered", world.source.retry(refused, () -> "discovered"));
			assertEquals(1, world.discover(40_000 / 16, 0).plans().size());
			assertEquals(2, places.size(), places.toString());
			assertTrue(places.get(1) > refusedPlace, "a lookup after the retry took the refused lookup's place: " + places);

			// A retry that asks twice: its first lookup is the refused one again, the second is a lookup of its own.
			world.source.retry(refused, () -> {
				world.discover(80_000 / 16, 0);
				world.discover(120_000 / 16, 0);
				return null;
			});
			assertEquals(4, places.size(), places.toString());
			assertEquals(refusedPlace, places.get(2), "the retry's lookup took a new place");
			assertTrue(places.get(3) > places.get(1), "the retry's second lookup took the refused lookup's place too: " + places);
		}
	}
	@Test
	void aNestedStoreMemoryRetryDoesNotTakeTheOuterRetrysPlace(@TempDir Path directory) throws Exception {
		assertUnrankedRetryShadowsOuterPlace(directory, true);
	}

	@Test
	void aNestedZeroStampRetryDoesNotTakeTheOuterRetrysPlace(@TempDir Path directory) throws Exception {
		assertUnrankedRetryShadowsOuterPlace(directory, false);
	}

	private static void assertUnrankedRetryShadowsOuterPlace(Path directory, boolean storeRefusal) throws Exception {
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceRetrySeniorityTest::land,
			() -> StoredFloodWorld.AMPLE, new AtomicInteger(), storeRefusal ? () -> 1L : null, () -> {})) {
			world.source.samplingWorkers(0);
			var place = new AtomicLong();
			world.source.stampProbe(place::set);
			assertEquals(1, world.discover(0, 0).plans().size());
			long outerPlace = place.get();
			assertTrue(outerPlace > 0, "the first lookup entered the topology");
			var baseline = world.reservations.snapshot();
			var outer = LandmassUnavailableException.memory("flood refused for memory", 2,
				world.reservations.refusal(outerPlace, 2, 1, baseline));
			LandmassUnavailableException inner;
			if (storeRefusal) {
				world.awaitPublications();
				var memory = assertInstanceOf(GeodesicOwnershipStore.MemoryRefusedException.class, world.source.lastPublicationFailure());
				inner = LandmassUnavailableException.memory("store refused for memory", memory.requiredBytes(), memory);
			} else {
				inner = LandmassUnavailableException.memory("unranked flood refused for memory", 2,
					world.reservations.refusal(0, 2, 1, baseline));
			}

			var innerPlace = new AtomicLong();
			world.source.retry(outer, () -> {
				world.source.retry(inner, () -> world.discover(40_000 / 16, 0));
				innerPlace.set(place.get());
				return world.discover(80_000 / 16, 0);
			});
			long resumedPlace = place.get();
			world.discover(120_000 / 16, 0);
			assertTrue(innerPlace.get() > outerPlace, "the nested unranked retry took the outer retry's place " + outerPlace);
			assertEquals(outerPlace, resumedPlace, "the outer retry lost its place when the nested retry ended");
			assertTrue(place.get() > innerPlace.get(), "the outer retry left its place with the thread");
		}
	}
}
