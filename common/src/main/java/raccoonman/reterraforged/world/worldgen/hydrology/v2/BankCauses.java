package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/**
 * Why a bank lies farther from the course than half the width of the catchment. The outer bank of a bend is cut back, most of all a
 * little below its top. The shallow where the river crosses from one bend into the opposite one spreads. A bank whose free ground opens
 * out gives way there. Rock holds, a steep river cuts down instead of sideways, and without a cause nothing changes.
 *
 * <p>The catchment says how wide a river is on the mean of a reach. What wide places have more, the quiet banks between them have less.
 *
 * <p>Amounts are shares of the width of the catchment. Their sources stand with the approved river plan.
 */
final class BankCauses {
    /** Blocks of the outer bank for a bend, as a share of width over radius, and the most of it. */
    private static final double BEND = 1.25, MOST_BEND = 0.35;
    /** Both banks of a shallow together, for the mean strength of the two bends, and the most of it. */
    private static final double SHALLOW = 1.5, MOST_SHALLOW = 0.2;
    /** One bank where its ground opens. The ground counts up to {@link #ROOM_WIDTHS} and against its mean over the reach. */
    private static final double OPENING = 0.15, OPENING_WIDTHS = 1.5, ROOM_WIDTHS = 4;
    /** Half of a reach: about one bend and its opposite, up and down the river. */
    private static final double REACH_WIDTHS = 10;
    /** A bank with this much free ground takes its full part of a shallow and of what the wide places cost. */
    private static final double GIVING_WIDTHS = 0.25;
    /** All causes together, for one bank. */
    static final double MOST = 0.4;
    /** The banks change no faster than a mean over this many widths up and down. */
    private static final double SMOOTH_WIDTHS = 0.75;
    /** Share of the width by which {@link ChannelNetwork} varies one bank without asking for a cause. */
    static final double UNEVEN = 0.04;
    /** Slope of the water up to which the banks give way in full, and from which on they do not, over this many widths. */
    private static final double GENTLE = 0.010, STEEP = 0.030, SLOPE_WIDTHS = 8;
    /** The lake or sea a river ends in holds its water back over this many widths. */
    private static final double BACKWATER_WIDTHS = 4;

    private final double[][] rows, normal;
    private final double[] arc;
    private final double shore;
    private final CourseRules rules;
    private final RiverKinds kinds;
    private final Planform.Parameters rock = new Planform.Parameters();
    private final RiverCrossings bends;
    /** What each bank gives way, 0 to 1, and the blocks that the causes ask of both together. */
    private final double[] giveLeft, giveRight, asked;

    /**
     * @param mouth last station of the river itself
     * @param shore blocks along the river to the standing water it ends in, infinite where another river takes it
     */
    BankCauses(double[][] rows, double[] arc, double[][] normal, int mouth, double shore, CourseRules rules, RiverKinds kinds) {
        this.rows = rows;
        this.arc = arc;
        this.shore = shore;
        this.normal = normal;
        this.rules = rules;
        this.kinds = kinds;
        // The width of the catchment, not the one that the bends make.
        bends = RiverCrossings.of(q -> rows[X][q], q -> rows[Z][q], q -> rows[BASE_WIDTH][q], q -> arc[q], mouth);
        giveLeft = new double[arc.length];
        giveRight = new double[arc.length];
        asked = new double[arc.length];
    }

    /**
     * Turns the free ground beside each bank, in blocks, into the way from the present bank to the one the causes ask for, positive away
     * from the water. A cause goes no farther than the free ground on its side.
     */
    void move(double[] left, double[] right) {
        for (int q = 0; q < arc.length; q++) {
            double calm = calm(q), full = GIVING_WIDTHS * rows[BASE_WIDTH][q];
            giveLeft[q] = calm == 0 ? 0 : calm * softness(q, -1) * Planform.smooth(left[q] / full);
            giveRight[q] = calm == 0 ? 0 : calm * softness(q, 1) * Planform.smooth(right[q] / full);
        }
        double[] first = side(-1, left, giveLeft, giveRight), second = side(1, right, giveRight, giveLeft);
        System.arraycopy(first, 0, left, 0, left.length);
        System.arraycopy(second, 0, right, 0, right.length);
    }

    /** A bank that may not move at this station pays nothing. */
    void holdLeft(int q) { giveLeft[q] = 0; }

    void holdRight(int q) { giveRight[q] = 0; }

    /** The river has a width of its own at this station. The reach does not count it. */
    void leave(int q) { giveLeft[q] = giveRight[q] = asked[q] = 0; }

    /**
     * Takes from the banks of every reach what its wide places have really won, each bank as far as it gives way.
     *
     * @param left way of that bank after the ground had its say, as {@code right}
     */
    void pay(double[] left, double[] right) {
        int n = arc.length;
        double[] owed = new double[n];
        for (int q = 0; q < n; q++) owed[q] = giveLeft[q] + giveRight[q];
        double[] give = overReach(owed);
        for (int q = 0; q < n; q++) {
            double won = Math.clamp(rows[WIDTH][q] + left[q] + right[q] - rows[BASE_WIDTH][q], 0, asked[q]);
            owed[q] = give[q] > 0 ? won / give[q] : 0;
        }
        owed = overReach(owed);
        for (int q = 0; q < n; q++) {
            left[q] -= giveLeft[q] * owed[q];
            right[q] -= giveRight[q] * owed[q];
        }
    }

    /** Sum over the reach around every station, by its length along the river. */
    private double[] overReach(double[] value) {
        int n = value.length;
        double[] sum = new double[n], out = new double[n];
        for (int q = 1; q < n; q++) sum[q] = sum[q - 1] + 0.5 * (value[q] + value[q - 1]) * (arc[q] - arc[q - 1]);
        for (int q = 0; q < n; q++) {
            double half = REACH_WIDTHS * rows[BASE_WIDTH][q];
            out[q] = ChannelNetwork.valueAt(sum, arc, Math.min(arc[n - 1], arc[q] + half)) - ChannelNetwork.valueAt(sum, arc, Math.max(0, arc[q] - half));
        }
        return out;
    }

    /** @param side -1 for the left bank and 1 for the right one, looking downstream */
    private double[] side(int side, double[] room, double[] own, double[] other) {
        int n = arc.length;
        double[] w = rows[BASE_WIDTH], reach = new double[n], move = new double[n];
        for (int q = 0; q < n; q++) {
            reach[q] = REACH_WIDTHS * w[q];
            move[q] = Math.min(ROOM_WIDTHS * w[q], room[q]);
        }
        double[] mean = ChannelNetwork.movingAverage(move, arc, reach);
        for (int q = 0; q < n; q++) {
            double opening = OPENING * Planform.smooth((move[q] - mean[q]) / (OPENING_WIDTHS * w[q]));
            double bend = Math.min(MOST_BEND, BEND * bends.press(arc[q], side));
            // What one bank of a shallow holds back the other one takes.
            double crossing = own[q] == 0 ? 0 : Math.min(MOST_SHALLOW, SHALLOW * bends.strength(arc[q])) * Math.max(own[q], other[q]) / (own[q] + other[q]);
            move[q] = w[q] * own[q] * Math.min(MOST, crossing + bend + opening);
        }
        for (int q = 0; q < n; q++) reach[q] = SMOOTH_WIDTHS * w[q];
        move = ChannelNetwork.movingAverage(move, arc, reach);
        double[] free = ChannelNetwork.envelope(room, arc, w);
        for (int q = 0; q < n; q++) {
            double cause = Math.min(move[q], free[q]);
            asked[q] += cause;
            // The network's own unevenness goes on any ground. Where it gave more width towards a lake that stays so, and where it left out
            // more than its unevenness for want of room it comes back only into free ground.
            double uneven = UNEVEN * w[q], missing = 0.5 * (w[q] - rows[WIDTH][q]);
            move[q] = cause + Math.clamp(missing, -uneven, Math.max(free[q] - cause, Math.clamp(2 * uneven - missing, 0, uneven)));
        }
        return move;
    }

    /** How far the water of this reach works on its banks: not where it falls or is held back, less where it hardly changes over the year. */
    private double calm(int q) {
        double w = rows[BASE_WIDTH][q], slope = ChannelNetwork.slopeOver(rows[WATER], arc, q, SLOPE_WIDTHS * w);
        double calm = (1 - Planform.smooth((slope - GENTLE) / (STEEP - GENTLE))) * Planform.smooth((shore - arc[q]) / (BACKWATER_WIDTHS * w));
        if (kinds == null || calm == 0) return calm;
        double param = rows[PARAM][q];
        if (kinds.gorgeAt(param)) return 0;
        return calm * switch (kinds.typeAt(param)) {
            case RiverTypes.STEP_POOL, RiverTypes.BEDROCK -> 0;
            case RiverTypes.KARST -> 0.35;
            case RiverTypes.ANASTOMOSING -> 0.5;
            default -> 1;
        };
    }

    /** What the rock behind a bank yields, 0 to 1, by the same scale as the bends. */
    private double softness(int q, int side) {
        var valley = rules.valley;
        var lattice = valley.lattice();
        double away = side * (rules.halfWidth(rows[BASE_WIDTH][q]) + CourseRules.BANK_BLOCKS);
        double x = rows[X][q] + away * normal[X][q] - valley.originX(), z = rows[Z][q] + away * normal[Z][q] - valley.originZ();
        int column = Math.clamp(Math.round(x / lattice.spacing), 0, lattice.width - 1);
        int row = Math.clamp(Math.round(z / lattice.spacing), 0, lattice.height - 1);
        return ChannelNetwork.clamp01((valley.rock()[row * lattice.width + column] - rock.rockHard) / (rock.rockSoft - rock.rockHard));
    }
}
