package raccoonman.reterraforged.client.gui.widget;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** Rows of different heights: each stands below the one before it, and the mouse finds the row that is drawn there. */
class WidgetListTest {
	private static final int TOP = 27, HEIGHT = 100, USUAL = 23;
	private static final int[] HEIGHTS = { 14, USUAL, USUAL, 17, 19, 22, USUAL, 16, USUAL };

	private final WidgetList<AbstractWidget> list = new WidgetList<>(null, 334, HEIGHT, TOP, USUAL);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private static WidgetList.Entry<AbstractWidget> row(int height) {
		return new WidgetList.Entry<>(new Label(0, 0, 0, 0, Component.literal("" + height))) {
			@Override
			protected int rowHeight(int usual) {
				return height == USUAL ? usual : height;
			}
		};
	}

	@Test
	void theMouseFindsEveryRowWhereItStandsAtEveryScroll() {
		this.list.setX(12);
		this.list.setRows(308, 10);
		List<WidgetList.Entry<AbstractWidget>> rows = java.util.Arrays.stream(HEIGHTS).mapToObj(WidgetListTest::row).toList();
		this.list.replaceEntries(rows);
		int all = java.util.Arrays.stream(HEIGHTS).sum();
		assertEquals(all - (HEIGHT - 4), this.list.getMaxScroll());
		for (int scroll = 0; scroll <= this.list.getMaxScroll(); scroll++) {
			this.list.setScrollAmount(scroll);
			int top = TOP + 4 - scroll;
			for (int i = 0; i < HEIGHTS.length; i++) {
				assertEquals(top, this.list.getRowTop(i));
				assertEquals(top + HEIGHTS[i], this.list.getRowBottom(i));
				for (int y = Math.max(TOP, top); y < Math.min(TOP + HEIGHT, top + HEIGHTS[i]); y++) assertSame(rows.get(i), this.list.rowAt(100, y));
				top += HEIGHTS[i];
			}
		}
		assertNull(this.list.rowAt(12, TOP + 20), "beside the rows");
		assertNull(this.list.rowAt(100, TOP - 1), "above the list");
	}

	@Test
	void noRowStaysLitOnceTheFocusIsElsewhere() {
		List<WidgetList.Entry<AbstractWidget>> rows = java.util.Arrays.stream(HEIGHTS).mapToObj(WidgetListTest::row).toList();
		// As a list before this one has left them.
		rows.forEach(row -> row.setFocused(row.getWidget()));
		this.list.replaceEntries(rows);
		this.list.letFocusGo();
		assertEquals(List.of(), rows.stream().filter(row -> row.getWidget().isFocused()).toList());
	}

	@Test
	void aClickLeavesTheRowUnderTheMouseAlsoAfterAKey() {
		// As the game's list does it while a key was the last input.
		var list = new WidgetList<AbstractWidget>(null, 334, HEIGHT, TOP, USUAL) {
			@Override
			public void setFocused(@Nullable GuiEventListener row) {
				int index = this.children().indexOf(row);
				if (index >= 0) this.ensureVisible(this.children().get(index));
			}
		};
		var clicks = new AtomicInteger();
		for (int i = 0; i < 10; i++) {
			list.addWidget(new Label(0, 0, 0, 0, Component.literal("" + i)) {
				@Override
				public boolean mouseClicked(double mouseX, double mouseY, int button) {
					clicks.incrementAndGet();
					return true;
				}
			});
		}
		int y = TOP + HEIGHT - 5;
		var row = list.rowAt(100, y);
		list.mouseClicked(100, y, 0);
		assertEquals(1, clicks.get());
		assertSame(row, list.rowAt(100, y));
		assertEquals(0.0D, list.getScrollAmount());
	}

	@Test
	void theSecondPressAfterAScrollTakesNoRowThatHasComeUnderTheMouse() {
		var clock = new AtomicLong(5_000L);
		var list = new WidgetList<AbstractWidget>(null, 334, HEIGHT, TOP, USUAL) {
			@Override
			protected long millis() {
				return clock.get();
			}

			@Override
			public void setFocused(@Nullable GuiEventListener row) {
				// The game's list asks the running game for the last input.
			}
		};
		List<String> clicks = new ArrayList<>();
		for (int i = 0; i < 12; i++) {
			String name = "" + i;
			list.addWidget(new Label(0, 0, 0, 0, Component.literal(name)) {
				@Override
				public boolean mouseClicked(double mouseX, double mouseY, int button) {
					clicks.add(name);
					// The third row opens and brings what belongs to it into view.
					if (name.equals("3") && clicks.size() == 1) list.reveal(list.children().get(3), list.children().get(6));
					return true;
				}
			});
		}
		int y = list.topOf(list.children().get(3)) + 5;
		assertTrue(list.mouseClicked(100, y, 0));
		var there = list.rowAt(100, y);
		assertNotSame(list.children().get(3), there, "it has moved away");
		String now = there.getWidget().getMessage().getString();
		clock.addAndGet(999L);
		assertFalse(list.mouseClicked(100, y, 0));
		assertFalse(list.mouseClicked(103, y, 0), "a hand is not quite still");
		assertEquals(List.of("3"), clicks);
		assertTrue(list.mouseClicked(130, y, 0), "whoever goes there means the row that is there");
		assertEquals(List.of("3", now), clicks);
		assertTrue(list.mouseClicked(100, list.topOf(list.children().get(3)) + 5, 0), "the row itself can be closed at once");
		clock.addAndGet(1L);
		assertTrue(list.mouseClicked(100, y, 0));
		assertEquals(List.of("3", now, "3", now), clicks);
	}

	@Test
	void theKeyboardBringsARowIntoView() {
		this.list.replaceEntries(java.util.Arrays.stream(HEIGHTS).mapToObj(WidgetListTest::row).toList());
		for (int i : new int[] { 8, 0, 5, 2, 7 }) {
			this.list.ensureVisible(this.list.children().get(i));
			assertSame(true, this.list.getRowTop(i) >= TOP && this.list.getRowBottom(i) <= TOP + HEIGHT, "row " + i);
		}
	}
}
