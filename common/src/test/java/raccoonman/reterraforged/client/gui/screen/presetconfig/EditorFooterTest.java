package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The footer: Cancel and Done, the computation's button before them, and the lock that holds every way out. */
class EditorFooterTest {
	private static final EditorLayout LAYOUT = EditorLayout.of(640, 400);
	private final AtomicInteger cancelled = new AtomicInteger();
	private final AtomicInteger done = new AtomicInteger();
	private final AtomicInteger pressed = new AtomicInteger();
	private final AtomicBoolean active = new AtomicBoolean(true);
	private final AtomicReference<Component> label = new AtomicReference<>(Component.literal("Start"));
	private final AtomicReference<Component> whyNotDone = new AtomicReference<>();
	private final AtomicReference<Component> help =new AtomicReference<>(Component.literal("Computes the landscape"));

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private EditorFooter footer(boolean computes) {
		var labels = List.<Component>of(Component.literal("Start Calculation"), Component.literal("Cancel Calculation"));
		return new EditorFooter(LAYOUT, font(), this.cancelled::incrementAndGet, this.done::incrementAndGet, this.whyNotDone::get, computes
			? new EditorFooter.Action(this.label::get, labels, button -> this.pressed.incrementAndGet(), this.active::get, this.help::get) : null);
	}

	private static Font font() {
		return new Font(id -> null, false) {
			@Override
			public int width(FormattedText text) {
				return text.getString().length() * 6;
			}
		};
	}

	@Test
	void withoutAComputationThereAreCancelAndDone() {
		var buttons = this.footer(false).buttons();
		assertEquals(2, buttons.size());
		buttons.get(0).onPress();
		assertEquals(1, this.cancelled.get());
		buttons.get(1).onPress();
		assertEquals(1, this.done.get());
	}

	@Test
	void theLockHoldsCancelAndDoneAndGivesThemBack() {
		var footer = this.footer(true);
		var buttons = footer.buttons();
		footer.update(true);
		assertFalse(buttons.get(1).active || buttons.get(2).active);
		assertTrue(buttons.get(0).active, "a computation can be cancelled while it holds the lock");
		this.active.set(false);
		footer.update(true);
		assertFalse(buttons.get(0).active);
		this.active.set(true);
		footer.update(false);
		assertTrue(buttons.stream().allMatch(button -> button.active));
		buttons.get(0).onPress();
		assertEquals(1, this.pressed.get());
	}

	@Test
	void doneIsGreyWithItsReasonAndCancelIsNot() throws Exception {
		var reason = Component.literal("Settings changed");
		this.whyNotDone.set(reason);
		var footer = this.footer(true);
		var cancel = footer.buttons().get(1);
		var done = footer.buttons().get(2);
		assertFalse(done.active, "from the first frame on");
		assertTrue(cancel.active && footer.buttons().getFirst().active);
		assertEquals(reason, RealisticControlsTest.message(done.getTooltip()));
		var tooltip = done.getTooltip();
		footer.update(false);
		assertSame(tooltip, done.getTooltip(), "kept while it says the same");
		this.whyNotDone.set(null);
		footer.update(false);
		assertTrue(done.active);
		assertNull(done.getTooltip());
	}

	@Test
	void theWidthIsThatOfTheWidestLabelAndStays() {
		var footer = this.footer(true);
		var compute = footer.buttons().getFirst();
		assertEquals(116, compute.getWidth(), "Cancel Calculation, 108, and 4 on either side");
		int x = compute.getX();
		this.label.set(Component.literal("Cancel Calculation"));
		footer.update(true);
		assertEquals("Cancel Calculation", compute.getMessage().getString());
		assertEquals(x + " 116", compute.getX() + " " + compute.getWidth());
	}

	@Test
	void theHelpFollowsTheLabel() {
		var footer = this.footer(true);
		var compute = footer.buttons().getFirst();
		var first = compute.getTooltip();
		assertNotNull(first);
		footer.update(false);
		assertSame(first, compute.getTooltip(), "kept while it says the same");
		this.help.set(Component.literal("Stops the calculation"));
		footer.update(true);
		assertNotSame(first, compute.getTooltip());
		this.help.set(null);
		footer.update(false);
		assertNull(compute.getTooltip());
	}
}
