package raccoonman.reterraforged.client.gui.screen.presetconfig;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import raccoonman.reterraforged.client.gui.widget.WidgetList;

/** A row below another one that it belongs to: set in from the left, and ending with it on the right. */
class IndentedRow extends WidgetList.Entry<AbstractWidget> {
	static final int INDENT = 8;

	IndentedRow(AbstractWidget widget) {
		super(widget);
	}

	/** How far the row is set in. */
	protected int indent() {
		return INDENT;
	}

	@Override
	public void render(GuiGraphics guiGraphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTicks) {
		super.render(guiGraphics, index, top, left + this.indent(), width - this.indent(), height, mouseX, mouseY, hovered, partialTicks);
	}
}
