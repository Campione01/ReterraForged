package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.ToIntFunction;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;

import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.TabButton;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialPanel;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiSprites;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyLayout.Rect;
import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Landmass;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Reason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettings;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;

/**
 * The in-game hydrology screen: what the server's exploration session is doing, the landmass map, the landmasses and the manual
 * pregeneration queue, and, for an operator, the controls. It talks only to a {@link HydrologyScreenHook}, on the client thread.
 * It is drawn like RTF's preset editor: the dimmed world, the title at the top left, one charcoal glass panel under joined tabs, a
 * status band with the editor's accent bar, and brass only on the map's corners and the selected tab and row.
 */
public class HydrologyScreen extends Screen {
	// View and request ids are unique on the connection, across every hydrology screen opened on it.
	private static final AtomicLong VIEW_IDS = new AtomicLong();
	private static final AtomicLong REQUEST_IDS = new AtomicLong();
	private static final Duration HELP_OVER_FIELDS_DELAY = Duration.ofMillis(1500L);
	static final ResourceLocation SCROLLER = ResourceLocation.withDefaultNamespace("widget/scroller");
	static final ResourceLocation SCROLLER_BACKGROUND = ResourceLocation.withDefaultNamespace("widget/scroller_background");
	/** The outcome strip in the header never runs wider than this. */
	static final int FEEDBACK_MAX = 620;
	/** A tab this tall keeps a fixed block of pager, details and buttons under its list; a shorter one folds the details away. */
	static final int TALL_TAB = 180;
	/** On a tall tab: from the list's bottom, the pager, a rule, the details and the buttons. */
	static final int BOTTOM_BLOCK = 112;
	/** On a short tab, the two lines a selected landmass keeps above the buttons; the rest shows on hover. */
	static final int SHORT_DETAIL = 22;
	/** The stacked map tab's buttons, and the queue tab's button that opens it. */
	static final int MAP_BUTTON = 96;

	private final Screen parent;
	private final LongSupplier clock;
	private final HydrologyScreenModel model;
	private final HydrologyControls controls;
	private final HydrologyViewSession session;
	private final HydrologyMapView view;
	private final ZoneId zone = ZoneId.systemDefault();
	@Nullable
	private String selectedId;
	// Where the selection lies, for the map's mark; kept while its row is on another page.
	@Nullable
	private HydrologyMapWidget.Spot spot;
	@Nullable
	private HydrologySnapshot.Pending selectedRequest;
	@Nullable
	private int[] point;
	@Nullable
	private HydrologyControls.Feedback localFeedback;
	// The stacked map tab was opened from the queue tab to pick a point: a click there sets the point instead of selecting.
	private boolean pickMode;
	// The key of the tooltip each button whose tooltip follows the selection was last given.
	private final Map<AbstractWidget, String> tooltipKeys = new IdentityHashMap<>();
	private HydrologyLegend.Presence presence = HydrologyLegend.Presence.NONE;
	private HydrologyLegend.Presence tilePresence = HydrologyLegend.Presence.NONE;
	// The tiles the tile part of the presence was read from, each with its version, or -1 while it had not arrived.
	private Map<HydrologyMapTile.Key, Integer> presenceTiles = Map.of();

	private HydrologyLayout layout;
	private TabManager tabs;
	private final List<TabButton> tabButtons = new ArrayList<>();
	@Nullable
	private MapTab mapTab;
	private LandmassTab landmassTab;
	private QueueTab queueTab;
	private SettingsTab settingsTab;
	private HydrologyMapWidget map;
	private Button pause;
	private Button done;
	// Export: sends /rtf hydrology export for an operator, beside Done.
	private Button export;
	private long exportSentAt = Long.MIN_VALUE;
	ExportChannel exportChannel = new ExportChannel() {
		@Override
		@Nullable
		public CommandDispatcher<?> commands() {
			var connection = HydrologyScreen.this.minecraft == null ? null : HydrologyScreen.this.minecraft.getConnection();
			return connection == null ? null : connection.getCommands();
		}

		@Override
		public boolean send(String command) {
			var connection = HydrologyScreen.this.minecraft == null ? null : HydrologyScreen.this.minecraft.getConnection();
			if (connection == null) return false;
			connection.sendCommand(command);
			return true;
		}
	};
	static final String EXPORT_COMMAND = "rtf hydrology export";
	private static final List<String> EXPORT_PATH = List.of("rtf", "hydrology", "export");
	// The tab the player chose, by kind, so a resize restores it.
	@Nullable
	private Class<? extends Tab> currentTab;

	public HydrologyScreen(Screen parent, HydrologyScreenHook hook, double centerX, double centerZ) {
		this(parent, hook, centerX, centerZ, Util::getMillis, HydrologyClient.requests(hook));
	}

	HydrologyScreen(Screen parent, HydrologyScreenHook hook, double centerX, double centerZ, LongSupplier clock) {
		this(parent, hook, centerX, centerZ, clock, new HydrologyRequests());
	}

	/** @param requests the connection's queued pregenerations, which outlive this screen */
	HydrologyScreen(Screen parent, HydrologyScreenHook hook, double centerX, double centerZ, LongSupplier clock, HydrologyRequests requests) {
		super(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TITLE));
		this.parent = parent;
		this.clock = clock;
		this.model = new HydrologyScreenModel(hook.availability());
		this.controls = new HydrologyControls(REQUEST_IDS::incrementAndGet, requests);
		this.session = new HydrologyViewSession(hook, VIEW_IDS.incrementAndGet(), this.model, this.controls, clock, this::dataChanged);
		this.view = new HydrologyMapView(centerX, centerZ);
	}

	HydrologyScreenModel model() {
		return this.model;
	}

	HydrologyMapView mapView() {
		return this.view;
	}

	HydrologyViewSession session() {
		return this.session;
	}

	HydrologyMapWidget mapWidget() {
		return this.map;
	}

	HydrologyLayout layout() {
		return this.layout;
	}

	Button pauseButton() {
		return this.pause;
	}

	Button doneButton() {
		return this.done;
	}

	List<TabButton> tabButtons() {
		return this.tabButtons;
	}

	@Nullable
	MapTab mapTab() {
		return this.mapTab;
	}

	LandmassTab landmassTab() {
		return this.landmassTab;
	}

	QueueTab queueTab() {
		return this.queueTab;
	}

	SettingsTab settingsTab() {
		return this.settingsTab;
	}

	@Nullable
	Tab currentTab() {
		return this.tabs == null ? null : this.tabs.getCurrentTab();
	}

	boolean pickMode() {
		return this.pickMode;
	}

	/** Opens a tab without the click sound, as a resize does. */
	void selectTab(Tab tab) {
		this.tabs.setCurrentTab(tab, false);
	}

	// Opens a tab as the player's own action, with vanilla's click where a game runs.
	private void openTab(Tab tab) {
		if (this.tabs.getCurrentTab() != tab) {
			this.tabs.setCurrentTab(tab, this.minecraft != null);
		}
	}

	@Override
	protected void init() {
		if (this.map != null) {
			// A resize builds new widgets; the old map's pictures go with it.
			this.map.releaseTextures();
		}
		this.export = null;
		this.layout = HydrologyLayout.of(this.width, this.height);
		this.map = this.addRenderableWidget(new HydrologyMapWidget(this.model, this.view, this::picked));
		Rect mapArea = this.layout.map();
		this.map.setRectangle(mapArea.width(), mapArea.height(), mapArea.x(), mapArea.y());
		this.map.select(this.selectedId, this.spot);
		this.map.markPoint(this.point);

		Rect pauseArea = this.layout.pause();
		this.pause = this.addRenderableWidget(Button.builder(CommonComponents.EMPTY, button -> this.togglePause())
			.bounds(pauseArea.x(), pauseArea.y(), pauseArea.width(), pauseArea.height()).build());

		this.mapTab = this.layout.stacked() ? new MapTab() : null;
		this.landmassTab = new LandmassTab();
		this.queueTab = new QueueTab();
		this.settingsTab = new SettingsTab();
		this.tabs = new TabManager(this::addRenderableWidget, this::removeWidget);
		this.tabButtons.clear();
		List<Tab> all = new ArrayList<>();
		if (this.mapTab != null) all.add(this.mapTab);
		all.addAll(List.of(this.landmassTab, this.queueTab, this.settingsTab));
		Rect row = this.layout.tabs();
		int tabWidth = row.width() / all.size();
		for (int i = 0; i < all.size(); i++) {
			int width = i == all.size() - 1 ? row.width() - tabWidth * i : tabWidth;
			TabButton button = this.addRenderableWidget(new HydrologyTabButton(this.tabs, all.get(i), width, row.height(), this.minecraft != null));
			button.setPosition(row.x() + tabWidth * i, row.y());
			this.tabButtons.add(button);
		}
		Rect body = this.layout.body();
		this.tabs.setTabArea(new ScreenRectangle(body.x(), body.y(), body.width(), body.height()));
		this.tabs.setCurrentTab(this.currentTab == null ? all.getFirst() : this.tabFor(this.currentTab), false);

		Rect done = this.layout.footer().doneAlone();
		this.done = this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> this.onClose())
			.bounds(done.x(), done.y(), done.width(), done.height()).build());
		Rect export = this.layout.footer().export();
		this.export = this.addRenderableWidget(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_EXPORT), button -> this.export())
			.tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_EXPORT_TOOLTIP)))
			.bounds(export.x(), export.y(), export.width(), export.height()).build());

		this.session.start(this.wantedTiles());
		this.updatePresence();
		this.refreshWidgets();
	}

	private Tab tabFor(Class<? extends Tab> kind) {
		if (kind == MapTab.class && this.mapTab != null) return this.mapTab;
		if (kind == QueueTab.class) return this.queueTab;
		if (kind == SettingsTab.class) return this.settingsTab;
		return this.landmassTab;
	}

	/** Whether the map is on screen: beside the column, or, on a stacked screen, while its tab is open. */
	boolean mapShown() {
		if (this.layout == null) return false;
		if (this.layout.mapBesideColumn()) return true;
		return this.mapTab != null && this.tabs != null && this.tabs.getCurrentTab() == this.mapTab;
	}

	// The tiles to ask for: those the map shows, while it is on screen.
	private Set<HydrologyMapTile.Key> wantedTiles() {
		return this.mapShown() ? this.view.visibleTiles() : Set.of();
	}

	// The legend's rarer entries follow what the map in view and the server's counts hold, and the selection's state. The tiles
	// are read again only when the view or one of its tiles changes.
	private void updatePresence() {
		if (!this.mapShown()) {
			return;
		}
		Map<HydrologyMapTile.Key, Integer> seen = new HashMap<>();
		for (HydrologyMapTile.Key key : this.view.visibleTiles()) {
			seen.put(key, this.model.tile(key) == null ? -1 : this.model.tileVersion(key));
		}
		if (!seen.equals(this.presenceTiles)) {
			List<HydrologyMapTile> tiles = new ArrayList<>();
			boolean missing = false;
			for (HydrologyMapTile.Key key : seen.keySet()) {
				HydrologyMapTile tile = this.model.tile(key);
				if (tile == null) missing = true;
				else tiles.add(tile);
			}
			this.tilePresence = HydrologyLegend.Presence.of(tiles, missing);
			this.presenceTiles = seen;
		}
		this.presence = this.tilePresence.withCounts(this.model.activity()).withSelected(this.selectedMapState());
	}

	// The selected landmass's state as the map gives it: from its row, or from the map for one on another page.
	@Nullable
	private HydrologySnapshot.State selectedMapState() {
		if (this.spot != null && this.spot.id().equals(this.selectedId) && this.spot.state() != null) return this.spot.state();
		HydrologyMapTile.Owner owner = this.model.owner(this.selectedId);
		return owner == null ? null : owner.state();
	}

	HydrologyLegend.Presence presence() {
		return this.presence;
	}

	@Override
	public void tick() {
		this.session.tick(this.wantedTiles());
		if (this.localFeedback != null && this.clock.getAsLong() - this.localFeedback.at() >= HydrologyControls.FEEDBACK_MILLIS) {
			this.localFeedback = null;
		}
		this.updatePresence();
		this.refreshWidgets();
	}

	private void dataChanged() {
		if (this.layout != null) {
			this.refreshWidgets();
		}
	}

	@Override
	public void removed() {
		this.session.close();
		if (this.map != null) {
			this.map.releaseTextures();
		}
	}

	@Override
	public void onClose() {
		this.minecraft.setScreen(this.parent);
	}

	// A settings column too short for its controls scrolls under the wheel, with Page Up and Page Down, and by its scroll bar.
	private boolean settingsScrollable() {
		return this.mode() == Mode.OPERATOR && this.tabs != null && this.tabs.getCurrentTab() == this.settingsTab && this.settingsTab.scrollable();
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (scrollY != 0.0D && this.settingsScrollable() && this.layout.body().contains(mouseX, mouseY)
			&& this.settingsTab.scrollBy(scrollY < 0.0D ? 1 : -1)) {
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	// Where on the settings column's scroll bar thumb a drag holds it, or -1 while no drag holds it.
	private int scrollbarGrab = -1;

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && this.settingsScrollable() && this.settingsTab.onScrollbar(mouseX, mouseY)) {
			this.scrollbarGrab = this.settingsTab.pressScrollbar(mouseY);
			return true;
		}
		return super.mouseClicked(mouseX, mouseY, button);
	}

	@Override
	public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
		if (this.scrollbarGrab >= 0 && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
			if (this.settingsScrollable()) this.settingsTab.dragScrollbar(mouseY, this.scrollbarGrab);
			return true;
		}
		return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
	}

	@Override
	public boolean mouseReleased(double mouseX, double mouseY, int button) {
		if (this.scrollbarGrab >= 0 && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
			this.scrollbarGrab = -1;
			return true;
		}
		return super.mouseReleased(mouseX, mouseY, button);
	}

	@Override
	public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
		if ((keyCode == GLFW.GLFW_KEY_PAGE_DOWN || keyCode == GLFW.GLFW_KEY_PAGE_UP) && this.settingsScrollable()
			&& this.settingsTab.scrollBy(keyCode == GLFW.GLFW_KEY_PAGE_DOWN ? 1 : -1)) {
			return true;
		}
		return super.keyPressed(keyCode, scanCode, modifiers);
	}

	Button exportButton() {
		return this.export;
	}

	/** Where the export command goes: the server's command tree for this player, and the connection that sends it. */
	interface ExportChannel {
		@Nullable
		CommandDispatcher<?> commands();

		boolean send(String command);
	}

	/** Whether the server lets this player export: it sends each player only the command nodes they may run. */
	static boolean exportPermitted(@Nullable CommandDispatcher<?> commands) {
		if (commands == null) return false;
		CommandNode<?> node = commands.getRoot();
		for (String name : EXPORT_PATH) {
			node = node.getChild(name);
			if (node == null) return false;
		}
		return true;
	}

	// The server writes the ZIP and answers in chat, which shows once the screen closes; the button rests while the note shows.
	private void export() {
		if (!this.exportChannel.send(EXPORT_COMMAND)) return;
		long now = this.clock.getAsLong();
		this.exportSentAt = now;
		this.localFeedback = new HydrologyControls.Feedback(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_EXPORT_SENT), HydrologyControls.Tone.NOTE, now);
		this.refreshWidgets();
	}

	// Which parts of the screen show, for the availability and the player's access.
	enum Mode { UNAVAILABLE, WAITING, GUEST, OPERATOR }

	Mode mode() {
		if (this.model.availability() != HydrologyAvailability.AVAILABLE) return Mode.UNAVAILABLE;
		return switch (this.model.access()) {
			case NONE -> Mode.WAITING;
			case GUEST -> Mode.GUEST;
			case OPERATOR -> Mode.OPERATOR;
		};
	}

	private List<Panel> panels() {
		List<Panel> panels = new ArrayList<>();
		if (this.mapTab != null) panels.add(this.mapTab);
		panels.addAll(List.of(this.landmassTab, this.queueTab, this.settingsTab));
		return panels;
	}

	/** Brings every widget in line with the data. Only a short tab's details and the footer's Done move, and only when what they hold changes. */
	private void refreshWidgets() {
		Mode mode = this.mode();
		boolean operator = mode == Mode.OPERATOR;
		this.map.visible = this.mapShown() && (mode == Mode.OPERATOR || mode == Mode.WAITING);
		this.map.active = operator;
		HydrologySnapshot.Activity activity = this.model.activity();
		boolean paused = activity != null && activity.paused();
		// A fixed set computes nothing during play, so there is nothing to pause, for its operator either.
		this.pause.visible = mode != Mode.UNAVAILABLE && !this.model.fixedSet();
		this.pause.setMessage(Component.translatable(paused ? RTFTranslationKeys.GUI_HYDROLOGY_RESUME : RTFTranslationKeys.GUI_HYDROLOGY_PAUSE));
		this.pause.active = operator && !this.controls.waiting(HydrologyControlRequest.SetPaused.class);
		this.pause.setTooltip(Tooltips.create(Component.translatable(!operator ? RTFTranslationKeys.GUI_HYDROLOGY_OPERATORS_ONLY
			: paused ? RTFTranslationKeys.GUI_HYDROLOGY_RESUME_TOOLTIP : RTFTranslationKeys.GUI_HYDROLOGY_PAUSE_TOOLTIP)));
		// A fixed set's operator gets the guest page but may still export the sealed coverage. Opening the first tab refreshes
		// before the footer buttons exist. Done keeps Export's place while the first page is awaited, so it does not move then.
		if (this.export != null) {
			boolean permitted = exportPermitted(this.exportChannel.commands());
			boolean exportable = permitted && (mode == Mode.OPERATOR || mode == Mode.GUEST);
			this.export.visible = exportable;
			this.export.active = exportable && (this.exportSentAt == Long.MIN_VALUE
				|| this.clock.getAsLong() - this.exportSentAt >= HydrologyControls.FEEDBACK_MILLIS);
			Rect done = this.layout.footer().done(permitted && mode != Mode.UNAVAILABLE);
			this.done.setPosition(done.x(), done.y());
		}
		for (TabButton button : this.tabButtons) {
			button.visible = operator;
		}
		// Only an operator gets the tabs; a guest and a screen without a page see none of their widgets.
		for (Panel panel : this.panels()) {
			panel.widgets.forEach(widget -> widget.visible = operator);
		}
		int tab = 0;
		if (this.mapTab != null) this.tabButtons.get(tab++).setMessage(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_MAP));
		this.tabButtons.get(tab++).setMessage(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_LANDMASSES, activity == null ? 0 : activity.known()));
		this.tabButtons.get(tab++).setMessage(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_QUEUE, this.requestCount()));
		this.tabButtons.get(tab).setMessage(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_SETTINGS));
		for (Panel panel : this.panels()) {
			panel.refresh(operator);
		}
		this.updateSpot();
		this.map.select(this.selectedId, this.spot);
		this.map.markPoint(this.picksPoint() ? this.point : null);
	}

	/**
	 * The queue tab's count: the pregeneration requests, as the band's request count has them, or the rows the tab lists when this
	 * screen has queued some the server has not counted yet. The band's queued count is another thing, the landmasses waiting.
	 */
	int requestCount() {
		HydrologySnapshot.Activity activity = this.model.activity();
		return Math.max(activity == null ? 0 : activity.manualPending(), this.requests().size());
	}

	// A map click sets the pregeneration point on the queue tab, and on the stacked map tab when the queue tab sent the player there.
	private boolean picksPoint() {
		Tab current = this.tabs.getCurrentTab();
		return current == this.queueTab || current == this.mapTab && this.pickMode;
	}

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.renderBackground(graphics, mouseX, mouseY, partialTick);
		this.drawPanels(FluvialCanvas.of(graphics, this.font));
	}

	/**
	 * The world is dimmed a little more than vanilla's in-world menus do, and every group of text sits on one charcoal glass panel:
	 * the tab panel, whose top the tabs close, or the message and totals panels that stand in for it. The legend and the status
	 * band draw their own glass. Nothing moves for them.
	 */
	void drawPanels(FluvialCanvas canvas) {
		canvas.fill(0, 0, this.width, this.height, HydrologyPalette.SCRIM);
		switch (this.mode()) {
			case UNAVAILABLE -> glass(canvas, this.messagePanel(), true);
			case WAITING -> glass(canvas, this.columnPanel(), true);
			case GUEST -> {
				GuestPanels panels = this.guestPanels();
				glass(canvas, panels.reason(), true);
				canvas.sprite(FluvialUiSprites.PANEL_FRAME, panels.reason().x(), panels.reason().y(), panels.reason().width(), panels.reason().height());
				glass(canvas, panels.totals(), true);
			}
			case OPERATOR -> glass(canvas, this.layout.panel(), false);
		}
	}

	/** A panel of glass: its ground inside a one-pixel ink edge, without the top edge where tabs close it. */
	static void glass(FluvialCanvas canvas, Rect panel, boolean topEdge) {
		int top = topEdge ? panel.y() + 1 : panel.y();
		canvas.fill(panel.x() + 1, top, panel.right() - 1, panel.bottom() - 1, HydrologyPalette.PANEL);
		if (topEdge) canvas.fill(panel.x(), panel.y(), panel.right(), panel.y() + 1, HydrologyPalette.EDGE);
		canvas.fill(panel.x(), top, panel.x() + 1, panel.bottom(), HydrologyPalette.EDGE);
		canvas.fill(panel.right() - 1, top, panel.right(), panel.bottom(), HydrologyPalette.EDGE);
		canvas.fill(panel.x() + 1, panel.bottom() - 1, panel.right() - 1, panel.bottom(), HydrologyPalette.EDGE);
	}

	/** Where a world without hydrology says why: one panel in the middle of the content. */
	Rect messagePanel() {
		Rect content = this.layout.content();
		int width = Math.min(380, content.width()), height = Math.min(140, content.height());
		return new Rect(content.x() + (content.width() - width) / 2, content.y() + (content.height() - height) / 2, width, height);
	}

	/** The tabs and their panel together: the empty panel shown while the first page is awaited. */
	Rect columnPanel() {
		Rect tabs = this.layout.tabs(), panel = this.layout.panel();
		return new Rect(tabs.x(), tabs.y(), tabs.width(), panel.bottom() - tabs.y());
	}

	/** The guest page's panels: why there is no map, and the totals. */
	record GuestPanels(Rect reason, Rect totals, boolean beside) {
	}

	/** Side by side on a screen 480 wide or more with the map's column, else the reason above the totals. */
	GuestPanels guestPanels() {
		Rect content = this.layout.content();
		Rect column = this.columnPanel();
		if (this.width >= 480 && this.layout.mapBesideColumn()) {
			return new GuestPanels(new Rect(content.x(), content.y(), this.layout.map().width(), content.height()), column, true);
		}
		int line = this.layout.line();
		int lines = this.font.split(this.guestDetail(), column.width() - 24).size();
		int totals = 2 * 6 + 9 + 4 + Math.max(RUNTIME_COUNTS.length, TOTAL_COUNTS.length) * line;
		int reason = Math.max(0, Math.min(column.height() - 6 - totals, 12 + 9 + 6 + lines * line + 8));
		return new GuestPanels(new Rect(column.x(), column.y(), column.width(), reason),
			new Rect(column.x(), column.y() + reason + 6, column.width(), column.height() - reason - 6), false);
	}

	private Component guestTitle() {
		return Component.translatable(this.model.fixedSet() ? RTFTranslationKeys.GUI_HYDROLOGY_FIXED_SET : RTFTranslationKeys.GUI_HYDROLOGY_GUEST);
	}

	private Component guestDetail() {
		return Component.translatable(this.model.fixedSet() ? RTFTranslationKeys.GUI_HYDROLOGY_FIXED_SET_DETAIL : RTFTranslationKeys.GUI_HYDROLOGY_GUEST_DETAIL);
	}

	/** The screen's own hover texts, the rows' included, keep their whole frame on the screen; the widgets' tooltips place themselves. */
	@Override
	public void setTooltipForNextRenderPass(List<FormattedCharSequence> tooltip) {
		this.setTooltipForNextRenderPass(tooltip, HydrologyTooltipPositioner.of(this.minecraft), true);
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.render(graphics, mouseX, mouseY, partialTick);
		graphics.drawString(this.font, this.title, this.layout.titleX(), this.layout.titleY(), HydrologyPalette.TITLE, true);
		FluvialCanvas canvas = FluvialCanvas.of(graphics, this.font);
		this.drawFeedback(canvas);
		Mode mode = this.mode();
		if (mode == Mode.UNAVAILABLE) {
			this.renderMessage(graphics, this.messagePanel(), unavailableTitle(this.model.availability()), unavailableDetail(this.model.availability()));
			return;
		}
		boolean overStatus = this.statusBand().contains(mouseX, mouseY) && this.model.activity() != null;
		this.drawStatus(canvas, mode, overStatus);
		if (overStatus) {
			this.setTooltipForNextRenderPass(this.statusTooltip());
		}
		if (mode == Mode.GUEST) {
			this.renderGuest(graphics);
			return;
		}
		if (this.map.visible) {
			if (this.layout.mapBesideColumn()) {
				HydrologyLegend.render(graphics, this.font, this.layout.legend(), this.presence::shows);
				if (this.layout.legend().contains(mouseX, mouseY)) {
					this.setTooltipForNextRenderPass(HydrologyLegend.tooltip());
				}
			}
			this.renderCaption(graphics, mouseX, mouseY);
		}
		if (mode == Mode.OPERATOR && this.tabs.getCurrentTab() instanceof Panel panel) {
			panel.render(graphics, mouseX, mouseY);
		}
	}

	/** Beside the state word on the guest page: why nothing here can be changed. A fixed set is fixed for operators too. */
	static Component guestStatus(boolean fixedSet) {
		return Component.translatable(fixedSet ? RTFTranslationKeys.GUI_HYDROLOGY_STATUS_FIXED_SET : RTFTranslationKeys.GUI_HYDROLOGY_STATUS_VIEW_ONLY);
	}

	static Component unavailableTitle(HydrologyAvailability availability) {
		return Component.translatable(switch (availability) {
			case DISCONNECTED -> RTFTranslationKeys.GUI_HYDROLOGY_UNAVAILABLE_DISCONNECTED;
			case CONNECTING -> RTFTranslationKeys.GUI_HYDROLOGY_UNAVAILABLE_CONNECTING;
			case UNSUPPORTED -> RTFTranslationKeys.GUI_HYDROLOGY_UNAVAILABLE_UNSUPPORTED;
			case WORLD_UNAVAILABLE, AVAILABLE -> RTFTranslationKeys.GUI_HYDROLOGY_UNAVAILABLE_WORLD;
		});
	}

	static Component unavailableDetail(HydrologyAvailability availability) {
		return Component.translatable(switch (availability) {
			case DISCONNECTED -> RTFTranslationKeys.GUI_HYDROLOGY_UNAVAILABLE_DISCONNECTED_DETAIL;
			case CONNECTING -> RTFTranslationKeys.GUI_HYDROLOGY_UNAVAILABLE_CONNECTING_DETAIL;
			case UNSUPPORTED -> RTFTranslationKeys.GUI_HYDROLOGY_UNAVAILABLE_UNSUPPORTED_DETAIL;
			case WORLD_UNAVAILABLE, AVAILABLE -> RTFTranslationKeys.GUI_HYDROLOGY_UNAVAILABLE_WORLD_DETAIL;
		});
	}

	// Centred text without a shadow, on a glass panel.
	static void drawCentered(GuiGraphics graphics, Font font, Component text, int centre, int y, int color) {
		FormattedCharSequence line = text.getVisualOrderText();
		graphics.drawString(font, line, centre - font.width(line) / 2, y, color, false);
	}

	// A centred white title and a wrapped explanation, for states without data.
	private void renderMessage(GuiGraphics graphics, Rect area, Component title, Component detail) {
		int line = this.layout.line();
		int textWidth = Math.min(area.width() - 24, 320);
		List<FormattedCharSequence> lines = this.font.split(detail, textWidth);
		int blockHeight = 9 + 6 + lines.size() * line;
		int top = area.y() + Math.max(6, (area.height() - blockHeight) / 2);
		int centre = area.x() + area.width() / 2;
		drawCentered(graphics, this.font, title, centre, top, HydrologyPalette.TITLE);
		for (int i = 0; i < lines.size() && top + 15 + i * line + 9 <= area.bottom() - 4; i++) {
			graphics.drawString(this.font, lines.get(i), centre - this.font.width(lines.get(i)) / 2, top + 15 + i * line, HydrologyPalette.TEXT_DIM, false);
		}
	}

	/** The outcome of the last action, as a strip at the header's right like the preset editor's notices. */
	void drawFeedback(FluvialCanvas canvas) {
		HydrologyControls.Feedback feedback = this.feedback();
		if (feedback == null) {
			return;
		}
		StatusTone tone = HydrologyPalette.feedback(feedback.tone());
		String text = feedback.message().getString();
		int right = this.layout.content().right();
		int left = this.layout.titleX() + canvas.width(this.title.getString()) + 8;
		int width = Math.min(Math.min(FEEDBACK_MAX, right - left), FluvialPanel.STRIP_TEXT_X + canvas.width(text) + 6);
		if (width < FluvialPanel.STRIP_TEXT_X + 12) {
			return;
		}
		int x = right - width, y = this.layout.feedbackY(), height = this.layout.feedbackHeight();
		FluvialPanel.drawStrip(canvas, x, y, width, height, tone, Util.getMillis());
		FluvialText.drawLine(canvas, text, x + FluvialPanel.STRIP_TEXT_X, y + FluvialPanel.STRIP_TEXT_TOP, width - FluvialPanel.STRIP_TEXT_X - 6, tone.badgeText);
	}

	/** The status band: as wide as the column left of Pause, or the whole column where there is no Pause. */
	Rect statusBand() {
		Rect status = this.layout.status();
		return this.pause.visible ? status : new Rect(status.x(), status.y(), this.layout.pause().right() - status.x(), status.height());
	}

	/** A run of the status band's text in its colour. */
	record Segment(String text, int color) {
	}

	/**
	 * The band: an ink edge, the state's dark ground and accent bar, its icon and word, then the counts that matter now. All the
	 * counts are in its tooltip.
	 */
	void drawStatus(FluvialCanvas canvas, Mode mode, boolean hovered) {
		Rect band = this.statusBand();
		HydrologyStatus shown = this.status();
		HydrologyPalette.Band colors = HydrologyPalette.band(shown.tone());
		FluvialPanel.outline(canvas, band.x(), band.y(), band.width(), band.height(), HydrologyPalette.EDGE);
		canvas.fill(band.x() + 1, band.y() + 1, band.right() - 1, band.bottom() - 1, colors.ground());
		if (hovered) {
			FluvialPanel.outline(canvas, band.x() + 1, band.y() + 1, band.width() - 2, band.height() - 2, HydrologyPalette.BAND_HOVER);
		}
		canvas.fill(band.x() + 1, band.y() + 1, band.x() + 3, band.bottom() - 1, colors.bar());
		FluvialUiSprites.drawIcon(canvas, shown.tone(), band.x() + 7, band.y() + 6, Util.getMillis());
		int x = band.x() + 19, y = band.y() + 6, right = band.right() - 5;
		String word = Component.translatable(shown.key()).getString();
		if (FluvialText.drawLine(canvas, word, x, y, right - x, HydrologyPalette.TITLE)) {
			return;
		}
		x += canvas.width(word);
		HydrologySnapshot.Activity activity = this.model.activity();
		List<Segment> rest;
		if (mode == Mode.GUEST) {
			rest = List.of(new Segment(" \u00b7 " + guestStatus(this.model.fixedSet()).getString(), HydrologyPalette.TEXT_DIM));
		} else if (activity != null) {
			rest = summary(activity, this.layout.mode() == HydrologyLayout.Mode.COMPACT);
			if (width(canvas, rest) > right - x) rest = summary(activity, true);
		} else {
			return;
		}
		for (Segment segment : rest) {
			if (FluvialText.drawLine(canvas, segment.text(), x, y, right - x, segment.color())) {
				return;
			}
			x += canvas.width(segment.text());
		}
	}

	private static int width(FluvialCanvas canvas, List<Segment> segments) {
		return segments.stream().mapToInt(segment -> canvas.width(segment.text())).sum();
	}

	/**
	 * The counts after the status word: finished, refused and known while idle; computing, queued, finished and known while working;
	 * then anything that needs a look, in its own colour. A narrow band says only finished of known, with the computing count.
	 */
	static List<Segment> summary(HydrologySnapshot.Activity activity, boolean compact) {
		List<Segment> segments = new ArrayList<>();
		String dot = " \u00b7 ";
		if (compact) {
			String counts = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_SUMMARY_COMPACT, activity.ready(), activity.known()).getString();
			segments.add(new Segment((activity.running() > 0 ? " " + activity.running() : "") + dot + counts, HydrologyPalette.TEXT_DIM));
			return segments;
		}
		boolean working = activity.running() > 0 || activity.queued() > 0 || activity.locating() > 0;
		Component counts = working
			? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_SUMMARY_ACTIVE, activity.running(), activity.queued(), activity.ready(), activity.known())
			: Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_SUMMARY_IDLE, activity.ready(), activity.refused(), activity.known());
		segments.add(new Segment(dot + counts.getString(), HydrologyPalette.TEXT_DIM));
		count(segments, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_LOCATING, activity.locating(), HydrologyPalette.TEXT_DIM);
		count(segments, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_SUSPENDED, activity.suspended(), HydrologyPalette.ATTENTION.text());
		count(segments, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_MEMORY, activity.waitingForMemory(), HydrologyPalette.ATTENTION.text());
		count(segments, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_DAMAGED, activity.damaged(), HydrologyPalette.DAMAGED.text());
		count(segments, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_REQUESTS, activity.manualPending(), HydrologyPalette.WAITING.text());
		return segments;
	}

	private static void count(List<Segment> segments, String label, int value, int color) {
		if (value > 0) {
			segments.add(new Segment(" \u00b7 " + Component.translatable(label).getString() + " " + value, color));
		}
	}

	/** The band's tooltip: all twelve counts, the service's six and the landmasses' six, two to a line. */
	List<FormattedCharSequence> statusTooltip() {
		HydrologySnapshot.Activity activity = this.model.activity();
		List<FormattedCharSequence> lines = new ArrayList<>();
		if (activity == null) {
			return lines;
		}
		lines.add(section(RTFTranslationKeys.GUI_HYDROLOGY_SECTION_RUNTIME));
		this.pairs(lines, RUNTIME_COUNTS, runtime(activity));
		lines.add(section(RTFTranslationKeys.GUI_HYDROLOGY_SECTION_TOTALS));
		this.pairs(lines, TOTAL_COUNTS, totals(activity));
		return lines;
	}

	/** The service's counts, with the landmasses unavailable for now, whose state the map and the legend show too. */
	static final String[] RUNTIME_COUNTS = { RTFTranslationKeys.GUI_HYDROLOGY_COUNT_COMPUTING, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_QUEUED,
		RTFTranslationKeys.GUI_HYDROLOGY_COUNT_SUSPENDED, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_MEMORY, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_LOCATING,
		RTFTranslationKeys.GUI_HYDROLOGY_COUNT_UNAVAILABLE };

	static int[] runtime(HydrologySnapshot.Activity activity) {
		return new int[] { activity.running(), activity.queued(), activity.suspended(), activity.waitingForMemory(), activity.locating(), activity.unavailable() };
	}

	/** The landmass totals: the refusals count real refusals, and the islets that keep RTF's rivers stand beside them. */
	static final String[] TOTAL_COUNTS = { RTFTranslationKeys.GUI_HYDROLOGY_COUNT_KNOWN, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_READY,
		RTFTranslationKeys.GUI_HYDROLOGY_COUNT_REFUSED, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_ISLETS, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_DAMAGED,
		RTFTranslationKeys.GUI_HYDROLOGY_COUNT_REQUESTS };

	static int[] totals(HydrologySnapshot.Activity activity) {
		return new int[] { activity.known(), activity.ready(), activity.refused(), activity.islets(), activity.damaged(), activity.manualPending() };
	}

	private static FormattedCharSequence section(String key) {
		return Component.translatable(key).withColor(HydrologyPalette.TITLE).getVisualOrderText();
	}

	// Two counts a line, the second starting at the same place on every line.
	private void pairs(List<FormattedCharSequence> lines, String[] labels, int[] values) {
		int column = 0;
		for (int i = 0; i < labels.length; i += 2) {
			column = Math.max(column, this.font.width(cell(labels[i], values[i])));
		}
		column += 12;
		int space = Math.max(1, this.font.width(" "));
		for (int i = 0; i < labels.length; i += 2) {
			MutableComponent line = Component.literal("  ").append(cell(labels[i], values[i]));
			if (i + 1 < labels.length) {
				int pad = column - this.font.width(cell(labels[i], values[i]));
				line.append(" ".repeat(Math.max(1, (pad + space - 1) / space))).append(cell(labels[i + 1], values[i + 1]));
			}
			lines.add(line.getVisualOrderText());
		}
	}

	private static Component cell(String label, int value) {
		return Component.translatable(label).withColor(HydrologyPalette.TEXT_DIM).append(Component.literal(" " + value)
			.withColor(value > 0 ? HydrologyPalette.TEXT : HydrologyPalette.TEXT_ZERO));
	}

	@Nullable
	HydrologyControls.Feedback feedback() {
		HydrologyControls.Feedback remote = this.controls.feedback();
		if (this.localFeedback == null) return remote;
		if (remote == null) return this.localFeedback;
		return remote.at() >= this.localFeedback.at() ? remote : this.localFeedback;
	}

	HydrologyStatus status() {
		return HydrologyStatus.of(this.model.activity(), this.requests());
	}

	// The server's pending requests, and those this screen queued that its page does not list yet.
	private List<HydrologySnapshot.Pending> requests() {
		return this.controls.rows(this.model.pending());
	}

	// The guest page: why there is no map, then the totals as two white-headed tables and the lines of world creation.
	private void renderGuest(GuiGraphics graphics) {
		GuestPanels panels = this.guestPanels();
		this.renderMessage(graphics, panels.reason(), this.guestTitle(), this.guestDetail());
		HydrologySnapshot.Activity activity = this.model.activity();
		if (activity == null) {
			return;
		}
		Rect totals = panels.totals();
		int[] runtime = runtime(activity);
		int[] landmasses = totals(activity);
		int left = totals.x() + 8, top = totals.y() + 6, width = totals.width() - 16, bottom = totals.bottom() - 4;
		int end;
		if (panels.beside()) {
			end = this.renderTable(graphics, RTFTranslationKeys.GUI_HYDROLOGY_SECTION_RUNTIME, RUNTIME_COUNTS, runtime, left, top, width, bottom);
			end = this.renderTable(graphics, RTFTranslationKeys.GUI_HYDROLOGY_SECTION_TOTALS, TOTAL_COUNTS, landmasses, left, end + 6, width, bottom);
		} else {
			int half = (width - 12) / 2;
			end = this.renderTable(graphics, RTFTranslationKeys.GUI_HYDROLOGY_SECTION_RUNTIME, RUNTIME_COUNTS, runtime, left, top, half, bottom);
			end = Math.max(end, this.renderTable(graphics, RTFTranslationKeys.GUI_HYDROLOGY_SECTION_TOTALS, TOTAL_COUNTS, landmasses, left + half + 12, top, width - half - 12, bottom));
		}
		this.renderCreationNotes(graphics, left, end + 6, width, bottom);
	}

	// A white heading and one count a line, label on the left and number on the right. Returns where the next line goes.
	private int renderTable(GuiGraphics graphics, String title, String[] labels, int[] values, int x, int top, int width, int bottom) {
		int line = this.layout.line() + 2;
		if (top + 9 > bottom) return top;
		graphics.drawString(this.font, Component.translatable(title), x, top, HydrologyPalette.TITLE, false);
		int y = top + line;
		for (int i = 0; i < labels.length && y + 9 <= bottom; i++, y += line) {
			String value = Integer.toString(values[i]);
			int valueWidth = this.font.width(value);
			graphics.drawString(this.font, HydrologyRows.fit(this.font, Component.translatable(labels[i]), width - valueWidth - 6), x, y, HydrologyPalette.TEXT_DIM, false);
			graphics.drawString(this.font, value, x + width - valueWidth, y, values[i] > 0 ? HydrologyPalette.TEXT : HydrologyPalette.TEXT_ZERO, false);
		}
		return y;
	}

	// Under the totals, the lines of world creation's neighbour search while they fit. A fixed set's operator page carries no
	// settings and so shows as a guest's; it is the one such page that carries creation rows.
	private void renderCreationNotes(GuiGraphics graphics, int x, int top, int width, int bottom) {
		int y = top;
		for (NoteLine line : creationNotes(this.model.neighborDiscoveryComplete(), this.model.preparationNeighbors())) {
			if (y + this.font.lineHeight > bottom) {
				return;
			}
			graphics.drawString(this.font, HydrologyRows.fit(this.font, line.text(), width), x, y, line.color(), false);
			y += this.layout.line();
		}
	}

	record NoteLine(Component text, int color) {
	}

	/** The search note when world creation's island search stopped at its limit, then a caption and a line for each creation row. */
	static List<NoteLine> creationNotes(boolean neighborDiscoveryComplete, List<HydrologySnapshot.PreparationNeighbor> neighbors) {
		List<NoteLine> lines = new ArrayList<>();
		if (!neighborDiscoveryComplete) {
			lines.add(new NoteLine(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LIST_SEARCH_STOPPED), HydrologyPalette.TEXT_NOTE));
		}
		if (!neighbors.isEmpty()) {
			lines.add(new NoteLine(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_CREATION_ROWS), HydrologyPalette.TEXT_DIM));
			for (HydrologySnapshot.PreparationNeighbor neighbor : neighbors) {
				lines.add(new NoteLine(neighborDetailLine(neighbor, 0), HydrologyPalette.neighborText(neighbor.state())));
			}
		}
		return lines;
	}

	record CaptionLine(FormattedCharSequence text, int color) {
	}

	/** The strip along the inside of the map's bottom edge and its lines, top to bottom. */
	record Caption(Rect area, List<CaptionLine> lines) {
	}

	/** Rows from the strip's top edge to its first line of text. */
	static final int CAPTION_TEXT_TOP = 4;
	/**
	 * Rows under the last line. The map frame's two-pixel bottom edge takes the strip's last row, so without them a 16-pixel
	 * glyph would sit on the frame line and read as cut off.
	 */
	static final int CAPTION_BELOW = 2;

	static int captionHeight(int lines, int line) {
		return CAPTION_TEXT_TOP + 9 + CAPTION_BELOW + (Math.max(1, lines) - 1) * line;
	}

	/** The queue tab's hint wraps rather than losing its end on a narrow map. */
	static final int HINT_LINES = 3;

	static List<String> hintLines(ToIntFunction<String> width, String text, int lineWidth, Locale locale) {
		return FluvialText.wrap(width, text, lineWidth, HINT_LINES, locale).lines();
	}

	/**
	 * What the map's bottom strip says: while the map has keyboard focus, its keys and the block under the cross; else the block
	 * and landmass under the pointer, or what a click does when it sets the pregeneration point. It stays inside the map, so it
	 * never covers the legend, the title or a list, and it takes at most half the map's height.
	 */
	@Nullable
	Caption mapCaption(int mouseX, int mouseY) {
		Rect map = this.layout.map();
		if (!this.mapShown() || !this.map.visible) {
			return null;
		}
		int width = map.width() - 9;
		int line = this.layout.line();
		List<CaptionLine> lines = new ArrayList<>();
		if (this.map.keyboardFocus()) {
			for (FormattedCharSequence part : this.font.split(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_KEYS), width)) {
				lines.add(new CaptionLine(part, HydrologyPalette.TEXT_NOTE));
			}
			lines.add(this.placeLine((int) Math.floor(this.view.centerX()), (int) Math.floor(this.view.centerZ()), width));
		} else if (map.contains(mouseX, mouseY)) {
			lines.add(this.placeLine(this.map.blockXAt(mouseX), this.map.blockZAt(mouseY), width));
		} else if (this.picksPoint()) {
			Locale locale = this.minecraft == null ? Locale.ROOT : RealisticRefusalScreen.locale(this.minecraft.getLanguageManager().getSelected());
			for (String part : hintLines(this.font::width, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_HINT_POINT).getString(), width, locale)) {
				lines.add(new CaptionLine(FormattedCharSequence.forward(part, Style.EMPTY), HydrologyPalette.TEXT_NOTE));
			}
		} else {
			return null;
		}
		int fitting = Math.max(1, (map.height() / 2 - captionHeight(1, line)) / line + 1);
		if (lines.size() > fitting) {
			// The place line is the last; the keys give way first.
			lines = List.copyOf(lines.subList(lines.size() - fitting, lines.size()));
		}
		int height = captionHeight(lines.size(), line);
		int stripWidth = map.width();
		if (lines.size() == 1) {
			stripWidth = Math.min(map.width(), this.font.width(lines.get(0).text()) + 9);
		}
		return new Caption(new Rect(map.x(), map.bottom() - height, stripWidth, height), lines);
	}

	// The block, and the landmass on it when the map knows one.
	private CaptionLine placeLine(int blockX, int blockZ, int width) {
		Component where = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_COORDINATES, blockX, blockZ);
		HydrologyMapTile.Owner owner = this.model.ownerAt(blockX, blockZ);
		if (owner == null) {
			return new CaptionLine(HydrologyRows.fit(this.font, where, width), HydrologyPalette.TEXT_DIM);
		}
		Component text = Component.empty().append(where).append(" · ").append(HydrologyText.landmass(owner.id())).append(" · ").append(HydrologyText.state(owner.state()));
		return new CaptionLine(HydrologyRows.fit(this.font, text, width), HydrologyPalette.TEXT);
	}

	private void renderCaption(GuiGraphics graphics, int mouseX, int mouseY) {
		Caption caption = this.mapCaption(mouseX, mouseY);
		if (caption == null) {
			return;
		}
		Rect area = caption.area();
		graphics.fill(area.x(), area.y() + 1, area.right() - 1, area.bottom(), HydrologyPalette.CAPTION);
		graphics.fill(area.x(), area.y(), area.right(), area.y() + 1, HydrologyPalette.EDGE);
		graphics.fill(area.right() - 1, area.y() + 1, area.right(), area.bottom(), HydrologyPalette.EDGE);
		for (int i = 0; i < caption.lines().size(); i++) {
			CaptionLine line = caption.lines().get(i);
			graphics.drawString(this.font, line.text(), area.x() + 4, area.y() + CAPTION_TEXT_TOP + i * this.layout.line(), line.color(), false);
		}
	}

	// Map picks: the queue tab, and the stacked map tab sent from it, take a pregeneration point; otherwise the landmass under it is selected.
	private void picked(int blockX, int blockZ) {
		if (this.picksPoint()) {
			this.point = new int[] { blockX, blockZ };
			this.queueTab.usePoint(blockX, blockZ);
		} else {
			HydrologyMapTile.Owner owner = this.model.ownerAt(blockX, blockZ);
			this.select(owner == null ? null : owner.id());
			this.landmassTab.list.selectId(this.selectedId);
		}
		this.refreshWidgets();
	}

	private void select(@Nullable String id) {
		this.selectedId = id;
		this.updateSpot();
		if (this.map != null) {
			this.map.select(id, this.spot);
			this.updatePresence();
		}
	}

	// The selection's place from its row's bounds, or its anchor; a neighbour of world creation has only its anchor and no map
	// state. A row that went to another page keeps the place it had.
	private void updateSpot() {
		Landmass row = this.model.row(this.selectedId);
		HydrologySnapshot.PreparationNeighbor neighbor = row == null ? this.model.preparationNeighbor(this.selectedId) : null;
		if (row != null && (row.bounds() != null || row.anchor() != null)) {
			this.spot = new HydrologyMapWidget.Spot(row.id(), row.bounds() != null ? row.bounds() : at(row.anchor()), row.mapState());
		} else if (neighbor != null) {
			this.spot = new HydrologyMapWidget.Spot(neighbor.id(), at(neighbor.anchor()), null);
		} else if (this.spot != null && !this.spot.id().equals(this.selectedId)) {
			this.spot = null;
		}
	}

	private static HydrologySnapshot.Bounds at(HydrologySnapshot.Point point) {
		return new HydrologySnapshot.Bounds(point.x(), point.z(), point.x(), point.z());
	}

	private void send(HydrologyControlRequest.Control control) {
		if (this.session.send(control)) {
			this.refreshWidgets();
		}
	}

	private void togglePause() {
		HydrologySnapshot.Activity activity = this.model.activity();
		if (activity != null) {
			this.send(new HydrologyControlRequest.SetPaused(!activity.paused()));
		}
	}

	// Centres the map on a landmass and zooms in as far as its bounds allow. One smaller than a map cell, as most islets are,
	// gets the closest zoom, and the map marks it where its own cell shows a neighbour's ground or the sea.
	private void showOnMap(Landmass landmass) {
		HydrologySnapshot.Bounds bounds = landmass.bounds();
		if (bounds != null) {
			int extent = Math.max(bounds.maxX() - bounds.minX(), bounds.maxZ() - bounds.minZ()) + 1;
			int zoom = 0;
			while (zoom + 1 < HydrologyMapView.SPANS.length && HydrologyMapView.SPANS[zoom + 1] >= extent * 5 / 4) zoom++;
			while (this.view.zoom() != zoom) this.view.zoom(zoom > this.view.zoom() ? 1 : -1, this.view.centerX(), this.view.centerZ());
			this.view.moveTo((bounds.minX() + bounds.maxX() + 1) / 2.0D, (bounds.minZ() + bounds.maxZ() + 1) / 2.0D);
		} else if (landmass.anchor() != null) {
			this.view.moveTo(landmass.anchor().x() + 0.5D, landmass.anchor().z() + 0.5D);
		}
	}

	// Shows the selected landmass on the map, opening the stacked screen's map tab.
	private void showSelectedOnMap() {
		Landmass row = this.model.row(this.selectedId);
		HydrologySnapshot.PreparationNeighbor neighbor = this.model.preparationNeighbor(this.selectedId);
		if (row != null) this.showOnMap(row);
		else if (neighbor != null) this.view.moveTo(neighbor.anchor().x() + 0.5D, neighbor.anchor().z() + 0.5D);
		else return;
		if (this.mapTab != null) {
			this.openTab(this.mapTab);
		}
	}

	private void changePage(boolean forward) {
		String cursor = forward ? this.model.turnToNextPage() : null;
		if (!forward) {
			if (!this.model.hasPreviousPage()) return;
			this.model.turnToPreviousPage();
		} else if (cursor == null) {
			return;
		}
		this.session.refreshNow(this.wantedTiles());
		this.refreshWidgets();
	}

	// The selected landmass's state, from its row or, for one on another page, from the map.
	@Nullable
	private HydrologySnapshot.State selectedState() {
		Landmass row = this.model.row(this.selectedId);
		HydrologyMapTile.Owner owner = row == null ? this.model.owner(this.selectedId) : null;
		return row != null ? row.state() : owner != null ? owner.state() : null;
	}

	// What the details show for the selection, or null when nothing is selected.
	@Nullable
	private Detail selectedDetail() {
		Landmass row = this.model.row(this.selectedId);
		HydrologySnapshot.PreparationNeighbor neighbor = row == null ? this.model.preparationNeighbor(this.selectedId) : null;
		HydrologyMapTile.Owner owner = row == null && neighbor == null ? this.model.owner(this.selectedId) : null;
		return detail(row, neighbor, owner, this.zone);
	}

	private Button computeButton(HydrologySnapshot.FastMode mode) {
		return Button.builder(Component.translatable(mode == HydrologySnapshot.FastMode.FAST ? RTFTranslationKeys.GUI_HYDROLOGY_COMPUTE_QUICK
			: RTFTranslationKeys.GUI_HYDROLOGY_COMPUTE_FULL), button -> this.computeSelected(mode)).build();
	}

	private void refreshPair(Button full, Button quick, boolean operator) {
		this.refreshCompute(full, RTFTranslationKeys.GUI_HYDROLOGY_COMPUTE_FULL_TOOLTIP, operator);
		this.refreshCompute(quick, RTFTranslationKeys.GUI_HYDROLOGY_COMPUTE_QUICK_TOOLTIP, operator);
	}

	// Compute is for a landmass not computed yet, one request at a time; its tooltip says so when it cannot be used.
	private void refreshCompute(Button compute, String help, boolean operator) {
		compute.active = operator && this.selectedState() == HydrologySnapshot.State.UNCOMPUTED
			&& !this.controls.waiting(HydrologyControlRequest.PregenerateLandmass.class);
		tooltip(compute, compute.active || this.controls.waiting(HydrologyControlRequest.PregenerateLandmass.class)
			? help : RTFTranslationKeys.GUI_HYDROLOGY_PREGENERATE_DISABLED);
	}

	private void computeSelected(HydrologySnapshot.FastMode mode) {
		if (this.selectedId != null) this.send(new HydrologyControlRequest.PregenerateLandmass(this.selectedId, mode));
	}

	/** Puts the buttons of the two ways to compute side by side. */
	private static void placePair(Button full, Button quick, int x, int y, int width) {
		int half = (width - 4) / 2;
		full.setRectangle(half, HydrologyLayout.ROW, x, y);
		quick.setRectangle(width - 4 - half, HydrologyLayout.ROW, x + half + 4, y);
	}

	/** Whether both buttons of {@link #placePair} show their whole labels in this width. */
	private boolean pairFits(int width) {
		int longest = Math.max(this.font.width(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_COMPUTE_FULL)),
			this.font.width(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_COMPUTE_QUICK)));
		return longest + SettingsTab.BUTTON_TEXT_INSET <= (width - 4) / 2;
	}

	/** The key of the tooltip a button whose tooltip follows the selection carries now, or null for none. */
	@Nullable
	String tooltipKey(AbstractWidget widget) {
		return this.tooltipKeys.get(widget);
	}

	// Gives a button the tooltip for a key, building it again only when the key changes.
	private void tooltip(AbstractWidget widget, @Nullable String key) {
		if (this.tooltipKeys.containsKey(widget) && Objects.equals(this.tooltipKeys.get(widget), key)) {
			return;
		}
		widget.setTooltip(key == null ? null : Tooltips.create(Component.translatable(key)));
		this.tooltipKeys.put(widget, key);
	}

	/** The details of a selection: its name, state and icon, then up to three lines, each in its colour. */
	record Detail(Component name, Component word, int wordColor, StatusTone tone, List<DetailLine> lines, int icon) {
		/** Details whose icon is their tone's. */
		Detail(Component name, Component word, int wordColor, StatusTone tone, List<DetailLine> lines) {
			this(name, word, wordColor, tone, lines, -1);
		}
	}

	record DetailLine(Component text, int color) {
	}

	/**
	 * The details of a landmass of the page, of a neighbour world creation left out, or of one known only from the map. A live
	 * landmass gives a quick fallback's cause first, then where it is and how big, then why it stands as it does or the budget it
	 * was computed with, then its times; lines it lacks close up.
	 */
	@Nullable
	static Detail detail(@Nullable Landmass row, @Nullable HydrologySnapshot.PreparationNeighbor neighbor, @Nullable HydrologyMapTile.Owner owner, ZoneId zone) {
		if (row != null) {
			HydrologySnapshot.State shown = row.mapState();
			List<Component> texts = new ArrayList<>();
			if (hasQuickCause(row)) texts.add(HydrologyText.reason(row.reason()));
			Component place = place(row);
			if (place != null) texts.add(place);
			Component reason = reasonLine(row);
			Component budget = row.appliedQuality() == null || row.nodeBudget() == 0 ? null
				: Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_BUDGET, HydrologyText.quality(row.appliedQuality()), HydrologyText.millions(row.nodeBudget()));
			if (reason != null) texts.add(reason);
			else if (budget != null) texts.add(budget);
			Component times = times(row, zone);
			if (times != null) texts.add(times);
			List<DetailLine> lines = new ArrayList<>();
			for (int i = 0; i < texts.size(); i++) {
				lines.add(new DetailLine(texts.get(i), i == 0 ? HydrologyPalette.TEXT_DIM : HydrologyPalette.TEXT_FAINT));
			}
			return new Detail(HydrologyText.landmass(row.id()), HydrologyRows.rowState(shown), HydrologyPalette.stateText(shown), HydrologyPalette.tone(shown), lines,
				HydrologyPalette.icon(shown));
		}
		if (neighbor != null) {
			return new Detail(HydrologyText.landmass(neighbor.id()), HydrologyText.neighborState(neighbor.state()), HydrologyPalette.neighborText(neighbor.state()),
				HydrologyPalette.neighborTone(neighbor.state()), List.of(new DetailLine(HydrologyText.neighborReason(neighbor.reason()), HydrologyPalette.TEXT_DIM),
					new DetailLine(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ANCHOR, neighbor.anchor().x(), neighbor.anchor().z()), HydrologyPalette.TEXT_FAINT)));
		}
		if (owner != null) {
			return new Detail(HydrologyText.landmass(owner.id()), HydrologyRows.rowState(owner.state()), HydrologyPalette.stateText(owner.state()),
				HydrologyPalette.tone(owner.state()), List.of(new DetailLine(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_OTHER_PAGE), HydrologyPalette.TEXT_FAINT)),
				HydrologyPalette.icon(owner.state()));
		}
		return null;
	}

	@Nullable
	private static Component place(Landmass row) {
		if (row.anchor() == null && row.bounds() == null) return null;
		var place = Component.empty();
		if (row.anchor() != null) place.append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ANCHOR, row.anchor().x(), row.anchor().z()));
		if (row.bounds() != null) {
			if (row.anchor() != null) place.append(" · ");
			place.append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_SIZE, row.bounds().maxX() - row.bounds().minX() + 1,
				row.bounds().maxZ() - row.bounds().minZ() + 1));
		}
		return place;
	}

	// Why the landmass stands as it does: its reason, and for a refusal that it keeps RTF's rivers, unless a quick cause, the reason or,
	// for an islet, its state word said it already.
	@Nullable
	private static Component reasonLine(Landmass row) {
		List<Component> parts = new ArrayList<>();
		if (row.reason() != Reason.NONE && row.reason() != Reason.QUICK_HYDROLOGY && !hasQuickCause(row)) parts.add(HydrologyText.reason(row.reason()));
		if (row.state() == HydrologySnapshot.State.REFUSED && row.reason() != Reason.WORLD_REFUSAL && row.reason() != Reason.NO_COASTAL_BASIN) {
			parts.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_RTF_RIVERS));
		}
		return parts.isEmpty() ? null : HydrologyRows.join(parts);
	}

	@Nullable
	private static Component times(Landmass row, ZoneId zone) {
		if (row.startedAtMillis() < 0 && row.elapsedMillis() < 0) {
			return row.origin() == HydrologySnapshot.Origin.COMMITTED_METADATA ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_SAVED) : null;
		}
		var times = Component.empty();
		if (row.startedAtMillis() >= 0) times.append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_STARTED, HydrologyText.clock(row.startedAtMillis(), zone)));
		if (row.elapsedMillis() >= 0) {
			if (row.startedAtMillis() >= 0) times.append(" · ");
			times.append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ELAPSED, HydrologyText.duration(row.elapsedMillis())));
		}
		return times;
	}

	private static boolean hasQuickCause(@Nullable Landmass row) {
		return row != null && row.mapState() == HydrologySnapshot.State.QUICK_HYDROLOGY && row.reason() != Reason.QUICK_HYDROLOGY;
	}

	/** The details as a tooltip: the name with its state, then every line. */
	static List<FormattedCharSequence> detailTooltip(Detail detail) {
		List<FormattedCharSequence> lines = new ArrayList<>();
		lines.add(Component.empty().append(detail.name().copy().withColor(HydrologyPalette.TITLE)).append(Component.literal(" · ").withColor(HydrologyPalette.TEXT_DIM))
			.append(detail.word().copy().withColor(detail.wordColor())).getVisualOrderText());
		for (DetailLine line : detail.lines()) {
			lines.add(line.text().copy().withColor(line.color()).getVisualOrderText());
		}
		return lines;
	}

	// A detail's first line: its icon, its name in white, and its state word at the right in the state's colour.
	private void drawDetailHead(GuiGraphics graphics, Detail detail, int x, int y, int width) {
		HydrologyRows.icon(FluvialCanvas.of(graphics, this.font), detail.tone(), detail.icon(), x, y);
		int wordWidth = Math.min(this.font.width(detail.word()), width / 2);
		graphics.drawString(this.font, HydrologyRows.fit(this.font, detail.name(), width - 12 - wordWidth - 6), x + 12, y, HydrologyPalette.TITLE, false);
		graphics.drawString(this.font, HydrologyRows.fit(this.font, detail.word(), wordWidth), x + width - wordWidth, y, detail.wordColor(), false);
	}

	// Draws a detail line cut to a width; returns whether it was cut.
	private boolean drawDetailLine(GuiGraphics graphics, DetailLine line, int x, int y, int width) {
		graphics.drawString(this.font, HydrologyRows.fit(this.font, line.text(), width), x, y, line.color(), false);
		return this.font.width(line.text()) > width;
	}

	/** The pager's text: the page, then why the list may be short, while indexing runs or when world creation's island search stopped at its limit. */
	static Component pagerLine(int page, boolean indexComplete, boolean neighborDiscoveryComplete) {
		return pagerLine(page, indexComplete, neighborDiscoveryComplete, false, false);
	}

	/**
	 * The pager's text within a width: the long notes when they fit, then the short indexing note, then both notes short, so the
	 * search note stays readable while indexing runs.
	 */
	static Component pagerLine(int page, boolean indexComplete, boolean neighborDiscoveryComplete, ToIntFunction<Component> width, int maxWidth) {
		Component full = pagerLine(page, indexComplete, neighborDiscoveryComplete, false, false);
		if (width.applyAsInt(full) <= maxWidth) return full;
		Component shorter = pagerLine(page, indexComplete, neighborDiscoveryComplete, true, false);
		if (width.applyAsInt(shorter) <= maxWidth) return shorter;
		return pagerLine(page, indexComplete, neighborDiscoveryComplete, true, true);
	}

	private static Component pagerLine(int page, boolean indexComplete, boolean neighborDiscoveryComplete, boolean shortIndexing, boolean shortSearch) {
		List<Component> parts = new ArrayList<>();
		parts.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_PAGE, page));
		if (!indexComplete) {
			parts.add(Component.translatable(shortIndexing ? RTFTranslationKeys.GUI_HYDROLOGY_LIST_INDEXING_SHORT : RTFTranslationKeys.GUI_HYDROLOGY_LIST_INDEXING));
		}
		if (!neighborDiscoveryComplete) {
			parts.add(Component.translatable(shortSearch ? RTFTranslationKeys.GUI_HYDROLOGY_LIST_SEARCH_STOPPED_SHORT : RTFTranslationKeys.GUI_HYDROLOGY_LIST_SEARCH_STOPPED));
		}
		return HydrologyRows.join(parts);
	}

	/** The detail block's lines for a neighbour's creation row: its name, state and why; then where it is. */
	@Nullable
	static Component neighborDetailLine(HydrologySnapshot.PreparationNeighbor neighbor, int line) {
		return switch (line) {
			case 0 -> Component.empty().append(HydrologyText.landmass(neighbor.id())).append(" · ").append(HydrologyText.neighborState(neighbor.state()))
				.append(" · ").append(HydrologyText.neighborReason(neighbor.reason()));
			case 1 -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ANCHOR, neighbor.anchor().x(), neighbor.anchor().z());
			default -> null;
		};
	}

	// The tabs. Each owns its widgets; TabManager adds and removes them as the player switches.

	abstract class Panel implements Tab {
		protected final List<AbstractWidget> widgets = new ArrayList<>();

		protected <T extends AbstractWidget> T add(T widget) {
			this.widgets.add(widget);
			return widget;
		}

		@Override
		public void visitChildren(Consumer<AbstractWidget> visitor) {
			this.widgets.forEach(visitor);
		}

		@Override
		public void doLayout(ScreenRectangle area) {
			HydrologyScreen.this.currentTab = this.getClass();
			if (this != HydrologyScreen.this.mapTab) {
				// Leaving the map tab any other way than by its own button ends picking a point.
				HydrologyScreen.this.pickMode = false;
			}
			this.place(new Rect(area.left(), area.top(), area.width(), area.height()));
			if (HydrologyScreen.this.map != null) {
				HydrologyScreen.this.updatePresence();
				HydrologyScreen.this.refreshWidgets();
			}
		}

		abstract void place(Rect area);

		abstract void refresh(boolean operator);

		abstract void render(GuiGraphics graphics, int mouseX, int mouseY);
	}

	/** The stacked screen's map: the map, its legend in two columns, the selected landmass and what to do with it, or the point to queue. */
	final class MapTab extends Panel {
		final Button viewDetail;
		final Button computeFull;
		final Button computeQuick;
		final Button confirm;
		// The line about the selected landmass; the two about a point to queue take the row of View details as well, which is hidden then.
		private Rect info = Rect.EMPTY;

		MapTab() {
			this.viewDetail = this.add(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_VIEW_DETAIL),
				button -> HydrologyScreen.this.openTab(HydrologyScreen.this.landmassTab)).build());
			this.computeFull = this.add(HydrologyScreen.this.computeButton(HydrologySnapshot.FastMode.STANDARD));
			this.computeQuick = this.add(HydrologyScreen.this.computeButton(HydrologySnapshot.FastMode.FAST));
			this.confirm = this.add(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_CONFIRM_POINT), button -> this.confirm()).build());
		}

		private void confirm() {
			int[] point = HydrologyScreen.this.point;
			if (point != null) {
				HydrologyScreen.this.queueTab.usePoint(point[0], point[1]);
			}
			HydrologyScreen.this.pickMode = false;
			HydrologyScreen.this.openTab(HydrologyScreen.this.queueTab);
		}

		@Override
		public Component getTabTitle() {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_MAP);
		}

		@Override
		void place(Rect area) {
			Rect aside = HydrologyScreen.this.layout.aside();
			Rect legend = HydrologyScreen.this.layout.legend();
			int y = aside.bottom() - HydrologyLayout.ROW;
			int detailY = y - 4 - HydrologyLayout.ROW;
			placePair(this.computeFull, this.computeQuick, aside.x(), y, aside.width());
			this.viewDetail.setRectangle(aside.width(), HydrologyLayout.ROW, aside.x(), detailY);
			this.confirm.setRectangle(aside.width(), HydrologyLayout.ROW, aside.x(), y);
			this.info = new Rect(aside.x(), legend.bottom() + 8, aside.width(), detailY - 4 - legend.bottom() - 8);
		}

		@Override
		void refresh(boolean operator) {
			boolean picking = HydrologyScreen.this.pickMode;
			HydrologyScreen.this.refreshPair(this.computeFull, this.computeQuick, operator);
			this.viewDetail.active = HydrologyScreen.this.selectedDetail() != null;
			this.confirm.active = HydrologyScreen.this.point != null;
			this.viewDetail.visible = operator && !picking;
			this.computeFull.visible = operator && !picking;
			this.computeQuick.visible = operator && !picking;
			this.confirm.visible = operator && picking;
		}

		@Override
		void render(GuiGraphics graphics, int mouseX, int mouseY) {
			var font = HydrologyScreen.this.font;
			Rect legend = HydrologyScreen.this.layout.legend();
			HydrologyLegend.renderColumns(graphics, font, legend, HydrologyScreen.this.presence::shows);
			if (legend.contains(mouseX, mouseY)) {
				HydrologyScreen.this.setTooltipForNextRenderPass(HydrologyLegend.tooltip());
			}
			graphics.fill(this.info.x(), legend.bottom() + 4, this.info.right(), legend.bottom() + 5, HydrologyPalette.RULE);
			int y = this.info.y() + 1;
			if (HydrologyScreen.this.pickMode) {
				graphics.drawString(font, HydrologyRows.fit(font, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_FORM), this.info.width()), this.info.x(), y,
					HydrologyPalette.TITLE, false);
				int[] point = HydrologyScreen.this.point;
				Component where = point == null ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_HINT_POINT)
					: Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_POINT, point[0], point[1]);
				graphics.drawString(font, HydrologyRows.fit(font, where, this.info.width()), this.info.x(), y + HydrologyScreen.this.layout.line(), point == null ? HydrologyPalette.TEXT_NOTE
					: HydrologyPalette.TEXT_DIM, false);
				return;
			}
			Detail detail = HydrologyScreen.this.selectedDetail();
			if (detail == null) {
				graphics.drawString(font, HydrologyRows.fit(font, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_NONE), this.info.width()), this.info.x(), y,
					HydrologyPalette.TEXT_FAINT, false);
				return;
			}
			HydrologyScreen.this.drawDetailHead(graphics, detail, this.info.x(), y, this.info.width());
			if (this.info.contains(mouseX, mouseY)) {
				HydrologyScreen.this.setTooltipForNextRenderPass(detailTooltip(detail));
			}
		}
	}

	final class LandmassTab extends Panel {
		final HydrologyRows.LandmassList list;
		final Button previous;
		final Button next;
		final Button showOnMap;
		final Button computeFull;
		final Button computeQuick;
		private Rect area = Rect.EMPTY;
		private Rect detail = Rect.EMPTY;
		private Rect pager = Rect.EMPTY;
		// The rule between the pager and the details, or -1 where there is none.
		private int rule = -1;
		// Whether a short tab was laid out with room for a selection's two lines.
		private boolean placedForDetail;

		LandmassTab() {
			this.list = this.add(new HydrologyRows.LandmassList(HydrologyScreen.this.minecraft, id -> HydrologyScreen.this.select(id), HydrologyScreen.this.zone));
			this.previous = this.add(Button.builder(Component.literal("<"), button -> HydrologyScreen.this.changePage(false)).size(HydrologyLayout.ROW, HydrologyLayout.ROW)
				.tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_PAGE_PREVIOUS))).build());
			this.next = this.add(Button.builder(Component.literal(">"), button -> HydrologyScreen.this.changePage(true)).size(HydrologyLayout.ROW, HydrologyLayout.ROW)
				.tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_PAGE_NEXT))).build());
			this.showOnMap = this.add(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_SHOW_ON_MAP), button -> HydrologyScreen.this.showSelectedOnMap()).build());
			this.computeFull = this.add(HydrologyScreen.this.computeButton(HydrologySnapshot.FastMode.STANDARD));
			this.computeQuick = this.add(HydrologyScreen.this.computeButton(HydrologySnapshot.FastMode.FAST));
		}

		@Override
		public Component getTabTitle() {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_LANDMASSES, 0);
		}

		/** A short tab folds the details away until something is selected, then shows two lines and the rest on hover. */
		boolean shortTab() {
			return this.area.height() < TALL_TAB;
		}

		Rect detailArea() {
			return this.detail;
		}

		@Override
		void place(Rect area) {
			this.area = area;
			int row = HydrologyLayout.ROW;
			int buttonsY = area.bottom() - row;
			// Half the row for the two ways to compute, or two thirds of it where half would cut their labels.
			int show = (area.width() - 4) / 2;
			if (!HydrologyScreen.this.pairFits(area.width() - 4 - show)) show = (area.width() - 8) / 3;
			this.showOnMap.setRectangle(show, row, area.x(), buttonsY);
			placePair(this.computeFull, this.computeQuick, area.x() + show + 4, buttonsY, area.width() - 4 - show);
			if (!this.shortTab()) {
				// The list keeps the whole rows that fit above the fixed block; the pager sits right under it and the details take the rest.
				this.list.place(area.x(), area.y(), area.width(), area.height() - BOTTOM_BLOCK);
				this.pager = new Rect(area.x(), this.list.getBottom() + 4, area.width(), row);
				this.rule = this.pager.bottom() + 5;
				this.detail = new Rect(area.x(), this.rule + 6, area.width(), buttonsY - 6 - this.rule - 6);
			} else {
				this.placedForDetail = HydrologyScreen.this.selectedDetail() != null;
				if (this.placedForDetail) {
					this.detail = new Rect(area.x(), buttonsY - 4 - SHORT_DETAIL, area.width(), SHORT_DETAIL);
					this.pager = new Rect(area.x(), this.detail.y() - 4 - row, area.width(), row);
					this.rule = this.detail.y() - 2;
				} else {
					this.detail = new Rect(area.x(), buttonsY, area.width(), 0);
					this.pager = new Rect(area.x(), buttonsY - 4 - row, area.width(), row);
					this.rule = -1;
				}
				this.list.place(area.x(), area.y(), area.width(), this.pager.y() - 4 - area.y());
			}
			this.previous.setPosition(this.pager.right() - 2 * row - 2, this.pager.y());
			this.next.setPosition(this.pager.right() - row, this.pager.y());
		}

		private int shownVersion = -1;

		@Override
		void refresh(boolean operator) {
			if (this.shownVersion != HydrologyScreen.this.model.version()) {
				this.shownVersion = HydrologyScreen.this.model.version();
				this.list.show(HydrologyScreen.this.model.rows(), this.neighborRows(), HydrologyScreen.this.selectedId);
			}
			if (this.area != Rect.EMPTY && this.shortTab() && (HydrologyScreen.this.selectedDetail() != null) != this.placedForDetail) {
				this.place(this.area);
				this.list.selectId(HydrologyScreen.this.selectedId);
			}
			this.previous.active = operator && HydrologyScreen.this.model.hasPreviousPage();
			this.next.active = operator && HydrologyScreen.this.model.nextPageCursor() != null;
			String selected = HydrologyScreen.this.selectedId;
			boolean placed = HydrologyScreen.this.model.row(selected) != null || HydrologyScreen.this.model.preparationNeighbor(selected) != null;
			this.showOnMap.active = placed;
			tooltip(this.showOnMap, selected == null ? RTFTranslationKeys.GUI_HYDROLOGY_SHOW_ON_MAP_DISABLED : null);
			HydrologyScreen.this.refreshPair(this.computeFull, this.computeQuick, operator);
		}

		// The creation rows of neighbours follow the live rows of the first page only.
		private List<HydrologySnapshot.PreparationNeighbor> neighborRows() {
			var model = HydrologyScreen.this.model;
			return model.hasPreviousPage() ? List.of() : model.preparationNeighbors();
		}

		@Override
		void render(GuiGraphics graphics, int mouseX, int mouseY) {
			var font = HydrologyScreen.this.font;
			var model = HydrologyScreen.this.model;
			if (this.list.children().isEmpty()) {
				drawCentered(graphics, font, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LIST_EMPTY), this.list.getX() + this.list.getWidth() / 2,
					this.list.getY() + 12, HydrologyPalette.TEXT_FAINT);
			}
			boolean noted = !model.indexComplete() || !model.neighborDiscoveryComplete();
			int pagerTextWidth = this.previous.getX() - 6 - this.pager.x() - 2;
			Component pagerText = pagerLine(model.pageNumber(), model.indexComplete(), model.neighborDiscoveryComplete(), font::width, pagerTextWidth);
			graphics.drawString(font, HydrologyRows.fit(font, pagerText, pagerTextWidth), this.pager.x() + 2, this.pager.y() + 6,
				noted ? HydrologyPalette.TEXT_NOTE : HydrologyPalette.TEXT_FAINT, false);
			if (noted && mouseX >= this.pager.x() && mouseX < this.previous.getX() - 2 && mouseY >= this.pager.y() && mouseY < this.pager.bottom()) {
				HydrologyScreen.this.setTooltipForNextRenderPass(font.split(pagerLine(model.pageNumber(), model.indexComplete(), model.neighborDiscoveryComplete()),
					Tooltips.WIDTH));
			}
			if (this.rule >= 0) {
				graphics.fill(this.area.x(), this.rule, this.area.right(), this.rule + 1, HydrologyPalette.RULE);
			}
			Detail detail = HydrologyScreen.this.selectedDetail();
			if (detail == null) {
				if (!this.shortTab()) {
					drawCentered(graphics, font, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_NONE), this.detail.x() + this.detail.width() / 2,
						this.detail.y() + (this.detail.height() - 9) / 2, HydrologyPalette.TEXT_FAINT);
				}
				return;
			}
			int x = this.detail.x(), width = this.detail.width();
			boolean cut;
			if (this.shortTab()) {
				int y = this.detail.y() + (this.detail.height() - 9 - HydrologyLayout.LINE) / 2;
				HydrologyScreen.this.drawDetailHead(graphics, detail, x, y, width);
				cut = detail.lines().size() > 1;
				if (!detail.lines().isEmpty()) {
					cut |= HydrologyScreen.this.drawDetailLine(graphics, detail.lines().getFirst(), x, y + HydrologyLayout.LINE, width);
				}
			} else {
				int pitch = detailPitch(this.detail.height());
				int shown = Math.min(detail.lines().size(), (this.detail.height() - 9) / pitch);
				// Under the rule; the rows the list could not use go above the buttons.
				int y = this.detail.y() + 1;
				HydrologyScreen.this.drawDetailHead(graphics, detail, x, y, width);
				cut = shown < detail.lines().size();
				for (int i = 0; i < shown; i++) {
					cut |= HydrologyScreen.this.drawDetailLine(graphics, detail.lines().get(i), x, y + (i + 1) * pitch, width);
				}
			}
			if (cut && this.detail.contains(mouseX, mouseY)) {
				HydrologyScreen.this.setTooltipForNextRenderPass(detailTooltip(detail));
			}
		}
	}

	/** The spacing of the four detail lines on a tall tab: thirteen pixels where they fit, closer on a short one, never under a text line. */
	static int detailPitch(int height) {
		return Math.max(HydrologyLayout.LINE, Math.min(13, (height - 9) / 3));
	}

	final class QueueTab extends Panel {
		final HydrologyRows.PendingList list;
		final Button cancel;
		final EditBox x;
		final EditBox z;
		final EditBox radius;
		final Button queueFull;
		final Button queueQuick;
		// The stacked screen picks the point on its map tab.
		@Nullable
		final Button pickOnMap;
		private Rect area = Rect.EMPTY;
		private int titleY = -1;
		private int rule;
		private boolean shortRadius;
		// Each box's label width, at most a third of its group so a long translation cannot crowd the box out.
		private final int[] labelWidths = new int[3];

		QueueTab() {
			this.list = this.add(new HydrologyRows.PendingList(HydrologyScreen.this.minecraft, pending -> HydrologyScreen.this.selectedRequest = pending));
			this.cancel = this.add(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_CANCEL), button -> {
				if (HydrologyScreen.this.selectedRequest != null) HydrologyScreen.this.send(new HydrologyControlRequest.Cancel(HydrologyScreen.this.selectedRequest.key()));
			}).tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_CANCEL_TOOLTIP))).build());
			this.x = this.add(this.number(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_X, true));
			this.z = this.add(this.number(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_Z, true));
			this.radius = this.add(this.number(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_RADIUS, false));
			this.queueFull = this.add(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_COMPUTE_FULL), button -> this.submit(HydrologySnapshot.FastMode.STANDARD))
				.tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_FULL_TOOLTIP))).build());
			this.queueQuick = this.add(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_COMPUTE_QUICK), button -> this.submit(HydrologySnapshot.FastMode.FAST))
				.tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_QUICK_TOOLTIP))).build());
			// Their help covers the numbers above them, which are read last just before the click.
			this.queueFull.setTooltipDelay(HELP_OVER_FIELDS_DELAY);
			this.queueQuick.setTooltipDelay(HELP_OVER_FIELDS_DELAY);
			this.pickOnMap = HydrologyScreen.this.layout.stacked() ? this.add(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_PICK_ON_MAP), button -> {
				HydrologyScreen.this.pickMode = true;
				HydrologyScreen.this.openTab(Objects.requireNonNull(HydrologyScreen.this.mapTab));
				HydrologyScreen.this.refreshWidgets();
			}).tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_HINT_POINT))).build()) : null;
		}

		private EditBox number(String hint, boolean signed) {
			EditBox box = new EditBox(HydrologyScreen.this.font, 0, 0, 0, HydrologyLayout.ROW, Component.translatable(hint));
			box.setMaxLength(9);
			box.setFilter(text -> text.matches(signed ? "-?\\d*" : "\\d*"));
			return box;
		}

		void usePoint(int blockX, int blockZ) {
			this.x.setValue(Integer.toString(blockX));
			this.z.setValue(Integer.toString(blockZ));
		}

		@Nullable
		static HydrologyControlRequest.RequestKey parse(String x, String z, String radius) {
			try {
				int px = Integer.parseInt(x), pz = Integer.parseInt(z), r = Integer.parseInt(radius.isEmpty() ? "0" : radius);
				if (Math.abs((long) px) > HydrologyLimits.WORLD_LIMIT || Math.abs((long) pz) > HydrologyLimits.WORLD_LIMIT || r < 0 || r > HydrologyLimits.MAX_RADIUS) {
					return null;
				}
				return new HydrologyControlRequest.RequestKey(px, pz, r);
			} catch (NumberFormatException invalid) {
				return null;
			}
		}

		private void submit(HydrologySnapshot.FastMode mode) {
			HydrologyControlRequest.RequestKey key = parse(this.x.getValue(), this.z.getValue(), this.radius.getValue());
			if (key == null) {
				HydrologyScreen.this.localFeedback = new HydrologyControls.Feedback(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_INVALID),
					HydrologyControls.Tone.REFUSED, HydrologyScreen.this.clock.getAsLong());
				return;
			}
			HydrologyScreen.this.send(new HydrologyControlRequest.Pregenerate(key, mode));
		}

		@Override
		public Component getTabTitle() {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_QUEUE, 0);
		}

		/** The radius label, or R where the column is too narrow for it; then the box says what R is on hover. */
		Component radiusLabel() {
			return this.shortRadius ? Component.literal("R") : Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_RADIUS);
		}

		@Override
		void place(Rect area) {
			this.area = area;
			int row = HydrologyLayout.ROW;
			int addY = area.bottom() - row;
			int fieldsY;
			if (area.height() >= TALL_TAB) {
				// The list and Cancel sit as the landmass tab's list and pager do; the form keeps to the bottom under its white title.
				this.list.place(area.x(), area.y(), area.width(), area.height() - BOTTOM_BLOCK);
				this.cancel.setRectangle(Math.min(120, area.width()), row, area.right() - Math.min(120, area.width()), this.list.getBottom() + 4);
				this.rule = this.cancel.getBottom() + 5;
				fieldsY = addY - 32;
				this.titleY = fieldsY - 20;
			} else {
				fieldsY = addY - 30;
				this.rule = fieldsY - 8;
				this.cancel.setRectangle(area.width(), row, area.x(), this.rule - 4 - row);
				this.list.place(area.x(), area.y(), area.width(), this.cancel.getY() - 2 - area.y());
				this.titleY = -1;
			}
			Font font = HydrologyScreen.this.font;
			int group = (area.width() - 2 * 6) / 3;
			int radiusLabel = font.width(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_RADIUS));
			this.shortRadius = area.width() - 2 * group - 12 - radiusLabel - 4 < 40;
			int cursor = area.x();
			EditBox[] boxes = { this.x, this.z, this.radius };
			Component[] labels = { Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_X), Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_Z), this.radiusLabel() };
			for (int i = 0; i < boxes.length; i++) {
				int end = i == boxes.length - 1 ? area.right() : cursor + group;
				this.labelWidths[i] = Math.min(font.width(labels[i]), (end - cursor) / 3);
				int boxX = cursor + this.labelWidths[i] + 4;
				boxes[i].setRectangle(end - boxX, row, boxX, fieldsY);
				cursor = end + 6;
			}
			this.radius.setTooltip(this.shortRadius ? Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_RADIUS)) : null);
			// A box sized after its text was set scrolls that text out of sight; show each from its start.
			if (this.radius.getValue().isEmpty()) this.radius.setValue("0");
			for (EditBox box : boxes) box.moveCursorToStart(false);
			if (this.pickOnMap != null) {
				this.pickOnMap.setRectangle(MAP_BUTTON, row, area.x(), addY);
				placePair(this.queueFull, this.queueQuick, area.x() + MAP_BUTTON + 4, addY, area.width() - MAP_BUTTON - 4);
			} else {
				placePair(this.queueFull, this.queueQuick, area.x(), addY, area.width());
			}
		}

		private int shownVersion = -1;
		private int shownRequests = -1;

		@Override
		void refresh(boolean operator) {
			if (this.shownVersion != HydrologyScreen.this.model.version() || this.shownRequests != HydrologyScreen.this.controls.version()) {
				this.shownVersion = HydrologyScreen.this.model.version();
				this.shownRequests = HydrologyScreen.this.controls.version();
				this.list.show(HydrologyScreen.this.requests(), HydrologyScreen.this.selectedRequest);
				// A request that finished or was cancelled leaves the list, and with it the selection.
				HydrologyRows.PendingList.Row still = this.list.getSelected();
				HydrologyScreen.this.selectedRequest = still == null ? null : still.pending();
			}
			this.cancel.active = operator && HydrologyScreen.this.selectedRequest != null && !HydrologyScreen.this.controls.waiting(HydrologyControlRequest.Cancel.class);
			this.x.setEditable(operator);
			this.z.setEditable(operator);
			this.radius.setEditable(operator);
			boolean free = operator && !HydrologyScreen.this.controls.waiting(HydrologyControlRequest.Pregenerate.class);
			this.queueFull.active = free;
			this.queueQuick.active = free;
		}

		@Override
		void render(GuiGraphics graphics, int mouseX, int mouseY) {
			var font = HydrologyScreen.this.font;
			if (HydrologyScreen.this.requests().isEmpty()) {
				drawCentered(graphics, font, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_EMPTY), this.list.getX() + this.list.getWidth() / 2,
					this.list.getY() + 12, HydrologyPalette.TEXT_FAINT);
			}
			graphics.fill(this.area.x(), this.rule, this.area.right(), this.rule + 1, HydrologyPalette.RULE);
			if (this.titleY >= 0) {
				Component title = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_FORM);
				graphics.drawString(font, title, this.area.x(), this.titleY, HydrologyPalette.TITLE, false);
				if (HydrologyScreen.this.layout.mapBesideColumn()) {
					Component hint = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_MAP_HINT);
					int room = this.area.width() - font.width(title) - 12;
					FormattedCharSequence shown = HydrologyRows.fit(font, hint, room);
					graphics.drawString(font, shown, this.area.right() - font.width(shown), this.titleY, HydrologyPalette.TEXT_FAINT, false);
				}
			}
			int labelY = this.x.getY() + (HydrologyLayout.ROW - font.lineHeight) / 2 + 1;
			EditBox[] boxes = { this.x, this.z, this.radius };
			Component[] labels = { Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_X), Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_Z), this.radiusLabel() };
			for (int i = 0; i < boxes.length; i++) {
				graphics.drawString(font, HydrologyRows.fit(font, labels[i], this.labelWidths[i]), boxes[i].getX() - this.labelWidths[i] - 4, labelY, HydrologyPalette.TEXT_DIM, false);
			}
		}
	}

	final class SettingsTab extends Panel {
		final HydrologySlider startAhead;
		final HydrologySlider busy;
		final HydrologySlider idle;
		// How new landmasses are computed, and the quality: each press sends the next value and the button shows the server's value.
		final Button fastMode;
		final Button quality;
		// Idle generation as the server reports it (runtime_status_v2). A change sends all four together (idle_settings_v2), and
		// the controls keep the sent values until a newer status than the one they were sent from shows what the server holds.
		final Button idleEnabled;
		final HydrologySlider idleNeighbours;
		final HydrologySlider idleTarget;
		final HydrologySlider idleDuty;
		@Nullable
		private IdleSettings idleSettings;
		private boolean shownEnabled;
		private long heldSession = -1;
		private long heldSequence = -1;
		@Nullable
		private IdleAccess idleAccess;
		// The controls are laid out for the top of the page; a column too short for all of them scrolls by whole steps, and a control
		// shows only while it lies wholly inside the column.
		private record Slot(AbstractWidget widget, int x, int y, int width) {
		}

		private final List<Slot> slots = new ArrayList<>();
		private Rect area = Rect.EMPTY;
		// The font the selectors were fitted with: another font may need another layout.
		@Nullable
		private Font placedFont;
		private int idleCaptionY;
		private int controlsEnd;
		private boolean scrolls;
		private int scroll;
		static final int MAX_WORKERS = 32;
		/** The strip at the right of a scrolling column that holds its scroll bar. */
		static final int SCROLLBAR = 6;
		/** Two selectors share a row on a short screen from this width of each, their labels scrolling in the button. */
		static final int MIN_PAIRED_SELECTOR = 90;
		/** From this column width the two worker sliders share a row, so the FAST row takes no room from the notes. */
		static final int PAIRED_WORKERS_WIDTH = 288;
		/** Under the white "Computation" title. */
		static final int CONTROLS_TOP = 16;
		/** One control row and the gap under it. */
		static final int STEP = HydrologyLayout.ROW + 4;
		// From the last control to the rule over the notes, and from the rule to the notes.
		private static final int RULE_GAP = 12;
		private static final int NOTES_GAP = 8;
		// A button's label is drawn two pixels in from either edge and scrolls when it is wider.
		private static final int BUTTON_TEXT_INSET = 4;

		SettingsTab() {
			this.startAhead = this.add(new HydrologySlider(0, HydrologyLimits.MAX_START_AHEAD, 256, 2048,
				blocks -> blocks == 0 ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_START_AHEAD_OFF) : Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_START_AHEAD, blocks),
				blocks -> HydrologyScreen.this.send(new HydrologyControlRequest.SetStartAhead(blocks))));
			this.startAhead.setTooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_START_AHEAD_TOOLTIP)));
			this.busy = this.add(new HydrologySlider(0, MAX_WORKERS, 1, 0,
				count -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_BUSY_WORKERS, HydrologyText.workers(count)), count -> this.sendWorkers()));
			this.busy.setTooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_BUSY_WORKERS_TOOLTIP)));
			this.idle = this.add(new HydrologySlider(0, MAX_WORKERS, 1, 0,
				count -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_WORKERS, HydrologyText.workers(count)), count -> this.sendWorkers()));
			this.idle.setTooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_WORKERS_TOOLTIP)));
			this.fastMode = this.add(Button.builder(fastModeMessage(null), button -> this.sendFastMode())
				.tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE_TOOLTIP))).build());
			this.quality = this.add(Button.builder(qualityMessage(null), button -> this.sendQuality())
				.tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_TOOLTIP))).build());
			this.idleEnabled = this.add(Button.builder(CommonComponents.EMPTY, button -> {
				this.shownEnabled = !this.shownEnabled;
				this.labelEnabled();
				this.sendIdle();
			}).build());
			this.idleNeighbours = this.add(new HydrologySlider(0, 4, 1, 2, count -> this.idleValue(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_NEIGHBOURS, count), count -> this.sendIdle()));
			this.idleTarget = this.add(new HydrologySlider(1, 40, 1, 35, mspt -> this.idleValue(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_TARGET, mspt), mspt -> this.sendIdle()));
			this.idleDuty = this.add(new HydrologySlider(0, 100, 5, 25, duty -> this.idleValue(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_DUTY, duty), duty -> this.sendIdle()));
			for (AbstractWidget control : this.idleControls()) {
				control.active = false;
			}
		}

		/** Why the idle controls can or cannot be used: their tooltips change only when this does. */
		enum IdleAccess { ADJUSTABLE, OPERATORS_ONLY, NOT_ADJUSTABLE, WAITING }

		// Sends the four shown values together, and holds them on screen against the status they were sent from.
		private void sendIdle() {
			RuntimeStatusV2 runtime = HydrologyScreen.this.session.runtime();
			if (this.idleSettings == null || runtime == null) {
				return;
			}
			if (HydrologyScreen.this.session.sendIdle(this.shownEnabled, this.idleTarget.intValue(), this.idleDuty.intValue(), this.idleNeighbours.intValue())) {
				this.heldSession = runtime.sessionId();
				this.heldSequence = runtime.sequence();
				HydrologyScreen.this.refreshWidgets();
			}
		}

		private void labelEnabled() {
			Component enabled = this.idleSettings == null ? Component.literal(HydrologyText.UNKNOWN)
				: this.shownEnabled ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF;
			this.idleEnabled.setMessage(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_ENABLED, enabled));
		}

		List<AbstractWidget> idleControls() {
			return List.of(this.idleEnabled, this.idleNeighbours, this.idleTarget, this.idleDuty);
		}

		// A value the server reported, or a dash before it reports one.
		private Component idleValue(String key, int value) {
			return Component.translatable(key, this.idleSettings == null ? HydrologyText.UNKNOWN : Integer.toString(value));
		}

		/** The caption over the idle controls: what they are, and on a server that does not take a change, that they cannot be changed here. */
		static Component idleCaption(boolean adjustable) {
			var caption = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_IDLE);
			return adjustable ? caption : caption.append(" · ").append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_NOT_ADJUSTABLE));
		}

		/** Whether, and why not, the idle controls can be used: an operator, on a server that takes the write, knowing the values. */
		IdleAccess idleAccess(boolean operator) {
			if (!operator) return IdleAccess.OPERATORS_ONLY;
			if (!HydrologyScreen.this.session.idleWritable()) return IdleAccess.NOT_ADJUSTABLE;
			if (this.idleSettings == null || HydrologyScreen.this.controls.waitingIdle()) return IdleAccess.WAITING;
			return IdleAccess.ADJUSTABLE;
		}

		private void showAccess(IdleAccess access) {
			for (AbstractWidget control : this.idleControls()) {
				control.active = access == IdleAccess.ADJUSTABLE;
			}
			if (access == this.idleAccess) {
				return;
			}
			this.idleAccess = access;
			switch (access) {
				case OPERATORS_ONLY -> this.idleTooltips(RTFTranslationKeys.GUI_HYDROLOGY_OPERATORS_ONLY, RTFTranslationKeys.GUI_HYDROLOGY_OPERATORS_ONLY,
					RTFTranslationKeys.GUI_HYDROLOGY_OPERATORS_ONLY, RTFTranslationKeys.GUI_HYDROLOGY_OPERATORS_ONLY);
				case NOT_ADJUSTABLE -> this.idleTooltips(RTFTranslationKeys.GUI_HYDROLOGY_NOT_ADJUSTABLE_TOOLTIP, RTFTranslationKeys.GUI_HYDROLOGY_NOT_ADJUSTABLE_TOOLTIP,
					RTFTranslationKeys.GUI_HYDROLOGY_NOT_ADJUSTABLE_TOOLTIP, RTFTranslationKeys.GUI_HYDROLOGY_NOT_ADJUSTABLE_TOOLTIP);
				case ADJUSTABLE, WAITING -> this.idleTooltips(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_ENABLED_TOOLTIP, RTFTranslationKeys.GUI_HYDROLOGY_IDLE_NEIGHBOURS_TOOLTIP,
					RTFTranslationKeys.GUI_HYDROLOGY_IDLE_TARGET_TOOLTIP, RTFTranslationKeys.GUI_HYDROLOGY_IDLE_DUTY_TOOLTIP);
			}
		}

		private void idleTooltips(String enabled, String neighbours, String target, String duty) {
			this.idleEnabled.setTooltip(Tooltips.create(Component.translatable(enabled)));
			this.idleNeighbours.setTooltip(Tooltips.create(Component.translatable(neighbours)));
			this.idleTarget.setTooltip(Tooltips.create(Component.translatable(target)));
			this.idleDuty.setTooltip(Tooltips.create(Component.translatable(duty)));
		}

		private void sendWorkers() {
			HydrologyScreen.this.send(new HydrologyControlRequest.SetWorkers(this.busy.intValue(), this.idle.intValue()));
		}

		private void sendFastMode() {
			HydrologySnapshot.Settings settings = HydrologyScreen.this.model.settings();
			if (settings != null) {
				HydrologyScreen.this.send(new HydrologyControlRequest.SetFastMode(otherMode(settings.effectiveFastMode())));
			}
		}

		/** The way to compute a press asks for: the one not in force. */
		static HydrologySnapshot.FastMode otherMode(HydrologySnapshot.FastMode effective) {
			return effective == HydrologySnapshot.FastMode.FAST ? HydrologySnapshot.FastMode.STANDARD : HydrologySnapshot.FastMode.FAST;
		}

		/** The way to compute in force, a dash before the server reports one, and a note while earlier work keeps the one it started with. */
		static Component fastModeMessage(@Nullable HydrologySnapshot.Settings settings) {
			if (settings == null) {
				return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE, HydrologyText.UNKNOWN);
			}
			var message = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE, HydrologyText.mode(settings.effectiveFastMode()));
			if (settings.pendingFastMode() != null) {
				message.append(" · ").append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE_PENDING));
			}
			return message;
		}

		private void sendQuality() {
			HydrologySnapshot.Settings settings = HydrologyScreen.this.model.settings();
			if (settings != null) {
				// The snapshot lags the server by up to a second, so a quality the server already applied stands in for it.
				var current = HydrologyScreen.this.controls.qualityAfterApplied(settings.qualityMode(), HydrologyScreen.this.clock.getAsLong());
				HydrologyScreen.this.send(new HydrologyControlRequest.SetQuality(nextQuality(current)));
			}
		}

		/** The quality a press asks for: Preset, then each named quality from the coarsest, then Preset again. */
		static HydrologySnapshot.Quality nextQuality(HydrologySnapshot.Quality quality) {
			HydrologySnapshot.Quality[] qualities = HydrologySnapshot.Quality.values();
			return qualities[(quality.ordinal() + 1) % qualities.length];
		}

		/** The quality as the server holds it, naming what Preset resolves to, or a dash before it reports one. */
		static Component qualityMessage(@Nullable HydrologySnapshot.Settings settings) {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY,
				settings == null ? HydrologyText.UNKNOWN : HydrologyText.qualityMode(settings.qualityMode(), settings.effectiveQuality()));
		}

		/** Whether both selectors' longest settled labels fit side by side at these widths, so neither has to scroll. */
		static boolean selectorsFit(ToIntFunction<Component> width, int fastWidth, int qualityWidth) {
			int fast = 0;
			for (HydrologySnapshot.FastMode effective : List.of(HydrologySnapshot.FastMode.STANDARD, HydrologySnapshot.FastMode.FAST)) {
				fast = Math.max(fast, width.applyAsInt(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE, HydrologyText.mode(effective))));
			}
			int quality = 0;
			for (HydrologySnapshot.Quality mode : HydrologySnapshot.Quality.values()) {
				for (HydrologySnapshot.Quality effective : HydrologySnapshot.Quality.values()) {
					if (effective != HydrologySnapshot.Quality.PRESET) {
						quality = Math.max(quality, width.applyAsInt(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY, HydrologyText.qualityMode(mode, effective))));
					}
				}
			}
			return fast + BUTTON_TEXT_INSET <= fastWidth && quality + BUTTON_TEXT_INSET <= qualityWidth;
		}

		@Override
		public Component getTabTitle() {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_SETTINGS);
		}

		@Override
		void place(Rect area) {
			this.area = area;
			this.placedFont = HydrologyScreen.this.font;
			boolean pairedWorkers = area.width() >= PAIRED_WORKERS_WIDTH;
			int selectorsY = CONTROLS_TOP + (pairedWorkers ? 2 : 3) * STEP;
			int pair = (area.width() - 4) / 2;
			// On a column wide enough for paired workers the selectors pair too, each with its whole label, or with a label that
			// scrolls in its button when the column is too short for them to stack. A narrower column stacks every control.
			boolean pairedSelectors = pairedWorkers && selectorsFit(HydrologyScreen.this.font::width, pair, area.width() - 4 - pair);
			if (pairedWorkers && !pairedSelectors && controlsEnd(selectorsY, false) > area.height() && area.width() >= 2 * MIN_PAIRED_SELECTOR + 4) {
				pairedSelectors = true;
			}
			this.idleCaptionY = selectorsY + (pairedSelectors ? 0 : STEP) + HydrologyLayout.ROW + RULE_GAP;
			this.controlsEnd = controlsEnd(selectorsY, pairedSelectors);
			this.scrolls = this.needsScroll();
			int width = this.scrolls ? area.width() - SCROLLBAR : area.width();
			pair = (width - 4) / 2;
			this.slots.clear();
			this.slot(this.startAhead, 0, CONTROLS_TOP, width);
			if (pairedWorkers) {
				this.slot(this.busy, 0, CONTROLS_TOP + STEP, pair);
				this.slot(this.idle, pair + 4, CONTROLS_TOP + STEP, width - 4 - pair);
			} else {
				this.slot(this.busy, 0, CONTROLS_TOP + STEP, width);
				this.slot(this.idle, 0, CONTROLS_TOP + 2 * STEP, width);
			}
			if (pairedSelectors) {
				this.slot(this.fastMode, 0, selectorsY, pair);
				this.slot(this.quality, pair + 4, selectorsY, width - 4 - pair);
			} else {
				this.slot(this.fastMode, 0, selectorsY, width);
				this.slot(this.quality, 0, selectorsY + STEP, width);
			}
			int rowsY = this.idleCaptionY + 14;
			this.slot(this.idleEnabled, 0, rowsY, pair);
			this.slot(this.idleNeighbours, pair + 4, rowsY, width - 4 - pair);
			this.slot(this.idleTarget, 0, rowsY + STEP, pair);
			this.slot(this.idleDuty, pair + 4, rowsY + STEP, width - 4 - pair);
			this.scroll = Math.min(this.scroll, this.maxScroll());
			this.applyScroll();
		}

		/** Where the idle block ends, below the worker sliders and the selectors that start at {@code selectorsY}. */
		static int controlsEnd(int selectorsY, boolean pairedSelectors) {
			return selectorsY + (pairedSelectors ? 0 : STEP) + HydrologyLayout.ROW + RULE_GAP + 14 + STEP + HydrologyLayout.ROW;
		}

		private void slot(AbstractWidget widget, int x, int y, int width) {
			this.slots.add(new Slot(widget, x, y, width));
		}

		private void applyScroll() {
			for (Slot slot : this.slots) {
				slot.widget().setRectangle(slot.width(), HydrologyLayout.ROW, this.area.x() + slot.x(), this.area.y() + slot.y() - this.scroll);
			}
		}

		private boolean inView(int y, int height) {
			return y >= this.scroll && y + height <= this.scroll + this.area.height();
		}

		private int notesWidth() {
			return this.area.width() - (this.scrolls ? SCROLLBAR : 0);
		}

		// The lines under the controls, wrapped to a width.
		private List<List<FormattedCharSequence>> noteLines(HydrologySnapshot.Settings settings, int width) {
			List<Component> lines = new ArrayList<>();
			lines.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_EFFECTIVE, settings.effectiveBusyWorkers(), settings.effectiveIdleWorkers(),
				settings.blockingWorkers(), settings.concurrency()));
			lines.add(HydrologyText.idleState(HydrologyScreen.this.session.runtime()));
			lines.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_NODES, HydrologyText.millions(settings.nodeBudget())));
			lines.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_SETTINGS_SAVED));
			List<List<FormattedCharSequence>> wrapped = new ArrayList<>();
			for (Component line : lines) {
				wrapped.add(HydrologyScreen.this.font.split(line, width));
			}
			return wrapped;
		}

		// The notes' lines are a text line apart, each note two pixels more.
		private int notePitch() {
			return HydrologyScreen.this.layout.line();
		}

		private int notesExtent(int width) {
			HydrologySnapshot.Settings settings = HydrologyScreen.this.model.settings();
			if (settings == null) {
				return 0;
			}
			int extent = 0;
			for (var wrapped : this.noteLines(settings, width)) {
				extent += wrapped.size() * this.notePitch() + 2;
			}
			return Math.max(0, extent - 2 - (this.notePitch() - 9));
		}

		// The column scrolls when the controls and the notes under them together are taller than it: the notes must be readable too.
		private boolean needsScroll() {
			int notes = this.notesExtent(this.area.width());
			return this.controlsEnd + (notes > 0 ? RULE_GAP + NOTES_GAP + notes : 0) > this.area.height();
		}

		/** Where the notes end, below the top of the column at no scroll. */
		int contentEnd() {
			int notes = this.notesExtent(this.notesWidth());
			return this.controlsEnd + (notes > 0 ? RULE_GAP + NOTES_GAP + notes : 0);
		}

		/** How far the column scrolls: to where the notes under the controls end; nothing while controls and notes fit. */
		int maxScroll() {
			return this.scrolls ? Math.max(0, this.contentEnd() - this.area.height()) : 0;
		}

		int scroll() {
			return this.scroll;
		}

		/** Moves the column by whole control steps, up for negative; returns whether it moved. */
		boolean scrollBy(int steps) {
			return this.scrollTo(Math.max(0, Math.min(this.maxScroll(), this.scroll + steps * STEP)));
		}

		private boolean scrollTo(int target) {
			if (target == this.scroll) {
				return false;
			}
			this.scroll = target;
			this.applyScroll();
			HydrologyScreen.this.refreshWidgets();
			return true;
		}

		/** Whether a point lies on the scroll bar's strip at the column's right, while the column scrolls. */
		boolean onScrollbar(double x, double y) {
			return this.track().contains(x, y);
		}

		/** The scroll bar's strip, or an empty rectangle while the column does not scroll. */
		Rect track() {
			return this.maxScroll() > 0 ? new Rect(this.area.right() - SCROLLBAR, this.area.y(), SCROLLBAR, this.area.height()) : Rect.EMPTY;
		}

		/** The scroll bar's thumb, or an empty rectangle while the column does not scroll. */
		Rect thumb() {
			int max = this.maxScroll();
			return max > 0 ? new Rect(this.area.right() - SCROLLBAR, this.thumbTop(max), SCROLLBAR, this.thumbHeight(max)) : Rect.EMPTY;
		}

		/**
		 * A press on the scroll bar. On the thumb it starts a drag and returns how far below the thumb's top the pointer holds it; on the
		 * track it moves the column a page toward the pointer and returns -1.
		 */
		int pressScrollbar(double y) {
			int max = this.maxScroll();
			int top = this.thumbTop(max);
			if (y >= top && y < top + this.thumbHeight(max)) {
				return (int) (y - top);
			}
			this.scrollBy((y < top ? -1 : 1) * this.pageSteps());
			return -1;
		}

		// A page: as many whole steps as the column shows.
		private int pageSteps() {
			return Math.max(1, this.area.height() / STEP);
		}

		/** Follows a drag of the thumb held {@code grab} pixels below its top: the column settles on the nearest whole step, or its end. */
		void dragScrollbar(double y, int grab) {
			int max = this.maxScroll();
			int track = this.area.height() - this.thumbHeight(max);
			if (max <= 0 || track <= 0) {
				return;
			}
			double wanted = Math.max(0.0D, Math.min(max, (y - grab - this.area.y()) * max / track));
			int step = (int) Math.round(wanted / STEP) * STEP;
			this.scrollTo(max - wanted < Math.abs(wanted - step) ? max : Math.min(step, max));
		}

		private int thumbHeight(int max) {
			int height = this.area.height();
			return Math.max(Math.min(32, height - 8), Math.min(height - 8, height * height / (height + max)));
		}

		private int thumbTop(int max) {
			return this.area.y() + (this.area.height() - this.thumbHeight(max)) * this.scroll / max;
		}

		boolean scrollable() {
			return this.maxScroll() > 0;
		}

		@Override
		void refresh(boolean operator) {
			HydrologySnapshot.Settings settings = HydrologyScreen.this.model.settings();
			if (settings != null) {
				this.startAhead.showServerValue(settings.startAheadBlocks());
				var pair = HydrologyScreen.this.controls.workersAfterApplied(
					new HydrologyControls.Workers(settings.busyWorkers(), settings.idleWorkers()), HydrologyScreen.this.clock.getAsLong());
				this.busy.showServerValue(pair.busy());
				this.idle.showServerValue(pair.idle());
			}
			this.startAhead.active = operator && !HydrologyScreen.this.controls.waiting(HydrologyControlRequest.SetStartAhead.class);
			boolean workers = operator && !HydrologyScreen.this.controls.waiting(HydrologyControlRequest.SetWorkers.class);
			this.busy.active = workers;
			this.idle.active = workers;
			this.fastMode.setMessage(fastModeMessage(settings));
			this.fastMode.active = operator && settings != null && !HydrologyScreen.this.controls.waiting(HydrologyControlRequest.SetFastMode.class);
			this.quality.setMessage(qualityMessage(settings));
			this.quality.active = operator && settings != null && !HydrologyScreen.this.controls.waiting(HydrologyControlRequest.SetQuality.class);
			// The notes arrive with the data and change with it, and so does whether the column scrolls.
			if (this.area != Rect.EMPTY && (this.needsScroll() != this.scrolls || HydrologyScreen.this.font != this.placedFont)) {
				this.place(this.area);
			}
			int limit = this.maxScroll();
			if (this.scroll > limit) {
				this.scroll = limit;
				this.applyScroll();
			}
			for (Slot slot : this.slots) {
				boolean shown = operator && this.inView(slot.y(), HydrologyLayout.ROW);
				slot.widget().visible = shown;
				// The screen sends every key to the focused widget, shown or not, so a control that scrolled away gives up the focus.
				if (!shown && HydrologyScreen.this.getFocused() == slot.widget()) {
					HydrologyScreen.this.setFocused(null);
				}
				if (!shown && slot.widget() instanceof HydrologySlider slider) {
					slider.cancelDrag();
				}
			}
			this.showIdle(HydrologyScreen.this.session.runtime());
			this.showAccess(this.idleAccess(operator));
		}

		/**
		 * Shows the server's idle settings, or dashes when it reports none. While a write waits for its answer, and until a status newer
		 * than the one it was sent from arrives, the controls keep the values the player sent.
		 */
		void showIdle(@Nullable RuntimeStatusV2 runtime) {
			IdleSettings settings = runtime == null ? null : runtime.settings();
			boolean held = HydrologyScreen.this.controls.waitingIdle()
				|| runtime != null && runtime.sessionId() == this.heldSession && runtime.sequence() <= this.heldSequence;
			if (held && this.idleSettings != null) {
				return;
			}
			this.heldSession = -1;
			this.heldSequence = -1;
			this.idleSettings = settings;
			if (settings != null) {
				this.shownEnabled = settings.enabled();
				this.idleNeighbours.showServerValue(settings.neighbourCount());
				this.idleTarget.showServerValue(settings.targetMspt());
				this.idleDuty.showServerValue(settings.cpuDutyPercent());
			}
			this.labelEnabled();
			this.idleNeighbours.relabel();
			this.idleTarget.relabel();
			this.idleDuty.relabel();
		}

		@Override
		void render(GuiGraphics graphics, int mouseX, int mouseY) {
			var font = HydrologyScreen.this.font;
			int width = this.notesWidth();
			if (this.inView(2, 9)) {
				graphics.drawString(font, HydrologyRows.fit(font, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_SECTION_COMPUTE), width), this.area.x(),
					this.area.y() + 2 - this.scroll, HydrologyPalette.TITLE, false);
			}
			if (this.inView(this.idleCaptionY, 9)) {
				int y = this.area.y() + this.idleCaptionY - this.scroll;
				Component caption = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_IDLE);
				graphics.drawString(font, HydrologyRows.fit(font, caption, width), this.area.x(), y, HydrologyPalette.TITLE, false);
				if (this.idleAccess == IdleAccess.NOT_ADJUSTABLE) {
					int x = this.area.x() + font.width(caption);
					Component note = Component.literal(" · ").append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_NOT_ADJUSTABLE));
					graphics.drawString(font, HydrologyRows.fit(font, note, this.area.x() + width - x), x, y, HydrologyPalette.TEXT_ZERO, false);
				}
			}
			HydrologySnapshot.Settings settings = HydrologyScreen.this.model.settings();
			if (settings != null) {
				int rule = this.controlsEnd + RULE_GAP;
				if (this.inView(rule, 1)) {
					graphics.fill(this.area.x(), this.area.y() + rule - this.scroll, this.area.x() + width, this.area.y() + rule + 1 - this.scroll, HydrologyPalette.RULE);
				}
				int y = this.area.y() + rule + NOTES_GAP - this.scroll;
				var lines = this.noteLines(settings, width);
				for (int i = 0; i < lines.size(); i++) {
					for (var line : lines.get(i)) {
						if (y >= this.area.y() && y + font.lineHeight <= this.area.bottom()) {
							graphics.drawString(font, line, this.area.x(), y, HydrologyPalette.NOTES[Math.min(i, HydrologyPalette.NOTES.length - 1)], false);
						}
						y += this.notePitch();
					}
					y += 2;
				}
			}
			this.renderScrollbar(graphics);
		}

		// Vanilla's own scroll bar, as the lists have.
		private void renderScrollbar(GuiGraphics graphics) {
			Rect track = this.track();
			if (track.height() <= 0) {
				return;
			}
			Rect thumb = this.thumb();
			graphics.blitSprite(SCROLLER_BACKGROUND, track.x(), track.y(), track.width(), track.height());
			graphics.blitSprite(SCROLLER, thumb.x(), thumb.y(), thumb.width(), thumb.height());
		}
	}
}
