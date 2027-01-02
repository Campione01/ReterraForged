package raccoonman.reterraforged.client.gui.widget;

import java.util.Collections;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;

public class WidgetList<T extends AbstractWidget> extends ContainerObjectSelectionList<WidgetList.Entry<T>> {
	/** How tall the widget of a row is; the rows are a little further apart. */
	public static final int WIDGET_HEIGHT = 20;
	private static final int SCROLLBAR_ROOM = 20;
	/** From the top of the list to its first row, as the game has it. */
	private static final int PADDING = 4;
	/** For so long after {@link #reveal} has scrolled, a click where the last one was takes no other row than that one did. */
	private static final long SETTLE_MILLIS = 1000L;
	/** So far a hand may stray between two clicks at one place. */
	private static final double SAME_PLACE = 4.0D;

	private int rowWidth;
	private int scrollbarFromRight;
	@Nullable
	private Entry<T> rowUnderMouse;
	private int topUnderMouse;
	/** The row of the last click. */
	@Nullable
	private Entry<T> pressed;
	private double pressedX, pressedY;
	private boolean revealed;
	private long revealedAt;

    public WidgetList(Minecraft minecraft, int i, int j, int k, int l) {
        super(minecraft, i, j, k, l);
		this.rowWidth = i - SCROLLBAR_ROOM;
		this.scrollbarFromRight = SCROLLBAR_WIDTH;
    }

	/** How wide a row is, and how far the left edge of the scrollbar is from the right edge of the list. The rows are in the middle of the list. */
	public void setRows(int width, int scrollbarFromRight) {
		this.rowWidth = width;
		this.scrollbarFromRight = scrollbarFromRight;
	}

    public <W extends T> W addWidget(W widget) {
        super.addEntry(new Entry<>(widget));
        return widget;
    }

    @Override
    public int getRowWidth() {
        return this.rowWidth;
    }

	@Override
	public int getRowLeft() {
		return this.getX() + (this.width - this.rowWidth) / 2;
	}

    @Override
    protected int getScrollbarPosition() {
        return this.getRight() - this.scrollbarFromRight;
    }

	// The game's list knows one height for every row. What follows asks the rows for theirs.

	/** Asked for every row in every frame, so a list of thousands has to know it. */
	protected int heightOfRowsBefore(int index) {
		int height = 0;
		for (int i = 0; i < index; i++) height += this.children().get(i).rowHeight(this.itemHeight);
		return height;
	}

	@Override
	protected int getMaxPosition() {
		return this.heightOfRowsBefore(this.getItemCount()) + this.headerHeight;
	}

	@Override
	protected int getRowTop(int index) {
		return this.getY() + PADDING - (int) this.getScrollAmount() + this.heightOfRowsBefore(index) + this.headerHeight;
	}

	@Override
	protected int getRowBottom(int index) {
		return this.getRowTop(index) + this.children().get(index).rowHeight(this.itemHeight);
	}

	/** The row at this place of the screen, or null beside the rows. Its room reaches down to the next row. */
	@Nullable
	public Entry<T> rowAt(double x, double y) {
		int left = this.getRowLeft();
		if (!this.isMouseOver(x, y) || x < left || x > left + this.rowWidth) return null;
		int top = this.getRowTop(0);
		for (Entry<T> row : this.children()) {
			int bottom = top + row.rowHeight(this.itemHeight);
			if (y >= top && y < bottom) return row;
			top = bottom;
		}
		return null;
	}

	/** Where the mouse is now, as every drawing of the list and every click on it say too. */
	public void pointAt(double mouseX, double mouseY) {
		this.rowUnderMouse = this.rowAt(mouseX, mouseY);
		this.topUnderMouse = this.rowUnderMouse == null ? 0 : this.topOf(this.rowUnderMouse);
	}

	@Override
	public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
		this.pointAt(mouseX, mouseY);
		super.renderWidget(graphics, mouseX, mouseY, partialTicks);
	}

	@Override
	@Nullable
	protected Entry<T> getHovered() {
		return this.rowUnderMouse;
	}

	@Override
	public NarrationPriority narrationPriority() {
		if (this.isFocused()) return NarrationPriority.FOCUSED;
		return this.rowUnderMouse != null ? NarrationPriority.HOVERED : NarrationPriority.NONE;
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (!this.isValidMouseClick(button)) return false;
		this.updateScrollingState(mouseX, mouseY, button);
		if (!this.isMouseOver(mouseX, mouseY)) return false;
		this.pointAt(mouseX, mouseY);
		Entry<T> row = this.rowUnderMouse;
		if (row != null && this.meantForTheRowBefore(row, mouseX, mouseY)) return false;
		if (row != null) {
			this.pressed = row;
			this.pressedX = mouseX;
			this.pressedY = mouseY;
		}
		if (row != null && row.mouseClicked(mouseX, mouseY, button)) {
			this.letGo(row);
			// After a key the game would bring the row further into view, away from under the mouse.
			double scroll = this.getScrollAmount();
			this.setFocused(row);
			this.setScrollAmount(scroll);
			this.setDragging(true);
			return true;
		}
		int bar = this.getScrollbarPosition();
		return mouseX >= bar && mouseX < bar + SCROLLBAR_WIDTH;
	}

	/** Something outside the list has the focus now. The game leaves the control of a list that had it lit. */
	public void letFocusGo() {
		this.letGo(null);
		this.setFocused(null);
	}

	// A row also keeps the focus it got in another list before this one.
	private void letGo(@Nullable Entry<T> except) {
		for (Entry<T> row : this.children()) {
			if (row != except) row.setFocused(null);
		}
	}

	/** The row under the mouse when the list was last drawn, else the one with the focus. */
	@Nullable
	public Entry<T> rowInUse() {
		return this.mouseIsOnARow() ? this.rowUnderMouse : this.getFocused();
	}

	private boolean mouseIsOnARow() {
		return this.rowUnderMouse != null && this.children().contains(this.rowUnderMouse);
	}

	/** Where {@link #rowInUse()}, which is not null, stood when the mouse was seen on it: rows above it may have another height by now. */
	public int topInUse() {
		return this.mouseIsOnARow() ? this.topUnderMouse : this.topOf(this.getFocused());
	}

	/** Where this row stands on the screen; the list need not be drawn for it. */
	public int topOf(Entry<T> row) {
		return this.getRowTop(this.children().indexOf(row));
	}

	/** Scrolls down until {@code last} is to be seen, no further than that takes and never past {@code first}, which stands above it. */
	public void reveal(Entry<T> first, Entry<T> last) {
		int hidden = this.getRowBottom(this.children().indexOf(last)) - this.getBottom();
		int room = this.topOf(first) - this.getY() - PADDING;
		int down = Math.min(hidden, room);
		if (down <= 0) return;
		this.setScrollAmount(this.getScrollAmount() + down);
		this.revealed = true;
		this.revealedAt = this.millis();
	}

	/** Whether this row ends above the lower edge of the list. */
	public boolean shows(Entry<T> row) {
		return this.getRowBottom(this.children().indexOf(row)) <= this.getBottom();
	}

	protected long millis() {
		return Util.getMillis();
	}

	// A second click at the same place belongs to the row that has moved away, not to the one that is there now.
	private boolean meantForTheRowBefore(Entry<T> row, double mouseX, double mouseY) {
		return this.revealed && row != this.pressed && this.millis() - this.revealedAt < SETTLE_MILLIS
			&& Math.abs(mouseX - this.pressedX) <= SAME_PLACE && Math.abs(mouseY - this.pressedY) <= SAME_PLACE;
	}

	@Override
	protected void ensureVisible(Entry<T> row) {
		int index = this.children().indexOf(row);
		int above = this.getRowTop(index) - this.getY() - PADDING - this.itemHeight;
		int below = this.getBottom() - this.getRowBottom(index) - this.itemHeight;
		if (above < 0) this.setScrollAmount(this.getScrollAmount() + above);
		else if (below < 0) this.setScrollAmount(this.getScrollAmount() - below);
	}

    public static class Entry<T extends AbstractWidget> extends ContainerObjectSelectionList.Entry<Entry<T>> {
        private T widget;

        public Entry(T widget) {
            this.widget = widget;
        }

        public T getWidget() {
        	return this.widget;
        }

		/** From the top of this row to that of the next one. {@code usual}: of a row with a control, which the list was made with. */
		protected int rowHeight(int usual) {
			return usual;
		}

        @Override
        public List<? extends GuiEventListener> children() {
            return Collections.singletonList(this.widget);
        }

        @Override
        public void render(GuiGraphics guiGraphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTicks) {
            int optionWidth = Math.min(450, width);
            int padding = (width - optionWidth) / 2;
            widget.setX(left + padding);
            widget.setY(top);
            widget.visible = true;
            widget.setWidth(optionWidth);
            widget.setHeight(WIDGET_HEIGHT);
            widget.render(guiGraphics, mouseX, mouseY, partialTicks);
        }

		@Override
		public List<T> narratables() {
			return Collections.singletonList(this.widget);
		}
    }
}
