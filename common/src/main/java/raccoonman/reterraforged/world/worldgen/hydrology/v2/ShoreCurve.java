package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Distances in blocks, with the same transition at a shore, the edge of a deposit and the foot of a slope. */
public final class ShoreCurve {
    private static final double FLAT_AT_LEVEL = 0.5;

    private ShoreCurve() {}

    static double distance(double x, double z, double ax, double az, double bx, double bz) {
        double dx = bx - ax, dz = bz - az, length = dx * dx + dz * dz;
        double u = x - ax, v = z - az;
        double t = length == 0 ? 0 : Math.clamp((u * dx + v * dz) / length, 0, 1);
        u -= t * dx;
        v -= t * dz;
        return Math.sqrt(u * u + v * v);
    }

    static double noise(int seed, double x, double z, double span) {
        return 2 * ValueNoise.at(seed, x / span, z / span) - 1;
    }

    static double fade(double signedDistance, double feather) {
        double t = Math.clamp(-signedDistance / feather, 0, 1);
        return t * t * (3 - 2 * t);
    }

    /** Height relative to the lake for one corner of the outline. The lake number is zero based. */
    public static double corner(StoredForm.Tile tile, int index, int lake, double level, boolean floorShore) {
        double height = tile.zFinal[index] * StoredForm.Z_QUANTUM - level;
        int flags = tile.flags[index];
        if ((flags & StoredForm.LAKE) != 0 && tile.lake[index] == lake + 1) return height;
        if ((flags & StoredForm.FILLED) != 0) return height - FLAT_AT_LEVEL;
        if (floorShore && (flags & StoredForm.LAKE) == 0 && (flags & (StoredForm.FLOODPLAIN | StoredForm.WALL)) != 0) {
            // A cut down to the water or a raised bench can pin the crossing to opposite ends of a grid edge.
            // Use the earlier slope only for the outline. Keep a rise that holds otherwise submerged ground dry.
            double change = tile.dz[index] * StoredForm.DZ_QUANTUM;
            if (change < 0 && height < FLAT_AT_LEVEL) {
                height -= change * fade(height - FLAT_AT_LEVEL, FLAT_AT_LEVEL);
            } else if ((flags & StoredForm.FLOODPLAIN) != 0 && change > FLAT_AT_LEVEL && height > change) {
                height -= change;
            }
        }
        return Math.max(height, 0.0);
    }
}
