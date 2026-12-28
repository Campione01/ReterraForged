package raccoonman.reterraforged.client.gui.screen;

import java.util.List;
import java.util.Locale;

import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialProgressBar;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;

/**
 * Shown while the REALISTIC check at Create reads the landmass payloads of the selected datapack for longer than a moment: on a
 * card ({@link RealisticCard}) the outline files and landmasses done, the water gauge over the bytes read and the note, and under
 * it Cancel, which returns to Create World with its settings. The column is the refusal screen's: at most 60% of the screen.
 */
public final class RealisticCreateCheckScreen extends Screen {
	private static final int LINE_SPACING = 1;
	private static final int BAR_GAP = 6;
	private static final int NOTE_GAP = 8;
	private static final FluvialProgressBar.Size BAR = FluvialProgressBar.Size.STANDARD;
	private static final double[] NO_MARKS = {};

	private final RealisticCreateCheck.Job job;
	private final Runnable cancel;
	private final Component note;
	private Button cancelButton;
	private List<String> noteLines = List.of();
	private RealisticCard.Box card = new RealisticCard.Box(0, 0, 0, 0, 0);
	private final FluvialProgressBar.Smooth smooth = new FluvialProgressBar.Smooth();

	public RealisticCreateCheckScreen(RealisticCreateCheck.Job job, Runnable cancel) {
		super(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_CHECK_TITLE));
		this.job = job;
		this.cancel = cancel;
		// At final import vanilla has already discarded the Create World screen and its settings.
		this.note = job.key() == null ? Component.empty() : Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_CHECK_NOTE);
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
		this.noteLines = this.job.key() == null ? List.of() : RealisticRefusalScreen.paragraph(this.note.getString(), this.font::width, cap, locale);
		int widest = Math.max(this.font.width(outlineFiles(888, 888)), this.font.width(landmasses(888, 888)));
		for (String line : this.noteLines) {
			widest = Math.max(widest, this.font.width(line));
		}
		int column = RealisticCard.column(widest, this.font.width(this.title), cap);
		this.card = RealisticCard.place(this.width, this.height, column, bodyHeight(this.noteLines.size(), this.font.lineHeight));
		this.cancelButton = this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, (button) -> this.cancel.run())
			.bounds(this.width / 2 - 100, this.card.buttonsY(), 200, RealisticCard.BUTTON_HEIGHT).build());
	}

	/** The lines on the card: the two counts, the gauge, then the note. */
	static int bodyHeight(int noteLines, int fontLineHeight) {
		int lineHeight = fontLineHeight + LINE_SPACING;
		return 2 * lineHeight + BAR_GAP - LINE_SPACING + BAR.height + NOTE_GAP + noteLines * lineHeight - LINE_SPACING;
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		this.cancelButton.active = this.job.cancellable();
		super.render(graphics, mouseX, mouseY, partialTick);
		this.draw(FluvialCanvas.of(graphics, this.font), Util.getMillis());
	}

	void draw(FluvialCanvas canvas, long nowMillis) {
		RealisticCard.draw(canvas, this.card, StatusTone.COMPUTING, this.title.getString(), nowMillis);
		int x = this.card.bodyLeft();
		int y = this.card.bodyTop();
		int lineHeight = this.font.lineHeight + LINE_SPACING;
		canvas.text(outlineFiles(this.job.outlineFilesDone(), this.job.outlineFilesTotal()).getString(), x, y, FluvialUiPalette.TEXT_PRIMARY);
		y += lineHeight;
		canvas.text(landmasses(this.job.landmassesDone(), this.job.landmassesTotal()).getString(), x, y, FluvialUiPalette.TEXT_PRIMARY);
		y += lineHeight - LINE_SPACING + BAR_GAP;
		int width = this.card.width() - 2 * RealisticCard.PAD;
		int filled = this.smooth.at(FluvialProgressBar.filled(width, BAR, this.job.fraction()), nowMillis);
		FluvialProgressBar.draw(canvas, x, y, width, BAR, FluvialProgressBar.Mode.WATER, filled, NO_MARKS, 0, nowMillis);
		y += BAR.height + NOTE_GAP;
		for (String line : this.noteLines) {
			canvas.text(line, x, y, FluvialUiPalette.TEXT_SECONDARY);
			y += lineHeight;
		}
	}

	@Override
	public Component getNarrationMessage() {
		return CommonComponents.joinForNarration(this.title, this.note);
	}

	@Override
	public void removed() {
		if (this.job.key() == null) this.job.cancel();
		super.removed();
	}

	@Override
	public void onClose() {
		this.cancel.run();
	}
}
