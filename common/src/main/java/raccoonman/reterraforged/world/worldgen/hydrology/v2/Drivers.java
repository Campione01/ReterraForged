package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The two driver fields from RTF's own cell values, as used in the lab on the real exports. Terrain type ids are RTF's
 * {@code cell.terrain.getId()} (after {@code Heightmap.apply(cell, x, z, true)}); moisture is {@code cell.moisture}.
 */
public final class Drivers {
    /** Erodibility of mountains and volcanoes: hard rock. */
    public static final float MOUNTAIN = 0.25f;
    /** RTF moisture range seen on real exports (about -0.7 .. 0.65). */
    public static final float MOISTURE_LOW = -0.7f;
    public static final float MOISTURE_HIGH = 0.65f;

    /**
     * RTF terrain type names by id, as the erodibility table assumes them ({@code cell.terrain.getId()} and the type's
     * name). The mod must check at start that RTF's terrain types still carry these ids and names (gate), and refuse
     * REALISTIC otherwise, because a shifted id would silently change every erodibility.
     */
    public static final String[] TERRAIN_TYPES = {
        "none", "deep_ocean", "ocean", "coast", "beach", "river", "lake", "wetland", "flats", "badlands", "steppe", "plateau",
        "hills", "mountains_1", "mountains_2", "mountains_3", "mountain_chain", "volcano", "volcano_pipe", "remote_islands",
        "lagoon", "deep_lagoon", "archipelago", "mushroom_archipelago", "mushroom_fields", "island", "island_beach",
        "island_mountains", "flats-steppe", "steppe-hills", "steppe-plateau", "badlands-steppe", "flats-hills", "flats-plateau",
        "flats-badlands", "plateau-hills", "badlands-hills", "badlands-plateau",
    };

    private Drivers() {
    }

    /** True when the given id-to-name table (RTF's, at run time) equals {@link #TERRAIN_TYPES}. */
    public static boolean terrainTableMatches(String[] namesById) {
        return java.util.Arrays.equals(namesById, TERRAIN_TYPES);
    }

    /**
     * Relative erodibility by RTF terrain type: mountains_1..3, mountain_chain, volcano, volcano_pipe 0.25; island_mountains,
     * plateau, steppe-plateau, flats-plateau, plateau-hills 0.6; hills, steppe-hills, flats-hills, badlands-hills 1.0; flats,
     * steppe, flats-steppe 1.3; badlands and its blends with steppe, flats, plateau 2.2; coast, beach, river, lake, wetland,
     * lagoon, deep_lagoon, island_beach 1.6; anything else 1.0.
     */
    public static float erodibility(int terrainType) {
        switch (terrainType) {
            case 13, 14, 15, 16, 17, 18: return MOUNTAIN;
            case 27, 11, 30, 33, 35: return 0.6f;
            case 12, 29, 32, 36: return 1.0f;
            case 8, 10, 28: return 1.3f;
            case 9, 31, 34, 37: return 2.2f;
            case 3, 4, 5, 6, 7, 20, 21, 26: return 1.6f;
            default: return 1.0f;
        }
    }

    /** Revision 5a. Erodibility from which a valley side is a soil slope whatever the rain (hills), and up to which the rock
     * is hard enough to stand as a cliff (plateau rock; mountain rock is harder still). */
    public static final float CLIFF_SOFT = 1.0f;
    public static final float CLIFF_ROCK = 0.6f;
    /** Relative rain up to which hard rock stands as a full cliff beside a channel (an arid sky), and from which its sides
     * are soil slopes (a humid one). Between them the cliff share falls evenly. */
    public static final float CLIFF_RAIN_DRY = 0.3f;
    public static final float CLIFF_RAIN_HUMID = 1.4f;
    /** Mean slope of the ground around (blocks per block) up to which the country is flat enough for a canyon, and from
     * which it is mountain country, where a valley is a V and its sides are slopes whatever the rock. */
    public static final float CLIFF_FLAT = 0.25f;
    public static final float CLIFF_STEEP = 0.4f;

    /**
     * Revision 5a. How far a valley side stands as a cliff: 0 a soil slope, 1 a cliff behind a talus apron. A cliff
     * stands only in canyon country: hard rock (erodibility CLIFF_ROCK and below 1, CLIFF_SOFT and above 0, linear between)
     * under a dry sky (rain up to CLIFF_RAIN_DRY 1, from CLIFF_RAIN_HUMID 0) in flat country (mean slope of the base around
     * up to CLIFF_FLAT 1, from CLIFF_STEEP 0): a river cut into a plateau keeps its rim, a mountain valley is a V.
     */
    public static float sideHardness(float erodibility, float rain, float slope) {
        float rock = (CLIFF_SOFT - erodibility) / (CLIFF_SOFT - CLIFF_ROCK);
        float dry = (CLIFF_RAIN_HUMID - rain) / (CLIFF_RAIN_HUMID - CLIFF_RAIN_DRY);
        float flat = (CLIFF_STEEP - slope) / (CLIFF_STEEP - CLIFF_FLAT);
        return Math.max(0f, Math.min(1f, rock)) * Math.max(0f, Math.min(1f, dry)) * Math.max(0f, Math.min(1f, flat));
    }

    /**
     * Mean slope (blocks per block) of the base elevation over the 5 x 5 lattice nodes around a node: at each of them the
     * length of the gradient by central differences (one-sided at the lattice edge). The base is RTF's ground before the
     * rivers cut it, so in a plateau the country around a canyon is flat here.
     */
    public static float meanSlope(float[] base, int width, int height, double spacing, int node) {
        int ci = node % width;
        int cj = node / width;
        double sum = 0.0;
        int count = 0;
        for (int j = Math.max(0, cj - 2); j <= Math.min(height - 1, cj + 2); j++) {
            for (int i = Math.max(0, ci - 2); i <= Math.min(width - 1, ci + 2); i++) {
                int a = i > 0 ? i - 1 : i;
                int b = i < width - 1 ? i + 1 : i;
                int c = j > 0 ? j - 1 : j;
                int d = j < height - 1 ? j + 1 : j;
                double dx = b > a ? ((double) base[j * width + b] - base[j * width + a]) / ((b - a) * spacing) : 0.0;
                double dz = d > c ? ((double) base[d * width + i] - base[c * width + i]) / ((d - c) * spacing) : 0.0;
                sum += Math.sqrt(dx * dx + dz * dz);
                count++;
            }
        }
        return (float) (sum / count);
    }

    /** The stored rock value of a node, 0 .. 255: 255 x sideHardness of its drivers and of the mean slope around it. */
    public static int rockValue(float[] base, float[] erodibility, float[] rain, int width, int height, double spacing, int node) {
        if (sideHardness(erodibility[node], rain[node], 0f) == 0f) return 0;
        return Math.round(255f * sideHardness(erodibility[node], rain[node], meanSlope(base, width, height, spacing, node)));
    }

    /** Relative rain 0.25 .. 2: moisture normalised over [low, high], clamped. */
    public static float rain(float moisture, float low, float high) {
        float t = (moisture - low) / (high - low);
        t = Math.max(0f, Math.min(1f, t));
        return 0.25f + 1.75f * t;
    }
}
