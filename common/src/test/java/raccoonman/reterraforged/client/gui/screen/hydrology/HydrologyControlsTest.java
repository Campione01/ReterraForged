package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;

/** The controls in flight and the line that answers them. */
class HydrologyControlsTest {
	private final AtomicLong ids = new AtomicLong(40);
	private final HydrologyControls controls = new HydrologyControls(this.ids::incrementAndGet);

	// A line about a request reads as its outcome: the body's key, and where the request was asked for followed by the body's
	// arguments. Other messages read as they are.
	static String key(Component message) {
		TranslatableContents contents = (TranslatableContents) message.getContents();
		if (contents.getKey().equals(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_LINE)) {
			return ((TranslatableContents) ((Component) contents.getArgs()[1]).getContents()).getKey();
		}
		return contents.getKey();
	}

	private static HydrologyUpdate.ControlResult result(long id, Result code, int affected) {
		return new HydrologyUpdate.ControlResult(id, code, null, affected);
	}

	@Test
	void eachRequestTakesTheNextConnectionIdAndTheGivenSession() {
		HydrologyControlRequest first = this.controls.send(41, new HydrologyControlRequest.SetPaused(true), 0);
		HydrologyControlRequest second = this.controls.send(41, new HydrologyControlRequest.SetStartAhead(512), 0);
		assertEquals(41, first.requestId());
		assertEquals(42, second.requestId());
		assertEquals(41, second.sessionId());
	}

	@Test
	void aControlWaitsForItsOwnAnswerOnly() {
		HydrologyControlRequest sent = this.controls.send(41, new HydrologyControlRequest.SetPaused(true), 0);
		assertTrue(this.controls.waiting(HydrologyControlRequest.SetPaused.class));
		assertFalse(this.controls.waiting(HydrologyControlRequest.SetWorkers.class));
		assertFalse(this.controls.accept(result(sent.requestId() + 100, Result.APPLIED, 0), 41, 5), "another screen's answer");
		assertTrue(this.controls.waiting(HydrologyControlRequest.SetPaused.class));
		assertNull(this.controls.feedback());
		assertTrue(this.controls.accept(result(sent.requestId(), Result.DENIED, 0), 41, 5));
		assertFalse(this.controls.waiting(HydrologyControlRequest.SetPaused.class));
		assertEquals(HydrologyControls.Tone.REFUSED, this.controls.feedback().tone());
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_PREFIX + "DENIED", key(this.controls.feedback().message()));
		assertFalse(this.controls.accept(result(sent.requestId(), Result.APPLIED, 0), 41, 6), "an answer counts once");
	}

	@Test
	void anUnansweredControlTimesOutWithItsOwnLine() {
		this.controls.send(41, new HydrologyControlRequest.SetPaused(true), 1_000);
		this.controls.tick(1_000 + HydrologyControls.ANSWER_TIMEOUT_MILLIS - 1);
		assertTrue(this.controls.waiting(HydrologyControlRequest.SetPaused.class));
		assertNull(this.controls.feedback());
		this.controls.tick(1_000 + HydrologyControls.ANSWER_TIMEOUT_MILLIS);
		assertFalse(this.controls.waiting(HydrologyControlRequest.SetPaused.class), "given up after the timeout");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_NO_ANSWER, key(this.controls.feedback().message()));
		assertEquals(HydrologyControls.Tone.REFUSED, this.controls.feedback().tone());
	}

	@Test
	void theLastAnswerFadesAfterItsTime() {
		HydrologyControlRequest sent = this.controls.send(41, new HydrologyControlRequest.SetPaused(true), 0);
		this.controls.accept(result(sent.requestId(), Result.APPLIED, 0), 41, 2_000);
		this.controls.tick(2_000 + HydrologyControls.FEEDBACK_MILLIS - 1);
		assertNotNull(this.controls.feedback());
		this.controls.tick(2_000 + HydrologyControls.FEEDBACK_MILLIS);
		assertNull(this.controls.feedback());
	}

	@Test
	void clearingForgetsWhatWasInFlight() {
		HydrologyControlRequest sent = this.controls.send(41, new HydrologyControlRequest.SetPaused(true), 0);
		this.controls.clear();
		assertFalse(this.controls.waiting(HydrologyControlRequest.SetPaused.class));
		assertFalse(this.controls.accept(result(sent.requestId(), Result.APPLIED, 0), 41, 1));
	}

	@Test
	void countsAreNamedWhenTheyAddSomething() {
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_QUEUED_COUNT, key(HydrologyControls.message(result(1, Result.QUEUED, 3))));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_PREFIX + "QUEUED", key(HydrologyControls.message(result(1, Result.QUEUED, 1))));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_CANCELLED_RUNNING, key(HydrologyControls.message(result(1, Result.CANCELLED, 1))));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_PREFIX + "CANCELLED", key(HydrologyControls.message(result(1, Result.CANCELLED, 0))));
		Object[] args = ((TranslatableContents) HydrologyControls.message(result(1, Result.QUEUED, 3)).getContents()).getArgs();
		assertEquals(List.of(3), List.of(args));
	}

	@Test
	void everyResultHasItsTone() {
		for (Result code : Result.values()) {
			HydrologyControls.Tone expected = switch (code) {
				case APPLIED, QUEUED, CANCELLED, ALREADY_COMMITTED -> HydrologyControls.Tone.DONE;
				case ALREADY_QUEUED, RETRY_PENDING, NOT_FOUND -> HydrologyControls.Tone.NOTE;
				default -> HydrologyControls.Tone.REFUSED;
			};
			assertEquals(expected, HydrologyControls.tone(code), code.name());
		}
	}

	private static final HydrologyControlRequest.RequestKey AT = new HydrologyControlRequest.RequestKey(100, -200, 0);

	static Object[] args(Component message) {
		TranslatableContents contents = (TranslatableContents) message.getContents();
		if (contents.getKey().equals(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_LINE)) {
			Object[] body = ((TranslatableContents) ((Component) contents.getArgs()[1]).getContents()).getArgs();
			Object[] all = new Object[body.length + 1];
			all[0] = contents.getArgs()[0];
			System.arraycopy(body, 0, all, 1, body.length);
			return all;
		}
		return contents.getArgs();
	}

	private long queue(HydrologyControlRequest.RequestKey at, long now) {
		HydrologyControlRequest sent = this.controls.send(41, new HydrologyControlRequest.Pregenerate(at), now);
		assertTrue(this.controls.accept(result(sent.requestId(), Result.QUEUED, 0), 41, now + 1));
		return sent.requestId();
	}

	// REPORT-3: after QUEUED the same id answers again when the request ends, outside the answer timeout.
	@Test
	void aQueuedPregenerationKeepsItsIdForItsFinalAnswer() {
		long id = this.queue(AT, 0);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_PREFIX + "QUEUED", key(this.controls.feedback().message()));
		assertFalse(this.controls.waiting(HydrologyControlRequest.Pregenerate.class), "Queue is free again once the server queued it");
		this.controls.tick(HydrologyControls.ANSWER_TIMEOUT_MILLIS * 6);
		assertNull(this.controls.feedback(), "a queued request is not an unanswered one");
		assertTrue(this.controls.accept(result(id, Result.APPLIED, 3), 41, 60_000), "the final answer under the queued id");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_READY, key(this.controls.feedback().message()));
		assertEquals(List.of(HydrologyText.request(AT), 3), List.of(args(this.controls.feedback().message())));
		assertEquals(HydrologyControls.Tone.DONE, this.controls.feedback().tone());
		assertFalse(this.controls.accept(result(id, Result.APPLIED, 3), 41, 60_001), "a request ends once");
	}

	// The end of a queued request arrives unasked, so its line stays longer than a direct answer's.
	@Test
	void anOutcomeStaysLongerThanAnAnswer() {
		long id = this.queue(AT, 0);
		this.controls.accept(result(id, Result.APPLIED, 2), 41, 1_000);
		this.controls.tick(1_000 + HydrologyControls.FEEDBACK_MILLIS);
		assertNotNull(this.controls.feedback(), "still shown after an answer's time");
		this.controls.tick(1_000 + HydrologyControls.OUTCOME_MILLIS - 1);
		assertNotNull(this.controls.feedback());
		this.controls.tick(1_000 + HydrologyControls.OUTCOME_MILLIS);
		assertNull(this.controls.feedback(), "and fades after its own time");
	}

	@Test
	void everyOutcomeNamesTheRequestAndWhatItLeft() {
		record Case(Result code, int affected, String key, HydrologyControls.Tone tone) {
		}
		for (Case c : List.of(
			new Case(Result.NO_OWNED_LAND, 0, RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_NO_LAND, HydrologyControls.Tone.NOTE),
			new Case(Result.APPLIED, 1, RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_READY_ONE, HydrologyControls.Tone.DONE),
			new Case(Result.APPLIED, 4, RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_READY, HydrologyControls.Tone.DONE),
			new Case(Result.ALREADY_COMMITTED, 1, RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_ALREADY_ONE, HydrologyControls.Tone.DONE),
			new Case(Result.ALREADY_COMMITTED, 2, RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_ALREADY, HydrologyControls.Tone.DONE),
			new Case(Result.UNAVAILABLE, 0, RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_REFUSED, HydrologyControls.Tone.REFUSED),
			new Case(Result.UNAVAILABLE, 2, RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_REFUSED_SOME, HydrologyControls.Tone.REFUSED),
			new Case(Result.CANCELLED, 0, RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_CANCELLED, HydrologyControls.Tone.DONE),
			new Case(Result.CANCELLED, 2, RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_CANCELLED_RUNNING, HydrologyControls.Tone.DONE))) {
			long id = this.queue(AT, 0);
			assertTrue(this.controls.accept(result(id, c.code(), c.affected()), 41, 5), c.toString());
			Component message = this.controls.feedback().message();
			assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_LINE, ((TranslatableContents) message.getContents()).getKey(),
				c + ": where, then what became of it");
			assertEquals(c.key(), key(message), c.toString());
			assertEquals(HydrologyText.request(AT), args(message)[0], c + ": the line names the request");
			if (args(message).length > 1) {
				assertEquals(c.affected(), args(message)[1], c + ": the count is the server's");
			}
			assertEquals(c.tone(), this.controls.feedback().tone(), c.toString());
			assertEquals(List.of(), this.controls.rows(List.of()), c + ": the request's row retires");
		}
	}

	@Test
	void aRetryTheServerKeepsLeavesTheRequestPending() {
		long id = this.queue(AT, 0);
		for (Result code : List.of(Result.RETRY_PENDING, Result.PERSISTENCE_FAILED)) {
			assertTrue(this.controls.accept(result(id, code, 0), 41, 5), code.name());
			assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_STILL_PENDING, key(this.controls.feedback().message()), code.name());
			assertEquals(HydrologyControls.Tone.NOTE, this.controls.feedback().tone(), code.name());
			assertEquals(1, this.controls.rows(List.of()).size(), code + ": still listed");
		}
		assertTrue(this.controls.accept(result(id, Result.NO_OWNED_LAND, 0), 41, 6), "the final answer still arrives");
	}

	@Test
	void aLocalRowStandsInUntilTheServerListsTheRequest() {
		HydrologyControlRequest sent = this.controls.send(41, new HydrologyControlRequest.Pregenerate(AT, HydrologySnapshot.FastMode.FAST), 0);
		assertEquals(List.of(), this.controls.rows(List.of()), "nothing to show before the server queued it");
		int before = this.controls.version();
		this.controls.accept(result(sent.requestId(), Result.QUEUED, 0), 41, 1);
		assertTrue(this.controls.version() != before, "the list is shown again");
		var local = new HydrologySnapshot.Pending(AT, HydrologySnapshot.RequestState.QUEUED, HydrologySnapshot.Reason.NONE, 0, 0, HydrologySnapshot.FastMode.FAST);
		assertEquals(List.of(local), this.controls.rows(List.of()), "a request that ends within a tick still has its row, with the mode it was asked for with");
		var server = new HydrologySnapshot.Pending(AT, HydrologySnapshot.RequestState.ACTIVE, HydrologySnapshot.Reason.NONE, 3, 1);
		var other = new HydrologySnapshot.Pending(new HydrologyControlRequest.RequestKey(0, 0, 64), HydrologySnapshot.RequestState.QUEUED,
			HydrologySnapshot.Reason.NONE, 0, 0);
		assertEquals(List.of(server, other), this.controls.rows(List.of(server, other)), "the server's row stands for the same key");
		this.controls.accept(result(sent.requestId(), Result.APPLIED, 3), 41, 2);
		assertEquals(List.of(other), this.controls.rows(List.of(other)));
	}

	@Test
	void anAcceptedRetryTakesOverTheFinalAnswer() {
		long first = this.queue(AT, 0);
		long retry = this.queue(AT, 10);
		assertEquals(1, this.controls.rows(List.of()).size(), "one request, one row");
		HydrologyControlRequest duplicate = this.controls.send(41, new HydrologyControlRequest.Pregenerate(AT), 20);
		assertTrue(this.controls.accept(result(duplicate.requestId(), Result.ALREADY_QUEUED, 0), 41, 21));
		assertFalse(this.controls.accept(result(first, Result.APPLIED, 1), 41, 30), "the retry carries the final answer now");
		assertTrue(this.controls.accept(result(retry, Result.APPLIED, 1), 41, 31), "a duplicate left the retry active");
	}

	// The server answers a cancel under both ids, in either order: the line names the request either way, and its row retires.
	@Test
	void cancellingNamesTheRequestWhicheverAnswerComesFirst() {
		for (boolean cancelFirst : new boolean[] { true, false }) {
			long id = this.queue(AT, 0);
			HydrologyControlRequest cancel = this.controls.send(41, new HydrologyControlRequest.Cancel(AT), 10);
			var first = result(cancelFirst ? cancel.requestId() : id, Result.CANCELLED, 2);
			var second = result(cancelFirst ? id : cancel.requestId(), Result.CANCELLED, 2);
			this.controls.accept(first, 41, 11);
			assertEquals(List.of(), this.controls.rows(List.of()), "cancel first " + cancelFirst + ": the row retires");
			this.controls.accept(second, 41, 12);
			Component message = this.controls.feedback().message();
			assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_CANCELLED_RUNNING, key(message), "cancel first " + cancelFirst + ": the line names the request");
			assertEquals(List.of(HydrologyText.request(AT), 2), List.of(args(message)));
			assertFalse(this.controls.waiting(HydrologyControlRequest.Cancel.class));
		}
	}

	@Test
	void anEndedSessionForgetsWhatItQueued() {
		long id = this.queue(AT, 0);
		assertFalse(this.controls.accept(result(id, Result.APPLIED, 1), 42, 5), "another session's answer");
		assertEquals(List.of(), this.controls.rows(List.of()));
		long again = this.queue(AT, 10);
		this.controls.clear();
		assertEquals(List.of(), this.controls.rows(List.of()));
		assertFalse(this.controls.accept(result(again, Result.APPLIED, 1), 41, 11));
	}

	// A snapshot older than the answer still shows the old quality; the next change goes on from the applied one.
	@Test
	void anAppliedQualityStandsInForTheSnapshotUntilItCatchesUpOrTheHoldRunsOut() {
		assertEquals(HydrologySnapshot.Quality.PRESET, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.PRESET, 0), "nothing applied");
		HydrologyControlRequest sent = this.controls.send(41, new HydrologyControlRequest.SetQuality(HydrologySnapshot.Quality.DRAFT), 100);
		assertEquals(HydrologySnapshot.Quality.PRESET, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.PRESET, 100), "not answered yet");
		this.controls.accept(result(sent.requestId(), Result.APPLIED, 1), 41, 200);
		assertEquals(HydrologySnapshot.Quality.DRAFT, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.PRESET, 300));
		assertEquals(HydrologySnapshot.Quality.DRAFT, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.PRESET, 900), "still the old snapshot");
		assertEquals(HydrologySnapshot.Quality.DRAFT, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.DRAFT, 1_000), "the snapshot caught up");
		assertEquals(HydrologySnapshot.Quality.PRESET, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.PRESET, 1_100), "and the hold ended with it");

		sent = this.controls.send(41, new HydrologyControlRequest.SetQuality(HydrologySnapshot.Quality.FAST), 2_000);
		this.controls.accept(result(sent.requestId(), Result.APPLIED, 1), 41, 2_100);
		assertEquals(HydrologySnapshot.Quality.FAST, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.PRESET, 2_100 + HydrologyControls.QUALITY_HOLD_MILLIS - 1));
		assertEquals(HydrologySnapshot.Quality.PRESET, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.PRESET, 2_100 + HydrologyControls.QUALITY_HOLD_MILLIS),
			"a snapshot that never shows it does not hold the button for ever");

		sent = this.controls.send(41, new HydrologyControlRequest.SetQuality(HydrologySnapshot.Quality.FAST), 9_000);
		this.controls.accept(result(sent.requestId(), Result.DENIED, 0), 41, 9_100);
		assertEquals(HydrologySnapshot.Quality.PRESET, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.PRESET, 9_200), "a refused change holds nothing");
		sent = this.controls.send(41, new HydrologyControlRequest.SetQuality(HydrologySnapshot.Quality.FAST), 9_300);
		this.controls.accept(result(sent.requestId(), Result.APPLIED, 1), 41, 9_400);
		this.controls.clear();
		assertEquals(HydrologySnapshot.Quality.PRESET, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.PRESET, 9_500), "an ended session holds nothing");
	}

	// A snapshot that follows the answer shows the applied quality or another admin's later change: either way the next press goes on
	// from what it shows. A snapshot that came before the answer does not touch the held value.
	@Test
	void theFirstSnapshotAfterTheAnswerEndsTheHoldWhateverItShows() {
		this.controls.snapshotArrived();
		HydrologyControlRequest sent = this.controls.send(41, new HydrologyControlRequest.SetQuality(HydrologySnapshot.Quality.DRAFT), 0);
		this.controls.snapshotArrived();
		this.controls.accept(result(sent.requestId(), Result.APPLIED, 1), 41, 100);
		assertEquals(HydrologySnapshot.Quality.DRAFT, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.PRESET, 200),
			"the snapshot that came before the answer is the old one");
		this.controls.snapshotArrived();
		assertEquals(HydrologySnapshot.Quality.FAST, this.controls.qualityAfterApplied(HydrologySnapshot.Quality.FAST, 300),
			"the other admin's FAST is read as it is, though it never showed DRAFT");
	}
}
