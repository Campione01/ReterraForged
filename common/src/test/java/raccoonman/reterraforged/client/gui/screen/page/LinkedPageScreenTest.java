package raccoonman.reterraforged.client.gui.screen.page;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The footer: Love's action button left of "<<", the navigation lock, and a Done that may keep the screen open. */
class LinkedPageScreenTest {

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aPageWithoutFooterActionKeepsTodaysFooter() {
		FakePage page = new FakePage();
		FakeScreen screen = new FakeScreen(page);
		screen.init();
		assertNull(screen.footerActionButton);
		List<GuiEventListener> children = new ArrayList<>(screen.children());
		assertEquals(List.of(screen.cancelButton, screen.doneButton, screen.previousButton, screen.nextButton), children, "the four footer buttons, nothing else");
		assertEquals(200 - (50 * 2 + 2 * 3), screen.previousButton.getX());
		assertEquals(200 + 50 + 2 * 3, screen.nextButton.getX());
		assertEquals(200 - 50 - 2, screen.cancelButton.getX());
		assertEquals(200 + 2, screen.doneButton.getX());
		assertEquals(300 - 25, screen.doneButton.getY());
		screen.updateFooter();
		assertFalse(screen.previousButton.active, "no previous page");
		assertTrue(screen.nextButton.active && screen.cancelButton.active && screen.doneButton.active);
		assertTrue(screen.shouldCloseOnEsc());

		screen.doneButton.onPress();
		assertEquals(1, page.done.get());
		assertEquals(1, page.closed.get(), "Done closes the screen as before");
	}

	@Test
	void theFooterActionSitsLeftOfPreviousAndTheLockHoldsEveryExit() {
		FakePage page = new FakePage();
		AtomicInteger pressed = new AtomicInteger();
		AtomicBoolean actionActive = new AtomicBoolean(true);
		page.action = new LinkedPageScreen.FooterAction(() -> Component.literal(page.locked ? "Cancel" : "Start"), (button) -> pressed.incrementAndGet(), actionActive::get);
		FakeScreen screen = new FakeScreen(page);
		screen.init();
		Button action = screen.footerActionButton;
		assertTrue(action != null && screen.children().contains(action));
		assertEquals(50, action.getWidth());
		assertEquals(screen.previousButton.getX(), action.getX() + action.getWidth() + 2, "immediately left of <<");
		assertEquals(screen.previousButton.getY(), action.getY());

		page.locked = true;
		actionActive.set(false);
		screen.updateFooter();
		assertFalse(screen.previousButton.active || screen.nextButton.active || screen.cancelButton.active || screen.doneButton.active, "navigation locked");
		assertFalse(screen.shouldCloseOnEsc(), "Escape is locked too");
		assertEquals("Cancel", action.getMessage().getString());
		assertFalse(action.active);

		page.locked = false;
		actionActive.set(true);
		screen.updateFooter();
		assertTrue(screen.nextButton.active && screen.cancelButton.active && screen.doneButton.active && action.active);
		assertFalse(screen.previousButton.active, "still no previous page");
		action.onPress();
		assertEquals(1, pressed.get());

		screen.locked = true;
		screen.updateFooter();
		assertFalse(screen.doneButton.active, "the screen's own lock (publication) holds the footer as well");
	}

	@Test
	void theFooterActionShowsTheHelpOfItsCurrentLabel() {
		FakePage page = new FakePage();
		Component startHelp = Component.literal("Computes the landscape");
		Component cancelHelp = Component.literal("Stops the calculation");
		page.action = new LinkedPageScreen.FooterAction(() -> Component.literal(page.locked ? "Cancel" : "Start"), (button) -> {}, () -> true,
			() -> page.locked ? cancelHelp : startHelp);
		FakeScreen screen = new FakeScreen(page);
		screen.init();
		Button action = screen.footerActionButton;
		assertEquals(startHelp, screen.footerActionHelp, "the help of Start");
		var startTooltip = action.getTooltip();
		assertTrue(startTooltip != null, "Start has a tooltip");
		screen.updateFooter();
		assertTrue(startTooltip == action.getTooltip(), "the tooltip is kept while the label stays");

		page.locked = true;
		screen.updateFooter();
		assertEquals(cancelHelp, screen.footerActionHelp, "the help follows the label to Cancel");
		assertTrue(startTooltip != action.getTooltip(), "a new tooltip for the new label");

		page.action = new LinkedPageScreen.FooterAction(() -> Component.literal("Start"), (button) -> {}, () -> true);
		screen.init();
		assertNull(screen.footerActionButton.getTooltip(), "an action without help has no tooltip");
	}

	@Test
	void theWidestTranslatedLabelSetsStableWidthWithoutMovingNavigation() {
		FakePage page = new FakePage();
		page.labels = List.of(Component.literal("Start Calculation"), Component.literal("Recalculate"),
			Component.literal("Cancel Calculation"), Component.literal("Cancelling..."));
		page.action = new LinkedPageScreen.FooterAction(() -> page.locked ? page.labels.get(3) : page.labels.getFirst(),
			button -> {}, () -> true);
		FakeScreen screen = new FakeScreen(page);
		screen.width = 640;
		screen.font = new Font(id -> null, false) {
			@Override
			public int width(FormattedText text) {
				return text.getString().length() * 6;
			}
		};
		screen.init();
		Button action = screen.footerActionButton;
		assertEquals(112, action.getWidth(), "Cancel Calculation is widest (108 px), plus 4 px of insets");
		assertEquals(214, screen.previousButton.getX());
		assertEquals(376, screen.nextButton.getX());
		assertEquals(268, screen.cancelButton.getX());
		assertEquals(322, screen.doneButton.getX());
		assertEquals(214, action.getX() + action.getWidth() + 2);

		page.locked = true;
		screen.updateFooter();
		assertEquals("Cancelling...", action.getMessage().getString());
		assertEquals(112, action.getWidth());
		assertEquals(100, action.getX());
	}

	@Test
	void narrowFooterUsesOnscreenSpaceWithoutMovingNavigation() {
		var layout = FooterActionLayout.centered(320, 50, 2, 112);
		assertEquals(0, layout.actionX());
		assertEquals(52, layout.buttonWidth());
		assertEquals(54, layout.previousX());
		assertEquals(layout.previousX(), layout.actionX() + layout.buttonWidth() + layout.padding());
		assertEquals(50, FooterActionLayout.centered(640, 50, 2, 20).buttonWidth());
	}

	@Test
	void outsideTheLockTheFooterButtonsBelongToThePage() {
		// The preset list: nothing selected when the page opens, ">>" and Done enabled by a selection, disabled again without one.
		FakePage page = new FakePage();
		page.hasNext = false;
		FakeScreen screen = new FakeScreen(page);
		screen.init();
		screen.doneButton.active = false;
		screen.updateFooter();
		assertFalse(screen.nextButton.active || screen.doneButton.active, "nothing selected yet");

		screen.nextButton.active = true;
		screen.doneButton.active = true;
		screen.updateFooter();
		screen.updateFooter();
		assertTrue(screen.nextButton.active && screen.doneButton.active, "a frame must not take back what the page enabled");

		screen.nextButton.active = false;
		screen.doneButton.active = false;
		screen.updateFooter();
		assertFalse(screen.nextButton.active || screen.doneButton.active, "nor hand back what the page disabled");
		assertTrue(screen.cancelButton.active);
	}

	@Test
	void theLockHandsTheFooterBackAsThePageLeftIt() {
		FakePage page = new FakePage();
		page.hasNext = false;
		FakeScreen screen = new FakeScreen(page);
		screen.init();
		screen.nextButton.active = true;
		screen.doneButton.active = false;

		page.locked = true;
		screen.updateFooter();
		screen.updateFooter();
		assertFalse(screen.previousButton.active || screen.nextButton.active || screen.cancelButton.active || screen.doneButton.active, "navigation locked");

		page.locked = false;
		screen.updateFooter();
		assertTrue(screen.nextButton.active && screen.cancelButton.active, "the page had enabled >>");
		assertFalse(screen.doneButton.active, "the page had disabled Done");
		assertFalse(screen.previousButton.active, "no previous page");
	}

	@Test
	void aRebuildDuringTheLockLocksTheNewButtonsAndReturnsTheirOwnState() {
		FakePage page = new FakePage();
		FakeScreen screen = new FakeScreen(page);
		screen.init();
		page.locked = true;
		screen.updateFooter();
		Button firstNext = screen.nextButton;

		// A window resize rebuilds the widgets while the page is still computing.
		screen.init();
		assertTrue(screen.nextButton != firstNext, "new buttons");
		screen.doneButton.active = false;
		screen.updateFooter();
		assertFalse(screen.previousButton.active || screen.nextButton.active || screen.cancelButton.active || screen.doneButton.active, "still locked");

		page.locked = false;
		screen.updateFooter();
		assertTrue(screen.nextButton.active && screen.cancelButton.active, "the rebuilt page has a next page");
		assertFalse(screen.doneButton.active, "and had disabled Done");
	}

	@Test
	void aDoneThatReturnsFalseKeepsTheScreenOpen() {
		FakePage page = new FakePage();
		page.closeOnDone = false;
		FakeScreen screen = new FakeScreen(page);
		screen.init();
		screen.doneButton.onPress();
		assertEquals(1, page.done.get());
		assertEquals(0, page.closed.get());
	}

	@Test
	void doneClosesThroughItsOwnHookWhileCancelAndEscapeClose() {
		FakePage page = new FakePage();
		FakeScreen screen = new FakeScreen(page);
		screen.init();
		screen.doneButton.onPress();
		assertEquals(1, screen.closedAfterDone, "Done closes through closeAfterDone");
		assertEquals(0, screen.plainCloses, "not through onClose, which would ask about unsaved changes");
		screen.cancelButton.onPress();
		assertTrue(screen.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0));
		assertEquals(2, screen.plainCloses, "Cancel and Escape reach onClose");
		assertEquals(1, screen.closedAfterDone);
	}

	static final class FakeScreen extends LinkedPageScreen {
		boolean locked;
		int closedAfterDone;
		int plainCloses;
		private boolean closingAfterDone;

		@Override
		protected void closeAfterDone() {
			this.closedAfterDone++;
			this.closingAfterDone = true;
			try {
				super.closeAfterDone();
			} finally {
				this.closingAfterDone = false;
			}
		}

		@Override
		public void onClose() {
			if (!this.closingAfterDone) {
				this.plainCloses++;
			}
			super.onClose();
		}

		FakeScreen(Page page) {
			this.currentPage = page;
			this.width = 400;
			this.height = 300;
		}

		@Override
		protected boolean interactionLocked() {
			return this.locked;
		}
	}

	static final class FakePage implements LinkedPageScreen.Page {
		final AtomicInteger done = new AtomicInteger();
		final AtomicInteger closed = new AtomicInteger();
		boolean closeOnDone = true;
		boolean locked;
		boolean hasNext = true;
		LinkedPageScreen.FooterAction action;
		List<Component> labels = List.of();

		@Override
		public Component title() {
			return Component.literal("page");
		}

		@Override
		public void init() {
		}

		@Override
		public Optional<LinkedPageScreen.Page> previous() {
			return Optional.empty();
		}

		@Override
		public Optional<LinkedPageScreen.Page> next() {
			return this.hasNext ? Optional.of(new FakePage()) : Optional.empty();
		}

		@Override
		public Optional<LinkedPageScreen.FooterAction> footerAction() {
			return Optional.ofNullable(this.action);
		}

		@Override
		public List<Component> footerActionLabels() {
			return this.labels;
		}

		@Override
		public boolean navigationLocked() {
			return this.locked;
		}

		@Override
		public void onClose() {
			this.closed.incrementAndGet();
		}

		@Override
		public boolean onDone() {
			this.done.incrementAndGet();
			return this.closeOnDone;
		}
	}
}
