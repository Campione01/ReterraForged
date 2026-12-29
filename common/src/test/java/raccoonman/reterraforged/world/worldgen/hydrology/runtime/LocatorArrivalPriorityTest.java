package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.Wanted;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.StartAhead.Player;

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

	/** At 20 blocks/s the course runs 1,800 blocks east, with eight chunks of view plus the sea margin. */
	private static String asker(int gridX, int gridZ, boolean hasView) {
		if (gridX >= 100) return Integer.toString(gridX);
		if (gridX == 0 && gridZ == 0) return "own cell";
		if (Math.abs(gridX) == 6 && Math.abs(gridZ) == 6) return "neighbours";
		long dx = Math.max(0, Math.max(gridX * 256, -gridX * 256 - 255)), dz = Math.max(0, Math.max(gridZ * 256, -gridZ * 256 - 255));
		boolean insideRing = dx * dx + dz * dz <= 1536 * 1536;
		long courseX = Math.max(0, Math.max(gridX * 256 - 1800, -gridX * 256 - 255));
		if (hasView && courseX * courseX + dz * dz <= 1128 * 1128) return insideRing ? "course" : "course ahead";
		return insideRing ? "ring" : "way";
	}

	private static HydrologyDomainDescriptor island() {
		var kind = LandmassKind.COARSE;
		var preset = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("locator").value());
		var bounds = new HydrologyBounds(0, 0, 0, 0).expand(kind.spacing());
		var sampling = bounds.expand(2 * kind.spacing());
		long[] land = {HydrologyDomainDescriptor.pack(0, 0)}, none = {};
		return new HydrologyDomainDescriptor(HydrologyDomainId.create(1, preset, 0, 0, kind.identityVersion()), 1, preset, kind.identityVersion(), 0, 0, bounds, sampling,
			kind.spacing(), 16, 2, land, none, none,
			HydrologyDomainIntegrity.hash(1, preset.value(), kind.identityVersion(), 0, 0, bounds, sampling, kind.spacing(), 16, 2, land, none, none));
	}

	@Test
	void onlyMovingCoursesRemainWhenIdleGenerationIsOff() throws Exception {
		var on = LandmassWorldSettings.defaults();
		var off = on.withIdleGeneration(false, 35, 25, 2);
		var standing = new Player(0, 0, 0, 0, 128);
		var walking = new Player(0, 0, 4, 0, 128);
		var flying = new Player(0, 0, 78, 0, 128);
		var ring = new Wanted(-8, -8, 8, 8, 0, 0, 0, 0, 2048, LandmassPriority.IDLE, "RING");
		var neighbours = new Wanted(-8, -8, 8, 8, 0, 0, 0, 0, 2048, LandmassPriority.IDLE, "NEIGHBOURS");
		var way = new Wanted(-5, -5, 21, 5, 0, 0, 4096, 0, 1280, LandmassPriority.IDLE, "LOOK_AHEAD");
		var walk = course(360, 6);
		var flight = course(7020, 32);
		assertEquals(List.of(course(0, 5), ring, neighbours), hints(on, standing));
		assertEquals(List.of(walk, ring, neighbours, way), hints(on, walking));
		assertEquals(List.of(), hints(off, standing, new Player(0, 0, 0.99, 0, 128), new Player(0, 0, 78, 0)));
		assertEquals(List.of(course(90, 5)), hints(off, new Player(0, 0, 1, 0, 128)));
		assertEquals(List.of(walk, flight), hints(off, walking, standing, flying));
		assertEquals(List.of(flight), hints(off.withStartAheadBlocks(4096), flying));
		assertEquals(List.of(), hints(off.withStartAheadBlocks(0), flying));
		assertEquals(List.of(), hints(on.withStartAheadBlocks(0), walking));
		assertEquals(List.of(), hints(off.withPaused(true), walking));
	}

	private static Wanted course(int end, int lastSite) {
		return new Wanted(-5, -5, lastSite, 5, 0, 0, end, 0, 1128, LandmassPriority.START_AHEAD,
			"PLAYER_COURSE", 0, 0, 0, 0, null, true);
	}

	private static List<Wanted> hints(LandmassWorldSettings settings, Player... players) throws Exception {
		var requests = new ArrayList<Wanted>();
		var exploration = Exploration.inMemory(1).withSettings(() -> settings);
		try (var overlay = new SyntheticLandmasses().overlay(LocalSeaRules.PROVISIONAL, exploration)) {
			new StartAhead(overlay).playerHints(List.of(players), settings.idleGenerationEnabled(), requests::add);
		}
		return requests;
	}

	/** With idle generation, as a new world has it, and without. */
	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	@Timeout(20 * TestDeadlines.WATCHDOG_MULTIPLIER)
	void theGroundOfAPlayerIsLocatedBeforeWhatWaitsAndTheRestInItsOrder(boolean idle) throws Exception {
		var player = new StartAhead.Player(0.0, 0.0, 20.0, 0.0, 8 * 16);
		assertOrder(player, idle, idle ? 9 : 6, idle
			? List.of("100", "own cell", "course", "course ahead", "101", "102", "103", "ring", "neighbours", "way", "104")
			: List.of("100", "own cell", "course", "course ahead", "101", "102", "103", "104"));
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	@Timeout(20 * TestDeadlines.WATCHDOG_MULTIPLIER)
	void aHintWithoutAViewWaitsItsTurnInIdleMode(boolean idle) throws Exception {
		var hint = new StartAhead.Player(0.0, 0.0, 20.0, 0.0);
		assertOrder(hint, idle, idle ? 8 : 5, idle
			? List.of("100", "101", "102", "103", "own cell", "ring", "neighbours", "way", "104")
			: List.of("100", "101", "102", "103", "104"));
	}

	private static void assertOrder(StartAhead.Player player, boolean idle, int pending, List<String> expected) throws Exception {
		var identity = island();
		var plan = new LandmassSource.Plan(identity.id().value(), HydrologyDomainDescriptor.pack(0, 0), CoarseMask.of(identity.coarseSpacing(), identity.coarseLandMask()),
			new LandmassSource.Refused("FIXTURE", "a computation would take the idle allowance"), identity);
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var located = new CopyOnWriteArrayList<String>();
		var source = new LandmassSource() {
			@Override public boolean supportsCellDiscovery() { return true; }

			@Override
			public CellDiscovery discoverCell(int gridX, int gridZ, int reach) {
				String asker = asker(gridX, gridZ, player.viewBlocks() >= 0);
				if (located.isEmpty() || !located.getLast().equals(asker)) located.add(asker);
				entered.countDown();
				try {
					release.await();
				} catch (InterruptedException cancelled) {
					Thread.currentThread().interrupt();
					throw new CancellationException("closing the locator");
				}
				return new CellDiscovery(gridX == 0 && gridZ == 0 ? List.of(plan) : List.of(), null);
			}

			@Override public List<Plan> locate(int gridX, int gridZ) { throw new AssertionError("the fixture requires cell discovery"); }
			@Override public Outcome compute(Plan plan, Work work) { throw new AssertionError("a refused landmass is not computed"); }
		};
		var defaults = LandmassWorldSettings.defaults().withStartAheadBlocks(1536);
		assertTrue(defaults.idleGenerationEnabled() && defaults.idleNeighbourCount() > 0, "what a new world has");
		var settings = idle ? defaults : defaults.withIdleGeneration(false, 35, 25, 2);
		try (var overlay = new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, LocalSeaRules.PROVISIONAL, 256,
			Exploration.inMemory(1).withSettings(() -> settings))) {
			var ticks = new AtomicInteger();
			try {
				request(overlay, 100, LandmassPriority.FAR_VIEW);
				assertTrue(TestDeadlines.await(entered, 4, TimeUnit.SECONDS), "the first request must hold the locator");
				request(overlay, 101, LandmassPriority.FAR_VIEW);
				// A search for structures asks with this priority; it is no player's way.
				request(overlay, 102, LandmassPriority.START_AHEAD);
				var search = new FutureTask<>(() -> {
					try (var scope = HydrologySearch.open(overlay, true)) {
						return assertThrows(HydrologySearch.Unavailable.class, () -> overlay.requireSearchReady(103 * CoarseLandBitmap.SPACING, 0));
					}
				});
				Thread.ofPlatform().daemon().start(search);
				TestDeadlines.get(search, 4, TimeUnit.SECONDS);
				long now = System.nanoTime();
				for (int left = IdleGenerationGate.REQUIRED_TICKS; left > 0; left--) tick(overlay, ticks, now - left * 20_000_000L);
				var ahead = new StartAhead(overlay);
				if (idle) ahead.idlePlayers(List.of(player));
				else ahead.players(List.of(player));
				request(overlay, 104, LandmassPriority.FAR_VIEW);
				assertEquals(List.of("100"), located, "a request that runs is not stopped");
				assertEquals(pending, overlay.pendingRequests());
			} finally {
				release.countDown();
			}
			await(() -> {
				tick(overlay, ticks, System.nanoTime());
				return overlay.pendingRequests() == 0;
			}, "all requests have been located");
			assertEquals(expected, located);
		}
	}

	private static void tick(LazyFluvialOverlay overlay, AtomicInteger ticks, long at) {
		overlay.completedIdleTick(ticks.incrementAndGet(), at, 8_000_000L, 50_000_000L, 1);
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
