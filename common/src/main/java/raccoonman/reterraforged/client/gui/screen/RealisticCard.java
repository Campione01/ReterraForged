package raccoonman.reterraforged.client.gui.screen;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialPanel;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialStatusBadge;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;

/**
 * The card of the screens on the way to a REALISTIC world: the slate panel with its brass frame, centred over the menu background,
 * a state band with the title on top, the screen's own lines below, and the screen's buttons under the card, unchanged.
 */
final class RealisticCard {
	static final int PAD = 10;
	static final int BAND_GAP = 8;
	/** The inset of a well's text from the well's edge. */
	static final int WELL_INSET = 5;
	static final int BUTTON_GAP = 12;
	static final int BUTTON_HEIGHT = 20;
	/** What the band takes besides its title: the icon, the gaps and the right margin. */
	static final int BAND_EXTRA = 22;

	private RealisticCard() {
	}

	/** The card and where its buttons go; {@code column} is the width of the lines inside it. */
	record Box(int left, int top, int width, int height, int buttonsY) {
		int bodyLeft() {
			return this.left + PAD;
		}

		int bodyTop() {
			return this.top + PAD + FluvialStatusBadge.HEIGHT + BAND_GAP;
		}

		int right() {
			return this.left + this.width;
		}

		int bottom() {
			return this.top + this.height;
		}
	}

	/** The lines' width: the widest of them and the title's band, never wider than {@code cap}. */
	static int column(int widestLine, int titleWidth, int cap) {
		return Math.max(1, Math.min(cap, Math.max(widestLine, titleWidth + BAND_EXTRA)));
	}

	/** The card for {@code bodyHeight} pixels of lines in a column this wide, centred with its buttons on this screen. */
	static Box place(int screenWidth, int screenHeight, int column, int bodyHeight) {
		int width = column + 2 * PAD;
		int height = PAD + FluvialStatusBadge.HEIGHT + BAND_GAP + bodyHeight + PAD;
		int total = height + BUTTON_GAP + BUTTON_HEIGHT;
		int top = Math.max(8, (screenHeight - total) / 2);
		return new Box(screenWidth / 2 - width / 2, top, width, height, top + height + BUTTON_GAP);
	}

	/** The panel, tinted at its inner edge for a refusal or a failure, and the band with the title. */
	static void draw(FluvialCanvas canvas, Box box, StatusTone tone, String title, long nowMillis) {
		FluvialPanel.drawOverlay(canvas, box.left(), box.top(), box.width(), box.height(), true, tone);
		FluvialStatusBadge.draw(canvas, box.bodyLeft(), box.top() + PAD, box.width() - 2 * PAD, tone, title, nowMillis);
	}
}
