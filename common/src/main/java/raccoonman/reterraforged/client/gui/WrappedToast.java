package raccoonman.reterraforged.client.gui;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiSprites;

/**
 * A system toast whose message wraps. Vanilla's multi-line system toast wraps at a fixed 200 pixels and takes its width from the
 * message alone, so a longer title runs past its right edge, which is the screen's. This one wraps at the title's width when that
 * is wider, never wider than the screen leaves room for, and draws the same background, colours and timing.
 * <p>
 * Given a state, it is the hydrology line's notice instead: the same size and timing on the slate panel with its brass frame, a
 * bar and an icon in the state's colour, and the text without shadows.
 */
public final class WrappedToast implements Toast {
	private static final ResourceLocation BACKGROUND = ResourceLocation.withDefaultNamespace("toast/system");
	static final int WRAP = 200;
	static final int MIN_WIDTH = 160;
	static final int TEXT_X = 18;
	/** The text's left offset and right margin together. */
	static final int INSETS = 30;
	static final int LINE = 12;
	/** As long as a system toast, before the player's notification time multiplier. */
	static final long DISPLAY_MILLIS = 5000L;
	private static final int TITLE_COLOR = 0xFFFFFF00;
	private static final int TEXT_COLOR = 0xFFFFFFFF;
	static final int ACCENT_X = 3;
	static final int ICON_X = 7;
	static final int TITLE_Y = 7;
	static final int LINES_Y = 18;

	private final SystemToastId id;
	private final Font font;
	private final int wrap;
	private Component title;
	private List<FormattedCharSequence> lines;
	private List<String> texts;
	@Nullable
	private StatusTone tone;
	private long displayMillis = DISPLAY_MILLIS;
	private int width;
	private long shownAt = -1L;

	private WrappedToast(SystemToastId id, Font font, int wrap) {
		this.id = id;
		this.font = font;
		this.wrap = wrap;
	}

	public static WrappedToast of(Font font, SystemToastId id, Component title, Component message, int screenWidth) {
		return of(font, id, title, message, screenWidth, null);
	}

	/** The hydrology line's notice in this state; without one, the system toast's look. */
	public static WrappedToast of(Font font, SystemToastId id, Component title, @Nullable Component message, int screenWidth, @Nullable StatusTone tone) {
		WrappedToast toast = new WrappedToast(id, font, wrapWidth(font.width(title), screenWidth));
		toast.tone = tone;
		toast.reset(title, message);
		return toast;
	}

	/** Stays this long instead of a system toast's five seconds, before the player's notification time multiplier. */
	public WrappedToast lasting(long millis) {
		this.displayMillis = millis;
		return this;
	}

	/** A new state for a notice already up, as an export that finished. */
	public void tone(@Nullable StatusTone tone) {
		this.tone = tone;
	}

	@Nullable
	StatusTone tone() {
		return this.tone;
	}

	/**
	 * New text in place, as a system toast's reset. The message wraps at the first text's width, so the same message keeps its
	 * lines and the toast the height, and with it the toast slots, it was shown in; the toast widens for a wider title.
	 */
	public void reset(Component title, @Nullable Component message) {
		this.title = title;
		this.lines = message == null ? List.of() : this.font.split(message, this.wrap);
		this.texts = this.lines.stream().map(WrappedToast::text).toList();
		int widest = this.lines.stream().mapToInt(this.font::width).max().orElse(0);
		this.width = toastWidth(this.font.width(title), widest);
	}

	List<FormattedCharSequence> lines() {
		return this.lines;
	}

	// A line as plain text, for the notice's shadowless drawing.
	private static String text(FormattedCharSequence line) {
		StringBuilder out = new StringBuilder();
		line.accept((index, style, codePoint) -> {
			out.appendCodePoint(codePoint);
			return true;
		});
		return out.toString();
	}

	static int wrapWidth(int titleWidth, int screenWidth) {
		return Math.max(1, Math.min(Math.max(WRAP, titleWidth), screenWidth - INSETS));
	}

	static int toastWidth(int titleWidth, int widestLine) {
		return Math.max(MIN_WIDTH, INSETS + Math.max(WRAP, Math.max(titleWidth, widestLine)));
	}

	static int toastHeight(int lines) {
		return 20 + Math.max(1, lines) * LINE;
	}

	@Override
	public Toast.Visibility render(GuiGraphics graphics, ToastComponent toasts, long time) {
		if (this.shownAt < 0L) {
			this.shownAt = time;
		}
		if (this.tone != null) {
			this.drawNotice(FluvialCanvas.of(graphics, toasts.getMinecraft().font), this.tone, Util.getMillis());
		} else {
			this.drawSystem(graphics, toasts);
		}
		return time - this.shownAt < this.displayMillis * toasts.getNotificationDisplayTimeMultiplier() ? Toast.Visibility.SHOW : Toast.Visibility.HIDE;
	}

	/** The notice: the panel, a 2 px bar and the icon in the state's colour, the title in it and the message in the panel's text. */
	void drawNotice(FluvialCanvas canvas, StatusTone tone, long nowMillis) {
		int height = this.height();
		// Solid, unlike a panel over a preview: a toast floats over any screen, whose buttons would ghost through its text.
		canvas.fill(0, 0, this.width, height, FluvialUiPalette.PANEL_SOLID);
		canvas.sprite(FluvialUiSprites.PANEL_FRAME, 0, 0, this.width, height);
		canvas.fill(ACCENT_X, 4, ACCENT_X + 2, height - 4, tone.accent);
		FluvialUiSprites.drawIcon(canvas, tone, ICON_X, TITLE_Y, nowMillis);
		canvas.text(this.title.getString(), TEXT_X, TITLE_Y, tone.badgeText);
		for (int i = 0; i < this.texts.size(); i++) {
			canvas.text(this.texts.get(i), TEXT_X, LINES_Y + i * LINE, FluvialUiPalette.TEXT_PRIMARY);
		}
	}

	private void drawSystem(GuiGraphics graphics, ToastComponent toasts) {
		int height = this.height();
		int bottom = Math.min(4, height - 28);
		this.backgroundRow(graphics, 0, 0, 28);
		for (int y = 28; y < height - bottom; y += 10) {
			this.backgroundRow(graphics, 16, y, Math.min(16, height - y - bottom));
		}
		this.backgroundRow(graphics, 32 - bottom, height - bottom, bottom);
		Font font = toasts.getMinecraft().font;
		graphics.drawString(font, this.title, TEXT_X, 7, TITLE_COLOR, false);
		for (int i = 0; i < this.lines.size(); i++) {
			graphics.drawString(font, this.lines.get(i), TEXT_X, LINES_Y + i * LINE, TEXT_COLOR, false);
		}
	}

	// The system toast's sprite stretched to the width as vanilla does it: its left edge, 64-pixel middle tiles, its right edge.
	private void backgroundRow(GuiGraphics graphics, int v, int y, int rowHeight) {
		int left = v == 0 ? 20 : 5;
		int right = Math.min(60, this.width - left);
		graphics.blitSprite(BACKGROUND, 160, 32, 0, v, 0, y, left, rowHeight);
		for (int x = left; x < this.width - right; x += 64) {
			graphics.blitSprite(BACKGROUND, 160, 32, 32, v, x, y, Math.min(64, this.width - x - right), rowHeight);
		}
		graphics.blitSprite(BACKGROUND, 160, 32, 160 - right, v, this.width - right, y, right, rowHeight);
	}

	@Override
	public Object getToken() {
		return this.id;
	}

	@Override
	public int width() {
		return this.width;
	}

	@Override
	public int height() {
		return toastHeight(this.lines.size());
	}
}
