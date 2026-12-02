package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.BacklogKind;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.ClientFrameTelemetry.Headroom;

class ClientFrameTelemetryTest {
	private static final long SECOND = 1_000_000_000L;
	private static final int TARGET = 25_000;
	private final ClientFrameTelemetry telemetry = new ClientFrameTelemetry();
	private final Object connection = new Object();

	@Test
	void holdsOnSlowP99WithHealthyP95() {
		assertTrue(this.accept(this.connection, true, timing(1, TARGET - 1, 100_001), 0));
		assertEquals(Headroom.STUTTER, this.telemetry.headroom(0));
	}

	@Test
	void stableFramesSlowerThanTheNominalTargetCalibrateForOneWorker() {
		assertTrue(this.accept(this.connection, true, timing(1, 41_000, 68_000), 0));
		assertEquals(Headroom.PROBING, this.telemetry.headroom(0));
		for (int report = 2; report <= 4; report++) {
			assertTrue(this.accept(this.connection, true, timing(report, 41_000, 68_000), (report - 1) * SECOND));
		}
		assertEquals(Headroom.ONE, this.telemetry.headroom(3 * SECOND));
	}

	@Test
	void expiresUsingPayloadAgeAndElapsedWithoutResettingReplayProtection() {
		FrameTimingV2 sample = new FrameTimingV2(4, TARGET, TARGET, 12, 2_500, TARGET, BacklogKind.NONE, 0, false);
		assertTrue(this.accept(this.connection, true, sample, 0));
		assertEquals(Headroom.PROBING, this.telemetry.headroom(SECOND / 2));
		assertEquals(Headroom.STALE, this.telemetry.headroom(SECOND / 2 + 1));
		assertFalse(this.accept(this.connection, true, sample, 5 * SECOND));
		assertFalse(this.accept(this.connection, true, timing(3, TARGET, TARGET), 5 * SECOND));
		assertTrue(this.accept(this.connection, true, timing(5, TARGET, TARGET), 5 * SECOND));
		assertEquals(Headroom.PROBING, this.telemetry.headroom(5 * SECOND));
	}

	@Test
	void limitsEachConnectionToOneAcceptedReportPerSecond() {
		assertTrue(this.accept(this.connection, true, timing(1, TARGET, TARGET), 0));
		FrameTimingV2 pressure = timing(2, TARGET, 100_001);
		assertFalse(this.accept(this.connection, true, pressure, SECOND - 1));
		assertEquals(Headroom.PROBING, this.telemetry.headroom(SECOND - 1));
		assertTrue(this.accept(this.connection, true, pressure, SECOND));
		assertEquals(Headroom.STUTTER, this.telemetry.headroom(SECOND));
	}

	@Test
	void zeroSamplesNeverEstablishHeadroomButFreshPauseAndBacklogFlagsHold() {
		assertTrue(this.accept(this.connection, true, signal(1, BacklogKind.NONE, 0, false, 0), 0));
		assertEquals(Headroom.UNOBSERVED, this.telemetry.headroom(0));
		assertTrue(this.accept(this.connection, true, signal(2, BacklogKind.FLAG, 1, false, 0), SECOND));
		assertEquals(Headroom.BACKLOG, this.telemetry.headroom(SECOND));
		assertTrue(this.accept(this.connection, true, signal(3, BacklogKind.FLAG, 0, false, 0), 2 * SECOND));
		assertEquals(Headroom.UNOBSERVED, this.telemetry.headroom(2 * SECOND));
		assertTrue(this.accept(this.connection, true, signal(4, BacklogKind.NONE, 0, true, 0), 3 * SECOND));
		assertEquals(Headroom.PAUSED, this.telemetry.headroom(6 * SECOND));
		assertEquals(Headroom.UNOBSERVED, this.telemetry.headroom(6 * SECOND + 1));
		assertTrue(this.accept(this.connection, true, signal(5, BacklogKind.FLAG, 1, true, 3_001), 7 * SECOND));
		assertEquals(Headroom.UNOBSERVED, this.telemetry.headroom(7 * SECOND));
	}

	@Test
	void backlogCountRequiresGrowthAgainstThePreviousFreshCount() {
		assertTrue(this.accept(this.connection, true, signal(1, BacklogKind.COUNT, 12, false, 0), 0));
		assertEquals(Headroom.UNOBSERVED, this.telemetry.headroom(0));
		assertTrue(this.accept(this.connection, true, signal(2, BacklogKind.COUNT, 13, false, 0), SECOND));
		assertEquals(Headroom.BACKLOG, this.telemetry.headroom(SECOND));
		assertTrue(this.accept(this.connection, true, signal(3, BacklogKind.COUNT, 13, false, 0), 2 * SECOND));
		assertEquals(Headroom.UNOBSERVED, this.telemetry.headroom(2 * SECOND));
		assertTrue(this.accept(this.connection, true, signal(4, BacklogKind.COUNT, 11, false, 2_500), 3 * SECOND));
		assertEquals(Headroom.UNOBSERVED, this.telemetry.headroom(3 * SECOND));
		assertTrue(this.accept(this.connection, true, signal(5, BacklogKind.COUNT, 14, false, 0), 4 * SECOND));
		assertEquals(Headroom.UNOBSERVED, this.telemetry.headroom(4 * SECOND));
		assertTrue(this.accept(this.connection, true, signal(6, BacklogKind.NONE, 0, false, 0), 5 * SECOND));
		assertTrue(this.accept(this.connection, true, signal(7, BacklogKind.COUNT, 15, false, 0), 6 * SECOND));
		assertEquals(Headroom.UNOBSERVED, this.telemetry.headroom(6 * SECOND));
	}

	@Test
	void onlyCurrentDedicatedOperatorsAndTheLocalIntegratedOwnerMayReport() {
		assertTrue(ClientFrameTelemetry.allowsSender(true, true, false, false, true));
		assertFalse(ClientFrameTelemetry.allowsSender(true, false, false, false, true));
		assertFalse(ClientFrameTelemetry.allowsSender(true, true, true, true, false));
		assertTrue(ClientFrameTelemetry.allowsSender(false, true, true, true, false));
		assertFalse(ClientFrameTelemetry.allowsSender(false, false, true, true, true));
		assertFalse(ClientFrameTelemetry.allowsSender(false, true, false, true, true));
		assertFalse(ClientFrameTelemetry.allowsSender(false, true, true, false, true));
		assertFalse(this.accept(this.connection, false, timing(5, TARGET, 100_001), 0));
		assertEquals(Headroom.UNOBSERVED, this.telemetry.headroom(0));
		assertTrue(this.accept(this.connection, true, timing(1, TARGET, TARGET), 0));
		assertEquals(Headroom.PROBING, this.telemetry.headroom(0));
	}

	@Test
	void dedicatedPeersVetoIndependentlyAndFallBackToFreshAuthorizedReports() {
		Connection first = new Connection(1);
		Connection second = new Connection(1);
		assertEquals(first, second);
		assertTrue(this.accept(first, true, signal(1, BacklogKind.FLAG, 1, false, 0), 0));
		assertTrue(this.accept(second, true, timing(1, TARGET, TARGET), SECOND / 2));
		assertEquals(Headroom.BACKLOG, this.telemetry.headroom(SECOND / 2));
		assertEquals(Headroom.PROBING, this.telemetry.headroom(3 * SECOND + 1));
		assertEquals(Headroom.STALE, this.telemetry.headroom(4 * SECOND));
		this.telemetry.retain(candidate -> true, candidate -> candidate == first);
		assertTrue(this.accept(first, true, signal(2, BacklogKind.COUNT, 12, false, 0), 4 * SECOND));
		assertTrue(this.accept(second, true, signal(2, BacklogKind.COUNT, 13, false, 0), 4 * SECOND));
		assertEquals(Headroom.UNOBSERVED, this.telemetry.headroom(4 * SECOND));
	}

	@Test
	void revocationClearsPressureAndOnlyDisconnectClearsTheReplayBoundary() {
		Object other = new Object();
		assertTrue(this.accept(this.connection, true, timing(5, TARGET, 100_001), 0));
		assertTrue(this.accept(other, true, timing(1, TARGET, TARGET), 0));
		this.telemetry.retain(candidate -> candidate == other);
		assertEquals(Headroom.PROBING, this.telemetry.headroom(0));
		this.telemetry.retain(candidate -> true);
		assertEquals(Headroom.PROBING, this.telemetry.headroom(SECOND));
		assertFalse(this.accept(this.connection, true, timing(5, TARGET, 100_001), SECOND));
		assertTrue(this.accept(this.connection, true, timing(6, TARGET, 100_001), SECOND));
		assertEquals(Headroom.STUTTER, this.telemetry.headroom(SECOND));
		this.telemetry.retain(candidate -> true, candidate -> candidate == other);
		assertEquals(Headroom.PROBING, this.telemetry.headroom(SECOND));
		assertTrue(this.accept(this.connection, true, timing(1, TARGET, 100_001), SECOND));
		assertEquals(Headroom.STUTTER, this.telemetry.headroom(SECOND));
	}

	private boolean accept(Object sender, boolean authorized, FrameTimingV2 report, long now) {
		return this.telemetry.accept(sender, authorized, report, now, false, 0L);
	}

	private static FrameTimingV2 timing(long sequence, int p95, int p99) {
		return new FrameTimingV2(sequence, p95, p99, 12, 0, TARGET, BacklogKind.NONE, 0, false);
	}

	private static FrameTimingV2 signal(long sequence, BacklogKind backlog, int value, boolean paused, int ageMillis) {
		return new FrameTimingV2(sequence, 0, 0, 0, ageMillis, TARGET, backlog, value, paused);
	}

	private record Connection(int key) {
	}
}
