package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A dry shore uses the lake raster's own distance. The distance for rivers ends at sixteen blocks. */
final class LakeMargin {
    static final int MAX_REACH = 24, POND = 64;
    private static final int LARGE = 320;
    private static final int STEEP = 1 << 27, OPEN = 1 << 28, CLOSED = 1 << 29;
    private static final int SEEP_ONLY = 1 << 30;

    private LakeMargin() {}

    // One-based lake number, distance in eighths of a block, tangent and shelf kind.
    static int encode(int lake, int axis, double distance, boolean steep, boolean open, boolean closed) {
        return (lake + 1) | (int) Math.round(8 * distance) << 16 | axis << 24
            | (steep ? STEEP : 0) | (open ? OPEN : 0) | (closed ? CLOSED : 0);
    }

    static double width(double span, double wave) {
        return span < POND ? 2 + 3 * wave : span < LARGE ? 6 + 10 * wave : 12 + 12 * wave;
    }

    static int beachWidth(double beach) {
        return 2 + Math.min(3, (int) ((beach - 0.43) * 7));
    }

    static int seepHint(int lake, int axis, double distance) {
        return distance < 4 ? 0 : encode(lake, axis, distance, false, false, true) | SEEP_ONLY;
    }

    static int at(FluvialReader reader, BlockSample sample, int x, int z, boolean plants) {
        boolean dry = sample.bankSegment < 0 && sample.waterSegment < 0 && sample.stream < 0 && sample.relict < 0
            && sample.columnClass == 0 && sample.entrenched < 0 && sample.exactColumn == null
            && sample.terraceLevel == 0 && !Double.isFinite(sample.water) && sample.landform <= BlockSample.BANK;
        if (!dry) return 0;
        int hint = LakeEnds.margin(reader, x, z);
        if (hint == 0) return 0;
        return deposit(reader, sample, hint, x, z, plants);
    }

    private static int deposit(FluvialReader reader, BlockSample sample, int hint, int x, int z, boolean plants) {
        int lake = (hint & 0xffff) - 1;
        if (sample.lake >= 0 && sample.lake != lake) return 0;
        double level = reader.v.lakeLevel[lake];
        double rise = Math.floor(sample.height) - Math.floor(level);
        if (rise < 0 || rise > 8) return 0;
        boolean touches = sample.lake == lake && sample.floor == level && (!sample.openShore || sample.outline.beside());
        double distance = touches ? 1 : (hint >>> 16 & 255) * 0.125;
        double span = Math.sqrt(reader.v.lakeNodes[lake]) * reader.h.spacing;
        int seed = Float.floatToIntBits((float) level) ^ lake * 0x632be5ab;
        return cover(hint, seed, x, z, span, rise, distance, touches, plants, reader.rp.bayGrass);
    }

    static int cover(int hint, int seed, int x, int z, double span, double rise,
                     double distance, boolean touches, boolean plants) {
        return cover(hint, seed, x, z, span, rise, distance, touches, plants, false);
    }

    static int cover(int hint, int seed, int x, int z, double span, double rise,
                     double distance, boolean touches, boolean plants, boolean bayGrass) {
        boolean closed = (hint & CLOSED) != 0;
        boolean steep = (hint & STEEP) != 0;
        boolean exposed = (hint & OPEN) != 0;
        double scale = span < POND ? 9 : span < LARGE ? 24 : 36;
        double stand = ValueNoise.at(seed, x / scale, z / scale);
        double width = width(span, ValueNoise.at(seed + 53, x / 32.0, z / 32.0));
        // Mineral stains and wet soil mark a seep. They never put water above the lake.
        boolean seep = closed && !exposed && rise >= 2 && distance >= 4 && distance <= width + 5
            && ValueNoise.at(seed + 149, x / 7.0, z / 7.0) > 0.81;
        if (!seep && ((hint & SEEP_ONLY) != 0 || !exposed && (distance > width || stand < (closed ? 0.30 : 0.39)))) return 0;
        int grain;
        if (seep) {
            grain = ColumnClass.GRAIN_MUD;
        } else if (steep || exposed) {
            if (distance > 5 || rise > 4) return 0;
            grain = steep ? ColumnClass.GRAIN_ROCK : ColumnClass.GRAIN_GRAVEL_SAND;
        } else {
            if (rise > (span < POND ? 0 : 2) || rise > Math.max(1, distance * 0.24)) return 0;
            grain = ColumnClass.GRAIN_MUD;
        }
        boolean wet = grain == ColumnClass.GRAIN_MUD;
        boolean edge = touches && rise == 0;
        int reach = RiverDeposit.shore((hint >>> 24 & RiverDeposit.AXIS)
            | (seep ? RiverDeposit.SWAMP : 0) | (edge ? RiverDeposit.LOW : 0), grain);
        if (plants) reach |= (wet ? RiverGrowth.BELT : RiverGrowth.ROCKS) << 16;
        if (plants && bayGrass && span >= POND && wet && !edge && !seep) reach |= RiverGrowth.BAY_GRASS << 16;
        return reach;
    }
}
