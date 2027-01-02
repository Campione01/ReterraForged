package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Late decoration follows the same chord and bank as the surface. Nothing here goes into the landmass files. */
public final class RiverGrowth {
    public static final int RAPID = 1, BELT = 2, WIDE = 4, UPSTREAM_WOOD = 8, HEAD = 16, ROCKS = 32, GORGE = 64;
    public static final int TURF_EDGE = 128;
    /** Dry lake shelves cannot hold river driftwood. */
    public static final int BAY_GRASS = UPSTREAM_WOOD;

    private RiverGrowth() {}

    /** Short lobes along the water keep the outer edge independent of the channel's curvature. */
    static int oasis(int seed, double along, boolean inside) {
        double at = along + (seed & 127);
        int reach = (int) Math.floor(at / 192);
        double start = reach * 192.0 + 24 + 48 * ValueNoise.corner(seed, reach, 17);
        double end = at < start ? start - at : at - start - gap(seed, reach);
        if (end < 0) return 0;
        double wave = ValueNoise.at(seed + 37, along / 4.5, 0) + 0.45 * ValueNoise.at(seed + 53, along / 1.7, 0);
        int width = Math.clamp(2 + (int) (3.6 * wave) + (inside ? 1 : 0), 3, 6);
        return Math.min(width, 3 + (int) (end / 2));
    }

    /** Four blocks in each 24, with the start shifted by up to ten. */
    static boolean tuftGroup(int seed, double along) {
        double at = along + (seed & 31);
        int group = (int) Math.floor(at / 24);
        double local = at - group * 24.0 - (int) (11 * ValueNoise.corner(seed, group, 71));
        return local >= 0 && local < 4;
    }

    static boolean tuft(int seed, double along, int x, int z) {
        return ((x ^ z) & 1) == 0 && tuftGroup(seed, along) && ValueNoise.corner(seed + 89, x, z) < 0.18;
    }

    static boolean dryBar(RiverTable table, int stream, double at, int shift) {
        int i = (int) at;
        int j = Math.min(i + 1, table.start[stream + 1] - 1);
        return exposed(table.causes[i] >> shift & 15) || at > i && exposed(table.causes[j] >> shift & 15);
    }

    private static boolean exposed(int cause) {
        return cause == RiverTable.CAUSE_BAR || cause == RiverTable.CAUSE_SPIT;
    }

    static int gap(int seed, int reach) {
        return 20 + (int) (41 * ValueNoise.corner(seed, reach, 31));
    }

    static int at(ChannelVectors v, int stream, int row, int type, double width, double along, int side, BlockSample sample) {
        int first = v.start[stream];
        int seed = Math.round(v.x[first]) * 73856093 ^ Math.round(v.z[first]) * 19349663;
        int marks = (type & RiverTypes.GORGE) != 0 ? GORGE : 0;
        if (rockGroup(seed, along)) marks |= ROCKS;
        if (sample.waterSegment < 0 && ColumnClass.place(sample.columnClass) == ColumnClass.PLACE_BAR
                && head(v.table, stream, row, side)) marks |= HEAD;
        int belt = width(seed + 977 * side, along, width);
        if (belt > 0 && sample.distanceToWater <= belt) marks |= BELT;
        if (sample.waterSegment < 0 && (sample.distanceToWater <= 6 || (marks & HEAD) != 0)) {
            int kind = type & 127;
            if (kind == RiverTypes.STEP_POOL || kind == RiverTypes.BEDROCK
                    || v.table.reach[row] == ColumnClass.PLACE_STEP) marks |= RAPID;
            if (width >= 14) marks |= WIDE;
            else if (upstreamWood(v.table, stream, along)) marks |= UPSTREAM_WOOD;
        }
        return marks;
    }

    // Tree sites are known before decoration, including beyond the writable chunk.
    static boolean upstreamWood(RiverTable table, int stream, double along) {
        int start = table.start[stream];
        int end = Math.min(table.start[stream + 1], start + (int) Math.ceil(along / RiverTable.ROW_BLOCKS));
        int first = Math.max(start, start + (int) Math.ceil((along - 48) / RiverTable.ROW_BLOCKS));
        for (int row = end - 1; row >= first; row--) {
            int causes = table.causes[row] & 255;
            if ((causes & 15) == RiverTable.CAUSE_ROOTS || (causes >>> RiverTable.CAUSE_RIGHT_SHIFT) == RiverTable.CAUSE_ROOTS
                    || (table.islandTop[row] & RiverTable.ISLAND_WOODED) != 0
                    || table.island2Top != null && (table.island2Top[row] & RiverTable.ISLAND_WOODED) != 0) return true;
        }
        return false;
    }

    /** Offset the two sides independently. A 24–36 block stand in each 64 blocks leaves 23–45 open. */
    static int width(int seed, double along, double width) {
        double at = along + (seed & 63);
        int stretch = (int) Math.floor(at / 64);
        double t = at - 64.0 * stretch - 5 * ValueNoise.corner(seed, stretch, 1);
        double length = 24 + 12 * ValueNoise.corner(seed, stretch, 2);
        if (t < 0 || t >= length) return 0;
        double share = ValueNoise.corner(seed, stretch, 3) * (0.7 + 0.3 * ShoreCurve.fade(-Math.min(t, length - t), 6));
        return width < 8 ? 2 + (int) (4 * share) : width < 21 ? 4 + (int) (6 * share) : 6 + (int) (7 * share);
    }

    static boolean rockGroup(int seed, double along) {
        double at = along + (seed >>> 8 & 31);
        int stretch = (int) Math.floor(at / 38);
        double t = at - 38.0 * stretch - 12 * ValueNoise.corner(seed, stretch, 4);
        return t >= 0 && t < 5 + 6 * ValueNoise.corner(seed, stretch, 5);
    }

    private static boolean head(RiverTable table, int stream, int row, int shift) {
        int from = Math.max(table.start[stream], row - 3);
        boolean island = table.islandHalf[row] != 0;
        boolean second = table.island2Half != null && table.island2Half[row] != 0;
        if (island || second) return (second ? table.island2Half : table.islandHalf)[from] == 0;
        if ((table.causes[row] >> shift & 15) != RiverTable.CAUSE_BAR) return false;
        return (table.causes[from] >> shift & 15) != RiverTable.CAUSE_BAR;
    }
}
