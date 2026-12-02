package raccoonman.reterraforged.client.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.BacklogKind;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;

// frame_timing_v2 from the client: percentiles of the frames since the last report, one report every 1.1 s on the connection
// that takes it, a fresh sequence per connection, and a target from the frame rate the client is held to.
class FrameTimingReporterTest {
	private static final long MS = 1_000_000L;

	@Test
	void theSamplerTakesNearestRankPercentilesOfTheFramesSinceTheLastReport() {
		FrameSampler sampler = new FrameSampler();
		long now = 0;
		sampler.frameStarted(now);
		// 100 frames: 98 at 10 ms, one at 30 ms, one at 50 ms.
		for (int i = 0; i < 100; i++) {
			now += i == 50 ? 30 * MS : i == 80 ? 50 * MS : 10 * MS;
			sampler.frameStarted(now);
		}
		FrameSampler.Window window = sampler.drain(now + 5 * MS);
		assertEquals(100, window.sampleCount());
		assertEquals(10_000, window.p95Micros(), "the 95th of 100 frames is still a 10 ms one");
		assertEquals(30_000, window.p99Micros(), "the 99th of 100 frames is the second slowest");
		assertEquals(5, window.sampleAgeMillis(), "the newest sample is 5 ms old");
		assertEquals(new FrameSampler.Window(0, 0, 0, 5), sampler.drain(now + 5 * MS), "a report starts a new window");
		sampler.frameStarted(now + 20 * MS);
		assertEquals(1, sampler.drain(now + 20 * MS).sampleCount(), "the next frame measures from the last start, not from the report");
	}

	@Test
	void theSamplerKeepsTheNewestFramesWhenAWindowOverflows() {
		FrameSampler sampler = new FrameSampler();
		long now = 0;
		sampler.frameStarted(now);
		for (int i = 0; i < FrameSampler.MAX_SAMPLES; i++) {
			now += 100 * MS;
			sampler.frameStarted(now);
		}
		for (int i = 0; i < FrameSampler.MAX_SAMPLES; i++) {
			now += MS;
			sampler.frameStarted(now);
		}
		FrameSampler.Window window = sampler.drain(now);
		assertEquals(FrameSampler.MAX_SAMPLES, window.sampleCount());
		assertEquals(1_000, window.p99Micros(), "the slow frames of the overwritten half are gone");
		new FrameTimingV2(1, window.p95Micros(), window.p99Micros(), window.sampleCount(), window.sampleAgeMillis(), 16_700, BacklogKind.NONE, 0, false);
	}

	@Test
	void reportsGoOutEveryIntervalOnTheConnectionThatTakesThem() {
		Link link = new Link();
		FrameTimingReporter reporter = new FrameTimingReporter(link, game(120, false));
		long now = 0;
		for (int i = 0; i < 400; i++) {
			link.clock = now;
			reporter.frame(now);
			now += 10 * MS;
		}
		// 4 s of frames: reports at 1.1, 2.2 and 3.3 s.
		assertEquals(3, link.sent.size());
		for (int i = 0; i < link.sent.size(); i++) {
			FrameTimingV2 report = link.sent.get(i);
			assertEquals(i + 1, report.sequence(), "the sequence starts at one and counts up");
			assertEquals(10_000, report.p95Micros());
			assertTrue(report.sampleCount() >= 109 && report.sampleCount() <= 111, "about 1.1 s of 10 ms frames: " + report.sampleCount());
			assertEquals(16_700, report.targetMicros(), "1.5 times 1/120 s is below the floor of 16.7 ms");
			assertEquals(BacklogKind.NONE, report.backlogKind());
		}
		assertTrue(link.gaps().stream().allMatch(gap -> gap >= FrameTimingReporter.INTERVAL_NANOS),
			"the server drops a report less than a second after the last: " + link.gaps());
	}

	@Test
	void aNewConnectionStartsTheSequenceAndTheWindowAgain() {
		Link link = new Link();
		FrameTimingReporter reporter = new FrameTimingReporter(link, game(0, false));
		long now = 0;
		for (int i = 0; i < 120; i++, now += 10 * MS) reporter.frame(now);
		assertEquals(1, link.sent.size());
		// Back on the title screen: frames go on without a connection, then the world loads for half a second.
		link.connection = null;
		for (int i = 0; i < 50; i++, now += 10 * MS) reporter.frame(now);
		now += 500 * MS;
		link.connection = new Object();
		for (int i = 0; i < 120; i++, now += 10 * MS) reporter.frame(now);
		assertEquals(2, link.sent.size());
		FrameTimingV2 fresh = link.sent.getLast();
		assertEquals(1, fresh.sequence(), "the new connection's first report");
		assertEquals(10_000, fresh.p99Micros(), "the loading half second before the connection is no frame of it");
	}

	@Test
	void nothingGoesOutWhereTheServerDoesNotListenOrOutsideAWorld() {
		Link link = new Link();
		link.accepts = false;
		FrameTimingReporter reporter = new FrameTimingReporter(link, game(60, true));
		long now = 0;
		for (int i = 0; i < 300; i++, now += 10 * MS) reporter.frame(now);
		assertEquals(0, link.sent.size(), "an older server does not take the report");
		link.accepts = true;
		for (int i = 0; i < 120; i++, now += 10 * MS) reporter.frame(now);
		assertEquals(1, link.sent.size());
		assertTrue(link.sent.getFirst().sampleCount() <= 111, "a report the server could not take is not carried over");
		assertEquals(25_000, link.sent.getFirst().targetMicros(), "1.5 times 1/60 s");
		assertTrue(link.sent.getFirst().paused());
		link.connection = null;
		for (int i = 0; i < 300; i++, now += 10 * MS) reporter.frame(now);
		assertEquals(1, link.sent.size(), "no report outside a world");
	}

	@Test
	void theCapIsTheLimitOrTheDisplayUnderVsync() {
		assertEquals(120, FrameTimingReporter.frameCap(120, false, 144));
		assertEquals(0, FrameTimingReporter.frameCap(260, false, 144), "260 is the limit slider's unlimited");
		assertEquals(144, FrameTimingReporter.frameCap(260, true, 144));
		assertEquals(60, FrameTimingReporter.frameCap(60, true, 144));
		assertEquals(90, FrameTimingReporter.frameCap(120, true, 90));
		assertEquals(16_700, FrameTimingV2.defaultFrameTargetMicros(0), "no cap: the floor");
		assertEquals(33_300, FrameTimingV2.defaultFrameTargetMicros(30), "30 fps: the ceiling");
	}

	private static FrameTimingReporter.Game game(int cap, boolean paused) {
		return new FrameTimingReporter.Game() {
			@Override
			public int frameCap() {
				return cap;
			}

			@Override
			public boolean paused() {
				return paused;
			}
		};
	}

	private static final class Link implements FrameTimingReporter.Link {
		Object connection = new Object();
		boolean accepts = true;
		final List<FrameTimingV2> sent = new ArrayList<>();
		final List<Long> at = new ArrayList<>();
		long clock;

		@Override
		public Object connection() {
			return this.connection;
		}

		@Override
		public boolean accepts() {
			return this.accepts;
		}

		@Override
		public void send(FrameTimingV2 report) {
			this.sent.add(report);
			this.at.add(this.clock);
		}

		List<Long> gaps() {
			List<Long> gaps = new ArrayList<>();
			for (int i = 1; i < this.at.size(); i++) gaps.add(this.at.get(i) - this.at.get(i - 1));
			return gaps;
		}
	}
}
