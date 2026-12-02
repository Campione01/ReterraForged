package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.runtime.IdleFrameProbe.Limit;

class IdleFrameProbeTest {
	private static final long SECOND = TimeUnit.SECONDS.toNanos(1);
	private final IdleFrameProbe probe = new IdleFrameProbe();

	@Test
	void baselineWaitsForDrainAndThenForANonOverlappingCleanWindow() {
		assertEquals(Limit.PROBING, this.probe.limit());
		assertEquals(Limit.PROBING, this.measured(0, 45_000, 55_000, true, 12));
		assertEquals(Limit.PROBING, this.probe.observe(SECOND, SECOND / 2, 80_000, 89_000, 120, false, false, false, 15));
		assertEquals(Limit.PROBING, this.measured(2, 80_000, 89_000, false, 15), "discard the first clean report after drain");
		assertEquals(Limit.PROBING,
			this.probe.observe(3 * SECOND, 5 * SECOND / 2, 95_000, 99_000, 120, false, false, false, 15),
			"a partial post-drain window cannot become the baseline");
		assertEquals(Limit.PROBING,
			this.measured(4, 80_000, 89_000, false, 17), "a newly charged slice restarts calibration");
		assertEquals(Limit.ONE, this.measured(5, 50_000, 60_000, false, 17));
		assertEquals(Limit.REGRESSION, this.measured(6, 52_501, 60_000, true, 19), "compare with the first usable idle-off window");
		assertEquals(Limit.REGRESSION, this.probe.limit());
	}

	@Test
	void twoWorkersRequireTwoHealthyIntervalsWithNewIdleCpu() {
		this.calibrate(40_000, 50_000);
		assertEquals(Limit.ONE, this.measured(2, 42_000, 55_000, true, 0), "running alone does not measure CPU");
		assertEquals(Limit.ONE, this.measured(3, 42_000, 55_000, false, 10));
		assertEquals(Limit.ONE, this.empty(4, false, false, 20));
		assertEquals(Limit.ONE, this.measured(5, 42_000, 55_000, false, 20), "empty reports cannot lend CPU to a later window");
		assertEquals(Limit.ONE, this.measured(6, 42_000, 55_000, false, 30));
		assertEquals(Limit.TWO, this.measured(7, 42_000, 55_000, false, 40));
	}

	@Test
	void fasterBaselineUsesAbsoluteAllowancesAndAcceptsEquality() {
		this.calibrate(12_000, 15_000);
		assertEquals(Limit.ONE, this.measured(2, 13_000, 17_000, true, 1));
		assertEquals(Limit.TWO, this.measured(3, 13_000, 17_000, true, 2));
		assertEquals(Limit.REGRESSION, this.measured(4, 13_000, 17_001, true, 3));
	}

	@Test
	void regressionWithdrawsAndTheRetryStaysAtOneWorker() {
		this.calibrate(30_000, 50_000);
		assertEquals(Limit.ONE, this.measured(2, 30_000, 50_000, true, 1));
		assertEquals(Limit.TWO, this.measured(3, 30_000, 50_000, true, 2));
		assertEquals(Limit.REGRESSION, this.measured(4, 30_000, 55_001, true, 3));
		assertEquals(Limit.BACKOFF, this.measured(5, 30_000, 50_000, true, 4));
		assertEquals(Limit.BACKOFF, this.measured(8, 30_000, 50_000, false, 4));
		assertEquals(Limit.BACKOFF, this.measured(9, 30_000, 50_000, true, 5), "the previous trial is still draining");
		assertEquals(Limit.ONE, this.measured(10, 30_000, 50_000, false, 5));
		assertEquals(Limit.ONE, this.measured(11, 30_000, 50_000, true, 6));
		assertEquals(Limit.ONE, this.measured(12, 30_000, 50_000, true, 7));
	}

	@Test
	void periodicProbesUseTheMedianOfTheLastThreeIdleOffWindows() {
		this.calibrate(20_000, 30_000);
		this.refresh(46, 28_000, 38_000);
		this.refresh(93, 36_000, 46_000);
		this.refresh(140, 60_000, 70_000);
		assertEquals(Limit.ONE, this.measured(143, 37_800, 50_600, false, 1));
		assertEquals(Limit.TWO, this.measured(144, 37_800, 50_600, true, 2));
		assertEquals(Limit.REGRESSION, this.measured(145, 37_801, 50_600, true, 3));
	}

	@Test
	void heavyStutterStopsAnUncalibratedProbe() {
		assertEquals(Limit.STUTTER, this.measured(0, 50_000, 100_001, false, 0));
		assertEquals(Limit.BACKOFF, this.measured(1, 50_000, 100_000, false, 0));
		assertEquals(Limit.BACKOFF, this.measured(4, 50_000, 100_000, false, 0));
		assertEquals(Limit.PROBING, this.measured(5, 50_000, 100_000, false, 0));
		assertEquals(Limit.ONE, this.measured(6, 50_000, 100_000, false, 0));
	}

	@Test
	void emptyReportsCarryPauseAndBacklogAndCannotCalibrate() {
		assertEquals(Limit.PAUSED, this.empty(0, true, false, 0));
		assertEquals(Limit.BACKLOG, this.empty(1, false, true, 0));
		assertEquals(Limit.BACKLOG, this.empty(2, false, false, 0));
		assertEquals(Limit.PROBING, this.measured(3, 40_000, 50_000, false, 0));
		assertEquals(Limit.PROBING, this.empty(4, false, false, 0));
		assertEquals(Limit.ONE, this.measured(5, 40_000, 50_000, false, 0));
	}

	private void calibrate(int p95, int p99) {
		assertEquals(Limit.PROBING, this.measured(0, p95, p99, false, 0));
		assertEquals(Limit.ONE, this.measured(1, p95, p99, false, 0));
	}

	private void refresh(long second, int p95, int p99) {
		for (long elapsed = second - 44; elapsed < second; elapsed++) {
			assertEquals(Limit.ONE, this.measured(elapsed, 20_000, 30_000, false, 0));
		}
		assertEquals(Limit.PROBING, this.measured(second, 85_000, 95_000, false, 0));
		assertEquals(Limit.PROBING, this.measured(second + 1, 85_000, 95_000, false, 0));
		assertEquals(Limit.ONE, this.measured(second + 2, p95, p99, false, 0));
	}

	private Limit measured(long second, int p95, int p99, boolean idleActive, long cpuNanos) {
		long frameAt = second * SECOND;
		return this.probe.observe(frameAt, frameAt, p95, p99, 120, false, false, idleActive, cpuNanos);
	}

	private Limit empty(long second, boolean paused, boolean backlog, long cpuNanos) {
		long now = second * SECOND;
		return this.probe.observe(now, now, 0, 0, 0, paused, backlog, false, cpuNanos);
	}
}
