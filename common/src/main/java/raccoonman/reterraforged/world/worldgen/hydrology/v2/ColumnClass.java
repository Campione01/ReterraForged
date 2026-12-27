package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * What a finished column at a river is, in the 12 low bits of a short: its grain, its place, its band and a strength. 0 says nothing and
 * leaves the column as it is. A reader makes it from the river table and the marks of the ground, so only a landmass with a river table
 * has one, and no file holds it.
 */
public final class ColumnClass {
    /** Grain: the ground stays as it is. */
    public static final int GRAIN_LEAVE = 0;
    /** Bare rock and boulders. */
    public static final int GRAIN_ROCK = 1;
    public static final int GRAIN_COARSE_GRAVEL = 2;
    /** Gravel that turns to sand. */
    public static final int GRAIN_GRAVEL_SAND = 3;
    public static final int GRAIN_FINE_SAND = 4;
    public static final int GRAIN_MUD = 5;

    /** Place. From {@link #PLACE_BED} to {@link #PLACE_DRY_BED} these are also the kinds of a reach, see {@link RiverTable#reach}. */
    public static final int PLACE_NONE = 0;
    public static final int PLACE_BED = 1;
    public static final int PLACE_POOL = 2;
    public static final int PLACE_RIFFLE = 3;
    /** A step or a rapid. */
    public static final int PLACE_STEP = 4;
    public static final int PLACE_BAR = 5;
    public static final int PLACE_SCAR = 6;
    public static final int PLACE_ROOT_SPUR = 7;
    public static final int PLACE_SPIT = 8;
    public static final int PLACE_WATERING_PLACE = 9;
    public static final int PLACE_ROCK = 10;
    public static final int PLACE_DRY_BED = 11;
    public static final int PLACE_BACK_SWAMP = 12;
    public static final int PLACE_FAN = 13;
    public static final int PLACE_SCREE = 14;
    public static final int PLACE_LEVEE = 15;

    /** A hard-rock shelf wide enough to keep the biome surface. */
    public static final short LEDGE = 1 << 12;
    /** Dry grooves keep the material of their wall. */
    public static final short GULLY = 1 << 13;
    /** A shaped, dry valley wall, and the harder part of the rock transition. */
    public static final short SIDE = 1 << 14;
    public static final short HARD_SIDE = (short) (1 << 15);

    /** Band: distance from the water and height over it in one. */
    public static final int BAND_NONE = 0;
    /** Level with the water, up to 2 blocks away. */
    public static final int BAND_WET_EDGE = 1;
    /** Up to 2 blocks over the water, up to 6 away. */
    public static final int BAND_FLOODED = 2;
    /** Up to 5 blocks over the water, up to 12 away. */
    public static final int BAND_BANK = 3;

    public static final int STRENGTH_MAX = 7;

    static final int GRAIN_BITS = 3;
    private static final int PLACE_BITS = 4, BAND_BITS = 2, STRENGTH_BITS = 3;
    private static final int PLACE_SHIFT = GRAIN_BITS, BAND_SHIFT = PLACE_SHIFT + PLACE_BITS, STRENGTH_SHIFT = BAND_SHIFT + BAND_BITS;

    private ColumnClass() {
    }

    /** @param strength 0 to {@link #STRENGTH_MAX}: how much of the ground is mixed, or how far down a bar */
    public static short of(int grain, int place, int band, int strength) {
        if (grain < 0 || grain > GRAIN_MUD || place < 0 || place > PLACE_LEVEE || band < 0 || band > BAND_BANK
            || strength < 0 || strength > STRENGTH_MAX) {
            throw new IllegalArgumentException("column class " + grain + ", " + place + ", " + band + ", " + strength);
        }
        return (short) (grain | place << PLACE_SHIFT | band << BAND_SHIFT | strength << STRENGTH_SHIFT);
    }

    public static int grain(short column) { return column & (1 << GRAIN_BITS) - 1; }

    public static int place(short column) { return column >> PLACE_SHIFT & (1 << PLACE_BITS) - 1; }

    public static int band(short column) { return column >> BAND_SHIFT & (1 << BAND_BITS) - 1; }

    static short withBand(short column, int band) {
        int mask = ((1 << BAND_BITS) - 1) << BAND_SHIFT;
        return (short) ((column & ~mask) | band << BAND_SHIFT);
    }

    public static int strength(short column) { return column >> STRENGTH_SHIFT & (1 << STRENGTH_BITS) - 1; }

    public static boolean sill(short column) {
        return place(column) == PLACE_STEP && grain(column) == GRAIN_ROCK && strength(column) == STRENGTH_MAX;
    }
}
