package raccoonman.reterraforged.client.gui.screen;

import java.util.List;
import java.util.Locale;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;

/**
 * Shown while the REALISTIC check at Create reads the landmass payloads of the selected datapack for longer than a moment: the
 * outline files and landmasses done, a bar over the bytes read, and Cancel, which returns to Create World with its settings.
 * The layout follows the refusal screen's: a centered column of at most 60% of the screen.
 */
public final class RealisticCreateCheckScreen extends Screen {
	private static final int LINE_SPACING = 1;
	private static final int TITLE_GAP = 12;
	private static final int BAR_GAP = 8;
	private static final int BAR_HEIGHT = 6;
	private static final int NOTE_GAP = 10;
	private static final int BUTTON_GAP = 16;
	private static final int BUTTON_HEIGHT = 20;
	private static final int BAR_TRACK = 0xFF3A3A3A;
	private static final int BAR_FILL = 0xFFE0E0E0;

	private final RealisticCreateCheck.Job job;
	private final Runnable cancel;
	private final Component note;
	private List<String> noteLines = List.of();
	private int column;
	private int top;

	public RealisticCreateCheckScreen(RealisticCreateCheck.Job job, Runnable cancel) {
		super(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_CHECK_TITLE));
		this.job = job;
		this.cancel = cancel;
		this.note = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_CHECK_NOTE);
	}

	public RealisticCreateCheck.Job job() {
		return this.job;
	}

	public static Component outlineFiles(int done, int total) {
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_CHECK_OUTLINES, Integer.toString(done), Integer.toString(total));
	}

	public static Component landmasses(int done, int total) {
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_CHECK_LANDMASSES, Integer.toString(done), Integer.toString(total));
	}

	@Override
	protected void init() {
		Locale locale = RealisticRefusalScreen.locale(this.minecraft.getLanguageManager().getSelected());
		int cap = RealisticRefusalScreen.columnCap(this.width);
		this.noteLines = RealisticRefusalScreen.paragraph(this.note.getString(), this.font::width, cap, locale);
		int widest = Math.max(this.font.width(this.title), this.font.width(outlineFiles(888, 888)));
		widest = Math.max(widest, this.font.width(landmasses(888, 888)));
		for (String line : this.noteLines) {
			widest = Math.max(widest, this.font.width(line));
		}
		this.column = Math.min(cap, widest);
		int lineHeight = this.font.lineHeight + LINE_SPACING;
		int height = this.font.lineHeight + TITLE_GAP + 2 * lineHeight + BAR_GAP + BAR_HEIGHT + NOTE_GAP + this.noteLines.size() * lineHeight
			+ BUTTON_GAP + BUTTON_HEIGHT;
		this.top = Math.max(8, (this.height - height) / 2);
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, (button) -> this.cancel.run())
			.bounds(this.width / 2 - 100, this.top + height - BUTTON_HEIGHT, 200, BUTTON_HEIGHT).build());
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.render(graphics, mouseX, mouseY, partialTick);
		int center = this.width / 2;
		int y = this.top;
		graphics.drawCenteredString(this.font, this.title, center, y, CommonColors.WHITE);
		y += this.font.lineHeight + TITLE_GAP;
		int lineHeight = this.font.lineHeight + LINE_SPACING;
		graphics.drawCenteredString(this.font, outlineFiles(this.job.outlineFilesDone(), this.job.outlineFilesTotal()), center, y, CommonColors.WHITE);
		y += lineHeight;
		graphics.drawCenteredString(this.font, landmasses(this.job.landmassesDone(), this.job.landmassesTotal()), center, y, CommonColors.WHITE);
		y += lineHeight + BAR_GAP;
		int left = center - this.column / 2;
		graphics.fill(left, y, left + this.column, y + BAR_HEIGHT, BAR_TRACK);
		graphics.fill(left, y, left + Math.round(this.column * this.job.fraction()), y + BAR_HEIGHT, BAR_FILL);
		y += BAR_HEIGHT + NOTE_GAP;
		for (String line : this.noteLines) {
			graphics.drawCenteredString(this.font, line, center, y, CommonColors.LIGHT_GRAY);
			y += lineHeight;
		}
	}

	@Override
	public Component getNarrationMessage() {
		return CommonComponents.joinForNarration(this.title, this.note);
	}

	@Override
	public void onClose() {
		this.cancel.run();
	}
}
