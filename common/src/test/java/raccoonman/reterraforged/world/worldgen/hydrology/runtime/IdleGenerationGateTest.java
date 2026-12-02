package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.IdleGenerationGate.Decision;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.IdleGenerationGate.Reason;

class IdleGenerationGateTest {
	private static final long MS = 1_000_000;
	private static final LandmassWorldSettings SETTINGS = LandmassWorldSettings.defaults();

	@Test
	void requiresFortyFreshDistinctTicksAndUsesNearestRankP95() {
		Ticks ticks = new Ticks();
		ticks.complete(37, 35 * MS);
		ticks.complete(2, 44 * MS);
		ticks.gate.completedTick(ticks.id, ticks.now + 1, 5 * MS);
		ticks.gate.completedTick(ticks.id + 1, ticks.now - 1, 5 * MS);
		ticks.gate.completedTick(ticks.id + 1, ticks.now + 1, -1);
		assertEquals(Reason.INSUFFICIENT_SAMPLES, ticks.evaluate().reason());
		ticks.complete(1, 35 * MS);
		assertTrue(ticks.evaluate().eligible());
		assertEquals(35 * MS, ticks.evaluate().p95TickNanos());

		Ticks busy = new Ticks();
		busy.complete(40, 35 * MS + 1);
		assertEquals(Reason.TICK_HEADROOM, busy.evaluate().reason());
		assertEquals(35 * MS + 1, busy.evaluate().p95TickNanos());
	}

	@Test
	void withdrawsOnSingleSpikeAndUsesHysteresis() {
		Ticks ticks = new Ticks();
		ticks.complete(40, 35 * MS);
		assertTrue(ticks.evaluate().eligible());
		ticks.complete(3, 45 * MS - 1);
		assertTrue(ticks.evaluate().eligible());
		assertEquals(45 * MS - 1, ticks.evaluate().p95TickNanos());

		ticks.complete(1, 45 * MS);
		ticks.complete(1, 30 * MS);
		assertEquals(Reason.TICK_HEADROOM, ticks.evaluate().reason(), "a completed spike withdraws even if a newer tick is quiet");
		assertEquals(Reason.TICK_HEADROOM, ticks.evaluate().reason());
		ticks.complete(40, 30 * MS);
		assertTrue(ticks.evaluate().eligible());
	}

	@Test
	void scalesBothThresholdsFromTheConfiguredTickPeriod() {
		Ticks ticks = new Ticks();
		long targetTickNanos = 25 * MS;
		ticks.complete(40, 17_500_000);
		assertTrue(ticks.gate.evaluate(ticks.now, SETTINGS, false, false, false, 1, targetTickNanos).eligible());
		ticks.complete(1, 22_499_999);
		assertTrue(ticks.gate.evaluate(ticks.now, SETTINGS, false, false, false, 1, targetTickNanos).eligible());
		ticks.complete(1, 22_500_000);
		assertEquals(Reason.TICK_HEADROOM, ticks.gate.evaluate(ticks.now, SETTINGS, false, false, false, 1, targetTickNanos).reason());
	}

	@Test
	void staleTickHistoryIsClearedWithoutAWatchdogPoll() {
		Ticks ticks = new Ticks();
		ticks.complete(40, 30 * MS);
		assertTrue(ticks.evaluate().eligible());
		assertTrue(ticks.gate.evaluate(ticks.now + 999 * MS, SETTINGS, false, false, false, 1).eligible());
		ticks.now += 1_000 * MS;
		Decision stale = ticks.evaluate();
		assertEquals(Reason.STALE_TICK, stale.reason());
		assertEquals(-1, stale.p95TickNanos());
		ticks.complete(40, 30 * MS);
		assertTrue(ticks.evaluate().eligible());

		ticks.now += 1_000 * MS;
		ticks.complete(39, 30 * MS);
		assertEquals(Reason.INSUFFICIENT_SAMPLES, ticks.evaluate().reason(), "a new tick after a gap cannot make old samples fresh again");
		ticks.complete(1, 30 * MS);
		assertTrue(ticks.evaluate().eligible());
	}

	@Test
	void bothPausesAndDisablingClearHeadroom() {
		Ticks ticks = new Ticks();
		ticks.complete(40, 30 * MS);
		assertTrue(ticks.evaluate().eligible());
		assertEquals(Reason.GAME_PAUSE, ticks.gate.evaluate(ticks.now, SETTINGS, true, false, false, 1).reason());
		assertEquals(Reason.INSUFFICIENT_SAMPLES, ticks.evaluate().reason());
		ticks.complete(40, 30 * MS);
		assertEquals(Reason.MANUAL_PAUSE, ticks.gate.evaluate(ticks.now, SETTINGS.withPaused(true), false, false, false, 1).reason());
		assertEquals(Reason.INSUFFICIENT_SAMPLES, ticks.evaluate().reason());
		ticks.complete(40, 30 * MS);
		LandmassWorldSettings disabled = SETTINGS.withIdleGeneration(false, 35, 25, 2);
		assertEquals(Reason.DISABLED, ticks.gate.evaluate(ticks.now, disabled, false, false, false, 1).reason());
		assertEquals(Reason.INSUFFICIENT_SAMPLES, ticks.evaluate().reason());
	}

	@Test
	void yieldsImmediatelyToUrgentWorkAndMemoryPressure() {
		Ticks ticks = new Ticks();
		ticks.complete(40, 30 * MS);
		assertTrue(ticks.evaluate().eligible());
		Decision urgent = ticks.gate.evaluate(ticks.now, SETTINGS, false, false, true, 1);
		assertFalse(urgent.eligible());
		assertEquals(Reason.URGENT_WORK, urgent.reason());
		Decision pressured = ticks.gate.evaluate(ticks.now, SETTINGS, false, true, false, 1);
		assertFalse(pressured.eligible());
		assertEquals(Reason.MEMORY_PRESSURE, pressured.reason());
		assertTrue(ticks.evaluate().eligible());

		ticks.gate.chargeCpu(ticks.now, 250 * MS);
		assertEquals(Reason.URGENT_WORK, ticks.gate.evaluate(ticks.now, SETTINGS, false, false, true, 1).reason());
		assertEquals(Reason.CPU_DUTY, ticks.evaluate().reason(), "clearing urgent work does not release outstanding CPU charges");
	}

	@Test
	void metersActualAggregateCpuAcrossARollingSecond() {
		Ticks ticks = new Ticks();
		ticks.complete(40, 30 * MS);
		Decision twoWorkers = ticks.gate.evaluate(ticks.now, SETTINGS, false, false, false, 2);
		assertEquals(500 * MS, twoWorkers.remainingCpuNanos());
		ticks.gate.chargeCpu(ticks.now, 275 * MS);
		ticks.complete(8, 30 * MS);
		assertEquals(225 * MS, ticks.gate.evaluate(ticks.now, SETTINGS, false, false, false, 2).remainingCpuNanos());
		ticks.gate.chargeCpu(ticks.now, 225 * MS);
		assertEquals(Reason.CPU_DUTY, ticks.gate.evaluate(ticks.now, SETTINGS, false, false, false, 2).reason());
		ticks.complete(11, 30 * MS);
		assertEquals(Reason.CPU_DUTY, ticks.gate.evaluate(ticks.now, SETTINGS, false, false, false, 2).reason());
		ticks.complete(1, 30 * MS);
		Decision refilled = ticks.gate.evaluate(ticks.now, SETTINGS, false, false, false, 2);
		assertTrue(refilled.eligible());
		assertEquals(275 * MS, refilled.remainingCpuNanos(), "only the oldest charge has left the rolling window");
	}

	@Test
	void clampsConfiguredWorkersAndHonoursZeroBudget() {
		Ticks ticks = new Ticks();
		ticks.complete(40, 30 * MS);
		assertEquals(2, ticks.gate.evaluate(ticks.now, SETTINGS, false, false, false, 2).workers());
		assertEquals(2, ticks.gate.evaluate(ticks.now, SETTINGS.withWorkers(9, 12), false, false, false, 2).workers());
		Decision configured = ticks.gate.evaluate(ticks.now, SETTINGS.withWorkers(9, 1), false, false, false, 2);
		assertEquals(1, configured.workers());
		assertEquals(250 * MS, configured.remainingCpuNanos());
		assertEquals(Reason.WORKER_CAP, ticks.gate.evaluate(ticks.now, SETTINGS, false, false, false, 0).reason());
		LandmassWorldSettings zeroDuty = SETTINGS.withIdleGeneration(true, 35, 0, 2);
		assertEquals(Reason.CPU_DUTY, ticks.gate.evaluate(ticks.now, zeroDuty, false, false, false, 2).reason());
	}

	private static final class Ticks {
		final IdleGenerationGate gate = new IdleGenerationGate();
		long now;
		long id;

		void complete(int count, long duration) {
			for (int i = 0; i < count; i++) {
				this.now += 50 * MS;
				this.gate.completedTick(++this.id, this.now, duration);
			}
		}

		Decision evaluate() {
			return this.gate.evaluate(this.now, SETTINGS, false, false, false, 1);
		}
	}
}
