package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * How wide and how high the land of a delta lies along its arms. {@link DeltaSquares} plans with it and {@link DeltaLand} lays the
 * columns by it. Heights are blocks above the sea, {@code inside} is how many blocks a place lies within the shore.
 */
final class DeltaShape {
    /** Factors of the land's width between which the volume is sought. */
    static final double LEAST_SCALE = 0.2, MOST_SCALE = 12.0;
    /** Two pieces of land grow into one another within this many blocks. */
    static final double MERGE = 19.4;
    /** The noise moves the shore by so many blocks at scale 0, by so many more per scale, and at most by so many. */
    static final double LEAST_ROUGH = 4.0, ROUGH_PER_SCALE = 0.22 * 14, MOST_ROUGH = 16.0;
    /** Slope of the front under water, and how deep it begins, blocks. */
    static final double FRONT_SLOPE = 0.22, FRONT_TOP = -0.35;
    /** The bank rises this much per block from the edge of the water, over this many blocks. */
    private static final double BANK_SLOPE = 0.45, BANK_FOOT = 0.02;
    static final double BANK_BLOCKS = 8.0;
    private static final double LEAST_LAND = 0.03;
    static final double LEAST_BED = 1.05;
    /** The land beside an arm ends at this share of its length, and tapers over this share before it. */
    private static final double LAND_END = 0.9, LAND_TAPER = 0.55;
    /** More blocks than rounding moves the shore by. */
    static final double ROUNDING = 0.01;

    private DeltaShape() {}

    private static double smooth(double t) {
        double s = Math.clamp(t, 0.0, 1.0);
        return s * s * (3 - 2 * s);
    }

    /** Falls like exp(-t) and reaches 0 at 16. */
    private static double fade(double t) {
        if (t >= 16) return 0.0;
        double a = 1 - t / 16;
        a *= a;
        a *= a;
        a *= a;
        return a * a;
    }

    /** The greater of two, with the corner between them filled. Grows with both. */
    static double merge(double a, double b) {
        double apart = Math.abs(a - b);
        if (apart >= MERGE) return Math.max(a, b);
        double h = (MERGE - apart) / MERGE;
        return Math.max(a, b) + h * h * MERGE / 4;
    }

    /** Blocks that merging the land of so many arms adds at most. */
    static double mostMerged(int arms) { return (arms - 1) * MERGE / 4; }

    /** Half the width of an arm's land for scale 1, blocks. */
    static double landHalf(DeltaArms.Arm arm) { return StrictMath.pow(arm.width, 0.8) + 5; }

    /** Share of that width at this place along the arm. Never grows along it. */
    static double landShare(DeltaArms.Arm arm, double along) {
        return arm.last ? Math.sqrt(Math.clamp((LAND_END * arm.length - along) / (LAND_TAPER * arm.length), 0.0, 1.0)) : 1.0;
    }

    /** Blocks inside the land at scale 0. The land ends before the arm does: the arm runs on into open water. */
    static double landStart(DeltaArms.Arm arm, double distance, double along) {
        return arm.width / 2 - distance - (arm.last ? 1.5 * Math.max(0, along - LAND_END * arm.length) : 0.0);
    }

    /** @param reach blocks from the first arm's start to the ends of the arms */
    static double crest(DeltaLines.Line line, double along, double reach) {
        return switch (line.kind) {
            case ARM -> Math.clamp(1.9 - 1.5 * (line.arm.before + along) / reach, 0.3, 2.0);
            case TAIL -> 0.3;
            case RIVER -> 1.9;
        };
    }

    /** Blocks by which noise of 1 moves the shore. */
    static double uneven(double scale) { return Math.clamp(LEAST_ROUGH + ROUGH_PER_SCALE * scale, LEAST_ROUGH, MOST_ROUGH); }

    /**
     * What lies inside the shore, blocks, with the shore's own unevenness, also where the land ends at a strait: a strait is as wide as
     * {@link DeltaMouths#STRAIT} on the average.
     *
     * @param most what {@link #uneven} says for the scale
     */
    static double inside(double merged, double rough, double most, double room) { return Math.min(merged, room) + rough * most; }

    /** As far inside as this no place is land, nor has the front of the land come up to the floor of the sea at this height. */
    static double outside(double floor) { return Math.min(0.0, (floor - FRONT_TOP) / FRONT_SLOPE); }

    /** Ground of the new land and its front, blocks above the sea. */
    static double ground(double inside, double flat, double near, double half, double crest) {
        if (inside <= 0) return FRONT_TOP + FRONT_SLOPE * inside;
        double above = 0.12 + 0.75 * smooth(inside / 34) + 0.28 * flat * smooth(inside / 20);
        return Math.max(above, LEAST_LAND) + crest * fade(Math.max(near, 0) / (0.9 * half + 7)) * smooth(inside / 12);
    }

    /** The highest that ground may lie beside the water of an arm. Only for less than {@link #BANK_BLOCKS} to it. */
    static double bank(double near) { return BANK_FOOT + BANK_SLOPE * near; }

    static double bed(DeltaLines.Line line, double near) {
        double across = Math.clamp((near + line.half) / line.half, 0.0, 1.0);
        // The middle of the bed is flat, as across^2.6 has it.
        return -Math.max(LEAST_BED, line.depth * (1 - across * across * (0.4 + 0.6 * across)));
    }
}
