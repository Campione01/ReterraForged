package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;

@Timeout(value = 45 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LazyOverlaySearchTest {
	@ParameterizedTest
	@ValueSource(ints = {16, CoarseLandBitmap.SPACING})
	void activeSearchSkipsHeldSolveAndReadsTheSameOwnerWhenItIsReady(int cellSize) throws Exception {
		var source = new Source(cellSize, 1, false);
		source.world.gate = new CountDownLatch(1);
		source.world.begun = new CountDownLatch(1);
		try (var overlay = source.overlay()) {
			try {
				overlay.request(0, 0, 0, 0, LandmassPriority.PREGENERATION);
				assertTrue(TestDeadlines.await(source.world.begun, 10, TimeUnit.SECONDS));
				await(() -> overlay.pendingRequests() == 0, "the original background request has reached the scheduler");
				assertEquals(0, search(overlay, () -> {
					assertThrows(HydrologySearch.Unavailable.class, () -> overlay.requireSearchReady(0, 0));
					assertThrows(HydrologySearch.Unavailable.class, () -> overlay.ownerStart(0, 0));
					assertThrows(HydrologySearch.Unavailable.class, () -> overlay.resolve(0, 0, 0, 0));
					assertTrue(HydrologySearch.incomplete());
					return overlay.pendingRequests();
				}));
				assertEquals(1, source.world.computes());
				assertEquals(0, overlay.stats().maxWaiting());
			} finally {
				source.world.gate.countDown();
			}
			await(() -> overlay.ready(0, 0, 0, 0), "the background solve publishes its decision");
			long expectedOwner = source.world.lands.getFirst().start;
			search(overlay, () -> {
				for (int i = 0; i < 10; i++) {
					overlay.requireSearchReady(0, 0);
					assertEquals(expectedOwner, overlay.ownerStart(0, 0));
					assertTrue(overlay.owns(0, 0));
				}
				// The next cell west was never discovered. The completed island already owns this quart.
				overlay.requireSearchReady(-4, 0);
				assertEquals(expectedOwner, overlay.ownerStart(-4, 0));
				assertFalse(HydrologySearch.incomplete());
				return null;
			});
			assertEquals(expectedOwner, overlay.ownerStart(0, 0));
			assertEquals(1, source.world.computes());
			assertEquals(List.of(0), source.discovered);
		}
	}

	@Test
	void placementRefusesAResidentOwnerReplacedBySeaAfterMark() throws Exception {
		var source = new Source(16, 1, false);
		try (var overlay = source.overlay()) {
			assertTrue(overlay.owns(0, 0));
			search(overlay, () -> {
				var tile = overlay.forTile(1);
				try {
					assertTrue(tile.selectForMark(-4, 0, 0, 0, 0));
					var publish = new FutureTask<>(() -> overlay.resolve(-4, 0, -4, 0), null);
					Thread.ofPlatform().daemon().start(publish);
					TestDeadlines.get(publish, 5, TimeUnit.SECONDS);
					assertFalse(overlay.owns(-4, 0));
					assertThrows(HydrologySearch.Unavailable.class, () -> tile.selectForPlacement(0, 0, -4, 0));
					assertTrue(HydrologySearch.incomplete());
				} finally {
					tile.finish();
				}
				return null;
			});
		}
	}

	@Test
	void regularPointStaysUnavailableUntilTheNearerIslandIsReady() throws Exception {
		var world = new SyntheticLandmasses();
		var far = world.add(new SyntheticLandmasses.Land(0, SyntheticLandmasses.nodes(0, 0), -32, -32, 288, 32, 1.0));
		var near = world.add(new SyntheticLandmasses.Land(0, SyntheticLandmasses.nodes(1, 0), 192, -32, 288, 32, 2.0));
		var source = new LandmassSource() {
			@Override public boolean supportsCellDiscovery() { return true; }
			@Override public List<Plan> locate(int x, int z) { return world.locate(x, z); }
			@Override public Outcome compute(Plan plan, Work work) { return world.compute(plan, work); }

			@Override public CellDiscovery discoverCell(int x, int z, int reach) {
				var owners = new ExactOwnership(new int[] {0, 1}, new String[] {far.id(), null});
				return new CellDiscovery(world.locate(0, 0), null, owners);
			}
		};
		int x = 224;
		try (var overlay = new LazyFluvialOverlay(world.bitmap(), source, LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS, 1)) {
			assertEquals(far.start, overlay.ownerStart(0, 0));
			near.gate = new CountDownLatch(1);
			world.begun = new CountDownLatch(1);
			try {
				overlay.request(x, 0, x, 0, LandmassPriority.PREGENERATION);
				assertTrue(TestDeadlines.await(world.begun, 10, TimeUnit.SECONDS));
				search(overlay, () -> {
					assertEquals(far.start, overlay.ownerStart(0, 0));
					assertThrows(HydrologySearch.Unavailable.class, () -> overlay.ownerStart(x, 0));
					assertTrue(HydrologySearch.incomplete());
					return null;
				});
			} finally {
				near.gate.countDown();
			}
			await(() -> overlay.ready(x, 0, x, 0), "the nearer island has finished");
			assertEquals(near.start, search(overlay, () -> overlay.ownerStart(x, 0)));
			assertEquals(near.start, overlay.ownerStart(x, 0));
		}
	}

	@ParameterizedTest
	@ValueSource(ints = {16, CoarseLandBitmap.SPACING})
	void coldSearchRequestsAtMostFourDistinctCells(int cellSize) throws Exception {
		var source = new Source(cellSize, 5, true);
		try (var overlay = source.overlay()) {
			try {
				assertEquals(4, search(overlay, () -> {
					assertThrows(HydrologySearch.Unavailable.class, () -> overlay.requireSearchReady(0, 0));
					assertThrows(HydrologySearch.Unavailable.class, () -> overlay.requireSearchReady(1, 0));
					for (int i = 1; i < source.world.lands.size(); i++) {
						int x = i * CoarseLandBitmap.SPACING;
						assertThrows(HydrologySearch.Unavailable.class, () -> overlay.requireSearchReady(x, 0));
					}
					assertTrue(HydrologySearch.incomplete());
					return overlay.pendingRequests();
				}));
				assertEquals(0, source.world.computes());
			} finally {
				source.releaseDiscovery.countDown();
			}
			await(() -> overlay.pendingRequests() == 0, "all admitted background requests have finished discovery");
			for (int i = 0; i < 4; i++) {
				int x = i * CoarseLandBitmap.SPACING;
				await(() -> overlay.ready(x, 0, x, 0), "the admitted cell at x=" + x + " is ready");
			}
			assertEquals(List.of(0, 1, 2, 3), source.discovered);
			assertEquals(List.of(1, 1, 1, 1, 0), source.world.lands.stream().map(land -> land.computes.get()).toList());
		}
	}

	private static <T> T search(LazyFluvialOverlay overlay, Callable<T> action) throws Exception {
		var query = new FutureTask<>(() -> {
			try (var scope = HydrologySearch.open(overlay, true)) {
				return action.call();
			}
		});
		Thread.ofPlatform().daemon().start(query);
		return TestDeadlines.get(query, 5, TimeUnit.SECONDS);
	}

	private static final class Source implements LandmassSource {
		final SyntheticLandmasses world = new SyntheticLandmasses();
		final List<Integer> discovered = new CopyOnWriteArrayList<>();
		final CountDownLatch releaseDiscovery;
		private final int cellSize;

		Source(int cellSize, int count, boolean holdDiscovery) {
			this.cellSize = cellSize;
			this.releaseDiscovery = new CountDownLatch(holdDiscovery ? 1 : 0);
			for (int i = 0; i < count; i++) {
				int x = i * CoarseLandBitmap.SPACING;
				this.world.add(new SyntheticLandmasses.Land(i, SyntheticLandmasses.nodes(i, 0), x - 32, -32, x + 32, 32, 1.0));
			}
		}

		LazyFluvialOverlay overlay() {
			return new LazyFluvialOverlay(this.world.bitmap(), this, LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS, 1);
		}

		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return this.cellSize; }
		@Override public List<Plan> locate(int x, int z) { throw new AssertionError("The fixture requires cell discovery"); }

		@Override
		public CellDiscovery discoverCell(int x, int z, int reach) {
			if (x < 0) return new CellDiscovery(List.of(), null, ExactOwnership.constant(this.cellSize, CellDiscovery.UNOWNED));
			try {
				assertTrue(TestDeadlines.await(this.releaseDiscovery, 15, TimeUnit.SECONDS));
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new AssertionError(interrupted);
			}
			int index = x * this.cellSize / CoarseLandBitmap.SPACING;
			this.discovered.add(index);
			var land = this.world.lands.get(index);
			var plan = new Plan(land.id(), land.start, land.mask, null);
			return new CellDiscovery(List.of(plan), null, ExactOwnership.constant(this.cellSize, plan.id()));
		}

		@Override public Outcome compute(Plan plan, Work work) { return this.world.compute(plan, work); }
	}
}
