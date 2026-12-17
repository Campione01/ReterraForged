package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialPanel;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialStatusBadge;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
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
 */
public class HydrologyScreen extends Screen {
	// View and request ids are unique on the connection, across every hydrology screen opened on it.
	private static final AtomicLong VIEW_IDS = new AtomicLong();
	private static final AtomicLong REQUEST_IDS = new AtomicLong();

	private final Screen parent;
	private final LongSupplier clock;
	private final HydrologyScreenModel model;
	private final HydrologyControls controls;
	private final HydrologyViewSession session;
	private final HydrologyMapView view;
	private final ZoneId zone = ZoneId.systemDefault();
	@Nullable
	private String selectedId;
	@Nullable
	private HydrologySnapshot.Pending selectedRequest;
	@Nullable
	private int[] point;
	@Nullable
	private HydrologyControls.Feedback localFeedback;

	private HydrologyLayout layout;
	private TabManager tabs;
	private final List<TabButton> tabButtons = new ArrayList<>();
	private LandmassTab landmassTab;
	private QueueTab queueTab;
	private SettingsTab settingsTab;
	private HydrologyMapWidget map;
	private Button pause;
	private Button done;
	// Export: sends /rtf hydrology export for an operator, beside Done when the footer has room.
	private Button export;
	private boolean exportFits;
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
	static final int EXPORT_WIDTH = 100;
	private static final int MIN_EXPORT_WIDTH = 60;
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

	List<TabButton> tabButtons() {
		return this.tabButtons;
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

	/** Opens a tab without the click sound, as a resize does. */
	void selectTab(Tab tab) {
		this.tabs.setCurrentTab(tab, false);
	}

	@Override
	protected void init() {
		if (this.map != null) {
			// A resize builds new widgets; the old map's pictures go with it.
			this.map.releaseTextures();
		}
		this.export = null;
		this.layout = HydrologyLayout.of(this.width, this.height, side -> HydrologyLegend.rows(this.font, side));
		this.map = this.addRenderableWidget(new HydrologyMapWidget(this.model, this.view, this::picked));
		this.map.setRectangle(this.layout.map().width(), this.layout.map().height(), this.layout.map().x(), this.layout.map().y());
		this.map.select(this.selectedId);
		this.map.markPoint(this.point);

		HydrologyLayout.Rect status = this.layout.status();
		int pauseWidth = Math.min(110, status.width() / 3);
		this.pause = this.addRenderableWidget(Button.builder(CommonComponents.EMPTY, button -> this.togglePause())
			.bounds(status.right() - pauseWidth, status.y(), pauseWidth, HydrologyLayout.ROW).build());

		this.landmassTab = new LandmassTab();
		this.queueTab = new QueueTab();
		this.settingsTab = new SettingsTab();
		this.tabs = new TabManager(this::addRenderableWidget, this::removeWidget);
		this.tabButtons.clear();
		HydrologyLayout.Rect row = this.layout.tabs();
		Tab[] all = { this.landmassTab, this.queueTab, this.settingsTab };
		int tabWidth = row.width() / all.length;
		for (int i = 0; i < all.length; i++) {
			TabButton button = this.addRenderableWidget(new HydrologyTabButton(this.tabs, all[i], i == all.length - 1 ? row.width() - tabWidth * i : tabWidth, row.height(), this.minecraft != null));
			button.setPosition(row.x() + tabWidth * i, row.y());
			this.tabButtons.add(button);
		}
		HydrologyLayout.Rect body = this.layout.body();
		this.tabs.setTabArea(new ScreenRectangle(body.x(), body.y(), body.width(), body.height()));
		this.tabs.setCurrentTab(this.currentTab == null ? this.landmassTab : this.tabFor(this.currentTab), false);

		this.done = this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> this.onClose())
			.bounds(this.layout.done().x(), this.layout.done().y(), this.layout.done().width(), this.layout.done().height()).build());
		HydrologyLayout.Rect done = this.layout.done();
		int exportWidth = Math.max(0, Math.min(EXPORT_WIDTH, done.x() - 8 - this.layout.content().x()));
		this.exportFits = exportWidth >= MIN_EXPORT_WIDTH;
		this.export = this.addRenderableWidget(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_EXPORT), button -> this.export())
			.tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_EXPORT_TOOLTIP)))
			.bounds(done.x() - 8 - exportWidth, done.y(), exportWidth, done.height()).build());

		this.session.start(this.wantedTiles());
		this.refreshWidgets();
	}

	private Tab tabFor(Class<? extends Tab> kind) {
		if (kind == QueueTab.class) return this.queueTab;
		if (kind == SettingsTab.class) return this.settingsTab;
		return this.landmassTab;
	}

	// The tiles to ask for: those the map shows, when there is room for a map.
	private Set<HydrologyMapTile.Key> wantedTiles() {
		return this.layout != null && this.layout.mapShown() ? this.view.visibleTiles() : Set.of();
	}

	@Override
	public void tick() {
		this.session.tick(this.wantedTiles());
		if (this.localFeedback != null && this.clock.getAsLong() - this.localFeedback.at() >= HydrologyControls.FEEDBACK_MILLIS) {
			this.localFeedback = null;
		}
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

	// A settings column too short for its controls scrolls under the wheel and with Page Up and Page Down.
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
	private enum Mode { UNAVAILABLE, WAITING, GUEST, OPERATOR }

	private Mode mode() {
		if (this.model.availability() != HydrologyAvailability.AVAILABLE) return Mode.UNAVAILABLE;
		return switch (this.model.access()) {
			case NONE -> Mode.WAITING;
			case GUEST -> Mode.GUEST;
			case OPERATOR -> Mode.OPERATOR;
		};
	}

	/** Brings every widget in line with the data; it never moves one. */
	private void refreshWidgets() {
		Mode mode = this.mode();
		boolean operator = mode == Mode.OPERATOR;
		this.map.visible = this.layout.mapShown() && (mode == Mode.OPERATOR || mode == Mode.WAITING);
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
		// before the footer buttons exist.
		if (this.export != null) {
			boolean exportable = this.exportFits && (mode == Mode.OPERATOR || mode == Mode.GUEST) && exportPermitted(this.exportChannel.commands());
			this.export.visible = exportable;
			this.export.active = exportable && (this.exportSentAt == Long.MIN_VALUE
				|| this.clock.getAsLong() - this.exportSentAt >= HydrologyControls.FEEDBACK_MILLIS);
		}
		for (TabButton button : this.tabButtons) {
			button.visible = operator;
		}
		// Only an operator gets the tabs; a guest and a screen without a page see none of their widgets.
		for (Panel panel : new Panel[] { this.landmassTab, this.queueTab, this.settingsTab }) {
			panel.widgets.forEach(widget -> widget.visible = operator);
		}
		this.tabButtons.get(0).setMessage(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_LANDMASSES, activity == null ? 0 : activity.known()));
		this.tabButtons.get(1).setMessage(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_QUEUE, this.requests().size()));
		this.tabButtons.get(2).setMessage(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_SETTINGS));
		this.landmassTab.refresh(operator);
		this.queueTab.refresh(operator);
		this.settingsTab.refresh(operator);
		this.map.select(this.selectedId);
		this.map.markPoint(this.tabs.getCurrentTab() == this.queueTab ? this.point : null);
	}

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.renderBackground(graphics, mouseX, mouseY, partialTick);
		this.drawBackdrop(FluvialCanvas.of(graphics, this.font));
	}

	// Snow or sky behind the screen took its white text under 4.5:1. The world is dimmed, and every text sits on a solid chassis.
	void drawBackdrop(FluvialCanvas canvas) {
		canvas.fill(0, 0, this.width, this.height, HydrologyPalette.SCRIM);
		for (HydrologyLayout.Rect chassis : this.layout.chassis(this.mode() == Mode.UNAVAILABLE)) {
			FluvialPanel.drawChassis(canvas, chassis.x(), chassis.y(), chassis.width(), chassis.height());
		}
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.render(graphics, mouseX, mouseY, partialTick);
		boolean inWorld = this.minecraft != null && this.minecraft.level != null;
		graphics.blit(inWorld ? Screen.INWORLD_HEADER_SEPARATOR : Screen.HEADER_SEPARATOR, 0, HydrologyLayout.HEADER - 2, 0.0F, 0.0F, this.width, 2, 32, 2);
		graphics.blit(inWorld ? Screen.INWORLD_FOOTER_SEPARATOR : Screen.FOOTER_SEPARATOR, 0, this.height - HydrologyLayout.FOOTER, 0.0F, 0.0F, this.width, 2, 32, 2);
		drawCentered(graphics, this.font, this.title, this.width / 2, (HydrologyLayout.HEADER - this.font.lineHeight) / 2 + 1, HydrologyPalette.TEXT);
		Mode mode = this.mode();
		if (mode == Mode.UNAVAILABLE) {
			this.renderMessage(graphics, this.layout.content(), unavailableTitle(this.model.availability()), unavailableDetail(this.model.availability()));
			return;
		}
		this.renderStatus(graphics, mode);
		if (mode == Mode.GUEST) {
			// A guest sees the totals as a table in the body and, where the map would be, why there is no map.
			HydrologyLayout.Rect panel = this.layout.mapShown() ? this.layout.map() : new HydrologyLayout.Rect(this.layout.body().x(),
				this.layout.body().y() + this.layout.body().height() / 2, this.layout.body().width(), this.layout.body().height() / 2);
			FluvialPanel.drawOverlay(FluvialCanvas.of(graphics, this.font), panel.x() - 1, panel.y() - 1, panel.width() + 2, panel.height() + 2, true, null);
			boolean fixed = this.model.fixedSet();
			this.renderMessage(graphics, panel, Component.translatable(fixed ? RTFTranslationKeys.GUI_HYDROLOGY_FIXED_SET : RTFTranslationKeys.GUI_HYDROLOGY_GUEST),
				Component.translatable(fixed ? RTFTranslationKeys.GUI_HYDROLOGY_FIXED_SET_DETAIL : RTFTranslationKeys.GUI_HYDROLOGY_GUEST_DETAIL));
			int bottom = this.layout.mapShown() ? this.layout.content().bottom() : panel.y() - 4;
			int below = this.renderTotals(graphics, this.layout.status().y() + HydrologyLayout.ROW + 8, bottom);
			this.renderCreationNotes(graphics, below + 6, bottom);
			return;
		}
		if (this.layout.mapShown()) {
			HydrologyLegend.render(graphics, this.font, this.layout.legend());
			this.renderCaption(graphics, mouseX, mouseY);
		}
		if (mode == Mode.OPERATOR) {
			if (this.tabs.getCurrentTab() == this.landmassTab) {
				this.landmassTab.render(graphics);
				this.landmassTab.renderCauseTooltip(graphics, mouseX, mouseY);
			} else if (this.tabs.getCurrentTab() == this.queueTab) this.queueTab.render(graphics);
			else this.settingsTab.render(graphics);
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

	// Centred text without a shadow: the title over the dimmed world and every line on the slate chassis.
	static void drawCentered(GuiGraphics graphics, Font font, Component text, int centre, int y, int color) {
		FormattedCharSequence line = text.getVisualOrderText();
		graphics.drawString(font, line, centre - font.width(line) / 2, y, color, false);
	}

	// A centred title and a wrapped explanation, for states without data; on the chassis or a slate panel, so without a shadow.
	private void renderMessage(GuiGraphics graphics, HydrologyLayout.Rect area, Component title, Component detail) {
		int textWidth = Math.min(area.width() - 16, 320);
		List<net.minecraft.util.FormattedCharSequence> lines = this.font.split(detail, textWidth);
		int blockHeight = 12 + 6 + lines.size() * HydrologyLayout.LINE;
		int top = area.y() + Math.max(0, (area.height() - blockHeight) / 2);
		int centre = area.x() + area.width() / 2;
		drawCentered(graphics, this.font, title, centre, top, HydrologyPalette.TEXT);
		for (int i = 0; i < lines.size(); i++) {
			graphics.drawString(this.font, lines.get(i), centre - this.font.width(lines.get(i)) / 2, top + 18 + i * HydrologyLayout.LINE,
				HydrologyPalette.TEXT_DIM, false);
		}
	}

	private void renderStatus(GuiGraphics graphics, Mode mode) {
		HydrologyLayout.Rect status = this.layout.status();
		HydrologySnapshot.Activity activity = this.model.activity();
		int x = status.x();
		int y = status.y() + (HydrologyLayout.ROW - this.font.lineHeight) / 2 + 1;
		HydrologyStatus shown = this.status();
		String word = Component.translatable(shown.key()).getString();
		FluvialCanvas canvas = FluvialCanvas.of(graphics, this.font);
		int right = this.pause.visible ? this.pause.getX() - 8 : status.right();
		int badgeMax = Math.max(0, right - x);
		FluvialStatusBadge.draw(canvas, x, status.y() + (HydrologyLayout.ROW - FluvialStatusBadge.HEIGHT) / 2, badgeMax, shown.tone(), word, Util.getMillis());
		int wordRight = x + FluvialStatusBadge.width(canvas::width, word, badgeMax);
		if (mode == Mode.GUEST) {
			graphics.drawString(this.font, HydrologyRows.fit(this.font, guestStatus(this.model.fixedSet()),
				right - wordRight - 4), wordRight + 8, y, HydrologyPalette.TEXT_DIM, false);
		}
		if (activity != null && mode != Mode.GUEST && this.layout.counters()) {
			int rowY = status.y() + HydrologyLayout.ROW + 3;
			counters(graphics, status, rowY, new String[] { RTFTranslationKeys.GUI_HYDROLOGY_COUNT_COMPUTING, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_QUEUED,
				RTFTranslationKeys.GUI_HYDROLOGY_COUNT_SUSPENDED, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_MEMORY, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_LOCATING },
				new int[] { activity.running(), activity.queued(), activity.suspended(), activity.waitingForMemory(), activity.locating() });
			counters(graphics, status, rowY + HydrologyLayout.LINE, new String[] { RTFTranslationKeys.GUI_HYDROLOGY_COUNT_KNOWN, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_READY,
				RTFTranslationKeys.GUI_HYDROLOGY_COUNT_REFUSED, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_DAMAGED, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_REQUESTS },
				new int[] { activity.known(), activity.ready(), activity.refused(), activity.damaged(), activity.manualPending() });
		}
		HydrologyControls.Feedback feedback = this.feedback();
		if (feedback != null) {
			int feedbackColor = HydrologyPalette.feedback(feedback.tone()).accent;
			int feedbackY = status.bottom() - HydrologyLayout.LINE;
			graphics.drawString(this.font, HydrologyRows.fit(this.font, feedback.message(), status.width()), x, feedbackY, feedbackColor, false);
		}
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

	// Five counters in fixed columns: a number changing width never moves its neighbours.
	private void counters(GuiGraphics graphics, HydrologyLayout.Rect status, int y, String[] labels, int[] values) {
		int cell = status.width() / labels.length;
		for (int i = 0; i < labels.length; i++) {
			int left = status.x() + i * cell;
			String value = Integer.toString(values[i]);
			int valueWidth = this.font.width(value);
			graphics.drawString(this.font, value, left, y, values[i] > 0 ? HydrologyPalette.TEXT : HydrologyPalette.TEXT_DIM, false);
			graphics.drawString(this.font, HydrologyRows.fit(this.font, Component.translatable(labels[i]), cell - valueWidth - 6), left + valueWidth + 3, y, HydrologyPalette.TEXT_DIM, false);
		}
	}

	// The guest's table of totals: one counter a line, label on the left and number on the right. Returns where the next line goes.
	private int renderTotals(GuiGraphics graphics, int top, int bottom) {
		HydrologySnapshot.Activity activity = this.model.activity();
		if (activity == null) {
			return top;
		}
		HydrologyLayout.Rect column = this.layout.body();
		String[] labels = { RTFTranslationKeys.GUI_HYDROLOGY_COUNT_COMPUTING, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_QUEUED, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_SUSPENDED,
			RTFTranslationKeys.GUI_HYDROLOGY_COUNT_MEMORY, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_LOCATING, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_KNOWN,
			RTFTranslationKeys.GUI_HYDROLOGY_COUNT_READY, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_REFUSED, RTFTranslationKeys.GUI_HYDROLOGY_COUNT_DAMAGED,
			RTFTranslationKeys.GUI_HYDROLOGY_COUNT_REQUESTS };
		int[] values = { activity.running(), activity.queued(), activity.suspended(), activity.waitingForMemory(), activity.locating(), activity.known(),
			activity.ready(), activity.refused(), activity.damaged(), activity.manualPending() };
		int lineHeight = HydrologyLayout.LINE + 3;
		int y = top;
		for (int i = 0; i < labels.length && top + (i + 1) * lineHeight <= bottom; i++) {
			y = top + i * lineHeight;
			if (i == 5) {
				graphics.fill(column.x(), y - 2, column.right(), y - 1, HydrologyPalette.PANEL_EDGE);
			}
			graphics.drawString(this.font, Component.translatable(labels[i]), column.x(), y, HydrologyPalette.TEXT_DIM, false);
			String value = Integer.toString(values[i]);
			graphics.drawString(this.font, value, column.right() - this.font.width(value), y, values[i] > 0 ? HydrologyPalette.TEXT : HydrologyPalette.TEXT_DIM, false);
			y += lineHeight;
		}
		return y;
	}

	// Under the totals, the lines of world creation's neighbour search while they fit. A fixed set's operator page carries no
	// settings and so shows as a guest's; it is the one such page that carries creation rows.
	private void renderCreationNotes(GuiGraphics graphics, int top, int bottom) {
		HydrologyLayout.Rect column = this.layout.body();
		int y = top;
		for (NoteLine line : creationNotes(this.model.neighborDiscoveryComplete(), this.model.preparationNeighbors())) {
			if (y + this.font.lineHeight > bottom) {
				return;
			}
			graphics.drawString(this.font, HydrologyRows.fit(this.font, line.text(), column.width()), column.x(), y, line.color(), false);
			y += HydrologyLayout.LINE;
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

	/** The first detail line names its landmass in the state's text colour: the map's hue does not read on the chassis. */
	static int detailHead(@Nullable Landmass row, @Nullable HydrologySnapshot.PreparationNeighbor neighbor, @Nullable HydrologyMapTile.Owner owner) {
		if (row != null) return HydrologyPalette.stateText(row.state());
		if (neighbor != null) return HydrologyPalette.neighborText(neighbor.state());
		return owner != null ? HydrologyPalette.stateText(owner.state()) : HydrologyPalette.TEXT_DIM;
	}

	record CaptionLine(FormattedCharSequence text, int color) {
	}

	/** The strip along the inside of the map's bottom edge and its lines, top to bottom. */
	record Caption(HydrologyLayout.Rect area, List<CaptionLine> lines) {
	}

	/** The queue tab's hint wraps rather than losing its end: the 115 px map of a 480x270 screen needs two lines. */
	static final int HINT_LINES = 3;

	static List<String> hintLines(ToIntFunction<String> width, String text, int lineWidth, Locale locale) {
		return FluvialText.wrap(width, text, lineWidth, HINT_LINES, locale).lines();
	}

	/**
	 * What the map's bottom strip says: while the map has keyboard focus, its keys and the block under the cross; else the block
	 * and landmass under the pointer, or what a click does on the queue tab. It stays inside the map, so it never covers the
	 * legend, the title or a list, and it takes at most half the map's height.
	 */
	@Nullable
	Caption mapCaption(int mouseX, int mouseY) {
		HydrologyLayout.Rect map = this.layout.map();
		if (!this.layout.mapShown() || !this.map.visible) {
			return null;
		}
		int width = map.width() - 8;
		List<CaptionLine> lines = new ArrayList<>();
		if (this.map.keyboardFocus()) {
			for (FormattedCharSequence line : this.font.split(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_KEYS), width)) {
				lines.add(new CaptionLine(line, HydrologyPalette.TEXT_NOTE));
			}
			lines.add(this.placeLine((int) Math.floor(this.view.centerX()), (int) Math.floor(this.view.centerZ()), width));
		} else if (map.contains(mouseX, mouseY)) {
			lines.add(this.placeLine(this.map.blockXAt(mouseX), this.map.blockZAt(mouseY), width));
		} else if (this.tabs.getCurrentTab() == this.queueTab) {
			Locale locale = RealisticRefusalScreen.locale(this.minecraft.getLanguageManager().getSelected());
			for (String line : hintLines(this.font::width, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_MAP_HINT_POINT).getString(), width,
				locale)) {
				lines.add(new CaptionLine(FormattedCharSequence.forward(line, Style.EMPTY), HydrologyPalette.TEXT_NOTE));
			}
		} else {
			return null;
		}
		int fitting = Math.max(1, (map.height() / 2 - 3) / HydrologyLayout.LINE);
		if (lines.size() > fitting) {
			// The place line is the last; the keys give way first.
			lines = List.copyOf(lines.subList(lines.size() - fitting, lines.size()));
		}
		int height = lines.size() * HydrologyLayout.LINE + 3;
		int stripWidth = map.width();
		if (lines.size() == 1) {
			stripWidth = Math.min(map.width(), this.font.width(lines.get(0).text()) + 8);
		}
		return new Caption(new HydrologyLayout.Rect(map.x(), map.bottom() - height, stripWidth, height), lines);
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
		HydrologyLayout.Rect area = caption.area();
		graphics.fill(area.x(), area.y(), area.right(), area.bottom(), HydrologyPalette.PANEL);
		for (int i = 0; i < caption.lines().size(); i++) {
			CaptionLine line = caption.lines().get(i);
			graphics.drawString(this.font, line.text(), area.x() + 4, area.y() + 2 + i * HydrologyLayout.LINE, line.color(), false);
		}
	}

	// Map picks: the queue tab takes a pregeneration point, the others select the landmass under it.
	private void picked(int blockX, int blockZ) {
		if (this.tabs.getCurrentTab() == this.queueTab) {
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
		if (this.map != null) {
			this.map.select(id);
		}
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

	// Centres the map on a landmass and zooms in as far as its bounds allow.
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
			this.place(new HydrologyLayout.Rect(area.left(), area.top(), area.width(), area.height()));
			if (HydrologyScreen.this.map != null) {
				HydrologyScreen.this.refreshWidgets();
			}
		}

		abstract void place(HydrologyLayout.Rect area);

		abstract void refresh(boolean operator);

		abstract void render(GuiGraphics graphics);
	}

	final class LandmassTab extends Panel {
		final HydrologyRows.LandmassList list;
		final Button previous;
		final Button next;
		final Button showOnMap;
		final Button compute;
		private HydrologyLayout.Rect detail = HydrologyLayout.Rect.EMPTY;
		private HydrologyLayout.Rect pager = HydrologyLayout.Rect.EMPTY;

		LandmassTab() {
			this.list = this.add(new HydrologyRows.LandmassList(HydrologyScreen.this.minecraft, id -> HydrologyScreen.this.select(id), HydrologyScreen.this.zone));
			this.previous = this.add(Button.builder(Component.literal("<"), button -> HydrologyScreen.this.changePage(false)).size(HydrologyLayout.ROW, HydrologyLayout.ROW)
				.tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_PAGE_PREVIOUS))).build());
			this.next = this.add(Button.builder(Component.literal(">"), button -> HydrologyScreen.this.changePage(true)).size(HydrologyLayout.ROW, HydrologyLayout.ROW)
				.tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_PAGE_NEXT))).build());
			this.showOnMap = this.add(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_SHOW_ON_MAP), button -> {
				Landmass row = HydrologyScreen.this.model.row(HydrologyScreen.this.selectedId);
				HydrologySnapshot.PreparationNeighbor neighbor = HydrologyScreen.this.model.preparationNeighbor(HydrologyScreen.this.selectedId);
				if (row != null) HydrologyScreen.this.showOnMap(row);
				else if (neighbor != null) HydrologyScreen.this.view.moveTo(neighbor.anchor().x() + 0.5D, neighbor.anchor().z() + 0.5D);
			}).build());
			this.compute = this.add(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_PREGENERATE), button -> {
				if (HydrologyScreen.this.selectedId != null) HydrologyScreen.this.send(new HydrologyControlRequest.PregenerateLandmass(HydrologyScreen.this.selectedId));
			}).tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_PREGENERATE_TOOLTIP))).build());
		}

		@Override
		public Component getTabTitle() {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_LANDMASSES, 0);
		}

		@Override
		void place(HydrologyLayout.Rect area) {
			int detailHeight = area.height() >= 220 ? 4 * HydrologyLayout.LINE + HydrologyLayout.ROW + 8 : HydrologyLayout.LINE + HydrologyLayout.ROW + 6;
			// The list keeps the whole rows that fit; the pager sits under it and the details take what is left.
			this.list.place(area.x(), area.y(), area.width(), Math.max(0, area.bottom() - detailHeight - HydrologyLayout.ROW - 8 - area.y()));
			this.pager = new HydrologyLayout.Rect(area.x(), this.list.getBottom() + 4, area.width(), HydrologyLayout.ROW);
			this.detail = new HydrologyLayout.Rect(area.x(), this.pager.bottom() + 4, area.width(), area.bottom() - this.pager.bottom() - 4);
			this.previous.setPosition(this.pager.right() - 2 * HydrologyLayout.ROW - 2, this.pager.y());
			this.next.setPosition(this.pager.right() - HydrologyLayout.ROW, this.pager.y());
			int half = (area.width() - 4) / 2;
			this.showOnMap.setRectangle(half, HydrologyLayout.ROW, area.x(), this.detail.bottom() - HydrologyLayout.ROW);
			this.compute.setRectangle(area.width() - 4 - half, HydrologyLayout.ROW, area.x() + half + 4, this.detail.bottom() - HydrologyLayout.ROW);
		}

		private int shownVersion = -1;

		@Override
		void refresh(boolean operator) {
			if (this.shownVersion != HydrologyScreen.this.model.version()) {
				this.shownVersion = HydrologyScreen.this.model.version();
				this.list.show(HydrologyScreen.this.model.rows(), this.neighborRows(), HydrologyScreen.this.selectedId);
			}
			this.previous.active = operator && HydrologyScreen.this.model.hasPreviousPage();
			this.next.active = operator && HydrologyScreen.this.model.nextPageCursor() != null;
			Landmass row = HydrologyScreen.this.model.row(HydrologyScreen.this.selectedId);
			// A landmass picked on the map may be on another page; the map still knows its state.
			HydrologyMapTile.Owner owner = row == null ? HydrologyScreen.this.model.owner(HydrologyScreen.this.selectedId) : null;
			HydrologySnapshot.State state = row != null ? row.state() : owner != null ? owner.state() : null;
			boolean placed = row != null || HydrologyScreen.this.model.preparationNeighbor(HydrologyScreen.this.selectedId) != null;
			this.showOnMap.active = placed && HydrologyScreen.this.layout.mapShown();
			this.compute.active = operator && state == HydrologySnapshot.State.UNCOMPUTED
				&& !HydrologyScreen.this.controls.waiting(HydrologyControlRequest.PregenerateLandmass.class);
		}

		// The creation rows of neighbours follow the live rows of the first page only.
		private List<HydrologySnapshot.PreparationNeighbor> neighborRows() {
			var model = HydrologyScreen.this.model;
			return model.hasPreviousPage() ? List.of() : model.preparationNeighbors();
		}

		@Override
		void render(GuiGraphics graphics) {
			var font = HydrologyScreen.this.font;
			var model = HydrologyScreen.this.model;
			if (this.list.children().isEmpty()) {
				drawCentered(graphics, font, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LIST_EMPTY), this.list.getX() + this.list.getWidth() / 2,
					this.list.getY() + 12, HydrologyPalette.TEXT_DIM);
			}
			boolean noted = !model.indexComplete() || !model.neighborDiscoveryComplete();
			int pagerTextWidth = this.previous.getX() - 6 - this.pager.x();
			graphics.drawString(font, HydrologyRows.fit(font, pagerLine(model.pageNumber(), model.indexComplete(), model.neighborDiscoveryComplete(),
					font::width, pagerTextWidth), pagerTextWidth),
				this.pager.x(), this.pager.y() + 6, noted ? HydrologyPalette.TEXT_NOTE : HydrologyPalette.TEXT_DIM, false);
			Landmass row = model.row(HydrologyScreen.this.selectedId);
			HydrologySnapshot.PreparationNeighbor neighbor = row == null ? model.preparationNeighbor(HydrologyScreen.this.selectedId) : null;
			HydrologyMapTile.Owner owner = row == null && neighbor == null ? model.owner(HydrologyScreen.this.selectedId) : null;
			int head = detailHead(row, neighbor, owner);
			int x = this.detail.x(), y = this.detail.y();
			boolean cause = hasQuickCause(row);
			int lines = this.detailLines(cause);
			if (cause) {
				// Borrow the gap under the pager on short screens. The list and buttons stay put.
				y = Math.min(y, this.compute.getY() - HydrologyLayout.LINE - font.lineHeight - 1);
			}
			for (int i = 0, at = 0; at < lines; i++) {
				Component text = neighbor != null ? neighborDetailLine(neighbor, i)
					: row == null && owner != null ? ownerDetailLine(owner, i) : detailLine(row, i, HydrologyScreen.this.zone);
				if (cause && i == 1 && lines > 2 && text != null && font.width(text) > this.detail.width()) {
					for (FormattedCharSequence part : font.split(text, this.detail.width())) {
						graphics.drawString(font, part, x, y + at * HydrologyLayout.LINE, HydrologyPalette.TEXT_DIM, false);
						if (++at == lines) return;
					}
					continue;
				}
				if (text != null) {
					graphics.drawString(font, HydrologyRows.fit(font, text, this.detail.width()), x, y + at * HydrologyLayout.LINE,
						i == 0 ? head : HydrologyPalette.TEXT_DIM, false);
				}
				at++;
			}
		}

		private int detailLines(boolean cause) {
			int lines = (this.detail.height() - HydrologyLayout.ROW - 4) / HydrologyLayout.LINE;
			return cause ? Math.max(2, lines) : lines;
		}

		private void renderCauseTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
			if (!this.detail.contains(mouseX, mouseY) || mouseY >= this.compute.getY()) return;
			Landmass row = HydrologyScreen.this.model.row(HydrologyScreen.this.selectedId);
			if (!hasQuickCause(row)) return;
			Font font = HydrologyScreen.this.font;
			var wrapped = font.split(HydrologyText.reason(row.reason()), this.detail.width());
			if (wrapped.size() > this.detailLines(true) - 1) graphics.renderTooltip(font, wrapped, mouseX, mouseY);
		}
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

	/** The detail block's lines for a landmass known only from the map: its name and state, and where its row is. */
	@Nullable
	static Component ownerDetailLine(HydrologyMapTile.Owner owner, int line) {
		return switch (line) {
			case 0 -> Component.empty().append(HydrologyText.landmass(owner.id())).append(" · ").append(HydrologyText.state(owner.state()));
			case 1 -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_OTHER_PAGE);
			default -> null;
		};
	}

	private static boolean hasQuickCause(@Nullable Landmass row) {
		return row != null && row.mapState() == HydrologySnapshot.State.QUICK_HYDROLOGY && row.reason() != Reason.QUICK_HYDROLOGY;
	}

	/** Quick mode comes first so the landmass id cannot push it off the edge. Its cause gets a line of its own. */
	@Nullable
	static Component detailLine(@Nullable Landmass row, int line, ZoneId zone) {
		if (row == null) {
			return line == 0 ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_NONE) : null;
		}
		if (hasQuickCause(row)) {
			if (line == 1) return HydrologyText.reason(row.reason());
			if (line > 1) line--;
		}
		return switch (line) {
			case 0 -> {
				if (row.mapState() == HydrologySnapshot.State.QUICK_HYDROLOGY) {
					yield HydrologyRows.join(List.of(HydrologyText.reason(Reason.QUICK_HYDROLOGY), HydrologyText.state(row.state()), HydrologyText.landmass(row.id())));
				}
				var head = Component.empty().append(HydrologyText.landmass(row.id())).append(" · ").append(HydrologyText.state(row.state()));
				if (row.reason() != Reason.NONE) head.append(" · ").append(HydrologyText.reason(row.reason()));
				yield head;
			}
			case 1 -> {
				if (row.anchor() == null && row.bounds() == null) yield null;
				var place = Component.empty();
				if (row.anchor() != null) place.append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ANCHOR, row.anchor().x(), row.anchor().z()));
				if (row.bounds() != null) {
					if (row.anchor() != null) place.append(" · ");
					place.append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_SIZE, row.bounds().maxX() - row.bounds().minX() + 1,
						row.bounds().maxZ() - row.bounds().minZ() + 1));
				}
				yield place;
			}
			case 2 -> row.appliedQuality() == null || row.nodeBudget() == 0 ? null
				: Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_BUDGET, HydrologyText.quality(row.appliedQuality()), HydrologyText.millions(row.nodeBudget()));
			case 3 -> {
				if (row.startedAtMillis() < 0 && row.elapsedMillis() < 0) {
					yield row.origin() == HydrologySnapshot.Origin.COMMITTED_METADATA ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_SAVED) : null;
				}
				var times = Component.empty();
				if (row.startedAtMillis() >= 0) times.append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_STARTED, HydrologyText.clock(row.startedAtMillis(), zone)));
				if (row.elapsedMillis() >= 0) {
					if (row.startedAtMillis() >= 0) times.append(" · ");
					times.append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ELAPSED, HydrologyText.duration(row.elapsedMillis())));
				}
				yield times;
			}
			default -> null;
		};
	}

	final class QueueTab extends Panel {
		final HydrologyRows.PendingList list;
		final Button cancel;
		final EditBox x;
		final EditBox z;
		final EditBox radius;
		final Button queue;
		private HydrologyLayout.Rect form = HydrologyLayout.Rect.EMPTY;

		QueueTab() {
			this.list = this.add(new HydrologyRows.PendingList(HydrologyScreen.this.minecraft, pending -> HydrologyScreen.this.selectedRequest = pending));
			this.cancel = this.add(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_CANCEL), button -> {
				if (HydrologyScreen.this.selectedRequest != null) HydrologyScreen.this.send(new HydrologyControlRequest.Cancel(HydrologyScreen.this.selectedRequest.key()));
			}).tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_CANCEL_TOOLTIP))).build());
			this.x = this.add(this.number(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_X, true));
			this.z = this.add(this.number(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_Z, true));
			this.radius = this.add(this.number(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_RADIUS, false));
			this.queue = this.add(Button.builder(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_ADD), button -> this.submit())
				.tooltip(Tooltips.create(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_ADD_TOOLTIP))).build());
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

		private void submit() {
			HydrologyControlRequest.RequestKey key = parse(this.x.getValue(), this.z.getValue(), this.radius.getValue());
			if (key == null) {
				HydrologyScreen.this.localFeedback = new HydrologyControls.Feedback(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_INVALID),
					HydrologyControls.Tone.REFUSED, HydrologyScreen.this.clock.getAsLong());
				return;
			}
			HydrologyScreen.this.send(new HydrologyControlRequest.Pregenerate(key));
		}

		@Override
		public Component getTabTitle() {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_TAB_QUEUE, 0);
		}

		@Override
		void place(HydrologyLayout.Rect area) {
			int formHeight = HydrologyLayout.LINE + 2 * HydrologyLayout.ROW + 8;
			this.form = new HydrologyLayout.Rect(area.x(), area.bottom() - formHeight, area.width(), formHeight);
			// The list keeps the whole rows that fit, with Cancel right under it.
			this.list.place(area.x(), area.y(), area.width(), Math.max(0, this.form.y() - HydrologyLayout.ROW - 12 - area.y()));
			int cancelY = this.list.getBottom() + 4;
			this.cancel.setRectangle(area.width(), HydrologyLayout.ROW, area.x(), cancelY);
			int fieldsY = this.form.y() + HydrologyLayout.LINE + 2;
			int labelWidth = Math.max(HydrologyScreen.this.font.width("X"), HydrologyScreen.this.font.width("Z")) + 4;
			int radiusLabel = HydrologyScreen.this.font.width(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_RADIUS)) + 4;
			int field = (area.width() - 2 * labelWidth - radiusLabel - 3 * 6) / 3;
			int cursor = area.x() + labelWidth;
			this.x.setRectangle(field, HydrologyLayout.ROW, cursor, fieldsY);
			cursor += field + 6 + labelWidth;
			this.z.setRectangle(field, HydrologyLayout.ROW, cursor, fieldsY);
			cursor += field + 6 + radiusLabel;
			this.radius.setRectangle(area.right() - cursor, HydrologyLayout.ROW, cursor, fieldsY);
			// A box sized after its text was set scrolls that text out of sight; show each from its start.
			if (this.radius.getValue().isEmpty()) this.radius.setValue("0");
			for (EditBox box : new EditBox[] { this.x, this.z, this.radius }) box.moveCursorToStart(false);
			this.queue.setRectangle(area.width(), HydrologyLayout.ROW, area.x(), this.form.bottom() - HydrologyLayout.ROW);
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
			this.queue.active = operator && !HydrologyScreen.this.controls.waiting(HydrologyControlRequest.Pregenerate.class);
		}

		@Override
		void render(GuiGraphics graphics) {
			var font = HydrologyScreen.this.font;
			if (HydrologyScreen.this.requests().isEmpty()) {
				drawCentered(graphics, font, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_EMPTY), this.list.getX() + this.list.getWidth() / 2,
					this.list.getY() + 12, HydrologyPalette.TEXT_DIM);
			}
			graphics.drawString(font, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_FORM), this.form.x(), this.form.y(), HydrologyPalette.TEXT, false);
			int labelY = this.x.getY() + (HydrologyLayout.ROW - font.lineHeight) / 2 + 1;
			graphics.drawString(font, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_X), this.form.x(), labelY, HydrologyPalette.TEXT_DIM, false);
			graphics.drawString(font, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_Z), this.z.getX() - font.width("Z") - 4, labelY, HydrologyPalette.TEXT_DIM, false);
			Component radius = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_RADIUS);
			graphics.drawString(font, radius, this.radius.getX() - font.width(radius) - 4, labelY, HydrologyPalette.TEXT_DIM, false);
		}
	}

	final class SettingsTab extends Panel {
		final HydrologySlider startAhead;
		final HydrologySlider busy;
		final HydrologySlider idle;
		// The world's FAST and quality selectors: each press sends the next value and the button shows the server's value.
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
		private HydrologyLayout.Rect area = HydrologyLayout.Rect.EMPTY;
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
		private static final int NOTES_GAP = 6;
		/** From this column width the two worker sliders share a row, so the FAST row takes no room from the notes. */
		static final int PAIRED_WORKERS_WIDTH = 288;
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
				HydrologyScreen.this.send(new HydrologyControlRequest.SetFastMode(nextFastMode(settings.fastMode())));
			}
		}

		/** The selector a press asks for: Preset, then off, then on, then Preset again. */
		static HydrologySnapshot.FastMode nextFastMode(HydrologySnapshot.FastMode mode) {
			HydrologySnapshot.FastMode[] modes = HydrologySnapshot.FastMode.values();
			return modes[(mode.ordinal() + 1) % modes.length];
		}

		/** The selector as the server holds it, a dash before it reports one, and a note while earlier work keeps the setting it started with. */
		static Component fastModeMessage(@Nullable HydrologySnapshot.Settings settings) {
			if (settings == null) {
				return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE, HydrologyText.UNKNOWN);
			}
			var message = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE, HydrologyText.fastMode(settings.fastMode(), settings.effectiveFastMode()));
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
			for (HydrologySnapshot.FastMode mode : HydrologySnapshot.FastMode.values()) {
				for (HydrologySnapshot.FastMode effective : List.of(HydrologySnapshot.FastMode.STANDARD, HydrologySnapshot.FastMode.FAST)) {
					fast = Math.max(fast, width.applyAsInt(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE, HydrologyText.fastMode(mode, effective))));
				}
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
		void place(HydrologyLayout.Rect area) {
			this.area = area;
			this.placedFont = HydrologyScreen.this.font;
			int step = HydrologyLayout.ROW + 6;
			boolean pairedWorkers = area.width() >= PAIRED_WORKERS_WIDTH;
			int selectorsY = (pairedWorkers ? 2 : 3) * step;
			int pair = (area.width() - 4) / 2;
			// The selectors stack, each with its whole label, unless that does not fit the column: then they share a row and a
			// label scrolls in its button, as a long one does anywhere else.
			boolean pairedSelectors = pairedWorkers && selectorsFit(HydrologyScreen.this.font::width, pair, area.width() - 4 - pair);
			if (!pairedSelectors && controlsEnd(selectorsY, false) > area.height() && area.width() >= 2 * MIN_PAIRED_SELECTOR + 4) {
				pairedSelectors = true;
			}
			this.idleCaptionY = selectorsY + (pairedSelectors ? step : 2 * step);
			this.controlsEnd = controlsEnd(selectorsY, pairedSelectors);
			this.scrolls = this.needsScroll();
			int width = this.scrolls ? area.width() - SCROLLBAR : area.width();
			pair = (width - 4) / 2;
			this.slots.clear();
			this.slot(this.startAhead, 0, 0, width);
			if (pairedWorkers) {
				this.slot(this.busy, 0, step, pair);
				this.slot(this.idle, pair + 4, step, width - 4 - pair);
			} else {
				this.slot(this.busy, 0, step, width);
				this.slot(this.idle, 0, 2 * step, width);
			}
			if (pairedSelectors) {
				this.slot(this.fastMode, 0, selectorsY, pair);
				this.slot(this.quality, pair + 4, selectorsY, width - 4 - pair);
			} else {
				this.slot(this.fastMode, 0, selectorsY, width);
				this.slot(this.quality, 0, selectorsY + step, width);
			}
			int rowsY = this.idleCaptionY + HydrologyLayout.LINE + 2;
			int half = (width - 4) / 2;
			this.slot(this.idleEnabled, 0, rowsY, half);
			this.slot(this.idleNeighbours, half + 4, rowsY, width - 4 - half);
			this.slot(this.idleTarget, 0, rowsY + HydrologyLayout.ROW + 4, half);
			this.slot(this.idleDuty, half + 4, rowsY + HydrologyLayout.ROW + 4, width - 4 - half);
			this.scroll = Math.min(this.scroll, this.maxScroll());
			this.applyScroll();
		}

		/** Where the idle block ends, below the worker sliders and the selectors that start at {@code selectorsY}. */
		static int controlsEnd(int selectorsY, boolean pairedSelectors) {
			int step = HydrologyLayout.ROW + 6;
			return selectorsY + (pairedSelectors ? step : 2 * step) + HydrologyLayout.LINE + 2 + 2 * HydrologyLayout.ROW + 4;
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
		private List<List<net.minecraft.util.FormattedCharSequence>> noteLines(HydrologySnapshot.Settings settings, int width) {
			List<Component> lines = new ArrayList<>();
			lines.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_EFFECTIVE, settings.effectiveBusyWorkers(), settings.effectiveIdleWorkers(),
				settings.blockingWorkers(), settings.concurrency()));
			lines.add(HydrologyText.idleState(HydrologyScreen.this.session.runtime()));
			lines.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_NODES, HydrologyText.millions(settings.nodeBudget())));
			lines.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_SETTINGS_SAVED));
			List<List<net.minecraft.util.FormattedCharSequence>> wrapped = new ArrayList<>();
			for (Component line : lines) {
				wrapped.add(HydrologyScreen.this.font.split(line, width));
			}
			return wrapped;
		}

		private int notesExtent(int width) {
			HydrologySnapshot.Settings settings = HydrologyScreen.this.model.settings();
			if (settings == null) {
				return 0;
			}
			int extent = -3;
			for (var wrapped : this.noteLines(settings, width)) {
				extent += wrapped.size() * HydrologyLayout.LINE + 3;
			}
			return Math.max(0, extent);
		}

		// The column scrolls when the controls and the notes under them together are taller than it: the notes must be readable too.
		private boolean needsScroll() {
			int notes = this.notesExtent(this.area.width());
			return this.controlsEnd + (notes > 0 ? NOTES_GAP + notes : 0) > this.area.height();
		}

		/** Where the notes end, below the top of the column at no scroll. */
		int contentEnd() {
			int notes = this.notesExtent(this.notesWidth());
			return this.controlsEnd + (notes > 0 ? NOTES_GAP + notes : 0);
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
			int target = Math.max(0, Math.min(this.maxScroll(), this.scroll + steps * (HydrologyLayout.ROW + 6)));
			if (target == this.scroll) {
				return false;
			}
			this.scroll = target;
			this.applyScroll();
			HydrologyScreen.this.refreshWidgets();
			return true;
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
			if (this.area != HydrologyLayout.Rect.EMPTY && (this.needsScroll() != this.scrolls || HydrologyScreen.this.font != this.placedFont)) {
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
		void render(GuiGraphics graphics) {
			HydrologySnapshot.Settings settings = HydrologyScreen.this.model.settings();
			if (settings == null) {
				return;
			}
			var font = HydrologyScreen.this.font;
			if (this.inView(this.idleCaptionY, HydrologyLayout.LINE)) {
				graphics.drawString(font, HydrologyRows.fit(font, idleCaption(this.idleAccess != IdleAccess.NOT_ADJUSTABLE), this.notesWidth()), this.area.x(),
					this.area.y() + this.idleCaptionY + 1 - this.scroll, HydrologyPalette.TEXT_DIM, false);
			}
			int y = this.area.y() + this.controlsEnd + NOTES_GAP - this.scroll;
			var lines = this.noteLines(settings, this.notesWidth());
			for (int i = 0; i < lines.size(); i++) {
				for (var line : lines.get(i)) {
					if (y >= this.area.y() && y + font.lineHeight <= this.area.bottom()) {
						graphics.drawString(font, line, this.area.x(), y, i == 0 ? HydrologyPalette.TEXT : HydrologyPalette.TEXT_DIM, false);
					}
					y += HydrologyLayout.LINE;
				}
				y += 3;
			}
			this.renderScrollbar(graphics);
		}

		private void renderScrollbar(GuiGraphics graphics) {
			int max = this.maxScroll();
			if (max <= 0) {
				return;
			}
			int height = this.area.height();
			int x = this.area.right() - SCROLLBAR + 2;
			int thumb = Math.max(8, height * height / (height + max));
			int top = this.area.y() + (height - thumb) * this.scroll / max;
			graphics.fill(x, this.area.y(), x + 2, this.area.bottom(), HydrologyPalette.PANEL_EDGE);
			graphics.fill(x, top, x + 2, top + thumb, HydrologyPalette.TEXT_DIM);
		}
	}
}
