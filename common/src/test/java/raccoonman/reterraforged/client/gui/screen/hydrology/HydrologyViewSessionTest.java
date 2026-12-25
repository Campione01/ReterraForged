package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.FixtureHydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;

/** The screen's side of the frozen hook's protocol, against the fixture: subscribe, open, refresh, control, close. */
class HydrologyViewSessionTest {
	static final Set<HydrologyMapTile.Key> TILE = Set.of(FixtureHydrologyScreenHook.MAP_TILE_KEY);
	static final long VIEW = 7;

	final RecordingHook hook = new RecordingHook();
	final AtomicLong clock = new AtomicLong(10_000);
	final AtomicLong requestIds = new AtomicLong(100);
	final AtomicInteger changes = new AtomicInteger();
	final HydrologyScreenModel model = new HydrologyScreenModel(this.hook.availability());
	final HydrologyControls controls = new HydrologyControls(this.requestIds::incrementAndGet);
	final HydrologyViewSession session = new HydrologyViewSession(this.hook, VIEW, this.model, this.controls, this.clock::get, this.changes::incrementAndGet);

	@Test
	void subscribesBeforeOpeningAndShowsTheFirstPage() {
		this.session.start(TILE);
		assertEquals(List.of("subscribe", "OPEN 7"), this.hook.calls);
		assertTrue(this.session.isOpen());
		assertEquals(HydrologyScreenModel.Access.OPERATOR, this.model.access());
		assertEquals(FixtureHydrologyScreenHook.SESSION_ID, this.model.sessionId());
		assertEquals(11, this.model.rows().size());
		assertNotNull(this.model.tile(FixtureHydrologyScreenHook.MAP_TILE_KEY));
		assertNotNull(this.model.river(FixtureHydrologyScreenHook.MAP_TILE_KEY));
		assertTrue(this.hook.requests.getFirst().riverDetail());
		assertEquals(3, this.changes.get(), "the page, the map tile and the river tile each redraw the screen");
	}

	@Test
	void aViewChangeRefreshesUnderTheSameIdOnlyAfterTheSpacing() {
		this.session.start(TILE);
		Set<HydrologyMapTile.Key> moved = Set.of(FixtureHydrologyScreenHook.MAP_TILE_KEY, new HydrologyMapTile.Key(1, 0));
		this.clock.addAndGet(HydrologyViewSession.REFRESH_SPACING_MILLIS - 1);
		this.session.tick(moved);
		assertEquals(List.of("subscribe", "OPEN 7"), this.hook.calls, "too soon after the last request");
		this.clock.addAndGet(1);
		this.session.tick(moved);
		assertEquals(List.of("subscribe", "OPEN 7", "REFRESH 7"), this.hook.calls);
		assertEquals(Set.copyOf(moved), Set.copyOf(this.hook.requests.getLast().tiles()));
		this.clock.addAndGet(10 * HydrologyViewSession.REFRESH_SPACING_MILLIS);
		this.session.tick(moved);
		assertEquals(3, this.hook.calls.size(), "the same tiles are not asked for twice");
	}

	@Test
	void theTilesOutOfViewAreDroppedWhenTheViewMoves() {
		this.session.start(TILE);
		this.clock.addAndGet(HydrologyViewSession.REFRESH_SPACING_MILLIS);
		this.session.tick(Set.of(new HydrologyMapTile.Key(-1, -1)));
		assertNull(this.model.tile(FixtureHydrologyScreenHook.MAP_TILE_KEY));
		assertNull(this.model.river(FixtureHydrologyScreenHook.MAP_TILE_KEY));
	}

	@Test
	void aNewPageIsAskedForAtOnceWithItsCursor() {
		this.session.start(TILE);
		String cursor = this.model.turnToNextPage();
		this.session.refreshNow(TILE);
		assertEquals("REFRESH 7", this.hook.calls.getLast());
		assertEquals(cursor, this.hook.requests.getLast().afterLandmassId());
		assertEquals(2, this.model.rows().size());
		assertEquals(2, this.model.pageNumber());
		assertNull(this.model.nextPageCursor());
		this.model.turnToPreviousPage();
		this.session.refreshNow(TILE);
		assertNull(this.hook.requests.getLast().afterLandmassId());
		assertEquals(11, this.model.rows().size());
	}

	@Test
	void controlsCarryTheSessionOfThePageAndTheirAnswerComesBackById() {
		this.session.start(TILE);
		assertTrue(this.session.send(new HydrologyControlRequest.SetPaused(true)));
		HydrologyControlRequest sent = this.hook.controls.getLast();
		assertEquals(FixtureHydrologyScreenHook.SESSION_ID, sent.sessionId());
		assertEquals(101, sent.requestId());
		HydrologyControls.Feedback feedback = this.controls.feedback();
		assertNotNull(feedback);
		assertEquals(HydrologyControls.Tone.DONE, feedback.tone());
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_PREFIX + "APPLIED", ((TranslatableContents) feedback.message().getContents()).getKey());
		assertFalse(this.controls.waiting(HydrologyControlRequest.SetPaused.class));
	}

	// REPORT-3: a queued pregeneration answers again when it ends, under the same id and with no view id.
	@Test
	void aQueuedPregenerationsFinalAnswerReachesTheScreen() {
		this.session.start(TILE);
		var at = new HydrologyControlRequest.RequestKey(64, -64, 0);
		assertTrue(this.session.send(new HydrologyControlRequest.Pregenerate(at)));
		HydrologyControlRequest sent = this.hook.controls.getLast();
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_PREFIX + "QUEUED", key(this.controls.feedback()));
		assertEquals(1, this.controls.rows(List.of()).size(), "the queued request has its row");
		this.clock.addAndGet(HydrologyControls.ANSWER_TIMEOUT_MILLIS * 3);
		this.session.tick(TILE);
		int before = this.changes.get();
		this.hook.fixture.acceptUpdate(new HydrologyUpdate(FixtureHydrologyScreenHook.SESSION_ID, 0, 900,
			new HydrologyUpdate.ControlResult(sent.requestId(), HydrologyUpdate.Result.APPLIED, at, 2)));
		assertNotNull(this.controls.feedback(), "the outcome is shown, not dropped");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_READY, key(this.controls.feedback()));
		assertTrue(this.changes.get() > before, "the screen is redrawn");
		assertEquals(List.of(), this.controls.rows(List.of()), "the request's row retires");
	}

	private static String key(HydrologyControls.Feedback feedback) {
		assertNotNull(feedback);
		return HydrologyControlsTest.key(feedback.message());
	}

	@Test
	void nothingIsSentBeforeAPageOrForAGuest() {
		assertFalse(this.session.send(new HydrologyControlRequest.SetPaused(true)), "no view yet");
		RecordingHook guest = RecordingHook.guest();
		HydrologyScreenModel guestModel = new HydrologyScreenModel(guest.availability());
		HydrologyViewSession guestSession = new HydrologyViewSession(guest, VIEW, guestModel, this.controls, this.clock::get, () -> {});
		guestSession.start(TILE);
		assertEquals(HydrologyScreenModel.Access.GUEST, guestModel.access());
		assertFalse(guestSession.send(new HydrologyControlRequest.SetPaused(true)), "a guest sends nothing");
		assertTrue(this.hook.controls.isEmpty());
		assertTrue(guest.controls.isEmpty());
	}

	@Test
	void anotherViewsUpdatesAreNotThisScreens() {
		this.session.start(TILE);
		int version = this.model.tileVersion(FixtureHydrologyScreenHook.MAP_TILE_KEY);
		HydrologyMapTile other = this.model.tile(FixtureHydrologyScreenHook.MAP_TILE_KEY);
		this.session.accept(new HydrologyUpdate(FixtureHydrologyScreenHook.SESSION_ID, VIEW + 1, 999, other));
		assertEquals(version, this.model.tileVersion(FixtureHydrologyScreenHook.MAP_TILE_KEY), "another view's tile is ignored");
		this.session.accept(new HydrologyUpdate(FixtureHydrologyScreenHook.SESSION_ID, VIEW, 1000, other));
		assertEquals(version + 1, this.model.tileVersion(FixtureHydrologyScreenHook.MAP_TILE_KEY));
	}

	@Test
	void losingTheWorldForgetsTheViewAndComingBackOpensItAgain() {
		this.session.start(TILE);
		this.session.send(new HydrologyControlRequest.SetStartAhead(1024));
		this.hook.fixture.acceptUpdate(new HydrologyUpdate(0, 0, 500, new HydrologyUpdate.Availability(HydrologyAvailability.WORLD_UNAVAILABLE)));
		assertFalse(this.session.isOpen(), "the server forgot the view");
		assertEquals(HydrologyScreenModel.Access.NONE, this.model.access());
		assertTrue(this.model.rows().isEmpty());
		assertNull(this.model.tile(FixtureHydrologyScreenHook.MAP_TILE_KEY));
		this.session.tick(TILE);
		assertEquals(List.of("subscribe", "OPEN 7", "control 101"), this.hook.calls, "no view while the world is unavailable");
		this.hook.fixture.acceptUpdate(new HydrologyUpdate(0, 0, 501, new HydrologyUpdate.Availability(HydrologyAvailability.AVAILABLE)));
		this.session.tick(TILE);
		assertEquals("OPEN 7", this.hook.calls.getLast());
		assertEquals(11, this.model.rows().size());
	}

	@Test
	void closingSendsCloseOnceAndReleasesTheSubscription() {
		this.session.start(TILE);
		this.session.close();
		this.session.close();
		assertEquals(List.of("subscribe", "OPEN 7", "CLOSE 7", "unsubscribe"), this.hook.calls);
		assertFalse(this.session.isOpen());
	}

	@Test
	void aViewIsNeverOpenedWithoutASubscription() {
		this.session.tick(TILE);
		assertTrue(this.hook.calls.isEmpty(), "no view before the subscription");
	}
}
