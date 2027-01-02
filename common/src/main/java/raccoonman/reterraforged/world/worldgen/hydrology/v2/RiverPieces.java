package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * The pieces a new landmass is solved with, each with a switch of its own: the JVM property {@code rtf.fluvial.<key>}. A piece that is on
 * is named in the identity of the world. Only a solve asks them; a stored landmass is read by its header alone.
 */
public enum RiverPieces {
    // key, whether what it stores is read by the river table
    /** Quick Hydrology sizes its rivers by the law of the full mode. */
    WIDTHS("widths", false),
    /** Dry ground beside a river is read in Quick Hydrology as in the full mode. */
    DRY_PATH("dryPath", true),
    /** Valley floors by the true width of the river. */
    FLOORS("floors", false),
    FANS("fans", true),
    /** Where a river begins. */
    STARTS("starts", false),
    /** Every river knows piece by piece of which kind it is. */
    TYPES("types", true),
    BENDS("bends", false),
    /** Levees, back swamps, scroll bars and terraces. */
    LEVEES("levees", true),
    CREEKS("creeks", true),
    LAKES("lakes", true),
    MOUTHS("mouths", true),
    /** Ground cover beside the water. */
    SURFACE("surface", true),
    GORGES("gorges", false),
    SIDES("sides", true),
    PLANTS("plants", false),
    /** A deep bed rises into its riffle along a slanting crest. */
    POOL_LIPS("poolLips", true),
    /** A single dry bar can split an eighteen-block channel into two boat passages. */
    MIDDLE_BARS("middleBars", true),
    BAY_GRASS("bayGrass", false),
    LONG_ARMS("longArms", false),
    SHORT_RIMS("shortRims", false);

    private static final String PREFIX = "rtf.fluvial.";

    private final String key;
    private final boolean table;

    RiverPieces(String key, boolean table) {
        this.key = key;
        this.table = table;
    }

    /** Name in the identity of a world. */
    public String key() {
        return key;
    }

    /** Whether this JVM solves with the piece. */
    public boolean on() {
        return Boolean.parseBoolean(System.getProperty(PREFIX + key, "true"));
    }

    // The producer's refinements follow the same inputs even in the historical comparison fixtures.
    public static boolean guidedJoins() { return BENDS.on() && TYPES.on(); }
    public static boolean headHollows() { return STARTS.on() && SIDES.on(); }
    public static boolean riffleFronts() { return TYPES.on() && POOL_LIPS.on(); }
    public static boolean looseBanks() { return TYPES.on() && SIDES.on(); }
    public static boolean lakeRidges() { return LAKES.on(); }
    /** Named by the producer's number, not in the identity of the settings. */
    public static boolean softWaters() { return TYPES.on(); }

    /** Whether a new landmass is stored with a river table and says so in its header. */
    public static boolean table() {
        return Arrays.stream(values()).anyMatch(piece -> piece.table && piece.on());
    }

    /** Refuse a partial solve before its name can promise a rule it cannot apply. */
    public static void check() {
        if (GORGES.on() && !(FLOORS.on() && BENDS.on())) {
            throw new IllegalStateException(PREFIX + GORGES.key + " requires " + PREFIX + FLOORS.key + " and " + PREFIX + BENDS.key);
        }
        FANS.requires(STARTS);
        FLOORS.requires(BENDS);
        BENDS.requires(FLOORS);
        SURFACE.requires(TYPES);
        PLANTS.requires(SURFACE);
        MIDDLE_BARS.requires(TYPES);
        BAY_GRASS.requires(LAKES);
        BAY_GRASS.requires(PLANTS);
        LONG_ARMS.requires(BENDS);
        LONG_ARMS.requires(TYPES);
        SHORT_RIMS.requires(TYPES);
    }

    private void requires(RiverPieces other) {
        if (on() && !other.on()) throw new IllegalStateException(PREFIX + key + " requires " + PREFIX + other.key);
    }
}
