package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * A single phase along a stream, 0 in the middle of a shallow and 0.5 in the middle of a pool. Kind changes and the ends of stored chords
 * do not restart it. Where the river passes from one bend into the next, the shallow lies at that crossing. Along straight reaches and
 * on steep rivers the shallows keep distances of their own.
 */
final class RiverRhythm {
    /** Phase at which a shallow ends that no crossing has placed, on the rising side of the pool curve. */
    private static final double TAIL = 0.15;
    /** Phase up to which a pool reaches on. */
    private static final double LAST_POOL = 0.75;
    /** Least pool between two shallows, in widths. */
    private static final double LEAST_WIDTHS = 3;
    private final int seed;
    private final RiverCrossings crossings;
    private int cycle, crossing;
    private double hand = 1;
    /** Whether the present cycle began at a crossing and whether it ends at one. */
    private boolean crossed, crosses;
    private double start, before;
    double phase, period, pool, side, roll, shape, strength;
    boolean rapid;

    /** Same phase origin as the stored four-block rows, even where the source is between blocks. */
    static RiverRhythm of(int seed, ChannelNetwork.Stream s, RiverCrossings crossings) {
        return new RiverRhythm(seed * 977 + Math.round((float) s.x[0]) * 73856093 + Math.round((float) s.z[0]) * 19349663, crossings);
    }

    RiverRhythm(int seed, RiverCrossings crossings) {
        this.seed = seed;
        this.crossings = crossings;
        phase = draw(13, 0);
    }

    /**
     * Blocks along the river over which the slope of a reach is taken, half of them up and half down. Once the fall is spent on single
     * steps, a shorter window finds a rapid at every step of a calm river.
     */
    static double reach(double width) {
        return Math.max(128, 8 * width);
    }

    /** Blocks from one shallow to the next in a calm channel of this width in blocks. {@code draw} runs from 0 to 1. */
    static double cycle(double width, double draw) {
        return width * (5 + 2 * draw);
    }

    /** How much of a pool there is at a phase, 0 on the shallow and 1 in the middle of the pool. */
    static double poolAt(double phase) {
        return Planform.smooth(1 - Math.abs(2 * phase - 1));
    }

    /** Share of its hand that the deep line has at a phase. It changes sides on the shallow. */
    static double sideAt(double phase) {
        return Math.min(1, 4 * Math.min(phase, 1 - phase));
    }

    /** How far the deep line runs beside the middle of a channel, share of its half width, for the share of its hand and of a pool. */
    static double offset(double side, double pool) {
        return side * (0.25 + 0.4 * pool);
    }

    /** Blocks from the beginning of the river to where a drop belongs on the last shallow: on a crossing itself, else where the shallow ends. */
    double drop() {
        return crossed ? start : start + TAIL * period;
    }

    /**
     * Phase of the reach in which a bar may lie in mid-river, 0.5 in its middle and 0 where there is none. The current drops its gravel
     * where it spreads over a crossing. Without crossings the reach is the pool between two shallows, away from their drops.
     */
    double deposit() {
        if (phase < 0.5) return crossed ? phase + 0.5 : crosses ? 0 : phase;
        return crosses ? phase - 0.5 : crossed ? 0 : phase;
    }

    /** The {@link #roll} for what lies across a shallow, such as the sand of a bend: it passes over from the last cycle in the first quarter. */
    double passingRoll() {
        return before + Planform.smooth(4 * phase) * (roll - before);
    }

    private double draw(int salt, double place) {
        return ValueNoise.at(seed + salt, place, 0);
    }

    double snowPeriod(int index) {
        return 12 + 33 * draw(41, index);
    }

    double snowDiameter(int index, double width) {
        return width * (1.5 + 0.5 * draw(47, index));
    }

    /** @param slope of the water over {@link #reach} */
    void advance(double at, double step, double width, int kind, double slope, double bend, double strength, boolean outlet) {
        this.strength = strength;
        rapid = slope >= 0.025 || kind == RiverTypes.STEP_POOL || kind == RiverTypes.BEDROCK;
        boolean snow = kind == RiverTypes.SNOW && width < 14;
        if (at == 0 && outlet) phase = 0;
        double begin = Double.NaN;
        while (crossings.at(crossing) <= at) {
            if (!rapid && !snow) begin = crossings.at(crossing);
            hand = crossings.turn(crossing++);
        }
        boolean bends = !crosses && !rapid && !snow && crossings.bends(at);
        if (!Double.isNaN(begin) || period == 0 || !bends && phase + step / period >= 1) {
            crossed = !Double.isNaN(begin);
            if (!crossed) {
                begin = period == 0 ? at : at - step + (1 - phase) * period;
                if (period != 0) hand = -hand;
            }
            if (period != 0) cycle++;
            // Only the drawn beginning of a river lies inside a cycle.
            if (period != 0 || crossed) phase = 0;
            crosses = false;
            if (snow) period = snowPeriod(cycle);
            else {
                double interval = draw(41, cycle);
                period = rapid ? width * (1 + 4 * interval) : cycle(width, interval);
                // The last pool before a crossing takes the whole way that is left.
                double left = crossings.at(crossing) - begin;
                crosses = !rapid && phase == 0 && left < period + LEAST_WIDTHS * width;
                if (crosses) period = left;
            }
            period = Math.max(2 * RiverTable.ROW_BLOCKS, period);
            double next = draw(43, cycle);
            before = cycle == 0 ? next : roll;
            roll = next;
            shape = draw(47, cycle);
            start = begin - phase * period;
            phase += (at - begin) / period;
        } else if (bends) {
            // No shallow in a bend. The pool goes on until the river runs straight again.
            phase = Math.max(phase, Math.min(phase + step / period, LAST_POOL));
        } else phase += step / period;
        double straight = poolAt(phase);
        double turn = Math.min(1, Math.abs(bend) * 2);
        side = hand * sideAt(phase) * (1 - turn) + bend * turn;
        pool = straight + (1 - straight) * Math.abs(bend);
    }
}
