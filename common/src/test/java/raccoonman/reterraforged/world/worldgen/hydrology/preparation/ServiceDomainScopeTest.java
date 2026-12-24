package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.DomainCost;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.DomainEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

class ServiceDomainScopeTest {
	private static final long SEED = 0x7a11_0000_0000_002aL;
	@TempDir Path directory;

	@BeforeAll static void bootstrap() { FluvialTransportTestBootstrap.bootstrap(); }

	private static FluvialPreparationRequest request(int count) {
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
		preset.fluvialErosion().maximumComputedIslands = count;
		return new FluvialPreparationRequest(preset, TestContexts.noise(preset), SEED);
	}

	private static void pair(List<DomainCost> events, DomainEvent terminal, int slots) {
		assertEquals(List.of(DomainEvent.START, terminal), events.stream().map(DomainCost::event).toList());
		var start = events.getFirst().sample();
		var end = events.getLast();
		assertEquals(start.key(), end.sample().key());
		assertEquals(start.sampleId(), end.sample().sampleId());
		assertEquals(slots, end.actualSlots());
		assertEquals(slots, end.drains());
		assertEquals(end.drains(), end.sample().generation());
	}

	@Test
	void coldStartDrainsBeforeDomainCompletionAndVerifiedHitSkipsDiscovery() throws Exception {
		var request = request(1);
		var store = FluvialPreparationServiceTest.store(this.directory.resolve("cache/reterraforged/hydrology-preview"));
		var closed = new AtomicInteger();
		var service = CanonicalWorldFixture.service(store, 2, () -> 512L << 20,
			(x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, closed);
		var events = new ArrayList<DomainCost>();
		var order = new ArrayList<String>();
		service.domainMetrics(cost -> {
			events.add(cost);
			order.add(cost.event().name());
		});
		var cold = service.prepare(request, () -> false, event -> {
			if (event.stage() == Stage.DOMAIN) order.add("domain-" + event.stageProgress());
		});
		assertEquals(List.of("domain-0.0", "START", "DRAINED", "domain-1.0"), order);
		pair(events, DomainEvent.DRAINED, 1);
		var key = events.getLast().sample().key();
		assertFalse(key.preflight());
		assertEquals(1, key.islandCount());
		assertEquals(SEED, key.identity().terrain().seed());
		assertEquals(IslandDomainFingerprint.from(request.preset()).value(), key.identity().terrain().terrainHash());
		assertEquals(request.inputFingerprint().value(), key.identity().inputHash());
		assertEquals(request.settingsFingerprint().value(), key.identity().settingsHash());
		int contexts = closed.get();
		events.clear();
		var hit = service.prepare(request, () -> false, ignored -> {});
		assertEquals(cold.manifestKey(), hit.manifestKey());
		assertTrue(events.isEmpty());
		assertEquals(contexts, closed.get());
	}

	@Test
	void spawnFirstEstimatesOneButDiscoversTheRequestedSetBeforeTruncation() throws Exception {
		var request = request(2);
		var closed = new AtomicInteger();
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(this.directory), 2, () -> 2L << 30,
			(x, z) -> Math.abs(z) <= 96 && (Math.abs(x) <= 128 || Math.abs(x - 512) <= 96), closed);
		var events = new ArrayList<DomainCost>();
		service.domainMetrics(events::add);
		assertTrue(service.estimateFullMode(request, () -> false).isPresent());
		pair(events, DomainEvent.DRAINED, 1);
		var estimated = events.getLast().sample().key();
		assertTrue(estimated.preflight());
		assertEquals(1, estimated.islandCount());
		events.clear();
		assertThrows(CancellationException.class, () -> service.prepare(request, () -> false, event -> {
			if (event.stage() == Stage.DOMAIN && event.stageProgress() == 1.0) throw new CancellationException();
		}));
		pair(events, DomainEvent.DRAINED, 0);
		var actual = events.getLast().sample().key();
		assertFalse(actual.preflight());
		assertEquals(2, actual.islandCount());
		assertEquals(estimated.identity().terrain(), actual.identity().terrain());
		assertNotEquals(estimated.requestId(), actual.requestId());
		assertNotEquals(estimated.attemptId(), actual.attemptId());
		assertEquals(2, closed.get());
	}

	@Test
	void livePauseThenCancellationDrainsTheGrantedGroupBeforeContextClose() throws Exception {
		var events = new ArrayList<DomainCost>();
		var closed = new AtomicInteger();
		var work = new PausedInsideALane(events);
		var service = new FluvialPreparationService(FluvialPreparationServiceTest.store(this.directory), 4, () -> 2L << 30,
			(preset, noises, seed) -> CanonicalWorldFixture.context(preset, seed, work::land, closed, () -> {
				work.contextClosed = true;
				pair(events, DomainEvent.FAILED, 1);
			}));
		service.domainMetrics(events::add);
		assertThrows(CancellationException.class, () -> service.prepare(request(1), work, ignored -> {}));
		assertEquals(1, work.insideAtPause, "a lane is inside the sampler when the allowance falls to zero");
		assertTrue(work.laneInterrupted, "the lane left because its group was cancelled");
		assertEquals(1, work.awaits);
		assertEquals(0, work.insideAtAwait, "the coordinator waits for admission after its last lane has left");
		assertEquals(0, work.asksAfterAwait, "nobody asks again after the cancelled wait");
		assertEquals(0, work.readsAfterClose.get(), "nobody reads the closed context");
		assertTrue(events.getLast().sample().cancelled());
		assertEquals(1, closed.get());
		assertFalse(service.isRunning());
	}

	/**
	 * Allows two workers until a lane of the pool samples, then none, and cancels at the wait. The lane stays inside the sampler until its group is
	 * cancelled. How often the allowance is asked in between depends on the tiles and is not part of the contract.
	 */
	private static final class PausedInsideALane implements PreparationWork {
		private final List<DomainCost> events;
		private final CountDownLatch entered = new CountDownLatch(1);
		private final AtomicInteger inside = new AtomicInteger();
		private final AtomicInteger readsAfterClose = new AtomicInteger();
		private int asks, awaits, asksAfterAwait, insideAtPause, insideAtAwait;
		private volatile boolean contextClosed, laneInterrupted;

		PausedInsideALane(List<DomainCost> events) { this.events = events; }

		@Override public boolean cancelled() { return false; }
		@Override public int threadPriority() { return Thread.NORM_PRIORITY; }

		@Override
		public synchronized int checkpoint(boolean await) {
			if (this.events.isEmpty()) return 2;
			if (this.awaits > 0) this.asksAfterAwait++;
			if (await) {
				this.awaits++;
				this.insideAtAwait = this.inside.get();
				throw new CancellationException("paused");
			}
			this.asks++;
			if (this.entered.getCount() > 0) return 2;
			this.insideAtPause = this.inside.get();
			return 0;
		}

		boolean land(int x, int z) {
			if (this.contextClosed) this.readsAfterClose.incrementAndGet();
			if (HydrologyWorkers.isWorker()) {
				this.inside.incrementAndGet();
				try {
					if (this.entered.getCount() > 0) this.stayUntilCancelled();
				} finally {
					this.inside.decrementAndGet();
				}
			} else if (this.handedOver()) {
				try {
					assertTrue(TestDeadlines.await(this.entered, 10, TimeUnit.SECONDS), "no lane took the first tile");
				} catch (InterruptedException interrupted) {
					throw new AssertionError(interrupted);
				}
			}
			return Math.abs(x) <= 96 && Math.abs(z) <= 96;
		}

		/** The first ask of the discovery opens the group, the second one hands it a tile. */
		private synchronized boolean handedOver() { return this.asks > 1; }

		private void stayUntilCancelled() {
			this.entered.countDown();
			try {
				TestDeadlines.await(new CountDownLatch(1), 10, TimeUnit.SECONDS);
			} catch (InterruptedException cancelled) {
				this.laneInterrupted = true;
				// A coordinator that did not wait for this lane would be past its own wait and the close by now.
				LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
				Thread.currentThread().interrupt();
			}
		}
	}
}
