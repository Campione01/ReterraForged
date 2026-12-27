package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The list of the open tab while rows come and go in it. */
class SettingsPanelTest {
	private static final EditorLayout LAYOUT = EditorLayout.of(480, 270);
	private static final int MOUSE_X = LAYOUT.settingsX() + LAYOUT.settingsWidth() / 2;

	private final PresetConfigScreen screen = new PresetConfigScreen(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), Runnable::run, Runnable::run,
		new PresetEntry(Component.literal("Mine"), TestContexts.preset(), false, button -> { }));
	private final SettingsPanel panel = new SettingsPanel(this.screen, new EditorHydrology(this.screen));

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private WidgetList<AbstractWidget> open(EditorTab tab) {
		this.panel.show(tab);
		return this.panel.init(null, LAYOUT);
	}

	private static WidgetList.Entry<AbstractWidget> landform(WidgetList<AbstractWidget> list, String name) {
		return list.children().stream().filter(row -> row instanceof LandformRow landform && landform.name().equals(name)).findFirst().orElseThrow();
	}

	/** The mouse on the row, which is brought to a quarter of the list first, or as far up as the list scrolls. */
	private static int point(WidgetList<AbstractWidget> list, WidgetList.Entry<AbstractWidget> row) {
		list.setScrollAmount(list.getScrollAmount() + list.topOf(row) - (LAYOUT.settingsY() + LAYOUT.settingsHeight() / 4));
		int y = list.topOf(row) + 5;
		list.pointAt(MOUSE_X, y);
		assertEquals(row, list.rowAt(MOUSE_X, y));
		return y;
	}

	@Test
	void theClickedRowStaysUnderTheMouseWhenRowsAboveItGo() {
		var list = this.open(EditorTab.TERRAIN);
		int stayed = 0;
		for (String name : List.of(RTFTranslationKeys.GUI_LABEL_STEPPE, RTFTranslationKeys.GUI_LABEL_DALES, RTFTranslationKeys.GUI_LABEL_BADLANDS,
			RTFTranslationKeys.GUI_LABEL_VOLCANO, RTFTranslationKeys.GUI_LABEL_HILLS)) {
			var row = (LandformRow) landform(list, name);
			point(list, row);
			int top = list.topOf(row);
			((AbstractButton) row.getWidget()).onPress();
			assertTrue(this.panel.folds().isOpen(name));
			int listBottom = LAYOUT.settingsY() + LAYOUT.settingsHeight();
			// 22 for the row and for each of its four settings.
			if (top + 5 * 22 <= listBottom) assertEquals(top, list.topOf(row), "a second click hits the same row: " + name);
			else assertEquals(listBottom - 22, list.topOf(row.details().getLast()), "up as far as its settings need: " + name);
			stayed += list.topOf(row) == top ? 1 : 0;
		}
		assertTrue(stayed >= 2, "rows with room below them: " + stayed);
	}

	@Test
	void aLandformLowInTheListShowsItsFourSettingsAndItself() {
		var list = this.open(EditorTab.TERRAIN);
		int listTop = LAYOUT.settingsY(), listBottom = listTop + LAYOUT.settingsHeight();
		for (String name : List.of(RTFTranslationKeys.GUI_LABEL_STEPPE, RTFTranslationKeys.GUI_LABEL_MOUNTAINS, RTFTranslationKeys.GUI_LABEL_VOLCANO)) {
			var row = (LandformRow) landform(list, name);
			// The last row that is whole at the end of the list.
			list.setScrollAmount(list.getScrollAmount() + list.topOf(row) - (listBottom - LAYOUT.foldedRowHeight()));
			list.pointAt(MOUSE_X, list.topOf(row) + 5);
			((AbstractButton) row.getWidget()).onPress();
			assertEquals(4, row.details().size());
			int end = list.topOf(row.details().getLast()) + WidgetList.WIDGET_HEIGHT;
			assertTrue(end <= listBottom && end > listBottom - 2 * WidgetList.WIDGET_HEIGHT, name + " ends at " + end + ", no further up than it takes");
			assertTrue(list.topOf(row) >= listTop, name);
		}
	}

	@Test
	void aFoldAtTheEndOfTheListShowsItsRows() {
		var list = this.open(EditorTab.TERRAIN);
		var row = filters(list);
		var fold = row.getWidget();
		int listTop = LAYOUT.settingsY();
		list.setScrollAmount(list.getMaxScroll());
		int before = list.children().size();
		list.pointAt(MOUSE_X, list.topOf(row) + 5);
		((FoldButton) fold).onPress();
		int rows = list.children().size() - before;
		assertTrue(rows > 9, "headings, the button and the sliders");
		int first = list.children().indexOf(row) + 1;
		assertTrue(list.topOf(row) >= listTop, "the button is still there");
		for (int i = first; i < first + 7; i++) assertTrue(list.shows(list.children().get(i)), "row " + i + " below it");

		((FoldButton) fold).onPress();
		assertEquals(before, list.children().size());
	}

	@Test
	void aFoldWithRoomForItsFirstRowsStaysWhereItIs() {
		this.panel.show(EditorTab.TERRAIN);
		var list = this.panel.init(null, EditorLayout.of(640, 660));
		var row = filters(list);
		int top = list.topOf(row);
		list.pointAt(MOUSE_X, top + 5);
		((FoldButton) row.getWidget()).onPress();
		int first = list.children().indexOf(row) + 1;
		assertTrue(list.shows(list.children().get(first + 3)) && !list.shows(list.children().getLast()), "the window of this test: room for some of its rows");
		assertEquals(top, list.topOf(row));
	}

	private static WidgetList.Entry<AbstractWidget> filters(WidgetList<AbstractWidget> list) {
		return list.children().stream().filter(row -> row.getWidget() instanceof FoldButton fold && fold.name().equals(RTFTranslationKeys.GUI_SECTION_FILTERS)).findFirst().orElseThrow();
	}

	@Test
	void anotherPresetLeavesTheMouseOnTheControlOfTheSameName() {
		var list = this.open(EditorTab.TERRAIN);
		var row = landform(list, RTFTranslationKeys.GUI_LABEL_MOUNTAINS);
		int y = point(list, row);
		this.panel.presetChanged();
		var other = this.panel.init(null, LAYOUT).rowAt(MOUSE_X, y);
		assertNotNull(other);
		assertEquals(row.getWidget().getMessage(), other.getWidget().getMessage());
	}

	@Test
	void theListMakesRoomForTheStatusBelowIt() {
		var list = this.open(EditorTab.TERRAIN);
		list.setScrollAmount(list.getMaxScroll());
		this.panel.endAt(LAYOUT.settingsY() + 180);
		assertEquals(180, list.getHeight());
		list.setScrollAmount(list.getMaxScroll());
		int last = list.children().size() - 1;
		assertTrue(list.topOf(list.children().get(last)) + WidgetList.WIDGET_HEIGHT <= LAYOUT.settingsY() + 180, "the last row can be reached above it");
		this.panel.endAt(270);
		assertEquals(LAYOUT.settingsHeight(), list.getHeight());
	}
}
