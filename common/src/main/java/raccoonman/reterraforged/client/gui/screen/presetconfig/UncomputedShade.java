package raccoonman.reterraforged.client.gui.screen.presetconfig;

/**
 * How both previews mark ground the READY result does not cover, where RTF's own terrain shows through: the colour is darkened and
 * crossed by grey diagonal hatching, so computed islands stand out without hiding what lies around them. The in-game hydrology
 * map marks landmasses that are not computed the same way.
 */
public final class UncomputedShade {
	// Every HATCH_PERIOD-th diagonal is hatched.
	static final int HATCH_PERIOD = 4;
	// Grey in either byte order, so it is the same in ABGR textures and ARGB fills.
	static final int HATCH = 0xFF6E6E6E;
	private static final int DIM_NUMERATOR = 2;
	private static final int DIM_DENOMINATOR = 5;

	private UncomputedShade() {
	}

	/** The colour of an uncomputed pixel or cell at (x, z); channels are dimmed alike, so the byte order does not matter. */
	public static int apply(int color, int x, int z) {
		if (Math.floorMod(x + z, HATCH_PERIOD) == 0) {
			return HATCH;
		}
		int alpha = color & 0xFF000000;
		int a = dim((color >> 16) & 0xFF);
		int b = dim((color >> 8) & 0xFF);
		int c = dim(color & 0xFF);
		return alpha | (a << 16) | (b << 8) | c;
	}

	private static int dim(int channel) {
		return channel * DIM_NUMERATOR / DIM_DENOMINATOR;
	}
}
