package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Mapping from the few player-facing settings to the internal parameters. MAPPING_VERSION names this table; a world records
 * it with its result.
 * <p>
 * Mapping 2 (revision 2): three continuous settings with 1.0 as the default.
 * <ul>
 * <li>strength in [0.5, 1.0] (how deep rivers cut their valleys): K*T = 3 s, cut cap = 96 s, channel head area 3e4 blocks^2.
 * 1.0 = MEDIUM (measured: summits keep their height), 0.5 = CONSERVATIVE (measured). Nothing above MEDIUM is offered until a
 * cut limit that shrinks toward the divides exists (at K*T 4.5 the worst 5 % of summits lose 12 blocks or more).</li>
 * <li>valley width in [2/3, 1.5] (how wide planed valley floors grow): floodplain factor = 6 v. 1.0 = NORMAL; the ends
 * (2/3 = factor 4, 1.5 = factor 9) are PROVISIONAL and unmeasured.</li>
 * <li>lake amount in [0.25, 2] (how many closed basins stay lakes): 0.25 is the restricted lake profile measured in the
 * tie study, 1.0 is FEW and remains the default, and 2.0 is MANY. Each interval uses geometric interpolation.</li>
 * </ul>
 * Quality (lattice spacing) is chosen by the pipeline from its time and memory budget. Values strictly between measured
 * points are interpolations; values outside the ranges are rejected. The enums below are the mapping-1 levels, kept for
 * revision-1 code; they map to the same values as the matching numbers.
 */
public final class PublicSettings {
    public static final int LEGACY_MAPPING_VERSION = 2;
    public static final int MAPPING_VERSION = Round6Contracts.Settings.MAPPING_VERSION;

    /** Applies the effective controls once, leaving reference profiles on their original mapping. */
    public static ErosionParameters.Builder applyRound6(ErosionParameters.Builder builder, Round6Contracts.Settings settings) {
        var forcing = settings.b85();
        return builder.set("steps", Integer.toString(settings.landscapeAge()))
            .set("upliftFactor", Double.toString(forcing.initialFactor()))
            .set("upliftSteps", Integer.toString(forcing.returnSteps()))
            .set("upliftAdditive", Boolean.toString(forcing.additive()))
            .set("sedimentTicks", Integer.toString(settings.sedimentTicks()))
            .set("meanderTicks", Integer.toString(settings.meanderTicks()))
            .set("historyTicks", Integer.toString(settings.historyTicks()))
            .set("densityTicks", Integer.toString(settings.densityTicks()));
    }

    public static final double STRENGTH_MIN = 0.5;
    public static final double STRENGTH_MAX = 1.0;
    public static final double STRENGTH_DEFAULT = 1.0;
    public static final double VALLEY_WIDTH_MIN = 2.0 / 3.0;
    public static final double VALLEY_WIDTH_MAX = 1.5;
    public static final double VALLEY_WIDTH_DEFAULT = 1.0;
    public static final double LAKE_AMOUNT_MIN = 0.25;
    public static final double LAKE_AMOUNT_MAX = 2.0;
    public static final double LAKE_AMOUNT_DEFAULT = 1.0;

    /** K*T, cut cap and channel head area at strength 1.0 (MEDIUM). */
    static final double STRENGTH_KT = 3.0;
    static final double STRENGTH_CAP = 96.0;
    static final double CHANNEL_HEAD_AREA = 3.0e4;
    /** Floodplain factor at valley width 1.0 (NORMAL). */
    static final double VALLEY_FACTOR = 6.0;

    public enum Strength {
        /** K*T 1.5, cut cap 48: strength 0.5. Valleys barely deeper than RTF's own. */
        CONSERVATIVE(1.5, 48.0),
        /** K*T 3, cut cap 96: strength 1.0, the default. */
        MEDIUM(3.0, 96.0),
        /** K*T 6, cut cap 160. Outside the public range since mapping 2: lowers summits next to deep valleys (summits480 mean
         * -5.7, P05 -57 blocks on the owner's island) until a cut limit that shrinks toward the divides exists. */
        STRONG(6.0, 160.0);

        public final double strength;
        public final double maxIncision;

        Strength(double strength, double maxIncision) {
            this.strength = strength;
            this.maxIncision = maxIncision;
        }
    }

    public enum ValleyWidth {
        /** Valley width 2/3. PROVISIONAL, unmeasured. */
        NARROW(4.0),
        /** Valley width 1.0, the default. */
        NORMAL(6.0),
        /** Valley width 1.5. PROVISIONAL, unmeasured. */
        WIDE(9.0);

        public final double floodplainWidthFactor;

        ValleyWidth(double f) {
            this.floodplainWidthFactor = f;
        }
    }

    public enum Lakes {
        /** Lake amount 1.0, the default: 115 lakes on the owner's island (revision 2). */
        FEW(8.0, 9216.0, 6.0, 24.0, 4.0),
        /** Lake amount 2.0: about three and a half times as many lakes (395 on the owner's island), shallower ones. */
        MANY(4.0, 2304.0, 2.0, 12.0, 2.0);

        public final double lakeMinDepth;
        public final double lakeMinArea;
        public final double lakeDrainMax;
        public final double breachMaxDepth;
        public final double shallowLakeAreaFactor;

        Lakes(double depth, double area, double drain, double breach, double shallow) {
            this.lakeMinDepth = depth;
            this.lakeMinArea = area;
            this.lakeDrainMax = drain;
            this.breachMaxDepth = breach;
            this.shallowLakeAreaFactor = shallow;
        }
    }

    public enum Quality {
        /** 16-block lattice. */
        LOW(16.0),
        /** 12-block lattice (the owner's island fits the budget here). */
        NORMAL(12.0),
        /** 8-block lattice: about 2.25 times the nodes of NORMAL. */
        HIGH(8.0);

        public final double spacing;

        Quality(double spacing) {
            this.spacing = spacing;
        }
    }

    private PublicSettings() {
    }

    /**
     * Applies the three settings (mapping 2) to an erosion builder; all other parameters keep their values.
     * @throws IllegalArgumentException when a value lies outside its range
     */
    public static ErosionParameters.Builder apply(ErosionParameters.Builder b, double strength, double valleyWidth, double lakeAmount) {
        check("strength", strength, STRENGTH_MIN, STRENGTH_MAX);
        check("valley width", valleyWidth, VALLEY_WIDTH_MIN, VALLEY_WIDTH_MAX);
        check("lake amount", lakeAmount, LAKE_AMOUNT_MIN, LAKE_AMOUNT_MAX);
        b.set("strength", Double.toString(STRENGTH_KT * strength));
        b.set("maxIncision", Double.toString(STRENGTH_CAP * strength));
        b.set("channelHeadArea", Double.toString(CHANNEL_HEAD_AREA));
        b.set("floodplainWidthFactor", Double.toString(VALLEY_FACTOR * valleyWidth));
        Lakes few = Lakes.FEW;
        Lakes many = Lakes.MANY;
        b.set("lakeMinDepth", Double.toString(lakeValue(13.454342644059434, few.lakeMinDepth, many.lakeMinDepth, lakeAmount)));
        b.set("lakeMinArea", Double.toString(lakeValue(26066.784381660887, few.lakeMinArea, many.lakeMinArea, lakeAmount)));
        b.set("lakeDrainMax", Double.toString(lakeValue(13.677042341728665, few.lakeDrainMax, many.lakeDrainMax, lakeAmount)));
        b.set("breachMaxDepth", Double.toString(lakeValue(40.3630279321783, few.breachMaxDepth, many.breachMaxDepth, lakeAmount)));
        b.set("shallowLakeAreaFactor", Double.toString(lakeValue(6.727171322029717, few.shallowLakeAreaFactor, many.shallowLakeAreaFactor, lakeAmount)));
        return b;
    }

    private static double lakeValue(double restricted, double few, double many, double amount) {
        if (amount < LAKE_AMOUNT_DEFAULT) {
            double t = (amount - LAKE_AMOUNT_MIN) / (LAKE_AMOUNT_DEFAULT - LAKE_AMOUNT_MIN);
            return between(restricted, few, t);
        }
        return between(few, many, amount - LAKE_AMOUNT_DEFAULT);
    }

    /** The network's meander room for a valley width (mapping 2); see {@link #apply(ChannelNetwork.Parameters, ValleyWidth)}. */
    public static ChannelNetwork.Parameters apply(ChannelNetwork.Parameters np, double valleyWidth) {
        check("valley width", valleyWidth, VALLEY_WIDTH_MIN, VALLEY_WIDTH_MAX);
        np.floodplainWidthFactor = meanderRoom(VALLEY_FACTOR * valleyWidth, np.widthCoefficient);
        return np;
    }

    /** Applies the mapping-1 levels to an erosion builder (all other parameters keep their values). */
    public static ErosionParameters.Builder apply(ErosionParameters.Builder b, Strength s, ValleyWidth v, Lakes l) {
        b.set("strength", Double.toString(s.strength));
        b.set("maxIncision", Double.toString(s.maxIncision));
        b.set("floodplainWidthFactor", Double.toString(v.floodplainWidthFactor));
        b.set("lakeMinDepth", Double.toString(l.lakeMinDepth));
        b.set("lakeMinArea", Double.toString(l.lakeMinArea));
        b.set("lakeDrainMax", Double.toString(l.lakeDrainMax));
        b.set("breachMaxDepth", Double.toString(l.breachMaxDepth));
        b.set("shallowLakeAreaFactor", Double.toString(l.shallowLakeAreaFactor));
        return b;
    }

    /**
     * The network's meander room follows the valley width setting: the same room in blocks as the planed floor gives,
     * {@code 1 + (valley factor - 1) x solver channel width coefficient / drawn width coefficient}.
     */
    public static ChannelNetwork.Parameters apply(ChannelNetwork.Parameters np, ValleyWidth v) {
        np.floodplainWidthFactor = meanderRoom(v.floodplainWidthFactor, np.widthCoefficient);
        return np;
    }

    static double meanderRoom(double valleyFactor, double drawnWidthCoefficient) {
        return 1.0 + (valleyFactor - 1.0) * SOLVER_CHANNEL_WIDTH / drawnWidthCoefficient;
    }

    /** The solver's channelWidthCoefficient (an internal constant, not a setting). */
    static final double SOLVER_CHANNEL_WIDTH = 0.004;

    /** Geometric interpolation from a (t = 0) to b (t = 1); exact at both ends. */
    static double between(double a, double b, double t) {
        if (t == 0.0) return a;
        if (t == 1.0) return b;
        return a * StrictMath.pow(b / a, t);
    }

    private static void check(String name, double value, double min, double max) {
        if (!(value >= min && value <= max)) {
            throw new IllegalArgumentException(name + " " + value + " outside [" + min + ", " + max + "] (mapping " + MAPPING_VERSION + ")");
        }
    }
}
