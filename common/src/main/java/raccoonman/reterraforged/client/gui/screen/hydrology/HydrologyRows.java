package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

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
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Landmass;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Pending;

/** The two lists of the hydrology screen: the landmasses of the current page and the manual pregeneration requests. */
final class HydrologyRows {
	static final int ROW_HEIGHT = 24;
	private static final int BAR_WIDTH = 44;

	private HydrologyRows() {
	}

	/** What a landmass row says on its second line, beside the progress bar when there is one. */
	static Component landmassLine(Landmass row, ZoneId zone) {
		List<Component> parts = new ArrayList<>();
		switch (row.state()) {
			case COMPUTING -> {
				if (row.stage() != null) parts.add(HydrologyText.stage(row.stage()));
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
			}
		}
		return join(parts);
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

	static void progressBar(GuiGraphics graphics, int x, int y, int width, int permille, int color) {
		graphics.fill(x, y, x + width, y + 3, HydrologyPalette.BAR_TRACK);
		if (permille > 0) {
			graphics.fill(x, y, x + Math.max(1, width * Math.min(1000, permille) / 1000), y + 3, color);
		}
	}

	/**
	 * A selectable list that keeps the selection and scroll position across new pages of data. It shows whole rows only: it is as
	 * tall as the whole rows that fit its space and scrolls a row at a time, so no row is ever cut through a line of text.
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
		protected void renderItem(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, int index, int left, int top, int width, int height) {
			// The row just past either edge would otherwise show a sliver of its selection outline.
			if (this.showsRow(index)) {
				super.renderItem(graphics, mouseX, mouseY, partialTick, index, left, top, width, height);
			}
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

		LandmassList(Minecraft minecraft, Consumer<String> selected, ZoneId zone) {
			super(minecraft);
			this.selected = selected;
			this.zone = zone;
		}

		/** Replaces the rows, keeping the selected landmass and the scroll position when it is still on the page. */
		void show(List<Landmass> rows, @Nullable String selectedId) {
			double scroll = this.getScrollAmount();
			List<Row> entries = rows.stream().map(Row::new).toList();
			this.replaceEntries(entries);
			Row selection = entries.stream().filter(row -> row.landmass.id().equals(selectedId)).findFirst().orElse(null);
			super.setSelected(selection);
			this.setScrollAmount(scroll);
		}

		void selectId(@Nullable String id) {
			super.setSelected(this.children().stream().filter(row -> row.landmass.id().equals(id)).findFirst().orElse(null));
			if (this.getSelected() != null) {
				this.ensureVisible(this.getSelected());
			}
		}

		@Override
		public void setSelected(@Nullable Row row) {
			super.setSelected(row);
			this.selected.accept(row == null ? null : row.landmass.id());
		}

		final class Row extends ObjectSelectionList.Entry<Row> {
			private final Landmass landmass;

			Row(Landmass landmass) {
				this.landmass = landmass;
			}

			Landmass landmass() {
				return this.landmass;
			}

			@Override
			public Component getNarration() {
				return Component.translatable("narrator.select", CommonComponents.joinForNarration(HydrologyText.landmass(this.landmass.id()),
					HydrologyText.state(this.landmass.state()), landmassLine(this.landmass, LandmassList.this.zone)));
			}

			@Override
			public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
				Font font = Minecraft.getInstance().font;
				int color = HydrologyPalette.state(this.landmass.state());
				graphics.fill(left + 1, top + 2, left + 4, top + height - 3, color);
				Component state = HydrologyText.state(this.landmass.state());
				int stateWidth = Math.min(font.width(state), width / 2);
				int textLeft = left + 8;
				graphics.drawString(font, fit(font, HydrologyText.landmass(this.landmass.id()), width - 16 - stateWidth), textLeft, top + 2, HydrologyPalette.TEXT);
				graphics.drawString(font, fit(font, state, stateWidth), left + width - 4 - stateWidth, top + 2, color);
				int lineLeft = textLeft;
				if (this.landmass.state() == HydrologySnapshot.State.COMPUTING || this.landmass.progressPermille() >= 0 && this.landmass.state() == HydrologySnapshot.State.QUEUED) {
					progressBar(graphics, textLeft, top + 15, BAR_WIDTH, this.landmass.progressPermille(), color);
					String percent = HydrologyText.percent(this.landmass.progressPermille());
					lineLeft += BAR_WIDTH + 4;
					if (percent != null) {
						graphics.drawString(font, percent, lineLeft, top + 12, HydrologyPalette.TEXT);
						lineLeft += font.width("100%") + 4;
					}
				}
				graphics.drawString(font, fit(font, landmassLine(this.landmass, LandmassList.this.zone), left + width - 4 - lineLeft), lineLeft, top + 12, HydrologyPalette.TEXT_DIM);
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
				return Component.translatable("narrator.select", CommonComponents.joinForNarration(HydrologyText.request(this.pending.key()),
					HydrologyText.requestState(this.pending.state()), pendingLine(this.pending)));
			}

			@Override
			public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
				Font font = Minecraft.getInstance().font;
				int color = switch (this.pending.state()) {
					case QUEUED -> HydrologyPalette.state(HydrologySnapshot.State.QUEUED);
					case DISCOVERING, ACTIVE -> HydrologyPalette.state(HydrologySnapshot.State.COMPUTING);
					case RETRY_PENDING -> HydrologyPalette.TEXT_NOTE;
				};
				graphics.fill(left + 1, top + 2, left + 4, top + height - 3, color);
				Component state = HydrologyText.requestState(this.pending.state());
				int stateWidth = Math.min(font.width(state), width / 2);
				int textLeft = left + 8;
				graphics.drawString(font, fit(font, HydrologyText.request(this.pending.key()), width - 16 - stateWidth), textLeft, top + 2, HydrologyPalette.TEXT);
				graphics.drawString(font, fit(font, state, stateWidth), left + width - 4 - stateWidth, top + 2, color);
				int lineLeft = textLeft;
				if (this.pending.matched() > 0) {
					progressBar(graphics, textLeft, top + 15, BAR_WIDTH, this.pending.settled() * 1000 / this.pending.matched(), color);
					lineLeft += BAR_WIDTH + 4;
				}
				graphics.drawString(font, fit(font, pendingLine(this.pending), left + width - 4 - lineLeft), lineLeft, top + 12, HydrologyPalette.TEXT_DIM);
			}
		}
	}
}
