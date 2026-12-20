package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The Export button beside Done, and the fixed set's reason on the guest page. */
class HydrologyExportTest {
	private final AtomicLong clock = new AtomicLong(50_000);

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void anOperatorExportsThroughTheCommandAndTheButtonRestsWhileTheNoteShows() {
		var channel = new Channel(true);
		HydrologyScreen screen = this.open(new RecordingHook(), channel);
		var export = screen.exportButton();
		assertTrue(export.visible, "an operator sees Export");
		assertTrue(export.active);
		var done = screen.doneButton();
		assertEquals(export.getRight() + 6, done.getX(), "Export sits 6 px left of Done");
		assertEquals(done.getY(), export.getY());
		assertEquals(640 - done.getRight(), export.getX(), "the two are centred together");

		export.onPress();
		assertEquals(List.of(HydrologyScreen.EXPORT_COMMAND), channel.sent);
		assertEquals("rtf hydrology export", HydrologyScreen.EXPORT_COMMAND, "the operator command the server registers");
		var feedback = screen.feedback();
		assertNotNull(feedback);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_EXPORT_SENT, key(feedback.message()));
		assertFalse(export.active, "no second export while the note shows");

		this.clock.addAndGet(HydrologyControls.FEEDBACK_MILLIS);
		screen.tick();
		assertTrue(export.active);
	}

	@Test
	void withoutTheCommandThereIsNoExport() {
		HydrologyScreen guest = this.open(RecordingHook.guest(), new Channel(false));
		assertFalse(guest.exportButton().visible, "the server sent no export node to this player");
		HydrologyScreen operator = this.open(new RecordingHook(), new Channel(false));
		assertFalse(operator.exportButton().visible);
		assertFalse(HydrologyScreen.exportPermitted(null), "no connection");
	}

	// A fixed set's page has no settings, so even its operator gets the guest page; it says why, and Export stays for the operator.
	@Test
	void aFixedSetSaysWhyAndItsOperatorCanStillExport() {
		HydrologyScreen screen = this.open(fixedSet(), new Channel(true));
		assertEquals(HydrologyScreenModel.Access.GUEST, screen.model().access());
		assertTrue(screen.model().fixedSet());
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_STATUS_FIXED_SET, key(HydrologyScreen.guestStatus(true)));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_STATUS_VIEW_ONLY, key(HydrologyScreen.guestStatus(false)));
		assertTrue(screen.exportButton().visible, "a fixed set's operator can export its coverage");
		HydrologyScreen guest = this.open(fixedSet(), new Channel(false));
		assertFalse(guest.exportButton().visible);
	}

	// A fixed set computes nothing during play: no one gets a greyed Pause that only says it is for operators.
	@Test
	void aFixedSetHasNoPause() {
		assertFalse(this.open(fixedSet(), new Channel(true)).pauseButton().visible, "its operator");
		assertFalse(this.open(fixedSet(), new Channel(false)).pauseButton().visible, "a guest");
		assertTrue(this.open(RecordingHook.guest(), new Channel(false)).pauseButton().visible, "a guest of a computing world still reads the state");
		assertTrue(this.open(new RecordingHook(), new Channel(true)).pauseButton().visible, "an operator of a computing world pauses");
	}

	// Minecraft's GUI is never narrower than 320: Export is never hidden for room, and the pair stays centred and whole.
	@Test
	void exportStaysReachableOnANarrowScreen() {
		for (int[] size : new int[][] { { 320, 240 }, { 360, 240 }, { 400, 240 }, { 427, 240 }, { 480, 270 }, { 640, 400 }, { 768, 480 }, { 960, 600 } }) {
			HydrologyScreen screen = this.open(new RecordingHook(), new Channel(true), size[0], size[1]);
			var export = screen.exportButton();
			var done = screen.doneButton();
			String where = size[0] + "x" + size[1] + " export " + export.getRectangle() + " done " + done.getRectangle();
			assertTrue(export.visible, where);
			assertEquals(screen.layout().footer().export(), rect(export), where);
			assertEquals(screen.layout().footer().donePaired(), rect(done), where);
			assertTrue(export.getX() >= 0 && done.getRight() <= size[0] && export.getRight() < done.getX(), where);
			assertTrue(Math.abs(export.getX() - (size[0] - done.getRight())) <= 1, "the pair stays centred: " + where);
			assertTrue(export.getWidth() >= 76, where);
		}
		var reference = this.open(new RecordingHook(), new Channel(true), 768, 480);
		assertEquals(new HydrologyLayout.Rect(277, 453, 88, 20), rect(reference.exportButton()));
		assertEquals(new HydrologyLayout.Rect(371, 453, 120, 20), rect(reference.doneButton()));
	}

	// Without the export node Done stands alone in the middle; while the first page is awaited it keeps Export's place, so it does
	// not move when the page comes.
	@Test
	void doneStandsAloneWithoutExportAndKeepsItsPlaceUntilThePageComes() {
		HydrologyScreen alone = this.open(new RecordingHook(), new Channel(false), 768, 480);
		assertEquals(new HydrologyLayout.Rect(324, 453, 120, 20), rect(alone.doneButton()));
		List<Runnable> gameThread = new ArrayList<>();
		HydrologyScreen waiting = this.open(new RecordingHook(gameThread::add, body -> body), new Channel(true), 768, 480);
		assertEquals(HydrologyScreen.Mode.WAITING, waiting.mode());
		assertFalse(waiting.exportButton().visible, "nothing to export before the page");
		var before = rect(waiting.doneButton());
		assertEquals(waiting.layout().footer().donePaired(), before);
		List.copyOf(gameThread).forEach(Runnable::run);
		waiting.tick();
		assertEquals(HydrologyScreen.Mode.OPERATOR, waiting.mode());
		assertTrue(waiting.exportButton().visible);
		assertEquals(before, rect(waiting.doneButton()), "Done did not move");
	}

	private static HydrologyLayout.Rect rect(net.minecraft.client.gui.components.AbstractWidget widget) {
		return new HydrologyLayout.Rect(widget.getX(), widget.getY(), widget.getWidth(), widget.getHeight());
	}

	private HydrologyScreen open(RecordingHook hook, Channel channel) {
		return this.open(hook, channel, 640, 400);
	}

	private HydrologyScreen open(RecordingHook hook, Channel channel, int width, int height) {
		HydrologyScreen screen = new HydrologyScreen(null, hook, HydrologyLimits.TILE_BLOCKS / 2.0D, HydrologyLimits.TILE_BLOCKS / 2.0D, this.clock::get);
		screen.exportChannel = channel;
		screen.width = width;
		screen.height = height;
		screen.font = HydrologyScreenTest.font();
		screen.init();
		return screen;
	}

	private static RecordingHook fixedSet() {
		return new RecordingHook(Runnable::run, body -> switch (body) {
			case HydrologySnapshot page -> new HydrologySnapshot(page.activity(), null, List.of(), null, true, List.of(), List.of(), true, List.of(), true);
			case HydrologyUpdate.ControlResult result -> new HydrologyUpdate.ControlResult(result.requestId(), HydrologyUpdate.Result.DENIED, result.key(), 0);
			case HydrologyUpdate.Availability availability -> availability;
			default -> null;
		});
	}

	// The command tree a server sends: with the export node for a player who may run it, without it otherwise.
	private static final class Channel implements HydrologyScreen.ExportChannel {
		private final CommandDispatcher<Object> commands = new CommandDispatcher<>();
		final List<String> sent = new ArrayList<>();

		Channel(boolean permitted) {
			var hydrology = LiteralArgumentBuilder.<Object>literal("hydrology").then(LiteralArgumentBuilder.<Object>literal("status").executes(context -> 1));
			if (permitted) hydrology.then(LiteralArgumentBuilder.<Object>literal("export").executes(context -> 1));
			this.commands.register(LiteralArgumentBuilder.<Object>literal("rtf").then(hydrology));
		}

		@Override
		public @Nullable CommandDispatcher<?> commands() {
			return this.commands;
		}

		@Override
		public boolean send(String command) {
			this.sent.add(command);
			return true;
		}
	}

	private static String key(Component component) {
		return ((TranslatableContents) component.getContents()).getKey();
	}
}
