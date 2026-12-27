package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialProgressBar;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiSprites;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Landmass;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Pending;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.PreparationNeighbor;

/**
 * The two lists of the hydrology screen: the landmasses of the current page, with the neighbours world creation deferred or skipped,
 * and the manual pregeneration requests.
 */
final class HydrologyRows {
	static final int ROW_HEIGHT = 24;
	private static final int BAR_WIDTH = 44;
	/** A row's cell: its icon and first line from the top, its text from the left, its second line below. */
	static final int ICON_X = 4;
	static final int LINE_TOP = 3;
	static final int TEXT_X = 16;
	static final int SECOND_LINE_TOP = 14;
	/** The row's gauge sits on its second line, centred on the text. */
	private static final int BAR_TOP = 15;
	/** The gap between a cell's right edge and the scroll bar. */
	static final int CELL_GAP = 2;
	private static final double[] NO_MARKS = {};

	private HydrologyRows() {
	}

	private static boolean hasLiveProgress(Landmass row) {
		return row.state() == HydrologySnapshot.State.COMPUTING && (row.stageProgressPermille() >= 0 || row.estimatedRemainingMillis() >= 0);
	}

	/** What a landmass row says on its second line, beside the progress bar when there is one. */
	static Component landmassLine(Landmass row, ZoneId zone) {
		return landmassLine(row, zone, false);
	}

	static Component landmassLine(Landmass row, ZoneId zone, boolean narrow) {
		List<Component> parts = new ArrayList<>();
		switch (row.state()) {
			case COMPUTING -> {
				// Keep both numbers ahead of long stage names on narrow screens. The gauge still tracks the whole landmass.
				String stagePercent = HydrologyText.percent(row.stageProgressPermille());
				boolean hours = narrow && row.estimatedRemainingMillis() >= 3_600_000;
				if (stagePercent != null) parts.add(hours ? Component.literal(stagePercent)
					: Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_STAGE_PROGRESS, stagePercent));
				Component remaining = hours ? HydrologyText.compactRemaining(row.estimatedRemainingMillis())
					: HydrologyText.remaining(row.estimatedRemainingMillis());
				if (remaining != null) parts.add(remaining);
				if (row.stage() != null) parts.add(HydrologyText.stage(row.stage()));
				if (hasLiveProgress(row) && row.progressPermille() >= 0) {
					parts.add(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_OVERALL, row.progressPermille() / 10));
				}
				if (row.queueState() != HydrologySnapshot.QueueState.NONE) parts.add(HydrologyText.queueState(row.queueState()));
				if (row.workers() > 0) parts.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_WORKERS, row.workers()));
				if (row.elapsedMillis() >= 0) parts.add(Component.literal(HydrologyText.duration(row.elapsedMillis())));
			}
			case QUEUED -> {
				if (row.queueState() != HydrologySnapshot.QueueState.NONE) parts.add(HydrologyText.queueState(row.queueState()));
				if (row.priority() != null) parts.add(HydrologyText.priority(row.priority()));
				if (row.reason() != HydrologySnapshot.Reason.NONE) parts.add(HydrologyText.reason(row.reason()));
			}
			case READY -> {
				if (row.origin() == HydrologySnapshot.Origin.COMMITTED_METADATA || row.finishedAtMillis() < 0) {
					parts.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_SAVED));
				} else {
					parts.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_FINISHED, HydrologyText.clock(row.finishedAtMillis(), zone)));
					parts.add(Component.literal(HydrologyText.duration(row.elapsedMillis())));
				}
			}
			case UNCOMPUTED -> parts.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ANCHOR,
				row.anchor() == null ? "–" : row.anchor().x(), row.anchor() == null ? "–" : row.anchor().z()));
			case REFUSED, DAMAGED, TEMPORARILY_UNAVAILABLE -> {
				if (row.reason() != HydrologySnapshot.Reason.NONE) parts.add(HydrologyText.reason(row.reason()));
				// The row's state word is short, so the line says what a refusal means unless its reason or, for an islet, its word does.
				if (row.state() == HydrologySnapshot.State.REFUSED && row.reason() != HydrologySnapshot.Reason.WORLD_REFUSAL
					&& row.reason() != HydrologySnapshot.Reason.NO_COASTAL_BASIN) {
					parts.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_RTF_RIVERS));
				}
			}
		}
		return join(parts);
	}

	/** What a neighbour's creation row says on its second line: why it was left out, and where it is. */
	static Component neighborLine(PreparationNeighbor neighbor) {
		return join(List.of(HydrologyText.neighborReason(neighbor.reason()),
			Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ANCHOR, neighbor.anchor().x(), neighbor.anchor().z())));
	}

	static Component pendingLine(Pending pending) {
		List<Component> parts = new ArrayList<>();
		if (pending.matched() > 0) parts.add(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_PROGRESS, pending.settled(), pending.matched()));
		if (pending.reason() != HydrologySnapshot.Reason.NONE) parts.add(HydrologyText.reason(pending.reason()));
		return join(parts);
	}

	static Component join(List<Component> parts) {
		net.minecraft.network.chat.MutableComponent line = Component.empty();
		for (int i = 0; i < parts.size(); i++) {
			if (i > 0) line.append(" · ");
			line.append(parts.get(i));
		}
		return line;
	}

	/** Text cut to a width with an ellipsis, so a long translation never runs into the next column. */
	static FormattedCharSequence fit(Font font, Component text, int width) {
		if (font.width(text) <= width) {
			return text.getVisualOrderText();
		}
		FormattedText cut = font.substrByWidth(text, Math.max(0, width - font.width(CommonComponents.ELLIPSIS)));
		return net.minecraft.locale.Language.getInstance().getVisualOrder(FormattedText.composite(cut, CommonComponents.ELLIPSIS));
	}

	/** A row's inline gauge: the kit's five-pixel water channel, filled to the permille. */
	static void progressBar(FluvialCanvas canvas, int x, int y, int width, int permille) {
		double progress = Math.max(0, Math.min(1000, permille)) / 1000.0D;
		FluvialProgressBar.draw(canvas, x, y, width, FluvialProgressBar.Size.MINI, FluvialProgressBar.Mode.WATER,
			FluvialProgressBar.filled(width, FluvialProgressBar.Size.MINI, progress), NO_MARKS, 0, Util.getMillis());
	}

	/**
	 * A row's first line: its state's icon, its name, and its state word at the right in the state's colour. Returns where the text
	 * starts, for the second line.
	 */
	static int head(GuiGraphics graphics, Font font, int left, int top, int width, StatusTone tone, int icon, Component name, Component state, int stateColor) {
		icon(FluvialCanvas.of(graphics, font), tone, icon, left + ICON_X, top + LINE_TOP);
		int stateWidth = stateWidth(font, width, state);
		int textLeft = left + TEXT_X;
		graphics.drawString(font, fit(font, name, nameRoom(font, width, state)), textLeft, top + LINE_TOP, HydrologyPalette.TEXT, false);
		graphics.drawString(font, fit(font, state, stateWidth), left + width - 4 - stateWidth, top + LINE_TOP, stateColor, false);
		return textLeft;
	}

	private static int stateWidth(Font font, int width, Component state) {
		return Math.min(font.width(state), width / 2);
	}

	/** The room a row of this width has for its name in front of its state word. */
	static int nameRoom(Font font, int width, Component state) {
		return width - TEXT_X - 8 - stateWidth(font, width, state);
	}

	/** Draws a state's icon: its own cell of the sheet when it has one ({@link HydrologyPalette#icon}), else its tone's. */
	static void icon(FluvialCanvas canvas, StatusTone tone, int icon, int x, int y) {
		if (icon >= 0) FluvialUiSprites.drawIcon(canvas, icon, x, y);
		else FluvialUiSprites.drawIcon(canvas, tone, x, y, Util.getMillis());
	}

	/**
	 * A row's second line: faint, and a step brighter on a hovered or selected row, whose lit ground over a bright world would take
	 * faint text under 4.5:1.
	 */
	static int secondLineColor(boolean lit) {
		return lit ? HydrologyPalette.TEXT_DIM : HydrologyPalette.TEXT_FAINT;
	}

	/** A row's state word: a refusal in one word, the line under it saying the rest. */
	static Component rowState(HydrologySnapshot.State state) {
		return state == HydrologySnapshot.State.REFUSED ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_STATE_SHORT_REFUSED)
			: HydrologyText.state(state);
	}

	/**
	 * A selectable list that keeps the selection and scroll position across new pages of data. It shows whole rows only: it is as
	 * tall as the whole rows that fit its space and scrolls a row at a time, so no row is ever cut through a line of text. It has no
	 * ground or separators of its own: its rows sit on the tab panel, parted by faint rules, the selected one lit with a brass bar.
	 */
	abstract static class SelectionList<E extends ObjectSelectionList.Entry<E>> extends ObjectSelectionList<E> {
		// Vanilla starts the first row 4 pixels below the list's top.
		private static final int TOP_PADDING = 4;
		private boolean barHeld;
		private double barScroll;

		SelectionList(Minecraft minecraft) {
			super(minecraft, 0, 0, 0, ROW_HEIGHT);
		}

		/** Takes the part of a space that holds whole rows, from its top. */
		void place(int x, int y, int width, int space) {
			this.updateSizeAndPosition(width, wholeRowsHeight(space), y);
			this.setX(x);
		}

		/** The height of the whole rows that fit a space, with the top padding; zero when not one fits. */
		static int wholeRowsHeight(int space) {
			int rows = Math.max(0, (space - TOP_PADDING) / ROW_HEIGHT);
			return rows == 0 ? 0 : rows * ROW_HEIGHT + TOP_PADDING;
		}

		/** Where a row starts on screen at the current scroll. */
		int rowTop(int index) {
			return this.getRowTop(index);
		}

		/** A row is drawn only when all of it, with its selection outline, is inside the list. */
		boolean showsRow(int index) {
			int top = this.getRowTop(index);
			return top - 2 >= this.getY() && top + ROW_HEIGHT - 2 <= this.getBottom();
		}

		@Override
		protected void renderListBackground(GuiGraphics graphics) {
		}

		@Override
		protected void renderListSeparators(GuiGraphics graphics) {
		}

		/** Where a row's cell ends on the right: short of the scroll bar, whether or not the list scrolls, so states line up. */
		int cellRight() {
			return this.getScrollbarPosition() - CELL_GAP;
		}

		@Override
		protected void renderItem(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, int index, int left, int top, int width, int height) {
			// A row past either edge is not drawn at all, so no sliver of it shows.
			if (!this.showsRow(index)) {
				return;
			}
			E entry = this.getEntry(index);
			int cellLeft = this.getX(), cellRight = this.cellRight(), cellTop = top - 2, cellBottom = cellTop + ROW_HEIGHT;
			boolean selected = this.isSelectedItem(index);
			boolean hovered = Objects.equals(this.getHovered(), entry);
			if (selected) {
				graphics.fill(cellLeft, cellTop, cellRight, cellBottom, HydrologyPalette.ROW_SELECTED);
				graphics.fill(cellLeft, cellTop, cellLeft + 2, cellBottom - 1, HydrologyPalette.BRASS);
				if (this.isFocused() && this.minecraft != null && this.minecraft.getLastInputType().isKeyboard()) {
					graphics.renderOutline(cellLeft, cellTop, cellRight - cellLeft, ROW_HEIGHT, HydrologyPalette.ROW_FOCUS);
				}
			} else if (hovered) {
				graphics.fill(cellLeft, cellTop, cellRight, cellBottom, HydrologyPalette.ROW_HOVER);
			}
			boolean last = index == this.getItemCount() - 1;
			if (!last && !selected && !this.isSelectedItem(index + 1)) {
				graphics.fill(cellLeft, cellBottom - 1, cellRight, cellBottom, HydrologyPalette.ROW_RULE);
			}
			entry.render(graphics, index, cellTop, cellLeft, cellRight - cellLeft, ROW_HEIGHT, mouseX, mouseY, hovered, partialTick);
		}

		// Every way of scrolling ends on a whole row.
		@Override
		public void setClampedScrollAmount(double amount) {
			super.setClampedScrollAmount(Math.round(amount / ROW_HEIGHT) * (double) ROW_HEIGHT);
		}

		@Override
		public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
			if (scrollY != 0) {
				this.setScrollAmount(this.getScrollAmount() - Math.signum(scrollY) * ROW_HEIGHT);
			}
			return true;
		}

		@Override
		protected void updateScrollingState(double mouseX, double mouseY, int button) {
			super.updateScrollingState(mouseX, mouseY, button);
			this.barHeld = button == 0 && mouseX >= this.getScrollbarPosition() && mouseX < this.getScrollbarPosition() + 6;
			this.barScroll = this.getScrollAmount();
		}

		@Override
		public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
			if (button != 0 || !this.barHeld || this.getMaxScroll() <= 0) {
				return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
			}
			// The bar follows the pointer through a running total, so small moves add up to whole rows instead of rounding away.
			int thumb = Mth.clamp((int) ((float) (this.height * this.height) / this.getMaxPosition()), 32, this.height - 8);
			double perPixel = Math.max(1.0D, this.getMaxScroll() / (double) (this.height - thumb));
			this.barScroll = Mth.clamp(this.barScroll + dragY * perPixel, 0.0D, this.getMaxScroll());
			this.setScrollAmount(this.barScroll);
			return true;
		}

		@Override
		public boolean mouseReleased(double mouseX, double mouseY, int button) {
			if (button == 0) {
				this.barHeld = false;
			}
			return super.mouseReleased(mouseX, mouseY, button);
		}

		@Override
		public int getRowWidth() {
			return this.width - 12;
		}

		@Override
		protected int getScrollbarPosition() {
			return this.getRight() - 6;
		}

		@Override
		public int getRowLeft() {
			return this.getX() + 2;
		}
	}

	static final class LandmassList extends SelectionList<LandmassList.Row> {
		private final Consumer<String> selected;
		private final ZoneId zone;
		// A selection made while the list has no size yet, as from the stacked map before the list's tab was ever opened, is brought
		// into view once the list is placed; scrolling to it at size zero would leave it above the rows.
		private boolean revealOnPlace;

		LandmassList(Minecraft minecraft, Consumer<String> selected, ZoneId zone) {
			super(minecraft);
			this.selected = selected;
			this.zone = zone;
		}

		/** Replaces the rows, keeping the selected landmass and the scroll position when it is still on the page. */
		void show(List<Landmass> rows, @Nullable String selectedId) {
			this.show(rows, List.of(), selectedId);
		}

		/** The page's rows, then the creation rows of neighbours it does not list; a live row always wins over a creation row. */
		void show(List<Landmass> rows, List<PreparationNeighbor> neighbors, @Nullable String selectedId) {
			double scroll = this.getScrollAmount();
			boolean first = this.children().isEmpty();
			List<Row> entries = new ArrayList<>();
			Set<String> listed = new HashSet<>();
			for (Landmass row : rows) {
				entries.add(new Row(row));
				listed.add(row.id());
			}
			for (PreparationNeighbor neighbor : neighbors) {
				if (listed.add(neighbor.id())) {
					entries.add(new Row(neighbor));
				}
			}
			this.replaceEntries(entries);
			Row selection = entries.stream().filter(row -> row.id().equals(selectedId)).findFirst().orElse(null);
			super.setSelected(selection);
			this.setScrollAmount(scroll);
			if (first) {
				// A new list, after a resize, starts at its top: the selection it carries over must still show.
				this.reveal();
			}
		}

		void selectId(@Nullable String id) {
			super.setSelected(this.children().stream().filter(row -> row.id().equals(id)).findFirst().orElse(null));
			this.reveal();
		}

		@Override
		void place(int x, int y, int width, int space) {
			super.place(x, y, width, space);
			if (this.revealOnPlace) {
				this.reveal();
			}
		}

		private void reveal() {
			Row selection = this.getSelected();
			this.revealOnPlace = selection != null && this.getHeight() == 0;
			if (selection != null && !this.revealOnPlace) {
				this.ensureVisible(selection);
			}
		}

		@Override
		public void setSelected(@Nullable Row row) {
			super.setSelected(row);
			this.selected.accept(row == null ? null : row.id());
		}

		/** A landmass of the page, or a neighbour world creation deferred or skipped, which has no live row yet. */
		final class Row extends ObjectSelectionList.Entry<Row> {
			@Nullable
			private final Landmass landmass;
			@Nullable
			private final PreparationNeighbor neighbor;

			Row(Landmass landmass) {
				this.landmass = Objects.requireNonNull(landmass);
				this.neighbor = null;
			}

			Row(PreparationNeighbor neighbor) {
				this.landmass = null;
				this.neighbor = Objects.requireNonNull(neighbor);
			}

			/** The live row, or null for a creation row. */
			@Nullable
			Landmass landmass() {
				return this.landmass;
			}

			@Nullable
			PreparationNeighbor neighbor() {
				return this.neighbor;
			}

			String id() {
				return this.landmass != null ? this.landmass.id() : this.neighbor.id();
			}

			/** The row's word: quick hydrology names itself, as the map's colour does. */
			Component state() {
				return this.landmass != null ? rowState(this.landmass.mapState()) : HydrologyText.neighborState(this.neighbor.state());
			}

			/** The row's colour on the map. */
			int color() {
				return this.landmass != null ? HydrologyPalette.state(this.landmass.mapState()) : HydrologyPalette.neighbor(this.neighbor.state());
			}

			/** The colour of the row's word. */
			int wordColor() {
				return this.landmass != null ? HydrologyPalette.stateText(this.landmass.mapState()) : HydrologyPalette.neighborText(this.neighbor.state());
			}

			StatusTone tone() {
				return this.landmass != null ? HydrologyPalette.tone(this.landmass.mapState()) : HydrologyPalette.neighborTone(this.neighbor.state());
			}

			int icon() {
				return this.landmass != null ? HydrologyPalette.icon(this.landmass.mapState()) : -1;
			}

			Component line() {
				return this.landmass != null ? landmassLine(this.landmass, LandmassList.this.zone) : neighborLine(this.neighbor);
			}

			@Override
			public Component getNarration() {
				return Component.translatable("narrator.select", CommonComponents.joinForNarration(HydrologyText.landmass(this.id()), this.state(), this.line()));
			}

			@Override
			public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
				Minecraft minecraft = Minecraft.getInstance();
				Font font = minecraft.font;
				int textLeft = head(graphics, font, left, top, width, this.tone(), this.icon(), HydrologyText.landmass(this.id()), this.state(), this.wordColor());
				int lineLeft = textLeft;
				int lineTop = top + SECOND_LINE_TOP;
				boolean live = this.landmass != null && hasLiveProgress(this.landmass);
				if (this.landmass != null && (this.landmass.state() == HydrologySnapshot.State.COMPUTING
					|| this.landmass.progressPermille() >= 0 && this.landmass.state() == HydrologySnapshot.State.QUEUED)) {
					progressBar(FluvialCanvas.of(graphics, font), textLeft, top + BAR_TOP, BAR_WIDTH, this.landmass.progressPermille());
					String percent = HydrologyText.percent(this.landmass.progressPermille());
					lineLeft += BAR_WIDTH + 4;
					if (!live && percent != null) {
						graphics.drawString(font, percent, lineLeft, lineTop, HydrologyPalette.TEXT_DIM, false);
						lineLeft += font.width("100%") + 4;
					}
				}
				Component line = this.line();
				int room = left + width - 4 - lineLeft;
				Component shown = live && this.landmass.estimatedRemainingMillis() >= 3_600_000 && font.width(line) > room
					? landmassLine(this.landmass, LandmassList.this.zone, true) : line;
				graphics.drawString(font, fit(font, shown, room), lineLeft, lineTop, secondLineColor(hovered || LandmassList.this.getSelected() == this), false);
				if (hovered && live && minecraft.screen != null) {
					minecraft.screen.setTooltipForNextRenderPass(line);
				}
			}
		}
	}

	static final class PendingList extends SelectionList<PendingList.Row> {
		private final Consumer<HydrologySnapshot.Pending> selected;

		PendingList(Minecraft minecraft, Consumer<HydrologySnapshot.Pending> selected) {
			super(minecraft);
			this.selected = selected;
		}

		void show(List<Pending> rows, @Nullable Pending selection) {
			double scroll = this.getScrollAmount();
			List<Row> entries = rows.stream().map(Row::new).toList();
			this.replaceEntries(entries);
			Row match = selection == null ? null : entries.stream().filter(row -> row.pending.key().equals(selection.key())).findFirst().orElse(null);
			super.setSelected(match);
			this.setScrollAmount(scroll);
		}

		@Override
		public void setSelected(@Nullable Row row) {
			super.setSelected(row);
			this.selected.accept(row == null ? null : row.pending);
		}

		final class Row extends ObjectSelectionList.Entry<Row> {
			private final Pending pending;

			Row(Pending pending) {
				this.pending = Objects.requireNonNull(pending);
			}

			Pending pending() {
				return this.pending;
			}

			@Override
			public Component getNarration() {
				return Component.translatable("narrator.select", CommonComponents.joinForNarration(HydrologyText.request(this.pending),
					HydrologyText.requestState(this.pending.state()), pendingLine(this.pending)));
			}

			@Override
			public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
				Minecraft minecraft = Minecraft.getInstance();
				Font font = minecraft.font;
				StatusTone tone = HydrologyPalette.requestTone(this.pending.state());
				Component request = HydrologyText.request(this.pending);
				Component state = HydrologyText.requestState(this.pending.state());
				int textLeft = head(graphics, font, left, top, width, tone, -1, request, state, HydrologyPalette.band(tone).text());
				int lineLeft = textLeft;
				if (this.pending.matched() > 0) {
					progressBar(FluvialCanvas.of(graphics, font), textLeft, top + BAR_TOP, BAR_WIDTH, this.pending.settled() * 1000 / this.pending.matched());
					lineLeft += BAR_WIDTH + 4;
				}
				graphics.drawString(font, fit(font, pendingLine(this.pending), left + width - 4 - lineLeft), lineLeft, top + SECOND_LINE_TOP,
					secondLineColor(hovered || PendingList.this.getSelected() == this), false);
				// The way to compute stands last, so a narrow column cuts it first.
				if (hovered && minecraft.screen != null && font.width(request) > nameRoom(font, width, state)) {
					minecraft.screen.setTooltipForNextRenderPass(request);
				}
			}
		}
	}
}
