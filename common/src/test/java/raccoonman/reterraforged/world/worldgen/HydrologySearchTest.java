package raccoonman.reterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;

class HydrologySearchTest {
	@Test
	void plannerFollowsTheCallAndLeavesBothWorkerAndServerSearchAlone() {
		try (var outer = HydrologySearch.open(true, () -> 0L); var nested = HydrologySearch.roadBiome()) {
			assertTrue(HydrologySearch.active());
			assertNull(HydrologySearch.road());
			var token = HydrologySearch.token();
			assertSame(token, HydrologySearch.roadCost(HydrologySearch::token));
		}
		assertThrows(IllegalArgumentException.class, () -> {
			try (var call = HydrologySearch.roadBiome()) {
				var road = HydrologySearch.road();
				assertNotNull(road);
				assertFalse(HydrologySearch.active());
				CompletableFuture.runAsync(() -> {
					assertNull(HydrologySearch.road());
					try (var worker = HydrologySearch.roadBiome()) {
						assertNotNull(HydrologySearch.road());
						assertNotSame(road, HydrologySearch.road());
					}
					assertNull(HydrologySearch.road());
				}).join();
				try (var search = HydrologySearch.open(false, () -> 0L)) {
					assertNull(HydrologySearch.road());
				}
				assertSame(road, HydrologySearch.road());
				throw new IllegalArgumentException();
			}
		});
		assertNull(HydrologySearch.road());
	}

	@Test
	void onlyAnUnavailablePathCostRetriesOutsideTheSearch() {
		var calls = new AtomicLong();
		assertFalse(HydrologySearch.roadCost(() -> {
			if (calls.incrementAndGet() == 1) {
				assertTrue(HydrologySearch.active());
				throw HydrologySearch.unavailable();
			}
			return HydrologySearch.active();
		}));
		assertTrue(calls.get() == 2);
		assertThrows(IllegalStateException.class, () -> HydrologySearch.roadCost(() -> { throw new IllegalStateException(); }));
		assertFalse(HydrologySearch.active());
	}

	@Test
	void nestedSearchOwnsItsTokenAndRestoresTheOuterCommandOnNormalExit() {
		try (var outer = HydrologySearch.open(true, () -> 0L)) {
			var outerToken = HydrologySearch.token();
			assertNotNull(outerToken);
			assertTrue(HydrologySearch.owns(outerToken));
			assertTrue(HydrologySearch.isCommand());
			try (var inner = HydrologySearch.open(false, () -> 0L)) {
				var innerToken = HydrologySearch.token();
				assertNotNull(innerToken);
				assertNotSame(outerToken, innerToken);
				assertTrue(HydrologySearch.owns(innerToken));
				assertFalse(HydrologySearch.owns(outerToken));
				assertFalse(HydrologySearch.isCommand());
				HydrologySearch.checkTime();
			}
			assertSame(outerToken, HydrologySearch.token());
			assertTrue(HydrologySearch.isCommand());
			assertFalse(HydrologySearch.incomplete());
		}
		assertNoSearch();
	}

	@Test
	void closingASearchAgainLeavesTheOneAroundItOpenAndNoOtherThreadHasIt() {
		try (var outer = HydrologySearch.open(true, () -> 0L)) {
			var token = HydrologySearch.token();
			var inner = HydrologySearch.open(false, () -> 0L);
			inner.close();
			inner.close();
			assertTrue(HydrologySearch.owns(token));
			assertFalse(CompletableFuture.supplyAsync(HydrologySearch::active).join());
		}
		assertNoSearch();
	}

	@Test
	void limitUnwindsItsOwnQueryWithoutMarkingTheOuterCommandIncomplete() {
		var clock = new AtomicLong(12L);
		long deadline = clock.get() + TimeUnit.SECONDS.toNanos(1);
		try (var outer = HydrologySearch.open(true, () -> 0L)) {
			var outerToken = HydrologySearch.token();
			assertThrows(HydrologySearch.Limit.class, () -> {
				try (var inner = HydrologySearch.open(false, clock::get)) {
					clock.set(deadline - 1);
					HydrologySearch.checkTime();
					assertFalse(HydrologySearch.incomplete());
					clock.set(deadline);
					try {
						HydrologySearch.checkTime();
					} finally {
						assertTrue(HydrologySearch.incomplete());
					}
				}
			});
			assertSame(outerToken, HydrologySearch.token());
			HydrologySearch.checkTime();
			assertFalse(HydrologySearch.incomplete());
		}
		assertNoSearch();
	}

	@Test
	void unavailableUnwindsItsOwnQueryAndPreservesTheOuterIncompleteState() {
		assertThrows(HydrologySearch.Unavailable.class, () -> {
			try (var outer = HydrologySearch.open(true, () -> 0L)) {
				var outerToken = HydrologySearch.token();
				HydrologySearch.markIncomplete();
				assertThrows(HydrologySearch.Unavailable.class, () -> {
					try (var inner = HydrologySearch.open(false, () -> 0L)) {
						assertFalse(HydrologySearch.incomplete());
						try {
							HydrologySearch.skip();
						} finally {
							assertTrue(HydrologySearch.incomplete());
						}
					}
				});
				assertSame(outerToken, HydrologySearch.token());
				assertTrue(HydrologySearch.incomplete());
				HydrologySearch.skip();
			}
		});
		assertNoSearch();
		try (var next = HydrologySearch.open(false, () -> 0L)) {
			assertFalse(HydrologySearch.isCommand());
			assertFalse(HydrologySearch.incomplete());
		}
	}

	@Test
	void interruptedNestedWorkerKeepsItsCallerSuspendedAndRestoresTheCommand() {
		var clock = new AtomicLong();
		try (var search = HydrologySearch.open(true, clock::get)) {
			var token = HydrologySearch.token();
			clock.set(TimeUnit.SECONDS.toNanos(1));
			assertThrows(CancellationException.class, () -> {
				try (var worker = HydrologySearch.suspend()) {
					assertNoSearch();
					assertFalse(HydrologySearch.owns(token));
					try (var nestedWorker = HydrologySearch.suspend(); var farView = FluvialQueryOrigin.farView()) {
						Thread.currentThread().interrupt();
						try {
							assertNoSearch();
							FluvialQueryOrigin.checkInterrupted();
						} finally {
							Thread.interrupted();
						}
					} finally {
						assertNoSearch();
					}
				}
			});
			assertTrue(HydrologySearch.owns(token));
			assertFalse(HydrologySearch.incomplete());
			assertThrows(HydrologySearch.Limit.class, HydrologySearch::checkTime);
		}
		assertNoSearch();
	}

	private static void assertNoSearch() {
		assertFalse(HydrologySearch.active());
		assertFalse(HydrologySearch.incomplete());
		assertNull(HydrologySearch.token());
		HydrologySearch.checkTime();
	}
}
