package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;

@ExtendWith(TestDeadlines.class)
class LocatorArrivalPriorityTest {
	@Test
	@Timeout(20 * TestDeadlines.WATCHDOG_MULTIPLIER)
	void anArrivalIsAdmittedAndLocatedWhileTheBackgroundQueueIsFull() throws Exception {
		var backgroundEntered = new CountDownLatch(1);
		var arrivalEntered = new CountDownLatch(1);
		var stopped = new CountDownLatch(2);
		var source = new LandmassSource() {
			@Override
			public boolean supportsCellDiscovery() {
				return true;
			}

			@Override
			public CellDiscovery discoverCell(int gridX, int gridZ, int reach) {
				CountDownLatch entered = switch (gridX) {
					case 0 -> backgroundEntered;
					case -1 -> arrivalEntered;
					default -> throw new AssertionError("an extra request was started");
				};
				entered.countDown();
				try {
					new CountDownLatch(1).await();
					throw new AssertionError("the hold was released without cancellation");
				} catch (InterruptedException cancelled) {
					Thread.currentThread().interrupt();
					throw new CancellationException("closing the locator");
				} finally {
					stopped.countDown();
				}
			}

			@Override
			public List<Plan> locate(int gridX, int gridZ) {
				throw new AssertionError("the fixture requires cell discovery");
			}

			@Override
			public Outcome compute(Plan plan, Work work) {
				throw new AssertionError("no configured cell should start a solve");
			}
		};
		var overlay = new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, LocalSeaRules.PROVISIONAL, 256, 1);
		try (overlay) {
			request(overlay, 0, LandmassPriority.FAR_VIEW);
			assertTrue(TestDeadlines.await(backgroundEntered, 4, TimeUnit.SECONDS), "the background request must hold its locator");
			int cap = LazyFluvialOverlay.MAX_PENDING_REQUESTS;
			IntStream.range(1, cap + 200).parallel().forEach(cell -> request(overlay, cell, LandmassPriority.PREGENERATION));
			assertEquals(cap - 1, overlay.pendingRequests(), "parallel background requests must leave one arrival place");
			request(overlay, -1, LandmassPriority.ARRIVAL);
			assertTrue(TestDeadlines.await(arrivalEntered, 3, TimeUnit.SECONDS), "an arrival should reach discovery while the background locator is held");
			assertEquals(cap, overlay.pendingRequests());
			request(overlay, -1, LandmassPriority.ARRIVAL);
			request(overlay, -2, LandmassPriority.ARRIVAL);
			assertEquals(cap, overlay.pendingRequests(), "the arrival reservation must stay inside the shared bound");
		}
		assertEquals(0, stopped.getCount(), "closing must stop both active locator calls");
		assertEquals(0, overlay.pendingRequests(), "closing must dismiss the queued requests");
	}

	@Test
	@Timeout(20 * TestDeadlines.WATCHDOG_MULTIPLIER)
	void aRealReaderPromotesTheSharedPredictionFlight() throws Exception {
		var world = new SyntheticLandmasses();
		var landmass = world.add(LazyFluvialOverlayTest.a());
		world.gate = new CountDownLatch(1);
		world.begun = new CountDownLatch(1);
		try (var overlay = world.overlay(LazyFluvialOverlayTest.RULES, 1)) {
			try {
				var prediction = new FutureTask<>(() -> {
					try (var scope = FluvialQueryOrigin.farView()) {
						return overlay.owns(0, 0);
					}
				});
				Thread.ofPlatform().daemon().start(prediction);
				assertTrue(TestDeadlines.await(world.begun, 4, TimeUnit.SECONDS));
				assertEquals(LandmassPriority.FAR_VIEW, overlay.status().landmasses().getFirst().priority());

				var real = new FutureTask<>(() -> overlay.owns(0, 0));
				Thread.ofPlatform().daemon().start(real);
				await(() -> overlay.status().landmasses().getFirst().priority() == LandmassPriority.BLOCKING,
					"the real reader should promote the existing flight");
				world.gate.countDown();
				assertTrue(TestDeadlines.get(prediction, 4, TimeUnit.SECONDS));
				assertTrue(TestDeadlines.get(real, 4, TimeUnit.SECONDS));
				assertEquals(1, landmass.computes.get());
			} finally {
				world.gate.countDown();
			}
		}
	}

	private static void request(LazyFluvialOverlay overlay, int cell, LandmassPriority priority) {
		int x = cell * CoarseLandBitmap.SPACING;
		overlay.request(x, 0, x, 0, priority);
	}
}
