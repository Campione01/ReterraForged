package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A single phase along a stream. Kind changes and the ends of stored chords do not restart it. */
final class RiverRhythm {
    private final int seed;
    private int cycle;
    private double group, groupEnd;
    double phase, period, pool, side, roll, shape, strength;
    int mark;
    boolean rapid, inGroup;

    /** Same phase origin as the stored four-block rows, even where the source is between blocks. */
    static RiverRhythm of(int seed, ChannelNetwork.Stream s) {
        return new RiverRhythm(seed * 977 + Math.round((float) s.x[0]) * 73856093 + Math.round((float) s.z[0]) * 19349663);
    }

    /** The shallow part ends on the rising side of the pool curve. */
    double tail(double at) {
        return at - (phase - 0.15) * period;
    }

    RiverRhythm(int seed) {
        this.seed = seed;
        phase = draw(13, 0);
        group = draw(17, 0) * 30;
        groupEnd = 0;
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

    void advance(double at, double step, double width, int kind, double slope, double bend, double strength, boolean outlet) {
        this.strength = strength;
        rapid = slope >= 0.025 || kind == RiverTypes.STEP_POOL || kind == RiverTypes.BEDROCK;
        if (at == 0 && outlet) phase = 0;
        if (period == 0 || phase + step / period >= 1) {
            double rest = period == 0 ? 0 : step - (1 - phase) * period;
            if (period != 0) {
                cycle++;
                phase = 0;
            }
            if (kind == RiverTypes.SNOW && width < 14) period = snowPeriod(cycle);
            else {
                double interval = draw(41, cycle);
                period = width * (rapid ? 1 + 4 * interval : 5 + 2 * interval);
            }
            period = Math.max(2 * RiverTable.ROW_BLOCKS, period);
            roll = draw(43, cycle);
            shape = draw(47, cycle);
            phase += rest / period;
        } else phase += step / period;
        double straight = Planform.smooth(1 - Math.abs(2 * phase - 1));
        double hand = (cycle & 1) == 0 ? 1 : -1;
        double turn = Math.min(1, Math.abs(bend) * 2);
        side = hand * Math.min(1, 4 * Math.min(phase, 1 - phase)) * (1 - turn) + bend * turn;
        pool = straight + (1 - straight) * Math.abs(bend);
        if (at >= groupEnd && at >= group) {
            int features = draw(73, group) < 0.5 ? 2 : 3;
            groupEnd = group + (features - 1) * 8 + 4;
            mark = switch ((int) (4 * draw(79, group))) {
                case 0 -> RiverTable.CAUSE_SCAR;
                case 1 -> RiverTable.CAUSE_ROOTS;
                case 2 -> RiverTable.CAUSE_WATERING_PLACE;
                default -> RiverTable.CAUSE_SLUMP;
            };
            group = groupEnd + 30 + 15 * draw(83, group);
        }
        inGroup = at < groupEnd && ((int) ((groupEnd - at) / RiverTable.ROW_BLOCKS) & 1) == 0;
    }
}
