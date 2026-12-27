package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * A queued pregeneration outlives the screen that queued it: when its end comes with no screen open it is toasted with the screen's
 * outcome line, and the next screen on the same connection shows that line for its full time.
 */
class HydrologyRequestsTest {
	private static final long SESSION = 41;
	private static final HydrologyControlRequest.RequestKey AT = new HydrologyControlRequest.RequestKey(-2548, -9719, 600);

	private final AtomicLong ids = new AtomicLong();
	private final AtomicLong clock = new AtomicLong(50_000);
	// Each toast as its two parts: where the request was asked for, then what became of it.
	private final List<List<Component>> toasts = new ArrayList<>();
	private Object connection = new Object();
	private final HydrologyRequests ledger = new HydrologyRequests(() -> this.connection, (where, body, tone) -> this.toasts.add(List.of(where, body)), this.clock::get);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	// A screen queues the request and closes; the server's QUEUED is the answer the screen heard.
	private long queueThenClose() {
		HydrologyControls screen = new HydrologyControls(this.ids::incrementAndGet, this.ledger);
		HydrologyControlRequest sent = screen.send(SESSION, new HydrologyControlRequest.Pregenerate(AT), this.clock.get());
		assertTrue(screen.accept(new HydrologyUpdate.ControlResult(sent.requestId(), HydrologyUpdate.Result.QUEUED, AT, 1), SESSION, this.clock.get()));
		return sent.requestId();
	}

	private static HydrologyUpdate answer(long id, HydrologyUpdate.Result code, int affected) {
		return new HydrologyUpdate(SESSION, 0, 900, new HydrologyUpdate.ControlResult(id, code, AT, affected));
	}

	private static String key(Component component) {
		assertNotNull(component);
		return HydrologyControlsTest.key(component);
	}

	private static String bodyKey(List<Component> toast) {
		return key(toast.get(1));
	}

	@Test
	void anEndWithNoScreenOpenIsToastedAndShownByTheNextScreen() {
		long id = this.queueThenClose();
		this.clock.addAndGet(120_000);
		this.ledger.unheard(answer(id, HydrologyUpdate.Result.APPLIED, 9));
		assertEquals(1, this.toasts.size(), "the outcome is toasted");
		List<Component> toast = this.toasts.getFirst();
		assertEquals(HydrologyText.request(AT), toast.get(0), "the toast names the request first");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_READY, bodyKey(toast), "then what became of it");
		Component line = HydrologyControls.outcome(AT, new HydrologyUpdate.ControlResult(id, HydrologyUpdate.Result.APPLIED, AT, 9));
		assertEquals(line, HydrologyControls.line(toast.get(0), toast.get(1)), "the screen's line in two parts, count included");
		assertTrue(this.ledger.queued().isEmpty(), "the request has ended");

		this.clock.addAndGet(300_000);
		HydrologyControls next = new HydrologyControls(this.ids::incrementAndGet, this.ledger);
		long reopened = this.clock.get();
		next.tick(reopened);
		HydrologyControls.Feedback shown = next.feedback();
		assertNotNull(shown, "the next screen shows it");
		assertEquals(line, shown.message(), "the next screen shows the same line");
		assertEquals(HydrologyControls.Tone.DONE, shown.tone());
		assertEquals(reopened, shown.at(), "for its full time from the reopening");
		assertEquals(HydrologyControls.OUTCOME_MILLIS, shown.millis());
		next.tick(reopened + HydrologyControls.OUTCOME_MILLIS - 1);
		assertNotNull(next.feedback(), "it stays as long as an outcome does");
		next.tick(reopened + HydrologyControls.OUTCOME_MILLIS);
		assertNull(next.feedback(), "it fades and is not taken again");

		HydrologyControls third = new HydrologyControls(this.ids::incrementAndGet, this.ledger);
		third.tick(this.clock.get());
		assertNull(third.feedback(), "it is given once");
	}

	@Test
	void aLandmassAskedForByItsIdIsFollowedByThePlaceTheServerNames() {
		HydrologyControls screen = new HydrologyControls(this.ids::incrementAndGet, this.ledger);
		HydrologyControlRequest sent = screen.send(SESSION,
			new HydrologyControlRequest.PregenerateLandmass("f".repeat(32), HydrologySnapshot.FastMode.STANDARD), this.clock.get());
		assertTrue(screen.accept(new HydrologyUpdate.ControlResult(sent.requestId(), HydrologyUpdate.Result.QUEUED, AT, 1), SESSION, this.clock.get()));
		assertEquals(List.of(new HydrologyRequests.Queued(AT, HydrologySnapshot.FastMode.STANDARD, SESSION)), List.copyOf(this.ledger.queued()));
		this.ledger.unheard(answer(sent.requestId(), HydrologyUpdate.Result.APPLIED, 1));
		assertEquals(1, this.toasts.size(), "its end is toasted like that of any other request");
		assertTrue(this.ledger.queued().isEmpty(), "the request has ended");
	}

	@Test
	void aRefusalIsToastedToo() {
		long id = this.queueThenClose();
		this.ledger.unheard(answer(id, HydrologyUpdate.Result.UNAVAILABLE, 0));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_REFUSED), this.toasts.stream().map(HydrologyRequestsTest::bodyKey).toList());
	}

	@Test
	void aRetryTheServerKeepsStaysQuietUntilItEnds() {
		long id = this.queueThenClose();
		this.ledger.unheard(answer(id, HydrologyUpdate.Result.RETRY_PENDING, 0));
		assertEquals(List.of(), this.toasts, "a retry stays quiet");
		assertEquals(1, this.ledger.queued().size(), "the request is still pending");
		this.ledger.unheard(new HydrologyUpdate(SESSION, 0, 901, new HydrologyUpdate.ControlResult(id, HydrologyUpdate.Result.APPLIED, AT, 1)));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_READY_ONE), this.toasts.stream().map(HydrologyRequestsTest::bodyKey).toList());
	}

	@Test
	void whatIsNotAQueuedRequestOfTheSessionIsNotToasted() {
		long id = this.queueThenClose();
		this.ledger.unheard(answer(id + 1, HydrologyUpdate.Result.APPLIED, 3));
		this.ledger.unheard(new HydrologyUpdate(SESSION, 0, 902, new HydrologyUpdate.Availability(raccoonman.reterraforged.network.hydrology.HydrologyAvailability.AVAILABLE)));
		assertEquals(List.of(), this.toasts, "another id and other updates are not an outcome");
		this.ledger.unheard(new HydrologyUpdate(SESSION + 1, 0, 1, new HydrologyUpdate.ControlResult(id, HydrologyUpdate.Result.APPLIED, AT, 2)));
		assertEquals(List.of(), this.toasts, "another session's answer is not this request's");
		assertTrue(this.ledger.queued().isEmpty(), "and the ended session's request is forgotten");
	}

	@Test
	void aNewConnectionStartsWithAnEmptyLedger() {
		long id = this.queueThenClose();
		this.ledger.unheard(answer(id, HydrologyUpdate.Result.APPLIED, 9));
		long other = this.queueThenClose();
		assertEquals(1, this.ledger.queued().size());
		this.connection = new Object();
		assertTrue(this.ledger.queued().isEmpty(), "a new connection forgets what the old one queued");
		assertNull(this.ledger.takeUnseen(), "and the old connection's outcome");
		this.ledger.unheard(answer(other, HydrologyUpdate.Result.APPLIED, 2));
		assertEquals(1, this.toasts.size(), "the old connection's request is not toasted on the new one");
	}

	@Test
	void anOpenScreenTakesTheEndItselfAndLeavesNothingForTheNext() {
		HydrologyControls screen = new HydrologyControls(this.ids::incrementAndGet, this.ledger);
		HydrologyControlRequest sent = screen.send(SESSION, new HydrologyControlRequest.Pregenerate(AT), this.clock.get());
		screen.accept(new HydrologyUpdate.ControlResult(sent.requestId(), HydrologyUpdate.Result.QUEUED, AT, 1), SESSION, this.clock.get());
		HydrologyControls reopened = new HydrologyControls(this.ids::incrementAndGet, this.ledger);
		assertEquals(1, reopened.rows(List.of()).size(), "a later screen still lists the request an earlier one queued");
		assertTrue(reopened.accept(new HydrologyUpdate.ControlResult(sent.requestId(), HydrologyUpdate.Result.APPLIED, AT, 9), SESSION, this.clock.get()),
			"and takes its end");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_READY, key(reopened.feedback().message()));
		assertEquals(List.of(), this.toasts, "an open screen shows the end itself");
		assertNull(this.ledger.takeUnseen());
	}
}
