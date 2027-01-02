package raccoonman.reterraforged.world.worldgen.cell.fluvial;

/**
 * Values of {@link raccoonman.reterraforged.world.worldgen.cell.Cell#fluvialLandform}. Bytes rather than an enum: the cell
 * default is 0 without touching this class, so a generator without an overlay never loads it.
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
	/** A narrow channel from the prepared block-column plan. */
	public static final byte RILL = 8;
	/** Dry new land of a river delta where RTF's own terrain is sea. */
	public static final byte DELTA = 9;
	/** Other dry ground beside a stream or a lake, as far as the reader shapes a shore. Only from {@link FluvialOverlay#composeWithShores}. */
	public static final byte SHORE = 10;
	/** A wet rill from a stepped plan. Its sides seal up to the water without an extra crest. */
	public static final byte CREEK = 11;
	/** A published dry ice column. All eight fluvial flag bits already belong to river materials. */
	public static final byte GLACIER = 12;

	private FluvialLandform() {
	}

	public static boolean holdsWater(byte landform) {
		return landform == CHANNEL || landform == LAKE || isRill(landform);
	}

	public static boolean isRill(byte landform) {
		return landform == RILL || landform == CREEK;
	}
}
