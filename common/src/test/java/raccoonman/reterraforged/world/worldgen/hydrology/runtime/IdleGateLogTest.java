package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.BacklogKind;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.ClientFrameTelemetry.FrameDiagnostics;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.ClientFrameTelemetry.Headroom;

class IdleGateLogTest {
	private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

	@Test
	void aDisabledLogDoesNotReadAndAnEnabledLogReadsOncePerSecond() {
		IdleGateLog.log(null, 0, () -> fail("A disabled log sampled the gate"));
		var published = new ArrayList<IdleGateLog.Sample>();
		var log = new IdleGateLog(published::add);
		var first = new IdleGateLog.Sample(FrameDiagnostics.MISSING, 1, 2, IdleGenerationGate.Reason.ELIGIBLE);
		var next = new IdleGateLog.Sample(FrameDiagnostics.MISSING, 0, 2, IdleGenerationGate.Reason.GAME_PAUSE);
		IdleGateLog.log(log, 0, () -> first);
		IdleGateLog.log(log, SECOND - 1, () -> fail("The idle gate was sampled again inside the same second"));
		IdleGateLog.log(log, SECOND, () -> next);
		assertEquals(List.of(first, next), published);
	}

	@Test
	void frameSnapshotSeparatesTheIdleOffBaselineFromCurrentFramesAndDropsExpiredEvidence() {
		var frames = new ClientFrameTelemetry(true);
		var connection = new Object();
		assertTrue(frames.accept(connection, true, report(1, 40_000, 70_000), 0, false, 0));
		assertTrue(frames.accept(connection, true, report(2, 40_000, 70_000), SECOND, false, 0));
		assertTrue(frames.accept(connection, true, report(3, 41_000, 72_000), 2 * SECOND, true, 1));
		assertEquals(new FrameDiagnostics(40_000, 70_000, 41_000, 72_000, Headroom.ONE), frames.frameDiagnostics(2 * SECOND));
		assertEquals(new FrameDiagnostics(40_000, 70_000, -1, -1, Headroom.STALE), frames.frameDiagnostics(5 * SECOND + 1));
		frames.retain(ignored -> false, ignored -> false);
		assertEquals(FrameDiagnostics.MISSING, frames.frameDiagnostics(5 * SECOND + 1));
	}

	private static FrameTimingV2 report(long seq, int p95, int p99) {
		return new FrameTimingV2(seq, p95, p99, 60, 0, 25_000, BacklogKind.NONE, 0, false);
	}
}
