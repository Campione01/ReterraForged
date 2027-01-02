package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.DoubleBinaryOperator;

/**
 * Where the drops of one block lie on a calm river between two fixed places. The course says where it falls to each level. A drop goes up
 * from there to the last shallow that is still free and leaves a {@link Riffle} its room on both sides, so that no two of them share a
 * shallow. The river stands lower than its course for that, over a pool at the most. Drops for which there is no room belong to a rapid:
 * they stay where the course falls. Drops of steep reaches come in with their places and keep them.
 * <p>
 * All places are blocks from the beginning of the river. Units count from 0 within one reach.
 */
final class CalmDrops {
    /** Length of the falling water of a drop. */
    static final double LENGTH = 1.25;
    /** Least distance of two drops of a rapid. */
    private static final double PITCH = 2;
    /** So many levels the river may stand early below its course. */
    private static final int EARLY = 2;
    /** What a unit is: a steep one with a place of its own, a drop of a calm river, one of a rapid that the course has there. */
    private static final byte KEPT = 0, SINGLE = 1, RAPID = 2;

    private final RiverCrossings crossings;
    /** Lets a drop give way to a bend: the place and the least one it may take. */
    private final DoubleBinaryOperator line;
    private final double[] shallows;
    /** For each unit where the course falls to it, the latest place it may take, the width there and the earliest place. */
    private final double[] course, latest, width, earliest;
    private final byte[] form;
    /** First unit of every body: a drop of its own or a rapid. */
    private final int[] begin;
    private int count, units;

    /** @param length of the river in blocks, {@code steps} the levels it falls */
    CalmDrops(RiverCrossings crossings, double length, int steps, DoubleBinaryOperator line) {
        this.crossings = crossings;
        this.line = line;
        shallows = new double[rows(length)];
        course = new double[steps];
        latest = new double[steps];
        width = new double[steps];
        earliest = new double[steps];
        form = new byte[steps];
        begin = new int[steps];
    }

    private static int rows(double length) { return 2 + (int) Math.ceil(length / RiverTable.ROW_BLOCKS); }

    /** Heap bytes for a river of this length and fall. */
    static long bytes(double length, long steps) {
        return 256 + AdaptiveLeaves.arrayBytes(8L * rows(length)) + 4 * AdaptiveLeaves.arrayBytes(8 * steps)
            + AdaptiveLeaves.arrayBytes(4 * steps) + AdaptiveLeaves.arrayBytes(steps);
    }

    /** Shallows come in down the river. The same one can come again. */
    void shallow(double at) {
        if (count == 0 || at > shallows[count - 1]) shallows[count++] = at;
    }

    void reach() { units = 0; }

    /**
     * @param course where the course falls to the level
     * @param place  of a steep one, of a calm one the latest place: not below the course unless a join holds the level
     */
    void add(double course, double place, double width, boolean calm) {
        this.course[units] = course;
        latest[units] = place;
        this.width[units] = width;
        form[units++] = calm ? SINGLE : KEPT;
    }

    /** Whether a unit is a drop of its own on a calm river, once {@link #lay} is through. */
    boolean single(int unit) { return form[unit] == SINGLE; }

    /** Whether a unit of a calm river had no room and fell to a rapid. */
    boolean rapid(int unit) { return form[unit] == RAPID; }

    /**
     * @param start least place of all, {@code quiet} where the still water below a join ends
     * @param stop  where the last drop has to be over
     * @param first index of the first unit in both arrays, which take the places
     * @return whether the first one is a drop of its own, which has the still water in mind already
     */
    boolean lay(double start, double quiet, double stop, double[] lip, double[] foot, int first) {
        int bodies = 0;
        for (int k = 0; k < units; k++) {
            if (k == units - 1 && single(k)) latest[k] = Math.min(latest[k], stop - LENGTH);
            int from = k;
            while (true) {
                int above = bodies - 1;
                if (form[from] == SINGLE) {
                    double least = Math.max(above < 0 ? start : last(above, k) + Riffle.above(width[k]), least(k));
                    if (least <= latest[k]) {
                        earliest[k] = least;
                        break;
                    }
                    form[k] = RAPID;
                } else if (from > 0 && rapid(from - 1)) {
                    // The new tail can push every lip of the preceding rapid upstream.
                    // Test the single above the whole flight against its new head.
                    from = begin[--bodies];
                } else if (above >= 0 && single(begin[above])
                        && earliest[begin[above]] + Riffle.below(width[begin[above]]) > head(from, k)) {
                    from = begin[above];
                    form[from] = RAPID;
                    bodies--;
                } else break;
            }
            begin[bodies++] = from;
        }
        double next = stop - LENGTH;
        for (int k = units - 1; k >= 0; k--) {
            boolean last = k + 1 == units;
            if (single(k)) {
                double room = last ? 0 : single(k + 1) ? Riffle.above(width[k + 1]) : Riffle.below(width[k]);
                double most = Math.min(latest[k], next - room);
                next = place(k, Math.max(earliest[k], Math.min(quiet, most)), most);
            } else next = form[k] == KEPT ? latest[k] : Math.min(latest[k], last ? next : next - PITCH);
            lip[first + k] = next;
            foot[first + k] = next + LENGTH;
        }
        return units > 0 && single(0);
    }

    // The last place that the body above can take.
    private double last(int body, int end) {
        return single(begin[body]) ? earliest[begin[body]] : latest[end - 1];
    }

    // Where the first drop of a rapid comes to lie.
    private double head(int from, int to) {
        double at = Double.POSITIVE_INFINITY;
        for (int k = to; k >= from; k--) at = form[k] == KEPT ? latest[k] : Math.min(latest[k], at - PITCH);
        return at;
    }

    // Up to the head of the pool in which the course falls, or as far as a pool is long. The river never stands lower than its course by more
    // than EARLY levels.
    private double least(int k) {
        double head = shallow(course[k], Double.NEGATIVE_INFINITY), pool = course[k] - RiverRhythm.cycle(width[k], 1);
        if (head < pool) pool = head;
        return Math.min(latest[k], k < EARLY ? pool : Math.max(pool, course[k - EARLY]));
    }

    /** The last shallow between two places, NaN without one. */
    private double shallow(double most, double least) {
        int low = 0, high = count;
        while (low < high) {
            int middle = low + high >>> 1;
            if (shallows[middle] <= most) low = middle + 1;
            else high = middle;
        }
        return low > 0 && shallows[low - 1] >= least ? shallows[low - 1] : Double.NaN;
    }

    // A shallow belongs to the first drop below it. The next one in the same pool stays where the course falls, on a straight stretch if there
    // is one, as long as it has its room there. Pushed up to the shallow, it would push the first one farther up, and the river would stand
    // low for longer.
    private double place(int k, double least, double most) {
        double at = shallow(most, least), room = Riffle.above(width[k]);
        if (at + room <= most && k > 0 && single(k - 1) && at <= latest[k - 1] && at >= earliest[k - 1]) {
            least = at + room;
            at = Double.NaN;
        }
        if (Double.isNaN(at)) at = crossings.straight(least, most);
        return line.applyAsDouble(Double.isNaN(at) ? most : at, least);
    }
}
