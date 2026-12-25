package raccoonman.reterraforged.world.worldgen.cell.fluvial;

/**
 * Values of {@link raccoonman.reterraforged.world.worldgen.cell.Cell#fluvialLandform}. Bytes rather than an enum: the cell
 * default is 0 without touching this class, so a generator without an overlay never loads it, and the values match the
 * landform raster of the hydrology artifact.
 */
public final class FluvialLandform {
	public static final byte NONE = 0;
	public static final byte WALL = 1;
	public static final byte FLOODPLAIN = 2;
	public static final byte CHANNEL = 3;
	public static final byte LAKE = 4;
	public static final byte FILLED_BASIN = 5;
	/** Dry ground in a channel's bank zone or on a lake's shore floor (the read layer's BANK). */
	public static final byte BANK = 6;
	/** Owned ground below sea level: the noise stage's sea covers it (the read layer's SEA). */
	public static final byte SEA = 7;

	private FluvialLandform() {
	}

	public static boolean holdsWater(byte landform) {
		return landform == CHANNEL || landform == LAKE;
	}
}
