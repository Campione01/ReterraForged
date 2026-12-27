package raccoonman.reterraforged.client.gui.widget;

import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Wrapped lines of one paragraph drawn in list rows, {@link #LINES_PER_ROW} to a row. A row of the settings is as high as two lines, so a
 * paragraph given one row per line reads as separate entries. The lines sit half a row apart from the top of each row: a short last row
 * continues the paragraph at the same spacing instead of being centred away from it.
 */
public class ParagraphLabel extends Label {
	/** From one line of a row to the next. The rows are 22 or 23 apart, so the first line of the next one follows 11 or 12 below the last. */
	public static final int LINE_PITCH = 11;
	/** The lines one row holds. */
	public static final int LINES_PER_ROW = 2;

	private final List<Component> lines;

	public ParagraphLabel(List<Component> lines) {
		super(-1, -1, -1, -1, CommonComponents.joinLines(lines));
		this.lines = List.copyOf(lines);
	}

	public List<Component> lines() {
		return this.lines;
	}

	/** Where line {@code index} of a row starting at {@code rowTop} goes. */
	public static int lineTop(int rowTop, int index) {
		return rowTop + index * LINE_PITCH;
	}

	@Override
	public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
		Minecraft minecraft = Minecraft.getInstance();
		for (int i = 0; i < this.lines.size(); i++) {
			graphics.drawString(minecraft.font, this.lines.get(i), this.getX(), lineTop(this.getY(), i), 0xFFFFFF);
		}
	}
}
