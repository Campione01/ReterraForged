package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;

/** Before the play connection binds its hook, the screen opened from the mod list says why it has nothing to show. */
class HydrologyClientTest {
	@Test
	void withoutABoundHookTheScreenTellsNoWorldFromAnUnsupportedOne() throws Exception {
		AtomicBoolean connected = new AtomicBoolean();
		HydrologyClient.UnboundHook hook = new HydrologyClient.UnboundHook(connected::get);
		assertEquals(HydrologyAvailability.DISCONNECTED, hook.availability());
		connected.set(true);
		assertEquals(HydrologyAvailability.UNSUPPORTED, hook.availability());
		hook.subscribeUpdates(update -> {
			throw new AssertionError("an unbound hook has nothing to deliver");
		}).close();
		hook.requestStatus(new HydrologyStatusRequest(1, HydrologyStatusRequest.Action.OPEN, null, List.of(), false));
		hook.sendControl(new HydrologyControlRequest(1, 1, new HydrologyControlRequest.SetPaused(true)));
	}

	@Test
	void aLoadersBindingReplacesTheUnboundHook() {
		HydrologyConnectionHookTest.Wire wire = new HydrologyConnectionHookTest.Wire();
		HydrologyConnectionHook bound = HydrologyClient.bind(wire, Runnable::run);
		assertSame(bound, HydrologyClient.hook(), "the screens now speak to the play connection");
		assertEquals(HydrologyAvailability.AVAILABLE, HydrologyClient.hook().availability());
	}

	@Test
	void theBoundConnectionKeepsOneLedgerForEveryScreenAndToastsWhatNoScreenTakes() {
		HydrologyConnectionHookTest.Wire wire = new HydrologyConnectionHookTest.Wire();
		List<Component> toasts = new ArrayList<>();
		HydrologyConnectionHook bound = HydrologyClient.bind(wire, Runnable::run, (where, body, tone) -> toasts.add(body));
		HydrologyRequests ledger = HydrologyClient.requests(bound);
		assertSame(ledger, HydrologyClient.requests(HydrologyClient.hook()), "every screen on the connection shares its ledger");
		HydrologyClient.UnboundHook other = new HydrologyClient.UnboundHook(() -> true);
		assertNotSame(HydrologyClient.requests(other), HydrologyClient.requests(other), "a screen on any other hook keeps its own");
		HydrologyControlRequest.RequestKey at = new HydrologyControlRequest.RequestKey(64, -64, 0);
		ledger.keep(7, new HydrologyControlRequest.Pregenerate(at), 41);
		bound.accept(wire.connection, new HydrologyUpdate(41, 0, 1, new HydrologyUpdate.ControlResult(7, HydrologyUpdate.Result.APPLIED, at, 2)));
		assertEquals(1, toasts.size(), "what no screen takes is toasted");
	}

	// Width in the game's Unicode font at GUI scale: a CJK character is 9, anything else 6.
	private static int width(String text) {
		return text.codePoints().map(c -> c >= 0x2E80 ? 9 : 6).sum();
	}

	// Frame 1119 broke 「…已完成，9」 / 「个陆块就绪」: vanilla's toast splits the whole line at spaces only.
	@Test
	void aToastPutsWhereOnItsFirstLineAndWhatBecameOfItOnTheNext() {
		Locale zh = Locale.SIMPLIFIED_CHINESE;
		assertEquals(List.of("位置 6182, -9833 · 半径 600", "已完成，9 个陆块就绪"),
			HydrologyClient.toastLines("位置 6182, -9833 · 半径 600", "已完成，9 个陆块就绪", HydrologyClientTest::width, HydrologyClient.TOAST_TEXT_WIDTH, zh),
			"zh: where on the first line, the outcome on the second");
		assertEquals(List.of("At 6182, -9833 · radius 600", "done, 9 landmasses ready"),
			HydrologyClient.toastLines("At 6182, -9833 · radius 600", "done, 9 landmasses ready", HydrologyClientTest::width,
				HydrologyClient.TOAST_TEXT_WIDTH, Locale.ENGLISH), "en: where on the first line, the outcome on the second");
	}

	@Test
	void aLongToastLineWrapsWithTheNumberKeptWithItsUnit() {
		record Case(String where, String outcome, Locale locale, String kept) {
		}
		List<Case> cases = List.of(
			new Case("位置 -2548, -9719 · 半径 600", "已取消；已开始的 12 个陆块会继续完成", Locale.SIMPLIFIED_CHINESE, "12 个"),
			new Case("位置 -2548, -9719 · 半径 600", "部分陆块被拒绝，12 个已就绪", Locale.SIMPLIFIED_CHINESE, "12 个"),
			new Case("At -2548, -9719 · radius 600", "some landmasses were refused, 12 ready", Locale.ENGLISH, "12 ready"),
			new Case("At -2548, -9719 · radius 600", "cancelled; 12 already started and will finish", Locale.ENGLISH, "12 already"));
		for (Case c : cases) {
			for (int maxWidth = 60; maxWidth <= HydrologyClient.TOAST_TEXT_WIDTH; maxWidth += 2) {
				List<String> lines = HydrologyClient.toastLines(c.where(), c.outcome(), HydrologyClientTest::width, maxWidth, c.locale());
				int whereLines = HydrologyClient.toastLines(c.where(), "", HydrologyClientTest::width, maxWidth, c.locale()).size() - 1;
				String label = maxWidth + " " + lines;
				assertEquals(c.where().replace(" ", ""), String.join("", lines.subList(0, whereLines)).replace(" ", ""), label + ": where comes first");
				List<String> outcome = lines.subList(whereLines, lines.size());
				assertTrue(outcome.getFirst().startsWith(c.outcome().substring(0, 2)), label + ": the outcome starts its own line");
				for (String line : lines) {
					assertTrue(width(line) <= maxWidth, label + ": every line fits");
				}
				for (int i = 0; i + 1 < outcome.size(); i++) {
					String end = outcome.get(i);
					assertFalse(Character.isDigit(end.codePointBefore(end.length())), label + ": a number keeps its unit");
				}
				assertTrue(String.join("|", outcome).contains(c.kept()), label + ": " + c.kept() + " stays together");
			}
		}
	}

	@Test
	void aScreenOnTheUnboundHookOpensNoView() {
		HydrologyClient.UnboundHook hook = new HydrologyClient.UnboundHook(() -> true);
		HydrologyScreenModel model = new HydrologyScreenModel(hook.availability());
		HydrologyViewSession session = new HydrologyViewSession(hook, 1, model, new HydrologyControls(() -> 1), () -> 0, () -> {});
		session.start(HydrologyViewSessionTest.TILE);
		assertEquals(false, session.isOpen());
		assertEquals(HydrologyAvailability.UNSUPPORTED, model.availability());
		assertEquals(HydrologyScreenModel.Access.NONE, model.access());
	}
}
