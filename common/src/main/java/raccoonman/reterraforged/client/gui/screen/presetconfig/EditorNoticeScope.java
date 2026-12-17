package raccoonman.reterraforged.client.gui.screen.presetconfig;

/**
 * One visit to the editor on a config screen. A notice queued in the game's toast list outlives the screen that queued it, so it asks
 * here whether that visit is still open; leaving the editor, or closing the screen, ends the visit for good.
 */
final class EditorNoticeScope {
	private volatile boolean open = true;

	boolean open() {
		return this.open;
	}

	void end() {
		this.open = false;
	}
}
