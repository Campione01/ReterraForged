package raccoonman.reterraforged.client.gui.screen.presetconfig;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import raccoonman.reterraforged.client.gui.widget.WidgetList;

/** The name of the settings below it, a little further away from those above it. */
final class HeadingRow extends WidgetList.Entry<AbstractWidget> {
	private final int above;

	/** @param first whether nothing is above it */
	HeadingRow(String name, boolean first) {
		super(PresetWidgets.createLabel(name));
		this.above = first ? 0 : EditorLayout.HEADING_GAP;
	}

	@Override
	protected int rowHeight(int usual) {
		return this.above + EditorLayout.HEADING_HEIGHT;
	}

	@Override
	public void render(GuiGraphics guiGraphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTicks) {
		AbstractWidget label = this.getWidget();
		label.setRectangle(width, EditorLayout.HEADING_HEIGHT, left, top + this.above);
		label.render(guiGraphics, mouseX, mouseY, partialTicks);
	}
}
