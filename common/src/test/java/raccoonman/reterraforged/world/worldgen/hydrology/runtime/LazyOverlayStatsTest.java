package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class LazyOverlayStatsTest {
	@Test
	void detailedHistoriesKeepRecentEventsAndCumulativeCounters() {
		var stats = new LazyOverlayStats();
		for (int i = 0; i < 5000; i++) {
			stats.waitBegins(false);
			stats.waitEnds(new LazyOverlayStats.Wait(i, "waiter", i, false, true), true);
			stats.flightBegins();
			stats.flightEnds(new LazyOverlayStats.Flight(i, 2, i, i == 0 ? "UNAVAILABLE" : "READY"), true);
			stats.located(new LazyOverlayStats.Located(i, 0, "locator", i, 1, 1));
		}
		stats.flightEnds(new LazyOverlayStats.Flight(5000, 0, 1, "RECALLED"), false);
		stats.located(new LazyOverlayStats.Located(5000, 0, "locator", 1, 1, 1));
		stats.located(new LazyOverlayStats.Located(5001, 0, "locator", 1, 1, 1));

		var waits = stats.waits();
		assertEquals(5000, stats.waitCount());
		assertEquals(4999L * 5000 / 2, stats.waitNanos());
		assertEquals(10000L, stats.queuedNanos());
		assertEquals(1, stats.unavailable());
		assertEquals(4096, waits.size());
		assertEquals(904, waits.getFirst().landmass());
		assertEquals(4999, waits.getLast().landmass());
		assertEquals(5000, stats.tilePoolWaits());
		assertEquals(1, stats.maxWaiting());
		assertEquals(1, stats.maxWaitingInIntersects());
		assertThrows(UnsupportedOperationException.class, waits::removeFirst);

		var flights = stats.flights();
		assertEquals(5001, stats.flightCount());
		assertEquals(4096, flights.size());
		assertEquals(905, flights.getFirst().landmass());
		assertEquals("RECALLED", flights.getLast().result());
		assertEquals(1, stats.maxComputing());

		var located = stats.located();
		assertEquals(5002, stats.locatedCount());
		assertEquals(4096, located.size());
		assertEquals(906, located.getFirst().gridX());
		assertEquals(5001, located.getLast().gridX());
	}
}
