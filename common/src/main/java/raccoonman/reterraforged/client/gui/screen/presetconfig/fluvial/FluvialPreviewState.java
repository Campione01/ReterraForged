package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

public enum FluvialPreviewState {
	NO_RESULT,
	STALE,
	COMPUTING,
	// Cancel was pressed; the run still holds its memory until its future completes.
	CANCELLING,
	PUBLISHING,
	READY,
	CANCELLED,
	FAILED;

	public boolean busy() {
		return this == COMPUTING || this == CANCELLING || this == PUBLISHING;
	}

	public boolean cancellable() {
		return this == COMPUTING;
	}
}
