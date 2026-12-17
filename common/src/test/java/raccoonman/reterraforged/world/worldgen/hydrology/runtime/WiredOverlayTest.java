package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyExplorationTest.land;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyExplorationTest.owns;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyExplorationTest.state;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyExplorationTest.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Land;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Mode;

/**
 * What the world's wiring uses of the lazy overlay beyond its own package: the far-view pair as an add-on context reaches it, through
 * {@link FluvialOverlay} alone; the listener that hears every wait for a landmass on the thread that waited (the server thread's
 * waits are logged from it); and a start-ahead distance of 0, which the store's settings define as none.
 */
@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class WiredOverlayTest {
	final List<LazyFluvialOverlay> overlays = new ArrayList<>();
	final List<Thread> threads = new ArrayList<>();

	@AfterEach
	void close() throws InterruptedException {
		this.overlays.forEach(LazyFluvialOverlay::close);
		for (Thread thread : this.threads) {
			TestDeadlines.join(thread, 20, TimeUnit.SECONDS);
			assertFalse(thread.isAlive(), thread.getName() + " still waits after its overlay was closed");
		}
	}

	LazyFluvialOverlay keep(LazyFluvialOverlay overlay) {
		this.overlays.add(overlay);
		return overlay;
	}

	record Heard(String thread, long landmass, long nanos, boolean point, @Nullable Throwable failure) {
	}

	@Test
	void anAddOnAsksThroughTheOverlayAloneAndNothingWaits() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land p = world.add(land(1, 0, 0, 2.0));
		p.gate = new CountDownLatch(1);
		FluvialOverlay seat = this.keep(world.overlay(LocalSeaRules.PROVISIONAL, 1));
		assertFalse(FluvialOverlay.ready(seat, -50, -50, 50, 50), "ready before anything was asked for");
		assertEquals(0, world.locates.get(), "ready located a landmass");
		FluvialOverlay.request(seat, -50, -50, 50, 50, FluvialOverlay.Priority.FAR_VIEW);
		LazyFluvialOverlay overlay = (LazyFluvialOverlay) seat;
		await(() -> state(overlay, p) == ExplorationStatus.State.COMPUTING, "the request started the computation");
		assertSame(LandmassPriority.FAR_VIEW, status(overlay, p).priority(), "the far view's priority did not arrive");
		assertFalse(FluvialOverlay.ready(seat, -50, -50, 50, 50), "ready while the landmass is being computed");
		// Every other priority of the public enum reaches the overlay as the priority of the same name.
		FluvialOverlay.request(seat, -50, -50, 50, 50, FluvialOverlay.Priority.ARRIVAL);
		await(() -> status(overlay, p).priority() == LandmassPriority.ARRIVAL, "a request raised the priority");
		p.gate.countDown();
		await(() -> FluvialOverlay.ready(seat, -50, -50, 50, 50), "the rectangle is ready");
		assertTrue(seat.owns(0, 0));
		assertTrue(overlay.stats().waits().isEmpty(), "a thread waited: " + overlay.stats().waits());
		// A fixed overlay has everything from the start, and REALISTIC off has no overlay: always ready, and a request does nothing.
		FluvialOverlay fixed = new RealisticFluvialOverlay(List.of(), 256);
		assertTrue(FluvialOverlay.ready(fixed, -50, -50, 50, 50));
		FluvialOverlay.request(fixed, -50, -50, 50, 50, FluvialOverlay.Priority.PREGENERATION);
		assertTrue(FluvialOverlay.ready(null, -50, -50, 50, 50));
		FluvialOverlay.request(null, -50, -50, 50, 50, FluvialOverlay.Priority.PREGENERATION);
		// The overlay interface itself gains no method a wrapper must forward: the pair reaches the lazy overlay through its own type.
		assertThrows(NoSuchMethodException.class, () -> FluvialOverlay.class.getMethod("ready", int.class, int.class, int.class, int.class));
	}

	@Test
	void theListenerHearsEveryWaitAndEveryLocateOnTheThreadThatPaidForIt() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land p = world.add(land(1, 0, 0, 2.0)), q = world.add(land(2, 40, 0, 3.0)), failing = world.add(land(3, 0, 40, 4.0)), r = world.add(land(4, -40, 0, 5.0));
		failing.mode = Mode.UNAVAILABLE;
		LazyFluvialOverlay overlay = this.keep(world.overlay(LocalSeaRules.PROVISIONAL, 1));
		var enteredWait = new CountDownLatch(1);
		List<Heard> heard = new CopyOnWriteArrayList<>();
		List<String> located = new CopyOnWriteArrayList<>();
		overlay.onWait(new LazyFluvialOverlay.WaitListener() {
			@Override
			public void waiting(LazyFluvialOverlay.Landmass landmass, long found, boolean point) {
				enteredWait.countDown();
			}

			@Override
			public void waited(LazyFluvialOverlay.Landmass landmass, long nanos, boolean point, @Nullable Throwable failure) {
				heard.add(new Heard(Thread.currentThread().getName(), landmass.start(), nanos, point, failure));
			}

			@Override
			public void located(int blockX, int blockZ, long nanos, int landmasses) {
				located.add(Thread.currentThread().getName() + " " + blockX + "," + blockZ + " " + landmasses);
			}
		});
		// A point query on a held computation: one wait, on the asking thread, at least as long as it was held.
		p.gate = new CountDownLatch(1);
		AtomicReference<Object> answer = new AtomicReference<>();
		Thread asking = new Thread(() -> answer.set(owns(overlay, p)), "the-asking-thread");
		this.threads.add(asking);
		asking.start();
		assertTrue(TestDeadlines.await(enteredWait, 20, TimeUnit.SECONDS), "the asking thread did not start waiting");
		long held = System.nanoTime();
		Thread.sleep(150L);
		p.gate.countDown();
		TestDeadlines.join(asking, 20, TimeUnit.SECONDS);
		assertEquals(Boolean.TRUE, answer.get());
		assertEquals(1, heard.size(), heard.toString());
		Heard first = heard.get(0);
		assertEquals("the-asking-thread", first.thread());
		assertEquals(p.start, first.landmass());
		assertTrue(first.point());
		assertNull(first.failure());
		assertTrue(first.nanos() >= 150_000_000L, "the wait was heard shorter than it was held: " + first.nanos());
		assertTrue(first.nanos() <= System.nanoTime() - held + 20_000_000_000L);
		assertEquals(List.of("the-asking-thread 0,0 1"), located, "the locate was not heard on the thread that paid for it");

		// A wait in intersects, and a wait that ends in a failure of the machine.
		assertTrue(overlay.intersects(40 * 256 - 10, -10, 40 * 256 + 10, 10));
		assertThrows(LandmassUnavailableException.class, () -> owns(overlay, failing));
		assertEquals(3, heard.size(), heard.toString());
		assertEquals(q.start, heard.get(1).landmass());
		assertFalse(heard.get(1).point(), "a wait in intersects was heard as a point query");
		assertEquals(failing.start, heard.get(2).landmass());
		assertInstanceOf(LandmassUnavailableException.class, heard.get(2).failure());
		// A decided landmass is read without a wait, and nothing is heard.
		assertTrue(owns(overlay, p));
		assertEquals(3, heard.size());
		// A listener that throws changes no answer.
		overlay.onWait((landmass, nanos, point, failure) -> {
			throw new IllegalStateException("a broken listener");
		});
		assertTrue(owns(overlay, r));
		assertEquals(3, heard.size());
		overlay.onWait(null);
	}

	@Test
	void aStartAheadOfZeroAsksNothingAroundPlayersAndTargetsStillCount() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land near = world.add(land(1, 4, 0, 2.0)), far = world.add(land(2, 200, 200, 3.0));
		AtomicReference<LandmassWorldSettings> settings = new AtomicReference<>(LandmassWorldSettings.defaults().withStartAheadBlocks(0));
		LazyFluvialOverlay overlay = this.keep(world.overlay(LocalSeaRules.PROVISIONAL, Exploration.inMemory(1).withSettings(settings::get)));
		StartAhead ahead = new StartAhead(overlay);
		assertEquals(0, ahead.ringBlocks());
		ahead.players(List.of(new StartAhead.Player(10.0, -20.0, 5.0, 0.0)));
		assertEquals(0, overlay.pendingRequests(), "start-ahead asked although the settings say none");
		assertEquals(0, world.locates.get(), "start-ahead located land although the settings say none");
		assertTrue(overlay.landmasses().isEmpty());
		// A jump is not "ahead of a player": its target is asked for whatever the distance.
		ahead.target(200 * 256.0, 200 * 256.0, StartAhead.Reason.PORTAL);
		await(() -> state(overlay, far) == ExplorationStatus.State.READY, "the target's land is computed");
		assertNull(state(overlay, near), "land around the player was located");
		// The default distance again.
		settings.set(settings.get().withStartAheadBlocks(LandmassWorldSettings.DEFAULT_START_AHEAD_BLOCKS));
		assertEquals(StartAhead.RING_BLOCKS, ahead.ringBlocks());
		ahead.players(List.of(new StartAhead.Player(10.0, -20.0, 0.0, 0.0)));
		await(() -> state(overlay, near) == ExplorationStatus.State.READY, "the land in the ring is computed");
		assertTrue(overlay.stats().waits().isEmpty());
	}
}
