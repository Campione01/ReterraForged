package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.FixtureHydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyControlRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyStatusRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyUpdateV1;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * The play connection's hook, over a loader transport kept in memory: the payloads cross the real v1 codecs, updates wait for the game
 * thread, and whatever belongs to another connection, an older session, a seen sequence or a closed view never reaches a screen.
 */
class HydrologyConnectionHookTest {
	private final List<Runnable> gameThread = new ArrayList<>();
	private final Wire wire = new Wire();
	private final HydrologyConnectionHook hook = new HydrologyConnectionHook(this.wire, this.gameThread::add);
	private final List<HydrologyUpdate> heard = new ArrayList<>();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	/** A loader's transport: what it sends goes through the v1 codec to a stand-in server. */
	static final class Wire implements HydrologyConnectionHook.Transport {
		@Nullable
		Object connection = new Object();
		boolean listens = true;
		boolean idleChannel;
		final List<IdleSettingsV2> idle = new ArrayList<>();
		final List<HydrologyStatusRequest> status = new ArrayList<>();
		final List<HydrologyControlRequest> controls = new ArrayList<>();
		Consumer<HydrologyStatusRequest> statusServer = request -> {
		};
		Consumer<HydrologyControlRequest> controlServer = request -> {
		};

		@Override
		public Object connection() {
			return this.connection;
		}

		@Override
		public boolean serverListens() {
			return this.listens;
		}

		@Override
		public void send(HydrologyStatusRequestV1 payload) {
			HydrologyStatusRequest request = roundTrip(HydrologyStatusRequestV1.CODEC, payload).request();
			this.status.add(request);
			this.statusServer.accept(request);
		}

		@Override
		public void send(HydrologyControlRequestV1 payload) {
			HydrologyControlRequest request = roundTrip(HydrologyControlRequestV1.CODEC, payload).request();
			this.controls.add(request);
			this.controlServer.accept(request);
		}

		@Override
		public boolean serverAcceptsIdleSettings() {
			return this.idleChannel;
		}

		@Override
		public void send(IdleSettingsV2 payload) {
			this.idle.add(roundTrip(IdleSettingsV2.CODEC, payload));
		}
	}

	// The idle write goes out only on a connection whose server registered it, through its own 29-byte codec.
	@Test
	void theIdleWriteGoesOnlyToAServerThatTakesIt() {
		IdleSettingsV2 request = new IdleSettingsV2(5, 9, true, 30, 40, 3);
		assertFalse(this.hook.acceptsIdleSettings(), "a server without the channel");
		this.hook.sendIdleSettings(request);
		assertTrue(this.wire.idle.isEmpty());
		this.wire.idleChannel = true;
		assertTrue(this.hook.acceptsIdleSettings());
		this.hook.sendIdleSettings(request);
		assertEquals(List.of(request), this.wire.idle, "the request crosses the codec unchanged");
		this.wire.listens = false;
		assertFalse(this.hook.acceptsIdleSettings(), "not without the hydrology channels");
		this.wire.listens = true;
		this.wire.connection = null;
		assertFalse(this.hook.acceptsIdleSettings(), "not outside a world");
	}

	static <T> T roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T value) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			codec.encode(buf, value);
			T decoded = codec.decode(buf);
			assertFalse(buf.isReadable(), "the payload is read to its end");
			return decoded;
		} finally {
			buf.release();
		}
	}

	private void runGameThread() {
		while (!this.gameThread.isEmpty()) {
			List<Runnable> now = List.copyOf(this.gameThread);
			this.gameThread.clear();
			now.forEach(Runnable::run);
		}
	}

	private static HydrologyStatusRequest open(long view) {
		return new HydrologyStatusRequest(view, HydrologyStatusRequest.Action.OPEN, null, List.of(), false);
	}

	// A view's update, or for view zero a control's answer.
	private static HydrologyUpdate update(long session, long view, long sequence) {
		return new HydrologyUpdate(session, view, sequence, view == 0 ? new HydrologyUpdate.ControlResult(sequence, HydrologyUpdate.Result.APPLIED, null, 0)
			: new HydrologyRiverTile(FixtureHydrologyScreenHook.MAP_TILE_KEY, HydrologyRiverTile.Detail.NOT_RESIDENT, List.of()));
	}

	@Test
	void withoutAPlayConnectionTheScreenHearsThereIsNoWorldAndNothingIsSent() {
		this.wire.connection = null;
		assertEquals(HydrologyAvailability.DISCONNECTED, this.hook.availability());
		this.hook.requestStatus(open(1));
		this.hook.sendControl(new HydrologyControlRequest(1, 1, new HydrologyControlRequest.SetPaused(true)));
		assertTrue(this.wire.status.isEmpty() && this.wire.controls.isEmpty(), "nothing goes out without a connection");
	}

	@Test
	void anOlderServerWithoutTheChannelIsUnsupportedAndGetsNoPayload() {
		this.wire.listens = false;
		assertEquals(HydrologyAvailability.UNSUPPORTED, this.hook.availability(), "an older server is reported as such");
		this.hook.requestStatus(open(1));
		this.hook.sendControl(new HydrologyControlRequest(1, 1, new HydrologyControlRequest.SetPaused(true)));
		assertTrue(this.wire.status.isEmpty() && this.wire.controls.isEmpty(), "an older server receives no hydrology payload");
	}

	@Test
	void aListeningServerIsAskedAndAWorldRefusalHoldsUntilTheNextScreen() throws Exception {
		assertEquals(HydrologyAvailability.AVAILABLE, this.hook.availability(), "a server that listens is asked");
		AutoCloseable subscription = this.hook.subscribeUpdates(this.heard::add);
		this.hook.requestStatus(open(1));
		assertEquals(List.of(open(1)), this.wire.status, "the request crossed the v1 codec unchanged");

		HydrologyUpdate refusal = new HydrologyUpdate(0, 0, 1, new HydrologyUpdate.Availability(HydrologyAvailability.WORLD_UNAVAILABLE));
		this.hook.accept(this.wire.connection, refusal);
		assertTrue(this.heard.isEmpty(), "an update waits for the game thread");
		assertEquals(HydrologyAvailability.AVAILABLE, this.hook.availability());
		this.runGameThread();
		assertEquals(List.of(refusal), this.heard);
		assertEquals(HydrologyAvailability.WORLD_UNAVAILABLE, this.hook.availability(), "the server's answer holds");
		this.hook.accept(this.wire.connection, refusal);
		this.runGameThread();
		assertEquals(2, this.heard.size(), "a server without a session repeats its answer's sequence, and it still arrives");

		subscription.close();
		this.hook.subscribeUpdates(update -> {
		});
		assertEquals(HydrologyAvailability.AVAILABLE, this.hook.availability(), "the next screen asks again");
	}

	@Test
	void updatesOfAnotherConnectionAnOlderSessionASeenSequenceOrAClosedViewAreDropped() {
		this.hook.subscribeUpdates(this.heard::add);
		this.hook.requestStatus(open(7));
		Object other = new Object();
		this.hook.accept(this.wire.connection, update(5, 7, 10));
		this.hook.accept(this.wire.connection, update(5, 7, 10));
		this.hook.accept(this.wire.connection, update(5, 7, 9));
		this.hook.accept(this.wire.connection, update(4, 7, 11));
		this.hook.accept(other, update(5, 7, 12));
		this.hook.accept(this.wire.connection, update(5, 8, 13));
		this.hook.accept(this.wire.connection, update(6, 7, 1));
		this.runGameThread();
		assertEquals(List.of(update(5, 7, 10), update(6, 7, 1)), this.heard,
			"kept: the first update and a newer session's; dropped: a repeat, an older sequence, an older session, another connection, a view never opened");

		this.hook.requestStatus(new HydrologyStatusRequest(7, HydrologyStatusRequest.Action.CLOSE, null, List.of(), false));
		this.hook.accept(this.wire.connection, update(6, 7, 2));
		this.hook.accept(this.wire.connection, update(6, 0, 3));
		this.runGameThread();
		assertEquals(List.of(update(5, 7, 10), update(6, 7, 1), update(6, 0, 3)), this.heard, "a closed view hears nothing; the connection-wide update still arrives");
	}

	@Test
	void aNewConnectionStartsAfresh() {
		this.hook.subscribeUpdates(this.heard::add);
		this.hook.requestStatus(open(7));
		this.hook.accept(this.wire.connection, new HydrologyUpdate(0, 0, 1, new HydrologyUpdate.Availability(HydrologyAvailability.WORLD_UNAVAILABLE)));
		this.hook.accept(this.wire.connection, update(9, 7, 50));
		this.runGameThread();
		assertEquals(HydrologyAvailability.WORLD_UNAVAILABLE, this.hook.availability());

		Object old = this.wire.connection;
		this.wire.connection = new Object();
		assertEquals(HydrologyAvailability.AVAILABLE, this.hook.availability(), "the new world is asked afresh");
		this.hook.accept(old, update(9, 7, 51));
		this.hook.accept(this.wire.connection, update(1, 7, 1));
		this.runGameThread();
		assertEquals(2, this.heard.size(), "the old connection's update and a view not opened on the new one are dropped");
		this.hook.requestStatus(open(7));
		this.hook.accept(this.wire.connection, update(1, 7, 2));
		this.runGameThread();
		assertEquals(update(1, 7, 2), this.heard.getLast(), "the new connection's own session and sequence count from the start");
	}

	@Test
	void anUpdateNoScreenTakesGoesToTheUnheardTaker() throws Exception {
		List<HydrologyUpdate> unheard = new ArrayList<>();
		this.hook.whenUnheard(unheard::add);
		this.hook.accept(this.wire.connection, update(1, 0, 1));
		this.hook.accept(new Object(), update(1, 0, 2));
		this.runGameThread();
		assertEquals(List.of(update(1, 0, 1)), unheard, "with no screen open the update goes to the taker; another connection's never does");
		AutoCloseable subscription = this.hook.subscribeUpdates(this.heard::add);
		this.hook.accept(this.wire.connection, update(1, 0, 3));
		this.runGameThread();
		assertEquals(List.of(update(1, 0, 3)), this.heard, "an open screen takes it");
		assertEquals(1, unheard.size(), "and the taker does not");
		subscription.close();
	}

	@Test
	void aPregenerationThatEndsWithNoScreenOpenIsToastedAndTheNextScreenShowsIt() {
		FixtureHydrologyScreenHook server = new FixtureHydrologyScreenHook(this.gameThread::add);
		this.wire.statusServer = server::requestStatus;
		this.wire.controlServer = server::sendControl;
		server.subscribeUpdates(update -> this.hook.accept(this.wire.connection, roundTrip(HydrologyUpdateV1.CODEC, new HydrologyUpdateV1(update)).update()));
		AtomicLong clock = new AtomicLong(50_000);
		List<List<Component>> toasts = new ArrayList<>();
		HydrologyRequests ledger = new HydrologyRequests(() -> this.wire.connection, (where, body, tone) -> toasts.add(List.of(where, body)), clock::get);
		this.hook.whenUnheard(ledger::unheard);

		HydrologyScreen first = this.open(clock, ledger);
		HydrologyControlRequest.RequestKey at = new HydrologyControlRequest.RequestKey(64, -64, 0);
		assertTrue(first.session().send(new HydrologyControlRequest.Pregenerate(at)));
		long id = this.wire.controls.getLast().requestId();
		this.runGameThread();
		first.tick();
		assertEquals(1, ledger.queued().size(), "the server queued it and the connection keeps it");
		assertEquals(List.of(), toasts, "nothing is toasted while the screen is open");
		first.removed();

		clock.addAndGet(120_000);
		server.acceptUpdate(new HydrologyUpdate(FixtureHydrologyScreenHook.SESSION_ID, 0, 900,
			new HydrologyUpdate.ControlResult(id, HydrologyUpdate.Result.APPLIED, at, 9)));
		this.runGameThread();
		assertEquals(1, toasts.size(), "the outcome is toasted");
		assertEquals(HydrologyText.request(at), toasts.getFirst().get(0), "the toast names the request on its first line");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_READY, ((TranslatableContents) toasts.getFirst().get(1).getContents()).getKey());

		clock.addAndGet(60_000);
		HydrologyScreen second = this.open(clock, ledger);
		second.tick();
		assertNotNull(second.feedback(), "the next screen shows it");
		assertEquals(HydrologyControls.line(toasts.getFirst().get(0), toasts.getFirst().get(1)), second.feedback().message(),
			"with the toast's line");
		second.removed();
	}

	private HydrologyScreen open(AtomicLong clock, HydrologyRequests ledger) {
		HydrologyScreen screen = new HydrologyScreen(null, this.hook, HydrologyLimits.TILE_BLOCKS / 2.0D, HydrologyLimits.TILE_BLOCKS / 2.0D,
			clock::get, ledger);
		screen.width = 640;
		screen.height = 400;
		screen.font = HydrologyScreenTest.font();
		screen.init();
		this.runGameThread();
		screen.tick();
		return screen;
	}

	@Test
	void aClosedSubscriptionHearsNothing() throws Exception {
		AutoCloseable subscription = this.hook.subscribeUpdates(this.heard::add);
		subscription.close();
		this.hook.accept(this.wire.connection, update(1, 0, 1));
		this.runGameThread();
		assertTrue(this.heard.isEmpty());
	}

	@Test
	void theScreenOverTheWireShowsTheServersPagesAndItsControlsComeBack() {
		FixtureHydrologyScreenHook server = new FixtureHydrologyScreenHook(this.gameThread::add);
		this.wire.statusServer = server::requestStatus;
		this.wire.controlServer = server::sendControl;
		server.subscribeUpdates(update -> this.hook.accept(this.wire.connection, roundTrip(HydrologyUpdateV1.CODEC, new HydrologyUpdateV1(update)).update()));

		AtomicLong clock = new AtomicLong(50_000);
		HydrologyScreen screen = new HydrologyScreen(null, this.hook, HydrologyLimits.TILE_BLOCKS / 2.0D, HydrologyLimits.TILE_BLOCKS / 2.0D, clock::get);
		screen.width = 640;
		screen.height = 400;
		screen.font = HydrologyScreenTest.font();
		screen.init();
		assertEquals(HydrologyStatusRequest.Action.OPEN, this.wire.status.getFirst().action(), "the screen opened its view through the hook");
		this.runGameThread();
		screen.tick();
		assertEquals(HydrologyScreenModel.Access.OPERATOR, screen.model().access());
		assertEquals(FixtureHydrologyScreenHook.SESSION_ID, screen.model().sessionId());
		assertEquals(11, screen.landmassTab().list.children().size(), "the first page crossed the wire");
		assertNotNull(screen.model().tile(FixtureHydrologyScreenHook.MAP_TILE_KEY), "and the map tile");

		screen.pauseButton().onPress();
		HydrologyControlRequest sent = this.wire.controls.getLast();
		assertInstanceOf(HydrologyControlRequest.SetPaused.class, sent.control());
		assertEquals(FixtureHydrologyScreenHook.SESSION_ID, sent.sessionId(), "the control is addressed to the page's session");
		this.runGameThread();
		screen.tick();
		assertTrue(screen.pauseButton().active, "the answer came back and released the button");

		screen.removed();
		assertEquals(HydrologyStatusRequest.Action.CLOSE, this.wire.status.getLast().action(), "closing the screen closes the view on the server");
	}
}
