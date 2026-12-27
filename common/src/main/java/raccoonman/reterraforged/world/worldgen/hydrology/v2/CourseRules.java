package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The numbers behind a natural river course. Blocks are blocks, nodes are lattice steps, widths are widths of the river from its
 * drainage area, waves are meander wavelengths, shares have no unit. What FAST draws with too stays in {@link ChannelNetwork}.
 */
public final class CourseRules {
    private static final String SWITCH = "rtf.fluvial.course";

    /** The staircase of the lattice is averaged out over a standard deviation of this length, whichever is larger. */
    static final double SMOOTHING_WIDTHS = 1.0, SMOOTHING_NODES = 1.5;
    /** Smoothing grows from nothing at a held stretch and is complete this many smoothing lengths away. The pull of a single held
     * station ends there. */
    static final double SMOOTHING_ONSET = 3.0;

    /** Distance between stations, so that a chord stays within an eighth of a block of the narrowest meander. */
    static final double STATION_WIDTHS = 0.25, MIN_STATION_BLOCKS = 2.0, MAX_STATION_BLOCKS = 8.0;

    /** Shares by which wavelength and strength of the meanders vary, and over how many waves. */
    static final double WAVE_VARIATION = 0.45, WAVE_VARIATION_WAVES = 2.5, WAVE_DETAIL_WAVES = 0.9;
    static final double REACH_VARIATION = 0.75, REACH_VARIATION_WAVES = 5.0;
    static final double BEND_VARIATION = 0.35, BEND_VARIATION_WAVES = 0.8;

    /** Slow wander of the whole river, also where it is too steep for meanders: its size and the distance between its turns. */
    static final double WANDER_NODES = 0.75, WANDER_TURN_NODES = 14.0;
    /** The slight wiggle is as large as that of FAST, but it turns with the river's width and not with the lattice. */
    static final double WIGGLE_TURN_WIDTHS = 6.0, WIGGLE_DETAIL = 0.43, WIGGLE_DETAIL_SHARE = 0.3;
    /** Above the slope limit of FAST this share of the meanders is left, if the ground has room. It ends at the steeper slope. */
    static final double STEEP_SHARE = 0.35, STEEP_END_SLOPE = 0.06;

    /** Swing starts from nothing at a held station: complete after these lengths, and never more than a share of the distance. */
    static final double SWING_ONSET_WIDTHS = 2.0, SWING_ONSET_NODES = 2.0, SWING_PER_BLOCK = 0.35;
    /** Swing grows and fades over this part of a mean wave, so that the way back is no sharper than a meander. */
    static final double SWING_FADE_WAVES = 0.25;
    /** Where the line lies too near to one edge of low ground, swing moves towards the middle of it over this part of a mean wave. */
    static final double SWING_CENTRE_WAVES = 0.5;
    /** Smallest radius of a drawn bend that carries swing, in widths. */
    static final double MIN_RADIUS_WIDTHS = 1.5;

    /** So near to where it leaves or enters a lake or the sea, a river may touch that water on any side. */
    static final double END_WIDTHS = 2.0, END_NODES = 2.0;

    /** Banks are judged this far outside the water. */
    static final double BANK_BLOCKS = 1.0;
    /** A bank may be cut or raised by this much anywhere, and by this much more than the stored line needs on the same reach. */
    static final double FREE_BANK_BLOCKS = 1.0, BANK_SLACK_BLOCKS = 0.5;
    /** The cut may be this share of the width instead, up to a limit: a brook must not run between walls. */
    static final double FREE_CUT_WIDTHS = 0.25, MAX_FREE_CUT_BLOCKS = 3.0;
    static final double BANK_REACH_WIDTHS = 4.0;

    /** Dry ground between two rivers, more where one of them runs higher: the bank must rise from one water to the other. */
    static final double GAP_BLOCKS = 2.0, GAP_PER_LEVEL_BLOCK = 1.5, MAX_GAP_BLOCKS = 12.0;
    /** A tributary may meet its receiver over this distance before its end, which lies on the receiver's axis. Its approach was
     * certified with the same one: any earlier the axis of the tributary must stay dry of the receiver, by this many blocks. */
    static final double MOUTH_WIDTHS = 0.5, MOUTH_NODES = 0.5, MOUTH_AXIS_BLOCKS = 1.5;
    /** Before the mouth the margin grows over this many widths of the receiver from the axis alone to the whole gap. */
    static final double MOUTH_TAPER_WIDTHS = 0.5;
    /** A tributary is led into the finished course of its receiver over this much of its own way, in widths of the receiver and in
     * nodes. There the two need not keep apart until the bend is drawn. */
    static final double JOIN_WIDTHS = 2.0, JOIN_NODES = 2.0;
    /** How far from its old station a tributary may end, in widths of the receiver along its course. */
    static final double JOIN_DOWNSTREAM_WIDTHS = 3.0, JOIN_UPSTREAM_WIDTHS = 1.0;
    /** The same for a tributary whose old end is no legal way into its receiver: a detour is better than no river. */
    static final double OPEN_DOWNSTREAM_WIDTHS = 12.0, OPEN_UPSTREAM_WIDTHS = 4.0;
    /** If none is found from its tail either, it may leave its old way this many times as early. */
    static final double OPEN_JOINS = 4.0;
    /** Angle between tributary and receiver where they meet: the way there, if it lies in between. A plain bend may be blunter. */
    static final double JOIN_LEAST_DEGREES = 35.0, JOIN_MOST_DEGREES = 65.0, JOIN_PLAIN_DEGREES = 100.0;
    /** Inner points of the curve, as a share of the way from end to end. For a quarter circle it is 0.39. */
    static final double JOIN_HANDLE = 0.37;
    /** Sharpest bend that is tried, against the smallest radius of a drawn bend. */
    static final double JOIN_TIGHTEST = 2.0;
    /** Near its receiver a tributary may wander off again by this much from one station to the next. */
    static final double JOIN_TOLERANCE_BLOCKS = 0.1;
    /** A tributary may be this much lower than its receiver where their waters touch. */
    static final double JOIN_LEVEL_BLOCKS = 0.25;
    /** A tributary does not end where its receiver falls by more than this before the lower water is out of reach of the banks, unless
     * it has no other way in. The valley side of the lower water would cut the ground between the two from under the upper one. */
    static final double JOIN_FALL_BLOCKS = 8.0;
    /** Ground between a tributary and its receiver that is narrower than the tributary, or than these blocks, is a strip. Rivers do not
     * keep one over more than so many widths of the tributary before they meet. */
    static final double STRIP_BLOCKS = 4.0, STRIP_WIDTHS = 2.0;
    /** Parts of the same river count as another river from this distance along the line on, whichever is larger. */
    static final double FAR_ARM_WIDTHS = 6.0, FAR_ARM_NODES = 3.0;

    /** Lattice step in blocks. */
    final double node;
    /** Half of the narrowest water the reader draws, in blocks. */
    final double minHalfWidth;
    /** Blocks from its water over which the reader lays the valley side of a river. */
    final double sideReach;
    final ChannelNetwork.Parameters network;
    final CourseTerrain valley;

    CourseRules(ChannelNetwork.Parameters network, double nodeBlocks, ReadParameters read) {
        this(network, nodeBlocks, read, null);
    }

    CourseRules(ChannelNetwork.Parameters network, double nodeBlocks, ReadParameters read, CourseTerrain valley) {
        this.valley = valley;
        this.network = network;
        node = nodeBlocks;
        minHalfWidth = read.minHalfWidth;
        sideReach = read.sideReach;
    }

    private CourseRules(CourseRules rules) {
        network = rules.network;
        node = rules.node;
        minHalfWidth = rules.minHalfWidth;
        sideReach = rules.sideReach;
        valley = null;
    }

    CourseRules withoutMotion() { return new CourseRules(this); }

    /** Whether this JVM draws natural courses, the rule since producer 26. */
    public static boolean enabled() {
        return Boolean.parseBoolean(System.getProperty(SWITCH, "true"));
    }

    double smoothing(double width) {
        return Math.max(SMOOTHING_WIDTHS * width, SMOOTHING_NODES * node);
    }

    /** Blocks along a river of this width over which the water it leaves or enters is no foreign ground. */
    double end(double width) {
        return Math.max(END_WIDTHS * width, END_NODES * node);
    }

    static double stationStep(double width) {
        return Math.clamp(STATION_WIDTHS * width, MIN_STATION_BLOCKS, MAX_STATION_BLOCKS);
    }

    double halfWidth(double width) {
        return Math.max(minHalfWidth, 0.5 * width);
    }

    /** Blocks by which a river of this width may cut its banks anywhere. */
    static double freeCut(double width) {
        return Math.clamp(FREE_CUT_WIDTHS * width, FREE_BANK_BLOCKS, MAX_FREE_CUT_BLOCKS);
    }

    /** Blocks before the end of a tributary over which it may meet a receiver of this width. */
    double mouth(double receiverWidth) {
        return Math.max(1, MOUTH_WIDTHS * receiverWidth) + MOUTH_NODES * node;
    }

    /** Blocks before the end of a tributary over which it is led into a receiver of this width. */
    double join(double receiverWidth) {
        return valley != null ? CourseApproach.length(receiverWidth) : ordinaryJoin(receiverWidth);
    }

    double ordinaryJoin(double receiverWidth) {
        return JOIN_WIDTHS * receiverWidth + JOIN_NODES * node;
    }

    double cut(double width) {
        if (valley == null) return freeCut(width);
        return Math.min(freeCut(width), width < 8 ? 1 : width < 24 ? 2 : MAX_FREE_CUT_BLOCKS);
    }

    double farArm(double width) {
        return Math.max(FAR_ARM_WIDTHS * width, FAR_ARM_NODES * node);
    }

    /** Dry blocks to keep between two bands of water whose levels differ by this much. */
    static double gap(double levelDifference) {
        return Math.min(MAX_GAP_BLOCKS, GAP_BLOCKS + GAP_PER_LEVEL_BLOCK * Math.abs(levelDifference));
    }
}
