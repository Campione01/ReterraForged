package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.MirrorFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Land;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Mode;

/**
 * The lazy overlay over hand-made landmasses ({@link SyntheticLandmasses}): where it resolves, how often it computes, what it
 * remembers, and that the local sea rules decide every block alike whatever was asked first.
 */
@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LazyFluvialOverlayTest {
	static final LocalSeaRules RULES = new LocalSeaRules(768, 512);
	static final long KEY_A = RealisticFluvialOverlay.continentKey(7, -3), KEY_B = RealisticFluvialOverlay.continentKey(-11, 40);
	final List<LazyFluvialOverlay> overlays = new ArrayList<>();

	@AfterEach
	void close() {
		this.overlays.forEach(LazyFluvialOverlay::close);
	}

	LazyFluvialOverlay keep(LazyFluvialOverlay overlay) {
		this.overlays.add(overlay);
		return overlay;
	}

	// A: coarse land (0,0) (256,0) (0,256) (256,256), owns blocks -200..700 on both axes, raises by 2.
	static Land a() {
		return new Land(1, SyntheticLandmasses.nodes(0, 0, 1, 0, 0, 1, 1, 1), -200, -200, 700, 700, 2.0, KEY_A);
	}

	// B: coarse land (1024,0) (1280,0), owns x 500..1700, z -300..400, lowers by 3: its owned sea overlaps A's between x 500 and 700.
	static Land b() {
		return new Land(2, SyntheticLandmasses.nodes(4, 0, 5, 0), 500, -300, 1700, 400, -3.0, KEY_B);
	}

	// D: one coarse node at (15360,0) whose island owns blocks up to 900 from it, beyond the clip.
	static Land d() {
		return new Land(3, SyntheticLandmasses.nodes(60, 0), 15360 - 700, -100, 15360 + 900, 100, 1.0, KEY_A);
	}

	static Cell cell(double blocks) {
		Cell cell = new Cell();
		cell.height = (float) (blocks / SyntheticLandmasses.UNITS);
		return cell;
	}

	static double composed(LazyFluvialOverlay overlay, int x, int z, double base) {
		Cell cell = cell(base);
		overlay.compose(cell, x, z);
		return cell.height * (double) SyntheticLandmasses.UNITS;
	}

	@Test
	void theOpenSeaNeedsNothing() {
		SyntheticLandmasses world = new SyntheticLandmasses();
		world.add(a());
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 2));
		assertFalse(overlay.intersects(20000, 20000, 20200, 20200));
		assertFalse(overlay.owns(20100.5F, 20100.5F));
		assertFalse(overlay.suppressesLegacyRivers(cell(40.0), 20100, 20100));
		// The nearest block that needs nothing: A's nearest node is (256,256), 1024 - 256 = 768 is still inside the trigger.
		assertFalse(overlay.intersects(1025 + 256, 0, 1300 + 256, 100));
		assertEquals(0, world.locates.get(), "the open sea located a landmass");
		assertEquals(0, world.computes());
		assertTrue(overlay.landmasses().isEmpty());
		assertTrue(overlay.stats().cellsResolved() > 0, "the cells were not remembered");
	}

	@Test
	void ownerAndMirrorFirstTouchesShareOneBlockingFlightInEitherOrder() throws Exception {
		for (boolean mirrorFirst : new boolean[] {true, false}) {
			var world = new SyntheticLandmasses();
			var land = world.add(a());
			world.gate = new CountDownLatch(1);
			world.begun = new CountDownLatch(1);
			var owner = this.keep(world.overlay(RULES, 1));
			var mirror = mirrorOf(owner);
			FluvialOverlay first = mirrorFirst ? mirror : owner;
			FluvialOverlay second = mirrorFirst ? owner : mirror;
			assertFalse(FluvialOverlay.ready(mirror, 96, 96, 112, 112));
			try (var workers = Executors.newFixedThreadPool(2)) {
				try {
					var firstRead = workers.submit(() -> first.owns(100, 100));
					assertTrue(TestDeadlines.await(world.begun, 20, TimeUnit.SECONDS), "the first read did not enter the owner scheduler");
					assertEquals(LandmassPriority.BLOCKING, owner.status().landmasses().getFirst().priority());
					var secondRead = workers.submit(() -> second.owns(104, 104));
					await(() -> owner.stats().maxWaiting() == 2, "both reads wait on the owner's flight");
					world.gate.countDown();
					assertTrue(TestDeadlines.get(firstRead, 20, TimeUnit.SECONDS));
					assertTrue(TestDeadlines.get(secondRead, 20, TimeUnit.SECONDS));
					assertTrue(FluvialOverlay.ready(mirror, 96, 96, 112, 112));
					assertEquals(1, land.computes.get());
					assertEquals(1, owner.stats().flights().size());
					assertEquals("READY", owner.stats().flights().getFirst().result());
				} finally {
					world.gate.countDown();
				}
			}
			Cell ownerCell = cell(100.0), mirrorCell = cell(100.0);
			assertTrue(owner.compose(ownerCell, 100, 100));
			assertTrue(mirror.compose(mirrorCell, 100, 100));
			assertEquals(ownerCell.height, mirrorCell.height);
		}
	}

	@Test
	void mirrorHintsKeepTheExactPriorityAndWorldRectangle() throws Exception {
		for (var priority : FluvialOverlay.Priority.values()) {
			// Nobody waits for that one, so it does not begin at once, see below.
			if (priority == FluvialOverlay.Priority.IDLE) continue;
			var world = new SyntheticLandmasses();
			var land = world.add(d());
			world.gate = new CountDownLatch(1);
			world.begun = new CountDownLatch(1);
			var owner = this.keep(world.overlay(RULES, 1));
			var mirror = mirrorOf(owner);
			try {
				assertFalse(FluvialOverlay.ready(mirror, 15352, -8, 15368, 8));
				FluvialOverlay.request(mirror, 15352, -8, 15368, 8, priority);
				assertTrue(TestDeadlines.await(world.begun, 20, TimeUnit.SECONDS), "the owner scheduler did not receive " + priority);
				assertEquals(LandmassPriority.valueOf(priority.name()), owner.status().landmasses().getFirst().priority());
				assertEquals(List.of(land.start), world.order);
			} finally {
				world.gate.countDown();
			}
		}
	}

	@Test
	void aGuessWaitsUntilTheServerHasTimeToSpareAndIdleGenerationIsOn() throws Exception {
		var world = new SyntheticLandmasses();
		world.add(d());
		world.begun = new CountDownLatch(1);
		var settings = new AtomicReference<>(LandmassWorldSettings.defaults());
		var owner = this.keep(world.overlay(RULES, Exploration.inMemory(1).withSettings(settings::get)));
		var mirror = mirrorOf(owner);
		FluvialOverlay.request(mirror, 15352, -8, 15368, 8, FluvialOverlay.Priority.IDLE);
		assertEquals(0, owner.pendingRequests(), "nothing is known of the server's ticks yet");

		for (int tick = 1; tick <= IdleGenerationGate.REQUIRED_TICKS; tick++) owner.completedIdleTick(tick, System.nanoTime(), 10_000_000L, 50_000_000L, 2);
		settings.set(settings.get().withIdleGeneration(false, 28, 10, 0));
		assertFalse(FluvialOverlay.looksAhead(mirror));
		FluvialOverlay.request(mirror, 15352, -8, 15368, 8, FluvialOverlay.Priority.IDLE);
		assertEquals(0, owner.pendingRequests(), "switched off");

		settings.set(LandmassWorldSettings.defaults());
		assertTrue(FluvialOverlay.looksAhead(mirror));
		for (int tick = IdleGenerationGate.REQUIRED_TICKS + 1; tick <= 2 * IdleGenerationGate.REQUIRED_TICKS; tick++) owner.completedIdleTick(tick, System.nanoTime(), 10_000_000L, 50_000_000L, 2);
		assertEquals(IdleGenerationGate.Reason.ELIGIBLE, owner.idleDecision().reason());
		FluvialOverlay.request(mirror, 15352, -8, 15368, 8, FluvialOverlay.Priority.IDLE);
		assertTrue(TestDeadlines.await(world.begun, 20, TimeUnit.SECONDS), () -> "time to spare, gate " + owner.idleDecision().reason() + ", " + owner.status());
	}

	private static MirrorFluvialOverlay mirrorOf(LazyFluvialOverlay owner) {
		TestContexts.bootstrapMinecraft();
		var registry = new FluvialOverlayRegistry(message -> { });
		var registration = registry.register(owner, 42L, FluvialOverlayRegistry.OVERWORLD, TestContexts.preset(), new Object());
		var mirror = registration.mirror("d297:mirror");
		assertNotNull(mirror);
		return mirror;
	}

	@Test
	void aRectangleResolvesItsLandmassesBeforeItAnswersAndLeavesNothingForItsBlocks() {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land a = world.add(a()), b = world.add(b());
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 2));
		assertTrue(overlay.intersects(-100, -100, 60, 60));
		assertEquals(1, a.computes.get());
		assertEquals(0, b.computes.get(), "B's coarse land is 1024 blocks away, beyond the trigger");
		assertEquals(4L, overlay.stats().cellsResolved());
		assertTrue(world.computeThreads.get(a.start).startsWith("RTF-Fluvial-Landmass-"), "computed on " + world.computeThreads.get(a.start));
		assertEquals(1, overlay.stats().waits().size());
		assertFalse(overlay.stats().waits().get(0).point());
		int owned = 0;
		for (int z = -100; z <= 60; z++) {
			for (int x = -100; x <= 60; x++) {
				owned += overlay.owns(x, z) ? 1 : 0;
			}
		}
		assertEquals(161 * 161, owned);
		assertEquals(4L, overlay.stats().cellsResolved(), "a block of the rectangle resolved a cell");
		assertEquals(0L, overlay.stats().cellsResolvedByPoint());
		assertEquals(1, a.computes.get());
		assertEquals(102.0, composed(overlay, 10, 10, 100.0), 0.0);
	}

	@Test
	void aPointQueryResolvesItsOwnCell() {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land a = world.add(a());
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 2));
		assertTrue(overlay.owns(100, 100));
		assertEquals(1, a.computes.get());
		assertEquals(1L, overlay.stats().cellsResolvedByPoint());
		assertTrue(overlay.stats().waits().get(0).point());
		assertTrue(overlay.stats().waits().get(0).started());
		Cell marked = cell(100.0);
		overlay.mark(marked, 100, 100);
		assertEquals(FluvialLandform.NONE, marked.fluvialLandform);
		assertEquals(102.0, composed(overlay, 100, 100, 100.0), 0.0);
		// A block below the sea after the correction is the landmass's sea.
		Cell sea = cell(40.0);
		assertTrue(overlay.compose(sea, 100, 100));
		assertEquals(FluvialLandform.SEA, sea.fluvialLandform);
		assertEquals(1, a.computes.get());
	}

	@Test
	void manyThreadsOneComputation() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land a = world.add(a());
		world.gate = new CountDownLatch(1);
		world.begun = new CountDownLatch(1);
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 2));
		int threads = 12;
		AtomicInteger answered = new AtomicInteger();
		List<Thread> started = new ArrayList<>();
		for (int t = 0; t < threads; t++) {
			int offset = t;
			Thread thread = new Thread(() -> {
				boolean touched = (offset & 1) == 0 ? overlay.intersects(-50 + offset, -50, 50 + offset, 50) : overlay.owns(20 + offset, 30);
				answered.addAndGet(touched ? 1 : 0);
			});
			started.add(thread);
			thread.start();
		}
		assertTrue(TestDeadlines.await(world.begun, 20, TimeUnit.SECONDS), "no computation began");
		TestDeadlines.await(() -> overlay.stats().maxWaiting() >= threads, 20, TimeUnit.SECONDS,
			"all queries wait for the one computation");
		assertEquals(threads, overlay.stats().maxWaiting(), "not every thread waited for the one computation");
		assertEquals(0, answered.get(), "a thread was answered before the landmass was computed");
		world.gate.countDown();
		for (Thread thread : started) {
			TestDeadlines.join(thread, 20, TimeUnit.SECONDS);
			assertFalse(thread.isAlive());
		}
		assertEquals(threads, answered.get());
		assertEquals(1, a.computes.get());
		assertEquals(threads, overlay.stats().waits().size());
		assertEquals(1L, overlay.stats().waits().stream().filter(LazyOverlayStats.Wait::started).count());
		assertEquals(1, overlay.stats().flights().size());
	}

	@Test
	void theConcurrencyLimitHolds() throws Exception {
		for (int limit = 1; limit <= 2; limit++) {
			SyntheticLandmasses world = new SyntheticLandmasses();
			world.add(a());
			world.add(d());
			world.add(new Land(4, SyntheticLandmasses.nodes(-80, 90), -20600, 22900, -20300, 23200, 1.0));
			world.gate = new CountDownLatch(1);
			world.begun = new CountDownLatch(limit);
			LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, limit));
			int[][] touches = { { 100, 100 }, { 15360, 0 }, { -20480, 23040 } };
			List<Thread> started = new ArrayList<>();
			for (int[] touch : touches) {
				Thread thread = new Thread(() -> overlay.owns(touch[0], touch[1]));
				started.add(thread);
				thread.start();
			}
			assertTrue(TestDeadlines.await(world.begun, 20, TimeUnit.SECONDS), "fewer than " + limit + " computations began");
			TestDeadlines.await(() -> overlay.stats().maxWaiting() >= touches.length, 20, TimeUnit.SECONDS,
				"all queries wait for landmass computations");
			assertEquals(limit, world.computing.get(), "computations running under a limit of " + limit);
			world.gate.countDown();
			for (Thread thread : started) {
				TestDeadlines.join(thread, 20, TimeUnit.SECONDS);
				assertFalse(thread.isAlive());
			}
			assertEquals(limit, world.mostComputing.get());
			assertEquals(limit, overlay.stats().maxComputing());
			assertEquals(3, world.computes());
		}
	}

	@Test
	void aFailureOfTheMachineIsNeverRemembered() {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land a = world.add(a());
		a.mode = Mode.UNAVAILABLE_ONCE;
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 2));
		LandmassUnavailableException failure = assertThrows(LandmassUnavailableException.class, () -> overlay.intersects(-100, -100, 60, 60));
		assertTrue(failure.getMessage().contains("0, 0"), failure.getMessage());
		assertEquals(0L, overlay.stats().cellsResolved(), "a cell was settled without its landmass");
		assertNull(overlay.landmasses().get(0).refusal(), "a failure of the machine became a refusal of the world");
		assertFalse(overlay.landmasses().get(0).computing());
		// The next request computes again and gets the landmass.
		assertTrue(overlay.owns(100, 100));
		assertEquals(2, a.computes.get());
		assertNotNull(overlay.landmasses().get(0).island());

		SyntheticLandmasses never = new SyntheticLandmasses();
		Land broken = never.add(a());
		broken.mode = Mode.UNAVAILABLE;
		LazyFluvialOverlay failing = this.keep(never.overlay(RULES, 2));
		for (int attempt = 1; attempt <= 3; attempt++) {
			assertThrows(LandmassUnavailableException.class, () -> failing.owns(100, 100));
			assertEquals(attempt, broken.computes.get(), "the failure was remembered instead of tried again");
		}
		assertEquals(0L, failing.stats().cellsResolved());
	}

	@Test
	void aRefusalOfTheWorldIsKeptAndTheLandmassKeepsRtfsRivers() {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land a = world.add(a());
		a.mode = Mode.REFUSED_BY_THE_WORLD;
		Land planned = world.add(new Land(5, SyntheticLandmasses.nodes(30, 30), 7600, 7600, 7800, 7800, 1.0, KEY_A));
		planned.planRefusal = new LandmassSource.Refused("TOO_LARGE", "refused when it was located");
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 2));
		assertFalse(overlay.intersects(-100, -100, 60, 60));
		for (int z = -300; z <= 800; z += 50) {
			for (int x = -300; x <= 800; x += 50) {
				assertFalse(overlay.owns(x, z));
				assertFalse(overlay.suppressesLegacyRivers(below(KEY_A), x, z));
			}
		}
		Cell untouched = cell(100.0);
		overlay.mark(untouched, 100, 100);
		assertFalse(overlay.compose(untouched, 100, 100));
		assertEquals(100.0, untouched.height * (double) SyntheticLandmasses.UNITS, 0.0);
		assertEquals(1, a.computes.get(), "a refused landmass was computed again");
		assertEquals("NO_COASTAL_BASIN", overlay.landmasses().get(0).refusal().kind());
		assertFalse(overlay.owns(7700, 7700));
		assertEquals(0, planned.computes.get(), "a landmass refused when located was computed");
	}

	@Test
	void ownershipStopsAtTheClip() {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land d = world.add(d());
		RealisticFluvialOverlay.Island island = d.island();
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 2));
		int clipped = 0, kept = 0;
		for (int x = 15360 - 690; x <= 15360 + 900; x += 3) {
			for (int z = -90; z <= 90; z += 15) {
				assertTrue(island.reader().owned(x, z), "the island does not own " + x + "," + z);
				long dx = x - 15360, distanceSq = dx * dx + (long) z * z;
				boolean expected = distanceSq <= 768L * 768L;
				assertEquals(expected, overlay.owns(x, z), "block " + x + "," + z);
				assertEquals(expected ? 101.0 : 100.0, composed(overlay, x, z, 100.0), 0.0, "block " + x + "," + z);
				clipped += expected ? 0 : 1;
				kept += expected ? 1 : 0;
			}
		}
		assertTrue(clipped > 100 && kept > 1000);
		// The cell of blocks 16384..16639 has no node of the landmass within the trigger: it needs nothing.
		assertFalse(overlay.intersects(16384, -10, 16500, 10));
		assertTrue(overlay.intersects(15360 + 760, 0, 15360 + 760, 0));
	}

	static Cell below(long continent) {
		Cell cell = cell(50.0);
		cell.continentX = (int) (continent >> 32);
		cell.continentZ = (int) continent;
		return cell;
	}

	@Test
	void rtfsRiversAreOffOnlyBelowTheSeaNearTheCoarseLandOfTheirContinent() {
		SyntheticLandmasses world = new SyntheticLandmasses();
		world.add(a());
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 2));
		assertTrue(overlay.suppressesLegacyRivers(below(KEY_A), 0, -400));
		assertTrue(overlay.suppressesLegacyRivers(below(KEY_A), 0, -512), "512 blocks from the node (0,0)");
		assertFalse(overlay.suppressesLegacyRivers(below(KEY_A), 0, -513));
		assertFalse(overlay.suppressesLegacyRivers(below(KEY_A), -363, -363), "513.4 blocks from the node (0,0)");
		assertTrue(overlay.suppressesLegacyRivers(below(KEY_A), -362, -362));
		assertFalse(overlay.suppressesLegacyRivers(below(KEY_B), 0, -400), "another continent's river");
		Cell above = below(KEY_A);
		above.height = (float) (62.0 / SyntheticLandmasses.UNITS);
		assertFalse(overlay.suppressesLegacyRivers(above, 0, -400), "a cell at sea level is not below the sea");
		above.height = (float) (61.9 / SyntheticLandmasses.UNITS);
		assertTrue(overlay.suppressesLegacyRivers(above, 0, -400));
		// Wherever the rule answers true, intersects does too.
		assertTrue(overlay.intersects(0, -512, 0, -512));
	}

	// The owner by the rule itself: among the islands that own the block within the clip, the nearest coarse land, then the smaller start.
	static long expectedOwner(List<Land> lands, List<RealisticFluvialOverlay.Island> islands, int x, int z) {
		long best = LazyFluvialOverlay.NO_OWNER, bestDistance = Long.MAX_VALUE;
		for (int i = 0; i < lands.size(); i++) {
			Land land = lands.get(i);
			if (!islands.get(i).reader().owned(x, z)) {
				continue;
			}
			long distance = Long.MAX_VALUE;
			for (int n = 0; n < land.mask.size(); n++) {
				long dx = x - 256L * CoarseMask.unpackX(land.mask.node(n)), dz = z - 256L * CoarseMask.unpackZ(land.mask.node(n));
				distance = Math.min(distance, dx * dx + dz * dz);
			}
			if (distance > 768L * 768L) {
				continue;
			}
			if (distance < bestDistance || distance == bestDistance && land.start < best) {
				best = land.start;
				bestDistance = distance;
			}
		}
		return best;
	}

	@Test
	void contestedSeaGoesToTheNearerLandAndATieToTheSmallerStartWhoeverWasFirst() {
		long[][] owners = new long[2][];
		for (int order = 0; order < 2; order++) {
			SyntheticLandmasses world = new SyntheticLandmasses();
			Land a = world.add(a()), b = world.add(b());
			LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 1));
			// First touch: A's own land, or B's own land.
			assertTrue(order == 0 ? overlay.owns(0, 0) : overlay.owns(1500, 0));
			assertEquals(order == 0 ? 1 : 0, a.computes.get());
			assertEquals(order == 0 ? 0 : 1, b.computes.get());
			List<Land> lands = List.of(a, b);
			List<RealisticFluvialOverlay.Island> islands = List.of(a.island(), b.island());
			List<Long> found = new ArrayList<>();
			int both = 0, toA = 0, toB = 0;
			for (int z = -340; z <= 440; z += 3) {
				for (int x = 440; x <= 760; x++) {
					long expected = expectedOwner(lands, islands, x, z);
					long actual = overlay.ownerStart(x, z);
					if (actual != expected) {
						fail("block " + x + "," + z + " belongs to " + expected + " but the overlay says " + actual + " (first touch " + order + ")");
					}
					found.add(actual);
					if (islands.get(0).reader().owned(x, z) && islands.get(1).reader().owned(x, z)) {
						both++;
						toA += actual == a.start ? 1 : 0;
						toB += actual == b.start ? 1 : 0;
						assertEquals(actual == a.start ? 102.0 : 97.0, composed(overlay, x, z, 100.0), 0.0, "block " + x + "," + z);
					}
				}
			}
			assertTrue(both > 5000 && toA > 1000 && toB > 1000, "contested " + both + ", to A " + toA + ", to B " + toB);
			// (640, 0) is 384 blocks from A's node (256,0) and from B's node (1024,0): the smaller start, A, has it.
			assertEquals(a.start, overlay.ownerStart(640, 0));
			assertEquals(b.start, overlay.ownerStart(641, 0));
			assertEquals(a.start, overlay.ownerStart(639, 0));
			assertTrue(a.start < b.start);
			assertTrue(overlay.stats().contestedBlocks() > 0);
			assertEquals(1, a.computes.get());
			assertEquals(1, b.computes.get());
			owners[order] = found.stream().mapToLong(Long::longValue).toArray();
		}
		assertTrue(java.util.Arrays.equals(owners[0], owners[1]), "the first touch changed an owner");
	}

	@Test
	void everyOrderOnAnyNumberOfThreadsGivesTheEagerAnswer() throws Exception {
		int minX = -1000, minZ = -900, width = 3300, height = 2100, step = 7;
		int columns = width / step, rows = height / step;
		long[] eager = null;
		for (int run = 0; run < 7; run++) {
			SyntheticLandmasses world = new SyntheticLandmasses();
			world.add(a());
			world.add(b());
			Land refused = world.add(new Land(6, SyntheticLandmasses.nodes(-3, 4), -900, 900, -600, 1150, 5.0, KEY_A));
			refused.mode = Mode.REFUSED_BY_THE_WORLD;
			LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, run % 2 + 1));
			long[] owners = new long[columns * rows];
			if (run == 0) {
				overlay.resolve(minX, minZ, minX + width, minZ + height);
				assertEquals(3, world.computes());
			}
			int threads = run == 0 ? 1 : new int[] { 1, 4, 8 }[run % 3];
			int[] order = new int[owners.length];
			for (int i = 0; i < order.length; i++) {
				order[i] = i;
			}
			Random random = new Random(run);
			for (int i = order.length - 1; i > 0 && run > 0; i--) {
				int j = random.nextInt(i + 1);
				int swap = order[i];
				order[i] = order[j];
				order[j] = swap;
			}
			AtomicInteger next = new AtomicInteger();
			AtomicReference<Throwable> failed = new AtomicReference<>();
			List<Thread> started = new ArrayList<>();
			for (int t = 0; t < threads; t++) {
				Thread thread = new Thread(() -> {
					try {
						for (int at = next.getAndIncrement(); at < order.length; at = next.getAndIncrement()) {
							int index = order[at];
							int x = minX + index % columns * step, z = minZ + index / columns * step;
							// A tile-like rectangle first for some blocks, a bare point query for the others.
							if ((index & 3) == 0) {
								overlay.intersects(x - 80, z - 80, x + 80, z + 80);
							}
							long owner = overlay.ownerStart(x, z);
							double expected = owner == LazyFluvialOverlay.NO_OWNER ? 100.0 : owner == 0L ? 102.0 : 97.0;
							if (composed(overlay, x, z, 100.0) != expected) {
								throw new AssertionError("block " + x + "," + z + " owner " + owner + " composed otherwise");
							}
							owners[index] = owner;
						}
					} catch (Throwable failure) {
						failed.compareAndSet(null, failure);
					}
				}, "lazy-test-" + t);
				started.add(thread);
				thread.start();
			}
			for (Thread thread : started) {
				TestDeadlines.join(thread, 60, TimeUnit.SECONDS);
				assertFalse(thread.isAlive());
			}
			if (failed.get() != null) {
				throw new AssertionError("run " + run, failed.get());
			}
			assertEquals(3, world.computes(), "run " + run + ": a landmass was computed twice or never");
			assertEquals(0L, overlay.stats().tilePoolResolves());
			if (run == 0) {
				eager = owners;
				long owned = java.util.Arrays.stream(owners).filter(owner -> owner != LazyFluvialOverlay.NO_OWNER).count();
				assertTrue(owned > 10000 && owned < owners.length - 10000, "owned " + owned + " of " + owners.length);
			} else if (!java.util.Arrays.equals(eager, owners)) {
				for (int i = 0; i < owners.length; i++) {
					if (eager[i] != owners[i]) {
						fail("run " + run + " on " + threads + " threads: block " + (minX + i % columns * step) + "," + (minZ + i / columns * step) + " eager "
							+ eager[i] + " lazy " + owners[i]);
					}
				}
			}
		}
	}

	@Test
	void theBatchesOfATileNeverResolveALandmass() {
		TestContexts.bootstrapMinecraft();
		Preset preset = TestContexts.preset();
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land a = world.add(a());
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 2));
		GeneratorContext level = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		GeneratorContext addon = GeneratorContext.makeBackground(preset, TestContexts.noise(preset), 0, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		try {
			// Tile (0,0) holds blocks 0..127 and its border; A owns all of it.
			Tile tile = level.cache.provide(0, 0);
			assertEquals(1, a.computes.get());
			assertTrue(world.computeThreads.get(a.start).startsWith("RTF-Fluvial-Landmass-"));
			assertTrue(overlay.stats().cellsResolved() > 0L);
			assertEquals(0L, overlay.stats().cellsResolvedByPoint(), "a batch reached a cell the tile's intersects had not resolved");
			assertEquals(0L, overlay.stats().tilePoolResolves());
			assertEquals(0L, overlay.stats().tilePoolWaits());
			assertEquals(1, overlay.stats().waits().size());
			assertEquals(Thread.currentThread().getName(), overlay.stats().waits().get(0).thread(), "the wait was not on the requesting thread");
			long resolved = overlay.stats().cellsResolved();
			// The overlay acted in the fill: A has no channel, so no cell of its land keeps a legacy river mark.
			Cell inside = tile.lookup(64, 64);
			assertEquals(1.0F, inside.riverMask, 0.0F);
			// The add-on's tiles run on the background pool; the same holds there.
			addon.cache.provide(1, 0);
			assertEquals(0L, overlay.stats().tilePoolResolves());
			assertEquals(0L, overlay.stats().cellsResolvedByPoint());
			assertTrue(overlay.stats().cellsResolved() >= resolved);
			assertEquals(1, a.computes.get());
		} finally {
			level.close();
			addon.close();
		}
	}
}
