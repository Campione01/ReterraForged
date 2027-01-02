package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A shallow shelf measured from the first wet row. The established grade wins at protected channels. */
final class MouthSlope {
    /** The widest shelf, blocks. */
    static final int LONGEST = 14;

    private MouthSlope() {}

    static double depth(double grade, double width, double distance, double field) {
        double length = Math.clamp(.35 * width + 2 * field * MouthFans.smooth((width - 24) / 12), 6, LONGEST);
        return 1 + (grade - 1) * MouthFans.smooth(distance / length);
    }

    /** Lets a shelf stand no more than a block above deeper floor for each block between them. Both depths in {@link MouthCones#UNITS}. */
    static void limit(short[] bed, short[] grade, MouthCones cones, int stride) {
        cones.own();
        boolean moved;
        do {
            moved = false;
            for (int i = stride + 1; i < bed.length - stride - 1; i++) {
                if (bed[i] < grade[i]) moved |= lower(bed, grade, cones, i, i - 1) | lower(bed, grade, cones, i, i - stride);
            }
            for (int i = bed.length - stride - 2; i > stride; i--) {
                if (bed[i] < grade[i]) moved |= lower(bed, grade, cones, i, i + 1) | lower(bed, grade, cones, i, i + stride);
            }
        } while (moved);
    }

    // Give back only the new lift. A deeper neighbour never forces excavation.
    private static boolean lower(short[] bed, short[] grade, MouthCones cones, int i, int a) {
        if (bed[a] <= bed[i]) return false;
        int s = cones.source(a), depth = Math.min(grade[i], bed[s] - cones.away(i, s));
        if (depth <= bed[i]) return false;
        bed[i] = (short) depth;
        cones.take(i, depth == grade[i] ? i : s);
        return true;
    }
}
