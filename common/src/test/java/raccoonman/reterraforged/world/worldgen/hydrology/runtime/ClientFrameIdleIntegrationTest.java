package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.BacklogKind;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

class ClientFrameIdleIntegrationTest {
	private static final long SECOND = 1_000_000_000L;

	@Test
	void integratedUsesTwoOnlyAfterMeasuredTrialsAndStillRequiresMSPT() {
		var frames = new ClientFrameTelemetry();
		var connection = new Object();
		try (var overlay = new SyntheticLandmasses().overlay(LocalSeaRules.PROVISIONAL, Exploration.inMemory(1).withWorkers(4, 4, 4))) {
			overlay.bindIdleFrameTelemetry(frames, true);
			long now = primed(overlay, 2) - 5 * SECOND;
			assertEquals(1, overlay.idleDecision(now + 5 * SECOND).workers());

			assertTrue(frames.accept(connection, true, timing(1, 40_000, 64_000, 0), now, false, 0));
			assertEquals(ClientFrameTelemetry.Headroom.PROBING, frames.headroom(now));
			assertTrue(frames.accept(connection, true, timing(2, 40_000, 64_000, 0), now + SECOND, false, 0));
			assertTrue(frames.accept(connection, true, timing(3, 40_000, 64_000, 0), now + 2 * SECOND, false, 0));
			assertTrue(frames.accept(connection, true, timing(4, 40_000, 64_000, 0), now + 3 * SECOND, false, 0));

			long afterBaseline = now + 5 * SECOND;
			assertEquals(1, overlay.idleDecision(afterBaseline).workers());
			assertTrue(frames.accept(connection, true, timing(5, 42_000, 70_400, 0), now + 4 * SECOND, true, 1));
			assertEquals(1, overlay.idleDecision(afterBaseline).workers());
			assertTrue(frames.accept(connection, true, timing(6, 42_000, 70_400, 0), afterBaseline, true, 2));
			assertEquals(Math.min(2, HydrologyWorkers.capacity()), overlay.idleDecision(afterBaseline).workers());

			long next = System.nanoTime();
			overlay.completedIdleTick(41, next, 45_000_000L, 50_000_000L, 2);
			var held = overlay.idleDecision(next);
			assertEquals(0, held.workers());
			assertEquals(IdleGenerationGate.Reason.TICK_HEADROOM, held.reason());
		}
	}

	@Test
	void missingReportsUseFallbackWhileStaleOrHeavyReportsHoldEitherServerMode() {
		for (boolean integrated : new boolean[] { true, false }) {
			int baseCap = integrated ? 2 : 4;
			int fallback = integrated ? 1 : Math.min(baseCap, HydrologyWorkers.capacity());
			var frames = new ClientFrameTelemetry();
			try (var overlay = new SyntheticLandmasses().overlay(LocalSeaRules.PROVISIONAL, Exploration.inMemory(1).withWorkers(4, 4, 4))) {
				overlay.bindIdleFrameTelemetry(frames, integrated);
				long now = primed(overlay, baseCap);
				assertEquals(fallback, overlay.idleDecision(now).workers());

				var connection = new Object();
				overlay.idleFrameTiming(connection, true, timing(1, 10_000, 20_000, 3_000), now);
				var stale = overlay.idleDecision(now + 1_000_000L);
				assertEquals(0, stale.workers());
				assertEquals(IdleGenerationGate.Reason.STALE_RENDER, stale.reason());
				overlay.idleFrameTiming(new Object(), true, timing(1, 10_000, 100_001, 0), now);
				var held = overlay.idleDecision(now + 1_000_000L);
				assertEquals(0, held.workers());
				assertEquals(IdleGenerationGate.Reason.RENDER_STUTTER, held.reason());
				frames.retain(candidate -> false, candidate -> false);
				assertEquals(fallback, overlay.idleDecision(now + 1_000_000L).workers());
			}
		}
	}

	private static long primed(LazyFluvialOverlay overlay, int workerCap) {
		long now = System.nanoTime();
		for (int tick = 1; tick <= 40; tick++) {
			overlay.completedIdleTick(tick, now - (40 - tick) * 15_000_000L, 8_000_000L, 50_000_000L, workerCap);
		}
		return now;
	}

	private static FrameTimingV2 timing(long sequence, int p95, int p99, int ageMillis) {
		return new FrameTimingV2(sequence, p95, p99, 120, ageMillis, 25_000, BacklogKind.NONE, 0, false);
	}
}
