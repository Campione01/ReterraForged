package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalReason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalState;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.HeapMetrics;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleAdmission;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleReason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettings;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * The optional telemetry on the client: the operator's detailed status (runtime_status_v2) kept per open view of the current
 * connection and shown read-only in the settings tab, and the player's own move (arrival_status_v2) as a line above the hotbar.
 */
class HydrologyTelemetryDisplayTest {
	private final AtomicLong clock = new AtomicLong(50_000);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	static RuntimeStatusV2 status(long session, long view, long sequence, IdleReason reason, int workers, long p95TickNanos) {
		return new RuntimeStatusV2(session, view, sequence, new IdleSettings(true, false, 30, 40, 3, 0),
			new IdleAdmission(reason, workers, HydrologyTelemetryPayloads.UNKNOWN, p95TickNanos, HydrologyTelemetryPayloads.UNKNOWN),
			new HeapMetrics(0, 0, 0, 0));
	}

	private static HydrologyStatusRequest open(long view) {
		return new HydrologyStatusRequest(view, HydrologyStatusRequest.Action.OPEN, null, List.of(), false);
	}

	@Test
	void theHookKeepsTheNewestStatusOfEachOpenViewOfItsConnection() {
		List<Runnable> gameThread = new ArrayList<>();
		HydrologyConnectionHookTest.Wire wire = new HydrologyConnectionHookTest.Wire();
		HydrologyConnectionHook hook = new HydrologyConnectionHook(wire, gameThread::add);
		Object connection = wire.connection;
		hook.requestStatus(open(7));

		hook.acceptRuntime(connection, status(3, 7, 5, IdleReason.ELIGIBLE, 2, -1));
		assertNull(hook.runtime(7), "it waits for the game thread");
		run(gameThread);
		assertEquals(5, hook.runtime(7).sequence());

		hook.acceptRuntime(connection, status(3, 7, 4, IdleReason.CPU_DUTY, 0, -1));
		hook.acceptRuntime(connection, status(3, 8, 9, IdleReason.CPU_DUTY, 0, -1));
		hook.acceptRuntime(new Object(), status(3, 7, 9, IdleReason.CPU_DUTY, 0, -1));
		run(gameThread);
		assertEquals(5, hook.runtime(7).sequence(), "an older sequence, a view never opened and another connection change nothing");
		assertNull(hook.runtime(8), "a view never opened gets no status");

		hook.acceptRuntime(connection, status(3, 7, 6, IdleReason.CPU_DUTY, 0, -1));
		run(gameThread);
		assertEquals(IdleReason.CPU_DUTY, hook.runtime(7).admission().reason());

		hook.requestStatus(new HydrologyStatusRequest(7, HydrologyStatusRequest.Action.CLOSE, null, List.of(), false));
		assertNull(hook.runtime(7), "a closed view forgets its status");
		hook.requestStatus(open(7));
		hook.acceptRuntime(connection, status(3, 7, 9, IdleReason.ELIGIBLE, 1, -1));
		run(gameThread);
		wire.connection = new Object();
		assertNull(hook.runtime(7), "a new connection starts without the old one's status");
	}

	@Test
	void theHookPassesThePlayersMovesOfItsOwnConnectionOnly() {
		List<Runnable> gameThread = new ArrayList<>();
		HydrologyConnectionHookTest.Wire wire = new HydrologyConnectionHookTest.Wire();
		HydrologyConnectionHook hook = new HydrologyConnectionHook(wire, gameThread::add);
		List<ArrivalStatusV2> heard = new ArrayList<>();
		hook.whenArrival((from, status) -> {
			assertSame(wire.connection, from);
			heard.add(status);
		});
		ArrivalStatusV2 queued = arrival(1, 1, ArrivalState.QUEUED, ArrivalReason.WAITING_FOR_SLOT, 0);
		hook.acceptArrival(new Object(), queued);
		hook.acceptArrival(null, queued);
		hook.acceptArrival(wire.connection, queued);
		run(gameThread);
		assertEquals(List.of(queued), heard, "only the current connection's move, and no screen is needed for it");
	}

	@Test
	void theIdleLineSaysWhatIdleGenerationDoesNow() {
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_STATE, RTFTranslationKeys.GUI_HYDROLOGY_IDLE_REASON_PREFIX + "UNKNOWN"),
			keys(HydrologyText.idleState(null)), "without a status: this server reports none");
		Component running = HydrologyText.idleState(status(1, 1, 1, IdleReason.ELIGIBLE, 3, 12_340_000L));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_STATE, RTFTranslationKeys.GUI_HYDROLOGY_IDLE_RUNNING,
			RTFTranslationKeys.GUI_HYDROLOGY_IDLE_TICK), keys(running), "running, on how many threads, and the tick");
		assertEquals(3, args(running, RTFTranslationKeys.GUI_HYDROLOGY_IDLE_RUNNING)[0]);
		assertEquals("12.3", args(running, RTFTranslationKeys.GUI_HYDROLOGY_IDLE_TICK)[0]);
		Component waiting = HydrologyText.idleState(status(1, 1, 1, IdleReason.RENDER_BACKLOG, 0, HydrologyTelemetryPayloads.UNKNOWN));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_STATE, RTFTranslationKeys.GUI_HYDROLOGY_IDLE_REASON_PREFIX + "RENDER_BACKLOG"),
			keys(waiting), "why it waits, and no tick the server did not measure");
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_STATE, RTFTranslationKeys.GUI_HYDROLOGY_IDLE_REASON_PREFIX + "ELIGIBLE"),
			keys(HydrologyText.idleState(status(1, 1, 1, IdleReason.ELIGIBLE, 0, HydrologyTelemetryPayloads.UNKNOWN))),
			"admitted without a thread yet is ready, not running");
		for (IdleReason hold : List.of(IdleReason.RENDER_PROBE, IdleReason.RENDER_REGRESSION, IdleReason.RENDER_BACKOFF, IdleReason.RENDER_STUTTER,
			IdleReason.RENDER_PAUSE, IdleReason.STALE_RENDER)) {
			assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_STATE, RTFTranslationKeys.GUI_HYDROLOGY_IDLE_REASON_PREFIX + hold.name()),
				keys(HydrologyText.idleState(status(1, 1, 1, hold, 1, HydrologyTelemetryPayloads.UNKNOWN))),
				"the relative frame gate's " + hold + " says why it waits, even with a thread still counted");
		}
	}

	// The coordinator's rule for 3 Dec: the four idle fields show the server's values, cannot be changed, and say so.
	@Test
	void theSettingsTabShowsTheServersIdleSettingsReadOnly() {
		RuntimeHook hook = new RuntimeHook();
		HydrologyScreen screen = this.open(hook, 640, 400);
		screen.selectTab(screen.settingsTab());
		HydrologyScreen.SettingsTab tab = screen.settingsTab();
		for (AbstractWidget control : tab.idleControls()) {
			assertTrue(control.visible, control.getClass().getSimpleName() + " is shown at the reference 640 x 400 size");
			assertFalse(control.active, control.getClass().getSimpleName() + " cannot be changed yet");
			assertNotNull(control.getTooltip(), "it says why");
		}
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_ENABLED), keys(tab.idleEnabled.getMessage()));
		assertEquals(HydrologyText.UNKNOWN, args(tab.idleTarget.getMessage(), RTFTranslationKeys.GUI_HYDROLOGY_IDLE_TARGET)[0],
			"a dash before the server reports");
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_IDLE, RTFTranslationKeys.GUI_HYDROLOGY_NOT_ADJUSTABLE),
			keys(HydrologyScreen.SettingsTab.idleCaption(false)), "on a server without the write, the caption marks the block as not adjustable");
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_IDLE), keys(HydrologyScreen.SettingsTab.idleCaption(true)));
		assertEquals(HydrologyScreen.SettingsTab.IdleAccess.NOT_ADJUSTABLE, tab.idleAccess(true));

		hook.status = status(screen.model().sessionId(), screen.session().viewId(), 1, IdleReason.ELIGIBLE, 2, -1);
		screen.tick();
		assertEquals(CommonComponents.OPTION_ON, args(tab.idleEnabled.getMessage(), RTFTranslationKeys.GUI_HYDROLOGY_IDLE_ENABLED)[0]);
		assertEquals("3", args(tab.idleNeighbours.getMessage(), RTFTranslationKeys.GUI_HYDROLOGY_IDLE_NEIGHBOURS)[0]);
		assertEquals("30", args(tab.idleTarget.getMessage(), RTFTranslationKeys.GUI_HYDROLOGY_IDLE_TARGET)[0]);
		assertEquals("40", args(tab.idleDuty.getMessage(), RTFTranslationKeys.GUI_HYDROLOGY_IDLE_DUTY)[0]);
		assertEquals(30, tab.idleTarget.intValue());
		for (AbstractWidget control : tab.idleControls()) assertFalse(control.active, "the server's values do not make it adjustable");

		hook.status = status(screen.model().sessionId() + 1, screen.session().viewId(), 2, IdleReason.ELIGIBLE, 2, -1);
		screen.tick();
		assertEquals(HydrologyText.UNKNOWN, args(tab.idleTarget.getMessage(), RTFTranslationKeys.GUI_HYDROLOGY_IDLE_TARGET)[0],
			"a status of another session is not this page's");
	}

	// The write endpoint: an operator changes a value, all four go out together under the page's session, the controls wait and keep
	// the sent values, the answer shows in the result line, and a newer status shows what the server holds.
	@Test
	void anOperatorChangesTheIdleSettingsAndSeesTheServersAnswer() {
		RuntimeHook hook = new RuntimeHook();
		hook.writable = true;
		HydrologyScreen screen = this.open(hook, 640, 400);
		screen.selectTab(screen.settingsTab());
		HydrologyScreen.SettingsTab tab = screen.settingsTab();
		long session = screen.model().sessionId(), view = screen.session().viewId();
		screen.tick();
		assertEquals(HydrologyScreen.SettingsTab.IdleAccess.WAITING, tab.idleAccess(true), "nothing to change before the server reports");
		for (AbstractWidget control : tab.idleControls()) assertFalse(control.active);

		hook.status = status(session, view, 1, IdleReason.ELIGIBLE, 2, -1);
		screen.tick();
		for (AbstractWidget control : tab.idleControls()) assertTrue(control.active, control.getClass().getSimpleName() + " can be changed");
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_TARGET_TOOLTIP), keys(message(tab.idleTarget)));
		assertEquals(HydrologyScreen.SettingsTab.IdleAccess.OPERATORS_ONLY, tab.idleAccess(false), "without control authority");

		assertTrue(tab.idleTarget.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT, 0, 0));
		assertEquals(1, hook.sent.size(), "one step, one write");
		IdleSettingsV2 sent = hook.sent.getFirst();
		assertEquals(session, sent.sessionId());
		assertEquals(List.of(true, 31, 40, 3), List.of(sent.enabled(), sent.targetMspt(), sent.cpuDutyPercent(), sent.neighbourCount()),
			"all four go together, the changed one with the others as shown");
		for (AbstractWidget control : tab.idleControls()) assertFalse(control.active, "the controls wait for the answer");

		hook.status = status(session, view, 1, IdleReason.ELIGIBLE, 2, -1);
		screen.tick();
		assertEquals(31, tab.idleTarget.intValue(), "the sent value stays while the answer is out");
		screen.session().accept(new HydrologyUpdate(session, 0, 50, sent.result(HydrologyUpdate.Result.APPLIED)));
		screen.tick();
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_LINE, RTFTranslationKeys.GUI_HYDROLOGY_IDLE, RTFTranslationKeys.GUI_HYDROLOGY_RESULT_PREFIX + "APPLIED"),
			keys(screen.feedback().message()), "the result line names idle generation and the answer");
		assertEquals(HydrologyControls.Tone.DONE, screen.feedback().tone());
		assertEquals(31, tab.idleTarget.intValue(), "the status the write was sent from does not undo it");
		hook.status = new RuntimeStatusV2(session, view, 2, new IdleSettings(true, false, 31, 40, 3, 0),
			new IdleAdmission(IdleReason.ELIGIBLE, 2, -1, -1, -1), new HeapMetrics(0, 0, 0, 0));
		screen.tick();
		assertEquals(31, tab.idleTarget.intValue(), "a newer status shows what the server holds");

		tab.idleEnabled.onPress();
		IdleSettingsV2 off = hook.sent.getLast();
		assertFalse(off.enabled(), "the toggle sends the other state with the shown values");
		assertEquals(31, off.targetMspt());
		screen.session().accept(new HydrologyUpdate(session, 0, 51, off.result(HydrologyUpdate.Result.DENIED)));
		screen.tick();
		assertEquals(HydrologyControls.Tone.REFUSED, screen.feedback().tone());
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_PREFIX + "DENIED", keys(screen.feedback().message()).getLast());
		hook.status = new RuntimeStatusV2(session, view, 3, new IdleSettings(true, false, 31, 40, 3, 0),
			new IdleAdmission(IdleReason.ELIGIBLE, 2, -1, -1, -1), new HeapMetrics(0, 0, 0, 0));
		screen.tick();
		assertEquals(CommonComponents.OPTION_ON, args(tab.idleEnabled.getMessage(), RTFTranslationKeys.GUI_HYDROLOGY_IDLE_ENABLED)[0],
			"after a refusal, the next status shows the server's value again");
	}

	@Test
	void eachAnswerToTheIdleWriteHasItsLine() {
		HydrologyControls controls = new HydrologyControls(new AtomicLong()::incrementAndGet);
		for (HydrologyUpdate.Result code : List.of(HydrologyUpdate.Result.APPLIED, HydrologyUpdate.Result.DENIED, HydrologyUpdate.Result.UNAVAILABLE,
			HydrologyUpdate.Result.CAPACITY, HydrologyUpdate.Result.PERSISTENCE_FAILED)) {
			IdleSettingsV2 request = controls.sendIdle(7, true, 35, 25, 2, 1_000);
			assertTrue(controls.waitingIdle());
			assertTrue(controls.accept(request.result(code), 7, 2_000), code + " belongs to the write");
			assertFalse(controls.waitingIdle());
			assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_PREFIX + code.name(), keys(controls.feedback().message()).getLast());
			assertEquals(code == HydrologyUpdate.Result.APPLIED ? HydrologyControls.Tone.DONE : HydrologyControls.Tone.REFUSED, controls.feedback().tone());
		}
		controls.sendIdle(7, true, 35, 25, 2, 1_000);
		controls.tick(1_000 + HydrologyControls.ANSWER_TIMEOUT_MILLIS);
		assertFalse(controls.waitingIdle(), "an unanswered write gives up");
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_NO_ANSWER), keys(controls.feedback().message()));
	}

	// A short screen shows the idle controls that lie wholly in the column and leaves the rest out until it scrolls to them.
	@Test
	void aShortScreenLeavesTheIdleBlockOut() {
		HydrologyScreen screen = this.open(new RuntimeHook(), 320, 240);
		screen.selectTab(screen.settingsTab());
		var body = screen.layout().body();
		boolean cut = false;
		for (AbstractWidget control : screen.settingsTab().idleControls()) {
			boolean inside = control.getY() >= body.y() && control.getBottom() <= body.bottom();
			assertEquals(inside, control.visible, control.getRectangle() + " in " + body);
			cut |= !inside;
		}
		assertTrue(cut, "some of the idle block lies below the column");
		assertTrue(screen.settingsTab().idle.visible, "the worker sliders stay");
	}

	@Test
	void theArrivalLineSaysWhatTheServerDoesAndHowLongThePlayerWaited() {
		List<Component> shown = new ArrayList<>();
		ArrivalDisplay display = new ArrivalDisplay(shown::add);
		Object connection = new Object();
		display.accept(connection, arrival(4, 1, ArrivalState.QUEUED, ArrivalReason.WAITING_FOR_SLOT, 2_000), 10_000);
		assertEquals(1, shown.size());
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_QUEUED, key(shown.getLast()));
		assertEquals("0:02", args(shown.getLast(), RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_QUEUED)[0], "the server's count since it accepted");
		display.tick(connection, 10_500);
		assertEquals(1, shown.size(), "renewed once a second, not every frame");
		display.tick(connection, 11_000);
		assertEquals("0:03", args(shown.getLast(), RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_QUEUED)[0], "carried on by the client's clock");

		display.accept(connection, arrival(4, 2, ArrivalState.SOLVING, ArrivalReason.NONE, 5_000), 13_000);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING, key(shown.getLast()));
		display.accept(connection, arrival(4, 1, ArrivalState.QUEUED, ArrivalReason.WAITING_FOR_SLOT, 2_000), 13_100);
		display.accept(connection, arrival(3, 9, ArrivalState.CANCELLED, ArrivalReason.SUPERSEDED, 0), 13_100);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING, key(shown.getLast()), "an older step or an older move changes nothing");

		int before = shown.size();
		display.accept(connection, arrival(4, 3, ArrivalState.TRANSFERRED, ArrivalReason.NONE, 9_000), 17_000);
		display.tick(connection, 30_000);
		assertEquals(before, shown.size(), "an arrival needs no line, and nothing is renewed after it");

		display.accept(connection, arrival(5, 1, ArrivalState.SOLVING, ArrivalReason.NONE, 0), 40_000);
		int during = shown.size();
		display.tick(new Object(), 42_000);
		assertEquals(during, shown.size(), "a new connection forgets the old one's move");
	}

	@Test
	void eachEndOfAMoveHasItsLineOrNone() {
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_PREPARING, key(ArrivalDisplay.message(arrival(1, 1, ArrivalState.ACCEPTED, ArrivalReason.NONE, 0), 0)));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_PREPARING, key(ArrivalDisplay.message(arrival(1, 1, ArrivalState.LOCATING, ArrivalReason.NONE, 0), 0)));
		Component generating = ArrivalDisplay.message(counted(1, 1, ArrivalState.GENERATING, 62_000, 2, 2, 0), 62_000);
		assertEquals("1:02", args(generating, RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_GENERATING)[0], "nothing is computed any more, so no landmass is counted");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_READY, key(ArrivalDisplay.message(arrival(1, 1, ArrivalState.READY, ArrivalReason.NONE, 0), 0)));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_CANCELLED, key(ArrivalDisplay.message(arrival(1, 1, ArrivalState.CANCELLED, ArrivalReason.PLAYER_CANCELLED, 0), 0)));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_TIMEOUT, key(ArrivalDisplay.message(arrival(1, 1, ArrivalState.CANCELLED, ArrivalReason.TIMEOUT, 0), 0)));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_STOPPED, key(ArrivalDisplay.message(arrival(1, 1, ArrivalState.CANCELLED, ArrivalReason.DESTINATION_UNAVAILABLE, 0), 0)),
			"stepping out of a portal stops the preparation; nothing failed");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_REJECTED, key(ArrivalDisplay.message(arrival(1, 1, ArrivalState.FAILED, ArrivalReason.TRANSFER_REJECTED, 0), 0)));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_FAILED, key(ArrivalDisplay.message(arrival(1, 1, ArrivalState.FAILED, ArrivalReason.DESTINATION_UNAVAILABLE, 0), 0)));
		assertNull(ArrivalDisplay.message(arrival(1, 1, ArrivalState.CANCELLED, ArrivalReason.SUPERSEDED, 0), 0));
		assertNull(ArrivalDisplay.message(arrival(1, 1, ArrivalState.CANCELLED, ArrivalReason.WORLD_CLOSED, 0), 0));
		assertNull(ArrivalDisplay.message(arrival(1, 1, ArrivalState.TRANSFERRED, ArrivalReason.NONE, 0), 0));
	}

	// The coordinator's example for 27 Nov: 正在计算目的地的水文：37/118（已等待 1:02）, with the estimate when the server has one.
	@Test
	void theArrivalLineCountsTheLandmassesTheDestinationNeeds() {
		Component solving = ArrivalDisplay.message(counted(1, 1, ArrivalState.SOLVING, 62_000, 37, 118, HydrologyTelemetryPayloads.UNKNOWN), 62_000);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING_COUNTED, key(solving));
		assertEquals(List.of(37, 118, "1:02"), List.of(args(solving, RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING_COUNTED)));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_PREPARING_COUNTED,
			key(ArrivalDisplay.message(counted(1, 1, ArrivalState.LOCATING, 0, 0, 3, HydrologyTelemetryPayloads.UNKNOWN), 0)));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_QUEUED_COUNTED,
			key(ArrivalDisplay.message(counted(1, 1, ArrivalState.QUEUED, 0, 2, 3, HydrologyTelemetryPayloads.UNKNOWN), 0)));

		Component estimated = ArrivalDisplay.message(counted(1, 1, ArrivalState.SOLVING, 62_000, 37, 118, 40_000), 62_000);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING_COUNTED_ETA, key(estimated));
		assertEquals(List.of(37, 118, "1:02", "0:40"), List.of(args(estimated, RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING_COUNTED_ETA)));
		assertEquals("0:01", args(ArrivalDisplay.message(counted(1, 1, ArrivalState.SOLVING, 0, 117, 118, 400), 0),
			RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING_COUNTED_ETA)[3], "the last second left is not shown as none");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_PREPARING_COUNTED_ETA,
			key(ArrivalDisplay.message(counted(1, 1, ArrivalState.ACCEPTED, 0, 1, 3, 9_000), 0)));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_QUEUED_COUNTED_ETA,
			key(ArrivalDisplay.message(counted(1, 1, ArrivalState.QUEUED, 0, 1, 3, 9_000), 0)));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING_COUNTED,
			key(ArrivalDisplay.message(counted(1, 1, ArrivalState.SOLVING, 0, 118, 118, 0), 0)), "everything counted is ready: no estimate");

		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING,
			key(ArrivalDisplay.message(counted(1, 1, ArrivalState.SOLVING, 0, HydrologyTelemetryPayloads.UNKNOWN, HydrologyTelemetryPayloads.UNKNOWN, 5_000), 0)),
			"without a count, the line stays as it was, estimate or not");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING,
			key(ArrivalDisplay.message(counted(1, 1, ArrivalState.SOLVING, 0, 4, HydrologyTelemetryPayloads.UNKNOWN, HydrologyTelemetryPayloads.UNKNOWN), 0)),
			"a total still unknown shows no count");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING,
			key(ArrivalDisplay.message(counted(1, 1, ArrivalState.SOLVING, 0, 0, 0, 0), 0)), "a destination whose land is all usable shows no 0/0");
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_READY,
			key(ArrivalDisplay.message(counted(1, 1, ArrivalState.READY, 0, 118, 118, 0), 0)), "a ready destination needs no count");
	}

	@Test
	void theEstimateCountsDownUntilTheServerSendsANewOne() {
		List<Component> shown = new ArrayList<>();
		ArrivalDisplay display = new ArrivalDisplay(shown::add);
		Object connection = new Object();
		String eta = RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING_COUNTED_ETA;
		display.accept(connection, counted(6, 1, ArrivalState.SOLVING, 62_000, 37, 118, 40_000), 10_000);
		assertEquals(List.of(37, 118, "1:02", "0:40"), List.of(args(shown.getLast(), eta)));
		display.tick(connection, 11_000);
		assertEquals(List.of(37, 118, "1:03", "0:39"), List.of(args(shown.getLast(), eta)), "both times move on the client's clock");
		display.tick(connection, 12_400);
		assertEquals(List.of("1:04", "0:38"), List.of(args(shown.getLast(), eta)).subList(2, 4), "37.6 s left reads 0:38");

		display.accept(connection, counted(6, 2, ArrivalState.SOLVING, 65_000, 38, 120, 30_000), 13_000);
		assertEquals(List.of(38, 120, "1:05", "0:30"), List.of(args(shown.getLast(), eta)), "a newer message replaces the count and the estimate");
		display.tick(connection, 43_000);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING_COUNTED, key(shown.getLast()), "a spent estimate leaves the line");
		assertEquals(List.of(38, 120, "1:35"), List.of(args(shown.getLast(), RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING_COUNTED)));
	}

	static ArrivalStatusV2 counted(long event, long sequence, ArrivalState state, long queuedMillis, int ready, int needed, long etaMillis) {
		return new ArrivalStatusV2(event, sequence, ResourceLocation.withDefaultNamespace("overworld"), 2000.5, 80, 2000.5, state, ArrivalReason.NONE,
			queuedMillis, etaMillis, ready, needed, !state.terminal());
	}

	static ArrivalStatusV2 arrival(long event, long sequence, ArrivalState state, ArrivalReason reason, long queuedMillis) {
		return new ArrivalStatusV2(event, sequence, ResourceLocation.withDefaultNamespace("the_nether"), 10.5, 64, -20.5, state, reason, queuedMillis,
			HydrologyTelemetryPayloads.UNKNOWN, !state.terminal());
	}

	private HydrologyScreen open(HydrologyScreenHook hook, int width, int height) {
		HydrologyScreen screen = new HydrologyScreen(null, hook, HydrologyLimits.TILE_BLOCKS / 2.0D, HydrologyLimits.TILE_BLOCKS / 2.0D, this.clock::get);
		screen.width = width;
		screen.height = height;
		screen.font = HydrologyScreenTest.font();
		screen.init();
		return screen;
	}

	private static void run(List<Runnable> gameThread) {
		while (!gameThread.isEmpty()) {
			List<Runnable> now = List.copyOf(gameThread);
			gameThread.clear();
			now.forEach(Runnable::run);
		}
	}

	private static String key(Component component) {
		return ((TranslatableContents) component.getContents()).getKey();
	}

	// The translation keys of a component and its parts, in order.
	private static List<String> keys(Component component) {
		List<String> keys = new ArrayList<>();
		collect(component, keys);
		return keys;
	}

	private static void collect(Object part, List<String> keys) {
		if (part instanceof Component component) {
			if (component.getContents() instanceof TranslatableContents translatable) {
				keys.add(translatable.getKey());
				for (Object arg : translatable.getArgs()) collect(arg, keys);
			}
			for (Component sibling : component.getSiblings()) collect(sibling, keys);
		}
	}

	// The arguments of the part with this key.
	private static Object[] args(Component component, String key) {
		if (component.getContents() instanceof TranslatableContents translatable) {
			if (translatable.getKey().equals(key)) return translatable.getArgs();
			for (Object arg : translatable.getArgs()) {
				if (arg instanceof Component inner) {
					Object[] found = args(inner, key);
					if (found != null) return found;
				}
			}
		}
		for (Component sibling : component.getSiblings()) {
			Object[] found = args(sibling, key);
			if (found != null) return found;
		}
		return null;
	}

	private static Component message(AbstractWidget widget) {
		try {
			var field = net.minecraft.client.gui.components.Tooltip.class.getDeclaredField("message");
			field.setAccessible(true);
			return (Component) field.get(widget.getTooltip());
		} catch (ReflectiveOperationException failure) {
			throw new AssertionError(failure);
		}
	}

	/** The fixture, plus a detailed status the test sets, and an idle write when the test says the server takes one. */
	private static final class RuntimeHook implements HydrologyScreenHook, RuntimeStatusSource, IdleSettingsTarget {
		final RecordingHook inner = new RecordingHook();
		@Nullable
		RuntimeStatusV2 status;
		boolean writable;
		final List<IdleSettingsV2> sent = new ArrayList<>();

		@Override
		public boolean acceptsIdleSettings() {
			return this.writable;
		}

		@Override
		public void sendIdleSettings(IdleSettingsV2 request) {
			this.sent.add(request);
		}

		@Override
		public RuntimeStatusV2 runtime(long viewId) {
			return this.status != null && this.status.viewId() == viewId ? this.status : null;
		}

		@Override
		public HydrologyAvailability availability() {
			return this.inner.availability();
		}

		@Override
		public AutoCloseable subscribeUpdates(Consumer<HydrologyUpdate> listener) {
			return this.inner.subscribeUpdates(listener);
		}

		@Override
		public void requestStatus(HydrologyStatusRequest request) {
			this.inner.requestStatus(request);
		}

		@Override
		public void sendControl(HydrologyControlRequest request) {
			this.inner.sendControl(request);
		}

		@Override
		public void acceptUpdate(HydrologyUpdate update) {
			this.inner.acceptUpdate(update);
		}
	}
}
