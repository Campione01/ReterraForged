package raccoonman.reterraforged.client.gui.fluvialui;

/**
 * The colours of the hydrology panels: a dark water-slate panel, brass marks and water-blue levels. Every text colour keeps at least
 * 4.5:1 against the panel even where it lets a white snowfield through.
 */
public final class FluvialUiPalette {
	/** The panel over a preview, 85% opaque, so the ground under it still shows faintly. */
	public static final int PANEL_SCRIM = 0xD90D1620;
	/** The panel where there is nothing under it, under a 16 px survey grid. */
	public static final int PANEL_SOLID = 0xFF0E1722;
	public static final int PANEL_GRID = 0xFF152230;
	/** Over a whole screen under its chassis: the world behind dimmed to slate ink, 78% opaque. */
	public static final int SCREEN_SCRIM = 0xC80D1117;
	public static final int GRID_STEP = 16;
	/** The floor of a recessed well: the progress channel, the time box, legends. */
	public static final int WELL_BG = 0xFF111A24;
	public static final int EDGE_OUTER = 0xFF090E14;
	public static final int BEVEL_LIGHT = 0xFF384D61;
	public static final int BEVEL_SHADOW = 0xFF0D151E;
	/** A well's lit lower and right lip. */
	public static final int WELL_LIP = 0xFF33485C;
	public static final int RULE = 0xFF223242;
	public static final int BRASS_HI = 0xFFC49E5A;
	public static final int BRASS_DIM = 0xFF8E7347;
	/** A stage mark the computation has passed. */
	public static final int BRASS_PASSED = 0xFFD6B472;
	public static final int TEXT_PRIMARY = 0xFFEAF2F8;
	public static final int TEXT_SECONDARY = 0xFFB8CADB;
	public static final int TEXT_MUTED = 0xFF9BB0C4;
	public static final int TEXT_SECTION = 0xFFE6C47E;

	private FluvialUiPalette() {
	}

	/** A state's colours and icon: never colour alone, each has its own 8x8 icon and short text. */
	public enum StatusTone {
		IDLE(0xFFC8D6E3, 0xFF1F2A36, 0xFFD2DEE8, 0, 0),
		COMPUTING(0xFF7CE0FA, 0xFF123040, 0xFF9CE9FF, 1, 0),
		QUEUED(0xFF96C2FA, 0xFF182A42, 0xFFA8CEFF, 3, 0),
		READY(0xFF7CE3AC, 0xFF143328, 0xFF96EDBE, 4, 0),
		STALE(0xFFF7D26A, 0xFF382B14, 0xFFFCE08B, 5, 0xFF6E5724),
		REFUSED(0xFFFFA37A, 0xFF3D2116, 0xFFFFBA99, 6, 0xFF6E3B2B),
		FAILED(0xFFFF9191, 0xFF401A1D, 0xFFFFACAC, 7, 0xFF7A3236),
		DAMAGED(0xFFDF9FF2, 0xFF321D3D, 0xFFE8B3F7, 8, 0);

		/** The 2 px bar on the left of a badge or strip, and text that names the state on the panel. */
		public final int accent;
		public final int badgeBackground;
		public final int badgeText;
		public final int iconSlot;
		/** The panel's inner edge for a state that needs attention; 0 keeps the plain frame. */
		public final int frameTint;

		StatusTone(int accent, int badgeBackground, int badgeText, int iconSlot, int frameTint) {
			this.accent = accent;
			this.badgeBackground = badgeBackground;
			this.badgeText = badgeText;
			this.iconSlot = iconSlot;
			this.frameTint = frameTint;
		}
	}
}
