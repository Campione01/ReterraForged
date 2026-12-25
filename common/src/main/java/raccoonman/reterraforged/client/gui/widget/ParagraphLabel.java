package raccoonman.reterraforged.client.gui.widget;

import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Wrapped lines of one paragraph drawn in list rows, {@link #LINES_PER_ROW} to a row. A settings list row is 25 high, so a paragraph
 * given one row per line reads as separate entries. The lines of consecutive rows sit on one lattice, half a row apart, from the top
 * of each row: a short last row continues the paragraph at the same spacing instead of being centred away from it.
 */
public class ParagraphLabel extends Label {
	/** The pitch of the settings list's rows (BisectedPage's slot height). */
	public static final int ROW_PITCH = 25;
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

	/** Where line {@code index} of a row starting at {@code rowTop} goes: 0 and 12 in a row, so rows continue 13 apart. */
	public static int lineTop(int rowTop, int index) {
		return rowTop + index * ROW_PITCH / LINES_PER_ROW;
	}

	@Override
	public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
		Minecraft minecraft = Minecraft.getInstance();
		for (int i = 0; i < this.lines.size(); i++) {
			graphics.drawString(minecraft.font, this.lines.get(i), this.getX(), lineTop(this.getY(), i), 0xFFFFFF);
		}
	}
}
