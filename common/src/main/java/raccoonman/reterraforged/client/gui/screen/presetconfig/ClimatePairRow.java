package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** One or two climates side by side, each a checkbox of the game with its name. */
final class ClimatePairRow extends IndentedRow {
	/** From the left of one box to its name: the box and the game's own gap. */
	static final int NAME_X = 21;
	private static final int COLUMN_GAP = 4;
	private static final int BOX_Y = 1;
	private static final int TEXT_Y = 6;
	private static final int ON = 0xFFFFFF;
	private static final int UNAVAILABLE = 0x808080;

	private final List<Checkbox> boxes;

	ClimatePairRow(List<Checkbox> boxes) {
		super(boxes.getFirst());
		this.boxes = List.copyOf(boxes);
	}

	/** From one column to the next, in a row of this width without its indent. */
	static int columnStep(int width) {
		return (width + COLUMN_GAP) / 2;
	}

	/**
	 * A checkbox that is as wide as with its name but leaves the name to the row, which greys it where there is nothing to choose; the
	 * game's own has one colour for both. The narrator reads the name.
	 */
	static Checkbox box(Component name, Font font, boolean selected, Checkbox.OnValueChange change) {
		Checkbox box = Checkbox.builder(CommonComponents.EMPTY, font).selected(selected).onValueChange(change).build();
		box.setMessage(name);
		box.setWidth(NAME_X + font.width(name));
		return box;
	}

	@Override
	public List<Checkbox> children() {
		return this.boxes;
	}

	@Override
	public List<AbstractWidget> narratables() {
		return List.copyOf(this.boxes);
	}

	@Override
	public void render(GuiGraphics guiGraphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTicks) {
		Font font = Minecraft.getInstance().font;
		int step = columnStep(width - INDENT);
		for (int column = 0; column < this.boxes.size(); column++) {
			Checkbox box = this.boxes.get(column);
			box.setPosition(left + INDENT + column * step, top + BOX_Y);
			box.render(guiGraphics, mouseX, mouseY, partialTicks);
			guiGraphics.drawString(font, box.getMessage(), box.getX() + NAME_X, top + TEXT_Y, box.active || box.selected() ? ON : UNAVAILABLE);
		}
	}
}
