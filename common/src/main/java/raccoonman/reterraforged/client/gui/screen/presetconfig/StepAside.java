package raccoonman.reterraforged.client.gui.screen.presetconfig;

/**
 * Whether a strip over the map stands aside for the pointer, which wants what lies under it. It goes when the pointer comes close and
 * returns only when the pointer is well away, and neither at once, so a pointer that passes or trembles at its edge makes nothing flicker.
 */
final class StepAside {
	/** GUI pixels round the strip. */
	static final int NEAR = 4, AWAY = 12;
	static final long GOES_MILLIS = 60L, RETURNS_MILLIS = 150L;

	private boolean aside;
	// Since when the pointer has asked for the other state; -1 while it has not.
	private long asked = -1L;

	/** Whether the strip in this box is out of the way now. {@code onMap}: whether the pointer is on the map at all. */
	boolean aside(Box box, double mouseX, double mouseY, boolean onMap, long now) {
		boolean wanted = onMap && box.near(mouseX, mouseY, this.aside ? AWAY : NEAR);
		if (wanted == this.aside) {
			this.asked = -1L;
		} else if (this.asked < 0L) {
			this.asked = now;
		} else if (now - this.asked >= (wanted ? GOES_MILLIS : RETURNS_MILLIS)) {
			this.aside = wanted;
			this.asked = -1L;
		}
		return this.aside;
	}

	/** A strip's place on the screen, in GUI pixels. */
	record Box(int left, int top, int right, int bottom) {
		boolean near(double x, double y, int distance) {
			return x >= this.left - distance && x < this.right + distance && y >= this.top - distance && y < this.bottom + distance;
		}
	}
}
