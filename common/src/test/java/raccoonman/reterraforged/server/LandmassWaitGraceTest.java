package raccoonman.reterraforged.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * What the watchdog leaves out of a tick: the waits of that tick only, a running wait up to now, the tick before for a watchdog that
 * read the due time just before the server moved on, and never more than five minutes.
 */
class LandmassWaitGraceTest {
	static final long S = 1_000_000_000L;

	@Test
	void theWaitsOfATickCountForThatTickAloneAndARunningWaitCountsUpToNow() {
		LandmassWaitGrace grace = new LandmassWaitGrace();
		assertEquals(0L, grace.grace(100L, 50L * S), "nothing waited");
		grace.begin(100L, 10L * S);
		assertEquals(3L * S, grace.grace(100L, 13L * S), "a running wait");
		grace.begin(100L, 12L * S);
		assertEquals(4L * S, grace.grace(100L, 14L * S), "a second begin of the same wait moved its start");
		grace.end(15L * S);
		assertEquals(5L * S, grace.grace(100L, 40L * S), "a finished wait grew after its end");
		grace.end(41L * S);
		assertEquals(5L * S, grace.grace(100L, 42L * S), "an end without a wait counted");
		grace.begin(100L, 50L * S);
		grace.end(52L * S);
		assertEquals(7L * S, grace.grace(100L, 60L * S), "two waits of one tick add up");
		assertEquals(0L, grace.grace(99L, 60L * S), "another tick got this tick's waits");
	}

	@Test
	void theTickBeforeStillAnswersAndOlderTicksDoNot() {
		LandmassWaitGrace grace = new LandmassWaitGrace();
		grace.begin(100L, 0L);
		grace.end(8L * S);
		grace.begin(200L, 9L * S);
		assertEquals(8L * S, grace.grace(100L, 10L * S), "a watchdog that read the previous due time lost its grace");
		assertEquals(1L * S, grace.grace(200L, 10L * S));
		grace.end(10L * S);
		grace.begin(300L, 11L * S);
		assertEquals(0L, grace.grace(100L, 12L * S), "a tick two ticks back still answered");
		assertEquals(1L * S, grace.grace(200L, 12L * S));
		grace.end(12L * S);
		grace.begin(400L, 13L * S);
		grace.end(13L * S);
		assertEquals(1L * S, grace.grace(300L, 14L * S), "the tick before the current one");
		assertEquals(0L, grace.grace(200L, 14L * S));
	}

	@Test
	void atMostFiveMinutesOfATickAreLeftOut() {
		LandmassWaitGrace grace = new LandmassWaitGrace();
		grace.begin(7L, 0L);
		assertEquals(LandmassWaitGrace.MAX_NANOS, grace.grace(7L, 20L * 60L * S), "a wait without end counted for ever");
		grace.end(6L * 60L * S);
		assertEquals(LandmassWaitGrace.MAX_NANOS, grace.grace(7L, 7L * 60L * S));
		assertEquals(5L * 60L * S, LandmassWaitGrace.MAX_NANOS);
	}

	@Test
	void anIndirectChunkWaitNeedsActiveWorkInTheSameSessionAndTick() {
		LandmassWaitGrace grace = new LandmassWaitGrace();
		long step = LandmassWaitGrace.CHUNK_POLL_MILLIS * 1_000_000L;
		assertEquals(0L, grace.sampleChunkWait(7, 0, false, () -> true));
		assertEquals(0L, grace.sampleChunkWait(7, step, false, () -> true), "no active RTF work qualifies for credit");
		assertEquals(0L, grace.sampleChunkWait(7, 2 * step, true, () -> false), "a live solve alone does not qualify");
		assertEquals(0L, grace.sampleChunkWait(7, 3 * step, true, () -> true), "a single observation is not an interval");
		assertEquals(step, grace.sampleChunkWait(7, 4 * step, true, () -> true));
		assertEquals(step, grace.sampleChunkWait(7, 5 * step, false, () -> true), "an interval cannot continue after work ends");
		assertEquals(step, grace.sampleChunkWait(7, 6 * step, true, () -> true));
		assertEquals(step, grace.sampleChunkWait(7, 10 * step, true, () -> true), "a missed poll is not a continuous observation");
		assertEquals(0L, grace.sampleChunkWait(8, 11 * step, true, () -> true), "the next tick earns its own intervals");
		assertEquals(0L, new LandmassWaitGrace().sampleChunkWait(8, 11 * step, false, () -> true), "a different save has no credit");
	}

	@Test
	void directAndIndirectWaitsShareTheFiveMinuteLimitAndDoNotOverlap() {
		LandmassWaitGrace grace = new LandmassWaitGrace();
		long step = LandmassWaitGrace.CHUNK_POLL_MILLIS * 1_000_000L;
		grace.sampleChunkWait(1, 0, true, () -> true);
		grace.begin(1, step / 2);
		assertEquals(step, grace.sampleChunkWait(1, step, true, () -> true));
		grace.end(step);
		assertEquals(2 * step, grace.sampleChunkWait(1, 2 * step, true, () -> true));
		long actual = 0;
		for (long now = 3 * step; now <= 2 * LandmassWaitGrace.MAX_NANOS; now += step) {
			actual = grace.sampleChunkWait(1, now, true, () -> true);
		}
		assertEquals(LandmassWaitGrace.MAX_NANOS, actual);
	}

	@Test
	void theFirstSaveOfATickIsReportedOnce() {
		LandmassWaitGrace grace = new LandmassWaitGrace();
		assertTrue(grace.firstSave(5L));
		assertFalse(grace.firstSave(5L));
		assertTrue(grace.firstSave(6L));
		assertFalse(grace.firstSave(6L));
	}
}
